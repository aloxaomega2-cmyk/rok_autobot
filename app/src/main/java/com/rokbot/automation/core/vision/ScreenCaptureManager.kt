package com.rokbot.automation.core.vision

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class ScreenCaptureManager(private val context: Context) {

    companion object {
        private const val TAG = "ScreenCaptureManager"
        private const val MIN_CAPTURE_INTERVAL_MS = 500L
    }

    private val captureMutex = Mutex()
    private val projectionManager =
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

    private val handlerThread = HandlerThread("RokScreenCapture").apply { start() }
    private val captureHandler = Handler(handlerThread.looper)

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null

    private var idleImageReader: ImageReader? = null
    private var activeImageReader: ImageReader? = null

    private var width: Int = 2400
    private var height: Int = 1080
    private var densityDpi: Int = 400
    private var lastCaptureElapsedMs: Long = 0L

    @Volatile
    var isInitialized: Boolean = false
        private set

    fun startProjection(resultCode: Int, data: Intent, onProjectionStopped: () -> Unit) {
        release()
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val bounds = wm.maximumWindowMetrics.bounds
        width = maxOf(bounds.width(), bounds.height())
        height = minOf(bounds.width(), bounds.height())
        densityDpi = context.resources.displayMetrics.densityDpi

        val projection = projectionManager.getMediaProjection(resultCode, data)
        if (projection == null) {
            Log.e(TAG, "MediaProjectionManager returned null projection")
            onProjectionStopped()
            return
        }
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Log.w(TAG, "MediaProjection stopped by system/user")
                isInitialized = false
                onProjectionStopped()
            }
        }, captureHandler)

        val idle = ImageReader.newInstance(1, 1, PixelFormat.RGBA_8888, 1)
        val vd = projection.createVirtualDisplay(
            "RoKCaptureVD",
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            idle.surface,
            null,
            captureHandler
        )

        mediaProjection = projection
        idleImageReader = idle
        virtualDisplay = vd
        isInitialized = true
    }

    suspend fun captureSingleFrame(): Bitmap? = captureMutex.withLock {
        val vd = virtualDisplay ?: return@withLock null
        if (!isInitialized) return@withLock null

        val elapsedSinceLast = SystemClock.elapsedRealtime() - lastCaptureElapsedMs
        if (elapsedSinceLast < MIN_CAPTURE_INTERVAL_MS) {
            delay(MIN_CAPTURE_INTERVAL_MS - elapsedSinceLast)
        }

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        activeImageReader = reader
        val deferred = CompletableDeferred<Bitmap?>()

        reader.setOnImageAvailableListener({ r ->
            if (deferred.isCompleted) return@setOnImageAvailableListener
            var image: Image? = null
            try {
                image = r.acquireLatestImage()
                val bmp = image?.let { imageToBitmap(it) }
                if (bmp != null) {
                    deferred.complete(bmp)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Frame acquire error", e)
                if (!deferred.isCompleted) deferred.complete(null)
            } finally {
                image?.close()
            }
        }, captureHandler)

        return@withLock try {
            vd.resize(width, height, densityDpi)
            vd.setSurface(reader.surface)

            val bitmap = withTimeoutOrNull(450L) { deferred.await() }
                ?: run {
                    var fallbackImg: Image? = null
                    try {
                        fallbackImg = reader.acquireLatestImage()
                        fallbackImg?.let { imageToBitmap(it) }
                    } finally {
                        fallbackImg?.close()
                    }
                }
            lastCaptureElapsedMs = SystemClock.elapsedRealtime()
            bitmap
        } finally {
            pauseToIdleSurface()
        }
    }

    fun pauseToIdleSurface() {
        val vd = virtualDisplay
        val idle = idleImageReader
        if (vd != null && idle != null) {
            runCatching {
                vd.setSurface(idle.surface)
                vd.resize(1, 1, densityDpi)
            }
        }
        activeImageReader?.setOnImageAvailableListener(null, null)
        activeImageReader?.close()
        activeImageReader = null
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width

        val rawBitmap = Bitmap.createBitmap(
            image.width + rowPadding / pixelStride,
            image.height,
            Bitmap.Config.ARGB_8888
        )
        rawBitmap.copyPixelsFromBuffer(buffer)

        return if (rowPadding == 0) {
            rawBitmap
        } else {
            val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height)
            rawBitmap.recycle()
            cropped
        }
    }

    fun release() {
        isInitialized = false
        pauseToIdleSurface()
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { idleImageReader?.close() }
        idleImageReader = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
    }
}
