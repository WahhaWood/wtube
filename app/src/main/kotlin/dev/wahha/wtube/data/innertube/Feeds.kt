package dev.wahha.wtube.data.innertube

import com.grack.nanojson.JsonObject
import dev.wahha.wtube.data.ItemsPage
import dev.wahha.wtube.data.PlaylistDetails
import dev.wahha.wtube.data.PlaylistItem
import dev.wahha.wtube.data.VideoItem
import dev.wahha.wtube.data.WatchProgress
import dev.wahha.wtube.data.YouTube
import dev.wahha.wtube.data.YouTube.toItem
import dev.wahha.wtube.data.account.Account
import dev.wahha.wtube.data.account.Session
import dev.wahha.wtube.data.account.SessionExpiredException
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList

/**
 * The signed-in account's own lists. Each call throws [SessionExpiredException] when there is no
 * session or YouTube stopped accepting it; callers fall back to local lists. Nothing here refreshes on
 * its own: every request is one the user asked for, which keeps YouTube from suspecting a bot.
 */
object Feeds {
    const val HOME = "FEwhat_to_watch"
    const val SUBSCRIPTIONS = "FEsubscriptions"
    const val CHANNELS = "FEchannels"
    const val HISTORY = "FEhistory"
    // The web "Playlists" page; FElibrary used to hold it.
    const val PLAYLISTS = "FEplaylist_aggregation"
    const val WATCH_LATER = "WL"
    const val LIKED = "LL"

    // A continuation token travels as a Page id; this url tells it from an extractor cursor.
    private const val CURSOR = "wtube:innertube"

    fun playlistUrl(id: String) = "https://www.youtube.com/playlist?list=$id"

    fun isCursor(page: Page) = page.url == CURSOR

    private fun FeedPage.rows() = items.mapIndexedNotNull { index, item ->
        val row = item.toItem()
        if (row is VideoItem && index in occurrences) row.copy(occurrence = occurrences[index]) else row
    }

    fun cursor(token: String) = Page(CURSOR, token)

    /** The first page of [browseId], or the page [page] points to. */
    suspend fun feed(browseId: String, page: Page? = null, owner: Session? = Account.active): ItemsPage {
        val session = owner?.takeIf { it === Account.active } ?: throw SessionExpiredException()
        val response = if (page == null) InnerTube.browse(session, browseId = browseId) else InnerTube.browse(session, continuation = page.id)
        if (session !== Account.active) throw SessionExpiredException()
        return itemsPage(response, session = session)
    }

    /** The page a cursor of any of these lists points to. */
    suspend fun more(page: Page, owner: Session? = Account.active): ItemsPage {
        if (owner !== Account.active) throw SessionExpiredException()
        val response = InnerTube.browse(owner, continuation = page.id)
        if (owner !== Account.active) throw SessionExpiredException()
        return itemsPage(response, owner)
    }

    /** The items of a browse response and the cursor of its next page. */
    internal fun itemsPage(response: JsonObject, session: Session? = null): ItemsPage {
        val parsed = FeedParser.page(response, timeAgoParser())
        val items = parsed.rows()
        WatchProgress.record(session, parsed.resume, items)
        return ItemsPage(items, parsed.continuation?.let { Page(CURSOR, it) })
    }

    /** The account's playlists, without Watch later and Liked: the Library lists those on their own. */
    suspend fun playlists(page: Page? = null, owner: Session? = Account.active): ItemsPage = feed(PLAYLISTS, page, owner).let { result ->
        ItemsPage(result.items.filterNot { it is PlaylistItem && YouTube.playlistIdOf(it.url) in setOf(WATCH_LATER, LIKED) }, result.next)
    }

    /** Any playlist as the account sees it, private ones and Watch later included. */
    suspend fun playlist(url: String, owner: Session? = Account.active): PlaylistDetails {
        val id = YouTube.playlistIdOf(url) ?: throw IllegalArgumentException("Not a playlist link")
        val session = owner?.takeIf { it === Account.active } ?: throw SessionExpiredException()
        val response = InnerTube.browse(session, browseId = "VL$id")
        if (session !== Account.active) throw SessionExpiredException()
        val parsed = FeedParser.page(response, timeAgoParser())
        val items = parsed.rows()
        WatchProgress.record(session, parsed.resume, items)
        // Below a short playlist of its own the account gets a section of suggested videos with a cursor of its
        // own: that is not the next page. The list's cursor, if it has more, is inside the list.
        val list = FeedParser.findFirst(response["contents"], "playlistVideoListRenderer")
        val next = if (list != null) FeedParser.continuationIn(list) else parsed.continuation
        return PlaylistDetails(
            url = url,
            name = FeedParser.playlistTitle(response).orEmpty(),
            thumbnail = items.firstNotNullOfOrNull { (it as? VideoItem)?.thumbnail },
            uploader = null,
            count = -1,
            firstPage = ItemsPage(items, next?.let { Page(CURSOR, it) }),
            editing = FeedParser.playlistEditing(response),
        )
    }

    internal fun timeAgoParser() = ServiceList.YouTube.getTimeAgoParser(NewPipe.getPreferredLocalization())
}
