package com.streamo.tv

import com.streamo.app.data.ChannelAvatars
import com.streamo.app.data.ChannelPage
import com.streamo.app.data.ChannelRef
import com.streamo.app.data.NewPipeRepo
import com.streamo.app.data.StreamChoice
import com.streamo.app.data.VideoDetails
import com.streamo.app.data.VideoItem
import com.streamo.app.data.VideoSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.feed.FeedInfo
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Channels have more videos than fit on one page. */
interface ChannelPages {
    /** The next page of a channel that was opened; empty when that was all. */
    suspend fun moreOfChannel(url: String): List<VideoItem>
}

/**
 * The phone app's YouTube lookups, with files a TV can decode, a small background queue
 * and related videos kept between runs.
 */
class TvRepo(
    private val related: RelatedCache,
    private val http: OkHttpClient = TvApp.http,
    private val base: VideoSource = NewPipeRepo,
    private val feed: (String) -> List<StreamInfoItem> = ::channelFeed,
    private val lookup: (String) -> StreamInfo = { StreamInfo.getInfo(ServiceList.YouTube, it) },
) : VideoSource by base, ChannelPages {

    private class Cached(val url: String, val at: Long, var background: Boolean) {
        val result = CompletableDeferred<StreamInfo>()
        var started = false
        var job: Job? = null
    }

    private class Checks {
        val mutex = Mutex()
        var end: Boolean? = null
        var captions: Boolean? = null
    }

    private class ChannelNext(val tab: ListLinkHandler, var page: Page) {
        val mutex = Mutex()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val infos = LinkedHashMap<String, Cached>()
    private var foreground: Cached? = null
    private val oneAtATime = Semaphore(2)

    private val probes = http.newBuilder().callTimeout(4, TimeUnit.SECONDS).build()
    private val checks = LinkedHashMap<String, Checks>(20, 0.75f, true)
    private val refreshes = mutableSetOf<String>()
    private val refreshing = Semaphore(1)
    private val feedSlots = Semaphore(6)
    private val pages = LinkedHashMap<String, ChannelNext>(10, 0.75f, true)

    override fun prefetch(url: String) {
        infoFor(url)
    }

    override suspend fun details(url: String, maxHeight: Int): VideoDetails =
        infoFor(url).result.await().details(maxHeight)

    private suspend fun StreamInfo.details(maxHeight: Int): VideoDetails = withContext(Dispatchers.Default) {
        VideoDetails(
            item = toVideoItem(),
            description = description?.content.orEmpty(),
            likes = likeCount,
            channelAvatar = uploaderAvatars.pick(88),
            channelSubscribers = uploaderSubscriberCount,
            related = relatedVideos(),
            streams = TvStreams.choose(this@details, maxHeight),
        )
    }

    /**
     * Some links work for the first part of a video and give a 403 from then on.
     * A fresh lookup usually gives good ones.
     */
    suspend fun playable(url: String, maxHeight: Int): VideoDetails {
        var previous: Cached? = null
        repeat(LOOKUPS) { attempt ->
            currentCoroutineContext().ensureActive()
            val cached = infoFor(url, playing = true, retry = previous)
            val d = cached.result.await().details(maxHeight)
            val streams = checkedStreams(d.streams, lastTry = attempt == LOOKUPS - 1)
            if (streams != null) return d.copy(streams = streams)
            previous = cached
        }
        error("No picture this TV can play")
    }

    /** A quality change usually keeps the same sound and captions. */
    internal suspend fun checkedStreams(s: StreamChoice, lastTry: Boolean = false): StreamChoice? {
        val link = s.audioUrl ?: s.combinedUrl ?: return s
        val saved = synchronized(checks) {
            checks.getOrPut(link) { Checks() }.also {
                if (checks.size > MAX_CHECKS) checks.remove(checks.keys.first())
            }
        }

        return saved.mutex.withLock {
            val first = s.subtitles.firstOrNull()
            coroutineScope {
                val end = async(Dispatchers.IO) {
                    saved.end ?: (s.isHls || lastTry || servedToTheEnd(link))
                }
                val captions = async(Dispatchers.IO) {
                    if (first == null) null else saved.captions ?: captionsServed(first.url)
                }
                val works = end.await()
                val available = captions.await()
                if (!lastTry || s.isHls) saved.end = works
                if (available != null) saved.captions = available

                when {
                    !works && !lastTry -> null
                    first != null && available != true -> s.copy(subtitles = emptyList())
                    else -> s
                }
            }
        }
    }

    private suspend fun servedToTheEnd(link: String): Boolean {
        val size = link.toHttpUrlOrNull()?.queryParameter("clen")?.toLongOrNull() ?: return true
        val from = (size - 1024).coerceAtLeast(0)
        val request = Request.Builder().url(link).header("Range", "bytes=$from-${from + 1}").build()
        return try {
            runInterruptible(Dispatchers.IO) {
                probes.newCall(request).execute().use { it.code != 403 }
            }
        } catch (e: IOException) {
            true // a network hiccup says nothing about the link
        }
    }

    /** A refused caption file would stop the whole video. Try again after a network error. */
    private suspend fun captionsServed(url: String): Boolean? = try {
        runInterruptible(Dispatchers.IO) {
            val request = Request.Builder().url(url).build()
            probes.newCall(request).execute().use {
                it.code == 200 && it.peekBody(4096L).string().contains("-->")
            }
        }
    } catch (e: IOException) {
        null
    }

    // ---------- Lookups ----------

    /** Drop a lookup, e.g. after its links stopped working. */
    fun invalidate(url: String) {
        synchronized(infos) { infos.remove(url) }
    }

    private fun infoFor(url: String, playing: Boolean = false, retry: Cached? = null): Cached = synchronized(infos) {
        val now = System.currentTimeMillis()
        infos.entries.removeIf { now - it.value.at !in 0..INFO_TTL_MS || it.value.result.isCancelled }

        if (retry != null) {
            // An old 403 mustn't throw away a newer lookup.
            if (foreground?.url != url) throw CancellationException("Another video was opened")
            if (infos[url] === retry) infos.remove(url)
        }

        if (playing) {
            val old = foreground
            if (old != null && old.url != url && !old.background && !old.result.isCompleted) {
                if (infos[old.url] === old) infos.remove(old.url)
                old.result.cancel()
                old.job?.cancel()
            }
        }

        val cached = infos[url] ?: run {
            // Lookups are large. A few are enough to go back and forth.
            if (infos.size >= MAX_INFOS) infos.entries.minByOrNull { it.value.at }?.let { infos.remove(it.key) }
            Cached(url, now, background = !playing).also { infos[url] = it }
        }

        if (playing) {
            foreground = cached
            if (!cached.started) {
                // Take over a queued lookup. Its background callers can await the same result.
                cached.job?.cancel()
                cached.started = true
                cached.job = scope.launch { fetch(cached) }
            }
        } else {
            cached.background = true
            if (cached.job == null) {
                cached.job = scope.launch {
                    oneAtATime.withPermit {
                        synchronized(infos) {
                            if (cached.started) return@withPermit
                            cached.started = true
                        }
                        fetch(cached)
                    }
                }
            }
        }
        cached
    }

    private suspend fun fetch(cached: Cached) {
        try {
            val info = runInterruptible(Dispatchers.IO) { lookup(cached.url) }
            currentCoroutineContext().ensureActive()
            related.put(cached.url, info.relatedVideos())
            cached.result.complete(info)
        } catch (e: CancellationException) {
            cached.result.cancel(e)
            throw e
        } catch (e: Throwable) {
            cached.result.completeExceptionally(e)
        }
    }

    // ---------- Home ----------

    /** Related videos of what was watched, from this TV's own notes when it has them. */
    override suspend fun forYou(history: List<VideoItem>): List<VideoItem> {
        val watched = history.map { it.url }.toSet()
        return history.take(4).flatMap { v ->
            val saved = withContext(Dispatchers.IO) {
                related.get(v.url)?.also {
                    if ((related.ageMs(v.url) ?: 0L) > REFRESH_AGE_MS) refreshLater(v.url)
                }
            }
            saved ?: try {
                val info = infoFor(v.url).result.await()
                withContext(Dispatchers.Default) { info.relatedVideos() }
            } catch (e: Throwable) {
                currentCoroutineContext().ensureActive()
                emptyList()
            }
        }.filter { it.url !in watched }.distinctBy { it.url }
    }

    private fun refreshLater(url: String) {
        synchronized(refreshes) {
            if (refreshes.size >= 2 || !refreshes.add(url)) return
        }
        scope.launch {
            delay(30_000)
            refreshing.withPermit {
                // Playing it in the meantime may already have refreshed the file.
                if ((related.ageMs(url) ?: 0L) <= REFRESH_AGE_MS) return@withPermit
                try {
                    infoFor(url).result.await()
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    // Keep the old notes until another run.
                }
            }
        }
    }

    override suspend fun subscriptionFeed(channels: List<ChannelRef>): List<VideoItem> = withContext(Dispatchers.Default) {
        if (channels.isEmpty()) return@withContext emptyList()

        val videos = mutableListOf<VideoItem>()
        var succeeded = false
        var firstError: Throwable? = null
        var next = 0

        try {
            withTimeout(15_000) {
                repeat(minOf(6, channels.size)) {
                    launch {
                        while (true) {
                            val ch = synchronized(videos) { channels.getOrNull(next++) } ?: break
                            try {
                                val items = uploads(ch)
                                synchronized(videos) {
                                    succeeded = true // an empty channel is a successful answer
                                    videos.addAll(items)
                                }
                            } catch (e: Throwable) {
                                currentCoroutineContext().ensureActive()
                                synchronized(videos) { if (firstError == null) firstError = e }
                            }
                        }
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (firstError == null) firstError = e
        }

        if (!succeeded) firstError?.let { throw it }
        videos.sortedByDescending { it.uploadedEpochMs ?: 0L }.distinctBy { it.url }
    }

    private suspend fun uploads(ch: ChannelRef): List<VideoItem> {
        feedSlots.acquire()
        // A slow downloader can take a while to notice interruption. Don't hold up the feed for it.
        val call = scope.async {
            runInterruptible(Dispatchers.IO) {
                feed(ch.url).map {
                    it.toVideoItem(360).copy(channelName = ch.name, channelUrl = ch.url, channelAvatar = ch.avatar)
                }
            }
        }
        call.invokeOnCompletion { feedSlots.release() }
        return try {
            withTimeout(8_000) { call.await() }
        } finally {
            call.cancel()
        }
    }

    // ---------- Channels ----------

    override suspend fun channel(url: String): ChannelPage = runInterruptible(Dispatchers.IO) {
        val yt = ServiceList.YouTube
        val info = ChannelInfo.getInfo(yt, url)
        val tab = info.tabs.firstOrNull { ChannelTabs.VIDEOS in it.contentFilters }
        val first = tab?.let { runCatching { ChannelTabInfo.getInfo(yt, it) }.getOrNull() }
        val videos = first?.relatedItems.orEmpty().filterIsInstance<StreamInfoItem>().map { it.toVideoItem(360) }
        val next = first?.nextPage

        synchronized(pages) {
            pages.remove(url)
            if (tab != null && next != null && Page.isValid(next)) {
                pages[url] = ChannelNext(tab, next)
                if (pages.size > MAX_CHANNELS) pages.remove(pages.keys.first())
            }
        }

        ChannelPage(
            channel = ChannelRef(info.url, info.name, info.avatars.pick(176)),
            banner = info.banners.pick(400),
            subscribers = info.subscriberCount,
            description = info.description.orEmpty(),
            videos = videos,
        )
    }

    override suspend fun moreOfChannel(url: String): List<VideoItem> {
        val next = synchronized(pages) { pages[url] } ?: return emptyList()
        return next.mutex.withLock {
            if (synchronized(pages) { pages[url] !== next }) return@withLock emptyList()

            var videos: List<VideoItem>
            do {
                val page = runInterruptible(Dispatchers.IO) {
                    ServiceList.YouTube.getChannelTabExtractor(next.tab).getPage(next.page)
                }
                videos = page.items.filterIsInstance<StreamInfoItem>().map { it.toVideoItem(360) }
                val following = page.nextPage
                val more = following != null && Page.isValid(following)
                synchronized(pages) {
                    if (pages[url] !== next) return@withLock emptyList()
                    if (more) next.page = following else pages.remove(url)
                }
                // A page containing only other kinds of cards needn't end the list.
            } while (videos.isEmpty() && more)
            videos
        }
    }

    // ---------- Mapping (the phone app's, which it keeps to itself) ----------

    private fun StreamInfo.relatedVideos() =
        relatedItems.filterIsInstance<StreamInfoItem>().filter { !it.isShortFormContent }.map { it.toVideoItem() }

    private fun StreamInfoItem.toVideoItem(imageHeight: Int = 180) = VideoItem(
        url = url,
        title = name,
        channelName = uploaderName.orEmpty(),
        channelUrl = uploaderUrl,
        thumbnail = thumbnails.pick(imageHeight),
        durationSec = duration,
        views = viewCount,
        uploaded = textualUploadDate,
        uploadedEpochMs = runCatching { uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli() }.getOrNull(),
        isLive = streamType == StreamType.LIVE_STREAM,
        channelAvatar = uploaderAvatars.pick(68),
    ).also { ChannelAvatars.remember(it.channelUrl, it.channelAvatar) }

    private fun StreamInfo.toVideoItem() = VideoItem(
        url = url,
        title = name,
        channelName = uploaderName.orEmpty(),
        channelUrl = uploaderUrl,
        thumbnail = thumbnails.pick(360),
        durationSec = duration,
        views = viewCount,
        // The video page only gives an exact moment; lists say "4 years ago".
        uploaded = uploadedMs()?.let(::timeAgo) ?: textualUploadDate,
        uploadedEpochMs = uploadedMs(),
        isLive = streamType == StreamType.LIVE_STREAM,
        channelAvatar = uploaderAvatars.pick(68),
    ).also { ChannelAvatars.remember(it.channelUrl, it.channelAvatar) }

    private fun StreamInfo.uploadedMs() = runCatching { uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli() }.getOrNull()

    private fun timeAgo(epochMs: Long): String {
        val minutes = (System.currentTimeMillis() - epochMs) / 60_000
        fun ago(n: Long, unit: String) = "$n $unit${if (n == 1L) "" else "s"} ago"
        return when {
            minutes < 60 -> ago(minutes.coerceAtLeast(1), "minute")
            minutes < 60 * 24 -> ago(minutes / 60, "hour")
            minutes < 60 * 24 * 7 -> ago(minutes / (60 * 24), "day")
            minutes < 60 * 24 * 30 -> ago(minutes / (60 * 24 * 7), "week")
            minutes < 60 * 24 * 365 -> ago(minutes / (60 * 24 * 30), "month")
            else -> ago(minutes / (60 * 24 * 365), "year")
        }
    }

    /** Smallest image that is at least [height] tall, else the biggest one. */
    private fun List<Image>.pick(height: Int): String? {
        val known = filter { it.height > 0 }.sortedBy { it.height }
        return (known.firstOrNull { it.height >= height } ?: known.lastOrNull() ?: firstOrNull())?.url
    }

    companion object {
        private const val INFO_TTL_MS = 60 * 60 * 1000L
        private const val REFRESH_AGE_MS = 24 * 60 * 60 * 1000L
        private const val MAX_INFOS = 6
        private const val MAX_CHECKS = 20
        private const val MAX_CHANNELS = 10
        private const val LOOKUPS = 3

        private fun channelFeed(url: String): List<StreamInfoItem> =
            FeedInfo.getInfo(ServiceList.YouTube, url).relatedItems.filterIsInstance<StreamInfoItem>()
    }
}
