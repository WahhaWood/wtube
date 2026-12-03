package dev.wahha.wtube.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wahha.wtube.data.Hidden
import dev.wahha.wtube.data.Item
import dev.wahha.wtube.data.MembersOnly
import dev.wahha.wtube.data.Recommendations
import dev.wahha.wtube.data.Settings
import dev.wahha.wtube.data.WatchProgress

/**
 * What every place with recommendations lets through: not hidden ("Not interested", "Don't recommend
 * channel"), the members-only filter, and with [rules] the recommendation rules too (home, related, the
 * fullscreen shelf; search leaves them out). One function, so a new place cannot forget one of them.
 */
@Composable
fun recommendedFilter(rules: Boolean = true): (Item) -> Boolean {
    val hidden by Hidden.items.collectAsStateWithLifecycle()
    val settings by Settings.current.collectAsStateWithLifecycle()
    val watched by WatchProgress.watched.collectAsStateWithLifecycle()
    return remember(hidden, settings, watched, rules) {
        { item ->
            hidden.allows(item) && MembersOnly.inRecommendations(item, settings.membersOnly) &&
                (!rules || Recommendations.allows(item, settings, watched))
        }
    }
}
