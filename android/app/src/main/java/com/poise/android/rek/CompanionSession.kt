package com.poise.android.rek

import android.os.SystemClock
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

internal data class CompanionAddress(val ip: String, val network: String)

internal object CompanionNetworks {
    fun addresses(): List<CompanionAddress> = runCatching {
        val results = mutableListOf<CompanionAddress>()
        val networks = NetworkInterface.getNetworkInterfaces()
        while (networks != null && networks.hasMoreElements()) {
            val network = networks.nextElement()
            if (!network.isUp || network.isLoopback) continue
            val addresses = network.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                val ip = address.hostAddress.orEmpty()
                if (address is Inet4Address && CompanionProtocol.isLocalIpv4(ip))
                    results += CompanionAddress(ip,network.name)
            }
        }
        results.distinctBy { it.ip }.sortedWith(compareBy<CompanionAddress> {
            if (it.network.startsWith("wlan") || it.network.startsWith("ap")) 0 else 1
        }.thenBy { it.ip })
    }.getOrDefault(emptyList())
}

internal data class CompanionHostState(val phase: String = "opening",
    val invite: CompanionInvite? = null, val expiresAt: Long = 0L,
    val peers: List<CompanionPeer> = emptyList())

/** Local pairing and bounded camera preview. Each invitation is valid for two minutes and
 * can authenticate exactly one socket. Separate host approval is still required.
 * Eight concurrent sockets is a resource guard for this beta, not a paid limit. */
internal class CompanionHost(private val address: String) {
    companion object {
        const val INVITE_MS = 120_000L
        const val MAX_SOCKETS = 8
    }

    private class Session(val socket: SSLSocket) {
        val id = UUID.randomUUID().toString()
        val approval = CountDownLatch(1)
        @Volatile var decision: Boolean? = null
        var peer: CompanionPeer? = null
        var lastFrameAt = 0L
        var lastControlAt = 0L
    }

    private val lock = Any()
    private val stopped = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val workers = Executors.newFixedThreadPool(MAX_SOCKETS)
    private val sessions = LinkedHashMap<String,Session>()
    private val mutable = MutableStateFlow(CompanionHostState())
    val state: StateFlow<CompanionHostState> = mutable
    private val mutableFrames = MutableStateFlow<Map<String,CompanionCameraFrame>>(emptyMap())
    val frames: StateFlow<Map<String,CompanionCameraFrame>> = mutableFrames
    private var listener: SSLServerSocket? = null
    private var identity: CompanionIdentity? = null
    private var invitation: CompanionInvite? = null
    private var expiration = 0L
    private var phase = "opening"
    private var sealedRoles: CompanionLiveRoles? = null
    private var programEnabled = false
    private var programDemandAt = 0L
    private var latestProgram: CompanionCameraFrame? = null
    private var controlHandler: ((String) -> Unit)? = null
    private var chatEnabled = false
    private var latestChat = CompanionChatSnapshot("off")

    fun start() {
        if (!started.compareAndSet(false,true) || stopped.get()) return
        Thread({ serve() },"REK companion host").start()
    }

    private fun publish() {
        mutable.value = CompanionHostState(phase,invitation,expiration,sessions.values.mapNotNull { it.peer })
    }

    fun newInvite() = synchronized(lock) {
        val server = listener ?: return@synchronized
        val key = identity ?: return@synchronized
        if (stopped.get() || phase != "ready" || sealedRoles != null) return@synchronized
        invitation = CompanionInvite.create(address,server.localPort,key.fingerprint)
        expiration = SystemClock.elapsedRealtime()+INVITE_MS
        publish()
    }

    private fun expire() = synchronized(lock) {
        if (invitation != null && SystemClock.elapsedRealtime() >= expiration) {
            invitation = null; expiration = 0; publish()
        }
    }

    private fun consume(secret: ByteArray): Boolean = synchronized(lock) {
        val current = invitation
        if (stopped.get() || current == null || SystemClock.elapsedRealtime() >= expiration ||
            !CompanionProtocol.equal(current.secret,secret)) return@synchronized false
        invitation = null; expiration = 0; publish(); true
    }

    private fun serve() {
        var key: CompanionIdentity? = null
        var server: SSLServerSocket? = null
        try {
            require(CompanionNetworks.addresses().any { it.ip == address })
            val created = CompanionIdentity.create()
            key = created
            val socket = created.tls.serverSocketFactory.createServerSocket() as SSLServerSocket
            server = socket
            socket.reuseAddress = false
            socket.needClientAuth = false
            socket.enabledProtocols = socket.supportedProtocols.filter { it=="TLSv1.2" || it=="TLSv1.3" }.toTypedArray()
            socket.soTimeout = 1000
            socket.bind(InetSocketAddress(InetAddress.getByName(address),0),MAX_SOCKETS)
            synchronized(lock) {
                if (stopped.get()) return
                identity = created; listener = socket; phase = "ready"; publish()
            }
            newInvite()
            while (!stopped.get()) {
                expire()
                val peer = try { socket.accept() as SSLSocket } catch (_: SocketTimeoutException) { continue }
                val accepted = synchronized(lock) {
                    if (stopped.get() || sealedRoles != null || sessions.size >= MAX_SOCKETS ||
                        !CompanionProtocol.isLocalIpv4(peer.inetAddress.hostAddress.orEmpty())) null
                    else Session(peer).also { sessions[it.id] = it }
                }
                if (accepted == null) { runCatching { peer.close() }; continue }
                try { workers.execute { handshake(accepted) } }
                catch (_: Exception) { remove(accepted) }
            }
        } catch (_: Exception) {
            synchronized(lock) { if (!stopped.get()) { phase = "error"; publish() } }
        } finally {
            runCatching { server?.close() }
            synchronized(lock) {
                listener = null; identity = null; invitation = null; expiration = 0
                sessions.values.forEach { it.approval.countDown(); runCatching { it.socket.close() } }
                sessions.clear()
                mutableFrames.value = emptyMap()
                if (stopped.get()) phase = "closed"
                publish()
            }
            workers.shutdownNow()
            key?.close()
        }
    }

    private fun handshake(session: Session) {
        val socket = session.socket
        try {
            socket.soTimeout = 8000
            CompanionTls.restrict(socket)
            socket.startHandshake()
            val input = DataInputStream(socket.inputStream)
            val output = DataOutputStream(socket.outputStream)
            val (secret,name) = CompanionProtocol.readHello(input)
            val authenticated = consume(secret)
            secret.fill(0)
            if (!authenticated) { CompanionProtocol.writeMessage(output,CompanionProtocol.DENIED); return }
            synchronized(lock) {
                if (stopped.get() || sessions[session.id] !== session) return
                session.peer = CompanionPeer(session.id,name,socket.inetAddress.hostAddress.orEmpty())
                publish()
            }
            val approved = session.approval.await(45,TimeUnit.SECONDS) && session.decision == true && !stopped.get()
            if (!approved) { CompanionProtocol.writeMessage(output,CompanionProtocol.DENIED); return }
            synchronized(lock) {
                if (sessions[session.id] !== session || stopped.get()) return
                session.peer = session.peer?.copy(status = "connected")
                publish()
            }
            CompanionProtocol.writeMessage(output,CompanionProtocol.APPROVED)
            socket.soTimeout = 9000
            while (!stopped.get()) {
                val message = input.readUnsignedByte()
                when (message) {
                    CompanionProtocol.PING -> CompanionProtocol.writeMessage(output,
                        if (cameraAllowed(session)) CompanionProtocol.CAMERA_ALLOWED else CompanionProtocol.PONG)
                    CompanionProtocol.CAMERA_FRAME, CompanionProtocol.CAMERA_LIVE_FRAME -> {
                        val jpeg = CompanionProtocol.readJpeg(input)
                        if (!cameraAllowed(session)) {
                            CompanionProtocol.writeMessage(output,CompanionProtocol.CAMERA_DENIED)
                            continue
                        }
                        val now = SystemClock.elapsedRealtime()
                        // Enforce the rate even for modified clients.
                        require(now - session.lastFrameAt >= 60L)
                        session.lastFrameAt = now
                        require(CompanionCameraFrame.validJpeg(jpeg))
                        val accepted = synchronized(lock) {
                            if (!cameraAllowed(session)) false
                            else {
                                mutableFrames.value = mutableFrames.value + (session.id to CompanionCameraFrame(jpeg,now,message == CompanionProtocol.CAMERA_LIVE_FRAME))
                                true
                            }
                        }
                        CompanionProtocol.writeMessage(output,if (accepted) CompanionProtocol.CAMERA_ACK else CompanionProtocol.CAMERA_DENIED)
                    }
                    CompanionProtocol.CONTROL_STATUS -> {
                        val allowed = synchronized(lock) {
                            controlHandler != null && sealedRoles?.programAllowed(session.id) == true &&
                                sessions[session.id] === session && session.peer?.status == "connected"
                        }
                        CompanionProtocol.writeControlResult(output,allowed)
                    }
                    CompanionProtocol.CONTROL_REQUEST -> {
                        val command = input.readUTF()
                        val allowed = synchronized(lock) {
                            val action = controlHandler
                            val now = SystemClock.elapsedRealtime()
                            if (action != null && sealedRoles?.programAllowed(session.id) == true &&
                                sessions[session.id] === session && session.peer?.status == "connected" &&
                                command in LiveRemoteCommands.ALL && now-session.lastControlAt >= 500L) {
                                session.lastControlAt = now
                                action(command)
                                true
                            } else false
                        }
                        CompanionProtocol.writeControlResult(output,allowed)
                    }
                    CompanionProtocol.CHAT_PULL -> {
                        val snapshot = synchronized(lock) {
                            if (chatEnabled && sealedRoles?.programAllowed(session.id) == true &&
                                sessions[session.id] === session && session.peer?.status == "connected")
                                latestChat
                            else CompanionChatSnapshot("off")
                        }
                        CompanionProtocol.writeChat(output,snapshot)
                    }
                    CompanionProtocol.PROGRAM_PULL -> {
                        val jpeg = synchronized(lock) {
                            if (programEnabled && sealedRoles?.programAllowed(session.id) == true && sessions[session.id] === session &&
                                session.peer?.status == "connected") {
                                val now = SystemClock.elapsedRealtime()
                                programDemandAt = now
                                latestProgram?.takeIf { now-it.receivedAt in 0L..1000L }?.jpeg
                            } else null
                        }
                        CompanionProtocol.writeProgram(output,jpeg)
                    }
                    CompanionProtocol.CAMERA_STOP -> {
                        synchronized(lock) { mutableFrames.value = mutableFrames.value - session.id }
                        CompanionProtocol.writeMessage(output,CompanionProtocol.PONG)
                    }
                    CompanionProtocol.BYE -> return
                    else -> return // No remote commands enabled.
                }
            }
        } catch (_: Exception) { /* Generic disconnect; never log credentials. */ }
        finally { remove(session) }
    }

    private fun cameraAllowed(session: Session): Boolean = synchronized(lock) {
        !stopped.get() && sessions[session.id] === session &&
            session.peer?.status == "connected" && session.peer?.cameraAllowed == true &&
            (sealedRoles == null || sealedRoles?.cameraAllowed(session.id) == true)
    }

    /** Seal membership atomically; validate both independently selected roles
     * before mutating the session. Close only peers not selected for either role. */
    fun sealForLive(cameraId: String?,programId: String?): CompanionLiveSelection? = synchronized(lock) {
        val roles = CompanionLiveRoles(cameraId,programId)
        if (stopped.get() || phase != "ready" || sealedRoles != null || roles.ids.isEmpty()) return@synchronized null
        val camera = cameraId?.let { sessions[it]?.peer }
        val program = programId?.let { sessions[it]?.peer }
        if (cameraId != null && (camera?.status != "connected" || camera.cameraAllowed != true)) return@synchronized null
        if (programId != null && program?.status != "connected") return@synchronized null
        sealedRoles = roles
        invitation = null; expiration = 0
        sessions.values.filter { it.id !in roles.ids }.forEach {
            sessions.remove(it.id)
            it.decision = false
            it.approval.countDown()
            runCatching { it.socket.close() }
        }
        sessions.values.forEach { session ->
            if (!roles.cameraAllowed(session.id))
                session.peer = session.peer?.copy(cameraAllowed = false)
        }
        mutableFrames.value = mutableFrames.value.filterKeys { roles.cameraAllowed(it) }
        publish()
        CompanionLiveSelection(camera,program)
    }

    fun setControls(handler: ((String) -> Unit)?) = synchronized(lock) {
        val peer = sealedRoles?.programId
        controlHandler = handler.takeIf { peer != null && sessions[peer]?.peer?.status == "connected" && !stopped.get() }
    }

    fun setChatEnabled(enabled: Boolean) = synchronized(lock) {
        val id = sealedRoles?.programId
        chatEnabled = enabled && id != null && sessions[id]?.peer?.status == "connected" && !stopped.get()
        latestChat = CompanionChatSnapshot(if (chatEnabled) "waiting" else "off")
    }

    fun offerChat(snapshot: CompanionChatSnapshot) = synchronized(lock) {
        if (chatEnabled && !stopped.get()) latestChat = snapshot.copy(messages = snapshot.messages.takeLast(30))
    }

    fun setProgramEnabled(enabled: Boolean) = synchronized(lock) {
        val id = sealedRoles?.programId
        programEnabled = enabled && id != null && sessions[id]?.peer?.status == "connected" && !stopped.get()
        programDemandAt = 0L
        latestProgram = null
    }

    fun needsProgram(): Boolean = synchronized(lock) {
        val id = sealedRoles?.programId
        val now = SystemClock.elapsedRealtime()
        programEnabled && id != null && sessions[id]?.peer?.status == "connected" &&
            programDemandAt > 0L && now-programDemandAt in 0L..1600L
    }

    fun offerProgram(jpeg: ByteArray) = synchronized(lock) {
        if (needsProgram() && jpeg.size in 4..CompanionProtocol.MAX_JPEG)
            latestProgram = CompanionCameraFrame(jpeg,SystemClock.elapsedRealtime())
    }

    fun allowCamera(id: String,allow: Boolean) = synchronized(lock) {
        if (sealedRoles != null) return@synchronized
        val session = sessions[id] ?: return@synchronized
        val peer = session.peer ?: return@synchronized
        if (peer.status != "connected") return@synchronized
        session.peer = peer.copy(cameraAllowed = allow)
        if (!allow) mutableFrames.value = mutableFrames.value - id
        publish()
    }

    fun approve(id: String,allow: Boolean) = synchronized(lock) {
        val session = sessions[id] ?: return@synchronized
        if (session.peer?.status != "pending" || session.decision != null) return@synchronized
        session.decision = allow
        session.approval.countDown()
    }

    fun revoke(id: String) {
        val session = synchronized(lock) {
            if (sealedRoles?.programAllowed(id) == true) {
                programEnabled = false; programDemandAt = 0L; latestProgram = null
                chatEnabled = false; latestChat = CompanionChatSnapshot("off"); controlHandler = null
            }
            mutableFrames.value = mutableFrames.value - id
            sessions.remove(id)?.also { it.decision = false; it.approval.countDown(); publish() }
        }
        runCatching { session?.socket?.close() }
    }

    private fun remove(session: Session) {
        synchronized(lock) {
            sessions.remove(session.id)
            if (sealedRoles?.programAllowed(session.id) == true) {
                programEnabled = false; programDemandAt = 0L; latestProgram = null
                chatEnabled = false; latestChat = CompanionChatSnapshot("off"); controlHandler = null
            }
            mutableFrames.value = mutableFrames.value - session.id
            publish()
        }
        runCatching { session.socket.close() }
    }

    fun close() {
        if (!stopped.compareAndSet(false,true)) return
        synchronized(lock) {
            phase = "closed"; invitation = null; expiration = 0
            chatEnabled = false; latestChat = CompanionChatSnapshot("off"); controlHandler = null
            runCatching { listener?.close() }
            sessions.values.forEach { it.decision = false; it.approval.countDown(); runCatching { it.socket.close() } }
            sessions.clear(); mutableFrames.value = emptyMap(); publish()
        }
        workers.shutdownNow()
    }
}

/** One immutable compressed frame per peer; not persisted or logged. */
internal class CompanionCameraFrame(val jpeg: ByteArray,val receivedAt: Long,val broadcastAllowed: Boolean = false) {
    companion object {
        fun validJpeg(bytes: ByteArray): Boolean {
            if (bytes.size !in 4..CompanionProtocol.MAX_JPEG) return false
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            return bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..640 &&
                bounds.outHeight in 1..640 && bounds.outWidth.toLong()*bounds.outHeight <= 640L*480L
        }
    }
    fun bitmap(): Bitmap? = if (validJpeg(jpeg)) BitmapFactory.decodeByteArray(jpeg,0,jpeg.size) else null
}

internal data class CompanionClientState(val phase: String = "connecting",val rttMs: Long? = null,
    val cameraAllowed: Boolean = false,val cameraStatus: String = "off",val programRequested: Boolean = false,
    val chatRequested: Boolean = false,val controlsAllowed: Boolean = false,val controlResult: String = "")

/** TLS pin verification happens before sending the one-time secret. A fresh
 * invitation and host approval are required after every disconnect. */
internal class CompanionClient(private val invitation: CompanionInvite,private val name: String) {
    private val stopped = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val lock = Any()
    private var socket: SSLSocket? = null
    private var worker: Thread? = null
    private var camera: LiveCameraSource? = null
    private var cameraGeneration = 0L
    private var latestJpeg: ByteArray? = null
    private var stopPending = false
    private var allowBroadcast = false
    // Reuse outgoing JPEGs for the local preview; no second capture or encoder.
    private val localCameraMutable = MutableStateFlow<CompanionCameraFrame?>(null)
    val localCamera: StateFlow<CompanionCameraFrame?> = localCameraMutable
    private val programMutable = MutableStateFlow<CompanionCameraFrame?>(null)
    val program: StateFlow<CompanionCameraFrame?> = programMutable
    private var programEpoch = 0L
    private var chatEpoch = 0L
    private var pendingControl: String? = null
    private val chatMutable = MutableStateFlow(CompanionChatSnapshot("off"))
    val chat: StateFlow<CompanionChatSnapshot> = chatMutable
    private val mutable = MutableStateFlow(CompanionClientState())
    val state: StateFlow<CompanionClientState> = mutable

    private fun status(phase: String,rtt: Long? = null) = synchronized(lock) {
        if (!stopped.get()) mutable.value = mutable.value.copy(phase = phase,rttMs = rtt)
    }

    fun requestProgram(value: Boolean) = synchronized(lock) {
        if (stopped.get() || mutable.value.phase != "connected") return@synchronized
        programEpoch++
        mutable.value = mutable.value.copy(programRequested = value)
        programMutable.value = null
    }

    fun requestControl(command: String) = synchronized(lock) {
        if (!stopped.get() && mutable.value.phase == "connected" && mutable.value.controlsAllowed &&
            command in LiveRemoteCommands.ALL && pendingControl == null) {
            pendingControl = command
            mutable.value = mutable.value.copy(controlResult = "pending")
        }
    }

    fun requestChat(value: Boolean) = synchronized(lock) {
        if (stopped.get() || mutable.value.phase != "connected") return@synchronized
        chatEpoch++
        mutable.value = mutable.value.copy(chatRequested = value)
        chatMutable.value = CompanionChatSnapshot(if (value) "waiting" else "off")
    }

    private fun pullChat(input: DataInputStream,output: DataOutputStream) {
        val epoch = synchronized(lock) {
            if (!mutable.value.chatRequested || stopped.get()) return
            chatEpoch
        }
        CompanionProtocol.writeMessage(output,CompanionProtocol.CHAT_PULL)
        val snapshot = CompanionProtocol.readChat(input)
        synchronized(lock) {
            if (!stopped.get() && chatEpoch == epoch && mutable.value.chatRequested)
                chatMutable.value = snapshot
        }
    }

    private fun pullProgram(input: DataInputStream,output: DataOutputStream) {
        val epoch = synchronized(lock) {
            if (!mutable.value.programRequested || stopped.get()) return
            programEpoch
        }
        CompanionProtocol.writeMessage(output,CompanionProtocol.PROGRAM_PULL)
        val frame = when (input.readUnsignedByte()) {
            CompanionProtocol.PROGRAM_FRAME -> {
                val jpeg = CompanionProtocol.readJpeg(input)
                require(CompanionCameraFrame.validJpeg(jpeg))
                CompanionCameraFrame(jpeg,SystemClock.elapsedRealtime())
            }
            CompanionProtocol.PROGRAM_EMPTY -> null
            else -> error("Invalid program response")
        }
        synchronized(lock) {
            if (!stopped.get() && programEpoch == epoch && mutable.value.programRequested)
                programMutable.value = frame
        }
    }

    private fun setCameraAllowed(allow: Boolean) = synchronized(lock) {
        if (stopped.get()) return@synchronized
        mutable.value = mutable.value.copy(cameraAllowed = allow)
        if (!allow) stopCameraLocked("off")
    }

    /** Only a local UI action can call this. No incoming request starts a camera. */
    fun startCamera(context: Context,config: LiveCameraConfig,broadcast: Boolean = false) = synchronized(lock) {
        if (stopped.get() || camera != null || mutable.value.phase != "connected" ||
            !mutable.value.cameraAllowed || context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            return@synchronized
        val id = ++cameraGeneration
        allowBroadcast = broadcast
        latestJpeg = null
        localCameraMutable.value = null
        mutable.value = mutable.value.copy(cameraStatus = "opening")
        try {
            val source = LiveCameraSource(context.applicationContext,config, { frame ->
                try {
                    val valid = synchronized(lock) { !stopped.get() && id == cameraGeneration && mutable.value.cameraAllowed }
                    if (valid) {
                        val bytes = ByteArrayOutputStream()
                        if (frame.compress(Bitmap.CompressFormat.JPEG,65,bytes)) {
                            val jpeg = bytes.toByteArray()
                            if (jpeg.size <= CompanionProtocol.MAX_JPEG) synchronized(lock) {
                                if (!stopped.get() && id == cameraGeneration && mutable.value.cameraAllowed) {
                                    latestJpeg = jpeg
                                    localCameraMutable.value = CompanionCameraFrame(jpeg,SystemClock.elapsedRealtime())
                                }
                            }
                        }
                    }
                } finally { frame.recycle() }
            }, {
                synchronized(lock) { if (id == cameraGeneration) stopCameraLocked("error") }
            })
            camera = source
            source.start()
        } catch (_: Exception) { stopCameraLocked("error") }
    }

    private fun stopCameraLocked(status: String) {
        val wasActive = camera != null || latestJpeg != null || mutable.value.cameraStatus == "sending"
        cameraGeneration++
        allowBroadcast = false
        val source = camera
        camera = null
        latestJpeg = null
        localCameraMutable.value = null
        if (wasActive) stopPending = true
        runCatching { source?.close() }
        mutable.value = mutable.value.copy(cameraStatus = status)
    }

    fun stopCamera() = synchronized(lock) { stopCameraLocked("off") }

    fun start() {
        if (!started.compareAndSet(false,true) || stopped.get()) return
        val thread = Thread({ connect() },"REK companion client")
        synchronized(lock) { worker = thread }
        thread.start()
    }

    private fun connect() {
        var connection: SSLSocket? = null
        try {
            val client = CompanionTls.client(invitation.fingerprint).socketFactory.createSocket() as SSLSocket
            connection = client
            synchronized(lock) {
                if (stopped.get()) return
                socket = client
            }
            client.connect(InetSocketAddress(InetAddress.getByName(invitation.address),invitation.port),6000)
            client.soTimeout = 8000
            CompanionTls.restrict(client)
            client.startHandshake()
            val input = DataInputStream(client.inputStream)
            val output = DataOutputStream(client.outputStream)
            CompanionProtocol.writeHello(output,invitation.secret,name)
            status("approval")
            client.soTimeout = 55_000
            when (input.readUnsignedByte()) {
                CompanionProtocol.APPROVED -> status("connected")
                CompanionProtocol.DENIED -> { status("denied"); return }
                else -> error("Unexpected response")
            }
            client.soTimeout = 6000
            var lastPull = 0L
            var lastChatPull = 0L
            var lastControlPoll = 0L
            while (!stopped.get()) {
                val now = SystemClock.elapsedRealtime()
                val command = synchronized(lock) { pendingControl.also { pendingControl = null } }
                if (command != null) {
                    CompanionProtocol.writeControl(output,command)
                    val accepted = CompanionProtocol.readControlResult(input)
                    synchronized(lock) { mutable.value = mutable.value.copy(controlResult = if (accepted) "sent" else "denied") }
                }
                if (now-lastControlPoll >= 2000L) {
                    lastControlPoll = now
                    CompanionProtocol.writeMessage(output,CompanionProtocol.CONTROL_STATUS)
                    val allowed = CompanionProtocol.readControlResult(input)
                    synchronized(lock) { mutable.value = mutable.value.copy(controlsAllowed = allowed) }
                }
                if (now-lastChatPull >= 2000L && mutable.value.chatRequested) {
                    lastChatPull = now
                    pullChat(input,output)
                }
                if (now-lastPull >= 320L && mutable.value.programRequested) {
                    lastPull = now
                    pullProgram(input,output)
                }
                val (stop, jpeg, id) = synchronized(lock) {
                    val pending = stopPending
                    stopPending = false
                    val frame = if (pending) null else latestJpeg.also { latestJpeg = null }
                    Triple(pending,frame,cameraGeneration)
                }
                if (stop) {
                    CompanionProtocol.writeMessage(output,CompanionProtocol.CAMERA_STOP)
                    require(input.readUnsignedByte() == CompanionProtocol.PONG)
                } else if (jpeg != null) {
                    val permission = synchronized(lock) {
                        if (id != cameraGeneration || camera == null || stopped.get()) null else allowBroadcast
                    }
                    if (permission == null) continue
                    CompanionProtocol.writeJpeg(output,jpeg,permission)
                    when (input.readUnsignedByte()) {
                        CompanionProtocol.CAMERA_ACK -> synchronized(lock) {
                            if (!stopped.get() && id == cameraGeneration && camera != null)
                                mutable.value = mutable.value.copy(cameraStatus = "sending")
                        }
                        CompanionProtocol.CAMERA_DENIED -> setCameraAllowed(false)
                        else -> error("Invalid camera response")
                    }
                    Thread.sleep(100)
                } else {
                    val sent = SystemClock.elapsedRealtime()
                    CompanionProtocol.writeMessage(output,CompanionProtocol.PING)
                    val response = input.readUnsignedByte()
                    require(response == CompanionProtocol.PONG || response == CompanionProtocol.CAMERA_ALLOWED)
                    setCameraAllowed(response == CompanionProtocol.CAMERA_ALLOWED)
                    status("connected",SystemClock.elapsedRealtime()-sent)
                    Thread.sleep(if (synchronized(lock) { camera != null || mutable.value.programRequested }) 100 else 700)
                }
            }
        } catch (_: Exception) { status(if (mutable.value.phase == "connected") "disconnected" else "error") }
        finally {
            invitation.secret.fill(0)
            runCatching { connection?.close() }
            synchronized(lock) {
                stopCameraLocked("off")
                mutable.value = mutable.value.copy(cameraAllowed = false, programRequested = false,chatRequested = false,controlsAllowed = false,controlResult = "")
                programMutable.value = null
                chatMutable.value = CompanionChatSnapshot("off")
                socket = null; worker = null
            }
        }
    }

    fun close() {
        if (!stopped.compareAndSet(false,true)) return
        synchronized(lock) {
            stopCameraLocked("off")
            programEpoch++
            chatEpoch++
            programMutable.value = null
            chatMutable.value = CompanionChatSnapshot("off")
            mutable.value = CompanionClientState("closed")
            runCatching { socket?.close() }; worker?.interrupt()
        }
    }
}
