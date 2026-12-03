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
        device.wait(Until.hasObject(By.desc("Поиск")), TIMEOUT_MS)
    }

    @Test
    fun generate() = rule.collect(packageName = "dev.wahha.wtube.bp", includeInStartupProfile = false) {
        pressHome()
        startActivityAndWait()
        device.wait(Until.hasObject(By.desc("Поиск")), TIMEOUT_MS)

        device.findObject(By.desc("Поиск")).click()
        val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), TIMEOUT_MS)
        field.text = "lofi girl"
        device.pressEnter()
        // Gboard asks about the stylus on its first use.
        device.wait(Until.findObject(By.text("Cancel")), 1_000)?.click()
        device.wait(Until.hasObject(By.textContains("просмотров")), TIMEOUT_MS)
        device.pressBack() // the keyboard

        // Found anew each time: Compose replaces the node as the list scrolls.
        repeat(3) { device.findObject(By.scrollable(true)).fling(Direction.DOWN) }
        repeat(3) { device.findObject(By.scrollable(true)).fling(Direction.UP) }

        device.findObject(By.textContains("просмотров")).click()
        device.wait(Until.hasObject(By.text("Комментарии")), TIMEOUT_MS)
        device.waitForIdle()
        device.pressBack() // into the mini player
        device.waitForIdle()
    }

    /** The Shorts tab: the feed loading, the first short playing, two swipes to the next ones. */
    @Test
    fun shorts() = rule.collect(packageName = "dev.wahha.wtube.bp", includeInStartupProfile = false) {
        pressHome()
        startActivityAndWait()
        device.wait(Until.hasObject(By.text("Шортсы")), TIMEOUT_MS)
        device.findObject(By.text("Шортсы")).click()
        device.wait(Until.hasObject(By.desc("Поделиться")), TIMEOUT_MS)
        device.waitForIdle()
        repeat(2) {
            val w = device.displayWidth
            val h = device.displayHeight
            device.swipe(w / 2, h * 3 / 4, w / 2, h / 4, 12)
            device.wait(Until.hasObject(By.desc("Поделиться")), TIMEOUT_MS)
            device.waitForIdle()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 15_000L
    }
}
