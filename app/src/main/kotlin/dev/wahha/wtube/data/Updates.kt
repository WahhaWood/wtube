package dev.wahha.wtube.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException

/** A GitHub release newer than the installed build; [url] is the APK, or the release page without one. */
data class Release(val version: String, val url: String, val notes: String)

/** Looks for a newer WTube on GitHub Releases. Nothing is installed by itself: the browser downloads the APK. */
object Updates {
    private const val LATEST = "https://api.github.com/repos/WahhaWood/wtube/releases/latest"
    private const val EVERY_MS = 60 * 60 * 1000L

    private val state = MutableStateFlow<Release?>(null)

    /** The newer release to offer; "later" hides it until the next launch, never for good. */
    val available: StateFlow<Release?> = state.asStateFlow()

    // Keep the migrated keys separate from AppSettings and its exported backup.
    private val attempted = longPreferencesKey("updateAttempt")
    private val checked = longPreferencesKey("checked")
    private val version = stringPreferencesKey("version")
    private val url = stringPreferencesKey("url")
    private val notes = stringPreferencesKey("notes")

    /** Offers the release found earlier right away (no network). */
    suspend fun restore(context: Context, installed: String) {
        val prefs = try {
            Settings.preferences(context).data.first()
        } catch (_: IOException) {
            return
        }
        val found = prefs[version] ?: return
        val link = prefs[url] ?: return
        if (isNewer(found, installed) && isOwnLink(link)) state.value = Release(found, link, prefs[notes].orEmpty())
    }

    /** Opens the release in the browser; a missing browser is no crash. */
    fun open(context: Context, release: Release) {
        if (!isOwnLink(release.url)) return
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.url))) }
    }

    /**
     * Whether [url] leads into this app's own GitHub repository. The address comes from the network, so nothing
     * else is ever opened from it (after `..` is resolved: HttpUrl normalises the path).
     */
    fun isOwnLink(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.host == "github.com" && parsed.pathSegments.take(2) == listOf("WahhaWood", "wtube")
    }

    /**
     * Asks GitHub at most once an hour unless [force]. Returns the newer release found, or null; network errors count as none.
     * A found release is remembered and offered by [restore] on later launches.
     */
    suspend fun check(context: Context, installed: String, force: Boolean = false): Release? =
        check(Settings.preferences(context), installed, force, System.currentTimeMillis()) { latest() }

    internal suspend fun check(store: DataStore<Preferences>, installed: String, force: Boolean, now: Long, fetch: suspend () -> Release?): Release? {
        try {
            var allowed = false
            store.edit { prefs ->
                val last = prefs[attempted] ?: prefs[checked]
                if (force || last == null || now - last !in 0 until EVERY_MS) {
                    prefs[attempted] = now
                    allowed = true
                }
            }
            if (!allowed) return null
            val release = fetch()?.takeIf { isNewer(it.version, installed) }
            store.edit { prefs ->
                prefs[checked] = now
                if (release == null) {
                    prefs.remove(version)
                    prefs.remove(url)
                    prefs.remove(notes)
                } else {
                    prefs[version] = release.version
                    prefs[url] = release.url
                    prefs[notes] = release.notes
                }
            }
            state.value = release
            return release
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            return null
        } catch (_: RuntimeException) {
            return null
        }
    }

    /** Hides the offer until the next launch. */
    fun dismiss() {
        state.value = null
    }

    private suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(LATEST).header("Accept", "application/vnd.github+json").get().build()
        Http.client.newCall(request).execute().use { response ->
            if (response.code == 404) return@withContext null
            if (!response.isSuccessful) throw IOException("GitHub: HTTP ${response.code}")
            parse(JsonParser.`object`().from(response.body.string()))
        }
    }

    fun parse(json: JsonObject): Release? {
        if (json.getBoolean("draft") || json.getBoolean("prerelease")) return null
        val version = json.getString("tag_name", "").removePrefix("v").ifEmpty { return null }
        val apk = json.getArray("assets").filterIsInstance<JsonObject>()
            .firstOrNull { it.getString("name", "").endsWith(".apk") }?.getString("browser_download_url")
        val url = listOfNotNull(apk, json.getString("html_url", "")).firstOrNull(::isOwnLink) ?: return null
        return Release(version, url, json.getString("body", "").trim())
    }

    /** Dotted numbers compared part by part ("0.10.0" is newer than "0.9.2"); a part that is not a number counts as 0. */
    fun isNewer(candidate: String, installed: String): Boolean {
        val a = candidate.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val b = installed.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
