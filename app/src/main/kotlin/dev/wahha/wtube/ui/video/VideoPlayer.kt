package dev.wahha.wtube.ui.video

import android.app.Activity
import android.media.AudioManager
import android.view.accessibility.AccessibilityManager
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

private const val HIDE_DELAY_MS = 3_000L
private const val BURST_WINDOW_MS = 800L
private const val HINT_MS = 1_200L

/** A finger drag across the whole width seeks this far (or the whole video, if shorter). */
private const val SEEK_DRAG_SPAN_MS = 120_000L
// The player plays a stream some 15 s behind its newest segment; within this it counts as live.
internal const val LIVE_EDGE_MS = 30_000L
private const val BOOST_SPEED = 2f
// A window brightness of 0 turns some screens fully dark.
private const val MIN_BRIGHTNESS = 0.01f
/** Strips at the top and bottom of a fullscreen video where a vertical swipe never sets a level. */
private val LEVEL_EDGE = 48.dp

/** Consecutive double taps on one side add up: "+10 с", "+20 с"... */
private class SeekBurst(val forward: Boolean, val seconds: Int, val key: Int)

private enum class DragMode { Seek, Level, Pinch }

/**
 * The video surface with our own controls, after the YouTube app: gradients top and bottom instead of a
 * flat dim, round buttons in the middle, a hairline of progress while the controls are hidden.
 *
 * Gestures: tap toggles the controls, double tap on either half seeks by the step from Settings, a long
 * press plays at 2x while held, a horizontal drag seeks with a storyboard preview (off together with the
 * level swipes, [seekSwipeEnabled]; the seek bar always works), and in fullscreen a pinch switches fit / fill. In fullscreen a clearly vertical drag on a side sets brightness or volume (each can be
 * turned off, sides, zone width and sensitivity are in Settings: they once got in the way, so the middle and
 * the top and bottom strips are never theirs). Other vertical drags are left to the sheet (collapse,
 * fullscreen) in [PlayerSheet].
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(
    player: Player,
    state: PlayerState,
    title: String?,
    channel: String?,
    // Shown until the first frame, so the mini player is never a black box while loading.
    thumbnail: String?,
    storyboard: List<Frameset>,
    chapters: List<Chapter>,
    // "Most replayed": intensities of equal slices of the video, drawn over the seek bar while seeking.
    heatmap: List<Float>,
    fullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onCollapse: () -> Unit,
    onRetry: () -> Unit,
    onPrevious: () -> Unit,
    // Null when there is nothing to play next.
    onNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
    // Likes, comments and the rest under the seek bar, shown only in fullscreen as in YouTube.
    fullscreenActions: @Composable () -> Unit = {},
    // Off in picture-in-picture: the window is too small to touch, the system draws its own buttons.
    showControls: Boolean = true,
    // The video could not be opened at all (the page shows why): nothing is loading, so no spinner.
    loadFailed: Boolean = false,
    // YouTube refused the video to non-members: nothing to control, only the reason and the way out.
    membersOnly: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val settings by Settings.current.collectAsStateWithLifecycle()
    val upcoming by Autoplay.upcoming.collectAsStateWithLifecycle()
    var controlsRequested by remember { mutableStateOf(true) }
    // Bumped on every interaction, restarting the hide timer.
    var interaction by remember { mutableIntStateOf(0) }
    var burst by remember { mutableStateOf<SeekBurst?>(null) }
    // Seek position (0..1) while a finger is on the seek bar or dragging across the video; null otherwise.
    var scrub by remember { mutableStateOf<Float?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var statsOpen by remember { mutableStateOf(false) }
    var boosting by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    var fill by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // Hiding the controls also removes them from the screen reader's focus order.
    val accessibility = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var exploring by remember(accessibility) { mutableStateOf(accessibility.isTouchExplorationEnabled) }
    DisposableEffect(accessibility) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { exploring = it }
        accessibility.addTouchExplorationStateChangeListener(listener)
        exploring = accessibility.isTouchExplorationEnabled
        onDispose { accessibility.removeTouchExplorationStateChangeListener(listener) }
    }
    val controlsVisible = controlsRequested || exploring
    // Volume or brightness while a swipe changes it.
    var level by remember { mutableStateOf<Pair<LevelKind, Float>?>(null) }
    // A short message in the middle (zoom, autoplay), as a string resource; 0 when none.
    var hint by remember { mutableIntStateOf(0) }
    val ended = state.playbackState == Player.STATE_ENDED
    val buffering = state.playbackState == Player.STATE_BUFFERING ||
        (state.playbackState == Player.STATE_IDLE && state.playWhenReady && state.error == null && !loadFailed)
    val audioOnly = C.TRACK_TYPE_VIDEO in state.parameters.disabledTrackTypes
    val step = settings.doubleTapSeconds

    LaunchedEffect(controlsRequested, interaction, state.isPlaying, scrub, settingsOpen) {
        if (controlsRequested && state.isPlaying && scrub == null && !settingsOpen) {
            delay(HIDE_DELAY_MS)
            controlsRequested = false
        }
    }
    LaunchedEffect(burst?.key) {
        if (burst != null) {
            delay(BURST_WINDOW_MS)
            burst = null
        }
    }
    LaunchedEffect(hint) {
        if (hint != 0) {
            delay(HINT_MS)
            hint = 0
        }
    }
    // The fill zoom and a swiped brightness only last while fullscreen; a remembered brightness comes back with it.
    DisposableEffect(fullscreen) {
        val window = (context as? Activity)?.window
        val saved = Settings.current.value.takeIf { it.gestureRememberBrightness && it.gestureBrightness }?.gestureBrightnessLevel
        if (fullscreen && window != null && saved != null && saved >= 0f) {
            window.attributes = window.attributes.apply { screenBrightness = saved.coerceIn(MIN_BRIGHTNESS, 1f) }
        }
        onDispose {
            fill = false
            if (fullscreen) window?.let { it.attributes = it.attributes.apply { screenBrightness = -1f } }
        }
    }

    val description = stringResource(
        when {
            state.error != null -> R.string.player_state_error
            ended -> R.string.player_state_ended
            buffering -> R.string.player_state_buffering
            state.isPlaying -> R.string.player_state_playing
            else -> R.string.player_state_paused
        },
    )
    BoxWithConstraints(
        modifier.background(colors.scrim).testTag("video_player").semantics { stateDescription = description },
    ) {
        val width = constraints.maxWidth
        // Shrunk into the mini player there is no room for a spinner, captions or an error message.
        val roomy = maxWidth > 200.dp
        ContentFrame(
            player = player,
            modifier = Modifier.fillMaxSize(),
            // A TextureView, unlike a SurfaceView, follows the sheet's clipping, resizing and rounded corners.
            surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
            contentScale = if (fill && fullscreen) ContentScale.Crop else ContentScale.Fit,
            shutter = {
                Box(Modifier.fillMaxSize().background(colors.scrim)) {
                    AsyncImage(thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            },
        )
        // With the video track off the surface would keep its last frame.
        if (audioOnly) {
            AsyncImage(thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        if (roomy) SubtitleOverlay(state.cues, settings, raised = showControls && controlsVisible)

        fun seekBy(forward: Boolean) {
            val target = player.currentPosition + (if (forward) step else -step) * 1000L
            val duration = player.duration
            player.seekTo(if (duration > 0) target.coerceIn(0, duration) else target.coerceAtLeast(0))
        }

        if (showControls) {
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(player) {
                        detectTapGestures(
                            onPress = {
                                try {
                                    tryAwaitRelease()
                                } finally {
                                    // Also when the controls leave mid-press (picture-in-picture): 2x must not stay.
                                    if (boosting) {
                                        boosting = false
                                        player.setPlaybackSpeed(Settings.current.value.speed)
                                    }
                                }
                            },
                            onLongPress = {
                                if (player.isPlaying) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    boosting = true
                                    controlsRequested = false
                                    player.setPlaybackSpeed(BOOST_SPEED)
                                }
                            },
                            onTap = {
                                controlsRequested = !controlsRequested
                                interaction++
                            },
                            onDoubleTap = { offset ->
                                val forward = offset.x > width / 2
                                seekBy(forward)
                                val previous = burst?.takeIf { it.forward == forward }
                                burst = SeekBurst(forward, (previous?.seconds ?: 0) + Settings.current.value.doubleTapSeconds, (burst?.key ?: 0) + 1)
                                controlsRequested = false
                            },
                        )
                    }
                    .pointerInput(player, fullscreen) {
                        val audio = context.getSystemService(AudioManager::class.java)
                        val window = (context as? Activity)?.window
                        val edge = LEVEL_EDGE.toPx()
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var total = Offset.Zero
                            var mode: DragMode? = null
                            var kind: LevelKind? = null
                            // Decide whose drag it is once it passes the touch slop; vertical drags stay
                            // unconsumed for the sheet.
                            while (mode == null) {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } >= 2) {
                                    if (!fullscreen) return@awaitEachGesture
                                    mode = DragMode.Pinch
                                    break
                                }
                                val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                if (!change.pressed || change.isConsumed || boosting) return@awaitEachGesture
                                total += change.positionChange()
                                if (total.getDistance() > viewConfiguration.touchSlop) {
                                    val horizontal = abs(total.x) > abs(total.y)
                                    kind = if (fullscreen && isLevelDrag(total.x, total.y)) {
                                        levelSwipeAt(down.position.x, down.position.y, size.width.toFloat(), size.height.toFloat(), edge, Settings.current.value)
                                            ?.takeIf { it == LevelKind.Volume || window != null }
                                    } else {
                                        null
                                    }
                                    mode = when {
                                        kind != null -> DragMode.Level
                                        horizontal && seekSwipeEnabled(Settings.current.value) && state.duration > 0 && player.isCurrentMediaItemSeekable -> DragMode.Seek
                                        else -> return@awaitEachGesture
                                    }
                                    change.consume()
                                }
                            }
                            when (mode) {
                                DragMode.Seek -> {
                                    val duration = state.duration
                                    val span = minOf(duration, SEEK_DRAG_SPAN_MS).toFloat() / duration
                                    var fraction = (player.currentPosition.toFloat() / duration + total.x / size.width * span).coerceIn(0f, 1f)
                                    scrub = fraction
                                    controlsRequested = true
                                    // A restart of this input (fullscreen, a turn) cancels mid-drag: the preview must still go.
                                    try {
                                        val completed = drag(down.id) { change ->
                                            fraction = (fraction + change.positionChange().x / size.width * span).coerceIn(0f, 1f)
                                            scrub = fraction
                                            change.consume()
                                        }
                                        if (completed) player.seekTo((fraction * duration).toLong())
                                    } finally {
                                        scrub = null
                                        interaction++
                                    }
                                }
                                DragMode.Level -> {
                                    val swiping = checkNotNull(kind)
                                    val prefs = Settings.current.value
                                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                    val min = if (swiping == LevelKind.Brightness) MIN_BRIGHTNESS else 0f
                                    var value = when (swiping) {
                                        LevelKind.Volume -> audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
                                        LevelKind.Brightness -> checkNotNull(window).attributes.screenBrightness.takeIf { it >= 0f }
                                            ?: (SystemSettings.getInt(context.contentResolver, SystemSettings.SCREEN_BRIGHTNESS, 128) / 255f).coerceIn(min, 1f)
                                    }
                                    level = swiping to value
                                    try {
                                        drag(down.id) { change ->
                                            val next = levelAfter(value, change.positionChange().y, size.height.toFloat(), prefs, min)
                                            if (prefs.gestureHaptics && next != value && (next == 1f || next == min)) {
                                                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                            }
                                            value = next
                                            when (swiping) {
                                                // No system volume panel: the badge shows the level.
                                                LevelKind.Volume -> audio.setStreamVolume(AudioManager.STREAM_MUSIC, (value * max).roundToInt(), 0)
                                                LevelKind.Brightness -> checkNotNull(window).let { w -> w.attributes = w.attributes.apply { screenBrightness = value } }
                                            }
                                            level = swiping to value
                                            change.consume()
                                        }
                                    } finally {
                                        level = null
                                    }
                                    if (swiping == LevelKind.Brightness && prefs.gestureRememberBrightness) Settings.set(Settings.GestureBrightnessLevel, value)
                                }
                                DragMode.Pinch -> {
                                    var zoom = 1f
                                    do {
                                        val event = awaitPointerEvent()
                                        zoom *= event.calculateZoom()
                                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                                    } while (event.changes.any { it.pressed })
                                    if (zoom > 1.15f && !fill) {
                                        fill = true
                                        hint = R.string.player_zoom_fill
                                    } else if (zoom < 0.87f && fill) {
                                        fill = false
                                        hint = R.string.player_zoom_fit
                                    }
                                }
                                null -> Unit
                            }
                        }
                    },
            )
        }

        burst?.let { SeekBurstOverlay(it) }

        AnimatedVisibility(
            visible = showControls && (controlsVisible || ended || scrub != null),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Controls(
                player = player,
                state = state,
                title = title,
                channel = channel,
                chapters = chapters,
                heatmap = heatmap,
                fullscreen = fullscreen,
                ended = ended,
                buffering = buffering,
                scrub = scrub,
                onPrevious = onPrevious,
                onNext = onNext,
                onScrub = {
                    scrub = it
                    interaction++
                },
                onToggleFullscreen = onToggleFullscreen,
                onCollapse = onCollapse,
                onSettings = { settingsOpen = true },
                onHint = { hint = it },
                onInteraction = { interaction++ },
                fullscreenActions = fullscreenActions,
            )
        }

        // While the controls are hidden a hairline keeps the progress in sight, as in YouTube.
        if (showControls && !controlsVisible && !fullscreen && state.duration > 0) {
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.dp).progressLine(state, colors.primary))
        }

        val density = LocalDensity.current
        val seeking = scrub
        if (showControls && seeking != null && storyboard.isNotEmpty()) {
            val previewWidth = with(density) { PreviewWidth.toPx() }
            val previewMs = (seeking * state.duration).toLong()
            SeekPreview(
                storyboard,
                previewMs,
                chapterAt(chapters, previewMs)?.title,
                Modifier.align(Alignment.BottomStart)
                    .padding(bottom = if (fullscreen) 150.dp else 60.dp)
                    .offset { IntOffset((seeking * width - previewWidth / 2).coerceIn(0f, (width - previewWidth).coerceAtLeast(0f)).roundToInt(), 0) },
            )
        }

        if (buffering && roomy && (!controlsVisible || !showControls)) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(44.dp), color = colors.onSurface, strokeWidth = 3.dp)
        }

        if (showControls) {
            when {
                boosting -> GestureBadge(WIcons.FastForward, "2x", Modifier.align(Alignment.TopCenter).padding(top = 16.dp))
                level != null -> level?.let { (kind, value) -> LevelBadge(kind, value, Modifier.align(Alignment.Center)) }
                hint != 0 -> GestureBadge(null, stringResource(hint), Modifier.align(Alignment.Center))
            }
        }

        if (roomy && showControls) upcoming?.takeIf { ended }?.let { next ->
            UpNextOverlay(
                next,
                onPlay = Autoplay::playNow,
                onCancel = Autoplay::cancel,
                modifier = Modifier.fillMaxSize().padding(top = if (fullscreen) 64.dp else 48.dp),
            )
        }

        if (roomy && statsOpen) {
            StatsOverlay(
                LocalPlayerConnection.current,
                onClose = { statsOpen = false },
                modifier = Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 48.dp).fillMaxWidth(0.75f),
            )
        }

        if (membersOnly && roomy) {
            Box(Modifier.fillMaxSize().background(colors.scrim.copy(alpha = 0.45f))) {
                IconButton(
                    onClick = onCollapse,
                    modifier = Modifier.align(if (settings.leftHanded) Alignment.TopEnd else Alignment.TopStart).padding(4.dp),
                ) {
                    Icon(
                        WIcons.ExpandMore,
                        contentDescription = stringResource(if (fullscreen) R.string.player_exit_fullscreen else R.string.player_collapse),
                        tint = colors.onSurface,
                    )
                }
                MembersBadge(Modifier.align(Alignment.Center))
            }
        }

        // A mini player has no room for the message; a retry button is all it needs.
        if (!roomy && state.error != null) {
            Box(Modifier.fillMaxSize().background(colors.scrim.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
                IconButton(onClick = onRetry) {
                    Icon(WIcons.Refresh, contentDescription = stringResource(R.string.retry), tint = colors.onSurface)
                }
            }
        }

        if (roomy) state.error?.let { error ->
            Column(
                Modifier.fillMaxSize().background(colors.scrim.copy(alpha = 0.85f)).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(errorMessage(error)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                )
                FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
            }
        }
    }

    if (settingsOpen) PlayerSettingsSheet(player, state, onStats = { statsOpen = true }, onDismiss = { settingsOpen = false })
}

/** The half-moon flash on the tapped side, YouTube style, with the seconds skipped so far. */
@Composable
private fun BoxScope.SeekBurstOverlay(burst: SeekBurst) {
    val colors = MaterialTheme.colorScheme
    val doubleTapSeconds = Settings.current.collectAsStateWithLifecycle().value.doubleTapSeconds
    val shape = if (burst.forward) {
        RoundedCornerShape(topStartPercent = 50, bottomStartPercent = 50)
    } else {
        RoundedCornerShape(topEndPercent = 50, bottomEndPercent = 50)
    }
    Box(
        Modifier
            .align(if (burst.forward) Alignment.CenterEnd else Alignment.CenterStart)
            .fillMaxHeight()
            .fillMaxWidth(0.38f)
            .clip(shape)
            // Dark, so it reads on bright frames too; the white glyphs carry it on dark ones.
            .background(colors.scrim.copy(alpha = 0.35f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SeekIcon(forward = burst.forward, seconds = doubleTapSeconds, size = 24.dp)
            Text(
                (if (burst.forward) "+" else "−") + stringResource(R.string.player_seek_amount, burst.seconds),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurface,
            )
        }
    }
}
