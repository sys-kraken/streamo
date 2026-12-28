package com.streamo.tv

import com.streamo.app.data.ChannelRef
import com.streamo.tv.Tv.Companion.DOWN
import com.streamo.tv.Tv.Companion.OK
import com.streamo.tv.Tv.Companion.RIGHT
import com.streamo.tv.Tv.Companion.UP
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Every load ends in a list, a message or "Try again". Apart from OfflineTest because lists are kept between tests. */
@RunWith(RobolectricTestRunner::class)
class LoadingTest {
    @Test fun anEmptyListSaysSoInsteadOfLoadingForever() {
        val tv = Tv(FakeSource().apply { emptyLists = setOf("trending_gaming") })
        tv.until("first list") { tv.on.startsWith("music 1,") }
        tv.press(UP, RIGHT, RIGHT, OK)
        tv.until("says there is nothing") { tv.shows("Nothing here yet") }
        tv.press(RIGHT, OK, DOWN)
        tv.until("another list still opens") { tv.on.startsWith("shows 1,") }
        tv.close()
    }

    @Test fun nothingLoadsForever() {
        val tv = Tv(FakeSource().apply { stuck = true })
        tv.until("first list") { tv.on.startsWith("music 1,") }
        tv.app.openChannel(ChannelRef("https://www.youtube.com/channel/slow", "Slow", null))
        tv.pass(41_000)
        tv.until("offers to try again") { tv.on == "Try again" && tv.shows(Problems.SLOW) }
        tv.source.stuck = false
        tv.press(OK)
        tv.until("opens") { tv.on.startsWith("Upload 1,") }
        tv.close()
    }
}
