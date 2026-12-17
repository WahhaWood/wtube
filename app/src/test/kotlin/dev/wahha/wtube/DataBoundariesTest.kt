package dev.wahha.wtube

import dev.wahha.wtube.data.ExtractionHttpFailure
import dev.wahha.wtube.data.RestoreJournal
import dev.wahha.wtube.data.account.Cookies
import dev.wahha.wtube.data.innertube.isTrackingUrl
import dev.wahha.wtube.data.isRetryableExtraction
import dev.wahha.wtube.data.releaseOnEnd
import dev.wahha.wtube.data.retryExtraction
import dev.wahha.wtube.data.validVideoId
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataBoundariesTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun importedCookiesRetainOnlyRootCookiesApplicableToYoutubeOrigin() {
        val rows = listOf(
            listOf(".youtube.com", "TRUE", "/", "TRUE", "1100", "SAPISID", "valid"),
            listOf("www.youtube.com", "FALSE", "/", "TRUE", "0", "SID", "session"),
            listOf("music.youtube.com", "FALSE", "/", "TRUE", "1100", "SID", "other-host"),
            listOf("youtube.com", "FALSE", "/", "TRUE", "1100", "SID", "parent-only"),
            listOf("www.youtube.com", "FALSE", "/watch", "TRUE", "1100", "SID", "other-path"),
            listOf("www.youtube.com", "FALSE", "/", "TRUE", "1000", "SAPISID", "expired"),
        ).joinToString("\n") { it.joinToString("\t") }
        assertEquals(mapOf("SAPISID" to "valid", "SID" to "session"), Cookies.fromNetscape(rows, nowSeconds = 1000))
    }

    @Test fun trackingIsOnlyForKnownHttpsStatsEndpoints() {
        fun allowed(url: String) = isTrackingUrl(url.toHttpUrl())
        assertTrue(allowed("https://s.youtube.com/api/stats/playback?docid=123"))
        assertTrue(allowed("https://www.youtube.com/api/stats/watchtime"))
        assertFalse(allowed("https://www.youtube.com/some-other-page"))
        assertFalse(allowed("https://accounts.google.com/api/stats/playback"))
        assertFalse(allowed("https://s.youtube.com:8443/api/stats/playback"))
        assertFalse(allowed("http://s.youtube.com/api/stats/playback"))
    }

    @Test fun routedBodyReleasesOnlyOnConsumptionOrClose() {
        var releases = 0
        "content".toResponseBody().releaseOnEnd { releases++ }.use { body ->
            assertEquals(0, releases)
            assertEquals('c'.code, body.source().readByte().toInt())
            assertEquals(0, releases)
            assertEquals("ontent", body.source().readUtf8())
            assertEquals(1, releases)
        }
        assertEquals(1, releases)
        "".toResponseBody().releaseOnEnd { releases++ }.close()
        assertEquals(2, releases)
    }

    @Test fun restoreIntentSurvivesReopeningUntilCommitted() {
        val root = directory.newFolder()
        val original = RestoreJournal(root)
        assertNull(original.pending())
        original.stage("synthetic backup")
        val reopened = RestoreJournal(root)
        assertEquals("synthetic backup", reopened.pending())
        reopened.complete()
        assertNull(RestoreJournal(root).pending())
    }

    @Test fun sharedExtractionRetriesTransientFailuresButNotPermanentOrCancelled() = runBlocking {
        val waited = mutableListOf<Long>()
        var attempt = 0
        val result = retryExtraction(pause = { waited.add(it) }) {
            when (++attempt) {
                1 -> throw ExtractionHttpFailure(503)
                2 -> throw SocketTimeoutException()
                else -> "ok"
            }
        }
        assertEquals("ok", result)
        assertEquals(listOf(350L, 1100L), waited)
        assertFalse(isRetryableExtraction(ExtractionHttpFailure(403)))
        assertFalse(isRetryableExtraction(CancellationException()))
        assertTrue(validVideoId("abcDEF123_-"))
        assertFalse(validVideoId("abcDEF123_-?x"))
    }
}
