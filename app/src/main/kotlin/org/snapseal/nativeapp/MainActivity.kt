package org.snapseal.nativeapp

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*

val Context.prefs get() = getSharedPreferences("preferences", Context.MODE_PRIVATE)
val Context.dark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
    Configuration.UI_MODE_NIGHT_YES

class MainActivity : ComponentActivity() {
    private lateinit var root: FrameLayout
    private lateinit var host: FrameLayout
    private lateinit var navigation: LinearLayout
    private lateinit var home: Home
    lateinit var files: Library
        private set
    lateinit var playback: Playback
    private val overlays = mutableListOf<Layer>()
    private var section = 0
    private var badge: TextView? = null
    private data class Layer(val view: View, val dispose: () -> Unit, val back: () -> Boolean,
        val onReveal: (() -> Unit)?)

    private val clipboard by lazy { ClipboardBanner(this, root) }
    val documents by lazy { StorageActions(this) }

    override fun attachBaseContext(base: Context) {
        val mode = base.prefs.getInt("theme", 0)
        // Override only the app preferences. Copying the full configuration
        // pins orientation and dimensions to the window at launch, so a real
        // rotation leaves the player and adaptive rows in portrait.
        val config = Configuration()
        config.setLocale(java.util.Locale.forLanguageTag(base.uiLanguage))
        if (mode != 0) config.uiMode = mode and Configuration.UI_MODE_NIGHT_MASK
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    internal val artViewport by lazy { ArtViewport(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        root = FrameLayout(this).apply { setBackgroundColor(page) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        host = FrameLayout(this)
        navigation = row()
        documents.register()
        playback = Playback(this)
        home = Home(this, savedInstanceState?.getInt("tab") ?: 0)
        files = Library(this)
        root.place(column().apply {
            put(host, full, 0, 1f)
            put(playback.mini)
            put(View(this@MainActivity).apply { setBackgroundColor(line) }, full, 1)
            put(navigation, full, 56)
        })
        select(savedInstanceState?.getInt("section") ?: 0)
        lifecycleScope.launch {
            val queue = app.awaitQueue()
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                queue.checkNetworkWait()
                queue.unread.collect { updateBadge() }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    overlays.isNotEmpty() -> back()
                    section != 0 -> select(0)
                    home.index > 0 -> home.select(0)
                    else -> moveTaskToBack(true)
                }
            }
        })
        if (savedInstanceState == null) receive(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        when {
            intent.action == "$packageName.FILES" -> {
                select(1)
                val id = intent.identifier ?: return
                app.queue.items.value.firstOrNull {
                    it.id == id && !it.privateDownload && it.stage == Stage.DONE
                }?.let { files.revealFile(it) }
            }
            intent.getBooleanExtra("files", false) -> select(1)
            intent.action == "$packageName.TRANSFERS" -> { select(1); files.openQueue() }
            intent.action == "$packageName.VAULT" -> { select(2); openVault() }
            intent.action == "$packageName.PASTE" -> { select(0); paste() }
            intent.action in setOf(Intent.ACTION_SEARCH, Intent.ACTION_WEB_SEARCH, "$packageName.SEARCH") -> {
                select(0)
                search(intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty().take(240))
            }
            (intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE) &&
                intent.type?.substringBefore(';') == "text/plain") ||
                (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "https") -> {
                val browser = keepBrowserForShare()
                if (browser == null) select(0)
                try {
                    val links = intent.sharedLinks()
                    if (links.isEmpty()) paste(initial = intent.sharedNote()) else showLinks(links)
                } finally {
                    // A rejected intent might not have opened a sheet.
                    browser?.revealIfCurrent()
                }
            }
            intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW) ->
                receiveMedia(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("section", section)
        outState.putInt("tab", home.index)
        super.onSaveInstanceState(outState)
    }

    fun select(index: Int) {
        clipboard.clear()
        while (overlays.isNotEmpty()) pop()
        // A share intent can arrive immediately after onCreate or over a
        // running feed. Reattaching Home would restart its requests and rebuild
        // the same navigation row. An explicit tap still calls home.select(0).
        if (index == 0 && section == 0 && home.view.parent === host) return
        section = index
        host.removeAllViews()
        host.place(when (index) {
            0 -> home.view
            1 -> files.view
            else -> toolsPage()
        })
        if (index == 1) files.refresh()
        navigation.removeAllViews()
        val names = listOf("Descargar", "Reproducir", "Herramientas")
        val icons = listOf(R.drawable.ic_search, R.drawable.ic_library, R.drawable.ic_tools)
        val active = listOf(R.drawable.ic_search_on, R.drawable.ic_library_on, R.drawable.ic_tools_on)
        names.forEachIndexed { position, name ->
            val selected = index == position
            val item = column().apply {
                gravity = Gravity.CENTER
                isSelected = selected
                val symbol = icon(if (selected) active[position] else icons[position], if (selected) ink else soft)
                if (position == 1) put(FrameLayout(this@MainActivity).apply {
                    clipChildren = false
                    place(symbol, 24, 24)
                    badge = label("", 10, Color.WHITE).apply {
                        gravity = Gravity.CENTER
                        background = shape(0xfffa5a54.toInt(), 10).apply { setStroke(dp(1), page) }
                        visibility = View.GONE
                        translationY = -dp(3).toFloat()
                    }
                    place(checkNotNull(badge), 19, 19, Gravity.END or Gravity.TOP)
                }, 44, 24) else put(symbol, 24, 24)
                put(uiLabel(name, 10, if (selected) ink else soft, selected), wrap, wrap, top = 3)
                action {
                    if (position == 0 && section == 0) home.select(0) else select(position)
                }
            }
            navigation.put(item, 0, full, 1f)
        }
        updateBadge()
    }

    private fun updateBadge() {
        val indicator = badge ?: return
        val queue = app.loadedQueue ?: return
        val count = queue.unread.value
        indicator.visibility = if (count > 0) View.VISIBLE else View.GONE
        indicator.text = if (count > 99) "99+" else count.toString()
        indicator.textSize = if (count > 99) 8f else 10f
        indicator.contentDescription = if (count == 1) uiText("1 descarga nueva")
            else uiFormat("{0} descargas nuevas", count.toString())
        if (count > 0 && section == 1 && overlays.isEmpty() && hasWindowFocus() && !isInPictureInPictureMode)
            queue.markOpened()
    }

    fun acceptLinks(text: String) {
        val links = linksIn(text)
        if (links.isEmpty()) paste(initial = text) else showLinks(links)
    }

    private fun showLinks(links: List<String>) {
        when (links.size) {
            1 -> choose(links[0])
            else -> batchLinks(links.map { Clip(it, suggestedName(it), automaticName = true) })
        }
    }

    fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
        currentFocus?.clearFocus()
    }

    fun push(view: View, dispose: () -> Unit = {}, onBack: () -> Boolean = { false }) =
        pushLayer(view, dispose, onBack, null)

    internal fun pushLayer(view: View, dispose: () -> Unit, onBack: () -> Boolean, onReveal: (() -> Unit)?) {
        hideKeyboard()
        clipboard.clear()
        if (view.background == null) view.setBackgroundColor(page)
        view.isClickable = true
        val below = overlays.lastOrNull()?.view ?: root.getChildAt(0)
        below.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        overlays += Layer(view, dispose, onBack, onReveal)
        root.place(view)
        playback.dock(view)
    }

    fun isTop(view: View) = overlays.lastOrNull()?.view === view

    internal fun dismissUntil(view: View): Boolean {
        if (overlays.none { it.view === view }) return false
        while (overlays.isNotEmpty() && !isTop(view)) pop()
        return isTop(view)
    }

    /** A covered sheet remains attached while an asynchronous storage or duplicate check finishes. */
    internal fun canFinishAction(trigger: View): Boolean {
        if (!trigger.isAttachedToWindow || !trigger.isShown || isFinishing || isDestroyed) return false
        val front = overlays.lastOrNull()?.view ?: root.getChildAt(0)
        return generateSequence(trigger) { it.parent as? View }.any { it === front }
    }

    fun pop() {
        val layer = overlays.removeLastOrNull() ?: return
        hideKeyboard()
        root.removeView(layer.view)
        layer.dispose()
        if (!isFinishing && !isChangingConfigurations) updateBadge()
        (overlays.lastOrNull()?.view ?: root.getChildAt(0)).importantForAccessibility =
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        playback.dock(overlays.lastOrNull()?.view)
        if (!isFinishing && !isChangingConfigurations) overlays.lastOrNull()?.onReveal?.invoke()
    }

    fun back() {
        if (overlays.lastOrNull()?.back?.invoke() != true) pop()
    }

    fun sheet(content: View, footer: View? = null, dispose: () -> Unit = {}) =
        headedSheet(content, null, footer, dispose)

    internal fun headedSheet(content: View, header: View?, footer: View?, dispose: () -> Unit) {
        val outside = FrameLayout(this).apply {
            setBackgroundColor(0x66000000)
            setOnClickListener { pop() }
        }
        val card = column().apply {
            isClickable = true
            background = shape(page, 0).apply {
                val r = dp(12).toFloat()
                cornerRadii = floatArrayOf(r,r,r,r,0f,0f,0f,0f)
            }
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val grip = object : FrameLayout(this@MainActivity) {
            private var start = 0f
            override fun performClick(): Boolean {
                super.performClick()
                pop()
                return true
            }

            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> start = e.rawY
                    MotionEvent.ACTION_MOVE -> card.translationY = (e.rawY - start).coerceAtLeast(0f)
                    MotionEvent.ACTION_UP -> {
                        if (card.translationY > dp(60) || kotlin.math.abs(e.rawY - start) < dp(5))
                            return performClick()
                        card.animate().translationY(0f).start()
                    }
                    MotionEvent.ACTION_CANCEL -> card.animate().translationY(0f).start()
                }
                return true
            }
        }
        grip.isClickable = true
        grip.contentDescription = uiText("Cerrar panel")
        grip.place(View(this).apply { background = shape(if (dark) soft else 0xffdcdcdc.toInt(), 2) }, 48, 4)
        card.put(grip, full, 24)
        if (header != null) card.put(header)
        card.put(scroll(content), full, wrap, 1f)
        if (footer != null) card.put(footer, full, 44, left = 16, top = 16, right = 16, bottom = 16)
        outside.place(card, full, wrap, Gravity.BOTTOM)
        push(outside, dispose)
        card.translationY = dp(100).toFloat()
        card.animate().translationY(0f).setDuration(180).start()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::root.isInitialized) updateBadge()
        if (hasFocus && ::root.isInitialized && overlays.isEmpty() && section == 0 &&
            !isInPictureInPictureMode) clipboard.focus()
    }

    override fun onStop() {
        clipboard.clear()
        super.onStop()
    }

    override fun onDestroy() {
        while (overlays.isNotEmpty()) pop()
        playback.release()
        super.onDestroy()
    }
}
