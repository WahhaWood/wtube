package dev.wahha.wtube.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Before/after numbers for big changes, run by hand on the phone (the release-like `benchmarkRelease`
 * build, installed as `dev.wahha.wtube.bp` next to the user's app):
 * `./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.wahha.wtube.baselineprofile.Benchmarks`.
 * Needs the network; results land in `baselineprofile/build/outputs/connected_android_test_additional_output/`.
 */
@RunWith(AndroidJUnit4::class)
class Benchmarks {
    @get:Rule
    val rule = MacrobenchmarkRule()

    /** Cold start to the home screen, as installed from Releases: with the baseline profile. */
    @Test
    fun startupWithProfile() = startup(CompilationMode.Partial(BaselineProfileMode.Require))

    /** The same with nothing compiled ahead: the difference is what the profile is worth. */
    @Test
    fun startupWithoutProfile() = startup(CompilationMode.None())

    private fun startup(mode: CompilationMode) = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = 5,
        setupBlock = { pressHome() },
    ) {
        startActivityAndWait()
        check(device.wait(Until.hasObject(By.res("tab_search")), TIMEOUT_MS))
    }

    /** Frame times while flinging through search results: the busiest list in the app. */
    @Test
    fun scrollSearch() = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(BaselineProfileMode.Require),
        startupMode = StartupMode.WARM,
        iterations = 3,
        setupBlock = {
            pressHome()
            startActivityAndWait()
            check(device.wait(Until.hasObject(By.res("tab_search")), TIMEOUT_MS))
            device.findObject(By.res("tab_search")).click()
            val field = checkNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), TIMEOUT_MS))
            field.text = "lofi girl"
            device.pressEnter()
            check(device.wait(Until.hasObject(By.res("video_card")), TIMEOUT_MS))
            device.pressBack() // the keyboard
        },
    ) {
        // Found anew each time: Compose replaces the node as the list scrolls.
        repeat(3) { device.findObject(By.scrollable(true)).fling(Direction.DOWN) }
        repeat(3) { device.findObject(By.scrollable(true)).fling(Direction.UP) }
    }

    private companion object {
        const val PACKAGE = "dev.wahha.wtube.bp"
        const val TIMEOUT_MS = 15_000L
    }
}
