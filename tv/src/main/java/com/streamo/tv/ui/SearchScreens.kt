package com.streamo.tv.ui

import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.PlaylistRef
import com.streamo.app.data.SearchResult
import com.streamo.app.data.VideoItem
import com.streamo.app.data.YouTubeRepo
import com.streamo.app.player.PlayQueue
import com.streamo.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Letters on the left, recent searches and suggestions on the right. A real or phone keyboard works too. */
class SearchScreen(host: Host) : Screen(host) {
    private val typedText = context.label("", Look.TITLE)
    private val keys = context.column()
    private val list = context.column()
    private val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; isFocusable = false; addView(list) }
    private var asking: Job? = null
    private var lastKey: View? = null
    private var suggestions: List<String> = emptyList()
    /** What [suggestions] were asked for. */
    private var suggestedFor = ""
    /** Letters come from a real keyboard, so its Enter means search and not the letter that happens to be highlighted. */
    private var byKeyboard = false

    var query = ""
        private set(value) {
            typedText.text = value.ifEmpty { "Search YouTube" }
            typedText.setTextColor(if (value.isEmpty()) Look.SOFT else Look.WHITE)
            field = value
        }

    init {
        typedText.background = fill(Look.PANEL, context.dp(10))
        typedText.gravity = Gravity.CENTER_VERTICAL
        typedText.setPadding(context.dp(16), 0, context.dp(16), 0)
        root.addView(typedText, context.box(MATCH, 48, left = 8, right = 8))
        root.addView(context.row(Gravity.TOP).apply {
            addView(keys, context.box(WRAP, WRAP))
            addView(scroll, context.box(0, MATCH, left = 32, weight = 1f))
        }, context.box(MATCH, 0, left = 8, top = 16, right = 8, weight = 1f))

        ("abcdefghijklmnopqrstuvwxyz0123456789").chunked(6).forEach { letters ->
            keys.addView(context.row().apply {
                letters.forEach { c -> addView(ActionButton(context, c.toString()) { type(c.toString()) }.apply { setPadding(0, 0, 0, 0) }, context.box(44, 44, right = 4)) }
            }, context.box(WRAP, 44, bottom = 4))
        }
        keys.addView(context.row().apply {
            addView(ActionButton(context, "Space") { type(" ") }.apply { setPadding(0, 0, 0, 0) }, context.box(92, 44, right = 4))
            addView(ActionButton(context, "", R.drawable.ic_delete) { delete() }.apply { contentDescription = "Delete" }, context.box(92, 44, right = 4))
            addView(ActionButton(context, "Search") { submit(query) }.apply { setPadding(0, 0, 0, 0) }, context.box(92, 44, right = 4))
        })

        zones += Zone(keys, { (lastKey ?: firstKey())?.requestFocus() == true }) { key ->
            val row = keys.focusedChild as? LinearLayout
            when (key) {
                KeyEvent.KEYCODE_DPAD_LEFT -> row?.getChildAt(0)?.isFocused != false
                KeyEvent.KEYCODE_DPAD_RIGHT -> row?.getChildAt(row.childCount - 1)?.isFocused != false
                KeyEvent.KEYCODE_DPAD_UP -> row === keys.getChildAt(0)
                KeyEvent.KEYCODE_DPAD_DOWN -> row === keys.getChildAt(keys.childCount - 1)
                else -> false
            }
        }
        zones += Zone(list, { list.getChildAt(0)?.takeIf { it.isFocusable }?.requestFocus() == true }) { key ->
            when (key) {
                KeyEvent.KEYCODE_DPAD_UP -> list.focusedChild === list.getChildAt(0)
                KeyEvent.KEYCODE_DPAD_DOWN -> list.focusedChild === list.getChildAt(list.childCount - 1)
                else -> true
            }
        }
        query = ""
    }

    private fun firstKey(): View? = (keys.getChildAt(0) as? LinearLayout)?.getChildAt(0)

    /** Starts empty when opened from the side bar, and keeps what was typed when coming back from results. */
    fun reset() { query = ""; lastKey = null; suggestions = emptyList() }

    override fun shown() {
        // A suggestion that was chosen has become the search: suggest what goes with that.
        if (query.trim() != suggestedFor) ask() else fillList()
    }

    override fun enter(): Boolean = zones[0].enter()

    override fun key(code: Int, event: KeyEvent): Boolean {
        val inKeys = keys.hasFocus()
        byKeyboard = false
        if (inKeys) lastKey = root.findFocus()
        // The two halves sit side by side, so left and right move between them.
        if (event.repeatCount == 0 && inKeys && code == KeyEvent.KEYCODE_DPAD_RIGHT && zones[0].atEdge(code)) { zones[1].enter(); return true }
        if (list.hasFocus() && code == KeyEvent.KEYCODE_DPAD_LEFT) { if (event.repeatCount == 0) zones[0].enter(); return true }
        if (inKeys && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) && zones[0].atEdge(code)) return true
        if (list.hasFocus() && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) && zones[1].atEdge(code)) return true
        return super.key(code, event)
    }

    /** Letters from a keyboard, or typed on the phone with TV Remote. True if used. */
    fun typed(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_DEL) { delete(); return true }
        if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (!byKeyboard && (keys.hasFocus() || list.hasFocus())) return false
            if (event.repeatCount == 0) submit(query)
            return true
        }
        val c = event.unicodeChar.takeIf { it >= 32 } ?: return false
        byKeyboard = true
        type(String(Character.toChars(c)))
        return true
    }

    private fun type(text: String) {
        if (query.isEmpty() && text.isBlank() || query.length >= 100) return
        query += text
        ask()
    }

    private fun delete() {
        query = query.dropLast(1)
        ask()
    }

    private fun ask() {
        asking?.cancel()
        val asked = query.trim()
        if (asked.length < 2) { suggestions = emptyList(); suggestedFor = asked }
        fillList() // what was suggested before stays until there is something better, so nothing flickers
        if (asked.length < 2) return
        asking = scope.launch {
            delay(450) // wait for a pause in typing; YouTube slows down whoever asks too often
            val found = runCatching { YouTubeRepo.suggestions(asked) }.getOrDefault(emptyList())
            if (query.trim() != asked) return@launch
            suggestions = found
            suggestedFor = asked
            if (!list.hasFocus()) fillList()
        }
    }

    private var filled: List<Any>? = null

    private fun fillList() {
        val typed = query.trim()
        val past = LibraryStore.searches.value.filter { it.contains(typed, ignoreCase = true) }.take(if (typed.isEmpty()) 12 else 3)
        val others = suggestions.filterNot { s -> past.any { it.equals(s, ignoreCase = true) } }.take(8)
        val hadFocus = list.hasFocus()
        val now = listOf(typed.isEmpty()) + past + others
        if (now == filled) return
        filled = now
        list.removeAllViews()
        fun line(text: String, icon: Int) = LineButton(context, text, iconRes = icon) { submit(text) }.also { list.addView(it, context.box(MATCH, WRAP, bottom = 4)) }
        past.forEach { q -> line(q, R.drawable.ic_history).setOnLongClickListener { offerRemoval(q); true } }
        others.forEach { line(it, R.drawable.ic_search) }
        if (list.childCount == 0) list.addView(
            context.label(if (typed.isEmpty()) "Your recent searches will show up here" else "Choose Search to look for this", Look.BODY, Look.SOFT, lines = 2),
            context.box(MATCH, WRAP, left = 16, top = 12),
        )
        if (hadFocus && !zones[1].enter()) zones[0].enter()
    }

    /** Holding OK on something searched for before. */
    private fun offerRemoval(q: String) = host.showMenu(q, listOf(MenuItem("Remove from search history") {
        LibraryStore.removeSearch(q)
        fillList()
        host.notice("Removed")
    }))

    private fun submit(text: String) {
        val q = text.trim()
        if (q.isEmpty()) return
        asking?.cancel()
        if (keys.hasFocus()) lastKey = root.findFocus() // Back returns to Search, not to the key before it
        query = q
        LibraryStore.addSearch(q)
        host.openResults(q)
    }
}

class ResultsScreen(host: Host, private val query: String) : ListScreen(host) {
    private enum class Kind(val label: String) { ALL("All"), VIDEOS("Videos"), CHANNELS("Channels"), PLAYLISTS("Playlists") }

    private val row = ButtonRow(context)
    private var kind = Kind.ALL
    private var results: List<SearchResult>? = null
    private var next: Any? = null
    /** Pages fetched only to find enough of what the filter asks for. */
    private var extra = 0

    init {
        header.addView(heading(query))
        header.addView(row, context.box(MATCH, WRAP, top = 12))
        Kind.entries.forEach { k -> row.add(ActionButton(context, k.label) { kind = k; extra = 0; fetchNow(); refresh(); toTop() }) }
        zones += row.zone()
        zones += listZone
    }

    override fun shown() {
        if (results != null) return super.shown()
        load({ YouTubeRepo.search(query) }) { page ->
            results = page.items
            next = page.next
            refresh()
        }
    }

    private fun refresh() {
        row.buttons.forEachIndexed { i, b -> b.chosen = Kind.entries[i] == kind }
        val all = results ?: return
        val cards = all.filter {
            when (kind) {
                Kind.ALL -> true
                Kind.VIDEOS -> it is SearchResult.Video
                Kind.CHANNELS -> it is SearchResult.Channel
                Kind.PLAYLISTS -> it is SearchResult.Playlist
            }
        }.map { Card.of(it) }.distinctBy { it.key }
        // Only a few of these so far: there may be more on the next pages.
        val looking = cards.size < 2 * CardGrid.COLUMNS && next != null && extra < 4
        if (looking) { extra++; root.post(::nearEnd) }
        if (looking && cards.isEmpty()) showLoading()
        else show(cards, "No results", if (kind == Kind.ALL) "Try different words" else "Try another filter")
    }

    override fun wayOut() = "Search again" to host::goBack

    override fun nearEnd() {
        val from = next ?: return
        fetchMore {
            val page = YouTubeRepo.searchMore(query, from)
            results = results.orEmpty() + page.items
            next = page.next
            refresh()
        }
    }
}

class PlaylistScreen(host: Host, private val playlist: PlaylistRef) : ListScreen(host) {
    private val details = context.label(playlist.uploader, Look.SMALL, Look.SOFT)
    private val row = ButtonRow(context)
    private val playAll = ActionButton(context, "Play all", R.drawable.ic_play) { play(0) }
    private var videos: List<VideoItem> = emptyList()
    private var next: Any? = null
    private var playing = false

    init {
        row.add(playAll)
        playAll.visibility = View.GONE // until there is something to play
        header.addView(context.row().apply {
            addView(context.column().apply {
                addView(heading(playlist.name))
                addView(details, context.box(WRAP, WRAP, top = 6))
            }, context.box(0, WRAP, right = 16, weight = 1f))
            addView(row, context.box(WRAP, WRAP))
        })
        zones += row.zone()
        zones += listZone
    }

    override fun shown() {
        if (videos.isNotEmpty()) return super.shown()
        load({ YouTubeRepo.playlist(playlist.url) }) { page ->
            videos = page.videos
            next = page.next
            details.text = listOf(page.uploader, if (page.count > 0) "${page.count} videos" else "").filter { it.isNotBlank() }.joinToString(" • ")
            refresh()
        }
    }

    private fun refresh() {
        playAll.visibility = if (videos.isEmpty()) View.GONE else View.VISIBLE
        show(videos.map { Card.of(it) }.distinctBy { it.key }, "No videos", "This playlist is empty")
    }

    override fun open(card: Card, at: Int) = play(videos.indexOfFirst { it.url == card.key })

    private fun play(index: Int) {
        if (index !in videos.indices) return
        host.openQueue(playlist.name, videos, index)
        playing = true
        fetchNow()
        nearEnd()
    }

    /** False once something else is playing. */
    private fun joinQueue(): Boolean {
        val queue = PlayQueue.queue.value?.takeIf { it.title == playlist.name && it.videos.firstOrNull()?.url == videos.firstOrNull()?.url } ?: return false
        if (queue.videos.size < videos.size) PlayQueue.start(queue.title, videos, queue.index)
        return true
    }

    private suspend fun nextPage() {
        val (more, after) = YouTubeRepo.playlistMore(playlist.url, next ?: return)
        videos = videos + more
        next = after
        refresh()
        if (playing) playing = joinQueue()
    }

    /** One page, or while this playlist plays all of it (up to a point): the rest joins the queue while the first videos play. */
    override fun nearEnd() {
        if (next != null) fetchMore { do nextPage() while (playing && next != null && videos.size < LONGEST) }
    }

    private companion object { const val LONGEST = 500 }
}
