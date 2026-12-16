package com.poise.android.rek

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

/**
 * Compact in-game recording panel: timer, mic and game-audio indicators, pause, recording-only
 * mute, stop and minimize-to-bubble. Position is remembered and snaps to the nearest edge.
 * Hosted as an accessibility overlay when REK Control is enabled, otherwise as an app overlay.
 * Never hides Android's own recording notification.
 */
class FloatingControls(private val context: Context, private val accessibilityOverlay: Boolean,
                       private val pause: () -> Unit, private val stop: () -> Unit,
                       private val mute: (() -> Unit)?, private val screen: Boolean, startHidden: Boolean = false) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val prefs = context.getSharedPreferences("rek_overlay", Context.MODE_PRIVATE)
    private val pt = Locale.getDefault().language == "pt"
    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var panel: LinearLayout? = null
    private var bubble: LinearLayout? = null
    private var dot: View? = null
    private var bubbleDot: View? = null
    private var timer: TextView? = null
    private var bubbleTimer: TextView? = null
    private var micChip: TextView? = null
    private var gameChip: TextView? = null
    private var toggle: TextView? = null
    // Beta 22 mixer inside the floating panel: voice / internal channels, VU bar, -/+, mute.
    // The split-channel update adds a CALL row that only shows when the backend captures the call separately
    // (ProbeState.splitInternal); the row is built up front and shown/hidden per render,
    // because the panel is mounted before that is known.
    private var mixerView: LinearLayout? = null
    private var mixerOpen = false
    private var voiceFill: View? = null
    private var callRow: LinearLayout? = null
    private var callFill: View? = null
    private var gameFill: View? = null
    private var voicePct: TextView? = null
    private var callPct: TextView? = null
    private var gamePct: TextView? = null
    private var voiceMuteBtn: TextView? = null
    private var callMuteBtn: TextView? = null
    private var gameMuteBtn: TextView? = null
    private var gameName: TextView? = null
    private var lastState: ProbeState? = null
    // Fluid bars: while the mixer is open and visible, repaint from MicService.mixerLevels
    // (backend samples ~every 50 ms / 20 Hz) on a 50 ms main-thread tick, smoothed by
    // MeterSmoother. The tick stops when the mixer closes, the panel minimizes, goes
    // invisible or is closed — see syncMeterTicker; render() alone stays at ~250 ms.
    private val meterHandler = Handler(Looper.getMainLooper())
    private var meterTicking = false
    private val METER_TICK_MS = 50L
    private val voiceSmoother = MeterSmoother()
    private val callSmoother = MeterSmoother()
    private val gameSmoother = MeterSmoother()
    private var lastSampleStamp: Triple<Long, Float?, Float?>? = null
    private var lastSampleAt = 0L
    private var lastAtMs: Long? = null
    private var lastAtMsAt = 0L
    private val meterTick = object : Runnable {
        override fun run() {
            if (!meterTicking) return
            if (!mixerVisible()) { meterTicking = false; applyAlpha(); return }
            paintMixer()
            meterHandler.postDelayed(this, METER_TICK_MS)
        }
    }
    private fun mixerVisible() = root != null && mixerOpen && !minimized &&
        (!hidden || System.currentTimeMillis() < revealUntil)
    /** Starts the 50 ms bar tick only while the mixer is actually on screen; stops it otherwise. */
    private fun syncMeterTicker() {
        if (mixerVisible()) {
            if (!meterTicking) { meterTicking = true; paintMixer(); meterHandler.postDelayed(meterTick, METER_TICK_MS) }
        } else if (meterTicking) { meterTicking = false; meterHandler.removeCallbacks(meterTick) }
    }
    private val green = Color.parseColor("#2BD98A")
    private var minimized = prefs.getBoolean("minimized", false)
    /** Invisible mode: fully transparent (also absent from the recording) but still at its place.
     *  A tap reveals it for [REVEAL_MS]; a second tap while visible opens the panel. */
    private var hidden = startHidden
    private var revealUntil = 0L
    private val REVEAL_MS = 4000L

    private fun applyAlpha() {
        root?.alpha = if (!hidden || System.currentTimeMillis() < revealUntil) 1f else 0f
    }
    private fun reveal() { revealUntil = System.currentTimeMillis() + REVEAL_MS; applyAlpha(); syncMeterTicker() }
    private fun setHidden(value: Boolean) {
        hidden = value; revealUntil = 0L
        if (value) setMinimized(true)
        applyAlpha(); syncMeterTicker()
    }
    private fun bubbleTapped() {
        if (hidden && System.currentTimeMillis() >= revealUntil) reveal()
        else { hidden = false; applyAlpha(); setMinimized(false); syncMeterTicker() }
    }
    private var lastText = ""

    private val cyan = Color.parseColor("#00E7EE")
    private val blue = Color.parseColor("#0055EF")
    private val red = Color.parseColor("#FF2D55")
    private val amber = Color.parseColor("#FFB020")
    private val dim = Color.parseColor("#5A6478")

    private fun dp(n: Int) = (n * context.resources.displayMetrics.density).toInt()
    private fun round(color: Int, radius: Int, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat(); if (stroke > 0) setStroke(dp(stroke), strokeColor)
    }
    private fun circleDot(size: Int) = View(context).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(red) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginEnd = dp(6) }
    }
    private fun label(text: String, size: Float, color: Int = Color.WHITE, mono: Boolean = false) = TextView(context).apply {
        this.text = text; textSize = size; setTextColor(color); includeFontPadding = false
        typeface = if (mono) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
    }
    private fun button(text: String, description: String, background: Int, action: () -> Unit) = label(text, 15f).apply {
        contentDescription = description
        this.background = round(background, 18)
        layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginStart = dp(6) }
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action() }
    }
    private fun chip(text: String) = label(text, 11f).apply {
        setPadding(dp(8), dp(5), dp(8), dp(5))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun draggable(view: View, onTap: (() -> Unit)?) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f; var moved = false
        view.setOnTouchListener { _, e ->
            val p = params ?: return@setOnTouchListener false
            val r = root ?: return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = p.x; startY = p.y; touchX = e.rawX; touchY = e.rawY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - touchX; val dy = e.rawY - touchY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) { moved = true; if (hidden) reveal() }
                    if (moved) {
                        val m = context.resources.displayMetrics
                        p.x = (startX + dx.toInt()).coerceIn(0, (m.widthPixels - r.width).coerceAtLeast(0))
                        p.y = (startY + dy.toInt()).coerceIn(0, (m.heightPixels - r.height).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(r, p) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) snap() else onTap?.invoke()
                    true
                }
                MotionEvent.ACTION_CANCEL -> { if (moved) snap(); true }
                else -> false
            }
        }
    }

    private fun snap() {
        val p = params ?: return; val r = root ?: return
        val width = context.resources.displayMetrics.widthPixels
        p.x = if (p.x + r.width / 2 < width / 2) dp(4) else (width - r.width - dp(4)).coerceAtLeast(0)
        runCatching { wm.updateViewLayout(r, p) }
        prefs.edit().putInt("x", p.x).putInt("y", p.y).apply()
    }

    private fun setMinimized(value: Boolean) {
        minimized = value
        panel?.visibility = if (value) View.GONE else View.VISIBLE
        mixerView?.visibility = if (!value && mixerOpen) View.VISIBLE else View.GONE
        bubble?.visibility = if (value) View.VISIBLE else View.GONE
        prefs.edit().putBoolean("minimized", value).apply()
        syncMeterTicker()
        root?.post { snap() }
    }

    private fun smallButton(text: String, description: String, action: () -> Unit) = label(text, 13f).apply {
        contentDescription = description
        background = round(Color.parseColor("#1A2233"), 12)
        setPadding(dp(9), dp(6), dp(9), dp(6))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(5) }
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action() }
    }
    private fun vuBar(): Pair<FrameLayout, View> {
        val fill = View(context).apply { setBackgroundColor(green)
            layoutParams = FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT) }
        val bar = FrameLayout(context).apply {
            background = round(Color.parseColor("#1C2332"), 5)
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(10)).apply { marginStart = dp(6) }
            addView(fill)
        }
        return bar to fill
    }
    private class MixerRow(val row: LinearLayout, val fill: View, val pct: TextView,
                           val muteBtn: TextView, val name: TextView)
    private fun mixerChannel(name: String, onStep: (Float) -> Unit, onMute: () -> Unit): MixerRow {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(3), dp(4), dp(3)) }
        val nameView = label(name, 11f, cyan).apply { layoutParams = LinearLayout.LayoutParams(dp(50), LinearLayout.LayoutParams.WRAP_CONTENT) }
        row.addView(nameView)
        val (bar, fill) = vuBar(); row.addView(bar)
        row.addView(smallButton("−", if (pt) "Baixar $name" else "Lower $name") { onStep(-0.1f) })
        val pct = label("100%", 11f, Color.WHITE, mono = true).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), LinearLayout.LayoutParams.WRAP_CONTENT) }
        row.addView(pct)
        row.addView(smallButton("+", if (pt) "Aumentar $name" else "Raise $name") { onStep(0.1f) })
        val muteBtn = smallButton(if (pt) "MUTAR" else "MUTE", if (pt) "Mutar $name" else "Mute $name", onMute)
        row.addView(muteBtn)
        return MixerRow(row, fill, pct, muteBtn, nameView)
    }
    private fun buildMixer(): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(8))
            background = round(Color.argb(235, 0, 0, 0), 20, 1, blue)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
            visibility = View.GONE
        }
        val voice = mixerChannel(if (pt) "VOZ" else "VOICE",
            onStep = { d -> MicService.voiceLevel = MixerMath.step(MicService.voiceLevel, d)
                // Manual voice adjustment wins over automatic balance, same as the in-app mixer.
                MicService.autoBalance = false; paintMixer() },
            onMute = { mute?.invoke(); paintMixer() })
        voiceFill = voice.fill; voicePct = voice.pct; voiceMuteBtn = voice.muteBtn
        box.addView(voice.row)
        val call = mixerChannel("CALL",
            onStep = { d -> MicService.callLevel = MixerMath.step(MicService.callLevel, d); paintMixer() },
            onMute = { MicService.callMuted = !MicService.callMuted; paintMixer() })
        callRow = call.row; callFill = call.fill; callPct = call.pct; callMuteBtn = call.muteBtn
        call.row.visibility = View.GONE // shown by render/paintMixer only when splitInternal
        box.addView(call.row)
        val game = mixerChannel(if (pt) "JOGO" else "GAME",
            onStep = { d -> MicService.gameLevel = MixerMath.step(MicService.gameLevel, d); paintMixer() },
            onMute = { MicService.internalMuted = !MicService.internalMuted; paintMixer() })
        gameFill = game.fill; gamePct = game.pct; gameMuteBtn = game.muteBtn; gameName = game.name
        box.addView(game.row)
        return box
    }

    fun show() {
        if (root != null) return
        val type = if (accessibilityOverlay) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val p = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT)
        p.gravity = Gravity.TOP or Gravity.START
        p.x = prefs.getInt("x", dp(8)); p.y = prefs.getInt("y", dp(96))
        params = p

        val r = LinearLayout(context)
        val panelView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(6), dp(6))
            background = round(Color.argb(235, 0, 0, 0), 26, 1, blue)
        }
        val grip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(6), dp(8))
            contentDescription = if (pt) "Arraste para mover os controles" else "Drag to move controls"
        }
        dot = circleDot(10).also { grip.addView(it) }
        timer = label("0:00", 15f, mono = true).also { grip.addView(it) }
        panelView.addView(grip)
        if (mute != null) micChip = chip("MIC").apply { setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); mute.invoke() } }.also { panelView.addView(it) }
        gameChip = chip(if (pt) "JOGO" else "GAME").apply { visibility = View.GONE }.also { panelView.addView(it) }
        panelView.addView(button("≡", if (pt) "Mixer de áudio" else "Audio mixer", Color.parseColor("#1A2233")) {
            mixerOpen = !mixerOpen; mixerView?.visibility = if (mixerOpen) View.VISIBLE else View.GONE
            syncMeterTicker()
            root?.post { snap() }
        })
        if (screen) toggle = button("❚❚", if (pt) "Pausar ou continuar" else "Pause or resume", Color.parseColor("#1A2233"), pause).also { panelView.addView(it) }
        panelView.addView(button("■", if (pt) "Parar gravação" else "Stop recording", red, stop))
        panelView.addView(button("◌", if (pt) "Deixar invisível" else "Make invisible", Color.TRANSPARENT) { setHidden(true) })
        panelView.addView(button("–", if (pt) "Minimizar" else "Minimize", Color.TRANSPARENT) { setMinimized(true) })

        val bubbleView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(12), dp(8))
            background = round(Color.argb(220, 0, 0, 0), 22, 2, red)
            contentDescription = if (pt) "Toque para abrir os controles do REK" else "Tap to open REK controls"
        }
        bubbleDot = circleDot(8).also { bubbleView.addView(it) }
        bubbleTimer = label("0:00", 12f, mono = true).also { bubbleView.addView(it) }

        r.orientation = LinearLayout.VERTICAL
        val mixer = buildMixer(); mixerView = mixer
        r.addView(panelView); r.addView(mixer); r.addView(bubbleView)
        panel = panelView; bubble = bubbleView; root = r
        draggable(grip) { setMinimized(true) }
        draggable(bubbleView) { bubbleTapped() }
        setMinimized(minimized || hidden)
        applyAlpha()
        wm.addView(r, p)
        syncMeterTicker()
    }

    /**
     * Repaints the mixer bars/labels from the latest backend sample. Called by the 50 ms
     * tick while the mixer is visible, once when it opens, and right after a -/+/mute tap
     * so the % and mute labels answer immediately. Peaks fall back to the slower
     * ProbeState values while a sample carries none for a channel; if samples stall
     * (paused/finalizing) the bars decay to silence instead of freezing lit.
     */
    private fun paintMixer() {
        val s = lastState ?: return
        if (root == null) return
        val levels = MicService.mixerLevels.value
        val now = SystemClock.uptimeMillis()
        if (levels.atMs != lastAtMs) { lastAtMs = levels.atMs; lastAtMsAt = now }
        val stamp = Triple(levels.atMs, s.voicePeakDb, s.playbackPeakDb)
        if (stamp != lastSampleStamp) { lastSampleStamp = stamp; lastSampleAt = now }
        val fresh = now - lastSampleAt <= 500L
        val levelsFresh = now - lastAtMsAt <= 500L
        fun target(samplePeak: Float?, fallbackPeak: Float?, level: Float, muted: Boolean): Float? =
            if (!fresh) null else MixerMath.postFader(
                if (levelsFresh) samplePeak ?: fallbackPeak else fallbackPeak, level, muted)
        fun paint(fill: View?, shownDb: Float?) {
            val f = fill ?: return
            val lp = f.layoutParams; lp.width = (dp(84) * MixerMath.fraction(shownDb)).toInt(); f.layoutParams = lp
            f.setBackgroundColor(when (MixerMath.zone(shownDb)) { 2 -> red; 1 -> amber; else -> green })
        }
        paint(voiceFill, voiceSmoother.update(target(levels.voicePeakDb, s.voicePeakDb, MicService.voiceLevel, s.micMuted), now))
        paint(callFill, callSmoother.update(target(levels.callPeakDb, s.callPeakDb, MicService.callLevel, MicService.callMuted), now))
        paint(gameFill, gameSmoother.update(target(levels.gamePeakDb, s.gamePeakDb ?: s.playbackPeakDb, MicService.gameLevel, MicService.internalMuted), now))
        val callVisibility = if (s.splitInternal) View.VISIBLE else View.GONE
        if (callRow?.visibility != callVisibility) { callRow?.visibility = callVisibility; root?.post { snap() } }
        // Without a separate call track the game row carries game + call together; say so.
        gameName?.text = when {
            s.splitInternal || s.shizuku?.contains("call") != true -> if (pt) "JOGO" else "GAME"
            else -> "J+CALL"
        }
        voicePct?.text = "${(MicService.voiceLevel * 100).toInt()}%"
        callPct?.text = "${(MicService.callLevel * 100).toInt()}%"
        gamePct?.text = "${(MicService.gameLevel * 100).toInt()}%"
        voiceMuteBtn?.text = if (s.micMuted) (if (pt) "ATIVAR" else "UNMUTE") else (if (pt) "MUTAR" else "MUTE")
        callMuteBtn?.text = if (MicService.callMuted) (if (pt) "ATIVAR" else "UNMUTE") else (if (pt) "MUTAR" else "MUTE")
        gameMuteBtn?.text = if (MicService.internalMuted) (if (pt) "ATIVAR" else "UNMUTE") else (if (pt) "MUTAR" else "MUTE")
    }

    private fun time(seconds: Long) = if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%d:%02d".format(seconds / 60, seconds % 60)

    /** Called on the main thread about every 250 ms by MicService. The mixer bars have
     *  their own 50 ms tick while visible (syncMeterTicker); render only keeps the
     *  timer/chips and the CALL row's visibility in step with the recording state. */
    fun render(s: ProbeState) {
        if (root == null) return
        lastState = s
        val text = time(s.seconds)
        if (text != lastText) { timer?.text = text; bubbleTimer?.text = text; lastText = text }
        val blink = s.paused || (System.currentTimeMillis() / 500) % 2 == 0L
        val dotColor = if (s.paused) amber else red
        listOfNotNull(dot, bubbleDot).forEach { (it.background as? GradientDrawable)?.setColor(dotColor); it.alpha = if (blink) 1f else 0.35f }
        toggle?.text = if (s.paused) "▶" else "❚❚"
        micChip?.let { chip ->
            when {
                s.micMuted -> { chip.text = if (pt) "MUDO" else "MUTED"; chip.setTextColor(Color.WHITE); chip.background = round(Color.parseColor("#7A1020"), 12) }
                s.silenced == true -> { chip.text = "MIC !"; chip.setTextColor(Color.BLACK); chip.background = round(amber, 12) }
                s.micSource == "-" -> { chip.text = "MIC ×"; chip.setTextColor(Color.WHITE); chip.background = round(dim, 12) }
                s.inputDb > -50f -> { chip.text = "MIC"; chip.setTextColor(Color.BLACK); chip.background = round(cyan, 12) }
                else -> { chip.text = "MIC"; chip.setTextColor(cyan); chip.background = round(Color.TRANSPARENT, 12, 1, cyan) }
            }
            chip.contentDescription = if (s.micMuted) (if (pt) "Reativar voz na gravação" else "Unmute recording microphone")
                else (if (pt) "Silenciar voz na gravação" else "Mute recording microphone")
        }
        gameChip?.let { chip ->
            chip.visibility = if (s.hasPlayback) View.VISIBLE else View.GONE
            val active = (s.playbackDb ?: -120f) > -60f
            chip.setTextColor(if (active) Color.BLACK else dim)
            chip.background = if (active) round(cyan, 12) else round(Color.TRANSPARENT, 12, 1, dim)
        }
        val callVisibility = if (s.splitInternal) View.VISIBLE else View.GONE
        if (callRow?.visibility != callVisibility) {
            callRow?.visibility = callVisibility
            if (mixerOpen && !minimized) root?.post { snap() }
        }
        bubble?.background = round(Color.argb(220, 0, 0, 0), 22, 2, dotColor)
        applyAlpha()
        syncMeterTicker()
    }

    fun close() {
        meterTicking = false; meterHandler.removeCallbacks(meterTick)
        root?.let { runCatching { wm.removeView(it) } }
        root = null; panel = null; bubble = null; dot = null; bubbleDot = null; timer = null; bubbleTimer = null; mixerView = null
        micChip = null; gameChip = null; toggle = null; params = null; lastState = null; mixerOpen = false
        voiceFill = null; callRow = null; callFill = null; gameFill = null
        voicePct = null; callPct = null; gamePct = null
        voiceMuteBtn = null; callMuteBtn = null; gameMuteBtn = null; gameName = null
        voiceSmoother.reset(); callSmoother.reset(); gameSmoother.reset()
        lastSampleStamp = null; lastAtMs = null
    }
}
