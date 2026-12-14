package dev.wahha.wtube

import android.os.Debug
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import dev.wahha.wtube.data.StatsEntry
import dev.wahha.wtube.data.WatchStats
import dev.wahha.wtube.data.writeJson
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.system.measureNanoTime

class StorageBenchmark {
    @Test
    fun fullHistory() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("storageBenchmark") == "true")
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File.createTempFile("stats", ".json", dir)
        val day = WatchStats.dayOf(System.currentTimeMillis())
        try {
            for (count in listOf(1, 10, 50)) {
                val rows = List(400 * count) {
                    StatsEntry(day - it / count, "video_$it", "Sample title for a video $it", "Channel $it", "https://www.youtube.com/channel/$it", 120)
                }
                val extra = rows.first()
                var merged = rows
                measure("merge", count) { merged = WatchStats.append(rows, extra, day) }
                measure("write", count) { writeJson(file, ListSerializer(StatsEntry.serializer()), merged) }
                Log.i(TAG, "rows=${rows.size} bytes=${file.length()}")
            }
        } finally {
            file.delete()
        }
    }

    private fun measure(name: String, count: Int, block: () -> Unit) {
        repeat(3) { block() }
        val before = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
        val times = List(20) { measureNanoTime(block) }.sorted()
        val bytes = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong() - before
        Log.i(TAG, "$name count=$count p95Us=${times[18] / 1000} meanAllocated=${bytes / times.size}")
    }

    private companion object {
        const val TAG = "WTubeStorage"
    }
}
