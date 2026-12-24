package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic broadcasts only. WebView networking stays off for the whole test. */
@RunWith(AndroidJUnit4::class)
class BrowserXReplayDeviceTest : BrowserPageHarness() {
    private val post = "https://x.com/Example/status/7012356"
    private val viewer = checkNotNull(xPermalink("$post/video/1"))
    private val still = "https://pbs.twimg.com/media/broadcast.jpg?name=large"
    private val master = "https://delivery-01.pscp.tv/Transcoding/v1/hls/example/master.m3u8?type=replay"
    private val broadcast = article("7012356", """
        <a id="broadcast" href="/i/broadcasts/1example123">Programa del día</a>
        <div id="frame" style="position:relative;width:300px;height:180px">
          <div><span><img id="cover" src="$still" style="position:absolute;inset:0;width:300px;height:180px"></span></div>
          <video style="position:absolute;inset:0;width:300px;height:180px"></video>
        </div>
        <script>
          const v=document.querySelector("video");
          Object.defineProperties(v, {duration:{value:35},videoWidth:{value:1280},videoHeight:{value:720}});
          window.master="$master";
          performance.getEntriesByType=type=>type==="resource"?[{name:window.master}]:[];
        </script>
    """)

    @Test fun onlyOneUnlinkedCoverInTheSameVideoFrameMayStandBehindAReplay() {
        fixture(post, broadcast) {
            val stable = XStableSelection(viewer)
            val frame = scan()
            val video = checkNotNull(frame.media.single().xVideo)
            assertEquals(master, video.replay?.master)
            assertTrue(video.soleAttachment)
            assertTrue(frame.pictures.isEmpty())
            assertNull(stable.fromPage(frame))
            val chosen = checkNotNull(stable.fromPage(scan())).videos.single()
            assertEquals(viewer, chosen.post)
            assertEquals(1, chosen.clip.itemIndex)
            assertEquals(master, chosen.sources.single().url)
            assertTrue(checkNotNull(scan(false).media.single().xVideo).sources.isEmpty())

            // A duplicate using precisely the URL of the cover is a distinct node.
            evaluate("""const picture=document.querySelector('#cover').cloneNode(true);
                picture.id="other";document.querySelector('article').append(picture)""")
            repeat(2) { assertNull(stable.fromPage(scan())) }
            evaluate("""document.getElementById('other').remove();document.getElementById('cover').style.left='24px'""")
            repeat(2) { assertNull(stable.fromPage(scan())) }
            evaluate("""const image=document.getElementById('cover');image.style.left='0px';
                image.parentElement.setAttribute('role','link')""")
            repeat(2) { assertNull(stable.fromPage(scan())) }
        }
    }

    @Test fun aFailedNewPlayerDoesNotRecoverThePreviousOfferForTheSameLink() = runBlocking {
        val engine = Engine(InstrumentationRegistry.getInstrumentation().targetContext, nativeOnly = true)
        fun visible(key: String, available: Boolean): XVisiblePost {
            val source = XVisibleSource(
                "https://video.twimg.com/ext_tw_video/$key/pu/vid/avc1/1280x720/test.mp4", "ext_tw_video/$key",
                720, 1280, false)
            val item = Clip(viewer.url, "Vídeo $key", seconds = 30, itemIndex = viewer.slot)
            return XVisiblePost.single(XVisibleVideo(viewer, item, if (available) listOf(source) else emptyList()))
        }
        val first = visible("7012311", true)
        val loaded = engine.inspectVisiblePost(first) { _, _ -> error("La fuente directa era válida") }
        assertSame(loaded, engine.inspectVisiblePost(first) { _, _ -> error("La selección seguía vigente") })

        val updated = visible("7012322", false)
        val fresh = checkNotNull(visible("7012322", true).resolve(engine.canConvert, false))
        val resolved = engine.inspectVisiblePost(updated) { url, slot ->
            assertEquals(viewer.url, url)
            assertEquals(1, slot)
            fresh
        }
        assertSame(fresh, resolved)
        assertNotEquals(loaded.clip.title, resolved.clip.title)
        // A public fallback does not certify that the tab still owns that source.
        var requested = false
        engine.inspectVisiblePost(updated) { _, _ -> requested = true; fresh }
        assertTrue(requested)
    }

    @Test fun earlyPublicLookupRequiresTheExactLoadedNumberedViewer() {
        fun checkLookup(url: String, expected: Boolean) {
            fixture(url, "<main></main>") {
                val target = checkNotNull(xPermalink(url))
                lateinit var selected: XTabSelection
                scenario.onActivity { selected = XTabSelection(checkNotNull(browser.web), target, url) }
                var started = false
                runBlocking {
                    withTimeoutOrNull(2200) {
                        selected.awaitPlayer(XPlayerSignal()) { missing ->
                            started = started || missing
                            started
                        }
                    }
                }
                assertEquals(url, expected, started)
            }
        }
        checkLookup(viewer.url, true)
        checkLookup(post, false)
    }

    @Test fun aLinkedPhotoRemainsSelectableEvenWhenItDuplicatesTheBroadcastPoster() {
        val content = broadcast.replace("</article>",
            """<a href="$post/photo/2"><img id="photo" src="$still" style="width:128px;height:96px"></a></article>""")
        fixture(post, content) {
            evaluate("""document.querySelector("video").poster="$still";
                for (const image of document.querySelectorAll('img'))
                    Object.defineProperties(image, {naturalWidth:{value:640},naturalHeight:{value:360}})""")
            val stable = XStableSelection(viewer)
            repeat(2) {
                val data = scan()
                assertEquals(still, data.pictures.single().cover)
                assertNull(stable.fromPage(data))
            }
            evaluate("""document.getElementById('photo').parentElement.remove()""")
            assertNull(stable.fromPage(scan()))
            val data = scan()
            assertTrue(data.pictures.isEmpty())
            assertNotNull(stable.fromPage(data))
        }
    }

    @Test fun anEmptyViewerMustStillRespectTheAccessNoticeOnItsArticle() {
        fixture(viewer.url, """<article data-tweet-id="7012356"><div data-testid="tweetUnavailable">Acceso</div></article>""") {
            assertTrue(scan().blocked)
            assertTrue(scan(false).blocked)
            evaluate("""document.querySelector('article').dataset.tweetId="222222" """)
            assertFalse(scan().blocked)
            evaluate("""document.querySelector('article').remove();
                document.body.innerHTML='<div data-download-allowed="false">Acceso</div>'""")
            assertTrue(scan().blocked)
            assertTrue(scan(false).blocked)
        }
    }

    @Test fun aPhotoOrCarouselCannotBecomeTheFirstVideoAfterRedirectingToThePost() {
        for (extra in listOf("""<a href="$post/photo/1"><img src="$still"></a>""",
            """<span data-testid="tweetPhoto"></span>""", """<div aria-roledescription="carousel"></div>""",
            """<a href="$post/video/2"></a>""", """<video hidden></video>""")) {
            fixture(post, broadcast.replace("</article>", "$extra</article>")) {
                val stable = XStableSelection(viewer)
                repeat(2) { assertNull(stable.fromPage(scan())) }
            }
        }
    }

    @Test fun coverNeedsACompletedRecordingAndAReferenceFromTheSelectedArticle() {
        fixture(post, broadcast) {
            val stable = XStableSelection(viewer)
            evaluate("""window.master=window.master.replace("type=replay","type=live")""")
            repeat(2) { assertNull(stable.fromPage(scan())) }
            evaluate("""window.master="$master";document.getElementById("broadcast").setAttribute("data-testid","quoteTweet")""")
            repeat(2) {
                val data = scan()
                assertNull(data.media.singleOrNull()?.xVideo?.replay)
                assertNull(stable.fromPage(data))
            }
            evaluate("""const anchor=document.getElementById("broadcast");anchor.removeAttribute("data-testid");
                anchor.insertAdjacentHTML('afterend','<a href="/i/broadcasts/another123">Otro programa</a>')""")
            repeat(2) { assertNull(stable.fromPage(scan())) }
        }
    }
}
