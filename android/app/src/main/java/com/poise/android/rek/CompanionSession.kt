package com.poise.android.rek

import android.os.SystemClock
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

/** Pairing-only first milestone. Each invitation is valid for two minutes and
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
    }

    private val lock = Any()
    private val stopped = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val workers = Executors.newFixedThreadPool(MAX_SOCKETS)
    private val sessions = LinkedHashMap<String,Session>()
    private val mutable = MutableStateFlow(CompanionHostState())
    val state: StateFlow<CompanionHostState> = mutable
    private var listener: SSLServerSocket? = null
    private var identity: CompanionIdentity? = null
    private var invitation: CompanionInvite? = null
    private var expiration = 0L
    private var phase = "opening"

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
        if (stopped.get() || phase != "ready") return@synchronized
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
                    if (stopped.get() || sessions.size >= MAX_SOCKETS ||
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
                when (input.readUnsignedByte()) {
                    CompanionProtocol.PING -> CompanionProtocol.writeMessage(output,CompanionProtocol.PONG)
                    CompanionProtocol.BYE -> return
                    else -> return // No media or control commands enabled in pairing beta.
                }
            }
        } catch (_: Exception) { /* Generic disconnect; never log credentials. */ }
        finally { remove(session) }
    }

    fun approve(id: String,allow: Boolean) = synchronized(lock) {
        val session = sessions[id] ?: return@synchronized
        if (session.peer?.status != "pending" || session.decision != null) return@synchronized
        session.decision = allow
        session.approval.countDown()
    }

    fun revoke(id: String) {
        val session = synchronized(lock) {
            sessions.remove(id)?.also { it.decision = false; it.approval.countDown(); publish() }
        }
        runCatching { session?.socket?.close() }
    }

    private fun remove(session: Session) {
        synchronized(lock) { sessions.remove(session.id); publish() }
        runCatching { session.socket.close() }
    }

    fun close() {
        if (!stopped.compareAndSet(false,true)) return
        synchronized(lock) {
            phase = "closed"; invitation = null; expiration = 0
            runCatching { listener?.close() }
            sessions.values.forEach { it.decision = false; it.approval.countDown(); runCatching { it.socket.close() } }
            sessions.clear(); publish()
        }
        workers.shutdownNow()
    }
}

internal data class CompanionClientState(val phase: String = "connecting",val rttMs: Long? = null)

/** TLS pin verification happens before sending the one-time secret. A fresh
 * invitation and host approval are required after every disconnect. */
internal class CompanionClient(private val invitation: CompanionInvite,private val name: String) {
    private val stopped = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val lock = Any()
    private var socket: SSLSocket? = null
    private var worker: Thread? = null
    private val mutable = MutableStateFlow(CompanionClientState())
    val state: StateFlow<CompanionClientState> = mutable

    private fun status(phase: String,rtt: Long? = null) = synchronized(lock) {
        if (!stopped.get()) mutable.value = CompanionClientState(phase,rtt)
    }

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
            while (!stopped.get()) {
                val sent = SystemClock.elapsedRealtime()
                CompanionProtocol.writeMessage(output,CompanionProtocol.PING)
                require(input.readUnsignedByte() == CompanionProtocol.PONG)
                status("connected",SystemClock.elapsedRealtime()-sent)
                Thread.sleep(1800)
            }
        } catch (_: Exception) { status(if (mutable.value.phase == "connected") "disconnected" else "error") }
        finally {
            invitation.secret.fill(0)
            runCatching { connection?.close() }
            synchronized(lock) { socket = null; worker = null }
        }
    }

    fun close() {
        if (!stopped.compareAndSet(false,true)) return
        synchronized(lock) {
            mutable.value = CompanionClientState("closed")
            runCatching { socket?.close() }; worker?.interrupt()
        }
    }
}
