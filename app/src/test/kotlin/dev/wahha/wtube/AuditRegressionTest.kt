package dev.wahha.wtube

import com.grack.nanojson.JsonParser
import dev.wahha.wtube.data.Backup
import dev.wahha.wtube.data.InputTooLarge
import dev.wahha.wtube.data.ItemsPage
import dev.wahha.wtube.data.SeenLog
import dev.wahha.wtube.data.SeenVideo
import dev.wahha.wtube.data.StatsEntry
import dev.wahha.wtube.data.VideoItem
import dev.wahha.wtube.data.WatchStats
import dev.wahha.wtube.data.innertube.ActionRejectedException
import dev.wahha.wtube.data.innertube.checkActionResponse
import dev.wahha.wtube.data.readLimited
import dev.wahha.wtube.player.PlayQueue
import dev.wahha.wtube.player.fallbackHeight
import dev.wahha.wtube.player.needsMuxed
import dev.wahha.wtube.ui.playlist.collectPlaylist
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.Page

class AuditRegressionTest {
    private fun video(id: String) = VideoItem(id, id, null, null, null, null, 60, 0, null, false)

    @Test fun expiredImpressionsDoNotRevive() {
        val old = SeenLog(mapOf("v" to SeenVideo(10, 0)))
        val now = SeenLog.KEEP_MS + 1
        assertTrue(old.recent(now).videos.isEmpty())
        assertEquals(1, old.record(listOf("v"), now).videos.getValue("v").times)
    }

    @Test fun retentionFollowsTheClockAndAllowsTimeZoneChanges() {
        val valid = StatsEntry(20000, "a", "A", seconds = 30)
        val invalid = listOf(valid.copy(day = 20500), valid.copy(seconds = -1), valid.copy(day = 19600))
        val tomorrow = valid.copy(day = 20001)
        assertEquals(listOf(valid, tomorrow), WatchStats.merge(invalid, listOf(valid, tomorrow), 20000))
    }

    @Test fun readsAtMostOneByteBeyondLimit() {
        assertEquals("test", "test".byteInputStream().readLimited(4))
        val input = "123456789".byteInputStream()
        assertTrue(runCatching { input.readLimited(4) }.exceptionOrNull() is InputTooLarge)
        assertEquals(4, input.available())
    }

    @Test fun incompatibleBackupRejectedBeforeRestore() {
        assertTrue(runCatching { Backup.parse("""{"version":2,"settings":{},"history":[]}""") }.isFailure)
    }

    @Test fun rejectsExplicitFailuresInSuccessfulHttpResponses() {
        for (body in listOf("""{"error":{"code":403}}""", """{"success":false}""", """{"status":"STATUS_FAILED"}""", """{"alerts":[{"alertRenderer":{"type":"ERROR"}}]}""")) {
            assertTrue(runCatching { checkActionResponse(JsonParser.`object`().from(body)) }.exceptionOrNull() is ActionRejectedException)
        }
        checkActionResponse(JsonParser.`object`().from("""{"status":"STATUS_SUCCEEDED"}"""))
        checkActionResponse(JsonParser.`object`().from("{}"))
    }

    @Test fun acceptsRatingAndSubscriptionResponsesWithoutStatus() {
        // Only the structural fields from confirmed writes, without account data or tracking tokens.
        checkActionResponse(JsonParser.`object`().from("""{"responseContext":{},"actions":[],"frameworkUpdates":{}}"""))
        checkActionResponse(JsonParser.`object`().from("""{"responseContext":{},"frameworkUpdates":{}}"""))
    }

    @Test fun fallbackUsesTheCapAndRetainsGenuinelySilentVideo() {
        assertEquals(360, fallbackHeight(listOf(720, 360, 1080), 480))
        assertEquals(360, fallbackHeight(listOf(720, 360), 240))
        assertEquals(720, fallbackHeight(listOf(720, 360), null))
        assertTrue(needsMuxed(video = true, audio = false, offeredAudio = true, muxed = true))
        assertFalse(needsMuxed(video = true, audio = false, offeredAudio = false, muxed = true))
    }

    @Test fun queueWaitsForTheSelectedVideoToBecomeReady() {
        val a = video("a")
        val b = video("b")
        try {
            PlayQueue.replace(listOf(a, b))
            PlayQueue.select(a)
            PlayQueue.fail("a")
            PlayQueue.ready("b")
            assertEquals(listOf(a, b), PlayQueue.items.value)
            assertEquals(a, PlayQueue.failed.value)
            PlayQueue.select(a)
            PlayQueue.ready("a")
            assertEquals(listOf(b), PlayQueue.items.value)
        } finally {
            PlayQueue.clear()
        }
    }

    @Test fun playlistKeepsDifferentOccurrencesAndStopsOnCycles() = runBlocking {
        val a = video("a")
        val first = ItemsPage(listOf(a.copy(occurrence = "1"), a.copy(occurrence = "2")), Page("cursor", "x"))
        var calls = 0
        val result = collectPlaylist(first) { _, _ -> calls++; first }
        assertEquals(listOf("1", "2"), result.map { it.occurrence })
        assertEquals(1, calls)
    }

    @Test fun oversizedFinalPageIsTrimmed() = runBlocking {
        val first = ItemsPage((1..480).map { video(it.toString()) }, Page("cursor", "x"))
        val result = collectPlaylist(first) { _, _ -> ItemsPage((481..540).map { video(it.toString()) }, null) }
        assertEquals(500, result.size)
        assertEquals("500", result.last().id)
    }
}
