package dev.wahha.wtube.data

import android.util.Log
import dev.wahha.wtube.R
import dev.wahha.wtube.ui.components.Notices
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * The small JSON file behind a store ([History], [SearchHistory], [Hidden], downloads). It is read once,
 * then written by a single writer that starts only after the read: a change made while loading cannot
 * overwrite what was on disk, and writes cannot land out of order. [save] only marks the file dirty; the
 * writer takes [current] at write time, so a burst of changes costs one write of the latest state.
 */
internal class JsonFile<T>(private val tag: String, private val serializer: KSerializer<T>, private val current: () -> T) {
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ready = CompletableDeferred<File>()
    private val writing = Mutex()
    private val dirty = Channel<Unit>(Channel.CONFLATED)

    /** Reads [file] off the main thread, hands its contents (null if missing or unreadable) to [onLoaded], then starts saving. */
    fun load(file: File, onLoaded: (T?) -> Unit) {
        scope.launch {
            file.parentFile?.listFiles { f -> f.name.startsWith(file.name + ".") && f.name.endsWith(".tmp") }?.forEach { it.delete() }
            val fromFile = runCatching { if (file.exists()) json.decodeFromString(serializer, file.readText()) else null }
                .onFailure {
                    // Kept aside rather than overwritten by the first save, and the user is told.
                    val bad = File(file.path + ".bad")
                    val kept = runCatching { bad.delete(); file.renameTo(bad) }.getOrDefault(false)
                    Log.e(tag, "Unreadable ${file.name}, starting fresh" + if (kept) ", kept as ${bad.name}" else "", it)
                    Notices.show(R.string.data_file_damaged, file.name)
                }
                .getOrNull()
            synchronized(this@JsonFile) { onLoaded(if (superseded) null else fromFile) }
            ready.complete(file)
            dirty.consumeEach { write(file) }
        }
    }

    private var superseded = false

    suspend fun awaitLoaded() {
        ready.await()
    }

    /** Clearing a store must also discard a read still in flight, even when memory is empty. */
    @Synchronized
    fun overwrite(change: () -> Unit) {
        superseded = true
        change()
        save()
    }

    private var generation = 0L
    private var forgotten = false

    /** Invalidate pending snapshots before deleting. Never wait for encoding or fsync on the main thread. */
    @Synchronized
    fun forget(file: File?, clear: () -> Unit) {
        superseded = true
        generation++
        forgotten = true
        clear()
        file?.delete()
    }

    @Synchronized
    fun save() {
        forgotten = false
        dirty.trySend(Unit)
    }

    /** An import must wait for the initial read and a successful commit, even if a save was pending. */
    suspend fun replace(value: T, publish: (T) -> Unit) = withContext(Dispatchers.IO) {
        val file = ready.await()
        writing.withLock {
            writeJson(file, serializer, value)
            publish(value)
        }
    }

    private suspend fun write(file: File) {
        repeat(RETRIES) { attempt ->
            val failure = runCatching {
                writing.withLock {
                    val revision = synchronized(this@JsonFile) {
                        if (forgotten) return
                        generation
                    }
                    writeJson(file, serializer, current()) { tmp ->
                        synchronized(this@JsonFile) {
                            if (generation == revision) tmp.publish(file)
                        }
                    }
                }
            }.exceptionOrNull() ?: return
            Log.e(tag, "Could not save ${file.name} (attempt ${attempt + 1})", failure)
            delay(1_000L shl attempt)
        }
    }

    private companion object {
        const val RETRIES = 3
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal fun <T> writeJson(file: File, serializer: KSerializer<T>, value: T, publish: (File) -> Unit = { it.publish(file) }) {
    writeAtomically(file, publish) { out ->
        val buffer = out.buffered()
        Json.encodeToStream(serializer, value, buffer)
        buffer.flush()
    }
}

internal fun writeAtomically(file: File, text: String) = writeAtomically(file, { it.publish(file) }) { it.write(text.toByteArray()) }

private fun File.publish(file: File) {
    if (!renameTo(file)) throw IOException("Could not move $name over ${file.name}")
}

/** Replaces [file] whole: a crash halfway leaves the old contents and at most a stray `.tmp`. */
private fun writeAtomically(file: File, publish: (File) -> Unit, write: (FileOutputStream) -> Unit) {
    val tmp = File.createTempFile(file.name + ".", ".tmp", file.parentFile)
    try {
        FileOutputStream(tmp).use { out ->
            write(out)
            out.fd.sync()
        }
        publish(tmp)
    } finally {
        tmp.delete()
    }
}
