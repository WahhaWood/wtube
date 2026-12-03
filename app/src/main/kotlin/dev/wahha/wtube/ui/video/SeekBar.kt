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

/**
 * Rounded track that thickens under the finger; drags preview through [onScrub], release seeks. With
 * chapters the track breaks into pieces at their starts, as in YouTube; while the finger is on it the
 * "Most replayed" graph rises above it.
 */
@Composable
internal fun SeekBar(
    position: Long,
    buffered: Long,
    duration: Long,
    chapters: List<Chapter>,
    heatmap: List<Float>,
    segments: List<Segment>,
    scrub: Float?,
    onScrub: (Float?) -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    var widthPx by remember { mutableFloatStateOf(1f) }
    val fraction = scrub ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val bufferedFraction = if (duration > 0) (buffered.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val track by animateDpAsState(if (scrub != null) 6.dp else 4.dp, label = "track")
    val thumb by animateDpAsState(if (scrub != null) 18.dp else 13.dp, label = "thumb")
    val graph by animateFloatAsState(if (scrub != null && heatmap.size > 1) 1f else 0f, label = "heatmap")
    val seekLabel = stringResource(R.string.player_seek_bar)
    val seekState = stringResource(R.string.player_seek_state, formatDuration(position / 1000), formatDuration(duration / 1000))

    Box(
        modifier
            .fillMaxWidth()
            .height(28.dp)
            .onSizeChanged { widthPx = it.width.toFloat() }
            .semantics {
                contentDescription = seekLabel
                stateDescription = seekState
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                setProgress { target ->
                    if (duration <= 0) false else true.also { onSeek((target.coerceIn(0f, 1f) * duration).toLong()) }
                }
            }
            .pointerInput(duration) {
                detectTapGestures { offset -> if (duration > 0) onSeek((offset.x / size.width * duration).toLong()) }
            }
            .pointerInput(duration) {
                var last = 0f
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        last = (offset.x / size.width).coerceIn(0f, 1f)
                        onScrub(last)
                    },
                    onDragEnd = {
                        if (duration > 0) onSeek((last * duration).toLong())
                        onScrub(null)
                    },
                    onDragCancel = { onScrub(null) },
                    onHorizontalDrag = { change, _ ->
                        last = (change.position.x / size.width).coerceIn(0f, 1f)
                        onScrub(last)
                    },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val rest = colors.onSurface.copy(alpha = 0.22f)
        val loaded = colors.onSurface.copy(alpha = 0.4f)
        val played = colors.primary
        val mark = colors.tertiary
        val heat = colors.onSurface
        Canvas(Modifier.fillMaxWidth().height(track)) {
            if (graph > 0f) drawHeatmap(heatmap, heat.copy(alpha = 0.35f * graph), graph)
            val gap = 2.dp.toPx()
            val radius = CornerRadius(size.height / 2f)
            // Chapter starts as x positions; the first chapter starts at 0 and makes no break.
            val breaks = if (duration > 0) {
                chapters.map { size.width * it.startSeconds * 1000f / duration }.filter { it > gap && it < size.width - gap }
            } else {
                emptyList()
            }
            val edges = listOf(0f) + breaks + size.width
            fun piece(color: Color, from: Float, to: Float, upTo: Float) {
                val end = minOf(to, upTo)
                if (end > from) drawRoundRect(color, Offset(from, 0f), Size(end - from, size.height), radius)
            }
            for (i in 0 until edges.size - 1) {
                val from = edges[i] + if (i > 0) gap / 2f else 0f
                val to = edges[i + 1] - if (i < edges.size - 2) gap / 2f else 0f
                piece(rest, from, to, to)
                piece(loaded, from, to, size.width * bufferedFraction)
                piece(played, from, to, size.width * fraction)
            }
            // SponsorBlock segments, over the progress so they stay visible behind the playhead.
            if (duration > 0) {
                for (segment in segments) {
                    val start = size.width * segment.startMs / duration
                    val end = size.width * segment.endMs.coerceAtMost(duration) / duration
                    drawRect(mark, topLeft = Offset(start, 0f), size = Size((end - start).coerceAtLeast(2f), size.height))
                }
            }
        }
        Box(
            Modifier
                .offset { IntOffset((widthPx * fraction - thumb.toPx() / 2).roundToInt(), 0) }
                .size(thumb)
                .clip(CircleShape)
                .background(colors.primary),
        )
    }
}

/**
 * The "Most replayed" graph right above the track: a smooth curve through the middle of each slice, from
 * [HeatmapMin] for the least replayed to [HeatmapMax] for the most, grown by [grow] as it appears.
 */
internal fun DrawScope.drawHeatmap(heatmap: List<Float>, color: Color, grow: Float) {
    val base = -HeatmapGap.toPx()
    val low = HeatmapMin.toPx()
    val high = HeatmapMax.toPx()
    val step = size.width / heatmap.size
    val points = heatmap.mapIndexed { i, v -> Offset(step * (i + 0.5f), base - (low + (high - low) * v) * grow) }
    val path = Path().apply {
        moveTo(0f, base)
        lineTo(0f, points.first().y)
        lineTo(points.first().x, points.first().y)
        // Through the midpoints, each slice's own point as the control: no overshoot between slices.
        for (i in 1 until points.size) {
            val from = points[i - 1]
            val to = points[i]
            quadraticTo(from.x, from.y, (from.x + to.x) / 2f, (from.y + to.y) / 2f)
        }
        lineTo(points.last().x, points.last().y)
        lineTo(size.width, points.last().y)
        lineTo(size.width, base)
        close()
    }
    drawPath(path, color)
}

internal val HeatmapGap = 6.dp
internal val HeatmapMin = 2.dp
internal val HeatmapMax = 30.dp

/**
 * Draws [state]'s playback progress as a line from the start: the position is read while drawing, so
 * its updates redraw the line alone instead of recomposing the player around it.
 */
internal fun Modifier.progressLine(state: PlayerState, color: Color, corner: Dp = 0.dp): Modifier = drawBehind {
    val fraction = if (state.duration > 0) (state.position.toFloat() / state.duration).coerceIn(0f, 1f) else 0f
    val width = size.width * fraction
    val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
    drawRoundRect(color, topLeft = Offset(left, 0f), size = Size(width, size.height), cornerRadius = CornerRadius(corner.toPx()))
}
