package dev.wahha.wtube

import dev.wahha.wtube.data.HiddenChannel
import dev.wahha.wtube.data.HiddenItems
import dev.wahha.wtube.ui.shorts.ShortChannels
import dev.wahha.wtube.ui.video.ReplaySeeks
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoUiRegressionTest {
    @Test
    fun terminalReplayDoesNotFetchOnNaturalAdvanceButAllowsAnActualSeek() {
        val seeks = ReplaySeeks()
        for (at in 10_000L..60_000L step 500L) assertFalse(seeks.observe(at, 0L, 10_000L))
        assertTrue(seeks.observe(80_000L, 0L, 10_000L))
        // A failed fetch has not acknowledged the seek.
        assertTrue(seeks.observe(80_500L, 0L, 10_000L))
        seeks.loaded()
        assertFalse(seeks.observe(81_000L, 80_000L, 90_000L))
        assertTrue(seeks.observe(15_000L, 80_000L, 90_000L))
    }

    @Test
    fun shortChannelIdentityIsBoundedAndUsesCurrentHideSettings() {
        val channels = ShortChannels(limit = 2)
        val url = "https://www.youtube.com/channel/UCexample"
        val hidden = HiddenItems(channels = listOf(HiddenChannel(url, "example", null)))
        channels.remember("first", url)
        channels.remember("second", url)
        // Unknown later metadata or eviction of a full detail page does not erase the association.
        channels.remember("first", null)
        assertTrue(channels.isHidden("first", hidden))
        assertFalse(channels.isHidden("first", HiddenItems()))
        channels.remember("third", url)
        assertFalse(channels.isHidden("first", hidden))
        assertTrue(channels.isHidden("second", hidden))
    }
}
