package dev.wahha.wtube.player

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import dev.wahha.wtube.data.AppSettings
import dev.wahha.wtube.data.Settings
import dev.wahha.wtube.data.account.Account
import dev.wahha.wtube.data.account.Session
import dev.wahha.wtube.data.innertube.Actions
import dev.wahha.wtube.data.innertube.Tracking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/**
 * Tells YouTube what is watched here, so the account's history and recommendations include it. Does what
 * the web player does (and yt-dlp's `--mark-watched`): a playback ping when a video starts, then watchtime
 * pings with the ranges played — every [INTERVAL_MS] while playing, and on pause, seek and leaving the video.
 * Only with an account and the setting on; failures are dropped, playback never waits for them. [page] is
 * where the view is filed: the watch page, or [SHORTS] for the Shorts feed.
 */
internal class WatchReporter(
    private val scope: CoroutineScope,
    private val player: Player,
    private val page: String = WATCH,
    private val settings: StateFlow<AppSettings> = Settings.current,
    private val trackingFor: suspend (String, Session) -> Tracking? = Actions::tracking,
    private val ping: suspend (Session, String) -> Unit = Actions::ping,
) : Player.Listener {
    private class Report(val videoId: String, val cpn: String, val owner: Session) {
        var tracking: Tracking? = null
        /** Start of the range played since the last watchtime ping, in seconds. */
        var from = 0.0
    }

    private var report: Report? = null
    private var ticker: Job? = null
    private var trackingJob: Job? = null

    init {
        scope.launch {
            combine(Account.session, settings) { session, preferences ->
                session?.takeIf { !it.expired && preferences.reportWatching }
            }.distinctUntilChanged().collect { owner ->
                if (report?.owner !== owner) {
                    reset()
                    if (owner != null && player.isPlaying) start()
                }
            }
        }
    }

    private fun reset() {
        trackingJob?.cancel()
        ticker?.cancel()
        report = null
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) start() else pause()
    }

    @OptIn(UnstableApi::class)
    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        val report = report ?: return
        if (oldPosition.mediaItem?.mediaId != report.videoId) return
        if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex || newPosition.mediaItem?.mediaId != report.videoId) {
            watchtime(report, oldPosition.positionMs / 1000.0, playing = false, finalRange = true)
            reset()
            return
        }
        if (reason != Player.DISCONTINUITY_REASON_SEEK && reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) return
        watchtime(report, oldPosition.positionMs / 1000.0, playing = player.isPlaying)
        report.from = newPosition.positionMs / 1000.0
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        // A loop is the same view going on: the range starts over, the page is not fetched again.
        val looped = report?.takeIf { reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && it.videoId == mediaItem?.mediaId }
        if (looped != null) {
            if (player.duration > 0) watchtime(looped, player.duration / 1000.0, playing = true)
            looped.from = 0.0
            return
        }
        // The discontinuity already closed the previous range using the old position.
        reset()
        if (player.isPlaying) start()
    }

    private fun start() {
        val videoId = player.currentMediaItem?.mediaId ?: return
        val owner = Account.active?.takeIf { settings.value.reportWatching } ?: return reset()
        val report = report?.takeIf { it.videoId == videoId && it.owner === owner } ?: Report(videoId, cpn(), owner).also { fresh ->
            report = fresh
            fresh.from = positionSeconds()
            trackingJob?.cancel()
            trackingJob = scope.launch {
                val tracking = runQuietly { trackingFor(videoId, owner) } ?: return@launch
                if (report !== fresh || !isActive) return@launch
                fresh.tracking = tracking
                fresh.url(tracking.playbackUrl, "cmt" to seconds(positionSeconds()))?.let { send(fresh, it) }
            }
        }
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(INTERVAL_MS)
                watchtime(report, positionSeconds(), playing = true)
                report.from = positionSeconds()
            }
        }
    }

    private fun pause() {
        ticker?.cancel()
        val report = report ?: return
        // Paused or stopped; at the end of a video the position stays at its duration.
        watchtime(report, positionSeconds(), playing = false)
        report.from = positionSeconds()
    }

    private fun watchtime(report: Report, to: Double, playing: Boolean, finalRange: Boolean = false) {
        val tracking = report.tracking ?: return
        if (to <= report.from) return
        val url = report.url(
            tracking.watchtimeUrl,
            "st" to seconds(report.from),
            "et" to seconds(to),
            "cmt" to seconds(to),
            "state" to if (playing) "playing" else "paused",
        ) ?: return
        scope.launch { send(report, url, finalRange) }
    }

    private suspend fun send(source: Report, url: String, finalRange: Boolean = false) {
        if (!finalRange && source !== report) return
        if (source.owner !== Account.active || !settings.value.reportWatching) return
        runQuietly { ping(source.owner, url) }
    }

    private fun positionSeconds() = player.currentPosition / 1000.0

    private fun Report.url(base: String, vararg params: Pair<String, String>): String? =
        base.toHttpUrlOrNull()?.takeIf { it.isHttps }?.newBuilder()?.apply {
            setQueryParameter("ver", "2")
            setQueryParameter("cpn", cpn)
            // Without it YouTube files the view under Shorts.
            setQueryParameter("el", page)
            params.forEach { (name, value) -> setQueryParameter(name, value) }
        }?.build()?.toString()

    private suspend fun <T> runQuietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Only the class: messages may quote URLs that identify the session.
        Log.w("WatchReporter", "Report failed: ${e.javaClass.simpleName}")
        null
    }

    companion object {
        const val INTERVAL_MS = 40_000L
        const val WATCH = "detailpage"
        const val SHORTS = "shortspage"
        private const val CPN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        /** The client playback nonce that ties one view's pings together, as the web player makes it. */
        fun cpn(): String = (1..16).map { CPN_ALPHABET.random() }.joinToString("")

        fun seconds(value: Double): String = String.format(Locale.US, "%.3f", value)
    }
}
