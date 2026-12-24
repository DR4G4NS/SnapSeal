package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeMusicPalcoStateTest {
    private val home = "https://www.palcomp3.com.br/orquestra/"
    private val song = home + "noite/"
    private val mp3 = "https://palcocdn.akamaized.net/som/noite.mp3"
    private val owner = "Artist:b3Jx=="
    private val key = """music({"slug":"noite"})"""
    private val group = """musics({"first":30,"sortBy":"PLAYS"})"""
    private val lookup = "$" + owner + "." + group
    private fun ref(id: String, generated: Boolean = false) =
        JSONObject().put("type", "id").put("id", id).put("generated", generated)
    private fun track(id: Int, slug: String) = JSONObject().put("__typename", "Music")
        .put("id", id.toString()).put("slug", slug).put("title", slug.uppercase())
        .put("downloadAllowed", true).put("artist", ref(owner)).put("duration", 202)
        .put("mp3File", "https://palcocdn.akamaized.net/som/$slug.mp3")

    private fun data(): JSONObject {
        val singer = JSONObject().put("__typename", "Artist").put("id", owner.substringAfter(':'))
            .put("slug", "orquestra").put("name", "Orquestra").put("status", "ACTIVE")
            .put(key, ref("Music:2")).put(group, ref(lookup, true))
            .put("""musics({"first":3,"hasClip":true})""", ref("unrelated", true))
        val result = JSONObject().put("Music:1", track(1, "dia")).put(owner, singer)
            .put("Music:2", track(2, "noite")).put("Music:3", track(3, "sol"))
            .put("ROOT_QUERY", JSONObject().put("""artist({"slug":"orquestra"})""", ref(owner)))
        val edges = JSONArray()
        for ((index, id) in listOf(3, 1, 2).withIndex()) {
            val edge = "$lookup.edges.$index"
            edges.put(ref(edge, true))
            result.put(edge, JSONObject().put("node", ref("Music:$id")))
        }
        return result.put(lookup, JSONObject().put("edges", edges).put("total", 3))
    }

    private fun body(state: JSONObject, literal: Boolean = true): String {
        val json = if (literal) JSONObject.quote(state.toString()) else state.toString()
        return "<script>window.__APOLLO_STATE__=$json;</script>"
    }
    private fun play(html: String) = requireNotNull(NativeMusic.document(song, html)).recording()
    private fun artist(json: JSONObject) = requireNotNull(NativeMusic.document(home, body(json)))

    @Test fun quotedAndPlainStateResolveOnlyTheSongDeclaredByTheNamedArtist() {
        for (wrapped in listOf(true, false)) {
            val store = data()
            store.getJSONObject("Music:2").remove("artist")
            val result = requireNotNull(play(body(store, wrapped)))
            assertEquals(mp3, result.asset)
            assertEquals("NOITE", result.title)
            assertEquals("Orquestra", result.author)
            assertEquals(202, result.seconds)
            assertTrue(result.verifyMp3)
        }
    }

    @Test fun missingReferencesAndCrossArtistMatchesNeverUseOtherOrFirstTrack() {
        val mutations = listOf<(JSONObject) -> Unit>(
            { it.remove("ROOT_QUERY") },
            { it.getJSONObject(owner).put(key, ref("Music:1")) },
            { it.getJSONObject(owner).put("slug", "otra") },
            { it.getJSONObject("Music:2").put("id", "1") },
            { it.getJSONObject("Music:2").put("__typename", "Other") },
            { it.getJSONObject("Music:2").put("artist", ref("Artist:other")) },
            { it.getJSONObject("Music:2").remove("downloadAllowed") },
            { it.getJSONObject("Music:2").put("mp3File", "https://other.akamaized.net/noite.mp3") },
            { it.getJSONObject("Music:2").put("mp3File", "https://sub.palcocdn.akamaized.net/noite.mp3") },
            { it.getJSONObject("Music:2").put("mp3File", "https://palcocdn.akamaized.net/../a.mp3") },
            { it.getJSONObject("Music:2").put("mp3File", "https://palcocdn.akamaized.net/%2e%2e/a.mp3") },
            { it.getJSONObject("Music:2").put("mp3File", "https://palcocdn.akamaized.net/a%5c..%5cx.mp3") }
        )
        for ((index, change) in mutations.withIndex()) assertNull("case $index", play(body(data().also(change))))
    }

    @Test fun explicitDenialSurvivesEvenWhenAnotherSourceAdvertisesTheFile() {
        val meta = """<link rel="canonical" href="$song"><meta property="og:audio" content="$mp3">"""
        val store = data()
        store.getJSONObject("Music:2").put("downloadAllowed", false)
        assertThrows(ProtectedMedia::class.java) { play(meta + body(store)) }
        val inactive = data()
        inactive.getJSONObject(owner).put("status", "PRIVATE")
        assertThrows(ProtectedMedia::class.java) { play(meta + body(inactive)) }
    }

    @Test fun rejectExpressionsAndConflictingSelectors() {
        val valid = body(data())
        assertNull(play(valid.replace(";</script>", "+extra;</script>")))
        assertNull(play(valid.replace(";</script>", """+"{}";</script>""")))
        assertNull(play(valid.replace("window.", "malicious.")))
        val different = data()
        different.getJSONObject("Music:2").put("mp3File", mp3.replace("noite", "luz"))
        assertNull(play(valid + body(different)))
    }

    @Test fun preserveOrderAndPositionsAndOmitClipsAndRestrictedRows() {
        val store = data()
        store.getJSONObject("Music:1").put("downloadAllowed", false)
        val page = artist(store)
        val first = requireNotNull(page.collection(1, 2))
        assertEquals(3, first.count)
        assertEquals(2, first.received)
        assertEquals(home + "sol/", first.clips.single().url)
        assertEquals(song, page.collection(3, 2)?.clips?.single()?.url)
        store.getJSONObject("Music:3").put("artist", ref("Artist:foreign"))
        assertTrue(artist(store).collection(1, 2)?.clips?.isEmpty() == true)
    }

    @Test fun conflictingListOrdersOrMissingOwnerCannotProduceAFalseBatch() {
        val store = data()
        store.getJSONObject(owner).put("""musics({"first":30,"sortBy":"NAME"})""", ref(lookup, true))
        assertNull(artist(store).collection(1, 20))
        val orphan = data()
        orphan.getJSONObject(owner).remove(group)
        assertNull(artist(orphan).collection(1, 20))
    }
}
