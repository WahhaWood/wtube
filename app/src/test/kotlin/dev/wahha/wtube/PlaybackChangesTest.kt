package dev.wahha.wtube

import android.app.Application
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.wahha.wtube.data.AppSettings
import dev.wahha.wtube.data.VideoItem
import dev.wahha.wtube.data.account.Account
import dev.wahha.wtube.data.account.Session
import dev.wahha.wtube.data.innertube.Tracking
import dev.wahha.wtube.player.Autoplay
import dev.wahha.wtube.player.WatchReporter
import dev.wahha.wtube.player.replaceExpired
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class PlaybackChangesTest {
    private val item = MediaItem.Builder().setMediaId("video").build()
    private var position = 0L
    private var error: PlaybackException? = null
    private val commands = mutableListOf<String>()

    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
        when (method.name) {
            "getCurrentMediaItem" -> item
            "getCurrentPosition" -> position
            "getPlayerError" -> error
            "isPlaying" -> true
            "setMediaItem" -> commands.add("replace at ${args[1]}")
            "prepare" -> commands.add("prepare")
            else -> error("Unexpected call: ${method.name}")
        }
    } as Player

    @After fun reset() {
        Autoplay.cancel()
        runBlocking { Account.save(null) }
    }

    @Test fun reportingStopsOnOptOutAndUsesFreshTrackingForTheNextAccount() = runTest {
        val settings = MutableStateFlow(AppSettings(reportWatching = true))
        val sent = mutableListOf<Pair<Int, String>>()
        Account.save(Session("test"))
        val reporter = WatchReporter(
            backgroundScope,
            player,
            settings = settings,
            trackingFor = { _, owner ->
                val base = "https://www.youtube.com/${owner.authUser}"
                Tracking("$base/play", "$base/time")
            },
            ping = { owner, url -> sent += owner.authUser to url.substringBefore('?') },
        )
        runCurrent()
        assertEquals(1, sent.size)
        position = 5_000
        settings.value = settings.value.copy(reportWatching = false)
        reporter.onIsPlayingChanged(false)
        advanceTimeBy(45_000)
        assertEquals(1, sent.size)
        settings.value = settings.value.copy(reportWatching = true)
        runCurrent()
        assertEquals(2, sent.size)
        Account.save(Session("test", authUser = 1))
        runCurrent()
        position = 50_000
        advanceTimeBy(41_000)
        assertEquals(listOf(0, 0, 1, 1), sent.map { it.first })
        assertTrue(sent.all { (user, url) -> url.startsWith("https://www.youtube.com/$user/") })
        Account.signOut()
        reporter.onIsPlayingChanged(false)
        advanceTimeBy(45_000)
        assertEquals(4, sent.size)
    }

    @Test fun changeOfVideoClosesThePreviousRangeBeforeTheNextTick() = runTest {
        val sent = mutableListOf<String>()
        Account.save(Session("test"))
        val reporter = WatchReporter(
            backgroundScope,
            player,
            settings = MutableStateFlow(AppSettings(reportWatching = true)),
            trackingFor = { _, _ -> Tracking("https://www.youtube.com/play", "https://www.youtube.com/time") },
            ping = { _, url -> sent += url },
        )
        runCurrent()
        val next = MediaItem.Builder().setMediaId("next").build()
        val before = Player.PositionInfo(null, 0, item, null, 0, 12_345, 12_345, -1, -1)
        val after = Player.PositionInfo(null, 0, next, null, 0, 0, 0, -1, -1)
        reporter.onPositionDiscontinuity(before, after, Player.DISCONTINUITY_REASON_REMOVE)
        reporter.onMediaItemTransition(next, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        runCurrent()
        assertTrue(sent.single { "/time?" in it }.contains("et=12.345"))
    }

    @Test fun hidingWithoutBackgroundPlaybackCancelsTheCountdownAndAnyPendingLookup() {
        val video = VideoItem("v", "t", null, "c", null, null, 60, 1, null, false)
        Autoplay.schedule(video, 8_000)
        val generation = Autoplay.generation
        Autoplay.visibility(false, backgroundPlayback = true)
        assertEquals(generation, Autoplay.generation)
        Autoplay.visibility(false, backgroundPlayback = false)
        assertTrue(generation != Autoplay.generation)
        assertNull(Autoplay.upcoming.value)
    }

    @Test fun delayedRefreshUsesTheLatestSeekWithoutIssuingAPlayCommand() {
        val expired = PlaybackException("expired", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        error = expired
        position = 72_000
        player.replaceExpired(item, expired, item)
        assertEquals(listOf("replace at 72000", "prepare"), commands)
        error = null
        player.replaceExpired(item, expired, item)
        assertEquals(2, commands.size)
    }
}
