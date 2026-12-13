package dev.wahha.wtube

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.wahha.wtube.ui.shorts.ShortPlaybackToggle
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShortPlaybackTest {
    @get:Rule val compose = createComposeRule()

    @Test fun accessibilityClickPausesAndResumes() {
        compose.setContent {
            var paused by remember { mutableStateOf(false) }
            ShortPlaybackToggle(paused) { paused = !paused }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val toggle = compose.onNodeWithTag("short_playback")
        toggle.performClick().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.shorts_paused)))
        toggle.performClick().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.shorts_playing)))
    }
}
