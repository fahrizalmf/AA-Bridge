package dev.caraalink.youtube

import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream

/** A video in a list on the car: enough to show a card and to open it. */
data class YtVideo(
    val url: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val thumbnail: String?,
)

/** What the player needs: a picture stream, and a separate sound stream when the picture has none. */
class YtPlayable(
    val title: String,
    val channel: String,
    val durationSec: Long,
    val video: VideoStream?,
    val audio: AudioStream?,
)

/**
 * YouTube without the YouTube app or web page: NewPipe Extractor reads YouTube's own data the way the
 * NewPipe app does (no Google account, no ads). Every call is blocking network work; never on the main thread.
 *
 * YouTube changes its internals from time to time and then extraction fails until NewPipe Extractor
 * catches up; the fix is a newer version of the library (app/build.gradle.kts).
 */
object YouTube {
    @Volatile private var ready = false

    private fun init() {
        if (ready) return
        synchronized(this) {
            if (ready) return
            NewPipe.init(YtDownloader, Localization("id", "ID"), ContentCountry("ID"))
            ready = true
        }
    }

    /** YouTube's trending music for Indonesia, the car's start page. */
    fun trending(): List<YtVideo> {
        init()
        val service = ServiceList.YouTube
        val extractor = service.kioskList.getExtractorById(TRENDING_MUSIC, null)
        extractor.fetchPage()
        return KioskInfo.getInfo(extractor).relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull(::toVideo)
    }

    fun search(query: String): List<YtVideo> {
        init()
        val service = ServiceList.YouTube
        val handler = service.searchQHFactory.fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "")
        return SearchInfo.getInfo(service, handler).relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull(::toVideo)
    }

    /** The streams for one video, at most [maxHeight] lines high, preferring H.264 (decoded by every phone's hardware). */
    fun resolve(url: String, maxHeight: Int = 720): YtPlayable {
        init()
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        val live = info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM
        if (live) throw IllegalStateException("live streams are not supported on the car yet")

        val videoOnly = pickVideo(info.videoOnlyStreams, maxHeight)
        val audio = pickAudio(info.audioStreams)
        if (videoOnly != null && audio != null) {
            return YtPlayable(info.name, info.uploaderName.orEmpty(), info.duration, videoOnly, audio)
        }
        // Older videos: one stream with picture and sound together.
        val muxed = pickVideo(info.videoStreams.filter { !it.isVideoOnly }, maxHeight)
        if (muxed != null) return YtPlayable(info.name, info.uploaderName.orEmpty(), info.duration, muxed, null)
        if (audio != null) return YtPlayable(info.name, info.uploaderName.orEmpty(), info.duration, null, audio)
        throw IllegalStateException("no playable stream")
    }

    private fun toVideo(item: StreamInfoItem): YtVideo? {
        if (item.streamType == StreamType.LIVE_STREAM) return null
        // About 320x180 is plenty for a card and keeps the image cache small.
        val thumb = item.thumbnails.filter { it.height >= 160 }.minByOrNull { it.height }?.url
            ?: item.thumbnails.maxByOrNull { it.height }?.url
        return YtVideo(item.url, item.name, item.uploaderName.orEmpty(), item.duration, thumb)
    }

    private fun usable(delivery: DeliveryMethod, isUrl: Boolean) =
        isUrl && (delivery == DeliveryMethod.PROGRESSIVE_HTTP)

    internal fun pickVideo(streams: List<VideoStream>, maxHeight: Int): VideoStream? {
        val ok = streams.filter { usable(it.deliveryMethod, it.isUrl) && it.height in 1..maxHeight }
        val h264 = ok.filter { it.format == MediaFormat.MPEG_4 && it.codec.orEmpty().startsWith("avc") }
        val pool = h264.ifEmpty { ok.filter { it.format == MediaFormat.MPEG_4 } }.ifEmpty { ok }
        return pool.maxWithOrNull(compareBy<VideoStream>({ it.height }, { it.fps }, { it.bitrate }))
    }

    internal fun pickAudio(streams: List<AudioStream>): AudioStream? {
        val ok = streams.filter { usable(it.deliveryMethod, it.isUrl) }
        // The original soundtrack, not a dubbed one, when the video has several.
        val original = ok.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }.ifEmpty { ok }
        val m4a = original.filter { it.format == MediaFormat.M4A }.ifEmpty { original }
        return m4a.maxByOrNull { it.averageBitrate }
    }

    private const val TRENDING_MUSIC = "trending_music"
}
