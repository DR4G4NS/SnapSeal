package org.snapseal.nativeapp

import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

private val musicBarrier = Regex(
    """(?i)^(?:access denied|captcha|just a moment|security check|sign ?in|log ?in|inici[ao]r? sesión|verifica tu edad|verify your age|acesso negado|faça login|conteúdo indisponível|content unavailable)(?:$|[ ·|:…-])"""
)
internal val musicDenied = Regex(
    """(?i)["'](?:(?:downloadDisabled|disableDownload|isPrivate|isProtected|isEncrypted|hasDrm|requiresLogin|loginRequired|paywall|subscriptionRequired|ageRestricted)["']\s*:\s*["']?(?:true|1)|(?:isAccessibleForFree|canDownload|allowDownload|downloadEnabled|canPlay)["']\s*:\s*["']?(?:false|0))\b"""
)
private val musicWhitespace = Regex("""[\p{Cc}\p{Cf}\s]+""")
internal fun String.musicLabel() = replace(musicWhitespace, " ").trim().take(180)
internal fun artistLabel(item: Any?): String = when (item) {
    is String -> item
    is JSONObject -> item.optString("name")
    is JSONArray -> (0 until minOf(item.length(), 5)).mapNotNull {
        val value = item.opt(it)
        if (value is JSONObject || value is String) artistLabel(value).takeIf(String::isNotBlank) else null
    }.joinToString(", ")
    else -> ""
}.musicLabel()

private enum class RecordingOwner { SAME, DIFFERENT, CONFLICT }

/** A local fragment names a node, never the song. Only an identified
 * WebPage can pass its identity to a recording with no URL of its own. */
private fun OpenMusicLink.recordingOwner(item: JSONObject, parent: JSONObject?): RecordingOwner {
    var same = false
    var different = false
    fun reference(value: Any?) {
        if (value == null || value == JSONObject.NULL) return
        val text = (value as? String)?.trim()
        if (text != null && text.startsWith('#')) return
        if (text != null && identifies(declaredLink(text.substringBefore('#')))) same = true
        else different = true
    }
    fun node(record: JSONObject) {
        reference(record.opt("url"))
        reference(record.opt("@id"))
        val page = record.opt("mainEntityOfPage")
        if (page is JSONObject) {
            reference(page.opt("url"))
            reference(page.opt("@id"))
        } else reference(page)
    }
    if (parent != null && parent.has("@type") && !parent.schemaType("WebPage")) return RecordingOwner.DIFFERENT
    node(item)
    if (parent != null && (same || parent.schemaType("WebPage"))) node(parent)
    return when {
        !same -> RecordingOwner.DIFFERENT
        different -> RecordingOwner.CONFLICT
        else -> RecordingOwner.SAME
    }
}

private data class CardRecording(val item: JSONObject?, val conflict: Boolean)

private fun OpenMusicLink.recording(doc: Document, strict: Boolean): CardRecording {
    var chosen: JSONObject? = null
    var conflict = false
    val scripts = doc.select("script[type=application/ld+json]")
    if (strict && scripts.size > 12) throw NativeLimit()
    for (script in scripts.take(12)) {
        val raw = script.data().trim()
        val root = socialJson(raw)
        // Still honor a restriction in an excluded or partial declaration.
        val eligible = !strict || !script.hasAttr("src") && script.ownMusicElement() &&
            musicStructureEnd(raw, 0) == raw.length
        val group = if (root is JSONObject) root.optJSONArray("@graph") else root as? JSONArray
        if (strict && group != null && group.length() > 80) throw NativeLimit()
        val rows = listOfNotNull(root as? JSONObject) + group.items()
        for (row in rows.take(if (strict) 81 else 80)) {
            socialGuard(row)
            val item = row.optJSONObject("mainEntity") ?: row
            if (item !== row) socialGuard(item)
            if (!single || !eligible) continue
            if (strict) {
                if (!item.schemaType("MusicRecording")) continue
                when (recordingOwner(item, row.takeUnless { it === item })) {
                    RecordingOwner.DIFFERENT -> continue
                    RecordingOwner.CONFLICT -> conflict = true
                    RecordingOwner.SAME -> Unit
                }
                musicAccess(row)
                if (item !== row) musicAccess(item)
            } else if (item.optString("@type") != "MusicRecording" ||
                !identifies(NativeOpenMusic.link(item.optString("url")))) continue
            if (chosen == null) chosen = item
            else if (!strict || !sameMusicDeclaration(chosen, item)) conflict = true
        }
    }
    return CardRecording(chosen.takeUnless { conflict }, strict && conflict)
}

internal fun openMusicPage(origin: OpenMusicLink, html: String): OpenMusicPage? {
    if (origin.short || html.length !in 1..4_000_000 || '<' !in html) return null
    val doc = Jsoup.parse(html, origin.url)
    if (doc.select("input[type=password],form[action*=captcha],form[action*=checkpoint]," +
            "[itemprop=isAccessibleForFree][content=false],[data-paywall=true],[data-login-required=true]," +
            "[data-age-gate=true],[controlslist*=nodownload],audio[data-drm],video[data-drm]").isNotEmpty() ||
        musicBarrier.containsMatchIn(doc.title().trim()) ||
        doc.select("h1").any { musicBarrier.containsMatchIn(it.text().trim()) } ||
        !origin.collection && musicDenied.containsMatchIn(html)) throw ProtectedMedia()
    val strict = origin.single &&
        (origin.service == OpenMusicService.SHAZAM || origin.service == OpenMusicService.DEEZER)
    val metadata = doc.select("meta[content]")
    fun values(key: String) = metadata.asSequence().filter {
        (it.attr("property").equals(key, true) || it.attr("name").equals(key, true)) &&
            (!strict || key == "og:url" || it.parent()?.normalName() == "head" && it.ownMusicElement())
    }.map { it.attr("content").trim() }.filter { it.isNotBlank() }
    fun meta(key: String) = values(key).firstOrNull().orEmpty()
    // If the CDN returns another song, a promotion or a home page, do not display its metadata.
    val declared = doc.select("link[rel=canonical][href]").map { it.absUrl("href") } +
        values("og:url").toList()
    if (declared.any { !origin.identifies(NativeOpenMusic.link(it)) }) return null
    if (origin.service == OpenMusicService.ANGHAMI && origin.kind == "episode") {
        val episode = origin.episode(doc, canonical = declared.isNotEmpty()) ?: return null
        return anghamiPage(origin, doc, ::meta, episode)?.takeUnless { musicBarrier.containsMatchIn(it.title) }
    }
    if (declared.isEmpty()) return null
    if (origin.collection)
        return openMusicCollection(origin, doc, html, ::meta)?.takeUnless { musicBarrier.containsMatchIn(it.title) }
    if (origin.service == OpenMusicService.ANGHAMI)
        return anghamiPage(origin, doc, ::meta)?.takeUnless { musicBarrier.containsMatchIn(it.title) }
    val selection = origin.recording(doc, strict)
    val recording = selection.item
    val title = recording?.optString("name").orEmpty().ifBlank { meta("og:title") }
        .ifBlank { meta("twitter:title") }.musicLabel()
    if (title.isBlank() || musicBarrier.containsMatchIn(title)) return null
    val artist = when {
        !origin.single -> ""
        recording != null && (!strict || recording.has("byArtist")) -> artistLabel(recording.opt("byArtist"))
        origin.service == OpenMusicService.DEEZER -> meta("twitter:description")
            .takeIf { it.length <= 100 && " - " !in it }.orEmpty()
        origin.service == OpenMusicService.SPOTIFY -> meta("og:description").substringBefore(" · ", "")
        else -> ""
    }.musicLabel()
    val seconds = if (!origin.single) 0 else (meta("music:duration").toIntOrNull()?.toLong()
        ?: runCatching { Duration.parse(recording?.optString("duration")).seconds }.getOrNull())
        ?.takeIf { it in 1..86_400 }?.toInt() ?: 0
    val widget = values("twitter:player").mapNotNull { NativeOpenMusic.officialPlayer(origin, it) }
        .distinct().singleOrNull()
    val preview = when {
        !origin.single || origin.service == OpenMusicService.TIDAL || selection.conflict -> null
        meta("og:type") != "music.song" && recording == null -> null
        origin.service == OpenMusicService.SHAZAM -> if (recording == null || artist.isBlank()) null
            else shazamPreview(doc, origin, title, artist)
        origin.service == OpenMusicService.DEEZER && values("music:preview_url:url").any() -> {
            // The ordinary og:audio may be this track's web page. Only use
            // one explicit MP3 preview for the same canonical recording.
            val mp3 = values("music:preview_url:url").distinct().singleOrNull()
            val mime = values("music:preview_url:type").map { it.lowercase() }.distinct().singleOrNull()
            val audio = values("og:audio:secure_url") + values("og:audio") + values("og:audio:url")
            mp3?.takeIf { url ->
                mime in setOf("audio/mp3", "audio/mpeg") && NativeOpenMusic.previewAllowed(origin, url) &&
                    audio.all { it == url || origin.identifies(NativeOpenMusic.link(it)) }
            }
        }
        else -> (values("og:audio:secure_url") + values("og:audio") + values("og:audio:url"))
            .filter { NativeOpenMusic.previewAllowed(origin, it) }.distinct().singleOrNull()
    }
    return OpenMusicPage(origin, title, artist, seconds, widget, preview)
}

private val shazamLine = Regex("""[0-9a-fA-F]{1,16}""")
private val shazamTypes = setOf("", "text/javascript", "application/javascript", "application/json", "module")

/** Read only literal JSON. An unrelated recommendation must never supply a song sample. */
private fun shazamPreview(doc: Document, origin: OpenMusicLink, title: String, artist: String): String? {
    val candidates = mutableSetOf<String>()
    fun inspect(root: Any?) {
        socialGuard(root as? JSONObject)
        socialFind(root) { item ->
            val stream = item.optJSONObject("streaming") ?: return@socialFind false
            if (item.optString("title").musicLabel() != title) return@socialFind false
            val performers = listOf("artist", "artistName", "artists", "subtitle")
                .map { artistLabel(item.opt(it)) }.filter { it.isNotBlank() }
            if (performers.isEmpty()) {
                // A share label may fill a missing artist. It cannot override a different performer.
                val subject = item.optJSONObject("share")?.optString("subject").orEmpty().musicLabel()
                val labels = listOf("$title - $artist", "$artist - $title", "$title by $artist",
                    "$title de $artist", "$title por $artist", "$title — $artist")
                if (labels.none { it.equals(subject, true) }) return@socialFind false
            } else if (performers.any { !it.equals(artist, true) }) return@socialFind false
            val id = item.optString(if (origin.kind == "track") "id" else "songId")
            if (id.isNotBlank() && id != origin.id) return@socialFind false
            musicAccess(item)
            musicAccess(stream)
            val value = stream.optString("preview")
            if (NativeOpenMusic.previewAllowed(origin, value)) candidates += value
            false
        }
    }
    val scripts = doc.select("script:not([src])").asSequence()
        .filter { it.attr("type").substringBefore(';').trim().lowercase() in shazamTypes && it.ownMusicElement() }
        .map { it.data().trim() }.filter { it.length <= 320_000 && "streaming" in it && "preview" in it }
    for ((index, script) in scripts.withIndex()) {
        if (index >= 10) return null
        if (script.startsWith("{") || script.startsWith("[")) inspect(socialJson(script, exact = true))
        else if (script.startsWith("self.__next_f.push([")) {
            val call = script.removeSuffix(";").trimEnd()
            if (!call.endsWith(')')) continue
            val array = socialJson(call.dropLast(1).trimEnd(), call.indexOf('['), exact = true) as? JSONArray ?: continue
            if (array.length() != 2 || array.optInt(0) != 1 || array.opt(1) !is String) continue
            for ((number, line) in array.optString(1).lineSequence().withIndex()) {
                if (number >= 120) return null
                if ("streaming" !in line || !shazamLine.matches(line.substringBefore(':'))) continue
                inspect(socialJson(line.substringAfter(':', "").trim(), exact = true))
            }
        }
    }
    return candidates.singleOrNull()
}
