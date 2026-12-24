package org.snapseal.nativeapp

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Ask Android about this package only. No intents are launched and none of
 * the user's defaults are changed. Identity is checked after intent matching. */
@RunWith(AndroidJUnit4::class)
class PublicLinkDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun intent(address: String) = Intent(Intent.ACTION_VIEW, Uri.parse(address))
        .setPackage(app.packageName).addCategory(Intent.CATEGORY_BROWSABLE)

    @Suppress("DEPRECATION")
    private fun handler(address: String) = app.packageManager.queryIntentActivities(
        intent(address), PackageManager.MATCH_DEFAULT_ONLY
    ).any { it.activityInfo.name == MainActivity::class.java.name }

    @Test fun launcherShortcutsStayInTheInstalledPackage() {
        val launcher = ComponentName(app, MainActivity::class.java)
        val shortcuts = checkNotNull(app.getSystemService(ShortcutManager::class.java)).manifestShortcuts
        assertEquals(setOf("paste", "search", "files", "vault"), shortcuts.map { it.id }.toSet())
        for (shortcut in shortcuts) {
            assertEquals(launcher, shortcut.activity)
            val target = checkNotNull(shortcut.intents).single()
            assertEquals(launcher, target.component)
            assertEquals("${app.packageName}.${shortcut.id.uppercase()}", target.action)
        }
    }

    @Test fun everyMobileAliasAndWebStatusHasAnAndroidHandler() {
        val hosts = listOf("x.com", "twitter.com").flatMap { name ->
            listOf("", "www.", "m.", "mobile.").map { it + name }
        }
        for (host in hosts) {
            for (prefix in listOf("Example", "i", "i/web")) {
                for (route in listOf("status", "statuses")) {
                    val link = "https://$host/$prefix/$route/7012356/video/2?s=20"
                    assertTrue(link, handler(link))
                    assertEquals("https://x.com/$prefix/status/7012356/video/2", intent(link).sharedLinks().single())
                }
            }
            for (path in listOf("home", "login", "messages/123", "i/flow/login", "Example/media")) {
                val link = "https://$host/$path"
                assertFalse(link, handler(link))
            }
        }
        for (link in listOf("https://other.x.com/a/status/123", "https://x.com.example/a/status/123",
                "http://x.com/a/status/123")) assertFalse(link, handler(link))
    }

    @Test fun independentDomainsMatchTheirOwnPublicationPaths() {
        val pages = listOf("threads.com/@example/post/Hello123", "www.threads.net/@sample/post/World123",
            "bsky.app/profile/author.test/post/35zyqntx6sx2x",
            "www.kwai.com/@example/video/1234567890123", "www.snackvideo.com/%40example/video/1234567890123",
            "twitch.tv/videos/123456", "m.twitch.tv/author/clip/ShortClipName",
            "www.reddit.com/r/test/comments/abc123/demo", "old.reddit.com/comments/abc123",
            "archive.org/details/sample-id", "www.ted.com/talks/a_short_talk",
            "www.icc-cricket.com/videos/a-short-match", "www.vidio.com/watch/123456-demo")
        for (page in pages) {
            val link = "https://$page"
            assertTrue(link, handler(link))
            assertFalse(page, handler("https://" + page.substringBefore('/') + "/"))
            assertEquals(link, intent(link).sharedLinks().single())
        }
        for (page in listOf("threads.com/videos/123", "bsky.app/@example/post/Hello123",
                "www.ted.com/profile/example", "archive.org/search/example", "www.reddit.com/messages/abc123",
                "twitch.tv/login", "www.vidio.com/settings")) assertFalse(page, handler("https://$page"))
    }
}
