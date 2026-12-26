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
 * Beta 22 side-strip floating panel (preview C, chosen by Pedro from previews A/B/C on
 * 2026-12-16; compacted 2026-12-17 after Pedro's A54 test — smaller strip, Invisible
 * right under REC/timer, open/close from the recording notification): a narrow vertical
 * strip docked to the left or right edge — REC + timer, Invisible, pause/resume, quick
 * voice mute, Mixer (opens the mixer card beside the strip, on the inner side), Stop,
 * minimize-to-bubble. Drag the REC/timer grip to move it:
 * it snaps to the nearest edge and the side/vertical position are remembered, so it can
 * stay clear of each game's action buttons in portrait and landscape.
 * Hosted as an accessibility overlay when REK Control is enabled, otherwise as an app overlay.
 * Never hides Android's own recording notification, and nothing of the panel is recorded
 * (same overlay guarantee as before; invisible mode stays fully transparent).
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
    private var voiceIcon: TextView? = null
    private var voiceLabel: TextView? = null
    private var voiceBtn: LinearLayout? = null
    private var mixerBtn: LinearLayout? = null
    private var toggle: TextView? = null
    private var toggleLabel: TextView? = null
    private var sideRight = prefs.getBoolean("side_right", true)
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
    private fun mixerVisible() = MicService.controlMode != "BASIC" && root != null && !panelClosed && mixerOpen && !minimized &&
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
    /** Closed from the recording notification: whole overlay gone (strip + bubble),
     *  recording untouched. Opening restores the strip visible (not minimized/hidden). */
    private var panelClosed = false
    fun isPanelOpen() = root != null && !panelClosed && !minimized && !hidden
    /** Existing user-visible assistive controls; never treat an invisible overlay as authorization. Main thread only. */
    fun isVisibleAccessibilityControls() = accessibilityOverlay && !panelClosed && !hidden && root?.isShown == true && root?.alpha == 1f
    /** Notification action: returns the new open state. */
    fun togglePanelFromNotification(): Boolean {
        if (root == null) return false
        if (isPanelOpen()) {
            panelClosed = true
            root?.visibility = View.GONE
            syncMeterTicker()
            return false
        }
        panelClosed = false
        hidden = false; revealUntil = 0L
        root?.visibility = View.VISIBLE
        setMinimized(false)
        applyAlpha()
        root?.post { dock() }
        syncMeterTicker()
        return true
    }

    private val cyan = Color.parseColor("#FF747B")
    private val blue = Color.parseColor("#D32D40")
    private val red = Color.parseColor("#FF4B55")
    private val amber = Color.parseColor("#FFB020")
    private val dim = Color.parseColor("#77777E")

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
                // Defer snap/tap until after this touch event finishes dispatching:
                // snap() reorders root children (removeAllViews + re-add) and tap
                // minimizes (GONE + reorder). Doing that synchronously inside the
                // grip's own touch handler detaches the touched view mid-gesture,
                // which crashed the app when dragging the strip to the left edge
                // (Pedro, A54, 2026-12-17). Posting runs it right after dispatch.
                MotionEvent.ACTION_UP -> {
                    if (moved) view.post { snap() } else view.post { onTap?.invoke() }
                    true
                }
                MotionEvent.ACTION_CANCEL -> { if (moved) view.post { snap() }; true }
                else -> false
            }
        }
    }

    /** After a drag: pick the side from the panel centre, dock to that edge, remember it. */
    private fun snap() {
        val p = params ?: return; val r = root ?: return
        val m = context.resources.displayMetrics
        // Judge by the strip/bubble centre, not the root: with the mixer card open the
        // root is almost screen-wide and its centre would barely move.
        val anchor = if (minimized) bubble else panel
        val anchorCenter = p.x + (anchor?.left ?: 0) + (anchor?.width ?: r.width) / 2
        sideRight = PanelPlacement.sideRight(anchorCenter, m.widthPixels)
        orderChildren()
        r.post { dock() }
    }
    /** Dock against the remembered side and clamp vertically (portrait and landscape). */
    private fun dock() {
        val p = params ?: return; val r = root ?: return
        val m = context.resources.displayMetrics
        p.x = PanelPlacement.xForSide(sideRight, m.widthPixels, r.width, dp(4))
        p.y = PanelPlacement.clampY(p.y, m.heightPixels, r.height, dp(4))
        runCatching { wm.updateViewLayout(r, p) }
        prefs.edit().putBoolean("side_right", sideRight).putInt("strip_y", p.y).apply()
    }
    /** Mixer card on the inner side of the strip (left of it when docked right). */
    private fun orderChildren() {
        val r = root ?: return; val strip = panel ?: return
        val mixer = mixerView; val bub = bubble
        val anchor = if (minimized && bub != null) bub else strip
        val desired = if (PanelPlacement.mixerBeforeStrip(sideRight))
            listOfNotNull(mixer, anchor) else listOfNotNull(anchor, mixer)
        val current = (0 until r.childCount).map { r.getChildAt(it) }
        if (current == desired) return // already in order: never detach views for nothing
        runCatching {
            r.removeAllViews()
            desired.forEach { if (it.parent == null) r.addView(it) }
        }
    }

    private fun setMinimized(value: Boolean) {
        minimized = value
        panel?.visibility = if (value) View.GONE else View.VISIBLE
        mixerView?.visibility = if (!value && mixerOpen) View.VISIBLE else View.GONE
        bubble?.visibility = if (value) View.VISIBLE else View.GONE
        prefs.edit().putBoolean("minimized", value).apply()
        orderChildren()
        syncMeterTicker()
        root?.post { dock() }
    }

    private fun smallButton(text: String, description: String, action: () -> Unit) = label(text, 11f).apply {
        contentDescription = description
        background = round(Color.parseColor("#19191D"), 12)
        setPadding(dp(7), dp(5), dp(7), dp(5))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(5) }
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action() }
    }
    private fun vuBar(): Pair<FrameLayout, View> {
        val fill = View(context).apply { setBackgroundColor(green)
            layoutParams = FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT) }
        val bar = FrameLayout(context).apply {
            background = round(Color.parseColor("#2D2D33"), 5)
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(9)).apply { marginStart = dp(6) }
            addView(fill)
        }
        return bar to fill
    }
    private class MixerRow(val row: LinearLayout, val fill: View, val pct: TextView,
                           val muteBtn: TextView, val name: TextView)
    private fun mixerChannel(name: String, onStep: (Float) -> Unit, onMute: () -> Unit): MixerRow {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(2), dp(3), dp(2)) }
        val nameView = label(name, 10f, cyan).apply { layoutParams = LinearLayout.LayoutParams(dp(40), LinearLayout.LayoutParams.WRAP_CONTENT) }
        row.addView(nameView)
        val (bar, fill) = vuBar(); row.addView(bar)
        row.addView(smallButton("−", if (pt) "Baixar $name" else "Lower $name") { onStep(-0.1f) })
        val pct = label("100%", 10f, Color.WHITE, mono = true).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT) }
        row.addView(pct)
        row.addView(smallButton("+", if (pt) "Aumentar $name" else "Raise $name") { onStep(0.1f) })
        val muteBtn = smallButton(if (pt) "MUTAR" else "MUTE", if (pt) "Mutar $name" else "Mute $name", onMute)
        row.addView(muteBtn)
        return MixerRow(row, fill, pct, muteBtn, nameView)
    }
    /** One strip entry: round-ish icon over a tiny label, like preview C. Returns the
     *  container; icon/label are exposed so render() can repaint state (pause, mute). */
    private fun stripButton(icon: String, text: String, description: String, background: Int,
                            action: () -> Unit): Triple<LinearLayout, TextView, TextView> {
        val iconView = label(icon, 14f).apply {
            this.background = round(background, 18)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            gravity = Gravity.CENTER
        }
        val textView = label(text, 8f, Color.parseColor("#D3D3D7")).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) }
        }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(1), dp(3), dp(1), dp(3))
            layoutParams = LinearLayout.LayoutParams(dp(46), LinearLayout.LayoutParams.WRAP_CONTENT)
            contentDescription = description
            addView(iconView); addView(textView)
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action() }
        }
        return Triple(box, iconView, textView)
    }
    private fun buildMixer(): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(5), dp(6), dp(6))
            background = round(Color.argb(235, 0, 0, 0), 20, 1, blue)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6); marginEnd = dp(6) }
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
            onMute = { MicService.toggleCallMute(); paintMixer() })
        callRow = call.row; callFill = call.fill; callPct = call.pct; callMuteBtn = call.muteBtn
        call.row.visibility = View.GONE // shown by render/paintMixer only when splitInternal
        box.addView(call.row)
        val game = mixerChannel(if (pt) "JOGO" else "GAME",
            onStep = { d -> MicService.gameLevel = MixerMath.step(MicService.gameLevel, d); paintMixer() },
            onMute = { MicService.toggleInternalMute(); paintMixer() })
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
        p.x = dp(4); p.y = prefs.getInt("strip_y", dp(120))
        params = p

        val r = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        // Side strip (preview C): REC + timer grip, then icon+label entries.
        val panelView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(3), dp(7), dp(3), dp(6))
            background = round(Color.argb(235, 0, 0, 0), 22, 1, cyan)
            layoutParams = LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val grip = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(2), dp(2), dp(4))
            contentDescription = if (pt) "Arraste para mover o painel, toque para minimizar" else "Drag to move the panel, tap to minimize"
        }
        dot = circleDot(9).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = 0 }.also { grip.addView(it) }
        grip.addView(label("REC", 9f, red).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) }
        })
        timer = label("0:00", 11f, mono = true).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) }
        }.also { grip.addView(it) }
        panelView.addView(grip)
        panelView.addView(stripButton("◌", if (pt) "Invisível" else "Invisible",
            if (pt) "Deixar invisível" else "Make invisible", Color.parseColor("#19191D")) { setHidden(true) }.first)
        if (screen) {
            val (box, icon, text) = stripButton("❚❚", if (pt) "Pausar" else "Pause",
                if (pt) "Pausar ou continuar" else "Pause or resume", blue, pause)
            toggle = icon; toggleLabel = text; panelView.addView(box)
        }
        if (mute != null) {
            val (box, icon, text) = stripButton("🎙", if (pt) "Voz" else "Voice",
                if (pt) "Silenciar voz na gravação" else "Mute recording microphone",
                Color.parseColor("#19191D")) { mute.invoke() }
            voiceBtn = box; voiceIcon = icon; voiceLabel = text; panelView.addView(box)
        }
        val (mixerBox, _, _) = stripButton("≡", "Mixer",
            if (pt) "Mixer de áudio" else "Audio mixer", Color.parseColor("#19191D")) {
            mixerOpen = !mixerOpen
            mixerView?.visibility = if (mixerOpen && !minimized) View.VISIBLE else View.GONE
            paintMixerButton()
            syncMeterTicker()
            root?.post { dock() }
        }
        mixerBtn = mixerBox; panelView.addView(mixerBox)
        panelView.addView(stripButton("■", if (pt) "Parar" else "Stop",
            if (pt) "Parar gravação" else "Stop recording", red, stop).first)

        val bubbleView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = round(Color.argb(220, 0, 0, 0), 22, 2, red)
            contentDescription = if (pt) "Toque para abrir os controles do REK" else "Tap to open REK controls"
        }
        bubbleDot = circleDot(8).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = 0 }.also { bubbleView.addView(it) }
        bubbleTimer = label("0:00", 10f, mono = true).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) }
        }.also { bubbleView.addView(it) }

        val mixer = buildMixer(); mixerView = mixer
        panel = panelView; bubble = bubbleView; root = r
        orderChildren()
        draggable(grip) { setMinimized(true) } // tap REC/timer to minimize to the bubble
        draggable(bubbleView) { bubbleTapped() }
        setMinimized(minimized || hidden)
        paintMixerButton()
        applyAlpha()
        wm.addView(r, p)
        r.post { dock() }
        syncMeterTicker()
    }

    /**
     * Repaints the mixer bars/labels from the latest backend sample. Called by the 50 ms
     * tick while the mixer is visible, once when it opens, and right after a -/+/mute tap
     * so the % and mute labels answer immediately. Peaks fall back to the slower
     * ProbeState values while a sample carries none for a channel; if samples stall
     * (paused/finalizing) the bars decay to silence instead of freezing lit.
     */
    private fun paintMixerButton() {
        mixerBtn?.background = if (mixerOpen) round(Color.parseColor("#41141C"), 16, 1, cyan) else null
    }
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
            val lp = f.layoutParams; lp.width = (dp(52) * MixerMath.fraction(shownDb)).toInt(); f.layoutParams = lp
            f.setBackgroundColor(when (MixerMath.zone(shownDb)) { 2 -> red; 1 -> amber; else -> green })
        }
        paint(voiceFill, voiceSmoother.update(target(levels.voicePeakDb, s.voicePeakDb, MicService.voiceLevel, s.micMuted), now))
        paint(callFill, callSmoother.update(target(levels.callPeakDb, s.callPeakDb, MicService.callLevel, MicService.callMuted), now))
        paint(gameFill, gameSmoother.update(target(levels.gamePeakDb, s.gamePeakDb ?: s.playbackPeakDb, MicService.gameLevel * MicService.currentMediaGain, MicService.internalMuted), now))
        val callVisibility = if (s.splitInternal) View.VISIBLE else View.GONE
        if (callRow?.visibility != callVisibility) { callRow?.visibility = callVisibility; root?.post { dock() } }
        // Without a separate call track the game row carries game + call together; say so.
        gameName?.text = when {
            s.splitInternal || s.shizuku?.contains("call") != true -> if (pt) "JOGO" else "GAME"
            else -> "J+CALL"
        }
        voicePct?.text = "${(MicService.voiceLevel * 100).toInt()}%"
        callPct?.text = "${(MicService.callLevel * 100).toInt()}%"
        gamePct?.text = "${(MicService.gameLevel * MicService.currentMediaGain * 100).toInt()}%"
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
        toggleLabel?.text = if (s.paused) (if (pt) "Retomar" else "Resume") else (if (pt) "Pausar" else "Pause")
        voiceBtn?.let { box ->
            when {
                s.micMuted -> { voiceIcon?.text = "✕"; voiceIcon?.setTextColor(Color.WHITE)
                    voiceIcon?.background = round(Color.parseColor("#7A1020"), 18)
                    voiceLabel?.text = if (pt) "Mudo" else "Muted" }
                s.callBlocked || s.silenced == true -> { voiceIcon?.text = "!"; voiceIcon?.setTextColor(Color.BLACK)
                    voiceIcon?.background = round(amber, 18); voiceLabel?.text = if(s.callBlocked) "Call" else if(pt) "Voz" else "Voice" }
                s.micSource == "-" -> { voiceIcon?.text = "×"; voiceIcon?.setTextColor(Color.WHITE)
                    voiceIcon?.background = round(dim, 18); voiceLabel?.text = if (pt) "Voz" else "Voice" }
                s.inputDb > -50f -> { voiceIcon?.text = "🎙"; voiceIcon?.setTextColor(Color.BLACK)
                    voiceIcon?.background = round(cyan, 18); voiceLabel?.text = if(s.inCall) "Call" else "Solo" }
                else -> { voiceIcon?.text = "🎙"; voiceIcon?.setTextColor(cyan)
                    voiceIcon?.background = round(Color.parseColor("#19191D"), 18)
                    voiceLabel?.text = if(s.inCall) "Call" else "Solo" }
            }
            box.contentDescription = if (s.micMuted) (if (pt) "Reativar voz na gravação" else "Unmute recording microphone")
                else (if (pt) "Silenciar voz na gravação" else "Mute recording microphone")
        }
        // Rotation / size change: keep the whole strip on screen on its remembered side.
        params?.let { prm ->
            val m = context.resources.displayMetrics
            val r = root
            if (r != null && r.width > 0 && (prm.x < 0 || prm.x + r.width > m.widthPixels ||
                    prm.y < 0 || prm.y + r.height > m.heightPixels)) r.post { dock() }
        }
        val callVisibility = if (s.splitInternal) View.VISIBLE else View.GONE
        if (callRow?.visibility != callVisibility) {
            callRow?.visibility = callVisibility
            if (mixerOpen && !minimized) root?.post { dock() }
        }
        bubble?.background = round(Color.argb(220, 0, 0, 0), 22, 2, dotColor)
        applyAlpha()
        syncMeterTicker()
    }

    fun close() {
        meterTicking = false; meterHandler.removeCallbacks(meterTick)
        root?.let { runCatching { wm.removeView(it) } }
        root = null; panel = null; bubble = null; dot = null; bubbleDot = null; timer = null; bubbleTimer = null; mixerView = null
        voiceBtn = null; voiceIcon = null; voiceLabel = null; mixerBtn = null; toggle = null; toggleLabel = null; params = null; lastState = null; mixerOpen = false
        voiceFill = null; callRow = null; callFill = null; gameFill = null
        voicePct = null; callPct = null; gamePct = null
        voiceMuteBtn = null; callMuteBtn = null; gameMuteBtn = null; gameName = null
        panelClosed = false
        voiceSmoother.reset(); callSmoother.reset(); gameSmoother.reset()
        lastSampleStamp = null; lastAtMs = null
    }
}
