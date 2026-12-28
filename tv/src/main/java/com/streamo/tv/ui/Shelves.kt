package com.streamo.tv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.leanback.widget.BaseGridView
import androidx.leanback.widget.VerticalGridView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView

/** One named row on Home. [cards] is null until it has loaded. */
data class Shelf(val id: String, val title: String, val cards: List<Card>?)

/** Rows of large cards under each other; each row slides by itself and remembers its place. */
@SuppressLint("ViewConstructor")
class Shelves(
    context: Context, width: Int, private val actions: CardActions,
    /** A row that hasn't loaded yet is about to be seen. */
    private val need: (String) -> Unit,
) : VerticalGridView(context), Pane {
    private var shelves: List<Shelf> = emptyList()
    private val places = HashMap<String, Int>()
    private val cardWidth = context.cardWidth(width)
    /** Cards that scrolled away, for any row to use again: making new ones is what stutters. */
    private val spare = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 12) }
    override val view: View get() = this

    private inner class Row(context: Context) : LinearLayout(context) {
        private val title = context.label("", 18f, medium = true)
        var id = ""
            private set
        val strip = CardStrip(context, cardWidth, dp(EDGE_LEFT), dp(EDGE_RIGHT), CardActions(actions.open, actions.more, moved = {
            remember()
            actions.moved()
        }))

        init {
            orientation = VERTICAL
            clipChildren = false
            clipToPadding = false
            descendantFocusability = FOCUS_AFTER_DESCENDANTS
            layoutParams = ViewGroup.LayoutParams(MATCH, WRAP)
            addView(title, context.box(WRAP, WRAP, left = EDGE_LEFT + 8, bottom = 10))
            strip.setRecycledViewPool(spare)
            addView(Slider(context, strip, (cardWidth - dp(16)) * 9 / 16 + dp(16)), LayoutParams(MATCH, WRAP))
        }

        private fun remember() { if (id.isNotEmpty() && strip.selectedPosition >= 0) places[id] = strip.selectedPosition }

        fun bind(shelf: Shelf) {
            title.text = shelf.title
            val cards = shelf.cards ?: Card.WAITING
            if (id == shelf.id) {
                strip.submit(cards)
            } else {
                id = "" // moves made while filling the row aren't the viewer's
                strip.submit(cards)
                strip.selectedPosition = (places[shelf.id] ?: 0).coerceAtMost(cards.lastIndex)
                id = shelf.id
            }
            if (shelf.cards == null) post { if (id == shelf.id) need(shelf.id) }
        }
    }

    private inner class Rows : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = shelves.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder = object : RecyclerView.ViewHolder(Row(context)) {}
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = (holder.itemView as Row).bind(shelves[position])
    }

    init {
        setNumColumns(1)
        verticalSpacing = dp(8)
        windowAlignment = BaseGridView.WINDOW_ALIGN_HIGH_EDGE
        windowAlignmentOffset = dp(8)
        windowAlignmentOffsetPercent = 0f
        itemAlignmentOffsetPercent = 0f
        setItemViewCacheSize(0)
        clipToPadding = false
        clipChildren = false
        setPadding(0, dp(8), 0, dp(24))
        itemAnimator = null
        adapter = Rows()
        followDrag { followMouse(scrolled = true) }
    }

    override fun onGenericMotionEvent(event: MotionEvent) = wheel(event, 1) || super.onGenericMotionEvent(event)

    override fun followMouse(scrolled: Boolean) {
        val rows = rows()
        val clicked = rows.firstOrNull { it.strip.wasClicked }
        if (clicked == null && !scrolled) return
        // The row that was clicked, else the one the remote was on, else the first that can be seen in full.
        val row = clicked
            ?: rows.firstOrNull { getChildAdapterPosition(it) == selectedPosition && it.top >= 0 }
            ?: rows.firstOrNull { it.top >= 0 } ?: return
        row.strip.followMouse(scrolled)
        getChildAdapterPosition(row).let { if (it >= 0 && it != selectedPosition) selectedPosition = it }
    }

    /** Shows [list]; rows that come, go or fill up don't move the remote off its row. */
    fun submit(list: List<Shelf>) {
        val old = shelves
        shelves = list
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = list.size
            override fun areItemsTheSame(a: Int, b: Int) = old[a].id == list[b].id
            override fun areContentsTheSame(a: Int, b: Int) = old[a] == list[b]
            override fun getChangePayload(a: Int, b: Int) = Unit // refill the row that is there instead of making a new one
        }).dispatchUpdatesTo(adapter!!)
        // Rows came or went: put them in place now. Until then the list still counts from the old ones, and
        // coming back from a video would highlight whatever used to be at that spot. A row that only filled up needs no such work.
        if (isLaidOut && old.map { it.id } != list.map { it.id }) {
            requestLayout()
            measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            layout(left, top, right, bottom)
        }
    }

    private fun rows() = (0 until childCount).mapNotNull { getChildAt(it) as? Row }

    override fun atEdge(key: Int): Boolean = when (key) {
        KeyEvent.KEYCODE_DPAD_UP -> selectedPosition <= 0
        KeyEvent.KEYCODE_DPAD_DOWN -> selectedPosition >= shelves.lastIndex
        else -> rows().firstOrNull { it.hasFocus() }?.strip?.atEdge(key) != false
    }

    override fun visibleCards() = rows().flatMap { it.strip.visibleCards() }
    override fun refreshProgress() = rows().forEach { it.strip.refreshProgress() }

    override fun toTop() {
        places.clear()
        rows().forEach { it.strip.selectedPosition = 0 }
        scrollToPosition(0)
        selectedPosition = 0
    }
}
