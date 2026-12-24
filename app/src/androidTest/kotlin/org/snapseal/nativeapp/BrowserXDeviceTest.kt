package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The test documents and their media are synthetic. */
@RunWith(AndroidJUnit4::class)
class BrowserXDeviceTest : BrowserPageHarness() {
    private val post = "https://x.com/Example/status/7012356"
    private val direct = "https://video.twimg.com/ext_tw_video/7012300/pu/vid/avc1/1280x720/local-fixture.mp4?tag=12"
    @Test fun sharedPostOpensItsRealNativeFormatsInOneTap() {
        val unrelated = article("9876543", video(direct.replace("7012300", "11111")), "Otra publicación")
        fixture("$post?s=20", unrelated + article("7012356", video(direct))) {
            waitFor("Falta el indicador de vídeo") { badge() != null }
            val automatic = scan(false).media.single().xVideo!!
            assertTrue(automatic.sources.isEmpty())
            val selected = scan().media.single().xVideo!!
            assertEquals(post, selected.post.url)
            assertEquals(direct, selected.sources.single().url)
            scenario.onActivity { a ->
                val button = checkNotNull(a.badge())
                val root = a.findViewById<View>(android.R.id.content)
                val position = IntArray(2)
                button.getLocationInWindow(position)
                assertTrue(position[0] + button.width / 2 > root.width / 2)
                val frame = button.parent as View
                assertEquals(a.dp(32), frame.width - button.right)
                assertEquals(a.dp(12), frame.height - button.bottom)
                assertEquals(a.dp(48), button.height)
                val label = button.all().filterIsInstance<TextView>().single { it.text.toString() == a.uiText("Descargar") }
                assertEquals(0, label.layout.getEllipsisCount(0))
                assertTrue(position[1] > root.height / 2)
                assertTrue(button.performClick())
            }
            waitFor("No se abrió la calidad de la publicación seleccionada") {
                val texts = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                texts.any { "Vídeo de prueba" in it } && texts.any { "720" in it } &&
                    texts.none { "Otra publicación" in it }
            }
        }
    }

    @Test fun tapBeforeTheFirstFrameIsDeliveredToTheSamePublicPostOnce() {
        fixture("$post?s=20", article("7012356", video(direct)), beforeLoad = {
            waitFor("No se ofrece la acción antes de recibir la página") { badge(false) != null }
            scenario.onActivity { a ->
                val trigger = checkNotNull(a.badge(false))
                assertTrue(trigger.performClick())
                assertTrue(trigger.performClick())
            }
        }) {
            waitFor("El primer toque se perdió antes de cargar el documento") {
                val texts = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                texts.count { "Vídeo de prueba" in it } == 1 && texts.any { "720" in it }
            }
        }
    }

    @Test fun tappingVideoOneBeforeThePageCanonicalizesDoesNotLoseItsSelection() {
        fixture("$post/video/1", article("7012356", video(direct)), beforeLoad = {
            waitFor("No apareció la flecha antes de la redirección") { badge(false) != null }
            scenario.onActivity { assertTrue(checkNotNull(it.badge(false)).performClick()) }
        }, delivered = post) {
            waitFor("Se perdió el vídeo al abrir el enlace permanente") {
                val shown = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                shown.count { "Vídeo de prueba" in it } == 1 && shown.any { "720p" in it }
            }
            scenario.onActivity { it.back() }
            waitFor("Un toque abrió más de un selector") { browser.isCurrent() }
        }
    }

    @Test fun anUnnumberedArticleNeverReceivesAnEarlierTapOnVideoTwo() {
        fixture("$post/video/2", article("7012356", video(direct)), beforeLoad = {
            waitFor("No apareció el acceso de descarga") { badge(false) != null }
            scenario.onActivity { assertTrue(checkNotNull(it.badge(false)).performClick()) }
        }, delivered = post) {
            waitFor("La publicación no terminó de abrir") { browser.active.entry.url == post && badge() != null }
            scenario.onActivity { assertTrue(browser.isCurrent()) }
        }
    }

    @Test fun changingThePostBeforeCommitDropsThePendingAction() {
        val target = "https://x.com/Example/status/999999"
        fixture(post, article("999999", video(direct), "Otra publicación"), beforeLoad = {
            waitFor("No se mostró la acción pendiente") { badge(false) != null }
            scenario.onActivity { a ->
                assertTrue(checkNotNull(a.badge(false)).performClick())
                browser.changed(target, "Cambio", false)
            }
        }, delivered = target) {
            waitFor("No se completó la navegación al segundo vídeo") {
                browser.active.entry.url == target && badge() != null
            }
            assertTrue(scan().media.single().item.url == target)
            scenario.onActivity { a ->
                assertFalse(a.nodes().filterIsInstance<TextView>().any {
                    it.text.toString() == a.uiText("Buscando formatos…") || "720p" in it.text
                })
            }
        }
    }

    @Test fun oneTapBeforeThePlayerMountsResolvesOnlyTheCurrentPost() {
        val other = article("999999", video(direct.replace("7012300", "7111111")), "Recomendación")
        val player = article("7012356", video(direct), "Vídeo tardío")
        fixture("$post?s=20", "<main></main>$other") {
            waitFor("Falta el botón de la publicación antes del vídeo") { badge(false) != null }
            assertTrue(scan().media.isEmpty())
            scenario.onActivity { a -> assertTrue(checkNotNull(a.badge(false)).performClick()) }
            waitFor("No se presentó la búsqueda nada más tocar") {
                nodes().filterIsInstance<TextView>().any { it.text.toString() == uiText("Buscando formatos…") }
            }
            evaluate("""document.querySelector('main').innerHTML=${JSONObject.quote(player)};""")
            waitFor("Se perdió la selección al insertar el reproductor") {
                val texts = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                texts.any { "Vídeo tardío" in it } && texts.any { "720" in it } &&
                    texts.none { "Recomendación" in it }
            }
        }
    }

    @Test fun firstTapWhileTheVideoStillHasABlobUsesItsLaterPublicSource() {
        val placeholder = article("7012356", video("blob:https://x.com/load"), "Publicación en carga")
        fixture("$post/video/1", placeholder) {
            waitFor("Falta el botón del vídeo en carga") { badge() != null }
            assertTrue(scan().media.single().xVideo!!.sources.isEmpty())
            scenario.onActivity { a -> assertTrue(checkNotNull(a.badge()).performClick()) }
            waitFor("Falta la espera de los formatos") {
                nodes().filterIsInstance<TextView>().any { it.text.toString() == uiText("Buscando formatos…") }
            }
            evaluate("""document.querySelector('video').src=${JSONObject.quote(direct)};""")
            waitFor("Se ignoró el nuevo origen del vídeo") {
                val texts = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                texts.any { "Publicación en carga" in it } && texts.any { "720" in it }
            }
        }
    }

    @Test fun openingAnotherPostBeforeThePlayerMountsCancelsThePendingLookup() {
        val other = article("999999", video(direct.replace("7012300", "7111111")), "Otro elemento")
        fixture(post, "<main></main>") {
            waitFor("Falta el botón del enlace") { badge(false) != null }
            scenario.onActivity { a -> assertTrue(checkNotNull(a.badge(false)).performClick()) }
            waitFor("No comenzó la espera de la publicación") {
                nodes().filterIsInstance<TextView>().any { it.text.toString() == uiText("Buscando formatos…") }
            }
            evaluate("""history.pushState({}, '', '/Example/status/999999');
                document.body.innerHTML=${JSONObject.quote(other)};""")
            waitFor("El selector de la publicación anterior no se cerró al navegar") {
                val texts = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                browser.isCurrent() && browser.active.entry.url.endsWith("/status/999999") && badge() != null &&
                    texts.none { "Otro elemento" in it || "720p" in it || it == getString(R.string.retry) ||
                        it == uiText("Buscando formatos…") }
            }
            assertEquals("999999", scan().media.single().xVideo!!.post.id)
        }
    }

    @Test fun singlePageSignInToPostRequiresAPublicRouteAndRemovalOfTheLoginForm() {
        val player = article("7012356", video(direct))
        fixture("https://x.com/i/flow/login", """<form><input type="password"></form><section>$player</section>""") {
            assertTrue(scan().blocked)
            evaluate("""history.pushState({}, '', '/Example/status/7012356?s=20');""")
            assertTrue(scan().blocked)
            // Simulate a sign-in that settles before the site dismisses its overlay.
            // No synthetic playback event should be needed to wake up discovery.
            SystemClock.sleep(700)
            evaluate("""document.querySelector('form').remove();""")
            waitFor("El inicio de sesión sin recarga no activó el vídeo") {
                cleanXShare(browser.active.entry.url) == post && badge() != null
            }
            assertEquals(direct, scan().media.single().xVideo!!.sources.single().url)
            evaluate("""history.pushState({}, '', '/messages');""")
            assertTrue(scan().blocked)
            waitFor("Los mensajes conservaron el botón público") { badge(false) == null }
        }
    }

    @Test fun signInToHomeThenOpeningAVideoYieldsItsQualityOnFirstTap() {
        val page = """
            <style>
              body{margin:0;color:#172431;background:#fff;font:16px sans-serif}
              nav,article{padding:18px;border-bottom:1px solid #e0e6eb}
              nav{font-size:20px;font-weight:bold}
              header{display:flex;align-items:center;gap:12px;margin-bottom:16px}
              small,aside{color:#536471;font-size:14px}
              header b{border-radius:50%;background:#172431;color:#ffcf25;padding:12px}
              [data-testid=videoPlayer]{margin:16px 0;position:relative;background:#172431;
                 border-radius:16px;overflow:hidden;color:white}
              video{display:block;width:100%;height:auto;aspect-ratio:16/9}
              span{position:absolute;inset:0;display:grid;place-content:center;font-size:36px;
                 background:linear-gradient(140deg,#10293a,#245773);pointer-events:none}
              label{position:absolute;left:16px;bottom:14px;font-size:13px;color:#c8dbed}
              a{color:inherit;text-decoration:none}
            </style>
            <nav>Publicación de prueba</nav>
            <article data-testid="tweet">
              <header><b>SS</b><div><strong>SnapSeal</strong><br><small>@Example</small></div></header>
              <div data-testid="tweetText">Vídeo de ejemplo</div>
              <div data-testid="videoPlayer">${video(direct)}<span>▶</span><label>720p</label></div>
              <aside><a href="/Example/status/7012356"><time>12:00</time></a> · Simulación local sin red</aside>
            </article>"""
        fixture("https://x.com/i/flow/login", """<form><input type="password"></form><main></main>""") {
            assertTrue(scan().blocked)
            evaluate("""document.querySelector('form').remove();history.replaceState({}, '', '/home');""")
            waitFor("No se salió de la pantalla de acceso") { browser.active.entry.url.endsWith("/home") }
            evaluate("""history.pushState({}, '', '/Example/status/7012356/video/1');
                document.querySelector('main').innerHTML=${JSONObject.quote(page)};""")
            waitFor("Falta la acción después de abrir el vídeo desde Inicio") {
                browser.active.entry.url.endsWith("/video/1") && badge() != null
            }
            fun capture(name: String) {
                if (InstrumentationRegistry.getArguments().getString("xScreens") != "true") return
                SystemClock.sleep(500)
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { it.captureTestView(name) }
            }
            capture("x-publicacion-local")
            scenario.onActivity { assertTrue(checkNotNull(it.badge()).performClick()) }
            waitFor("El primer toque no abrió los formatos de este vídeo") {
                val texts = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                texts.any { "Vídeo de ejemplo" in it } && texts.any { "720p" in it }
            }
            capture("x-formatos-local")
        }
    }

    @Test fun delayedBlobAfterLoginNavigationIsNotAPhotoOrAnotherPost() {
        val player = article("7012356", video("blob:https://x.com/local-object"))
        fixture("https://x.com/home", """<div id="list"></div>""") {
            evaluate("""history.pushState({}, '', '/Example/status/7012356/video/1?s=46');
                setTimeout(function(){document.getElementById('list').innerHTML=${org.json.JSONObject.quote(player)};},740);""")
            waitFor("El cambio de publicación sin recarga no activó el botón") {
                cleanXShare(browser.active.entry.url).endsWith("/video/1") && badge() != null
            }
            val media = scan().media.single()
            assertEquals("$post/video/1", media.item.url)
            assertTrue(media.xVideo!!.sources.isEmpty())
            assertTrue(media.embedded)
            evaluate("""history.pushState({}, '', '/Example/status/88888');
                document.getElementById('list').textContent='';""")
            waitFor("La publicación anterior se mantuvo tras navegar") {
                browser.active.entry.url.endsWith("/88888") && badge() == null
            }
            assertTrue(scan().media.isEmpty())
        }
    }

    @Test fun expandedPostWithoutATimestampCanBeMatchedByItsOwnMediaLink() {
        val target = """<article><div style="background-image:url('https://pbs.twimg.com/ext_tw_video_thumb/7012300/pu/img/local.jpg')">
            ${video(direct)}</div><a href="/Example/status/7012356/media_tags">Ver</a></article>"""
        val other = """<article>${video(direct)}<a href="https://example.org/Example/status/7012356">Ver</a></article>"""
        fixture(post, target + other) {
            waitFor("El artículo no tiene hora, pero sí un enlace propio") { badge() != null }
            val selected = scan().media.single()
            assertEquals(post, selected.item.url)
            assertTrue("Portada del reproductor", selected.item.cover.contains("7012300/pu/img/local"))
            assertEquals(direct, selected.xVideo!!.sources.single().url)
        }
    }

    @Test fun returningFromASignInOverlayHiddenByCssResumesThePlayerWithoutAScroll() {
        val player = article("7012356", video(direct))
        val cover = """<style>.dismissed{display:none}</style><section id="gate"><form><input type="password"></form></section>"""
        fixture("https://x.com/i/flow/login", cover + player) {
            evaluate("""history.pushState({}, '', '/Example/status/7012356');""")
            assertTrue(scan().blocked)
            SystemClock.sleep(1_100)
            evaluate("""document.querySelector('#gate').classList.add('dismissed');""")
            waitFor("El formulario oculto dejó la publicación sin flecha") {
                browser.active.entry.url == post && badge() != null
            }
            assertEquals(post, scan().media.single().item.url)
            evaluate("""document.querySelector('#gate').classList.remove('dismissed');""")
            waitFor("El formulario de acceso visible conservó el botón") { badge(false) == null }
            assertTrue(scan().blocked)
            evaluate("""document.querySelector('#gate').classList.add('dismissed');""")
            waitFor("El segundo cierre del formulario dejó la publicación sin flecha") {
                browser.active.entry.url == post && badge() != null
            }
            scenario.onActivity { assertTrue(checkNotNull(it.badge()).performClick()) }
            waitFor("Tras cerrar el formulario se perdió la calidad") {
                nodes().filterIsInstance<TextView>().any { "720p" in it.text }
            }
        }
    }

    @Test fun aScrolledTimelineRetainsOnlyTheVisiblePlayerBeyondRecycledRows() {
        val previous = (1000..1059).joinToString("") { article("$it", video("blob:before")) }
        val following = (2000..2059).joinToString("") { article("$it", video("blob:after")) }
        val target = article("7012356", video(direct))
        fixture("https://x.com/home",
            """<div hidden>$previous</div><section id="selected" style="display:none">$target</section><div hidden>$following</div>""") {
            assertTrue(scan().media.isEmpty())
            SystemClock.sleep(900)
            evaluate("""document.querySelector('#selected').style.display='block';""")
            waitFor("El vídeo entre filas recicladas no apareció") { badge() != null }
            val selected = scan().media.single()
            assertEquals(post, selected.item.url)
            assertEquals(direct, selected.xVideo!!.sources.single().url)
            evaluate("""document.querySelector('#selected').style.display='none';""")
            waitFor("Quedó un contador sin vídeo visible") { badge(false) == null }
        }
    }

    @Test fun aPlayerAddedToASettledFeedIsDetectedAndRemovedWithoutReloading() {
        val inserted = article("7012356", video(direct))
        fixture("https://x.com/home", """<section id="timeline"></section>""") {
            waitFor("Falta el perfil de la página") { browser.active.entry.url.endsWith("/home") }
            evaluate("""setTimeout(function(){document.querySelector('section').innerHTML=${org.json.JSONObject.quote(inserted)};},600);""")
            waitFor("El nuevo elemento del feed no activó el botón") { badge() != null }
            assertEquals(post, scan().media.single().item.url)
            evaluate("""document.getElementById('timeline').replaceChildren();""")
            waitFor("El feed vacío conservó el vídeo reciclado") { badge(false) == null }
        }
    }

    @Test fun aTimelinePlayerIsActionableBeforeAllPageResourcesFinish() {
        val player = article("7012356", video(direct))
        fixture("https://x.com/home", "<section></section>", beforeFinish = true) {
            SystemClock.sleep(500)
            evaluate("""document.querySelector('section').innerHTML=${JSONObject.quote(player)};""")
            waitFor("El vídeo depende del final de carga de la página") { badge() != null }
            scenario.onActivity { assertTrue(checkNotNull(it.badge()).performClick()) }
            waitFor("No se pudo abrir el vídeo antes del fin de carga") {
                nodes().filterIsInstance<TextView>().any { "720" in it.text }
            }
        }
    }

    @Test fun signInCanBecomeAPublicPostBeforeTheDocumentLoadEvent() {
        val form = """<form><input type="password"></form>"""
        fixture("https://x.com/i/flow/login", form + article("7012356", video(direct)), beforeFinish = true) {
            assertTrue(scan().blocked)
            evaluate("""history.pushState({}, '', '/Example/status/7012356');""")
            assertTrue(scan().blocked)
            SystemClock.sleep(900)
            evaluate("""document.querySelector('form').remove();""")
            waitFor("Falta la acción tras cambiar la ruta sin recibir el final de carga") {
                browser.active.entry.url == post && badge() != null
            }
            assertEquals(direct, scan().media.single().xVideo!!.sources.single().url)
        }
    }

    @Test fun aLateReelBeforeTheDocumentLoadEventCanAnnounceItsPost() {
        val page = "https://www.instagram.com/"
        val clip = """<article><a href="/reel/Video01/"><time>Hoy</time></a>
            <video width="250" height="140" src="blob:https://www.instagram.com/example"></video></article>"""
        fixture(page, "<main></main>", beforeFinish = true) {
            SystemClock.sleep(500)
            evaluate("""document.querySelector('main').innerHTML=${JSONObject.quote(clip)};""")
            waitFor("Falta la acción de un Reel incorporado durante la carga") { badge() != null }
            assertEquals(page + "reel/Video01", scan().media.single().item.url)
        }
    }

    @Test fun aLongFeedCanMatchTheCurrentBlobAfterTheBrowserTimingBufferFills() {
        val poster = "https://pbs.twimg.com/ext_tw_video_thumb/7012300/pu/img/only.jpg"
        val master = "https://video.twimg.com/ext_tw_video/7012300/pu/pl/full.m3u8?tag=8"
        val html = """<script>
            window.PerformanceObserver=class {
                constructor(callback){this.callback=callback;}
                observe(option){if(option.type==='resource') window.simulate=this.callback;}
            };
            performance.clearResourceTimings();
        </script><form hidden><input type="password"></form>""" + article("7012356",
            """<video src="blob:https://x.com/player" width="320" height="180" poster="$poster"></video>""")
        fixture("https://x.com/home", html) {
            waitFor("No apareció el vídeo de la sesión larga") { badge() != null }
            assertTrue(scan().media.single().xVideo!!.sources.isEmpty())
            evaluate("""window.simulate({getEntries:()=>[
                {name:'${master.replace("7012300", "9999999")}'},
                {name:'$master&token=untrusted'},
                {name:'https://video.twimg.com/ext_tw_video/7012300/pu/pl/320x180/chunk.m3u8'},
                {name:'$master'},{name:'$direct'}]});""")
            assertTrue(scan(false).media.single().xVideo!!.sources.isEmpty())
            val selected = scan().media.single().xVideo!!
            assertEquals(setOf(master, direct), selected.sources.map { it.url }.toSet())
            evaluate("""const v=document.querySelector('video');
                v.poster='${poster.replace("7012300","7999999")}';""")
            assertTrue(scan().media.single().xVideo!!.sources.isEmpty())
            evaluate("""const v=document.querySelector('video'); v.replaceWith(v.cloneNode(true));
                document.querySelector('video').poster='$poster';""")
            assertTrue(scan().media.single().xVideo!!.sources.isEmpty())
            evaluate("""const p=document.querySelector('article');p.dataset.private='true';
                window.simulate({getEntries:()=>[{name:'$direct'}]});delete p.dataset.private;""")
            assertTrue(scan().media.single().xVideo!!.sources.isEmpty())
            evaluate("""const gate=document.querySelector('form');gate.hidden=false;
                window.simulate({getEntries:()=>[{name:'$direct'}]});gate.hidden=true;""")
            assertTrue(scan().media.single().xVideo!!.sources.isEmpty())
            evaluate("""history.pushState({}, '', '/messages');
                window.simulate({getEntries:()=>[{name:'$master'}]});history.pushState({}, '', '/home');""")
            assertTrue(scan().media.single().xVideo!!.sources.isEmpty())
        }
    }

    @Test fun separateTimeAndPlayerCardsBelongToOneExpandedPostOnly() {
        val modal = """
            <div role="dialog">
              <article data-testid="tweet"><div data-testid="videoPlayer">${video(direct)}</div></article>
              <footer><a href="$post/video/1"><time>12</time></a></footer>
            </div>"""
        fixture("https://x.com/home", modal) {
            val initial = scan().media.singleOrNull()?.xVideo
            assertNotNull("La hora del vídeo está en el pie del visor", initial)
            assertEquals("$post/video/1", initial!!.post.url)
            assertEquals(direct, initial.sources.single().url)
            waitFor("Falta la acción en el visor abierto desde Inicio") { badge() != null }
            evaluate("""document.querySelector('footer').insertAdjacentHTML('beforeend',
               '<a href="/Other/status/999888">Otro vídeo</a>');""")
            assertTrue(scan().media.isEmpty())
            waitFor("Quedó una acción con dos identidades posibles") { badge(false) == null }
        }
    }

    @Test fun statusWithAnUnlinkedTimestampAndMatchingCanonicalIgnoresQuotedLinks() {
        val markup = """
            <link rel="canonical" href="$post">
            <main><article data-testid="tweet">
              <div data-testid="tweetText">Título del vídeo principal</div>
              <div data-testid="videoPlayer">${video(direct)}</div>
              <div role="link"><a href="/Other/status/999888"><time>14</time></a>
                ${video(direct.replace("7012300", "9912200"))}</div>
              <time datetime="2025-02-01T14:30:00Z">15</time>
            </article></main>"""
        fixture(post, markup) {
            val selected = scan().media.singleOrNull()?.xVideo
            assertNotNull("El tuit abierto tiene hora propia sin enlace", selected)
            assertEquals(direct, selected!!.sources.single().url)
            assertEquals(post, selected.post.url)
            evaluate("""document.querySelector('link').href='/Other/status/999888';""")
            assertTrue(scan().media.isEmpty())
            evaluate("""document.querySelector('link').href='$post';
                document.querySelector('main').insertAdjacentHTML('beforeend',
                '<article data-testid="tweet"><time datetime="2025-02-01T14:31:00Z">16</time></article>');""")
            assertTrue(scan().media.isEmpty())
        }
    }

    @Test fun aNestedQuoteIsNotTheOwnerOfTheVideoInItsParent() {
        val markup = """
            <article data-testid="tweet">
              <div data-testid="videoPlayer">${video(direct)}</div>
              <div role="link"><a href="/Other/status/999888"><time>14</time></a></div>
            </article>"""
        fixture("https://x.com/home", markup) {
            assertTrue("Se asoció un vídeo al tuit citado", scan().media.isEmpty())
            evaluate("""document.querySelector('article').insertAdjacentHTML('beforeend',
                '<a href="$post"><time>15</time></a>');""")
            waitFor("No se asoció la hora del artículo principal") { badge() != null }
            assertEquals(post, scan().media.single().item.url)
        }
    }

    @Test fun expandedFeedPortalUsesOneVisiblePostAndNeverChoosesBetweenTwoOwners() {
        val player = """<div role="dialog" aria-modal="true">${video(direct)}<div id="links"></div></div>"""
        fixture("https://x.com/home", article("9912212", video(direct.replace("7012300","9912200"))) + player) {
            assertTrue(scan().media.isEmpty())
            evaluate("""const a=document.createElement('a');
                a.href='$post/video/1';a.textContent='Abrir publicación';document.getElementById('links').append(a);""")
            waitFor("El visor sin recarga no recibió el enlace tardío") { badge() != null }
            val selected = scan().media.single().xVideo!!
            assertEquals("$post/video/1", selected.post.url)
            assertEquals(direct, selected.sources.single().url)
            evaluate("""document.getElementById('links').insertAdjacentHTML('beforeend',
                '<a href="/Other/status/9922218">Otro</a>');""")
            waitFor("Un visor ambiguo conservó la publicación anterior") { badge(false) == null }
            assertTrue(scan().media.isEmpty())
        }
    }

    @Test fun visiblePosterWithoutAVisibleVideoWaitsForItsOwnSource() {
        val poster = "https://pbs.twimg.com/ext_tw_video_thumb/7012300/pu/img/local.jpg"
        val hidden = video(direct.replace("7012300","7123988")).replace("<video ", """<video style="display:none" """)
        fixture("https://x.com/home", article("7012356", """<img width="280" height="160" src="$poster">$hidden""")) {
            waitFor("No se reconoció la portada del vídeo") { badge() != null }
            val cover = scan().media.single().xVideo!!
            assertEquals(post, cover.post.url)
            assertEquals(poster, cover.clip.cover)
            assertTrue(cover.sources.isEmpty())
            evaluate("""const v=document.querySelector('video');v.removeAttribute('style');v.src='$direct';""")
            assertEquals(direct, scan().media.single().xVideo!!.sources.single().url)
            evaluate("""document.body.setAttribute('data-private','true');""")
            waitFor("La vista privada retuvo la flecha") { badge(false) == null }
        }
    }

    @Test fun mixedPostIncludesThePhotoActionAlongsideTheOnlyVideo() {
        val cover = "https://pbs.twimg.com/media/fixture.jpg"
        val clip = video(direct) + """<a href="$post/photo/2"><img width="280" height="160" src="$cover"></a>"""
        fixture(post, article("7012356", clip)) {
            waitFor("Falta el vídeo del adjunto mixto") { badge() != null }
            evaluate("""const img=document.querySelector('img');
                Object.defineProperty(img,'naturalWidth',{value:640});
                Object.defineProperty(img,'naturalHeight',{value:360});""")
            val result = scan()
            assertEquals(cover, result.pictures.single().cover)
            assertEquals(post, result.media.single().item.url)
            scenario.onActivity { a -> assertTrue(checkNotNull(a.badge()).performClick()) }
            waitFor("El panel debe incluir el vídeo y la galería") {
                val words = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                words.any { "720" in it } && words.any { uiText("Fotos de la publicación") in it }
            }
        }
    }

    @Test fun publicVideoKeepsOneReachableActionInFullscreenAndOnReturn() {
        fixture(post, article("7012356", video(direct))) {
            waitFor("No se detectó el reproductor") { badge() != null }
            var hidden = 0
            lateinit var button: View
            scenario.onActivity { a ->
                button = checkNotNull(a.badge())
                browser.showVideo(FrameLayout(a), WebChromeClient.CustomViewCallback { hidden++ })
            }
            waitFor("El reproductor ocultó la descarga") {
                val container = button.parent as? View ?: return@waitFor false
                badge() === button && container.height - button.bottom == dp(80) &&
                    container.width - button.right == dp(32) && button.height == dp(48)
            }
            assertEquals(post, scan().media.single().item.url)
            scenario.onActivity { browser.hideVideo() }
            waitFor("La descarga no volvió al navegador") {
                val container = button.parent as? View ?: return@waitFor false
                badge() === button && container.height - button.bottom == dp(12)
            }
            assertEquals(1, hidden)
        }
    }

    @Test fun individualAlbumLinksRemainSeparateAndIgnoreTheFloatingRecommendation() {
        val other = direct.replace("7012300", "7777700")
        val album = """<article><a href="$post/analytics">Estadísticas</a>
           <a href="$post/video/1">${video(direct)}</a>
           <a href="$post/video/2">${video(other)}</a>
           </article>${video(direct.replace("7012300", "8888800"))}"""
        fixture(post, album) {
            waitFor("Faltan adjuntos en la publicación") { badge() != null }
            val attachments = scan().media.mapNotNull { it.xVideo }.associateBy { it.post.slot }
            assertEquals(setOf(1, 2), attachments.keys)
            assertEquals(direct, attachments.getValue(1).sources.single().url)
            assertEquals(other, attachments.getValue(2).sources.single().url)
            evaluate("""history.pushState({}, '', '/Example/status/7012356/video/2');""")
            val selected = scan().media.single().xVideo!!
            assertEquals("$post/video/2", selected.post.url)
            assertEquals(other, selected.sources.single().url)
        }
    }

    @Test fun albumOpensInTheFormatSheetAndChangesQualityWithTheSelectedVideo() {
        val other = direct.replace("7012300", "7777700").replace("1280x720", "640x360")
        val clips = """<article><a href="$post/analytics">Estadísticas</a>
            <a href="$post/video/3">${video(other)}</a>
            <a href="$post/video/1">${video(direct)}</a></article>"""
        val queue = InstrumentationRegistry.getInstrumentation().targetContext.app.queue
        val before = queue.items.value.map { it.id }
        fixture(post, clips) {
            waitFor("Falta el contador de la publicación") { badge() != null }
            scenario.onActivity { a -> assertTrue(checkNotNull(a.badge()).performClick()) }
            waitFor("Falta el carrusel de formatos") {
                controlNamed(uiText("Vídeo 1"))?.isSelected == true &&
                    controlNamed(uiText("Vídeo 3")) != null && controlNamed(uiText("Descargar varios")) != null
            }
            scenario.onActivity { a ->
                assertNull(a.controlNamed(a.uiText("Vídeo 2")))
                assertTrue(a.nodes().filterIsInstance<TextView>().any { "720" in it.text })
                a.press(a.uiText("Vídeo 3"))
            }
            waitFor("La calidad no corresponde al tercer adjunto") {
                controlNamed(uiText("Vídeo 3"))?.isSelected == true &&
                    nodes().filterIsInstance<TextView>().any { "360" in it.text }
            }
            scenario.onActivity { a -> a.back() }
        }
        assertEquals(before, queue.items.value.map { it.id })
    }

    @Test fun twoUnnumberedPlayersMustNotSilentlyPickTheFirstFile() {
        fixture(post, article("7012356", video(direct) + video(direct.replace("7012300", "7777700")))) {
            val item = scan().media.single().xVideo!!
            assertEquals(post, item.post.url)
            assertNull(item.document())
        }
    }


    @Test fun aPublicSnackVideoWithAnEncodedHandleSurvivesAFeedTransition() {
        val target = "https://www.snackvideo.com/%40Sample/video/5200118821521811369"
        val row = """<article><a href="$target"><time>Today</time></a>${video("blob:https://www.snackvideo.com/fixture")}</article>"""
        fixture("https://www.snackvideo.com/", row) {
            waitFor("Falta el contador de SnackVideo") { badge() != null }
            val first = scan().media.single()
            assertTrue(first.fromPost)
            val key = playerPublication(target)!!.key
            assertEquals(key, playerPublication(first.item.url)?.key)
            evaluate("""history.pushState({}, '', '$target');""")
            waitFor("No cambió la ruta") { playerPublication(browser.active.entry.url)?.key == key }
            assertEquals(key, playerPublication(checkNotNull(scan().publication))?.key)
        }
    }

    @Test fun publicAudioAndVideoPlayersResolveOnlyTheirOwnArticle() {
        val videoPage = "https://www.pinterest.com/pin/7654321"
        val other = """<article><a href="/pin/8888888"><time>otro</time></a>${video(direct)}</article>"""
        val own = """<article><a href="/pin/7654321"><time>yo</time></a>${video("blob:https://www.pinterest.com/test")}</article>"""
        fixture(videoPage, other + own) {
            waitFor("No se reconoció el pin actual") { badge() != null }
            val result = scan()
            assertEquals(videoPage, result.media.single().item.url)
            assertEquals(videoPage, result.publication)
        }
        val track = "https://www.palcomp3.com.br/sample/cancao/"
        fixture(track, """<audio preload="none" controls src="blob:https://www.palcomp3.com.br/player"></audio>""") {
            waitFor("No se reconoció la pista") { badge() != null }
            val item = scan().media.single()
            assertTrue(item.fromPost && item.audio)
            assertEquals(track, item.item.url)
            evaluate("""document.querySelector('audio').setAttribute('controlslist','nodownload');""")
            waitFor("La pista restringida mantuvo el botón") { badge(false) == null }
            assertTrue(scan().blocked)
        }
    }

    @Test fun canonicalPalcoRecordingOffersItsPageBeforeAudioIsCreated() {
        val page = "https://www.palcomp3.com.br/orquestra/noite/"
        val body = """<link rel="canonical" href="$page">
            <script type="application/ld+json">{"@type":"MusicRecording","name":"Noite"}</script>"""
        fixture(page, body) {
            evaluate("document.title='Noite - Orquestra';")
            waitFor("No se reconoció la ficha de Palco") { badge() != null }
            val track = scan().media.single()
            assertTrue(track.fromPost && track.audio)
            assertEquals(page, track.item.url)
            evaluate("document.title='Otra canción';")
            assertTrue(scan().media.isEmpty())
            evaluate("""document.title='Noite - Orquestra';
                const node=document.querySelector('script[type="application/ld+json"]');
                node.textContent=JSON.stringify({...JSON.parse(node.textContent),downloadAllowed:false});""")
            assertTrue(scan().blocked)
        }
    }

    @Test fun aMatchingCanonicalPageCanAnnounceADeferredMediaObject() {
        val page = "https://www.icc-cricket.com/videos/home-run"
        val metadata = """<link rel="canonical" href="$page">
            <script type="application/ld+json">{"@type":"VideoObject","url":"$page","name":"Example",
            "embedUrl":"https://player.example.org/video/456","duration":"PT45S"}</script>"""
        fixture(page, metadata) {
            waitFor("Falta la declaración de vídeo de la ficha") { badge() != null }
            assertEquals(page, scan().media.single().item.url)
            evaluate("""document.querySelector('link').href='/videos/another-clip';""")
            assertTrue(scan().media.isEmpty())
            evaluate("""document.querySelector('link').href=${JSONObject.quote(page)};
                const s=document.querySelector('script');
                s.textContent=JSON.stringify({...JSON.parse(s.textContent),isAccessibleForFree:false});""")
            assertTrue(scan().blocked)
        }
    }

    @Test fun aDeclaredVideoMustBelongToTheSelectedPage() {
        val page = "https://www.metatube.com/en/videos/234567/clip"
        val markup = """<link rel="canonical" href="$page"><meta property="og:type" content="video.other">
            <meta property="og:video" content="https://www.metatube.com/en/videos/765432/wrong">"""
        fixture(page, markup) {
            assertTrue(scan(false).media.isEmpty())
            evaluate("""document.querySelector('meta[property="og:video"]').content='https://player.example.org/media.mp4';""")
            assertEquals(page, scan().media.single().item.url)
            evaluate("""document.querySelector('meta[property="og:video"]').content='https://other.example/v.m3u8?token=123';""")
            assertTrue(scan().media.isEmpty())
        }
    }

    @Test fun aDynamicReelKeepsOnlyThePublicPostAndClearsItsCountInMessages() {
        val page = "https://www.instagram.com/"
        val clip = """<article><a href="/reel/Video01/?igsh=public"><time>Hoy</time></a>
            <video width="250" height="140" src="blob:https://www.instagram.com/example"></video></article>"""
        fixture(page, """<section id="list"></section>""") {
            evaluate("""document.getElementById('list').innerHTML=${JSONObject.quote(clip)};""")
            waitFor("No apareció el contador del Reel") { badge() != null }
            assertEquals(page + "reel/Video01", scan().media.single().item.url)
            evaluate("""history.pushState({}, '', '/reel/Video01/?igsh=public');""")
            waitFor("La navegación mantuvo la portada") { browser.active.entry.url == page + "reel/Video01" }
            val post = scan().media.single()
            assertTrue(post.fromPost)
            assertFalse(post.item.url.contains("igsh"))
            evaluate("""history.pushState({}, '', '/');""")
            waitFor("La vuelta al inicio conservó el permalink") { browser.active.entry.url == page }
            assertEquals(page, scan().renderedPage)
            evaluate("""history.pushState({}, '', '/direct/inbox/');""")
            waitFor("El reproductor anterior continuó activo") { badge(false) == null }
            assertTrue(scan().blocked)
        }
    }

    @Test fun publicPostWithABlobResolvesToItsOwnServiceAndNoOtherArticle() {
        val examples = listOf(
            "https://www.facebook.com/watch?v=123456", "https://www.tiktok.com/@author/video/123456",
            "https://www.threads.com/@author/post/abcdef", "https://bsky.app/profile/name.example/post/abc123",
            "https://www.dailymotion.com/video/xabc123", "https://vimeo.com/12345678",
            "https://www.twitch.tv/videos/6528877", "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
        )
        for (url in examples) {
            val source = java.net.URI(url)
            val markup = """<video width="300" height="180" preload="none"
                src="blob:https://${source.host}/example"></video>"""
            fixture(url, markup) {
                val row = scan().media.singleOrNull()
                assertNotNull(url, row)
                assertTrue(url, checkNotNull(row).fromPost)
                assertEquals(url, embedTarget(url)?.key, embedTarget(row.item.url)?.key)
                evaluate("""document.querySelector('video').setAttribute('controlslist','nodownload');""")
                assertTrue(url, scan().blocked)
            }
        }
    }

    @Test fun theSelectedFacebookReelDoesNotUseAnUnrelatedVisibleRecommendation() {
        val post = "https://www.facebook.com/reel/123456"
        val other = "https://www.facebook.com/reel/999999"
        val both = """<article><a href="$other"><time>Otro</time></a>${video(direct)}</article>
            <article><a href="$post"><time>Este</time></a>${video("blob:https://www.facebook.com/two")}</article>"""
        fixture(post, both) {
            val detected = scan().media.single()
            assertTrue(detected.fromPost)
            assertEquals(post, detected.item.url)
            evaluate("""document.querySelectorAll('article')[1].setAttribute('data-private','true');""")
            assertTrue(scan().blocked)
        }
    }

    @Test fun aDeferredReelNeedsItsOwnPublicCanonicalCoverAndNoGate() {
        val page = "https://www.instagram.com/reel/One123"
        val metadata = """<link rel="canonical" href="/p/One123/">
            <meta property="og:image" content="https://example.org/cover.jpg">"""
        fixture(page, metadata) {
            waitFor("No apareció el Reel antes de iniciar el vídeo") { badge() != null }
            assertEquals(page, scan().media.single().item.url)
            evaluate("""document.querySelector('link').href='/p/Other123/';""")
            assertTrue(scan().media.isEmpty())
            evaluate("""document.querySelector('link').href='/p/One123/';
                document.body.setAttribute('data-private','true');""")
            assertTrue(scan().blocked)
        }
    }

    @Test fun typedMusicAndArticleRoutesKeepThePublisherIdentityAcrossWebView() {
        val urls = listOf("https://music.youtube.com/watch?v=DbCvuSGfR3Y",
            "https://www.4shared.com/mp3/demo-id/Example",
            "https://mthai.com/entertainment/282261.html",
            "https://funnyordie.com/studio/digital/demo",
            "https://v.youku.com/v_show/id_XNTg1Mzk2NzcxNg==.html",
            "https://play.tudou.com/v_show/id_XNTIwMzUwNTIyNA==.html",
            "https://www.iqiyi.com/v_23zebd84g9w.html")
        for ((i, page) in urls.withIndex()) {
            val media = if (i < 2) """<audio controls src="blob:play" preload="none"></audio>""" else video("blob:play")
            fixture(page, media) {
                waitFor("Falta el contador de $page") { badge() != null }
                val selected = scan().media.single()
                assertEquals(page, selected.item.url)
                assertEquals(i < 2, selected.audio)
                evaluate("""document.body.dataset.loginRequired='true';""")
                assertTrue(scan().blocked)
            }
        }
    }

    @Test fun aDriveFileUsesOnlyItsViewerAndRejectsConfirmationPagesAndPrivateSharingKeys() {
        val page = "https://drive.google.com/file/d/0123456789abcDE/view"
        val file = """<link rel="canonical" href="$page"><video width="320" height="200" src="blob:viewer"></video>
            <img width="140" height="140" src="https://example.org/private-avatar.png">"""
        fixture("$page?usp=sharing", file) {
            waitFor("Falta la ficha de archivo") { badge() != null }
            val result = scan()
            assertEquals(page, result.media.single().item.url)
            assertTrue(result.pictures.isEmpty())
            evaluate("""document.body.insertAdjacentHTML('beforeend','<form id="download-form"></form>');""")
            assertTrue(scan().blocked)
            evaluate("""document.querySelector('form').remove();
                document.querySelector('link').href='https://drive.google.com/file/d/OtherFile123456/view';""")
            assertTrue(scan().blocked)
        }
        fixture("$page?resourcekey=example", file) {
            assertTrue(scan().blocked)
            assertTrue(scan().media.isEmpty())
        }
    }

    @Test fun aPublisherFrameHasToBelongToTheCurrentArticleAndCannotPromoteAds() {
        for (page in listOf("https://blog.4shared.com/about/", "https://www.hq.vevo.com/vevo-101",
            "https://mthai.com/entertainment/282261.html")) {
            fixture(page, """<link rel="canonical" href="$page"><main>
                <iframe width="300" height="180" src="https://www.youtube-nocookie.com/embed/aqz-KE-bpKQ"></iframe></main>""") {
                waitFor("El reproductor no declaró la publicación $page") { badge() != null }
                assertEquals(playerPublication(page)?.key, playerPublication(scan().media.single().item.url)?.key)
                evaluate("""document.querySelector('main').dataset.ad='true';""")
                assertTrue(scan(false).media.isEmpty())
                evaluate("""delete document.querySelector('main').dataset.ad;
                    document.querySelector('iframe').src='https://www.youtube.com.invalid/embed/aqz-KE-bpKQ';""")
                assertTrue(scan(false).media.isEmpty())
                evaluate("""document.querySelector('iframe').src='https://www.youtube.com/embed/aqz-KE-bpKQ';
                    document.querySelector('link').href='https://example.org/other';""")
                assertTrue(scan(false).media.isEmpty())
            }
        }
    }

    @Test fun musicPreviewPagesHaveAnInformationActionInsteadOfAnAudioDownload() {
        val pages = listOf("https://open.spotify.com/track/0123456789012345678901",
            "https://www.shazam.com/song/123456/demo", "https://www.deezer.com/track/123456",
            "https://play.anghami.com/song/123456", "https://tidal.com/browse/track/123456")
        for (page in pages) {
            fixture(page, """<audio controls preload="none" src="https://example.org/demo.mp3"></audio>""") {
                waitFor("El avance ofreció una descarga") {
                    badge(false) == null && nodes().any {
                        it.isClickable && it.contentDescription?.toString() == uiText("Ver ficha")
                    }
                }
                scenario.onActivity { a ->
                    val button = a.nodes().first { it.contentDescription?.toString() == a.uiText("Ver ficha") }
                    assertTrue(button.performLongClick())
                }
                waitFor("Se perdió la revisión manual de la ficha") {
                    val rows = nodes().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                    rows.contains(uiText("Ficha musical")) && rows.none { "demo.mp3" in it }
                }
            }
        }
    }

    @Test fun deferredThreadsVideoUsesBothThePostAndItsAuthor() {
        val page = "https://www.threads.com/@sample/post/Clip123"
        val declarations = """<link rel="canonical" href="$page">
            <script type="application/json" id="meta">{"require":[[{"posts":[
            {"code":"Other123","user":{"username":"sample"},"media_type":2,"video_versions":[{"width":640}]},
            {"code":"Clip123","user":{"username":"Sample"},"carousel_media":[
              {"media_type":1},{"media_type":2,"video_versions":[{"width":1280}]}]}
            ]}]]}</script>"""
        fixture(page, declarations) {
            waitFor("No apareció la pista de la publicación de Threads") { badge() != null }
            assertEquals(page, scan().media.single().item.url)
            evaluate("""const data=document.getElementById("meta");
                data.textContent=data.textContent.replace('Sample','Stranger');""")
            assertTrue(scan().media.isEmpty())
            evaluate("""const data=document.getElementById("meta");
                data.textContent=data.textContent.replace('"Stranger"','"sample","is_private":true');""")
            assertTrue(scan().blocked)
        }
    }

    @Test fun shortPeerTubeCanonicalRequiresAnExplicitPlayerOfTheLongId() {
        val id = "9c9de5e8-0a1e-484a-b099-e80766180a6d"
        val page = "https://framatube.org/videos/watch/$id"
        val alias = "https://framatube.org/w/kkGMgK9ZtnKfYAgnEtQxbv"
        val body = """<link rel="canonical" href="$alias"><meta property="og:url" content="$alias">
            <meta property="og:type" content="video.other">
            <meta property="og:video" id="embed" content="https://framatube.org/videos/embed/$id">"""
        fixture(page, body) {
            waitFor("No se reconoció la referencia del reproductor") { badge() != null }
            assertEquals(id, scan().media.single().item.url.substringAfterLast('/'))
            evaluate("""const e=document.getElementById('embed');e.content='https://framatube.org/videos/embed/kkGMgK9ZtnKfYAgnEtQxbv';""")
            assertEquals(id, scan().media.single().item.url.substringAfterLast('/'))
            evaluate("""const alias='/w/kkGMgK9ZtnKfYAgnEtQxbw';
                document.querySelector('link').href=alias;
                document.querySelector('meta[property="og:url"]').content='https://framatube.org'+alias;""")
            assertTrue(scan().media.isEmpty())
            evaluate("""document.querySelector('link').href='$alias';
                document.querySelector('meta[property="og:url"]').content='$alias';
                document.getElementById('embed').content='https://framatube.org/videos/embed/another_long_public_id';""")
            assertTrue(scan().media.isEmpty())
            evaluate("""document.getElementById('embed').content='https://example.org/videos/embed/$id';""")
            assertTrue(scan().media.isEmpty())
        }
    }

    @Test fun aDeferredDailyPlayerCannotTakeOverAnUnrelatedCanonical() {
        val page = "https://www.dailymotion.com/video/xabc123"
        val body = """<link rel="canonical" href="$page">
            <iframe width=280 height=160 src="https://geo.dailymotion.com/player/test.html"></iframe>"""
        fixture(page, body) {
            waitFor("No se ofreció la publicación de Dailymotion") { badge() != null }
            assertEquals(page, scan().media.single().item.url)
            evaluate("""document.querySelector('iframe').dataset.videoId='other';""")
            assertTrue(scan().media.isEmpty())
            evaluate("""delete document.querySelector('iframe').dataset.videoId;
                document.querySelector('link').href='/video/other';""")
            assertTrue(scan().media.isEmpty())
        }
    }

    @Test fun mixcloudBadgeKeepsThePublicPageAndRejectsOtherPreviewDeclarations() {
        val page = "https://www.mixcloud.com/sample/luz/"
        val html = """<link rel="canonical" href="$page"><meta property="og:image" content="https://img.example/a.jpg">
            <script type="application/json">{"cloudcast":{"slug":"luz",
              "previewUrl":"https://audio-previews.mixcloud.com/demo.mp3"}}</script>"""
        fixture(page, html) {
            waitFor("No apareció la pista con avance") { badge() != null }
            val result = scan().media.single()
            assertTrue(result.audio)
            assertEquals(page, result.item.url)
            evaluate("""const data=document.querySelector('script[type="application/json"]');
                data.textContent=data.textContent.replace('luz','otra');""")
            assertTrue(scan().media.isEmpty())
        }
    }

    @Test fun aPublicFrameMayOnlyDeclareTheCurrentDailymotionPost() {
        val page = "https://www.dailymotion.com/video/xabc123"
        val frame = """<iframe width=255 height=144 src="https://geo.dailymotion.com/player/test.html?video=xabc123"></iframe>"""
        fixture(page, frame) {
            waitFor("Falta el reproductor en el marco público") { badge() != null }
            val result = scan()
            assertTrue(result.media.single().fromPost)
            assertEquals(page, result.media.single().item.url)
            for (source in listOf("https://geo.dailymotion.com/player/test.html?video=xother",
                "https://geo.dailymotion.com/player/test.html?video=xabc123&token=hidden",
                "https://geo.dailymotion.com/player/test.html?video=xabc123&video=xother",
                "https://example.org/embed/video/xabc123")) {
                evaluate("""document.querySelector('iframe').src='$source';""")
                assertTrue(scan().media.isEmpty())
            }
            evaluate("""document.querySelector('iframe').src='/embed/video/xabc123';""")
            assertEquals(page, scan().media.single().item.url)
        }
    }

    @Test fun offscreenRepliesCannotChangeThePermalinkForAnExplicitTap() {
        val page = "https://www.threads.com/@name/post/One123"
        val reply = """<article style="margin-top:5000px"><a href="/@other/post/Other123">
            <time>Otro</time></a>${video(direct)}</article>"""
        fixture(page, reply) {
            val sources = scan()
            assertTrue(sources.media.isEmpty())
            assertEquals(page, sources.publication)
            evaluate("""document.body.setAttribute('data-private','true');""")
            assertTrue(scan().blocked)
            assertNull(scan().publication)
        }
    }

    @Test fun aRecommendationAloneDoesNotBecomeTheCurrentPostWhenTheUserTaps() {
        val current = "https://www.facebook.com/reel/123456"
        val next = """<article><a href="/reel/999999"><time>Otro</time></a>${video(direct)}</article>"""
        fixture(current, next) {
            for (sources in listOf(scan(false), scan())) {
                assertFalse(sources.blocked)
                assertEquals(current, sources.renderedPage)
                assertTrue(sources.media.isEmpty())
            }
        }
    }
    @Test fun aTemporaryAccessOverlayClearsTheBadgeAndItsRemovalTriggersANewScan() {
        fixture(post, article("7012356", video(direct))) {
            waitFor("Falta el botón del vídeo") { badge() != null }
            evaluate("""document.body.setAttribute('data-login-required','true');""")
            waitFor("El inicio de sesión mantuvo el botón") { badge(false) == null }
            assertTrue(scan().blocked)
            evaluate("""document.body.removeAttribute('data-login-required');""")
            waitFor("La vuelta al vídeo no actualizó el botón") { badge() != null }
        }
    }

    @Test fun blockedPostHidesTheBadgeAndNeverSharesVisibleMedia() {
        fixture(post, article("7012356", video(direct).replace("<video ", """<video controlslist="nodownload" """))) {
            assertTrue(scan().blocked)
            waitFor("La página restringida conservó una acción") { badge(count = false) == null }
            assertTrue(scan().media.isEmpty())
        }
    }
}
