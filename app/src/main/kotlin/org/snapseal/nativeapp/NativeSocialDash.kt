package org.snapseal.nativeapp

import java.io.IOException
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/** Some public posts include a complete static MPD as a JSON string. There
 * is no manifest endpoint to fetch again during a download. Only independent
 * MP4 resources on the publication's own CDNs can outlive this document. */
internal fun SocialPost.inlineDash(xml: String, position: Int): List<JSONObject> {
    if (site != SocialSite.INSTAGRAM && site != SocialSite.FACEBOOK) return emptyList()
    if (xml.isBlank() || xml.length > 512_000 || "<MPD" !in xml) return emptyList()
    val tracks = try {
        NativeDash.parse(Source(url, emptyMap(), "dash"), xml, embedded = true)
    } catch (_: IOException) {
        return emptyList()
    }
    if (tracks.isEmpty() || tracks.size > 40) return emptyList()
    val program = manifestId("inline", site.tag, id, position.toString())
    val seen = mutableSetOf<String>()
    val rows = ArrayList<JSONObject>(tracks.size)
    var video = false
    var text: JSONArray? = null
    for (track in tracks) {
        val entry = track.format
        val raw = entry.text("url")
        val audio = entry.text("vcodec") == "none"
        if (entry.text("protocol") != "https" || asset(raw) != raw || !seen.add(raw)) return emptyList()
        val ext = URI(raw).path.orEmpty().substringAfterLast('.', "").lowercase()
        if (ext != "mp4" && ext != (if (audio) "m4a" else "m4v")) return emptyList()
        if (!audio) {
            video = true
            val list = entry.optJSONArray(MANIFEST_TEXT)
            entry.remove(MANIFEST_TEXT)
            if (list != null) {
                if (text == null) text = JSONArray(list.items().filter { item ->
                    val path = asset(item.text("url")) ?: return@filter false
                    URI(path).path.orEmpty().endsWith(".vtt", true)
                })
                if (text.length() > 0) entry.put(MANIFEST_TEXT, text)
            }
        }
        val selector = manifestId(entry.text("format_id"), audio.toString(), entry.text("language"))
        entry.put("format_id", "ssm.$program.social-${site.tag}-dash-$selector")
        rows.add(entry)
    }
    return if (video) rows else emptyList()
}
