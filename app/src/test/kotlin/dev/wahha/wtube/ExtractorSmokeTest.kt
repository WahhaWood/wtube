package dev.wahha.wtube

import dev.wahha.wtube.data.ChannelItem
import dev.wahha.wtube.data.Http
import dev.wahha.wtube.data.MembersOnly
import dev.wahha.wtube.data.PlaylistItem
import dev.wahha.wtube.data.Transcript
import dev.wahha.wtube.data.VideoItem
import dev.wahha.wtube.data.YouTube
import dev.wahha.wtube.data.YouTubeLanguage
import dev.wahha.wtube.data.account.Session
import dev.wahha.wtube.data.account.SessionExpiredException
import dev.wahha.wtube.data.innertube.Actions
import dev.wahha.wtube.data.innertube.Channels
import dev.wahha.wtube.data.innertube.ChatAction
import dev.wahha.wtube.data.innertube.ChipKind
import dev.wahha.wtube.data.innertube.Feeds
import dev.wahha.wtube.data.innertube.InnerTube
import dev.wahha.wtube.data.innertube.LiveChat
import dev.wahha.wtube.data.innertube.Shorts
import dev.wahha.wtube.data.isLive
import dev.wahha.wtube.download.downloadOptions
import dev.wahha.wtube.player.VideoCodec
import dev.wahha.wtube.player.YoutubeRequests
import dev.wahha.wtube.player.fetchSubtitles
import dev.wahha.wtube.player.selectStreams
import dev.wahha.wtube.player.subtitleUrl
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.AssumptionViolatedException
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

/**
 * Live checks against YouTube through the real extractor and HTTP stack: when these fail, YouTube changed
 * something and the extractor needs a bump (see Plan.md, "Поддержка"). Needs network.
 */
@Category(Network::class)
class ExtractorSmokeTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun init() {
            YouTube.init("RU")
            // The host's language would pick the requests' one; tests that need Russian set it themselves.
            YouTubeLanguage.override = "en"
        }
    }

    // On CI (GitHub's data-centre IPs) YouTube asks to sign in before giving streams: that says nothing
    // about the extractor, so such a test counts as skipped there. Anywhere else it is a failure.
    @get:Rule
    val botCheck = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                try {
                    base.evaluate()
                } catch (e: Throwable) {
                    val botCheck = generateSequence(e) { it.cause }.any { it is SignInConfirmNotBotException }
                    if (botCheck && System.getenv("CI") != null) throw AssumptionViolatedException("YouTube bot check on CI", e)
                    throw e
                }
            }
        }
    }

    @Test
    fun streamInfoHasDashableVideoAndAudio() = runBlocking {
        val info = YouTube.streamInfo("jNQXAC9IVRw")
        val selection = selectStreams(info.videoOnlyStreams, info.audioStreams, VideoCodec.entries)
        println("video: " + selection.video.joinToString { "${it.itag} ${it.codec} ${it.height}p ${it.deliveryMethod}" })
        println("audio: " + selection.audio.flatten().joinToString { "${it.itag} ${it.codec} ${it.averageBitrate}k" })
        assertTrue("no video-only streams", selection.video.isNotEmpty())
        assertTrue("no audio streams", selection.audio.isNotEmpty())
    }

    /** The bytes really come: the same POST + range parameter request the player's data source sends. */
    /** The start of a video relies on the order of the extractor's requests: this says when that changes. */
    @Test
    fun streamsComeAheadOfThePage() = runBlocking {
        var early: org.schabi.newpipe.extractor.stream.StreamInfo? = null
        val full = YouTube.streamInfo("aqz-KE-bpKQ".also { YouTube.forget(it) }) { early = YouTube.cachedStreamInfo("aqz-KE-bpKQ") }
        val streams = checkNotNull(early) { "No streams ahead of the page" }
        assertTrue(streams.videoOnlyStreams.isNotEmpty() && streams.audioStreams.isNotEmpty())
        assertEquals(full.name, streams.name)
        assertEquals(full.uploaderName, streams.uploaderName)
    }

    @Test
    fun streamUrlServesRangeRequests() = runBlocking {
        val info = YouTube.streamInfo("jNQXAC9IVRw")
        val audio = selectStreams(info.videoOnlyStreams, info.audioStreams, VideoCodec.entries).audio.first().first()
        val url = audio.content + "&range=0-1023&rn=0"
        val ua = if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) YoutubeParsingHelper.getVisionOsUserAgent(null) else Http.USER_AGENT
        val request = Request.Builder().url(url).header("User-Agent", ua).post(byteArrayOf(0x78, 0).toRequestBody()).build()
        Http.client.newCall(request).execute().use { response ->
            val bytes = response.body.bytes()
            val head = String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1)
            assertEquals("code=${response.code} ua=$ua size=${bytes.size} head=$head", 200, response.code)
            assertEquals("size=${bytes.size} head=$head", 1024, bytes.size)
        }
    }

    /**
     * Caption tracks download as WebVTT. YouTube's machine translation (`tlang`) is only reported: Google
     * rate-limits it per IP with a 429 "Sorry" page, and then the player shows an empty track instead.
     */
    @Test
    fun subtitlesDownload() = runBlocking {
        val info = YouTube.streamInfo("jNQXAC9IVRw")
        println("subtitles: " + info.subtitles.joinToString { "${it.languageTag}${if (it.isAutoGenerated) "(auto)" else ""}" })
        val track = info.subtitles.first()
        val original = fetchSubtitles(subtitleUrl(track.content))
        assertTrue("not WebVTT: ${original.take(100)}", "-->" in original)
        val translated = fetchSubtitles(subtitleUrl(track.content, translateTo = "ru"))
        println("translation: " + if ("-->" in translated) "works" else "refused")
    }

    // The transcript comes from a caption track as json3: get_transcript wants a PO token.
    @Test
    fun transcriptFromCaptionTracks() = runBlocking {
        val captions = YouTube.video("dQw4w9WgXcQ").captions
        println("caption tracks: " + captions.joinToString { it.language + if (it.auto) "(auto)" else "" })
        for (track in listOfNotNull(Transcript.preferred(captions, "ru"), captions.firstOrNull { it.auto })) {
            val lines = Transcript.load(track)
            println("${track.language}${if (track.auto) "(auto)" else ""}: ${lines.size} lines, first \"${lines.firstOrNull()?.text}\"")
            assertTrue(lines.size > 10)
            assertEquals(lines.map { it.startMs }.sorted(), lines.map { it.startMs })
        }
    }

    @Test
    fun anonymousWatchHasMostReplayed() = runBlocking {
        val heatmap = Actions.watch("dQw4w9WgXcQ", session = null).heatmap
        println("heatmap: ${heatmap.size} slices, peak at ${heatmap.indexOf(heatmap.maxOrNull())}")
        assertTrue(heatmap.size >= 50 && heatmap.all { it in 0f..1f })
    }

    @Test
    fun searchHasNoShorts() = runBlocking {
        val page = YouTube.search("minecraft")
        val videos = page.items.filterIsInstance<VideoItem>()
        println("search: ${page.items.size} items, ${videos.size} videos")
        assertTrue(videos.isNotEmpty())
        assertTrue(page.next != null)
    }

    // Signed out, comments come through InnerTube too: that is where sorting and replies are.
    @Test
    fun anonymousCommentsSortAndReplies() = runBlocking {
        val token = Actions.watch("dQw4w9WgXcQ", session = null).commentsToken
        assertTrue(token != null)
        val top = Actions.comments(token, null, session = null)
        println("comments: ${top.comments.size}, sorts ${top.sortTokens.size}, next ${top.continuation != null}")
        assertTrue(top.comments.isNotEmpty() && top.sortTokens.size == 2 && top.continuation != null)
        val newest = Actions.comments(top.sortTokens[1], null, session = null)
        assertTrue(newest.comments.isNotEmpty() && newest.comments.first().id != top.comments.first().id)
        val thread = top.comments.first { it.repliesPage != null }
        val replies = Actions.comments(null, thread.repliesPage, session = null)
        println("replies of ${thread.id}: ${replies.comments.size}")
        assertTrue(replies.comments.isNotEmpty())
    }

    // Signed requests must reach YouTube's sign-in check: an hl it rejects ("en-RU") made every one a 400.
    @Test
    fun signedRequestIsJudgedBySession() = runBlocking {
        val fake = Session(cookie = "SAPISID=AbCdEfGhIjKlMnOp/QrStUvWxYz012345; __Secure-3PAPISID=AbCdEfGhIjKlMnOp/QrStUvWxYz012345; SID=x")
        val result = runCatching { InnerTube.browse(fake, browseId = Feeds.HOME) }
        println("signed request with fake cookies: ${result.exceptionOrNull()}")
        assertTrue(result.exceptionOrNull() is SessionExpiredException)
    }

    // Downloads: H.264 qualities and AAC sound of known size, fetched by range the way the service does.
    @Test
    fun downloadOptionsAndRangeFetch() = runBlocking {
        val info = YouTube.streamInfo("jNQXAC9IVRw")
        val options = downloadOptions(info)
        println("download options: $options")
        assertTrue(options.any { !it.audioOnly && it.height >= 240 } && options.last().audioOnly && options.all { it.bytes > 0 })
        val audio = info.audioStreams.first { it.format == org.schabi.newpipe.extractor.MediaFormat.M4A && it.itagItem?.contentLength ?: -1 > 0 }
        val length = audio.itagItem!!.contentLength
        val bytes = Http.client.newCall(YoutubeRequests.rangeRequest(audio.content, 0, minOf(length, 100_000))).execute().use { it.body.bytes() }
        assertEquals(minOf(length, 100_000), bytes.size.toLong())
        // An MP4 starts with its "ftyp" box.
        assertEquals("ftyp", String(bytes, 4, 4))
    }

    @Test
    fun channelSortsSearchAndAbout() = runBlocking {
        val channel = "UCSJ4gkVC6NrvII8umztf0Ow"
        val extras = Channels.extras(channel)
        assertEquals(3, extras.videoSorts.size)
        val popular = Channels.sortedVideos(extras.videoSorts[1].token).items.filterIsInstance<VideoItem>()
        val found = Channels.search(channel, "study").items.filterIsInstance<VideoItem>()
        val about = Channels.about(extras.aboutToken!!)
        println("channel: popular ${popular.size}, search ${found.size}, about videos ${about?.videos}, joined ${about?.joined}")
        assertTrue(popular.isNotEmpty() && found.isNotEmpty() && about != null && about.videos > 0)
    }

    // 24/7 radio streams are live around the clock; search marks them only by the missing length.
    @Test
    fun searchMarksStreamsLiveNow() = runBlocking {
        val live = YouTube.search("lofi hip hop radio").items.filterIsInstance<VideoItem>().filter { it.isLive }
        println("search live: ${live.size}, e.g. ${live.firstOrNull()?.title}")
        assertTrue(live.isNotEmpty())
        val vods = YouTube.search("Rick Astley Never Gonna Give You Up").items.filterIsInstance<VideoItem>().filter { it.duration > 0 }
        assertTrue(vods.isNotEmpty() && vods.none { it.isLive })
    }

    @Test
    fun recommendationsFromHistorySkipWatched() = runBlocking {
        val watched = "jNQXAC9IVRw"
        // Recommendations swallow a failed seed; asking for it directly surfaces a bot check (skipped on CI).
        YouTube.video(watched)
        val page = YouTube.recommendations(listOf(watched), setOf(watched))
        val videos = page.items.filterIsInstance<VideoItem>()
        println("recommendations: ${videos.size} videos")
        assertTrue(videos.isNotEmpty())
        assertTrue(videos.none { it.id == watched })
    }

    @Test
    fun liveStreamHasHls() = runBlocking {
        val live = YouTube.kiosk("live").items.filterIsInstance<VideoItem>().first { it.isLive }
        val info = YouTube.streamInfo(live.id)
        println("live: ${live.id} ${info.streamType} hls=${info.hlsUrl.take(60)}")
        assertTrue(info.streamType.isLive())
        assertTrue(info.hlsUrl.isNotEmpty())
    }

    @Test
    fun liveChatAndReplayLoadAnonymously() = runBlocking {
        // Some streams have the chat off or without the Top/Live switch: one of the first few must have both.
        val lives = YouTube.kiosk("live").items.filterIsInstance<VideoItem>().filter { it.isLive }.take(6)
        val withChat = lives.firstOrNull { live ->
            val chat = Actions.watch(live.id, session = null).chat
            println("live chat of ${live.id}: $chat")
            chat != null && !chat.replay && LiveChat.page(chat.token, replay = false).let { it.continuation != null && it.modes.size == 2 }
        }
        assertTrue("no chat with both modes among ${lives.map { it.id }}", withChat != null)
        // Lofi Girl's past streams keep their chat replay.
        val channel = YouTube.channel("https://www.youtube.com/@LofiGirl")
        val past = YouTube.channelTab(channel.tabs.first { it.kind == "livestreams" }).items.filterIsInstance<VideoItem>().first { !it.isLive && it.duration > 0 }
        val replay = Actions.watch(past.id, session = null).chat
        println("chat replay of ${past.id}: $replay")
        assertTrue(replay != null && replay.replay)
        val messages = LiveChat.page(replay!!.token, replay = true, offsetMs = 600_000).actions.filterIsInstance<ChatAction.Add>()
        println("replay messages near 10:00: ${messages.size}")
        assertTrue(messages.isNotEmpty() && messages.all { it.message.offsetMs >= 0 })
    }

    @Test
    fun channelHasVideosTabWithoutShorts() = runBlocking {
        val channel = YouTube.channel("https://www.youtube.com/@YouTube")
        println("channel ${channel.name}: tabs ${channel.tabs.map { it.kind }}")
        assertTrue(channel.tabs.none { it.kind == "shorts" })
        val videos = YouTube.channelTab(channel.tabs.first())
        assertTrue(videos.items.isNotEmpty())
    }

    @Test
    fun playlistPagesThrough() = runBlocking {
        // YouTube's own "Popular music videos" mix of channels is long enough to have a second page.
        val url = "https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"
        val playlist = YouTube.playlist(url)
        println("playlist ${playlist.name}: ${playlist.count} videos, first page ${playlist.firstPage.items.size}")
        assertTrue(playlist.name.isNotBlank())
        assertTrue(playlist.firstPage.items.filterIsInstance<VideoItem>().isNotEmpty())
        val next = playlist.firstPage.next
        if (next != null) assertTrue(YouTube.playlistMore(url, next).items.isNotEmpty())
    }

    // Asked in Russian, YouTube gives Russian videos their own titles; counts and dates still parse.
    @Test
    fun russianAnswersKeepTitlesCountsAndDates() = runBlocking {
        val previous = YouTubeLanguage.override
        val id = "jNQXAC9IVRw"
        // StreamInfo is cached by id. Do not validate a previous test's English response.
        YouTube.forget(id)
        YouTubeLanguage.override = "ru"
        try {
            val videos = YouTube.search("wylsacom").items.filterIsInstance<VideoItem>()
            println("ru search: " + videos.take(3).joinToString { "${it.title} / ${it.views} / ${it.uploadedAt}" })
            assertTrue(videos.count { Cyrillic.containsMatchIn(it.title) } >= videos.size / 2)
            assertTrue(videos.filterNot { it.isLive }.all { it.views >= 1000 && it.uploadedAt != null })
            val related = YouTube.streamInfo(id).relatedItems.orEmpty().filterIsInstance<StreamInfoItem>()
            println("ru related: " + related.take(3).joinToString { "${it.name} / ${it.viewCount} / ${it.textualUploadDate}" })
            assertTrue(related.isNotEmpty())
            for (video in related.filter { it.streamType == StreamType.VIDEO_STREAM }) {
                assertTrue("views=${video.viewCount}, date=${video.textualUploadDate}", video.viewCount >= 1000 && video.uploadDate != null)
            }
        } finally {
            YouTube.forget(id)
            YouTubeLanguage.override = previous
        }
    }

    private val Cyrillic = Regex("[а-яА-ЯёЁ]")

    @Test
    fun watchHasRelatedVideos() = runBlocking {
        val info = YouTube.streamInfo("dQw4w9WgXcQ")
        val related = info.relatedItems.orEmpty()
        println("related: ${related.size}")
        assertTrue(related.isNotEmpty())
    }

    @Test
    fun searchFindsChannelsAndPlaylists() = runBlocking {
        val channels = YouTube.search("MrBeast", YoutubeSearchQueryHandlerFactory.CHANNELS).items
        assertTrue(channels.any { it is ChannelItem })
        val playlists = YouTube.search("lofi", YoutubeSearchQueryHandlerFactory.PLAYLISTS).items
        assertTrue(playlists.any { it is PlaylistItem })
    }

    // A channel with paid memberships: its automatic list is read without an account, marks its videos and
    // the extractor refuses them as members-only. Nothing to check if the channel took them all down.
    @Test
    fun membersOnlyVideosAreMarkedAndRefused() = runBlocking {
        val channel = "UC101o-vQ2iOj9vr00JUlyKw"
        val extras = Channels.extras(channel)
        assertTrue(extras.joinable)
        assertEquals(listOf(ChipKind.LATEST, ChipKind.POPULAR, ChipKind.OLDEST, ChipKind.PUBLIC), extras.videoSorts.map { it.kind })
        // YouTube still obeys the sorts it offers no chip for here.
        val popular = Channels.sortedVideos(extras.videoSorts[1].token).items.filterIsInstance<VideoItem>()
        assertTrue(popular.size > 1 && popular.zipWithNext().all { (a, b) -> a.views >= b.views })
        val oldest = Channels.sortedVideos(extras.videoSorts[2].token).items.filterIsInstance<VideoItem>()
        val newest = Channels.sortedVideos(extras.videoSorts[0].token).items.filterIsInstance<VideoItem>()
        assertTrue(oldest.isNotEmpty() && oldest.first().uploadedAt!! < newest.first().uploadedAt!!)
        val video = Channels.membersVideos(channel).items.filterIsInstance<VideoItem>().firstOrNull()
            ?: throw AssumptionViolatedException("No members-only videos on the channel any more")
        assertTrue(video.membersOnly)
        val refusal = runCatching { YouTube.video(video.id) }.exceptionOrNull()
        assertTrue("Got $refusal", refusal != null && MembersOnly.refused(refusal))
        // The player request stays English, so the refusal is told the same way with a Russian interface.
        YouTubeLanguage.override = "ru"
        try {
            YouTube.forget(video.id)
            val russian = runCatching { YouTube.video(video.id) }.exceptionOrNull()
            assertTrue("Got $russian", russian != null && MembersOnly.refused(russian))
        } finally {
            YouTubeLanguage.override = "en"
        }
        assertEquals("varlamov", Actions.watch(video.id, null).video?.channelName)
    }

    // The Shorts tab: a seedless start, a batch after it, and a short plays like any video.
    @Test
    fun shortsFeedStartsContinuesAndPlays() = runBlocking {
        val first = Shorts.page(null, session = null)
        assertEquals(1, first.items.size)
        val batch = Shorts.page(checkNotNull(first.next) { "No sequence token" }, session = null)
        println("shorts: " + batch.items.joinToString { it.id })
        assertTrue("short batch: ${batch.items.size}", batch.items.size >= 3)
        assertNotNull(batch.next)
        val info = YouTube.streamInfo(first.items.single().id)
        assertTrue("no streams for a short", info.videoOnlyStreams.isNotEmpty() && info.audioStreams.isNotEmpty())
        assertNotNull(Actions.watch(info.id, null).commentsToken)
        Unit
    }
}
