package org.snapseal.nativeapp

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray

/** Explicit desktop probe. Not a JUnit test. It only reads public HTML and never opens a media URL. */
internal object NativeSocialSampleCheck {
    @JvmStatic fun main(args: Array<String>) {
        require(args.firstOrNull() == "--public-html")
        val source = listOf("app", "SnapSeal-Native/app").map {
            File(it, "src/androidTest/assets/public_media.json")
        }.first { it.isFile }
        val requested = args.drop(1).toSet()
        val pages = JSONArray(source.readText().removePrefix("\uFEFF")).items()
        runBlocking {
            for (row in pages) {
                val name = row.socialValue("name")
                val url = row.socialValue("url")
                if (!NativeSocial.supports(url) || requested.isNotEmpty() && name !in requested) continue
                val result = try {
                    val data = NativeSocial.extract(url)
                    if (data == null) "NO_PUBLIC_SOURCE" else {
                        val entries = data.optJSONArray("entries").items().ifEmpty { listOf(data) }
                        val formats = entries.flatMap { it.optJSONArray("formats").items() }
                        val media = Metadata.post(data, url, false)
                        val indexes = media.parts.ifEmpty { listOf(media) }.joinToString(",") { it.clip.itemIndex.toString() }
                        val hls = formats.count { it.socialValue("protocol") == "m3u8_native" }
                        val direct = formats.count { it.socialValue("protocol") == "https" }
                        "METADATA\tdirect=$direct\thls=$hls\tindices=$indexes"
                    }
                } catch (_: ProtectedMedia) {
                    "RESTRICTED"
                } catch (failure: NativeHttpError) {
                    "HTTP_" + failure.status
                } catch (_: NativeLimit) {
                    "TOO_LARGE"
                } catch (failure: IOException) {
                    "NETWORK_" + failure.javaClass.simpleName
                } catch (failure: Exception) {
                    "FAILED_" + failure.javaClass.simpleName
                }
                println("$name\t$result")
            }
        }
    }
}
