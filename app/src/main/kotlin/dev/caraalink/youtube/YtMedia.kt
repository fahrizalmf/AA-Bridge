package dev.caraalink.youtube

import android.net.Uri
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.source.MergingMediaSource
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.source.dash.DashMediaSource
import com.google.android.exoplayer2.source.dash.DefaultDashChunkSource
import com.google.android.exoplayer2.source.dash.manifest.DashManifestParser
import dev.caraalink.diagnostics.DiagnosticLogger
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.ByteArrayInputStream

/**
 * ExoPlayer sources for a [YtPlayable], built the way the NewPipe app builds them (PlaybackResolver):
 * separate picture and sound streams go through a small DASH manifest made from the stream's own index,
 * so YouTube serves them in short ranges and seeking is instant; a plain progressive source is the fallback.
 */
object YtMedia {
    /** DASH chunks: the range goes in the URL ("range=") and every request is numbered ("rn="), as NewPipe does. */
    private val dashData get() = YoutubeHttpDataSource.Factory().setRangeParameterEnabled(true).setRnParameterEnabled(true)
    private val progressiveData get() = YoutubeHttpDataSource.Factory().setRangeParameterEnabled(false).setRnParameterEnabled(true)

    fun source(p: YtPlayable, logger: DiagnosticLogger): MediaSource {
        val parts = listOfNotNull(p.video?.let { part(it, p.durationSec, logger) }, p.audio?.let { part(it, p.durationSec, logger) })
        return when (parts.size) {
            0 -> throw IllegalStateException("nothing to play")
            1 -> parts[0]
            else -> MergingMediaSource(true, *parts.toTypedArray())
        }
    }

    private fun part(stream: Stream, durationSec: Long, logger: DiagnosticLogger): MediaSource {
        val separate = (stream is VideoStream && stream.isVideoOnly) || stream is AudioStream
        val itag = stream.itagItem
        if (separate && itag != null) {
            try {
                val text = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(stream.content, itag, durationSec)
                val manifest = DashManifestParser().parse(
                    Uri.parse(stream.manifestUrl ?: ""),
                    ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)),
                )
                val data = dashData
                return DashMediaSource.Factory(DefaultDashChunkSource.Factory(data), data)
                    .createMediaSource(manifest, MediaItem.Builder().setUri(Uri.parse(stream.content)).build())
            } catch (e: Exception) {
                logger.log("youtube: no DASH manifest for itag ${itag.id} ($e) -- playing it progressively")
            }
        }
        return ProgressiveMediaSource.Factory(progressiveData).createMediaSource(MediaItem.fromUri(Uri.parse(stream.content)))
    }
}
