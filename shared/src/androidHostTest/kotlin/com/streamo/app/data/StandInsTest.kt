package com.streamo.app.data

import kotlinx.coroutines.runBlocking
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What Home's tabs show when YouTube's own list is empty. Never goes online. */
class StandInsTest {
    private val asked = mutableListOf<String>()

    private fun video(name: String) = VideoItem("https://www.youtube.com/watch?v=$name", name, "", null, null, 100, 1, null)

    private fun explore(id: String, list: () -> List<VideoItem>) = runBlocking {
        StandIns.orSearch(id, { list() }) { words ->
            asked += words
            SearchPage(listOf(SearchResult.Channel(ChannelRef("c", "A channel", null), 1), SearchResult.Video(video("found")), SearchResult.Video(video("found"))), null)
        }.map { it.title }
    }

    @Test
    fun emptyListsAreFilledFromSearch() {
        assertEquals(listOf("found"), explore("trending_music") { emptyList() }, "videos only, no channels, each once")
        assertEquals(listOf("found"), explore("trending_movies_and_shows") { emptyList() })
        assertEquals(listOf("top songs this week", "new movie trailer"), asked)
    }

    @Test
    fun youTubesOwnListComesFirst() {
        assertEquals(listOf("own"), explore("trending_music") { listOf(video("own")) })
        assertTrue(explore("trending_gaming") { emptyList() }.isEmpty(), "only the lists that need it")
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aBrokenListIsReplacedButNoInternetStaysAnError() {
        assertEquals(listOf("found"), explore("trending_music") { throw IllegalStateException("YouTube answered 403.") })
        asked.clear()
        assertFailsWith<RuntimeException> { explore("trending_music") { throw RuntimeException(UnknownHostException("youtube.com")) } }
        assertTrue(asked.isEmpty())
    }
}
