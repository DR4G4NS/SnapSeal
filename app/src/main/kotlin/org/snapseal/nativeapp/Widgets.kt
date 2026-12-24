package org.snapseal.nativeapp

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.*
import android.text.TextUtils
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.view.setPadding
import kotlin.math.roundToInt

const val full = ViewGroup.LayoutParams.MATCH_PARENT
const val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
const val blackInk = 0xff171717.toInt()
const val yellow = 0xffffcd22.toInt()

val Context.ink get() = getColor(R.color.ink)
val Context.soft get() = getColor(R.color.soft)
val Context.page get() = getColor(R.color.bg)
val Context.surface get() = getColor(R.color.surface)
val Context.line get() = getColor(R.color.line)
fun Context.dp(value: Int) = if (value < 0) value else (value * resources.displayMetrics.density).roundToInt()

fun Context.shape(color: Int, radius: Int, stroke: Int = 0) = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(color)
    if (stroke != 0) setStroke((resources.displayMetrics.density * .6f).roundToInt().coerceAtLeast(1), stroke)
}

fun View.action(run: () -> Unit) {
    if (foreground == null) foreground = RippleDrawable(ColorStateList.valueOf(0x22888888), null,
        context.shape(Color.WHITE, 10))
    isFocusable = true
    setOnClickListener { run() }
}
fun View.pad(x: Int, y: Int = 0) = setPadding(context.dp(x), context.dp(y), context.dp(x), context.dp(y))

fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
fun LinearLayout.put(view: View, w: Int = full, h: Int = wrap, weight: Float = 0f,
                     left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0) {
    val params = LinearLayout.LayoutParams(context.dp(w), context.dp(h), weight)
    params.setMargins(context.dp(left), context.dp(top), context.dp(right), context.dp(bottom))
    addView(view, params)
}
fun LinearLayout.gap(size: Int) = put(Space(context), size, size)
fun FrameLayout.place(view: View, w: Int = full, h: Int = full,
                      align: Int = Gravity.CENTER, x: Int = 0, y: Int = 0) {
    val params = FrameLayout.LayoutParams(context.dp(w), context.dp(h), align)
    params.setMargins(context.dp(x), context.dp(y), context.dp(x), context.dp(y))
    addView(view, params)
}
fun Context.scroll(content: View) = ScrollView(this).apply {
    isVerticalScrollBarEnabled = false
    overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
    isFillViewport = true
    addView(content, full, wrap)
}
fun Context.label(value: String, size: Int = 14, color: Int = ink, bold: Boolean = false,
                  lines: Int = 1) = TextView(this).apply {
    text = value
    textSize = size.toFloat()
    setTextColor(color)
    gravity = Gravity.CENTER_VERTICAL
    typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    maxLines = lines
    ellipsize = TextUtils.TruncateAt.END
}
/** Localize controls only. Keep media names, bookmarks and user input in label(). */
fun Context.uiLabel(value: String, size: Int = 14, color: Int = ink, bold: Boolean = false,
                    lines: Int = 1) = label(uiText(value), size, color, bold, lines)

fun Context.icon(id: Int, color: Int? = ink) = ImageView(this).apply {
    setImageResource(id)
    if (color != null) setColorFilter(color)
    scaleType = ImageView.ScaleType.FIT_CENTER
}
fun Context.buttonIcon(id: Int, hint: String, color: Int = ink, run: () -> Unit) =
    icon(id, color).apply {
        contentDescription = uiText(hint)
        setPadding(dp(11))
        action(run)
    }
fun Context.pill(name: String, primary: Boolean = true, run: () -> Unit) =
    uiLabel(name, 15, if (primary) blackInk else ink, true).apply {
        gravity = Gravity.CENTER
        background = shape(if (primary) yellow else surface, 24)
        pad(16)
        action(run)
    }
fun Context.field(prompt: String) = EditText(this).apply {
    hint = uiText(prompt)
    setSingleLine()
    setTextColor(ink)
    setHintTextColor(soft)
    textSize = 15f
    background = null
    pad(0)
    isSaveEnabled = false
}
fun Context.option(id: Int, name: String, detail: String = "", run: () -> Unit) =
    dataOption(id, uiText(name), uiText(detail), run)

fun Context.dataOption(id: Int, name: String, detail: String = "", run: () -> Unit) = row().apply {
    pad(18, 8)
    minimumHeight = dp(56)
    put(icon(id), 23, 23)
    put(column().apply {
        put(label(name, 15, lines = 2))
        if (detail.isNotEmpty()) put(label(detail, 12, soft, lines = 3), top = 3)
    }, 0, wrap, 1f, left = 16, right = 10)
    put(icon(R.drawable.ic_forward, soft), 16, 16)
    action(run)
}
fun Context.heading(value: String) = dataHeading(uiText(value))
fun Context.dataHeading(value: String) = label(value, 21, ink, true).apply { pad(16) }
fun Context.spinner() = ProgressBar(this).apply {
    indeterminateTintList = ColorStateList.valueOf(yellow)
}
fun Context.message(value: String) = Toast.makeText(this, uiText(value), Toast.LENGTH_SHORT).show()
fun View.showKeyboard() {
    requestFocus()
    postDelayed({ if (isAttachedToWindow) context.getSystemService(InputMethodManager::class.java)
        .showSoftInput(this, 0) }, 90)
}
