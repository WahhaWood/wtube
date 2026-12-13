package dev.wahha.wtube.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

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
                require(it.stats.orEmpty().all { row -> row.day in 0..(today + 1) && row.seconds in 1..WatchStats.MAX_SECONDS })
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

        /** Missing sections stay as they are. Apply the language change last, as it can recreate the activity. */
        suspend fun restore(backup: Backup) = restoring.withLock {
            History.replace(backup.history)
            backup.searches?.let { SearchHistory.replace(it) }
            backup.hidden?.let { Hidden.replace(it) }
            backup.stats?.let { WatchStats.replace(it) }
            Settings.restore(backup.settings)
        }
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
