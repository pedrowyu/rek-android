package com.poise.android.rek

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.flow.MutableStateFlow
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Optional advanced mode. Shizuku (https://shizuku.rikka.app) is started by the user through
 * Wireless debugging and lends ADB shell permissions to apps the user approves. REK uses it only
 * to run [RekShellService] for audio capture during calls. No root, no bootloader unlock.
 */
object ShizukuBridge {
    enum class Status { NOT_RUNNING, UNSUPPORTED, NEEDS_PERMISSION, DENIED, READY }
    const val REQUEST_CODE = 4107
    val status = MutableStateFlow(Status.NOT_RUNNING)
    @Volatile var shell: IRekShell? = null
        private set
    @Volatile private var latch = CountDownLatch(1)
    @Volatile var connectionDetail = "not requested"
        private set

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName("com.rek.android", RekShellService::class.java.name))
            .daemon(false).processNameSuffix("rekshell").debuggable(false).version(50).tag("rek-shell")
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            shell = if (binder != null && runCatching { binder.pingBinder() }.getOrDefault(false)) IRekShell.Stub.asInterface(binder) else null
            connectionDetail = if (shell != null) "connected" else "callback delivered no live binder"
            latch.countDown()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            shell = null
            connectionDetail = "user service disconnected"
            latch.countDown()
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == REQUEST_CODE) refresh()
        if (code == REQUEST_CODE && result != PackageManager.PERMISSION_GRANTED) status.value = Status.DENIED
    }
    private val binderListener = Shizuku.OnBinderReceivedListener { refresh() }
    private val deadListener = Shizuku.OnBinderDeadListener {
        shell = null
        connectionDetail = "Shizuku binder died"
        latch.countDown()
        refresh()
    }
    private var listening = false

    fun init() {
        if (listening) return
        listening = true
        runCatching {
            Shizuku.addRequestPermissionResultListener(permissionListener)
            Shizuku.addBinderReceivedListenerSticky(binderListener)
            Shizuku.addBinderDeadListener(deadListener)
        }
        refresh()
    }

    fun refresh(): Status {
        val s = runCatching {
            when {
                !Shizuku.pingBinder() -> Status.NOT_RUNNING
                Shizuku.isPreV11() || Shizuku.getVersion() < 13 -> Status.UNSUPPORTED
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> Status.READY
                Shizuku.shouldShowRequestPermissionRationale() -> Status.DENIED
                else -> Status.NEEDS_PERMISSION
            }
        }.getOrDefault(Status.NOT_RUNNING)
        status.value = s
        return s
    }

    fun requestPermission() { runCatching { Shizuku.requestPermission(REQUEST_CODE) } }

    /** Shizuku's uid: 2000 = shell (ADB), 0 = root. */
    fun uid(): Int = runCatching { Shizuku.getUid() }.getOrDefault(-1)

    /** Must be called on the main thread. */
    fun bind() {
        val current = refresh()
        if (current != Status.READY) {
            connectionDetail = "bind unavailable: $current"
            latch.countDown()
            return
        }
        if (shell?.let { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) } == true) {
            connectionDetail = "connected"
            return
        }
        shell = null
        latch = CountDownLatch(1)
        connectionDetail = "binding user service"
        runCatching { Shizuku.bindUserService(args, connection) }.onFailure {
            connectionDetail = "bind failed: " + it.javaClass.simpleName
            latch.countDown()
        }
    }

    /** Waits for [bind] (call from a worker thread). */
    fun await(timeoutMs: Long): IRekShell? {
        if (shell == null) {
            val completed = try { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
            catch (_: InterruptedException) { Thread.currentThread().interrupt(); connectionDetail = "bind interrupted"; return null }
            if (!completed && shell == null) connectionDetail = "user service callback timeout (${timeoutMs}ms)"
        }
        val connected = shell?.takeIf { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }
        if (shell != null && connected == null) connectionDetail = "user service binder not alive"
        return connected
    }

    fun unbind() {
        runCatching { Shizuku.unbindUserService(args, connection, true) }
        shell = null
        connectionDetail = "unbound"
        latch.countDown()
    }
}
