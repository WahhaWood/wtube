@file:OptIn(UnstableApi::class)

package dev.wahha.wtube.player

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.AdaptationSet
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.Period
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import dev.wahha.wtube.data.AppLocale
import dev.wahha.wtube.data.ErrorLog
import dev.wahha.wtube.data.Http
import dev.wahha.wtube.data.Settings
import dev.wahha.wtube.data.YouTube
import dev.wahha.wtube.data.isLive
import dev.wahha.wtube.data.qualityCap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeOtfDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.util.WeakHashMap

private const val TAG = "WTubeSource"

/** Format ids of caption tracks, by kind. */
const val SUBTITLE_MANUAL = "manual"
const val SUBTITLE_AUTO = "auto"
const val SUBTITLE_TRANSLATED = "translated"

/**
 * Turns a media item whose id is a YouTube video id into a playable source. The [StreamInfo] must already
 * be in [YouTube]'s cache (the session callback fetches it), because media source creation is synchronous.
 *
 * Regular videos become one DASH source built from the extractor's per-stream manifests, merged so that
 * every quality of one codec sits in one adaptation set: ExoPlayer then adapts to bandwidth on its own and
 * a manual quality pick is just a track override. Live streams use YouTube's HLS manifest.
 */
class YoutubeMediaSourceFactory(private val metered: () -> Boolean = { false }) : MediaSource.Factory {
    private val prepared = WeakHashMap<StreamInfo, DashManifest?>()

    // Key by the extraction itself: a URL refresh must always build a new manifest.
    suspend fun prepare(info: StreamInfo) = withContext(Dispatchers.Default) {
        if (info.streamType.isLive() || info.streamType == StreamType.POST_LIVE_STREAM || info.streamType == StreamType.POST_LIVE_AUDIO_STREAM) return@withContext
        if (synchronized(prepared) { prepared.containsKey(info) }) return@withContext
        val manifest = buildManifest(info)
        synchronized(prepared) { prepared[info] = manifest }
    }

    private fun buildManifest(info: StreamInfo): DashManifest? {
        val selection = selectStreams(info.videoOnlyStreams, info.audioStreams, codecs, ::deviceDecodes, ::hasHardwareDecoder)
        return mergedManifest(info, selection)
    }

    private val youtubeDataSource = ResolvingDataSource.Factory(OkHttpDataSource.Factory(Http.calls), YoutubeRequests)
    private val plainDataSource = OkHttpDataSource.Factory(Http.calls).setUserAgent(Http.USER_AGENT)
    private val codecs by lazy { deviceCodecPreference() }
    private var drmProvider: DrmSessionManagerProvider? = null
    // More tries than the default 3: a retry may go to the stream's spare server, and a stall re-check of the
    // bypass can take half a minute to move the route; giving up earlier shows an error over a video about to play.
    private var errorPolicy: LoadErrorHandlingPolicy? = NetworkRetryPolicy()

    override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider) =
        apply { drmProvider = drmSessionManagerProvider }

    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy) =
        apply { errorPolicy = loadErrorHandlingPolicy }

    override fun getSupportedTypes() = intArrayOf(C.CONTENT_TYPE_DASH, C.CONTENT_TYPE_HLS, C.CONTENT_TYPE_OTHER)

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        // A downloaded file: an ordinary MP4 or M4A on disk.
        if (mediaItem.localConfiguration?.uri?.scheme == "file") {
            return ProgressiveMediaSource.Factory(FileDataSource.Factory()).configured().createMediaSource(mediaItem)
        }
        val info = YouTube.cachedStreamInfo(mediaItem.mediaId)
        if (info == null) {
            // Never throw here: it would crash the session thread. A source with no extractor fails on
            // prepare instead, and the player reports an ordinary error.
            Log.e(TAG, "No stream info for ${mediaItem.mediaId}")
            ErrorLog.note("[player] no stream info for ${mediaItem.mediaId}")
            return unavailable(mediaItem)
        }

        // A stream that has just ended has no DASH-able streams yet (the extractor marks them not isUrl):
        // without HLS it would fall back to the muxed 360p below.
        val postLive = info.streamType == StreamType.POST_LIVE_STREAM || info.streamType == StreamType.POST_LIVE_AUDIO_STREAM
        if ((info.streamType.isLive() || postLive) && info.hlsUrl.isNotEmpty()) {
            return HlsMediaSource.Factory(plainDataSource).configured()
                .createMediaSource(mediaItem.buildUpon().setUri(info.hlsUrl).build())
        }

        val manifest = synchronized(prepared) {
            if (prepared.containsKey(info)) prepared[info] else buildManifest(info)
        }
        val main = if (manifest != null) {
            DashMediaSource.Factory(youtubeDataSource).configured().createMediaSource(manifest, mediaItem)
        } else {
            // Rare: no DASH-able streams. Fall back to the best muxed progressive stream.
            val streams = info.videoStreams.filter { it.isUrl }
            val height = fallbackHeight(streams.map { it.height }, qualityCap(Settings.current.value, metered()))
            val muxed = streams.firstOrNull { it.height == height }
            Log.w(TAG, "No DASH streams for ${info.id}, muxed fallback: ${muxed?.height}p")
            ErrorLog.note("[player] no DASH streams for ${info.id}, muxed fallback: ${muxed?.height}p")
            if (muxed == null) unavailable(mediaItem) else progressive(mediaItem.buildUpon().setUri(muxed.content).build())
        }
        return withSubtitles(main, info)
    }

    /**
     * Caption tracks as extra text sources next to the video, the way NewPipe does it: a single-sample source
     * loads its file only once the track is picked. Manual tracks carry [C.ROLE_FLAG_SUBTITLE], which the
     * player prefers over auto-generated ones of the same language; the format id tells the UI the kind.
     */
    private fun withSubtitles(main: MediaSource, info: StreamInfo): MediaSource {
        // Machine translation targets the interface language.
        val tracks = subtitleTracks(info.subtitles, translateTo = AppLocale.language)
        if (tracks.isEmpty()) return main
        val subtitleDataSource = DataSource.Factory { SubtitleDataSource(info.id) }
        val factory = SingleSampleMediaSource.Factory(subtitleDataSource).also { f -> errorPolicy?.let { f.setLoadErrorHandlingPolicy(it) } }
        val subtitles = tracks.map { track ->
            val config = MediaItem.SubtitleConfiguration.Builder(Uri.parse(track.url))
                .setMimeType(MimeTypes.TEXT_VTT)
                .setLanguage(track.language)
                .setRoleFlags(if (track.auto) 0 else C.ROLE_FLAG_SUBTITLE)
                .setId(
                    when {
                        track.translated -> SUBTITLE_TRANSLATED
                        track.auto -> SUBTITLE_AUTO
                        else -> SUBTITLE_MANUAL
                    },
                )
                .build()
            factory.createMediaSource(config, C.TIME_UNSET)
        }
        return MergingMediaSource(main, *subtitles.toTypedArray())
    }

    private fun progressive(mediaItem: MediaItem): MediaSource =
        ProgressiveMediaSource.Factory(youtubeDataSource).configured().createMediaSource(mediaItem)

    /**
     * Fails on prepare with a network error: the item's page URL is not a stream, and loading it would end in a
     * parser error about an HTML page. Missing stream info nearly always means the request for it failed.
     */
    private fun unavailable(mediaItem: MediaItem): MediaSource =
        ProgressiveMediaSource.Factory { NoStreamDataSource() }.configured().createMediaSource(mediaItem)

    private fun <F : MediaSource.Factory> F.configured(): F = apply {
        drmProvider?.let { setDrmSessionManagerProvider(it) }
        errorPolicy?.let { setLoadErrorHandlingPolicy(it) }
    }

    private fun mergedManifest(info: StreamInfo, selection: StreamSelection): DashManifest? {
        val parser = DashManifestParser()
        fun parse(stream: Stream): DashManifest? = runCatching {
            val itag = requireNotNull(stream.itagItem)
            val xml = if (stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP) {
                YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(stream.content, itag, info.duration)
            } else {
                YoutubeOtfDashManifestCreator.fromOtfStreamingUrl(stream.content, itag, info.duration)
            }
            parser.parse(Uri.parse(stream.content), xml.byteInputStream())
        }.onFailure { Log.w(TAG, ErrorLog.redact("Manifest for itag ${stream.itagItem?.id} failed: ${it.javaClass.simpleName}: ${it.message}")) }.getOrNull()

        // One adaptation set per audio track: the extractor's manifests carry its language and role
        // (main, dub, description), and picking a dub is a track override like picking a quality.
        val video = selection.video.mapNotNull(::parse)
        val audio = selection.audio.map { track -> track.mapNotNull(::parse) }
        // Sound alone under a black screen only when there is no picture at all to fall back to.
        if (needsMuxed(video.isNotEmpty(), audio.any { it.isNotEmpty() }, info.audioStreams.isNotEmpty(), info.videoStreams.any { it.isUrl })) return null
        val base = (video + audio.flatten()).firstOrNull() ?: return null
        val sets = (listOf(C.TRACK_TYPE_VIDEO to video) + audio.map { C.TRACK_TYPE_AUDIO to it })
            .filter { (_, manifests) -> manifests.isNotEmpty() }
            .mapIndexed { index, (type, manifests) ->
                val representations = manifests.flatMap { m -> m.getPeriod(0).adaptationSets.flatMap { it.representations } }
                AdaptationSet(index.toLong(), type, representations, emptyList(), emptyList(), emptyList())
            }
        val period = base.getPeriod(0)
        return DashManifest(
            base.availabilityStartTimeMs,
            base.durationMs,
            base.minBufferTimeMs,
            base.dynamic,
            base.minUpdatePeriodMs,
            base.timeShiftBufferDepthMs,
            base.suggestedPresentationDelayMs,
            base.publishTimeMs,
            base.programInformation,
            base.utcTiming,
            base.serviceDescription,
            listOf(Period(period.id, period.startMs, sets)),
            base.locations,
        )
    }
}

/**
 * Codecs in the order to try: hardware AV1 and VP9 first (better quality per bit, VP9 goes up to 4K),
 * then H.264, which every device decodes in hardware, then software decoders as a last resort.
 */
private fun deviceCodecPreference(): List<VideoCodec> {
    val decoders = videoDecoders
    fun has(codec: VideoCodec, hardware: Boolean) = decoders.any { info ->
        info.supportedTypes.any { it.equals(codec.mimeType, ignoreCase = true) } && (!hardware || info.isHardware())
    }
    val order = buildList {
        if (has(VideoCodec.AV1, hardware = true)) add(VideoCodec.AV1)
        if (has(VideoCodec.VP9, hardware = true)) add(VideoCodec.VP9)
        add(VideoCodec.AVC)
        if (has(VideoCodec.VP9, hardware = false)) add(VideoCodec.VP9)
        if (has(VideoCodec.AV1, hardware = false)) add(VideoCodec.AV1)
    }.distinct()
    Log.i(TAG, "Codec preference: $order")
    return order
}

private val videoDecoders by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } }

/**
 * Whether the device plays [codec] at [width] × [height] and [fps]: by its hardware decoders when it has
 * any for the codec, as ExoPlayer prefers them, otherwise by the software ones. Either orientation counts.
 */
private fun deviceDecodes(codec: VideoCodec, width: Int, height: Int, fps: Int): Boolean =
    decodable.getOrPut(DecodeQuery(codec, width, height, fps)) {
        val rate = fps.coerceAtLeast(1).toDouble()
        decodersFor(codec).any { info ->
            val caps = runCatching { info.getCapabilitiesForType(codec.mimeType).videoCapabilities }.getOrNull() ?: return@any false
            caps.areSizeAndRateSupported(width, height, rate) || caps.areSizeAndRateSupported(height, width, rate)
        }
    }

private data class DecodeQuery(val codec: VideoCodec, val width: Int, val height: Int, val fps: Int)

// The answers never change while the process lives; every video asks about the same few sizes.
private val decodable = java.util.concurrent.ConcurrentHashMap<DecodeQuery, Boolean>()

/** The decoders [deviceDecodes] judges [codec] by: the hardware ones when there are any, as ExoPlayer prefers them. */
private fun decodersFor(codec: VideoCodec): List<MediaCodecInfo> {
    val decoders = videoDecoders.filter { info -> info.supportedTypes.any { it.equals(codec.mimeType, ignoreCase = true) } }
    return decoders.filter { it.isHardware() }.ifEmpty { decoders }
}

private fun hasHardwareDecoder(codec: VideoCodec): Boolean = decodersFor(codec).any { it.isHardware() }

private fun decoderNames(codec: VideoCodec): String = decodersFor(codec).joinToString("+") { it.name }.ifEmpty { "none" }

private fun MediaCodecInfo.isHardware(): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        isHardwareAccelerated
    } else {
        !name.startsWith("OMX.google.") && !name.startsWith("c2.android.")
    }

/**
 * Network failures are tried [NETWORK_RETRIES] times; an HTTP error (an expired link's 403) as often as by
 * default, so the link refresh in [PlaybackService] comes as quickly as before.
 */
private class NetworkRetryPolicy : DefaultLoadErrorHandlingPolicy(NETWORK_RETRIES) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        if (loadErrorInfo.exception is HttpDataSource.InvalidResponseCodeException && loadErrorInfo.errorCount > HTTP_RETRIES) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }

    companion object {
        const val NETWORK_RETRIES = 8
        const val HTTP_RETRIES = DEFAULT_MIN_LOADABLE_RETRY_COUNT
    }
}

@OptIn(UnstableApi::class)
private class NoStreamDataSource : BaseDataSource(true) {
    override fun open(dataSpec: DataSpec): Long =
        throw DataSourceException(IOException("No stream info"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = null

    override fun close() {}
}

internal fun fallbackHeight(heights: List<Int>, cap: Int?): Int? =
    heights.filter { it > 0 && (cap == null || it <= cap) }.maxOrNull() ?: heights.filter { it > 0 }.minOrNull() ?: heights.firstOrNull()

internal fun needsMuxed(video: Boolean, audio: Boolean, offeredAudio: Boolean, muxed: Boolean) =
    muxed && (!video || offeredAudio && !audio)
