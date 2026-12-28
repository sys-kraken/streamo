package com.streamo.tv

import com.streamo.tv.Tv.Companion.DOWN
import com.streamo.tv.Tv.Companion.OK
import com.streamo.tv.Tv.Companion.RIGHT
import com.streamo.tv.Tv.Companion.UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** YouTube never answers for one list. Apart from LoadingTest because lists are kept between tests. */
@RunWith(RobolectricTestRunner::class)
class StuckTest {
    @Test fun aRowThatNeverLoadsGoesAway() {
        val tv = Tv(FakeSource().apply { stuckLists = setOf("trending_movies_and_shows") })
        tv.until("first list") { tv.on.startsWith("music 1,") }
        tv.press(DOWN, DOWN)
        assertEquals("Loading", tv.on)
        tv.pass(41_000)
        tv.until("the next row takes its place") { tv.on.startsWith("live 1,") }
        tv.press(UP)
        assertTrue(tv.on, tv.focus?.isShown == true)
        // Its chip: pressing OK again and again asks once, and Try again really asks again.
        while (tv.on != "All") tv.press(UP)
        tv.press(RIGHT, times = 3)
        val before = tv.source.asked.count { it == "list trending_movies_and_shows" }
        tv.press(OK, times = 5)
        assertEquals("only the first press", before, tv.source.asked.count { it == "list trending_movies_and_shows" })
        tv.pass(41_000)
        tv.source.stuckLists = emptySet()
        tv.press(DOWN)
        tv.until("offers to try again") { tv.on == "Try again" }
        tv.press(OK)
        tv.until("opens") { tv.on.startsWith("shows 1,") }
        tv.close()
    }
}
