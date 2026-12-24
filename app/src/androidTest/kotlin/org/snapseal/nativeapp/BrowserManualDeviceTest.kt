package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

internal val manualVideoPaths = linkedMapOf(
    "Beeg" to "1234567",
    "EPorner" to "video-AB123/flower/",
    "Erome" to "a/Album123",
    "Pornhub" to "view_video.php?viewkey=Example123",
    "Redtube" to "1234567",
    "SpankBang" to "ab123/video/flower",
    "Thumbzilla" to "watch/AB123/flower",
    "Tube8" to "porn-video/flower/1234567/",
    "XHamster" to "videos/flower-ah123",
    "XNXX" to "video-AB123/flower",
    "XVideos" to "video.AB123/flower",
    "YouPorn" to "watch/1234567/flower/"
)

/** All pages here are made locally. No connections, real images, accounts,
 * age confirmations or player requests. Never use a personal browsing profile. */
@RunWith(AndroidJUnit4::class)
class BrowserManualDeviceTest : BrowserPageHarness() {
    private val paths get() = manualVideoPaths
    private val movie = "https://media.example.org/flower.mp4"
    private val markup = """<main><h1>Flores</h1><video width="290" height="160" preload="none"
        src="blob:https://media.example.org/demo"></video></main>"""

    @Test fun everyManualVideoSiteTargetsThePublicationInsteadOfPreviews() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val initial = context.app.queue.items.value
        assertEquals(paths.keys, NativeMature.homes.keys)
        val report = File(context.cacheDir, "manual-video-pages.tsv")
        report.writeText("site\tpost\tloginGate\tageGate\tpreview\n")
        for ((name, path) in paths) {
            val page = NativeMature.homes.getValue(name) + path
            val ad = """<aside class="preview">${video(movie)}</aside>"""
            fixture(page, ad + markup) {
                val result = scan()
                assertFalse(name, result.blocked)
                val selected = result.media.singleOrNull()
                assertEquals(name, page, selected?.item?.url)
                assertTrue(name, selected!!.fromPost)
                assertEquals(name, name, selected.item.title)
                assertTrue(name, result.pictures.isEmpty())
                assertEquals(name, page, scan(false).media.single().item.url)
                waitFor("Falta la publicación de $name") { badge() != null }
                evaluate("""document.body.setAttribute('data-login-required','true');""")
                assertTrue(name, scan().blocked)
                evaluate("""document.body.removeAttribute('data-login-required');
                    document.body.setAttribute('data-age-verification-required','true');""")
                assertTrue(name, scan().blocked)
                waitFor("Quedó una acción sobre una barrera de acceso") { badge(false) == null }
                evaluate("""document.body.removeAttribute('data-age-verification-required');
                    document.querySelector('main').remove();""")
                val onlyPreview = scan()
                assertTrue(name, onlyPreview.media.isEmpty())
                assertTrue(name, onlyPreview.pictures.isEmpty())
            }
            report.appendText("$name\tPAGE\tSTOP\tSTOP\tIGNORED\n")
        }
        assertEquals(initial, context.app.queue.items.value)
    }

    @Test fun manualArticlesKeepTheChosenPageForEveryLegacyHost() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val initial = context.app.queue.items.value
        val report = File(context.cacheDir, "manual-articles.tsv")
        report.writeText("host\ttype\tpost\tpaywall\tpreview\n")
        assertEquals(25, manualArticleHosts.size)
        for (domain in manualArticleHosts) {
            val page = "https://$domain/show/flower-123/"
            assertEquals(domain, domain, embedArticle(page)?.domain)
            val music = domain in mp3Articles
            val player = if (music) """<main><a href="/flower-192kbps.mp3" data-bitrate="192">192 kbps</a></main>"""
                else markup
            val fixture = """<link rel="canonical" href="$page"><aside class="preview">${video(movie)}</aside>$player"""
            fixture(page, fixture) {
                val row = scan().media.singleOrNull()
                assertEquals(domain, page, row?.item?.url)
                assertTrue(domain, row!!.fromPost)
                assertEquals(domain, music, row.audio)
                waitFor("No se identificó la publicación de $domain") { badge() != null }
                evaluate("""document.body.setAttribute('data-paywall','true');""")
                assertTrue(domain, scan().blocked)
                waitFor("Quedó una acción en una página de pago") { badge(false) == null }
                evaluate("""document.body.removeAttribute('data-paywall');
                    document.querySelector('main').remove();""")
                assertTrue(domain, scan().media.isEmpty())
            }
            report.appendText("$domain\t${if (music) "audio" else "video"}\tPAGE\tSTOP\tIGNORED\n")
        }
        assertEquals(initial, context.app.queue.items.value)
    }

    @Test fun aDeclaredPlayerNeedsAnExactPageAndTheGuardSurvivesHiddenGates() {
        val page = NativeMature.homes.getValue("Beeg") + "1234567"
        val tags = """<meta property="og:type" content="video.other"><meta property="og:video" content="$movie">"""
        fixture(page, tags) {
            assertTrue(scan().media.isEmpty())
            evaluate("""document.head.insertAdjacentHTML('beforeend','<link rel="canonical" href="$page">');""")
            waitFor("No se detectó el vídeo declarado por la propia ficha") { badge() != null }
            assertEquals(page, scan().media.single().item.url)
            evaluate("""document.body.insertAdjacentHTML('beforeend','<div hidden id="age-verification"></div>');""")
            assertTrue(scan().blocked)
            waitFor("La barrera debe bloquear también una ficha sin reproductor montado") { badge(false) == null }
        }
    }

    @Test fun listingAndAdFramesCannotReplaceAnEmbeddedEpisode() {
        val page = "https://jkanime.net/show/12/"
        val frame = """<main><iframe width="240" height="160" src="https://www.youtube.com/embed/abcdefghij1"></iframe></main>"""
        fixture(page, frame) {
            val link = scan().media.single()
            assertEquals(page, link.item.url)
            assertTrue(link.fromPost)
            evaluate("""document.querySelector('main').className='advertising';""")
            assertTrue(scan().media.isEmpty())
        }
        fixture("https://jkanime.net/search/flower/", frame) { assertTrue(scan().blocked) }
    }

    @Test fun aListingOrAnotherCanonicalNeverBecomesAnIndividualPost() {
        val home = NativeMature.homes.getValue("Beeg")
        fixture(home, markup) { assertTrue(scan().blocked) }
        fixture(home + "1234567", markup + """<link rel="canonical" href="${home}9876543">""") {
            assertTrue(scan().blocked)
            evaluate("""document.querySelector('link').href='${home}1234567';""")
            assertEquals(home + "1234567", scan().media.single().item.url)
            evaluate("""document.querySelector('video').setAttribute('controlslist','nodownload')""")
            assertTrue(scan().blocked)
        }
    }

    @Test fun aLatePlayerCanAnnounceAPostButPrivateMetadataClearsIt() {
        val page = NativeMature.homes.getValue("Erome") + paths.getValue("Erome")
        fixture(page, "<main></main>") {
            assertTrue(scan().media.isEmpty())
            evaluate("""document.body.insertAdjacentHTML("beforeend",${org.json.JSONObject.quote(markup)});""")
            waitFor("No se vio el reproductor tardío") { badge() != null }
            evaluate("""const s=document.createElement('script');s.type='application/ld+json';
                s.textContent='{"@type":"VideoObject","isAccessibleForFree":false}';document.head.append(s);""")
            assertTrue(scan().blocked)
            waitFor("La publicación restringida retuvo la acción") { badge(false) == null }
        }
    }
}
