package com.streamo.app.data

import com.streamo.app.isNetworkError
import kotlinx.coroutines.CancellationException

/**
 * YouTube stopped filling some of its explore lists (December 2026: Music, and Movies & TV, answer with
 * nothing). An ordinary search stands in for those, so their tabs on Home aren't empty.
 */
object StandIns {
    /** What to search for instead, by list id. Charts and trailers, since these are the first thing on Home. */
    private val SEARCHES = mapOf(
        "trending_music" to "top songs this week",
        "trending_movies_and_shows" to "new movie trailer",
    )

    /** [list] as YouTube has it, or the videos [search] finds when YouTube has nothing. */
    suspend fun orSearch(id: String, list: suspend () -> List<VideoItem>, search: suspend (String) -> SearchPage): List<VideoItem> {
        val words = SEARCHES[id] ?: return list()
        val own = try {
            list()
        } catch (e: Throwable) {
            // Without internet a search won't work either: say so instead of trying.
            if (e is CancellationException || generateSequence(e) { it.cause }.take(8).any(::isNetworkError)) throw e
            emptyList()
        }
        // A search can find the same video twice; Home's list on the phone can't show it twice.
        return own.ifEmpty { search(words).items.filterIsInstance<SearchResult.Video>().map { it.video }.distinctBy { it.url } }
    }
}
