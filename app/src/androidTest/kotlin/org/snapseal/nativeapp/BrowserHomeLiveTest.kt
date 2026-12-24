package org.snapseal.nativeapp

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in smoke test for the real address bar, WebView settings and overlays.
 * Only the 42 web shortcuts. Never use the signed-in or private browser stores,
 * submit a form, click a page control, or save rendered contents. */
@RunWith(AndroidJUnit4::class)
class BrowserHomeLiveTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private fun View.nodes(): Sequence<View> = sequence {
        yield(this@nodes)
        if (this@nodes is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).nodes())
    }

    @Test fun loadShortcutsFromTheActualAddressField() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("browserHomes") == "public")
        assumeTrue(PrivateProfile.supported() && ctx.unmeteredWifi())
        val initial = ctx.app.queue.items.value
        assumeTrue(initial.none { it.downloading })
        val subset = args.getString("homeSites").orEmpty().split(',').filter(String::isNotBlank)
        val homes = sites.filter { subset.isEmpty() || it.name in subset }
        assertEquals(if (subset.isEmpty()) 42 else subset.size, homes.size)
        val name = "home-probe-" + UUID.randomUUID()
        val store = BrowserStore(ctx.getSharedPreferences(name, Context.MODE_PRIVATE))
        val profile = PrivateProfile()
        val log = File(ctx.cacheDir, "browser-homes.tsv")
        log.writeText("site\tstatus\tms\thost_change\tprogress\thttp\tdocument\tchildren\tpaint\n")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                for (site in homes) {
                    assumeTrue(ctx.unmeteredWifi() && ctx.app.queue.items.value.none { it.downloading })
                    require(NativeMature.name(browserHost(site.url)) == null)
                    lateinit var browser: BrowserWindow
                    val start = SystemClock.elapsedRealtime()
                    screen.onActivity { a ->
                        browser = BrowserWindow(a, store, makeWeb = { owner ->
                            WebView(owner).also { check(profile.attach(it)) }
                        })
                        browser.start(null)
                        if (args.getString("homeDesktop") == "true")
                            browser.active.chooseDesktop(true)
                        val root = a.findViewById<View>(android.R.id.content)
                        val bar = root.nodes().filterIsInstance<EditText>().single {
                            it.isShown && it.hint.toString() == a.uiText("Buscar o escribir URL")
                        }
                        assertTrue(bar.requestFocus())
                        bar.setText(site.url.removePrefix("https://"))
                        bar.onEditorAction(EditorInfo.IME_ACTION_GO)
                        assertEquals(site.url, browser.active.entry.url)
                        assertNotNull(browser.web)
                    }
                    val status = AtomicInteger(0)
                    var changed = false
                    var progress = 0
                    var layout = "0\t0\t0\t0"
                    while (status.get() == 0 && SystemClock.elapsedRealtime() - start < 14_000) {
                        SystemClock.sleep(200)
                        screen.onActivity { a ->
                            val root = a.findViewById<View>(android.R.id.content)
                            val web = browser.web
                            if (web == null || root.findViewWithTag<View>("web-error") != null) {
                                status.set(-1)
                                return@onActivity
                            }
                            progress = web.progress
                            val address = web.url?.takeIf { webUrl(it) != null } ?: return@onActivity
                            changed = !site.matchesHost(browserHost(address))
                            web.evaluateJavascript("""(function(){
                                const nav=performance.getEntriesByType('navigation')[0];
                                const http=nav&&nav.responseStatus||0;
                                if(http>=400 && http<=599) return [http,http,0,0,0];
                                const body=document.body;
                                if(!body) return [0,http,0,0,0];
                                const active=document.readyState==='loading'?1:2;
                                const count=body.childElementCount;
                                const paint=performance.getEntriesByName('first-contentful-paint').length;
                                function result(code){return [code,http,active,count,paint];}
                                if(document.querySelector('input[type=password],form[action*=login],form[action*=captcha],#challenge-form')) return result(2);
                                const ready=active===2 || paint>0;
                                const content='main,nav,h1,h2,article,canvas,video,a[href],button,img';
                                if(ready && count && body.getBoundingClientRect().height>0 &&
                                    (document.querySelector(content) || body.innerText.trim().length>16)) return result(1);
                                if(ready && paint>0 && count){
                                    // Custom elements, e.g. Internet Archive, can render
                                    // entirely inside open shadow trees.
                                    const visible=node=>{const r=node.getBoundingClientRect();return r.width>1&&r.height>1;};
                                    function shadow(root,depth) {
                                        if(depth>3) return false;
                                        if(depth && Array.from(root.querySelectorAll(content)).some(visible)) return true;
                                        return Array.from(root.querySelectorAll('*')).slice(0,300)
                                            .some(el=>el.shadowRoot && shadow(el.shadowRoot,depth+1));
                                    }
                                    if(shadow(body,0)) return result(3);
                                    if(Array.from(body.querySelectorAll(content)).some(visible)) return result(4);
                                }
                                return result(0);
                            })()""") { raw ->
                                if (web === browser.web && address == web.url && raw?.startsWith('[') == true) {
                                    val codes = raw.trim('[', ']').split(',').mapNotNull { it.trim().toIntOrNull() }
                                    if (codes.size == 5) {
                                        layout = codes.drop(1).joinToString("\t")
                                        status.compareAndSet(0, codes.first())
                                    }
                                }
                            }
                        }
                    }
                    val result = when (val state = status.get()) {
                        0 -> "timeout"
                        1 -> "rendered"
                        2 -> "access-control"
                        3 -> "shadow-rendered"
                        4 -> "fixed-rendered"
                        in 400..599 -> "HTTP_$state"
                        else -> "web-error"
                    }
                    log.appendText("${site.name}\t$result\t${SystemClock.elapsedRealtime() - start}\t${if (changed) 1 else 0}\t$progress\t$layout\n")
                    screen.onActivity { it.pop() }
                    assertEquals(initial, ctx.app.queue.items.value)
                }
            }
        } finally {
            inst.runOnMainSync { profile.release() }
            ctx.deleteSharedPreferences(name)
        }
        assertEquals(homes.size + 1, log.readLines().size)
    }
}
