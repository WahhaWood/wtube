package dev.wahha.wtube.ui.video

import android.app.Activity
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import coil3.compose.AsyncImage
import dev.wahha.wtube.R
import dev.wahha.wtube.data.Chapter
import dev.wahha.wtube.data.Segment
import dev.wahha.wtube.data.Settings
import dev.wahha.wtube.data.SponsorBlock
import dev.wahha.wtube.data.formatClock
import dev.wahha.wtube.data.formatDuration
import dev.wahha.wtube.player.Autoplay
import dev.wahha.wtube.player.LocalPlayerConnection
import dev.wahha.wtube.player.PlayerState
import dev.wahha.wtube.ui.components.MembersBadge
import dev.wahha.wtube.ui.components.errorMessage
import dev.wahha.wtube.ui.glass.CapsuleShape
import dev.wahha.wtube.ui.icon.ClosedCaption
import dev.wahha.wtube.ui.icon.ExpandMore
import dev.wahha.wtube.ui.icon.FastForward
import dev.wahha.wtube.ui.icon.Fullscreen
import dev.wahha.wtube.ui.icon.FullscreenExit
import dev.wahha.wtube.ui.icon.Pause
import dev.wahha.wtube.ui.icon.PlayArrow
import dev.wahha.wtube.ui.icon.Refresh
import dev.wahha.wtube.ui.icon.Replay
import dev.wahha.wtube.ui.icon.Settings
import dev.wahha.wtube.ui.icon.SkipNext
import dev.wahha.wtube.ui.icon.SkipPrevious
import dev.wahha.wtube.ui.icon.WIcons
import kotlinx.coroutines.delay
import org.schabi.newpipe.extractor.stream.Frameset
import kotlin.math.abs
import kotlin.math.roundToInt
import android.provider.Settings.System as SystemSettings

internal val PreviewWidth = 160.dp

@Composable
internal fun Controls(
    player: Player,
    state: PlayerState,
    title: String?,
    channel: String?,
    chapters: List<Chapter>,
    heatmap: List<Float>,
    fullscreen: Boolean,
    ended: Boolean,
    buffering: Boolean,
    scrub: Float?,
    onPrevious: () -> Unit,
    onNext: (() -> Unit)?,
    onScrub: (Float?) -> Unit,
    onToggleFullscreen: () -> Unit,
    onCollapse: () -> Unit,
    onSettings: () -> Unit,
    onHint: (Int) -> Unit,
    onInteraction: () -> Unit,
    fullscreenActions: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scrim = colors.scrim
    val settings by Settings.current.collectAsStateWithLifecycle()
    // Fullscreen hides the system bars, but a camera cutout still eats into the edge, and the edge swipes
    // (back, home) would catch buttons placed there.
    val edges = if (fullscreen) {
        Modifier.windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.systemGestures)).padding(horizontal = 12.dp)
    } else {
        Modifier
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(scrim.copy(alpha = 0.25f)))
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(if (fullscreen) 120.dp else 80.dp)
                .background(Brush.verticalGradient(listOf(scrim.copy(alpha = 0.7f), scrim.copy(alpha = 0f)))),
        )
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(if (fullscreen) 200.dp else 96.dp)
                .background(Brush.verticalGradient(listOf(scrim.copy(alpha = 0f), scrim.copy(alpha = 0.8f)))),
        )

        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().then(edges).padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val collapse = @Composable {
                IconButton(onClick = onCollapse) {
                    Icon(
                        WIcons.ExpandMore,
                        contentDescription = stringResource(if (fullscreen) R.string.player_exit_fullscreen else R.string.player_collapse),
                        tint = colors.onSurface,
                    )
                }
            }
            val tools = @Composable {
                AutoplaySwitch(settings.autoplay) {
                    Settings.set(Settings.Autoplay, it)
                    onHint(if (it) R.string.player_autoplay_on else R.string.player_autoplay_off)
                    onInteraction()
                }
                if (state.tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }) {
                    val captionsOn = C.TRACK_TYPE_TEXT !in state.parameters.disabledTrackTypes
                    IconButton(onClick = {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, captionsOn)
                            .apply { if (captionsOn) clearOverridesOfType(C.TRACK_TYPE_TEXT) }
                            .build()
                        Settings.set(Settings.Subtitles, !captionsOn)
                        onInteraction()
                    }) {
                        val captionsState = stringResource(if (captionsOn) R.string.switch_on else R.string.switch_off)
                        Icon(
                            WIcons.ClosedCaption,
                            contentDescription = stringResource(R.string.player_subtitles),
                            tint = if (captionsOn) colors.onSurface else colors.onSurface.copy(alpha = 0.55f),
                            modifier = Modifier.semantics { stateDescription = captionsState },
                        )
                    }
                }
                IconButton(onClick = onSettings) {
                    Icon(WIcons.Settings, contentDescription = stringResource(R.string.player_settings), tint = colors.onSurface)
                }
            }
            // Left-handed: the buttons at the left edge, collapsing at the right.
            if (settings.leftHanded) tools() else collapse()
            // Title and channel only in fullscreen: on the page they are right below the player.
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                if (fullscreen) {
                    Text(
                        title.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!channel.isNullOrEmpty()) {
                        Text(
                            channel,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (settings.leftHanded) collapse() else tools()
        }

        Row(
            Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(if (fullscreen) 64.dp else 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundButton(stringResource(R.string.player_previous), 48.dp, onClick = {
                onPrevious()
                onInteraction()
            }) {
                Icon(WIcons.SkipPrevious, contentDescription = null, modifier = Modifier.size(30.dp), tint = colors.onSurface)
            }
            Box(Modifier.size(68.dp), contentAlignment = Alignment.Center) {
                if (buffering) {
                    CircularProgressIndicator(Modifier.size(52.dp), color = colors.onSurface, strokeWidth = 3.dp)
                } else {
                    val (icon, label) = when {
                        ended -> WIcons.Replay to R.string.player_replay
                        state.playWhenReady -> WIcons.Pause to R.string.player_pause
                        else -> WIcons.PlayArrow to R.string.player_play
                    }
                    RoundButton(
                        stringResource(label),
                        68.dp,
                        Modifier.testTag("player_play_pause"),
                        onClick = {
                            when {
                                ended -> player.seekTo(0).also { player.play() }
                                state.playWhenReady -> player.pause()
                                else -> player.play()
                            }
                            onInteraction()
                        },
                    ) {
                        Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp), tint = colors.onSurface)
                    }
                }
            }
            RoundButton(stringResource(R.string.player_next), 48.dp, enabled = onNext != null, onClick = {
                onNext?.invoke()
                onInteraction()
            }) {
                Icon(
                    WIcons.SkipNext,
                    contentDescription = null,
                    modifier = Modifier.size(30.dp),
                    tint = if (onNext != null) colors.onSurface else colors.onSurface.copy(alpha = 0.38f),
                )
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().then(edges)
                .padding(
                    start = if (settings.leftHanded) 4.dp else 16.dp,
                    end = if (settings.leftHanded) 16.dp else 4.dp,
                    bottom = if (fullscreen) 12.dp else 0.dp,
                ),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val toggle = @Composable {
                    IconButton(onClick = onToggleFullscreen) {
                        Icon(
                            if (fullscreen) WIcons.FullscreenExit else WIcons.Fullscreen,
                            contentDescription = stringResource(if (fullscreen) R.string.player_exit_fullscreen else R.string.player_fullscreen),
                            tint = colors.onSurface,
                        )
                    }
                }
                if (settings.leftHanded) toggle()
                val shown = scrub?.let { (it * state.duration).toLong() } ?: state.position
                if (state.live) {
                    LiveBadge(behindMs = state.duration - shown, onGoLive = {
                        player.seekToDefaultPosition()
                        onInteraction()
                    })
                } else {
                    Text(formatClock(shown), style = MaterialTheme.typography.labelSmall, color = colors.onSurface)
                    Text(
                        " / " + formatClock(state.duration),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurface.copy(alpha = 0.7f),
                    )
                }
                Text(
                    chapterAt(chapters, shown)?.let { stringResource(R.string.meta_separator) + it.title }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!settings.leftHanded) toggle()
            }
            val segments by SponsorBlock.current.collectAsStateWithLifecycle()
            SeekBar(
                position = state.position,
                buffered = state.buffered,
                duration = state.duration,
                chapters = chapters,
                heatmap = heatmap,
                segments = segments?.takeIf { it.videoId == state.mediaId }?.segments.orEmpty(),
                scrub = scrub,
                onScrub = onScrub,
                onSeek = { player.seekTo(it) },
                modifier = Modifier.padding(start = if (settings.leftHanded) 12.dp else 0.dp, end = if (settings.leftHanded) 0.dp else 12.dp)
                    .systemGestureExclusion(),
            )
            if (fullscreen) fullscreenActions()
        }
    }
}

/**
 * "Live" for a stream, as in YouTube: the dot is red at the live edge; behind it, how far behind, and a
 * tap jumps back to the edge.
 */
@Composable
internal fun LiveBadge(behindMs: Long, onGoLive: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val atEdge = behindMs < LIVE_EDGE_MS
    Row(
        Modifier.clip(CapsuleShape).clickable(enabled = !atEdge, onClickLabel = stringResource(R.string.player_go_live), onClick = onGoLive)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (atEdge) colors.error else colors.outline))
        Text(stringResource(R.string.live), style = MaterialTheme.typography.labelSmall, color = colors.onSurface)
        if (!atEdge) {
            Text("−" + formatClock(behindMs), style = MaterialTheme.typography.bodySmall, color = colors.onSurface.copy(alpha = 0.7f))
        }
    }
}

/** The chapter playing at [positionMs], if the video has chapters. */
internal fun chapterAt(chapters: List<Chapter>, positionMs: Long): Chapter? =
    chapters.lastOrNull { it.startSeconds * 1000L <= positionMs }

/** YouTube's autoplay toggle: a small switch with a play or pause sign on its knob. */
@Composable
internal fun AutoplaySwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val knob by animateDpAsState(if (on) 16.dp else 0.dp, label = "autoplay")
    val label = stringResource(R.string.player_autoplay)
    val state = stringResource(if (on) R.string.switch_on else R.string.switch_off)
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable { onChange(!on) }.semantics {
            contentDescription = label
            stateDescription = state
        },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(width = 36.dp, height = 20.dp)) {
            Box(
                Modifier.align(Alignment.Center).fillMaxWidth().height(14.dp).clip(CircleShape)
                    .background(if (on) colors.onSurface.copy(alpha = 0.5f) else colors.onSurface.copy(alpha = 0.3f)),
            )
            Box(
                Modifier.offset { IntOffset(knob.roundToPx(), 0) }.size(20.dp).clip(CircleShape).background(if (on) colors.onSurface else colors.onSurfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (on) WIcons.PlayArrow else WIcons.Pause, contentDescription = null, modifier = Modifier.size(14.dp), tint = colors.scrim)
            }
        }
    }
}

@Composable
internal fun RoundButton(
    label: String,
    size: Dp,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.35f))
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { this.contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}
