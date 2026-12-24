package org.snapseal.nativeapp

import java.io.File
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** The optional adapter is already verified at build time. Expand only that bundled
 * archive so the interpreter can reuse compiled modules between independent jobs.
 * This never caches requests, extractor results, credentials, or downloaded media. */
internal object AdapterModules {
    private const val limit = 32L * 1024 * 1024
    private val header = "#!/usr/bin/env python3\n".toByteArray()

    fun install(target: File, asset: () -> InputStream) {
        if (target.resolve("__main__.py").isFile && target.resolve("yt_dlp/__init__.py").isFile) return
        val stage = File(target.parentFile, "install-" + target.name)
        if (stage.exists()) check(stage.deleteRecursively())
        check(stage.mkdirs())
        try {
            val base = stage.canonicalPath + File.separator
            val buffer = ByteArray(65536)
            var total = 0L
            var items = 0
            asset().buffered(65536).use { input ->
                check(header.all { input.read() == it.toInt() })
                ZipInputStream(input).use { zip ->
                    while (true) {
                        // Android can reject a path before exposing it to the caller.
                        // Preserve that validation and report the same malformed-asset error.
                        val entry = try {
                            zip.nextEntry
                        } catch (invalid: ZipException) {
                            throw IllegalStateException("Invalid adapter archive entry", invalid)
                        } ?: break
                        check(++items <= 4096)
                        if (entry.isDirectory) continue
                        val path = entry.name
                        check(!path.startsWith('/') && '\\' !in path && ".." !in path.split('/'))
                        val file = stage.resolve(path)
                        check(file.canonicalPath.startsWith(base) && !file.exists())
                        file.parentFile!!.mkdirs()
                        file.outputStream().use { out ->
                            while (true) {
                                val size = zip.read(buffer)
                                if (size < 0) break
                                total += size
                                check(total <= limit)
                                out.write(buffer, 0, size)
                            }
                        }
                    }
                }
            }
            check(stage.resolve("__main__.py").isFile && stage.resolve("yt_dlp/__init__.py").isFile)
            if (target.exists()) check(target.deleteRecursively())
            check(stage.renameTo(target))
        } finally {
            if (stage.exists()) stage.deleteRecursively()
        }
    }
}
