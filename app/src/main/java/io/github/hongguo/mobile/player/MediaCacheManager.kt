// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import io.github.hongguo.mobile.core.ByteHelpers
import io.github.hongguo.mobile.core.CencPlanCache
import io.github.hongguo.mobile.core.CencStreamEngine
import io.github.hongguo.mobile.core.DramaDetail
import io.github.hongguo.mobile.core.DramaSummary
import io.github.hongguo.mobile.core.EpisodeItem
import io.github.hongguo.mobile.core.HomeFeedPolicy
import io.github.hongguo.mobile.core.HongguoApiClient
import io.github.hongguo.mobile.core.LocalStore
import io.github.hongguo.mobile.core.Mp4CencDecryptor
import io.github.hongguo.mobile.core.NetworkMonitor
import io.github.hongguo.mobile.core.OfflinePinEntry
import io.github.hongguo.mobile.core.PlayVariant
import io.github.hongguo.mobile.core.QualityPreference
import io.github.hongguo.mobile.core.RawRangeDataSource
import io.github.hongguo.mobile.core.UserSettings
import io.github.hongguo.mobile.core.WarmFeedEntry
import io.github.hongguo.mobile.core.ensureWritableDir
import io.github.hongguo.mobile.core.openOutputStreamEnsuringParent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class OfflineBatchProgress(
    val seriesId: String,
    val total: Int,
    val completed: Int,
    val failed: Int,
    val active: Boolean
)

data class ResolvedMediaSource(
    val uri: Uri,
    val userAgent: String,
    val qualityLabel: String,
    val codec: String,
    val isLocalFile: Boolean,
    val referer: String = "",
    val cacheKey: String = "",
    val isEncryptedStream: Boolean = false,
    val contentKeyHex: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val fallbackSources: List<ResolvedMediaSource> = emptyList()
)

internal data class RollingPrecacheTarget(
    val summary: DramaSummary,
    val fullLocalDownload: Boolean,
    val aheadIndex: Int
)

internal fun computeRollingPrecacheTargetCount(
    isWifi: Boolean,
    wifiOnlyPreload: Boolean,
    preloadEnabled: Boolean
): Int {
    if (!preloadEnabled) return 0
    if (wifiOnlyPreload && !isWifi) return 0
    return if (isWifi) 5 else 3
}

internal fun computeFeedLowWaterMark(
    isWifi: Boolean,
    wifiOnlyPreload: Boolean,
    preloadEnabled: Boolean
): Int {
    if (!preloadEnabled) return 2
    if (wifiOnlyPreload && !isWifi) return 2
    return if (isWifi) 4 else 3
}

internal fun computeFullLocalAheadCount(
    isWifi: Boolean,
    wifiOnlyPreload: Boolean,
    preloadEnabled: Boolean
): Int {
    if (!preloadEnabled) return 0
    if (wifiOnlyPreload && !isWifi) return 0
    return if (isWifi) 2 else 1
}

internal fun isStreamHeadSufficient(
    cachedBytes: Long,
    contentLength: Long,
    minCachedBytes: Long = 512L * 1024L
): Boolean {
    if (cachedBytes >= minCachedBytes) return true
    return contentLength > 0L && cachedBytes >= contentLength && cachedBytes > 8L * 1024L
}

internal fun isStreamHeadReady(
    cachedBytes: Long,
    contentLength: Long,
    isEncryptedStream: Boolean,
    verifiedValid: Boolean,
    minCachedBytes: Long = 512L * 1024L
): Boolean {
    // Streaming CENC requires total content length in cache metadata; otherwise open(0, -1) returns -1L and fails.
    if (isEncryptedStream && contentLength <= 0L) return false
    if (isStreamHeadSufficient(cachedBytes, contentLength, minCachedBytes)) return true
    if (!verifiedValid || cachedBytes <= 8L * 1024L) return false
    return !isEncryptedStream && contentLength <= 0L
}

private fun findHeaderIgnoreCase(headers: Map<String, List<String>>, targetName: String): String? {
    for ((k, values) in headers) {
        if (k.equals(targetName, ignoreCase = true)) {
            return values.firstOrNull { it.isNotBlank() }
        }
    }
    return null
}

internal fun parseContentRangeTotalLength(contentRange: String?): Long {
    val raw = contentRange?.trim().orEmpty()
    if (raw.isEmpty()) return -1L
    val slash = raw.indexOf('/')
    if (slash < 0 || slash == raw.lastIndex) return -1L
    val totalStr = raw.substring(slash + 1).trim()
    if (totalStr == "*") return -1L
    return totalStr.toLongOrNull()?.takeIf { it > 0L } ?: -1L
}

internal fun resolveTotalContentLength(
    statusCode: Int,
    headers: Map<String, List<String>>,
    requestPosition: Long,
    requestLength: Long
): Long {
    val contentRangeTotal = parseContentRangeTotalLength(findHeaderIgnoreCase(headers, "Content-Range"))
    if (contentRangeTotal > 0L) return contentRangeTotal
    val contentLength = findHeaderIgnoreCase(headers, "Content-Length")?.trim()?.toLongOrNull() ?: -1L
    if (contentLength <= 0L || requestPosition != 0L) return -1L
    if (statusCode == 200) return contentLength
    if (statusCode == 0 && requestLength < 0L) return contentLength
    return -1L
}

@OptIn(UnstableApi::class)
private class ContentLengthCapturingDataSource(
    private val delegate: DataSource,
    private val lastStatusCode: AtomicInteger,
    private val defaultCacheKey: String,
    private val onContentLengthResolved: (cacheKey: String, totalLength: Long) -> Unit
) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) {
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        lastStatusCode.set(0)
        val ret = delegate.open(dataSpec)
        val totalLen = resolveTotalContentLength(
            statusCode = lastStatusCode.get(),
            headers = delegate.responseHeaders,
            requestPosition = dataSpec.position,
            requestLength = dataSpec.length
        )
        if (totalLen > 0L) {
            val key = dataSpec.key?.takeIf { it.isNotBlank() } ?: defaultCacheKey
            if (key.isNotBlank()) {
                onContentLengthResolved(key, totalLen)
            }
        }
        return ret
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate.read(buffer, offset, length)

    override fun getUri(): Uri? = delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

    override fun close() {
        delegate.close()
    }
}

internal class FailureCooldownTracker(
    private val defaultCooldownMs: Long = 90_000L
) {
    private val untilById = ConcurrentHashMap<String, Long>()

    fun markFailed(id: String, cooldownMs: Long = defaultCooldownMs, nowMs: Long = System.currentTimeMillis()) {
        val clean = id.trim()
        if (clean.isEmpty()) return
        untilById[clean] = nowMs + cooldownMs.coerceAtLeast(1_000L)
    }

    fun isInCooldown(id: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = id.trim()
        if (clean.isEmpty()) return false
        val until = untilById[clean] ?: return false
        if (until > nowMs) return true
        untilById.remove(clean, until)
        return false
    }

    fun activeFailedIds(nowMs: Long = System.currentTimeMillis()): Set<String> {
        if (untilById.isEmpty()) return emptySet()
        val out = HashSet<String>()
        val it = untilById.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.value > nowMs) {
                out.add(e.key)
            } else {
                it.remove()
            }
        }
        return out
    }

    fun clear(id: String) {
        val clean = id.trim()
        if (clean.isNotEmpty()) untilById.remove(clean)
    }

    fun clearAll() {
        untilById.clear()
    }
}

internal fun selectRollingPrecacheTargets(
    upcomingCandidates: List<DramaSummary>,
    excludedSeriesIds: Set<String>,
    failedSeriesIds: Set<String>,
    targetCount: Int,
    fullLocalAheadCount: Int = 2
): List<RollingPrecacheTarget> {
    if (targetCount <= 0) return emptyList()
    val seen = HashSet<String>()
    val result = ArrayList<RollingPrecacheTarget>(targetCount)
    for (cand in upcomingCandidates) {
        val sid = cand.seriesId.trim()
        if (sid.isEmpty() || sid in excludedSeriesIds || sid in failedSeriesIds || !seen.add(sid)) continue
        val idx = result.size
        result.add(
            RollingPrecacheTarget(
                summary = cand,
                fullLocalDownload = idx < fullLocalAheadCount,
                aheadIndex = idx
            )
        )
        if (result.size >= targetCount) break
    }
    return result
}

private class RefererRetryTag

internal fun attachPlaybackRefererRetry(builder: OkHttpClient.Builder): OkHttpClient.Builder =
    builder.addInterceptor { chain ->
        val req = chain.request()
        val resp = chain.proceed(req)
        if (resp.code == 403 && req.tag(RefererRetryTag::class.java) == null) {
            resp.close()
            val curRef = req.header("Referer").orEmpty()
            val altRef = if (curRef.isEmpty()) "https://novelquickapp.com/" else ""
            val retryReq = req.newBuilder()
                .tag(RefererRetryTag::class.java, RefererRetryTag())
                .apply {
                    if (altRef.isEmpty()) removeHeader("Referer") else header("Referer", altRef)
                }
                .build()
            return@addInterceptor chain.proceed(retryReq)
        }
        resp
    }

@OptIn(UnstableApi::class)
class MediaCacheManager(
    context: Context,
    private val api: HongguoApiClient,
    private val httpClient: OkHttpClient,
    private val protectedCacheFilenamesProvider: () -> Set<String> = { emptySet() },
    private val offlinePinnedFilenamesProvider: () -> Set<String> = { emptySet() },
    private val networkMonitor: NetworkMonitor? = null
) {
    private class RollingPrecachePlan(
        val generation: Long,
        val channelKey: String,
        val candidates: List<DramaSummary>,
        val settings: UserSettings,
        val localStore: LocalStore,
        val excludedIds: Set<String>,
        val persistWarmStore: Boolean,
        val enabled: Boolean,
        val onImmediateNextReady: ((seriesId: String, media: ResolvedMediaSource, detail: DramaDetail?, episodeIndex: Int) -> Unit)?
    )

    private data class InflightResolve(
        val deferred: CompletableDeferred<ResolvedMediaSource>,
        val allowEncryptedDownload: Boolean,
        val bypassCooldown: Boolean,
        val forceFullDownload: Boolean = false
    )

    private class EncryptedOnlyDeferredException : RuntimeException("encrypted-only deferred")
    private class DownloadAbortedException : RuntimeException("download aborted")

    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.cacheDir, "episodes_mp4").apply { mkdirs() }
    private val streamCacheDir = File(appContext.cacheDir, "media_stream_cache").apply { mkdirs() }
    private val playbackHttpClient: OkHttpClient by lazy {
        attachPlaybackRefererRetry(httpClient.newBuilder()).build()
    }
    private val bgHeadHttpClient: OkHttpClient by lazy {
        playbackHttpClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(14, TimeUnit.SECONDS)
            .build()
    }
    private val offlineDlHttpClient: OkHttpClient by lazy {
        playbackHttpClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }
    private val streamCache: SimpleCache by lazy {
        ensureWritableDir(streamCacheDir)
        SimpleCache(
            streamCacheDir,
            LeastRecentlyUsedCacheEvictor(MAX_STREAM_CACHE_BYTES),
            StandaloneDatabaseProvider(appContext)
        )
    }

    private val cencPlanCache = CencPlanCache(maxEntries = 24)
    private val activeCacheWriterCancels = ConcurrentHashMap<String, MutableSet<() -> Unit>>()
    private val inflight = ConcurrentHashMap<String, InflightResolve>()
    private val downloadMutexes = ConcurrentHashMap<String, Mutex>()
    private val resolvedSourceCache = ConcurrentHashMap<String, Pair<Long, ResolvedMediaSource>>()
    private val verifiedStreamHeadKeys = ConcurrentHashMap<String, Long>()
    private val activePreloads = ConcurrentHashMap.newKeySet<String>()
    private val seriesPreloadGeneration = AtomicLong(0L)
    private val activePlayingCacheFilenames = ConcurrentHashMap.newKeySet<String>()
    private val evictLock = Any()
    private val warmFailedCooldown = FailureCooldownTracker(90_000L)
    private val fullDownloadFailedCooldown = FailureCooldownTracker(180_000L)
    private val foregroundResolveCount = AtomicInteger(0)
    @Volatile
    private var foregroundPlaybackReady: Boolean = true
    @Volatile
    private var foregroundWaitSinceMs: Long = 0L
    @Volatile
    private var activeForegroundSeriesId: String? = null
    @Volatile
    private var seriesPlayerActive: Boolean = false
    private val rollingPlanGeneration = AtomicLong(0L)
    @Volatile
    private var latestRollingPlan: RollingPrecachePlan? = null
    private val rollingWorkerRunning = AtomicBoolean(false)
    private val rollingWorkerRescanRequested = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val offlineJobs = ConcurrentHashMap<String, Job>()
    private val _offlineBatchStatus = MutableStateFlow<Map<String, OfflineBatchProgress>>(emptyMap())
    val offlineBatchStatus: StateFlow<Map<String, OfflineBatchProgress>> = _offlineBatchStatus.asStateFlow()

    companion object {
        private const val MAX_DECRYPTED_BYTES = 500L * 1024L * 1024L
        private const val MAX_OFFLINE_PINNED_BYTES = 1200L * 1024L * 1024L
        private const val MAX_STREAM_CACHE_BYTES = 350L * 1024L * 1024L
        private const val STREAM_CACHE_FRAGMENT_BYTES = 256L * 1024L
        private const val MAX_EPISODE_BYTES = 256L * 1024L * 1024L
        private const val MIN_FREE_DISK_BYTES = 120L * 1024L * 1024L
        private const val ORPHAN_TMP_AGE_MS = 10L * 60_000L
        private const val RESOLVED_SOURCE_TTL_MS = 12L * 60_000L
        private const val MAX_RESOLVED_CACHE_ENTRIES = 120
        private const val PRELOAD_HEAD_BYTES = 2_048L * 1024L
        private const val PRELOAD_MIN_CACHED_BYTES = 512L * 1024L
        private const val FOREGROUND_YIELD_MAX_MS = 4_000L
    }

    init {
        scope.launch {
            cleanupOrphanTempFiles()
        }
    }

    private fun downloadMutexFor(key: String): Mutex =
        downloadMutexes.computeIfAbsent(key) { Mutex() }

    private fun hasEnoughDiskSpace(): Boolean = runCatching {
        ensureWritableDir(cacheDir)
        cacheDir.usableSpace >= MIN_FREE_DISK_BYTES
    }.getOrDefault(true)

    private fun cleanupOrphanTempFiles(nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            cacheDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".tmp") && (nowMs - f.lastModified()) > ORPHAN_TMP_AGE_MS) {
                    f.delete()
                }
            }
        }
    }

    fun markActivePlayingCacheKey(cacheKey: String?, active: Boolean) {
        val clean = cacheKey?.trim().orEmpty()
        if (clean.isEmpty()) return
        val fileName = if (clean.endsWith(".mp4")) clean else "$clean.mp4"
        if (active) {
            activePlayingCacheFilenames.add(fileName)
        } else {
            activePlayingCacheFilenames.remove(fileName)
        }
    }

    fun resumeRollingPrecacheIfEligible() {
        if (isPlanEnabled(latestRollingPlan)) {
            launchRollingPrecacheWorker()
        }
    }

    fun setForegroundPlaybackReady(ready: Boolean) {
        foregroundPlaybackReady = ready
        if (ready) {
            foregroundWaitSinceMs = 0L
        } else if (foregroundWaitSinceMs == 0L) {
            foregroundWaitSinceMs = System.currentTimeMillis()
        }
    }

    fun setActiveForegroundSeries(seriesId: String?) {
        activeForegroundSeriesId = seriesId?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun setSeriesPlayerActive(active: Boolean) {
        seriesPlayerActive = active
        if (active) {
            rollingPlanGeneration.incrementAndGet()
        } else if (isPlanEnabled(latestRollingPlan)) {
            launchRollingPrecacheWorker()
        }
    }

    fun clearFailedCooldown(seriesId: String) {
        warmFailedCooldown.clear(seriesId)
        fullDownloadFailedCooldown.clear(seriesId)
    }

    private fun shouldYieldBackgroundToForeground(): Boolean {
        if (foregroundResolveCount.get() > 0) return true
        if (!foregroundPlaybackReady) {
            val started = foregroundWaitSinceMs
            if (started > 0L && (System.currentTimeMillis() - started) < FOREGROUND_YIELD_MAX_MS) {
                return true
            }
        }
        return false
    }

    private fun cacheFile(vid: String, quality: QualityPreference): File =
        cacheFileByKey(vid, quality.key)

    private fun cacheFileByKey(vid: String, qualityKey: String): File =
        File(cacheDir, "${vid}_${qualityKey}.mp4")

    fun hasLocalFile(vid: String, qualityKey: String): Boolean {
        if (vid.isBlank()) return false
        val cached = cacheFileByKey(vid, qualityKey)
        return cached.exists() && cached.length() > 1024L
    }

    fun peekLocalFileSource(vid: String, qualityKey: String): ResolvedMediaSource? {
        if (vid.isBlank()) return null
        val cached = cacheFileByKey(vid, qualityKey)
        if (!cached.exists() || cached.length() <= 1024L) return null
        cached.setLastModified(System.currentTimeMillis())
        val label = QualityPreference.entries.firstOrNull { it.key == qualityKey }?.label ?: qualityKey
        return ResolvedMediaSource(
            uri = Uri.fromFile(cached),
            userAgent = "",
            qualityLabel = label,
            codec = "cached",
            isLocalFile = true,
            cacheKey = "${vid}_${qualityKey}"
        )
    }

    fun peekResolvedSource(vid: String, quality: QualityPreference): ResolvedMediaSource? {
        val cached = cacheFile(vid, quality)
        if (cached.exists() && cached.length() > 1024L) {
            return ResolvedMediaSource(
                uri = Uri.fromFile(cached),
                userAgent = "",
                qualityLabel = quality.label,
                codec = "cached",
                isLocalFile = true,
                cacheKey = "${vid}_${quality.key}"
            )
        }
        val key = "${vid}_${quality.key}"
        val mem = resolvedSourceCache[key] ?: return null
        return if (mem.first > System.currentTimeMillis()) mem.second else null
    }

    fun isOnWifi(): Boolean {
        networkMonitor?.status?.value?.let { return it.isWifi }
        return runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }.getOrDefault(true)
    }

    fun effectiveQuality(settings: UserSettings, isWifi: Boolean = isOnWifi()): QualityPreference {
        val chosen = QualityPreference.entries.firstOrNull { it.key == settings.quality } ?: QualityPreference.AUTO
        if (settings.cellularAutoLowQuality && !isWifi) {
            return when (chosen) {
                QualityPreference.P480, QualityPreference.P360 -> chosen
                else -> QualityPreference.P480
            }
        }
        return chosen
    }

    fun invalidateSource(vid: String, quality: QualityPreference) {
        if (vid.isBlank()) return
        val key = "${vid}_${quality.key}"
        resolvedSourceCache.remove(key)
        val keys = ArrayList<String>(10).apply {
            add(key)
            add("${key}_cenc")
            for (idx in 1..4) {
                add("${key}_s$idx")
                add("${key}_s${idx}_cenc")
            }
        }
        for (k in keys) {
            verifiedStreamHeadKeys.remove(k)
            cencPlanCache.remove(k)
            cancelActiveWritersForKey(k)
            runCatching { streamCache.removeResource(k) }
        }
        runCatching {
            val f = cacheFile(vid, quality)
            if (f.exists()) f.delete()
        }
    }

    fun cancelBackgroundWriters(cacheKey: String) {
        cancelActiveWritersForKey(cacheKey)
    }

    private fun cancelActiveWritersForKey(cacheKey: String) {
        if (cacheKey.isBlank()) return
        activeCacheWriterCancels[cacheKey]?.let { set ->
            synchronized(set) { set.toList() }.forEach { cancelFn ->
                runCatching { cancelFn() }
            }
        }
    }

    private fun registerActiveWriterCancel(cacheKey: String, cancelFn: () -> Unit): () -> Unit {
        val set = activeCacheWriterCancels.computeIfAbsent(cacheKey) { mutableSetOf() }
        synchronized(set) { set.add(cancelFn) }
        return {
            synchronized(set) {
                set.remove(cancelFn)
                if (set.isEmpty()) {
                    activeCacheWriterCancels.remove(cacheKey, set)
                }
            }
        }
    }

    private fun pruneResolvedCacheIfNeeded() {
        if (resolvedSourceCache.size <= MAX_RESOLVED_CACHE_ENTRIES) return
        val now = System.currentTimeMillis()
        val it = resolvedSourceCache.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.first <= now) it.remove()
        }
        if (resolvedSourceCache.size > MAX_RESOLVED_CACHE_ENTRIES) {
            val surplus = resolvedSourceCache.size - MAX_RESOLVED_CACHE_ENTRIES
            resolvedSourceCache.entries
                .sortedBy { it.value.first }
                .take(surplus)
                .forEach { resolvedSourceCache.remove(it.key) }
        }
    }

    private fun persistStreamContentLength(cacheKey: String, totalLength: Long) {
        if (cacheKey.isBlank() || totalLength <= 0L) return
        runCatching {
            val existing = ContentMetadata.getContentLength(streamCache.getContentMetadata(cacheKey))
            if (existing <= 0L) {
                streamCache.applyContentMetadataMutations(
                    cacheKey,
                    ContentMetadataMutations.setContentLength(ContentMetadataMutations(), totalLength)
                )
            }
        }
    }

    private fun probeAndPersistTotalLength(source: ResolvedMediaSource, offset: Long): Long {
        val key = source.cacheKey
        if (key.isBlank()) return -1L
        val existing = runCatching {
            ContentMetadata.getContentLength(streamCache.getContentMetadata(key))
        }.getOrDefault(-1L)
        if (existing > 0L) return existing
        val hasCachedSpan = runCatching {
            streamCache.getCachedBytes(key, offset.coerceAtLeast(0L), 1L) > 0L ||
                streamCache.getCachedBytes(key, 0L, 1L) > 0L
        }.getOrDefault(false)
        if (!hasCachedSpan) return -1L
        return runCatching {
            val req = Request.Builder()
                .url(source.uri.toString())
                .header("Range", "bytes=0-0")
                .apply {
                    if (source.userAgent.isNotEmpty()) header("User-Agent", source.userAgent)
                    if (source.referer.isNotEmpty()) header("Referer", source.referer)
                }
                .get()
                .build()
            bgHeadHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use -1L
                val totalLen = resolveTotalContentLength(
                    statusCode = resp.code,
                    headers = resp.headers.toMultimap(),
                    requestPosition = 0L,
                    requestLength = 1L
                )
                if (totalLen > 0L) {
                    persistStreamContentLength(key, totalLen)
                }
                totalLen
            }
        }.getOrDefault(-1L)
    }

    private fun buildStreamCacheDataSourceFactory(
        source: ResolvedMediaSource,
        client: OkHttpClient = playbackHttpClient
    ): CacheDataSource.Factory {
        val upstreamFactory = DataSource.Factory {
            val lastStatusCode = AtomicInteger(0)
            // Place status capture outermost (index 0) so it observes the final status after Referer 403 retry.
            val trackedClient = client.newBuilder().apply {
                interceptors().add(0, okhttp3.Interceptor { chain ->
                    val resp = chain.proceed(chain.request())
                    lastStatusCode.set(resp.code)
                    resp
                })
            }.build()
            val delegate = OkHttpDataSource.Factory(trackedClient).apply {
                if (source.userAgent.isNotEmpty()) setUserAgent(source.userAgent)
                if (source.referer.isNotEmpty()) {
                    setDefaultRequestProperties(mapOf("Referer" to source.referer))
                }
            }.createDataSource()
            ContentLengthCapturingDataSource(
                delegate = delegate,
                lastStatusCode = lastStatusCode,
                defaultCacheKey = source.cacheKey,
                onContentLengthResolved = { key, totalLen ->
                    persistStreamContentLength(key, totalLen)
                }
            )
        }
        return CacheDataSource.Factory()
            .setCache(streamCache)
            .setCacheWriteDataSinkFactory(
                CacheDataSink.Factory()
                    .setCache(streamCache)
                    .setFragmentSize(STREAM_CACHE_FRAGMENT_BYTES)
            )
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun createPlaybackDataSourceFactory(
        source: ResolvedMediaSource,
        isForeground: Boolean = true
    ): DataSource.Factory {
        if (isForeground && source.cacheKey.isNotBlank()) {
            cancelActiveWritersForKey(source.cacheKey)
        }
        if (source.isLocalFile) {
            return DefaultDataSource.Factory(appContext)
        }
        val rawCacheFactory = buildStreamCacheDataSourceFactory(source, playbackHttpClient)
        if (source.isEncryptedStream && source.contentKeyHex.isNotEmpty()) {
            val key16 = ByteHelpers.hexToBytes(source.contentKeyHex)
            return StreamingCencDataSource.Factory(
                rawCacheKey = source.cacheKey,
                key16 = key16,
                planCache = cencPlanCache,
                upstreamFactory = rawCacheFactory,
                recoverMissingLength = { offset -> probeAndPersistTotalLength(source, offset) }
            )
        }
        return rawCacheFactory
    }

    suspend fun resolvePlayableSource(
        vid: String,
        quality: QualityPreference,
        seriesId: String? = null,
        bypassCooldown: Boolean = false,
        isBackground: Boolean = false,
        allowEncryptedDownload: Boolean = true,
        forceFullDownload: Boolean = false,
        encryptedShouldAbort: () -> Boolean = { false }
    ): ResolvedMediaSource {
        val cached = cacheFile(vid, quality)
        if (cached.exists() && cached.length() > 1024L) {
            cached.setLastModified(System.currentTimeMillis())
            return ResolvedMediaSource(
                uri = Uri.fromFile(cached),
                userAgent = "",
                qualityLabel = quality.label,
                codec = "cached",
                isLocalFile = true,
                cacheKey = "${vid}_${quality.key}"
            )
        }

        val key = "${vid}_${quality.key}"
        if (!bypassCooldown && !forceFullDownload) {
            val mem = resolvedSourceCache[key]
            if (mem != null && mem.first > System.currentTimeMillis()) {
                return mem.second
            }
        }

        val existing = inflight[key]
        if (existing != null &&
            (!bypassCooldown || existing.bypassCooldown) &&
            (!allowEncryptedDownload || existing.allowEncryptedDownload) &&
            (!forceFullDownload || existing.forceFullDownload)
        ) {
            if (!isBackground) foregroundResolveCount.incrementAndGet()
            return try {
                existing.deferred.await()
            } finally {
                if (!isBackground) foregroundResolveCount.decrementAndGet()
            }
        }

        val entry = InflightResolve(
            deferred = CompletableDeferred(),
            allowEncryptedDownload = allowEncryptedDownload,
            bypassCooldown = bypassCooldown,
            forceFullDownload = forceFullDownload
        )
        val prev = if (!bypassCooldown && allowEncryptedDownload && !forceFullDownload) {
            inflight.putIfAbsent(key, entry)
        } else {
            null
        }
        if (prev != null &&
            (!allowEncryptedDownload || prev.allowEncryptedDownload) &&
            (!forceFullDownload || prev.forceFullDownload)
        ) {
            if (!isBackground) foregroundResolveCount.incrementAndGet()
            return try {
                prev.deferred.await()
            } finally {
                if (!isBackground) foregroundResolveCount.decrementAndGet()
            }
        }
        if (prev == null && (!bypassCooldown && allowEncryptedDownload && !forceFullDownload).not()) {
            inflight[key] = entry
        }

        // Decouple network/decryption execution from caller coroutine cancellation so an aborted UI effect
        // never cancels or poisons shared inflight requests.
        scope.launch {
            try {
                val playResult = api.fetchEpisodePlayInfo(
                    vid = vid,
                    preferredQuality = quality,
                    seriesId = seriesId,
                    bypassCooldown = bypassCooldown,
                    isBackground = isBackground
                )

                fun buildCandidateSource(idx: Int, v: PlayVariant): ResolvedMediaSource {
                    val enc = !v.contentKeyHex.isNullOrEmpty()
                    val baseKey = if (idx == 0) key else "${key}_s$idx"
                    return ResolvedMediaSource(
                        uri = Uri.parse(v.url),
                        userAgent = v.userAgent,
                        qualityLabel = v.quality,
                        codec = v.codec,
                        isLocalFile = false,
                        referer = v.referer,
                        cacheKey = if (enc) "${baseKey}_cenc" else baseKey,
                        isEncryptedStream = enc,
                        contentKeyHex = v.contentKeyHex.orEmpty(),
                        width = v.width,
                        height = v.height
                    )
                }

                var result: ResolvedMediaSource? = null
                var lastErr: Throwable? = null
                var sawEncryptedVariant = false

                if (!forceFullDownload) {
                    val streamingCandidates = playResult.variants.mapIndexedNotNull { idx, v ->
                        val isEnc = !v.contentKeyHex.isNullOrEmpty()
                        if (isEnc) {
                            sawEncryptedVariant = true
                            if (!allowEncryptedDownload) return@mapIndexedNotNull null
                        }
                        buildCandidateSource(idx, v)
                    }
                    if (streamingCandidates.isNotEmpty()) {
                        result = streamingCandidates.first().copy(
                            fallbackSources = streamingCandidates.drop(1)
                        )
                    }
                } else {
                    val plainSources = playResult.variants
                        .mapIndexedNotNull { idx, v ->
                            if (v.contentKeyHex.isNullOrEmpty()) buildCandidateSource(idx, v) else null
                        }
                    for (variant in playResult.variants) {
                        if (variant.contentKeyHex.isNullOrEmpty()) {
                            val firstPlain = plainSources.firstOrNull { it.uri.toString() == variant.url }
                                ?: buildCandidateSource(0, variant)
                            val others = plainSources.filter { it !== firstPlain }
                            result = firstPlain.copy(fallbackSources = others)
                            break
                        }
                        sawEncryptedVariant = true
                        if (!allowEncryptedDownload) continue
                        try {
                            result = prepareEncryptedVariant(vid, quality, variant, encryptedShouldAbort)
                            break
                        } catch (aborted: DownloadAbortedException) {
                            throw aborted
                        } catch (e: Throwable) {
                            lastErr = e
                        }
                    }
                    if (result == null && plainSources.isNotEmpty()) {
                        result = plainSources.first().copy(fallbackSources = plainSources.drop(1))
                    }
                }

                if (result == null) {
                    if (!allowEncryptedDownload && sawEncryptedVariant) {
                        throw EncryptedOnlyDeferredException()
                    }
                    throw (lastErr ?: IllegalStateException("所有片源候选均加载失败"))
                }
                if (!result.isLocalFile) {
                    resolvedSourceCache[key] = (System.currentTimeMillis() + RESOLVED_SOURCE_TTL_MS) to result
                    pruneResolvedCacheIfNeeded()
                }
                entry.deferred.complete(result)
            } catch (t: Throwable) {
                entry.deferred.completeExceptionally(t)
            } finally {
                inflight.remove(key, entry)
            }
        }

        if (!isBackground) foregroundResolveCount.incrementAndGet()
        return try {
            entry.deferred.await()
        } finally {
            if (!isBackground) foregroundResolveCount.decrementAndGet()
        }
    }

    fun isStreamHeadCached(source: ResolvedMediaSource): Boolean {
        if (source.isLocalFile) return true
        if (source.cacheKey.isBlank()) return false
        val cached = runCatching {
            streamCache.getCachedBytes(source.cacheKey, 0L, PRELOAD_HEAD_BYTES)
        }.getOrDefault(0L)
        val contentLen = runCatching {
            ContentMetadata.getContentLength(streamCache.getContentMetadata(source.cacheKey))
        }.getOrDefault(-1L)
        val verifiedUntil = verifiedStreamHeadKeys[source.cacheKey] ?: 0L
        return isStreamHeadReady(
            cachedBytes = cached,
            contentLength = contentLen,
            isEncryptedStream = source.isEncryptedStream,
            verifiedValid = verifiedUntil > System.currentTimeMillis(),
            minCachedBytes = PRELOAD_MIN_CACHED_BYTES
        )
    }

    private fun warmStreamingCencPlan(source: ResolvedMediaSource) {
        if (!source.isEncryptedStream || source.contentKeyHex.isEmpty() || source.cacheKey.isBlank()) return
        if (cencPlanCache.get(source.cacheKey) != null) return
        runCatching {
            val key16 = ByteHelpers.hexToBytes(source.contentKeyHex)
            val rawAdapter = CacheRawRangeDataSource(
                uri = source.uri,
                rawCacheKey = source.cacheKey,
                upstreamFactory = buildStreamCacheDataSourceFactory(source, bgHeadHttpClient),
                recoverMissingLength = { offset -> probeAndPersistTotalLength(source, offset) }
            )
            CencStreamEngine(
                cacheKey = source.cacheKey,
                key16 = key16,
                planCache = cencPlanCache,
                rawSource = rawAdapter
            ).ensurePlanOnly()
        }
    }

    private suspend fun cacheStreamHeadWithFallback(
        source: ResolvedMediaSource,
        cacheKeyToUpdate: String?,
        shouldAbort: () -> Boolean = { false }
    ): ResolvedMediaSource? {
        if (source.isLocalFile || source.cacheKey.isBlank()) return source
        if (isStreamHeadCached(source)) {
            warmStreamingCencPlan(source)
            return source
        }
        if (shouldAbort() || !hasEnoughDiskSpace()) return null

        val candidates = listOf(source) + source.fallbackSources
        for ((idx, cand) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (shouldAbort()) return null
            if (cand.isLocalFile) return cand
            if (cand.cacheKey.isBlank()) continue
            if (isStreamHeadCached(cand)) {
                warmStreamingCencPlan(cand)
                val reordered = if (idx == 0) cand else cand.copy(
                    fallbackSources = candidates.filterIndexed { i, _ -> i != idx }
                )
                if (!cacheKeyToUpdate.isNullOrBlank()) {
                    resolvedSourceCache[cacheKeyToUpdate] = (System.currentTimeMillis() + RESOLVED_SOURCE_TTL_MS) to reordered
                }
                return reordered
            }

            val dataSource = buildStreamCacheDataSourceFactory(cand, bgHeadHttpClient)
                .createDataSourceForDownloading()
            val dataSpec = DataSpec.Builder()
                .setUri(cand.uri)
                .setKey(cand.cacheKey)
                .setPosition(0L)
                .setLength(PRELOAD_HEAD_BYTES)
                .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                .build()
            var writerRef: CacheWriter? = null
            val unregisterWriter = registerActiveWriterCancel(cand.cacheKey) {
                writerRef?.cancel()
            }
            val jobHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
                writerRef?.cancel()
            }
            val attemptRes = try {
                runCatching {
                    val writer = CacheWriter(
                        dataSource,
                        dataSpec,
                        null,
                        CacheWriter.ProgressListener { _, _, _ ->
                            if (shouldAbort()) {
                                writerRef?.cancel()
                            }
                        }
                    )
                    writerRef = writer
                    if (shouldAbort()) {
                        writer.cancel()
                        return@runCatching false
                    }
                    writer.cache()
                    val cached = streamCache.getCachedBytes(cand.cacheKey, 0L, PRELOAD_HEAD_BYTES)
                    var contentLen = ContentMetadata.getContentLength(streamCache.getContentMetadata(cand.cacheKey))
                    if (cand.isEncryptedStream && contentLen <= 0L && cached > 8L * 1024L) {
                        // Heal legacy cached heads that skipped upstream HTTP inside CacheWriter.
                        contentLen = probeAndPersistTotalLength(cand, 0L)
                    }
                    val headOk = (!cand.isEncryptedStream || contentLen > 0L) &&
                        (isStreamHeadSufficient(cached, contentLen, PRELOAD_MIN_CACHED_BYTES) ||
                            (!cand.isEncryptedStream && contentLen <= 0L && cached > 8L * 1024L))
                    if (headOk) {
                        verifiedStreamHeadKeys[cand.cacheKey] = System.currentTimeMillis() + RESOLVED_SOURCE_TTL_MS
                        true
                    } else {
                        false
                    }
                }
            } finally {
                jobHandle?.dispose()
                unregisterWriter()
            }
            if (attemptRes.getOrDefault(false)) {
                warmStreamingCencPlan(cand)
                val reordered = if (idx == 0) cand else cand.copy(
                    fallbackSources = candidates.filterIndexed { i, _ -> i != idx }
                )
                if (!cacheKeyToUpdate.isNullOrBlank()) {
                    resolvedSourceCache[cacheKeyToUpdate] = (System.currentTimeMillis() + RESOLVED_SOURCE_TTL_MS) to reordered
                }
                return reordered
            }
            if (shouldAbort()) return null
        }
        return null
    }

    fun preloadInBackground(
        vids: List<String>,
        quality: QualityPreference,
        seriesId: String? = null,
        wifiOnly: Boolean = false,
        cancelStaleSeries: Boolean = false,
        onEpisodeReady: ((vid: String, media: ResolvedMediaSource) -> Unit)? = null
    ) {
        if (wifiOnly && !isOnWifi()) return
        val ordered = vids.distinct().take(2)
        if (ordered.isEmpty()) return
        val targetGen = if (cancelStaleSeries) seriesPreloadGeneration.incrementAndGet() else -1L

        scope.launch {
            for (vid in ordered) {
                if (targetGen >= 0L && seriesPreloadGeneration.get() != targetGen) break
                val cached = cacheFile(vid, quality)
                val key = "${vid}_${quality.key}"
                if (cached.exists() && cached.length() > 1024L) {
                    peekLocalFileSource(vid, quality.key)?.let { local ->
                        onEpisodeReady?.invoke(vid, local)
                    }
                    continue
                }
                if (inflight.containsKey(key) || !activePreloads.add(key)) continue
                try {
                    while ((seriesPlayerActive || foregroundResolveCount.get() > 0) && shouldYieldBackgroundToForeground()) {
                        if (targetGen >= 0L && seriesPreloadGeneration.get() != targetGen) break
                        delay(120L)
                    }
                    if (targetGen >= 0L && seriesPreloadGeneration.get() != targetGen) break
                    val resolved = resolvePlayableSource(vid, quality, seriesId = seriesId, isBackground = true)
                    if (!resolved.isLocalFile && resolved.cacheKey.isNotEmpty()) {
                        if (isStreamHeadCached(resolved)) {
                            warmStreamingCencPlan(resolved)
                            onEpisodeReady?.invoke(vid, resolved)
                        } else {
                            var ready: ResolvedMediaSource? = null
                            for (attempt in 0 until 3) {
                                if (targetGen >= 0L && seriesPreloadGeneration.get() != targetGen) break
                                var abortedByYield = false
                                ready = cacheStreamHeadWithFallback(
                                    source = resolved,
                                    cacheKeyToUpdate = key,
                                    shouldAbort = {
                                        val stale = targetGen >= 0L && seriesPreloadGeneration.get() != targetGen
                                        val yieldNow = shouldYieldBackgroundToForeground() && seriesPlayerActive
                                        if (!stale && yieldNow) abortedByYield = true
                                        stale || yieldNow
                                    }
                                )
                                if (ready != null || !abortedByYield || attempt == 2) break
                                while ((seriesPlayerActive || foregroundResolveCount.get() > 0) && shouldYieldBackgroundToForeground()) {
                                    if (targetGen >= 0L && seriesPreloadGeneration.get() != targetGen) break
                                    delay(150L)
                                }
                            }
                            if (ready != null) {
                                onEpisodeReady?.invoke(vid, ready)
                            }
                        }
                    } else {
                        onEpisodeReady?.invoke(vid, resolved)
                    }
                } catch (_: Throwable) {
                } finally {
                    activePreloads.remove(key)
                }
            }
        }
    }

    private suspend fun prepareEncryptedVariant(
        vid: String,
        quality: QualityPreference,
        variant: PlayVariant,
        shouldAbort: () -> Boolean = { false }
    ): ResolvedMediaSource {
        val lockKey = "${vid}_${quality.key}"
        return downloadMutexFor(lockKey).withLock {
            peekLocalFileSource(vid, quality.key)?.let { return@withLock it }
            if (shouldAbort()) throw DownloadAbortedException()
            if (!hasEnoughDiskSpace()) error("手机存储空间不足，请清理后重试")
            val keyHex = variant.contentKeyHex ?: error("缺少解密密钥")
            val outFile = cacheFile(vid, quality)
            val uid = UUID.randomUUID().toString().replace("-", "").take(8)
            val tmpEncrypted = File(cacheDir, "${lockKey}.${uid}.enc.tmp")
            val tmpDecrypted = File(cacheDir, "${lockKey}.${uid}.dec.tmp")
            try {
                val dlClient = httpClient.newBuilder()
                    .callTimeout(45, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .build()

                fun executeDownload(refererToSend: String): Int {
                    if (shouldAbort()) throw DownloadAbortedException()
                    val req = Request.Builder()
                        .url(variant.url)
                        .apply {
                            if (variant.userAgent.isNotEmpty()) header("User-Agent", variant.userAgent)
                            if (refererToSend.isNotEmpty()) header("Referer", refererToSend)
                        }
                        .get()
                        .build()
                    val call = dlClient.newCall(req)
                    return call.execute().use { resp ->
                        if (!resp.isSuccessful) return@use resp.code
                        val body = resp.body ?: error("媒体响应为空")
                        val len = body.contentLength()
                        if (len > MAX_EPISODE_BYTES) error("单集文件过大")
                        body.byteStream().use { input ->
                            tmpEncrypted.openOutputStreamEnsuringParent().use { output ->
                                val buf = ByteArray(16 * 1024)
                                var total = 0L
                                while (true) {
                                    if (shouldAbort()) {
                                        call.cancel()
                                        throw DownloadAbortedException()
                                    }
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    total += n
                                    if (total > MAX_EPISODE_BYTES) error("单集文件超过大小限制")
                                    output.write(buf, 0, n)
                                }
                            }
                        }
                        resp.code
                    }
                }

                var code = executeDownload(variant.referer)
                if (code == 403) {
                    val altReferer = if (variant.referer.isEmpty()) "https://novelquickapp.com/" else ""
                    code = executeDownload(altReferer)
                }
                if (shouldAbort()) throw DownloadAbortedException()
                if (code !in 200..299) error("媒体下载失败 (HTTP $code)")
                val keyBytes = ByteHelpers.hexToBytes(keyHex)
                Mp4CencDecryptor.decryptFile(tmpEncrypted, tmpDecrypted, keyBytes)
                ensureWritableDir(cacheDir)
                if (!tmpDecrypted.renameTo(outFile)) {
                    tmpDecrypted.copyTo(outFile, overwrite = true)
                    tmpDecrypted.delete()
                }
                outFile.setLastModified(System.currentTimeMillis())
                evictIfNeeded()
                ResolvedMediaSource(
                    uri = Uri.fromFile(outFile),
                    userAgent = variant.userAgent,
                    qualityLabel = variant.quality,
                    codec = variant.codec,
                    isLocalFile = true,
                    cacheKey = lockKey
                )
            } finally {
                if (tmpEncrypted.exists()) tmpEncrypted.delete()
                if (tmpDecrypted.exists()) tmpDecrypted.delete()
            }
        }
    }

    suspend fun downloadToLocalCache(
        vid: String,
        quality: QualityPreference,
        seriesId: String? = null,
        isBackground: Boolean = false,
        preResolved: ResolvedMediaSource? = null,
        shouldAbort: () -> Boolean = { false }
    ): ResolvedMediaSource? {
        peekLocalFileSource(vid, quality.key)?.let { return it }
        if (shouldAbort()) throw DownloadAbortedException()
        if (!hasEnoughDiskSpace()) return null
        val lockKey = "${vid}_${quality.key}"
        val resolved = preResolved ?: resolvePlayableSource(vid, quality, seriesId = seriesId, isBackground = isBackground)
        if (resolved.isLocalFile) return resolved
        if (shouldAbort()) throw DownloadAbortedException()

        val target = cacheFile(vid, quality)
        val candidates = listOf(resolved) + resolved.fallbackSources
        return withContext(Dispatchers.IO) {
            downloadMutexFor(lockKey).withLock {
                peekLocalFileSource(vid, quality.key)?.let { return@withLock it }
                val uid = UUID.randomUUID().toString().replace("-", "").take(8)
                val tmpRaw = File(cacheDir, "${lockKey}.${uid}.dl.tmp")
                val tmpDec = File(cacheDir, "${lockKey}.${uid}.dec.tmp")
                try {
                    for (cand in candidates) {
                        currentCoroutineContext().ensureActive()
                        if (shouldAbort()) throw DownloadAbortedException()
                        if (cand.isLocalFile) return@withLock cand

                        val ds = buildStreamCacheDataSourceFactory(cand, offlineDlHttpClient).createDataSource()
                        var aborted = false
                        val downloadedOk = try {
                            val spec = DataSpec.Builder()
                                .setUri(cand.uri)
                                .setKey(cand.cacheKey.ifBlank { lockKey })
                                .setPosition(0L)
                                .setLength(androidx.media3.common.C.LENGTH_UNSET.toLong())
                                .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                                .build()
                            val len = ds.open(spec)
                            if (len > MAX_EPISODE_BYTES) error("单集文件过大")
                            var total = 0L
                            tmpRaw.openOutputStreamEnsuringParent().use { output ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    if (shouldAbort()) {
                                        aborted = true
                                        break
                                    }
                                    if (isBackground && shouldYieldBackgroundToForeground()) {
                                        delay(60L)
                                    }
                                    val n = ds.read(buf, 0, buf.size)
                                    if (n <= 0) break
                                    total += n
                                    if (total > MAX_EPISODE_BYTES) error("单集文件超过大小限制")
                                    output.write(buf, 0, n)
                                }
                            }
                            !aborted && total > 8L * 1024L
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            if (shouldAbort()) aborted = true
                            false
                        } finally {
                            runCatching { ds.close() }
                        }

                        if (aborted) {
                            if (tmpRaw.exists()) tmpRaw.delete()
                            throw DownloadAbortedException()
                        }
                        if (downloadedOk) {
                            val finalTmp = if (cand.isEncryptedStream && cand.contentKeyHex.isNotEmpty()) {
                                val keyBytes = ByteHelpers.hexToBytes(cand.contentKeyHex)
                                Mp4CencDecryptor.decryptFile(tmpRaw, tmpDec, keyBytes)
                                tmpRaw.delete()
                                tmpDec
                            } else {
                                tmpRaw
                            }
                            ensureWritableDir(cacheDir)
                            if (!finalTmp.renameTo(target)) {
                                finalTmp.copyTo(target, overwrite = true)
                                finalTmp.delete()
                            }
                            target.setLastModified(System.currentTimeMillis())
                            evictIfNeeded()
                            return@withLock peekLocalFileSource(vid, quality.key)
                        }
                        if (tmpRaw.exists()) tmpRaw.delete()
                        if (tmpDec.exists()) tmpDec.delete()
                    }
                    null
                } finally {
                    if (tmpRaw.exists()) tmpRaw.delete()
                    if (tmpDec.exists()) tmpDec.delete()
                }
            }
        }
    }

    fun pauseRollingFeedPrecache() {
        val gen = rollingPlanGeneration.incrementAndGet()
        latestRollingPlan = latestRollingPlan?.let { prev ->
            RollingPrecachePlan(
                generation = gen,
                channelKey = prev.channelKey,
                candidates = prev.candidates,
                settings = prev.settings,
                localStore = prev.localStore,
                excludedIds = prev.excludedIds,
                persistWarmStore = prev.persistWarmStore,
                enabled = false,
                onImmediateNextReady = null
            )
        }
    }

    private fun isPlanEnabled(plan: RollingPrecachePlan?): Boolean {
        if (plan == null || !plan.enabled || seriesPlayerActive || !plan.settings.preloadNextEpisode) return false
        if (plan.settings.wifiOnlyPreload && !isOnWifi()) return false
        return true
    }

    private fun isPlanActive(plan: RollingPrecachePlan?, requiredGeneration: Long? = null): Boolean {
        if (!isPlanEnabled(plan)) return false
        if (requiredGeneration != null && plan!!.generation != requiredGeneration) return false
        return true
    }

    private fun isSeriesWantedInLatestPlan(seriesId: String, targetCount: Int): Boolean {
        val plan = latestRollingPlan ?: return false
        if (!isPlanEnabled(plan)) return false
        return plan.candidates.take(targetCount + 4).any { it.seriesId == seriesId }
    }

    private suspend fun maybePersistWarmEntry(
        plan: RollingPrecachePlan,
        cand: DramaSummary,
        vid: String,
        quality: QualityPreference,
        existingDetail: DramaDetail? = null
    ): DramaDetail? {
        if (!plan.persistWarmStore || vid.isBlank() || !hasLocalFile(vid, quality.key)) {
            return existingDetail
        }
        val sid = cand.seriesId
        val prefs = plan.localStore.feedPreferences.value
        val blockedTags = prefs.dislikedTags.asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toHashSet()
        if (sid in plan.localStore.activeSeenIds() ||
            sid in prefs.dislikedSeriesIds ||
            (blockedTags.isNotEmpty() && HomeFeedPolicy.matchesAnyDislikedTag(cand, blockedTags)) ||
            plan.localStore.history.value.any { it.seriesId == sid } ||
            plan.localStore.favorites.value.any { it.seriesId == sid }
        ) {
            return existingDetail
        }
        val detail = existingDetail
            ?: api.peekSeriesDetail(sid)
            ?: runCatching { api.fetchSeriesDetail(sid, anonymous = true) }.getOrNull()
        val epIdx = detail?.episodes?.firstOrNull { it.vid == vid }?.index
            ?: cand.initialEpisodeIndex
        plan.localStore.upsertWarmFeedEntry(
            WarmFeedEntry(
                summary = cand,
                detail = detail,
                vid = vid,
                episodeIndex = epIdx,
                qualityKey = quality.key,
                accountKey = plan.localStore.activeAccountKey()
            )
        )
        return detail
    }

    fun scheduleRollingFeedPrecache(
        channelKey: String,
        candidates: List<DramaSummary>,
        settings: UserSettings,
        localStore: LocalStore,
        excludedIds: Set<String>,
        persistWarmStore: Boolean,
        enabled: Boolean = true,
        onImmediateNextReady: ((seriesId: String, media: ResolvedMediaSource, detail: DramaDetail?, episodeIndex: Int) -> Unit)? = null
    ) {
        val gen = rollingPlanGeneration.incrementAndGet()
        latestRollingPlan = RollingPrecachePlan(
            generation = gen,
            channelKey = channelKey,
            candidates = candidates,
            settings = settings,
            localStore = localStore,
            excludedIds = excludedIds,
            persistWarmStore = persistWarmStore,
            enabled = enabled,
            onImmediateNextReady = onImmediateNextReady
        )
        if (!enabled || seriesPlayerActive || !settings.preloadNextEpisode || (settings.wifiOnlyPreload && !isOnWifi())) {
            return
        }
        launchRollingPrecacheWorker()
    }

    private fun launchRollingPrecacheWorker() {
        rollingWorkerRescanRequested.set(true)
        if (!rollingWorkerRunning.compareAndSet(false, true)) return

        scope.launch {
            try {
                runRollingPrecacheLoop()
            } finally {
                rollingWorkerRunning.set(false)
                if (rollingWorkerRescanRequested.getAndSet(false) && isPlanEnabled(latestRollingPlan)) {
                    launchRollingPrecacheWorker()
                }
            }
        }
    }

    private suspend fun runRollingPrecacheLoop() {
        var lastPruneAtMs = 0L
        val notifiedImmediateNextKeys = ConcurrentHashMap.newKeySet<String>()

        while (true) {
            rollingWorkerRescanRequested.set(false)
            val initialPlan = latestRollingPlan
            if (!isPlanEnabled(initialPlan)) {
                if (rollingWorkerRescanRequested.get() && isPlanEnabled(latestRollingPlan)) continue
                break
            }

            while (shouldYieldBackgroundToForeground()) {
                delay(180L)
                if (!isPlanEnabled(latestRollingPlan)) break
            }
            val activePlan = latestRollingPlan
            if (!isPlanEnabled(activePlan) || activePlan == null) break

            val isWifi = isOnWifi()
            val targetCount = computeRollingPrecacheTargetCount(
                isWifi = isWifi,
                wifiOnlyPreload = activePlan.settings.wifiOnlyPreload,
                preloadEnabled = activePlan.settings.preloadNextEpisode
            )
            if (targetCount <= 0) break

            val fullLocalCount = computeFullLocalAheadCount(
                isWifi = isWifi,
                wifiOnlyPreload = activePlan.settings.wifiOnlyPreload,
                preloadEnabled = activePlan.settings.preloadNextEpisode
            )
            val quality = effectiveQuality(activePlan.settings, isWifi)

            if (activePlan.persistWarmStore && System.currentTimeMillis() - lastPruneAtMs > 5_000L) {
                lastPruneAtMs = System.currentTimeMillis()
                val pruneExcluded = buildSet {
                    addAll(activePlan.localStore.activeSeenIds())
                    addAll(activePlan.localStore.feedPreferences.value.dislikedSeriesIds)
                    for (h in activePlan.localStore.history.value) add(h.seriesId)
                    for (f in activePlan.localStore.favorites.value) add(f.seriesId)
                }
                activePlan.localStore.pruneWarmFeedEntriesForAccount(
                    accountKey = activePlan.localStore.activeAccountKey(),
                    excludedIds = pruneExcluded
                ) { entry ->
                    hasLocalFile(entry.vid, entry.qualityKey)
                }
            }

            fun computeTargetsForPlan(plan: RollingPrecachePlan): List<RollingPrecacheTarget> {
                val blockedIds = plan.localStore.feedPreferences.value.dislikedSeriesIds.toHashSet()
                return selectRollingPrecacheTargets(
                    upcomingCandidates = plan.candidates,
                    excludedSeriesIds = blockedIds,
                    failedSeriesIds = warmFailedCooldown.activeFailedIds(),
                    targetCount = targetCount,
                    fullLocalAheadCount = fullLocalCount
                )
            }

            if (computeTargetsForPlan(activePlan).isEmpty()) {
                if (rollingWorkerRescanRequested.get() && isPlanEnabled(latestRollingPlan)) continue
                break
            }

            fun notifyIfImmediateNext(
                plan: RollingPrecachePlan,
                sid: String,
                media: ResolvedMediaSource,
                detail: DramaDetail?,
                vid: String,
                fallbackEpIdx: Int
            ) {
                if (plan.candidates.firstOrNull()?.seriesId == sid) {
                    val notifyKey = "${plan.generation}:$sid:${quality.key}:${media.isLocalFile}"
                    if (notifiedImmediateNextKeys.add(notifyKey)) {
                        val epIdx = detail?.episodes?.firstOrNull { it.vid == vid }?.index ?: fallbackEpIdx
                        plan.onImmediateNextReady?.invoke(sid, media, detail, epIdx)
                    }
                }
            }

            // Stage 1: Dynamic-priority 2-way concurrent playable & encrypted-MP4 precache
            val attemptedStage1 = ConcurrentHashMap.newKeySet<String>()
            val pickLock1 = Any()
            fun pollStage1Target(): Pair<RollingPrecachePlan, RollingPrecacheTarget>? = synchronized(pickLock1) {
                val planNow = latestRollingPlan ?: return@synchronized null
                if (!isPlanEnabled(planNow)) return@synchronized null
                val nextTarget = computeTargetsForPlan(planNow).firstOrNull { target ->
                    target.summary.seriesId != activeForegroundSeriesId &&
                        attemptedStage1.add(target.summary.seriesId)
                } ?: return@synchronized null
                planNow to nextTarget
            }

            coroutineScope {
                (0 until 2).map {
                    async {
                        while (isPlanEnabled(latestRollingPlan)) {
                            while (shouldYieldBackgroundToForeground()) {
                                delay(180L)
                                if (!isPlanEnabled(latestRollingPlan)) return@async
                            }
                            val picked = pollStage1Target() ?: break
                            val planNow = picked.first
                            val target = picked.second
                            val cand = target.summary
                            val sid = cand.seriesId

                            var detail = api.peekSeriesDetail(sid)
                            val vid = cand.initialVid.ifBlank {
                                if (detail == null) {
                                    detail = runCatching { api.fetchSeriesDetail(sid, anonymous = true) }.getOrNull()
                                }
                                detail?.episodes?.getOrNull((cand.initialEpisodeIndex - 1).coerceAtLeast(0))?.vid
                                    ?: detail?.episodes?.firstOrNull()?.vid
                                    ?: ""
                            }
                            if (vid.isBlank()) {
                                warmFailedCooldown.markFailed(sid)
                                continue
                            }

                            val localMedia = peekLocalFileSource(vid, quality.key)
                            if (localMedia != null) {
                                val latest = latestRollingPlan ?: planNow
                                detail = maybePersistWarmEntry(latest, cand, vid, quality, detail)
                                notifyIfImmediateNext(latest, sid, localMedia, detail, vid, cand.initialEpisodeIndex)
                                continue
                            }

                            val mem = peekResolvedSource(vid, quality)
                            if (mem != null && !mem.isLocalFile && isStreamHeadCached(mem)) {
                                warmStreamingCencPlan(mem)
                                val latest = latestRollingPlan ?: planNow
                                notifyIfImmediateNext(latest, sid, mem, detail, vid, cand.initialEpisodeIndex)
                                continue
                            }

                            val resolved = try {
                                resolvePlayableSource(
                                    vid = vid,
                                    quality = quality,
                                    seriesId = sid,
                                    isBackground = true,
                                    allowEncryptedDownload = true,
                                    encryptedShouldAbort = {
                                        !isPlanEnabled(latestRollingPlan) ||
                                            (activeForegroundSeriesId != sid && !isSeriesWantedInLatestPlan(sid, targetCount))
                                    }
                                )
                            } catch (_: DownloadAbortedException) {
                                continue
                            } catch (_: Throwable) {
                                null
                            }

                            if (resolved == null) {
                                if (activeForegroundSeriesId != sid) {
                                    warmFailedCooldown.markFailed(sid)
                                }
                                continue
                            }

                            val latest = latestRollingPlan ?: planNow
                            if (resolved.isLocalFile) {
                                detail = maybePersistWarmEntry(latest, cand, vid, quality, detail)
                                notifyIfImmediateNext(latest, sid, resolved, detail, vid, cand.initialEpisodeIndex)
                            } else {
                                val cachedHead = cacheStreamHeadWithFallback(
                                    source = resolved,
                                    cacheKeyToUpdate = "${vid}_${quality.key}",
                                    shouldAbort = {
                                        !isPlanEnabled(latestRollingPlan) ||
                                            (activeForegroundSeriesId != sid && !isSeriesWantedInLatestPlan(sid, targetCount))
                                    }
                                )
                                if (cachedHead == null) {
                                    if (isPlanEnabled(latestRollingPlan)) {
                                        warmFailedCooldown.markFailed(sid)
                                    }
                                } else {
                                    notifyIfImmediateNext(latest, sid, cachedHead, detail, vid, cand.initialEpisodeIndex)
                                }
                            }
                        }
                    }
                }.awaitAll()
            }

            if (!isPlanEnabled(latestRollingPlan)) break

            // Stage 2: Full local MP4 warm cache for plain streams within fullLocalCount window
            val attemptedStage2 = ConcurrentHashMap.newKeySet<String>()
            while (isPlanEnabled(latestRollingPlan)) {
                while (shouldYieldBackgroundToForeground()) {
                    delay(200L)
                    if (!isPlanEnabled(latestRollingPlan)) break
                }
                val planNow = latestRollingPlan ?: break
                if (!isPlanEnabled(planNow)) break

                val target = computeTargetsForPlan(planNow)
                    .take(fullLocalCount)
                    .firstOrNull { t ->
                        t.summary.seriesId != activeForegroundSeriesId &&
                            !fullDownloadFailedCooldown.isInCooldown(t.summary.seriesId) &&
                            attemptedStage2.add(t.summary.seriesId)
                    } ?: break

                val cand = target.summary
                val sid = cand.seriesId
                var detail = api.peekSeriesDetail(sid)
                val vid = cand.initialVid.ifBlank {
                    if (detail == null) {
                        detail = runCatching { api.fetchSeriesDetail(sid, anonymous = true) }.getOrNull()
                    }
                    detail?.episodes?.getOrNull((cand.initialEpisodeIndex - 1).coerceAtLeast(0))?.vid
                        ?: detail?.episodes?.firstOrNull()?.vid
                        ?: ""
                }
                if (vid.isBlank()) {
                    fullDownloadFailedCooldown.markFailed(sid)
                    continue
                }

                if (hasLocalFile(vid, quality.key)) {
                    val latest = latestRollingPlan ?: planNow
                    val localMedia = peekLocalFileSource(vid, quality.key)
                    detail = maybePersistWarmEntry(latest, cand, vid, quality, detail)
                    if (localMedia != null) {
                        notifyIfImmediateNext(latest, sid, localMedia, detail, vid, cand.initialEpisodeIndex)
                    }
                    continue
                }

                val mem = peekResolvedSource(vid, quality)
                var aborted = false
                val localResult = try {
                    downloadToLocalCache(
                        vid = vid,
                        quality = quality,
                        seriesId = sid,
                        isBackground = true,
                        preResolved = mem,
                        shouldAbort = {
                            !isPlanEnabled(latestRollingPlan) ||
                                (activeForegroundSeriesId != sid && !isSeriesWantedInLatestPlan(sid, fullLocalCount))
                        }
                    )
                } catch (_: DownloadAbortedException) {
                    aborted = true
                    null
                } catch (_: Throwable) {
                    null
                }

                if (aborted) {
                    if (!isPlanEnabled(latestRollingPlan)) break
                    continue
                }
                if (localResult == null) {
                    if (activeForegroundSeriesId != sid) {
                        fullDownloadFailedCooldown.markFailed(sid)
                    }
                    continue
                }
                val latest = latestRollingPlan ?: planNow
                if (localResult.isLocalFile) {
                    detail = maybePersistWarmEntry(latest, cand, vid, quality, detail)
                    notifyIfImmediateNext(latest, sid, localResult, detail, vid, cand.initialEpisodeIndex)
                }
                delay(120L)
            }

            if (rollingWorkerRescanRequested.get() && isPlanEnabled(latestRollingPlan)) {
                continue
            }
            break
        }
    }

    fun enqueueOfflineBatch(
        seriesId: String,
        episodes: List<EpisodeItem>,
        quality: QualityPreference,
        localStore: LocalStore
    ) {
        if (seriesId.isBlank() || episodes.isEmpty()) return
        offlineJobs.remove(seriesId)?.cancel()
        val job = scope.launch {
            val total = episodes.size
            var done = 0
            var failed = 0
            val sem = Semaphore(2)
            _offlineBatchStatus.value = _offlineBatchStatus.value + (
                seriesId to OfflineBatchProgress(seriesId, total, 0, 0, active = true)
                )
            try {
                val pins = mutableListOf<OfflinePinEntry>()
                for (ep in episodes) {
                    currentCoroutineContext().ensureActive()
                    val ok = sem.withPermit {
                        if (hasLocalFile(ep.vid, quality.key)) {
                            true
                        } else {
                            runCatching {
                                downloadToLocalCache(
                                    vid = ep.vid,
                                    quality = quality,
                                    seriesId = seriesId,
                                    isBackground = true
                                )?.isLocalFile == true
                            }.getOrDefault(false)
                        }
                    }
                    if (ok) {
                        done++
                        pins.add(
                            OfflinePinEntry(
                                seriesId = seriesId,
                                vid = ep.vid,
                                qualityKey = quality.key,
                                episodeIndex = ep.index
                            )
                        )
                        localStore.addOfflinePins(listOf(pins.last()))
                    } else {
                        failed++
                    }
                    _offlineBatchStatus.value = _offlineBatchStatus.value + (
                        seriesId to OfflineBatchProgress(seriesId, total, done, failed, active = true)
                        )
                }
            } finally {
                _offlineBatchStatus.value = _offlineBatchStatus.value + (
                    seriesId to OfflineBatchProgress(seriesId, total, done, failed, active = false)
                    )
                offlineJobs.remove(seriesId)
            }
        }
        offlineJobs[seriesId] = job
    }

    fun cancelOfflineBatch(seriesId: String) {
        offlineJobs.remove(seriesId)?.cancel()
        val cur = _offlineBatchStatus.value[seriesId]
        if (cur != null) {
            _offlineBatchStatus.value = _offlineBatchStatus.value + (seriesId to cur.copy(active = false))
        }
    }

    fun getCacheSizeBytes(): Long {
        val decryptedBytes = cacheDir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
        val streamBytes = runCatching { streamCache.cacheSpace }.getOrDefault(0L)
        val imageBytes = File(appContext.cacheDir, "image_cache")
            .walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
        return decryptedBytes + streamBytes + imageBytes
    }

    fun clearAllCache(includeOffline: Boolean = true) {
        pauseRollingFeedPrecache()
        if (includeOffline) {
            offlineJobs.values.forEach { it.cancel() }
            offlineJobs.clear()
            _offlineBatchStatus.value = emptyMap()
        }
        val activePlaying = activePlayingCacheFilenames.toSet()
        val pinned = if (includeOffline) emptySet() else offlinePinnedFilenamesProvider()
        val protectedNow = activePlaying + pinned
        cacheDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name !in protectedNow) f.delete()
        }
        File(appContext.cacheDir, "image_cache").takeIf { it.exists() }?.deleteRecursively()
        File(appContext.cacheDir, "updates").listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".tmp") || f.name.endsWith(".part.apk"))) f.delete()
        }
        resolvedSourceCache.clear()
        verifiedStreamHeadKeys.clear()
        cencPlanCache.clear()
        warmFailedCooldown.clearAll()
        fullDownloadFailedCooldown.clearAll()
        activeCacheWriterCancels.values.toList().forEach { set ->
            synchronized(set) { set.toList() }.forEach { runCatching { it() } }
        }
        runCatching {
            for (k in streamCache.keys.toList()) {
                val fn = if (k.endsWith(".mp4")) k else "$k.mp4"
                if (fn !in protectedNow) {
                    runCatching { streamCache.removeResource(k) }
                }
            }
        }
    }

    private fun evictIfNeeded() {
        synchronized(evictLock) {
            val files = cacheDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".mp4") }
                ?.sortedBy { it.lastModified() }
                ?: return
            val offlineNames = offlinePinnedFilenamesProvider()
            val protectedNames = protectedCacheFilenamesProvider() + activePlayingCacheFilenames

            val offlineFiles = files.filter { it.name in offlineNames }
            var offlineTotal = offlineFiles.sumOf { it.length() }
            if (offlineTotal > MAX_OFFLINE_PINNED_BYTES) {
                for (f in offlineFiles) {
                    if (offlineTotal <= MAX_OFFLINE_PINNED_BYTES) break
                    if (f.name in activePlayingCacheFilenames) continue
                    val sz = f.length()
                    if (f.delete()) offlineTotal -= sz
                }
            }

            val regularPoolFiles = files.filter { it.name !in offlineNames }
            var regularTotal = regularPoolFiles.sumOf { it.length() }
            if (regularTotal <= MAX_DECRYPTED_BYTES) return

            val (protectedRegular, evictableRegular) = regularPoolFiles.partition { it.name in protectedNames }
            for (f in evictableRegular + protectedRegular) {
                if (regularTotal <= MAX_DECRYPTED_BYTES) break
                if (f.name in activePlayingCacheFilenames) continue
                val sz = f.length()
                if (f.delete()) regularTotal -= sz
            }
        }
    }
}
