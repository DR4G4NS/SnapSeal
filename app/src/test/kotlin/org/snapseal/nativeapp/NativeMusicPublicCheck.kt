package org.snapseal.nativeapp

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray

/** Optional PC smoke check. No network requests from the normal unit suite.
 * Only site names, counts and public labels are printed. Signed media URLs
 * and full HTML responses are never written to disk or to the console.
 */
internal object NativeMusicPublicCheck {
    @JvmStatic fun main(args: Array<String>): Unit = runBlocking {
        val fixtures = listOf("app/src/androidTest/assets/public_media.json", "src/androidTest/assets/public_media.json")
            .map(::File).first { it.isFile }
        val pages = JSONArray(fixtures.readText()).items()
        for (entry in pages) {
            val url = entry.text("url")
            val name = entry.text("name")
            if (!NativeMusic.supports(url) || args.isNotEmpty() && name !in args) continue
            val data = try { NativeMusic.extract(url) } catch (error: NativeHttpError) {
                println("$name — HTTP ${error.status}")
                continue
            }
            if (data == null) {
                println("$name — no public audio")
                continue
            }
            val audio = Metadata.read(data, url, true)
            check(audio.formats.isNotEmpty() && audio.formats.all { it.audio })
            val status = if (data.optBoolean("snap_preview")) "preview" else "track"
            println("$name — $status, ${audio.clip.seconds} s, ${audio.clip.title.musicText(120)}")
        }
        if ("album" in args) {
            val url = "https://benprunty.bandcamp.com/album/ftl-advanced-edition-soundtrack"
            val album = NativeMusic.collection(url, 1, 4)
            println("Bandcamp album — ${album?.clips?.size ?: 0} of ${album?.count ?: 0} public tracks")
        }
        if (args.isEmpty() || "search" in args) {
            val pages = (0..1).map { NativeMusic.search("ambient", it, 8).orEmpty() }
            val all = pages.flatten()
            println("SoundCloud search — ${pages[0].size} + ${pages[1].size}, ${all.distinctBy { it.url }.size} distinct")
        }
    }
}
