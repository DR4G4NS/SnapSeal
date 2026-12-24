package org.snapseal.nativeapp

import android.webkit.WebChromeClient.FileChooserParams
import org.junit.Assert.*
import org.junit.Test

/** No picker, network or accounts. All requests are synthetic. */
class BrowserFormsTest {
    private fun accepted(vararg raw: String, multiple: Boolean = false) =
        browserAttachmentSpec(raw.toList(),
            if (multiple) FileChooserParams.MODE_OPEN_MULTIPLE else FileChooserParams.MODE_OPEN, false)

    @Test fun mediaTypesAndExtensionsKeepFormRestrictions() {
        val onlyPhotos = checkNotNull(accepted("image/*"))
        assertEquals(1, onlyPhotos.limit)
        assertTrue("image/jpeg" in onlyPhotos.types && "image/webp" in onlyPhotos.types)
        assertFalse(onlyPhotos.types.any { it.startsWith("video/") })
        val mixed = checkNotNull(accepted(".JPG, image/PNG", "video/mp4", ".jpeg", multiple = true))
        assertEquals(setOf("image/jpeg", "image/png", "video/mp4"), mixed.types)
        assertEquals(10, mixed.limit)
        assertEquals(setOf("video/quicktime"), accepted(".MOV")?.types)
        assertEquals(setOf("image/png"), accepted("text/html,image/png")?.types)
        assertTrue(browserAttachmentName("Imagen.JPEG", "image/jpeg"))
        assertTrue(browserAttachmentName("video-7", "video/mp4"))
        assertFalse(browserAttachmentName("aplicación.apk", "image/png"))
        assertFalse(browserAttachmentName("foto.jpeg", "video/mp4"))
        assertFalse(browserAttachmentName("contenido\u202e.gnp", "image/png"))
        assertFalse(browserAttachmentName("../foto.png", "image/png"))
    }

    @Test fun wildcardIsVisualOnlyAndCaptureFoldersAndSaveModesAreRefused() {
        val all = checkNotNull(accepted("*/*")).types
        assertEquals(all, accepted("")?.types)
        assertEquals(all, accepted()?.types)
        assertTrue(all.any { it.startsWith("video/") } && all.any { it.startsWith("image/") })
        assertTrue(all.all { it.startsWith("video/") || it.startsWith("image/") })
        assertNull(accepted("image/svg+xml", "application/pdf", "text/html", ".apk"))
        assertNull(accepted("audio/*"))
        assertNull(browserAttachmentSpec(listOf("image/*"), FileChooserParams.MODE_OPEN, true))
        assertNull(browserAttachmentSpec(listOf("image/*"), FileChooserParams.MODE_SAVE, false))
        assertNull(browserAttachmentSpec(listOf("*/*"), -1, false))
    }

    @Test fun onlyIndependentPublicWebLinksAreEligibleForANewWindow() {
        val page = "https://example.invalid/article"
        val target = "https://other.invalid/gallery?id=1"
        assertEquals(target, browserWindowLink(page, target))
        assertEquals("$page/next", browserWindowLink(page, "$page/next"))
        assertNull(browserWindowLink(page, page))
        assertNull(browserWindowLink(page, null))
        for (refused in listOf("http://other.invalid/page", "javascript:alert(1)", "content://media/audio",
            "intent://anything", "file:///cache/fake.png", "https://other.invalid/file.apk",
            "$page?token=demo", "$page/inbox/x", "$page/login", "$page#session=demo",
            "https://127.0.0.1/x", "https://x@other.invalid/page")) {
            assertNull(refused, browserWindowLink(page, refused))
            assertNull(refused, browserWindowLink(refused, target))
        }
    }

    @Test fun directFileIsOneShotAndExpiresOnRedirectOrPageCommit() {
        val target = "https://example.invalid/file.mp4"
        val request = BrowserFileRequest()
        request.begin(target)
        request.page(target, false)
        assertTrue(request.take(target))
        assertFalse(request.take(target))
        request.begin(target)
        request.page("https://other.invalid/redirect", false)
        assertFalse(request.take(target))
        request.begin(target)
        request.page(target, true)
        assertFalse(request.take(target))
        request.begin("$target?session=demo")
        assertFalse(request.take("$target?session=demo"))
        request.begin(target)
        assertFalse(request.take("$target?different=true"))
        assertFalse(request.take(target))
    }

    @Test fun attachmentTypesSelectOnlyCompatibleActions() {
        val page = "https://example.invalid/files/"
        assertEquals(BrowserFileKind.AUDIO, browserPublicFile(page + "clip", "audio/mpeg")?.kind)
        assertEquals(BrowserFileKind.VIDEO, browserPublicFile(page + "clip.mp4", null)?.kind)
        assertEquals(BrowserFileKind.PHOTO, browserPublicFile(page + "image.png", "image/png")?.kind)
        assertEquals(BrowserFileKind.DOCUMENT,
            browserPublicFile(page + "notes.TXT", "text/plain; charset=utf-8")?.kind)
        assertEquals(BrowserFileKind.DOCUMENT, browserPublicFile(page + "track.srt", "application/x-subrip")?.kind)
        assertEquals(BrowserFileKind.DOCUMENT, browserPublicFile(page + "track.vtt", "text/vtt")?.kind)
        assertEquals(BrowserFileKind.DOCUMENT, browserPublicFile(page + "guide.pdf", "application/pdf")?.kind)
        assertNull(browserPublicFile(page + "file", "application/pdf"))
        assertNull(browserPublicFile(page + "guide.pdf", "application/octet-stream"))
        assertNull(browserPublicFile(page + "guide.pdf", "video/mp4"))
        assertNull(browserPublicFile(page + "clip.mp4", "text/html"))
        assertNull(browserPublicFile(page + "public.apk", "video/mp4"))
        assertNull(browserPublicFile(page + "track.vtt?auth=hidden", "text/vtt"))
        assertNull(browserPublicFile(page + "data.zip", "application/zip"))
        assertNull(browserPublicFile(page + "photo.svg", "image/svg+xml"))
    }
}
