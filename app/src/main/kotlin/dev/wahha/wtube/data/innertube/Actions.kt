package dev.wahha.wtube.data.innertube

import com.grack.nanojson.JsonBuilder
import com.grack.nanojson.JsonObject
import dev.wahha.wtube.data.PlaylistItem
import dev.wahha.wtube.data.YouTube
import dev.wahha.wtube.data.account.Account
import dev.wahha.wtube.data.account.Session
import dev.wahha.wtube.data.account.SessionExpiredException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList

internal fun checkActionResponse(response: JsonObject): JsonObject {
    val status = response.getString("status")
    if (response["error"] != null || !response.getBoolean("success", true) ||
        status in setOf("STATUS_FAILED", "STATUS_ERROR", "ERROR", "PERMISSION_DENIED", "FAILED_PRECONDITION") ||
        response.getArray("alerts").filterIsInstance<JsonObject>().any { it.getObject("alertRenderer").getString("type") == "ERROR" }
    ) throw ActionRejectedException("YouTube rejected the action")
    return response
}

/**
 * What the signed-in account does on YouTube: rate, subscribe, save to playlists, comment, and report
 * what it watched. The writes go out the way the web client sends them; each throws
 * [SessionExpiredException] when there is no session or YouTube stopped accepting it.
 */
object Actions {
    private suspend fun write(owner: Session, endpoint: String, fill: JsonBuilder<JsonObject>.() -> Unit): JsonObject {
        if (owner !== Account.active) throw SessionExpiredException()
        val result = checkActionResponse(InnerTube.post(owner, endpoint, fill))
        if (owner !== Account.active) throw SessionExpiredException()
        return result
    }

    const val WATCH_LATER = Feeds.WATCH_LATER

    private fun session() = Account.active ?: throw SessionExpiredException()

    /** Goes up each time a playlist is made or deleted here; the lists of the account's playlists reload. */
    val playlistsChanged = MutableStateFlow(0)

    /** Names given here, by playlist id. YouTube's list of playlists shows a new name only after a while, so the lists put these over it. */
    val renamedPlaylists = MutableStateFlow<Map<String, String>>(emptyMap())

    fun withNewName(playlist: PlaylistItem): PlaylistItem =
        renamedPlaylists.value[YouTube.playlistIdOf(playlist.url)]?.let { playlist.copy(name = it) } ?: playlist

    /** The account's view of [videoId]: its rating, subscription and comments token; signed out, only the token. */
    suspend fun watch(videoId: String, session: Session? = Account.active): Watch {
        val watch = WatchParser.watch(InnerTube.next(session, videoId = videoId))
        return if (session == null) Watch(state = null, commentsToken = watch.commentsToken, heatmap = watch.heatmap, chat = watch.chat, video = watch.video) else watch
    }

    suspend fun rate(videoId: String, status: LikeStatus, owner: Session = session()) {
        val endpoint = when (status) {
            LikeStatus.LIKE -> "like/like"
            LikeStatus.DISLIKE -> "like/dislike"
            LikeStatus.INDIFFERENT -> "like/removelike"
        }
        val result = write(owner, endpoint) { `object`("target").value("videoId", videoId).end() }
        if (result.keys.all { it == "responseContext" } && watch(videoId, owner).state?.like != status) {
            throw ActionRejectedException("Rating not confirmed")
        }
    }

    /** Whether the account follows channel [channelId] (`UC…`); null when signed out or YouTube did not say. */
    suspend fun subscribed(channelId: String, session: Session? = Account.active): Boolean? =
        session?.let { WatchParser.subscribed(InnerTube.browse(it, browseId = channelId)) }

    suspend fun subscribe(channelId: String, subscribe: Boolean, owner: Session = session()) {
        val result = write(owner, if (subscribe) "subscription/subscribe" else "subscription/unsubscribe") {
            array("channelIds").value(channelId).end()
        }
        if (result.keys.all { it == "responseContext" } && subscribed(channelId, owner) != subscribe) {
            throw ActionRejectedException("Subscription not confirmed")
        }
    }

    /**
     * The account's playlists and whether [videoId] is in each. Should YouTube stop answering in the
     * known shape, the Library's playlist list stands in, with nothing marked as containing the video.
     */
    suspend fun playlistOptions(videoId: String, session: Session = session()): List<PlaylistOption> {
        if (session !== Account.active) throw SessionExpiredException()
        val response = InnerTube.post(session, "playlist/get_add_to_playlist") { array("videoIds").value(videoId).end() }
        if (session !== Account.active) throw SessionExpiredException()
        WatchParser.playlistOptions(response).takeIf { it.isNotEmpty() }?.let { return it }
        return listOf(PlaylistOption(WATCH_LATER, "", contains = false, privacy = "PRIVATE")) +
            Feeds.playlists(owner = session).items.filterIsInstance<PlaylistItem>().mapNotNull { playlist ->
                YouTube.playlistIdOf(playlist.url)?.let { PlaylistOption(it, playlist.name, contains = false, privacy = null) }
            }
    }

    suspend fun setInPlaylist(owner: Session, playlistId: String, videoId: String, add: Boolean) = editPlaylist(playlistId, owner = owner) {
        if (add) value("action", "ACTION_ADD_VIDEO").value("addedVideoId", videoId)
        else value("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID").value("removedVideoId", videoId)
    }

    /** Takes out the one place [setVideoId] of a video, not every copy of it. */
    suspend fun removeFromPlaylist(owner: Session, playlist: PlaylistEditing, setVideoId: String) = editPlaylist(playlist.playlistId, playlist.params, owner) {
        value("action", "ACTION_REMOVE_VIDEO").value("setVideoId", setVideoId)
    }

    /** Puts [setVideoId] right above the place [before], or, without it, right below [after]. */
    suspend fun moveInPlaylist(owner: Session, playlist: PlaylistEditing, setVideoId: String, before: String?, after: String?) =
        editPlaylist(playlist.playlistId, playlist.params, owner) {
            value("setVideoId", setVideoId)
            if (before != null) value("action", "ACTION_MOVE_VIDEO_BEFORE").value("movedSetVideoIdSuccessor", before)
            else value("action", "ACTION_MOVE_VIDEO_AFTER").value("movedSetVideoIdPredecessor", after)
        }

    suspend fun renamePlaylist(owner: Session, playlist: PlaylistEditing, name: String) {
        editPlaylist(playlist.playlistId, playlist.params, owner) { value("action", "ACTION_SET_PLAYLIST_NAME").value("playlistName", name) }
        renamedPlaylists.update { it + (playlist.playlistId to name) }
    }

    suspend fun deletePlaylist(owner: Session, playlistId: String) {
        write(owner, "playlist/delete") { value("playlistId", playlistId) }
        playlistsChanged.update { it + 1 }
    }

    // One action of the web app's playlist editor; YouTube answers a refused one with a status, not an HTTP error.
    private suspend fun editPlaylist(playlistId: String, params: String? = null, owner: Session = session(), action: JsonBuilder<JsonObject>.() -> Unit) {
        val response = write(owner, "browse/edit_playlist") {
            value("playlistId", playlistId)
            params?.let { value("params", it) }
            array("actions").`object`()
            action()
            end().end()
        }
        val status = response.getString("status")
        if (status != null && status != "STATUS_SUCCEEDED") throw ActionRejectedException("edit_playlist: $status")
    }

    /** A new playlist with [videoId] in it; [privacy] is PRIVATE, UNLISTED or PUBLIC. */
    suspend fun createPlaylist(owner: Session, title: String, privacy: String, videoId: String) {
        val response = write(owner, "playlist/create") {
            value("title", title)
            value("privacyStatus", privacy)
            array("videoIds").value(videoId).end()
        }
        if (response.getString("playlistId") == null) throw ActionRejectedException("playlist/create: no playlist")
        playlistsChanged.update { it + 1 }
    }

    /**
     * The comments page [token] (from [Watch.commentsToken] or a sort token) or [page] points to; a thread's
     * replies too. Signed out it is the anonymous page, without actions.
     */
    suspend fun comments(token: String?, page: Page?, session: Session? = Account.active): CommentsPage {
        val response = InnerTube.next(session, continuation = page?.id ?: token)
        return WatchParser.comments(response, ServiceList.YouTube.getTimeAgoParser(NewPipe.getPreferredLocalization()))
    }

    suspend fun comment(owner: Session, createParams: String, text: String) {
        write(owner, "comment/create_comment") {
            value("createCommentParams", createParams)
            value("commentText", text)
        }
    }

    suspend fun reply(owner: Session, replyParams: String, text: String) {
        write(owner, "comment/create_comment_reply") {
            value("createReplyParams", replyParams)
            value("commentText", text)
        }
    }

    /** Likes or unlikes a comment with the token [CommentActions][dev.wahha.wtube.data.CommentActions] holds. */
    suspend fun commentAction(owner: Session, action: String) {
        write(owner, "comment/perform_comment_action") { array("actions").value(action).end() }
    }

    /** The stats URLs to report watching [videoId] with; null when signed out or the page had none. */
    suspend fun tracking(videoId: String, session: Session? = Account.active): Tracking? =
        session?.let { WatchParser.tracking(InnerTube.watchPage(it, videoId)) }

    suspend fun ping(owner: Session, url: String) = InnerTube.ping(owner, url)
}

/** YouTube answered an action but did not do it (a video already in Watch later, a refused playlist). */
class ActionRejectedException(message: String) : Exception(message)
