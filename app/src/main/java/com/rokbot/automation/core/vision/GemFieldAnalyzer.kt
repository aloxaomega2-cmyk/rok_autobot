package com.rokbot.automation.core.vision

/**
 * Stateless interpretation of a single YOLO frame.
 *
 * This layer deliberately does not perform taps or swipes. It converts verified
 * detector labels into a compact observation and a conservative next-step hint.
 */
data class MarchCounts(
    val attacking: Int = 0,
    val farming: Int = 0,
    val idle: Int = 0,
    val marching: Int = 0,
    val returning: Int = 0
) {
    val observedTotal: Int
        get() = attacking + farming + idle + marching + returning

    /** Marches committed to a gather cycle, including those still returning. */
    val gemGatherCommitted: Int
        get() = farming + marching + returning
}

data class GemFieldSnapshot(
    val distantGems: List<YoloDetection>,
    val zoomedGems: List<YoloDetection>,
    val marches: MarchCounts,
    val cityButtonCount: Int,
    val findButtonCount: Int,
    val gatherButtonCount: Int
) {
    val gemTargets: List<YoloDetection>
        get() = (distantGems + zoomedGems).sortedByDescending { it.confidence }

    val gemCount: Int
        get() = distantGems.size + zoomedGems.size
}

enum class GemNextStep(val title: String, val detail: String) {
    VERIFY_WORLD_MAP(
        "Проверить мировую карту",
        "Кнопка «В город» не обнаружена; никаких игровых действий выполнять нельзя."
    ),
    SCAN_NEXT_AREA(
        "Искать залежи в следующей области",
        "В текущем кадре нет обнаруженных гемов."
    ),
    WAIT_FOR_RETURN(
        "Дождаться возвращения марша",
        "Все доступные слоты заняты; возвращающийся отряд ещё не стал свободным."
    ),
    WAIT_FOR_MARCH_LIMIT(
        "Достигнут лимит гемомаршей",
        "Лимит одновременно занятых сбором, движением к цели и возвращением маршей достигнут."
    ),
    WAIT_FOR_FREE_MARCH(
        "Ждать свободный марш",
        "Свободного марша нет, а доступных слотов для нового похода не осталось."
    ),
    USE_EXISTING_MARCH(
        "Использовать существующий свободный марш",
        "После нажатия «Сбор» нужно выбрать уже существующий свободный отряд и нажать «На марш»."
    ),
    CREATE_NEW_MARCH(
        "Создать новый марш",
        "После нажатия «Сбор» нужно открыть «Новые войска», затем нажать «На марш» в окне выбора войск."
    )
}

data class GemDispatchPlan(
    val nextStep: GemNextStep,
    val actions: List<String>
)
object GemFieldAnalyzer {
    private const val LABEL_DISTANT_GEM = "gem-z-out"
    private const val LABEL_ZOOMED_GEM = "gem-zoom"
    private const val LABEL_CITY_BUTTON = "city-btn"
    private const val LABEL_FIND_BUTTON = "find-btn"
    private const val LABEL_GATHER_BUTTON = "sbor"

    fun analyze(detections: List<YoloDetection>): GemFieldSnapshot {
        val counts = MarchCounts(
            attacking = detections.count { it.label.equals("mstt_attacking", ignoreCase = true) },
            farming = detections.count { it.label.equals("mstt_farming", ignoreCase = true) },
            idle = detections.count { it.label.equals("mstt_iddle", ignoreCase = true) },
            marching = detections.count { it.label.equals("mstt_marching", ignoreCase = true) },
            returning = detections.count { it.label.equals("mstt_returning", ignoreCase = true) }
        )

        return GemFieldSnapshot(
            distantGems = detections.filter { it.label.equals(LABEL_DISTANT_GEM, ignoreCase = true) },
            zoomedGems = detections.filter { it.label.equals(LABEL_ZOOMED_GEM, ignoreCase = true) },
            marches = counts,
            cityButtonCount = detections.count { it.label.equals(LABEL_CITY_BUTTON, ignoreCase = true) },
            findButtonCount = detections.count { it.label.equals(LABEL_FIND_BUTTON, ignoreCase = true) },
            gatherButtonCount = detections.count { it.label.equals(LABEL_GATHER_BUTTON, ignoreCase = true) }
        )
    }

    /**
     * Produces a recommendation only. The caller must separately validate the
     * screen and the gather card before any interaction is enabled.
     */
    fun plan(
        snapshot: GemFieldSnapshot,
        totalMarchSlots: Int,
        maxGemGatherMarches: Int
    ): GemDispatchPlan {
        val step = when {
            snapshot.cityButtonCount == 0 -> GemNextStep.VERIFY_WORLD_MAP
            snapshot.gemCount == 0 -> GemNextStep.SCAN_NEXT_AREA
            snapshot.marches.gemGatherCommitted >= maxGemGatherMarches.coerceIn(1, 7) ->
                GemNextStep.WAIT_FOR_MARCH_LIMIT
            snapshot.marches.idle > 0 -> GemNextStep.USE_EXISTING_MARCH
            snapshot.marches.observedTotal < totalMarchSlots.coerceIn(1, 7) ->
                GemNextStep.CREATE_NEW_MARCH
            snapshot.marches.returning > 0 -> GemNextStep.WAIT_FOR_RETURN
            else -> GemNextStep.WAIT_FOR_FREE_MARCH
        }

        val actions = when (step) {
            GemNextStep.USE_EXISTING_MARCH -> listOf(
                "Открыть карточку найденной залежи",
                "Нажать кнопку «Сбор»",
                "Выбрать существующий свободный марш",
                "Нажать «На марш»",
                "Проверить, что состояние марша изменилось"
            )
            GemNextStep.CREATE_NEW_MARCH -> listOf(
                "Открыть карточку найденной залежи",
                "Нажать кнопку «Сбор»",
                "Нажать «Новые войска»",
                "Не менять автоматический выбор игры",
                "Нажать «На марш»",
                "Проверить, что состояние марша изменилось"
            )
            else -> listOf(step.detail)
        }
        return GemDispatchPlan(step, actions)
    }
}
