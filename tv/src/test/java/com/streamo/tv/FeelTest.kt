package com.streamo.tv

import android.view.KeyEvent
import com.streamo.app.data.ChannelRef
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.SearchResult
import com.streamo.app.player.PlayQueue
import com.streamo.tv.Tv.Companion.BACK
import com.streamo.tv.Tv.Companion.DOWN
import com.streamo.tv.Tv.Companion.LEFT
import com.streamo.tv.Tv.Companion.OK
import com.streamo.tv.Tv.Companion.RIGHT
import com.streamo.tv.Tv.Companion.UP
import com.streamo.tv.ui.WatchView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The small things people expect from a video app: going back to where you were, no repeats, no dead ends. */
@RunWith(RobolectricTestRunner::class)
class FeelTest {
    private var tv = Tv()
    private val watch: WatchView get() = tv.app.watch!!

    @After fun close() { LibraryStore.clearSearches(); LibraryStore.clearHidden(); PlayQueue.clear(); tv.close() }

    private fun atFirstCard() = tv.until("first card is highlighted") { tv.on.startsWith("music 1,") }
    private fun watchFirst() { atFirstCard(); tv.press(OK); tv.player.calls.clear() }

    private fun openSearch() { atFirstCard(); tv.press(LEFT, UP, OK); assertEquals("a", tv.on) }

    @Test fun backFromAChannelReturnsToTheVideo() {
        watchFirst()
        tv.press(DOWN, LEFT, LEFT)
        assertEquals("Channel of music 1", tv.on)
        tv.press(OK)
        tv.until("the channel opens") { tv.on.startsWith("Upload 1,") }
        assertEquals(null, tv.app.watch)
        tv.press(BACK)
        assertNotNull("the video is back", tv.app.watch)
        assertEquals("where it was", "play music 1 at 60000", tv.player.calls.last())
        tv.press(BACK)
        assertTrue("then the list it came from: ${tv.on}", tv.on.startsWith("music 1,"))
    }

    @Test fun restingOnAVideoLooksItUpAlready() {
        atFirstCard()
        tv.source.prefetched.clear()
        tv.press(RIGHT, RIGHT, RIGHT)
        assertTrue("not while passing by", tv.source.prefetched.isEmpty())
        tv.pass(2_000)
        assertEquals("the one it rests on", listOf(video("music 4").url), tv.source.prefetched)
        repeat(6) { tv.press(if (it % 2 == 0) LEFT else RIGHT); tv.pass(1_500) }
        assertEquals("and each only once", listOf(video("music 4").url, video("music 3").url), tv.source.prefetched)
    }

    @Test fun aChannelHasMoreThanOnePage() {
        atFirstCard()
        tv.app.openChannel(ChannelRef("https://www.youtube.com/channel/one", "Channel one", null))
        tv.until("the channel opens") { tv.on.startsWith("Upload 1,") }
        tv.press(DOWN, DOWN)
        tv.until("the next page is fetched") { "more of channel" in tv.source.asked }
        tv.settle()
        tv.press(DOWN, DOWN, DOWN)
        assertTrue("reaches it: ${tv.on}", Regex("Upload 1\\d,.*").matches(tv.on))
    }

    @Test fun subscribingElsewhereShowsOnTheChannel() {
        val one = ChannelRef("https://www.youtube.com/channel/one", "Channel one", null)
        atFirstCard()
        tv.app.openChannel(one)
        tv.until("the channel opens") { tv.on.startsWith("Upload 1,") }
        tv.app.openChannel(ChannelRef("https://www.youtube.com/channel/two", "Channel two", null))
        tv.settle()
        LibraryStore.toggleSubscription(one)
        tv.press(BACK)
        assertTrue(tv.shows("Subscribed"))
        LibraryStore.toggleSubscription(one)
    }

    @Test fun aFilterLooksFurtherThanTheFirstPage() {
        tv.source.pageTwo = { listOf(SearchResult.Channel(ChannelRef("https://www.youtube.com/channel/late", "Late channel", null), 10)) }
        atFirstCard()
        tv.app.openResults("cats")
        tv.until("results open") { tv.on.startsWith("Channel one") }
        tv.press(UP, RIGHT, RIGHT, OK)
        tv.until("the second page was searched too") { tv.shows("Late channel") }
    }

    @Test fun aPageThatDoesntComeSaysSo() {
        atFirstCard()
        tv.app.openResults("cats")
        tv.until("results open") { tv.on.startsWith("Channel one") }
        tv.source.broken = true
        tv.press(DOWN, times = 3)
        tv.until("it says so") { tv.reads("Couldn't load more. Keep going down to try again") }
        assertTrue("the results stay: ${tv.on}", tv.on.startsWith("cats"))
        tv.source.broken = false
        tv.pass(5_000)
        tv.press(UP, DOWN)
        tv.until("and it comes after all") { tv.source.asked.count { it == "more cats" } >= 2 }
        tv.settle()
        tv.press(DOWN, DOWN, DOWN)
        assertTrue("reaches it: ${tv.on}", Regex("cats (1[1-9]|20),.*").matches(tv.on))
    }

    @Test fun aFilterDoesntHangAfterAFailedPage() {
        tv.source.pageTwo = { listOf(SearchResult.Playlist(com.streamo.app.data.PlaylistRef("https://www.youtube.com/playlist?list=late", "Late playlist", "Someone", 3, null))) }
        atFirstCard()
        tv.app.openResults("cats")
        tv.until("results open") { tv.on.startsWith("Channel one") }
        tv.source.broken = true
        tv.press(DOWN, times = 3)
        tv.until("the next page fails") { tv.reads("Couldn't load more. Keep going down to try again") }
        tv.source.broken = false
        tv.click(tv.find("Playlists")!!)
        tv.until("the filter looks on at once") { tv.shows("Late playlist") }
    }

    @Test fun aLongPlaylistKeepsPlaying() {
        tv.source.playlistPages = 4
        atFirstCard()
        tv.app.openPlaylist(com.streamo.app.data.PlaylistRef("https://www.youtube.com/playlist?list=long", "Long one", "Someone", 48, null))
        tv.until("the playlist opens") { tv.on.startsWith("Track 1,") }
        tv.press(UP); assertEquals("Play all", tv.on)
        tv.press(OK)
        assertEquals("queue Long one 0", tv.player.calls.first { it.startsWith("queue") })
        tv.until("all of it is in the queue") { PlayQueue.queue.value?.videos?.size == 48 }
        assertEquals("each page once", 3, tv.source.asked.count { it.startsWith("playlist page") })
        tv.press(BACK)
        assertEquals("back on the playlist", "Play all", tv.on)
    }

    @Test fun suggestionsStayWhileTypingAndEnterSearches() {
        openSearch()
        fun type(vararg keys: Int) = keys.forEach { tv.app.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, it)); tv.app.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, it)); tv.settle() }
        type(KeyEvent.KEYCODE_D, KeyEvent.KEYCODE_O)
        tv.pass(500)
        tv.until("suggestions come") { tv.shows("do live") }
        type(KeyEvent.KEYCODE_G)
        assertTrue("they stay until there are better ones", tv.shows("do live"))
        tv.pass(500)
        tv.until("better ones") { tv.shows("dog live") && !tv.shows("do live") }
        type(KeyEvent.KEYCODE_ENTER)
        tv.until("Enter on a keyboard searches") { "search dog" in tv.source.asked }
        tv.press(BACK, LEFT, RIGHT)
        tv.press(KeyEvent.KEYCODE_ENTER)
        assertEquals("Enter on a remote presses the letter", 1, tv.source.asked.count { it.startsWith("search") })
    }

    @Test fun oneRecentSearchCanBeRemoved() {
        LibraryStore.addSearch("dogs"); LibraryStore.addSearch("cats")
        openSearch()
        tv.press(RIGHT, times = 6)
        assertEquals("cats", tv.on.trim())
        tv.hold(OK)
        assertEquals("Remove from search history", tv.on)
        tv.press(OK)
        assertEquals(listOf("dogs"), LibraryStore.searches.value)
        assertEquals("the next one is highlighted", "dogs", tv.on.trim())
    }

    @Test fun backFromResultsIsOnTheSearchKey() {
        openSearch()
        tv.press(OK)
        tv.press(DOWN, times = 6)
        tv.press(RIGHT, RIGHT)
        assertEquals("Search", tv.on)
        tv.press(OK)
        tv.until("results open") { tv.on.startsWith("Channel one") }
        tv.press(BACK)
        assertEquals("not on Delete", "Search", tv.on)
    }

    @Test fun notInterestedWorksInContinueWatching() {
        val seen = video("Seen half")
        LibraryStore.addToHistory(seen)
        LibraryStore.savePosition(seen.url, 120_000, 300_000, force = true)
        tv.controller.pause().stop().destroy()
        tv = Tv(tv.source)
        tv.until("it's in the first row") { tv.on.startsWith("Seen half,") }
        tv.hold(OK)
        tv.press(DOWN, DOWN); assertEquals("Not interested", tv.on)
        tv.press(OK)
        assertTrue("gone", !tv.shows("Seen half"))
        assertNotNull(tv.focus)
    }

    @Test fun aLongLookAtAMenuKeepsTheControls() {
        watchFirst()
        tv.press(DOWN, RIGHT, RIGHT, OK) // quality
        assertTrue(tv.app.menuOpen)
        tv.pass(WatchView.HIDE_AFTER_MS + 2_000)
        tv.press(BACK)
        tv.pass(1_000)
        assertTrue("still there after closing it", watch.controlsShown)
    }

    @Test fun upNextStaysWhileReading() {
        watchFirst()
        tv.press(DOWN, DOWN)
        assertTrue(tv.on, tv.on.startsWith("After 1,"))
        tv.pass(WatchView.HIDE_AFTER_MS + 2_000)
        assertTrue(watch.controlsShown)
        tv.pass(WatchView.READ_MS)
        assertTrue("but not forever", !watch.controlsShown)
    }

    @Test fun captionsMakeRoomForTheControls() {
        watchFirst()
        tv.player.caption.value = "Hello there"
        tv.settle()
        assertTrue(tv.reads("Hello there"))
        tv.press(DOWN)
        assertTrue("above the controls", tv.reads("Hello there"))
        tv.press(DOWN)
        assertTrue("no room with all of Up next", !tv.reads("Hello there"))
    }

    @Test fun openingAVideoSaysWhichAndThatItIsSlow() {
        watchFirst()
        tv.player.state.value = tv.player.state.value!!.copy(started = false, playing = false, buffering = true)
        tv.settle()
        assertTrue(tv.reads("music 1") && !tv.shows("Still loading"))
        tv.pass(WatchView.SLOW_MS + 1_000)
        assertTrue(tv.shows("Still loading"))
        tv.player.state.value = tv.player.state.value!!.copy(started = true, playing = true, buffering = false)
        tv.settle()
        assertTrue(!tv.shows("Still loading") && !tv.reads("music 1"))
    }
}
