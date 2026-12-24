package org.snapseal.nativeapp

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AdapterModulesTest {
    @get:Rule val files = TemporaryFolder()
    private fun archive(vararg paths: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        bytes.write("#!/usr/bin/env python3\n".toByteArray())
        ZipOutputStream(bytes).use { zip ->
            paths.forEach {
                zip.putNextEntry(ZipEntry(it))
                zip.write("module".toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun afterAtomicInstallRepeatedUseDoesNotReadTheAsset() {
        val target = files.newFolder().resolve("runtime")
        AdapterModules.install(target) { archive("__main__.py", "yt_dlp/__init__.py").inputStream() }
        assertEquals("module", target.resolve("__main__.py").readText())
        AdapterModules.install(target) { error("Repeated unpack") }
    }

    @Test fun rejectMalformedOrOutOfTreeEntriesAndRetryFromAnEmptyStage() {
        val parent = files.newFolder()
        val target = parent.resolve("modules")
        val sample = listOf(byteArrayOf(1, 2, 3), archive("__main__.py"),
            archive("__main__.py", "yt_dlp/__init__.py", "../outside"),
            archive("__main__.py", "yt_dlp/__init__.py", "/outside"))
        sample.forEach { invalid ->
            assertThrows(IllegalStateException::class.java) {
                AdapterModules.install(target) { invalid.inputStream() }
            }
            assertTrue(parent.listFiles()!!.isEmpty())
        }
        AdapterModules.install(target) { archive("__main__.py", "yt_dlp/__init__.py").inputStream() }
        assertEquals(1, parent.listFiles()!!.size)
    }
}
