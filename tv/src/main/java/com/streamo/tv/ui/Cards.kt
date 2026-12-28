package com.streamo.tv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.leanback.widget.BaseGridView
import androidx.leanback.widget.HorizontalGridView
import androidx.leanback.widget.VerticalGridView
import androidx.recyclerview.widget.RecyclerView
import com.streamo.app.data.ChannelRef
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.PlaylistRef
import com.streamo.app.data.SearchResult
import com.streamo.app.data.VideoItem
import com.streamo.app.ui.formatCount
import com.streamo.app.ui.formatDuration
import com.streamo.tv.R

/** One tile: a video, a channel or a playlist. */
data class Card(
    val key: String,
    val title: String,
    val line1: String,
    val line2: String,
    val picture: String?,
    val badge: String = "",
    val round: Boolean = false,
    val video: VideoItem? = null,
    val channel: ChannelRef? = null,
    val playlist: PlaylistRef? = null,
    /** Holds a place in a row that is still loading. */
    val waiting: Boolean = false,
) {
    companion object {
        val WAITING = (1..4).map { Card(key = "waiting $it", title = "", line1 = "", line2 = "", picture = null, waiting = true) }

        /** [note] replaces views and age, e.g. "Because you watched…" or the day it was watched. */
        fun of(v: VideoItem, note: String? = null) = Card(
            key = v.url, title = v.title, line1 = v.channelName,
            line2 = note ?: if (v.isLive) formatCount(v.views, "watching") else
                listOf(formatCount(v.views, "views"), v.uploaded.orEmpty()).filter { it.isNotBlank() }.joinToString(" • "),
            picture = v.thumbnail, badge = if (v.isLive) "LIVE" else formatDuration(v.durationSec), video = v,
        )

        fun of(c: ChannelRef, subscribers: Long = -1) = Card(
            key = c.url, title = c.name, line1 = formatCount(subscribers, "subscribers").ifEmpty { "Channel" }, line2 = "",
            picture = c.avatar, round = true, channel = c,
        )

        fun of(p: PlaylistRef) = Card(
            key = p.url, title = p.name, line1 = p.uploader, line2 = "Playlist",
            picture = p.thumbnail, badge = if (p.count > 0) "${p.count} videos" else "Playlist", playlist = p,
        )

        fun of(r: SearchResult) = when (r) {
            is SearchResult.Video -> of(r.video)
            is SearchResult.Channel -> of(r.channel, r.subscribers)
            is SearchResult.Playlist -> of(r.playlist)
        }
    }
}

@SuppressLint("ViewConstructor")
class CardView(context: Context, width: Int) : LinearLayout(context) {
    private val pad = dp(8)
    private val pictureWidth = width - 2 * pad
    private val pictureHeight = pictureWidth * 9 / 16
    private val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val badge = context.label("", Look.SMALL, medium = true).apply {
        background = fill(0xD9000000.toInt(), dp(4))
        setPadding(dp(6), dp(3), dp(6), dp(3))
    }
    private val watched = WatchedBar(context)
    private val holder = FrameLayout(context)
    private val title = context.label("", Look.BODY, medium = true, lines = 2).apply { setLineSpacing(0f, 1.1f) }
    private val line1 = context.label("", Look.SMALL, Look.SOFT)
    private val line2 = context.label("", Look.SMALL, Look.SOFT)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3).toFloat(); color = Look.WHITE }
    var card: Card? = null
        private set

    init {
        orientation = VERTICAL
        isFocusable = true
        setWillNotDraw(false)
        setPadding(pad, pad, pad, pad)
        layoutParams = ViewGroup.LayoutParams(width, WRAP)
        holder.addView(picture)
        holder.addView(badge, context.frame(WRAP, WRAP, Gravity.BOTTOM or Gravity.END, right = 6, bottom = 8))
        holder.addView(watched, context.frame(MATCH, 4, Gravity.BOTTOM))
        holder.roundCorners(dp(10))
        addView(holder, LayoutParams(pictureWidth, pictureHeight))
        addView(title, context.box(MATCH, WRAP, top = 12))
        addView(line1, context.box(MATCH, WRAP, top = 6))
        addView(line2, context.box(MATCH, WRAP, top = 4))
        clickable()
        // As tall as the longest text needs, so every card in a row is the same.
        layoutParams.height = heights.getOrPut(width) {
            title.minLines = 2
            measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            title.minLines = 1
            measuredHeight
        }
    }

    fun bind(c: Card) {
        card = c
        isHovered = false // the card that was here before had the mouse on it
        title.text = c.title
        line1.text = c.line1
        line2.text = c.line2
        badge.text = c.badge
        badge.visibility = if (c.badge.isEmpty()) GONE else VISIBLE
        contentDescription = if (c.waiting) "Loading" else "${c.title}, ${c.line1}"
        val size = if (c.round) pictureHeight * 4 / 5 else pictureHeight
        picture.layoutParams = FrameLayout.LayoutParams(if (c.round) size else pictureWidth, size, Gravity.CENTER)
        picture.background = if (c.round) fill(Look.CHOSEN, size / 2) else null
        if (c.round) picture.roundCorners(size / 2) else picture.clipToOutline = false
        holder.background = if (c.round) null else fill(Look.RAISED)
        picture.show(c.picture, if (c.round) size else pictureWidth, size)
        refreshProgress()
    }

    /** The bar along the bottom of the picture: how much of it you've watched. */
    fun refreshProgress() {
        watched.fraction = card?.video?.let { LibraryStore.watch.value[it.url]?.fraction }?.takeIf { it > 0.02f } ?: 0f
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        val size = if (gainFocus) Look.GROWN else 1f
        animate().scaleX(size).scaleY(size).setDuration(Look.QUICK_MS).start()
        invalidate()
    }

    override fun onHoverChanged(hovered: Boolean) { super.onHoverChanged(hovered); invalidate() }
    override fun setPressed(pressed: Boolean) {
        if (pressed == isPressed) return
        super.setPressed(pressed)
        give(pressed, rest = if (isFocused) Look.GROWN else 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!isFocused && !isPointedAt) return
        outline.color = if (isFocused) Look.WHITE else Look.SOFT
        val gap = dp(3) + outline.strokeWidth / 2
        if (card?.round == true) {
            canvas.drawCircle(holder.left + holder.width / 2f, holder.top + holder.height / 2f, pictureHeight * 2 / 5 + gap, outline)
        } else {
            val corner = dp(10) + gap
            canvas.drawRoundRect(holder.left - gap, holder.top - gap, holder.right + gap, holder.bottom + gap, corner, corner, outline)
        }
    }

    private companion object {
        /** By width; measuring is slow enough on a TV box to do it only once. */
        val heights = HashMap<Int, Int>()
    }
}

private class WatchedBar(context: Context) : View(context) {
    private val paint = Paint()
    var fraction = 0f
        set(value) { field = value; visibility = if (value > 0f) VISIBLE else GONE; invalidate() }

    override fun onDraw(canvas: Canvas) {
        paint.color = 0xB3555555.toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.color = Look.WHITE
        canvas.drawRect(0f, 0f, width * fraction, height.toFloat(), paint)
    }
}

/** What a list of cards does with the remote. */
class CardActions(
    val open: (Card, Int) -> Unit,
    /** OK held down, or the Menu button. */
    val more: (Card) -> Unit = {},
    val nearEnd: () -> Unit = {},
    val moved: () -> Unit = {},
)

private class CardAdapter(private val cardWidth: Int, private val actions: CardActions) : RecyclerView.Adapter<CardAdapter.Holder>() {
    class Holder(val view: CardView) : RecyclerView.ViewHolder(view)

    var items: List<Card> = emptyList()
    /** The card a mouse clicked last; the remote carries on from there, also when the list has changed since. */
    var clicked: String? = null
    val clickedAt: Int get() = if (clicked == null) -1 else items.indexOfFirst { it.key == clicked }

    override fun getItemCount() = items.size
    override fun onCreateViewHolder(parent: ViewGroup, type: Int): Holder {
        val holder = Holder(CardView(parent.context, cardWidth))
        // Rows share their cards, so ask which row this one is in now instead of who made it.
        fun here() = holder.bindingAdapter as? CardAdapter
        holder.view.setOnClickListener {
            val at = holder.bindingAdapterPosition
            here()?.run { items.getOrNull(at)?.takeIf { !it.waiting }?.let { if (!holder.view.isFocused) clicked = it.key; actions.open(it, at) } }
        }
        fun more(): Boolean { holder.view.card?.takeIf { !it.waiting }?.let { here()?.actions?.more?.invoke(it) }; return true }
        holder.view.setOnLongClickListener { more() }
        holder.view.setOnContextClickListener { more() } // the right mouse button
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.view.bind(items[position])
}

/** Shows [cards]; adding to the end keeps everything else still. */
private fun CardAdapter.submit(cards: List<Card>) {
    val old = items
    items = cards
    when {
        cards.size > old.size && old.isNotEmpty() && cards.subList(0, old.size) == old -> notifyItemRangeInserted(old.size, cards.size - old.size)
        cards != old -> @SuppressLint("NotifyDataSetChanged") notifyDataSetChanged()
    }
}

/** Something that fills the space under a screen's header. */
interface Pane {
    val view: View
    /** True when pressing [key] would leave it. */
    fun atEdge(key: Int): Boolean
    fun visibleCards(): List<Card>
    fun refreshProgress()
    fun toTop()
    /** The remote is used again after a mouse: carry on from what was clicked or, if [scrolled], from what is in view now, instead of jumping back. */
    fun followMouse(scrolled: Boolean)
}

/** Where the remote should carry on in this list, or null when its place is still in view. */
private fun BaseGridView.placeInView(clicked: Int, scrolled: Boolean, seen: (View) -> Boolean): Int? {
    if (clicked >= 0) return clicked
    if (!scrolled) return null
    if (findViewHolderForAdapterPosition(selectedPosition)?.itemView?.let(seen) == true) return null
    return (0 until childCount).map { getChildAt(it) }.firstOrNull(seen)?.let { getChildAdapterPosition(it) }
}

/**
 * One click of a mouse wheel is one row, [step] items further. It selects, and doesn't only scroll: these lists
 * go back to what is selected whenever something loads.
 */
fun BaseGridView.wheel(event: MotionEvent, step: Int): Boolean {
    if (event.actionMasked != MotionEvent.ACTION_SCROLL || !event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return false
    val turned = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
    val count = adapter?.itemCount ?: 0
    if (turned == 0f || count == 0) return false
    val to = (selectedPosition.coerceAtLeast(0) + if (turned < 0) step else -step).coerceIn(0, count - 1)
    if (to != selectedPosition) setSelectedPositionSmooth(to)
    return true
}

/** For the same reason, what a list was dragged to becomes selected. */
fun BaseGridView.followDrag(follow: () -> Unit) = addOnScrollListener(object : RecyclerView.OnScrollListener() {
    private var dragged = false

    override fun onScrollStateChanged(view: RecyclerView, state: Int) {
        if (state == RecyclerView.SCROLL_STATE_DRAGGING) dragged = true
        if (state == RecyclerView.SCROLL_STATE_IDLE && dragged) { dragged = false; post(follow) }
    }
})

/** The size of a card when three fit across; the edges leave room for the one that grows. */
fun Context.cardWidth(paneWidth: Int) = (paneWidth - dp(EDGE_LEFT) - dp(EDGE_RIGHT)) / CardGrid.COLUMNS

const val EDGE_LEFT = 8
const val EDGE_RIGHT = 20

/** A list with three cards across, the selected row at the top. */
@SuppressLint("ViewConstructor")
class CardGrid(context: Context, width: Int, private val actions: CardActions) : VerticalGridView(context), Pane {
    private val cards = CardAdapter(context.cardWidth(width), actions)
    val items: List<Card> get() = cards.items
    override val view: View get() = this

    init {
        setNumColumns(COLUMNS)
        setColumnWidth(context.cardWidth(width))
        verticalSpacing = dp(12)
        windowAlignment = BaseGridView.WINDOW_ALIGN_HIGH_EDGE
        windowAlignmentOffset = dp(8)
        windowAlignmentOffsetPercent = 0f
        itemAlignmentOffsetPercent = 0f
        setItemViewCacheSize(0)
        setHasFixedSize(true)
        clipToPadding = false
        setPadding(dp(EDGE_LEFT), dp(8), dp(EDGE_RIGHT), dp(24))
        itemAnimator = null
        adapter = cards
        addOnChildViewHolderSelectedListener(object : androidx.leanback.widget.OnChildViewHolderSelectedListener() {
            override fun onChildViewHolderSelected(parent: RecyclerView, child: ViewHolder?, position: Int, subposition: Int) {
                if (position >= items.size - 2 * COLUMNS) post { actions.nearEnd() }
                actions.moved()
            }
        })
        followDrag { followMouse(scrolled = true) }
    }

    override fun onGenericMotionEvent(event: MotionEvent) = wheel(event, COLUMNS) || super.onGenericMotionEvent(event)

    /** Shows [list], staying on the same video if it is still there. */
    fun submit(list: List<Card>) {
        val key = items.getOrNull(selectedPosition)?.key
        cards.submit(list)
        val at = list.indexOfFirst { it.key == key }
        if (at >= 0 && at != selectedPosition) selectedPosition = at
    }

    override fun followMouse(scrolled: Boolean) {
        placeInView(cards.clickedAt, scrolled) { it.top >= 0 && it.bottom <= height }?.let { selectedPosition = it }
        cards.clicked = null
    }

    override fun visibleCards(): List<Card> = (0 until childCount).mapNotNull { (getChildAt(it) as? CardView)?.card }

    override fun toTop() { cards.clicked = null; scrollToPosition(0); selectedPosition = 0 }

    override fun refreshProgress() {
        for (i in 0 until childCount) (getChildAt(i) as? CardView)?.refreshProgress()
    }

    override fun atEdge(key: Int): Boolean {
        val at = selectedPosition.coerceAtLeast(0)
        return when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> at < COLUMNS
            KeyEvent.KEYCODE_DPAD_LEFT -> at % COLUMNS == 0
            KeyEvent.KEYCODE_DPAD_RIGHT -> at % COLUMNS == COLUMNS - 1 || at == items.lastIndex
            KeyEvent.KEYCODE_DPAD_DOWN -> at / COLUMNS == items.lastIndex / COLUMNS
            else -> false
        }
    }

    companion object {
        const val COLUMNS = 3
    }
}

/** One line of cards that slides under the remote. */
@SuppressLint("ViewConstructor")
class CardStrip(context: Context, cardWidth: Int, left: Int, right: Int, private val actions: CardActions) : HorizontalGridView(context) {
    private val cards = CardAdapter(cardWidth, actions)
    val items: List<Card> get() = cards.items

    init {
        setNumRows(1)
        // Every card is equally tall, so one measurement will do for all rows.
        setRowHeight(CardView(context, cardWidth).layoutParams.height)
        setPadding(left, 0, right, 0)
        windowAlignment = BaseGridView.WINDOW_ALIGN_HIGH_EDGE
        windowAlignmentOffset = left
        windowAlignmentOffsetPercent = 0f
        itemAlignmentOffsetPercent = 0f
        setItemViewCacheSize(0)
        clipToPadding = false
        clipChildren = false
        itemAnimator = null
        adapter = cards
        addOnChildViewHolderSelectedListener(object : androidx.leanback.widget.OnChildViewHolderSelectedListener() {
            override fun onChildViewHolderSelected(parent: RecyclerView, child: ViewHolder?, position: Int, subposition: Int) = actions.moved()
        })
        followDrag { followMouse(scrolled = true) }
    }

    /** Shows [list], staying on the same video if it is still there. */
    fun submit(list: List<Card>) {
        if (list == items) return
        val key = items.getOrNull(selectedPosition)?.key
        cards.submit(list)
        val at = list.indexOfFirst { it.key == key }
        if (at >= 0 && at != selectedPosition) selectedPosition = at
    }

    val wasClicked: Boolean get() = cards.clickedAt >= 0

    fun followMouse(scrolled: Boolean) {
        placeInView(cards.clickedAt, scrolled) { it.left >= 0 && it.right <= width }?.let { selectedPosition = it }
        cards.clicked = null
    }

    fun visibleCards(): List<Card> = (0 until childCount).mapNotNull { (getChildAt(it) as? CardView)?.card }

    fun refreshProgress() {
        for (i in 0 until childCount) (getChildAt(i) as? CardView)?.refreshProgress()
    }

    fun atEdge(key: Int): Boolean = when (key) {
        KeyEvent.KEYCODE_DPAD_LEFT -> selectedPosition <= 0
        KeyEvent.KEYCODE_DPAD_RIGHT -> selectedPosition >= cards.itemCount - 1
        else -> true
    }
}

/** A row that slides sideways, with an arrow at each end while a mouse is over it: a mouse wheel only goes up and down. */
@SuppressLint("ViewConstructor")
class Slider(context: Context, private val strip: HorizontalGridView, pictureHeight: Int) : FrameLayout(context) {
    private val back = IconButton(context, R.drawable.ic_left, "Back in this row", mouseOnly = true) { slide(-1) }
    private val on = IconButton(context, R.drawable.ic_right, "Further in this row", mouseOnly = true) { slide(1) }
    private var over = false
    /** Not at once: pressing the mouse button also counts as leaving, and the arrow must still be there to click. */
    private val left = Runnable { over = false; showArrows() }

    init {
        clipChildren = false
        clipToPadding = false
        addView(strip, LayoutParams(MATCH, WRAP))
        listOf(back to Gravity.START, on to Gravity.END).forEach { (arrow, side) ->
            arrow.visibility = GONE
            addView(arrow, context.frame(48, 48, side, left = 12, right = 12).apply { topMargin = (pictureHeight - dp(48)) / 2 })
        }
        strip.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) { if (over) post(::showArrows) }
        })
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        super.dispatchHoverEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) postDelayed(left, 400) else pointedAt()
        return true // so it is told when the mouse leaves
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (over) pointedAt()
        return super.dispatchTouchEvent(event)
    }

    private fun pointedAt() {
        removeCallbacks(left)
        if (over) return
        over = true
        showArrows()
    }

    private fun card(i: Int): View? = strip.getChildAt(i)

    private fun showArrows() {
        val first = card(0)
        val last = card(strip.childCount - 1)
        val more = first != null && last != null && over
        back.visibility = if (more && (strip.getChildAdapterPosition(first!!) > 0 || first.left < 0)) VISIBLE else GONE
        on.visibility = if (more && (strip.getChildAdapterPosition(last!!) < strip.adapter!!.itemCount - 1 || last.right > width)) VISIBLE else GONE
    }

    /** As many cards further as fit on the screen. */
    private fun slide(direction: Int) {
        val seen = (0 until strip.childCount).mapNotNull(::card).filter { it.left >= 0 && it.right <= width }
        val from = strip.getChildAdapterPosition(seen.firstOrNull() ?: return)
        val last = strip.adapter!!.itemCount - 1
        if (from >= 0 && last >= 0) strip.setSelectedPositionSmooth((from + direction * seen.size).coerceIn(0, last)) // not while the row is being replaced
    }
}
