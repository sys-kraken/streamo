package com.streamo.tv

import com.streamo.app.data.LibraryStore
import com.streamo.tv.Tv.Companion.DOWN
import com.streamo.tv.Tv.Companion.OK
import com.streamo.tv.Tv.Companion.RIGHT
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Opening Streamo on a TV that was used before. (Lists are kept while Streamo runs, hence one test on Home.) */
@RunWith(RobolectricTestRunner::class)
class OpeningTest {
    private fun halfSeen(name: String) = video(name).also {
        LibraryStore.addToHistory(it)
        LibraryStore.savePosition(it.url, 120_000, 300_000, force = true)
    }

    @Test fun whatYouWereWatchingDoesntWaitForYouTube() {
        LibraryStore.clearHistory(); LibraryStore.clearSearches()
        halfSeen("Second"); halfSeen("First")
        val gate = CompletableDeferred<Unit>()
        val tv = Tv(FakeSource().apply { broken = true; this.gate = gate })
        tv.until("it is there while the rest is still loading") { tv.on.startsWith("First,") }
        assertTrue(tv.shows("Continue watching") && tv.shows("Recommended"))
        assertTrue("asked for side by side", "list trending_music" in tv.source.asked)

        gate.complete(Unit)
        tv.until("no internet: says so instead") { tv.on == "Try again" && !tv.shows("Continue watching") }

        val second = CompletableDeferred<Unit>()
        tv.source.gate = second
        tv.source.broken = false
        tv.press(OK)
        tv.until("trying again shows it at once too") { tv.on.startsWith("First,") }
        LibraryStore.hideVideo(video("First").url); LibraryStore.hideVideo(video("Second").url)
        tv.app.runOnUiThread { tv.app.openResults("cats") }
        tv.settle(); tv.press(Tv.BACK)
        tv.until("nothing left to continue with: just loading") { !tv.shows("Continue watching") && !tv.shows("Recommended") }
        LibraryStore.clearHidden()
        tv.app.runOnUiThread { tv.app.openResults("cats") }
        tv.settle(); tv.press(Tv.BACK)
        tv.until("and back") { tv.on.startsWith("First,") }
        tv.press(RIGHT)
        second.complete(Unit)
        tv.until("the recommendations follow") { tv.shows("Picked") }
        assertTrue("the remote stays where it was: ${tv.on}", tv.on.startsWith("Second,"))
        tv.press(DOWN)
        assertTrue("and can go on to them: ${tv.on}", tv.on.startsWith("Picked"))
        assertTrue("kept for the next time Streamo opens", TvApp.picks.load()!!.any { it.title.startsWith("Picked") })
        tv.close()
    }

    @Test fun recommendationsAreKeptForAnHour() {
        LibraryStore.clearHistory(); LibraryStore.clearSearches()
        var now = 1_800_000_000_000L
        val file = File.createTempFile("picks", null).apply { delete() }
        fun picks() = Picks(file) { now }
        assertNull(picks().load())

        val one = video("One"); val two = video("Two")
        LibraryStore.addToHistory(one); LibraryStore.addToHistory(two)
        picks().run { save(begin(), listOf(video("Good\none")), mapOf(video("Good\none").url to "Because you watched One")) }
        now += 30 * 60_000
        LibraryStore.addToHistory(video("Three"))
        val again = picks()
        assertEquals(listOf("Good\none"), again.load()?.map { it.title })
        assertEquals("Because you watched One", again.reasons.values.single())
        assertEquals("as old as it is", 30 * 60_000L, again.ageMs())
        now += 30 * 60_000
        assertNull("too old", picks().load())
        now -= 90 * 60_000
        assertNull("the clock was wrong", picks().load())

        now += 90 * 60_000
        picks().run {
            val slow = begin()
            LibraryStore.removeFromHistory(one.url)
            save(slow, listOf(video("Good one")), emptyMap())
        }
        assertNull("One was removed from History while looking", picks().load())
        assertFalse(file.exists())

        val channel = com.streamo.app.data.ChannelRef("https://www.youtube.com/channel/a", "A", null)
        LibraryStore.toggleSubscription(channel)
        picks().run { save(begin(), listOf(video("New from A")), emptyMap()) }
        LibraryStore.toggleSubscription(channel)
        assertNull("no longer subscribed", picks().load())

        picks().run {
            val slow = begin()
            save(begin(), listOf(video("Newer")), emptyMap())
            save(slow, listOf(video("Older")), emptyMap())
            assertEquals("a late answer doesn't replace a newer one", "Newer", load()!!.single().title)
            save(begin(), emptyList(), emptyMap())
            assertNull(load())
        }
        LibraryStore.clearHistory()
    }
}
