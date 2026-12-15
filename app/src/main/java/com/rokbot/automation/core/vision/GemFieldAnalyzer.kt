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

enum class GemNextStep(val title: String) {
    VERIFY_WORLD_MAP("Проверить, что открыта мировая карта"),
    SCAN_NEXT_AREA("Гемов в кадре нет: просканировать следующую область"),
    WAIT_FOR_RETURN("Нет свободного марша: дождаться возвращения"),
    WAIT_FOR_MARCH_LIMIT("Достигнут лимит маршей на гемах"),
    WAIT_FOR_FREE_MARCH("Ждать свободный марш"),
    TARGET_GEM("Есть свободный марш и обнаружена залежь")
}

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
    fun recommend(snapshot: GemFieldSnapshot, maxGemGatherMarches: Int): GemNextStep {
        if (snapshot.cityButtonCount == 0) return GemNextStep.VERIFY_WORLD_MAP

        val limit = maxGemGatherMarches.coerceIn(1, 7)
        if (snapshot.marches.gemGatherCommitted >= limit) {
            return GemNextStep.WAIT_FOR_MARCH_LIMIT
        }

        if (snapshot.marches.idle == 0) {
            return if (snapshot.marches.returning > 0) {
                GemNextStep.WAIT_FOR_RETURN
            } else {
                GemNextStep.WAIT_FOR_FREE_MARCH
            }
        }

        if (snapshot.gemCount == 0) return GemNextStep.SCAN_NEXT_AREA
        return GemNextStep.TARGET_GEM
    }
}
