package com.streamo.tv

import com.streamo.app.data.ChannelRef
import com.streamo.app.data.LibraryStore
import com.streamo.tv.Tv.Companion.BACK
import com.streamo.tv.Tv.Companion.DOWN
import com.streamo.tv.Tv.Companion.LEFT
import com.streamo.tv.Tv.Companion.OK
import com.streamo.tv.Tv.Companion.RIGHT
import com.streamo.tv.Tv.Companion.UP
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

/** Finding things with nothing but arrows, OK and Back. */
@RunWith(RobolectricTestRunner::class)
class BrowseTest {
    private val tv = Tv()

    @After fun close() = tv.close()

    private fun atFirstCard() = tv.until("first card is highlighted") { tv.on.startsWith("music 1,") }

    /** From the first card to a place in the side bar, counted from Home. */
    private fun openPlace(steps: Int) {
        atFirstCard()
        tv.press(LEFT)
        assertEquals("Home", tv.on)
        tv.press(if (steps < 0) UP else DOWN, times = kotlin.math.abs(steps))
        tv.press(OK)
    }

    /** From the first card on Home to the first card of a chip's own list. */
    private fun openChip(name: String, first: String) {
        atFirstCard()
        tv.press(UP); assertEquals("All", tv.on)
        repeat(4) { if (tv.on != name) tv.press(RIGHT) }
        assertEquals(name, tv.on)
        tv.press(DOWN)
        tv.until("the $name list opens") { tv.on.startsWith("$first,") }
    }

    @Test fun rowsSlideAndRememberTheirPlace() {
        atFirstCard()
        tv.press(RIGHT, times = 4); assertTrue(tv.on, tv.on.startsWith("music 5,"))
        tv.press(DOWN)
        tv.until("the next row has loaded") { tv.on.startsWith("aming 1,") }
        tv.press(RIGHT); assertTrue(tv.on, tv.on.startsWith("aming 2,"))
        tv.press(UP); assertTrue("back where it was in the first row: ${tv.on}", tv.on.startsWith("music 5,"))
        tv.press(DOWN); assertTrue("and in the second: ${tv.on}", tv.on.startsWith("aming 2,"))
        tv.press(RIGHT, times = 30); assertTrue("stops at the last: ${tv.on}", tv.on.startsWith("aming 15,"))
        tv.press(DOWN, times = 5)
        tv.until("the last row has loaded") { tv.on.startsWith("live 1,") }
        assertEquals("each list is asked for once", 1, tv.source.asked.count { it == "list live" })
    }

    @Test fun newRowsDontMoveTheRemote() {
        atFirstCard()
        tv.press(DOWN)
        tv.until("Gaming row") { tv.on.startsWith("aming 1,") }
        tv.press(RIGHT, OK)
        val seen = video("aming 2")
        LibraryStore.addToHistory(seen)
        LibraryStore.savePosition(seen.url, 120_000, 300_000, force = true)
        tv.press(BACK)
        tv.until("recommendations are added") { "for you" in tv.source.asked }
        tv.settle()
        assertTrue("still on the video that was opened: ${tv.on}", tv.on.startsWith("aming 2,"))
        tv.press(UP, UP, UP, UP)
        while (tv.on != "All") { assertTrue(tv.on, tv.focus?.isShown == true); tv.press(UP) }
        tv.press(DOWN)
        assertTrue("Continue watching is the first row: ${tv.on}", tv.shows("Continue watching") && tv.on.startsWith("aming 2,"))
    }

    @Test fun aListMovesOneCardAtATimeAndStopsAtTheEdges() {
        openChip("Gaming", "aming 1")
        tv.press(RIGHT, RIGHT); assertTrue(tv.on, tv.on.startsWith("aming 3,"))
        tv.press(RIGHT); assertTrue("stays in the last column: ${tv.on}", tv.on.startsWith("aming 3,"))
        tv.press(DOWN); assertTrue(tv.on, tv.on.startsWith("aming 6,"))
        tv.press(LEFT, LEFT); assertTrue(tv.on, tv.on.startsWith("aming 4,"))
        tv.press(LEFT); assertEquals("Home", tv.on)
        tv.press(RIGHT); assertTrue("back to the same card: ${tv.on}", tv.on.startsWith("aming 4,"))
        tv.press(UP, UP); assertEquals("Gaming", tv.on)
    }

    @Test fun theMenuOpensOnlyWhileTheRemoteIsInIt() {
        atFirstCard()
        assertTrue("only icons", !tv.reads("Subscriptions"))
        tv.press(LEFT)
        assertEquals("Home", tv.on)
        assertTrue("names", tv.reads("Subscriptions"))
        tv.press(RIGHT)
        assertTrue("closed again", !tv.reads("Subscriptions"))
        tv.press(LEFT, DOWN, DOWN, RIGHT)
        assertTrue("Right opens the place the remote is on", tv.shows("No watch history"))
        assertEquals("an empty screen has a way out", "Go to Home", tv.on)
        tv.press(OK)
        atFirstCard()
    }

    @Test fun openingAVideoAndComingBackKeepsThePlace() {
        atFirstCard()
        tv.press(RIGHT, RIGHT, OK)
        assertEquals("play music 3", tv.player.calls.last { it.startsWith("play") })
        assertNotNull(tv.app.watch)
        tv.press(BACK)
        assertEquals(null, tv.app.watch)
        assertTrue(tv.on, tv.on.startsWith("music 3,"))
        tv.press(OK)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofHours(3))
        tv.press(BACK)
        assertTrue("also after a long film: ${tv.on}", tv.on.startsWith("music 3,"))
    }

    @Test fun searchTypesSuggestsAndOpensResults() {
        openPlace(-1)
        assertEquals("a", tv.on)
        tv.press(RIGHT, OK, RIGHT, OK) // b, c
        tv.pass(500)
        tv.until("suggestions were asked for once") { tv.source.asked.count { it.startsWith("suggest") } == 1 }
        tv.settle()
        tv.press(RIGHT, RIGHT, RIGHT, RIGHT)
        assertEquals("bc live", tv.on.trim())
        tv.press(DOWN, OK)
        tv.until("results open") { tv.on.startsWith("Channel one") }
        assertEquals("bc songs", LibraryStore.searches.value.first())
        tv.press(UP); assertEquals("All", tv.on)
        tv.press(RIGHT, OK, DOWN)
        assertTrue("only videos: ${tv.on}", tv.on.startsWith("bc songs 1,"))
        tv.press(BACK)
        assertNotNull("back in search with something highlighted", tv.focus)
        LibraryStore.clearSearches()
    }

    @Test fun moreResultsLoadNearTheEnd() {
        openPlace(-1)
        tv.press(OK, OK) // aa
        tv.press(DOWN, times = 6)
        tv.press(RIGHT, RIGHT, OK)
        tv.until("results open") { tv.on.startsWith("Channel one") }
        tv.press(DOWN, times = 3)
        tv.until("the next page is fetched once") { tv.source.asked.count { it == "more aa" } == 1 }
        tv.press(DOWN, times = 4)
        assertTrue("reaches the new results: ${tv.on}", Regex("aa (1[1-9]|20),.*").matches(tv.on))
        LibraryStore.clearSearches()
    }

    @Test fun subscribingFillsSubscriptions() {
        openPlace(1)
        assertNotNull(tv.focus)
        LibraryStore.toggleSubscription(ChannelRef("https://www.youtube.com/channel/one", "Channel one", null))
        tv.press(LEFT, OK)
        tv.until("new videos show") { tv.on.startsWith("New 1,") }
        tv.press(UP); assertEquals("Channel one", tv.on)
        tv.press(OK)
        tv.until("the channel opens") { tv.on.startsWith("Upload 1,") }
        tv.press(UP); assertEquals("Subscribed", tv.on)
        tv.press(OK); assertEquals("Subscribe", tv.on)
        assertTrue(LibraryStore.subscriptions.value.isEmpty())
        tv.press(BACK)
        assertNotNull(tv.focus)
    }

    @Test fun holdingOkOffersMoreAndHidesAVideo() {
        atFirstCard()
        tv.hold(OK)
        assertTrue("menu is open", tv.app.menuOpen)
        assertTrue("the video didn't start", tv.player.calls.none { it.startsWith("play") })
        assertEquals("Like", tv.on)
        tv.press(DOWN, DOWN); assertEquals("Not interested", tv.on)
        tv.press(OK)
        assertTrue(!tv.app.menuOpen)
        assertTrue("the next video took its place: ${tv.on}", tv.on.startsWith("music 2,"))
        LibraryStore.clearHidden()
    }

    @Test fun settingsChangeAndAreRemembered() {
        openPlace(4)
        assertTrue(tv.on, tv.on.startsWith("Video quality"))
        assertEquals("starts at what the box handles well", 720, LibraryStore.settings.value.maxHeight)
        tv.press(OK); assertEquals("the current choice is highlighted", "720p", tv.on)
        tv.press(DOWN, OK)
        assertEquals(480, LibraryStore.settings.value.maxHeight)
        assertEquals("Video quality 480p", tv.on)
        LibraryStore.updateSettings { it.copy(maxHeight = 720) }
    }

    @Test fun backOpensTheMenuThenAsksBeforeClosing() {
        atFirstCard()
        tv.press(RIGHT, BACK)
        assertEquals("Home", tv.on)
        tv.press(RIGHT); assertTrue("back to the same card: ${tv.on}", tv.on.startsWith("music 2,"))
        tv.press(BACK, BACK)
        assertTrue("asks first", tv.shows("Close Streamo?") && !tv.app.isFinishing)
        tv.press(BACK); assertTrue("Back means no", !tv.app.menuOpen && !tv.app.isFinishing)
        assertEquals("Home", tv.on)
        tv.press(RIGHT, UP); assertEquals("All", tv.on)
        tv.press(RIGHT, BACK, BACK, BACK, RIGHT)
        assertEquals("the chip is remembered through all that", "Music", tv.on)
        tv.press(BACK, BACK, OK); assertTrue("then closes", tv.app.isFinishing)
    }

    /** Whatever is pressed, in any order, something visible is always highlighted. */
    @Test fun theHighlightIsNeverLost() {
        atFirstCard()
        val random = Random(7)
        val keys = listOf(UP, DOWN, DOWN, LEFT, LEFT, RIGHT, RIGHT, OK, OK, BACK)
        val trail = ArrayDeque<String>()
        repeat(400) {
            val key = keys.random(random)
            tv.press(key)
            if (tv.app.isFinishing) return
            trail.addLast("${android.view.KeyEvent.keyCodeToString(key).removePrefix("KEYCODE_")} -> ${tv.on}")
            if (trail.size > 12) trail.removeFirst()
            val focus = tv.focus
            assertTrue("lost after:\n${trail.joinToString("\n")}", focus != null && focus.isShown)
        }
    }
}
