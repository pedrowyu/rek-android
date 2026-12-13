package com.poise.android.rek

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Explicit optional overlay; never hides Android's recording notification. */
class FloatingControls(private val context: Context, private val pause: () -> Unit, private val stop: () -> Unit,
                       private val mute: (() -> Unit)?, private val screen: Boolean) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private var view: LinearLayout? = null
    private var toggle: Button? = null
    private var mic: Button? = null
    private fun dp(n: Int) = (n * context.resources.displayMetrics.density).toInt()
    fun show() {
        if (view != null) return
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        params.gravity = Gravity.TOP or Gravity.LEFT; params.x = dp(12); params.y = dp(100)
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            background = GradientDrawable().apply { setColor(Color.rgb(10, 25, 45)); cornerRadius = dp(18).toFloat(); setStroke(dp(1), Color.rgb(0, 169, 239)) }
        }
        val handle = TextView(context).apply { text = "⠿"; textSize = 22f; setTextColor(Color.CYAN); setPadding(dp(8),dp(10),dp(8),dp(10)); contentDescription = "Drag recording controls" }
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = params.x; startY = params.y; touchX = event.rawX; touchY = event.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    val metrics = context.resources.displayMetrics
                    params.x = (startX + (event.rawX - touchX).toInt()).coerceIn(0, (metrics.widthPixels - panel.width).coerceAtLeast(0))
                    params.y = (startY + (event.rawY - touchY).toInt()).coerceIn(0, (metrics.heightPixels - panel.height).coerceAtLeast(0))
                    runCatching { wm.updateViewLayout(panel, params) }; true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        panel.addView(handle)
        fun button(label: String, description: String, action: () -> Unit): Button = Button(context).apply {
            text = label; contentDescription = description; minWidth = dp(44); minimumWidth = dp(44); setOnClickListener { action() }
        }
        if (screen) { toggle = button("Ⅱ", "Pause or resume", pause); panel.addView(toggle) }
        if (mute != null) { mic = button("MIC", "Mute recording microphone", mute); panel.addView(mic) }
        panel.addView(button("■", "Stop REK", stop))
        wm.addView(panel, params); view = panel
    }
    fun update(paused: Boolean, muted: Boolean) {
        toggle?.text = if (paused) "▶" else "Ⅱ"
        mic?.text = if (muted) "OFF" else "MIC"
        mic?.contentDescription = if (muted) "Unmute recording microphone" else "Mute recording microphone"
    }
    fun close() { view?.let { runCatching { wm.removeView(it) } }; view = null; toggle = null; mic = null }
}
