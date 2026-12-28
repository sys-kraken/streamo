package com.streamo.tv

import com.streamo.app.data.LibraryStore
import com.streamo.app.data.VideoItem
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The last recommendations. A box with little memory often closes Streamo while another app is open;
 * coming back within the hour shows the same videos at once instead of asking YouTube for new ones.
 */
class Picks(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }
    private val names = ListSerializer(String.serializer())
    private val videos = ListSerializer(VideoItem.serializer())
    private val whys = MapSerializer(String.serializer(), String.serializer())

    /** What recommendations are made from, noted before making them: that can change while they are looked up. */
    class Basis internal constructor(internal val from: List<String>, internal val turn: Int)
    private var turns = 0
    private var savedTurn = 0

    /** Why each video of the list in use was picked. */
    @Volatile var reasons: Map<String, String> = emptyMap()
        private set
    @Volatile private var madeAt = 0L

    /** How old the list in use is. */
    fun ageMs(): Long = (now() - madeAt).coerceAtLeast(0)

    /** Whether there is a list that is recent enough. (Not so either when the clock was changed.) */
    fun isFresh(): Boolean = file.lastModified().let { it > 0 && now() - it in 0 until MAX_AGE_MS }

    @Synchronized
    fun load(): List<VideoItem>? {
        if (!isFresh()) return null
        return runCatching {
            val (from, why, list) = file.readLines()
            // Picked because of something that has been removed since: forget it too.
            if (!sources(MANY).containsAll(json.decodeFromString(names, from))) { file.delete(); return null }
            val found = json.decodeFromString(videos, list)
            reasons = json.decodeFromString(whys, why)
            madeAt = file.lastModified()
            found
        }.getOrNull()
    }

    @Synchronized
    fun begin() = Basis(sources(FEW), ++turns)

    @Synchronized
    fun save(basis: Basis, list: List<VideoItem>, why: Map<String, String>) {
        if (basis.turn < savedTurn) return // a slow one that was given up on
        savedTurn = basis.turn
        reasons = why
        madeAt = now()
        runCatching {
            file.delete()
            if (list.isEmpty()) return
            file.writeText(listOf(json.encodeToString(names, basis.from), json.encodeToString(whys, why), json.encodeToString(videos, list)).joinToString("\n"))
            file.setLastModified(madeAt)
        }
    }

    private fun sources(count: Int) =
        LibraryStore.history.value.take(count).map { it.url } + LibraryStore.searches.value.take(count) +
            LibraryStore.subscriptions.value.map { it.url }

    companion object {
        const val MAX_AGE_MS = 60 * 60 * 1000L
        /** What is watched next pushes the older ones down the list, but not out of it. */
        private const val FEW = 20
        private const val MANY = 1_000
    }
}
