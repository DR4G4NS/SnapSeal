package org.snapseal.nativeapp

import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Element

/** The parent element owns its tracks. Never use a neighbouring video's
 * resolution, audio or text even if the page gives both players the same name. */
internal class HtmlPlayer(
    val audio: Boolean, val label: String, val poster: String, val captions: List<Subtitle>
)

internal class HtmlSource(val player: HtmlPlayer, val mime: String, val height: Int) {
    fun protocol(link: String): String {
        val path = URI(link).path.orEmpty().lowercase()
        return when {
            path.endsWith(".m3u8") || mime in setOf("application/vnd.apple.mpegurl",
                "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl") -> "m3u8_native"
            path.endsWith(".mpd") || mime == "application/dash+xml" -> "dash"
            else -> "https"
        }
    }
}

private val trackLanguage = Regex("""[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8}){0,3}""")

internal fun htmlMediaType(type: String) = type.isEmpty() || type.startsWith("audio/") ||
    type.startsWith("video/") || type in setOf("application/vnd.apple.mpegurl", "application/x-mpegurl",
        "application/dash+xml")

internal fun htmlCaption(kind: String, lang: String, url: String, type: String, label: String): Subtitle? {
    if (kind.lowercase() !in setOf("", "subtitles", "captions")) return null
    val code = lang.trim().replace('_', '-')
    if (code.length > 32 || !trackLanguage.matches(code)) return null
    val link = screenAsset(url) ?: return null
    val uri = URI(link)
    if (uri.rawFragment != null || !uri.path.endsWith(".vtt", true) ||
        type.substringBefore(';').trim().lowercase() !in setOf("", "text/vtt")) return null
    val name = socialText(label).take(80).ifBlank { Metadata.languageName(code) }
    return Subtitle(code, name, link)
}

internal fun Element.htmlPlayer(access: PageAccess): HtmlPlayer {
    val audio = normalName() == "audio"
    val cover = if (audio) "" else screenAsset(absUrl("poster")).orEmpty()
    val label = socialText(attr("aria-label").ifBlank { attr("title") }).take(200)
    val captions = if (audio) emptyList() else children().asSequence().filter {
        it.normalName() == "track"
    }.take(32).mapNotNull { tag ->
        if (!access.belongs(tag) || hiddenMediaElement(tag) || tag.closest("[inert]") != null)
            return@mapNotNull null
        htmlCaption(tag.attr("kind"), tag.attr("srclang"), tag.absUrl("src"), tag.attr("type"), tag.attr("label"))
    }.distinctBy { it.language.lowercase() }.toList()
    return HtmlPlayer(audio, label, cover, captions)
}

private val expiryPair = Regex("""(?i)(?:exp|expires?|expiry)=\d{10}(?:\d{3})?""")

/** Include the complete set of public source identities in the route. Only
 * explicit expiry timestamps can rotate. Reordering leaves the key unchanged.
 * No URL, filename, caption text or query is serialized in the selector. */
private fun PageSource.streamKey(): String {
    return manifestId(publicIdentity(),
        html?.height.toString(), html?.protocol(url).orEmpty())
}

private class HtmlGroup(val owner: HtmlPlayer, val files: List<PageSource>) {
    val key = "native-html-" + manifestId(owner.audio.toString(),
        files.map { it.streamKey() }.sorted().joinToString("|"))

    fun metadata(page: String, formats: List<JSONObject>): JSONObject {
        val initial = files.first()
        val subtitles = JSONObject()
        for (track in owner.captions) subtitles.put(track.language, JSONArray().put(
            JSONObject().put("ext", "vtt").put("url", track.url).put("name", track.label)))
        return JSONObject().put("id", key).put("extractor", "NativeHtml")
            .put("title", owner.label.ifBlank { initial.title }).put("webpage_url", page)
            .put("uploader", initial.author).put("thumbnail", owner.poster.ifBlank { initial.image })
            .put("subtitles", subtitles).put("formats", JSONArray(formats))
    }
}

private fun PageSource.publicIdentity(): String {
    val query = url.substringAfter('?', "").split('&').filterNot { expiryPair.matches(it) }.joinToString("&")
    return url.substringBefore('?') + if (query.isBlank()) "" else "?$query"
}

private class CheckedHtmlSource(val row: JSONObject, val probe: NativeProbe? = null)

/** Files use the same bounded signature and size check as an explicit direct
 * link. The native manifest readers handle HLS and DASH. No text track is
 * fetched before the user chooses it. */
internal class NativeHtml(
    private val probe: suspend (Source, String) -> NativeProbe = { source, hint -> NativeFile().probe(source, hint) }
) {
    private suspend fun read(file: PageSource): CheckedHtmlSource {
        val meta = checkNotNull(file.html)
        val protocol = meta.protocol(file.url)
        val row = JSONObject().put("url", file.url).put("protocol", protocol)
            .put("format_id", "native-html-" + file.streamKey()).put("height", meta.height)
        if (protocol != "https") return CheckedHtmlSource(row.put("ext", "mp4"))
        val hint = when (meta.mime) {
            "audio/mp4" -> "m4a"
            "audio/webm" -> "weba"
            "video/ogg" -> "ogv"
            else -> ""
        }
        val checked = probe(Source(file.url, emptyMap(), protocol), hint)
        if (checked.kind.audio) row.put("vcodec", "none")
        row.put("ext", checked.kind.ext).put("filesize", checked.length)
        return CheckedHtmlSource(row, checked)
    }

    private suspend fun inspect(files: List<PageSource>): Map<String, CheckedHtmlSource> = coroutineScope {
        val cursor = AtomicInteger()
        val slots = arrayOfNulls<Result<CheckedHtmlSource>>(files.size)
        // At most two outstanding range requests. On refusal the sibling
        // is cancelled. A missing optional rendition may be left out.
        List(minOf(files.size, 2)) {
            async {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val slot = cursor.getAndIncrement()
                    if (slot >= files.size) break
                    slots[slot] = try {
                        Result.success(read(files[slot]))
                    } catch (e: IOException) {
                        if (e is NativeLimit || e is NativeHttpError && e.refused) throw e
                        Result.failure(e)
                    } catch (e: IllegalStateException) {
                        if (e.message != MediaDefect.PAGE.message) throw e
                        Result.failure(e)
                    }
                }
            }
        }.awaitAll()
        val valid = buildMap {
            for ((i, f) in files.withIndex()) slots[i]?.getOrNull()?.let { put(f.url, it) }
        }
        if (valid.isEmpty()) slots.firstOrNull()?.getOrThrow()
        valid
    }

    suspend fun resolve(
        resolver: NativeResolver, page: String, pages: List<PageSource>, key: String, index: Int
    ): Media? {
        if (index !in 0..16) return null
        val groups = pages.asSequence().take(16).filter {
            it.html != null && '#' !in it.url && screenAsset(it.publicIdentity()) != null
        }.groupBy { checkNotNull(it.html).player }.map { (owner, files) ->
            HtmlGroup(owner, files.distinctBy { it.streamKey() })
        }.distinctBy { it.key }
        if (groups.isEmpty()) return null

        // A refreshed selection follows its identity even if the author has
        // placed a different video where the first one used to be.
        val chosen = when {
            key.isNotBlank() -> listOf(groups.singleOrNull { it.key == key } ?: return null)
            index > 0 -> listOf(groups.getOrNull(index - 1) ?: return null)
            else -> groups
        }
        val checked = inspect(chosen.flatMap { it.files })
        val entries = linkedMapOf<Int, JSONObject>()
        for ((n, group) in chosen.withIndex()) {
            val formats = group.files.mapNotNull { checked[it.url]?.row }
            if (formats.isEmpty()) continue
            entries[if (index > 0) index else n + 1] = group.metadata(page, formats)
        }
        val doc = if (index == 0 && chosen.size == 1) entries.values.singleOrNull()
        else embedAlbum(page, pages.first().title, maxOf(groups.size, index), entries)
        val media = resolver.normalize(page, doc ?: return null, "native-html", index) ?: return null
        fun attach(value: Media): Media = value.copy(
            nativeStreams = value.nativeStreams.mapValues { (_, track) ->
                val sample = checked[track.source.url]?.probe
                if (sample == null) track else track.copy(rangeTag = sample.rangeTag, declaredLength = false)
            },
            parts = value.parts.map(::attach)
        )
        return attach(media)
    }
}
