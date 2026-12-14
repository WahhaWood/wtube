package dev.wahha.wtube

import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import dev.wahha.wtube.data.ChannelItem
import dev.wahha.wtube.data.VideoItem
import dev.wahha.wtube.data.YouTube.toItems
import dev.wahha.wtube.data.account.Cookies
import dev.wahha.wtube.data.innertube.Channels
import dev.wahha.wtube.data.innertube.ChatAction
import dev.wahha.wtube.data.innertube.ChatRole
import dev.wahha.wtube.data.innertube.ChatRun
import dev.wahha.wtube.data.innertube.ChatSource
import dev.wahha.wtube.data.innertube.FeedParser
import dev.wahha.wtube.data.innertube.LikeStatus
import dev.wahha.wtube.data.innertube.LiveChatParser
import dev.wahha.wtube.data.innertube.PlaylistOption
import dev.wahha.wtube.data.innertube.ResumeMark
import dev.wahha.wtube.data.innertube.VideoState
import dev.wahha.wtube.data.innertube.WatchParser
import dev.wahha.wtube.data.innertube.countryName
import dev.wahha.wtube.player.WatchReporter
import dev.wahha.wtube.ui.video.ChatState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.Localization
import java.time.LocalDate
import java.util.Locale

/**
 * Sign-in cookies and parsing of InnerTube responses. The fixtures are anonymous responses of public
 * pages cut down and arranged in the shapes signed-in feeds use; the account ones are made up.
 */
class InnerTubeTest {
    private val timeAgo = ServiceList.YouTube.getTimeAgoParser(Localization("en", "US"))

    private fun fixture(name: String): JsonObject =
        JsonParser.`object`().from(javaClass.getResourceAsStream("/innertube/$name")!!.bufferedReader().readText())

    @Test
    fun cookieHeaderRoundTrips() {
        val cookies = Cookies.parse("Cookie: SID=a; HSID=b=c ;  SAPISID=s")
        assertEquals(mapOf("SID" to "a", "HSID" to "b=c", "SAPISID" to "s"), cookies)
        assertEquals("SID=a; HSID=b=c; SAPISID=s", Cookies.format(cookies))
    }

    @Test
    fun netscapeFileKeepsOnlyYouTube() {
        val file = """
            # Netscape HTTP Cookie File
            .youtube.com	TRUE	/	TRUE	1999999999	SAPISID	s1
            #HttpOnly_.youtube.com	TRUE	/	TRUE	1999999999	SID	sid
            .google.com	TRUE	/	TRUE	1999999999	SID	other
            .notyoutube.com	TRUE	/	TRUE	1999999999	HSID	evil
            .WWW.YOUTUBE.COM	TRUE	/	TRUE	1999999999	SSID	upper
        """.trimIndent()
        assertEquals(mapOf("SAPISID" to "s1", "SID" to "sid", "SSID" to "upper"), Cookies.fromUserInput(file))
    }

    @Test
    fun pastedHeaderOverLinesIsSplit() {
        assertEquals(mapOf("SID" to "a", "SAPISID" to "s"), Cookies.parse("SID=a;\r\nSAPISID=s"))
        assertEquals(mapOf("SID" to "a", "SAPISID" to "s"), Cookies.parse("SID=a\nSAPISID=s"))
    }

    /** Known vectors: sha1("1700000000 <cookie> https://www.youtube.com"), computed outside the app. */
    @Test
    fun sapisidHashMatchesWebClient() {
        val auth = Cookies.authorization(
            mapOf("SAPISID" to "SAPISIDvalue", "__Secure-1PAPISID" to "P1value", "__Secure-3PAPISID" to "P3value"),
            timeSeconds = 1_700_000_000,
        )
        assertEquals(
            "SAPISIDHASH 1700000000_0a4ca0ae5507d5981e6bb5ebe0f2ce2ab998ee51 " +
                "SAPISID1PHASH 1700000000_ebc946ab29bb03dfbf8814fa6f0018e17e70954b " +
                "SAPISID3PHASH 1700000000_66da0ec98868e7c39211f1b728c1dd9b9a8a72c8",
            auth,
        )
        assertNull(Cookies.authorization(mapOf("SID" to "a"), 1))
        assertFalse(Cookies.canSign(mapOf("SID" to "a")))
        assertTrue(Cookies.canSign(mapOf("__Secure-3PAPISID" to "x")))
    }

    @Test
    fun homeFeedDropsShortsAndAds() {
        val page = FeedParser.page(fixture("home.json"), timeAgo)
        val ids = page.items.toItems().map { (it as VideoItem).id }
        // Grid order; the Shorts shelf, the reel shelf and the ad (which hides a video) are gone.
        assertEquals(listOf("PVSOJyG5WKU", "fOT0BUpITw8", "vadHXNBy4jQ"), ids)
        // The list's own continuation, not the filter chip's.
        assertEquals("HOME_NEXT", page.continuation)
    }

    @Test
    fun continuationPageAppends() {
        val page = FeedParser.page(fixture("home_more.json"), timeAgo)
        assertEquals(listOf("NFvDHYMzj9U"), page.items.toItems().map { (it as VideoItem).id })
        assertNull(page.continuation)
    }

    @Test
    fun playlistPageHasItemsTitleAndListContinuation() {
        val response = fixture("playlist.json")
        val page = FeedParser.page(response, timeAgo)
        val videos = page.items.toItems().filterIsInstance<VideoItem>()
        assertEquals(3, videos.size)
        assertTrue(videos.all { it.title.isNotBlank() && it.channelName != null && it.duration > 0 })
        assertEquals("Popular Music Videos", FeedParser.playlistTitle(response))
        // The item list's continuation comes first; the section list's second one loads other shelves.
        assertTrue(page.continuation!!.startsWith("4qmFsgKBARIkVkxQTEZncXVMbkw1OWFsQ2xf"))
    }

    @Test
    fun ownPlaylistIsEditableWithPlacesAndNoSuggestionsCursor() {
        // The account's own five-video playlist, as YouTube gives it signed in (2026-11-08, WEB 2.20261105).
        val response = fixture("own_playlist.json")
        val page = FeedParser.page(response, timeAgo)
        val videos = page.items.toItems().filterIsInstance<VideoItem>()
        assertEquals(listOf("aqz-KE-bpKQ", "jNQXAC9IVRw", "9bZkp7q19f0", "kJQP7kiw5Fk", "dQw4w9WgXcQ"), videos.map { it.id })
        assertEquals(videos.indices.toSet(), page.occurrences.keys)
        assertEquals("56B44F6D10557CC6", page.occurrences[0])
        val editing = FeedParser.playlistEditing(response)!!
        assertEquals("PLK_TmugJLamM", editing.playlistId)
        assertEquals("CAFAAQ%3D%3D", editing.params)
        assertTrue(editing.canReorder)
        // The only cursor loads suggested videos below the list, not more of it.
        assertTrue(page.continuation != null)
        val list = FeedParser.findFirst(response["contents"], "playlistVideoListRenderer")!!
        assertEquals(null, FeedParser.continuationIn(list))
    }

    @Test
    fun someoneElsesPlaylistIsNotEditable() {
        val response = fixture("playlist.json")
        assertEquals(null, FeedParser.playlistEditing(response))
        assertTrue(FeedParser.page(response, timeAgo).occurrences.isEmpty())
    }

    @Test
    fun channelListParses() {
        val channels = FeedParser.page(fixture("channels.json"), timeAgo).items.toItems()
        val channel = channels.single() as ChannelItem
        assertTrue(channel.url.endsWith("UCSJ4gkVC6NrvII8umztf0Ow"))
        assertTrue(channel.name.isNotBlank())
    }

    @Test
    fun accountMenuAndSwitcher() {
        val me = FeedParser.activeAccount(fixture("account_menu.json"))!!
        assertEquals("Test User", me.name)
        assertEquals("@testuser", me.byline)
        assertEquals("https://yt3.ggpht.example/a=s88", me.avatar)

        val switcher = javaClass.getResourceAsStream("/innertube/account_switcher.json")!!.bufferedReader().readText()
        val identities = FeedParser.identities(JsonParser.`object`().from(switcher))
        assertEquals(2, identities.size)
        val (own, brand) = identities
        assertEquals(0, own.authUser)
        assertNull(own.pageId)
        assertTrue(own.selected)
        assertEquals("Brand Channel", brand.name)
        assertEquals(1, brand.authUser)
        assertEquals("111222333", brand.pageId)
        assertEquals("https://yt3.ggpht.example/b=s88", brand.avatar)
    }

    @Test
    fun channelSubscriptionFollowsTheHeaderKey() {
        val updates = """[{"subscriptionStateEntity":{"key":"other","subscribed":false}},
            {"subscriptionStateEntity":{"key":"another","subscribed":false}},
            {"subscriptionStateEntity":{"key":"owner","subscribed":true}}]"""
        fun page(key: String) = JsonParser.`object`().from(
            """{"header":{"subscribeButtonViewModel":{"stateEntityStoreKey":"$key"}},"frameworkUpdates":$updates}""",
        )
        assertEquals(true, WatchParser.subscribed(page("owner")))
        assertEquals(false, WatchParser.subscribed(page("other")))
        assertNull(WatchParser.subscribed(page("unknown")))
        assertNull(WatchParser.subscribed(JsonParser.`object`().from("""{"frameworkUpdates":$updates}""")))
        assertEquals(false, WatchParser.subscribed(JsonParser.`object`().from("""{"frameworkUpdates":{"subscriptionStateEntity":{"subscribed":false}}}""")))
    }

    @Test
    fun watchStateFromNext() {
        val watch = WatchParser.watch(fixture("watch_next.json"))
        assertEquals(VideoState(LikeStatus.LIKE, "UCuAXFkgsw1L7xaCfnd5JJOw", subscribed = true), watch.state)
        assertTrue(watch.commentsToken!!.isNotBlank())
    }

    @Test
    fun relatedColumnFromAnonymousNext() {
        val page = FeedParser.related(fixture("watch_next_related.json"), timeAgo)
        val ids = page.items.map { it.url.substringAfter("v=") }
        // The five lockups in order; the Shorts shelf above them is cut out.
        assertEquals(listOf("vE57fPUAQh0", "VWpRmlKAIBE", "jWuEHJCYajE", "Lu76r0t06JQ", "q6qjQWJETVY"), ids)
        assertTrue(page.items.all { it.name.isNotBlank() })
    }

    @Test
    fun mostReplayedHeatmapInStartOrder() {
        val heatmap = WatchParser.watch(fixture("watch_next.json")).heatmap
        val expected = listOf(1f, 0.423f, 0.353f, 0.301f)
        assertEquals(expected.size, heatmap.size)
        expected.zip(heatmap).forEach { (e, a) -> assertEquals(e, a, 0.001f) }
    }

    @Test
    fun commentsCarryAccountActions() {
        val page = WatchParser.comments(fixture("comments_page.json"), timeAgo)
        assertEquals("create-params", page.createParams)
        assertTrue(page.continuation!!.isNotBlank())
        val (first, second) = page.comments
        assertEquals("UgzKYksqeQ5gA3t0g0F4AaABAg", first.id)
        assertEquals("@grustache4569", first.author)
        assertEquals("https://www.youtube.com/channel/UCKrzgYonJnMd0Dk7zQXjYXw", first.authorUrl)
        assertEquals(104_000, first.likes)
        assertEquals(621, first.replies)
        assertNotNull(first.postedAt)
        val actions = first.actions!!
        assertTrue(actions.liked)
        assertEquals("like-token", actions.like)
        assertEquals("unlike-token", actions.unlike)
        assertEquals("reply-params", actions.replyParams)
        // The second one is as an anonymous request sees it: nothing to act with.
        assertNull(second.actions)
        assertEquals(
            "At <a href=\"https://www.youtube.com/watch?v=dQw4w9WgXcQ&amp;t=43s\">0:43</a> &lt;3 see " +
                "<a href=\"https://example.com\">https://example.com</a><br>bye",
            second.html,
        )
    }

    @Test
    fun playlistOptionsMarkWhereTheVideoIs() {
        assertEquals(
            listOf(
                PlaylistOption("WL", "Watch later", contains = false, privacy = "PRIVATE"),
                PlaylistOption("PLmusic", "Музыка", contains = true, privacy = "PUBLIC"),
            ),
            WatchParser.playlistOptions(fixture("add_to_playlist.json")),
        )
    }

    @Test
    fun trackingUrlsFromWatchPage() {
        val html = """<script>var ytInitialPlayerResponse = {"playbackTracking":{""" +
            """"videostatsPlaybackUrl":{"baseUrl":"https://s.youtube.com/api/stats/playback?cl=1\u0026docid=abc\u0026len=214"},""" +
            """"videostatsWatchtimeUrl":{"baseUrl":"https://s.youtube.com/api/stats/watchtime?docid=abc\u0026len=214"}}};</script>"""
        val tracking = WatchParser.tracking(html)!!
        assertEquals("https://s.youtube.com/api/stats/playback?cl=1&docid=abc&len=214", tracking.playbackUrl)
        assertEquals("https://s.youtube.com/api/stats/watchtime?docid=abc&len=214", tracking.watchtimeUrl)
        assertNull(WatchParser.tracking("<html>no player</html>"))
    }

    @Test
    fun clientPlaybackNonce() {
        repeat(20) { assertTrue(WatchReporter.cpn().matches(Regex("[A-Za-z0-9_-]{16}"))) }
        assertEquals("12.500", WatchReporter.seconds(12.5))
    }

    @Test
    fun channelVideosOfferSortsAndAbout() {
        val page = fixture("channel_videos.json")
        val extras = Channels.extras(page)
        assertEquals(listOf("Latest", "Popular", "Oldest"), extras.videoSorts.map { it.title })
        assertNotNull(extras.aboutToken)
        assertEquals(3, FeedParser.page(page, timeAgo).items.toItems().filterIsInstance<VideoItem>().size)
    }

    @Test
    fun channelSearchFindsVideos() {
        val items = FeedParser.page(fixture("channel_search.json"), timeAgo).items.toItems()
        assertEquals(3, items.filterIsInstance<VideoItem>().size)
    }

    @Test
    fun channelAboutParsesNumbersDateCountryLinks() {
        val about = Channels.about(fixture("channel_about.json"))!!
        assertTrue(about.description.isNotBlank())
        assertEquals(2_713_179_977, about.views)
        assertEquals(472, about.videos)
        assertEquals(LocalDate.of(2015, 3, 18), about.joined)
        assertEquals("France", about.country)
        assertEquals("Франция", countryName("France", Locale.forLanguageTag("ru-RU")))
        assertEquals("France", countryName("France", Locale.forLanguageTag("en-US")))
        assertEquals("Atlantis", countryName("Atlantis", Locale.forLanguageTag("ru-RU")))
        assertEquals(ChannelLinkView("Discord", "https://discord.com/invite/hUKvJnw"), about.links.first().let { ChannelLinkView(it.title, it.url) })
    }

    @Test
    fun liveChatParsesMessagesModesAndNextPoll() {
        val page = LiveChatParser.page(fixture("live_chat.json"))
        val messages = page.actions.filterIsInstance<ChatAction.Add>().map { it.message }
        assertTrue(messages.size >= 10)
        assertTrue(messages.all { it.author.startsWith("@viewer") && it.id.isNotEmpty() && it.offsetMs == -1L })
        assertTrue(messages.any { m -> m.runs.any { it is ChatRun.Emoji && it.text.isNotEmpty() } })
        assertTrue(messages.any { it.role == ChatRole.OWNER })
        assertTrue(page.actions.any { it is ChatAction.Remove })
        assertNotNull(page.continuation)
        assertEquals(10_000L, page.waitMs)
        assertEquals(listOf("Top chat", "Live chat"), page.modes.map { it.title })
        assertTrue(page.modes.first().selected)
        // Signed out the input panel is only "Sign in to chat".
        assertNull(page.input)
    }

    @Test
    fun replayAppliesModerationAtItsOffsetAndRewinds() {
        fun message(id: String, name: String) =
            """{"liveChatTextMessageRenderer":{"id":"$id","authorName":{"simpleText":"$name"},"authorExternalChannelId":"$id"}}"""
        val original = message("a", "Alice")
        val changed = message("a", "Edited")
        val last = message("b", "Bob")
        val events = listOf(
            """{"addChatItemAction":{"item":$original}}""",
            """{"addChatItemAction":{"item":$last}}""",
            """{"addBannerToLiveChatCommand":{"bannerRenderer":{"liveChatBannerRenderer":{"contents":$original}}}}""",
            """{"replaceChatItemAction":{"targetItemId":"a","replacementItem":$changed}}""",
            """{"markChatItemAsDeletedAction":{"targetItemId":"a"}}""",
            """{"markChatItemsByAuthorAsDeletedAction":{"externalChannelId":"b"}}""",
        ).mapIndexed { i, action -> """{"replayChatItemAction":{"videoOffsetTimeMsec":"$i","actions":[$action]}}""" }
        val fixture = """{"continuationContents":{"liveChatContinuation":{"actions":[${events.joinToString()}]}}}"""
        val actions = LiveChatParser.page(JsonParser.`object`().from(fixture)).actions
        val chat = ChatState(ChatSource("token", true))
        var cursor = chat.replayUntil(actions, 0, 3)
        assertEquals("Edited", chat.messages.first().author)
        assertEquals("Edited", chat.pinned?.author)
        cursor = chat.replayUntil(actions, cursor, 4)
        assertEquals("b", chat.messages.single().id)
        assertNull(chat.pinned)
        cursor = chat.replayUntil(actions, cursor, 5)
        assertTrue(chat.messages.isEmpty())
        chat.replayUntil(actions, cursor, 1)
        assertEquals(listOf("Alice", "Bob"), chat.messages.map { it.author })
        assertNull(chat.pinned)
    }

    @Test
    fun chatReplayCarriesOffsetsAndSeekToken() {
        val page = LiveChatParser.page(fixture("live_chat_replay.json"))
        val offsets = page.actions.filterIsInstance<ChatAction.Add>().map { it.message.offsetMs }
        assertTrue(offsets.size >= 10)
        assertTrue(offsets.all { it >= 0 })
        assertEquals(offsets.sorted(), offsets)
        assertNotNull(page.continuation)
        assertNotNull(page.seekToken)
    }

    @Test
    fun accountResumeMarksComeFromBothItemShapes() {
        val response = JsonParser.`object`().from(
            """
            {"contents": {"items": [
              {"videoRenderer": {"videoId": "aaaaaaaaaaa",
                "navigationEndpoint": {"watchEndpoint": {"videoId": "aaaaaaaaaaa", "startTimeSeconds": 754}},
                "thumbnailOverlays": [{"thumbnailOverlayResumePlaybackRenderer": {"percentDurationWatched": 40}}]}},
              {"lockupViewModel": {"contentId": "bbbbbbbbbbb", "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                "contentImage": {"thumbnailViewModel": {"overlays": [{"thumbnailBottomOverlayViewModel": {"progressBar":
                  {"thumbnailOverlayProgressBarViewModel": {"startPercent": 100}}}}]}},
                "rendererContext": {"commandContext": {"onTap": {"innertubeCommand": {"watchEndpoint": {"videoId": "bbbbbbbbbbb"}}}}}}},
              {"videoRenderer": {"videoId": "ccccccccccc", "navigationEndpoint": {"watchEndpoint": {"videoId": "ccccccccccc"}}}}
            ]}}
            """,
        )
        val marks = FeedParser.page(response, timeAgo).resume
        assertEquals(ResumeMark(754, 40), marks["aaaaaaaaaaa"])
        assertEquals(ResumeMark(0, 100), marks["bbbbbbbbbbb"])
        assertFalse("ccccccccccc" in marks)
    }

    private data class ChannelLinkView(val title: String, val url: String)
}
