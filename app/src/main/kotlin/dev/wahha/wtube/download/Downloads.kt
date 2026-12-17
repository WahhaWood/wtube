package dev.wahha.wtube.download

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.util.Log
import androidx.core.content.ContextCompat
import dev.wahha.wtube.R
import dev.wahha.wtube.data.JsonFile
import dev.wahha.wtube.data.VideoItem
import dev.wahha.wtube.data.movedBefore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException

enum class DownloadState { QUEUED, RUNNING, PAUSED, DONE, FAILED }

/** The audio track picked in the player when the download was started: its language and kind (an `AudioTrackType` name). */
@Serializable
data class AudioChoice(val language: String, val kind: String?)

/** Metadata of the file still on disk while a replacement is pending or has failed. */
@Serializable
data class SavedDownload(val video: VideoItem, val quality: Int, val bytes: Long, val total: Long, val audio: AudioChoice?)

/**
 * One saved video or its sound. [quality] is the video height picked (0 for audio); [file] is where the
 * finished file lives; [bytes] of [total] counts every part being fetched, for the progress bar. The queue
 * goes by [order] (the user's, or the turn it joined in; 0 in files from before there was one), then [addedAt].
 */
@Serializable
data class Download(
    val video: VideoItem,
    val audioOnly: Boolean,
    val quality: Int,
    val file: String,
    val state: DownloadState = DownloadState.QUEUED,
    val bytes: Long = 0,
    val total: Long = 0,
    val error: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    val audio: AudioChoice? = null,
    val order: Long = 0,
    val previous: SavedDownload? = null,
    @Transient val runToken: Long = 0,
    @Transient val workerId: Long = 0,
) {
    val key: String get() = key(video.id, audioOnly)

    /** Has not started its turn yet or was stopped mid-way: the rows the user can put in order. */
    val waiting: Boolean get() = state == DownloadState.QUEUED || state == DownloadState.PAUSED

    companion object {
        fun key(videoId: String, audioOnly: Boolean) = if (audioOnly) "$videoId/audio" else videoId
    }
}

internal fun Download.savedMetadata(): SavedDownload? =
    if (state == DownloadState.DONE) SavedDownload(video, quality, bytes, total, audio) else previous

internal fun Download.completedArtifact(): Download? {
    if (state == DownloadState.DONE) return this
    val saved = previous ?: return null
    return copy(
        video = saved.video, quality = saved.quality, audio = saved.audio, bytes = saved.bytes, total = saved.total,
        state = DownloadState.DONE, error = null, previous = null, runToken = 0, workerId = 0,
    )
}

internal fun Download.ownsRun(current: Download): Boolean =
    runToken != 0L && key == current.key && addedAt == current.addedAt &&
        runToken == current.runToken && workerId == current.workerId && current.state == DownloadState.RUNNING

internal fun List<Download>.afterWorkerStopped(workerId: Long): List<Download> = map {
    if (it.state == DownloadState.RUNNING && it.workerId == workerId) it.copy(state = DownloadState.QUEUED, runToken = 0, workerId = 0) else it
}

/** Its lifecycle is changed under the Downloads monitor, along with claims and requeueing. */
internal class DownloadWorker(val id: Long) {
    @Volatile var stopped = false
        private set

    fun stop() {
        stopped = true
    }
}

private val QueueOrder = compareBy<Download>({ it.order }, { it.addedAt })

/** The waiting downloads in the order they would be fetched. */
internal fun List<Download>.waitingInOrder(): List<Download> = filter { it.waiting }.sortedWith(QueueOrder)

/** What is on its way, in the order it is fetched, above everything else as it was. */
internal fun List<Download>.arranged(): List<Download> =
    filter { it.state == DownloadState.RUNNING } + waitingInOrder() + filter { it.state == DownloadState.DONE || it.state == DownloadState.FAILED }

/** The one to fetch next; a paused one sits out. */
internal fun List<Download>.nextInQueue(): Download? = filter { it.state == DownloadState.QUEUED }.minWithOrNull(QueueOrder)

/** Past every order in use, so a new download joins the end of a queue the user has arranged. */
internal fun List<Download>.queueEnd(): Long = (maxOfOrNull { it.order } ?: 0) + 1

/** [key] placed right above [before] (at the end when null) among the waiting ones; their order is written out anew. */
internal fun List<Download>.withMoved(key: String, before: String?): List<Download> {
    val orders = waitingInOrder().movedBefore(Download::key, key, before).withIndex().associate { (index, download) -> download.key to index + 1L }
    return map { download -> orders[download.key]?.let { download.copy(order = it) } ?: download }
}

internal fun List<Download>.pausing(selected: (Download) -> Boolean): List<Download> =
    map { if (selected(it) && (it.state == DownloadState.QUEUED || it.state == DownloadState.RUNNING)) it.copy(state = DownloadState.PAUSED) else it }

internal fun List<Download>.unpausing(selected: (Download) -> Boolean): List<Download> =
    map { if (selected(it) && it.state == DownloadState.PAUSED) it.copy(state = DownloadState.QUEUED) else it }

/** The list as a new process takes it over: a download running when the old one died goes back to the queue, a paused one stays paused. */
internal fun List<Download>.afterRestart(): List<Download> = map { if (it.state == DownloadState.RUNNING) it.copy(state = DownloadState.QUEUED, runToken = 0, workerId = 0) else it }

/**
 * Downloads, newest first, in one JSON file like [dev.wahha.wtube.data.History]. Files go to the app's
 * own external folders (Movies/WTube and Music/WTube under Android/data), which need no permission.
 * [DownloadService] does the fetching; this object is only the list.
 */
@SuppressLint("StaticFieldLeak") // holds the Application only
object Downloads {
    private const val PROGRESS_SAVE_MS = 5_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow<List<Download>>(emptyList())
    private val disk = JsonFile("Downloads", ListSerializer(Download.serializer())) { state.value }
    private var app: Context? = null
    @Volatile private var loaded = false
    @Volatile private var progressSavedAt = 0L

    val entries: StateFlow<List<Download>> = state.asStateFlow()

    fun init(context: Context) {
        app = context.applicationContext
        disk.load(File(context.filesDir, "downloads.json")) { fromFile ->
            val persisted = fromFile.orEmpty().afterRestart().associateBy { it.key }
            state.update { current ->
                val withSaved = current.map { entry ->
                    val older = persisted[entry.key]
                    if (entry.savedMetadata() == null && older != null) {
                        entry.copy(file = older.file, previous = older.savedMetadata())
                    } else {
                        entry
                    }
                }
                (withSaved + persisted.values).distinctBy { it.key }
            }
            // Older versions did not record stream identity, so their unverified parts cannot resume.
            fromFile.orEmpty().filter { it.state != DownloadState.DONE }.forEach { old ->
                for (suffix in listOf(".video", ".audio", ".tmp")) File(old.file + suffix).delete()
            }
            loaded = true
            resume()
        }
    }

    /** Starts the service if anything waits in the queue; a paused download waits for the user, not for this. */
    fun resume() {
        if (hasQueued()) startService()
    }

    /** A replacement gets its own parts. Keep the old file until the new one is ready. */
    @Synchronized
    fun enqueue(video: VideoItem, audioOnly: Boolean, quality: Int, audio: AudioChoice? = null) {
        val download = newDownload(video, audioOnly, quality, System.currentTimeMillis(), audio) ?: return
        var old: Download? = null
        change { list ->
            old = list.firstOrNull { it.key == download.key }
            val entry = download.copy(file = old?.file ?: download.file, order = list.queueEnd(), previous = old?.savedMetadata())
            listOf(entry) + list.filterNot { it.key == entry.key }
        }
        old?.let { replaced -> scope.launch { discardParts(replaced) } }
        startService()
    }

    /** Check file availability off the main thread without overwriting a newer attempt. */
    suspend fun reconcile() {
        disk.awaitLoaded()
        val context = app ?: return
        val checked = withContext(Dispatchers.IO) {
            state.value.filter { it.state == DownloadState.DONE }.associateWith { entry ->
                val file = File(entry.file)
                val size = file.length()
                when {
                    size > 0 && file.isFile && file.canRead() -> entry.copy(bytes = size, error = null)
                    !file.path.startsWith(context.filesDir.path + "/") &&
                        runCatching { Environment.getExternalStorageState(file) }.getOrNull() !in
                        setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY) ->
                        entry.copy(error = context.getString(R.string.download_storage))
                    else -> entry.copy(state = DownloadState.FAILED, error = context.getString(R.string.download_missing))
                }
            }
        }
        change { list -> list.map { checked[it] ?: it } }
    }

    /**
     * Queues a whole list (a playlist) at up to [quality], fetched in the list's order and shown in it.
     * Videos already saved or on their way are left alone; failed ones are queued again. Returns how many were queued.
     */
    suspend fun enqueueAll(videos: List<VideoItem>, audioOnly: Boolean, quality: Int): Int {
        reconcile()
        val now = System.currentTimeMillis()
        val kept = state.value.filter { it.state != DownloadState.FAILED }.mapTo(HashSet()) { it.key }
        // Later in the list = added later, so the queue takes them in order.
        val fresh = videos.distinctBy { it.id }.filter { Download.key(it.id, audioOnly) !in kept }
            .mapIndexedNotNull { index, video -> newDownload(video, audioOnly, quality, now + index) }
        if (fresh.isEmpty()) return 0
        var replaced = emptyList<Download>()
        var count = 0
        change { list ->
            val existing = list.associateBy { it.key }
            val additions = fresh.filter { item ->
                val old = existing[item.key]
                old == null || (old.state == DownloadState.FAILED && old.addedAt < item.addedAt)
            }
                .map { item ->
                    val old = existing[item.key]
                    item.copy(file = old?.file ?: item.file, order = list.queueEnd(), previous = old?.savedMetadata())
                }
            val keys = additions.mapTo(HashSet()) { it.key }
            replaced = list.filter { it.key in keys }
            count = additions.size
            additions + list.filterNot { it.key in keys }
        }
        scope.launch { replaced.forEach(::discardParts) }
        if (count > 0) startService()
        return count
    }

    // The timestamp also distinguishes attempts, including two taps in the same millisecond.
    private var lastAdded = 0L

    @Synchronized
    private fun newDownload(video: VideoItem, audioOnly: Boolean, quality: Int, addedAt: Long, audio: AudioChoice? = null): Download? {
        val context = app ?: return null
        val folder = context.getExternalFilesDir(if (audioOnly) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) ?: context.filesDir
        val name = safeFileName(video.title).ifEmpty { video.id } + " [${video.id}]" + if (audioOnly) ".m4a" else ".mp4"
        val previous = find(Download.key(video.id, audioOnly))
        lastAdded = maxOf(addedAt, lastAdded + 1, (previous?.addedAt ?: 0) + 1)
        val file = previous?.file ?: File(File(folder, "WTube"), name).absolutePath
        return Download(video, audioOnly, quality, file, addedAt = lastAdded, audio = audio)
    }

    /** Stops (the service notices) and deletes [key] with its files. */
    fun remove(key: String) {
        var removed: Download? = null
        change { list ->
            removed = list.firstOrNull { it.key == key }
            list.filterNot { it.key == key }
        }
        val gone = removed ?: return
        scope.launch {
            discardParts(gone)
            synchronized(this@Downloads) {
                if (find(key)?.file != gone.file) File(gone.file).delete()
            }
        }
    }

    fun retry(key: String) {
        change { list -> list.map { if (it.key == key && it.state == DownloadState.FAILED) it.copy(state = DownloadState.QUEUED, error = null) else it } }
        startService()
    }

    /** Stops [key] with its parts kept (the service notices); it continues only when asked to. */
    fun pause(key: String) = change { list -> list.pausing { it.key == key } }

    fun unpause(key: String) {
        change { list -> list.unpausing { it.key == key } }
        startService()
    }

    fun pauseAll() = change { list -> list.pausing { true } }

    fun unpauseAll() {
        change { list -> list.unpausing { true } }
        startService()
    }

    /** Puts waiting [key] right above [before], or last when null. */
    fun move(key: String, before: String?) = change { list -> list.withMoved(key, before) }

    /** The finished download of [videoId] (its picture with sound, or the sound alone), if its file is there. */
    fun finished(videoId: String, audioOnly: Boolean): Download? =
        find(Download.key(videoId, audioOnly))?.completedArtifact()?.takeIf {
            val file = File(it.file)
            file.isFile && file.length() > 0 && file.canRead()
        }

    private var workerCount = 0L
    private var runCount = 0L

    @Synchronized
    internal fun newWorker(): DownloadWorker = DownloadWorker(++workerCount)

    /** Invalidates the stopping service, not any successor, and returns only its claims to the queue. */
    @Synchronized
    internal fun stopWorker(worker: DownloadWorker) {
        if (worker.stopped) return
        worker.stop()
        change { list -> list.afterWorkerStopped(worker.id) }
    }

    /** Pauses what is being fetched now, from the notification. */
    internal fun pauseRunning() = change { list -> list.pausing { it.state == DownloadState.RUNNING } }

    /** Marks the next in the queue as running and returns it. One step, so a pause tapped just now is not overwritten. */
    @Synchronized
    internal fun claim(worker: DownloadWorker): Download? {
        if (!loaded || worker.stopped) return null
        var claimed: Download? = null
        change { list ->
            claimed = list.nextInQueue()?.copy(state = DownloadState.RUNNING, error = null, runToken = ++runCount, workerId = worker.id)
            claimed?.let { taken -> list.map { if (it.key == taken.key) taken else it } } ?: list
        }
        return claimed
    }

    internal fun hasQueued(): Boolean = state.value.any { it.state == DownloadState.QUEUED }

    internal fun find(key: String): Download? = state.value.firstOrNull { it.key == key }

    /** Whether [download] should go on: still listed, not replaced by a newer copy of the same video, not paused. */
    internal fun wanted(download: Download): Boolean =
        find(download.key)?.let(download::ownsRun) == true

    /** Changes [download] if it is still the listed one: a replaced download's late news is dropped. */
    internal fun update(download: Download, transform: (Download) -> Download) =
        change { list -> list.map { if (download.ownsRun(it)) transform(it) else it } }

    /**
     * Moves the progress bar at once but reaches the disk at most every [PROGRESS_SAVE_MS]: after a restart
     * the parts on disk say where to resume, the saved count only fills the bar until the first chunk.
     */
    internal fun progress(download: Download, bytes: Long) {
        state.update { list -> list.map { if (download.ownsRun(it)) it.copy(bytes = bytes) else it } }
        val now = System.currentTimeMillis()
        if (now - progressSavedAt >= PROGRESS_SAVE_MS) {
            progressSavedAt = now
            disk.save()
        }
    }

    /** Each attempt has private staging files, including the output of the muxer. */
    internal fun partsOf(download: Download): List<File> {
        val prefix = File(File(download.file).parentFile, ".${download.video.id}.${download.audioOnly}.${download.addedAt}")
        return listOf(File(download.file), File("$prefix.video"), File("$prefix.audio"), File("$prefix.tmp"))
    }

    internal fun discardParts(download: Download) {
        partsOf(download).drop(1).forEach {
            it.delete()
            File("${it.path}.id").delete()
        }
    }

    // Only the final rename and state transition are serialized with queue changes.
    @Synchronized
    internal fun publish(download: Download, staged: File) {
        if (!wanted(download)) throw CancellationException("Download paused or removed")
        val stagedSize = staged.length()
        if (!staged.isFile || stagedSize <= 0) throw IOException("No finished download to move")
        if (!staged.renameTo(File(download.file))) throw IOException("Could not move the finished file")
        update(download) { it.copy(state = DownloadState.DONE, bytes = stagedSize, total = stagedSize, previous = null, runToken = 0, workerId = 0) }
    }

    private fun startService() {
        // The onLoaded callback merges any early enqueue with its previous completed artifact.
        if (!loaded) return
        val context = app ?: return
        // Android 12+ refuses a foreground service started from the background (a process woken for
        // playback); the queue then waits until the Downloads screen or a new download resumes it.
        runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
            .onFailure { Log.w("Downloads", "Service not started now: $it") }
    }

    @Synchronized
    private fun change(transform: (List<Download>) -> List<Download>) {
        state.update(transform)
        disk.save()
    }
}

/** The title as a file name: no characters file systems refuse, at most [NAME_BYTES] bytes of UTF-8 (the limit is 255 bytes, not characters). */
internal fun safeFileName(title: String): String {
    val clean = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "").trim()
    var bytes = 0
    var end = 0
    while (end < clean.length) {
        val next = clean.offsetByCodePoints(end, 1)
        bytes += clean.substring(end, next).toByteArray(Charsets.UTF_8).size
        if (bytes > NAME_BYTES) break
        end = next
    }
    return clean.substring(0, end).trim()
}

// Leaves room for " [id].mp4" and a temporary suffix under the 255-byte limit.
private const val NAME_BYTES = 200
