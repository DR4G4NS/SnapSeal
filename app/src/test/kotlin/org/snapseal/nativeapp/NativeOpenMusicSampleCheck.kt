package org.snapseal.nativeapp

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

/** Manual metadata-only desktop probe. It never invokes the sample player or a downloader. */
internal object NativeOpenMusicSampleCheck {
    @JvmStatic fun main(args: Array<String>) {
        require(args.firstOrNull() == "--public-music-cards")
        val fixtures = listOf(".", "app", "SnapSeal-Native/app").map {
            File(it, "src/androidTest/assets/open_music.json")
        }.first(File::isFile)
        val cases = JSONArray(fixtures.readText()).items()
        require(cases.map { it.getString("name") } == listOf("Shazam", "Deezer", "Spotify"))
        val only = args.drop(1).toSet()
        runBlocking {
            for (entry in cases) {
                val name = entry.getString("name")
                if (only.isNotEmpty() && name !in only) continue
                val link = checkNotNull(NativeOpenMusic.link(entry.getString("url")))
                require(link.service.displayName == name && link.single)
                val state = try {
                    withTimeoutOrNull(30_000) {
                        val card = NativeOpenMusic.load(link) ?: return@withTimeoutOrNull "NO_MATCH"
                        require(link.identifies(card.origin))
                        "CARD\tartist=${card.artist.isNotBlank()}\tduration=${card.seconds > 0}" +
                            "\twidget=${card.player != null}\tpreview=${card.preview != null}"
                    } ?: "TIMEOUT"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: ProtectedMedia) {
                    "RESTRICTED"
                } catch (failure: NativeHttpError) {
                    "HTTP_" + failure.status
                } catch (_: NativeLimit) {
                    "SIZE_LIMIT"
                } catch (_: IOException) {
                    "IO_ERROR"
                }
                println("$name\t$state")
            }
        }
    }
}
