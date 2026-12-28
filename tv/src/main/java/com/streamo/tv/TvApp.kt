package com.streamo.tv

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import com.streamo.app.Platform
import com.streamo.app.data.LibraryStore
import com.streamo.app.data.OkHttpDownloader
import com.streamo.app.data.SharedPrefsStorage
import com.streamo.app.data.SponsorBlock
import com.streamo.tv.player.ExoPlayback
import com.streamo.tv.player.Playback
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Streamo for TV boxes. Looks things up and recommends exactly like the phone app; the screens are its own. */
class TvApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Platform.videos = TvRepo(RelatedCache(filesDir.resolve("related")))
        val storage = SharedPrefsStorage(this)
        LibraryStore.init(storage)
        if (storage.get("settings") == null) LibraryStore.updateSettings { it.copy(maxHeight = 720) }
        val locale = Locale.getDefault()
        NewPipe.init(
            OkHttpDownloader(http),
            Localization.fromLocale(locale),
            ContentCountry(locale.country.ifEmpty { "US" }),
        )
        images = newImageLoader()
        picks = Picks(filesDir.resolve("picks"))
    }

    /** Small caches: a TV box may have 1 GB of memory for everything, the system included. */
    private fun newImageLoader() = ImageLoader.Builder(this)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { http })) }
        .memoryCache { MemoryCache.Builder().maxSizeBytes(12L * 1024 * 1024).build() }
        .diskCache {
            DiskCache.Builder().directory(cacheDir.resolve("thumbnails")).maxSizeBytes(40L * 1024 * 1024).build()
        }
        .allowRgb565(true) // half the memory; no visible difference in thumbnails
        .build()

    @Deprecated("Deprecated in Java")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        images.memoryCache?.clear()
    }

    companion object {
        lateinit var images: ImageLoader
            private set
        lateinit var picks: Picks
            private set

        /** One shared HTTP client: shared connections make every request faster. */
        val http: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .dispatcher(Dispatcher().apply { maxRequests = 16; maxRequestsPerHost = 8 })
                .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
                .build()
        }
        val sponsorBlock by lazy { SponsorBlock(HttpClient(OkHttp) { engine { preconfigured = http } }) }

        /** The player; tests put a pretend one here. */
        var newPlayback: (Context) -> Playback = { ExoPlayback(it) }

        fun isOnline(context: Context): Boolean {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
            val network = manager.activeNetwork ?: return false
            return manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
    }
}
