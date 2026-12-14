package com.rokbot.automation.service

import android.app.Activity
import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.rokbot.automation.RokBotApp
import com.rokbot.automation.core.guard.PopupWatchdog
import com.rokbot.automation.core.guard.ThermalGuard
import com.rokbot.automation.core.model.BotStatusSnapshot
import com.rokbot.automation.core.scheduler.TaskScheduler
import com.rokbot.automation.core.storage.ProfileRepository
import com.rokbot.automation.core.vision.ScreenCaptureManager
import com.rokbot.automation.core.vision.VisionEngine
import com.rokbot.automation.modules.GameModuleExecutor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class BotForegroundService : Service() {

    companion object {
        const val ACTION_INIT_PROJECTION = "com.rokbot.INIT_PROJECTION"
        const val ACTION_START_BOT = "com.rokbot.START_BOT"
        const val ACTION_STOP_SERVICE = "com.rokbot.STOP_SERVICE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data_intent"

        private val _sharedStatus = MutableStateFlow(BotStatusSnapshot())
        val sharedStatus: StateFlow<BotStatusSnapshot> = _sharedStatus
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var captureManager: ScreenCaptureManager
    private lateinit var visionEngine: VisionEngine
    private lateinit var thermalGuard: ThermalGuard
    private lateinit var scheduler: TaskScheduler
    private lateinit var overlay: OverlayController

    override fun onCreate() {
        super.onCreate()
        val repo = ProfileRepository(this)
        captureManager = ScreenCaptureManager(this)
        visionEngine = VisionEngine(this)
        thermalGuard = ThermalGuard(this).apply { startMonitoring() }
        val watchdog = PopupWatchdog(this, captureManager, visionEngine)
        val executor = GameModuleExecutor(captureManager, visionEngine, watchdog)

        overlay = OverlayController(
            context = this,
            onStartClick = { scheduler.start() },
            onPauseClick = { scheduler.togglePause() },
            onStopClick = { scheduler.stop() }
        )

        scheduler = TaskScheduler(
            repo = repo,
            captureManager = captureManager,
            thermalGuard = thermalGuard,
            watchdog = watchdog,
            executor = executor,
            onToggleCoolingOverlay = { show -> serviceScope.launch { overlay.setCoolingDimmer(show) } }
        )

        serviceScope.launch {
            scheduler.status.collect { snap ->
                _sharedStatus.value = snap
                overlay.updateHud(snap)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat(buildNotification("RoK Bot готов к работе"))

        when (intent?.action) {
            ACTION_INIT_PROJECTION -> {
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_DATA)
                }
                if (code == Activity.RESULT_OK && data != null) {
                    captureManager.startProjection(code, data) {
                        scheduler.stop()
                    }
                    overlay.showHud()
                }
            }
            ACTION_START_BOT -> {
                overlay.showHud()
                scheduler.start()
            }
            ACTION_STOP_SERVICE -> {
                scheduler.stop()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                1001,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(1001, notification)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, RokBotApp.CHANNEL_ID)
            .setContentTitle("RoK Automation")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scheduler.release()
        overlay.hideAll()
        captureManager.release()
        visionEngine.release()
        thermalGuard.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
