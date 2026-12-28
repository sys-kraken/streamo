package com.streamo.tv.ui

import android.content.Context
import android.content.res.ColorStateList
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.VideoItem
import com.streamo.tv.Problems
import com.streamo.tv.TvApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * A part of a screen the remote can be in: the chips, the list, a row of buttons. Moving between
 * parts is decided here and not left to Android, which guesses by distance and sometimes gets lost.
 */
class Zone(val view: View, val enter: () -> Boolean, val atEdge: (key: Int) -> Boolean)

abstract class Screen(protected val host: Host) {
    protected val context: Context = host.context
    protected val scope = MainScope()
    val root: LinearLayout = context.column()
    protected val zones = mutableListOf<Zone>()
    private var lastZone = -1

    /** On screen again, or for the first time. */
    open fun shown() {}
    /** The internet came back. */
    open fun online() {}
    /** The remote is used again after a mouse. */
    open fun followMouse(scrolled: Boolean) {}

    fun hidden() {
        zones.indexOfFirst { it.view.hasFocus() }.let { if (it >= 0) lastZone = it } // already in the side menu: keep it
    }

    fun destroy() = scope.cancel()

    /** Puts the highlight back where it was, or on the first thing there is. */
    open fun enter(): Boolean {
        val order = listOfNotNull(zones.getOrNull(lastZone)) + zones.asReversed()
        return order.any { it.view.visibility == View.VISIBLE && it.enter() }
    }

    /** Arrow keys. True means handled; false leaves the move to the list the highlight is in. */
    open fun key(code: Int, event: KeyEvent): Boolean {
        val at = zones.indexOfFirst { it.view.hasFocus() }
        if (at < 0) return enter()
        if (!zones[at].atEdge(code)) return false
        // Holding an arrow stops at the end of a list instead of running off it.
        if (event.repeatCount > 0) return true
        lastZone = at
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> host.focusRail()
            KeyEvent.KEYCODE_DPAD_UP -> (at - 1 downTo 0).any { zones[it].view.visibility == View.VISIBLE && zones[it].enter() }
            KeyEvent.KEYCODE_DPAD_DOWN -> (at + 1..zones.lastIndex).any { zones[it].view.visibility == View.VISIBLE && zones[it].enter() }
        }
        return true
    }

    protected fun heading(text: String) = context.label(text, Look.TITLE, medium = true)
}

/** A row of buttons; remembers which one the remote was on. */
class ButtonRow(context: Context) : HorizontalScrollView(context) {
    private val line = context.row()
    private var last: View? = null
    val buttons: List<ActionButton> get() = (0 until line.childCount).mapNotNull { line.getChildAt(it) as? ActionButton }.filter { it.visibility == VISIBLE }

    init {
        isHorizontalScrollBarEnabled = false
        isFocusable = false
        overScrollMode = OVER_SCROLL_NEVER
        addView(line)
    }

    fun add(button: ActionButton) = line.addView(button, context.box(WRAP, 40, right = 8))
    fun clear() { line.removeAllViews(); last = null }

    override fun requestChildFocus(child: View?, focused: View?) {
        super.requestChildFocus(child, focused)
        last = focused
    }

    fun zone(first: () -> View? = { null }) = Zone(
        this,
        enter = { (last?.takeIf { it in buttons } ?: first() ?: buttons.firstOrNull())?.requestFocus() == true },
        atEdge = { key ->
            when (key) {
                KeyEvent.KEYCODE_DPAD_LEFT -> buttons.firstOrNull()?.isFocused != false
                KeyEvent.KEYCODE_DPAD_RIGHT -> buttons.lastOrNull()?.isFocused != false
                else -> true
            }
        },
    )
}

/** In place of a list: loading, nothing there, or what went wrong with a way to try again. */
class StatusView(context: Context) : LinearLayout(context) {
    private val spinner = ProgressBar(context).apply { indeterminateTintList = ColorStateList.valueOf(Look.WHITE) }
    private val title = context.label("", Look.TITLE, medium = true, lines = 3).apply { gravity = Gravity.CENTER }
    private val body = context.label("", Look.BODY, Look.SOFT, lines = 4).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) }
    private var retry: () -> Unit = {}
    private val button = ActionButton(context, "Try again") { retry() }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(48), 0, dp(48), dp(48))
        addView(spinner, context.box(48, 48))
        addView(title, context.box(WRAP, WRAP))
        addView(body, context.box(WRAP, WRAP, top = 12))
        addView(button, context.box(WRAP, 44, top = 24))
        // Holds the remote's place while loading, so the list can take over when it is ready.
        isFocusable = true
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        loading()
    }

    private fun set(loading: Boolean, titleText: String, bodyText: String, buttonText: String? = null) {
        val hadFocus = hasFocus()
        visibility = VISIBLE
        spinner.visibility = if (loading) VISIBLE else GONE
        title.text = titleText
        title.visibility = if (titleText.isEmpty()) GONE else VISIBLE
        body.text = bodyText
        body.visibility = if (bodyText.isEmpty()) GONE else VISIBLE
        buttonText?.let { button.text = it }
        button.visibility = if (buttonText != null) VISIBLE else GONE
        if (hadFocus) enter()
    }

    fun loading(text: String = "") = set(true, "", text)
    /** Always with a button, so there is something for the remote to be on. */
    fun empty(title: String, body: String, buttonText: String, action: () -> Unit) { retry = action; set(false, title, body, buttonText) }
    fun failed(message: String, retry: () -> Unit) { this.retry = retry; set(false, message, "", "Try again") }

    fun enter(): Boolean = if (button.visibility == VISIBLE) button.requestFocus() else requestFocus()
}

/** A screen that is mostly a list of cards, with something above it. */
abstract class ListScreen(host: Host) : Screen(host) {
    protected val header: LinearLayout = context.column()
    protected val status = StatusView(context)
    protected val body = FrameLayout(context)
    protected val grid = CardGrid(context, host.contentWidth, CardActions(::open, ::more, ::nearEnd, ::moved))
    /** What fills the screen under the header: the grid, or something a screen brings itself. */
    protected var pane: Pane = grid
        private set
    private var loading: Job? = null
    protected val isLoading: Boolean get() = loading?.isActive == true
    /** The last load failed; run this when the internet comes back. */
    private var again: (() -> Unit)? = null
    private var fetching = false
    private var fetchAfter = 0L
    /** Over the bottom of the list while the next page is on its way, or when it didn't come. */
    private val footer = context.label("", Look.SMALL, medium = true).apply {
        background = fill(Look.CHOSEN, context.dp(10))
        setPadding(context.dp(16), context.dp(8), context.dp(16), context.dp(8))
        visibility = View.GONE
    }

    protected val listZone = Zone(
        body,
        enter = { if (pane.view.visibility == View.VISIBLE) pane.view.requestFocus() else status.enter() },
        atEdge = { key -> if (pane.view.hasFocus()) pane.atEdge(key) else true },
    )

    init {
        header.setPadding(context.dp(EDGE_LEFT + 8), 0, context.dp(EDGE_RIGHT + 8), context.dp(8))
        root.addView(header, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))
        body.addView(grid, FrameLayout.LayoutParams(MATCH, MATCH))
        body.addView(status, FrameLayout.LayoutParams(MATCH, MATCH))
        body.addView(footer, context.frame(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, bottom = 20))
        grid.visibility = View.GONE
    }

    /** Shows [cards], or the empty message when there are none. */
    protected fun show(cards: List<Card>, emptyTitle: String, emptyBody: String) = show(grid, cards.isEmpty(), emptyTitle, emptyBody) { grid.submit(cards) }

    /** The button under an empty message. */
    protected open fun wayOut(): Pair<String, () -> Unit> = "Go to Home" to host::goHome

    /** Shows [next] once [fill] has put something in it, or the empty message. */
    protected fun show(next: Pane, isEmpty: Boolean, emptyTitle: String, emptyBody: String, fill: () -> Unit) {
        again = null
        val wasHere = body.hasFocus()
        if (isEmpty) {
            status.visibility = View.VISIBLE
            if (wasHere) status.requestFocus()
            pane.view.visibility = View.GONE
            wayOut().let { (name, action) -> status.empty(emptyTitle, emptyBody, name, action) }
        } else {
            next.view.visibility = View.VISIBLE
            fill()
            if (wasHere && !next.view.hasFocus()) next.view.requestFocus()
            if (pane !== next) pane.view.visibility = View.GONE
            status.visibility = View.GONE
        }
        pane = next
    }

    protected fun toTop() = pane.toTop()

    /** Loading, in place of a list that is still empty but may get something. */
    protected fun showLoading() {
        status.visibility = View.VISIBLE
        if (body.hasFocus()) status.requestFocus()
        pane.view.visibility = View.GONE
        status.loading()
    }

    /** Runs [block], which adds the next page. When it fails the list stays as it is, and moving on tries again. */
    protected fun fetchMore(block: suspend () -> Unit) {
        if (fetching || SystemClock.uptimeMillis() < fetchAfter) return
        fetching = true
        tell("Loading more")
        scope.launch {
            try {
                withTimeout(PATIENCE_MS / 2) { block() }
                tell(null)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                fetchAfter = SystemClock.uptimeMillis() + 3_000 // not again for every step of the remote
                if (pane.view.visibility == View.VISIBLE) {
                    tell("Couldn't load more. Keep going down to try again")
                    root.postDelayed({ if (!fetching) tell(null) }, 4_000)
                } else {
                    tell(null)
                    status.failed(Problems.explain(e, TvApp.isOnline(context))) { fetchAfter = 0; showLoading(); fetchMore(block) }
                }
            } finally {
                fetching = false
            }
        }
    }

    /** The viewer asked for something else: no need to wait after a failure. */
    protected fun fetchNow() { fetchAfter = 0 }

    private fun tell(text: String?) {
        if (text != null) footer.text = text
        footer.visibility = if (text != null && pane.view.visibility == View.VISIBLE) View.VISIBLE else View.GONE
    }

    /** Runs [block] with the loading, error and "Try again" states around it. */
    protected fun <T> load(block: suspend () -> T, done: (T) -> Unit) {
        loading?.cancel()
        again = null
        if (body.hasFocus()) { status.visibility = View.VISIBLE; status.requestFocus() }
        pane.view.visibility = View.GONE
        status.loading()
        loading = scope.launch {
            try {
                val result = withTimeout(PATIENCE_MS) {
                    try {
                        block()
                    } catch (e: Exception) {
                        if (e is CancellationException || !Problems.isNetwork(e) || !TvApp.isOnline(context)) throw e
                        delay(800) // a brief network hiccup often clears up by itself
                        block()
                    }
                }
                done(result)
            } catch (e: Throwable) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val retry = { load(block, done) }
                again = retry
                if (pane.view.visibility == View.VISIBLE) showLoading() // what was there while loading makes room for the message
                status.failed(Problems.explain(e, TvApp.isOnline(context)), retry)
            }
        }
        whileLoading()
    }

    /** A chance to show what is known already. */
    protected open fun whileLoading() {}

    protected companion object {
        /** Nothing loads longer than this. */
        const val PATIENCE_MS = 40_000L
    }

    override fun online() { again?.invoke() }

    override fun shown() = pane.refreshProgress()
    override fun followMouse(scrolled: Boolean) = pane.followMouse(scrolled)

    protected open fun nearEnd() {}
    protected open fun moved() {}

    protected open fun open(card: Card, at: Int) {
        card.video?.let(host::openVideo)
        card.channel?.let(host::openChannel)
        card.playlist?.let(host::openPlaylist)
    }

    /** Holding OK on a video. */
    protected open fun more(card: Card) {
        val v = card.video ?: return
        host.showMenu(v.title, videoMenu(v))
    }

    protected fun videoMenu(v: VideoItem, extra: List<MenuItem> = emptyList()): List<MenuItem> = buildList {
        val liked = LibraryStore.isLiked(v.url)
        add(MenuItem(if (liked) "Remove from liked videos" else "Like") {
            LibraryStore.toggleLike(v)
            host.notice(if (liked) "Removed from liked videos" else "Added to liked videos")
        })
        v.channelUrl?.let { url ->
            add(MenuItem("Open channel", v.channelName) { host.openChannel(com.streamo.app.data.ChannelRef(url, v.channelName, v.channelAvatar)) })
        }
        addAll(extra)
    }
}
