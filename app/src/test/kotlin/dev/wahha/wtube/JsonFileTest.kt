package dev.wahha.wtube

import android.content.ContextWrapper
import dev.wahha.wtube.data.History
import dev.wahha.wtube.data.HistoryEntry
import dev.wahha.wtube.data.JsonFile
import dev.wahha.wtube.data.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class JsonFileTest {
    @get:Rule val folder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test fun clearBeforeInitialReadDoesNotMergeOldData() = runBlocking {
        var current = "old"
        val file = File(folder.newFolder(), "test.json").apply { writeText("\"old\"") }
        val disk = JsonFile("test", String.serializer()) { current }
        disk.overwrite { current = "new" }
        disk.load(file) { current = it ?: current }
        disk.awaitLoaded()
        assertEquals("new", current)
    }

    @Test fun forgetInvalidatesAnInFlightSnapshotAndAllowsNewSaves() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val file = File(folder.newFolder(), "queue.json")
        var value = "old"
        val disk = JsonFile("test", String.serializer()) {
            val snapshot = value
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            snapshot
        }
        disk.load(file) {}
        disk.save()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        disk.forget(file) { value = "new" }
        release.countDown()
        disk.save()
        val deadline = System.currentTimeMillis() + 5000
        while (!file.exists() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals("new", json.decodeFromString(String.serializer(), file.readText()))
    }

    @Test fun restoreWaitsForDiskAndDoesNotPublishFailedWrites() = runBlocking {
        var current = "old"
        val file = File(folder.newFolder(), "test.json")
        val disk = JsonFile("test", String.serializer()) { current }
        disk.load(file) { current = it ?: "initial" }
        disk.replace("new") { current = it }
        assertEquals("new", current)
        assertEquals("new", json.decodeFromString<String>(file.readText()))

        // Make the destination unusable for the next atomic replacement.
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        val result = runCatching { disk.replace("lost") { current = it } }
        assertTrue(result.isFailure)
        assertEquals("new", current)
    }

    private fun video(id: String) =
        VideoItem(id, "t", null, "c", null, null, duration = 60, views = 1, uploaded = null, isLive = false)

    // Changes from many threads, the first of them before the file finished loading: the file must end
    // up with the latest state and keep everything that was on disk.
    @Test
    fun parallelChangesDuringLoadLoseNothing() {
        val dir = folder.newFolder()
        val file = File(dir, "history.json")
        val old = (1..200).map { HistoryEntry(video("old$it"), watchedAt = it.toLong()) }
        file.writeText(json.encodeToString(old))

        History.init(object : ContextWrapper(null) {
            override fun getFilesDir() = dir
        })
        runBlocking(Dispatchers.Default) {
            (1..100).map { launch { History.record(video("new$it")) } }.joinAll()
        }

        val deadline = System.currentTimeMillis() + 5_000
        var onDisk: List<HistoryEntry>? = null
        while (System.currentTimeMillis() < deadline) {
            onDisk = runCatching { json.decodeFromString<List<HistoryEntry>>(file.readText()) }.getOrNull()
            if (History.loaded.value && onDisk == History.entries.value) break
            Thread.sleep(50)
        }
        assertEquals(History.entries.value, onDisk)
        val ids = onDisk!!.mapTo(HashSet()) { it.video.id }
        assertTrue("old entries lost", (1..200).all { "old$it" in ids })
        assertTrue("new entries lost", (1..100).all { "new$it" in ids })
        assertTrue("temp files left", dir.list()!!.none { it.endsWith(".tmp") })
    }

    // An unreadable file is kept aside as .bad instead of being replaced by the first save.
    @Test
    fun unreadableFileIsKeptAside() {
        val dir = folder.newFolder()
        val file = File(dir, "list.json")
        file.writeText("{not json")
        val loaded = java.util.concurrent.CompletableFuture<List<String>?>()
        val disk = dev.wahha.wtube.data.JsonFile("Test", ListSerializer(String.serializer())) { listOf("new") }
        disk.load(file) { loaded.complete(it) }
        assertEquals(null, loaded.get(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("{not json", File(dir, "list.json.bad").readText())
    }
}
