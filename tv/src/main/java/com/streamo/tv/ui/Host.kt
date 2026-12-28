package com.streamo.tv.ui

import android.content.Context
import com.streamo.app.data.ChannelRef
import com.streamo.app.data.PlaylistRef
import com.streamo.app.data.VideoItem
import com.streamo.tv.player.Playback

/** One line in a side menu. */
class MenuItem(val label: String, val detail: String? = null, val checked: Boolean = false, val action: () -> Unit)

/** What the screens can ask the app for. */
interface Host {
    val context: Context
    val playback: Playback
    /** Width of the area right of the side menu, up to the edge of the screen, in pixels. */
    val contentWidth: Int
    /** A mouse was used last, not the remote. */
    val usingMouse: Boolean

    fun openVideo(video: VideoItem)
    fun openQueue(title: String, videos: List<VideoItem>, index: Int)
    fun openChannel(channel: ChannelRef)
    fun openPlaylist(playlist: PlaylistRef)
    fun openResults(query: String)

    fun focusRail()
    fun goHome()
    /** One screen back, as the Back button does. */
    fun goBack()
    fun showMenu(title: String, items: List<MenuItem>)
    fun notice(text: String)
    val menuOpen: Boolean
    fun closeMenu()
}
