package dev.wahha.wtube

import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.wahha.wtube.data.AppLanguage
import dev.wahha.wtube.data.Backup
import dev.wahha.wtube.data.History
import dev.wahha.wtube.data.Settings
import dev.wahha.wtube.data.VideoItem
import dev.wahha.wtube.player.Autoplay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end checks on a device or emulator with network: real YouTube data through the whole app.
 * Run with `./gradlew connectedDebugAndroidTest`.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AppTest {
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = UnconfinedTestDispatcher())

    private var scenario: ActivityScenario<MainActivity>? = null

    private fun launch(intent: Intent? = null) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        scenario = ActivityScenario.launch(intent ?: Intent(context, MainActivity::class.java))
        compose.waitForIdle()
    }

    /** The tests look for Russian texts: the phone's own language must not switch the interface. */
    @Before
    fun russian() {
        AppLanguage.toSystemSettings(ApplicationProvider.getApplicationContext(), "ru")
        Settings.set(Settings.AppLanguageChoice, "ru")
        runBlocking { withTimeout(5_000) { Settings.current.first { it.appLanguage == "ru" } } }
    }

    @After
    fun tearDown() {
        scenario?.close()
        compose.waitForIdle()
    }

    @Test
    fun languageChangeRecreatesTheScreenAndUpdatesSystemSettings() {
        launch()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try {
            Settings.set(Settings.AppLanguageChoice, "en")
            compose.waitUntilAtLeastOneExists(hasText("Library"), UI_TIMEOUT)
            if (android.os.Build.VERSION.SDK_INT >= 33) assertEquals("en", AppLanguage.fromSystemSettings(context))
        } finally {
            Settings.set(Settings.AppLanguageChoice, "ru")
            compose.waitUntilAtLeastOneExists(hasText("Библиотека"), UI_TIMEOUT)
        }
    }

    @Test
    fun legacyImportPreservesOmittedSections() = runBlocking {
        val original = Backup.parse(Backup.export())
        try {
            val legacy = Backup.parse("""{"settings":{"speed":1.25},"history":[]}""")
            Backup.restore(legacy)
            val restored = Backup.parse(Backup.export())
            assertEquals(1.25f, restored.settings.speed)
            assertEquals(original.stats, restored.stats)
            assertEquals(original.searches, restored.searches)
            assertEquals(original.settings.reportWatching, restored.settings.reportWatching)
        } finally {
            Backup.restore(original)
        }
    }

    @Test
    fun leavingWithBackgroundPlaybackDisabledCancelsCountdown() {
        launch()
        val previous = Settings.current.value.backgroundPlayback
        try {
            Settings.set(Settings.BackgroundPlayback, false)
            compose.waitUntil(UI_TIMEOUT) { !Settings.current.value.backgroundPlayback }
            val video = VideoItem("next", "Next", null, null, null, null, 60, 1, null, false)
            val activity = checkNotNull(scenario)
            activity.onActivity { Autoplay.schedule(video, 60_000) }
            assertEquals(video, Autoplay.upcoming.value?.video)
            activity.moveToState(Lifecycle.State.CREATED)
            assertEquals(null, Autoplay.upcoming.value)
        } finally {
            Autoplay.cancel()
            Settings.set(Settings.BackgroundPlayback, previous)
        }
    }

    @Test
    fun tabsSwitchScreens() {
        launch()
        compose.onNodeWithText("Библиотека").performClick()
        compose.waitUntilExactlyOneExists(hasText("История"), UI_TIMEOUT)
        compose.onNodeWithText("Подписки").performClick()
        compose.waitUntilExactlyOneExists(hasText("Подписки появятся после входа"), UI_TIMEOUT)
        compose.onNodeWithText("Главная").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("home_feed"), UI_TIMEOUT)
    }

    /** "Clear" on the history page asks first; only the confirm button empties the history. */
    @Test
    fun clearingHistoryAsksFirst() {
        History.record(VideoItem("jNQXAC9IVRw", "Me at the zoo", null, "jawed", null, null, duration = 19, views = -1, uploaded = null, isLive = false))
        try {
            launch()
            compose.onNodeWithText("Библиотека").performClick()
            compose.waitUntilAtLeastOneExists(hasText("Все"), UI_TIMEOUT)
            compose.onAllNodesWithText("Все")[0].performClick()
            compose.waitUntilExactlyOneExists(hasText("Очистить"), UI_TIMEOUT)
            compose.onNodeWithText("Очистить").performClick()
            compose.waitUntilExactlyOneExists(hasTestTag("confirm_clear_history"), UI_TIMEOUT)
            assertTrue(History.entries.value.isNotEmpty())
            compose.onNodeWithTag("confirm_clear_history").performClick()
            compose.waitUntil(UI_TIMEOUT) { History.entries.value.isEmpty() }
        } finally {
            History.clear()
        }
    }

    @Test
    fun searchShowsResults() {
        launch()
        compose.onNodeWithTag("tab_search").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("search_field"), UI_TIMEOUT)
        compose.onNodeWithTag("search_field").performTextInput("lofi girl")
        compose.onNodeWithTag("search_field").performImeAction()
        compose.waitUntil(LOAD_TIMEOUT) {
            compose.onAllNodesWithTag("search_results").fetchSemanticsNodes().firstOrNull()?.children?.isNotEmpty() == true
        }
    }

    /** A shared youtu.be link opens the watch page, the video really plays, and Home then recommends from it. */
    @Test
    fun deepLinkPlaysVideoAndSeedsHome() {
        launchVideo()

        // Back tucks the video into the mini player; the watched video seeds the home feed under it.
        scenario?.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(UI_TIMEOUT) { sheetState() == str(R.string.sheet_collapsed) }
        compose.waitUntil(LOAD_TIMEOUT) {
            compose.onAllNodesWithTag("home_feed").fetchSemanticsNodes().firstOrNull()?.children?.let { it.size > 3 } == true
        }
    }

    /** The watch page follows the finger: down to the mini player and back up, still playing; sideways closes it. */
    @Test
    fun playerSheetSwipes() {
        launchVideo()

        compose.onNodeWithTag("video_player").performTouchInput { swipeDown(startY = centerY, endY = centerY + 1200f, durationMillis = 250) }
        compose.waitUntil(UI_TIMEOUT) { sheetState() == str(R.string.sheet_collapsed) }
        compose.waitUntilExactlyOneExists(hasTestTag("mini_player"), UI_TIMEOUT)
        compose.waitUntil(LOAD_TIMEOUT) { playerState() == str(R.string.player_state_playing) }
        // The page under the sheet is the one it was opened over.
        compose.waitUntilAtLeastOneExists(hasTestTag("home_feed"), UI_TIMEOUT)

        compose.onNodeWithTag("mini_player").performTouchInput { swipeUp(startY = centerY, endY = centerY - 900f, durationMillis = 250) }
        compose.waitUntil(UI_TIMEOUT) { sheetState() == str(R.string.sheet_expanded) }
        compose.waitUntilDoesNotExist(hasTestTag("mini_player"), UI_TIMEOUT)

        scenario?.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(UI_TIMEOUT) { sheetState() == str(R.string.sheet_collapsed) }
        compose.waitUntilExactlyOneExists(hasTestTag("mini_player"), UI_TIMEOUT)
        compose.onNodeWithTag("mini_player").performTouchInput { swipeLeft(startX = centerX, endX = centerX - 900f, durationMillis = 200) }
        compose.waitUntilDoesNotExist(hasTestTag("player_sheet"), UI_TIMEOUT)
    }

    /** A long press plays at 2x while held, double tap seeks, and a speed picked in the ⚙ sheet sticks. */
    @Test
    fun playerGesturesAndSettings() {
        launchVideo()
        val video = compose.onNodeWithTag("video_player")

        // The test video is 18 s long: the long press goes first, while it surely still plays.
        // The long-press timeout runs on the test clock, which follows the injected event time.
        video.performTouchInput {
            down(Offset(width * 0.1f, centerY))
            advanceEventTime(1_000)
            moveBy(Offset(0f, 1f))
        }
        compose.waitUntilExactlyOneExists(hasText("2x"), UI_TIMEOUT)
        video.performTouchInput { up() }
        compose.waitUntilDoesNotExist(hasText("2x"), UI_TIMEOUT)

        video.performTouchInput { doubleClick(Offset(width * 0.8f, centerY)) }
        compose.waitUntilExactlyOneExists(hasText("+10 с"), UI_TIMEOUT)

        video.performTouchInput { click(center) }
        compose.waitUntilExactlyOneExists(hasContentDescription("Настройки воспроизведения"), UI_TIMEOUT)
        compose.onNodeWithContentDescription("Настройки воспроизведения").performClick()
        compose.onNodeWithText("Скорость").performClick()
        compose.onNodeWithText("1,5x").performClick()
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.waitUntilExactlyOneExists(hasText("1,5x"), UI_TIMEOUT)
        compose.onNodeWithText("Субтитры").assertExists()
        Settings.set(Settings.Speed, 1f)
    }

    /** Run with and without TalkBack. Only touch exploration keeps the controls in the focus order. */
    @Test
    fun playbackControlsFollowTouchExploration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val accessibility = context.getSystemService(AccessibilityManager::class.java)
        launchVideo()
        compose.mainClock.advanceTimeBy(5_000)
        compose.waitForIdle()
        assertEquals(str(R.string.player_state_playing), playerState())
        val pause = compose.onNodeWithTag("player_play_pause")
        if (accessibility.isTouchExplorationEnabled) {
            compose.onNodeWithContentDescription(str(R.string.player_seek_bar)).assertExists()
            pause.performClick()
            compose.waitUntil(UI_TIMEOUT) { playerState() == str(R.string.player_state_paused) }
        } else {
            pause.assertDoesNotExist()
        }
    }

    /** In fullscreen an upward swipe on the right side raises the volume; turned off in Settings it does nothing. */
    @Test
    fun fullscreenSwipeSetsVolumeUnlessTurnedOff() {
        val audio = ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(AudioManager::class.java)
        val original = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val half = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, half, 0)
            launchVideo()
            val video = compose.onNodeWithTag("video_player")
            tapFullscreenButton()
            compose.waitUntilAtLeastOneExists(hasContentDescription("Выйти из полноэкранного режима"), UI_TIMEOUT)
            compose.waitForIdle()
            video.performTouchInput { swipe(Offset(width * 0.85f, height * 0.7f), Offset(width * 0.85f, height * 0.3f), durationMillis = 300) }
            compose.waitForIdle()
            assertTrue(audio.getStreamVolume(AudioManager.STREAM_MUSIC) > half)

            Settings.set(Settings.GestureVolume, false)
            compose.waitUntil(UI_TIMEOUT) { !Settings.current.value.gestureVolume }
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, half, 0)
            video.performTouchInput { swipe(Offset(width * 0.85f, height * 0.7f), Offset(width * 0.85f, height * 0.3f), durationMillis = 300) }
            compose.waitForIdle()
            assertEquals(half, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        } finally {
            Settings.set(Settings.GestureVolume, true)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, original, 0)
        }
    }

    /** A video that ends in fullscreen lets the screen sleep: the window manager must drop KEEP_SCREEN_ON. */
    @Test
    fun endedVideoInFullscreenLetsScreenSleep() {
        launchVideo()
        // Off-centre: the controls may be up already, and the centre is the pause button.
        tapFullscreenButton()
        compose.waitUntilAtLeastOneExists(hasContentDescription("Выйти из полноэкранного режима"), UI_TIMEOUT)
        // "Me at the zoo" is 19 s long.
        compose.waitUntil(LOAD_TIMEOUT) { playerState() == str(R.string.player_state_ended) }
        val deadline = System.currentTimeMillis() + UI_TIMEOUT
        while (keepScreenOnInWindowManager() && System.currentTimeMillis() < deadline) Thread.sleep(250)
        assertFalse("KEEP_SCREEN_ON still set after the video ended", keepScreenOnInWindowManager())
    }

    private fun keepScreenOnInWindowManager(): Boolean {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys window windows")
        val dump = ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
        // Only this app's windows: another app's (a phone's TikTok, say) may keep the screen on in the background.
        val app = ApplicationProvider.getApplicationContext<android.content.Context>().packageName
        return dump.split("Window #").any { "package=$app " in it && "KEEP_SCREEN_ON" in it }
    }

    /**
     * Brings up the controls and presses fullscreen. The controls hide by themselves and a tap toggles
     * them, so a single look-then-tap races them; taps are spaced so two never make a double tap.
     */
    private fun tapFullscreenButton() {
        val button = hasContentDescription("Во весь экран")
        repeat(4) {
            if (compose.onAllNodes(button).fetchSemanticsNodes().isEmpty()) {
                compose.onNodeWithTag("video_player").performTouchInput { click(Offset(width * 0.1f, centerY)) }
            }
            val shown = runCatching { compose.waitUntilExactlyOneExists(button, 1_500) }.isSuccess
            if (shown && runCatching { compose.onNodeWithContentDescription("Во весь экран").performClick() }.isSuccess) return
        }
        compose.onNodeWithContentDescription("Во весь экран").performClick()
    }

    private fun launchVideo() {
        launch(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://youtu.be/jNQXAC9IVRw")).setPackage(
                ApplicationProvider.getApplicationContext<android.content.Context>().packageName,
            ),
        )
        compose.waitUntilExactlyOneExists(hasText("Me at the zoo"), LOAD_TIMEOUT)
        compose.waitUntil(LOAD_TIMEOUT) { playerState() == str(R.string.player_state_playing) }
        compose.waitUntil(UI_TIMEOUT) { sheetState() == str(R.string.sheet_expanded) }
    }

    private fun str(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun playerState(): String? = stateOf("video_player")

    private fun sheetState(): String? = stateOf("player_sheet")

    private fun stateOf(tag: String): String? = compose.onAllNodesWithTag(tag).fetchSemanticsNodes()
        .firstOrNull()?.config?.getOrNull(SemanticsProperties.StateDescription)

    private companion object {
        const val UI_TIMEOUT = 5_000L
        const val LOAD_TIMEOUT = 30_000L
    }
}
