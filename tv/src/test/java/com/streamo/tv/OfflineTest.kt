package com.streamo.tv

import com.streamo.tv.Tv.Companion.LEFT
import com.streamo.tv.Tv.Companion.OK
import com.streamo.tv.Tv.Companion.RIGHT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.UnknownHostException
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class OfflineTest {
    @Test fun noInternetSaysSoAndTryAgainWorks() {
        val tv = Tv(FakeSource().apply { broken = true })
        tv.pass(1_000)
        tv.until("Try again is highlighted") { tv.on == "Try again" }
        tv.press(LEFT, RIGHT)
        assertEquals("still reachable", "Try again", tv.on)
        tv.source.broken = false
        tv.press(OK)
        tv.until("the list opens") { tv.on.startsWith("music 1,") }
        tv.close()
    }

    @Test fun errorsAreExplained() {
        val now = Instant.parse("2026-12-28T00:00:00Z").toEpochMilli()
        assertEquals(Problems.OFFLINE, Problems.explain(UnknownHostException(), online = true, now = now))
        assertEquals(Problems.OFFLINE, Problems.explain(RuntimeException("x"), online = false, now = now))
        assertEquals(Problems.OFFLINE, Problems.explain(RuntimeException(java.net.ConnectException()), online = true, now = now))
        assertEquals(Problems.CANT_PLAY, Problems.explain(IllegalStateException("No picture this TV can play"), online = true, now = now))
        // Boxes without a battery clock start in 2020 or earlier
        assertEquals(Problems.WRONG_CLOCK, Problems.explain(RuntimeException(), online = true, now = Instant.parse("2020-01-01T00:00:00Z").toEpochMilli()))
        assertTrue(Problems.explain(RuntimeException(), online = true, now = now).isNotBlank())
    }
}
