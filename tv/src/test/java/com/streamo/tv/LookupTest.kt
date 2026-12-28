package com.streamo.tv

import android.content.Intent
import com.streamo.app.data.ChannelRef
import com.streamo.app.data.SponsorBlock
import com.streamo.app.data.StreamChoice
import com.streamo.app.data.SubtitleTrack
import com.streamo.tv.player.PlaybackHealth
import com.streamo.tv.player.lowerHeight
import com.streamo.tv.player.nextVideo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.localization.DateWrapper
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Which files are picked for the TV, and what happens when YouTube's links don't hold. */
@RunWith(RobolectricTestRunner::class)
class LookupTest {
    private val url = "https://www.youtube.com/watch?v=abcdefghijk"

    private fun picture(itag: Int, codec: String?) = VideoStream.Builder().setId("$itag").setContent("https://v.test/$itag?clen=5000000", true)
        .setIsVideoOnly(true).setResolution(ItagItem.getItag(itag).resolutionString!!).setMediaFormat(ItagItem.getItag(itag).mediaFormat)
        .setItagItem(ItagItem.getItag(itag).also { it.codec = codec; it.height = it.resolutionString!!.substringBefore('p').toInt() }).build()

    private fun sound(itag: Int, link: String = "https://a.test/$itag?clen=4000000") = AudioStream.Builder().setId("$itag").setContent(link, true)
        .setMediaFormat(ItagItem.getItag(itag).mediaFormat).setAverageBitrate(ItagItem.getItag(itag).averageBitrate).build()

    private fun info(pictures: List<VideoStream>, sounds: List<AudioStream>) =
        StreamInfo(0, url, url, StreamType.VIDEO_STREAM, "abcdefghijk", "A video", 0).apply {
            videoOnlyStreams = pictures; audioStreams = sounds; videoStreams = emptyList()
            relatedItems = (1..3).map { StreamInfoItem(0, video("Related $it").url, "Related $it", StreamType.VIDEO_STREAM) }
        }

    private fun goodInfo() = info(listOf(picture(136, "avc1.4d401f")), listOf(sound(140)))

    @Test fun picksOnlyPicturesTheBoxDecodesInHardware() {
        val av1 = listOf(399 to "av01.0.08M.08", 398 to "av01.0.05M.08").map { (i, c) -> picture(i, c) }
        val h264 = listOf(137 to "avc1.640028", 136 to "avc1.4d401f", 135 to "avc1.4d401e").map { (i, c) -> picture(i, c) }
        val sounds = listOf(sound(251), sound(140))
        assertEquals("AV1 is also an MP4", MediaFormat.MPEG_4, av1.first().format)

        val hd = TvStreams.choose(info(av1 + h264, sounds), 720)
        assertEquals("https://v.test/136?clen=5000000", hd.videoUrl)
        assertEquals("AAC, not Opus", "https://a.test/140?clen=4000000", hd.audioUrl)
        assertEquals(listOf(1080, 720, 480), hd.availableHeights)
        assertEquals(1080, TvStreams.choose(info(av1 + h264, sounds), 1080).height)
        assertEquals("nothing that small: the smallest there is", 480, TvStreams.choose(info(h264, sounds), 144).height)
        assertFalse(TvStreams.isH264(picture(398, null)))
        assertTrue(TvStreams.isH264(picture(136, null)))
    }

    @Test fun onlyAv1MeansItCantPlayHere() {
        val e = runCatching { TvStreams.choose(info(listOf(picture(399, "av01.0.08M.08")), listOf(sound(140))), 720) }.exceptionOrNull()!!
        assertEquals(Problems.CANT_PLAY, Problems.explain(e, online = true, now = 1_800_000_000_000))
    }

    @Test fun thirtyFramesBeforeSixty() {
        assertEquals("136", TvStreams.bestPicture(listOf(picture(298, "avc1.4d4020"), picture(136, "avc1.4d401f")), 720)!!.id)
    }

    /** Answers 403 for links that contain "bad". */
    private val web = OkHttpClient.Builder().addInterceptor { chain ->
        val code = if ("bad" in chain.request().url.toString()) 403 else 206
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body("".toResponseBody(null)).build()
    }.build()

    @Test fun linksThatStopHalfwayAreLookedUpAgain() = runBlocking {
        var lookups = 0
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource()) {
            lookups++
            info(listOf(picture(136, "avc1.4d401f")), listOf(sound(140, if (lookups == 1) "https://a.test/bad?clen=4000000" else "https://a.test/good?clen=4000000")))
        }
        assertEquals("https://a.test/good?clen=4000000", repo.playable(url, 720).streams.audioUrl)
        assertEquals(2, lookups)
        repo.playable(url, 480)
        assertEquals("a good lookup is reused", 2, lookups)
    }

    @Test fun theVideoPageSaysHowLongAgo() = runBlocking {
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource()) {
            info(listOf(picture(136, "avc1.4d401f")), listOf(sound(140))).apply {
                textualUploadDate = "2026-11-25T07:00:10-08:00"
                uploadDate = DateWrapper(java.time.OffsetDateTime.now().minusDays(33))
            }
        }
        assertEquals("1 month ago", repo.playable(url, 720).item.uploaded)
    }

    @Test fun givesUpAfterThreeLookups() = runBlocking {
        var lookups = 0
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource()) { lookups++; info(listOf(picture(136, "avc1.4d401f")), listOf(sound(140, "https://a.test/bad?clen=4000000"))) }
        assertNotNull(repo.playable(url, 720).streams.audioUrl)
        assertEquals("never hammers YouTube", 3, lookups)
    }

    @Test fun homeUsesThisTvsNotesInsteadOfLookingUpAgain() = runBlocking {
        val dir = folder()
        var lookups = 0
        val lookup = { _: String -> lookups++; info(listOf(picture(136, "avc1.4d401f")), listOf(sound(140))) }
        TvRepo(RelatedCache(dir), web, FakeSource(), lookup = lookup).playable(url, 720)
        val afterRestart = TvRepo(RelatedCache(dir), web, FakeSource(), lookup = lookup)
        val picks = afterRestart.forYou(listOf(video("abcdefghijk")))
        assertEquals(listOf("Related 1", "Related 2", "Related 3"), picks.map { it.title })
        assertEquals("only the first, for playing it", 1, lookups)
    }

    @Test fun oldNotesAreNotUsedAndFewAreKept() {
        var now = 1_800_000_000_000
        val dir = folder()
        val cache = RelatedCache(dir) { now }
        cache.put(url, listOf(video("One")))
        assertEquals(1, cache.get(url)!!.size)
        now += RelatedCache.MAX_AGE_MS + 1
        assertNull(cache.get(url))
        repeat(40) { now += 1000; cache.put("https://www.youtube.com/watch?v=" + "$it".padStart(11, 'v'), listOf(video("One"))) }
        assertEquals(RelatedCache.MAX_FILES, dir.listFiles()!!.size)
        assertEquals("abcdefghijk", SponsorBlock.videoId(url))
    }

    @Test fun showsOnTvHomeScreensAndInTheAppList() {
        val app = RuntimeEnvironment.getApplication()
        fun find(category: String) = app.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(app.packageName), 0)
        assertEquals(1, find(Intent.CATEGORY_LEANBACK_LAUNCHER).size)
        assertEquals(1, find(Intent.CATEGORY_LAUNCHER).size)
        assertTrue("has a TV banner", app.applicationInfo.banner != 0)
        assertEquals("Streamo", app.getString(app.applicationInfo.labelRes))
    }

    @Test fun openingAQueuedVideoDoesNotWaitForTheTwoBackgroundLookups() = runBlocking {
        val busy = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val running = AtomicInteger()
        val opened = AtomicInteger()
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource(), lookup = { link ->
            if (link == url) {
                opened.incrementAndGet()
            } else {
                if (running.incrementAndGet() == 2) busy.complete(Unit)
                runBlocking { withTimeout(10_000) { release.await() } }
            }
            goodInfo()
        })

        try {
            repo.prefetch("first")
            repo.prefetch("second")
            withTimeout(5_000) { busy.await() }
            repo.prefetch(url)
            val d = withTimeout(5_000) { repo.playable(url, 720) }
            assertEquals(720, d.streams.height)
            assertEquals(1, opened.get())
        } finally {
            release.complete(Unit)
        }
        repo.details("first", 720)
        repo.details("second", 720)
        repo.details(url, 720)
        assertEquals("the queued copy isn't fetched again", 1, opened.get())
    }

    @Test fun aRunningPrefetchIsSharedAndSurvivesOpeningAnotherVideo() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource(), lookup = { link ->
            if (link == url) {
                count.incrementAndGet()
                started.complete(Unit)
                runBlocking { withTimeout(10_000) { release.await() } }
            }
            goodInfo()
        })

        repo.prefetch(url)
        withTimeout(5_000) { started.await() }
        val first = async(start = CoroutineStart.UNDISPATCHED) { repo.playable(url, 720) }
        try {
            withTimeout(5_000) { repo.playable("another", 720) }
        } finally {
            release.complete(Unit)
        }
        assertEquals(720, first.await().streams.height)
        assertEquals(1, count.get())
    }

    @Test fun anotherVideoInterruptsAnUnwantedLookup() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val interrupted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource(), lookup = { link ->
            if (link == url) {
                started.complete(Unit)
                try {
                    runBlocking { withTimeout(10_000) { release.await() } }
                } catch (e: InterruptedException) {
                    interrupted.complete(Unit)
                    throw e
                }
            }
            goodInfo()
        })

        val first = async { repo.playable(url, 720) }
        try {
            withTimeout(5_000) { started.await() }
            withTimeout(5_000) { repo.playable("another", 720) }
            withTimeout(5_000) { interrupted.await() }
            first.join()
            assertTrue(first.isCancelled)
        } finally {
            release.complete(Unit)
        }
    }

    @Test fun backgroundInterestKeepsAnOpenedLookupAlive() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource(), lookup = { link ->
            if (link == url) {
                calls.incrementAndGet()
                started.complete(Unit)
                runBlocking { withTimeout(10_000) { release.await() } }
            }
            goodInfo()
        })

        val first = async { repo.playable(url, 720) }
        try {
            withTimeout(5_000) { started.await() }
            repo.prefetch(url)
            withTimeout(5_000) { repo.playable("another", 720) }
        } finally {
            release.complete(Unit)
        }
        assertEquals(720, first.await().streams.height)
        assertEquals(1, calls.get())
    }

    @Test fun callersShareOneLookupAndInvalidationDropsIt() = runBlocking {
        val count = AtomicInteger()
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource(), lookup = {
            count.incrementAndGet()
            goodInfo()
        })
        val results = List(12) { async { repo.details(url, 720) } }.awaitAll()
        assertEquals(12, results.size)
        assertEquals(1, count.get())
        repo.invalidate(url)
        repo.playable(url, 720)
        assertEquals(2, count.get())
    }

    @Test fun aFailedLookupCanBeTriedAgain() = runBlocking {
        var calls = 0
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource(), lookup = {
            if (++calls == 1) throw IOException("first attempt")
            goodInfo()
        })
        assertTrue(runCatching { repo.playable(url, 720) }.exceptionOrNull() is IOException)
        assertEquals(720, repo.playable(url, 720).streams.height)
        assertEquals(2, calls)
    }

    private fun streams(audio: String = "https://a.test/good?clen=4000000") = StreamChoice(
        videoUrl = "https://v.test/720",
        audioUrl = audio,
        combinedUrl = null,
        isHls = false,
        height = 720,
        availableHeights = listOf(720, 480),
        subtitles = listOf(SubtitleTrack("https://captions.test/en", "en", "English", false)),
    )

    @Test fun checksRunTogetherAndAreReusedAtAnotherQuality() = runBlocking {
        val calls = AtomicInteger()
        val together = CompletableDeferred<Unit>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (calls.incrementAndGet() == 2) together.complete(Unit)
            runBlocking { withTimeout(3_000) { together.await() } }
            assertEquals(TimeUnit.SECONDS.toNanos(4), chain.call().timeout().timeoutNanos())
            val caption = chain.request().url.host == "captions.test"
            if (!caption) assertEquals("bytes=3998976-3998977", chain.request().header("Range"))
            val body = if (caption) "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHello" else ""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (caption) 200 else 206).message("").body(body.toResponseBody(null)).build()
        }.build()

        val repo = TvRepo(RelatedCache(folder()), client, FakeSource())
        val s = streams()
        assertEquals(s, repo.checkedStreams(s))
        val smaller = s.copy(videoUrl = "https://v.test/480", height = 480)
        assertEquals(smaller, repo.checkedStreams(smaller))
        assertEquals(2, calls.get())
    }

    @Test fun aCaptionNetworkErrorIsTriedAgainWithoutCheckingTheSoundAgain() = runBlocking {
        val captions = AtomicInteger()
        val sound = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val caption = chain.request().url.host == "captions.test"
            if (caption) {
                if (captions.incrementAndGet() == 1) throw IOException("connection lost")
            } else {
                sound.incrementAndGet()
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("").body("WEBVTT\n\n00:00:01.000 --> 00:00:02.000".toResponseBody(null)).build()
        }.build()

        val repo = TvRepo(RelatedCache(folder()), client, FakeSource())
        val s = streams()
        assertTrue(repo.checkedStreams(s)!!.subtitles.isEmpty())
        assertEquals(s.subtitles, repo.checkedStreams(s)!!.subtitles)
        assertEquals(s.subtitles, repo.checkedStreams(s)!!.subtitles)
        assertEquals(2, captions.get())
        assertEquals(1, sound.get())
    }

    @Test fun aRefusedCaptionFileIsRemembered() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            val caption = chain.request().url.host == "captions.test"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (caption) 429 else 206).message("").body("".toResponseBody(null)).build()
        }.build()
        val repo = TvRepo(RelatedCache(folder()), client, FakeSource())
        repeat(3) { assertTrue(repo.checkedStreams(streams())!!.subtitles.isEmpty()) }
        assertEquals(2, calls.get())
    }

    @Test fun onlyTheBeginningOfACaptionFileIsChecked() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val body = " ".repeat(8192) + "00:00:01.000 --> 00:00:02.000"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("").body(body.toResponseBody(null)).build()
        }.build()
        val repo = TvRepo(RelatedCache(folder()), client, FakeSource())
        assertTrue(repo.checkedStreams(streams())!!.subtitles.isEmpty())
    }

    @Test fun onlyTwentyLinkChecksAreKept() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("").body("".toResponseBody(null)).build()
        }.build()
        val repo = TvRepo(RelatedCache(folder()), client, FakeSource())
        fun choice(i: Int) = streams("https://a.test/$i?clen=4000000").copy(subtitles = emptyList())
        repeat(21) { repo.checkedStreams(choice(it)) }
        repo.checkedStreams(choice(20))
        assertEquals(21, calls.get())
        repo.checkedStreams(choice(0))
        assertEquals(22, calls.get())
    }

    @Test fun combinedLinksAreCheckedAndLivePlaylistsAreLeftAlone() = runBlocking {
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource())
        val combined = streams().copy(
            videoUrl = null, audioUrl = null, combinedUrl = "https://a.test/bad?clen=4000000",
            subtitles = emptyList(),
        )
        assertNull(repo.checkedStreams(combined))
        assertEquals(combined, repo.checkedStreams(combined, lastTry = true))
        val live = combined.copy(combinedUrl = "https://a.test/bad-live?clen=4000000", isHls = true, height = 0)
        assertEquals(live, repo.checkedStreams(live))
    }

    @Test fun notesCanBeOldEnoughToRefreshButStillUseful() = runBlocking {
        var now = 1_800_000_000_000L
        val cache = RelatedCache(folder()) { now }
        assertNull(cache.ageMs(url))
        cache.put(url, listOf(video("One")))
        assertEquals(0L, cache.ageMs(url))
        now += 2 * 24 * 60 * 60 * 1000L
        assertEquals(172_800_000L, cache.ageMs(url))

        val calls = AtomicInteger()
        val repo = TvRepo(cache, web, FakeSource(), lookup = {
            calls.incrementAndGet()
            goodInfo()
        })
        assertEquals(listOf("One"), repo.forYou(listOf(video("abcdefghijk"))).map { it.title })
        assertEquals("the viewer gets the old notes right away", 0, calls.get())
        now += 5 * 24 * 60 * 60 * 1000L
        assertNotNull(cache.get(url))
        now++
        assertNull(cache.get(url))
    }

    @Test fun notesFromTheFutureAreNotUsed() {
        var now = 1_800_000_000_000L
        val cache = RelatedCache(folder()) { now }
        cache.put(url, listOf(video("One")))
        now -= 60_000
        assertNull(cache.ageMs(url))
        assertNull(cache.get(url))
    }

    private fun upload(name: String, daysAgo: Long) =
        StreamInfoItem(0, video(name).url, name, StreamType.VIDEO_STREAM).apply {
            uploadDate = DateWrapper(java.time.OffsetDateTime.now().minusDays(daysAgo))
        }

    @Test fun subscriptionsKeepPartialResultsAndUseTheSubscribedChannel() = runBlocking {
        val channels = listOf(
            ChannelRef("one", "Channel One", "picture-one"),
            ChannelRef("broken", "Broken", null),
            ChannelRef("two", "Channel Two", "picture-two"),
        )
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource(), feed = { channel ->
            when (channel) {
                "one" -> listOf(upload("Older", 8), upload("Shared", 3))
                "two" -> listOf(upload("Newer", 1), upload("Shared", 5))
                else -> throw IOException("missing channel")
            }
        })

        val videos = repo.subscriptionFeed(channels)
        assertEquals(listOf("Newer", "Shared", "Older"), videos.map { it.title })
        assertEquals("Channel Two", videos.first().channelName)
        assertEquals("two", videos.first().channelUrl)
        assertEquals("picture-two", videos.first().channelAvatar)
        assertEquals("one", videos[1].channelUrl)
    }

    @Test fun anEmptyChannelIsStillASuccess() = runBlocking {
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource(), feed = { channel ->
            if (channel == "broken") throw IOException("missing channel")
            emptyList()
        })
        assertTrue(repo.subscriptionFeed(emptyList()).isEmpty())
        assertTrue(repo.subscriptionFeed(listOf(ChannelRef("broken", "Broken", null), ChannelRef("empty", "Empty", null))).isEmpty())
    }

    @Test fun subscriptionsReportTheFirstErrorWhenAllFail() = runBlocking {
        val failure = IOException("no feed")
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource(), feed = { throw failure })
        val error = runCatching { repo.subscriptionFeed(listOf(ChannelRef("broken", "Broken", null))) }.exceptionOrNull()
        assertEquals("no feed", error?.message)
    }

    @Test fun onlySixChannelsAreReadAtOnce() = runBlocking {
        val six = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val active = AtomicInteger()
        val calls = AtomicInteger()
        val tooMany = AtomicInteger()
        val repo = TvRepo(RelatedCache(folder()), web, FakeSource(), feed = {
            calls.incrementAndGet()
            val count = active.incrementAndGet()
            if (count == 6) six.complete(Unit)
            if (count > 6) tooMany.incrementAndGet()
            try {
                runBlocking { withTimeout(10_000) { release.await() } }
                emptyList()
            } finally {
                active.decrementAndGet()
            }
        })

        val result = async { repo.subscriptionFeed(List(14) { ChannelRef("$it", "Channel $it", null) }) }
        try {
            withTimeout(5_000) { six.await() }
            assertEquals(6, active.get())
        } finally {
            release.complete(Unit)
        }
        assertTrue(result.await().isEmpty())
        assertEquals(14, calls.get())
        assertEquals(0, tooMany.get())
    }

    @Test fun aChannelWithNoRememberedPageNeedsNoLookup() = runBlocking {
        val pages: ChannelPages = TvRepo(RelatedCache(folder()), web, FakeSource())
        assertTrue(pages.moreOfChannel("unopened").isEmpty())
    }

    @Test fun nextUsesTheOrderOnScreenAndSkipsTheTrail() {
        val current = video("Current")
        val live = video("Live").copy(isLive = true)
        val previous = video("Previous")
        val watched = video("Watched")
        val first = video("First")
        val second = video("Second")
        val cards = listOf(current, live, previous, watched, first, second)
        val excluded = setOf(watched.url)
        val trail = listOf(previous)

        assertEquals(first, nextVideo(current.url, null, cards, excluded, trail))
        assertEquals(second, nextVideo(current.url, second, cards, excluded, trail))
        assertEquals(first, nextVideo(current.url, current, cards, excluded, trail))
        assertEquals(watched, nextVideo(current.url, null, cards.take(4), excluded, trail))
        assertNull(nextVideo(current.url, null, cards.take(3), excluded, trail))
        assertEquals(live, nextVideo(current.url, live, cards, excluded, trail))
    }

    @Test fun smallerPicturesStopAt360() {
        assertEquals(480, lowerHeight(720, listOf(360, 1080, 144, 480, 720)))
        assertEquals(360, lowerHeight(480, listOf(360, 240, 144)))
        assertNull(lowerHeight(360, listOf(360, 240, 144)))
        assertNull(lowerHeight(720, emptyList()))
    }

    @Test fun stuckMeansNeitherPositionMovedForTwelveSeconds() {
        val health = PlaybackHealth()
        assertFalse(health.stuck(0, 100, 200))
        assertFalse(health.stuck(11_999, 100, 200))
        assertFalse(health.stuck(12_000, 100, 201))
        assertFalse(health.stuck(23_999, 101, 201))
        assertFalse(health.stuck(35_998, 101, 201))
        assertTrue(health.stuck(35_999, 101, 201))
        health.loading()
        assertFalse(health.stuck(50_000, 101, 201))
        health.changed(51_000, playing = false, buffering = false)
        assertFalse(health.stuck(70_000, 101, 201))
    }

    @Test fun onlyStallsDuringPlayingCount() {
        val health = PlaybackHealth()
        fun play(at: Long) = health.changed(at, playing = true, buffering = false)
        fun buffer(at: Long) = health.changed(at, playing = false, buffering = true)

        assertFalse(buffer(0))
        play(1000)
        health.loading()
        assertFalse("buffering after a seek", buffer(2000))
        play(3000)
        assertFalse(buffer(4000))
        assertFalse("still the same stall", buffer(5000))
        play(6000)
        assertFalse(buffer(7000))
        play(8000)
        assertTrue(buffer(9000))
        play(10_000)
        assertFalse(buffer(11_000))
    }

    @Test fun stallsOutsideThreeMinutesDoNotCount() {
        val health = PlaybackHealth()
        fun stall(at: Long): Boolean {
            health.changed(at - 1, playing = true, buffering = false)
            return health.changed(at, playing = false, buffering = true)
        }
        assertFalse(stall(1000))
        assertFalse(stall(20_000))
        assertFalse(stall(181_001))
        assertTrue(stall(182_000))
        health.reset()
        assertFalse(stall(183_000))
    }

    @Test fun aMinuteOfGoodPlayingResetsTheRetryBudget() {
        val health = PlaybackHealth()
        health.changed(1000, playing = true, buffering = false)
        assertFalse(health.good(60_999))
        assertTrue(health.good(61_000))
        health.changed(62_000, playing = false, buffering = true)
        assertFalse(health.good(90_000))
        health.changed(91_000, playing = true, buffering = false)
        assertFalse(health.good(150_999))
        assertTrue(health.good(151_000))
        health.loading()
        assertFalse(health.good(200_000))
    }

    private fun folder(): File = Files.createTempDirectory("streamo").toFile().also { it.deleteOnExit() }
}
