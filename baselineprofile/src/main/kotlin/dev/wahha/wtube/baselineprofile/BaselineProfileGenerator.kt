package dev.wahha.wtube.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The paths worth having compiled ahead of time (`startup` is also the startup profile): a cold start, search with its results list, and a video
 * opening and collapsing into the mini player. Needs the network, like the app itself.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    /** Only a cold start to the home screen: the startup profile is what the first frames need, not the whole app. */
    @Test
    fun startup() = rule.collect(packageName = "dev.wahha.wtube.bp", includeInStartupProfile = true) {
        pressHome()
        startActivityAndWait()
        check(device.wait(Until.hasObject(By.res("tab_search")), TIMEOUT_MS))
    }

    @Test
    fun generate() = rule.collect(packageName = "dev.wahha.wtube.bp", includeInStartupProfile = false) {
        pressHome()
        startActivityAndWait()
        check(device.wait(Until.hasObject(By.res("tab_search")), TIMEOUT_MS))

        device.findObject(By.res("tab_search")).click()
        val field = checkNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), TIMEOUT_MS))
        field.text = "lofi girl"
        device.pressEnter()
        // Gboard asks about the stylus on its first use.
        device.wait(Until.findObject(By.res("android", "button2")), 1_000)?.click()
        check(device.wait(Until.hasObject(By.res("video_card")), TIMEOUT_MS))
        device.pressBack() // the keyboard

        // Found anew each time: Compose replaces the node as the list scrolls.
        repeat(3) { device.findObject(By.scrollable(true)).fling(Direction.DOWN) }
        repeat(3) { device.findObject(By.scrollable(true)).fling(Direction.UP) }

        device.findObject(By.res("video_card")).click()
        check(device.wait(Until.hasObject(By.res("video_details")), TIMEOUT_MS))
        device.waitForIdle()
        device.pressBack() // into the mini player
        device.waitForIdle()
    }

    /** The Shorts tab: the feed loading, the first short playing, two swipes to the next ones. */
    @Test
    fun shorts() = rule.collect(packageName = "dev.wahha.wtube.bp", includeInStartupProfile = false) {
        pressHome()
        startActivityAndWait()
        check(device.wait(Until.hasObject(By.res("tab_shorts")), TIMEOUT_MS))
        device.findObject(By.res("tab_shorts")).click()
        check(device.wait(Until.hasObject(By.res("short_playback")), TIMEOUT_MS))
        device.waitForIdle()
        repeat(2) {
            val w = device.displayWidth
            val h = device.displayHeight
            device.swipe(w / 2, h * 3 / 4, w / 2, h / 4, 12)
            check(device.wait(Until.hasObject(By.res("short_playback")), TIMEOUT_MS))
            device.waitForIdle()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 15_000L
    }
}
