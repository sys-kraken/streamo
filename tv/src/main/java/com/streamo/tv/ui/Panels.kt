package com.streamo.tv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.streamo.tv.R

/** The places in the side menu. */
enum class Section(val label: String, val icon: Int) {
    SEARCH("Search", R.drawable.ic_search),
    HOME("Home", R.drawable.ic_home),
    SUBSCRIPTIONS("Subscriptions", R.drawable.ic_subscriptions),
    HISTORY("History", R.drawable.ic_history),
    LIKED("Liked videos", R.drawable.ic_like),
    SETTINGS("Settings", R.drawable.ic_settings),
}

/** A slim line of icons on the left. While the remote is in it, it opens and shows the names. */
@SuppressLint("ViewConstructor")
class Rail(context: Context, private val open: (Section) -> Unit) : LinearLayout(context) {
    private inner class Item(val section: Section) : LinearLayout(context) {
        private val image = context.icon(section.icon, 24)
        val name = context.label(section.label, Look.BODY, medium = true)
        var chosen = false
            set(value) { field = value; paint() }

        init {
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            contentDescription = section.label
            setPadding(dp(12), 0, dp(8), 0)
            addView(image)
            addView(name, context.box(WRAP, WRAP, left = 16))
            setOnClickListener { open(section) }
            clickable()
            paint()
        }

        override fun onHoverChanged(hovered: Boolean) { super.onHoverChanged(hovered); paint() }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            paint()
        }

        fun paint() {
            background = if (isFocused) fill(Look.WHITE, dp(24)) else if (isHovered) fill(Look.CHOSEN, dp(24)) else if (chosen) fill(Look.RAISED, dp(24)) else null
            val ink = if (isFocused) Look.BLACK else if (chosen || isHovered) Look.WHITE else Look.SOFT
            name.setTextColor(ink)
            image.imageTintList = ColorStateList.valueOf(ink)
        }
    }

    private val items = Section.entries.map { Item(it) }
    private val logo = context.logo()
    private val ground = Paint().apply { color = Look.GROUND }

    /** A back arrow for the mouse stands where the name is. */
    var backShown = false
        set(value) { field = value; logo.visibility = if (opened && !value) VISIBLE else INVISIBLE }

    /** Open shows the names; closed is only the icons. */
    var opened = true
        set(value) {
            if (field == value) return
            field = value
            logo.visibility = if (value && !backShown) VISIBLE else INVISIBLE
            items.forEach {
                it.name.visibility = if (value) VISIBLE else GONE
                it.layoutParams = it.layoutParams.apply { width = if (value) MATCH else dp(48) }
            }
            invalidate()
        }

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        setPadding(dp(12), dp(28), dp(12), dp(20))
        addView(logo, context.box(110, 22, left = 12, bottom = 22))
        items.forEach {
            if (it.section == Section.SETTINGS) addView(View(context), context.box(1, 0, weight = 1f))
            addView(it, context.box(MATCH, 48, bottom = 4))
        }
        opened = false
    }

    /** Hides what slides under it, without a see-through layer the box would have to mix every frame. */
    override fun onDraw(canvas: Canvas) = canvas.drawRect(0f, 0f, if (opened) width.toFloat() else dp(CLOSED).toFloat(), height.toFloat(), ground)

    fun mark(section: Section) = items.forEach { it.chosen = it.section == section }

    fun enter(section: Section) { items.first { it.section == section }.requestFocus() }

    /** Right goes back to the screen, or opens the place the remote is on. */
    fun key(code: Int, event: KeyEvent, toScreen: () -> Unit): Boolean {
        val at = items.indexOfFirst { it.isFocused }
        when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (event.repeatCount == 0) items.getOrNull(at).let { if (it == null || it.chosen) toScreen() else open(it.section) }
            KeyEvent.KEYCODE_DPAD_UP -> items.getOrNull(at - 1)?.requestFocus()
            KeyEvent.KEYCODE_DPAD_DOWN -> items.getOrNull(at + 1)?.requestFocus()
        }
        return true
    }

    companion object {
        const val CLOSED = 72
        const val OPEN = 240
    }
}

fun Context.logo() = ImageView(this).apply {
    setImageResource(R.drawable.logo)
    imageTintList = ColorStateList.valueOf(Look.WHITE)
    contentDescription = "Streamo"
}

/** A list of choices from the right edge, or a question in the middle, over whatever is on screen. */
class MenuPanel(context: Context) : FrameLayout(context) {
    private val title = context.label("", Look.TITLE - 2, medium = true, lines = 3).apply { setLineSpacing(0f, 1.1f) }
    private val list = context.column()
    private val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; isFocusable = false; addView(list) }
    private val panel = context.column()
    private var closed: () -> Unit = {}
    private var start = 0
    val isOpen: Boolean get() = visibility == VISIBLE

    init {
        setBackgroundColor(0x99000000.toInt())
        panel.addView(title, context.box(MATCH, WRAP, left = 16, right = 16, bottom = 16))
        panel.addView(scroll, context.box(MATCH, WRAP))
        addView(panel)
        visibility = GONE
    }

    fun open(name: String, items: List<MenuItem>, centred: Boolean = false, closed: () -> Unit) {
        this.closed = closed
        panel.background = fill(Look.PANEL, if (centred) dp(16) else 0)
        panel.layoutParams = if (centred) context.frame(360, WRAP, Gravity.CENTER) else context.frame(340, MATCH, Gravity.END)
        panel.setPadding(dp(20), dp(if (centred) 28 else 32), dp(20), dp(16))
        title.text = name
        list.removeAllViews()
        items.forEach { item ->
            list.addView(LineButton(context, item.label, item.detail, checked = item.checked) { close(); item.action() }, context.box(MATCH, WRAP, bottom = 4))
        }
        visibility = VISIBLE
        scroll.scrollTo(0, 0)
        start = items.indexOfFirst { it.checked }.coerceAtLeast(0)
        takeRemote()
    }

    /** Puts the highlight on the line with the tick, or the first. Also when a mouse opened the menu and the remote takes over. */
    fun takeRemote() { list.getChildAt(start)?.requestFocus() }

    fun close() {
        if (!isOpen) return
        closed() // first: hiding what has the highlight makes Android put it somewhere of its own choice
        visibility = GONE
        // These hold on to the screen or video the menu was opened from.
        closed = {}
        list.removeAllViews()
    }

    /** A mouse click beside the menu closes it. No click gets through to what is under the menu. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val beside = event.x < panel.left || event.x > panel.right || event.y < panel.top || event.y > panel.bottom
        if (event.actionMasked == MotionEvent.ACTION_UP && beside) close()
        return true
    }

    /** Keeps the arrows inside the menu. */
    fun key(code: Int): Boolean = when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> list.focusedChild === list.getChildAt(0)
        KeyEvent.KEYCODE_DPAD_DOWN -> list.focusedChild === list.getChildAt(list.childCount - 1)
        else -> true
    }
}
