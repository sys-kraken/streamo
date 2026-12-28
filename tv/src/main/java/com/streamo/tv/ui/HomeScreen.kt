package com.streamo.tv.ui

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.VideoItem
import com.streamo.app.data.YouTubeRepo
import com.streamo.app.ui.Feeds
import com.streamo.app.ui.HomeFeed
import com.streamo.tv.TvApp
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Home. "All" is rows: what you were watching, recommendations made on this TV sorted by why they
 * were picked, and a row from each of YouTube's own lists. The other chips show one list in full.
 */
class HomeScreen(host: Host) : ListScreen(host) {
    private val row = ButtonRow(context)
    private val shelves = Shelves(context, host.contentWidth, CardActions(::open, ::more, moved = ::moved), ::need)
    private val topics = YouTubeRepo.exploreLists()
    private val tabs = listOf(ALL) + topics
    private var selected = ""
    /** What the open chip shows, for "All" the recommendations. Null while loading, or when that failed. */
    private var videos: List<VideoItem>? = null
    /** Rows that couldn't be loaded; left out until Home is loaded again. */
    private val missing = HashSet<String>()
    private var recommending = false
    /** Rows to ask YouTube for again when they come into view. */
    private val outdated = HashSet<String>()
    /** Already in Continue watching when Home was loaded, so not repeated further down. What is watched since keeps its place. */
    private var started = emptySet<String>()
    private var picked = emptySet<String>()

    init {
        tabs.forEach { tab ->
            // OK on the open chip loads it again, but not while it is still loading: every press would ask YouTube anew.
            row.add(ActionButton(context, NAMES[tab] ?: tab) { if (tab != selected || !isLoading) select(tab, refresh = tab == selected) })
        }
        header.addView(context.row().apply {
            addView(row, context.box(0, WRAP, weight = 1f))
            addView(context.logo(), context.box(90, 18, left = 16))
        })
        body.addView(shelves, 0, android.widget.FrameLayout.LayoutParams(MATCH, MATCH))
        shelves.visibility = View.GONE
        zones += Zone(
            row,
            enter = row.zone { row.buttons.getOrNull(tabs.indexOf(selected)) }.enter,
            atEdge = { key ->
                // Going down from a chip shows that chip's list, pressed or not.
                if (key == KeyEvent.KEYCODE_DPAD_DOWN) row.buttons.indexOfFirst { it.isFocused }.let(tabs::getOrNull)
                    ?.takeIf { it != selected }?.let { select(it) }
                row.zone().atEdge(key)
            },
        )
        zones += listZone
    }

    override fun shown() {
        if (selected.isEmpty()) return select(ALL, refresh = isOld(ALL))
        // Back from a video or a channel: the same videos in the same place, however long it took.
        mark()
        showVideos()
        pane.refreshProgress()
        if (selected == ALL && videos?.isEmpty() == true && HomeFeed.hasSignals()) recommend()
    }

    /** Rows that didn't load get another chance. */
    override fun online() {
        super.online()
        if (missing.isEmpty() || selected != ALL) return
        missing.clear()
        showVideos()
    }

    /** The TV was off or showing something else for a while. */
    fun refreshIfOld() { if (!isLoading && isOld(selected)) select(selected, refresh = true) }

    private fun isOld(tab: String) = loadedAt[tab]?.let { SystemClock.elapsedRealtime() - it > STALE_MS } == true

    private fun mark() = row.buttons.forEachIndexed { i, b -> b.chosen = tabs.getOrNull(i) == selected }

    private fun list(id: String, refresh: Boolean = false): Deferred<List<VideoItem>> =
        Feeds.load("home:$id", refresh) { if (id == ALL) recommendations(refresh) else YouTubeRepo.explore(id) }

    private suspend fun recommendations(refresh: Boolean): List<VideoItem> {
        if (!refresh) TvApp.picks.load()?.let { return it }
        val basis = TvApp.picks.begin()
        return HomeFeed.forYou(refresh).also { TvApp.picks.save(basis, it, HomeFeed.reasons) }
    }

    /** "All". One of YouTube's lists is mixed in: asked for right away, not after everything else. */
    private fun forYou(refresh: Boolean = false): Deferred<List<VideoItem>> {
        if (refresh) renewSources() else if (!TvApp.picks.isFresh()) topics.firstOrNull()?.let { list(it) }
        return list(ALL, refresh)
    }

    private fun select(tab: String, refresh: Boolean = false) {
        selected = tab
        mark()
        videos = null
        missing.clear()
        var fresh = refresh
        load({
            val anew = fresh || isOld(tab) || tab in outdated
            fresh = true // "Try again" must not wait for the same stuck answer
            outdated -= tab
            if (tab == ALL && anew) outdated += topics
            when {
                tab != ALL -> list(tab, anew).await()
                HomeFeed.hasSignals() -> forYou(anew).await()
                else -> { firstRow(anew); emptyList() }
            }
        }) {
            loadedAt[tab] = SystemClock.elapsedRealtime() - (if (tab == ALL && it.isNotEmpty()) TvApp.picks.ageMs() else 0)
            val alreadyThere = shelves.visibility == View.VISIBLE
            videos = it
            picked = it.mapTo(HashSet()) { v -> v.url }
            started = unfinished().mapTo(HashSet()) { v -> v.url }
            showVideos()
            if (!alreadyThere) toTop() // else the viewer may be further along
            moved()
        }
    }

    /** What you were watching is known on this TV: it needn't wait for YouTube. */
    override fun whileLoading() {
        if (!canStart()) return
        showVideos()
        toTop()
    }

    private fun canStart() = selected == ALL && isLoading && HomeFeed.hasSignals() && unfinished().isNotEmpty()

    /** Recommendations are made from these lists too, which otherwise stay the same until Streamo is closed. */
    private fun renewSources() {
        topics.firstOrNull()?.let { list(it, refresh = true); outdated -= it }
        val subs = LibraryStore.subscriptions.value
        if (subs.isNotEmpty()) Feeds.load("feed:${subs.size}", refresh = true) { YouTubeRepo.subscriptionFeed(subs) }
    }

    /** Nothing to recommend from yet: Home opens with YouTube's own lists, as soon as one of the first few is there. */
    private suspend fun firstRow(anew: Boolean) {
        val tries = topics.take(3).map { id -> id to list(id, anew).also { outdated -= id; missing -= id } }
        var problem: Throwable? = null
        for ((id, loading) in tries) {
            try {
                if (withTimeoutOrNull(FIRST_ROW_MS) { loading.await() }?.isNotEmpty() == true) return
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                missing += id
                problem = problem ?: e
            }
        }
        problem?.let { throw it }
    }

    /** After the first video on this TV there is something to recommend from: adds those rows quietly. */
    private fun recommend() {
        if (recommending) return
        recommending = true
        scope.launch {
            val picks = quietly { forYou().await() }.orEmpty()
            if (selected == ALL && videos != null && picks.isNotEmpty()) {
                videos = picks
                picked = picks.mapTo(HashSet()) { it.url }
                showVideos()
            }
            recommending = false
        }
    }

    /** A row further down is coming into view. */
    private fun need(id: String) {
        if (id !in topics) return // the recommendations, which are on their way
        val loading = list(id, refresh = outdated.remove(id))
        scope.launch {
            if (quietly { loading.await() }.isNullOrEmpty()) missing += id else loadedAt[id] = SystemClock.elapsedRealtime()
            if (selected == ALL) showVideos()
        }
    }

    /** Null when it fails or takes too long. */
    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        withTimeoutOrNull(PATIENCE_MS) { block() }
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive() // this screen is gone
        null
    }

    override fun wayOut() = "Try again" to { select(selected, refresh = true) }

    private fun showVideos() {
        val videos = videos
        if (videos == null && !canStart()) {
            // The only video you were watching was just hidden.
            if (isLoading && shelves.visibility == View.VISIBLE) showLoading()
            return
        }
        val title = "Nothing here yet"
        val body = "Watch, search or subscribe, and Streamo will recommend videos for you"
        if (selected == ALL) rows(videos).let { rows -> show(shelves, rows.isEmpty(), title, body) { shelves.submit(rows) } }
        else show(videos.orEmpty().visible().map { Card.of(it) }, title, body)
    }

    private fun List<VideoItem>.visible(): List<VideoItem> {
        val hidden = LibraryStore.hidden.value
        return filter { it.url !in hidden.videos && it.channelUrl !in hidden.channels }
    }

    private fun unfinished(): List<VideoItem> {
        val watch = LibraryStore.watch.value
        return LibraryStore.history.value.filter { (watch[it.url]?.fraction ?: 0f) in STARTED }.visible().take(ROW)
    }

    /** The rows of "All"; [recommended] is null while those are still on their way. */
    private fun rows(recommended: List<VideoItem>?): List<Shelf> = buildList {
        fun add(id: String, name: String, videos: List<VideoItem>) { if (videos.isNotEmpty()) add(Shelf(id, name, videos.map { Card.of(it) })) }

        add("continue", "Continue watching", unfinished())
        if (recommended == null) {
            add(Shelf(TOP, "Recommended", null))
            return@buildList
        }

        // A video is in one row only, the first it fits in.
        val taken = HashSet(started)
        val picks = recommended.visible().filter { taken.add(it.url) }
        add(TOP, "Recommended", picks.take(ROW))
        val reasons = TvApp.picks.reasons
        val rest = picks.drop(ROW).groupBy { reasons[it.url].orEmpty() }
        val named = rest.filter { (why, list) -> why.isNotEmpty() && list.size >= ENOUGH }
        named.forEach { (why, list) -> add(why, why, list.take(ROW)) }
        add("more", "More for you", rest.filterKeys { it !in named }.values.flatten().take(ROW))

        topics.filter { it !in missing }.forEach { id ->
            val videos = if (id in outdated) null else Feeds.peek("home:$id")?.visible()?.filter { it.url !in taken }?.take(ROW)
            videos?.forEach { taken += it.url }
            if (videos == null) add(Shelf(id, NAMES[id] ?: id, null)) else add(id, NAMES[id] ?: id, videos)
        }
    }

    /** Notes what was on screen, so videos shown often but never opened drop out of the recommendations. */
    override fun moved() {
        if (selected != ALL) return
        HomeFeed.shown(shelves.visibleCards().map { it.key }.filter { it in picked })
    }

    override fun more(card: Card) {
        val v = card.video ?: return
        host.showMenu(v.title, videoMenu(v, buildList {
            add(MenuItem("Not interested") {
                LibraryStore.hideVideo(v.url); showVideos()
                host.notice("Got it. You'll see fewer videos like this")
            })
            v.channelUrl?.let { url ->
                add(MenuItem("Don't recommend channel", v.channelName) {
                    LibraryStore.hideChannel(url); showVideos()
                    host.notice("Videos from ${v.channelName} won't be recommended")
                })
            }
        }))
    }

    private companion object {
        const val ALL = "_for_you"
        const val TOP = "top"
        const val STALE_MS = 60 * 60 * 1000L
        /** Videos in a row, and how many make a row of their own. */
        const val ROW = 15
        const val ENOUGH = 4
        val STARTED = 0.02f..0.95f
        /** How long one of YouTube's lists may keep the others waiting. */
        const val FIRST_ROW_MS = 8_000L
        val loadedAt = HashMap<String, Long>()
        val NAMES = mapOf(
            ALL to "All",
            "trending_music" to "Music",
            "trending_gaming" to "Gaming",
            "trending_movies_and_shows" to "Movies & TV",
            "live" to "Live",
        )
    }
}
