package org.snapseal.nativeapp

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Visits the public fixtures with empty profiles. No consent, sign-in,
 * playback or save action. Count the badge only for the matching article. */
@RunWith(AndroidJUnit4::class)
class BrowserPostWindowTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val sites = mapOf(
        "Instagram" to "BQ0eAlwhDrw", "Facebook" to "10154383743583686",
        "Instagram Reels" to "Chunk8-jurw", "Dailymotion" to "x5kesuj",
        "Threads" to "DhGO_xADtWU", "Bluesky" to "3l3vgf77uco2g",
        "Kwai" to "5253880552435825408",
        "SnackVideo" to "5200118821521811369",
        "Snapchat" to "W7_EDlXWTBiXAEEni",
        "Pinterest" to "664281013778109217",
        "Metatube" to "546765",
        "ICC Cricket" to "australia-break-india-s-unbeaten-streak",
        "Internet Archive" to "XD300-23_68HighlightsAResearchCntAugHumanIntellect",
        "TED" to "candace_parker_how_to_break_down_barriers",
        "PeerTube" to "9c9de5e8-0a1e-484a-b099-e80766180a6d",
        "Bola" to "8254977",
        "Twitch" to "6528877",
        "Palco MP3" to "nossas-composicoes-cuida-bem-dela",
        "Mixcloud" to "cryptkeeper",
        "Bandcamp" to "lanius-battle",
        "SoundCloud" to "mezzo-valzer",
        "VK" to "276849682_170681728",
        "Odnoklassniki" to "9178551814752",
        "TikTok" to "7553297053145681183",
        "YouTube" to "aqz-KE-bpKQ",
        "Vimeo" to "76979871",
        "YouTube Music" to "DbCvuSGfR3Y",
        "YouTube Shorts" to "cA0oLmJiEZA",
        "Reddit" to "zg1hso",
        "Funny or Die" to "loosely-translated",
        "Youku" to "XNTg1Mzk2NzcxNg==",
        "iQIYI" to "v_23zebd84g9w",
        "Tudou" to "XNTIwMzUwNTIyNA==",
        "MThai" to "282261.html",
        "Vevo" to "vevo-101",
        "Google Drive" to "0ByeS4oOUV-49Zzh4R1J6R09zazQ",
        "4shared" to "blog.4shared.com/about/"
    )

    private fun View.walk(): Sequence<View> = sequence {
        if (!isShown) return@sequence
        yield(this@walk)
        if (this@walk is ViewGroup) for (n in 0 until childCount) yieldAll(getChildAt(n).walk())
    }

    @Test fun publicPlayersAndFormatPanels() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Enable with postWindow=public", args.getString("postWindow") == "public")
        assumeTrue("Needs validated unmetered Wi-Fi", ctx.publicFixtureWifi())
        assumeTrue("Needs isolated WebView profiles", PrivateProfile.supported())
        val initial = ctx.app.queue.items.value
        assumeTrue(initial.none { it.downloading })
        val subset = args.getString("postSites").orEmpty().split(',').filter(String::isNotEmpty)
        require(subset.all { it in sites })
        val alternate = publicMediaAsset() == "additional_media.json"
        val extra = mapOf("Palco MP3" to "https://www.palcomp3.com.br/ciadavaneira/cuida-bem-dela/",
            "Youku" to "https://www.youku.tv/v/v_show/id_XNjM2NjY1MDM5Mg%3D%3D.html",
            "iQIYI" to "https://www.iq.com/short/the-earth-4-elements-2b93ub90lsk",
            "Tudou" to "https://play.tudou.com/v_show/id_XNTIwNDY0MjkwOA%3D%3D.html?showid=dfada0047cd146c1b66a")
        if (alternate) require(subset.isNotEmpty() && subset.all(extra::containsKey))
        val samples = JSONArray(inst.context.assets.open(publicMediaAsset()).bufferedReader().use { it.readText() })
            .items().filter { it.text("name") in sites && (subset.isEmpty() || it.text("name") in subset) }
        assertEquals(subset.ifEmpty { sites.keys.toList() }.size, samples.size)
        val report = File(ctx.cacheDir, "post-window.tsv")
        report.writeText("site\tstage\tbutton_ms\tdetected_ms\tformats_ms\tvideo\tvisible\tframe\tdaily\tcanonical\tog_clip\tog_type_video\tschema_video\timage\tarticle\tdialog\tprotected_player\taccess_notice\tpassword_form\tfragment\n")
        for (item in samples) {
            val name = item.text("name")
            val url = if (name == "YouTube") "https://www.youtube.com/watch?v=aqz-KE-bpKQ" else item.text("url")
            if (alternate) require(url == extra[name])
            else require(url.contains(sites.getValue(name)) && playerSite(url) != null)
            report.appendText("$name\t${visit(url)}\n")
            assertEquals(initial, ctx.app.queue.items.value)
        }
    }

    private fun visit(url: String): String {
        val expected = requireNotNull(playerPublication(url))
        val profile = PrivateProfile()
        val name = "public-post-" + UUID.randomUUID()
        val store = BrowserStore(ctx.getSharedPreferences(name, Context.MODE_PRIVATE))
        var button = -1L
        var detected = -1L
        var formats = -1L
        var manual = false
        var stage = "unavailable"
        val structure = AtomicReference<List<Int>>()
        // Classify why a known fixture has no initial player. Only bounded
        // counts ever leave the WebView. No URLs, captions or form values.
        val counts = """
            (function(){
                const n=q=>Math.min(99,document.querySelectorAll(q).length);
                const visible=q=>Array.from(document.querySelectorAll(q)).slice(0,32).filter(v=>{
                    const r=v.getBoundingClientRect();
                    return r.width>=24 && r.height>=24 && r.y<innerHeight && r.bottom>0 && r.x<innerWidth && r.right>0;
                }).length;
                return [n('video'),visible('video'),visible('iframe'),n('iframe[src*="dailymotion.com"]'),
                    n('link[rel=canonical],meta[property="og:url"]'),n('meta[property="og:video"],meta[property="og:video:url"]'),
                    n('meta[property="og:type"][content^=video]'),
                    Array.from(document.querySelectorAll('script[type="application/ld+json"]')).slice(0,12)
                        .filter(node=>node.textContent.slice(0,120000).includes('VideoObject')).length,
                    visible('img'),visible('article,[role=article]'),visible('[role=dialog]'),
                    Array.from(document.querySelectorAll('video,audio')).slice(0,64)
                        .filter(v=>v.mediaKeys || /\bnodownload\b/i.test(v.getAttribute('controlslist')||'')).length,
                    n('[data-private=true],[data-protected=true],[data-drm=true],[data-download-allowed=false],'+
                        '[data-paywall=true],[data-age-gate=true],[data-login-required=true],[itemprop="isAccessibleForFree"][content=false i]'),
                    visible('input[type=password],form[action*=captcha]'),location.hash?1:0];
            })()
        """.trimIndent()
        val scanned = AtomicReference<BrowserSources>()
        var requested = false
        var finished = false
        val start = SystemClock.elapsedRealtime()
        fun elapsed() = SystemClock.elapsedRealtime() - start
        fun matches(link: String?): Boolean {
            val candidate = link?.let(::playerPublication) ?: return false
            return candidate.site == expected.site && candidate.key == expected.key
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                lateinit var window: BrowserWindow
                screen.onActivity { a ->
                    a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    window = BrowserWindow(a, store, makeWeb = { activity ->
                        WebView(activity).also { check(profile.attach(it)) }
                    })
                    window.start(url)
                }
                while (!finished && elapsed() < if (detected < 0) 9_000L else detected + 18_000L) {
                    screen.onActivity { a ->
                        val root = a.findViewById<View>(android.R.id.content)
                        if (detected >= 0) {
                            val download = a.uiText("Descargar")
                            val edit = a.uiText("Cambiar nombre")
                            val enabled = root.walk().filterIsInstance<TextView>().any {
                                val title = it.text.toString()
                                (title == download || title.startsWith("$download  ·  ")) && it.isEnabled && it.isClickable
                            }
                            if (enabled && root.walk().any { it.contentDescription?.toString() == edit && it.isClickable }) {
                                formats = elapsed()
                                stage = if (manual) "permalink-formats" else "formats"
                                finished = true
                            }
                            if (!finished && root.walk().filterIsInstance<TextView>().any {
                                it.text.toString() == a.uiText("Editar enlace") ||
                                    it.text.toString() == a.uiText("Reintentar") && it.isClickable
                            }) {
                                // Report only a known category. Never copy the URL or text into the report.
                                val messages = root.walk().filterIsInstance<TextView>().map { it.text.toString() }.toSet()
                                stage = listOf(
                                    "official-player" to "La página ofrece un reproductor sin archivos de descarga.",
                                    "confirmation" to "Google Drive necesita tu confirmación en el navegador.",
                                    "access" to "El sitio requiere una sesión o una verificación. Prueba con otro enlace público.",
                                    "limited" to "El sitio ha limitado el acceso. Inténtalo más tarde.",
                                    "protected" to "Este contenido está protegido.",
                                    "region" to "El contenido no está disponible en tu región.",
                                    "network" to "No se pudo acceder a la red o al almacenamiento.",
                                    "unsupported" to "Este sitio no ofrece una descarga compatible.",
                                    "source" to "No se pudo obtener el contenido. Comprueba que el enlace sea público.",
                                    "quality" to "El formato solicitado no está disponible. Prueba con otra calidad."
                                ).firstOrNull { a.uiText(it.second) in messages }?.first ?: "retry"
                                finished = true
                            }
                            return@onActivity
                        }
                        val web = window.web ?: return@onActivity
                        val current = web.url?.takeUnless { it == "about:blank" } ?: return@onActivity
                        // A provider can add a query on first load. Allow the
                        // scan of a public same-host route, and still require
                        // the returned and displayed identity before tapping.
                        val samePath = current.substringBefore('?').let {
                            current != it && matches(it) && android.net.Uri.parse(current).fragment == null &&
                                playerSite(current) == expected.site
                        }
                        if (!matches(current) && !samePath || !screenPageAllowed(current)) {
                            val before = android.net.Uri.parse(url)
                            val next = android.net.Uri.parse(current)
                            val base = current.substringBefore('?').substringBefore('#')
                            stage = when {
                                !screenPageAllowed(current) -> "private-page"
                                next.host == null || playerSite(current) == null -> "other-domain"
                                matches(base) && next.encodedQuery == "desktop-redirect=true" -> "desktop-redirect"
                                matches(base) && next.encodedQuery != null -> {
                                    "query-other"
                                }
                                matches(base) && next.encodedFragment != null -> "fragment-only"
                                next.path == before.path -> "host-only"
                                next.path?.endsWith(before.lastPathSegment.orEmpty() + "/") == true -> "owner-changed"
                                else -> "redirect"
                            }
                            finished = true
                            return@onActivity
                        }
                        val label = a.uiText("Formatos de descarga")
                        val badge = root.walk().firstOrNull { it.isClickable && it.width > 0 &&
                            it.contentDescription?.toString()?.startsWith(label) == true }
                        if (badge != null && button < 0) button = elapsed()
                        val count = badge != null && "(" in badge.contentDescription.toString()
                        if (!requested && (count || elapsed() > 4_500L)) {
                            requested = true
                            web.evaluateJavascript(counts) { raw ->
                                val values = runCatching { JSONArray(raw) }.getOrNull()
                                if (values?.length() == 15) structure.set(List(15) { values.optInt(it).coerceIn(0, 99) })
                            }
                            web.scanPublicPage(current, true) { scanned.set(it) }
                            return@onActivity
                        }
                        val result = scanned.getAndSet(null) ?: return@onActivity
                        if (InstrumentationRegistry.getArguments().getString("postReadOnly") == "true") {
                            stage = if (result.blocked) "blocked" else if (result.media.any { it.fromPost }) "detected" else "permalink"
                            finished = true
                            return@onActivity
                        }
                        if (result.blocked) {
                            val flags = structure.get().orEmpty()
                            stage = when {
                                flags.getOrNull(11)?.let { it > 0 } == true -> "protected-player"
                                flags.getOrNull(12)?.let { it > 0 } == true -> "access-notice"
                                flags.getOrNull(13)?.let { it > 0 } == true -> "password-form"
                                flags.getOrNull(14)?.let { it > 0 } == true -> "fragment"
                                else -> "blocked"
                            }
                            finished = true
                            return@onActivity
                        }
                        assertTrue("A different post entered the selection",
                            result.media.filter { it.fromPost }.all { matches(it.item.url) })
                        val row = result.media.singleOrNull { it.fromPost && matches(it.item.url) }
                        manual = row == null && elapsed() > 4_500L && matches(result.publication) && result.media.isEmpty()
                        if ((manual || row != null && count) && badge != null && matches(window.active.entry.url)) {
                            val xy = IntArray(2)
                            badge.getLocationInWindow(xy)
                            assertTrue(xy[0] + badge.width / 2 > root.width / 2)
                            assertTrue(xy[1] + badge.height / 2 > root.height / 2)
                            detected = elapsed()
                            stage = if (manual) "permalink" else "detected"
                            assertTrue(badge.performClick())
                        } else {
                            stage = if (row != null) "missing-badge" else "no-player"
                            requested = false
                            if (elapsed() > 4_500L) finished = true
                        }
                    }
                    if (!finished) SystemClock.sleep(125)
                }
            }
        } finally {
            inst.runOnMainSync { profile.release() }
            ctx.deleteSharedPreferences(name)
        }
        val summary = (structure.get() ?: List(15) { -1 }).joinToString("\t")
        return "$stage\t$button\t$detected\t$formats\t$summary"
    }
}
