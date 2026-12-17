package dev.wahha.wtube.data

import android.content.Context
import android.os.Build
import android.os.Process
import dev.wahha.wtube.BuildConfig
import dev.wahha.wtube.dpi.Dpi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The phone's own error log for "Share log": crashes are kept in a file (the process that crashed takes its
 * logcat with it), everything else comes from this process's logcat when the log is shared. Nothing leaves
 * the phone on its own; stream links and cookies are cut out before anything is written or shared.
 */
object ErrorLog {
    private const val MAX_CRASH_BYTES = 64 * 1024
    // Warnings and errors from everyone in the process, plus our own notable events at info level. libc only
    // from errors up: MIUI floods it with property-access warnings, thousands per video, fatal signals are F.
    // gralloc4 only when fatal: MediaTek logs "Empty SMPTE 2094-40 data" as an error for every video frame.
    private val LogcatFilter = listOf("libc:E", "gralloc4:F", "*:W")
    private const val MAX_EVENT_BYTES = 64 * 1024
    private var crashes: File? = null
    private var events: File? = null

    fun init(context: Context) {
        events = File(context.filesDir, "events.log")
        val file = File(context.filesDir, "crashes.log").also { crashes = it }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { appendCrash(file, "${timestamp()} crash in ${thread.name}\n${e.stackTraceToString()}") }
            previous?.uncaughtException(thread, e)
        }
    }

    private fun appendCrash(file: File, text: String) {
        val old = if (file.exists()) file.readText() else ""
        file.writeText((old + redact(text) + "\n").takeLast(MAX_CRASH_BYTES))
    }

    /**
     * Keeps [text] in the app's own event file, which survives restarts and goes into the shared log. Some phones
     * (realme/ColorOS) hand an app almost none of its logcat, so what matters for a report goes here too.
     */
    fun note(text: String) {
        val file = events ?: return
        val time = timestamp()
        // Off the caller's thread: the player and the bypass note things from the main one.
        writer.execute {
            val line = "$time ${redact(text)}\n"
            synchronized(this) {
                runCatching {
                    if (file.length() > MAX_EVENT_BYTES) file.writeText(file.readText().takeLast(MAX_EVENT_BYTES / 2))
                    file.appendText(line)
                }
            }
        }
    }

    /** One thread for [note], so lines keep their order. */
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "ErrorLog").apply { isDaemon = true } }

    suspend fun clear(context: Context) = withContext(Dispatchers.IO) {
        writer.submit {
            listOfNotNull(events, crashes, File(context.cacheDir, "logs")).forEach {
                check(!it.exists() || if (it.isDirectory) it.deleteRecursively() else it.delete())
            }
        }.get()
    }

    /** Writes the report into the cache for sharing: versions, saved crashes, then this run's log. */
    suspend fun report(context: Context): File = withContext(Dispatchers.IO) {
        // Notes still on their way to the file go in too.
        runCatching { writer.submit {}.get() }
        val logcat = runCatching {
            val command = listOf("logcat", "-d", "-v", "threadtime", "--pid=${Process.myPid()}") + LogcatFilter
            ProcessBuilder(command).redirectErrorStream(true).start().inputStream.bufferedReader().use { it.readText() }
        }.getOrElse { "logcat unavailable: $it" }
        // byedpi lives in processes of its own; its lines are found by tag (only this app's are readable).
        val bypass = runCatching {
            val command = listOf("logcat", "-d", "-v", "threadtime", "-t", "300", "-s", "proxy:I", "DpiService:V", "Dpi:V")
            ProcessBuilder(command).redirectErrorStream(true).start().inputStream.bufferedReader().use { it.readText() }
        }.getOrElse { "logcat unavailable: $it" }
        val text = buildString {
            appendLine("WTube ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE}), extractor ${BuildConfig.EXTRACTOR_VERSION}")
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Written ${timestamp()}")
            appendLine("Bypass: ${Dpi.describe()}")
            appendLine()
            appendLine("== Crashes ==")
            appendLine(crashes?.takeIf { it.exists() }?.readText()?.ifBlank { null } ?: "none")
            appendLine("== Events ==")
            appendLine(events?.takeIf { it.exists() }?.let { synchronized(this@ErrorLog) { it.readText() } }?.ifBlank { null } ?: "none")
            appendLine("== This run ==")
            append(logcat)
            appendLine("== Bypass ==")
            append(bypass)
        }
        val folder = File(context.cacheDir, "logs").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        folder.listFiles()?.filter { it.isFile && it.name.startsWith("wtube-log") && it.lastModified() < cutoff }
            ?.forEach { it.delete() }
        File.createTempFile("wtube-log-", ".txt", folder).also { output ->
            try { output.writeText(redact(text)) } catch (e: Exception) {
                output.delete()
                throw e
            }
        }
    }

    private val StreamLink = Regex("""https?://[^\s"'<>]*googlevideo\.com[^\s"'<>]*""")
    private val CookieValue = Regex("""\b(SAPISID|APISID|HSID|SSID|SID|SIDCC|LOGIN_INFO|__Secure-[\w-]+|__Host-[\w-]+)=[^;\s]+""")
    // The header carries one hash per scheme: SAPISIDHASH, SAPISID1PHASH, SAPISID3PHASH.
    private val AuthHeader = Regex("""\b(SAPISID\w*HASH)\s+\S+""")

    private val VideoId = Regex("""(\[player] |[?&]v=|youtu\.be/|/shorts/|(?:for|on|of|refreshing|Fetching) )[A-Za-z0-9_-]{11}(?![A-Za-z0-9_-])""")
    private val Address = Regex("""(?i)(?:[\w.-]+/)?(?:<unresolved>|\[[a-f0-9:%.]+]|[a-z][\w.-]*|\d+(?:\.\d+){3}):\d{1,5}\b|(?:\d{1,3}\.){3}\d{1,3}""")

    /** Cuts stream links (they name the IP and session) and cookie values out of [text]. */
    fun redact(text: String): String = text
        .replace(StreamLink, "[googlevideo link]")
        .replace(CookieValue) { "${it.groupValues[1]}=[cut]" }
        .replace(AuthHeader) { "${it.groupValues[1]} [cut]" }
        .replace(Address, "[address]")
        .replace(VideoId) { it.groupValues[1] + "[id]" }

    private fun timestamp() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
}
