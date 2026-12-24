package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.jsoup.Jsoup
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** One metadata-only request per previously readable fixture. Output contains counts, never HTML or URLs. */
@RunWith(AndroidJUnit4::class)
class NativeOpenMusicFieldsProbeTest {
    private val counters = listOf("type_song", "og_audio", "og_valid", "widget", "widget_valid",
        "ld_recording", "inline_audio_hint", "streaming_hint", "hydration", "stream_record",
        "has_title", "has_artist", "has_artists", "has_subtitle", "has_share", "match_title",
        "match_artist", "match_subject", "match_id", "preview", "preview_valid", "page_preview",
        "audio_dz_preview", "audio_dz_path", "audio_mp3", "audio_apple_host", "audio_apple_path",
        "audio_apple_ep", "audio_apple_m4a", "widget_dz", "widget_shape", "widget_track", "widget_id",
        "artist_string", "artist_object", "artist_array", "artist_match_ci", "artist_match_reverse",
        "subject_has_artist", "subject_has_title", "share_has_artist", "linked_song", "linked_track",
        "songid_field", "identifier_field", "matches_compact") + listOf("audio", "player").flatMap { prefix ->
        listOf("empty", "relative", "public", "remembered", "uri", "https", "http", "fragment",
            "authority", "normalized", "plain", "query", "subdomain").map { prefix + "_" + it }
    }

    @Test fun readableCardsOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("musicFields") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val samples = inst.context.assets.open("open_music.json").bufferedReader().use {
            JSONArray(it.readText()).items()
        }
        val report = File(inst.targetContext.filesDir, "open-music-fields.tsv")
        report.writeText((listOf("service", "state") + counters).joinToString("\t") + "\n")
        for (name in listOf("Shazam", "Deezer")) {
            val entry = samples.single { it.getString("name") == name }
            val origin = checkNotNull(NativeOpenMusic.link(entry.getString("url")))
            require(origin.single && origin.service.displayName == name)
            val fields = counters.associateWith { 0 }.toMutableMap()
            val status = runBlocking {
                withTimeoutOrNull(30_000) { count(origin, fields) } ?: "TIMEOUT"
            }
            val row = listOf(origin.service.name, status) + counters.map { fields.getValue(it).toString() }
            require(row.all { it.matches(Regex("[A-Z0-9_]+")) })
            report.appendText(row.joinToString("\t") + "\n")
        }
    }

    private suspend fun count(origin: OpenMusicLink, fields: MutableMap<String, Int>): String {
        var page = origin
        val html: String
        val card: OpenMusicPage
        try {
            html = NativeWeb.text(origin.url, headers = mapOf("Accept" to "text/html,application/xhtml+xml")) {
                page = NativeOpenMusic.follow(page, it)
                true
            }
            card = openMusicPage(page, html) ?: return "NO_MATCH"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ProtectedMedia) {
            return "RESTRICTED"
        } catch (failure: NativeHttpError) {
            return "HTTP_" + failure.status
        } catch (_: IOException) {
            return "IO_ERROR"
        }
        fun seen(name: String, yes: Boolean = true) {
            if (yes) fields[name] = fields.getValue(name) + 1
        }
        fun address(prefix: String, value: String) {
            fun flag(field: String, matched: Boolean) = seen(prefix + "_" + field, matched)
            flag("empty", value.isBlank())
            flag("relative", value.startsWith("//"))
            flag("public", publicAsset(value) != null)
            flag("remembered", rememberedUrl(value) != null)
            val uri = runCatching { URI(value) }.getOrNull() ?: return
            flag("uri", true)
            flag("https", uri.scheme == "https")
            flag("http", uri.scheme == "http")
            flag("fragment", uri.rawFragment != null)
            flag("authority", uri.userInfo == null && uri.port in listOf(-1, 443))
            val host = uri.host.orEmpty()
            val path = uri.rawPath.orEmpty()
            flag("normalized", uri.normalize().rawPath == path)
            flag("plain", path == uri.path)
            flag("query", uri.query != null)
            flag("subdomain", host.endsWith(".dzcdn.net") || host.endsWith(".deezer.com") ||
                host.endsWith(".itunes.apple.com"))
            if (prefix == "audio") {
                seen("audio_dz_preview", host == "cdnt-preview.dzcdn.net" ||
                    host.matches(Regex("""cdns-preview-[a-z0-9]\.dzcdn\.net""")))
                seen("audio_dz_path", path.startsWith("/api/") || path.startsWith("/stream/"))
                seen("audio_mp3", path.endsWith(".mp3"))
                seen("audio_apple_host", host == "audio-ssl.itunes.apple.com")
                seen("audio_apple_path", path.startsWith("/itunes-assets/Audio"))
                seen("audio_apple_ep", path.endsWith(".aac.ep.m4a"))
                seen("audio_apple_m4a", path.endsWith(".m4a"))
            } else {
                seen("widget_dz", host == "widget.deezer.com")
                seen("widget_shape", path.matches(Regex("""/widget/(?:dark|light)/track/[0-9]{1,18}/?""")))
                seen("widget_track", "/track/" in path)
                seen("widget_id", path.trimEnd('/').substringAfterLast('/') == origin.id)
            }
        }
        val doc = Jsoup.parse(html)
        seen("page_preview", card.preview != null)
        for (node in doc.select("meta[content]")) {
            val key = node.attr("property").ifBlank { node.attr("name") }
            val value = node.attr("content").trim()
            when (key) {
                "og:type" -> seen("type_song", value == "music.song")
                "og:audio", "og:audio:url", "og:audio:secure_url" -> {
                    seen("og_audio")
                    address("audio", value)
                    seen("og_valid", NativeOpenMusic.previewAllowed(page, value))
                }
                "twitter:player" -> {
                    seen("widget")
                    address("player", value)
                    seen("widget_valid", NativeOpenMusic.officialPlayer(page, value) != null)
                }
            }
        }
        fun shape(root: Any?) {
            socialFind(root) { item ->
                val stream = item.optJSONObject("streaming") ?: return@socialFind false
                seen("stream_record")
                seen("has_title", item.has("title"))
                seen("has_artist", item.has("artist") || item.has("artistName"))
                seen("has_artists", item.has("artists"))
                seen("has_subtitle", item.has("subtitle"))
                seen("has_share", item.has("share"))
                seen("match_title", card.title == item.optString("title"))
                seen("match_artist", listOf("artist", "artistName", "subtitle", "artists").any { field ->
                    val value = item.opt(field)
                    value == card.artist || item.optJSONObject(field)?.optString("name") == card.artist ||
                        item.optJSONArray(field)?.optJSONObject(0)?.optString("name") == card.artist
                })
                val subject = item.optJSONObject("share")?.optString("subject")
                seen("match_subject", subject == card.title + " - " + card.artist)
                val artist = item.opt("artist") ?: item.opt("artistName")
                seen("artist_string", artist is String)
                seen("artist_object", artist is org.json.JSONObject)
                seen("artist_array", artist is JSONArray)
                val artistValue = (artist as? String).orEmpty()
                seen("artist_match_ci", artistValue.equals(card.artist, true))
                seen("artist_match_reverse", subject == card.artist + " - " + card.title)
                seen("subject_has_artist", card.artist.isNotBlank() && subject.orEmpty().contains(card.artist, true))
                seen("subject_has_title", subject.orEmpty().contains(card.title, true))
                val share = item.optJSONObject("share")
                seen("share_has_artist", card.artist.isNotBlank() &&
                    share?.optString("text").orEmpty().contains(card.artist, true))
                val shared = NativeOpenMusic.link(share?.optString("href").orEmpty())
                seen("linked_song", page.identifies(shared))
                seen("linked_track", shared?.kind == "track" && shared.id == item.optString("id"))
                seen("songid_field", item.has("songId"))
                seen("identifier_field", item.has("id"))
                fun compact(s: String) = s.filter(Char::isLetterOrDigit).lowercase()
                seen("matches_compact", compact(artistValue).isNotBlank() && compact(card.artist) == compact(artistValue))
                seen("match_id", item.optString("songId") == page.id || item.optString("id") == page.id)
                val preview = stream.optString("preview")
                seen("preview", preview.isNotBlank())
                address("audio", preview)
                seen("preview_valid", NativeOpenMusic.previewAllowed(page, preview))
                false
            }
        }
        for (tag in doc.select("script:not([src])").take(250)) {
            val body = tag.data().trim()
            seen("ld_recording", tag.attr("type") == "application/ld+json" && "MusicRecording" in body)
            seen("inline_audio_hint", "audio-ssl.itunes.apple.com" in body || "-preview.dzcdn.net" in body)
            if ("streaming" !in body || "preview" !in body) continue
            seen("streaming_hint")
            if (body.length > 320_000) continue
            if (body.startsWith("self.__next_f.push([")) {
                seen("hydration")
                val payload = socialJson(body, body.indexOf('[')) as? JSONArray ?: continue
                for (line in payload.optString(1).lineSequence().take(120)) {
                    if ("streaming" in line) shape(socialJson(line.substringAfter(':', "").trimStart()))
                }
            } else if (body.startsWith('{') || body.startsWith('[')) shape(socialJson(body))
        }
        return "CARD"
    }
}
