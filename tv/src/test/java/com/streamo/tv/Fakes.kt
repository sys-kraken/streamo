package com.streamo.tv

import android.os.Looper
import android.view.KeyEvent
import android.view.SurfaceView
import com.streamo.app.Platform
import com.streamo.app.data.ChannelPage
import com.streamo.app.data.ChannelRef
import com.streamo.app.data.DownloadOption
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.PlaylistPage
import com.streamo.app.data.PlaylistRef
import com.streamo.app.data.SearchPage
import com.streamo.app.data.SearchResult
import com.streamo.app.data.VideoDetails
import com.streamo.app.data.VideoItem
import com.streamo.app.data.VideoSource
import com.streamo.app.player.PlayQueue
import com.streamo.tv.player.PlayState
import com.streamo.tv.player.Playback
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.net.UnknownHostException
import java.time.Duration

/** A video whose id is 11 characters, like YouTube's. */
fun video(name: String, live: Boolean = false) = VideoItem(
    url = "https://www.youtube.com/watch?v=" + name.filter { it.isLetterOrDigit() }.padEnd(11, 'x').take(11),
    title = name, channelName = "Channel of $name", channelUrl = "https://www.youtube.com/channel/$name",
    thumbnail = null, durationSec = 300, views = 1_234_567, uploaded = "2 days ago", isLive = live,
)

/** Saved answers instead of YouTube, so no test goes online. */
class FakeSource : VideoSource, ChannelPages {
    var broken = false
    /** Lists that fail while the rest works. */
    var brokenLists = emptySet<String>()
    /** A video that is in every one of YouTube's lists. */
    var everywhere: VideoItem? = null
    /** What the second page of a search has. */
    var pageTwo: ((String) -> List<SearchResult>)? = null
    /** Lists YouTube answers with nothing. */
    var emptyLists = emptySet<String>()
    /** Never answers. */
    var stuck = false
    /** Lists that never answer. */
    var stuckLists = emptySet<String>()
    val asked = mutableListOf<String>()

    private fun <T> answer(what: String, value: () -> T): T {
        synchronized(asked) { asked += what }
        if (broken) throw UnknownHostException("no internet")
        return value()
    }

    val prefetched = mutableListOf<String>()
    override fun prefetch(url: String) { prefetched += url }
    override suspend fun details(url: String, maxHeight: Int): VideoDetails = throw NotImplementedError()
    override suspend fun search(query: String) = answer("search $query") {
        SearchPage(
            listOf(
                SearchResult.Channel(ChannelRef("https://www.youtube.com/channel/one", "Channel one", null), 5_000),
                SearchResult.Playlist(PlaylistRef("https://www.youtube.com/playlist?list=one", "Playlist one", "Someone", 12, null)),
            ) + (1..10).map { SearchResult.Video(video("$query $it")) },
            next = "page 2",
        )
    }
    override suspend fun searchMore(query: String, next: Any) = answer("more $query") {
        SearchPage(pageTwo?.invoke(query) ?: (11..20).map { SearchResult.Video(video("$query $it")) }, next = null)
    }
    override suspend fun suggestions(query: String) = answer("suggest $query") { listOf("$query live", "$query songs") }
    override fun exploreLists() = listOf("trending_music", "trending_gaming", "trending_movies_and_shows", "live")
    /** Recommendations wait for this. */
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    override suspend fun forYou(history: List<VideoItem>) = gate?.await().let { answer("for you") { (1..20).map { video("Picked $it") } } }
    override suspend fun explore(kioskId: String) = if (kioskId in stuckLists) { synchronized(asked) { asked += "list $kioskId" }; kotlinx.coroutines.awaitCancellation() } else answer("list $kioskId") {
        if (kioskId in brokenLists) throw IllegalStateException("not today")
        if (kioskId in emptyLists) emptyList() else listOfNotNull(everywhere) + (1..20).map { video("${kioskId.takeLast(5)} $it") }
    }
    override suspend fun subscriptionFeed(channels: List<ChannelRef>) = answer("feed") { (1..9).map { video("New $it") } }
    override suspend fun downloadOptions(url: String) = emptyList<DownloadOption>()
    override suspend fun playlist(url: String) = answer("playlist") { PlaylistPage("Playlist one", "Someone", null, 12L * playlistPages, (1..12).map { video("Track $it") }, next = 2.takeIf { playlistPages > 1 }) }
    var playlistPages = 1
    override suspend fun playlistMore(url: String, next: Any) = answer("playlist page $next") {
        val page = next as Int
        (1..12).map { video("Track ${(page - 1) * 12 + it}") } to (page + 1).takeIf { page < playlistPages }
    }
    override suspend fun channel(url: String) = if (stuck) kotlinx.coroutines.awaitCancellation() else answer("channel") { ChannelPage(ChannelRef(url, "Channel one", null), null, 5_000, "", (1..8).map { video("Upload $it") }) }
    override suspend fun moreOfChannel(url: String) = answer("more of channel") { if (asked.count { it == "more of channel" } > 1) emptyList() else (9..16).map { video("Upload $it") } }
    override suspend fun channelAvatar(url: String): String? = null
}

/** A player that only notes what it was asked to do. */
class FakePlayback : Playback {
    override val state = MutableStateFlow<PlayState?>(null)
    override val caption = MutableStateFlow("")
    override val notices = MutableSharedFlow<String>()
    val calls = mutableListOf<String>()
    var position = 60_000L

    override fun attach(surface: SurfaceView) {}
    override fun play(video: VideoItem, startAt: Long?) {
        calls += "play ${video.title}" + startAt?.let { " at $it" }.orEmpty()
        state.value = PlayState(video, playing = true, buffering = false, started = true, height = 720, heights = listOf(1080, 720, 480),
            captions = listOf("English", "Filipino"), upNext = (1..6).map { video("After $it") })
    }
    override fun playQueue(title: String, videos: List<VideoItem>, index: Int, startAt: Long?) { calls += "queue $title $index"; PlayQueue.start(title, videos, index); play(videos[index], startAt) }
    override fun close() { calls += "close"; PlayQueue.clear(); state.value = null }
    override fun toggle() { calls += "toggle"; state.value = state.value?.let { it.copy(playing = !it.playing) } }
    override fun pause() { calls += "pause"; state.value = state.value?.copy(playing = false) }
    override fun seekTo(positionMs: Long) { calls += "seek $positionMs"; position = positionMs }
    override fun positionMs() = position
    var length = 300_000L
    override fun durationMs() = length
    override fun bufferedMs() = 90_000L
    override fun next() { calls += "next" }
    override fun previous() { calls += "previous" }
    override fun retry() { calls += "retry"; state.value = state.value?.copy(error = null, playing = true) }
    override fun setQuality(height: Int) { calls += "quality $height"; state.value = state.value?.copy(height = height) }
    override fun setSpeed(speed: Float) { calls += "speed $speed"; state.value = state.value?.copy(speed = speed) }
    override fun setCaption(index: Int?) { calls += "caption $index"; state.value = state.value?.copy(captionIndex = index) }
    override fun suspend() { calls += "suspend" }
    override fun resume() { calls += "resume" }
}

/** Streamo running with pretend YouTube and player, driven only by remote keys. */
class Tv(val source: FakeSource = FakeSource()) {
    val player = FakePlayback()
    val controller: ActivityController<MainActivity>
    val app: MainActivity get() = controller.get()

    init {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false) // a remote, not a finger
        Platform.videos = source
        TvApp.newPlayback = { player }
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        settle()
    }

    /** The highlighted view. (Robolectric's own Activity.getCurrentFocus always says null.) */
    val focus: android.view.View? get() = app.window.decorView.findFocus()

    /** What the highlight is on, as a screen reader would say it. */
    val on: String get() = focus?.contentDescription?.toString().orEmpty()

    fun press(vararg keys: Int, times: Int = 1) = repeat(times) {
        keys.forEach { key ->
            if (!app.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))) moveLikeAndroid(key)
            app.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            settle()
        }
    }

    /** What Android's ViewRootImpl does with an arrow the app left alone. */
    private fun moveLikeAndroid(key: Int) {
        val direction = when (key) {
            UP -> android.view.View.FOCUS_UP
            DOWN -> android.view.View.FOCUS_DOWN
            LEFT -> android.view.View.FOCUS_LEFT
            RIGHT -> android.view.View.FOCUS_RIGHT
            else -> return
        }
        val from = focus ?: return
        val to = from.focusSearch(direction)
        if (to != null && to !== from) to.requestFocus(direction) else app.window.decorView.dispatchUnhandledMove(from, direction)
    }

    fun hold(key: Int) {
        val at = android.os.SystemClock.uptimeMillis()
        app.dispatchKeyEvent(KeyEvent(at, at, KeyEvent.ACTION_DOWN, key, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        app.dispatchKeyEvent(KeyEvent(at, at + 600, KeyEvent.ACTION_DOWN, key, 1))
        app.dispatchKeyEvent(KeyEvent(at, at + 650, KeyEvent.ACTION_UP, key, 0))
        settle()
    }

    /** A mouse click, as a part of the screen's width and height. */
    fun click(x: Float, y: Float) {
        val top = app.window.decorView
        val at = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val e = android.view.MotionEvent.obtain(at, at + action * 50, action, top.width * x, top.height * y, 0)
            e.source = android.view.InputDevice.SOURCE_MOUSE
            app.dispatchTouchEvent(e)
            e.recycle()
        }
        settle()
    }

    fun click(v: android.view.View, along: Float = 0.5f) {
        val at = IntArray(2).also(v::getLocationInWindow)
        val top = app.window.decorView
        click((at[0] + v.width * along) / top.width, (at[1] + v.height / 2f) / top.height)
    }

    /** The mouse moves to a spot, as a part of the screen's width and height; [wheel] also turns its wheel (down is negative). */
    fun point(x: Float, y: Float, wheel: Float = 0f) {
        val top = app.window.decorView
        val at = android.os.SystemClock.uptimeMillis()
        val spot = android.view.MotionEvent.PointerCoords().apply { this.x = top.width * x; this.y = top.height * y; setAxisValue(android.view.MotionEvent.AXIS_VSCROLL, wheel) }
        val finger = android.view.MotionEvent.PointerProperties().apply { id = 0; toolType = android.view.MotionEvent.TOOL_TYPE_MOUSE }
        val action = if (wheel != 0f) android.view.MotionEvent.ACTION_SCROLL else android.view.MotionEvent.ACTION_HOVER_MOVE
        val e = android.view.MotionEvent.obtain(at, at, action, 1, arrayOf(finger), arrayOf(spot), 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0)
        app.dispatchGenericMotionEvent(e)
        e.recycle()
        settle()
    }

    fun point(v: android.view.View) {
        val at = IntArray(2).also(v::getLocationInWindow)
        val top = app.window.decorView
        point((at[0] + v.width / 2f) / top.width, (at[1] + v.height / 2f) / top.height)
    }

    /** Presses at one spot and lets go at another, or has the press taken away. */
    fun drag(fromX: Float, toX: Float, y: Float, taken: Boolean = false) {
        val top = app.window.decorView
        val at = android.os.SystemClock.uptimeMillis()
        val last = if (taken) android.view.MotionEvent.ACTION_CANCEL else android.view.MotionEvent.ACTION_UP
        listOf(android.view.MotionEvent.ACTION_DOWN to fromX, android.view.MotionEvent.ACTION_MOVE to (fromX + toX) / 2, android.view.MotionEvent.ACTION_MOVE to toX, last to toX).forEachIndexed { i, (action, x) ->
            val e = android.view.MotionEvent.obtain(at, at + i * 30, action, top.width * x, top.height * y, 0)
            e.source = android.view.InputDevice.SOURCE_MOUSE
            app.dispatchTouchEvent(e)
            e.recycle()
        }
        settle()
    }

    /** What a screen reader calls [name]; one that can be seen, if there is one. */
    fun find(name: String): android.view.View? = all(app.window.decorView).filter { it.contentDescription == name }.let { found -> found.firstOrNull { it.isShown } ?: found.firstOrNull() }

    private fun all(v: android.view.View): List<android.view.View> =
        listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }).orEmpty()

    fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Lets background work finish and the screen catch up. */
    fun settle() = repeat(6) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        Thread.sleep(4)
    }

    fun until(what: String, ms: Long = 3_000, done: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!done() && System.currentTimeMillis() < end) settle()
        assertTrue("$what (highlight on \"$on\")\n" + if (done()) "" else describe(app.window.decorView), done())
    }

    /** Whether [text] is written on the screen, not only known to a screen reader. */
    fun reads(text: String) = Regex("TextView \\d+x\\d+ " + Regex.escape(text) + "\n").containsMatchIn(describe(app.window.decorView))

    /** Whether [text] can be read on the screen. */
    fun shows(text: String) = text in describe(app.window.decorView)

    /** The visible views, with a star on the highlighted one. */
    private fun describe(v: android.view.View, depth: Int = 0): String {
        if (v.visibility != android.view.View.VISIBLE) return ""
        val text = (v as? android.widget.TextView)?.text ?: v.contentDescription ?: ""
        val line = "  ".repeat(depth) + "-> " + (if (v.isFocused) "*" else "") + v.javaClass.simpleName + " ${v.width}x${v.height} $text\n"
        val group = v as? android.view.ViewGroup ?: return line
        return line + (0 until minOf(group.childCount, 8)).joinToString("") { describe(group.getChildAt(it), depth + 1) }
    }

    fun close() { controller.pause().stop().destroy(); LibraryStore.clearHistory() }

    companion object {
        const val UP = KeyEvent.KEYCODE_DPAD_UP
        const val DOWN = KeyEvent.KEYCODE_DPAD_DOWN
        const val LEFT = KeyEvent.KEYCODE_DPAD_LEFT
        const val RIGHT = KeyEvent.KEYCODE_DPAD_RIGHT
        const val OK = KeyEvent.KEYCODE_DPAD_CENTER
        const val BACK = KeyEvent.KEYCODE_BACK
    }
}
