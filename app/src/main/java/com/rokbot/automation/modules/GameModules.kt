package com.rokbot.automation.modules

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import com.rokbot.automation.core.guard.PopupWatchdog
import com.rokbot.automation.core.input.BotAccessibilityService
import com.rokbot.automation.core.model.*
import com.rokbot.automation.core.vision.MatchResult
import com.rokbot.automation.core.vision.ScreenCaptureManager
import com.rokbot.automation.core.vision.VisionEngine
import kotlinx.coroutines.delay

class GameModuleExecutor(
    private val capture: ScreenCaptureManager,
    private val vision: VisionEngine,
    private val watchdog: PopupWatchdog
) {
    companion object {
        private val ROI_ACADEMY_TITLE = Rect(820, 90, 1580, 190)
        private val ROI_TRAINING_HEADER = Rect(780, 85, 1620, 185)
        private val ROI_GATHER_BTN = Rect(1450, 650, 1850, 810)
        private val ROI_LEFT_MENU_BUILD = Rect(400, 140, 920, 700)
    }

    suspend fun execute(
        module: ModuleType,
        config: AccountConfig,
        rokPackage: String,
        onLog: (String) -> Unit
    ): TaskOutcome {
        return when (module) {
            ModuleType.BUILDING -> runBuildingUpgrade(onLog)
            ModuleType.TROOP_TRAINING -> runTroopTraining(config, onLog)
            ModuleType.RESOURCE_GATHERING -> runResourceGathering(config, onLog)
            ModuleType.ACADEMY_RESEARCH -> runAcademyResearch(config, onLog)
            ModuleType.FOG_EXPLORATION -> runFogExploration(onLog)
            ModuleType.SWITCH_ACCOUNT -> runAccountSwitch(config.accountId.opposite(), rokPackage, onLog)
        }
    }

    private suspend fun runBuildingUpgrade(onLog: (String) -> Unit): TaskOutcome {
        val a11y = BotAccessibilityService.getInstance() ?: return TaskOutcome.FatalError("Нет Accessibility")
        ensureInCity(a11y)

        // The builder-management hammer is the lower-left city control.
        a11y.humanTap(160f, 800f)
        delay(800L)

        val menuFrame = capture.captureSingleFrame() ?: return TaskOutcome.RetryLater(60_000L, "Нет кадра")
        val freeBuilder = try {
            val tpl = vision.findTemplate(menuFrame, "icon_builder_idle", 0.80, ROI_LEFT_MENU_BUILD)
            if (tpl.found) tpl else null
        } finally {
            menuFrame.recycle()
        }

        if (freeBuilder == null) {
            onLog("Все строители заняты")
            a11y.pressBack()
            return TaskOutcome.Success
        }

        a11y.humanTap(freeBuilder.centerX, freeBuilder.centerY)
        delay(1000L)

        repeat(3) {
            val f = capture.captureSingleFrame() ?: return@repeat
            try {
                val goBtn = vision.findTemplate(f, "btn_upgrade_go", 0.80)
                if (goBtn.found) {
                    if (!a11y.humanTap(goBtn.centerX, goBtn.centerY)) {
                        return TaskOutcome.RetryLater(60_000L, "Не удалось нажать «Улучшить»")
                    }
                    delay(900L)
                    onLog("Запущено улучшение здания")
                    return TaskOutcome.Success
                }
            } finally {
                f.recycle()
            }
        }
        return TaskOutcome.LostState("Не удалось подтвердить стройку")
    }

    private suspend fun runTroopTraining(config: AccountConfig, onLog: (String) -> Unit): TaskOutcome {
        val a11y = BotAccessibilityService.getInstance()
            ?: return TaskOutcome.FatalError("Нет Accessibility")
        ensureInCity(a11y)

        // The four training buildings expose different third action icons.
        // Read the selected building title first, then use that building's
        // documented action-button position. Never use the unrelated city
        // "Произвести" control or any speed-up control.
        val scanPoints = listOf(
            520f to 220f, 860f to 220f, 1200f to 220f, 1540f to 220f, 1880f to 220f,
            520f to 440f, 860f to 440f, 1200f to 440f, 1540f to 440f, 1880f to 440f,
            520f to 660f, 860f to 660f, 1200f to 660f, 1540f to 660f, 1880f to 660f
        )
        val buildingTitleRegions = listOf(
            Rect(780, 390, 1300, 520) to (1230f to 855f),   // Казармы -> infantry
            Rect(550, 480, 1020, 630) to (1000f to 900f),   // Стрельбище -> archery
            Rect(1370, 490, 1850, 630) to (1790f to 955f),  // Стойла -> cavalry
            Rect(1330, 340, 1850, 470) to (1780f to 810f)  // Мастерская -> siege
        )
        val trainingButtonRoi = Rect(1550, 820, 1900, 930)

        for ((x, y) in scanPoints) {
            if (!a11y.humanTap(x, y)) continue
            delay(450L)

            val cityFrame = capture.captureSingleFrame() ?: continue
            val actionPoint = try {
                buildingTitleRegions.firstNotNullOfOrNull { (roi, point) ->
                    val title = vision.readTextInRoi(cityFrame, roi)
                    val matches = when (point) {
                        1230f to 855f -> title.contains("Казармы", ignoreCase = true)
                        1000f to 900f -> title.contains("Стрельбище", ignoreCase = true)
                        1790f to 955f -> title.contains("Стойла", ignoreCase = true)
                        else -> title.contains("Мастерская", ignoreCase = true)
                    }
                    if (matches) point else null
                }
            } finally {
                cityFrame.recycle()
            }

            if (actionPoint == null) {
                a11y.pressBack()
                delay(180L)
                continue
            }

            if (!a11y.humanTap(actionPoint.first, actionPoint.second)) {
                a11y.pressBack()
                continue
            }
            delay(750L)

            val trainFrame = capture.captureSingleFrame()
                ?: return TaskOutcome.RetryLater(60_000L, "Не удалось получить окно обучения")
            val validTrainingWindow = try {
                val header = vision.readTextInRoi(trainFrame, ROI_TRAINING_HEADER)
                header.contains("Обучение", ignoreCase = true)
            } finally {
                trainFrame.recycle()
            }
            if (!validTrainingWindow) {
                a11y.pressBack()
                delay(250L)
                continue
            }

            val confirmFrame = capture.captureSingleFrame()
                ?: return TaskOutcome.RetryLater(60_000L, "Нет кадра кнопки «Обучить»")
            val hasTrainButton = try {
                // OCR checks the literal «ОБУЧИТЬ» label. The timer below it is
                // variable and deliberately ignored. The separate yellow
                // «МГНОВЕННО» button is outside this ROI and is never tapped.
                vision.hasText(confirmFrame, trainingButtonRoi, "Обучить")
            } finally {
                confirmFrame.recycle()
            }
            if (!hasTrainButton) {
                a11y.pressBack()
                return TaskOutcome.RetryLater(120_000L, "В окне обучения не найдена кнопка «Обучить»")
            }

            if (!a11y.humanTap(1715f, 885f)) {
                return TaskOutcome.RetryLater(60_000L, "Не удалось нажать синюю кнопку «Обучить»")
            }

            delay(700L)
            onLog("Нажата синяя кнопка «Обучить»")
            return TaskOutcome.Success
        }

        return TaskOutcome.RetryLater(
            180_000L,
            "Не найдено выбранное здание войск с подтверждённым названием"
        )
    }

    private suspend fun runResourceGathering(config: AccountConfig, onLog: (String) -> Unit): TaskOutcome {
        val a11y = BotAccessibilityService.getInstance() ?: return TaskOutcome.FatalError("Нет Accessibility")
        ensureOnWorldMap(a11y)

        var searchMenuOpen = false
        suspend fun ensureSearchMenu(): Boolean {
            if (searchMenuOpen) return true
            if (!a11y.humanTap(140f, 790f)) return false
            delay(650L)
            val frame = capture.captureSingleFrame() ?: return false
            val valid = try {
                val text = vision.readTextInRoi(frame, Rect(450, 850, 1950, 1060))
                text.contains("Лагерь", ignoreCase = true) ||
                    text.contains("Залежи", ignoreCase = true) ||
                    text.contains("Пашня", ignoreCase = true) ||
                    text.contains("Ферма", ignoreCase = true)
            } finally {
                frame.recycle()
            }
            searchMenuOpen = valid
            return valid
        }

        fun locateResourceOption(frame: Bitmap, type: ResourceType): Float? {
            val centers = listOf(620f, 910f, 1190f, 1490f, 1790f)
            for (x in centers) {
                val label = vision.readTextInRoi(
                    frame,
                    Rect((x - 140f).toInt(), 950, (x + 140f).toInt(), 1070)
                )
                val matches = when (type) {
                    ResourceType.FOOD -> label.contains("Пашня", ignoreCase = true) ||
                        label.contains("Ферма", ignoreCase = true) ||
                        label.contains("Поля", ignoreCase = true)
                    ResourceType.WOOD -> label.contains("Лагерь", ignoreCase = true) ||
                        label.contains("дровосек", ignoreCase = true)
                    ResourceType.STONE -> label.contains("камня", ignoreCase = true)
                    ResourceType.GOLD -> label.contains("золота", ignoreCase = true)
                }
                if (matches) return x
            }
            return null
        }

        for (resType in config.resourcePriority) {
            if (!ensureSearchMenu()) {
                return TaskOutcome.RetryLater(90_000L, "Не удалось подтвердить меню поиска ресурсов")
            }

            var optionX: Float? = null
            var menuFrame = capture.captureSingleFrame()
                ?: return TaskOutcome.RetryLater(60_000L, "Нет меню выбора ресурсной точки")
            try {
                optionX = locateResourceOption(menuFrame, resType)
            } finally {
                menuFrame.recycle()
            }

            // Some game layouts place Cropland outside the initially visible
            // category strip. Try both horizontal directions and accept it only
            // when OCR actually reads the farm label at one of the icon slots.
            if (optionX == null && resType == ResourceType.FOOD) {
                for ((startX, endX) in listOf(650f to 1800f, 1800f to 650f)) {
                    a11y.humanSwipe(startX, 940f, endX, 940f)
                    delay(350L)
                    val scrolledFrame = capture.captureSingleFrame() ?: continue
                    optionX = try {
                        locateResourceOption(scrolledFrame, ResourceType.FOOD)
                    } finally {
                        scrolledFrame.recycle()
                    }
                    if (optionX != null) break
                }
            }

            if (optionX == null) continue
            if (!a11y.humanTap(optionX, 940f)) continue
            delay(450L)

            val findBtnFrame = capture.captureSingleFrame()
                ?: return TaskOutcome.RetryLater(60_000L, "Нет окна поиска ресурсной точки")
            val searchClicked = try {
                adjustTileLevelIfNeeded(a11y, findBtnFrame, config.targetTileLevel)
                val searchBtn = vision.findTemplate(findBtnFrame, "btn_map_search_go", 0.80)
                if (searchBtn.found) {
                    a11y.humanTap(searchBtn.centerX, searchBtn.centerY)
                    true
                } else false
            } finally {
                findBtnFrame.recycle()
            }

            if (!searchClicked) {
                a11y.pressBack()
                searchMenuOpen = false
                delay(350L)
                continue
            }
            searchMenuOpen = false
            delay(1300L)

            if (!a11y.humanTap(1160f, 460f)) {
                a11y.pressBack()
                continue
            }
            delay(650L)

            val tileFrame = capture.captureSingleFrame() ?: continue
            val gatherBtn = try {
                // The debug crosshair can cover the word «Сбор». Confirm the
                // resource-point card by its stable title and reserve fields,
                // then use the fixed center of the blue action button.
                val resourceCard = vision.hasText(
                    tileFrame,
                    Rect(1250, 250, 1650, 330),
                    "Точка ресурсов"
                ) && vision.hasText(
                    tileFrame,
                    Rect(1500, 400, 1950, 510),
                    "Резервы"
                )
                if (resourceCard) MatchResult(true, 1620f, 725f, 0.9) else null
            } finally {
                tileFrame.recycle()
            }

            if (gatherBtn == null) {
                a11y.pressBack()
                delay(400L)
                continue
            }

            if (!a11y.humanTap(gatherBtn.centerX, gatherBtn.centerY)) {
                return TaskOutcome.RetryLater(60_000L, "Не удалось нажать кнопку сбора")
            }
            delay(850L)

            val troopFrame = capture.captureSingleFrame()
                ?: return TaskOutcome.RetryLater(60_000L, "Нет окна выбора отряда")
            val isNewTroopScreen = try {
                vision.hasText(troopFrame, Rect(780, 20, 1620, 125), "Новые войска")
            } finally {
                troopFrame.recycle()
            }
            if (!isNewTroopScreen) {
                a11y.pressBack()
                return TaskOutcome.RetryLater(120_000L, "Не открылось окно «Новые войска»")
            }

            val marchFrame = capture.captureSingleFrame()
                ?: return TaskOutcome.RetryLater(60_000L, "Нет окна отправки марша")
            try {
                if (vision.hasText(marchFrame, Rect(780, 20, 1620, 125), "Новые войска")) {
                    // The orange «НА МАРШ» button is fixed in the supplied
                    // troop screen; its variable timer and debug overlay make
                    // OCR on the button label unreliable.
                    if (!a11y.humanTap(1630f, 950f)) {
                        return TaskOutcome.RetryLater(60_000L, "Не удалось нажать «На марш»")
                    }
                    delay(850L)
                    val dispatchFrame = capture.captureSingleFrame()
                        ?: return TaskOutcome.RetryLater(60_000L, "Не удалось проверить отправку марша")
                    val dispatched = try {
                        !vision.hasText(dispatchFrame, Rect(780, 20, 1620, 125), "Новые войска") &&
                            vision.findTemplate(dispatchFrame, "btn_city_home", 0.78).found
                    } finally {
                        dispatchFrame.recycle()
                    }
                    if (!dispatched) {
                        return TaskOutcome.RetryLater(90_000L, "После нажатия «На марш» не подтверждён возврат на карту")
                    }
                    onLog("Отправлен сбор: ${resType.ruLabel} (ур.${config.targetTileLevel})")
                    return TaskOutcome.Success
                }
                a11y.pressBack()
                return TaskOutcome.RetryLater(60_000L, "Окно «Новые войска» не подтверждено перед отправкой")
            } finally {
                marchFrame.recycle()
            }
        }

        return TaskOutcome.RetryLater(90_000L, "Не найдена свободная точка выбранного ресурса")
    }

    private suspend fun runAcademyResearch(config: AccountConfig, onLog: (String) -> Unit): TaskOutcome {
        val a11y = BotAccessibilityService.getInstance()
            ?: return TaskOutcome.FatalError("Нет Accessibility")
        ensureInCity(a11y)

        val cityFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Нет кадра города")
        val academy = try {
            vision.findTemplate(cityFrame, "building_academy", 0.78)
        } finally {
            cityFrame.recycle()
        }
        if (!academy.found) return TaskOutcome.RetryLater(120_000L, "Академия не найдена")

        if (!a11y.humanTap(academy.centerX, academy.centerY)) {
            return TaskOutcome.RetryLater(60_000L, "Не удалось открыть Академию")
        }
        delay(700L)
        // The supplied selected-Academy screenshot places the blue flask action
        // at this fixed lower-right city control. Verify the resulting Academy
        // tabs below before touching any technology node.
        if (!a11y.humanTap(1785f, 600f)) {
            return TaskOutcome.RetryLater(60_000L, "Не удалось открыть окно Академии")
        }
        delay(900L)

        val academyFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Нет окна Академии")
        val academyWindowOpen = try {
            // The tab artwork changes brightness depending on which branch was
            // last opened. A lower threshold checks the two distinctive tab
            // shapes without depending on their active/inactive color.
            vision.findTemplate(academyFrame, "tab_economy", 0.58).found ||
                vision.findTemplate(academyFrame, "tab_military", 0.58).found
        } finally {
            academyFrame.recycle()
        }
        if (!academyWindowOpen) {
            return TaskOutcome.LostState("Не подтверждено окно технологий Академии")
        }

        val tabPoint = if (config.academyBranch == AcademyBranch.ECONOMIC) {
            340f to 265f
        } else {
            340f to 440f
        }
        if (!a11y.humanTap(tabPoint.first, tabPoint.second)) {
            return TaskOutcome.RetryLater(60_000L, "Не удалось выбрать ветку Академии")
        }
        delay(600L)

        val branchFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Не удалось проверить выбранную ветку Академии")
        val branchVisible = try {
            vision.findTemplate(branchFrame, "tab_economy", 0.58).found ||
                vision.findTemplate(branchFrame, "tab_military", 0.58).found
        } finally {
            branchFrame.recycle()
        }
        if (!branchVisible) {
            return TaskOutcome.RetryLater(120_000L, "Окно технологий Академии потеряно после выбора ветки")
        }

        // Do not infer an active research slot from a technology icon: the
        // previous asset was a normal technology illustration, not a busy marker.
        // The node-detail screen must expose the actual blue «ИЗУЧИТЬ» action
        // before the bot will tap anything.
        // Technology cards differ across branches and account progress. Probe the
        // visible node positions and accept only a node whose details expose the
        // actual blue «ИЗУЧИТЬ» action. This avoids a brittle one-technology template.
        // Coordinates follow the staggered branches visible in both supplied
        // academy screenshots: one root, two second-column nodes, then three
        // vertically stacked nodes in each later column.
        val nodeXs = listOf(520f, 1020f, 1500f, 1800f, 2300f)
        val nodeYs = listOf(320f, 450f, 570f, 700f, 830f)
        var startBtn: MatchResult? = null

        scan@ for (nodeY in nodeYs) {
            for (nodeX in nodeXs) {
                if (!a11y.humanTap(nodeX, nodeY)) continue
                delay(350L)
                val detailFrame = capture.captureSingleFrame() ?: continue
                val candidateAndState = try {
                    val candidate = vision.findTemplate(
                        detailFrame,
                        "btn_research_start",
                        0.80,
                        Rect(1450, 680, 2150, 1030)
                    )
                    val detailOpen = vision.hasText(
                        detailFrame,
                        Rect(1150, 240, 1550, 330),
                        "Уровень"
                    )
                    candidate to detailOpen
                } finally {
                    detailFrame.recycle()
                }
                if (candidateAndState.first.found) {
                    startBtn = candidateAndState.first
                    break@scan
                }
                // A locked/completed node can still open its own detail card.
                // Close that card before probing another node; do not close the
                // Academy tree when a tap landed on empty background.
                if (candidateAndState.second) {
                    a11y.humanTap(1870f, 120f)
                    delay(300L)
                }
            }
        }

        val researchButton = startBtn
            ?: return TaskOutcome.RetryLater(
                180_000L,
                "На видимых узлах не найдена доступная технология с кнопкой «Изучить»"
            )

        if (!a11y.humanTap(researchButton.centerX, researchButton.centerY)) {
            return TaskOutcome.RetryLater(60_000L, "Не удалось нажать «Изучить»")
        }
        delay(800L)

        val verifyFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Исследование запущено, но экран не удалось проверить")
        val started = try {
            !vision.findTemplate(
                verifyFrame,
                "btn_research_start",
                0.78,
                Rect(1450, 680, 2150, 1030)
            ).found
        } finally {
            verifyFrame.recycle()
        }
        if (!started) {
            return TaskOutcome.RetryLater(
                120_000L,
                "Нажатие «Изучить» выполнено, но запуск исследования не подтверждён"
            )
        }

        a11y.pressBack()
        onLog("Запущено исследование: ${config.academyBranch.ruLabel}")
        return TaskOutcome.Success
    }

    private suspend fun runFogExploration(onLog: (String) -> Unit): TaskOutcome {
        val a11y = BotAccessibilityService.getInstance() ?: return TaskOutcome.FatalError("Нет Accessibility")
        ensureInCity(a11y)

        val cityFrame = capture.captureSingleFrame() ?: return TaskOutcome.RetryLater(60_000L, "Нет кадра")
        val camp = try {
            vision.findTemplate(cityFrame, "building_scout_camp", 0.78)
        } finally {
            cityFrame.recycle()
        }
        if (!camp.found) return TaskOutcome.LostState("Лагерь разведчиков не найден")

        if (!a11y.humanTap(camp.centerX, camp.centerY)) {
            return TaskOutcome.RetryLater(60_000L, "Не удалось выбрать лагерь разведчиков")
        }
        delay(650L)

        val selectedCampFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Нет кадра выбранного лагеря разведчиков")
        val campSelected = try {
            vision.hasText(selectedCampFrame, Rect(600, 520, 1150, 650), "Лагерь разведчиков")
        } finally {
            selectedCampFrame.recycle()
        }
        if (!campSelected) {
            return TaskOutcome.RetryLater(60_000L, "Не подтверждено выделение лагеря разведчиков")
        }

        // The selected camp's third action icon (blue scouting/gear icon) opens
        // the scout-management panel. Its position is grounded in the supplied
        // city screenshot; do not tap relative to the building's detected center.
        if (!a11y.humanTap(1075f, 950f)) {
            return TaskOutcome.RetryLater(60_000L, "Не удалось открыть управление разведчиками")
        }
        delay(900L)

        val scoutFrame = capture.captureSingleFrame() ?: return TaskOutcome.RetryLater(60_000L, "Нет окна разведки")
        val enabled = try {
            if (!vision.hasText(scoutFrame, Rect(560, 370, 965, 445), "Автоисследование")) {
                return TaskOutcome.LostState("Не подтверждено меню автоисследования разведчиков")
            }
            isAutoExploreEnabled(scoutFrame)
        } finally {
            scoutFrame.recycle()
        } ?: return TaskOutcome.RetryLater(60_000L, "Не удалось определить состояние переключателя автоисследования")

        // If the switch was left on before the bot started, restore it to OFF first.
        if (enabled) {
            if (!a11y.humanTap(985f, 407f)) {
                return TaskOutcome.RetryLater(60_000L, "Не удалось выключить ранее включённое автоисследование")
            }
            delay(500L)
            val offFrame = capture.captureSingleFrame()
                ?: return TaskOutcome.RetryLater(60_000L, "Не удалось проверить выключение автоисследования")
            val isOff = try {
                isAutoExploreEnabled(offFrame) == false
            } finally {
                offFrame.recycle()
            }
            if (!isOff) {
                return TaskOutcome.RetryLater(60_000L, "Не удалось подтвердить выключение автоисследования")
            }
            onLog("Предыдущее автоисследование выключено; запускаю короткий цикл")
        }

        // Briefly enable auto-exploration. The game continues the queued fog exploration
        // after the toggle is turned off, so the bot never needs to open the world map.
        if (!a11y.humanTap(985f, 407f)) {
            return TaskOutcome.RetryLater(60_000L, "Не удалось включить автоисследование")
        }
        delay(3_000L)

        val verifyFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Не удалось проверить автоисследование")
        val isNowEnabled = try {
            vision.hasText(verifyFrame, Rect(560, 370, 965, 445), "Автоисследование") &&
                isAutoExploreEnabled(verifyFrame) == true
        } finally {
            verifyFrame.recycle()
        }

        if (!isNowEnabled) {
            onLog("Переключатель не подтвердил включение; повторное нажатие отменено")
            return TaskOutcome.RetryLater(60_000L, "Не удалось подтвердить включение автоисследования")
        }

        if (!a11y.humanTap(985f, 407f)) {
            return TaskOutcome.RetryLater(60_000L, "Не удалось выключить автоисследование после короткого запуска")
        }
        delay(450L)

        val finalScoutFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Не удалось проверить выключение автоисследования")
        val isNowOff = try {
            isAutoExploreEnabled(finalScoutFrame) == false
        } finally {
            finalScoutFrame.recycle()
        }
        if (!isNowOff) {
            return TaskOutcome.RetryLater(60_000L, "После короткого запуска не подтверждено выключение автоисследования")
        }

        onLog("Автоисследование включено на 3 секунды и выключено; разведка продолжится в фоне")
        return TaskOutcome.Success
    }

    private fun isAutoExploreEnabled(frame: Bitmap): Boolean? {
        val sx = frame.width / 2400f
        val sy = frame.height / 1080f
        val y = (407f * sy).toInt().coerceIn(0, frame.height - 1)
        val leftX = (970f * sx).toInt().coerceIn(0, frame.width - 1)
        val rightX = (1000f * sx).toInt().coerceIn(0, frame.width - 1)

        fun brightnessAt(cx: Int): Double {
            var total = 0.0
            var count = 0
            for (dy in -8..8) {
                for (dx in -8..8) {
                    if (dx * dx + dy * dy > 64) continue
                    val x = (cx + dx).coerceIn(0, frame.width - 1)
                    val py = (y + dy).coerceIn(0, frame.height - 1)
                    val pixel = frame.getPixel(x, py)
                    val r = android.graphics.Color.red(pixel)
                    val g = android.graphics.Color.green(pixel)
                    val b = android.graphics.Color.blue(pixel)
                    total += 0.2126 * r + 0.7152 * g + 0.0722 * b
                    count++
                }
            }
            return if (count == 0) 0.0 else total / count
        }

        val left = brightnessAt(leftX)
        val right = brightnessAt(rightX)
        return when {
            right - left > 16.0 -> true
            left - right > 16.0 -> false
            else -> null
        }
    }

    private suspend fun runAccountSwitch(
        targetAccount: AccountId,
        rokPackage: String,
        onLog: (String) -> Unit
    ): TaskOutcome {
        val a11y = BotAccessibilityService.getInstance() ?: return TaskOutcome.FatalError("Нет Accessibility")
        onLog("Переключение на ${targetAccount.displayName}...")

        a11y.humanTap(95f, 85f)
        delay(850L)

        val profFrame = capture.captureSingleFrame() ?: return TaskOutcome.LostState("Нет экрана профиля")
        try {
            val settings = vision.findTemplate(profFrame, "btn_profile_settings", 0.78)
            if (!settings.found) return TaskOutcome.LostState("Кнопка Настройки не найдена")
            a11y.humanTap(settings.centerX, settings.centerY)
        } finally {
            profFrame.recycle()
        }
        delay(850L)

        val setFrame = capture.captureSingleFrame() ?: return TaskOutcome.LostState("Нет экрана настроек")
        try {
            val chars = vision.findTemplate(setFrame, "btn_settings_characters", 0.78)
            if (!chars.found) return TaskOutcome.LostState("Кнопка Персонажи не найдена")
            a11y.humanTap(chars.centerX, chars.centerY)
        } finally {
            setFrame.recycle()
        }
        delay(1000L)

        // The two starred characters are displayed side-by-side in the first row:
        // account 1 is the right card (blue mark), account 2 is the left card (red mark).
        val slotX = if (targetAccount.slotIndex == 0) 1330f else 600f
        // Tap the avatar row itself (the screenshot's starred-character cards),
        // not the text lower down in the card.
        a11y.humanTap(slotX, 310f)
        delay(700L)

        val confirmFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Нет окна подтверждения входа")
        try {
            val confirmTitle = vision.readTextInRoi(confirmFrame, Rect(650, 120, 1750, 220))
            val isCharacterLoginDialog =
                confirmTitle.contains("ЛОГИН", ignoreCase = true) &&
                confirmTitle.contains("ПЕРСОНАЖА", ignoreCase = true)
            if (!isCharacterLoginDialog) {
                return TaskOutcome.LostState("Окно «Логин персонажа» не подтверждено; вход отменён")
            }
            val ok = vision.findTemplate(confirmFrame, "btn_confirm_yes", 0.82)
            if (!ok.found) {
                return TaskOutcome.LostState("Кнопка «ДА» в окне входа не найдена; вход отменён")
            }
            if (!a11y.humanTap(ok.centerX, ok.centerY)) {
                return TaskOutcome.RetryLater(60_000L, "Не удалось подтвердить вход в персонажа")
            }
        } finally {
            confirmFrame.recycle()
        }

        val startWait = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - startWait < 45_000L) {
            delay(2500L)
            if (a11y.refreshActivePackage() != rokPackage) continue
            val f = capture.captureSingleFrame() ?: continue
            val loaded = try {
                vision.findTemplate(f, "btn_map_world", 0.78).found
            } finally {
                f.recycle()
            }
            if (loaded) {
                onLog("Успешный вход в ${targetAccount.displayName}")
                return TaskOutcome.Success
            }
        }
        return TaskOutcome.LostState("Таймаут загрузки города при смене аккаунта")
    }

    private suspend fun ensureInCity(a11y: BotAccessibilityService) {
        val f = capture.captureSingleFrame() ?: return
        try {
            if (vision.findTemplate(f, "btn_city_home", 0.78).found) {
                a11y.humanTap(140f, 940f)
                delay(1500L)
            }
        } finally {
            f.recycle()
        }
    }

    private suspend fun ensureOnWorldMap(a11y: BotAccessibilityService) {
        val f = capture.captureSingleFrame() ?: return
        try {
            if (vision.findTemplate(f, "btn_map_world", 0.78).found) {
                a11y.humanTap(140f, 940f)
                delay(1600L)
            }
        } finally {
            f.recycle()
        }
    }

    private suspend fun adjustTileLevelIfNeeded(a11y: BotAccessibilityService, frame: Bitmap, targetLevel: Int) {
        val levelStr = vision.readTextInRoi(frame, Rect(400, 560, 560, 610), digitsOnly = true)
        val current = levelStr.toIntOrNull() ?: return
        val diff = (targetLevel - current).coerceIn(-5, 5)
        val plus = vision.findTemplate(frame, "btn_level_plus", 0.78)
        val minus = vision.findTemplate(frame, "btn_level_minus", 0.78)
        if (diff > 0 && plus.found) {
            repeat(diff) { a11y.humanTap(plus.centerX, plus.centerY); delay(160L) }
        } else if (diff < 0 && minus.found) {
            repeat(-diff) { a11y.humanTap(minus.centerX, minus.centerY); delay(160L) }
        }
    }

}
