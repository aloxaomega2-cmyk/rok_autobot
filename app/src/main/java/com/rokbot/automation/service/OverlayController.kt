package com.rokbot.automation.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.rokbot.automation.core.model.BotState
import com.rokbot.automation.core.model.BotStatusSnapshot
import java.util.Locale

class OverlayController(
    private val context: Context,
    private val onStartClick: () -> Unit,
    private val onPauseClick: () -> Unit,
    private val onStopClick: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var hudView: LinearLayout? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var dimmerView: View? = null

    private lateinit var statusText: TextView
    private lateinit var tempText: TextView
    private lateinit var logText: TextView
    private lateinit var pauseBtn: Button
    private var logsExpanded = false

    @SuppressLint("ClickableViewAccessibility")
    fun showHud() {
        if (hudView != null) return

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#E60A0A0A"))
            cornerRadius = 24f
            setStroke(2, Color.parseColor("#FF2E7D32"))
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(24, 16, 24, 16)
        }

        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        statusText = TextView(context).apply {
            text = "RoK Bot: Готов"
            setTextColor(Color.WHITE)
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        tempText = TextView(context).apply {
            text = " 0.0°C"
            setTextColor(Color.parseColor("#FF80CBC4"))
            textSize = 12f
        }
        header.addView(statusText)
        header.addView(tempText)

        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 8, 0, 4)
        }
        val startBtn = makeMiniButton("▶", "#2E7D32") { onStartClick() }
        pauseBtn = makeMiniButton("⏸", "#EF6C00") { onPauseClick() }
        val stopBtn = makeMiniButton("■", "#C62828") { onStopClick() }
        val logToggle = makeMiniButton("Лог", "#37474F") {
            logsExpanded = !logsExpanded
            logText.visibility = if (logsExpanded) View.VISIBLE else View.GONE
        }

        controls.addView(startBtn)
        controls.addView(pauseBtn)
        controls.addView(stopBtn)
        controls.addView(logToggle)

        logText = TextView(context).apply {
            setTextColor(Color.parseColor("#FFB0BEC5"))
            textSize = 10f
            maxLines = 5
            visibility = View.GONE
        }

        root.addView(header)
        root.addView(controls)
        root.addView(logText)

        val params = WindowManager.LayoutParams(
            720,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 140
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(root, params)
                    true
                }
                else -> false
            }
        }

        windowManager.addView(root, params)
        hudView = root
        hudParams = params
    }

    fun updateHud(snapshot: BotStatusSnapshot) {
        if (hudView == null) return
        hudView?.post {
            statusText.text = snapshot.currentActionText
            tempText.text = String.format(Locale.US, " %.1f°C", snapshot.batteryTempC)
            tempText.setTextColor(
                if (snapshot.batteryTempC >= 40f) Color.parseColor("#FFFF5252")
                else Color.parseColor("#FF80CBC4")
            )
            pauseBtn.text = if (snapshot.state == BotState.PAUSED) "▶" else "⏸"
            logText.text = snapshot.logs.take(5).joinToString("\n") { "[${it.timestamp}] ${it.message}" }
        }
    }

    fun setCoolingDimmer(show: Boolean) {
        if (show && dimmerView == null) {
            val view = View(context).apply {
                setBackgroundColor(Color.parseColor("#D9000000"))
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            windowManager.addView(view, params)
            dimmerView = view
            hudView?.let { h ->
                windowManager.removeView(h)
                windowManager.addView(h, hudParams)
            }
        } else if (!show && dimmerView != null) {
            runCatching { windowManager.removeView(dimmerView) }
            dimmerView = null
        }
    }

    fun hideAll() {
        setCoolingDimmer(false)
        hudView?.let { runCatching { windowManager.removeView(it) } }
        hudView = null
    }

    private fun makeMiniButton(label: String, hexColor: String, onClick: () -> Unit): Button {
        return Button(context).apply {
            text = label
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(hexColor))
            setPadding(12, 4, 12, 4)
            layoutParams = LinearLayout.LayoutParams(0, 88, 1f).apply { setMargins(4, 0, 4, 0) }
            setOnClickListener { onClick() }
        }
    }
}
