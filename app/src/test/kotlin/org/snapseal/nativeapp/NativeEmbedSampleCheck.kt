package org.snapseal.nativeapp

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray

/** Optional desktop check for two public articles. JUnit does not run this entry point.
 * No media, manifests, browser profiles or manual sites are requested. */
internal object NativeEmbedSampleCheck {
    @JvmStatic fun main(args: Array<String>) {
        require(args.firstOrNull() == "--public-articles")
        val input = listOf("app", "SnapSeal-Native/app").map {
            File(it, "src/androidTest/assets/public_media.json")
        }.first { it.isFile }
        val chosen = args.drop(1).toSet()
        val targets = mapOf("4shared" to EmbedService.YOUTUBE, "Bola" to EmbedService.VIDIO)
        runBlocking {
            for (entry in JSONArray(input.readText().removePrefix("\uFEFF")).items()) {
                val name = entry.socialValue("name")
                val wanted = targets[name] ?: continue
                if (chosen.isNotEmpty() && name !in chosen) continue
                val page = entry.socialValue("url")
                val source = embedArticle(page) ?: continue
                if (source.domain !in setOf("blog.4shared.com", "bola.com")) continue
                var count = 0
                val state = try {
                    val doc = NativeEmbed.article(page)
                    if (doc == null || doc.players.isEmpty()) "NO_FRAMES"
                    else if (doc.players.any { it.service != wanted }) "UNEXPECTED_PLAYER"
                    else {
                        count = doc.players.size
                        var available = 0
                        val result = NativeEmbed.resolve(doc, false, { available = it.size })
                        if (result == null) "NO_PUBLIC_SOURCE\tplayers=$available" else {
                            val items = result.optJSONArray("entries").items().ifEmpty { listOf(result) }
                            val tracks = items.sumOf { it.optJSONArray("formats")?.length() ?: 0 }
                            val media = Metadata.post(result, page, false)
                            val positions = media.parts.ifEmpty { listOf(media) }.map { it.clip.itemIndex }
                            "METADATA\ttracks=$tracks\tindices=" + positions.joinToString(",")
                        }
                    }
                } catch (_: ProtectedMedia) {
                    "RESTRICTED"
                } catch (e: NativeHttpError) {
                    "HTTP_" + e.status
                } catch (_: IOException) {
                    "NETWORK_ERROR"
                }
                println("$name\t$wanted\tframes=$count\t$state")
            }
        }
    }
}
