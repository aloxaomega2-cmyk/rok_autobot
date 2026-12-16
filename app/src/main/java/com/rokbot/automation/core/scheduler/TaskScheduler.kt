package com.rokbot.automation.core.scheduler

import android.os.SystemClock
import com.rokbot.automation.core.guard.PopupWatchdog
import com.rokbot.automation.core.guard.ThermalGuard
import com.rokbot.automation.core.guard.WatchdogResult
import com.rokbot.automation.core.model.*
import com.rokbot.automation.core.storage.ProfileRepository
import com.rokbot.automation.core.vision.ScreenCaptureManager
import com.rokbot.automation.modules.GameModuleExecutor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.PriorityQueue
import kotlin.random.Random

class TaskScheduler(
    private val repo: ProfileRepository,
    private val captureManager: ScreenCaptureManager,
    private val thermalGuard: ThermalGuard,
    private val watchdog: PopupWatchdog,
    private val executor: GameModuleExecutor,
    private val onToggleCoolingOverlay: (Boolean) -> Unit
) {
    private val singleThreadDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + singleThreadDispatcher)

    private val taskQueue = PriorityQueue<ScheduledTask>()
    private val _status = MutableStateFlow(BotStatusSnapshot())
    val status: StateFlow<BotStatusSnapshot> = _status.asStateFlow()

    private var workerJob: Job? = null
    @Volatile private var pausedByUser = false
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun start() {
        if (workerJob?.isActive == true) return
        pausedByUser = false
        val settings = repo.loadGlobalSettings()
        buildInitialQueue(settings)

        updateStatus(state = BotState.RUNNING, action = "${settings.activeAccount.displayName}: Запуск цикла")
        addLog("Бот запущен (${settings.sessionMode.title})")

        workerJob = scope.launch {
            runLoop()
        }
    }

    fun togglePause() {
        pausedByUser = !pausedByUser
        if (pausedByUser) {
            captureManager.pauseToIdleSurface()
            updateStatus(state = BotState.PAUSED, action = "Пауза пользователем")
            addLog("Поставлен на паузу")
        } else {
            val acc = repo.loadGlobalSettings().activeAccount
            updateStatus(state = BotState.RUNNING, action = "${acc.displayName}: Возобновление")
            addLog("Работа возобновлена")
        }
    }

    fun stop() {
        pausedByUser = false
        workerJob?.cancel()
        workerJob = null
        taskQueue.clear()
        captureManager.pauseToIdleSurface()
        onToggleCoolingOverlay(false)
        updateStatus(state = BotState.STOPPED, action = "Остановлен", coolingOverlay = false)
        addLog("Бот остановлен")
    }

    private fun buildInitialQueue(settings: GlobalBotSettings) {
        taskQueue.clear()
        val now = SystemClock.elapsedRealtime()
        val accConfig = repo.loadAccountConfig(settings.activeAccount)

        accConfig.enabledModules
            .filter { it == ModuleType.RESOURCE_GATHERING }
            .forEach { module ->
                val savedNext = if (settings.sessionMode == SessionMode.LONG_24_7) {
                    repo.getNextModuleTimestamp(settings.activeAccount, module)
                } else 0L
                val runAt = if (savedNext > now) savedNext else now
                taskQueue.add(ScheduledTask(settings.activeAccount, module, runAt, module.priority))
            }

        if (settings.sessionMode == SessionMode.LONG_24_7 && settings.multiAccountEnabled) {
            taskQueue.add(
                ScheduledTask(
                    accountId = settings.activeAccount,
                    module = ModuleType.SWITCH_ACCOUNT,
                    nextRunElapsedMs = now + settings.accountRotationMinutes * 60_000L,
                    priority = ModuleType.SWITCH_ACCOUNT.priority
                )
            )
        }
    }

    private suspend fun runLoop() {
        while (currentCoroutineContext().isActive) {
            val settings = repo.loadGlobalSettings()

            if (pausedByUser) {
                captureManager.pauseToIdleSurface()
                delay(1000L)
                continue
            }

            val thermal = thermalGuard.evaluate(settings.maxTempCelsius, settings.resumeTempCelsius)
            updateStatus(tempC = thermal.batteryTempC, thermalStatus = thermal.thermalStatus)

            if (thermal.isOverheated) {
                captureManager.pauseToIdleSurface()
                onToggleCoolingOverlay(true)
                updateStatus(
                    state = BotState.COOLING_DOWN,
                    action = "Охлаждение (${thermal.batteryTempC}°C)",
                    coolingOverlay = true
                )
                addLog("Перегрев ${thermal.batteryTempC}°C — режим охлаждения", isError = true)

                while (currentCoroutineContext().isActive && !pausedByUser) {
                    delay(10_000L)
                    val t = thermalGuard.evaluate(settings.maxTempCelsius, settings.resumeTempCelsius)
                    updateStatus(tempC = t.batteryTempC, thermalStatus = t.thermalStatus)
                    if (t.canResume) break
                }
                onToggleCoolingOverlay(false)
                updateStatus(state = BotState.RUNNING, coolingOverlay = false)
                addLog("Температура в норме (${thermalGuard.readBatteryTemperatureC()}°C), продолжаем")
                continue
            }

            val nextTask = taskQueue.peek()
            if (nextTask == null) {
                addLog("Короткая сессия завершена — все модули отработали")
                stop()
                break
            }

            val now = SystemClock.elapsedRealtime()
            val waitMs = nextTask.nextRunElapsedMs - now
            if (waitMs > 0L) {
                captureManager.pauseToIdleSurface()
                updateStatus(action = "${nextTask.accountId.displayName}: Ожидание (${waitMs / 1000}с)")
                delay(minOf(waitMs, 5_000L))
                continue
            }

            taskQueue.poll()

            updateStatus(state = BotState.RUNNING, action = "${nextTask.accountId.displayName}: ${nextTask.module.title}")
            val wd = watchdog.ensureGameHealthy(settings.rokPackageName) { addLog(it) }
            if (wd is WatchdogResult.Failed) {
                updateStatus(state = BotState.RECOVERING, action = "Восстановление: ${wd.reason}")
                addLog("Watchdog: ${wd.reason}", isError = true)
                taskQueue.add(nextTask.copy(nextRunElapsedMs = SystemClock.elapsedRealtime() + 60_000L))
                delay(5000L)
                continue
            }

            val accountConfig = repo.loadAccountConfig(nextTask.accountId)
            val outcome = executor.execute(nextTask.module, accountConfig, settings.rokPackageName) {
                addLog("${nextTask.accountId.displayName}: $it")
            }

            val finishedAt = SystemClock.elapsedRealtime()
            when (outcome) {
                is TaskOutcome.Success -> {
                    if (nextTask.module == ModuleType.SWITCH_ACCOUNT) {
                        val newAcc = nextTask.accountId.opposite()
                        repo.saveGlobalSettings(settings.copy(activeAccount = newAcc))
                        buildInitialQueue(repo.loadGlobalSettings())
                    } else if (settings.sessionMode == SessionMode.LONG_24_7) {
                        val isGemLoop = nextTask.module == ModuleType.RESOURCE_GATHERING
                        val intervalMs = if (isGemLoop) {
                            1_000L
                        } else {
                            val intervalSec = accountConfig.moduleIntervalsSec[nextTask.module]
                                ?: nextTask.module.defaultIntervalSec
                            intervalSec * 1000L + Random.nextLong(5_000L, 25_000L)
                        }
                        val nextRun = finishedAt + intervalMs
                        repo.saveNextModuleTimestamp(nextTask.accountId, nextTask.module, nextRun)
                        taskQueue.add(nextTask.copy(nextRunElapsedMs = nextRun, retryCount = 0))
                    }
                }
                is TaskOutcome.RetryLater -> {
                    addLog("${nextTask.module.title}: повтор через ${outcome.delayMs / 1000}с (${outcome.reason})")
                    if (settings.sessionMode == SessionMode.LONG_24_7) {
                        taskQueue.add(nextTask.copy(nextRunElapsedMs = finishedAt + outcome.delayMs))
                    }
                }
                is TaskOutcome.LostState -> {
                    addLog("Сбита камера/состояние: ${outcome.reason}. Центрирование...", isError = true)
                    watchdog.doubleRecenterCamera()
                    val backoffMs = if (nextTask.retryCount == 0) 60_000L else 120_000L
                    if (nextTask.retryCount < 3) {
                        taskQueue.add(
                            nextTask.copy(
                                nextRunElapsedMs = SystemClock.elapsedRealtime() + backoffMs,
                                retryCount = nextTask.retryCount + 1
                            )
                        )
                    }
                }
                is TaskOutcome.FatalError -> {
                    addLog("Критическая ошибка: ${outcome.reason}", isError = true)
                    stop()
                    break
                }
            }

            captureManager.pauseToIdleSurface()
            // Gem scans already contain their own per-swipe wait; skip the
            // unrelated global cycle pause so the route can continue promptly.
            val idlePauseMs = if (nextTask.module == ModuleType.RESOURCE_GATHERING) {
                250L
            } else {
                settings.cyclePauseSec * 1000L
            }
            delay(idlePauseMs)
        }
    }

    private fun updateStatus(
        state: BotState = _status.value.state,
        action: String = _status.value.currentActionText,
        tempC: Float = _status.value.batteryTempC,
        thermalStatus: Int = _status.value.thermalStatus,
        coolingOverlay: Boolean = _status.value.isCoolingOverlayVisible
    ) {
        val acc = repo.loadGlobalSettings().activeAccount
        _status.value = _status.value.copy(
            state = state,
            activeAccount = acc,
            currentActionText = action,
            batteryTempC = tempC,
            thermalStatus = thermalStatus,
            isCoolingOverlayVisible = coolingOverlay
        )
    }

    private fun addLog(message: String, isError: Boolean = false) {
        val entry = LogEntry(timeFormat.format(Date()), message, isError)
        val updated = (listOf(entry) + _status.value.logs).take(30)
        _status.value = _status.value.copy(logs = updated)
    }

    fun release() {
        stop()
        scope.cancel()
    }
}
