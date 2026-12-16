package com.rokbot.automation.core.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.random.Random

class BotAccessibilityService : AccessibilityService() {

    companion object {
        private val instanceRef = AtomicReference<BotAccessibilityService?>(null)
        fun getInstance(): BotAccessibilityService? = instanceRef.get()
        fun isRunning(): Boolean = instanceRef.get() != null
    }

    @Volatile
    var currentForegroundPackage: String = ""
        private set

    @Volatile
    var screenWidth: Int = 2400
        private set

    @Volatile
    var screenHeight: Int = 1080
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef.set(this)
        updateScreenMetrics()
    }

    override fun onDestroy() {
        instanceRef.compareAndSet(this, null)
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.let { pkg ->
                if (pkg.isNotBlank() && pkg != "com.android.systemui") {
                    currentForegroundPackage = pkg
                }
            }
        }
    }

    fun updateScreenMetrics() {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        if (w >= h) {
            screenWidth = w
            screenHeight = h
        } else {
            screenWidth = h
            screenHeight = w
        }
    }

    fun refreshActivePackage(): String {
        val pkg = rootInActiveWindow?.packageName?.toString()
        if (!pkg.isNullOrBlank()) {
            currentForegroundPackage = pkg
        }
        return currentForegroundPackage
    }

    fun scaleX(baseX: Float): Float = (baseX / 2400f) * screenWidth
    fun scaleY(baseY: Float): Float = (baseY / 1080f) * screenHeight

    suspend fun humanTap(baseX: Float, baseY: Float, jitterRangePx: IntRange = 3..8): Boolean {
        val dx = Random.nextInt(jitterRangePx.first, jitterRangePx.last + 1) * if (Random.nextBoolean()) 1 else -1
        val dy = Random.nextInt(jitterRangePx.first, jitterRangePx.last + 1) * if (Random.nextBoolean()) 1 else -1
        val targetX = (scaleX(baseX) + dx).coerceIn(5f, (screenWidth - 5).toFloat())
        val targetY = (scaleY(baseY) + dy).coerceIn(5f, (screenHeight - 5).toFloat())

        val pressDuration = Random.nextLong(65L, 135L)
        val path = Path().apply {
            moveTo(targetX, targetY)
            lineTo(targetX + Random.nextFloat() * 1.5f, targetY + Random.nextFloat() * 1.5f)
        }
        val ok = dispatchStroke(path, pressDuration)
        delay(Random.nextLong(180L, 420L))
        return ok
    }

    suspend fun humanSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = Random.nextLong(380L, 620L)
    ): Boolean {
        val sx = scaleX(startX) + Random.nextInt(-6, 7)
        val sy = scaleY(startY) + Random.nextInt(-6, 7)
        val ex = scaleX(endX) + Random.nextInt(-6, 7)
        val ey = scaleY(endY) + Random.nextInt(-6, 7)
        val ctrlX = (sx + ex) / 2f + Random.nextInt(-35, 36)
        val ctrlY = (sy + ey) / 2f + Random.nextInt(-35, 36)

        val path = Path().apply {
            moveTo(sx, sy)
            quadTo(ctrlX, ctrlY, ex, ey)
        }
        val ok = dispatchStroke(path, durationMs)
        delay(Random.nextLong(220L, 450L))
        return ok
    }

    /** Pinch inward on the map to zoom out one level. */
    suspend fun humanPinchZoomOut(
        centerX: Float = 1200f,
        centerY: Float = 540f,
        startDistance: Float = 340f,
        endDistance: Float = 105f,
        durationMs: Long = 420L
    ): Boolean {
        val leftStartX = scaleX(centerX - startDistance)
        val rightStartX = scaleX(centerX + startDistance)
        val centerPixelY = scaleY(centerY)
        val leftEndX = scaleX(centerX - endDistance)
        val rightEndX = scaleX(centerX + endDistance)

        val leftPath = Path().apply {
            moveTo(leftStartX, centerPixelY)
            quadTo(scaleX(centerX - 220f), centerPixelY, leftEndX, centerPixelY)
        }
        val rightPath = Path().apply {
            moveTo(rightStartX, centerPixelY)
            quadTo(scaleX(centerX + 220f), centerPixelY, rightEndX, centerPixelY)
        }

        val ok = suspendCancellableCoroutine { cont ->
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(leftPath, 0L, durationMs))
                .addStroke(GestureDescription.StrokeDescription(rightPath, 0L, durationMs))
                .build()
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) cont.resume(false)
        }
        delay(650L)
        return ok
    }

    suspend fun pressBack(): Boolean {
        val ok = performGlobalAction(GLOBAL_ACTION_BACK)
        delay(Random.nextLong(350L, 600L))
        return ok
    }

    private suspend fun dispatchStroke(path: Path, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
                .build()
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }
}
