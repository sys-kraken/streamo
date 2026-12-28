package com.streamo.tv

import android.view.KeyEvent
import com.streamo.app.data.SkipSegment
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Watching with a remote. */
@RunWith(RobolectricTestRunner::class)
class WatchTest {
    private val tv = Tv()
    private val watch: WatchView get() = tv.app.watch!!

    @Before fun open() {
        tv.until("first card") { tv.on.startsWith("music 1,") }
        tv.press(OK)
        tv.player.calls.clear()
    }

    @After fun close() = tv.close()

    @Test fun okPausesAndShowsControls() {
        assertTrue(!watch.controlsShown)
        tv.press(OK)
        assertEquals(listOf("toggle"), tv.player.calls)
        assertTrue(watch.controlsShown)
        assertEquals("Play or pause", tv.on)
        tv.press(OK)
        assertEquals("plays again", listOf("toggle", "toggle"), tv.player.calls)
    }

    @Test fun controlsHideWhilePlayingButNotWhilePaused() {
        tv.press(DOWN)
        assertTrue(watch.controlsShown)
        tv.pass(WatchView.HIDE_AFTER_MS + 1_000)
        assertTrue("hidden while playing", !watch.controlsShown)
        tv.press(OK) // pause
        tv.pass(WatchView.HIDE_AFTER_MS + 1_000)
        assertTrue("stays while paused", watch.controlsShown)
    }

    @Test fun severalPressesMakeOneJump() {
        tv.press(RIGHT, RIGHT, RIGHT)
        tv.pass(600)
        assertEquals(listOf("seek 90000"), tv.player.calls)
        tv.press(LEFT)
        tv.pass(600)
        assertEquals("seek 80000", tv.player.calls.last())
    }

    @Test fun backHidesControlsThenLeaves() {
        tv.press(DOWN, BACK)
        assertNotNull("still watching", tv.app.watch)
        assertTrue(!watch.controlsShown)
        tv.press(BACK)
        assertNull(tv.app.watch)
        assertTrue("the player was closed", "close" in tv.player.calls)
        assertTrue(tv.on, tv.on.startsWith("music 1,"))
    }

    @Test fun captionsQualityAndSpeed() {
        tv.press(DOWN)
        assertEquals("Play or pause", tv.on)
        tv.press(RIGHT, RIGHT); assertEquals("Captions: Off", tv.on)
        tv.press(OK); assertEquals("Off", tv.on)
        tv.press(DOWN, OK)
        assertEquals("caption 0", tv.player.calls.last())
        assertEquals("Captions: English", tv.on)
        tv.press(RIGHT, OK); assertEquals("720p", tv.on)
        tv.press(DOWN, OK); assertEquals("quality 480", tv.player.calls.last())
        tv.press(RIGHT, OK); assertEquals("Normal", tv.on)
        tv.press(DOWN, OK); assertEquals("speed 1.25", tv.player.calls.last())
    }

    @Test fun upNextOpensAnotherVideo() {
        tv.press(DOWN, DOWN)
        assertTrue(tv.on, tv.on.startsWith("After 1,"))
        tv.press(RIGHT, OK)
        assertEquals("play After 2", tv.player.calls.last())
        assertTrue("something is highlighted", tv.focus?.isShown == true)
    }

    @Test fun aVideoThatCantPlayOffersTryAgain() {
        tv.player.state.value = tv.player.state.value!!.copy(playing = false, error = Problems.CANT_PLAY)
        tv.settle()
        assertTrue(watch.showingProblem)
        assertEquals("Try again", tv.on)
        tv.press(RIGHT); assertEquals("Go back", tv.on)
        tv.press(LEFT, OK)
        assertEquals("retry", tv.player.calls.last())
        assertTrue(!watch.showingProblem)
        tv.player.state.value = tv.player.state.value!!.copy(playing = false, error = Problems.OFFLINE)
        tv.settle()
        tv.press(BACK)
        assertNull("one Back is enough to leave", tv.app.watch)
    }

    @Test fun sponsorButtonIsReadyForOk() {
        val part = SkipSegment(50_000, 75_000, "intro")
        tv.player.state.value = tv.player.state.value!!.copy(segments = listOf(part), prompt = part)
        tv.settle()
        assertEquals("Skip intro", tv.on)
        tv.press(OK)
        assertEquals(listOf("seek 75000"), tv.player.calls)
        tv.player.state.value = tv.player.state.value!!.copy(prompt = null)
        tv.settle()
        assertTrue(tv.focus?.isShown == true)
    }

    @Test fun highlightLeavesOkForPause() {
        val best = SkipSegment(200_000, 200_000, "poi_highlight")
        tv.player.state.value = tv.player.state.value!!.copy(segments = listOf(best), prompt = best)
        tv.settle()
        assertTrue(tv.shows("Jump to highlight"))
        tv.press(OK)
        assertEquals(listOf("toggle"), tv.player.calls)
        tv.press(UP, UP)
        assertEquals("Jump to highlight", tv.on)
        tv.press(OK)
        assertEquals("seek 200000", tv.player.calls.last())
        tv.press(OK, OK) // whatever it is on now, then make sure it plays and the controls go away
        tv.player.state.value = tv.player.state.value!!.copy(playing = true)
        tv.pass(WatchView.HIDE_AFTER_MS + 1_000)
        assertTrue(!watch.controlsShown)
        tv.player.calls.clear()
        tv.press(OK)
        assertEquals("still pause once the controls have hidden", listOf("toggle"), tv.player.calls)
    }

    @Test fun anErrorClosesAnOpenMenu() {
        tv.press(DOWN, RIGHT, RIGHT, RIGHT, OK)
        assertTrue(tv.app.menuOpen)
        tv.player.state.value = tv.player.state.value!!.copy(playing = false, error = Problems.OFFLINE)
        tv.settle()
        assertTrue(!tv.app.menuOpen)
        assertEquals("Try again", tv.on)
        tv.press(RIGHT); assertEquals("the arrows work", "Go back", tv.on)
    }

    @Test fun aMouseCanDoItToo() {
        tv.click(0.5f, 0.3f)
        assertTrue("a click on the video shows the controls", watch.controlsShown)
        assertTrue("and doesn't pause it", tv.player.calls.isEmpty())
        tv.click(tv.find("Play or pause")!!)
        assertEquals(listOf("toggle"), tv.player.calls)
        tv.click(tv.find("Position in the video")!!)
        assertEquals("halfway", "seek 150000", tv.player.calls.last())
        assertTrue("still there", watch.controlsShown)
        tv.click(0.5f, 0.3f)
        assertTrue("another click hides them", !watch.controlsShown)
        tv.click(0.5f, 0.3f)
        tv.player.state.value = tv.player.state.value!!.copy(playing = true)
        tv.pass(WatchView.HIDE_AFTER_MS + 1_000)
        assertTrue("and they hide by themselves", !watch.controlsShown)
    }

    @Test fun aClickBesideAMenuOnlyClosesIt() {
        tv.click(0.5f, 0.3f)
        val pause = tv.find("Play or pause")!!
        tv.click(tv.find("Speed: Normal")!!)
        assertTrue("a click opens the menu", tv.app.menuOpen)
        tv.click(0.98f, 0.97f)
        assertTrue("an empty part of the menu does nothing", tv.app.menuOpen)
        tv.click(pause)
        assertTrue("a click beside it closes it", !tv.app.menuOpen)
        assertTrue("and doesn't press the button underneath", tv.player.calls.isEmpty())
        tv.click(pause)
        assertEquals("which works again now", listOf("toggle"), tv.player.calls)
    }

    @Test fun aVeryShortVideoCanBeSkipped() {
        tv.player.length = 600L
        tv.press(RIGHT, LEFT)
        tv.pass(600)
        assertTrue(tv.player.calls.isEmpty())
    }

    @Test fun nothingStartsPlayingBehindAnotherApp() {
        val network = org.robolectric.shadows.ShadowNetwork.newInstance(7)
        val manager = org.robolectric.Shadows.shadowOf(tv.app.getSystemService(android.net.ConnectivityManager::class.java))
        tv.player.state.value = tv.player.state.value!!.copy(playing = false, error = Problems.OFFLINE)
        tv.controller.pause().stop()
        manager.networkCallbacks.forEach { it.onAvailable(network) }
        tv.settle()
        assertTrue("retry" !in tv.player.calls)
        tv.controller.start().resume()
        manager.networkCallbacks.forEach { it.onAvailable(network) }
        tv.settle()
        assertTrue("in front of you it does try again", "retry" in tv.player.calls)
    }

    @Test fun mediaButtonsWork() {
        tv.press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT)
        assertEquals(listOf("toggle", "next"), tv.player.calls)
        tv.press(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        tv.pass(600)
        assertEquals("seek 70000", tv.player.calls.last())
        tv.press(UP, KeyEvent.KEYCODE_MEDIA_STOP)
        assertNull(tv.app.watch)
    }

    @Test fun leavingTheAppGivesThePlayerBack() {
        tv.controller.pause().stop()
        assertEquals("suspend", tv.player.calls.last())
        tv.controller.start().resume()
        assertEquals("resume", tv.player.calls.last())
    }
}
