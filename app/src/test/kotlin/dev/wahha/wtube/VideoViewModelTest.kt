package dev.wahha.wtube

import androidx.lifecycle.viewModelScope
import dev.wahha.wtube.data.Comment
import dev.wahha.wtube.data.MembersOnly
import dev.wahha.wtube.data.PageOf
import dev.wahha.wtube.data.VideoDetails
import dev.wahha.wtube.data.VideoItem
import dev.wahha.wtube.data.account.Account
import dev.wahha.wtube.data.account.Session
import dev.wahha.wtube.data.innertube.LikeStatus
import dev.wahha.wtube.data.innertube.VideoState
import dev.wahha.wtube.data.innertube.Watch
import dev.wahha.wtube.data.innertube.WatchVideo
import dev.wahha.wtube.ui.video.VideoSource
import dev.wahha.wtube.ui.video.VideoViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import java.io.IOException

/** Opening videos on the player sheet: what is fetched, when, and what the sheet is left showing. */
@OptIn(ExperimentalCoroutinesApi::class)
class VideoViewModelTest {
    @Before fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun reset() {
        vm.viewModelScope.cancel()
        runBlocking { Account.save(null) }
        Dispatchers.resetMain()
    }

    private class FakeSource : VideoSource {
        val fetched = mutableListOf<String>()
        val failing = mutableSetOf<String>()
        val refused = mutableSetOf<String>()
        var streamsThenWait: CompletableDeferred<Unit>? = null

        override suspend fun video(id: String, onStreams: () -> Unit): VideoDetails {
            fetched += id
            streamsThenWait?.let {
                onStreams()
                it.await()
            }
            if (id in failing) throw IOException("offline")
            if (id in refused) throw PaidContentException("This video is only available for members of the channel of this video")
            val item = VideoItem(id, "title $id", null, "c", null, null, duration = 60, views = 1, uploaded = null, isLive = false)
            return VideoDetails(item, "", likes = 1, subscribers = 1, uploadedAt = null, related = emptyList(), chapters = emptyList(), storyboard = emptyList())
        }

        override suspend fun watch(id: String) = Watch(
            state = Account.active?.let { VideoState(LikeStatus.LIKE, "c", it.authUser == 0) },
            commentsToken = null,
            video = WatchVideo("title $id", "c", "https://www.youtube.com/channel/UCx"),
        )
        override suspend fun comments(id: String, page: Page?) = PageOf<Comment>(emptyList(), null)
        override suspend fun dislikes(id: String) = 5L
    }

    private val source = FakeSource()
    private val vm by lazy { VideoViewModel(source) }

    @Test
    fun switchingAccountsRefreshesActionsWithoutRestartingTheVideo() = runBlocking {
        Account.save(Session("SID=a"))
        vm.open("a")
        vm.playStarted()
        val comments = vm.comments
        assertEquals(true, vm.state?.subscribed)
        Account.save(Session("SID=a", authUser = 1))
        assertEquals(false, vm.state?.subscribed)
        assertTrue(comments !== vm.comments)
        Account.signOut()
        assertNull(vm.state)
        assertFalse(vm.playPending)
        assertEquals(listOf("a"), source.fetched)
    }

    @Test
    fun openLoadsThePageAndAsksToPlay() {
        vm.open("a")
        assertEquals("a", vm.details?.item?.id)
        assertNull(vm.error)
        assertTrue(vm.playPending)
        assertEquals(5L, vm.dislikes)
        assertNotNull(vm.comments)
    }

    @Test
    fun aRefusedVideoGetsItsNameFromTheWatchPage() {
        source.refused += "a"
        vm.open("a")
        assertTrue(MembersOnly.refused(vm.error!!))
        assertEquals("title a", vm.membersOnly?.title)
        assertNull(vm.details)

        // The next video starts clean.
        vm.open("b")
        assertNull(vm.error)
        assertNull(vm.membersOnly)
    }

    @Test
    fun anOrdinaryFailureIsNotARefusal() {
        source.failing += "a"
        vm.open("a")
        assertFalse(MembersOnly.refused(vm.error!!))
        assertNull(vm.membersOnly)
    }

    @Test
    fun adoptingThePlayingVideoDoesNotAskToPlay() {
        vm.open("a", play = false)
        assertFalse(vm.playPending)
        assertEquals("a", vm.details?.item?.id)
    }

    @Test
    fun failureShowsTheError() {
        source.failing += "a"
        vm.open("a")
        assertTrue(vm.error is IOException)
        assertNull(vm.details)
    }

    @Test
    fun openingTheSameVideoAgainDoesNotRefetch() {
        vm.open("a")
        vm.open("a")
        assertEquals(listOf("a"), source.fetched)
    }

    @Test
    fun openingAFailedVideoAgainRetries() {
        source.failing += "a"
        vm.open("a")
        source.failing.clear()
        vm.open("a")
        assertEquals(listOf("a", "a"), source.fetched)
        assertNull(vm.error)
        assertEquals("a", vm.details?.item?.id)
    }

    @Test
    fun anotherVideoReplacesThePageAndCanGoBack() {
        vm.open("a")
        vm.open("b")
        assertEquals("b", vm.details?.item?.id)
        assertTrue(vm.hasPrevious)
        vm.playPrevious()
        assertEquals("a", vm.id)
        assertFalse(vm.hasPrevious)
    }

    @Test
    fun streamsAheadOfThePageCanStartTheVideo() {
        val page = CompletableDeferred<Unit>()
        source.streamsThenWait = page
        vm.open("a")
        assertEquals("a", vm.streamsReady)
        assertNull(vm.details)
        assertTrue(vm.playPending)
        vm.playStarted()
        assertTrue(vm.recordPending)
        page.complete(Unit)
        assertEquals("a", vm.details?.item?.id)
    }

    @Test
    fun anotherVideoForgetsThePendingHistoryEntry() {
        vm.open("a")
        vm.playStarted()
        vm.open("b")
        assertFalse(vm.recordPending)
    }
}
