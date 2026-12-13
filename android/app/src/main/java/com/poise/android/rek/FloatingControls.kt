package com.poise.android.rek

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout

/** Visible, optional recording controls. Not an accessibility service. */
class FloatingControls(private val context: Context, private val pause: () -> Unit, private val stop: () -> Unit) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private var view: LinearLayout? = null
    private var toggle: Button? = null
    fun show() {
        if (view != null) return
        val button = Button(context).apply { text = "Ⅱ"; contentDescription = "Pause or resume"; setOnClickListener { pause() } }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.rgb(10, 25, 45))
            addView(button)
            addView(Button(context).apply { text = "■"; contentDescription = "Stop REK"; setOnClickListener { stop() } })
        }
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        params.gravity = Gravity.TOP or Gravity.END; params.y = (96 * context.resources.displayMetrics.density).toInt()
        wm.addView(panel, params); view = panel; toggle = button
    }
    fun update(paused: Boolean) { toggle?.text = if (paused) "▶" else "Ⅱ" }
    fun close() { view?.let { runCatching { wm.removeView(it) } }; view = null; toggle = null }
}
