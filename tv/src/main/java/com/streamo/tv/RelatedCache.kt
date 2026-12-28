package com.streamo.tv

import com.streamo.app.data.VideoItem
import com.streamo.app.data.SponsorBlock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The related videos of what was watched on this TV, kept on disk. "All" on Home is built from them,
 * so opening Streamo doesn't look up several whole videos again, which is slow on a weak box.
 */
class RelatedCache(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }
    private val list = ListSerializer(VideoItem.serializer())

    @Synchronized
    fun ageMs(url: String): Long? {
        val file = fileFor(url)?.takeIf { it.exists() } ?: return null
        return (now() - file.lastModified()).takeIf { it >= 0 }
    }

    @Synchronized
    fun get(url: String): List<VideoItem>? {
        val age = ageMs(url) ?: return null
        if (age > MAX_AGE_MS) return null
        val file = fileFor(url) ?: return null
        return runCatching { json.decodeFromString(list, file.readText()) }.getOrNull()
    }

    @Synchronized
    fun put(url: String, videos: List<VideoItem>) {
        val file = fileFor(url) ?: return
        if (videos.isEmpty()) return
        runCatching {
            dir.mkdirs()
            file.writeText(json.encodeToString(list, videos.take(MAX_VIDEOS)))
            file.setLastModified(now())
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(MAX_FILES)?.forEach { it.delete() }
        }
    }

    private fun fileFor(url: String): File? = SponsorBlock.videoId(url)?.let { dir.resolve("$it.json") }

    companion object {
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
        const val MAX_FILES = 30
        const val MAX_VIDEOS = 20
    }
}
