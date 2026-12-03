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

/** What the bypass is doing, for Settings and the log. */
sealed interface DpiState {
    data object Off : DpiState

    /** Starting the proxy, or waiting for a network. */
    data object Starting : DpiState

    data class Testing(val done: Int, val total: Int) : DpiState

    /** YouTube goes through byedpi with [strategy] (a preset id or [Dpi.CUSTOM]). */
    data class Running(val strategy: String) : DpiState

    data object NotNeeded : DpiState
    data object CustomProxy : DpiState
    data object NoStrategy : DpiState
    data object EngineFailed : DpiState

    /** The user stopped a search; nothing is tried in this network until they ask again. */
    data object Cancelled : DpiState
}
