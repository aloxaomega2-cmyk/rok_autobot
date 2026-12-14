package com.rokbot.automation.core.guard

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import com.rokbot.automation.core.input.BotAccessibilityService
import com.rokbot.automation.core.vision.ScreenCaptureManager
import com.rokbot.automation.core.vision.VisionEngine
import kotlinx.coroutines.delay

sealed class WatchdogResult {
    data object Clear : WatchdogResult()
    data object PopupsDismissed : WatchdogResult()
    data object AppRelaunched : WatchdogResult()
    data class Failed(val reason: String) : WatchdogResult()
}

class PopupWatchdog(
    private val context: Context,
    private val captureManager: ScreenCaptureManager,
    private val vision: VisionEngine
) {
    companion object {
        private const val LOADING_TIMEOUT_MS = 45_000L
        private val ROI_CENTER_DIALOG = Rect(650, 260, 1750, 820)
        private val ROI_LOADING_BOTTOM = Rect(800, 880, 1600, 1060)
        private val POPUP_CLOSE_TEMPLATES = listOf(
            "btn_close_x_gold",
            "btn_close_x_white",
            "btn_close_x_dark",
            "btn_claim_reward"
        )
    }

    private var loadingDetectedAtMs: Long = 0L

    suspend fun ensureGameHealthy(
        rokPackageName: String,
        onLog: (String) -> Unit
    ): WatchdogResult {
        val a11y = BotAccessibilityService.getInstance()
            ?: return WatchdogResult.Failed("AccessibilityService не активен")

        val activePkg = a11y.refreshActivePackage()
        if (activePkg != rokPackageName) {
            onLog("Игра не на экране ($activePkg). Перезапуск RoK...")
            val ok = relaunchGameAndWaitCity(rokPackageName, onLog)
            return if (ok) WatchdogResult.AppRelaunched else WatchdogResult.Failed("Не удалось запустить RoK")
        }

        var dismissedAny = false
        repeat(4) {
            val frame = captureManager.captureSingleFrame() ?: return@repeat
            try {
                val dialogText = vision.readTextInRoi(frame, ROI_CENTER_DIALOG)
                if (dialogText.contains("Переподключение", ignoreCase = true) ||
                    dialogText.contains("Соединение разорвано", ignoreCase = true) ||
                    dialogText.contains("повторная попытка", ignoreCase = true)
                ) {
                    onLog("Обнаружена сетевая ошибка. Перезапуск игры...")
                    val ok = relaunchGameAndWaitCity(rokPackageName, onLog)
                    return if (ok) WatchdogResult.AppRelaunched else WatchdogResult.Failed("Сетевой сбой при перезапуске")
                }

                val isLoading = vision.findTemplate(frame, "indicator_loading_screen", 0.78).found ||
                    vision.hasText(frame, ROI_LOADING_BOTTOM, "Загрузка")
                if (isLoading) {
                    val now = SystemClock.elapsedRealtime()
                    if (loadingDetectedAtMs == 0L) loadingDetectedAtMs = now
                    if (now - loadingDetectedAtMs > LOADING_TIMEOUT_MS) {
                        loadingDetectedAtMs = 0L
                        onLog("Загрузка зависла >45с. Принудительный перезапуск...")
                        val ok = relaunchGameAndWaitCity(rokPackageName, onLog)
                        return if (ok) WatchdogResult.AppRelaunched else WatchdogResult.Failed("Таймаут перезагрузки")
                    }
                    delay(2000L)
                    return@repeat
                } else {
                    loadingDetectedAtMs = 0L
                }

                var closedThisPass = false
                for (tpl in POPUP_CLOSE_TEMPLATES) {
                    val match = vision.findTemplate(frame, tpl, 0.82)
                    if (match.found) {
                        a11y.humanTap(match.centerX, match.centerY)
                        dismissedAny = true
                        closedThisPass = true
                        delay(500L)
                        break
                    }
                }
                if (!closedThisPass) return@repeat
            } finally {
                frame.recycle()
            }
        }

        return if (dismissedAny) WatchdogResult.PopupsDismissed else WatchdogResult.Clear
    }

    suspend fun doubleRecenterCamera(): Boolean {
        val a11y = BotAccessibilityService.getInstance() ?: return false
        repeat(2) {
            a11y.humanTap(140f, 940f)
            delay(1600L)
            a11y.humanTap(140f, 940f)
            delay(1600L)
        }
        return true
    }

    suspend fun relaunchGameAndWaitCity(rokPackageName: String, onLog: (String) -> Unit): Boolean {
        val a11y = BotAccessibilityService.getInstance() ?: return false
        val launchIntent = context.packageManager.getLaunchIntentForPackage(rokPackageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        } ?: return false

        context.startActivity(launchIntent)
        val startMs = SystemClock.elapsedRealtime()

        while (SystemClock.elapsedRealtime() - startMs < 60_000L) {
            delay(3000L)
            if (a11y.refreshActivePackage() != rokPackageName) continue

            val frame = captureManager.captureSingleFrame() ?: continue
            val cityLoaded = try {
                for (tpl in POPUP_CLOSE_TEMPLATES) {
                    val x = vision.findTemplate(frame, tpl, 0.82)
                    if (x.found) {
                        a11y.humanTap(x.centerX, x.centerY)
                        delay(400L)
                    }
                }
                vision.findTemplate(frame, "btn_map_world", 0.78).found ||
                    vision.findTemplate(frame, "btn_city_home", 0.78).found
            } finally {
                frame.recycle()
            }

            if (cityLoaded) {
                onLog("Город успешно загружен после перезапуска.")
                return true
            }
        }
        return false
    }
}
