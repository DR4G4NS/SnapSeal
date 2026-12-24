package org.snapseal.nativeapp

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

private val statePrefix = Regex("""^(?:window\.)?__APOLLO_STATE__\s*=\s*""")
private val stateId = Regex("""[A-Za-z0-9_/+=-]{1,160}""")

/** The initial page includes records for unrelated artists, lyrics, clips and
 * recommendations. Walk only references from the query for this exact permalink.
 * Never evaluate JavaScript or construct an audio URL from an ID.
 */
internal class PalcoState private constructor(
    private val store: JSONObject,
    private val artist: JSONObject,
    private val artistKey: String
) {
    val author = artist.text("name").musicText(120)

    private fun track(ref: JSONObject): JSONObject? {
        val data = store.entity(ref, "Music") ?: return null
        if (data.has("artist") && data.optJSONObject("artist")?.text("id") != artistKey) return null
        data.checkMusicAccess(MusicSite.PALCO)
        if (data.opt("downloadAllowed") != true) return null
        val slug = data.text("slug").takeIf { it.isNotBlank() } ?: return null
        val title = data.text("title").musicText().ifBlank { return null }
        val audio = data.opt("mp3File") as? String ?: return null
        return JSONObject().put("slug", slug).put("name", title).put("mp3", audio)
            .put("duration", data.palcoSeconds()).put("preview", data.optBoolean("preview") || data.optBoolean("isPreview"))
    }

    fun recording(link: MusicLink): JSONObject? {
        val ref = artist.bySlug("music", link.slug) ?: return null
        val song = store.entity(ref, "Music") ?: return null
        if (song.text("slug") != link.slug) return null
        return track(ref)
    }

    fun tracks(): List<JSONObject?>? {
        // Ignore the smaller hasClip list and alternate orders. Do not count a
        // total as loaded tracks when only a partial first page was published.
        val key = artist.keys().asSequence().filter { field ->
            val args = arguments(field, "musics") ?: return@filter false
            args.length() in 1..2 && args.optInt("first") in 1..2000 &&
                (args.length() == 1 || args.opt("sortBy") is String)
        }.singleOrNull() ?: return null
        val ref = artist.optJSONObject(key) ?: return null
        val id = ref.text("id")
        if (id != "$" + artistKey + "." + key || !ref.optBoolean("generated")) return null
        val list = store.optJSONObject(id) ?: return null
        list.checkMusicAccess(MusicSite.PALCO, collection = true)
        val edges = list.optJSONArray("edges") ?: return null
        val first = arguments(key, "musics")?.optInt("first") ?: return null
        if (edges.length() !in 1..first || list.optInt("total", edges.length()) < edges.length()) return null
        return List(edges.length()) { i ->
            val pointer = edges.optJSONObject(i) ?: return@List null
            val edgeKey = pointer.text("id")
            if (!pointer.optBoolean("generated") || !edgeKey.startsWith("$id.edges.")) return@List null
            val edge = store.optJSONObject(edgeKey) ?: return@List null
            val refSong = edge.optJSONObject("node") ?: return@List null
            val song = store.entity(refSong, "Music") ?: return@List null
            if (song.optJSONObject("artist")?.text("id") != artistKey) return@List null
            try {
                edge.checkMusicAccess(MusicSite.PALCO)
                track(refSong)
            } catch (_: ProtectedMedia) { null }
        }
    }

    companion object {
        fun matches(text: String) = statePrefix.containsMatchIn(text)

        private fun arguments(key: String, name: String): JSONObject? {
            if (key.length > 512 || !key.startsWith("$name(") || !key.endsWith(')')) return null
            val text = key.substring(name.length + 1, key.lastIndex)
            if (musicStructureEnd(text, 0) != text.length) return null
            return musicObject(text)
        }

        private fun JSONObject.bySlug(field: String, slug: String): JSONObject? {
            val key = keys().asSequence().filter {
                val args = arguments(it, field) ?: return@filter false
                args.length() == 1 && args.opt("slug") == slug
            }.singleOrNull() ?: return null
            return optJSONObject(key)
        }

        private fun JSONObject.entity(ref: JSONObject, type: String): JSONObject? {
            val key = ref.text("id")
            if (ref.optBoolean("generated") || !key.startsWith("$type:") ||
                !stateId.matches(key.substringAfter(':'))) return null
            val data = optJSONObject(key) ?: return null
            if (data.opt("__typename") != type || "$type:" + data.text("id") != key) return null
            return data
        }

        private fun decode(literal: String): JSONObject? {
            if (literal.length !in 2..3_800_000) return null
            val json = if (literal.startsWith('"')) {
                // One string literal only. JSONTokener alone also accepts a
                // trailing expression, so verify the closing quote ourselves.
                var i = 1
                while (i < literal.length && literal[i] != '"') {
                    if (literal[i] == '\\') i++
                    i++
                }
                if (i != literal.lastIndex) return null
                try { JSONTokener(literal).nextValue() as? String } catch (_: JSONException) { null }
            } else literal
            if (json == null || !json.startsWith('{') || musicStructureEnd(json, 0) != json.length) return null
            return try { JSONObject(json) } catch (_: JSONException) { null }
        }

        fun read(text: String, link: MusicLink): PalcoState? {
            val start = statePrefix.find(text)?.range?.last ?: return null
            if (link.site != MusicSite.PALCO) return null
            val store = decode(text.substring(start + 1).removeSuffix(";").trimEnd()) ?: return null
            val query = store.optJSONObject("ROOT_QUERY") ?: return null
            val ref = query.bySlug("artist", link.owner) ?: return null
            val artist = store.entity(ref, "Artist") ?: return null
            if (artist.opt("slug") != link.owner) return null
            artist.checkMusicAccess(link.site, collection = true)
            if (artist.has("status") && !artist.text("status").equals("active", true)) throw ProtectedMedia()
            return PalcoState(store, artist, ref.text("id"))
        }
    }
}
