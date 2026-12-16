package com.rokbot.automation.modules

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import com.rokbot.automation.core.guard.PopupWatchdog
import com.rokbot.automation.core.input.BotAccessibilityService
import com.rokbot.automation.core.model.*
import com.rokbot.automation.core.vision.MatchResult
import com.rokbot.automation.core.vision.GemFieldAnalyzer
import com.rokbot.automation.core.vision.GemNextStep
import com.rokbot.automation.core.vision.ScreenCaptureManager
import com.rokbot.automation.core.vision.VisionEngine
import kotlinx.coroutines.delay

class GameModuleExecutor(
    private val capture: ScreenCaptureManager,
    private val vision: VisionEngine,
    private val watchdog: PopupWatchdog
) {
    private data class DispatchedGemSpot(
        val x: Float,
        val y: Float,
        val label: String,
        val elapsedMs: Long
    )

    private val recentlyDispatchedGems = mutableListOf<DispatchedGemSpot>()
    private var wideMapScaleRequested = false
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
            ModuleType.RESOURCE_GATHERING -> observeGemField(rokPackage, config, onLog)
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
                delay(250L)
                continue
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

    /**
     * Live observation-only stage for the supplied gem model.
     *
     * No tap, swipe, back action, or troop dispatch is performed here. We first
     * validate live detections and the user's march-state report on-device;
     * gem interactions will be enabled only after the gather-card class is
     * verified against a real in-game screenshot.
     */
    /**
     * Analyze the live map and, only with explicit opt-in, perform one guarded
     * gem dispatch. The "sbor" YOLO class is intentionally not a prerequisite:
     * the action labels are located by OCR word boxes after the gem card opens.
     */
    /**
     * Observe the current map, sweep the configured route when no gem is visible,
     * and dispatch only after the map, target and march state are verified.
     */
    private suspend fun observeGemField(
        rokPackage: String,
        config: AccountConfig,
        onLog: (String) -> Unit
    ): TaskOutcome {
        val a11y = BotAccessibilityService.getInstance()
            ?: return TaskOutcome.RetryLater(15_000L, "Ожидание AccessibilityService")
        if (a11y.refreshActivePackage() != rokPackage) {
            return TaskOutcome.RetryLater(15_000L, "Rise of Kingdoms не на переднем плане")
        }

        val frame = capture.captureSingleFrame()
            ?: return TaskOutcome.RetryLater(10_000L, "Не удалось получить кадр экрана")
        return try {
            val snapshot = GemFieldAnalyzer.analyze(
                vision.detectObjects(frame, confidenceThreshold = 0.25f)
            )
            val marches = snapshot.marches
            onLog(
                "YOLO: гемы ${snapshot.gemCount} (Gem-z-out ${snapshot.distantGems.size}, " +
                    "Gem-zoom ${snapshot.zoomedGems.size}); сбор ${marches.farming}, " +
                    "в пути ${marches.marching}, свободны ${marches.idle}, " +
                    "возвращаются ${marches.returning}, атака ${marches.attacking}"
            )
            onLog(
                "Доступно для переназначения: ${marches.availableForReassignment}; " +
                    "лимит гемомаршей ${config.maxGemGatherMarches}/${config.totalMarchSlots}"
            )

            if (!config.enableGemDispatch) {
                return TaskOutcome.RetryLater(
                    15_000L,
                    "Режим наблюдения: автоматические действия и свайпы выключены"
                )
            }

            // Resume an open resource card left by an earlier OCR retry.
            if (snapshot.cityButtonCount == 0) {
                val titleText = vision.readTextInRoi(frame, Rect(650, 120, 1500, 370))
                val titleNormalized = titleText.lowercase()
                    .replace(Regex("""[^\p{L}\p{N}]"""), "")
                val gemCardOpen = titleNormalized.contains("залеж") ||
                    titleNormalized.contains("самоцвет")
                if (gemCardOpen) {
                    onLog("Обнаружена открытая карточка залежи; продолжаю прерванный сбор")
                    val gatherLabel = tapGatherButton(a11y, onLog)
                        ?: return TaskOutcome.RetryLater(
                            1_500L,
                            "Карточка залежи остаётся открытой; повторю OCR без выхода из игры"
                        )
                    onLog("Нажата кнопка «$gatherLabel» после восстановления карточки")
                    val resumePlan = GemFieldAnalyzer.plan(
                        snapshot,
                        config.totalMarchSlots,
                        config.maxGemGatherMarches,
                        resourceCardOpen = true
                    )
                    onLog("Продолжаю отправку отряда: ${resumePlan.nextStep.title}")
                    return continueAfterGather(
                        a11y = a11y,
                        snapshot = snapshot,
                        plan = resumePlan,
                        onLog = onLog,
                        targetSpot = null
                    )
                }
                return TaskOutcome.RetryLater(1_500L, "Ожидаю мировую карту или открытую карточку залежи")
            }

            val plan = GemFieldAnalyzer.plan(snapshot, config.totalMarchSlots, config.maxGemGatherMarches)
            onLog("Следующий шаг: ${plan.nextStep.title}")
            when (plan.nextStep) {
                GemNextStep.SCAN_NEXT_AREA -> scanConfiguredGemRoute(a11y, rokPackage, config, onLog)
                GemNextStep.USE_EXISTING_MARCH,
                GemNextStep.CREATE_NEW_MARCH -> dispatchGemFromFrame(a11y, frame, snapshot, plan, onLog)
                else -> TaskOutcome.RetryLater(15_000L, plan.nextStep.title)
            }
        } catch (e: Exception) {
            onLog("Ошибка гемосбора: ${e.message ?: e.javaClass.simpleName}")
            TaskOutcome.FatalError("Безопасная остановка после ошибки: ${e.message ?: "unknown"}")
        } finally {
            frame.recycle()
        }
    }

    /**
     * Performs a configured sequence of directional swipes. Every swipe is
     * followed by a settle delay and a new YOLO frame; a found gem interrupts
     * the route immediately and enters the dispatch routine.
     */
    private suspend fun scanConfiguredGemRoute(
        a11y: BotAccessibilityService,
        rokPackage: String,
        config: AccountConfig,
        onLog: (String) -> Unit
    ): TaskOutcome {
        val route = config.gemScanSequence.take(8).ifEmpty {
            AccountConfig(config.accountId).gemScanSequence
        }
        val pauseMs = config.gemScanPauseMs.coerceIn(500L, 5_000L)
        val maxSwipesPerPass = 32
        var completedSwipes = 0
        onLog("Маршрут сканирования: ${route.size} шагов; пауза ${pauseMs} мс")

        // One modest zoom-out only when no gem is currently visible.
        // If Gem-zoom is already on screen, the dispatch path taps it directly.
        if (!wideMapScaleRequested) {
            onLog("Первичная настройка масштаба: один умеренный жест отдаления")
            if (!a11y.humanPinchZoomOut()) {
                return TaskOutcome.FatalError("Не удалось отдалить карту перед сканированием")
            }
            delay(450L)
            val scaleFrame = capture.captureSingleFrame()
                ?: return TaskOutcome.RetryLater(2_000L, "Не удалось проверить масштаб карты")
            val scaleSnapshot = try {
                GemFieldAnalyzer.analyze(
                    vision.detectObjects(scaleFrame, confidenceThreshold = 0.25f)
                )
            } finally {
                scaleFrame.recycle()
            }
            if (scaleSnapshot.cityButtonCount == 0) {
                return TaskOutcome.RetryLater(2_000L, "После отдаления не подтверждена мировая карта")
            }
            wideMapScaleRequested = true
            onLog(
                "Масштаб после начального жеста: Gem-z-out ${scaleSnapshot.distantGems.size}, " +
                    "Gem-zoom ${scaleSnapshot.zoomedGems.size}"
            )
        }

        for ((stepIndex, step) in route.withIndex()) {
            for (swipeIndex in 0 until step.count.coerceIn(1, 10)) {
                if (completedSwipes >= maxSwipesPerPass) break
                if (a11y.refreshActivePackage() != rokPackage) {
                    return TaskOutcome.RetryLater(15_000L, "Игра потеряла фокус; сканирование остановлено")
                }

                val direction = step.direction
                onLog(
                    "Свайп ${completedSwipes + 1}/${maxSwipesPerPass}: ${direction.title}; " +
                        "шаг маршрута ${stepIndex + 1}/${route.size}"
                )
                if (!a11y.humanSwipe(
                        direction.startX,
                        direction.startY,
                        direction.endX,
                        direction.endY
                    )
                ) {
                    return TaskOutcome.FatalError("Не удалось выполнить свайп карты")
                }
                completedSwipes++
                delay(pauseMs)

                val scanFrame = capture.captureSingleFrame()
                    ?: return TaskOutcome.RetryLater(8_000L, "После свайпа не удалось получить кадр")
                try {
                    val nextSnapshot = GemFieldAnalyzer.analyze(
                        vision.detectObjects(scanFrame, confidenceThreshold = 0.25f)
                    )
                    onLog(
                        "Проверена область: Gem-z-out ${nextSnapshot.distantGems.size}, " +
                            "Gem-zoom ${nextSnapshot.zoomedGems.size}"
                    )

                    if (nextSnapshot.cityButtonCount == 0) {
                        return TaskOutcome.RetryLater(
                            15_000L,
                            "Мировая карта не подтверждена кнопкой «В город»; свайпы остановлены"
                        )
                    }

                    if (nextSnapshot.gemCount > 0) {
                        val nextPlan = GemFieldAnalyzer.plan(
                            nextSnapshot,
                            config.totalMarchSlots,
                            config.maxGemGatherMarches
                        )
                        onLog("Залежь найдена; маршрут прерван для обработки цели")
                        return when (nextPlan.nextStep) {
                            GemNextStep.USE_EXISTING_MARCH,
                            GemNextStep.CREATE_NEW_MARCH ->
                                dispatchGemFromFrame(a11y, scanFrame, nextSnapshot, nextPlan, onLog)
                            else -> TaskOutcome.RetryLater(15_000L, nextPlan.nextStep.title)
                        }
                    }
                } finally {
                    scanFrame.recycle()
                }
            }
            if (completedSwipes >= maxSwipesPerPass) break
        }

        return TaskOutcome.RetryLater(
            1_000L,
            "Проход завершён: $completedSwipes свайпов, гемы не найдены; начинаю следующий проход"
        )
    }

    private suspend fun dispatchGemFromFrame(
        a11y: BotAccessibilityService,
        frame: Bitmap,
        snapshot: com.rokbot.automation.core.vision.GemFieldSnapshot,
        plan: com.rokbot.automation.core.vision.GemDispatchPlan,
        onLog: (String) -> Unit
    ): TaskOutcome {
        val now = SystemClock.elapsedRealtime()
        recentlyDispatchedGems.removeAll { now - it.elapsedMs > 60L * 60L * 1000L }

        // A distant icon has priority. It must first transition to a close Gem-zoom
        // detection before the resource card can be opened.
        // Prefer Gem-zoom when the map is already close. Otherwise pick one
        // distant marker and transition through its close-scale counterpart.
        val visibleTargets = if (snapshot.zoomedGems.isNotEmpty()) {
            snapshot.zoomedGems
        } else {
            snapshot.distantGems
        }
        val freshTargets = visibleTargets.filterNot { detection ->
            val x = detection.bounds.centerX() / frame.width * 2400f
            val y = detection.bounds.centerY() / frame.height * 1080f
            // Keep this radius small: deposits can be close together. The old
            // 90px screen-coordinate exclusion could hide neighbouring gems.
            recentlyDispatchedGems.any { sent ->
                sent.label.equals(detection.label, ignoreCase = true) &&
                    kotlin.math.hypot((sent.x - x).toDouble(), (sent.y - y).toDouble()) < 28.0
            }
        }
        onLog("Кандидатов на экране: ${visibleTargets.size}; новых: ${freshTargets.size}")
        val target = freshTargets.maxByOrNull { it.confidence }
            ?: return TaskOutcome.RetryLater(
                1_500L,
                "Все видимые цели недавно обработаны; повторно проверю экран, не останавливая бота"
            )

        val targetX = target.bounds.centerX() / frame.width * 2400f
        val targetY = target.bounds.centerY() / frame.height * 1080f
        onLog("Выбрана залежь ${target.label}, уверенность ${"%.2f".format(java.util.Locale.US, target.confidence)}")
        if (!a11y.humanTap(targetX, targetY)) {
            return TaskOutcome.FatalError("Не удалось нажать на значок залежи")
        }

        var dispatchGemX = targetX
        var dispatchGemY = targetY
        if (target.label.equals("gem-z-out", ignoreCase = true)) {
            onLog("Нажат Gem-z-out; ищу Gem-zoom после перехода камеры")
            var closePoint: Pair<Float, Float>? = null
            for (attempt in 0..1) {
                delay(if (attempt == 0) 550L else 400L)
                val closeFrame = capture.captureSingleFrame()
                    ?: return TaskOutcome.RetryLater(1_500L, "Не удалось получить кадр приближённой карты")
                try {
                    val closeGem = GemFieldAnalyzer.analyze(
                        vision.detectObjects(closeFrame, confidenceThreshold = 0.25f)
                    ).zoomedGems.minByOrNull { candidate ->
                        val x = candidate.bounds.centerX() / closeFrame.width * 2400f
                        val y = candidate.bounds.centerY() / closeFrame.height * 1080f
                        kotlin.math.hypot((x - 1200f).toDouble(), (y - 540f).toDouble())
                    }
                    if (closeGem != null) {
                        closePoint = (
                            closeGem.bounds.centerX() / closeFrame.width * 2400f
                        ) to (
                            closeGem.bounds.centerY() / closeFrame.height * 1080f
                        )
                        break
                    }
                } finally {
                    closeFrame.recycle()
                }
            }
            val point = closePoint ?: return TaskOutcome.RetryLater(
                1_500L,
                "После Gem-z-out пока не найден Gem-zoom; повторю поиск без остановки бота"
            )
            dispatchGemX = point.first
            dispatchGemY = point.second
            if (!a11y.humanTap(dispatchGemX, dispatchGemY)) {
                return TaskOutcome.RetryLater(1_500L, "Не удалось нажать на Gem-zoom; повторю попытку")
            }
        } else {
            onLog("Gem-zoom уже виден: нажимаю ближнюю залежь напрямую, без дополнительного приближения")
        }

        delay(420L)
        val gatherLabel = tapGatherButton(a11y, onLog)
        if (gatherLabel == null) {
            // Never send GLOBAL_ACTION_BACK here: on the world map the game
            // interprets it as an exit request. Leave the resource card open;
            // the next retry will inspect the same card again.
            return TaskOutcome.RetryLater(
                1_500L,
                "Кнопка «СБОР» не подтверждена; оставил карточку открытой и повторю распознавание без «Назад»"
            )
        }
        onLog("Нажата кнопка «$gatherLabel»")
        return continueAfterGather(
            a11y = a11y,
            snapshot = snapshot,
            plan = plan,
            onLog = onLog,
            targetSpot = DispatchedGemSpot(
                x = targetX,
                y = targetY,
                label = target.label,
                elapsedMs = SystemClock.elapsedRealtime()
            )
        )
    }

    private suspend fun continueAfterGather(
        a11y: BotAccessibilityService,
        snapshot: com.rokbot.automation.core.vision.GemFieldSnapshot,
        plan: com.rokbot.automation.core.vision.GemDispatchPlan,
        onLog: (String) -> Unit,
        targetSpot: DispatchedGemSpot?
    ): TaskOutcome {
        delay(450L)

        when (plan.nextStep) {
            GemNextStep.USE_EXISTING_MARCH -> {
                val chooserFrame = capture.captureSingleFrame()
                    ?: return TaskOutcome.FatalError("Не удалось получить список существующих маршей")
                val marchChoice = try {
                    val candidates = vision.detectObjects(chooserFrame, confidenceThreshold = 0.25f)
                    val returningMarch = candidates
                        .filter { it.label.equals("mstt_returning", ignoreCase = true) }
                        .maxByOrNull { it.confidence }
                    returningMarch ?: candidates
                        .filter { it.label.equals("mstt_iddle", ignoreCase = true) }
                        .maxByOrNull { it.confidence }
                } finally {
                    chooserFrame.recycle()
                } ?: return TaskOutcome.FatalError(
                    "Не найден возвращающийся (коричневый значок) или свободный марш; случайный выбор запрещён"
                )

                val marchX = marchChoice.bounds.centerX() / chooserFrame.width * 2400f
                val marchY = marchChoice.bounds.centerY() / chooserFrame.height * 1080f
                if (!a11y.humanTap(marchX, marchY)) {
                    return TaskOutcome.FatalError("Не удалось выбрать возвращающийся/свободный марш")
                }
                delay(400L)
                val marchLabel = tapTextButton(
                    a11y,
                    labels = listOf("На марш"),
                    roiBase2400 = Rect(1200, 500, 2350, 1050)
                ) ?: return TaskOutcome.FatalError(
                    "После выбора существующего марша кнопка «На марш» не подтверждена OCR"
                )
                onLog("Выбран существующий марш ${marchChoice.label}; нажата «$marchLabel»")
            }
            GemNextStep.CREATE_NEW_MARCH -> {
                val newTroopsLabel = tapTextButton(
                    a11y,
                    labels = listOf("Новые войска"),
                    roiBase2400 = Rect(1740, 130, 2120, 300)
                ) ?: return TaskOutcome.FatalError("Не найдена карточка «Новые войска»")
                onLog("Открыто «$newTroopsLabel»; автоматический выбор игры остаётся без изменений")
                delay(500L)

                val troopFrame = capture.captureSingleFrame()
                    ?: return TaskOutcome.FatalError("Не удалось проверить окно «Новые войска»")
                val troopWindowConfirmed = try {
                    vision.findTextMatch(
                        screenshot = troopFrame,
                        expectedText = "Новые войска",
                        roiBase2400 = Rect(1000, 20, 1450, 120),
                        minWordConfidence = 45
                    ).found
                } finally {
                    troopFrame.recycle()
                }
                if (!troopWindowConfirmed) {
                    return TaskOutcome.FatalError("Заголовок окна «Новые войска» не подтверждён")
                }

                val marchLabel = tapTextButton(
                    a11y,
                    labels = listOf("На марш"),
                    roiBase2400 = Rect(1400, 860, 1860, 1030)
                ) ?: return TaskOutcome.FatalError(
                    "В нижней правой части окна «Новые войска» не найдена кнопка «На марш»"
                )
                onLog("Подтверждена отправка нового отряда: «$marchLabel»")
            }
            else -> return TaskOutcome.RetryLater(15_000L, plan.nextStep.title)
        }

        delay(850L)
        val verifyFrame = capture.captureSingleFrame()
            ?: return TaskOutcome.FatalError("После «На марш» не удалось проверить состояние")
        val after = try {
            GemFieldAnalyzer.analyze(
                vision.detectObjects(verifyFrame, confidenceThreshold = 0.25f)
            )
        } finally {
            verifyFrame.recycle()
        }

        val committedBefore = snapshot.marches.farming + snapshot.marches.marching
        val committedAfter = after.marches.farming + after.marches.marching
        if (after.cityButtonCount == 0 || committedAfter <= committedBefore) {
            return TaskOutcome.FatalError(
                "После «На марш» не подтверждено увеличение числа маршей в пути/на сборе"
            )
        }

        if (targetSpot != null) {
            recentlyDispatchedGems += targetSpot
            if (recentlyDispatchedGems.size > 40) recentlyDispatchedGems.removeAt(0)
        }

        onLog(
            "Отправка подтверждена: доступно ${after.marches.availableForReassignment}, " +
                "идут ${after.marches.marching}, собирают ${after.marches.farming}"
        )

        // Pinch inward to zoom the world map back out for the next Gem-z-out sweep.
        if (!a11y.humanPinchZoomOut()) {
            onLog("Предупреждение: отряд отправлен, но жест отдаления карты не выполнился")
            return TaskOutcome.Success
        }
        wideMapScaleRequested = true
        delay(450L)
        var zoomCheckCompleted = false
        for (attempt in 0..1) {
            val zoomCheckFrame = capture.captureSingleFrame() ?: break
            val zoomCheck = try {
                GemFieldAnalyzer.analyze(
                    vision.detectObjects(zoomCheckFrame, confidenceThreshold = 0.25f)
                )
            } finally {
                zoomCheckFrame.recycle()
            }
            if (zoomCheck.cityButtonCount == 0) {
                return TaskOutcome.FatalError(
                    "Отряд отправлен, но после отдаления не подтверждена мировая карта"
                )
            }
            onLog(
                "Масштаб после отправки: Gem-z-out ${zoomCheck.distantGems.size}, " +
                    "Gem-zoom ${zoomCheck.zoomedGems.size}"
            )
            if (zoomCheck.distantGems.isNotEmpty() || zoomCheck.zoomedGems.isEmpty()) {
                zoomCheckCompleted = true
                break
            }
            if (attempt == 0) {
                onLog("Карта всё ещё показывает Gem-zoom; выполняю ещё один жест отдаления")
                if (!a11y.humanPinchZoomOut()) break
                delay(450L)
            }
        }
        if (!zoomCheckCompleted) {
            onLog("Предупреждение: дальний масштаб не удалось однозначно подтвердить, но отправка марша уже завершена")
        }

        onLog("Цикл гемосбора завершён; следующий проход начнётся с дальнего масштаба")
        return TaskOutcome.Success
    }

    /**
     * Verify the blue gather-button label in a tight crop, then tap its known
     * center. The text-only OCR path is a fallback for hOCR word-box failures.
     */
    private suspend fun tapGatherButton(
        a11y: BotAccessibilityService,
        onLog: (String) -> Unit
    ): String? {
        // The resource card can take a moment to animate in. Retry OCR on fresh
        // frames rather than using Android/game Back, which can open the exit prompt.
        repeat(3) { attempt ->
            val screen = capture.captureSingleFrame() ?: return null
            try {
                val buttonRoi = Rect(700, 440, 1320, 760)
                val buttonText = vision.readTextInRoi(screen, buttonRoi)
                val buttonNormalized = buttonText.lowercase()
                    .replace(Regex("""[^\p{L}\p{N}]"""), "")
                onLog(
                    "OCR «СБОР» (${attempt + 1}/3): " +
                        buttonText.take(48).ifBlank { "(пусто)" }
                )

                // Wider title crop tolerates a small camera offset and OCR layout differences.
                val titleRoi = Rect(650, 120, 1500, 370)
                val titleText = vision.readTextInRoi(screen, titleRoi)
                val titleNormalized = titleText.lowercase()
                    .replace(Regex("""[^\p{L}\p{N}]"""), "")
                val titleConfirmed =
                    titleNormalized.contains("залеж") ||
                    titleNormalized.contains("самоцвет") ||
                    vision.findTextMatch(
                        screenshot = screen,
                        expectedText = "Залежи",
                        roiBase2400 = titleRoi,
                        minWordConfidence = 25
                    ).found

                val buttonConfirmed = buttonNormalized.contains("сбор") ||
                    vision.findTextMatch(
                        screenshot = screen,
                        expectedText = "Сбор",
                        roiBase2400 = buttonRoi,
                        minWordConfidence = 25
                    ).found

                if (buttonConfirmed || titleConfirmed) {
                    onLog(
                        if (buttonConfirmed) "Кнопка «СБОР» подтверждена OCR"
                        else "Карточка залежи подтверждена по заголовку; использую известное положение кнопки"
                    )
                    // Center of the blue button in the supplied 1536x691 frame.
                    return if (a11y.humanTap(990f, 605f)) "СБОР" else null
                }
            } finally {
                screen.recycle()
            }
            if (attempt < 2) delay(350L)
        }
        return null
    }

    /**
     * Finds a Russian UI label through Tesseract hOCR bounds and taps its center.
     * A missing label is a hard stop for the current dispatch, never a guessed tap.
     */
    private suspend fun tapTextButton(
        a11y: BotAccessibilityService,
        labels: List<String>,
        roiBase2400: Rect? = null
    ): String? {
        val screen = capture.captureSingleFrame() ?: return null
        return try {
            for (label in labels) {
                val match = vision.findTextMatch(
                    screenshot = screen,
                    expectedText = label,
                    roiBase2400 = roiBase2400,
                    minWordConfidence = 45
                )
                if (match.found && match.confidence >= 0.45) {
                    return if (a11y.humanTap(match.centerX, match.centerY)) label else null
                }
            }
            null
        } finally {
            screen.recycle()
        }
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
            // The debug crosshair can obscure this label, so identify the
            // toggle from its left/right track brightness instead of OCR.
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
