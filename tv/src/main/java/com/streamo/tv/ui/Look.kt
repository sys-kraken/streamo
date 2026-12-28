package com.streamo.tv.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.PointerIcon
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil3.request.ImageRequest
import coil3.request.target
import coil3.size.Scale
import com.streamo.tv.R
import com.streamo.tv.TvApp

/**
 * Streamo's black-and-white look, laid out the way people know from video apps on a TV. White means "you
 * are here": a button turns white, a video grows and gets a white outline. Pictures are the only colour.
 *
 * All sizes are for a screen 540 dp high (see MainActivity.attachBaseContext), whatever the box says.
 */
object Look {
    const val BLACK = 0xFF000000.toInt()
    /** Behind everything except a video. */
    const val GROUND = 0xFF0F0F0F.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    /** Second-line text on black, and on white when selected. */
    const val SOFT = 0xFFAAAAAA.toInt()
    const val SOFT_ON_WHITE = 0xFF4A4A4A.toInt()
    const val PANEL = 0xFF181818.toInt()
    const val RAISED = 0xFF272727.toInt()
    const val CHOSEN = 0xFF3F3F3F.toInt()
    /** A button under the mouse. White stays for the remote, which is in one place only. */
    const val HOVER = 0xFF545454.toInt()

    const val TITLE = 22f
    const val BODY = 16f
    const val SMALL = 14f

    /** How long something takes to grow, slide or fade. Only moves the graphics chip does by itself. */
    const val QUICK_MS = 140L
    const val GROWN = 1.06f
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun View.dp(v: Int): Int = context.dp(v)

fun fill(color: Int, radius: Int = 0): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius.toFloat()
}

val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

fun Context.label(text: CharSequence, size: Float = Look.BODY, color: Int = Look.WHITE, medium: Boolean = false, lines: Int = 1) =
    TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (medium) typeface = MEDIUM
        maxLines = lines
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

fun Context.icon(res: Int, size: Int = 20, color: Int = Look.WHITE) = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(color)
    layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
}

fun Context.column(gravity: Int = Gravity.NO_GRAVITY) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    this.gravity = gravity
}

fun Context.row(gravity: Int = Gravity.CENTER_VERTICAL) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    this.gravity = gravity
}

/** Size and margins in dp; [w] and [h] may be MATCH or WRAP. */
fun Context.box(w: Int, h: Int, left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0, weight: Float = 0f) =
    LinearLayout.LayoutParams(if (w < 0) w else dp(w), if (h < 0) h else dp(h), weight).apply {
        setMargins(dp(left), dp(top), dp(right), dp(bottom))
    }

fun Context.frame(w: Int, h: Int, gravity: Int = Gravity.NO_GRAVITY, left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0) =
    FrameLayout.LayoutParams(if (w < 0) w else dp(w), if (h < 0) h else dp(h), gravity).apply {
        setMargins(dp(left), dp(top), dp(right), dp(bottom))
    }

fun View.roundCorners(radius: Int) {
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, radius.toFloat())
    }
    clipToOutline = true
}

/** Under the mouse, or being pressed. */
val View.isPointedAt: Boolean get() = isHovered || isPressed

/** Gives way a little while OK or the mouse button is down, so a press is felt before anything opens. */
fun View.give(pressed: Boolean, rest: Float = 1f) {
    val size = if (pressed) rest * 0.96f else rest
    animate().scaleX(size).scaleY(size).setDuration(Look.QUICK_MS / 2).start()
}

/** The mouse pointer turns into a hand over things to click. */
fun View.clickable() { pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_HAND) }

/** Loads [url] at exactly the size it is shown, so a large thumbnail never sits in memory. */
fun ImageView.show(url: String?, width: Int, height: Int) {
    if (getTag(R.id.picture_url) == url && url != null && drawable != null) return
    setTag(R.id.picture_url, url)
    setImageDrawable(null as Drawable?)
    TvApp.images.enqueue(
        ImageRequest.Builder(context).data(url).size(width, height).scale(Scale.FILL).target(this).build()
    )
}

/** A button: grey, and white while the remote is on it. */
class ActionButton(context: Context, text: String, iconRes: Int = 0, val action: () -> Unit) : LinearLayout(context) {
    private val label = context.label(text, Look.BODY, medium = true)
    private val image = if (iconRes != 0) context.icon(iconRes) else null

    /** Drawn a step lighter, e.g. the chip whose list is showing. */
    var chosen = false
        set(value) { field = value; paint() }

    var text: String
        get() = label.text.toString()
        set(value) { if (value != text) label.text = value; contentDescription = value }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        isFocusable = true
        minimumHeight = dp(40)
        contentDescription = text
        if (image != null) addView(image)
        if (text.isNotEmpty()) {
            addView(label, context.box(WRAP, WRAP, left = if (image != null) 8 else 0))
            setPadding(dp(16), 0, dp(16), 0)
        } else {
            setPadding(dp(12), 0, dp(12), 0)
        }
        setOnClickListener { action() }
        clickable()
        paint()
    }

    fun setIcon(res: Int) { image?.setImageResource(res) }

    override fun onHoverChanged(hovered: Boolean) { super.onHoverChanged(hovered); paint() }
    override fun setPressed(pressed: Boolean) { if (pressed != isPressed) { super.setPressed(pressed); give(pressed); paint() } }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        paint()
    }

    private fun paint() {
        background = fill(if (isFocused) Look.WHITE else if (isPointedAt) Look.HOVER else if (chosen) Look.CHOSEN else Look.RAISED, dp(10))
        val ink = if (isFocused) Look.BLACK else Look.WHITE
        label.setTextColor(ink)
        image?.imageTintList = ColorStateList.valueOf(ink)
    }
}

/** A round button with only a picture. Its name is shown by the player while the remote is on it. */
class IconButton(
    context: Context, icon: Int, name: String, private val size: Int = 48,
    /** Set for a button only a mouse can reach, which then lies over a picture: the remote skips it. */
    private val mouseOnly: Boolean = false, val action: () -> Unit,
) : FrameLayout(context) {
    private val image = context.icon(icon, if (size > 48) 32 else 24)
    private val photo = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = GONE }
    var focused: () -> Unit = {}

    var name: String = name
        set(value) { field = value; contentDescription = value }

    init {
        isFocusable = !mouseOnly
        contentDescription = name
        addView(image, context.frame(if (size > 48) 32 else 24, if (size > 48) 32 else 24, Gravity.CENTER))
        addView(photo, context.frame(size - 8, size - 8, Gravity.CENTER))
        photo.roundCorners(dp(size - 8) / 2)
        setOnClickListener { action() }
        clickable()
        paint()
    }

    fun setIcon(res: Int) = image.setImageResource(res)

    override fun onHoverChanged(hovered: Boolean) { super.onHoverChanged(hovered); paint(); focused() }
    override fun setPressed(pressed: Boolean) { if (pressed != isPressed) { super.setPressed(pressed); give(pressed); paint() } }

    /** Shows a channel's picture in place of the icon, when it has one. */
    fun setPhoto(url: String?) {
        photo.visibility = if (url == null) GONE else VISIBLE
        image.visibility = if (url == null) VISIBLE else GONE
        if (url != null) photo.show(url, dp(size - 8), dp(size - 8))
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        paint()
        if (gainFocus) focused()
    }

    private fun paint() {
        background = fill(
            when {
                isFocused -> Look.WHITE
                mouseOnly -> if (isPointedAt) Look.HOVER else 0xD9202020.toInt()
                else -> if (isPointedAt) 0x59FFFFFF else 0x26FFFFFF
            }, dp(size) / 2,
        )
        image.imageTintList = ColorStateList.valueOf(if (isFocused) Look.BLACK else Look.WHITE)
    }
}

/** A full-width line with a title, an optional second line, and an optional value on the right. */
class LineButton(
    context: Context, title: String, detail: String? = null, value: String? = null,
    iconRes: Int = 0, checked: Boolean = false, private val idle: Int = 0, val action: () -> Unit,
) : LinearLayout(context) {
    private val titleView = context.label(title, Look.BODY, lines = 2)
    private val detailView = detail?.let { context.label(it, Look.SMALL, Look.SOFT, lines = 2) }
    private val valueView = context.label(value.orEmpty(), Look.BODY, Look.SOFT)
    private val lead = if (iconRes != 0) context.icon(iconRes) else null
    private val tick = if (checked) context.icon(R.drawable.ic_check) else null

    var value: String
        get() = valueView.text.toString()
        set(v) { valueView.text = v; contentDescription = "${titleView.text} $v" }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        minimumHeight = dp(if (detail != null) 60 else 48)
        contentDescription = listOfNotNull(title, value).joinToString(" ")
        setPadding(dp(16), dp(8), dp(16), dp(8))
        if (lead != null) { addView(lead); addView(View(context), context.box(12, 1)) }
        addView(context.column().apply {
            addView(titleView)
            if (detailView != null) addView(detailView, context.box(WRAP, WRAP, top = 4))
        }, LayoutParams(0, WRAP, 1f))
        addView(valueView, context.box(WRAP, WRAP, left = 16))
        if (tick != null) addView(tick)
        setOnClickListener { action() }
        clickable()
        paint()
    }

    override fun onHoverChanged(hovered: Boolean) { super.onHoverChanged(hovered); paint() }
    override fun setPressed(pressed: Boolean) { if (pressed != isPressed) { super.setPressed(pressed); paint() } }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        paint()
    }

    private fun paint() {
        background = fill(if (isFocused) Look.WHITE else if (isPointedAt) Look.CHOSEN else idle, dp(10))
        val ink = if (isFocused) Look.BLACK else Look.WHITE
        val soft = if (isFocused) Look.SOFT_ON_WHITE else Look.SOFT
        titleView.setTextColor(ink)
        detailView?.setTextColor(soft)
        valueView.setTextColor(soft)
        lead?.imageTintList = ColorStateList.valueOf(ink)
        tick?.imageTintList = ColorStateList.valueOf(ink)
    }
}
