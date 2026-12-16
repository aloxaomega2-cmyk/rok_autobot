package com.rokbot.automation.core.model

enum class AccountId(val prefName: String, val displayName: String, val slotIndex: Int) {
    ACCOUNT_1("rok_account_1", "Аккаунт 1", 0),
    ACCOUNT_2("rok_account_2", "Аккаунт 2", 1);

    fun opposite(): AccountId = if (this == ACCOUNT_1) ACCOUNT_2 else ACCOUNT_1
}

enum class SessionMode(val title: String) {
    SHORT_ROUND("Короткая (Быстрый круг)"),
    LONG_24_7("Долгая (24/7 Фарм)")
}

enum class BotState(val label: String) {
    IDLE("Ожидание"),
    RUNNING("Активен"),
    PAUSED("Пауза"),
    COOLING_DOWN("Охлаждение"),
    RECOVERING("Восстановление"),
    STOPPED("Остановлен")
}

enum class ModuleType(val title: String, val defaultIntervalSec: Long, val priority: Int) {
    BUILDING("Строительство зданий", 600L, 90),
    TROOP_TRAINING("Обучение войск", 480L, 85),
    ACADEMY_RESEARCH("Академия (Технологии)", 900L, 80),
    RESOURCE_GATHERING("Гемосбор (проверка и наблюдение)", 15L, 100),
    FOG_EXPLORATION("Исследование тумана", 420L, 60),
    SWITCH_ACCOUNT("Смена аккаунта", 3600L, 10)
}

enum class ResourceType(val ruLabel: String, val templateKey: String) {
    FOOD("Еда", "res_food"),
    WOOD("Дерево", "res_wood"),
    STONE("Камень", "res_stone"),
    GOLD("Золото", "res_gold")
}

enum class AcademyBranch(val ruLabel: String) {
    ECONOMIC("Экономическая"),
    MILITARY("Военная")
}

enum class GemSwipeDirection(
    val title: String,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float
) {
    LEFT("Свайп влево", 1840f, 520f, 560f, 520f),
    RIGHT("Свайп вправо", 560f, 520f, 1840f, 520f),
    UP("Свайп вверх", 1200f, 850f, 1200f, 280f),
    DOWN("Свайп вниз", 1200f, 280f, 1200f, 850f)
}

data class GemScanStep(
    val direction: GemSwipeDirection,
    val count: Int = 2
)

data class AccountConfig(
    val accountId: AccountId,
    val enabledModules: Set<ModuleType> = setOf(
        ModuleType.RESOURCE_GATHERING
    ),
    val resourcePriority: List<ResourceType> = listOf(
        ResourceType.STONE,
        ResourceType.GOLD,
        ResourceType.WOOD,
        ResourceType.FOOD
    ),
    val targetTileLevel: Int = 6,
    /** Total march slots available on this account (used for monitoring/configuration). */
    val totalMarchSlots: Int = 5,
    /** Maximum marches to keep committed to gem gathering at once. */
    val maxGemGatherMarches: Int = 3,
    /** Explicit opt-in. False keeps the bot in read-only observation mode. */
    val enableGemDispatch: Boolean = false,
    /** Ordered map-swipe route. Each entry is executed count times before the next entry. */
    val gemScanSequence: List<GemScanStep> = listOf(
        GemScanStep(GemSwipeDirection.LEFT, 2),
        GemScanStep(GemSwipeDirection.DOWN, 1),
        GemScanStep(GemSwipeDirection.RIGHT, 2),
        GemScanStep(GemSwipeDirection.DOWN, 1)
    ),
    /** Pause after each map swipe before capturing and scanning the next frame. */
    val gemScanPauseMs: Long = 1600L,
    val academyBranch: AcademyBranch = AcademyBranch.ECONOMIC,
    val moduleIntervalsSec: Map<ModuleType, Long> = ModuleType.entries.associateWith { it.defaultIntervalSec }
)

data class GlobalBotSettings(
    val activeAccount: AccountId = AccountId.ACCOUNT_1,
    val sessionMode: SessionMode = SessionMode.LONG_24_7,
    val multiAccountEnabled: Boolean = false,
    val accountRotationMinutes: Int = 60,
    val maxTempCelsius: Float = 41.0f,
    val resumeTempCelsius: Float = 37.5f,
    val cyclePauseSec: Int = 15,
    val rokPackageName: String = "com.lilithgame.roc.gp"
)

data class ScheduledTask(
    val accountId: AccountId,
    val module: ModuleType,
    val nextRunElapsedMs: Long,
    val priority: Int,
    val retryCount: Int = 0
) : Comparable<ScheduledTask> {
    override fun compareTo(other: ScheduledTask): Int {
        val timeCmp = nextRunElapsedMs.compareTo(other.nextRunElapsedMs)
        return if (timeCmp != 0) timeCmp else other.priority.compareTo(this.priority)
    }
}

sealed class TaskOutcome {
    data object Success : TaskOutcome()
    data class RetryLater(val delayMs: Long, val reason: String) : TaskOutcome()
    data class LostState(val reason: String) : TaskOutcome()
    data class FatalError(val reason: String) : TaskOutcome()
}

data class LogEntry(
    val timestamp: String,
    val message: String,
    val isError: Boolean = false
)

data class BotStatusSnapshot(
    val state: BotState = BotState.IDLE,
    val activeAccount: AccountId = AccountId.ACCOUNT_1,
    val currentActionText: String = "Готов к запуску",
    val batteryTempC: Float = 0f,
    val thermalStatus: Int = 0,
    val isCoolingOverlayVisible: Boolean = false,
    val logs: List<LogEntry> = emptyList()
)
