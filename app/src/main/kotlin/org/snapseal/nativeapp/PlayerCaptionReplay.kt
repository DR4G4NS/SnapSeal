package org.snapseal.nativeapp

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format as TrackFormat
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.extractor.text.CueEncoder
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser

/** A selected sidecar is parsed as a single document off the UI thread.
 * Keep only the bounded, complete timeline for the lifetime of this source.
 * Larger documents still use Media3's ordinary track selection. */
@OptIn(UnstableApi::class)
internal class CaptionTimeline {
    @Volatile var rows: List<CuesWithTiming>? = null
        private set

    fun capture(parser: SubtitleParser): SubtitleParser = object : SubtitleParser by parser {
        override fun reset() = parser.reset()

        override fun parse(
            data: ByteArray, offset: Int, length: Int,
            outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>
        ) {
            val fullDocument = outputOptions.startTimeUs == C.TIME_UNSET || outputOptions.outputAllCues
            if (!fullDocument || length > 2 * 1024 * 1024)
                return parser.parse(data, offset, length, outputOptions, output)
            val collected = ArrayList<CuesWithTiming>()
            var remainingCues = 40_000
            var complete = true
            parser.parse(data, offset, length, outputOptions) { line ->
                if (complete) {
                    remainingCues -= line.cues.size
                    complete = remainingCues >= 0 && collected.size < 20_000 &&
                        line.startTimeUs >= 0 && line.endTimeUs > line.startTimeUs
                    if (complete) collected.add(line) else collected.clear()
                }
                output.accept(line)
            }
            if (complete && collected.isNotEmpty()) rows = collected.sortedBy { it.startTimeUs }
        }
    }
}

/** Media3 can drop the single sample spanning the selection time when
 * enabling a previously disabled text renderer. Feed the same styled cues
 * starting at the current playback timestamp, including the rest of that
 * sample, without seeking or reloading the player's audio/video period. */
@OptIn(UnstableApi::class)
internal class CaptionReplaySource(
    source: MediaSource, private val timeline: CaptionTimeline
) : WrappingMediaSource(source) {
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        CaptionPeriod(super.createPeriod(id, allocator, startPositionUs), timeline)

    override fun releasePeriod(mediaPeriod: MediaPeriod) =
        super.releasePeriod((mediaPeriod as CaptionPeriod).original)

    private class CaptionPeriod(val original: MediaPeriod, val timeline: CaptionTimeline) : MediaPeriod by original {
        private var played = false
        private var replay: ReplayStream? = null

        override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
            original.prepare(object : MediaPeriod.Callback {
                override fun onPrepared(mediaPeriod: MediaPeriod) = callback.onPrepared(this@CaptionPeriod)
                override fun onContinueLoadingRequested(source: MediaPeriod) =
                    callback.onContinueLoadingRequested(this@CaptionPeriod)
            }, positionUs)
        }

        override fun selectTracks(
            selections: Array<out ExoTrackSelection?>, mayRetainStreamFlags: BooleanArray,
            streams: Array<SampleStream?>, streamResetFlags: BooleanArray, positionUs: Long
        ): Long {
            val index = selections.indexOfFirst { selection ->
                val format = selection?.selectedFormat
                format?.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES && format.id?.contains(CAPTION_ID) == true
            }
            val rows = timeline.rows
            val previous = replay
            val useReplay = played && rows != null && index >= 0 &&
                (streams[index] == null || streams[index] === previous)
            if (index >= 0) played = true
            if (!useReplay && previous == null)
                return original.selectTracks(selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs)

            // The wrapped period owns all original streams and must never see
            // one of ours. The renderer slot may now belong to embedded text.
            val forwarded = Array(selections.size) { if (useReplay && it == index) null else selections[it] }
            val retained = mayRetainStreamFlags.copyOf()
            val inner = Array(streams.size) { i ->
                if (previous != null && streams[i] === previous) {
                    retained[i] = false
                    null
                } else streams[i]
            }
            val start = original.selectTracks(forwarded, retained, inner, streamResetFlags, positionUs)
            replay = null
            if (useReplay) {
                val keep = previous != null && streams[index] === previous && mayRetainStreamFlags[index]
                replay = if (keep) previous else ReplayStream(checkNotNull(selections[index]).selectedFormat,
                    checkNotNull(rows), start)
                inner[index] = replay
                streamResetFlags[index] = !keep
            }
            inner.copyInto(streams)
            return start
        }

        override fun seekToUs(positionUs: Long): Long =
            original.seekToUs(positionUs).also { replay?.seek(it) }

        override fun readDiscontinuity(): Long =
            original.readDiscontinuity().also { if (it != C.TIME_UNSET) replay?.seek(it) }
    }

    private class ReplayStream(
        private val format: TrackFormat, private val rows: List<CuesWithTiming>, start: Long
    ) : SampleStream {
        private val encoder = CueEncoder()
        private var announced = false
        private var index = 0
        private var startUs = start

        init { seek(start) }

        fun seek(positionUs: Long) {
            index = 0
            startUs = positionUs
            skipData(positionUs)
        }

        override fun skipData(positionUs: Long): Int {
            val old = index
            while (index < rows.size && rows[index].endTimeUs <= positionUs) index++
            return index - old
        }

        override fun isReady() = true
        override fun maybeThrowError() = Unit

        override fun readData(holder: FormatHolder, buffer: DecoderInputBuffer, flags: Int): Int {
            if (!announced || flags and SampleStream.FLAG_REQUIRE_FORMAT != 0) {
                holder.format = format
                announced = true
                return C.RESULT_FORMAT_READ
            }
            skipData(startUs)
            val line = rows.getOrNull(index)
            if (line == null) {
                buffer.setFlags(C.BUFFER_FLAG_END_OF_STREAM)
                return C.RESULT_BUFFER_READ
            }
            buffer.timeUs = maxOf(startUs, line.startTimeUs)
            buffer.setFlags(C.BUFFER_FLAG_KEY_FRAME)
            if (flags and SampleStream.FLAG_OMIT_SAMPLE_DATA == 0) {
                val bytes = encoder.encode(line.cues, line.endTimeUs - buffer.timeUs)
                buffer.ensureSpaceForWrite(bytes.size)
                checkNotNull(buffer.data).put(bytes)
            }
            if (flags and SampleStream.FLAG_PEEK == 0) index++
            return C.RESULT_BUFFER_READ
        }
    }
}
