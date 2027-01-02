// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile

import android.app.Application
import android.content.ComponentCallbacks2
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.imageLoader
import coil.memory.MemoryCache
import io.github.hongguo.mobile.core.AccountManager
import io.github.hongguo.mobile.core.AppUpdateManager
import io.github.hongguo.mobile.core.CrashDiagnostics
import io.github.hongguo.mobile.core.HongguoApiClient
import io.github.hongguo.mobile.core.LocalStore
import io.github.hongguo.mobile.core.NetworkMonitor
import io.github.hongguo.mobile.player.ExoPlayerPool
import io.github.hongguo.mobile.player.HomeFeedSessionStore
import io.github.hongguo.mobile.player.MediaCacheManager
import io.github.hongguo.mobile.player.PlaybackControlBus
import io.github.hongguo.mobile.player.ScreenWakeController
import io.github.hongguo.mobile.player.SleepTimerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class AppContainer(app: Application) {
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 12
            }
        )
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    val localStore = LocalStore(app)
    val networkMonitor = NetworkMonitor(app)
    val apiClient = HongguoApiClient(
        httpClient = httpClient,
        ratingCacheFile = File(app.filesDir, "hongguo_store/official_ratings.json"),
        deviceIdentityFile = File(app.filesDir, "hongguo_store/device_identity.json"),
        authSessionProvider = { localStore.authSession.value },
        guestWebCookiesLoader = { localStore.loadWebGuestCookies() },
        guestWebCookiesSaver = { cookies -> localStore.saveWebGuestCookies(cookies) }
    )
    val accountManager = AccountManager(httpClient, localStore, apiClient)
    val mediaCache = MediaCacheManager(
        context = app,
        api = apiClient,
        httpClient = httpClient,
        protectedCacheFilenamesProvider = { localStore.warmProtectedCacheFilenames() },
        offlinePinnedFilenamesProvider = { localStore.offlinePinnedFilenames() },
        networkMonitor = networkMonitor
    )
    val feedSessionStore = HomeFeedSessionStore()
    val updateManager = AppUpdateManager(app, httpClient)
    val playerPool = ExoPlayerPool()
    val screenWakeController = ScreenWakeController()
    val sleepTimer = SleepTimerManager()
    val playbackControlBus = PlaybackControlBus()
    val isInPipMode = MutableStateFlow(false)

    init {
        apiClient.hydrateDislikedSeriesIds(localStore.feedPreferences.value.dislikedSeriesIds)
        CoroutineScope(Dispatchers.IO).launch {
            apiClient.hydrateSeenState(
                entryIds = localStore.recentSeenFeedEntryIds(),
                seriesIds = localStore.recentSeenSeriesIds()
            )
        }
        networkMonitor.addOnWifiRestoredListener {
            mediaCache.resumeRollingPrecacheIfEligible()
        }
        accountManager.verifySessionHealthAsync()
    }
}

class HongguoApp : Application(), ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        CrashDiagnostics.install(this)
        container = AppContainer(this)
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient(container.httpClient)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "image_cache"))
                    .maxSizeBytes(64L * 1024L * 1024L)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(120)
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::container.isInitialized) return
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            container.playerPool.clear()
            container.apiClient.trimMemoryCaches()
            runCatching { imageLoader.memoryCache?.clear() }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (!::container.isInitialized) return
        container.playerPool.clear()
        container.apiClient.trimMemoryCaches()
        runCatching { imageLoader.memoryCache?.clear() }
    }
}
