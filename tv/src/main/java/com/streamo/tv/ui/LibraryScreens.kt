package com.streamo.tv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.leanback.widget.HorizontalGridView
import androidx.recyclerview.widget.RecyclerView
import com.streamo.app.Platform
import com.streamo.app.data.ChannelRef
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.VideoItem
import com.streamo.app.data.YouTubeRepo
import com.streamo.app.nowMillis
import com.streamo.app.ui.Feeds
import com.streamo.app.ui.dayLabel
import com.streamo.tv.ChannelPages
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** New videos from the channels subscribed to on this TV. */
class SubscriptionsScreen(host: Host) : ListScreen(host) {
    private val channels = ChannelStrip(context, host::openChannel)
    private var loadedFor: List<ChannelRef>? = null

    init {
        header.addView(heading("Subscriptions"))
        header.addView(Slider(context, channels, context.dp(72)), context.box(MATCH, 104, top = 12))
        zones += Zone(channels, { channels.requestFocus() }, channels::atEdge)
        zones += listZone
    }

    override fun shown() {
        val subs = LibraryStore.subscriptions.value
        channels.submit(subs)
        channels.visibility = if (subs.isEmpty()) LinearLayout.GONE else LinearLayout.VISIBLE
        if (subs.isEmpty()) {
            loadedFor = null
            return show(emptyList(), "No subscriptions yet", "Open a channel and choose Subscribe. Its new videos will show up here, no account needed")
        }
        if (subs == loadedFor) return grid.refreshProgress()
        loadedFor = subs
        val key = "feed:${subs.size}"
        // What was there a moment ago shows at once; new videos join it when they arrive.
        val known = Feeds.peek(key).orEmpty().filter { v -> subs.any { it.url == v.channelUrl } }
        fun ask() = Feeds.load(key, refresh = true) { YouTubeRepo.subscriptionFeed(subs) }
        if (known.isEmpty()) return load({ ask().await() }, ::fill)
        fill(known)
        scope.launch {
            val videos = try { ask().await() } catch (e: Exception) { currentCoroutineContext().ensureActive(); return@launch }
            if (videos.isNotEmpty() && loadedFor == subs) fill(videos)
        }
    }

    private fun fill(videos: List<VideoItem>) =
        show(videos.take(150).map { Card.of(it) }, "No new videos", "Nothing new from your channels right now")
}

@SuppressLint("ViewConstructor")
private class ChannelStrip(context: Context, private val open: (ChannelRef) -> Unit) : HorizontalGridView(context) {
    private var items: List<ChannelRef> = emptyList()

    private class Bubble(context: Context) : LinearLayout(context) {
        val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = fill(Look.CHOSEN, dp(28)); roundCorners(dp(28)) }
        val name = context.label("", Look.SMALL)

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isFocusable = true
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = ViewGroup.LayoutParams(dp(104), dp(100))
            addView(picture, context.box(56, 56))
            addView(name, context.box(WRAP, WRAP, top = 8))
            clickable()
        }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            paint()
        }

        override fun onHoverChanged(hovered: Boolean) { super.onHoverChanged(hovered); paint() }

        private fun paint() {
            background = if (isFocused) fill(Look.WHITE, dp(14)) else if (isHovered) fill(Look.CHOSEN, dp(14)) else null
            name.setTextColor(if (isFocused) Look.BLACK else Look.WHITE)
        }
    }

    init {
        setNumRows(1)
        itemAnimator = null
        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = items.size
            override fun onCreateViewHolder(parent: ViewGroup, type: Int): ViewHolder {
                val holder = object : ViewHolder(Bubble(context)) {}
                holder.itemView.setOnClickListener { items.getOrNull(holder.bindingAdapterPosition)?.let(open) }
                return holder
            }

            override fun onBindViewHolder(holder: ViewHolder, position: Int) = with(holder.itemView as Bubble) {
                val c = items[position]
                name.text = c.name
                contentDescription = c.name
                picture.show(c.avatar, dp(56), dp(56))
            }
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<ChannelRef>) {
        if (list == items) return
        items = list
        adapter?.notifyDataSetChanged()
    }

    fun atEdge(key: Int): Boolean = when (key) {
        KeyEvent.KEYCODE_DPAD_LEFT -> selectedPosition <= 0
        KeyEvent.KEYCODE_DPAD_RIGHT -> selectedPosition >= items.lastIndex
        else -> true
    }
}

/** Videos watched on this TV, newest first, with the day under each. */
class HistoryScreen(host: Host) : ListScreen(host) {
    init {
        header.addView(heading("History"))
        zones += listZone
    }

    override fun shown() {
        val now = nowMillis()
        val watch = LibraryStore.watch.value
        val paused = LibraryStore.settings.value.historyPaused
        show(
            LibraryStore.history.value.map { v -> Card.of(v, watch[v.url]?.watchedAtMs?.let { "Watched ${dayPhrase(dayLabel(it, now))}" }) },
            if (paused) "Watch history is paused" else "No watch history",
            if (paused) "Turn it back on in Settings" else "Videos you watch will appear here",
        )
        grid.refreshProgress()
    }

    override fun more(card: Card) {
        val v = card.video ?: return
        host.showMenu(v.title, videoMenu(v, listOf(MenuItem("Remove from history") { LibraryStore.removeFromHistory(v.url); shown() })))
    }

    private fun dayPhrase(day: String) = if (day == "Today" || day == "Yesterday") day.lowercase() else day
}

class LikedScreen(host: Host) : ListScreen(host) {
    init {
        header.addView(heading("Liked videos"))
        zones += listZone
    }

    override fun shown() {
        show(LibraryStore.liked.value.map { Card.of(it) }, "No liked videos", "Hold OK on a video, or choose Like while watching, to keep it here")
        grid.refreshProgress()
    }

    override fun more(card: Card) {
        val v = card.video ?: return
        // Taking the like away removes the card, so the list has to follow.
        host.showMenu(v.title, videoMenu(v).map { item -> MenuItem(item.label, item.detail) { item.action(); shown() } })
    }
}

class ChannelScreen(host: Host, val channel: ChannelRef) : ListScreen(host) {
    private val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val name = heading(channel.name)
    private val details = context.label("", Look.SMALL, Look.SOFT)
    private val row = ButtonRow(context)
    private val subscribe = ActionButton(context, "Subscribe") { toggle() }
    private var loaded: ChannelRef = channel
    private var videos: List<VideoItem>? = null
    private var all = false

    init {
        val size = context.dp(64)
        picture.background = fill(Look.CHOSEN, size / 2)
        picture.roundCorners(size / 2)
        row.add(subscribe)
        header.addView(context.row().apply {
            addView(picture, context.box(64, 64))
            addView(context.column().apply {
                addView(name)
                addView(details, context.box(WRAP, WRAP, top = 6))
            }, context.box(0, WRAP, left = 16, right = 16, weight = 1f))
            addView(row, context.box(WRAP, WRAP))
        })
        zones += row.zone()
        zones += listZone
        picture.show(channel.avatar, size, size)
        paint()
    }

    override fun shown() {
        paint() // may have been subscribed to on another screen
        if (videos != null) return super.shown()
        load({ YouTubeRepo.channel(channel.url) }) { page ->
            loaded = page.channel
            videos = page.videos
            name.text = page.channel.name
            details.text = com.streamo.app.ui.formatCount(page.subscribers, "subscribers")
            picture.show(page.channel.avatar, picture.width.coerceAtLeast(1), picture.height.coerceAtLeast(1))
            paint()
            refresh()
        }
    }

    private fun refresh() = show(
        videos.orEmpty().map { Card.of(it.copy(channelName = it.channelName.ifEmpty { loaded.name }, channelUrl = it.channelUrl ?: loaded.url)) }.distinctBy { it.key },
        "No videos", "This channel hasn't posted videos",
    )

    override fun nearEnd() {
        val pages = Platform.videos as? ChannelPages ?: return
        if (all || videos.isNullOrEmpty()) return
        fetchMore {
            val more = pages.moreOfChannel(channel.url)
            if (more.isEmpty()) { all = true; return@fetchMore }
            videos = videos.orEmpty() + more
            refresh()
        }
    }

    private fun subscribedAs() = LibraryStore.subscriptions.value.firstOrNull { it.url == loaded.url || it.url == channel.url }

    private fun toggle() {
        LibraryStore.toggleSubscription(subscribedAs() ?: loaded)
        paint()
    }

    private fun paint() { subscribe.text = if (subscribedAs() != null) "Subscribed" else "Subscribe" }
}
