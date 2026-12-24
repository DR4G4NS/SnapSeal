package org.snapseal.nativeapp

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaLinksTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Suppress("DEPRECATION")
    private fun handles(url: String, type: String? = null): Boolean {
        // Restrict discovery to this app. Do not open a URL or change Android's defaults.
        val request = Intent(Intent.ACTION_VIEW).setPackage(context.packageName)
            .addCategory(Intent.CATEGORY_DEFAULT).addCategory(Intent.CATEGORY_BROWSABLE)
            .setDataAndType(Uri.parse(url), type)
        return context.packageManager.queryIntentActivities(request, 0).any {
            it.activityInfo.packageName == context.packageName && it.activityInfo.name == MainActivity::class.java.name
        }
    }

    @Test fun publicVideoViewsAndNoUnrelatedWebPages() {
        for (url in listOf(
            "https://www.youtube.com/watch?v=example", "https://youtu.be/example",
            "https://m.youtube.com/shorts/example", "https://music.youtube.com/playlist?list=test",
            "https://www.instagram.com/p/id/", "https://www.instagram.com/reel/id/",
            "https://www.facebook.com/author/videos/1234/", "https://fb.watch/sample/",
            "https://www.tiktok.com/@handle/video/132", "https://vm.tiktok.com/post/",
            "https://www.snapchat.com/@creator/spotlight/ABCDEFGH1234",
            "https://www.dailymotion.com/video/abc", "https://x.com/channel/status/123",
            "https://www.pinterest.com/pin/1234/"
        )) assertTrue(url, handles(url))
        for (url in listOf(
            "http://www.youtube.com/watch?v=example", "https://example.com/publication",
            "https://www.youtube.com/feed/you", "https://accounts.google.com/login",
            "https://www.facebook.com/messages/inbox/", "https://www.instagram.com/direct/",
            "https://www.tiktok.com/@handle", "https://x.com/settings/",
            "https://www.youtube.com.example.org/watch", "https://www.facebook.com/shorts/abc"
        )) assertFalse(url, handles(url))
        assertTrue(handles("https://example.com/media", "video/mp4"))
        assertTrue(handles("https://example.com/media", "audio/mpeg"))
        assertFalse(handles("https://example.com/media", "text/html"))
        assertFalse(handles("https://example.com/media", "application/octet-stream"))
    }

    @Test fun authenticationAndLocalRoutesCannotStartResolution() {
        fun share(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url)).sharedLinks()
        assertTrue(share("https://www.youtube.com/watch?v=1&access_token=private").isEmpty())
        assertTrue(share("https://127.0.0.1/video.mp4").isEmpty())
        assertTrue(share("https://user:password@example.org/post").isEmpty())
        assertTrue(share("https://www.instagram.com/direct/message").isEmpty())
        val url = "https://www.youtube.com/watch?v=abc"
        assertEquals(listOf(url), share(url))
    }
}
