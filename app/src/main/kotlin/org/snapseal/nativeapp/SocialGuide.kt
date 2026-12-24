package org.snapseal.nativeapp

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager

/** Diagrams built with the app's own views. No site screenshots or network access. */
private fun MainActivity.guidePicture(site: Site, step: Int): View {
    val diagram = column().apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        background = shape(surface, 8, line)
        clipToOutline = true
    }
    fun guideButton(id: Int, title: String) = row().apply {
        gravity = Gravity.CENTER
        background = shape(yellow, 16)
        put(icon(id, blackInk), 16, 16)
        put(uiLabel(title, 11, blackInk, true), wrap, wrap, left = 4)
        pad(9)
    }
    fun lineMark(width: Int) = View(this).apply {
        background = shape(soft, 4)
        alpha = .33f
        minimumWidth = dp(width)
    }
    fun tag(symbol: Int) = FrameLayout(this).apply {
        background = shape(page, 20)
        place(icon(symbol, ink), 16, 16)
    }
    when (step) {
        0 -> {
            diagram.put(FrameLayout(this).apply {
                val gradient = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(0xff383c78.toInt(), 0xffac5f8b.toInt(), 0xffffa857.toInt()))
                background = gradient
                place(icon(R.drawable.ic_play, Color.WHITE), 34, 34)
                place(icon(site.icon, null), 20, 20, Gravity.TOP or Gravity.START, 8, 8)
            }, full, 76)
            diagram.put(row().apply {
                put(tag(R.drawable.lib_heart), 28, 28)
                put(tag(R.drawable.player_comments), 28, 28, left = 6)
                put(View(this@guidePicture), 0, wrap, 1f)
                put(guideButton(R.drawable.ic_share, "Compartir"), wrap, 28, right = 2)
            }, full, 44, left = 8, right = 6)
        }
        1 -> {
            diagram.put(row().apply {
                put(icon(site.icon, null), 22, 22)
                put(column().apply { put(lineMark(68), 68, 5); put(lineMark(38), 38, 4, top = 5) },
                    0, wrap, 1f, left = 8)
                put(icon(R.drawable.ic_more, soft), 16, 16)
            }, full, 38, left = 10, right = 10)
            diagram.put(column().apply {
                background = shape(page, 10)
                gravity = Gravity.CENTER_HORIZONTAL
                put(lineMark(32), 32, 3, top = 5)
                put(uiLabel("Compartir", 11, ink, true), wrap, 22)
                put(row().apply {
                    gravity = Gravity.CENTER
                    put(guideButton(R.drawable.ic_copy, "Copiar enlace"), wrap, 32)
                    put(icon(R.drawable.ic_share, soft), 16, 16, left = 15)
                    put(icon(R.drawable.ic_more, soft), 16, 16, left = 12)
                }, full, 42)
            }, full, 82)
        }
        else -> {
            diagram.gravity = Gravity.CENTER_HORIZONTAL
            diagram.put(label("SnapSeal", 20, yellow, true), wrap, 38)
            diagram.put(row().apply {
                background = shape(page, 6)
                put(icon(site.icon, null), 16, 16, left = 8)
                put(label(site.domain, 11, soft), 0, wrap, 1f, left = 8, right = 8)
            }, full, 30, left = 14, right = 14)
            diagram.put(guideButton(R.drawable.ic_download, "Pegar y descargar"), wrap, 32, top = 8)
        }
    }
    return diagram
}

private fun MainActivity.guideStep(site: Site, index: Int) = when (index) {
    0 -> uiFormat("Abre {0} y toca Compartir.", site.name)
    1 -> uiText("Toca Copiar enlace y abre SnapSeal.")
    else -> uiText("Pulsa Pegar y descargar y elige un formato.")
}

private fun MainActivity.guideCard(site: Site): View {
    val content = column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        put(row().apply {
            put(uiLabel("Cómo descargar", 17, ink, true, 2), 0, wrap, 1f, right = 6)
            put(icon(site.icon, null), 20, 20)
        }, left = 16, top = 16, right = 16)
        repeat(2) { step ->
            put(label(guideStep(site, step), 14, soft, lines = 4), left = 16,
                top = if (step == 0) 18 else 16, right = 12)
            put(guidePicture(site, step), 206, 122, top = if (step == 0) 10 else 8)
        }
        gap(16)
    }
    return scroll(content).apply {
        background = shape(page, 16)
        clipToOutline = true
        isClickable = true
    }
}

internal fun MainActivity.socialGuide(start: Site? = null) {
    val order = listOf(socials[0], socials[2], socials[1], socials[3])
    val initial = order.indexOf(start).coerceAtLeast(0)
    val tabs = row().apply { gravity = Gravity.CENTER }
    val pager = ViewPager(this)
    val narrow = resources.configuration.screenWidthDp < 324
    val sheetHeight = (resources.configuration.screenHeightDp - 188).coerceIn(144, 416)
    pager.overScrollMode = View.OVER_SCROLL_NEVER
    pager.pageMargin = dp(14)
    pager.adapter = object : PagerAdapter() {
        override fun getCount() = order.size
        override fun isViewFromObject(view: View, item: Any) = view === item
        override fun instantiateItem(container: ViewGroup, position: Int): View =
            guideCard(order[position]).also { container.addView(it) }
        override fun destroyItem(container: ViewGroup, position: Int, item: Any) {
            container.removeView(item as View)
        }
    }
    fun update(position: Int) {
        for (i in 0 until tabs.childCount) {
            tabs.getChildAt(i).apply {
                isSelected = i == position
                alpha = if (isSelected) 1f else .65f
                scaleX = if (isSelected) 1f else .78f
                scaleY = scaleX
            }
        }
    }
    order.forEachIndexed { index, site ->
        tabs.put(FrameLayout(this).apply {
            contentDescription = uiFormat("Guía de {0}", site.name)
            place(icon(site.icon, null), 32, 32)
            action { pager.setCurrentItem(index, true) }
        }, 48, 48)
    }
    pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
        override fun onPageSelected(position: Int) = update(position)
    })
    pager.setCurrentItem(initial, false)
    update(initial)
    val side = if (narrow) 24 else 48
    val body = column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        put(tabs, wrap, 48, bottom = if (sheetHeight < 300) 4 else 20)
        put(FrameLayout(this@socialGuide).apply {
            clipChildren = false
            place(pager, full, full, x = side)
        }, full, sheetHeight)
        put(buttonIcon(R.drawable.ic_close, "Cerrar guía", Color.WHITE) { pop() }.apply {
            background = shape(0x55000000, 24, Color.WHITE)
        }, 48, 48, top = if (sheetHeight < 300) 4 else 24)
    }
    push(FrameLayout(this).apply {
        setBackgroundColor(0xb3000000.toInt())
        setOnClickListener { pop() }
        place(body, full, wrap)
    })
}

internal fun MainActivity.socialGuideDetail(site: Site) {
    val content = column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        repeat(3) { step ->
            put(row().apply {
                put(label((step + 1).toString(), 13, blackInk, true).apply {
                    gravity = Gravity.CENTER
                    background = shape(yellow, 14)
                }, 24, 24)
                put(label(guideStep(site, step), 14, ink, lines = 4), 0, wrap, 1f, left = 12)
            }, left = 18, right = 16, top = 16, bottom = 12)
            put(guidePicture(site, step), 206, 122)
        }
        gap(16)
    }
    push(column().apply {
        put(dataBar(uiFormat("Guía de {0}", site.name), icon(site.icon, null).apply { pad(10, 10) }), full, 56)
        put(scroll(content), full, 0, 1f)
        put(pill("Abrir ${site.name}") { pop(); browser(site.url) }, full, 44, left = 16, right = 16, top = 10, bottom = 16)
    })
}
