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
        private val ROI_MARCH_COUNTER = Rect(2080, 190, 2320, 280)
        private val ROI_ACADEMY_TITLE = Rect(820, 90, 1580, 190)
        private val ROI_TRAINING_HEADER = Rect(780, 85, 1620, 185)
        private val ROI_GATHER_BTN = Rect(1450, 650, 1850, 810)
        private val ROI_LEFT_MENU_BUILD = Rect(40, 160, 560, 620)
    }

    suspend fun execute(
        module: ModuleType,
        config: AccountConfig,
        rokPackage: String,
        onLog: (String) -> Unit
    ): TaskOutcome {
        return when (module) {
            ModuleType.BASE_HELP -> runBaseHelpAndCollect(onLog)
            ModuleType.BUILDING -> runBuildingUpgrade(onLog)
            ModuleType.TROOP_TRAINING -> runTroopTraining(config, onLog)
            ModuleType.RESOURCE_GATHERING -> runResourceGathering(config, onLog)
            ModuleType.ACADEMY_RESEARCH -> runAcademyResearch(config, onLog)
            ModuleType.FOG_EXPLORATION -> runFogExploration(onLog)
            ModuleType.SWITCH_ACCOUNT -> runAccountSwitch(config.accountId.opposite(), rokPackage, onLog)
        }
    }

    private suspend fun runBaseHelpAndCollect(onLog: (String) -> Unit): TaskOutcome {
        val a11y = BotAccessibilityService.getInstance() ?: return TaskOutcome.FatalError("Нет Accessibility")
        ensureInCity(a11y)

        val frame = capture.captureSingleFrame() ?: return TaskOutcome.RetryLater(60_000L, "Пустой кадр")
        try {
            // Alliance help is intentionally disabled; only collect visible city bonus bubbles.
            val bubbleKeys = listOf("bubble_food", "bubble_wood", "bubble_stone", "bubble_gold")
            for (key in bubbleKeys) {
                val res = vision.findTemplate(frame, key, 0.80)
                if (res.found) {
                    a11y.humanTap(res.centerX, res.centerY)
                    delay(250L)
                }
            }
        } finally {
            frame.recycle()
        }
        return TaskOutcome.Success
    }

    private suspend fun runBuildingUpgrade(onLog: (String) -> Unit): TaskOutcome {
        val a11y = BotAccessibilityService.getInstance() ?: return TaskOutcome.FatalError("Нет Accessibility")
        ensureInCity(a11y)

        a11y.humanTap(75f, 240f)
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

        val tier = config.troopTier.tierIndex
        if (tier !in 1..5) {
            return TaskOutcome.FatalError("Некорректный уровень войск: $tier")
        }

        // Building art varies with civilization, age and city appearance. Instead of
        // relying on four brittle building screenshots, scan safe points in the city,
        // then accept only a panel that exposes the known troop-training action.
        val scanPoints = listOf(
            520f to 220f, 860f to 220f, 1200f to 220f, 1540f to 220f, 1880f to 220f,
            520f to 440f, 860f to 440f, 1200f to 440f, 1540f to 440f, 1880f to 440f,
            520f to 660f, 860f to 660f, 1200f to 660f, 1540f to 660f, 1880f to 660f
        )

        for ((x, y) in scanPoints) {
            if (!a11y.humanTap(x, y)) continue
            delay(450L)

            val panelFrame = capture.captureSingleFrame() ?: continue
            val trainingAction = try {
                val header = vision.readTextInRoi(panelFrame, ROI_TRAINING_HEADER)
                val isHospital = header.contains("Госпиталь", ignoreCase = true) ||
                    header.contains("Лечение", ignoreCase = true)
                if (isHospital) null
                else vision.findTemplate(panelFrame, "btn_open_training", 0.80)
            } finally {
                panelFrame.recycle()
            }

            if (trainingAction == null || !trainingAction.found) {
                a11y.pressBack()
                delay(180L)
                continue
            }

            if (!a11y.humanTap(trainingAction.centerX, trainingAction.centerY)) {
                a11y.pressBack()
                continue
            }
            delay(700L)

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

            val tierFrame = capture.captureSingleFrame()
                ?: return TaskOutcome.RetryLater(60_000L, "Нет кадра выбора уровня войск")
            val tierAvailable = try {
                isTroopTierAvailable(tierFrame, tier)
            } finally {
                tierFrame.recycle()
            }
            if (!tierAvailable) {
                return TaskOutcome.RetryLater(
                    180_000L,
                    "Уровень ${config.troopTier.label} не распознан как доступный; обучение не запускалось"
                )
            }

            // The tier row is fixed in the training window: five choices from left to
            // right. This avoids using civilization-specific troop portrait templates.
            val tierX = 1185f + (tier - 1) * 150f
            if (!a11y.humanTap(tierX, 260f)) {
                return TaskOutcome.RetryLater(60_000L, "Не удалось выбрать уровень войск")
            }
            delay(400L)

            val confirmFrame = capture.captureSingleFrame()
                ?: return TaskOutcome.RetryLater(60_000L, "Нет кадра кнопки «Обучить»")
            val startTrain = try {
                // Restrict the search to the blue lower-right «Обучить» button.
                // The orange «Мгновенно» gem button is outside this region and is
                // never clicked. Training timers are intentionally ignored.
                vision.findTemplate(
                    confirmFrame,
                    "btn_train_confirm",
                    0.82,
                    Rect(1500, 770, 1900, 970)
                )
            } finally {
                confirmFrame.recycle()
            }
            if (!startTrain.found) {
                return TaskOutcome.RetryLater(120_000L, "Синяя кнопка «Обучить» не найдена")
            }
            if (!a11y.humanTap(startTrain.centerX, startTrain.centerY)) {
                return TaskOutcome.RetryLater(60_000L, "Не удалось нажать «Обучить»")
            }

            delay(650L)
            onLog("Запущено обучение (${config.troopTier.label}); ускорения не использовались")
            return TaskOutcome.Success
        }

        return TaskOutcome.RetryLater(
            180_000L,
            "Не найдено здание с подтверждённой кнопкой обучения на текущем экране города"
        )
    }

    private fun isTroopTierAvailable(frame: Bitmap, tierIndex: Int): Boolean {
        if (tierIndex !in 1..5) return false
        val sx = frame.width / 2400f
        val sy = frame.height / 1080f
        val centerX = ((1185f + (tierIndex - 1) * 150f) * sx).toInt()
        val centerY = (245f * sy).toInt()
        var saturationTotal = 0.0
        var count = 0
        val hsv = FloatArray(3)

        for (dy in -12..12 step 2) {
            for (dx in -12..12 step 2) {
                val x = (centerX + dx).coerceIn(0, frame.width - 1)
                val y = (centerY + dy).coerceIn(0, frame.height - 1)
                android.graphics.Color.colorToHSV(frame.getPixel(x, y), hsv)
                saturationTotal += hsv[1].toDouble()
                count++
            }
        }
        return count > 0 && saturationTotal / count >= 0.16
    }

    private suspend fun runResourceGathering(config: AccountConfig, onLog: (String) -> Unit): TaskOutcome {
        val a11y = BotAccessibilityService.getInstance() ?: return TaskOutcome.FatalError("Нет Accessibility")
        ensureOnWorldMap(a11y)

        val mapFrame = capture.captureSingleFrame() ?: return TaskOutcome.RetryLater(60_000L, "Нет кадра карты")
        val hasFreeMarch = try {
            val marchText = vision.readTextInRoi(mapFrame, ROI_MARCH_COUNTER, digitsOnly = true)
            parseHasFreeMarch(marchText)
        } finally {
            mapFrame.recycle()
        }

        if (hasFreeMarch == null) {
            onLog("Не удалось прочитать счётчик маршей — фарм не запускаю")
            return TaskOutcome.RetryLater(60_000L, "Не удалось распознать количество маршей")
        }
        if (!hasFreeMarch) {
            onLog("Все марши заняты — пропуск фарма")
            return TaskOutcome.RetryLater(120_000L, "Марши заполнены")
        }

        a11y.humanTap(140f, 790f)
        delay(750L)

        for (resType in config.resourcePriority) {
            val searchFrame = capture.captureSingleFrame() ?: break
            val resMatch = try {
                vision.findTemplate(searchFrame, resType.templateKey, 0.78)
            } finally {
                searchFrame.recycle()
            }
            if (!resMatch.found) continue

            a11y.humanTap(resMatch.centerX, resMatch.centerY)
            delay(350L)

            val findBtnFrame = capture.captureSingleFrame() ?: continue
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

            if (!searchClicked) continue
            delay(1300L)

            a11y.humanTap(1200f, 540f)
            delay(700L)

            val tileFrame = capture.captureSingleFrame() ?: continue
            val gatherBtn = try {
                // The same localized "Сбор" action is used for every resource node.
                // OCR is more reliable here than maintaining four near-identical button images.
                if (vision.hasText(tileFrame, ROI_GATHER_BTN, "Сбор")) {
                    MatchResult(true, 1620f, 725f, 0.9)
                } else null
            } finally {
                tileFrame.recycle()
            }

            if (gatherBtn == null) {
                a11y.humanTap(1200f, 200f)
                delay(400L)
                continue
            }

            a11y.humanTap(gatherBtn.centerX, gatherBtn.centerY)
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
                val marchRoi = Rect(1450, 870, 1850, 1010)
                if (vision.hasText(marchFrame, marchRoi, "НА МАРШ")) {
                    if (!a11y.humanTap(1630f, 950f)) {
                        return TaskOutcome.RetryLater(60_000L, "Не удалось нажать «На марш»")
                    }
                    onLog("Отправлен сбор: ${resType.ruLabel} (ур.${config.targetTileLevel})")
                    return TaskOutcome.Success
                }
                a11y.pressBack()
                return TaskOutcome.RetryLater(60_000L, "Кнопка «На марш» не найдена")
            } finally {
                marchFrame.recycle()
            }
        }

        return TaskOutcome.RetryLater(90_000L, "Не найдена свободная плитка")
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
        // Open the building action panel using the same relative control used by the
        // supplied city screenshot, then capture a fresh frame before inspecting it.
        if (!a11y.humanTap(academy.centerX + 90f, academy.centerY - 40f)) {
            return TaskOutcome.RetryLater(60_000L, "Не удалось открыть окно Академии")
        }
        delay(900L)

        val academyFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Нет окна Академии")
        val selectedTab = try {
            val titleFound = vision.hasText(academyFrame, ROI_ACADEMY_TITLE, "Академия") ||
                vision.findTemplate(academyFrame, "tab_economy", 0.75).found ||
                vision.findTemplate(academyFrame, "tab_military", 0.75).found
            if (!titleFound) {
                return TaskOutcome.LostState("Не открылось окно Академии")
            }
            val tabKey = if (config.academyBranch == AcademyBranch.ECONOMIC) {
                "tab_economy"
            } else {
                "tab_military"
            }
            vision.findTemplate(academyFrame, tabKey, 0.78)
        } finally {
            academyFrame.recycle()
        }

        if (!selectedTab.found) {
            return TaskOutcome.RetryLater(120_000L, "Не найдена вкладка выбранной ветки Академии")
        }
        if (!a11y.humanTap(selectedTab.centerX, selectedTab.centerY)) {
            return TaskOutcome.RetryLater(60_000L, "Не удалось выбрать ветку Академии")
        }
        delay(600L)

        val statusFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Нет кадра состояния Академии")
        val isBusy = try {
            vision.findTemplate(statusFrame, "icon_research_in_progress", 0.80).found
        } finally {
            statusFrame.recycle()
        }
        if (isBusy) {
            a11y.pressBack()
            onLog("Академия уже изучает технологию")
            return TaskOutcome.Success
        }

        // Technology cards differ across branches and account progress. Probe the
        // visible node positions and accept only a node whose details expose the
        // actual blue «ИЗУЧИТЬ» action. This avoids a brittle one-technology template.
        val nodeXs = listOf(520f, 900f, 1350f, 1780f, 2110f)
        val nodeYs = listOf(360f, 610f, 860f)
        var startBtn: MatchResult? = null

        scan@ for (nodeY in nodeYs) {
            for (nodeX in nodeXs) {
                if (!a11y.humanTap(nodeX, nodeY)) continue
                delay(350L)
                val detailFrame = capture.captureSingleFrame() ?: continue
                val candidate = try {
                    vision.findTemplate(
                        detailFrame,
                        "btn_research_start",
                        0.80,
                        Rect(1450, 680, 2150, 1030)
                    )
                } finally {
                    detailFrame.recycle()
                }
                if (candidate.found) {
                    startBtn = candidate
                    break@scan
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
            vision.findTemplate(verifyFrame, "icon_research_in_progress", 0.78).found ||
                vision.hasText(verifyFrame, ROI_ACADEMY_TITLE, "Осталось")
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

        a11y.humanTap(camp.centerX, camp.centerY)
        delay(650L)
        a11y.humanTap(camp.centerX + 80f, camp.centerY - 30f)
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

        a11y.humanTap(985f, 407f)
        delay(350L)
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
        a11y.humanTap(slotX, 420f)
        delay(700L)

        val confirmFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(60_000L, "Нет окна подтверждения входа")
        try {
            val confirmTitle = vision.readTextInRoi(confirmFrame, Rect(850, 145, 1550, 260))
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
        val levelStr = vision.readTextInRoi(frame, Rect(740, 770, 860, 845), digitsOnly = true)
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

    private fun parseHasFreeMarch(text: String): Boolean? {
        val normalized = text.replace(" ", "").replace("|", "/")
        val parts = normalized.split("/")
        if (parts.size != 2) return null
        val used = parts[0].filter(Char::isDigit).toIntOrNull() ?: return null
        val max = parts[1].filter(Char::isDigit).toIntOrNull() ?: return null
        if (max <= 0 || used < 0 || used > max) return null
        return used < max
    }
}
