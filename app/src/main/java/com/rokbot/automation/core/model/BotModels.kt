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
    BASE_HELP("Базовая помощь и сбор", 180L, 100),
    BUILDING("Строительство зданий", 600L, 90),
    TROOP_TRAINING("Обучение войск", 480L, 85),
    ACADEMY_RESEARCH("Академия (Технологии)", 900L, 80),
    RESOURCE_GATHERING("Фарм на мировой карте", 300L, 75),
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

enum class TroopTier(val label: String, val tierIndex: Int) {
    T1("T1", 1),
    T2("T2", 2),
    T3("T3", 3),
    T4("T4", 4),
    T5("T5", 5)
}

data class AccountConfig(
    val accountId: AccountId,
    val enabledModules: Set<ModuleType> = setOf(
        ModuleType.BASE_HELP,
        ModuleType.BUILDING,
        ModuleType.TROOP_TRAINING,
        ModuleType.RESOURCE_GATHERING,
        ModuleType.ACADEMY_RESEARCH,
        ModuleType.FOG_EXPLORATION
    ),
    val resourcePriority: List<ResourceType> = listOf(
        ResourceType.STONE,
        ResourceType.GOLD,
        ResourceType.WOOD,
        ResourceType.FOOD
    ),
    val targetTileLevel: Int = 6,
    val academyBranch: AcademyBranch = AcademyBranch.ECONOMIC,
    val troopTier: TroopTier = TroopTier.T4,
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
