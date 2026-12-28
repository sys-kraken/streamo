package com.streamo.tv

import com.streamo.tv.Tv.Companion.DOWN
import com.streamo.tv.Tv.Companion.UP
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Home on a TV that has nothing to go on yet, when not all of YouTube's lists work. (Lists are kept while Streamo runs, hence one test.) */
@RunWith(RobolectricTestRunner::class)
class FirstStartTest {
    private val source = FakeSource().apply { brokenLists = setOf("trending_music"); everywhere = video("Everywhere") }
    private val tv = Tv(source)

    @After fun close() = tv.close()

    @Test fun startsWithTheListsThatWorkAndDoesntRepeatVideos() {
        tv.until("Gaming comes first when Music fails") { tv.on.startsWith("Everywhere,") }
        assertTrue(tv.shows("Gaming") && !tv.shows("Try again"))
        tv.press(DOWN)
        tv.until("the next row, without the video that was already in the first") { tv.on.startsWith("shows 1,") }
        source.brokenLists = emptySet()
        tv.app.runOnUiThread { tv.app.reconnected() }
        tv.settle()
        assertTrue("the remote stays where it was: ${tv.on}", tv.on.startsWith("shows 1,"))
        tv.press(UP, UP)
        tv.until("Music gets another chance once the internet is back") { tv.on.startsWith("Everywhere,") && tv.shows("Music") }
        assertTrue(source.asked.count { it == "list trending_music" } >= 2)
        assertEquals("Gaming is still asked for once", 1, source.asked.count { it == "list trending_gaming" })
    }
}
