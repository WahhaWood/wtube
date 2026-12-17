package dev.wahha.wtube.dpi

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import androidx.annotation.Keep
import android.os.IBinder
import android.os.Process
import android.util.Log
import kotlin.concurrent.thread

/**
 * Runs byedpi as a SOCKS5 proxy on 127.0.0.1 in a process of its own. byedpi keeps global state and runs
 * once per process, so the process lives exactly as long as one binding: binding starts the proxy with the
 * arguments in the intent, unbinding (or the app's death) kills the process, and a proxy that exits kills it
 * too, which the app sees as a dropped binding. Each subclass is its own process slot (see the manifest).
 */
open class DpiService : Service() {
    private var port: Int? = null // service main thread
    private var reply: Messenger? = null
    private val handler = Handler(Looper.getMainLooper()) { msg ->
        if (msg.what == REQUEST_READY && msg.sendingUid == android.os.Process.myUid()) {
            reply = msg.replyTo
            publish()
        }
        true
    }

    private fun publish() {
        val ready = port ?: return
        val request = reply ?: return
        reply = null
        try { request.send(Message.obtain(null, READY, ready, 0)) } catch (_: RemoteException) {}
    }

    override fun onBind(intent: Intent): IBinder {
        val args = intent.getStringArrayExtra(EXTRA_ARGS).orEmpty()
        val token = intent.getByteArrayExtra(EXTRA_TOKEN)
        thread(name = "byedpi") {
            val code = runCatching { ByeDpi.run(arrayOf("ciadpi") + args, requireNotNull(token), ListeningCallback { ready -> handler.post { port = ready; publish() } }) }
                .onFailure { Log.e(TAG, "byedpi failed to load", it) }
                .getOrDefault(-1)
            Log.w(TAG, "byedpi exited with $code")
            Process.killProcess(Process.myPid())
        }
        return Messenger(handler).binder
    }

    override fun onUnbind(intent: Intent): Boolean {
        Process.killProcess(Process.myPid())
        return false
    }

    companion object {
        const val EXTRA_ARGS = "args"
        internal const val EXTRA_TOKEN = "launch_token"
        internal const val REQUEST_READY = 1
        internal const val READY = 2
        private const val TAG = "DpiService"
    }
}

/** The proxy the app's traffic goes through. */
class DpiMainService : DpiService()

/** Two more proxies with other strategies that stay up next to the main one: the [Relay] falls back to them. */
class DpiBackup1Service : DpiService()
class DpiBackup2Service : DpiService()

/** Slots for trying strategies side by side while the main proxy keeps serving. */
class DpiProbe1Service : DpiService()
class DpiProbe2Service : DpiService()
class DpiProbe3Service : DpiService()

/** byedpi's `main`, built from app/src/main/cpp; loaded only in the DPI processes. */
internal object ByeDpi {
    init {
        System.loadLibrary("byedpi")
    }

    external fun run(args: Array<String>, launchToken: ByteArray, callback: ListeningCallback): Int
}

@Keep
internal fun interface ListeningCallback {
    @Keep fun onListening(port: Int)
}
