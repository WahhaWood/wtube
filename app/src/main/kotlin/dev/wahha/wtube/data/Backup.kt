package dev.wahha.wtube.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.File
import java.io.IOException

/**
 * What survives a reinstall or a new phone through a file: settings, watch history with positions, past
 * searches, what is hidden from recommendations and watch time statistics. Not the account (cookies stay sealed on this phone)
 * and not downloads (they are files).
 */
@Serializable
class Backup(
    val version: Int = VERSION,
    val settings: AppSettings,
    val history: List<HistoryEntry>,
    val searches: List<String>? = null,
    val hidden: HiddenItems? = null,
    val stats: List<StatsEntry>? = null,
) {
    companion object {
        const val VERSION = 1
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        const val MAX_BYTES = 16 * 1024 * 1024

        suspend fun export(): String {
            Settings.loaded.first { it }
            History.awaitLoaded()
            Hidden.awaitLoaded()
            SearchHistory.awaitLoaded()
            WatchStats.awaitLoaded()
            return current().also { if (it.toByteArray().size > MAX_BYTES) throw InputTooLarge() }
        }

        fun current(): String = json.encodeToString(serializer(), Backup(settings = Settings.current.value, history = History.entries.value, searches = SearchHistory.queries.value, hidden = Hidden.items.value, stats = WatchStats.entries.value))

        /** Older files may lack entire sections or individual settings, including privacy choices. */
        fun parse(text: String, current: AppSettings = Settings.current.value): Backup {
            val root = json.parseToJsonElement(text).jsonObject
            val stored = root.getValue("settings").jsonObject
            val defaults = json.encodeToJsonElement(AppSettings.serializer(), current).jsonObject
            val merged = JsonObject(root + ("settings" to JsonObject(defaults + stored)))
            return json.decodeFromJsonElement(serializer(), merged).also {
                require(it.version == VERSION) { "Unsupported backup version" }
                val today = WatchStats.dayOf(System.currentTimeMillis())
                require(it.stats.orEmpty().all { row -> row.day in 0..(today + 1) && row.validTime() })
                require(
                    it.history.all { row ->
                        val duration = row.video.duration
                        duration in -1..(Long.MAX_VALUE / 1000) && row.positionMs >= 0 &&
                            (duration <= 0 || row.positionMs <= duration * 1000)
                    },
                )
                require(it.settings.speed in Settings.SpeedRange) { "speed ${it.settings.speed}" }
            }
        }

        private val restoring = Mutex()
        @Volatile private var journal: RestoreJournal? = null

        internal fun prepareRecovery(context: Context) {
            journal = RestoreJournal(context.filesDir)
        }

        /** Keep the durable intent if any store fails; startup retries the same complete import. */
        internal suspend fun recover() = restoring.withLock {
            val log = journal ?: return@withLock
            withContext(Dispatchers.IO + NonCancellable) { applyPending(log) }
        }

        /** Stage before changing any store. Once an intent is on disk cancellation cannot stop it midway. */
        suspend fun restore(backup: Backup) = restoring.withLock {
            require(backup.version == VERSION)
            val log = checkNotNull(journal)
            val staged = json.encodeToString(serializer(), backup)
            if (staged.toByteArray().size > MAX_BYTES) throw InputTooLarge()
            withContext(Dispatchers.IO + NonCancellable) {
                applyPending(log)
                log.stage(staged)
                applyPending(log)
            }
        }

        private suspend fun applyPending(log: RestoreJournal) {
            val staged = log.pending() ?: return
            val backup = json.decodeFromString(serializer(), staged)
            require(backup.version == VERSION)
            History.replace(backup.history)
            backup.searches?.let { SearchHistory.replace(it) }
            backup.hidden?.let { Hidden.replace(it) }
            backup.stats?.let { WatchStats.replace(it) }
            // Settings.publish comes last: the language can recreate the activity.
            Settings.loaded.first { it }
            Settings.restore(backup.settings)
            log.complete()
        }

    }
}

internal class RestoreJournal(root: File) {
    private val staged = File(root, "restore-backup.pending")
    private val applied = File(root, "restore-backup.applied")

    fun stage(data: String) {
        check(!staged.exists()) { "An import is already pending" }
        writeAtomically(staged, data)
    }

    fun pending(): String? {
        // Clean up an already committed intent if the process died right after the rename.
        applied.delete()
        return if (staged.exists()) staged.inputStream().use { it.readLimited(Backup.MAX_BYTES) } else null
    }

    fun complete() {
        if (!staged.renameTo(applied)) throw IOException("Could not finalize restored backup")
        applied.delete()
    }
}

internal class InputTooLarge : Exception()

internal fun InputStream.readLimited(limit: Int): String {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer, 0, minOf(buffer.size, limit - result.size() + 1))
        if (n == -1) return result.toString("UTF-8")
        if (n == 0 || n > limit - result.size()) throw InputTooLarge()
        result.write(buffer, 0, n)
    }
}
