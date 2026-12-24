package org.snapseal.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.isEmpty

fun MainActivity.topBar(title: String, vararg actions: View) = dataBar(uiText(title), *actions)

fun MainActivity.dataBar(title: String, vararg actions: View) = row().apply {
    put(buttonIcon(R.drawable.ic_back, "Volver") { back() }, 48, 48)
    put(label(title, 18, ink, true), 0, full, 1f, right = 8)
    actions.forEach { put(it, 44, 44) }
    gap(6)
}

fun MainActivity.choices(title: String, options: List<String>, selected: Int = -1,
                         picked: (Int) -> Unit) {
    val content = column()
    content.put(heading(title), full, 48)
    val rows = column()
    fun filter(term: String) {
        rows.removeAllViews()
        options.forEachIndexed { i, original ->
            val name = if (title == "Capítulos" || title == "Idioma de la aplicación") original else uiText(original)
            if (!name.contains(term, ignoreCase = true)) return@forEachIndexed
            rows.put(row().apply {
                if (i == selected) setBackgroundColor(getColor(R.color.highlight))
                put(label(name, 15, ink, i == selected, 2), 0, wrap, 1f, left = 18)
                if (i == selected) put(icon(R.drawable.ic_check), 20, 20, right = 18)
                action { pop(); picked(i) }
            }, full, 52)
        }
        if (rows.isEmpty()) rows.put(uiLabel("Sin coincidencias", 14, soft), left = 16, top = 16)
    }
    if (options.size > 16) content.put(field("Buscar").apply {
        pad(14)
        background = shape(surface, 20)
        doAfterTextChanged { filter(it.toString().trim()) }
    }, full, 42, left = 16, right = 16, top = 4, bottom = 6)
    filter("")
    content.put(rows)
    content.gap(12)
    sheet(content)
}

fun MainActivity.choiceStrip(items: List<String>, current: Int, chosen: (Int) -> Unit): View {
    val strip = row()
    val parent = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(strip, wrap, full)
    }
    strip.gap(12)
    items.forEachIndexed { i, label ->
        val active = current == i
        val button = uiLabel(label, 13, if (active) blackInk else ink, active).apply {
            pad(14)
            background = shape(if (active) yellow else surface, 18)
            isSelected = active
            action { chosen(i) }
        }
        strip.put(button, wrap, 32, right = 8)
        if (active) button.post { parent.scrollTo(button.left + (button.width - parent.width) / 2, 0) }
    }
    return parent
}

fun MainActivity.noResults(title: String, retry: (() -> Unit)? = null) = column().apply {
    gravity = Gravity.CENTER
    pad(24, 32)
    put(icon(R.drawable.ic_search, soft), 46, 46)
    put(uiLabel(title, 15, soft, lines = 6).apply { gravity = Gravity.CENTER }, top = 16)
    if (retry != null) put(pill("Reintentar", false, retry), wrap, 44, top = 20)
}

fun MainActivity.loading(height: Int = 116) = FrameLayout(this).apply {
    minimumHeight = dp(height)
    place(spinner(), 34, 34)
}

fun MainActivity.openOnline(clip: Clip, music: Boolean = false, choices: List<Clip> = emptyList()) {
    when {
        isChannelUrl(clip.url) -> showChannel(clip)
        clip.playlist || isCollectionUrl(clip.url) -> showCollection(clip)
        "/shorts/" in clip.url -> {
            val shorts = choices.filter { "/shorts/" in it.url }.ifEmpty { listOf(clip) }
            playback.openShorts(shorts, shorts.indexOf(clip).coerceAtLeast(0))
        }
        else -> playback.open(clip, music)
    }
}

fun MainActivity.onlineCover(clip: Clip, radius: Int = 6) =
    OnlineCover(this, radius).apply { bind(clip) }.view

internal const val FEED_LIVE = 0xffbe3233.toInt()

/** One image, badge and position observer per visible video, reusable across queries. */
internal class OnlineCover(private val activity: MainActivity, radius: Int, private val large: Boolean = false) :
    View.OnAttachStateChangeListener, SharedPreferences.OnSharedPreferenceChangeListener {
    private val image = ArtworkView(activity, "").apply {
        background = activity.shape(activity.surface, radius)
        clipToOutline = true
    }
    private var current: Clip? = null
    private var progress: View? = null
    private var identity: String? = null
    private var badge: TextView? = null
    private var live: Boolean? = null
    val view = FrameLayout(activity).apply {
        place(image)
        addOnAttachStateChangeListener(this@OnlineCover)
    }

    /** Reading the already-rendered image never queues an artwork request. */
    fun snapshot() = (image.drawable as? BitmapDrawable)?.bitmap?.takeUnless { it.isRecycled }

    fun bind(clip: Clip): Unit = with(activity) {
        image.bindImage(clip.cover)
        current = clip.takeUnless { it.live || it.playlist || "/shorts/" in it.url }
        if (current != null && progress == null) {
            val bar = View(activity).apply {
                setBackgroundColor(0xfffa5a54.toInt())
                pivotX = 0f
                scaleX = 0f
            }
            progress = bar
            view.place(bar, full, 2, Gravity.BOTTOM)
        }
        if (view.isAttachedToWindow) observe() else progress?.scaleX = 0f
        val text = when {
            clip.live -> uiText("EN DIRECTO")
            clip.playlist && !isChannelUrl(clip.url) ->
                if (clip.entryCount > 0) "☷  ${clip.entryCount}" else uiText("Lista")
            "/shorts/" in clip.url -> "Shorts"
            else -> durationText(clip.seconds)
        }
        if (text.isBlank()) badge?.visibility = View.GONE else {
            val tag = badge ?: label("", if (large) 12 else 11, Color.WHITE, !large).also {
                badge = it
                val inset = if (large) 8 else 5
                view.place(it, wrap, wrap, Gravity.END or Gravity.BOTTOM, inset, inset)
            }
            if (live != clip.live) {
                live = clip.live
                tag.background = shape(when {
                    clip.live -> FEED_LIVE
                    large -> 0x80000000.toInt()
                    else -> 0xb8000000.toInt()
                }, 4)
                if (large) {
                    tag.pad(4, if (clip.live) 0 else 2)
                    tag.compoundDrawablePadding = dp(4)
                    tag.setCompoundDrawablesRelativeWithIntrinsicBounds(
                        if (clip.live) R.drawable.ic_feed_live else 0, 0, 0, 0)
                    tag.minimumHeight = if (clip.live) dp(20) else 0
                } else tag.pad(5, 1)
            }
            tag.visibility = View.VISIBLE
            tag.text = text
        }
    }

    private fun observe() {
        val id = current?.let { PlayEntry(clip = it).positionKey() }
        if (id != null && identity == null) activity.videoPositionStore.registerOnSharedPreferenceChangeListener(this)
        if (id == null && identity != null) activity.videoPositionStore.unregisterOnSharedPreferenceChangeListener(this)
        identity = id
        progress?.scaleX = current?.let { activity.playbackFraction(it, id) } ?: 0f
    }

    override fun onViewAttachedToWindow(v: View) = observe()
    override fun onViewDetachedFromWindow(v: View) {
        if (identity != null) activity.videoPositionStore.unregisterOnSharedPreferenceChangeListener(this)
        identity = null
    }

    override fun onSharedPreferenceChanged(store: SharedPreferences?, key: String?) {
        if (identity != null && (key == null || key == identity || key == "generation"))
            progress?.scaleX = current?.let { activity.playbackFraction(it, identity) } ?: 0f
    }
}

fun MainActivity.onlineRow(clip: Clip, music: Boolean = false, large: Boolean = false,
                           batch: () -> List<Clip> = { listOf(clip) },
                           menu: (() -> Unit)? = null,
                           open: (() -> Unit)? = null): View {
    val channel = isChannelUrl(clip.url)
    val list = clip.playlist || isCollectionUrl(clip.url)
    if (large && !list && !channel) return feedCard(clip, batch, menu, open)
    val info = listOf(clip.author.takeUnless { it == clip.title }.orEmpty(),
        if (music) durationText(clip.seconds) else if (clip.views > 0)
            uiFormat("{0} vistas", java.text.NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(clip.views)) else "",
        if (channel) uiText("Canal") else "").filter { it.isNotBlank() }.joinToString("  ·  ")
    val tile = column()
    tile.put(row().apply {
        when {
            channel -> put(art(clip, 32), 60, 60, right = 14)
            music -> put(art(clip, 5), 48, 48, right = 12)
            else -> put(onlineCover(clip), 116, 68, right = 12)
        }
        put(column().apply {
            put(label(clip.title, 14, ink, !music, if (music) 1 else 2))
            if (info.isNotEmpty()) put(label(info, 12, soft), top = 4)
        }, 0, wrap, 1f)
        if (!channel && !clip.live) put(buttonIcon(R.drawable.ic_download, uiFormat("Descargar {0}", clip.title)) {
            if (list) showCollection(clip) else choose(clip.url, music, itemIndex = clip.itemIndex)
        }, 42, 44, left = 2)
        put(buttonIcon(R.drawable.ic_more, uiFormat("Más opciones de {0}", clip.title), soft) {
            if (menu == null) onlineMenu(clip, batch(), music) else menu()
        }.apply { pad(6, 10) }, 32, 44)
    }, full, wrap, left = 16, top = if (music) 8 else 10, right = 4, bottom = if (music) 8 else 10)
    tile.action { if (open == null) openOnline(clip, music, batch()) else open() }
    tile.setOnLongClickListener { onlineMenu(clip, batch(), music); true }
    return tile
}

fun MainActivity.onlineMenu(clip: Clip, all: List<Clip>, music: Boolean = false) {
    val many = all.filterNot { it.playlist || isCollectionUrl(it.url) }
    val channel = clip.channel()
    val actions = column()
    actions.put(label(clip.title, 16, ink, true, 2).apply { pad(18, 10) })
    fun add(id: Int, title: String, run: () -> Unit) {
        actions.put(option(id, title) { pop(); run() })
    }
    if (!clip.playlist && !isCollectionUrl(clip.url)) {
        if (!clip.live) add(R.drawable.ic_download, "Descargar") { choose(clip.url, music, itemIndex = clip.itemIndex) }
        if (many.size > 1) add(R.drawable.lib_select, "Seleccionar varios") { batchLinks(many) }
        add(R.drawable.ic_music, "Escuchar como audio") { playback.open(clip, true) }
        add(R.drawable.lib_sharenext, "Reproducir a continuación") { playback.enqueueOnline(listOf(clip), true, music) }
        add(R.drawable.lib_playlist, "Añadir a la cola") { playback.enqueueOnline(listOf(clip), false, music) }
        add(R.drawable.lib_plus, "Guardar en una lista") { saveOnline(clip) }
        val saved = onlineItems("later").any { it.identity == clip.identity }
        add(R.drawable.ic_history, if (saved) "Quitar de Ver más tarde" else "Añadir a Ver más tarde") {
            if (!saveOnlineItem("later", clip, !saved)) return@add
            message(uiFormat(if (saved) "Se quitó de {0}" else "Se guardó en {0}", uiText("Ver más tarde")))
        }
        val liked = onlineItems("likes").any { it.identity == clip.identity }
        add(R.drawable.lib_heart, if (liked) "Quitar de Me gusta" else "Me gusta") {
            if (!saveOnlineItem("likes", clip, !liked)) return@add
            message(if (liked) "Eliminado de Me gusta" else "Guardado en Me gusta")
        }
    } else if (!isChannelUrl(clip.url)) add(R.drawable.lib_playlist, "Ver lista") { showCollection(clip) }
    if (channel != null) {
        add(R.drawable.youtube, "Ver canal") { showChannel(channel) }
        val subscribed = subscribed(channel)
        add(R.drawable.lib_star, if (subscribed) "Cancelar suscripción" else "Suscribirme") {
            subscription(channel, !subscribed)
        }
    }
    add(R.drawable.ic_world, "Abrir en el navegador") { browser(clip.url) }
    add(R.drawable.ic_copy, "Copiar enlace") {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(clip.title, clip.url))
    }
    add(R.drawable.ic_share, "Compartir") { onlineShare(clip, music) }
    sheet(actions)
}
