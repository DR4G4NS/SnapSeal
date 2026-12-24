package org.snapseal.nativeapp

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Format as TrackFormat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.subrip.SubripParser
import java.io.IOException

private const val MAX_SRT_BYTES = 2 * 1024 * 1024

/** Media3's SubRip parser emits a line spanning an initial seek with its
 * original start time. The player may discard that earlier sample. Split
 * this interval at the requested position, preserving styled Cue objects
 * and keeping the earlier half for backward seeks. */
@OptIn(UnstableApi::class)
internal class PlayerSubrip : SubtitleParser {
    private val parser = SubripParser()

    override fun getCueReplacementBehavior() = parser.cueReplacementBehavior

    override fun parse(
        data: ByteArray, offset: Int, length: Int,
        outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>
    ) {
        if (length > MAX_SRT_BYTES) throw IOException("Subtítulos demasiado grandes.")
        val start = outputOptions.startTimeUs
        if (start <= 0L) return parser.parse(data, offset, length, outputOptions, output)
        val all = SubtitleParser.OutputOptions.cuesAfterThenRemainingCuesBefore(start)
        parser.parse(data, offset, length, all) { line ->
            when {
                line.startTimeUs >= start -> output.accept(line)
                line.endTimeUs > start -> {
                    output.accept(CuesWithTiming(line.cues, start, line.endTimeUs - start))
                    if (outputOptions.outputAllCues)
                        output.accept(CuesWithTiming(line.cues, line.startTimeUs, start - line.startTimeUs))
                }
                outputOptions.outputAllCues -> output.accept(line)
            }
        }
    }

    override fun reset() = parser.reset()
}

@OptIn(UnstableApi::class)
private class PlayerSubtitleParsers(
    private val timeline: CaptionTimeline,
    private val standard: SubtitleParser.Factory = DefaultSubtitleParserFactory()
) : SubtitleParser.Factory by standard {
    override fun create(format: TrackFormat): SubtitleParser {
        if (format.id?.contains(CAPTION_ID) != true) return standard.create(format)
        return when (format.sampleMimeType) {
            MimeTypes.APPLICATION_SUBRIP -> timeline.capture(PlayerSubrip())
            MimeTypes.TEXT_VTT -> timeline.capture(standard.create(format))
            else -> standard.create(format)
        }
    }
}

/** Cap the selected local document before the extractor allocates its
 * input, including content providers that cannot declare a size. */
@OptIn(UnstableApi::class)
internal class PlayerSubripSource(
    private val source: DataSource, private val selected: Uri
) : DataSource by source {
    private var budget = Long.MAX_VALUE

    override fun open(dataSpec: DataSpec): Long {
        val length = source.open(dataSpec)
        budget = if (dataSpec.uri == selected) MAX_SRT_BYTES - dataSpec.position else Long.MAX_VALUE
        if (budget < 0 || length > budget) throw IOException("Subtítulos demasiado grandes.")
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (budget == Long.MAX_VALUE) return source.read(buffer, offset, length)
        val count = source.read(buffer, offset, minOf(length, budget.toInt() + 1))
        if (count > budget) throw IOException("Subtítulos demasiado grandes.")
        if (count > 0) budget -= count
        return count
    }
}

@OptIn(UnstableApi::class)
internal fun DataSource.Factory.captionMediaSource(item: MediaItem, selected: PlayerCaption?): MediaSource {
    val srt = selected?.mime == MimeTypes.APPLICATION_SUBRIP && selected.uri.scheme == "content"
    if (selected == null || !srt && selected.mime != MimeTypes.TEXT_VTT)
        return DefaultMediaSourceFactory(this).createMediaSource(item)
    val factory = if (srt) DataSource.Factory { PlayerSubripSource(createDataSource(), selected.uri) } else this
    val timeline = CaptionTimeline()
    val source = DefaultMediaSourceFactory(factory).setSubtitleParserFactory(PlayerSubtitleParsers(timeline))
        .createMediaSource(item)
    return CaptionReplaySource(source, timeline)
}
