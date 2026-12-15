package com.rokbot.automation

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.lifecycle.lifecycleScope
import com.rokbot.automation.core.input.BotAccessibilityService
import com.rokbot.automation.core.storage.ProfileRepository
import com.rokbot.automation.core.vision.YoloDetection
import com.rokbot.automation.core.vision.YoloDetector
import com.rokbot.automation.core.vision.YoloModelRegistry
import com.rokbot.automation.service.BotForegroundService
import com.rokbot.automation.ui.MainScreen
import com.rokbot.automation.ui.theme.AmoledTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {

    private lateinit var repo: ProfileRepository
    private var a11yReadyState by mutableStateOf(false)
    private var overlayReadyState by mutableStateOf(false)

    private var visionModelStatus by mutableStateOf("Не загружена")
    private var visionImageReady by mutableStateOf(false)
    private var visionPreview by mutableStateOf<Bitmap?>(null)
    private var visionDetections by mutableStateOf<List<YoloDetection>>(emptyList())
    private var visionBusy by mutableStateOf(false)
    private var visionError by mutableStateOf<String?>(null)
    private var visionSourceBitmap: Bitmap? = null
    private var yoloDetector: YoloDetector? = null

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

    private val modelPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            visionModelStatus = "Загрузка и проверка..."
            visionError = null
            lifecycleScope.launch {
                try {
                    val loaded = withContext(Dispatchers.IO) {
                        val modelDir = File(filesDir, "models").apply { mkdirs() }
                        val modelFile = File(modelDir, "rok_detector.onnx")
                        contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(modelFile).use { output -> input.copyTo(output) }
                        } ?: error("Не удалось открыть выбранный файл")
                        YoloModelRegistry.load(modelFile)
                    }
                    yoloDetector?.close()
                    yoloDetector = loaded
                    visionModelStatus = "Готова • YOLO11s • 32 класса • 960×960"
                } catch (e: Exception) {
                    visionModelStatus = "Ошибка загрузки"
                    visionError = e.message ?: "Не удалось загрузить ONNX-модель"
                }
            }
        }
    }

    private val screenshotPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                try {
                    val bitmap = withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                            ?: error("Не удалось открыть изображение")
                    }
                    visionSourceBitmap?.recycle()
                    visionSourceBitmap = bitmap
                    visionImageReady = true
                    visionPreview = null
                    visionDetections = emptyList()
                    visionError = null
                } catch (e: Exception) {
                    visionError = e.message ?: "Не удалось открыть скриншот"
                }
            }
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

        val savedModel = File(filesDir, "models/rok_detector.onnx")
        if (savedModel.exists()) {
            visionModelStatus = "Найдена сохранённая модель..."
            lifecycleScope.launch {
                try {
                    val loaded = withContext(Dispatchers.IO) {
                        YoloModelRegistry.get() ?: YoloModelRegistry.load(savedModel)
                    }
                    yoloDetector = loaded
                    visionModelStatus = "Готова • YOLO11s • 32 класса • 960×960"
                } catch (e: Exception) {
                    visionModelStatus = "Ошибка загрузки сохранённой модели"
                    visionError = e.message ?: "Не удалось открыть сохранённую модель"
                }
            }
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
                    },
                    visionModelStatus = visionModelStatus,
                    visionImageReady = visionImageReady,
                    visionPreview = visionPreview,
                    visionDetections = visionDetections,
                    visionBusy = visionBusy,
                    visionError = visionError,
                    onImportVisionModel = { modelPicker.launch(arrayOf("*/*")) },
                    onPickVisionImage = { screenshotPicker.launch(arrayOf("image/*")) },
                    onRunVisionTest = { runVisionTest() }
                )
            }
        }
    }

    private fun runVisionTest() {
        val detector = yoloDetector
        val bitmap = visionSourceBitmap
        if (detector == null || bitmap == null || visionBusy) return

        visionBusy = true
        visionError = null
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    val found = detector.detect(bitmap)
                    val annotated = detector.annotate(bitmap, found)
                    Pair(found, annotated)
                }
                visionDetections = result.first
                visionPreview = result.second
            } catch (e: Exception) {
                visionError = e.message ?: "Ошибка распознавания"
            } finally {
                visionBusy = false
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

    override fun onDestroy() {
        visionSourceBitmap?.recycle()
        visionPreview?.recycle()
        super.onDestroy()
    }
}
