package dev.wahha.wtube

import dev.wahha.wtube.data.ItemsPage
import dev.wahha.wtube.data.VideoItem
import dev.wahha.wtube.ui.playlist.collectPlaylist
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.schabi.newpipe.extractor.Page

class PlaylistLimitNoticeTest {
    private fun video(id: Int) = VideoItem(
        id = id.toString(),
        title = "Video $id",
        thumbnail = null,
        channelName = null,
        channelUrl = null,
        channelAvatar = null,
        duration = 30,
        views = 0,
        uploaded = null,
        isLive = false,
    )

    @Test
    fun exactLimitIsCompleteButAdditionalEntriesAreReported() = runBlocking {
        val notices = mutableListOf<Int>()
        val first = ItemsPage((1..500).map(::video), null)
        assertEquals(500, collectPlaylist(first, { notices += it }) { _, _ -> error("No continuation") }.size)
        assertEquals(emptyList<Int>(), notices)
        val tooLong = ItemsPage((1..501).map(::video), null)
        assertEquals(500, collectPlaylist(tooLong, { notices += it }) { _, _ -> error("No continuation") }.size)
        assertEquals(listOf(500), notices)
    }

    @Test
    fun repeatingContinuationReportsPartialResults() = runBlocking {
        val notices = mutableListOf<Int>()
        val first = ItemsPage(listOf(video(1)), Page("cursor", "same"))
        assertEquals(listOf("1"), collectPlaylist(first, { notices += it }) { _, _ -> first }.map { it.id })
        assertEquals(listOf(1), notices)
    }
}
