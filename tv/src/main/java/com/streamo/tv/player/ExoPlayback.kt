package com.streamo.tv.player

import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import com.streamo.app.Platform
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.Recommender
import com.streamo.app.data.SponsorBlock
import com.streamo.app.data.StreamChoice
import com.streamo.app.data.VideoItem
import com.streamo.app.data.currentTasteProfile
import com.streamo.app.player.ChunkedDataSource
import com.streamo.app.player.PlayQueue
import com.streamo.app.player.StreamSourceFactory
import com.streamo.app.player.cleanCaptionLines
import com.streamo.tv.Problems
import com.streamo.tv.TvApp
import com.streamo.tv.TvRepo
import com.streamo.tv.TvStreams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** The cards are already ranked. Keep their order when choosing what plays. */
internal fun nextVideo(
    current: String,
    queued: VideoItem?,
    cards: List<VideoItem>,
    excluded: Set<String>,
    trail: Collection<VideoItem>,
): VideoItem? {
    if (queued != null && queued.url != current) return queued
    var fallback: VideoItem? = null
    for (v in cards) {
        if (v.url == current || v.isLive || trail.any { it.url == v.url }) continue
        if (v.url !in excluded) return v
        if (fallback == null) fallback = v
    }
    return fallback
}

internal fun lowerHeight(height: Int, heights: List<Int>): Int? =
    heights.filter { it in 360 until height }.maxOrNull()

/** Times come from the player's monotonic clock, so a clock correction can't cause a retry. */
internal class PlaybackHealth {
    private val stalls = ArrayDeque<Long>()
    private var playingSince: Long? = null
    private var stillSince: Long? = null
    private var position = 0L
    private var buffered = 0L

    fun reset() {
        stalls.clear()
        loading()
    }

    /** A seek or a new file normally needs a little buffering. */
    fun loading() {
        playingSince = null
        stillSince = null
    }

    fun changed(now: Long, playing: Boolean, buffering: Boolean): Boolean {
        val stalled = playingSince != null && buffering
        if (playing) {
            if (playingSince == null) playingSince = now
        } else {
            playingSince = null
        }
        if (!buffering) stillSince = null
        if (!stalled) return false

        while (stalls.isNotEmpty() && now - stalls.first() > 180_000) stalls.removeFirst()
        stalls.addLast(now)
        if (stalls.size < 3) return false
        stalls.clear()
        return true
    }

    fun good(now: Long): Boolean = playingSince?.let { now - it >= 60_000 } == true

    fun stuck(now: Long, current: Long, end: Long): Boolean {
        val since = stillSince
        if (since == null || current != position || end != buffered) {
            position = current
            buffered = end
            stillSince = now
            return false
        }
        return now - since >= 12_000
    }
}

/** Plays videos with Media3 while the app is on screen. One small player, no background service. */
@OptIn(UnstableApi::class)
class ExoPlayback(context: Context) : Playback {
    private val app = context.applicationContext
    private val scope = MainScope()
    private var exo: ExoPlayer? = null
    private var surface: SurfaceView? = null

    private val _state = MutableStateFlow<PlayState?>(null)
    override val state = _state.asStateFlow()
    private val _caption = MutableStateFlow("")
    override val caption = _caption.asStateFlow()
    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val notices = _notices.asSharedFlow()

    private var opening: Job? = null
    private var ahead: Job? = null
    private var sponsors: Job? = null
    private var growing: Job? = null
    private var ticker: Job? = null

    /** Videos opened before this one, for Previous. */
    private val trail = ArrayDeque<VideoItem>()
    private val health = PlaybackHealth()

    private var quality = 0                 // for this video; 0 = the one from Settings
    private var qualityChosen = false       // by the viewer, so it isn't lowered when the internet is slow
    private var slowHeight = 0              // what the internet could keep up with, until slowUntil
    private var slowUntil = 0L
    private var speed = 1f
    private var captionLanguage: String? = null // stays on from video to video once turned on
    private var lastPosition = 0L
    private var positionKnown = false
    private var refetched = 0               // fresh links fetched for this video after trouble
    private var behind = 0                  // times a live stream had to jump forward since it last played well
    private var simpler = false             // already fell back to a smaller picture
    private var prefetched = false          // the next video has been looked up
    private var adaptive = false            // a stream that changes its own picture size, like live ones
    private var loaded = false              // the player has this video, not still the one before
    private var playOnLoad = true
    private var openedAt = 0L
    private var opened = 0L                 // counts videos, so late answers for an earlier one are ignored

    private fun now() = Clock.DEFAULT.elapsedRealtime()

    override fun attach(surface: SurfaceView) {
        this.surface = surface
        exo?.setVideoSurfaceView(surface)
    }

    // ---------- Opening ----------

    override fun play(video: VideoItem, startAt: Long?) {
        PlayQueue.clear()
        open(video, startAt = startAt)
    }

    override fun playQueue(title: String, videos: List<VideoItem>, index: Int, startAt: Long?) {
        if (videos.isEmpty()) return
        PlayQueue.start(title, videos, index)
        followQueue()
        open(videos[index.coerceIn(0, videos.lastIndex)], startAt = startAt)
    }

    /** A long playlist gets longer while it plays; Up next shows what will really play. */
    private fun followQueue() {
        growing?.cancel()
        growing = scope.launch {
            PlayQueue.queue.collect { q ->
                val now = _state.value?.video?.url ?: return@collect
                val rest = q?.videos?.dropWhile { it.url != now }?.drop(1)?.take(12).orEmpty()
                if (rest.isNotEmpty()) update { s -> s.copy(upNext = (rest + s.upNext.filter { v -> q!!.videos.none { it.url == v.url } }).distinctBy { it.url }) }
            }
        }
    }

    private fun open(video: VideoItem, remember: Boolean = true, startAt: Long? = null) {
        val at = now()
        savePosition(force = true)
        if (remember) _state.value?.video?.takeIf { it.url != video.url }?.let {
            trail.addLast(it)
            if (trail.size > 20) trail.removeFirst()
        }
        ahead?.cancel()
        ahead = null
        sponsors?.cancel()
        sponsors = null
        opened++
        openedAt = at
        quality = 0
        qualityChosen = false
        refetched = 0
        behind = 0
        simpler = false
        prefetched = false
        lastPosition = 0
        positionKnown = false
        health.reset()
        PlayQueue.moveTo(video.url)
        _state.value = PlayState(video, speed = speed, hasPrevious = trail.isNotEmpty())
        load(video, startAt = startAt, playNow = true)
    }

    private fun wantedHeight(): Int {
        val setting = LibraryStore.settings.value.maxHeight.takeIf { it > 0 } ?: 1080
        val wanted = when {
            quality > 0 -> quality
            !qualityChosen && now() < slowUntil -> minOf(setting, slowHeight)
            else -> setting
        }
        return wanted.coerceIn(1, 1080)
    }

    private fun wantsPlay(): Boolean = if (loaded) exo?.playWhenReady == true else playOnLoad

    private fun resumeSpot(): Long? {
        if (_state.value?.video?.isLive == true) return 0L
        val p = exo
        if (loaded && p != null && p.playbackState != Player.STATE_IDLE) {
            lastPosition = p.currentPosition.coerceAtLeast(0)
            positionKnown = true
        }
        return lastPosition.takeIf { positionKnown }
    }

    private fun reload(video: VideoItem) {
        load(video, startAt = resumeSpot(), playNow = wantsPlay())
    }

    private fun load(video: VideoItem, startAt: Long?, playNow: Boolean) {
        opening?.cancel()
        playOnLoad = playNow
        loaded = false
        health.loading()
        _caption.value = ""
        exo?.run { stop(); clearMediaItems() } // silence the old video immediately
        update {
            it.copy(
                error = null, buffering = true, playing = false, ended = false, prompt = null,
                captions = emptyList(), captionIndex = null,
            )
        }
        val id = opened
        opening = scope.launch {
            try {
                val repo = Platform.videos as TvRepo
                val height = wantedHeight()
                val details = withTimeout(60_000) { repo.playable(video.url, height) }
                if (id != opened || !isActive) return@launch

                // Lists sometimes know the channel picture when the video page doesn't.
                val full = details.item.copy(channelAvatar = details.item.channelAvatar ?: video.channelAvatar)
                val s = details.streams
                lastPosition = if (full.isLive) 0L else (startAt ?: LibraryStore.resumePositionMs(full.url)).coerceAtLeast(0)
                positionKnown = true
                adaptive = s.height <= 0
                update { it.copy(video = full, height = s.height, heights = s.availableHeights) }

                player().run {
                    trackSelectionParameters = trackSelectionParameters.buildUpon()
                        .setMaxVideoSize(height * 16 / 9, height)
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                    setMediaItem(mediaItem(full, s))
                    if (!full.isLive && lastPosition > 0) seekTo(lastPosition)
                    setPlaybackSpeed(speed)
                    playWhenReady = playOnLoad
                    loaded = true
                    prepare()
                }
                if (ahead == null) lookAhead(full, details.related, id)
            } catch (e: Throwable) { // the lookup runs YouTube's own scripts, which can fail in any way
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                if (id == opened && isActive) fail(e)
            }
        }
    }

    private fun lookAhead(video: VideoItem, related: List<VideoItem>, id: Long) {
        val queued = PlayQueue.queue.value?.let { q ->
            q.videos.drop(q.index + 1).filter { it.url != video.url }.take(12)
        }.orEmpty()
        if (queued.isNotEmpty()) update { it.copy(upNext = queued.distinctBy { v -> v.url }) }

        val visited = trail.toList()
        val nextInQueue = PlayQueue.nextAfter(video.url)
        ahead = scope.launch {
            val cards = withContext(Dispatchers.Default) {
                val profile = currentTasteProfile()
                val ranked = Recommender.rankRelated(video, related, profile).take(12)
                val all = (queued + ranked).distinctBy { it.url }
                val first = nextVideo(video.url, nextInQueue, all, profile.excluded, visited)
                if (first == null) all else listOf(first) + all.filter { it.url != first.url }
            }
            if (id == opened && _state.value?.video?.url == video.url) update { it.copy(upNext = cards) }
        }

        val settings = LibraryStore.settings.value
        if (settings.sponsorBlock && !video.isLive) sponsors = scope.launch {
            val found = TvApp.sponsorBlock.segments(video.url)
                .filter { SponsorBlock.action(settings.sponsorActions, it.category) != "off" }
            if (id == opened && _state.value?.video?.url == video.url) update { it.copy(segments = found) }
        }
    }

    private fun mediaItem(video: VideoItem, s: StreamChoice): MediaItem = MediaItem.Builder()
        .setMediaId(video.url)
        .setUri(s.videoUrl ?: s.combinedUrl)
        .setMimeType(if (s.isHls) MimeTypes.APPLICATION_M3U8 else null)
        .setSubtitleConfigurations(s.subtitles.map {
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(it.url))
                .setMimeType(MimeTypes.TEXT_VTT).setLanguage(it.language).setLabel(it.label).setId(it.url).build()
        })
        .setTag(s)
        .build()

    private fun player(): ExoPlayer = exo ?: ExoPlayer.Builder(app)
        .setMediaSourceFactory(StreamSourceFactory(app, ChunkedDataSource.Factory(OkHttpDataSource.Factory(TvApp.http))))
        .setLoadControl(
            DefaultLoadControl.Builder()
                // Starts with little, for a quick start; after a hiccup it waits for more.
                .setBufferDurationsMs(15_000, 40_000, 800, 3_000)
                // A hard limit, so a long buffer of a sharp picture can't fill a 1 GB box.
                .setTargetBufferBytes(24 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
        )
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            /* handleAudioFocus = */ true,
        )
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        .build()
        .also { p ->
            exo = p
            p.addListener(listener)
            surface?.let(p::setVideoSurfaceView)
            startTicker()
        }

    // ---------- What the player reports ----------

    private fun isCurrent(p: Player): Boolean =
        loaded && p === exo && p.currentMediaItem?.mediaId == _state.value?.video?.url

    private fun firstPlaying() {
        val s = _state.value ?: return
        if (s.started) return
        val elapsed = now() - openedAt
        LibraryStore.addToHistory(s.video)
        update { it.copy(started = true) }
        Log.i(TAG, "Opened ${s.video.url} to first playing in ${elapsed}ms")
    }

    private fun waitingForPicture(p: Player): Boolean =
        p.playWhenReady && p.playbackState == Player.STATE_BUFFERING && p.playerError == null &&
            p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE

    private fun videoHeights(p: Player): List<Int> =
        p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { group ->
            (0 until group.length).mapNotNull { i ->
                group.getTrackFormat(i).height.takeIf { it in 1..1080 && group.isTrackSupported(i) }
            }
        }.distinct().sortedDescending()

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val p = exo ?: return
            if (isPlaying && isCurrent(p)) firstPlaying()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (!isCurrent(player) || _state.value?.error != null) return
            if (player.isPlaying) firstPlaying()

            val groups = textGroups(player)
            val tracksChanged = events.contains(Player.EVENT_TRACKS_CHANGED)
            val heights = if (adaptive && tracksChanged) videoHeights(player) else null
            update {
                it.copy(
                    playing = player.isPlaying,
                    buffering = player.playbackState == Player.STATE_BUFFERING && player.playerError == null,
                    heights = heights ?: it.heights,
                    captions = groups.map { g -> g.getTrackFormat(0).run { label ?: language ?: "Captions" } },
                    captionIndex = groups.indexOfFirst { g -> g.isSelected }.takeIf { i -> i >= 0 },
                )
            }

            if (tracksChanged) turnOnUsualCaptions(groups)
            if (!player.isPlaying && events.contains(Player.EVENT_IS_PLAYING_CHANGED)) savePosition(force = true)

            val thirdStall = health.changed(now(), player.isPlaying, waitingForPicture(player))
            if (thirdStall) useSmallerPicture()
        }

        override fun onVideoSizeChanged(size: VideoSize) {
            if (!loaded || size.width <= 0 || size.height <= 0) return
            val aspect = size.width * size.pixelWidthHeightRatio / size.height
            update { it.copy(aspect = aspect, height = if (adaptive) size.height else it.height) }
        }

        override fun onCues(group: CueGroup) {
            if (loaded) _caption.value = cleanCaptionLines(group.cues.mapNotNull { it.text?.toString() })
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState != Player.STATE_ENDED) return
            val p = exo ?: return
            if (!isCurrent(p)) return
            val s = _state.value ?: return
            val d = durationMs()
            if (s.started && !s.video.isLive && d > 0) LibraryStore.savePosition(s.video.url, d, d, force = true)
            val next = upNext()
            if (next != null) open(next) else update { it.copy(ended = true) }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (loaded) recover(error)
        }
    }

    private fun useSmallerPicture() {
        val s = _state.value ?: return
        if (qualityChosen || s.error != null) return
        val height = lowerHeight(s.height, s.heights) ?: return
        quality = height
        slowHeight = height
        slowUntil = now() + 10 * 60_000L
        _notices.tryEmit("Slow internet. Now in ${height}p")
        reload(s.video)
    }

    private fun freshLinks(video: VideoItem) {
        refetched++
        (Platform.videos as? TvRepo)?.invalidate(video.url)
        reload(video)
    }

    private fun recover(error: PlaybackException) {
        val s = _state.value ?: return
        val http = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        when {
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && behind < 5 -> exo?.run {
                behind++
                health.loading()
                lastPosition = 0
                seekToDefaultPosition()
                prepare()
            }
            // Links stop working after a few hours, or halfway: fetch fresh ones and carry on.
            http?.responseCode == 403 && refetched < 2 -> freshLinks(s.video)
            // The internet is there but dropped this one. (Without internet, MainActivity tries again when it's back.)
            http == null && refetched < 2 && Problems.isNetwork(error) && TvApp.isOnline(app) -> freshLinks(s.video)
            error.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> {
                if (!simpler && s.height > 480) {
                    simpler = true
                    quality = 480
                    reload(s.video)
                } else {
                    Log.e(TAG, "This TV can't decode ${s.video.url}", error)
                    showError(Problems.CANT_PLAY)
                }
            }
            else -> fail(error)
        }
    }

    private fun fail(e: Throwable) {
        Log.e(TAG, "Couldn't play ${_state.value?.video?.url}", e)
        showError(Problems.explain(e, TvApp.isOnline(app)))
    }

    private fun showError(reason: String) {
        health.loading()
        loaded = false
        exo?.stop()
        update { it.copy(error = reason, buffering = false, playing = false) }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            var ticks = 0
            while (isActive) {
                delay(400)
                val p = exo ?: continue
                val s = _state.value ?: continue
                if (!isCurrent(p) || s.error != null) continue

                val at = now()
                if (waitingForPicture(p)) {
                    if (health.stuck(at, p.currentPosition, p.bufferedPosition)) {
                        if (refetched < 2) {
                            freshLinks(s.video)
                        } else {
                            resumeSpot()
                            savePosition(force = true)
                            showError(if (TvApp.isOnline(app)) Problems.SLOW else Problems.OFFLINE)
                        }
                    }
                    continue
                }

                if (!p.isPlaying) {
                    health.changed(at, playing = false, buffering = false)
                    continue
                }

                health.changed(at, playing = true, buffering = false)
                if (health.good(at)) { refetched = 0; behind = 0 }
                lastPosition = p.currentPosition.coerceAtLeast(0)
                positionKnown = true
                if (++ticks % 5 == 0) savePosition()

                if (!prefetched && !s.video.isLive && p.duration > 0 && p.duration - lastPosition in 1L until 40_000L) {
                    if (s.upNext.isNotEmpty() || PlayQueue.nextAfter(s.video.url) != null) {
                        val next = upNext()
                        if (next != null) {
                            prefetched = true
                            Platform.videos.prefetch(next.url)
                        }
                    }
                }
                watchSponsors(p)
            }
        }
    }

    private fun watchSponsors(p: ExoPlayer) {
        val s = _state.value ?: return
        val pos = p.currentPosition
        val choices = LibraryStore.settings.value.sponsorActions
        val inside = s.segments.firstOrNull { !it.isHighlight && pos >= it.startMs && pos < it.endMs - 500 }
        // The best part of the video: offer a jump to it near the start.
        val highlight = s.segments.firstOrNull { it.isHighlight && pos < 20_000 && pos < it.startMs - 2_000 }
        if (inside != null && SponsorBlock.action(choices, inside.category) == "skip") {
            health.loading()
            lastPosition = inside.endMs
            p.seekTo(inside.endMs)
            _notices.tryEmit("Skipped ${(SponsorBlock.NAMES[inside.category] ?: inside.category).lowercase()}")
            return
        }
        val prompt = inside ?: highlight
        if (s.prompt != prompt) update { it.copy(prompt = prompt) }
    }

    private fun savePosition(force: Boolean = false) {
        val s = _state.value ?: return
        val p = exo ?: return
        if (!s.started || !isCurrent(p) || p.duration <= 0 || s.video.isLive) return
        if (p.playbackState != Player.STATE_IDLE) lastPosition = p.currentPosition.coerceAtLeast(0)
        LibraryStore.savePosition(s.video.url, lastPosition, p.duration, force)
    }

    private inline fun update(change: (PlayState) -> PlayState) {
        val old = _state.value ?: return
        _state.value = change(old)
    }

    // ---------- Buttons ----------

    override fun toggle() {
        val s = _state.value ?: return
        if (s.error != null) return retry()
        if (!s.started && wantsPlay()) return // a second press on the card that opened it isn't a wish to pause
        if (!loaded) {
            playOnLoad = !playOnLoad
            return
        }
        val p = exo ?: return
        when {
            p.playbackState == Player.STATE_ENDED -> {
                health.loading()
                lastPosition = 0
                update { it.copy(ended = false) }
                p.seekTo(0)
                p.play()
            }
            p.isPlaying || p.playWhenReady -> pause()
            else -> p.play()
        }
    }

    override fun pause() {
        playOnLoad = false
        health.loading()
        exo?.pause()
    }

    override fun seekTo(positionMs: Long) {
        val p = exo ?: return
        if (!loaded) return
        val end = p.duration.takeIf { it > 0 } ?: return
        lastPosition = positionMs.coerceIn(0, end)
        positionKnown = true
        health.loading()
        update { it.copy(ended = false) }
        p.seekTo(lastPosition)
    }

    override fun positionMs() = if (loaded) exo?.currentPosition?.coerceAtLeast(0) ?: lastPosition else lastPosition
    override fun durationMs() = exo?.duration?.takeIf { it > 0 } ?: 0
    override fun bufferedMs() = exo?.bufferedPosition ?: 0

    private fun upNext(): VideoItem? {
        val s = _state.value ?: return null
        val queued = PlayQueue.nextAfter(s.video.url)
        if (queued != null && queued.url != s.video.url) return queued
        if (s.upNext.isEmpty()) return null
        return nextVideo(s.video.url, null, s.upNext, currentTasteProfile().excluded, trail)
    }

    override fun next() { upNext()?.let { open(it) } }

    override fun previous() {
        // Like a remote on any player: first back to the start, then to the video before.
        if (positionMs() > 5_000 || trail.isEmpty()) return seekTo(0)
        open(trail.removeLast(), remember = false)
    }

    override fun retry() {
        val s = _state.value ?: return
        (Platform.videos as? TvRepo)?.invalidate(s.video.url)
        refetched = 0
        load(s.video, startAt = resumeSpot(), playNow = true)
    }

    override fun setQuality(height: Int) {
        val s = _state.value ?: return
        quality = height
        qualityChosen = true
        reload(s.video)
    }

    override fun setSpeed(speed: Float) {
        this.speed = speed
        exo?.setPlaybackSpeed(speed)
        update { it.copy(speed = speed) }
    }

    // ---------- Captions ----------

    private fun textGroups(p: Player) = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }

    private fun turnOnUsualCaptions(groups: List<androidx.media3.common.Tracks.Group>) {
        val language = captionLanguage ?: return
        if (groups.isEmpty() || groups.any { it.isSelected }) return
        TvStreams.preferredCaption(groups.map { it.getTrackFormat(0).language }, language)?.let(::showCaption)
    }

    override fun setCaption(index: Int?) {
        val p = exo ?: return
        captionLanguage = index?.let { textGroups(p).getOrNull(it)?.getTrackFormat(0)?.language }
        showCaption(index)
    }

    private fun showCaption(index: Int?) {
        val p = exo ?: return
        val group = index?.let { textGroups(p).getOrNull(it) }
        val choice = p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, group == null)
        if (group != null) choice.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
        else _caption.value = ""
        p.trackSelectionParameters = choice.build()
    }

    // ---------- Leaving and coming back ----------

    override fun close() {
        savePosition(force = true)
        opened++
        opening?.cancel()
        ahead?.cancel()
        sponsors?.cancel()
        growing?.cancel()
        PlayQueue.clear()
        trail.clear()
        _state.value = null
        _caption.value = ""
        release()
        surface = null // it holds on to the whole player screen
    }

    override fun suspend() {
        if (_state.value == null) return
        resumeSpot()
        savePosition(force = true)
        opening?.cancel()
        playOnLoad = false
        release()
        update { it.copy(playing = false, buffering = false) }
    }

    override fun resume() {
        val s = _state.value ?: return
        if (exo == null && s.error == null) load(s.video, startAt = resumeSpot(), playNow = false)
    }

    private fun release() {
        loaded = false
        health.loading()
        ticker?.cancel()
        exo?.release()
        exo = null
    }

    private companion object {
        const val TAG = "StreamoTv"
    }
}
