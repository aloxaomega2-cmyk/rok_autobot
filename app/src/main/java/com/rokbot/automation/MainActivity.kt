package com.rokbot.automation

import android.Manifest
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import com.rokbot.automation.core.input.BotAccessibilityService
import com.rokbot.automation.core.storage.ProfileRepository
import com.rokbot.automation.service.BotForegroundService
import com.rokbot.automation.ui.MainScreen
import com.rokbot.automation.ui.theme.AmoledTheme

class MainActivity : ComponentActivity() {

    private lateinit var repo: ProfileRepository
    private var a11yReadyState by mutableStateOf(false)
    private var overlayReadyState by mutableStateOf(false)

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val intent = Intent(this, BotForegroundService::class.java).apply {
                action = BotForegroundService.ACTION_INIT_PROJECTION
                putExtra(BotForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(BotForegroundService.EXTRA_DATA, result.data)
            }
            startForegroundService(intent)
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = ProfileRepository(this)
        if (Build.VERSION.SDK_INT >= 33) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            AmoledTheme {
                var global by remember { mutableStateOf(repo.loadGlobalSettings()) }
                var accConfig by remember(global.activeAccount) {
                    mutableStateOf(repo.loadAccountConfig(global.activeAccount))
                }
                val status by BotForegroundService.sharedStatus.collectAsState()

                MainScreen(
                    globalSettings = global,
                    accountConfig = accConfig,
                    status = status,
                    accessibilityReady = a11yReadyState,
                    overlayReady = overlayReadyState,
                    onGlobalChange = {
                        global = it
                        repo.saveGlobalSettings(it)
                    },
                    onAccountConfigChange = {
                        accConfig = it
                        repo.saveAccountConfig(it)
                    },
                    onOpenPermissions = { requestMissingPermissions() },
                    onLaunchOverlayAndCapture = {
                        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        projectionLauncher.launch(mpm.createScreenCaptureIntent())
                    },
                    onStopService = {
                        startService(Intent(this, BotForegroundService::class.java).apply {
                            action = BotForegroundService.ACTION_STOP_SERVICE
                        })
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        a11yReadyState = BotAccessibilityService.isRunning()
        overlayReadyState = Settings.canDrawOverlays(this)
    }

    private fun requestMissingPermissions() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            return
        }
        if (!BotAccessibilityService.isRunning()) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }
}
