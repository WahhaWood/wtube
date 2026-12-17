package dev.wahha.wtube.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.wahha.wtube.R
import dev.wahha.wtube.ui.components.Notices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
data class AppSettings(
    /** Highest quality picked automatically on Wi-Fi, by the short side in pixels; 0 = no limit. */
    val maxQuality: Int = 0,
    /** The same on metered networks. */
    val maxQualityMobile: Int = 480,
    /** The last speed picked in the player; new videos start at it. */
    val speed: Float = 1f,
    val subtitles: Boolean = false,
    /** Language of the last caption track picked, preferred when a new video starts with captions on; "" = the interface's. */
    val subtitleLanguage: String = "",
    /** Index into [Settings.SubtitleScales]. */
    val subtitleSize: Int = 1,
    val subtitleBackground: Boolean = true,
    val doubleTapSeconds: Int = 10,
    val autoplay: Boolean = true,
    val resumePlayback: Boolean = true,
    val backgroundPlayback: Boolean = true,
    val pictureInPicture: Boolean = true,
    val ambientMode: Boolean = true,
    val liquidGlass: Boolean = true,
    val saveHistory: Boolean = true,
    /** Signed in: report what is watched here to the account's YouTube history. */
    val reportWatching: Boolean = true,
    val sponsorBlock: Boolean = true,
    /** SponsorBlock categories skipped (or muted) and marked on the seek bar. */
    val sponsorCategories: Set<String> = SponsorBlock.DefaultCategories,
    val showDislikes: Boolean = true,
    /** Index into the theme's font families: 0 Inter, 1 the phone's Roboto, 2 Montserrat. */
    val font: Int = 0,
    /** Index into the theme's text scales: smaller, normal, larger. */
    val textSize: Int = 1,
    /** Black backgrounds instead of the theme's dark tint (OLED). */
    val pureBlack: Boolean = false,
    /** Leave videos played to their end out of the subscriptions feed. */
    val hideWatched: Boolean = false,
    /** Leave videos watched to [Recommendations.WATCHED_SHARE], here or on the account's other devices, out of Home and related videos. */
    val hideWatchedRecommended: Boolean = true,
    /** One of [Recommendations.MinDurations]: recommended videos shorter than this many minutes are left out. */
    val minDurationMinutes: Int = 0,
    /** Leave live streams and what has not started yet out of Home and related videos. */
    val hideStreams: Boolean = false,
    /** Home moves videos it kept showing without them being opened down the page; see [SeenLog]. */
    val demoteSeen: Boolean = true,
    /** One of [MembersOnly.Choices]: how far members-only videos are left out of lists. */
    val membersOnly: Int = MembersOnly.HIDE_RECOMMENDED,
    /** Tint the player page and mini player with the current video's cover. */
    val coverAccent: Boolean = true,
    /** Community titles from DeArrow instead of clickbait on the video page. */
    val deArrow: Boolean = false,
    /** Look for a newer release on GitHub at start. */
    val updateCheck: Boolean = true,
    /** Send YouTube through byedpi (dpi/) where it is blocked or throttled. */
    val dpiBypass: Boolean = false,
    /** Fullscreen: a vertical swipe on the brightness side sets the screen brightness for the video. */
    val gestureBrightness: Boolean = true,
    /** Fullscreen: a vertical swipe on the volume side sets the media volume. */
    val gestureVolume: Boolean = true,
    /** Volume on the left and brightness on the right, instead of the other way round. */
    val gestureSwapSides: Boolean = false,
    /** Index into [Settings.GestureZones]: how far in from each side the swipes reach. */
    val gestureZone: Int = 1,
    /** Index into [Settings.GestureSpans]: how long a swipe goes from 0 to 100%. */
    val gestureSensitivity: Int = 1,
    /** Bring the brightness set by a swipe back the next time a video goes fullscreen. */
    val gestureRememberBrightness: Boolean = false,
    /** That brightness, 0..1; below 0 when none was set. */
    val gestureBrightnessLevel: Float = -1f,
    /** A tick under the finger at 0 and 100%. */
    val gestureHaptics: Boolean = true,
    /** One of [AppLanguage.Choices]: the interface language, "" = the phone's. */
    val appLanguage: String = AppLanguage.SYSTEM,
    /** The Shorts tab on the bar; off, shorts are nowhere in the app. */
    val shorts: Boolean = true,
    /** Thumb controls mirrored for the left hand: search, the mini player's buttons, the player's and Shorts' buttons. */
    val leftHanded: Boolean = false,
) {
    /** [subtitleLanguage], or the interface's while none was picked. */
    val captionLanguage: String get() = subtitleLanguage.ifEmpty { AppLocale.language }
}

/** User settings in DataStore, mirrored into [current] so the player and UI read them synchronously. */
object Settings {
    val MaxQuality = intPreferencesKey("max_quality")
    val MaxQualityMobile = intPreferencesKey("max_quality_mobile")
    val Speed = floatPreferencesKey("speed")
    val Subtitles = booleanPreferencesKey("subtitles")
    val SubtitleLanguage = stringPreferencesKey("subtitle_language")
    val SubtitleSize = intPreferencesKey("subtitle_size")
    val SubtitleBackground = booleanPreferencesKey("subtitle_background")
    val DoubleTapSeconds = intPreferencesKey("double_tap_seconds")
    val Autoplay = booleanPreferencesKey("autoplay")
    val ResumePlayback = booleanPreferencesKey("resume_playback")
    val BackgroundPlayback = booleanPreferencesKey("background_playback")
    val PictureInPicture = booleanPreferencesKey("picture_in_picture")
    val AmbientMode = booleanPreferencesKey("ambient_mode")
    val LiquidGlass = booleanPreferencesKey("liquid_glass")
    val SaveHistory = booleanPreferencesKey("save_history")
    val ReportWatching = booleanPreferencesKey("report_watching")
    val SponsorBlockOn = booleanPreferencesKey("sponsor_block")
    val SponsorCategories = stringSetPreferencesKey("sponsor_categories")
    val ShowDislikes = booleanPreferencesKey("show_dislikes")
    val Font = intPreferencesKey("font")
    val TextSize = intPreferencesKey("text_size")
    val PureBlack = booleanPreferencesKey("pure_black")
    val HideWatched = booleanPreferencesKey("hide_watched")
    val HideWatchedRecommended = booleanPreferencesKey("hide_watched_recommended")
    val MinDurationMinutes = intPreferencesKey("min_duration_minutes")
    val HideStreams = booleanPreferencesKey("hide_streams")
    val DemoteSeen = booleanPreferencesKey("demote_seen")
    val MembersOnlyFilter = intPreferencesKey("members_only")
    val CoverAccent = booleanPreferencesKey("cover_accent")
    val UpdateCheck = booleanPreferencesKey("update_check")
    val DeArrowOn = booleanPreferencesKey("dearrow")
    val DpiBypass = booleanPreferencesKey("dpi_bypass")
    val GestureBrightness = booleanPreferencesKey("gesture_brightness")
    val GestureVolume = booleanPreferencesKey("gesture_volume")
    val GestureSwapSides = booleanPreferencesKey("gesture_swap_sides")
    val GestureZone = intPreferencesKey("gesture_zone")
    val GestureSensitivity = intPreferencesKey("gesture_sensitivity")
    val GestureRememberBrightness = booleanPreferencesKey("gesture_remember_brightness")
    val GestureBrightnessLevel = floatPreferencesKey("gesture_brightness_level")
    val GestureHaptics = booleanPreferencesKey("gesture_haptics")
    val AppLanguageChoice = stringPreferencesKey("app_language")
    val ShortsTab = booleanPreferencesKey("shorts")
    val LeftHanded = booleanPreferencesKey("left_handed")

    // Before 0.3 metered networks had an on/off 480p cap instead of their own quality.
    private val MobileDataSaver = booleanPreferencesKey("mobile_data_saver")

    /** Choices for [MaxQuality] and [MaxQualityMobile], 0 first. */
    val QualityChoices = listOf(0, 2160, 1440, 1080, 720, 480, 360)
    val DoubleTapChoices = listOf(5, 10, 15, 30)

    /** Width of each side's swipe zone per [AppSettings.gestureZone], as a share of the video's width. */
    val GestureZones = listOf(0.25f, 1f / 3, 0.5f)

    /** Swipe length from 0 to 100% per [AppSettings.gestureSensitivity], as a share of the video's height: low, normal, high. */
    val GestureSpans = listOf(1.2f, 0.8f, 0.5f)

    /** Caption text size per [AppSettings.subtitleSize], relative to the default. */
    val SubtitleScales = listOf(0.8f, 1f, 1.3f, 1.6f)

    /** The player's speed range; anything else (a 0 from a hand-edited backup) would crash ExoPlayer on every start. */
    val SpeedRange = 0.25f..3f

    private val Context.dataStore by preferencesDataStore(
        "settings",
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        produceMigrations = { listOf(SharedPreferencesMigration(it, "updates")) },
    )

    internal fun preferences(context: Context) = context.applicationContext.dataStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow(AppSettings())
    private var store: DataStore<Preferences>? = null

    val current: StateFlow<AppSettings> = state.asStateFlow()
    private val mutableLoaded = MutableStateFlow(false)

    /** Whether [current] holds the stored settings yet, not the defaults. */
    val loaded: StateFlow<Boolean> = mutableLoaded.asStateFlow()

    private val writes = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val disabled = mutableMapOf<Preferences.Key<Boolean>, Any>()
    private var persisted = AppSettings()

    @Synchronized
    private fun publish(settings: AppSettings = persisted) {
        persisted = settings
        state.value = settings.copy(
            saveHistory = settings.saveHistory && SaveHistory !in disabled,
            reportWatching = settings.reportWatching && ReportWatching !in disabled,
            showDislikes = settings.showDislikes && ShowDislikes !in disabled,
            sponsorBlock = settings.sponsorBlock && SponsorBlockOn !in disabled,
            deArrow = settings.deArrow && DeArrowOn !in disabled,
            updateCheck = settings.updateCheck && UpdateCheck !in disabled,
        )
    }

    fun init(context: Context) {
        val store = context.applicationContext.dataStore.also { store = it }
        Backup.prepareRecovery(context.applicationContext)
        publish(AppSettings(saveHistory = false, reportWatching = false, showDislikes = false, sponsorBlock = false, updateCheck = false))
        scope.launch {
            try {
                publish(store.data.first().toSettings())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                publish(state.value)
                Notices.show(R.string.settings_write_failed)
            }
            mutableLoaded.value = true
            for (write in writes) write()
        }
        scope.launch {
            try { Backup.recover() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { Notices.show(R.string.settings_write_failed) }
        }
    }

    @Synchronized
    fun <T> set(key: Preferences.Key<T>, value: T) {
        val store = store ?: return
        val privacy = listOf(SaveHistory, ReportWatching, ShowDislikes, SponsorBlockOn, DeArrowOn, UpdateCheck).firstOrNull { it == key }
        val token = if (value == false) Any() else privacy?.let { disabled[it] }
        if (privacy != null && value == false) {
            disabled[privacy] = checkNotNull(token)
            publish()
        }
        writes.trySend {
            try {
                val saved = store.edit { it[key] = value }.toSettings()
                synchronized(this@Settings) {
                    if (privacy != null && disabled[privacy] === token) disabled.remove(privacy)
                    publish(saved)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Notices.show(R.string.settings_write_failed)
            }
        }
    }

    suspend fun restore(settings: AppSettings) {
        val store = checkNotNull(store)
        val done = CompletableDeferred<Unit>()
        val pending = synchronized(this) { disabled.toMap() }
        writes.send {
            try {
                val saved = store.edit { it.write(settings) }.toSettings()
                synchronized(this@Settings) {
                    pending.forEach { (key, token) -> if (disabled[key] === token) disabled.remove(key) }
                    publish(saved)
                }
                done.complete(Unit)
            } catch (e: Exception) {
                done.completeExceptionally(e)
            }
        }
        done.await()
    }

    internal fun MutablePreferences.write(settings: AppSettings) {
        this[MaxQuality] = settings.maxQuality
        this[MaxQualityMobile] = settings.maxQualityMobile
        this[Speed] = settings.speed
        this[Subtitles] = settings.subtitles
        this[SubtitleLanguage] = settings.subtitleLanguage
        this[SubtitleSize] = settings.subtitleSize
        this[SubtitleBackground] = settings.subtitleBackground
        this[DoubleTapSeconds] = settings.doubleTapSeconds
        this[Autoplay] = settings.autoplay
        this[ResumePlayback] = settings.resumePlayback
        this[BackgroundPlayback] = settings.backgroundPlayback
        this[PictureInPicture] = settings.pictureInPicture
        this[AmbientMode] = settings.ambientMode
        this[LiquidGlass] = settings.liquidGlass
        this[SaveHistory] = settings.saveHistory
        this[ReportWatching] = settings.reportWatching
        this[SponsorBlockOn] = settings.sponsorBlock
        this[SponsorCategories] = settings.sponsorCategories
        this[ShowDislikes] = settings.showDislikes
        this[Font] = settings.font
        this[TextSize] = settings.textSize
        this[PureBlack] = settings.pureBlack
        this[HideWatched] = settings.hideWatched
        this[HideWatchedRecommended] = settings.hideWatchedRecommended
        this[MinDurationMinutes] = settings.minDurationMinutes
        this[HideStreams] = settings.hideStreams
        this[DemoteSeen] = settings.demoteSeen
        this[MembersOnlyFilter] = settings.membersOnly
        this[CoverAccent] = settings.coverAccent
        this[UpdateCheck] = settings.updateCheck
        this[DeArrowOn] = settings.deArrow
        this[DpiBypass] = settings.dpiBypass
        this[GestureBrightness] = settings.gestureBrightness
        this[GestureVolume] = settings.gestureVolume
        this[GestureSwapSides] = settings.gestureSwapSides
        this[GestureZone] = settings.gestureZone
        this[GestureSensitivity] = settings.gestureSensitivity
        this[GestureRememberBrightness] = settings.gestureRememberBrightness
        this[GestureBrightnessLevel] = settings.gestureBrightnessLevel
        this[GestureHaptics] = settings.gestureHaptics
        this[AppLanguageChoice] = settings.appLanguage
        this[ShortsTab] = settings.shorts
        this[LeftHanded] = settings.leftHanded
    }

    internal fun Preferences.toSettings(): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            maxQuality = this[MaxQuality] ?: defaults.maxQuality,
            maxQualityMobile = this[MaxQualityMobile] ?: if (this[MobileDataSaver] == false) 0 else defaults.maxQualityMobile,
            speed = this[Speed]?.takeIf { it in SpeedRange } ?: defaults.speed,
            subtitles = this[Subtitles] ?: defaults.subtitles,
            subtitleLanguage = this[SubtitleLanguage] ?: defaults.subtitleLanguage,
            subtitleSize = (this[SubtitleSize] ?: defaults.subtitleSize).coerceIn(SubtitleScales.indices),
            subtitleBackground = this[SubtitleBackground] ?: defaults.subtitleBackground,
            doubleTapSeconds = this[DoubleTapSeconds] ?: defaults.doubleTapSeconds,
            autoplay = this[Autoplay] ?: defaults.autoplay,
            resumePlayback = this[ResumePlayback] ?: defaults.resumePlayback,
            backgroundPlayback = this[BackgroundPlayback] ?: defaults.backgroundPlayback,
            pictureInPicture = this[PictureInPicture] ?: defaults.pictureInPicture,
            ambientMode = this[AmbientMode] ?: defaults.ambientMode,
            liquidGlass = this[LiquidGlass] ?: defaults.liquidGlass,
            saveHistory = this[SaveHistory] ?: defaults.saveHistory,
            reportWatching = this[ReportWatching] ?: defaults.reportWatching,
            sponsorBlock = this[SponsorBlockOn] ?: defaults.sponsorBlock,
            sponsorCategories = this[SponsorCategories] ?: defaults.sponsorCategories,
            showDislikes = this[ShowDislikes] ?: defaults.showDislikes,
            font = this[Font] ?: defaults.font,
            textSize = this[TextSize] ?: defaults.textSize,
            pureBlack = this[PureBlack] ?: defaults.pureBlack,
            hideWatched = this[HideWatched] ?: defaults.hideWatched,
            hideWatchedRecommended = this[HideWatchedRecommended] ?: defaults.hideWatchedRecommended,
            minDurationMinutes = (this[MinDurationMinutes] ?: defaults.minDurationMinutes).takeIf { it in Recommendations.MinDurations } ?: defaults.minDurationMinutes,
            hideStreams = this[HideStreams] ?: defaults.hideStreams,
            demoteSeen = this[DemoteSeen] ?: defaults.demoteSeen,
            membersOnly = (this[MembersOnlyFilter] ?: defaults.membersOnly).coerceIn(MembersOnly.Choices.first(), MembersOnly.Choices.last()),
            coverAccent = this[CoverAccent] ?: defaults.coverAccent,
            updateCheck = this[UpdateCheck] ?: defaults.updateCheck,
            deArrow = this[DeArrowOn] ?: defaults.deArrow,
            dpiBypass = this[DpiBypass] ?: defaults.dpiBypass,
            gestureBrightness = this[GestureBrightness] ?: defaults.gestureBrightness,
            gestureVolume = this[GestureVolume] ?: defaults.gestureVolume,
            gestureSwapSides = this[GestureSwapSides] ?: defaults.gestureSwapSides,
            gestureZone = (this[GestureZone] ?: defaults.gestureZone).coerceIn(GestureZones.indices),
            gestureSensitivity = (this[GestureSensitivity] ?: defaults.gestureSensitivity).coerceIn(GestureSpans.indices),
            gestureRememberBrightness = this[GestureRememberBrightness] ?: defaults.gestureRememberBrightness,
            gestureBrightnessLevel = this[GestureBrightnessLevel] ?: defaults.gestureBrightnessLevel,
            gestureHaptics = this[GestureHaptics] ?: defaults.gestureHaptics,
            appLanguage = this[AppLanguageChoice]?.takeIf { it in AppLanguage.Choices } ?: defaults.appLanguage,
            shorts = this[ShortsTab] ?: defaults.shorts,
            leftHanded = this[LeftHanded] ?: defaults.leftHanded,
        )
    }
}

/**
 * The long side of a [cap]-p video: 16:9 rounded, so 480 gives 854 (YouTube's 854×480) and not 853.
 * The limit is on the long side, so vertical videos are capped by their short side and 21:9 ones pass.
 */
fun capLongSide(cap: Int): Int = (cap * 16 + 8) / 9

/** The automatic quality cap for the current network, by the short side in pixels; null = none. */
fun qualityCap(settings: AppSettings, metered: Boolean): Int? =
    (if (metered) settings.maxQualityMobile else settings.maxQuality).takeIf { it > 0 }
