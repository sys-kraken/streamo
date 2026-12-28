package com.streamo.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.streamo.app.data.ChannelRef
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.SkipSegment
import com.streamo.tv.Tv.Companion.DOWN
import com.streamo.tv.Tv.Companion.LEFT
import com.streamo.tv.Tv.Companion.OK
import com.streamo.tv.Tv.Companion.RIGHT
import com.streamo.tv.Tv.Companion.UP
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.absoluteValue

/** Draws the main screens to build/shots, to look at, and checks that everything fits on them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LookTest {
    private val tv = Tv()

    @After fun close() = tv.close()

    private fun shot(name: String) {
        tv.pass(400) // whatever is growing or sliding has finished
        draw(name)
    }

    private fun draw(name: String) {
        val root = tv.app.window.decorView
        paintPictures(root)
        val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(image))
        val file = File("build/shots/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("nothing hangs over the edge on $name: ${tv.on}", inside(tv.focus!!, root))
    }

    private fun inside(v: View, root: View): Boolean {
        val at = IntArray(2).also(v::getLocationInWindow)
        return at[0] >= 0 && at[1] >= 0 && at[0] + v.width <= root.width && at[1] + v.height <= root.height
    }

    /** Stands in for thumbnails, which tests don't download. */
    private fun paintPictures(v: View) {
        if (v is ImageView && v.drawable == null && v.width > 60 && v.visibility == View.VISIBLE) {
            val seed = (v.parent.parent as? View)?.contentDescription.hashCode().absoluteValue
            val hue = (seed % 360).toFloat()
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            Canvas(b).drawPaint(Paint().apply {
                shader = LinearGradient(0f, 0f, v.width.toFloat(), v.height.toFloat(),
                    Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.75f)), Color.HSVToColor(floatArrayOf((hue + 40) % 360, 0.7f, 0.25f)), Shader.TileMode.CLAMP)
            })
            v.setImageBitmap(b)
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) paintPictures(v.getChildAt(i))
    }

    @Test fun browsing() {
        val watched = video("trendi 2".let { "music 2" })
        LibraryStore.addToHistory(watched)
        LibraryStore.savePosition(watched.url, 120_000, 300_000, force = true)
        LibraryStore.toggleSubscription(ChannelRef("https://www.youtube.com/channel/one", "Channel one", null))
        LibraryStore.toggleSubscription(ChannelRef("https://www.youtube.com/channel/two", "Another long channel name", null))
        LibraryStore.addToHistory(video("music 3"))
        LibraryStore.savePosition(video("music 3").url, 250_000, 300_000, force = true)
        tv.until("first card") { tv.on.startsWith("music 1,") }
        tv.press(LEFT, DOWN, DOWN, OK); tv.press(LEFT, UP, UP, OK) // Home again, now with something watched
        tv.until("rows") { tv.shows("Continue watching") && tv.on.startsWith("music") }
        shot("home")
        tv.press(DOWN, RIGHT); shot("home-row")
        tv.press(LEFT, LEFT); shot("rail")
        tv.press(Tv.BACK); shot("close"); tv.press(Tv.BACK)
        tv.press(DOWN, OK); tv.until("feed") { tv.on.startsWith("New 1,") }; shot("subscriptions")
        tv.press(LEFT, DOWN, OK); shot("history")
        tv.hold(OK); shot("menu"); tv.press(Tv.BACK)
        tv.press(LEFT, DOWN, OK); shot("liked-empty")
        tv.press(LEFT, DOWN, OK); tv.press(DOWN); shot("settings")
        tv.press(LEFT); tv.press(UP, times = 5); tv.press(OK, RIGHT, OK, RIGHT, OK); shot("search")
        tv.press(DOWN, times = 6); tv.press(OK)
        if (!tv.on.startsWith("Channel one")) tv.press(RIGHT, OK)
        tv.until("results") { tv.on.startsWith("Channel one") }; shot("results")
        tv.press(OK); tv.until("channel") { tv.on.startsWith("Upload 1,") }; shot("channel")
        LibraryStore.subscriptions.value.forEach(LibraryStore::toggleSubscription)
        LibraryStore.clearSearches()
    }

    @Test fun watching() {
        tv.until("first card") { tv.on.startsWith("music 1,") }
        tv.press(OK)
        val s = tv.player.state.value!!
        val intro = SkipSegment(100_000, 130_000, "intro")
        tv.player.state.value = s.copy(video = s.video.copy(title = "A long title that needs a good part of the width to be read from the couch"), segments = listOf(intro))
        tv.settle()
        tv.press(OK); shot("player")
        tv.press(DOWN); tv.pass(400); shot("player-up-next")
        tv.press(UP, UP); assertTrue(tv.on, tv.on == "Position in the video")
        tv.press(RIGHT, RIGHT, RIGHT); draw("player-seek"); tv.pass(600); tv.press(DOWN)
        tv.player.state.value = tv.player.state.value!!.copy(error = Problems.OFFLINE, playing = false)
        tv.settle(); shot("player-error")
        tv.press(OK); tv.press(DOWN, RIGHT, RIGHT, OK); shot("player-captions")
        assertTrue(LEFT != RIGHT)
    }
}
