package dev.wahha.wtube.ui.video

import android.os.Build
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import dev.wahha.wtube.R
import dev.wahha.wtube.data.AppLocale
import dev.wahha.wtube.data.Comment
import dev.wahha.wtube.data.DeArrow
import dev.wahha.wtube.data.Dislikes
import dev.wahha.wtube.data.ErrorKind
import dev.wahha.wtube.data.Hidden
import dev.wahha.wtube.data.History
import dev.wahha.wtube.data.Item
import dev.wahha.wtube.data.MembersOnly
import dev.wahha.wtube.data.PageOf
import dev.wahha.wtube.data.SeenVideos
import dev.wahha.wtube.data.Settings
import dev.wahha.wtube.data.VideoDetails
import dev.wahha.wtube.data.VideoItem
import dev.wahha.wtube.data.YouTube
import dev.wahha.wtube.data.account.Account
import dev.wahha.wtube.data.errorKind
import dev.wahha.wtube.data.formatCompact
import dev.wahha.wtube.data.innertube.Actions
import dev.wahha.wtube.data.innertube.LikeStatus
import dev.wahha.wtube.data.innertube.VideoState
import dev.wahha.wtube.data.innertube.Watch
import dev.wahha.wtube.data.innertube.WatchVideo
import dev.wahha.wtube.download.DownloadState
import dev.wahha.wtube.download.Downloads
import dev.wahha.wtube.player.NextVideo
import dev.wahha.wtube.player.PlayQueue
import dev.wahha.wtube.ui.components.Avatar
import dev.wahha.wtube.ui.components.ErrorState
import dev.wahha.wtube.ui.components.FeedSkeleton
import dev.wahha.wtube.ui.components.ItemView
import dev.wahha.wtube.ui.components.LocalNavigator
import dev.wahha.wtube.ui.components.LocalWindowLayout
import dev.wahha.wtube.ui.components.OfflineState
import dev.wahha.wtube.ui.components.SaveSheet
import dev.wahha.wtube.ui.components.SubscribeButton
import dev.wahha.wtube.ui.components.isNetworkError
import dev.wahha.wtube.ui.components.launchExclusive
import dev.wahha.wtube.ui.components.recommendedFilter
import dev.wahha.wtube.ui.components.shareVideo
import dev.wahha.wtube.ui.components.subscribersText
import dev.wahha.wtube.ui.components.systemBottom
import dev.wahha.wtube.ui.components.systemTop
import dev.wahha.wtube.ui.components.viewsText
import dev.wahha.wtube.ui.downloads.DownloadSheet
import dev.wahha.wtube.ui.glass.CapsuleShape
import dev.wahha.wtube.ui.icon.Article
import dev.wahha.wtube.ui.icon.Download
import dev.wahha.wtube.ui.icon.DownloadDone
import dev.wahha.wtube.ui.icon.PlaylistAdd
import dev.wahha.wtube.ui.icon.PlaylistPlay
import dev.wahha.wtube.ui.icon.Share
import dev.wahha.wtube.ui.icon.ThumbDown
import dev.wahha.wtube.ui.icon.ThumbUp
import dev.wahha.wtube.ui.icon.WIcons
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page
import java.text.DateFormat
import java.util.Date
import kotlin.coroutines.cancellation.CancellationException

/** Where [VideoViewModel] gets a video's page from; tests give it a fake. */
internal interface VideoSource {
    /** The page of video [id]; [onStreams] when the video can play already, ahead of the page. */
    suspend fun video(id: String, onStreams: () -> Unit): VideoDetails
    suspend fun watch(id: String): Watch
    suspend fun comments(id: String, page: Page?): PageOf<Comment>
    suspend fun dislikes(id: String): Long

    object Live : VideoSource {
        override suspend fun video(id: String, onStreams: () -> Unit) = YouTube.video(id, onStreams)
        override suspend fun watch(id: String) = Actions.watch(id)
        override suspend fun comments(id: String, page: Page?) = YouTube.comments(id, page)
        override suspend fun dislikes(id: String) = Dislikes.of(id)
    }
}

/**
 * The video on the player sheet. One per activity rather than one per video: the sheet collapses and
 * expands without reloading, and opening another video replaces this one.
 */
class VideoViewModel internal constructor(private val source: VideoSource) : ViewModel() {
    constructor() : this(VideoSource.Live)

    var id by mutableStateOf<String?>(null)
        private set
    var details by mutableStateOf<VideoDetails?>(null)
        private set
    var error by mutableStateOf<Throwable?>(null)
        private set
    var comments by mutableStateOf<VideoComments?>(null)
        private set

    /** The signed-in account's rating and subscription; null when signed out or YouTube did not answer. */
    var state by mutableStateOf<VideoState?>(null)
        private set

    /** YouTube's "Most replayed" graph: intensities 0..1 of equal slices of the video; empty when it has none. */
    var heatmap by mutableStateOf<List<Float>>(emptyList())
        private set

    /** The live chat or chat replay; null when the video has none. */
    var chat by mutableStateOf<ChatState?>(null)
        private set

    /** The chat takes the page under the video instead of the details. */
    var chatOpen by mutableStateOf(false)

    /** DeArrow's title for the video, null when off, unknown or the same as the real one. */
    var betterTitle by mutableStateOf<String?>(null)
        private set

    /** Return YouTube Dislike's estimate; -1 when off or unknown. */
    var dislikes by mutableLongStateOf(-1L)
        private set

    /** Set by [open] until the sheet hands the video to the player, which needs [details] or [streamsReady] first. */
    var playPending by mutableStateOf(false)
        private set

    /** The video whose streams came ahead of its page: the player need not wait for the page. */
    var streamsReady by mutableStateOf<String?>(null)
        private set

    /** Started and not in the history yet: that takes the page. */
    var recordPending by mutableStateOf(false)
        private set

    /** Videos opened before this one in this session, newest last: what "previous" goes back to. */
    private val previous = mutableStateListOf<String>()
    val hasPrevious: Boolean get() = previous.isNotEmpty()

    private var job: Job? = null
    private var watch: Deferred<Watch?>? = null

    /** What the watch page says of a video YouTube refused to non-members; null until it answers. */
    var membersOnly by mutableStateOf<WatchVideo?>(null)
        private set
    // The rating YouTube reported, to move the like count by what changed here.
    private var ratedBefore = LikeStatus.INDIFFERENT

    private var owner = Account.active

    init {
        viewModelScope.launch {
            Account.session.collect {
                val current = id ?: return@collect
                if (owner !== Account.active) {
                    state = null
                    chat = null
                    chatOpen = false
                    comments = newComments(current)
                    loadPage(details)
                }
            }
        }
    }

    private fun newComments(id: String) = VideoComments(
        viewModelScope,
        firstToken = { watch?.await()?.commentsToken },
        extractor = { source.comments(id, it) },
    )

    /** Shows [id]; [play] false adopts a video the player is already playing, without restarting it. */
    fun open(id: String, play: Boolean = true) {
        playPending = play
        if (id == this.id) {
            if (error != null) load()
            return
        }
        this.id?.let { current ->
            previous.remove(current)
            previous.add(current)
            if (previous.size > MAX_PREVIOUS) previous.removeAt(0)
        }
        this.id = id
        recordPending = false
        details = null
        state = null
        dislikes = -1
        betterTitle = null
        heatmap = emptyList()
        chat = null
        chatOpen = false
        comments = newComments(id)
        load()
    }

    /** Back in the app: a page that failed behind it loads again by itself, unless YouTube refused it or asks to slow down. */
    fun reloadIfFailed() {
        val failed = error ?: return
        if (errorKind(failed) !in setOf(ErrorKind.Restricted, ErrorKind.Antibot)) load()
    }

    fun load() = loadPage(null)

    private fun loadPage(existing: VideoDetails?) {
        val id = id ?: return
        owner = Account.active
        SeenVideos.forget(id)
        error = null
        membersOnly = null
        streamsReady = null
        job?.cancel()
        job = viewModelScope.launch {
            try {
                val watch = async { runCatching { source.watch(id) }.getOrNull() }
                if (Settings.current.value.showDislikes) {
                    launch { runCatching { source.dislikes(id) }.onSuccess { if (this@VideoViewModel.id == id) dislikes = it } }
                }
                if (Settings.current.value.deArrow) {
                    launch { runCatching { DeArrow.title(id) }.onSuccess { if (this@VideoViewModel.id == id) betterTitle = it } }
                }
                this@VideoViewModel.watch = watch
                // A downloaded video plays from its file at once; the page fills in when the network answers,
                // which on a poor connection takes minutes before it gives up.
                if (this@VideoViewModel.details == null) {
                    Downloads.finished(id, audioOnly = false)?.let { this@VideoViewModel.details = offlineDetails(it.video) }
                }
                val details = try {
                    existing ?: source.video(id) { launch { if (this@VideoViewModel.id == id) streamsReady = id } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Offline, a downloaded video still has its page: what was saved with the download.
                    (Downloads.finished(id, audioOnly = false) ?: Downloads.finished(id, audioOnly = true))?.let { offlineDetails(it.video) } ?: throw e
                }
                ensureActive()
                if (this@VideoViewModel.id != id) return@launch
                this@VideoViewModel.details = details
                comments?.list?.refresh()
                val watched = watch.await()
                ensureActive()
                if (this@VideoViewModel.id != id) return@launch
                heatmap = watched?.heatmap.orEmpty()
                if (chat == null) chat = watched?.chat?.let(::ChatState)
                watched?.state?.let { s ->
                    ratedBefore = s.like
                    state = if (s.channelId != null) s else s.copy(channelId = details.item.channelUrl?.substringAfter("/channel/", "")?.ifEmpty { null })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                if (this@VideoViewModel.id != id) return@launch
                if (playPending) PlayQueue.fail(id)
                error = e
                if (MembersOnly.refused(e)) membersOnly = watch?.await()?.video
            }
        }
    }

    private fun offlineDetails(video: VideoItem) = VideoDetails(
        item = video,
        description = "",
        likes = -1,
        subscribers = -1,
        uploadedAt = video.uploadedAt,
        related = emptyList(),
        chapters = emptyList(),
        storyboard = emptyList(),
    )

    /** The like count with this screen's rating applied. */
    val likes: Long
        get() {
            val likes = details?.likes ?: return -1
            if (likes < 0) return likes
            val now = state?.like ?: return likes
            return likes + (if (now == LikeStatus.LIKE) 1 else 0) - (if (ratedBefore == LikeStatus.LIKE) 1 else 0)
        }

    /** Return YouTube Dislike's count with this screen's rating applied, the way [likes] does. */
    val dislikesShown: Long
        get() {
            if (dislikes < 0) return dislikes
            val now = state?.like ?: return dislikes
            return dislikes + (if (now == LikeStatus.DISLIKE) 1 else 0) - (if (ratedBefore == LikeStatus.DISLIKE) 1 else 0)
        }

    /** Likes or dislikes; the same again takes the rating back. */
    fun rate(status: LikeStatus) {
        val id = id ?: return
        val account = owner?.takeIf { it === Account.active } ?: return
        val before = state ?: return
        val rating = if (before.like == status) LikeStatus.INDIFFERENT else status
        launchExclusive(account, "video:$id", onFailure = { if (this.id == id && owner === account) state = state?.copy(like = before.like) }) {
            state = before.copy(like = rating)
            Actions.rate(id, rating, account)
        }
    }

    fun subscribe(subscribe: Boolean) {
        val id = id ?: return
        val account = owner?.takeIf { it === Account.active } ?: return
        val before = state ?: return
        val channel = before.channelId ?: return
        launchExclusive(account, "channel:$channel", onFailure = { if (this.id == id && owner === account) state = state?.copy(subscribed = before.subscribed) }) {
            state = before.copy(subscribed = subscribe)
            Actions.subscribe(channel, subscribe, account)
        }
    }

    fun playStarted() {
        playPending = false
        recordPending = true
    }

    fun recorded() {
        recordPending = false
    }

    val hasNext: Boolean
        get() = PlayQueue.items.value.isNotEmpty() || nextCandidates().isNotEmpty()

    private fun nextCandidates(): List<VideoItem> = NextVideo.candidates(details?.related.orEmpty(), id.orEmpty(), Hidden.items.value, Settings.current.value.minDurationMinutes)

    /** The video "next" plays: the queue's first, else the first related one not watched yet, as autoplay picks. */
    fun playNext() {
        val next = PlayQueue.items.value.firstOrNull()?.let(PlayQueue::select) ?: NextVideo.pick(nextCandidates(), History.entries.value.mapTo(HashSet()) { it.video.id }, orWatched = true)
        next?.let { open(it.id) }
    }

    /** Back to the video opened before this one, without remembering this one as its predecessor. */
    fun playPrevious() {
        val back = previous.removeLastOrNull() ?: return
        val current = id
        open(back)
        if (current != null) previous.remove(current)
    }

    fun close() {
        PlayQueue.cancelSelection()
        job?.cancel()
        id = null
        details = null
        error = null
        membersOnly = null
        comments = null
        state = null
        heatmap = emptyList()
        playPending = false
        recordPending = false
        streamsReady = null
        previous.clear()
    }
}

private const val MAX_PREVIOUS = 50

/** Everything under the player: title, channel, actions, description, comments and related videos. */
@Composable
internal fun VideoInfo(vm: VideoViewModel, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
    val details = vm.details
    val comments = vm.comments
    val error = vm.error
    val chat = vm.chat
    val twoPane = LocalWindowLayout.current.twoPane
    Box(modifier) {
        when {
            chat != null && vm.chatOpen && !twoPane -> {
                BackHandler { vm.chatOpen = false }
                ChatContent(chat, onClose = { vm.chatOpen = false }, modifier = Modifier.fillMaxSize().navigationBarsPadding().imePadding())
            }
            details != null && comments != null -> Details(vm, details, comments, onSeek)
            error != null && MembersOnly.refused(error) -> MembersOnlyPage(vm.id.orEmpty(), vm.membersOnly)
            error != null && isNetworkError(error) -> OfflineState(error, vm::load)
            error != null -> ErrorState(error, vm::load)
            else -> FeedSkeleton(Modifier.padding(top = 16.dp), compact = true)
        }
    }
}

/** The right column of the two-column video page: the live chat when there is one, else related videos. */
@Composable
internal fun VideoSide(vm: VideoViewModel, modifier: Modifier = Modifier) {
    val details = vm.details
    val chat = vm.chat
    Box(modifier) {
        when {
            chat != null -> ChatContent(chat, onClose = null, modifier = Modifier.fillMaxSize().navigationBarsPadding().imePadding())
            details != null -> {
                val related = relatedFor(details, enabled = true)
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = systemBottom() + 16.dp)) {
                    items(related, key = { "related_" + it.url }) { ItemView(it, recommended = true) }
                }
            }
        }
    }
}

/** Related videos that pass the user's filters; empty when [enabled] is off (they show in the other column). */
@Composable
private fun relatedFor(details: VideoDetails, enabled: Boolean): List<Item> {
    if (!enabled) return emptyList()
    return details.related.filter(recommendedFilter())
}

/**
 * YouTube's ambient mode: the thumbnail, heavily blurred, glows behind the player and fades into the
 * page. Blur needs Android 12; below that the page simply stays plain.
 */
@Composable
internal fun AmbientGlow(thumbnail: String?) {
    if (thumbnail == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val background = MaterialTheme.colorScheme.background
    // The blurred cover is mostly skin and red text, i.e. orange; the hue comes from the cover accent instead.
    val hue = ColorFilter.tint(MaterialTheme.colorScheme.primary, BlendMode.Hue)
    val top = systemTop()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = top + maxWidth * 9f / 16f + 240.dp
        Box(Modifier.fillMaxWidth().height(height)) {
            AsyncImage(
                model = thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = hue,
                modifier = Modifier.matchParentSize().blur(72.dp, BlurredEdgeTreatment.Rectangle).alpha(0.6f),
            )
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        0f to background.copy(alpha = 0f),
                        0.45f to background.copy(alpha = 0.3f),
                        0.75f to background.copy(alpha = 0.8f),
                        1f to background,
                    ),
                ),
            )
        }
    }
}

@Composable
private fun Details(vm: VideoViewModel, details: VideoDetails, comments: VideoComments, onSeek: (Long) -> Unit) {
    val nav = LocalNavigator.current
    val video = details.item
    val state = vm.state
    val context = LocalContext.current
    val onLink = rememberLinkHandler(video.id, onSeek)
    var commentsOpen by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var queueOpen by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var transcriptOpen by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val downloads by Downloads.entries.collectAsStateWithLifecycle()
    val ours = downloads.filter { it.video.id == video.id }
    val queue by PlayQueue.items.collectAsStateWithLifecycle()
    val twoPane = LocalWindowLayout.current.twoPane
    val related = relatedFor(details, enabled = !twoPane)
    if (commentsOpen) CommentsSheet(comments, onLink, onDismiss = { commentsOpen = false })
    if (saving) SaveSheet(video.id, onDismiss = { saving = false })
    if (queueOpen) QueueSheet(onDismiss = { queueOpen = false })
    if (downloading) DownloadSheet(video, onDismiss = { downloading = false })
    if (transcriptOpen) TranscriptSheet(video.id, details.captions, onSeek, onDismiss = { transcriptOpen = false })
    LazyColumn(
        Modifier.fillMaxSize().testTag("video_details"),
        contentPadding = PaddingValues(bottom = systemBottom() + 16.dp),
    ) {
        item(key = "title") {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(vm.betterTitle?.takeIf { it != video.title } ?: video.title, style = MaterialTheme.typography.titleMedium)
                val date = details.uploadedAt?.let { DateFormat.getDateInstance(DateFormat.MEDIUM, AppLocale).format(Date(it)) } ?: video.uploaded
                Text(
                    listOfNotNull(viewsText(video.views), date).joinToString(stringResource(R.string.meta_separator)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item(key = "channel") {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(enabled = video.channelUrl != null) { video.channelUrl?.let(nav.openChannel) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Avatar(video.channelAvatar, 40.dp)
                Column(Modifier.weight(1f)) {
                    Text(video.channelName.orEmpty(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    subscribersText(details.subscribers)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                // Signed in, the button subscribes and the row itself leads to the channel.
                val subscribed = state?.subscribed
                when {
                    subscribed != null && state.channelId != null -> SubscribeButton(subscribed, video.channelName.orEmpty(), onChange = {
                        haptic.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                        vm.subscribe(it)
                    })
                    video.channelUrl != null -> FilledTonalButton(onClick = { nav.openChannel(video.channelUrl) }) {
                        Text(stringResource(R.string.video_open_channel))
                    }
                }
            }
        }
        item(key = "actions") {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (queue.isNotEmpty()) {
                    ActionPill(WIcons.PlaylistPlay, stringResource(R.string.queue_count, queue.size)) { queueOpen = true }
                }
                if (state != null) {
                    RatingPill(state.like, vm.likes, vm.dislikesShown) {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        vm.rate(it)
                    }
                    ActionPill(WIcons.PlaylistAdd, stringResource(R.string.video_save)) { saving = true }
                } else {
                    if (details.likes >= 0) ActionPill(WIcons.ThumbUp, formatCompact(details.likes), onClick = null)
                    if (vm.dislikes >= 0) ActionPill(WIcons.ThumbDown, formatCompact(vm.dislikes), onClick = null)
                }
                ActionPill(WIcons.Share, stringResource(R.string.video_share)) { shareVideo(context, video) }
                if (details.captions.isNotEmpty()) {
                    ActionPill(WIcons.Article, stringResource(R.string.video_transcript)) { transcriptOpen = true }
                }
                if (!video.isLive) {
                    if (ours.any { it.state == DownloadState.DONE }) {
                        ActionPill(WIcons.DownloadDone, stringResource(R.string.downloads_saved)) { nav.openDownloads() }
                    } else if (ours.isNotEmpty()) {
                        ActionPill(WIcons.Download, stringResource(R.string.downloads_title)) { nav.openDownloads() }
                    } else {
                        ActionPill(WIcons.Download, stringResource(R.string.downloads_action)) { downloading = true }
                    }
                }
            }
        }
        vm.chat?.takeUnless { twoPane }?.let { chat ->
            item(key = "chat") { ChatPreview(chat, onOpen = { vm.chatOpen = true }) }
        }
        if (details.description.isNotBlank()) {
            item(key = "description") { Description(details.description, onLink) }
        }
        if (details.chapters.isNotEmpty()) {
            item(key = "chapters") { Chapters(details.chapters, onSeek) }
        }
        item(key = "comments") { CommentsPreview(comments.list, onOpen = { commentsOpen = true }) }
        if (!twoPane) item(key = "related_gap") { Spacer(Modifier.height(12.dp)) }
        items(related, key = { "related_" + it.url }) { ItemView(it, recommended = true) }
    }
}

/** Like with its count and dislike in one capsule, as on YouTube; the current rating is drawn in the accent. */
@Composable
internal fun RatingPill(rating: LikeStatus, likes: Long, dislikes: Long, onRate: (LikeStatus) -> Unit) {
    val colors = MaterialTheme.colorScheme
    fun tint(status: LikeStatus) = if (rating == status) colors.primary else colors.onSurface
    Row(
        Modifier.clip(CapsuleShape).background(colors.surfaceContainerHigh.copy(alpha = 0.85f)).height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.clickable { onRate(LikeStatus.LIKE) }.padding(start = 16.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(WIcons.ThumbUp, contentDescription = stringResource(R.string.video_like), modifier = Modifier.size(18.dp), tint = tint(LikeStatus.LIKE))
            Text(
                if (likes >= 0) formatCompact(likes) else stringResource(R.string.video_like),
                style = MaterialTheme.typography.labelSmall,
                color = tint(LikeStatus.LIKE),
            )
        }
        Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 8.dp).background(colors.outlineVariant))
        Row(
            Modifier.clickable { onRate(LikeStatus.DISLIKE) }.padding(start = 12.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(WIcons.ThumbDown, contentDescription = stringResource(R.string.video_dislike), modifier = Modifier.size(18.dp), tint = tint(LikeStatus.DISLIKE))
            if (dislikes >= 0) {
                Text(formatCompact(dislikes), style = MaterialTheme.typography.labelSmall, color = tint(LikeStatus.DISLIKE))
            }
        }
    }
}

@Composable
internal fun ActionPill(icon: ImageVector, text: String, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.clip(CapsuleShape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.85f))
            .clickable(enabled = onClick != null) { onClick?.invoke() }
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.onSurface)
        Text(text, style = MaterialTheme.typography.labelSmall, color = colors.onSurface)
    }
}

@Composable
private fun Description(html: String, onLink: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f))
            .clickable { expanded = !expanded }
            .padding(14.dp)
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        HtmlText(html, onLink, MaterialTheme.typography.bodyMedium, maxLines = if (expanded) Int.MAX_VALUE else 3)
        Text(
            stringResource(if (expanded) R.string.video_show_less else R.string.video_show_more),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
