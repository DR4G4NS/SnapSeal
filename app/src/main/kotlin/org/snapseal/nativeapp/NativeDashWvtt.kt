package org.snapseal.nativeapp

import java.nio.ByteBuffer
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

internal const val DASH_TEXT_LIMIT = 8_000_000

/** Decode a clear, single-track fragmented WebVTT or TTML presentation.
 * All sample offsets must resolve inside the immediately following mdat.
 * External indices, edit lists, composition shifts and protected tracks
 * are intentionally outside this reader's supported profile. */
internal class NativeDashWvtt(
    private var data: ByteArray, private val context: CoroutineContext, stpp: Boolean = false
) {
    private var bytes = ByteBuffer.wrap(data)
    private val ttml = if (stpp) NativeDashTtml(context) else null
    private var elements = 0
    private var samples = 0
    private var track = 0L
    private var scale = 0L
    private var duration = 0L
    private var size = 0L
    private var until = 0L
    private var config = "WEBVTT"
    private data class Body(val id: String, val settings: String, val text: String)
    private class Cue(val body: Body, val begin: Long, var end: Long)
    private val cues = ArrayList<Cue>()
    private var active = emptyMap<Body, Cue>()

    private inner class Box(val type: String, val start: Int, val body: Int, val end: Int) {
        val length get() = end - body
        fun children(skip: Int = 0) = boxes(body + skip, end)
        fun word(offset: Int): Int {
            if (offset < 0 || offset > length - 4) invalidDash()
            return bytes.getInt(body + offset)
        }
        fun uint(offset: Int) = word(offset).toLong() and 0xffff_ffffL
        fun wide(offset: Int): Long {
            if (offset < 0 || offset > length - 8) invalidDash()
            return bytes.getLong(body + offset).takeIf { it >= 0 } ?: invalidDash()
        }
        fun code(offset: Int): String {
            if (offset < 0 || offset > length - 4) invalidDash()
            return String(data, body + offset, 4, Charsets.ISO_8859_1)
        }
        fun text(multiline: Boolean = false): String {
            if (length > 65_536) throw NativeLimit()
            val value = String(data, body, length, Charsets.UTF_8).replace("\r\n", "\n").replace('\r', '\n')
            if ("-->" in value || value.any { it == '\uFFFD' || it.isISOControl() &&
                    it != '\t' && (!multiline || it != '\n') }) invalidDash()
            return value
        }
    }

    private fun boxes(from: Int, end: Int): List<Box> {
        if (from !in 0..end || end > data.size) invalidDash()
        val children = ArrayList<Box>()
        var pos = from
        while (pos < end) {
            if (++elements > 200_000) throw NativeLimit()
            if (elements % 256 == 0) context.ensureActive()
            if (end - pos < 8) invalidDash()
            val short = bytes.getInt(pos).toLong() and 0xffff_ffffL
            val type = String(data, pos + 4, 4, Charsets.ISO_8859_1)
            val header = if (short == 1L) 16 else 8
            if (end - pos < header) invalidDash()
            val length = when (short) {
                1L -> bytes.getLong(pos + 8)
                0L -> if (type == "mdat") (end - pos).toLong() else invalidDash()
                else -> short
            }
            if (length < header || length > end - pos) invalidDash()
            val child = Box(type, pos, pos + header, pos + length.toInt())
            when (type) {
                "pssh", "sinf", "schm", "tenc", "senc", "encs", "enct", "encv", "enca" -> throw ProtectedMedia()
                "sgpd", "sbgp" -> if (child.code(4) == "seig") throw ProtectedMedia()
                "saio", "saiz" -> {
                    if (child.word(0) and 1 != 0 && child.code(4) in setOf("cenc", "cbc1", "cens", "cbcs"))
                        throw ProtectedMedia()
                    invalidDash() // This reader never dereferences auxiliary sample data.
                }
                "subs" -> invalidDash()
            }
            children += child
            pos = child.end
        }
        return children
    }

    private fun List<Box>.one(type: String) = singleOrNull { it.type == type } ?: invalidDash()
    private fun List<Box>.optional(type: String): Box? = firstOrNull { it.type == type }?.let { one(type) }

    private fun Box.timedField() = when (word(0) ushr 24) {
        0 -> uint(12)
        1 -> uint(20)
        else -> invalidDash()
    }

    private fun initialize(movie: Box) {
        val root = movie.children()
        val entry = root.one("trak").children()
        if (entry.any { it.type == "edts" }) invalidDash()
        track = entry.one("tkhd").timedField()
        val media = entry.one("mdia").children()
        scale = media.one("mdhd").timedField()
        val handler = media.one("hdlr").code(8)
        if (track == 0L || scale !in 1..1_000_000_000L ||
            handler !in setOf("text", "subt", "sbtl") || ttml != null && handler != "subt") invalidDash()
        val table = media.one("minf").children().one("stbl").children().one("stsd")
        if (table.word(0) != 0 || table.word(4) != 1) invalidDash()
        val sample = table.children(8).singleOrNull() ?: invalidDash()
        if (sample.word(4) and 0xffff != 1) invalidDash()
        if (ttml != null) {
            // XMLSubtitleSampleEntry with one namespace, empty schema
            // location and no auxiliary resources (images, fonts, etc.).
            val descriptor = DASH_TTML_NS + "\u0000\u0000\u0000"
            if (sample.type != "stpp" || sample.length < 8 + descriptor.length ||
                String(data, sample.body + 8, descriptor.length, Charsets.UTF_8) != descriptor) invalidDash()
            if (sample.children(8 + descriptor.length).any { it.type != "btrt" }) invalidDash()
        } else if (sample.type != "wvtt") invalidDash()
        else sample.children(8).optional("vttC")?.let {
            val header = it.text(multiline = true).trimEnd()
            if (header.lineSequence().first().substringBefore(' ') != "WEBVTT") invalidDash()
            config = header
        }
        val defaults = root.one("mvex").children().one("trex")
        if (defaults.word(0) != 0 || defaults.uint(4) != track || defaults.uint(8) != 1L) invalidDash()
        duration = defaults.uint(12)
        size = defaults.uint(16)
    }

    private fun millis(ticks: Long) = (ticks * 1000 + scale / 2) / scale

    private fun fragment(movie: Box, payload: Box, interval: SubtitlePart?) {
        val parts = movie.children().one("traf").children()
        val info = parts.one("tfhd")
        val fields = info.word(0)
        if (fields and 0x02003b.inv() != 0 || info.uint(4) != track) invalidDash()
        var cursor = 8
        fun next() = info.uint(cursor).also { cursor += 4 }
        if (fields and 1 != 0) {
            if (info.wide(cursor) != movie.start.toLong()) invalidDash()
            cursor += 8
        }
        if (fields and 2 != 0 && next() != 1L) invalidDash()
        val defaultTime = if (fields and 8 != 0) next() else duration
        val defaultSize = if (fields and 16 != 0) next() else size
        if (fields and 32 != 0) next()
        if (cursor != info.length) invalidDash()
        val clock = parts.one("tfdt")
        val stamp = when (clock.word(0)) {
            0 -> clock.uint(4)
            0x0100_0000 -> clock.wide(4)
            else -> invalidDash()
        }
        if (stamp < until || stamp > scale * 604_800L) invalidDash()
        if (interval != null && millis(stamp) !in interval.startMs until interval.endMs) invalidDash()
        until = stamp
        var at = payload.body
        for (run in parts.filter { it.type == "trun" }) {
            val flags = run.word(0)
            if (flags and 0x0100_0f05.inv() != 0) invalidDash()
            val count = run.uint(4)
            if (count == 0L || count > 100_000 - samples) throw NativeLimit()
            samples += count.toInt()
            var offset = 8
            fun field() = run.uint(offset).also { offset += 4 }
            if (flags and 1 != 0 && field() != (at - movie.start).toLong()) invalidDash()
            if (flags and 4 != 0) field()
            repeat(count.toInt()) {
                context.ensureActive()
                val ticks = if (flags and 0x100 != 0) field() else defaultTime
                val length = if (flags and 0x200 != 0) field() else defaultSize
                if (flags and 0x400 != 0) field()
                if (flags and 0x800 != 0 && field() != 0L) invalidDash()
                if (ticks == 0L || until + ticks > scale * 604_800L ||
                    length < 8 || length > payload.end - at) invalidDash()
                if (ttml == null) sample(at, at + length.toInt(), until + ticks)
                else {
                    if (length > DASH_TTML_LIMIT) throw NativeLimit()
                    val xml = String(data, at, length.toInt(), Charsets.UTF_8)
                    ttml.append(xml, millis(until), millis(until + ticks))
                }
                until += ticks
                at += length.toInt()
            }
            if (offset != run.length) invalidDash()
        }
        if (at != payload.end || stamp == until || interval != null && millis(until) > interval.endMs) invalidDash()
    }

    private fun sample(start: Int, end: Int, next: Long) {
        val entries = boxes(start, end)
        if (entries.singleOrNull()?.type == "vtte") {
            if (entries.first().length != 0) invalidDash()
            active = emptyMap()
            return
        }
        val current = mutableMapOf<Body, Cue>()
        for (item in entries) {
            if (item.type != "vttc") invalidDash()
            val parts = item.children()
            val id = parts.optional("iden")?.text().orEmpty()
            val settings = parts.optional("sttg")?.text().orEmpty()
            val payload = parts.one("payl").text(multiline = true).trimEnd('\n')
            if (payload.isBlank() || payload.lineSequence().any { it.isBlank() }) invalidDash()
            val body = Body(id, settings, payload)
            // The encoder repeats active cues when another line starts or
            // a fragment ends. Only identical, adjacent intervals can join.
            val prior = active[body]
            val cue = if (prior != null && prior.end == until) prior.apply { this.end = next } else {
                if (cues.size >= 100_000) throw NativeLimit()
                Cue(body, until, next).also { cues += it }
            }
            if (current.put(body, cue) != null) invalidDash()
        }
        active = current
    }

    private fun initialization(): List<Box> {
        context.ensureActive()
        if (data.size > DASH_TEXT_LIMIT) throw NativeLimit()
        val root = boxes(0, data.size)
        val movie = root.one("moov")
        initialize(movie)
        if (root.any { (it.type == "moof" || it.type == "mdat") && it.start < movie.end }) invalidDash()
        return root
    }

    private fun media(root: List<Box>, interval: SubtitlePart?) {
        val before = samples
        var pending: Box? = null
        for (box in root) when (box.type) {
            "moof" -> {
                if (pending != null) invalidDash()
                pending = box
            }
            "mdat" -> {
                fragment(pending ?: invalidDash(), box, interval)
                pending = null
            }
        }
        if (pending != null || samples == before) invalidDash()
    }

    fun decode(): String {
        media(initialization(), null)
        return render()
    }

    suspend fun fragments(parts: List<SubtitlePart>, read: suspend (String, Int) -> ByteArray): String {
        if (parts.size !in 1..1000) invalidDash()
        if (initialization().any { it.type == "moof" || it.type == "mdat" }) invalidDash()
        var remaining = DASH_TEXT_LIMIT - data.size
        var edge = 0L
        for (part in parts) {
            context.ensureActive()
            if (part.startMs < edge || part.endMs <= part.startMs || part.endMs > 604_800_000L) invalidDash()
            if (remaining <= 0) throw NativeLimit()
            data = read(part.url, remaining)
            context.ensureActive()
            remaining -= data.size
            if (remaining < 0) throw NativeLimit()
            bytes = ByteBuffer.wrap(data)
            val root = boxes(0, data.size)
            if (root.any { it.type == "moov" || it.type == "ftyp" }) invalidDash()
            media(root, part)
            edge = part.endMs
        }
        return render()
    }

    private fun render(): String {
        ttml?.let { return it.render() }
        if (cues.isEmpty()) invalidDash()
        val text = buildString {
            append(config).append("\n\n")
            for (cue in cues) {
                context.ensureActive()
                val from = millis(cue.begin)
                val to = millis(cue.end)
                if (to <= from) invalidDash()
                if (cue.body.id.isNotEmpty()) append(cue.body.id).append('\n')
                append(NativeHlsText.stamp(from)).append(" --> ").append(NativeHlsText.stamp(to))
                if (cue.body.settings.isNotEmpty()) append(' ').append(cue.body.settings)
                append('\n').append(cue.body.text).append("\n\n")
                if (length > DASH_TEXT_LIMIT) throw NativeLimit()
            }
        }
        if (text.toByteArray().size > DASH_TEXT_LIMIT) throw NativeLimit()
        return text
    }
}
