package dev.wahha.wtube.dpi

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/** Access keys are private to this process, indexed by the port returned by the owning Binder. */
internal object BackendAccess {
    private val keys = ConcurrentHashMap<Int, ByteArray>()
    fun register(port: Int, key: ByteArray) { keys[port] = key }
    fun forget(port: Int, key: ByteArray) { keys.remove(port, key) }
    fun key(port: Int): ByteArray? = keys[port]
}

/** A local SOCKS5 proxy that can be started with byedpi arguments; the tester runs on fakes of it. */
interface ProxyEngine {
    /** Starts with [args] (strategy only; address and port are the engine's) and returns the port once it answers. */
    suspend fun start(args: List<String>): Int

    suspend fun stop()
}

/**
 * The app's side of one [DpiService] slot. [onDied] fires on the main thread when a started proxy's process
 * goes away by itself (byedpi exited or crashed, or the system killed it).
 */
class DpiProcess(context: Context, private val service: Class<out DpiService>) : ProxyEngine {
    private val context = context.applicationContext
    private var connection: ServiceConnection? = null
    private var binder: IBinder? = null
    private var ready = false
    private var access: Pair<Int, ByteArray>? = null
    var onDied: (() -> Unit)? = null

    override suspend fun start(args: List<String>): Int = withContext(Dispatchers.Main) {
        stop()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val listening = CompletableDeferred<Int>()
        val readyReply = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.what == DpiService.READY && message.sendingUid == android.os.Process.myUid()
                && message.arg1 in 1..65535) listening.complete(message.arg1)
            true
        })
        val connected = CompletableDeferred<IBinder>()
        val lost = CompletableDeferred<Unit>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                connected.complete(service)
            }

            override fun onServiceDisconnected(name: ComponentName) = gone()
            override fun onBindingDied(name: ComponentName) = gone()
            override fun onNullBinding(name: ComponentName) = gone()

            private fun gone() {
                lost.complete(Unit)
                if (connection !== this) return
                clearAccess()
                val wasReady = ready
                connection = null
                binder = null
                ready = false
                runCatching { context.unbindService(this) }
                if (wasReady) onDied?.invoke()
            }
        }
        // A distinct data URI per start makes the system call onBind with this intent, not reuse an old binding.
        val intent = Intent(context, service)
            .setData("wtube-dpi://start/${nextStart++}".toUri())
            .putExtra(DpiService.EXTRA_TOKEN, key)
            .putExtra(DpiService.EXTRA_ARGS, (listOf("-i", "127.0.0.1", "-p", "0") + args).toTypedArray())
        if (!context.bindService(intent, conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)) {
            throw IOException("Could not bind ${service.simpleName}")
        }
        connection = conn
        val port = try {
            val bound = withTimeout(START_TIMEOUT_MS) {
                // A process that dies before it connects would otherwise be waited for the whole timeout.
                binder = select {
                    connected.onAwait { it }
                    lost.onAwait { throw IOException("byedpi exited at start") }
                }
                val remote = checkNotNull(binder)
                Messenger(remote).send(Message.obtain(null, DpiService.REQUEST_READY).apply { replyTo = readyReply })
                select {
                    listening.onAwait { it }
                    lost.onAwait { throw IOException("byedpi exited before listening") }
                }
            }
            if (lost.isCompleted || connection !== conn) throw IOException("byedpi exited at start")
            access = bound to key
            BackendAccess.register(bound, key)
            ready = true
            bound
        } catch (e: Exception) {
            // Cancelled mid-start: stop() hops to Main and would throw at once in this coroutine, leaving the process.
            withContext(NonCancellable) { stop() }
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            throw if (e is IOException) e else IOException("byedpi did not start", e)
        }
        port
    }

    private fun clearAccess() {
        access?.let { (port, key) -> BackendAccess.forget(port, key) }
        access = null
    }

    /** Unbinds, which kills the process, and waits (briefly) until it is gone so the slot can be reused. */
    override suspend fun stop() = withContext(Dispatchers.Main) {
        val conn = connection ?: return@withContext
        clearAccess()
        val remote = binder
        connection = null
        binder = null
        ready = false
        val dead = CompletableDeferred<Unit>()
        val linked = remote != null && try {
            remote.linkToDeath({ dead.complete(Unit) }, 0)
            true
        } catch (_: RemoteException) {
            false
        }
        runCatching { context.unbindService(conn) }
        if (linked) withTimeoutOrNull(STOP_TIMEOUT_MS) { dead.await() }
    }

    companion object {
        // A cold process start on ColorOS right after the test processes went took over 10 s (0.20.2 log).
        private const val START_TIMEOUT_MS = 20_000L
        private const val STOP_TIMEOUT_MS = 2_000L
        private var nextStart = 0L

    }
}
