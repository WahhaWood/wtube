package dev.wahha.wtube

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.grack.nanojson.JsonParser
import dev.wahha.wtube.data.Updates
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.SocketTimeoutException

class UpdatesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun timeoutCountsAsAttemptButManualCheckStillRuns() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { folder.root.resolve("settings.preferences_pb") }
        var requests = 0
        suspend fun launch(now: Long, force: Boolean = false) {
            Updates.check(store, "1", force, now) {
                requests++
                throw SocketTimeoutException()
            }
        }
        launch(1000)
        launch(1001)
        assertEquals(1, requests)
        launch(1002, force = true)
        assertEquals(2, requests)
        launch(3_601_002)
        assertEquals(3, requests)
    }

    @Test
    fun versionsCompareNumerically() {
        assertTrue(Updates.isNewer("0.10.0", "0.9.2"))
        assertTrue(Updates.isNewer("1.0", "0.10.0"))
        assertFalse(Updates.isNewer("0.10.0", "0.10.0"))
        assertFalse(Updates.isNewer("0.10", "0.10.0"))
        assertFalse(Updates.isNewer("0.9.0", "0.10.0"))
    }

    @Test
    fun releaseTakesApkAssetAndStripsTagPrefix() {
        val json = """{"tag_name":"v0.11.0","html_url":"https://github.com/WahhaWood/wtube/releases/tag/v0.11.0","draft":false,"prerelease":false,
            "body":" Notes \n","assets":[{"name":"mapping.txt","browser_download_url":"https://github.com/WahhaWood/wtube/releases/download/v0.11.0/mapping.txt"},{"name":"WTube-0.11.0.apk","browser_download_url":"https://github.com/WahhaWood/wtube/releases/download/v0.11.0/WTube-0.11.0.apk"}]}"""
        val release = Updates.parse(JsonParser.`object`().from(json))!!
        assertEquals("0.11.0", release.version)
        assertEquals("https://github.com/WahhaWood/wtube/releases/download/v0.11.0/WTube-0.11.0.apk", release.url)
        assertEquals("Notes", release.notes)
    }

    @Test
    fun releaseWithoutApkFallsBackToPageAndDraftsAreIgnored() {
        val page = """{"tag_name":"v0.11.0","html_url":"https://github.com/WahhaWood/wtube/releases/tag/v0.11.0","assets":[]}"""
        assertEquals("https://github.com/WahhaWood/wtube/releases/tag/v0.11.0", Updates.parse(JsonParser.`object`().from(page))!!.url)
        assertNull(Updates.parse(JsonParser.`object`().from("""{"tag_name":"v9","draft":true}""")))
    }

    // The address comes from the network: only this repository on GitHub is ever opened.
    @Test
    fun linksOutsideTheRepositoryAreRefused() {
        val foreignApk = """{"tag_name":"v0.11.0","html_url":"https://github.com/WahhaWood/wtube/releases/tag/v0.11.0",
            "assets":[{"name":"WTube.apk","browser_download_url":"https://evil.example/WTube.apk"}]}"""
        assertEquals("https://github.com/WahhaWood/wtube/releases/tag/v0.11.0", Updates.parse(JsonParser.`object`().from(foreignApk))!!.url)
        val nothingOwn = """{"tag_name":"v0.11.0","html_url":"https://github.com/someone/else","assets":[]}"""
        assertNull(Updates.parse(JsonParser.`object`().from(nothingOwn)))
        for (url in listOf(
            "http://github.com/WahhaWood/wtube/releases",
            "https://github.com.evil.example/WahhaWood/wtube/",
            "https://github.com/WahhaWood/wtube/../../evil/x",
            "https://github.com/WahhaWood/wtube-fork/releases",
            "intent://github.com/WahhaWood/wtube#Intent;end",
        )) assertFalse(url, Updates.isOwnLink(url))
        assertTrue(Updates.isOwnLink("https://github.com/WahhaWood/wtube/releases/download/v0.28.0/WTube-0.28.0.apk"))
    }
}
