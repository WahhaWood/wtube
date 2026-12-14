package dev.wahha.wtube.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Time spent playing one video on one local calendar day ([day] is the epoch day). */
@Serializable
data class StatsEntry(
    val day: Long,
    val videoId: String,
    val title: String,
    val channel: String? = null,
    val channelUrl: String? = null,
    val seconds: Long,
    val remainderMs: Int = 0,
) {
    internal val millis get() = seconds * 1000 + remainderMs

    internal fun validTime() = seconds in 0..WatchStats.MAX_SECONDS && remainderMs in 0..999 &&
        millis in 1..WatchStats.MAX_SECONDS * 1000

    internal fun plusTime(before: StatsEntry?): StatsEntry {
        if (before == null) return this
        val total = (millis + before.millis).coerceAtMost(WatchStats.MAX_SECONDS * 1000)
        return copy(seconds = total / 1000, remainderMs = (total % 1000).toInt())
    }
}

/**
 * How long videos were actually played, per day and video, on this phone. History keeps one row per video, so
 * it cannot tell this; the player service adds the seconds as they play. Nothing is recorded while saving
 * history is off.
 */
object WatchStats {
    internal const val MAX_SECONDS = 48 * 3600L
    private const val KEEP_DAYS = 400L
    private val state = MutableStateFlow<List<StatsEntry>>(emptyList())
    private val disk = JsonFile("WatchStats", ListSerializer(StatsEntry.serializer())) { state.value }

    val entries: StateFlow<List<StatsEntry>> = state.asStateFlow()

    internal suspend fun awaitLoaded() = disk.awaitLoaded()

    fun init(context: Context) {
        disk.load(File(context.filesDir, "stats.json")) { fromFile ->
            // Seconds counted before the file finished loading are added to what was on disk.
            state.update { current -> merge(fromFile.orEmpty(), current) }
        }
    }

    internal fun add(entries: List<StatsEntry>) {
        if (entries.isEmpty()) return
        val today = dayOf(System.currentTimeMillis())
        state.update { rows -> entries.fold(rows) { base, entry -> append(base, entry, today) } }
        disk.save()
    }

    fun clear() = disk.overwrite { state.value = emptyList() }

    /** The whole stats at once (a restored backup). */
    suspend fun replace(entries: List<StatsEntry>) = disk.replace(merge(emptyList(), entries)) { state.value = it }

    fun dayOf(millis: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toEpochDay()

    /** The loaded rows are already unique. A playback tick only changes one of them. */
    internal fun append(base: List<StatsEntry>, entry: StatsEntry, today: Long): List<StatsEntry> {
        val days = (today - KEEP_DAYS + 1)..(today + 1)
        if (entry.day !in days || !entry.validTime()) return base
        val rows = ArrayList<StatsEntry>(base.size + 1)
        var found = false
        for (row in base) {
            if (row.day !in days) continue
            if (row.day == entry.day && row.videoId == entry.videoId) {
                rows.add(entry.plusTime(row))
                found = true
            } else {
                rows.add(row)
            }
        }
        if (!found) rows.add(entry)
        return rows
    }

    /** Split elapsed playback at local midnight, including days with a daylight saving change. */
    internal fun split(entry: StatsEntry, endMs: Long, elapsedMs: Long, zone: ZoneId = ZoneId.systemDefault()): List<StatsEntry> = buildList {
        var start = endMs - elapsedMs.coerceIn(0, MAX_SECONDS * 1000)
        while (start < endMs) {
            val day = dayOf(start, zone)
            val midnight = LocalDate.ofEpochDay(day + 1).atStartOfDay(zone).toInstant().toEpochMilli()
            val until = minOf(endMs, midnight)
            val ms = until - start
            add(entry.copy(day = day, seconds = ms / 1000, remainderMs = (ms % 1000).toInt()))
            start = until
        }
    }

    /** Adds [extra] to [base]: the same video on the same day sums up; days older than [KEEP_DAYS] are dropped. */
    internal fun merge(base: List<StatsEntry>, extra: List<StatsEntry>, today: Long = dayOf(System.currentTimeMillis())): List<StatsEntry> {
        val sums = LinkedHashMap<Pair<Long, String>, StatsEntry>()
        for (entry in base + extra) {
            if (entry.day !in (today - KEEP_DAYS + 1)..(today + 1) || !entry.validTime()) continue
            val key = entry.day to entry.videoId
            sums[key] = entry.plusTime(sums[key])
        }
        return sums.values.toList()
    }
}

enum class StatsRange(val days: Int?, val chartBuckets: Int, val bucketDays: Int) {
    WEEK(7, 7, 1),
    MONTH(30, 30, 1),

    /** Everything counted, charted as the last twelve weeks. */
    ALL(null, 12, 7),
}

data class ChannelStat(val name: String, val url: String?, val seconds: Long)

data class VideoStat(val id: String, val title: String, val channel: String?, val seconds: Long)

data class StatsSummary(
    val totalSeconds: Long,
    val videos: Int,
    val activeDays: Int,
    /** Consecutive days with playback up to today (yesterday counts if today has none yet). */
    val streak: Int,
    /** Seconds per chart bucket, oldest first. */
    val chart: List<Long>,
    val channels: List<ChannelStat>,
    val topVideos: List<VideoStat>,
)

fun summarize(entries: List<StatsEntry>, today: Long, range: StatsRange, top: Int = 5): StatsSummary {
    val inRange = if (range.days == null) entries else entries.filter { it.day in (today - range.days + 1)..today }
    val bucketsFrom = today - range.chartBuckets * range.bucketDays + 1
    val chart = LongArray(range.chartBuckets)
    for (entry in entries) {
        if (entry.day < bucketsFrom || entry.day > today) continue
        chart[((entry.day - bucketsFrom) / range.bucketDays).toInt()] += entry.millis
    }
    val channels = inRange
        .filter { !it.channel.isNullOrBlank() }
        .groupBy { it.channelUrl ?: it.channel }
        .map { (_, list) -> ChannelStat(list.first().channel.orEmpty(), list.first().channelUrl, list.sumOf { it.millis } / 1000) }
        .sortedByDescending { it.seconds }
    val videos = inRange
        .groupBy { it.videoId }
        .map { (id, list) -> VideoStat(id, list.first().title, list.first().channel, list.sumOf { it.millis } / 1000) }
        .sortedByDescending { it.seconds }
    val activeDays = entries.map { it.day }.toSet()
    var streak = 0
    var day = if (today in activeDays) today else today - 1
    while (day in activeDays) {
        streak++
        day--
    }
    return StatsSummary(
        totalSeconds = inRange.sumOf { it.millis } / 1000,
        videos = videos.size,
        activeDays = inRange.map { it.day }.toSet().size,
        streak = streak,
        chart = chart.map { it / 1000 },
        channels = channels.take(top),
        topVideos = videos.take(top),
    )
}
