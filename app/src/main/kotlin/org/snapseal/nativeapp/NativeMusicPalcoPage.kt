package org.snapseal.nativeapp

import java.net.URI
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject

private val palcoBarrier = Regex(
    """(?i)^(?:access denied|just a moment|security check|captcha|verificação (?:de idade|de segurança)|acesso negado|login|faça login|iniciar sessão|entrar para continuar)(?:$|[ ·|:…-])"""
)

internal fun MusicDocument.checkPalcoPage() {
    if (html.selectFirst("form[action*=challenge],form[action*=captcha],#challenge-form") != null ||
        palcoBarrier.containsMatchIn(html.title().trim()) ||
        html.select("h1").any { palcoBarrier.containsMatchIn(it.text().trim()) }) throw ProtectedMedia()
}

private fun palcoObjects(raw: Any?): List<JSONObject> = when (raw) {
    is JSONObject -> listOf(raw)
    is JSONArray -> (0 until minOf(raw.length(), 96)).mapNotNull { raw.optJSONObject(it) }
    else -> emptyList()
}

/** Resolve only an explicitly associated graph node. Related songs are not fallbacks. */
internal fun MusicDocument.palcoSubjects(raw: String, vararg kinds: String): Sequence<JSONObject> = sequence {
    val root = socialJson(raw)
    val nodes = palcoObjects(root) + palcoObjects((root as? JSONObject)?.opt("@graph"))
    for (row in nodes) {
        val item = row.optJSONObject("mainEntity") ?: row
        if (item.text("@type").substringAfterLast('/') !in kinds) continue
        val references = (if (item === row) listOf(row) else listOf(row, item)).flatMap {
            listOfNotNull(it.opt("url") as? String, it.opt("@id") as? String)
        }.filterNot { it.startsWith('#') }
        if (references.isEmpty() || references.any { !link.matches(it) }) continue
        val by = item.optJSONObject("byArtist")
        if (by != null && by.text("url").isNotBlank()) {
            val artist = link.resolve(by.text("url"))
            if (artist?.site != MusicSite.PALCO || !artist.collection || artist.owner != link.owner) continue
        }
        row.checkMusicAccess(link.site, link.collection)
        if (row !== item) item.checkMusicAccess(link.site, link.collection)
        by?.checkMusicAccess(link.site, collection = true)
        yield(item)
    }
}

internal fun JSONObject.palcoSeconds(): Int {
    val seconds = optInt("duracao").takeIf { it > 0 } ?: optInt("duration")
    if (seconds in 1..86_400) return seconds
    val raw = text("duration")
    if (raw.length !in 2..32 || !raw.startsWith("PT")) return 0
    return runCatching { Duration.parse(raw).seconds }.getOrNull()?.takeIf { it in 1..86_400 }?.toInt() ?: 0
}

internal data class PalcoAudio(val url: String, val extension: String, val preview: Boolean)

internal fun MusicLink.palcoAudio(raw: String, preview: Boolean = false): PalcoAudio? {
    if (raw.length !in 1..8192 || '#' in raw) return null
    val absolute = when {
        raw.startsWith("//") -> "https:" + raw
        raw.startsWith('/') -> "https://" + URI(url).host + raw
        else -> raw
    }
    val source = MusicSite.PALCO.asset(absolute) ?: return null
    val address = URI(source)
    if (address.rawPath != address.normalize().rawPath) return null
    val path = address.path.lowercase()
    val extension = path.substringAfterLast('.')
    if (extension != "mp3" && extension != "m3u8") return null
    return PalcoAudio(source, extension, preview || "/preview/" in path || "/previa/" in path)
}

/** Prefer a unique published MP3 to the HLS representation of the same recording.
 * Keep the address byte-for-byte and let the normal verifying reader inspect the file. */
internal fun MusicLink.palcoAudio(item: JSONObject): PalcoAudio? {
    val candidates = mutableListOf<PalcoAudio>()
    fun inspect(data: JSONObject) {
        data.checkMusicAccess(site)
        val preview = item.optBoolean("preview") || data.optBoolean("preview") || data.optBoolean("isPreview")
        for (field in listOf("mp3", "contentUrl", "hls")) {
            val value = data.opt(field) as? String ?: continue
            palcoAudio(value, preview)?.let(candidates::add)
        }
    }
    inspect(item)
    for (field in listOf("audio", "encoding", "associatedMedia")) {
        for (media in palcoObjects(item.opt(field))) {
            val type = media.text("@type").substringAfterLast('/')
            if (type != "AudioObject" && !(field == "audio" && type.isBlank())) continue
            val reference = media.opt("url") as? String
            if (reference != null && reference != media.text("contentUrl") && !matches(reference)) continue
            inspect(media)
        }
    }
    val preferred = candidates.filter { it.extension == "mp3" }.ifEmpty { candidates }
    val unique = preferred.distinctBy { it.url }.singleOrNull() ?: return null
    return unique.copy(preview = preferred.any { it.preview })
}
