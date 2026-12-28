package com.streamo.tv

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Point
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import com.streamo.app.Platform
import com.streamo.app.data.ChannelRef
import com.streamo.app.data.PlaylistRef
import com.streamo.app.data.VideoItem
import com.streamo.app.player.PlayQueue
import com.streamo.tv.player.Playback
import com.streamo.tv.ui.CardView
import com.streamo.tv.ui.ChannelScreen
import com.streamo.tv.ui.HistoryScreen
import com.streamo.tv.ui.HomeScreen
import com.streamo.tv.ui.Host
import com.streamo.tv.ui.IconButton
import com.streamo.tv.ui.LikedScreen
import com.streamo.tv.ui.Look
import com.streamo.tv.ui.MATCH
import com.streamo.tv.ui.MenuItem
import com.streamo.tv.ui.MenuPanel
import com.streamo.tv.ui.PlaylistScreen
import com.streamo.tv.ui.Rail
import com.streamo.tv.ui.ResultsScreen
import com.streamo.tv.ui.Screen
import com.streamo.tv.ui.SearchScreen
import com.streamo.tv.ui.Section
import com.streamo.tv.ui.SettingsScreen
import com.streamo.tv.ui.SubscriptionsScreen
import com.streamo.tv.ui.WRAP
import com.streamo.tv.ui.WatchView
import com.streamo.tv.ui.dp
import com.streamo.tv.ui.fill
import com.streamo.tv.ui.frame
import com.streamo.tv.ui.label

/**
 * The whole app: a side menu, the open screens stacked right of it, and on top of them the player,
 * a side menu and short messages. Every arrow press is given to whichever of those is in front.
 */
class MainActivity : Activity(), Host {
    override val context: Context get() = this
    override lateinit var playback: Playback
        private set
    override var contentWidth = 0
        private set

    private lateinit var browse: FrameLayout
    private lateinit var rail: Rail
    private lateinit var content: FrameLayout
    private lateinit var menu: MenuPanel
    private lateinit var notice: android.widget.TextView
    private lateinit var top: FrameLayout
    private lateinit var backArrow: IconButton
    override var usingMouse = false
        private set
    private var mouseInRail = false
    private var section = Section.HOME
    private val stack = ArrayDeque<Screen>()
    /** The video a channel was opened from: Back on that channel goes back to it. */
    private class Left(val video: VideoItem, val queue: PlayQueue.Queue?, val positionMs: Long?)
    private val leftFor = HashMap<Screen, Left>()
    var watch: WatchView? = null
        private set
    private var started = false

    /** Many boxes report a phone-like density, which makes everything tiny. Make the screen 540 dp high. */
    override fun attachBaseContext(base: Context) {
        val size = Point()
        @Suppress("DEPRECATION")
        (base.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(size)
        val config = Configuration(base.resources.configuration)
        val short = minOf(size.x, size.y)
        if (short > 0) config.densityDpi = short * 160 / 540
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        playback = TvApp.newPlayback(this)
        contentWidth = resources.displayMetrics.widthPixels - dp(Rail.CLOSED)

        top = FrameLayout(this).apply { setBackgroundColor(Look.GROUND) }
        browse = FrameLayout(this)
        rail = Rail(this) { open(it) }
        content = FrameLayout(this)
        menu = MenuPanel(this)
        notice = label("", Look.BODY, Look.WHITE, lines = 2).apply {
            background = fill(Look.CHOSEN, dp(10))
            setPadding(dp(20), dp(12), dp(20), dp(12))
            visibility = View.GONE
        }
        browse.addView(content, FrameLayout.LayoutParams(contentWidth, MATCH).apply { leftMargin = dp(Rail.CLOSED); topMargin = dp(24) })
        browse.addView(rail, FrameLayout.LayoutParams(dp(Rail.OPEN), MATCH))
        backArrow = IconButton(this, R.drawable.ic_back, "Back", mouseOnly = true) { goBack() }.apply { visibility = View.GONE }
        browse.addView(backArrow, frame(48, 48, left = 12, top = 14))
        top.addView(browse, FrameLayout.LayoutParams(MATCH, MATCH))
        top.addView(menu, FrameLayout.LayoutParams(MATCH, MATCH))
        top.addView(notice, frame(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, top = 32, bottom = 32))
        setContentView(top)
        // Android picks something to highlight itself when the window first shows, and with the first
        // press on the remote after a mouse or a phone's touchpad. Put it in the right place instead.
        top.viewTreeObserver.addOnTouchModeChangeListener { touch -> if (!touch) top.post(::highlight) }
        top.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            openRail(rail.hasFocus() || mouseInRail)
            top.removeCallbacks(lookAhead)
            if (now is CardView) top.postDelayed(lookAhead, RESTING_MS)
        }
        open(Section.HOME)
        getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(network)
    }

    /**
     * Resting on a video usually means it is about to be opened. Looking it up takes most of the wait, so do that
     * already; but not so often that YouTube minds, or that it gets in the way of the lists.
     */
    private val lookAhead = Runnable {
        val video = (top.findFocus() as? CardView)?.card?.video ?: return@Runnable
        val now = SystemClock.elapsedRealtime()
        lookedAhead.values.removeAll { now - it > 60 * 60_000 }
        if (!started || menu.isOpen || video.url in lookedAhead || lookedAhead.size >= LOOKS_PER_HOUR) return@Runnable
        lookedAhead[video.url] = now
        Platform.videos.prefetch(video.url)
    }
    private val lookedAhead = HashMap<String, Long>()

    override fun onStart() {
        super.onStart()
        started = true
        playback.resume()
        if (playback.state.value != null) watch?.showControls()
        if (watch == null) stack.lastOrNull().let { if (it is HomeScreen) it.refreshIfOld() else if (TvApp.isOnline(this)) it?.online() }
    }

    override fun onStop() {
        super.onStop()
        started = false
        playback.suspend()
    }

    override fun onDestroy() {
        super.onDestroy()
        getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(network)
        watch?.destroy()
        playback.close()
        stack.forEach { it.destroy() }
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = runOnUiThread {
            if (!started) return@runOnUiThread // nothing may start playing behind another app
            reconnected()
        }
    }

    internal fun reconnected() {
        stack.lastOrNull()?.online()
        if (playback.state.value?.error == Problems.OFFLINE) playback.retry()
    }

    // ---------- Screens ----------

    private fun open(s: Section) {
        section = s
        rail.mark(s)
        while (stack.isNotEmpty()) drop()
        push(
            when (s) {
                Section.SEARCH -> SearchScreen(this)
                Section.HOME -> HomeScreen(this)
                Section.SUBSCRIPTIONS -> SubscriptionsScreen(this)
                Section.HISTORY -> HistoryScreen(this)
                Section.LIKED -> LikedScreen(this)
                Section.SETTINGS -> SettingsScreen(this)
            }
        )
    }

    private fun push(screen: Screen) {
        stack.lastOrNull()?.let { it.hidden(); it.root.visibility = View.GONE }
        stack.addLast(screen)
        content.addView(screen.root, FrameLayout.LayoutParams(MATCH, MATCH))
        if (stack.size > DEEPEST) drop(1) // from channel to channel to channel: every screen takes memory
        screen.shown()
        screen.enter()
        showBack()
    }

    private fun drop(at: Int = stack.lastIndex) {
        val screen = stack.removeAt(at)
        leftFor.remove(screen)
        content.removeView(screen.root)
        screen.destroy()
    }

    private fun pop() {
        val left = leftFor[stack.last()]
        drop()
        stack.last().run { root.visibility = View.VISIBLE; comeBack() }
        showBack()
        if (left != null) watching {
            if (left.queue != null) playQueue(left.queue.title, left.queue.videos, left.queue.index, left.positionMs) else play(left.video, left.positionMs)
        }
    }

    override fun openVideo(video: VideoItem) = watching { play(video) }
    override fun openQueue(title: String, videos: List<VideoItem>, index: Int) = watching { playQueue(title, videos, index) }

    private fun watching(start: Playback.() -> Unit) {
        playback.start()
        if (watch != null) return
        stack.lastOrNull()?.hidden()
        val view = WatchView(this, ::stopWatching)
        watch = view
        top.addView(view, 1, FrameLayout.LayoutParams(MATCH, MATCH))
        browse.visibility = View.GONE // nothing behind the video is drawn
        view.requestFocus()
    }

    private fun stopWatching() {
        val view = watch ?: return
        watch = null
        view.destroy()
        playback.close()
        top.removeView(view)
        browse.visibility = View.VISIBLE
        stack.last().comeBack()
    }

    private fun Screen.comeBack() {
        shown()
        if (!top.isInTouchMode) followMouse(scrolled = false)
        enter()
    }

    override fun openChannel(channel: ChannelRef) {
        val left = playback.state.value?.takeIf { watch != null }?.let { Left(it.video, PlayQueue.queue.value, playback.positionMs().takeIf { at -> at > 0 }) }
        stopWatching()
        if ((stack.lastOrNull() as? ChannelScreen)?.channel?.url != channel.url) push(ChannelScreen(this, channel))
        if (left != null) leftFor[stack.last()] = left
    }

    override fun openPlaylist(playlist: PlaylistRef) = push(PlaylistScreen(this, playlist))
    override fun openResults(query: String) = push(ResultsScreen(this, query))

    private fun highlight() {
        if (menu.isOpen) return menu.takeRemote()
        val video = watch
        if (video == null) { stack.lastOrNull()?.run { followMouse(scrolled = true); enter() } } else if (!video.hasFocus() || video.isFocused) video.takeRemote()
    }

    override fun focusRail() = rail.enter(section)
    override fun goHome() = open(Section.HOME)
    @Suppress("DEPRECATION") override fun goBack() = onBackPressed()

    /** The menu opens by pushing the screen aside. */
    private fun openRail(open: Boolean) {
        if (rail.opened == open) return
        rail.opened = open
        showBack()
        content.animate().translationX(if (open) dp(Rail.OPEN - Rail.CLOSED).toFloat() else 0f).setDuration(Look.QUICK_MS).start()
    }

    // ---------- Menu and messages ----------

    override val menuOpen: Boolean get() = menu.isOpen
    override fun closeMenu() = menu.close()

    override fun showMenu(title: String, items: List<MenuItem>) = showMenu(title, items, centred = false)

    private fun showMenu(title: String, items: List<MenuItem>, centred: Boolean) {
        val before = top.findFocus()
        if (watch == null) stack.lastOrNull()?.hidden()
        menu.open(title, items, centred) {
            if (before == null || !before.isAttachedToWindow || !before.requestFocus()) watch?.showControls() ?: stack.last().enter()
            watch?.menuClosed()
        }
    }

    private val hideNotice = Runnable { notice.visibility = View.GONE }

    override fun notice(text: String) {
        notice.text = text
        // Over a video the bottom is where the buttons are.
        (notice.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL or if (watch != null) Gravity.TOP else Gravity.BOTTOM
        notice.visibility = View.VISIBLE
        notice.requestLayout()
        notice.removeCallbacks(hideNotice)
        notice.postDelayed(hideNotice, 3_000)
    }

    // ---------- A mouse ----------

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean { pointed(event); return super.dispatchGenericMotionEvent(event) }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean { pointed(event); return super.dispatchTouchEvent(event) }

    /** The side menu opens under a mouse, as it does under the remote. Pressing a button first reports that the mouse left; it didn't. */
    private fun pointed(event: MotionEvent) {
        if (!event.isFromSource(InputDevice.SOURCE_CLASS_POINTER) || event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) return
        if (!usingMouse) { usingMouse = true; showBack() }
        if (watch != null || menu.isOpen) return
        mouseInRail = event.x < dp(if (rail.opened) Rail.OPEN else Rail.CLOSED)
        openRail(rail.hasFocus() || mouseInRail)
    }

    private fun mouseAway() {
        usingMouse = false
        mouseInRail = false
        openRail(rail.hasFocus())
        showBack()
    }

    /** The remote has a Back button; for a mouse there is one on the screen when there is somewhere to go back to. */
    private fun showBack() {
        val shown = usingMouse && stack.size > 1
        backArrow.visibility = if (shown) View.VISIBLE else View.GONE
        rail.backShown = shown
    }

    // ---------- The remote ----------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Some mice send Back for their right or side button: that is still the mouse.
        if (usingMouse && event.keyCode != KeyEvent.KEYCODE_BACK) mouseAway()
        if (event.action == KeyEvent.ACTION_DOWN && handle(event.keyCode, event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handle(code: Int, event: KeyEvent): Boolean {
        val arrow = code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
        if (menu.isOpen) {
            // Opened with a mouse, or something else took the highlight: put it back first, whatever was pressed.
            val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
            if ((arrow || ok) && !menu.hasFocus()) { menu.takeRemote(); return true }
            return arrow && menu.key(code)
        }
        watch?.let { return it.key(code, event) }
        val screen = stack.lastOrNull() ?: return false
        if (code == KeyEvent.KEYCODE_SEARCH) { if (event.repeatCount == 0) open(Section.SEARCH); return true }
        if (code == KeyEvent.KEYCODE_MENU) {
            // The Menu button does the same as holding OK.
            if (event.repeatCount == 0) top.findFocus()?.performLongClick()
            return true
        }
        if (!arrow) return screen is SearchScreen && screen.typed(event)
        if (rail.hasFocus()) return rail.key(code, event) { screen.enter() }
        return screen.key(code, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            menu.isOpen -> menu.close()
            watch != null -> if (watch?.back() == false) stopWatching()
            stack.size > 1 -> pop()
            !rail.hasFocus() && !top.isInTouchMode -> { stack.last().hidden(); focusRail() }
            else -> showMenu("Close Streamo?", listOf(MenuItem("Close") { finish() }, MenuItem("Stay") {}), centred = true)
        }
    }

    private companion object {
        /** Screens kept open behind each other. */
        const val DEEPEST = 8
        const val RESTING_MS = 1_200L
        const val LOOKS_PER_HOUR = 40
    }
}
