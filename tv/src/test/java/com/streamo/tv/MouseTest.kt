package com.streamo.tv

import com.streamo.app.data.LibraryStore
import com.streamo.app.data.SkipSegment
import com.streamo.tv.Tv.Companion.BACK
import com.streamo.tv.Tv.Companion.DOWN
import com.streamo.tv.Tv.Companion.OK
import com.streamo.tv.ui.WatchView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A wireless mouse, alone and taking turns with the remote. */
@RunWith(RobolectricTestRunner::class)
class MouseTest {
    private val tv = Tv()
    private val watch: WatchView get() = tv.app.watch!!

    @After fun close() { LibraryStore.clearSearches(); tv.close() }

    private fun atFirstCard() = tv.until("first card is highlighted") { tv.on.startsWith("music 1,") }
    private fun visible(name: String) = tv.find(name)?.isShown == true
    private fun watchFirst() { atFirstCard(); tv.press(OK); tv.player.calls.clear() }
    private fun results() {
        atFirstCard()
        tv.app.openResults("cats")
        tv.until("results open") { tv.on.startsWith("Channel one") }
    }

    @Test fun theSideMenuOpensUnderTheMouse() {
        atFirstCard()
        tv.point(0.02f, 0.5f)
        assertTrue("names show", tv.reads("Subscriptions"))
        tv.point(0.15f, 0.5f)
        assertTrue("also further into it", tv.reads("Subscriptions"))
        tv.point(0.6f, 0.5f)
        assertTrue("closed when the mouse is gone", !tv.reads("Subscriptions"))
        tv.point(0.15f, 0.5f)
        assertTrue("the first video isn't the side menu", !tv.reads("Subscriptions"))
        tv.click(tv.find("History")!!)
        assertTrue(tv.shows("No watch history"))
    }

    @Test fun aBackArrowIsThereForTheMouseOnly() {
        results()
        assertTrue("not with the remote", !visible("Back"))
        tv.point(0.6f, 0.6f)
        assertTrue("with a mouse", visible("Back"))
        tv.point(tv.find("Back")!!)
        assertTrue("also with the side menu open", visible("Back"))
        tv.click(tv.find("Back")!!)
        assertTrue("back on Home", tv.shows("Gaming") && !visible("Back"))
        tv.app.openResults("cats")
        tv.until("results open") { tv.shows("Channel one") }
        assertTrue(visible("Back"))
        tv.press(DOWN)
        assertTrue("gone once the remote is used", !visible("Back"))
    }

    @Test fun theWheelScrollsAndLoadsMore() {
        results()
        tv.point(0.6f, 0.6f, wheel = -1f)
        tv.pass(600)
        assertTrue("one click is one row: ${tv.on}", tv.on.startsWith("cats 2,"))
        repeat(3) { tv.point(0.6f, 0.6f, wheel = -1f); tv.pass(100) }
        tv.pass(600)
        tv.until("the next page is fetched") { "more cats" in tv.source.asked }
        assertEquals("once", 1, tv.source.asked.count { it == "more cats" })
    }

    @Test fun arrowsSlideARow() {
        atFirstCard()
        assertTrue(!visible("Further in this row"))
        tv.point(tv.focus!!)
        assertTrue("on the right only, at the start", visible("Further in this row") && !visible("Back in this row"))
        tv.click(tv.find("Further in this row")!!)
        tv.pass(800)
        assertTrue("nothing opened", tv.app.watch == null)
        assertTrue("other videos: ${tv.on}", tv.on.startsWith("music 4,"))
        tv.point(tv.focus!!)
        assertTrue(visible("Back in this row"))
    }

    @Test fun aRightClickOffersMore() {
        atFirstCard()
        assertTrue(tv.focus!!.performContextClick())
        assertTrue(tv.app.menuOpen)
        assertEquals("Like", tv.on)
    }

    @Test fun theRemoteTakesOverAMenu() {
        atFirstCard()
        tv.hold(OK)
        tv.find("Home")!!.requestFocus() // where a mouse leaves the highlight
        tv.press(DOWN)
        assertEquals("first back into the menu", "Like", tv.on)
        tv.press(DOWN); assertEquals("Open channel Channel of music 1", "Open channel", tv.on.take(12))
        tv.find("Home")!!.requestFocus()
        tv.press(OK)
        assertTrue("OK doesn't reach what is behind it", tv.app.menuOpen && tv.on == "Like")
    }

    @Test fun movingTheMouseShowsTheControls() {
        watchFirst()
        tv.pass(1_000)
        tv.point(0.5f, 0.3f)
        assertTrue("a wobble doesn't", !watch.controlsShown)
        tv.point(0.505f, 0.3f)
        assertTrue(!watch.controlsShown)
        tv.point(0.6f, 0.35f)
        assertTrue("moving does", watch.controlsShown)
        assertTrue("with a way out", visible("Back"))
        tv.click(0.5f, 0.3f)
        assertTrue("a click hides them", !watch.controlsShown)
        tv.point(0.7f, 0.3f)
        assertTrue("and the hand that clicked doesn't bring them back", !watch.controlsShown)
        tv.pass(1_000)
        tv.point(0.5f, 0.3f); tv.point(0.6f, 0.3f)
        tv.click(tv.find("Back")!!)
        assertNull("leaves the video", tv.app.watch)
    }

    @Test fun upNextComesUpUnderTheMouse() {
        watchFirst()
        tv.click(0.5f, 0.3f)
        val row = tv.find("After 1, Channel of After 1")!!
        fun top() = IntArray(2).also(row::getLocationInWindow)[1]
        tv.pass(300)
        val before = top()
        tv.point(0.5f, 0.97f)
        tv.pass(300)
        assertTrue("moves up from $before to ${top()}", top() < before - 100)
        tv.pass(WatchView.HIDE_AFTER_MS + 1_000)
        assertTrue("time to read it", watch.controlsShown)
        tv.point(0.5f, 0.2f)
        tv.pass(300)
        assertEquals("and down again", before, top())
    }

    @Test fun aDoubleClickSkips() {
        watchFirst()
        tv.click(0.9f, 0.3f); tv.click(0.9f, 0.3f)
        tv.pass(600)
        assertEquals("seek 70000", tv.player.calls.last())
        tv.pass(1_000)
        tv.click(0.1f, 0.3f); tv.click(0.1f, 0.3f)
        tv.pass(600)
        assertEquals("seek 60000", tv.player.calls.last())
    }

    @Test fun draggingIsNotAClick() {
        watchFirst()
        tv.drag(0.2f, 0.7f, 0.3f)
        assertTrue("on the picture", !watch.controlsShown)
        tv.click(0.5f, 0.3f)
        val bar = IntArray(2).also(tv.find("Position in the video")!!::getLocationInWindow)
        val y = (bar[1] + 10f) / tv.app.window.decorView.height
        tv.drag(0.3f, 0.6f, y, taken = true)
        tv.pass(1_000)
        assertTrue("a drag that was broken off doesn't jump: ${tv.player.calls}", tv.player.calls.none { it.startsWith("seek") })
        tv.drag(0.3f, 0.5f, y)
        assertTrue("a finished one does", tv.player.calls.last().startsWith("seek"))
    }

    @Test fun aSkipButtonDoesntDisturbAnOpenMenu() {
        watchFirst()
        tv.press(android.view.KeyEvent.KEYCODE_CAPTIONS)
        assertEquals("Off", tv.on)
        tv.player.state.value = tv.player.state.value!!.copy(prompt = SkipSegment(50_000, 90_000, "sponsor"))
        tv.settle()
        assertEquals("still in the menu", "Off", tv.on)
        tv.press(BACK)
        assertTrue("then it's one press of OK: ${tv.on}", tv.on.startsWith("Skip"))
        assertNotNull(tv.app.watch)
    }
}
