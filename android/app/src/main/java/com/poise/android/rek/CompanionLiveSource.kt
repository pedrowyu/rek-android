package com.poise.android.rek

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Single-use, in-process ownership transfer. Never serialize sockets or secrets. */
internal class CompanionLiveLease(val host: CompanionHost,val cameraPeer: CompanionPeer?,val programPeer: CompanionPeer?) {
    // Process-local only: no API key in intents, peer messages, or preferences.
    var chatConfig: LiveChatConfig? = null
    var remoteControls = false
    fun close() { chatConfig = null; host.close() }
}
internal object CompanionLiveHandoff {
    private val main = Handler(Looper.getMainLooper())
    private var token: String? = null
    private var lease: CompanionLiveLease? = null

    @Synchronized fun offer(value: CompanionLiveLease): String {
        lease?.close()
        val id = UUID.randomUUID().toString()
        token = id; lease = value
        main.postDelayed({ discard(id) },120_000L)
        return id
    }
    @Synchronized fun take(id: String?): CompanionLiveLease? {
        if (id == null || token != id) return null
        val result = lease
        token = null; lease = null
        return result
    }
    @Synchronized fun discard(id: String?) {
        if (id == null || token != id) return
        lease?.close(); lease = null; token = null
    }
}

/** Poll latest authenticated JPEG, not the phone screen. Expire stale or
 * preview-only frames and hide the GL layer, rather than freeze the image. */
internal class CompanionLiveSource(
    private val lease: CompanionLiveLease,
    private val onFrame: (Bitmap) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onBlank: () -> Unit
) {
    private val closed = AtomicBoolean(false)
    private val worker = HandlerThread("REK remote video").also { it.start() }
    private val handler = Handler(worker.looper)
    private val cameraId = requireNotNull(lease.cameraPeer).id
    private var last: CompanionCameraFrame? = null
    private var status = ""
    fun start() { handler.post { tick() } }
    private fun update(value: String) {
        if (value != status) { status = value; onStatus(value) }
    }
    private fun tick() {
        if (closed.get()) return
        try {
            val peer = lease.host.state.value.peers.firstOrNull { it.id == cameraId && it.status == "connected" && it.cameraAllowed }
            val candidate = lease.host.frames.value[cameraId]
            val frame = candidate?.takeIf { it.broadcastAllowed && SystemClock.elapsedRealtime()-it.receivedAt in 0L..1200L }
            if (peer == null || frame == null) {
                if (last != null) { last = null; onBlank() }
                update(if (peer == null) "disconnected" else if (candidate != null && !candidate.broadcastAllowed) "consent" else "waiting")
            } else if (last !== frame) {
                last = frame
                val image = frame.bitmap()
                if (image == null) { onBlank(); update("waiting") }
                else if (closed.get() || lease.host.frames.value[cameraId]?.broadcastAllowed != true) image.recycle()
                else { onFrame(image); update("active") }
            }
        } catch (_: Exception) { onBlank(); update("waiting") }
        if (!closed.get()) handler.postDelayed({ tick() },100)
    }
    fun close() {
        if (!closed.compareAndSet(false,true)) return
        handler.removeCallbacksAndMessages(null)
        worker.quitSafely()
    }
}

/** Serialized visibility/placement and bitmap ownership across the main and decode workers. */
internal class RemoteLayerBinding(private val layer: LiveVisualLayer, initial: LiveLayerPlacement) {
    private var closed = false
    private var id: Long? = null
    private var layout = initial.sanitized()

    @Synchronized fun submit(bitmap: Bitmap) {
        if (closed) { bitmap.recycle(); return }
        val generation = id ?: layer.begin(layout).also { id = it }
        layer.submit(bitmap,generation)
    }
    @Synchronized fun blank() {
        id = null
        layer.hide()
    }
    @Synchronized fun placement(value: LiveLayerPlacement) {
        layout = value.sanitized()
        if (!closed) layer.setPlacement(layout)
    }
    @Synchronized fun close() {
        closed = true
        blank()
    }
}
