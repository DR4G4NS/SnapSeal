package org.snapseal.nativeapp

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** A selector saved in the queue must distinguish equal representation IDs in different
 * documents. The namespace contains no URL or query string. A single source keeps its
 * existing IDs so selections made by earlier versions remain usable. */
private fun String.hasManifestScope(): Boolean {
    if (length < 21 || !startsWith("ssm.") || this[20] != '.') return false
    for (i in 4 until 20) if (this[i] !in '0'..'9' && this[i] !in 'a'..'f') return false
    return true
}

internal fun manifestScope(id: String) = if (id.hasManifestScope()) id.substring(4, 20) else null
internal fun originalTrackId(id: String) = if (id.hasManifestScope()) id.substring(21) else id

/** All manifests advertised by the chosen item are peers. Start at most two at a
 * time. Keep the publisher's order and the limits of each parser. */
internal class NativeManifests(
    private val load: (suspend (Source) -> List<JSONObject>)? = null
) {
    private val names = listOf("User-Agent", "Referer", "Accept", "Origin", "Accept-Language")

    private data class Pending(val source: Source, val option: JSONObject, val space: String)
    private sealed interface Part {
        class File(val row: JSONObject) : Part
        class ListRef(val position: Int) : Part
    }

    private suspend fun read(
        request: Pending, inspectTimeline: Boolean = false, confirmMuxed: Boolean = false
    ): Result<List<JSONObject>> {
        currentCoroutineContext().ensureActive()
        return try {
            val source = request.source
            Result.success(when {
                load != null -> load.invoke(source)
                source.protocol == "dash" -> NativeDash.expand(source)
                else -> NativeHls.client.expand(source, inspectTimeline, confirmMuxed)
            })
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            if (error is NativeLimit || error is NativeHttpError &&
                error.status in setOf(401, 403, 429, 451)) throw error
            Result.failure(error)
        }
    }

    /** Only two readers. As soon as either finishes it can claim the next
     * playlist, independently of slow peers. Each slot has exactly one writer.
     * Do all naming, fallback and ordering after the readers have joined. */
    private suspend fun readAll(
        requests: List<Pending>, inspectTimeline: Boolean, confirmMuxed: Boolean
    ): List<Result<List<JSONObject>>> {
        if (requests.size == 1) return listOf(read(requests.single(), inspectTimeline, confirmMuxed))
        val cursor = AtomicInteger()
        val slots = arrayOfNulls<Result<List<JSONObject>>>(requests.size)
        coroutineScope {
            List(2) {
                async {
                    while (true) {
                        val next = cursor.getAndIncrement()
                        if (next >= requests.size) break
                        slots[next] = read(requests[next])
                    }
                }
            }.awaitAll()
        }
        return slots.map { checkNotNull(it) }
    }

    suspend fun expand(
        options: List<JSONObject>, inspectTimeline: Boolean = false,
        confirmMuxed: Boolean = false, restricted: Boolean = false
    ): List<JSONObject> {
        val order = ArrayList<Part>()
        val sources = mutableSetOf<Source>()
        val prefixes = mutableSetOf<String>()
        val requests = mutableListOf<Pending>()
        for (option in options) {
            val raw = publicAsset(option.text("url")) ?: continue
            val kind = option.text("protocol")
            if (option.text("has_drm").lowercase() !in setOf("", "false", "0") || kind == "https" || kind.isBlank()) {
                order.add(Part.File(option))
                continue
            }
            if (!kind.startsWith("m3u8") && kind != "dash") continue
            val properties = option.optJSONObject("http_headers")
            val headers = names.mapNotNull { name ->
                properties?.text(name)?.takeIf { it.isNotBlank() }?.let { name to it }
            }.toMap()
            val requestHeaders = if (restricted && youtubeRequest(raw))
                headers + ("YouTube-Restrict" to "Strict") else headers
            val source = Source(raw, requestHeaders, if (kind == "dash") "dash" else "m3u8_native")
            if (!sources.add(source)) continue
            if (requests.size >= 24) throw NativeLimit()
            val base = raw.substringBefore('?')
            var space = manifestId(source.protocol, base)
            var position = 0
            while (!prefixes.add(space)) space = manifestId(source.protocol, base, (++position).toString())
            order.add(Part.ListRef(requests.size))
            requests.add(Pending(source, option, space))
        }
        if (requests.isEmpty()) return order.map { (it as Part.File).row }
        val shared = requests.size > 1 || order.any { it is Part.File &&
            (it.row.text("vcodec") == "none" || it.row.text("acodec") == "none") }
        val outputs = mutableListOf<List<JSONObject>>()
        var failed: IOException? = null
        val responses = readAll(requests, inspectTimeline && order.size == 1, confirmMuxed && order.size == 1)
        currentCoroutineContext().ensureActive()
        for ((n, response) in responses.withIndex()) {
            val variants = response.getOrElse {
                if (failed == null) failed = it as IOException
                emptyList()
            }
            val request = requests[n]
            for (row in variants) {
                val id = row.text("format_id")
                if (shared && id.isNotEmpty()) row.put("format_id", "ssm.${request.space}.$id")
                if (row.optInt("height") <= 0 && row.text("vcodec") != "none" &&
                    request.option.optInt("height") in 1..32768 && variants.size == 1)
                    row.put("height", request.option.optInt("height"))
            }
            outputs += variants
        }
        val result = order.flatMap { part ->
            when (part) {
                is Part.File -> listOf(part.row)
                is Part.ListRef -> outputs[part.position]
            }
        }
        if (result.isEmpty()) failed?.let { throw it }
        return result
    }
}
