package com.streamo.tv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.streamo.app.data.ChannelRef
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.SkipSegment
import com.streamo.app.data.SponsorBlock
import com.streamo.app.ui.subtitle
import com.streamo.tv.R
import com.streamo.tv.player.PlayState
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * The video, full screen. With the controls hidden: OK pauses, left and right skip 10 seconds, up and
 * down show the controls. With them showing, the arrows move between the seek bar, buttons and Up next.
 * With a mouse: moving it or a click shows the controls, another click hides them, a double click on the
 * left or right side skips 10 seconds, and a click on the seek bar jumps there.
 */
@SuppressLint("ViewConstructor")
class WatchView(private val host: Host, private val leave: () -> Unit) : FrameLayout(host.context) {
    private val playback = host.playback
    private val scope = MainScope()

    private val surface = SurfaceView(context)
    private val poster = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; alpha = 0.45f }
    private val spinner = ProgressBar(context).apply { indeterminateTintList = ColorStateList.valueOf(Look.WHITE) }
    /** While a video opens: which one, and after a while that it's still trying. */
    private val opening = context.column(Gravity.CENTER_HORIZONTAL)
    private val openingTitle = context.label("", Look.TITLE, medium = true, lines = 2).apply { gravity = Gravity.CENTER }
    private val openingNote = context.label("", Look.BODY, Look.SOFT).apply { gravity = Gravity.CENTER }
    private var openingSince = 0L
    private val caption = context.label("", 24f, lines = 3).apply {
        gravity = Gravity.CENTER
        background = fill(0xB3000000.toInt(), dp(6))
        setPadding(dp(12), dp(6), dp(12), dp(8))
        visibility = GONE
    }

    private val controls = context.column()
    private val title = context.label("", Look.TITLE, medium = true, lines = 2)
    private val details = context.label("", Look.SMALL, 0xFFD0D0D0.toInt())
    private val seek = SeekBar(context)
    private val elapsed = context.label("0:00", Look.SMALL, medium = true)
    private val length = context.label("", Look.SMALL, medium = true)
    private val timeline = context.row()
    private val about = context.column()
    /** Where a skip will land, above that spot on the seek bar. */
    private val bubble = context.label("", Look.TITLE, Look.BLACK, medium = true).apply {
        background = fill(Look.WHITE, dp(8))
        setPadding(dp(12), dp(6), dp(12), dp(6))
        visibility = INVISIBLE
    }
    private val row = FrameLayout(context)
    private val hint = context.label("", Look.SMALL, medium = true)
    private val nextLabel = context.label("Up next", Look.BODY, medium = true)
    private val strip = CardStrip(context, dp(216), dp(SIDE - 8), dp(SIDE - 8), CardActions(open = { card, _ -> card.video?.let(::playFromStrip) }))

    private val upNext = Slider(context, strip, dp(216 - 16) * 9 / 16 + dp(16))

    private val channel = IconButton(context, R.drawable.ic_person, "Channel") { openChannel() }
    private val like = IconButton(context, R.drawable.ic_like_outline, "Like") { toggleLike() }
    private val previous = IconButton(context, R.drawable.ic_previous, "Previous") { playback.previous() }
    private val toggle = IconButton(context, R.drawable.ic_pause, "Play or pause", size = 56) { playback.toggle() }
    private val next = IconButton(context, R.drawable.ic_next, "Next") { playback.next() }
    private val captions = IconButton(context, R.drawable.ic_captions, "Captions") { chooseCaptions() }
    private val quality = IconButton(context, R.drawable.ic_quality, "Quality") { chooseQuality() }
    private val speed = IconButton(context, R.drawable.ic_speed, "Speed") { chooseSpeed() }
    /** Left to right, in the three groups they stand in. */
    private val groups = listOf(
        Gravity.START to listOf(channel, like),
        Gravity.CENTER_HORIZONTAL to listOf(previous, toggle, next),
        Gravity.END to listOf(captions, quality, speed),
    )
    private val buttons = groups.flatMap { it.second }

    private val skip = ActionButton(context, "Skip", R.drawable.ic_next) { doSkip() }
    private val back = IconButton(context, R.drawable.ic_back, "Back", mouseOnly = true) { leave() }
    private val problem = context.column(Gravity.CENTER)
    private val problemTitle = context.label("", Look.TITLE, medium = true, lines = 3).apply { gravity = Gravity.CENTER }
    private val problemVideo = context.label("", Look.BODY, Look.SOFT, lines = 2).apply { gravity = Gravity.CENTER }
    private val problemRow = ButtonRow(context)
    private val retry = ActionButton(context, "Try again") { playback.retry() }

    private val zones: List<Zone>
    private var hideAt = 0L
    /** How far the controls are pushed down, so that Up next only peeks in. */
    private var pushed = 0f
    private var mouseOnStrip = false
    /** Where the mouse was when the controls hid; NaN when not known yet. */
    private var restX = Float.NaN
    private var restY = Float.NaN
    private var restUntil = 0L
    /** Where a skip in progress will land; the jump is made once the arrows are let go. */
    private var target: Long? = null
    private var jump: Job? = null
    private var shownUrl: String? = null
    private var lastButton: IconButton? = null
    private var shownPrompt: SkipSegment? = null

    /** Skipping a sponsor is one press of OK. A highlight only waits above the controls: there OK still means pause. */
    private val skipTakesOk: Boolean get() = shownPrompt?.isHighlight == false

    val controlsShown: Boolean get() = controls.visibility == VISIBLE
    val showingProblem: Boolean get() = problem.visibility == VISIBLE

    init {
        setBackgroundColor(Look.BLACK)
        isFocusable = true // takes the remote while the controls are hidden
        // With the controls hidden the whole view has the remote, not a button that happens to be showing.
        descendantFocusability = FOCUS_BEFORE_DESCENDANTS

        addView(surface, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
        addView(poster, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(spinner, context.frame(56, 56, Gravity.CENTER))
        opening.addView(openingTitle, context.box(MATCH, WRAP))
        opening.addView(openingNote, context.box(MATCH, WRAP, top = 8))
        addView(opening, context.frame(MATCH, WRAP, Gravity.CENTER_VERTICAL, left = 120, right = 120))
        opening.translationY = dp(100).toFloat()
        addView(caption, context.frame(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, left = 80, right = 80, bottom = 32))

        // A plain black fade, so white text stays readable over a bright picture.
        controls.background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xF2000000.toInt(), 0xCC000000.toInt(), 0))
        controls.setPadding(0, dp(FADE), 0, dp(20))
        controls.clipChildren = false
        controls.clipToPadding = false
        about.addView(title, context.box(MATCH, WRAP))
        about.addView(details, context.box(MATCH, WRAP, top = 6))
        controls.addView(FrameLayout(context).apply {
            addView(about, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
            addView(bubble, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM))
        }, context.box(MATCH, WRAP, left = SIDE, right = SIDE))
        timeline.addView(elapsed, context.box(WRAP, WRAP, right = 12))
        timeline.addView(seek, context.box(0, 28, weight = 1f))
        timeline.addView(length, context.box(WRAP, WRAP, left = 12))
        controls.addView(timeline, context.box(MATCH, 28, left = SIDE, top = 8, right = SIDE))
        groups.forEach { (side, members) ->
            row.addView(context.row().apply {
                members.forEach { b ->
                    addView(b, context.box(if (b === toggle) 56 else 48, if (b === toggle) 56 else 48, left = 6, right = 6))
                    b.focused = { lastButton = b; showHint() }
                }
            }, FrameLayout.LayoutParams(WRAP, WRAP, side or Gravity.CENTER_VERTICAL))
        }
        controls.addView(row, context.box(MATCH, 56, left = SIDE - 6, top = 8, right = SIDE - 6))
        controls.addView(hint, context.box(WRAP, 18, top = 6))
        controls.addView(nextLabel, context.box(MATCH, WRAP, left = SIDE, top = 6))
        row.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> post(::showHint) }
        controls.addView(upNext, context.box(MATCH, STRIP, top = 8))
        controls.visibility = GONE
        controls.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeCaption() }
        addView(controls, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        back.visibility = GONE
        addView(back, context.frame(48, 48, Gravity.TOP or Gravity.START, left = SIDE - 6, top = 28))

        skip.visibility = GONE
        addView(skip, context.frame(WRAP, 44, Gravity.TOP or Gravity.END, top = 32, right = 40))

        problemRow.add(retry)
        problemRow.add(ActionButton(context, "Go back") { leave() })
        problem.setBackgroundColor(0xE6000000.toInt())
        problem.addView(problemTitle, context.box(MATCH, WRAP, left = 120, right = 120))
        problem.addView(problemVideo, context.box(MATCH, WRAP, left = 120, top = 12, right = 120))
        problem.addView(problemRow, context.box(WRAP, WRAP, top = 28))
        problem.visibility = GONE
        addView(problem, FrameLayout.LayoutParams(MATCH, MATCH))

        zones = listOf(
            Zone(skip, { skip.requestFocus() }, { true }),
            Zone(timeline, { seek.requestFocus() }, { true }),
            Zone(row, { (lastButton?.takeIf { it.visibility == VISIBLE } ?: toggle).requestFocus() }, { true }),
            Zone(strip, { strip.requestFocus() }, strip::atEdge),
        )
        if (host.usingMouse) hidePointer()
        seek.pointed = ::pointAt
        seek.cancelled = { jump?.cancel(); target = null; tick() }
        playback.attach(surface)
        scope.launch { playback.state.collect { it?.let(::render) } }
        scope.launch { playback.caption.collect(::renderCaption) }
        scope.launch { playback.notices.collect(host::notice) }
        scope.launch { while (isActive) { tick(); delay(250) } }
    }

    fun destroy() = scope.cancel()

    // ---------- Showing ----------

    private fun render(s: PlayState) {
        if (s.video.url != shownUrl) {
            shownUrl = s.video.url
            target = null
            jump?.cancel()
            openingSince = 0
            if (strip.hasFocus()) toggle.requestFocus()
        }
        keepScreenOn = s.playing || (s.buffering && s.error == null)
        title.text = s.video.title
        details.text = subtitle(s.video.channelName, s.video.views, s.video.uploaded, s.video.isLive)
        poster.visibility = if (s.started) GONE else VISIBLE
        if (!s.started) poster.show(s.video.thumbnail, dp(640), dp(360)) else poster.setImageDrawable(null)
        spinner.visibility = if (s.buffering && s.error == null) VISIBLE else GONE
        if (s.started || s.error != null) openingSince = 0 else if (openingSince == 0L) openingSince = SystemClock.uptimeMillis()
        openingTitle.text = s.video.title
        showOpening()
        toggle.setIcon(if (s.playing) R.drawable.ic_pause else R.drawable.ic_play)
        previous.visibility = if (s.hasPrevious) VISIBLE else GONE
        next.visibility = if (s.upNext.isNotEmpty()) VISIBLE else GONE
        captions.name = "Captions: " + (s.captionIndex?.let { s.captions.getOrNull(it) } ?: if (s.captions.isEmpty()) "None" else "Off")
        quality.name = if (s.height > 0) "Quality: ${s.height}p" else "Quality"
        quality.visibility = if (s.heights.size > 1) VISIBLE else GONE
        speed.name = "Speed: ${speedName(s.speed)}"
        speed.visibility = if (s.video.isLive) GONE else VISIBLE
        showLike(s.video.url)
        channel.visibility = if (s.video.channelUrl != null) VISIBLE else GONE
        channel.setPhoto(s.video.channelAvatar)
        channel.name = s.video.channelName.ifEmpty { "Channel" }
        showHint()
        seek.segments = s.segments
        if (s.upNext.isEmpty() && strip.hasFocus()) toggle.requestFocus()
        strip.submit(s.upNext.map { Card.of(it) })
        strip.visibility = if (s.upNext.isEmpty()) GONE else VISIBLE
        nextLabel.visibility = strip.visibility
        upNext.visibility = strip.visibility
        settle(slide = false)
        fitPicture(s.aspect)

        val p = s.prompt.takeIf { s.error == null }
        if (p != null) skip.text = if (p.isHighlight) "Jump to highlight" else "Skip ${(SponsorBlock.NAMES[p.category] ?: p.category).lowercase()}"
        if (p != shownPrompt) {
            shownPrompt = p
            val had = skip.hasFocus()
            skip.visibility = if (p != null) VISIBLE else GONE
            if (skipTakesOk && !controlsShown && !host.menuOpen) skip.requestFocus()
            else if (had && !skipTakesOk) { if (controlsShown) toggle.requestFocus() else requestFocus() }
        }

        val failed = s.error != null
        if (failed) { problemTitle.text = s.error; problemVideo.text = s.video.title }
        if (failed != showingProblem) {
            problem.visibility = if (failed) VISIBLE else GONE
            if (failed) { host.closeMenu(); hideControls(); retry.requestFocus() } else requestFocus()
        }
        if (s.ended && !controlsShown) showControls()
    }

    private fun fitPicture(aspect: Float) {
        if (width == 0 || height == 0) { post { if (width > 0) fitPicture(aspect) }; return }
        val wide = aspect >= width.toFloat() / height
        val w = if (wide) MATCH else (height * aspect).toInt()
        val h = if (wide) (width / aspect).toInt().coerceAtMost(height) else MATCH
        val lp = surface.layoutParams
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; surface.layoutParams = lp }
    }

    private fun renderCaption(text: String) {
        caption.text = text
        caption.textSize = when (LibraryStore.settings.value.captionSize) { "small" -> 20f; "large" -> 30f; else -> 24f }
        placeCaption()
    }

    /** Under the picture, or above the controls while those are up. With all of Up next showing there is no room. */
    private fun placeCaption() {
        val room = controls.top + pushed + dp(FADE) - dp(8)
        caption.visibility = if (caption.text.isEmpty() || (controlsShown && pushed == 0f && strip.visibility == VISIBLE)) GONE else VISIBLE
        caption.translationY = if (controlsShown) minOf(0f, room - (height - dp(32))) else 0f
    }

    private fun showOpening() {
        opening.visibility = if (openingSince > 0 && !controlsShown) VISIBLE else GONE
        openingNote.text = if (openingSince > 0 && SystemClock.uptimeMillis() - openingSince > SLOW_MS) "Still loading. The internet may be slow" else ""
    }

    private fun tick() {
        val s = playback.state.value ?: return
        val end = playback.durationMs()
        if (openingSince > 0) showOpening()
        if (controlsShown) {
            val at = target ?: playback.positionMs()
            if (s.video.isLive) seek.set(1, 1, 1) else seek.set(at, playback.bufferedMs(), end)
            elapsed.text = if (s.video.isLive) "Live" else clock(at)
            length.text = if (s.video.isLive || end <= 0) "" else clock(end)
            about.visibility = if (target == null) VISIBLE else INVISIBLE
            bubble.visibility = if (target == null) INVISIBLE else VISIBLE
            if (target != null) {
                bubble.text = clock(at)
                bubble.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
                val middle = timeline.left + seek.left + seek.knobX() - dp(SIDE) // the bubble's place starts at the side margin
                bubble.translationX = (middle - bubble.measuredWidth / 2f).coerceIn(0f, (width - 2f * dp(SIDE) - bubble.measuredWidth).coerceAtLeast(0f))
            }
            if (s.playing && !host.menuOpen && target == null && SystemClock.uptimeMillis() > hideAt) hideControls()
        }
    }

    fun showControls(onSeekBar: Boolean = false) {
        stayAWhile()
        if (!controlsShown) {
            controls.visibility = VISIBLE
            pointerIcon = null
            strip.refreshProgress()
            tick()
            showOpening()
        }
        back.visibility = if (host.usingMouse) VISIBLE else GONE
        if (onSeekBar) seek.requestFocus() else if (!controls.hasFocus()) toggle.requestFocus()
        settle(slide = false)
        stayAWhile()
    }

    /** A menu over the video was closed. */
    fun menuClosed() {
        stayAWhile()
        if (!controlsShown && skipTakesOk) skip.requestFocus()
    }

    /** Up next only peeks in from below until the remote or the mouse goes there; then everything moves up. */
    private fun settle(slide: Boolean) {
        pushed = if (strip.visibility != VISIBLE || strip.hasFocus() || mouseOnStrip) 0f else dp(STRIP + 20 - PEEK).toFloat()
        controls.animate().cancel()
        if (slide) controls.animate().translationY(pushed).setDuration(Look.QUICK_MS).start() else controls.translationY = pushed
        placeCaption()
    }

    /** The name of the button the remote is on, under it. */
    private fun showHint() {
        val on = buttons.firstOrNull { it.isHovered && it !== toggle } ?: buttons.firstOrNull { it.isFocused && it !== toggle }
        hint.visibility = if (on == null) INVISIBLE else VISIBLE
        if (on == null) return
        if (hint.text.toString() != on.name) hint.text = on.name
        hint.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        val middle = row.left + (on.parent as View).left + on.left + on.width / 2f
        hint.translationX = (middle - hint.measuredWidth / 2f).coerceIn(dp(SIDE).toFloat(), maxOf(dp(SIDE).toFloat(), width - dp(SIDE) - hint.measuredWidth.toFloat()))
    }

    private fun showLike(url: String) {
        val liked = LibraryStore.isLiked(url)
        like.setIcon(if (liked) R.drawable.ic_like else R.drawable.ic_like_outline)
        like.name = if (liked) "Liked" else "Like"
    }

    private fun hideControls() {
        if (!controlsShown) return
        val had = controls.hasFocus()
        controls.visibility = GONE
        back.visibility = GONE
        lastButton = null
        mouseOnStrip = false
        restX = Float.NaN
        restUntil = SystemClock.uptimeMillis() + 800
        if (host.usingMouse) hidePointer()
        renderCaption(playback.caption.value)
        showOpening()
        if (had || skip.hasFocus()) { if (skipTakesOk) skip.requestFocus() else requestFocus() }
    }

    // ---------- A mouse ----------

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean { tapped(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            // The first click already showed or hid the controls; a skip brings them back.
            when { showingProblem -> {}; e.x < width / 3f -> step(-1, 0); e.x > width * 2 / 3f -> step(1, 0); else -> tapped() }
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    private fun tapped() { if (!showingProblem) { if (controlsShown) hideControls() else showControls() } }

    /** Only gets what no button, card or the seek bar wanted: a click on the picture. Dragging isn't one. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && event.buttonState and MotionEvent.BUTTON_SECONDARY != 0) return false
        return taps.onTouchEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = super.dispatchTouchEvent(event).also { stayAWhile() }
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean = super.dispatchGenericMotionEvent(event).also { if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) moved(event) }

    /** No arrow over the picture. Showing the controls brings it back. */
    private fun hidePointer() { pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL) }

    private fun moved(event: MotionEvent) {
        if (showingProblem || host.menuOpen) return
        if (!controlsShown) {
            // Moving the mouse on purpose shows the controls; a wobble, or the hand that just hid them, doesn't.
            if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT || SystemClock.uptimeMillis() < restUntil) return
            if (restX.isNaN()) { restX = event.x; restY = event.y }
            if (hypot(event.x - restX, event.y - restY) > dp(24)) showControls()
            return
        }
        stayAWhile()
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) return // pressing the button reports that too
        val on = strip.visibility == VISIBLE && event.y > controls.top + pushed + nextLabel.top
        if (on != mouseOnStrip) { mouseOnStrip = on; settle(slide = true) }
    }

    /** The controls don't disappear from under a moving mouse or a pressed button, and give more time to read Up next. */
    private fun stayAWhile() { hideAt = SystemClock.uptimeMillis() + if (strip.hasFocus() || mouseOnStrip) READ_MS else HIDE_AFTER_MS }

    private fun pointAt(fraction: Float, letGo: Boolean) {
        val end = playback.durationMs()
        if (playback.state.value?.video?.isLive != false || end <= 1_000) return
        jump?.cancel()
        target = (end * fraction).toLong().coerceIn(0, end - 1_000)
        tick()
        if (letGo) { commit(); tick() }
    }

    // ---------- The remote ----------

    /** The remote is used again after the mouse: highlight something it can move from. */
    fun takeRemote() { if (showingProblem) retry.requestFocus() else if (controlsShown) toggle.requestFocus() else requestFocus() }

    /** Back: hides the controls first. False means leave the video. */
    fun back(): Boolean {
        if (showingProblem || !controlsShown || playback.state.value?.playing != true) return false
        hideControls()
        return true
    }

    fun key(code: Int, event: KeyEvent): Boolean {
        val first = event.repeatCount == 0
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { if (first) { playback.toggle(); showControls() }; return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (first && playback.state.value?.playing != true) playback.toggle(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (first) { playback.pause(); showControls() }; return true }
            KeyEvent.KEYCODE_MEDIA_STOP -> { if (first) leave(); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { if (first) playback.next(); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { if (first) playback.previous(); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { step(1, event.repeatCount); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { step(-1, event.repeatCount); return true }
            KeyEvent.KEYCODE_CAPTIONS -> { if (first) chooseCaptions(); return true }
        }
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
        val arrow = code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
        if (!ok && !arrow) return false

        if (showingProblem) {
            if (!problemRow.hasFocus()) { retry.requestFocus(); return true }
            return arrow && problemRow.zone().atEdge(code)
        }
        if (!controlsShown) {
            when {
                ok && skip.hasFocus() -> return false // its own click
                ok -> if (first) { playback.toggle(); showControls() }
                code == KeyEvent.KEYCODE_DPAD_LEFT -> { showControls(onSeekBar = true); step(-1, event.repeatCount) }
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> { showControls(onSeekBar = true); step(1, event.repeatCount) }
                else -> showControls()
            }
            return true
        }

        stayAWhile()
        back.visibility = GONE
        if (mouseOnStrip) { mouseOnStrip = false; settle(slide = true) }
        if (seek.isFocused) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { step(-1, event.repeatCount); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { step(1, event.repeatCount); return true }
            }
            if (ok) { if (first) { if (target != null) commit() else playback.toggle() }; return true }
        }
        if (ok) return false
        if (row.hasFocus() && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            val shown = buttons.filter { it.visibility == VISIBLE }
            shown.getOrNull(shown.indexOfFirst { it.isFocused } + if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)?.requestFocus()
            return true
        }
        val at = zones.indexOfFirst { it.view.hasFocus() }
        if (at < 0) { toggle.requestFocus(); return true }
        if (!zones[at].atEdge(code)) return false
        if (!first) return true
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> (at - 1 downTo 0).any { zones[it].view.visibility == VISIBLE && zones[it].enter() }
            KeyEvent.KEYCODE_DPAD_DOWN -> (at + 1..zones.lastIndex).any { zones[it].view.visibility == VISIBLE && zones[it].enter() }
        }
        showHint()
        settle(slide = true)
        stayAWhile()
        return true
    }

    /** Skips 10 seconds, more the longer the arrow is held, and jumps once it is let go. */
    private fun step(direction: Int, repeats: Int) {
        val s = playback.state.value ?: return
        val end = playback.durationMs()
        if (s.video.isLive || end <= 1_000) return
        showControls(onSeekBar = true)
        val size = when { repeats > 40 -> 60_000L; repeats > 12 -> 30_000L; else -> 10_000L }
        target = ((target ?: playback.positionMs()) + direction * size).coerceIn(0, end - 1_000)
        tick()
        jump?.cancel()
        jump = scope.launch { delay(450); commit() }
    }

    private fun commit() {
        jump?.cancel()
        target?.let(playback::seekTo)
        target = null
    }

    // ---------- Buttons ----------

    private fun doSkip() {
        val p = playback.state.value?.prompt ?: return
        playback.seekTo(if (p.isHighlight) p.startMs else p.endMs)
    }

    private fun playFromStrip(v: com.streamo.app.data.VideoItem) {
        val queue = com.streamo.app.player.PlayQueue.queue.value
        val inQueue = queue?.videos?.indexOfFirst { it.url == v.url } ?: -1
        if (queue != null && inQueue >= 0) playback.playQueue(queue.title, queue.videos, inQueue) else playback.play(v)
    }

    private fun chooseCaptions() {
        val s = playback.state.value ?: return
        if (s.captions.isEmpty()) return host.notice("No captions for this video right now")
        host.showMenu("Captions", listOf(MenuItem("Off", checked = s.captionIndex == null) { playback.setCaption(null) }) +
            s.captions.mapIndexed { i, name -> MenuItem(name, checked = i == s.captionIndex) { playback.setCaption(i) } })
    }

    private fun chooseQuality() {
        val s = playback.state.value ?: return
        host.showMenu("Quality", s.heights.map { h -> MenuItem("${h}p", checked = h == s.height) { if (h != s.height) playback.setQuality(h) } })
    }

    private fun chooseSpeed() {
        val s = playback.state.value ?: return
        host.showMenu("Speed", SPEEDS.map { v -> MenuItem(speedName(v), checked = v == s.speed) { playback.setSpeed(v) } })
    }

    private fun toggleLike() {
        val v = playback.state.value?.video ?: return
        LibraryStore.toggleLike(v)
        showLike(v.url)
        showHint()
    }

    private fun openChannel() {
        val v = playback.state.value?.video ?: return
        host.openChannel(ChannelRef(v.channelUrl ?: return, v.channelName, v.channelAvatar))
    }

    private fun speedName(v: Float) = if (v == 1f) "Normal" else "${v.toString().removeSuffix(".0")}x"

    companion object {
        const val HIDE_AFTER_MS = 4_500L
        const val READ_MS = 20_000L
        const val SLOW_MS = 12_000L
        /** The controls' black fade starts this far above the title. */
        private const val FADE = 72
        /** Side margin, height of Up next, and how much of it peeks in, in dp. */
        private const val SIDE = 48
        private const val STRIP = 236
        private const val PEEK = 60
        private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

        fun clock(ms: Long): String {
            val s = ms / 1000
            val tail = (s % 60).toString().padStart(2, '0')
            return if (s >= 3600) "${s / 3600}:${(s / 60 % 60).toString().padStart(2, '0')}:$tail" else "${s / 60}:$tail"
        }
    }
}

/** How far the video is: white for played, lighter grey for loaded, notches where SponsorBlock knows a part. */
private class SeekBar(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var at = 0f
    private var loaded = 0f
    private var end = 0L
    var segments: List<SkipSegment> = emptyList()
        set(value) { if (field != value) { field = value; invalidate() } }

    /** A mouse is on this spot, from 0 to 1; true once the button is let go. */
    var pointed: (Float, Boolean) -> Unit = { _, _ -> }
    var cancelled: () -> Unit = {}

    init { isFocusable = true; contentDescription = "Position in the video"; clickable() }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val stopped = event.actionMasked == MotionEvent.ACTION_CANCEL
        val letGo = event.actionMasked == MotionEvent.ACTION_UP
        isPressed = !letGo && !stopped
        val inset = dp(10).toFloat()
        if (stopped) cancelled() else pointed(((event.x - inset) / (width - 2 * inset)).coerceIn(0f, 1f), letGo)
        invalidate()
        return true
    }

    override fun onHoverChanged(hovered: Boolean) { super.onHoverChanged(hovered); invalidate() }
    override fun onHoverEvent(event: MotionEvent): Boolean { isHovered = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT; return true }

    /** Middle of the round knob, from the left of this bar. */
    fun knobX(): Float = dp(10) + (width - 2 * dp(10)) * at

    fun set(position: Long, buffered: Long, duration: Long) {
        end = duration
        val a = if (duration > 0) position.toFloat() / duration else 0f
        val l = if (duration > 0) buffered.toFloat() / duration else 0f
        if (a != at || l != loaded) { at = a.coerceIn(0f, 1f); loaded = l.coerceIn(0f, 1f); invalidate() }
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val inset = dp(10).toFloat()
        val wide = width - 2 * inset
        val middle = height / 2f
        val held = isFocused || isPointedAt
        val half = dp(if (held) 3 else 2).toFloat()
        fun bar(from: Float, to: Float, color: Int) {
            paint.color = color
            canvas.drawRoundRect(inset + wide * from, middle - half, inset + wide * to, middle + half, half, half, paint)
        }
        bar(0f, 1f, 0x66FFFFFF)
        bar(0f, loaded, 0x99FFFFFF.toInt())
        bar(0f, at, Look.WHITE)
        if (end > 0) segments.forEach { s ->
            paint.color = Look.BLACK
            val from = inset + wide * (s.startMs.toFloat() / end).coerceIn(0f, 1f)
            val to = inset + wide * ((if (s.isHighlight) s.startMs else s.endMs).toFloat() / end).coerceIn(0f, 1f)
            canvas.drawRect(from, middle - half, maxOf(to, from + dp(3)), middle + half, paint)
        }
        if (held) {
            paint.color = Look.WHITE
            canvas.drawCircle(inset + wide * at, middle, dp(9).toFloat(), paint)
        }
    }
}
