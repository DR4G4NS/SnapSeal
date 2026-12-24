package org.snapseal.nativeapp

import android.animation.ValueAnimator
import android.graphics.Rect
import android.graphics.Typeface
import android.view.*
import android.view.accessibility.AccessibilityManager
import android.view.animation.AlphaAnimation
import android.view.animation.AnimationSet
import android.view.animation.TranslateAnimation
import android.widget.*
import androidx.core.view.isNotEmpty
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager

class Home(private val activity: MainActivity, initial: Int) {
    private val subscriptions = activity.prefs.getBoolean("subscriptionTab", false)
    private val labels = listOf("Buscar", "YouTube", "Música", "Más") +
        if (subscriptions) listOf("Suscripciones") else emptyList()
    private val pager = ViewPager(activity)
    private val tabs = activity.row()
    private var searchBar: HomeSearchBar? = null
    private val video by lazy(LazyThreadSafetyMode.NONE) { Feed(activity, false) }
    private val audio by lazy(LazyThreadSafetyMode.NONE) { Feed(activity, true) }
    private val channels by lazy(LazyThreadSafetyMode.NONE) { activity.column() }
    // ViewPager always asks for its neighbours. A frame is enough until the
    // page participates in an actual swipe or becomes the selected page.
    private val pages = Array(labels.size) { FrameLayout(activity) }
    private val community by lazy(LazyThreadSafetyMode.NONE) {
        activity.getSharedPreferences("community", android.content.Context.MODE_PRIVATE)
    }
    private val channelUpdates = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if ((key == null || key == "subscriptions") && index == 4) updateChannels()
    }
    private val preferences = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "videoLanguage" || key == "youtubeRestricted" ||
            key == "compatibility" || key == "uiLanguage") refreshFeed()
    }
    private var listeningToChannels = false
    private var highlighted = -1
    val index get() = pager.currentItem
    val view = with(activity) {
        column().apply {
            val top = FrameLayout(activity)
            top.place(HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                addView(tabs, wrap, full)
            }, wrap, full)
            put(top, full, 42, top = if (resources.configuration.screenHeightDp > 520) 16 else 0)
            put(pager, full, 0, 1f)
        }
    }

    init {
        pager.adapter = object : PagerAdapter() {
            override fun getCount() = pages.size
            override fun isViewFromObject(view: View, item: Any) = view === item
            override fun instantiateItem(container: ViewGroup, position: Int): Any =
                pages[position].also { container.addView(it) }
            override fun destroyItem(container: ViewGroup, position: Int, item: Any) {
                container.removeView(item as View)
            }
        }
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) {
                updateTabs(position)
                if (view.isAttachedToWindow) activate(position)
            }

            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                searchBar?.active = position == 0 && positionOffsetPixels == 0
                if (positionOffsetPixels > 0 && view.isAttachedToWindow) {
                    bind(position)
                    if (position + 1 < pages.size) bind(position + 1)
                }
            }
        })
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                activity.prefs.registerOnSharedPreferenceChangeListener(preferences)
                activate(index)
            }
            override fun onViewDetachedFromWindow(v: View) {
                activity.prefs.unregisterOnSharedPreferenceChangeListener(preferences)
                stopWatchingChannels()
            }
        })
        pager.setCurrentItem(initial.coerceIn(pages.indices), false)
        updateTabs(pager.currentItem)
    }

    fun select(position: Int) = pager.setCurrentItem(position, true)

    private fun bind(position: Int) {
        val host = pages[position]
        if (host.isNotEmpty()) return
        host.place(when (position) {
            0 -> activity.landing(HomeSearchBar(activity).also { searchBar = it })
            1 -> video.view
            2 -> audio.view
            3 -> activity.more()
            else -> activity.scroll(channels)
        })
    }

    private fun refreshFeed() {
        if (index != 1 && pages[1].isNotEmpty()) video.invalidateIfChanged()
        if (index != 2 && pages[2].isNotEmpty()) audio.invalidateIfChanged()
        when (index) {
            1 -> video.start()
            2 -> audio.start()
        }
    }

    private fun updateChannels() = activity.populateSubscriptions(channels)

    private fun stopWatchingChannels() {
        if (listeningToChannels) community.unregisterOnSharedPreferenceChangeListener(channelUpdates)
        listeningToChannels = false
    }

    private fun activate(position: Int) {
        bind(position)
        searchBar?.active = position == 0
        if (position == 4) {
            if (!listeningToChannels) {
                community.registerOnSharedPreferenceChangeListener(channelUpdates)
                listeningToChannels = true
            }
            updateChannels()
        } else {
            stopWatchingChannels()
        }
        refreshFeed()
    }

    private fun updateTabs(position: Int): Unit = with(activity) {
        if (highlighted == position) return@with
        highlighted = position
        tabs.removeAllViews()
        labels.forEachIndexed { i, title ->
            val active = i == position
            tabs.put(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                isSelected = active
                put(uiLabel(title, 14, if (active) ink else soft, active).apply {
                    gravity = Gravity.CENTER
                    pad(if (resources.configuration.screenWidthDp < 350) 10 else 14)
                }, wrap, 0, 1f)
                put(View(activity).apply { if (active) background = shape(yellow, 2) }, 28, 3)
                action { this@Home.select(i) }
            }, wrap, full)
        }
        tabs.post {
            val active = tabs.getChildAt(position) ?: return@post
            val scroller = tabs.parent as? HorizontalScrollView ?: return@post
            scroller.smoothScrollTo(active.left + (active.width - scroller.width) / 2, 0)
        }
    }
}

/** A local topic only becomes a query when the user selects the magnifying glass. */
internal class HomeSearchBar(
    private val activity: MainActivity,
    topics: List<String> = videoTopics.drop(2) + musicTopics,
    edit: () -> Unit = { activity.search() },
    submit: (String) -> Unit = { activity.search(it, submitInitial = true) },
    paste: () -> Unit = { activity.paste() },
    private val motionAllowed: () -> Boolean = { ValueAnimator.areAnimatorsEnabled() }
) : DefaultLifecycleObserver, ViewTreeObserver.OnGlobalLayoutListener,
    AccessibilityManager.TouchExplorationStateChangeListener {

    private val topics = topics.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    private val accessibility = activity.getSystemService(AccessibilityManager::class.java)
    private val bounds = Rect()
    private var current: String? = null
    private var cursor = 0
    private var lastWidth = 0
    private var tooNarrow = 0
    private var exploring = false
    private var touching = false
    private var watching = false
    private var pending = false
    private val next = Runnable { advance() }
    var active = false
        set(value) {
            if (field == value) return
            field = value
            observe()
        }

    private val prompt = activity.uiLabel("Buscar o pegar enlace", 15, activity.soft).apply {
        contentDescription = activity.uiText("Buscar o pegar enlace")
        action(edit)
    }
    private val button = activity.buttonIcon(R.drawable.ic_search_on, "Iniciar búsqueda") {
        val visibleTopic = current?.takeIf { fits(it) }
        if (visibleTopic == null) edit() else submit(visibleTopic)
    }.apply {
        background = activity.shape(yellow, 22)
        setColorFilter(blackInk)
        pad(8, 8)
    }

    val view: LinearLayout = object : LinearLayout(activity) {
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            observe()
        }
        override fun onDetachedFromWindow() {
            observe(detaching = true)
            super.onDetachedFromWindow()
        }
        override fun onWindowFocusChanged(focus: Boolean) {
            super.onWindowFocusChanged(focus)
            refresh()
        }
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            // A new topic must never replace the one the user is pressing.
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                touching = true
                cancel()
            }
            val handled = super.dispatchTouchEvent(event)
            if (!handled || event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                touching = false
                refresh()
            }
            return handled
        }
    }.apply {
        gravity = Gravity.CENTER_VERTICAL
        background = activity.shape(activity.page, 30, 0xffadadad.toInt())
        pad(8)
        put(activity.buttonIcon(R.drawable.ic_download, "Pegar enlace", activity.soft, paste).apply {
            pad(8, 8)
        }, 40, 40)
        put(prompt, 0, full, 1f, left = 2)
        put(button, 40, 40)
        // The three child controls each have their own accessible action.
        action(edit)
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun observe(detaching: Boolean = false) {
        val visible = !detaching && active && topics.isNotEmpty() && view.isAttachedToWindow
        if (visible == watching) return
        watching = visible
        if (watching) {
            view.viewTreeObserver.addOnGlobalLayoutListener(this)
            accessibility.addTouchExplorationStateChangeListener(this)
            exploring = accessibility.isTouchExplorationEnabled
            activity.lifecycle.addObserver(this)
            onGlobalLayout()
        } else {
            touching = false
            cancel()
            view.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(this)
            accessibility.removeTouchExplorationStateChangeListener(this)
            activity.lifecycle.removeObserver(this)
        }
    }

    override fun onPause(owner: LifecycleOwner) = cancel()
    override fun onResume(owner: LifecycleOwner) = refresh()
    override fun onGlobalLayout() {
        // The activity handles resizes in place. Never leave a truncated suggestion actionable.
        if (lastWidth != prompt.width) {
            lastWidth = prompt.width
            if (current?.let { !fits(it) } == true) showTopic(null)
        }
        refresh()
    }
    override fun onTouchExplorationStateChanged(enabled: Boolean) {
        exploring = enabled
        refresh()
    }

    private fun eligible() = watching && !touching && !exploring && prompt.width > tooNarrow &&
        view.hasWindowFocus() && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        activity.canFinishAction(view) &&
        view.getLocalVisibleRect(bounds) && bounds.width() == view.width && bounds.height() == view.height &&
        motionAllowed()

    private fun cancel() {
        if (pending) view.removeCallbacks(next)
        if (prompt.animation != null) prompt.clearAnimation()
        pending = false
    }

    fun refresh() {
        if (!eligible()) return cancel()
        if (!pending) pending = view.postDelayed(next, 5_000)
    }

    private fun fits(topic: String) = topic.isNotBlank() &&
        prompt.paint.measureText(topic) <= prompt.width - prompt.compoundPaddingLeft - prompt.compoundPaddingRight

    private fun showTopic(topic: String?) {
        if (topic == current) return
        current = topic
        prompt.text = topic ?: activity.uiText("Buscar o pegar enlace")
        button.contentDescription = if (topic == null) activity.uiText("Iniciar búsqueda")
            else activity.uiFormat("Buscar «{0}» en YouTube", topic)
        // Keep a single, readable target throughout the transition.
        if (topic == null) prompt.clearAnimation()
        else prompt.startAnimation(AnimationSet(false).apply {
            addAnimation(TranslateAnimation(0f, 0f, activity.dp(12).toFloat(), 0f))
            addAnimation(AlphaAnimation(.75f, 1f))
            duration = 300
        })
    }

    fun advance() {
        cancel()
        if (!eligible()) return
        var choice: String? = null
        for (i in topics.indices) {
            val topic = activity.uiText(topics[cursor])
            cursor = (cursor + 1) % topics.size
            if (fits(topic)) {
                choice = topic
                break
            }
        }
        if (choice == null) tooNarrow = prompt.width
        showTopic(choice)
        refresh()
    }
}

private fun MainActivity.landing(bar: HomeSearchBar): View {
    val body = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
    // The central 56 dp field sits inside a 72 dp slot in the reference layout.
    body.put(Space(this), full, 0, 1f)
    body.put(FrameLayout(this).apply {
        place(uiLabel("SnapSeal", 38, yellow).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            letterSpacing = -.045f
            gravity = Gravity.CENTER
        }, wrap, 72, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, y = 40)
    }, full, 152)
    body.put(bar.view, full, 56, left = 24, right = 24)
    val links = column()
    socials.forEach { site ->
        links.put(row().apply {
            put(icon(site.icon, null), 20, 20, left = 40)
            put(uiLabel("Enlace de ${site.name}", 14, soft), 0, wrap, 1f, left = 16)
            put(icon(R.drawable.ic_copy, soft), 16, 16, right = 46)
            action { paste(site) }
        }, full, 52)
    }
    body.put(links, full, 208, top = 24, bottom = 16)
    body.put(Space(this), full, 0, 1f)
    val backdrop = prefs.getInt("wallpaper", 0)
    if (backdrop != 0) {
        val tint = if (dark) 0x22ffffff and backdrop else backdrop
        body.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(tint, page, page))
    }
    return scroll(body).apply {
        setOnScrollChangeListener { _, _, _, _, _ -> bar.refresh() }
    }
}

private fun MainActivity.more(): View {
    val content = column()
    content.gap(10)
    socials.forEach { site ->
        val card = row().apply {
            background = shape(page, 16, line)
            put(column().apply {
                put(row().apply {
                    put(icon(R.drawable.ic_download, soft), 20, 20)
                    put(uiLabel("Descargar de ${site.name}"), 0, wrap, 1f, left = 8)
                })
                put(uiLabel("Cómo empezar", 12, blackInk, true).apply {
                    background = shape(yellow, 16)
                    pad(16)
                    action { socialGuideDetail(site) }
                }, wrap, 28, top = 12)
            }, 0, wrap, 1f, left = 20)
            put(FrameLayout(this@more).apply {
                background = shape(surface, 40)
                place(icon(site.icon, null), 46, 46)
            }, 72, 72, right = 12)
            action { browser(site.url) }
        }
        content.put(card, full, 94, left = 16, top = 8, right = 16, bottom = 8)
    }
    content.put(siteDirectory())
    return scroll(content)
}

fun MainActivity.guide(site: Site? = null) {
    if (site == null || site in socials) return socialGuide(site)
    sheet(column().apply {
        put(heading("Cómo descargar"), full, 48)
        listOf(
            "Abre ${site.name} y busca un vídeo o una canción que puedas descargar.",
            "Toca Compartir y elige SnapSeal, o copia el enlace y pégalo en Buscar.",
            "Elige audio o vídeo y la calidad. Pulsa Descargar.",
            "Abre Reproducir para ver el progreso y tus archivos."
        ).forEachIndexed { i, step ->
            put(row().apply {
                put(label("${i + 1}", 14, blackInk, true).apply {
                    gravity = Gravity.CENTER
                    background = shape(yellow, 20)
                }, 28, 28)
                put(uiLabel(step, 15, lines = 5), 0, wrap, 1f, left = 12)
            }, left = 16, top = 12, right = 16, bottom = 10)
        }
    }, pill("Abrir ${site.name}") {
        pop()
        browser(site.url)
    })
}
