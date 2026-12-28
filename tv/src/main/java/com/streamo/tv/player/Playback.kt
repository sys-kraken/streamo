package com.streamo.tv.player

import android.view.SurfaceView
import com.streamo.app.data.SkipSegment
import com.streamo.app.data.VideoItem
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** What the player screen needs to know about the video that is open. */
data class PlayState(
    val video: VideoItem,
    val playing: Boolean = false,
    val buffering: Boolean = true,
    /** False until the first moment actually plays; the thumbnail is shown until then. */
    val started: Boolean = false,
    /** It played to the end and nothing follows. */
    val ended: Boolean = false,
    val error: String? = null,
    val height: Int = 0,
    val heights: List<Int> = emptyList(),
    val speed: Float = 1f,
    val captions: List<String> = emptyList(),
    val captionIndex: Int? = null,
    /** What plays after this, the next one first. */
    val upNext: List<VideoItem> = emptyList(),
    val hasPrevious: Boolean = false,
    /** Parts SponsorBlock knows about, for the marks on the seek bar. */
    val segments: List<SkipSegment> = emptyList(),
    /** A part set to "ask" that is playing right now: offer a Skip button. */
    val prompt: SkipSegment? = null,
    /** Width divided by height of the picture. */
    val aspect: Float = 16f / 9f,
)

interface Playback {
    /** The open video, or null when nothing is open. */
    val state: StateFlow<PlayState?>
    val caption: StateFlow<String>
    /** Short messages, like "Skipped sponsor". */
    val notices: SharedFlow<String>

    fun attach(surface: SurfaceView)

    /** Opens a video. Any playlist in progress ends. */
    fun play(video: VideoItem, startAt: Long? = null)
    fun playQueue(title: String, videos: List<VideoItem>, index: Int, startAt: Long? = null)
    fun close()

    fun toggle()
    fun pause()
    fun seekTo(positionMs: Long)
    fun positionMs(): Long
    fun durationMs(): Long
    fun bufferedMs(): Long
    fun next()
    fun previous()
    /** Start again after an error, from the same spot. */
    fun retry()

    fun setQuality(height: Int)
    fun setSpeed(speed: Float)
    fun setCaption(index: Int?)

    /** The app is hidden: give the TV's video decoder and memory back. */
    fun suspend()
    /** The app is back: the same video, paused at the same spot. */
    fun resume()
}
