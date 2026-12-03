package dev.wahha.wtube.dpi

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.wahha.wtube.MainActivity
import dev.wahha.wtube.R
import dev.wahha.wtube.data.AppLanguage
import dev.wahha.wtube.data.ErrorLog
import dev.wahha.wtube.data.Http
import dev.wahha.wtube.data.Settings
import dev.wahha.wtube.data.YouTube
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.EventListener
import java.io.IOException
import java.net.Inet6Address
import java.net.Proxy
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Deaths of one byedpi process: restart it after each, unless it died [LIMIT] times within [WINDOW_MS]. */
internal class Restarts {
    private val recent = ArrayDeque<Long>()

    /** Notes a death at [now]; false means give up. */
    fun restartAfterDeath(now: Long): Boolean {
        recent.addLast(now)
        while (recent.isNotEmpty() && now - recent.first() > WINDOW_MS) recent.removeFirst()
        return recent.size < LIMIT
    }

    fun clear() = recent.clear()

    private companion object {
        const val LIMIT = 3
        const val WINDOW_MS = 60_000L
    }
}

/**
 * Holds requests made right after launch until the bypass has its first route, at most [waitMs]. After one
 * timeout the wait is over for good: the route may never come (no network), and every request would
 * otherwise wait the full time again.
 */
internal class FirstRoute(private val waitMs: Long) {
    private val latch = CountDownLatch(1)
    @Volatile private var gaveUp = false

    fun arrived() = latch.countDown()

    fun await() {
        if (gaveUp) return
        if (!latch.await(waitMs, TimeUnit.MILLISECONDS)) gaveUp = true
    }
}
