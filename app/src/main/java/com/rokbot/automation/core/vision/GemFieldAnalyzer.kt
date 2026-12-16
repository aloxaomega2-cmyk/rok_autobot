package com.rokbot.automation.core.vision

/**
 * Stateless interpretation of one YOLO frame and conservative gem-march planning.
 * A returning march is selectable for a new gathering task; it is not counted
 * against the active gem-gather limit.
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

    /** Marches currently committed to a target or actively gathering gems. */
    val gemGatherCommitted: Int
        get() = farming + marching

    /** Existing marches that may be reassigned immediately. */
    val availableForReassignment: Int
        get() = idle + returning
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
        "Кнопка «В город» не обнаружена; игровые действия и свайпы отменены."
    ),
    SCAN_NEXT_AREA(
        "Искать залежи в следующей области",
        "В текущем кадре нет обнаруженных гемов."
    ),
    WAIT_FOR_RETURN(
        "Дождаться освобождения марша",
        "Нет свободных или возвращающихся маршей, а новые слоты недоступны."
    ),
    WAIT_FOR_MARCH_LIMIT(
        "Достигнут лимит гемомаршей",
        "Лимит занятых сбором или движущихся к залежам маршей достигнут."
    ),
    WAIT_FOR_FREE_MARCH(
        "Ждать свободный марш",
        "Все доступные слоты заняты атакой или другими задачами."
    ),
    USE_EXISTING_MARCH(
        "Переназначить существующий марш",
        "Сначала выбирается возвращающийся марш (коричневый значок) или свободный; затем «На марш»."
    ),
    CREATE_NEW_MARCH(
        "Создать новый марш",
        "Открыть «Новые войска», сохранить автоматический выбор игры и нажать «На марш»."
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

    fun plan(
        snapshot: GemFieldSnapshot,
        totalMarchSlots: Int,
        maxGemGatherMarches: Int,
        resourceCardOpen: Boolean = false
    ): GemDispatchPlan {
        val totalSlots = totalMarchSlots.coerceIn(1, 7)
        val gatherLimit = maxGemGatherMarches.coerceIn(1, totalSlots)
        val marches = snapshot.marches
        val step = when {
            !resourceCardOpen && snapshot.cityButtonCount == 0 -> GemNextStep.VERIFY_WORLD_MAP
            !resourceCardOpen && snapshot.gemCount == 0 -> GemNextStep.SCAN_NEXT_AREA
            marches.gemGatherCommitted >= gatherLimit -> GemNextStep.WAIT_FOR_MARCH_LIMIT
            marches.availableForReassignment > 0 -> GemNextStep.USE_EXISTING_MARCH
            marches.observedTotal < totalSlots -> GemNextStep.CREATE_NEW_MARCH
            marches.attacking + marches.farming + marches.marching >= totalSlots ->
                GemNextStep.WAIT_FOR_FREE_MARCH
            else -> GemNextStep.WAIT_FOR_RETURN
        }

        val actions = when (step) {
            GemNextStep.USE_EXISTING_MARCH -> listOf(
                "Открыть карточку найденной залежи",
                "Нажать «Сбор»",
                "Выбрать возвращающийся марш (коричневый значок), затем свободный",
                "Нажать «На марш»",
                "Проверить новое состояние марша"
            )
            GemNextStep.CREATE_NEW_MARCH -> listOf(
                "Открыть карточку найденной залежи",
                "Нажать «Сбор»",
                "Нажать «Новые войска»",
                "Не менять автоматический выбор войск и командиров",
                "Нажать «На марш» в окне «Новые войска»",
                "Проверить новое состояние марша"
            )
            else -> listOf(step.detail)
        }
        return GemDispatchPlan(step, actions)
    }
}
