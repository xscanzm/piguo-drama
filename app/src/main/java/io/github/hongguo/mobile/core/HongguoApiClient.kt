// SPDX-License-Identifier: GPL-3.0-only
// Port of jackotom/hongguo-drama App/Web catalog, search, detail & playback APIs.
package io.github.hongguo.mobile.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class WebFeedRateLimitException(
    val retryAfterSec: Int,
    message: String
) : RuntimeException(message)

internal fun playVariantPixels(v: PlayVariant): Int {
    if (v.width > 0 && v.height > 0) return minOf(v.width, v.height)
    return Regex("\\d+").find(v.quality)?.value?.toIntOrNull() ?: 0
}

internal fun playVariantCodecRank(codec: String): Int = when (codec.lowercase()) {
    "h264", "avc", "avc1" -> 0
    "hevc", "h265", "h265_hvc1", "hvc1", "hev1", "bytevc1" -> 1
    else -> 2
}

internal fun rankPlayVariants(
    variants: List<PlayVariant>,
    preferredQuality: QualityPreference
): List<PlayVariant> {
    if (variants.size <= 1) return variants
    val targetMinPx = preferredQuality.targetPixels
    if (preferredQuality == QualityPreference.AUTO || targetMinPx <= 0) {
        return variants.sortedWith(
            compareBy<PlayVariant>(
                { v ->
                    val px = playVariantPixels(v)
                    val isWatchable = px == 0 || px > 360
                    when {
                        v.contentKeyHex.isNullOrEmpty() && isWatchable -> 0
                        !v.contentKeyHex.isNullOrEmpty() && isWatchable -> 1
                        v.contentKeyHex.isNullOrEmpty() -> 2
                        else -> 3
                    }
                },
                { v -> playVariantCodecRank(v.codec) }
            ).thenByDescending { playVariantPixels(it) }
        )
    }
    return variants.sortedWith(
        compareBy<PlayVariant>(
            { v -> playVariantPixels(v) <= 0 },
            { v -> kotlin.math.abs(playVariantPixels(v) - targetMinPx) / 240 },
            { v -> if (v.contentKeyHex.isNullOrEmpty()) 0 else 1 },
            { v -> kotlin.math.abs(playVariantPixels(v) - targetMinPx) }
        )
            .thenByDescending { playVariantPixels(it) >= targetMinPx }
            .thenBy { playVariantCodecRank(it.codec) }
    )
}

internal fun canReusePrefetchedVariants(
    variants: List<PlayVariant>,
    preferredQuality: QualityPreference
): Boolean {
    if (variants.isEmpty()) return false
    if (preferredQuality == QualityPreference.AUTO || preferredQuality.targetPixels <= 0) return true
    val ranked = rankPlayVariants(variants, preferredQuality)
    val topPx = playVariantPixels(ranked.first())
    if (topPx > 0 && kotlin.math.abs(topPx - preferredQuality.targetPixels) <= 240) {
        return true
    }
    return variants.map { playVariantPixels(it) }.filter { it > 0 }.distinct().size >= 2
}

internal class PlaybackHostSelector {
    private data class HostHealth(
        val lastSuccessAtMs: Long = 0L,
        val lastLatencyMs: Long = 0L,
        val consecutiveFailures: Int = 0,
        val cooldownUntilMs: Long = 0L
    )

    private val stats = ConcurrentHashMap<String, HostHealth>()

    fun recordSuccess(host: String, latencyMs: Long, nowMs: Long = System.currentTimeMillis()) {
        val clean = host.trim()
        if (clean.isEmpty()) return
        val clampedLatency = latencyMs.coerceAtLeast(1L)
        stats.compute(clean) { _, prev ->
            val ema = if (prev != null && prev.lastSuccessAtMs > 0L) {
                (prev.lastLatencyMs * 2L + clampedLatency) / 3L
            } else {
                clampedLatency
            }
            HostHealth(
                lastSuccessAtMs = nowMs,
                lastLatencyMs = ema,
                consecutiveFailures = 0,
                cooldownUntilMs = 0L
            )
        }
    }

    fun recordFailure(host: String, nowMs: Long = System.currentTimeMillis()) {
        val clean = host.trim()
        if (clean.isEmpty()) return
        stats.compute(clean) { _, prev ->
            val fails = ((prev?.consecutiveFailures ?: 0) + 1).coerceAtMost(5)
            val backoffMs = when (fails) {
                1 -> 30_000L
                2 -> 60_000L
                else -> 120_000L
            }
            HostHealth(
                lastSuccessAtMs = prev?.lastSuccessAtMs ?: 0L,
                lastLatencyMs = prev?.lastLatencyMs ?: Long.MAX_VALUE,
                consecutiveFailures = fails,
                cooldownUntilMs = nowMs + backoffMs
            )
        }
    }

    fun orderedHosts(baseHosts: List<String>, limit: Int, nowMs: Long = System.currentTimeMillis()): List<String> {
        if (baseHosts.isEmpty() || limit <= 0) return emptyList()
        return baseHosts.distinct().withIndex()
            .sortedWith { a, b ->
                val sa = stats[a.value]
                val sb = stats[b.value]
                val aCool = (sa?.cooldownUntilMs ?: 0L) > nowMs
                val bCool = (sb?.cooldownUntilMs ?: 0L) > nowMs
                if (aCool != bCool) return@sortedWith if (aCool) 1 else -1
                if (!aCool) {
                    val aTested = (sa?.lastSuccessAtMs ?: 0L) > 0L
                    val bTested = (sb?.lastSuccessAtMs ?: 0L) > 0L
                    if (aTested != bTested) return@sortedWith if (aTested) -1 else 1
                    if (aTested) {
                        val latCmp = sa!!.lastLatencyMs.compareTo(sb!!.lastLatencyMs)
                        if (latCmp != 0) return@sortedWith latCmp
                    }
                    return@sortedWith a.index.compareTo(b.index)
                }
                val failCmp = (sa?.consecutiveFailures ?: 0).compareTo(sb?.consecutiveFailures ?: 0)
                if (failCmp != 0) return@sortedWith failCmp
                val untilCmp = (sa?.cooldownUntilMs ?: 0L).compareTo(sb?.cooldownUntilMs ?: 0L)
                if (untilCmp != 0) return@sortedWith untilCmp
                a.index.compareTo(b.index)
            }
            .take(limit)
            .map { it.value }
    }
}

class HongguoApiClient(
    val httpClient: OkHttpClient,
    private val ratingCacheFile: java.io.File? = null,
    private val deviceIdentityFile: java.io.File? = null,
    private val authSessionProvider: () -> AuthSession? = { null },
    private val guestWebCookiesLoader: () -> Map<String, String> = { emptyMap() },
    private val guestWebCookiesSaver: (Map<String, String>) -> Unit = {}
) {
    companion object {
        private const val SITE = "https://hongguoduanju.com"
        private const val WEB_FEED_API = "$SITE/api/home/feed"
        private const val WEB_FEED_TAB_URL = "$SITE/?tab=feed"
        private const val WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
        internal const val WEB_FEED_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val CATEGORY_API = "/reading/distribution/category/landpage/v/"
        private const val RANK_API = "/reading/bookapi/bookmall/cell/change/v"
        private const val FEED_RECOMMEND_API = "/reading/bookapi/bookmall/cell/change/v1/"
        private const val FEEDBACK_API = "/reading/playlet/shortbuy_api/feedback/v1/"
        private const val FEED_RECOMMEND_CELL_ID = "6952850996422770718"
        private const val WEB_FEED_COUNT = 20
        private const val MAX_WEB_SHOWN_IDS_SENT = 100
        private const val MAX_WEB_SHOWN_IDS_KEPT = 200
        private const val HOT_MIX_REAL_KEY = "hot-mix-real"
        private const val HOT_MIX_COMIC_KEY = "hot-mix-comic"
        private const val HOT_MIX_AI_KEY = "hot-mix-ai"
        private val PROTECTED_AUTH_COOKIE_NAMES = setOf(
            "sessionid",
            "sessionid_ss",
            "sid_guard",
            "sid_tt",
            "uid_tt",
            "uid_tt_ss",
            "odin_tt"
        )

        private val CATEGORIES = mapOf(
            "real-drama" to ("default" to "short_play"),
            "comic-drama" to ("comic_series" to "comic_series"),
            "ai-drama" to ("ai_series" to "ai_series")
        )
        private val RANKS = mapOf(
            "hot-drama" to ("all" to "ranklist_hot_play_sc"),
            "new-drama-rank" to ("all" to "ranklist_new_rank_sc"),
            "hot-real-drama" to ("human" to "human_hot_play"),
            "hot-comic-drama" to ("comic_series_rank" to "comic_series_hot_play"),
            "hot-ai-drama" to ("ai_playlet" to "ai_playlet_hot_play")
        )
        private val FEED_SELECTORS = mapOf(
            "hot-drama" to "all",
            "real-drama" to "playlet",
            "comic-drama" to "motion_comic",
            "ai-drama" to "ai_playlet"
        )
        private val WEB_FEED_CONTENT_TYPES = mapOf<String, Int?>(
            "hot-drama" to null,
            "real-drama" to 1,
            "comic-drama" to 3,
            "ai-drama" to 4
        )
        private val API_DOMAINS = listOf("fqnovel.com", "snssdk.com")
        private val MEDIA_DOMAINS = listOf("qznovelvod.com", "fqnovelvod.com", "douyinvod.com")
        private val WEB_MEDIA_DOMAINS = listOf("hongguoduanju.com", "qznovelvod.com", "fqnovelvod.com", "douyinvod.com")
        private val IMAGE_HTTPS_UPGRADE_DOMAINS = listOf(
            "byteimg.com",
            "fqnovelpic.com",
            "snssdk.com",
            "douyinpic.com",
            "pstatp.com",
            "hongguoduanju.com"
        )
        private val VOD_FALLBACK_DOMAINS = listOf(
            "fqnovel.com",
            "snssdk.com",
            "bytedanceapi.com",
            "bytevod.com",
            "douyinvod.com",
            "qznovelvod.com",
            "fqnovelvod.com"
        )
    }

    val registrar = DeviceRegistrar(httpClient, deviceIdentityFile)
    val ratingCache = OfficialRatingCache(ratingCacheFile)
    val consumptionTracker = FeedConsumptionTracker()
    private val playbackMutex = Mutex()
    private var playbackReadyAtMs = 0L
    private val foregroundPlaybackWaiters = java.util.concurrent.atomic.AtomicInteger(0)
    private val playbackHostSelector = PlaybackHostSelector()
    private val detailThrottleMutex = Mutex()
    @Volatile
    private var detailReadyAtMs = 0L

    private data class CursorState(val offset: Int, val sessionId: String)
    private data class WebFeedSessionState(
        var sessionId: String = "",
        var identityVersion: String = "",
        var hasMore: Boolean = true,
        val shownEntryIds: LinkedHashSet<String> = LinkedHashSet()
    )

    private data class HotMixBuffer(
        var real: List<DramaSummary> = emptyList(),
        var comic: List<DramaSummary> = emptyList(),
        var ai: List<DramaSummary> = emptyList()
    )

    private val catalogCursors = ConcurrentHashMap<String, MutableMap<Int, CursorState>>()
    private val recommendCursors = ConcurrentHashMap<String, MutableMap<Int, CursorState>>()
    private val appFallbackNextCursor = ConcurrentHashMap<String, CursorState>()
    private val webFeedSessions = ConcurrentHashMap<String, WebFeedSessionState>()
    private val globalShownEntryIds = LinkedHashSet<String>()
    private val globalFallbackSeenIds = LinkedHashSet<String>()
    private val appFallbackSeenIds = ConcurrentHashMap<String, LinkedHashSet<String>>()
    private val dislikedSeriesIdsForFallback = LinkedHashSet<String>()
    private val hotMixBufferLock = Any()
    private val hotMixBuffer = HotMixBuffer()
    private val guestWebCookieJar = ConcurrentHashMap<String, String>()
    @Volatile
    private var guestCookiesLoaded = false
    private val guestCookieLock = Any()
    private val webBootstrapMutex = Mutex()
    private val prefetchedVariantsCache = ConcurrentHashMap<String, Pair<Long, List<PlayVariant>>>()
    private val catalogGenres = ConcurrentHashMap<String, List<GenreItem>>()
    private val catalogFilterGroups = ConcurrentHashMap<String, List<CatalogFilterGroup>>()
    private val detailCache = ConcurrentHashMap<String, Pair<Long, DramaDetail>>()

    private fun <V> pruneTimedCache(
        map: ConcurrentHashMap<String, Pair<Long, V>>,
        maxEntries: Int,
        isExpired: (Long, Long) -> Boolean
    ) {
        if (map.size <= maxEntries) return
        val now = System.currentTimeMillis()
        val it = map.entries.iterator()
        while (it.hasNext()) {
            if (isExpired(it.next().value.first, now)) it.remove()
        }
        if (map.size > maxEntries) {
            val surplus = map.size - maxEntries
            map.entries
                .sortedBy { it.value.first }
                .take(surplus)
                .forEach { map.remove(it.key) }
        }
    }

    fun trimMemoryCaches() {
        pruneTimedCache(detailCache, 30) { expiresAt, now -> expiresAt <= now }
        pruneTimedCache(prefetchedVariantsCache, 30) { createdAt, now -> now - createdAt >= 10 * 60_000L }
    }

    private fun currentCookieHeader(): String? =
        authSessionProvider()?.cookieHeader?.takeIf { it.isNotBlank() }

    suspend fun activeIdentity(forceFreshAnonymous: Boolean = false, bypassCooldown: Boolean = false): DeviceIdentity {
        val session = authSessionProvider()
        if (!forceFreshAnonymous && session != null &&
            session.deviceId.isNotBlank() && session.iid.isNotBlank() && session.cdid.isNotBlank()
        ) {
            return DeviceIdentity(session.deviceId, session.iid, session.cdid)
        }
        return registrar.getOrRegister(forceFresh = forceFreshAnonymous, bypassCooldown = bypassCooldown)
    }

    // ---- Helpers ----

    private fun cleanTitle(value: String?): String = (value ?: "")
        .replace(Regex("<[^>]*>"), "")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#039;", "'")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun cleanUrl(value: String?): String = (value ?: "")
        .trim()
        .replace("\\/", "/")
        .replace("\\u002F", "/", ignoreCase = true)
        .replace("\\u0026", "&", ignoreCase = true)
        .replace("&amp;", "&")

    internal fun compatibleCover(raw: String?): String {
        val url = cleanUrl(raw)
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return ""
        val parsed = url.toHttpUrlOrNull() ?: return ""
        val host = parsed.host.lowercase()
        val normalizedUrl = if (parsed.scheme.equals("http", ignoreCase = true)) {
            val canUpgrade = IMAGE_HTTPS_UPGRADE_DOMAINS.any { d -> host == d || host.endsWith(".$d") }
            if (!canUpgrade) return ""
            parsed.newBuilder().scheme("https").build().toString()
        } else {
            parsed.toString()
        }
        if (parsed.encodedPath.endsWith(".heic", ignoreCase = true)) {
            if ((host == "fqnovelpic.com" || host.endsWith(".fqnovelpic.com") ||
                    host == "byteimg.com" || host.endsWith(".byteimg.com")) &&
                parsed.encodedPath.startsWith("/novel-pic/") &&
                parsed.encodedPath.contains("~")
            ) {
                val basePath = parsed.encodedPath.substringBefore("~")
                return "https://p3-novel.byteimg.com$basePath~tplv-shrink:640:0.image"
            }
            return ""
        }
        return normalizedUrl
    }

    private fun checkDomain(rawUrl: String, allowedDomains: List<String>): String {
        val parsed = rawUrl.toHttpUrlOrNull() ?: error("地址格式无效")
        require(parsed.scheme == "https" && parsed.username.isEmpty() && parsed.password.isEmpty()) {
            "不受支持的协议或地址"
        }
        val host = parsed.host.lowercase()
        val ok = allowedDomains.any { d -> host == d || host.endsWith(".$d") }
        require(ok) { "返回了不受支持的服务域名: $host" }
        return parsed.toString()
    }

    private fun executeSignedJson(
        signed: MetadataSignedRequest,
        method: String = "GET",
        timeoutMs: Long = 10_000L,
        preserveLargeFields: List<String> = emptyList()
    ): JSONObject {
        val url = checkDomain(signed.url, API_DOMAINS)
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in signed.headers) {
            reqBuilder.header(k, v)
        }
        if (method == "POST") {
            val ct = signed.headers["Content-Type"] ?: "application/json; charset=utf-8"
            val bodyBytes = signed.body ?: ByteArray(0)
            reqBuilder.post(bodyBytes.toRequestBody(ct.toMediaType()))
        } else {
            reqBuilder.get()
        }
        val client = httpClient.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .build()
        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code in listOf(301, 302, 303, 307, 308)) {
                error("App 接口发生不支持的跳转")
            }
            if (resp.code != 200) {
                error("App 接口请求失败 (HTTP ${resp.code})")
            }
            var raw = resp.body?.string().orEmpty()
            if (raw.isBlank()) {
                throw EmptyResponseException("App 接口返回空响应 (HTTP 200)")
            }
            if (preserveLargeFields.isNotEmpty()) {
                val names = preserveLargeFields.joinToString("|") { Regex.escape(it) }
                val pattern = Regex("(\"(?:$names)\"\\s*:\\s*)(-?\\d{16,})(?=\\s*[,}\\]])")
                raw = pattern.replace(raw, "$1\"$2\"")
            }
            return JSONObject(raw)
        }
    }

    private fun executePlainGetText(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Long = 10_000L): String {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
        }.get().build()
        val client = httpClient.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private fun executePlainPostJson(
        url: String,
        bodyJson: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 10_000L
    ): JSONObject {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
        }.build()
        val client = httpClient.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val raw = resp.body?.string().orEmpty()
            if (raw.isBlank()) throw EmptyResponseException("接口返回空响应 (HTTP ${resp.code})")
            return JSONObject(raw)
        }
    }

    private fun extractRouterData(html: String): JSONObject {
        val marker = Regex("(?:window\\.)?_ROUTER_DATA\\s*=\\s*\\{").find(html)
            ?: error("来源页面未返回目录数据")
        val start = marker.range.last
        var depth = 0
        var quoted = false
        var escaped = false
        for (i in start until html.length) {
            val ch = html[i]
            if (quoted) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') quoted = false
            } else {
                when (ch) {
                    '"' -> quoted = true
                    '{' -> depth++
                    '}' -> if (--depth == 0) return JSONObject(html.substring(start, i + 1))
                }
            }
        }
        error("来源页面数据不完整")
    }

    suspend fun fetchRecommendFeed(
        channelKey: String,
        page: Int = 1,
        forceRefresh: Boolean = false
    ): CatalogPageResult = withContext(Dispatchers.IO) {
        if (forceRefresh && page == 1) {
            recommendCursors.remove(channelKey)
            appFallbackNextCursor.remove(channelKey)
            if (channelKey == "hot-drama") {
                synchronized(hotMixBufferLock) {
                    hotMixBuffer.real = emptyList()
                    hotMixBuffer.comic = emptyList()
                    hotMixBuffer.ai = emptyList()
                }
            }
        }
        try {
            val webResult = if (channelKey == "hot-drama") {
                fetchHotMixRecommendFeed(page = page, forceRefresh = forceRefresh)
            } else {
                fetchWebRecommendFeed(
                    channelKey = channelKey,
                    page = page,
                    forceRefresh = forceRefresh
                )
            }
            if (webResult.items.isNotEmpty() || !webResult.hasMore) {
                return@withContext webResult
            }
        } catch (rateLimit: WebFeedRateLimitException) {
            throw rateLimit
        } catch (_: Exception) {
            // Fall through only to App recommend endpoint with filter_ids (never static rankings)
        }
        val selected = FEED_SELECTORS[channelKey] ?: "all"
        fetchAppRecommendFeed(channelKey, selected, page, forceRefresh).copy(source = "app_fallback")
    }

    private suspend fun fetchHotMixRecommendFeed(
        page: Int,
        forceRefresh: Boolean
    ): CatalogPageResult = coroutineScope {
        val (snapReal, snapComic, snapAi) = synchronized(hotMixBufferLock) {
            Triple(hotMixBuffer.real, hotMixBuffer.comic, hotMixBuffer.ai)
        }
        val needReal = forceRefresh || page <= 1 || snapReal.size < 12
        val needComic = forceRefresh || page <= 1 || snapComic.size < 4
        val needAi = forceRefresh || page <= 1 || snapAi.size < 4

        val realState = webFeedSessions[HOT_MIX_REAL_KEY]
        val comicState = webFeedSessions[HOT_MIX_COMIC_KEY]
        val aiState = webFeedSessions[HOT_MIX_AI_KEY]
        val realHasMore = forceRefresh || page <= 1 || (realState?.hasMore ?: true)
        val comicHasMore = forceRefresh || page <= 1 || (comicState?.hasMore ?: true)
        val aiHasMore = forceRefresh || page <= 1 || (aiState?.hasMore ?: true)

        val realJob = if (needReal && realHasMore) {
            async {
                runCatching {
                    fetchWebRecommendFeed(
                        channelKey = HOT_MIX_REAL_KEY,
                        page = page,
                        forceRefresh = forceRefresh,
                        contentTypeOverride = 1,
                        requestCount = 12,
                        exposureChannelKey = "hot-drama"
                    )
                }
            }
        } else null
        val comicJob = if (needComic && comicHasMore) {
            async {
                runCatching {
                    fetchWebRecommendFeed(
                        channelKey = HOT_MIX_COMIC_KEY,
                        page = page,
                        forceRefresh = forceRefresh,
                        contentTypeOverride = 3,
                        requestCount = 10,
                        exposureChannelKey = "hot-drama"
                    )
                }
            }
        } else null
        val aiJob = if (needAi && aiHasMore) {
            async {
                runCatching {
                    fetchWebRecommendFeed(
                        channelKey = HOT_MIX_AI_KEY,
                        page = page,
                        forceRefresh = forceRefresh,
                        contentTypeOverride = 4,
                        requestCount = 10,
                        exposureChannelKey = "hot-drama"
                    )
                }
            }
        } else null

        val realRes = realJob?.await()
        val comicRes = comicJob?.await()
        val aiRes = aiJob?.await()
        val results = listOfNotNull(realRes, comicRes, aiRes)
        if (results.isNotEmpty() && results.all { it.isFailure }) {
            val rateErr = results.firstNotNullOfOrNull { it.exceptionOrNull() as? WebFeedRateLimitException }
            if (rateErr != null && snapReal.isEmpty() && snapComic.isEmpty() && snapAi.isEmpty()) {
                throw rateErr
            }
            if (snapReal.isEmpty() && snapComic.isEmpty() && snapAi.isEmpty()) {
                throw (results.firstNotNullOfOrNull { it.exceptionOrNull() as? Exception }
                    ?: IllegalStateException("官网推荐流暂不可用"))
            }
        }

        val combinedReal = ArrayList<DramaSummary>(snapReal.size + 12).apply {
            addAll(snapReal)
            realRes?.getOrNull()?.items?.let { addAll(it) }
        }
        val combinedComic = ArrayList<DramaSummary>(snapComic.size + 10).apply {
            addAll(snapComic)
            comicRes?.getOrNull()?.items?.let { addAll(it) }
        }
        val combinedAi = ArrayList<DramaSummary>(snapAi.size + 10).apply {
            addAll(snapAi)
            aiRes?.getOrNull()?.items?.let { addAll(it) }
        }
        val split = HomeFeedPolicy.interleaveMix622(
            realItems = combinedReal,
            comicItems = combinedComic,
            aiItems = combinedAi,
            maxOutput = WEB_FEED_COUNT
        )
        synchronized(hotMixBufferLock) {
            hotMixBuffer.real = split.remainingReal
            hotMixBuffer.comic = split.remainingComic
            hotMixBuffer.ai = split.remainingAi
        }
        val anyRemaining = split.remainingReal.isNotEmpty() || split.remainingComic.isNotEmpty() || split.remainingAi.isNotEmpty()
        val anyServerHasMore = listOf(HOT_MIX_REAL_KEY, HOT_MIX_COMIC_KEY, HOT_MIX_AI_KEY).any { key ->
            val st = webFeedSessions[key]
            st == null || (st.hasMore && st.sessionId.isNotEmpty())
        }
        CatalogPageResult(
            items = split.merged,
            genres = emptyList(),
            page = page,
            hasMore = anyRemaining || anyServerHasMore,
            source = "web_feed_mix"
        )
    }

    fun recordFeedExposure(channelKey: String, entryId: String, seriesId: String = "") {
        val cleanEntry = entryId.trim()
        if (cleanEntry.isNotEmpty()) {
            synchronized(globalShownEntryIds) {
                globalShownEntryIds.remove(cleanEntry)
                globalShownEntryIds.add(cleanEntry)
                while (globalShownEntryIds.size > MAX_WEB_SHOWN_IDS_KEPT) {
                    val it = globalShownEntryIds.iterator()
                    if (!it.hasNext()) break
                    it.next()
                    it.remove()
                }
            }
            val targetKeys = if (channelKey == "hot-drama") {
                listOf(channelKey, HOT_MIX_REAL_KEY, HOT_MIX_COMIC_KEY, HOT_MIX_AI_KEY)
            } else {
                listOf(channelKey)
            }
            for (tk in targetKeys) {
                val state = webFeedSessions.getOrPut(tk) { WebFeedSessionState() }
                synchronized(state) {
                    state.shownEntryIds.remove(cleanEntry)
                    state.shownEntryIds.add(cleanEntry)
                    while (state.shownEntryIds.size > MAX_WEB_SHOWN_IDS_KEPT) {
                        val it = state.shownEntryIds.iterator()
                        if (!it.hasNext()) break
                        it.next()
                        it.remove()
                    }
                }
            }
        }
        val cleanSeries = seriesId.trim()
        if (cleanSeries.isNotEmpty()) {
            synchronized(globalFallbackSeenIds) {
                globalFallbackSeenIds.remove(cleanSeries)
                globalFallbackSeenIds.add(cleanSeries)
                while (globalFallbackSeenIds.size > 120) {
                    val it = globalFallbackSeenIds.iterator()
                    if (!it.hasNext()) break
                    it.next()
                    it.remove()
                }
            }
            val fallbackSet = appFallbackSeenIds.getOrPut(channelKey) { LinkedHashSet() }
            synchronized(fallbackSet) {
                fallbackSet.remove(cleanSeries)
                fallbackSet.add(cleanSeries)
                while (fallbackSet.size > 120) {
                    val it = fallbackSet.iterator()
                    if (!it.hasNext()) break
                    it.next()
                    it.remove()
                }
            }
        }
    }

    fun hydrateSeenState(entryIds: Collection<String>, seriesIds: Collection<String>) {
        if (entryIds.isNotEmpty()) {
            synchronized(globalShownEntryIds) {
                for (raw in entryIds) {
                    val clean = raw.trim()
                    if (clean.isNotEmpty()) {
                        globalShownEntryIds.remove(clean)
                        globalShownEntryIds.add(clean)
                    }
                }
                while (globalShownEntryIds.size > MAX_WEB_SHOWN_IDS_KEPT) {
                    val it = globalShownEntryIds.iterator()
                    if (!it.hasNext()) break
                    it.next()
                    it.remove()
                }
            }
        }
        if (seriesIds.isNotEmpty()) {
            synchronized(globalFallbackSeenIds) {
                for (raw in seriesIds) {
                    val clean = raw.trim()
                    if (clean.isNotEmpty()) {
                        globalFallbackSeenIds.remove(clean)
                        globalFallbackSeenIds.add(clean)
                    }
                }
                while (globalFallbackSeenIds.size > 120) {
                    val it = globalFallbackSeenIds.iterator()
                    if (!it.hasNext()) break
                    it.next()
                    it.remove()
                }
            }
        }
    }

    fun recordFeedDislikeLocal(channelKey: String, entryId: String, seriesId: String) {
        val cleanEntry = entryId.trim()
        if (cleanEntry.isNotEmpty()) {
            if (channelKey.isNotEmpty()) {
                recordFeedExposure(channelKey, cleanEntry, seriesId)
            } else {
                for (key in WEB_FEED_CONTENT_TYPES.keys) {
                    recordFeedExposure(key, cleanEntry, seriesId)
                }
            }
        }
        val cleanSeries = seriesId.trim()
        if (cleanSeries.isNotEmpty()) {
            synchronized(dislikedSeriesIdsForFallback) {
                dislikedSeriesIdsForFallback.remove(cleanSeries)
                dislikedSeriesIdsForFallback.add(cleanSeries)
                while (dislikedSeriesIdsForFallback.size > 100) {
                    val it = dislikedSeriesIdsForFallback.iterator()
                    if (!it.hasNext()) break
                    it.next()
                    it.remove()
                }
            }
        }
    }

    fun hydrateDislikedSeriesIds(ids: Collection<String>) {
        if (ids.isEmpty()) return
        synchronized(dislikedSeriesIdsForFallback) {
            for (raw in ids) {
                val clean = raw.trim()
                if (clean.isNotEmpty()) {
                    dislikedSeriesIdsForFallback.add(clean)
                }
            }
            while (dislikedSeriesIdsForFallback.size > 100) {
                val it = dislikedSeriesIdsForFallback.iterator()
                if (!it.hasNext()) break
                it.next()
                it.remove()
            }
        }
    }

    fun undoFeedDislikeLocal(seriesId: String) {
        val cleanSeries = seriesId.trim()
        if (cleanSeries.isEmpty()) return
        synchronized(dislikedSeriesIdsForFallback) {
            dislikedSeriesIdsForFallback.remove(cleanSeries)
        }
    }

    fun resetFeedStateForAccountChange() {
        webFeedSessions.clear()
        recommendCursors.clear()
        appFallbackNextCursor.clear()
        appFallbackSeenIds.clear()
        synchronized(globalShownEntryIds) { globalShownEntryIds.clear() }
        synchronized(globalFallbackSeenIds) { globalFallbackSeenIds.clear() }
        synchronized(dislikedSeriesIdsForFallback) { dislikedSeriesIdsForFallback.clear() }
        synchronized(hotMixBufferLock) {
            hotMixBuffer.real = emptyList()
            hotMixBuffer.comic = emptyList()
            hotMixBuffer.ai = emptyList()
        }
        consumptionTracker.reset()
    }

    suspend fun submitFeedDislike(
        summary: DramaSummary,
        reason: String = "不感兴趣",
        channelKey: String = ""
    ) = withContext(Dispatchers.IO) {
        recordFeedDislikeLocal(channelKey, summary.feedEntryId, summary.seriesId)
        runCatching {
            val identity = activeIdentity()
            val cookie = currentCookieHeader()
            val payload = JSONObject().apply {
                put("scene", "VideoClips")
                put("id", summary.seriesId)
                put("reason", reason)
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val signed = LegacySigner.signedAppRequest(
                apiPath = FEEDBACK_API,
                values = emptyMap(),
                bodyBytes = payload,
                identity = identity,
                host = LegacySigner.PLAYBACK_HOSTS.first(),
                cookieHeader = cookie
            )
            executeSignedJson(signed, method = "POST", timeoutMs = 5_000L)
        }
    }

    private fun ensureGuestWebCookiesLoaded() {
        if (guestCookiesLoaded) return
        synchronized(guestCookieLock) {
            if (guestCookiesLoaded) return
            runCatching {
                guestWebCookiesLoader().forEach { (k, v) ->
                    val ck = k.trim()
                    val cv = v.trim()
                    if (ck.isNotEmpty() && cv.isNotEmpty()) guestWebCookieJar[ck] = cv
                }
            }
            guestCookiesLoaded = true
        }
    }

    private fun absorbWebSetCookies(headers: List<String>, preserveAuthCookies: Boolean = false): Boolean {
        var changed = false
        for (raw in headers) {
            val firstPair = raw.substringBefore(';').trim()
            val eq = firstPair.indexOf('=')
            if (eq <= 0) continue
            val name = firstPair.substring(0, eq).trim()
            val value = firstPair.substring(eq + 1).trim()
            if (name.isEmpty()) continue
            if (preserveAuthCookies && name.lowercase() in PROTECTED_AUTH_COOKIE_NAMES) continue
            if (value.isEmpty() || value.equals("deleted", ignoreCase = true)) {
                if (guestWebCookieJar.remove(name) != null) changed = true
            } else if (guestWebCookieJar.put(name, value) != value) {
                changed = true
            }
        }
        if (changed) {
            runCatching { guestWebCookiesSaver(guestWebCookieJar.toMap()) }
        }
        return changed
    }

    private suspend fun resolveWebFeedCookieHeader(): Pair<String, Boolean> {
        ensureGuestWebCookiesLoaded()
        val loggedCookie = currentCookieHeader()
        if (!loggedCookie.isNullOrBlank()) {
            val hasTtwid = Regex("(^|;\\s*)ttwid=").containsMatchIn(loggedCookie)
            if (!hasTtwid) {
                val guestTtwid = guestWebCookieJar["ttwid"]?.takeIf { it.isNotBlank() }
                if (guestTtwid != null) {
                    return "$loggedCookie; ttwid=$guestTtwid" to true
                }
            }
            return loggedCookie to true
        }
        if (!guestWebCookieJar.containsKey("ttwid")) {
            webBootstrapMutex.withLock {
                if (!guestWebCookieJar.containsKey("ttwid")) {
                    val bootstrapReq = Request.Builder()
                        .url(WEB_FEED_TAB_URL)
                        .header("User-Agent", WEB_FEED_CHROME_UA)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .get()
                        .build()
                    runCatching {
                        val client = httpClient.newBuilder().callTimeout(8_000L, TimeUnit.MILLISECONDS).build()
                        client.newCall(bootstrapReq).execute().use { resp ->
                            absorbWebSetCookies(resp.headers("Set-Cookie"))
                        }
                    }
                }
            }
        }
        val guestCookie = guestWebCookieJar.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return guestCookie to false
    }

    private suspend fun fetchWebRecommendFeed(
        channelKey: String,
        page: Int,
        forceRefresh: Boolean,
        retriedAfterReset: Boolean = false,
        contentTypeOverride: Int? = null,
        requestCount: Int = WEB_FEED_COUNT,
        exposureChannelKey: String = channelKey
    ): CatalogPageResult {
        val (cookieHeader, isLoggedIn) = resolveWebFeedCookieHeader()
        val state = webFeedSessions.getOrPut(channelKey) { WebFeedSessionState() }
        val channelShown = synchronized(state) { state.shownEntryIds.toList() }
        val globalShown = synchronized(globalShownEntryIds) { globalShownEntryIds.toList() }
        val mergedShown = LinkedHashSet<String>().apply {
            addAll(globalShown)
            addAll(channelShown)
        }.toList().takeLast(MAX_WEB_SHOWN_IDS_SENT)
        val (snapSessionId, snapIdentityVer) = synchronized(state) {
            state.sessionId to state.identityVersion
        }
        val action = when {
            forceRefresh && snapSessionId.isNotEmpty() -> "refresh"
            page <= 1 || snapSessionId.isEmpty() -> "initial"
            else -> "load_more"
        }
        val consumedTicket = consumptionTracker.peekPendingConsumed(exposureChannelKey)
        val resolvedContentType = contentTypeOverride ?: WEB_FEED_CONTENT_TYPES[channelKey]
        val bodyObj = JSONObject().apply {
            put("action", action)
            put("request_id", UUID.randomUUID().toString())
            put("count", requestCount.coerceIn(10, 30))
            resolvedContentType?.let { ct -> put("content_type", ct) }
            if (snapSessionId.isNotEmpty() && action != "initial") {
                put("session_id", snapSessionId)
            }
            if (mergedShown.isNotEmpty()) {
                put("shown_entry_ids", JSONArray(mergedShown))
            }
            if (consumedTicket != null) {
                put("immersive_consumed_entry_id", consumedTicket.entryId)
            }
        }
        val reqBuilder = Request.Builder()
            .url(WEB_FEED_API)
            .header("User-Agent", WEB_FEED_CHROME_UA)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("Origin", SITE)
            .header("Referer", WEB_FEED_TAB_URL)
            .post(bodyObj.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (cookieHeader.isNotEmpty()) {
            reqBuilder.header("Cookie", cookieHeader)
        }
        val client = httpClient.newBuilder()
            .callTimeout(10_000L, TimeUnit.MILLISECONDS)
            .build()
        val json = client.newCall(reqBuilder.build()).execute().use { resp ->
            absorbWebSetCookies(resp.headers("Set-Cookie"), preserveAuthCookies = isLoggedIn)
            var raw = resp.body?.string().orEmpty()
            val retryAfterSec = resp.header("Retry-After")?.trim()?.toIntOrNull()?.coerceIn(1, 60) ?: 10
            if (resp.code == 429) {
                throw WebFeedRateLimitException(retryAfterSec, "推荐请求过于频繁，请 ${retryAfterSec} 秒后重试")
            }
            if (!resp.isSuccessful) {
                error("官网推荐流请求失败 (HTTP ${resp.code})")
            }
            if (raw.isBlank()) {
                throw EmptyResponseException("官网推荐流返回空响应")
            }
            val pattern = Regex("(\"(?:series_id)\"\\s*:\\s*)(-?\\d{16,})(?=\\s*[,}\\]])")
            raw = pattern.replace(raw, "$1\"$2\"")
            JSONObject(raw).also { parsed ->
                if (parsed.optString("error_code", "") == "RATE_LIMITED") {
                    throw WebFeedRateLimitException(retryAfterSec, "推荐请求过于频繁，请 ${retryAfterSec} 秒后重试")
                }
            }
        }

        val errCode = json.optString("error_code", "OK").trim()
        if ((errCode == "SESSION_EXPIRED" || errCode == "CURSOR_INVALID") && action != "initial" && !retriedAfterReset) {
            synchronized(state) {
                state.sessionId = ""
                state.identityVersion = ""
                state.hasMore = true
            }
            return fetchWebRecommendFeed(
                channelKey = channelKey,
                page = 1,
                forceRefresh = false,
                retriedAfterReset = true,
                contentTypeOverride = contentTypeOverride,
                requestCount = requestCount,
                exposureChannelKey = exposureChannelKey
            )
        }
        if (errCode.isNotEmpty() && !errCode.equals("OK", ignoreCase = true)) {
            error("官网推荐流返回异常: $errCode")
        }

        consumptionTracker.acknowledgeConsumed(consumedTicket)

        val nextSessionId = json.optString("session_id", "").trim()
        val respIdentityVersion = json.optString("identity_version", "").trim()
        val hasMore = json.optBoolean("has_more", false)
        val rawItems = json.optJSONArray("items") ?: JSONArray()

        if (action == "load_more" &&
            snapIdentityVer.isNotEmpty() &&
            respIdentityVersion.isNotEmpty() &&
            snapIdentityVer != respIdentityVersion &&
            rawItems.length() == 0 &&
            !retriedAfterReset
        ) {
            synchronized(state) {
                state.sessionId = ""
                state.identityVersion = respIdentityVersion
                state.hasMore = true
            }
            return fetchWebRecommendFeed(
                channelKey = channelKey,
                page = 1,
                forceRefresh = false,
                retriedAfterReset = true,
                contentTypeOverride = contentTypeOverride,
                requestCount = requestCount,
                exposureChannelKey = exposureChannelKey
            )
        }

        val seenInBatch = HashSet<String>(rawItems.length())
        val items = ArrayList<DramaSummary>(rawItems.length())
        for (i in 0 until rawItems.length()) {
            val itemObj = rawItems.optJSONObject(i) ?: continue
            parseWebFeedItem(itemObj, seenInBatch)?.let { summary ->
                items.add(summary)
                consumptionTracker.registerFeedItem(summary.seriesId, summary.feedEntryId, exposureChannelKey)
            }
        }

        synchronized(state) {
            state.sessionId = nextSessionId
            if (respIdentityVersion.isNotEmpty()) {
                state.identityVersion = respIdentityVersion
            }
            state.hasMore = hasMore
        }
        return CatalogPageResult(
            items = items,
            genres = emptyList(),
            page = page,
            hasMore = hasMore && nextSessionId.isNotEmpty(),
            source = "web_feed"
        )
    }

    private fun parseWebFeedItem(itemObj: JSONObject, seen: MutableSet<String>): DramaSummary? {
        val entryId = itemObj.optString("entry_id", "").trim()
        val recommendInfo = itemObj.optString("recommend_info", "").trim()
        val genreCode = itemObj.optInt("genre", 0).coerceAtLeast(0)
        val artStyle = itemObj.optString("motion_comic_art_style", "").trim()
        val detail = itemObj.optJSONObject("detail") ?: return null
        val sid = detail.optString("series_id", "")
            .ifEmpty { detail.optString("series_id_str") }
            .trim()
        val title = cleanTitle(
            detail.optString("series_name")
                .ifEmpty { detail.optString("series_title") }
                .ifEmpty { detail.optString("title") }
        )
        if (!Regex("^\\d{1,30}$").matches(sid) || title.isEmpty() || !seen.add(sid)) return null

        val cover = compatibleCover(detail.optString("series_cover").ifEmpty { detail.optString("cover") })
        val desc = cleanTitle(detail.optString("series_intro").ifEmpty { detail.optString("intro") })
        val epCnt = detail.optInt("episode_cnt", 0).coerceAtLeast(0)
        val epLabel = cleanTitle(detail.optString("episode_right_text"))

        val tags = ArrayList<String>()
        val tagArr = detail.optJSONArray("tags")
        if (tagArr != null) {
            for (j in 0 until minOf(tagArr.length(), 6)) {
                val t = cleanTitle(tagArr.optString(j))
                if (t.isNotEmpty() && t !in tags) tags.add(t)
            }
        }
        val catSchemaRaw = detail.opt("category_schema")
        val parsedCatNames = DramaTagger.parseCategoryNames(catSchemaRaw)
        val categoryNames = if (parsedCatNames.isNotEmpty()) parsedCatNames else tags.toList()
        val displayTags = DramaTagger.pickDisplayTags(categoryNames)
        val parsedGender = DramaTagger.parseGender(catSchemaRaw)
        val cachedRating = ratingCache.get(sid)
        val gender = if (parsedGender >= 0) parsedGender else (cachedRating?.gender ?: -1)
        val createTimeSec = detail.optLong("create_time", 0L).coerceAtLeast(0L)
        val nowSec = System.currentTimeMillis() / 1000L
        val isNewTag = createTimeSec > 0L && (nowSec - createTimeSec) in 0L..(7L * 86400L)

        // Web vid_list contains obfuscated v1_ tokens, never use them as App numeric vid
        return DramaSummary(
            seriesId = sid,
            title = title,
            cover = cover,
            episodeCount = epCnt,
            description = desc,
            tags = tags.take(4),
            episodeLabel = epLabel,
            initialVid = "",
            initialEpisodeIndex = 1,
            recommendInfo = recommendInfo,
            categoryNames = categoryNames,
            displayTags = displayTags,
            gender = gender,
            createTimeSec = createTimeSec,
            isNewTag = isNewTag,
            officialRating = cachedRating?.rating,
            platformScore = cachedRating?.platformScore,
            feedEntryId = entryId,
            genreCode = genreCode,
            artStyle = artStyle
        )
    }

    private fun buildAppFallbackFilterIds(channelKey: String): String {
        val merged = LinkedHashSet<String>()
        synchronized(dislikedSeriesIdsForFallback) {
            dislikedSeriesIdsForFallback.toList().asReversed().take(30).forEach { merged.add(it) }
        }
        val channelSeen = appFallbackSeenIds[channelKey]?.let { seenSet ->
            synchronized(seenSet) { seenSet.toList().asReversed() }
        }.orEmpty()
        val globalSeen = synchronized(globalFallbackSeenIds) {
            globalFallbackSeenIds.toList().asReversed()
        }
        (channelSeen + globalSeen).forEach {
            if (merged.size < 60) merged.add(it)
        }
        return merged.take(60).joinToString(",")
    }

    private fun parseFeedCellRow(
        v: JSONObject,
        recFilterRaw: String,
        seen: MutableSet<String>
    ): DramaSummary? {
        if (v.optBoolean("disable_play", false) || v.optInt("content_type", 0) == 6) return null
        val det = v.optJSONObject("video_detail")
        val sid = v.optString("series_id", "")
            .ifEmpty { det?.optString("series_id_str").orEmpty() }
            .ifEmpty { det?.optString("series_id").orEmpty() }
            .trim()
        val title = cleanTitle(
            v.optString("title")
                .ifEmpty { v.optString("series_title") }
                .ifEmpty { v.optString("series_name") }
                .ifEmpty { det?.optString("series_title").orEmpty() }
        )
        if (!Regex("^\\d{1,30}$").matches(sid) || title.isEmpty() || !seen.add(sid)) return null

        val vid = v.optString("vid", "")
            .ifEmpty { v.optJSONObject("highlight")?.optString("vid").orEmpty() }
            .ifEmpty { det?.optString("first_vid").orEmpty() }
            .trim()
            .takeIf { Regex("^\\d{1,30}$").matches(it) } ?: ""

        val cover = compatibleCover(
            v.optString("cover")
                .ifEmpty { v.optString("series_cover") }
                .ifEmpty { det?.optString("series_cover").orEmpty() }
        )
        val desc = cleanTitle(
            v.optString("video_desc")
                .ifEmpty { v.optString("series_intro") }
                .ifEmpty { det?.optString("series_intro").orEmpty() }
        )
        val epCnt = v.optInt("episode_cnt", det?.optInt("episode_cnt", 0) ?: 0)
        val epLabel = cleanTitle(det?.optString("episode_right_text"))

        val tags = ArrayList<String>()
        val subList = v.optJSONArray("sub_title_list")
        if (subList != null) {
            for (j in 0 until minOf(subList.length(), 4)) {
                val c = cleanTitle(subList.optJSONObject(j)?.optString("content"))
                if (c.isNotEmpty() && c !in tags) tags.add(c)
            }
        }
        val catSchemaRaw = det?.optString("category_schema").orEmpty()
        if (catSchemaRaw.startsWith("[")) {
            runCatching {
                val arr = JSONArray(catSchemaRaw)
                for (j in 0 until minOf(arr.length(), 4)) {
                    val name = cleanTitle(arr.optJSONObject(j)?.optString("name"))
                    if (name.isNotEmpty() && name !in tags) tags.add(name)
                }
            }
        }
        var heatText = ""
        val seriesSubs = det?.optJSONArray("series_sub_title_list")
        if (seriesSubs != null) {
            for (j in 0 until seriesSubs.length()) {
                val s = cleanTitle(seriesSubs.optString(j))
                if (s.contains("热度")) {
                    heatText = s
                } else if (s.isNotEmpty() && s !in tags && tags.size < 4) {
                    tags.add(s)
                }
            }
        }

        val followedCnt = det?.optLong("followed_cnt", 0L)?.coerceAtLeast(0L) ?: 0L
        val seriesPlayCnt = det?.optLong("series_play_cnt", 0L)?.coerceAtLeast(0L) ?: 0L
        val vCatRaw = v.opt("category_schema")?.takeIf { it != JSONObject.NULL && it.toString().trim().startsWith("[") }
        val detCatRaw = det?.opt("category_schema")?.takeIf { it != JSONObject.NULL && it.toString().trim().startsWith("[") }
        val categoryNames = DramaTagger.parseCategoryNames(vCatRaw ?: detCatRaw)
        val displayTags = DramaTagger.pickDisplayTags(categoryNames)
        val parsedGender = DramaTagger.parseGender(vCatRaw).let { g ->
            if (g >= 0) g else DramaTagger.parseGender(detCatRaw)
        }
        val officialRating = DramaTagger.parseOfficialRating(v)
        val platformScore = DramaTagger.parsePlatformScore(v)
        if (officialRating != null || platformScore != null || parsedGender >= 0) {
            ratingCache.put(sid, officialRating, platformScore, parsedGender)
        }
        val cachedRating = ratingCache.get(sid)
        val gender = if (parsedGender >= 0) parsedGender else (cachedRating?.gender ?: -1)
        val createTimeSec = v.optLong("create_time", 0L).let {
            if (it > 0L) it else (det?.optLong("create_time", 0L) ?: 0L)
        }.coerceAtLeast(0L)
        val isCompleted = parseCompletedStatus(epLabel)
        val nowSec = System.currentTimeMillis() / 1000L
        val isNewTag = DramaTagger.parseNewTag(v) || (createTimeSec > 0L && (nowSec - createTimeSec) in 0L..(7L * 86400L))
        var parsedQuality: DramaQualityReport? = null
        var initialEpisodeIndex = 1

        // Warm detail cache immediately when video_detail.video_list is embedded
        val detVideos = det?.optJSONArray("video_list")
        if (detVideos != null && detVideos.length() > 0) {
            val rawEps = ArrayList<Triple<Int, Boolean, EpisodeItem>>(detVideos.length())
            for (k in 0 until detVideos.length()) {
                val epObj = detVideos.optJSONObject(k) ?: continue
                val ev = epObj.optString("vid", "").trim()
                if (!Regex("^\\d{1,30}$").matches(ev)) continue
                val eIdx = epObj.optInt("vid_index", k + 1).coerceAtLeast(1)
                val digg = epObj.optLong("digged_count", 0L).coerceAtLeast(0L)
                val cmt = epObj.optLong("comment_count", 0L).coerceAtLeast(0L)
                val isNewly = epObj.optBoolean("is_newly_update", false)
                rawEps.add(
                    Triple(
                        eIdx,
                        isNewly,
                        EpisodeItem(vid = ev, index = eIdx, title = "第${eIdx}集", diggCount = digg, commentCount = cmt)
                    )
                )
            }
            if (rawEps.isNotEmpty()) {
                val sortedRows = rawEps.sortedBy { it.first }
                val sortedEps = sortedRows.mapIndexed { idx, p ->
                    p.third.copy(index = idx + 1, title = "第${idx + 1}集")
                }
                if (vid.isNotEmpty()) {
                    sortedEps.firstOrNull { it.vid == vid }?.index?.let { initialEpisodeIndex = it }
                }
                val newlyCount = sortedRows.count { it.second }
                val resolvedEpLabel = epLabel.ifEmpty { "全${sortedEps.size}集" }
                val resolvedCompleted = isCompleted ?: parseCompletedStatus(resolvedEpLabel)
                parsedQuality = buildQuality(
                    seriesId = sid,
                    episodeDiggs = sortedEps.map { it.diggCount },
                    episodeComments = sortedEps.map { it.commentCount },
                    followedCount = followedCnt,
                    seriesPlayCount = seriesPlayCnt,
                    createTimeSec = createTimeSec,
                    isCompleted = resolvedCompleted,
                    newlyUpdatedCount = newlyCount,
                    officialRating = officialRating,
                    platformScore = platformScore
                )
                detailCache.putIfAbsent(
                    sid,
                    (System.currentTimeMillis() + 300_000L) to DramaDetail(
                        seriesId = sid,
                        title = title,
                        cover = cover,
                        description = desc,
                        episodeLabel = resolvedEpLabel,
                        episodes = sortedEps,
                        followedCount = followedCnt,
                        seriesPlayCount = seriesPlayCnt,
                        quality = parsedQuality,
                        categoryNames = categoryNames,
                        displayTags = displayTags,
                        gender = gender,
                        createTimeSec = createTimeSec,
                        isCompleted = resolvedCompleted
                    )
                )
                pruneTimedCache(detailCache, 80) { expiresAt, now -> expiresAt <= now }
            }
        }

        // Pre-populate embedded video_model variant for instant feed playback / fallback
        val modelRaw = v.opt("video_model")
        if (vid.isNotEmpty() && modelRaw != null && modelRaw != JSONObject.NULL) {
            runCatching {
                val modelObj = when (modelRaw) {
                    is JSONObject -> modelRaw
                    is String -> if (modelRaw.trim().startsWith("{")) JSONObject(modelRaw) else null
                    else -> null
                }
                if (modelObj != null) {
                    val parsed = parseModel(
                        info = modelObj,
                        vid = vid,
                        preferredQuality = QualityPreference.AUTO,
                        inline = true,
                        requireEncryptionMetadata = true
                    )
                    if (parsed.variants.isNotEmpty()) {
                        prefetchedVariantsCache[vid] = System.currentTimeMillis() to parsed.variants
                        pruneTimedCache(prefetchedVariantsCache, 120) { createdAt, now ->
                            now - createdAt >= 10 * 60_000L
                        }
                    }
                }
            }
        }

        val mergedTags = (categoryNames + tags).distinct()
        return DramaSummary(
            seriesId = sid,
            title = title,
            cover = cover,
            episodeCount = epCnt,
            description = desc,
            tags = mergedTags,
            heat = heatText,
            episodeLabel = epLabel,
            initialVid = vid,
            initialEpisodeIndex = initialEpisodeIndex,
            recommendInfo = v.optString("recommend_info", ""),
            recFilterInfo = recFilterRaw,
            followedCount = followedCnt,
            seriesPlayCount = seriesPlayCnt,
            quality = parsedQuality,
            categoryNames = categoryNames,
            displayTags = displayTags,
            gender = gender,
            createTimeSec = createTimeSec,
            isNewTag = isNewTag,
            officialRating = officialRating ?: cachedRating?.rating,
            platformScore = platformScore ?: cachedRating?.platformScore
        )
    }

    private suspend fun fetchAppRecommendFeed(
        channelKey: String,
        selectedItem: String,
        page: Int,
        forceRefresh: Boolean = false
    ): CatalogPageResult {
        val cursor = if (forceRefresh && page <= 1) {
            CursorState(0, "")
        } else {
            appFallbackNextCursor[channelKey] ?: CursorState(0, "")
        }
        var identity = activeIdentity()
        val cookie = currentCookieHeader()
        val filterIds = buildAppFallbackFilterIds(channelKey)

        var payload: JSONObject? = null
        var lastErr: Exception? = null
        var refreshedDevice = false
        for (host in LegacySigner.PLAYBACK_HOSTS.take(4)) {
            val values = linkedMapOf(
                "tab_type" to "8",
                "cell_id" to FEED_RECOMMEND_CELL_ID,
                "client_req_type" to "2",
                "selected_items" to selectedItem,
                "offset" to cursor.offset.toString(),
                "limit" to "12",
                "session_id" to cursor.sessionId
            )
            if (filterIds.isNotEmpty()) {
                values["filter_ids"] = filterIds
            }
            val signed = LegacySigner.signedAppRequest(
                apiPath = FEED_RECOMMEND_API,
                values = values,
                identity = identity,
                host = host,
                cookieHeader = cookie
            )
            try {
                val res = executeSignedJson(
                    signed = signed,
                    method = "GET",
                    timeoutMs = 7_500L,
                    preserveLargeFields = listOf("series_id", "vid")
                )
                if (res.optInt("code", -1) == 0) {
                    payload = res
                    break
                }
            } catch (e: Exception) {
                lastErr = e
                if (e is EmptyResponseException && !refreshedDevice && authSessionProvider() == null) {
                    refreshedDevice = true
                    runCatching {
                        identity = registrar.getOrRegister(forceFresh = true, bypassCooldown = true)
                    }
                }
            }
        }
        val root = payload ?: throw (lastErr ?: IllegalStateException("推荐流暂不可用"))
        val data = root.optJSONObject("data") ?: error("推荐流缺少 data")
        val view = data.optJSONObject("cell_view") ?: error("推荐流缺少 cell_view")
        val cellData = view.optJSONArray("cell_data") ?: JSONArray()

        val seen = HashSet<String>()
        val items = ArrayList<DramaSummary>()
        for (i in 0 until cellData.length()) {
            val cell = cellData.optJSONObject(i) ?: continue
            val recFilterRaw = cell.optJSONObject("cell_extra_data")
                ?.optJSONObject("rec_filter_info")
                ?.toString()
                .orEmpty()
            val arr = cell.optJSONArray("video_data")
            if (arr != null) {
                for (j in 0 until arr.length()) {
                    arr.optJSONObject(j)?.let { v -> parseFeedCellRow(v, recFilterRaw, seen)?.let(items::add) }
                }
            } else {
                cell.optJSONObject("video_data")?.let { v -> parseFeedCellRow(v, recFilterRaw, seen)?.let(items::add) }
            }
        }

        val hasMore = data.optBoolean("has_more", view.optBoolean("has_more", false))
        val nextOffset = data.optInt("next_offset", view.optInt("next_offset", -1))
        val nextSessionId = data.optString("session_id", view.optString("session_id", ""))
        val canAdvance = hasMore && (nextOffset > cursor.offset || (nextSessionId.isNotBlank() && nextSessionId != cursor.sessionId))
        if (canAdvance) {
            appFallbackNextCursor[channelKey] = CursorState(nextOffset.coerceAtLeast(0), nextSessionId)
        } else {
            appFallbackNextCursor.remove(channelKey)
        }
        ratingCache.saveIfDirty()

        return CatalogPageResult(
            items = items,
            genres = emptyList(),
            page = page,
            hasMore = canAdvance && page < 50,
            source = "app_fallback"
        )
    }

    private fun parseCompletedStatus(epLabel: String): Boolean? {
        val trimmed = epLabel.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("全")) return true
        if (trimmed.contains("更新") || trimmed.contains("连载")) return false
        return null
    }

    private fun buildQuality(
        seriesId: String,
        episodeDiggs: List<Long>,
        episodeComments: List<Long>,
        followedCount: Long,
        seriesPlayCount: Long,
        createTimeSec: Long,
        isCompleted: Boolean?,
        newlyUpdatedCount: Int,
        officialRating: Float? = null,
        platformScore: Float? = null
    ): DramaQualityReport? {
        val cached = ratingCache.get(seriesId)
        return DramaQualityEvaluator.evaluate(
            DramaQualityInput(
                episodeDiggs = episodeDiggs,
                episodeComments = episodeComments,
                followedCount = followedCount,
                seriesPlayCount = seriesPlayCount,
                createTimeSec = createTimeSec,
                isCompleted = isCompleted,
                newlyUpdatedCount = newlyUpdatedCount,
                officialRating = officialRating ?: cached?.rating,
                platformScore = platformScore ?: cached?.platformScore
            )
        )
    }

    // ---- Catalog & Ranking ----

    suspend fun fetchCatalog(
        category: CatalogCategory,
        genre: String = "",
        page: Int = 1,
        forceRefresh: Boolean = false,
        sort: String = "hot_score",
        genderFilter: String = "",
        creationStatus: String = ""
    ): CatalogPageResult = withContext(Dispatchers.IO) {
        val scopeKey = "${category.key}:$genre:$sort:$genderFilter:$creationStatus"
        if (forceRefresh && page == 1) {
            catalogCursors.remove(scopeKey)
        }
        try {
            fetchAppCatalog(category, genre, page, scopeKey, sort, genderFilter, creationStatus)
        } catch (e: Exception) {
            if (page == 1 && !category.isRanking && sort == "hot_score" && genderFilter.isEmpty() && creationStatus.isEmpty()) {
                fetchWebCatalog(category, genre, page)
            } else {
                throw e
            }
        }
    }

    private suspend fun fetchAppCatalog(
        category: CatalogCategory,
        genre: String,
        page: Int,
        scopeKey: String,
        sort: String = "hot_score",
        genderFilter: String = "",
        creationStatus: String = ""
    ): CatalogPageResult {
        val cursors = catalogCursors.getOrPut(scopeKey) {
            mutableMapOf(1 to CursorState(0, ""))
        }
        val cursor = if (page == 1) CursorState(0, "") else cursors[page] ?: error("分页游标失效，请下拉刷新")
        val identity = activeIdentity()
        val cookie = currentCookieHeader()

        val ranking = RANKS[category.key]
        fun buildCatalogSigned(id: DeviceIdentity): MetadataSignedRequest {
            return if (ranking != null) {
                val values = linkedMapOf(
                    "tab_type" to if (page == 1) "26" else "18",
                    "client_req_type" to "2",
                    "client_template" to "2",
                    "background_selected_items" to "",
                    "category_id" to "0",
                    "limit" to "20",
                    "cell_sub_id" to "0",
                    "gender" to "2",
                    "cell_id" to "7470092475068071998",
                    "selected_items" to ranking.first,
                    "sub_selected_items" to ranking.second,
                    "panel_selected_items" to "",
                    "offset" to cursor.offset.toString(),
                    "session_id" to cursor.sessionId,
                    "filter_ids" to "",
                    "unlimited_selector_change_type" to "0"
                )
                LegacySigner.signedMetadataRequest(RANK_API, values, null, cookieHeader = cookie, identity = id)
            } else {
                val catPair = CATEGORIES.getValue(category.key)
                val bodyJson = JSONObject().apply {
                    put("filter_ids", "")
                    put("req_scene", catPair.first)
                    put("offset", cursor.offset)
                    put("need_selector_panel", page == 1)
                    put("limit", 15)
                    put("select_items", JSONObject().apply {
                        put("genre", JSONArray(listOf(catPair.second)))
                        put("sort", JSONArray(listOf(sort.ifBlank { "hot_score" })))
                        put("category_dim_theme", if (genre.isNotEmpty()) JSONArray(listOf(genre)) else JSONArray())
                        put("category_dim_role", JSONArray())
                        put("category_dim_epoch", JSONArray())
                        put("gender", if (genderFilter.isNotBlank()) JSONArray(listOf(genderFilter)) else JSONArray())
                        put("online_time", JSONArray())
                        put("creation_status", if (creationStatus.isNotBlank()) JSONArray(listOf(creationStatus)) else JSONArray())
                    })
                    put("session_id", cursor.sessionId)
                    put("req_type", if (page == 1) "default" else "only_content")
                    put("client_req_type", 3)
                }.toString()
                LegacySigner.buildV5PlaybackRequest(
                    payloadJson = bodyJson,
                    identity = id,
                    cookieHeader = null,
                    apiPath = CATEGORY_API,
                    currentAppProfile = true
                )
            }
        }

        val payload = try {
            executeSignedJson(
                signed = buildCatalogSigned(identity),
                method = if (ranking != null) "GET" else "POST",
                timeoutMs = 7000L,
                preserveLargeFields = listOf("series_id", "vid")
            )
        } catch (e: EmptyResponseException) {
            val freshId = if (authSessionProvider() == null) {
                runCatching { registrar.getOrRegister(forceFresh = true, bypassCooldown = true) }.getOrNull()
            } else if (ranking == null) {
                runCatching { registrar.registerTemporary() }.getOrNull()
            } else {
                null
            }
            if (freshId != null) {
                executeSignedJson(
                    signed = buildCatalogSigned(freshId),
                    method = if (ranking != null) "GET" else "POST",
                    timeoutMs = 7000L,
                    preserveLargeFields = listOf("series_id", "vid")
                )
            } else {
                throw e
            }
        }
        if (payload.optInt("code", -1) != 0) error("App 目录服务暂不可用")
        val data = payload.optJSONObject("data") ?: error("App 目录缺少数据")

        val allowedTypes = when (category) {
            CatalogCategory.HOT_DRAMA, CatalogCategory.NEW_DRAMA -> setOf(1, 1004)
            CatalogCategory.REAL_DRAMA, CatalogCategory.HOT_REAL -> setOf(1)
            else -> setOf(1004)
        }

        val rows = ArrayList<JSONObject>()
        var genres = catalogGenres[category.key].orEmpty()
        var filterGroups = catalogFilterGroups[category.key].orEmpty()
        val hasMore: Boolean
        val nextOffset: Int
        val nextSessionId: String

        if (ranking != null) {
            val view = data.optJSONObject("cell_view") ?: error("榜单数据异常")
            val cellData = view.optJSONArray("cell_data") ?: JSONArray()
            for (i in 0 until cellData.length()) {
                val cell = cellData.optJSONObject(i) ?: continue
                val arr = cell.optJSONArray("video_data")
                if (arr != null) {
                    for (j in 0 until arr.length()) arr.optJSONObject(j)?.let { rows.add(it) }
                } else {
                    cell.optJSONObject("video_data")?.let { rows.add(it) }
                }
            }
            hasMore = view.optBoolean("has_more", false)
            nextOffset = view.optInt("next_offset", -1)
            nextSessionId = view.optString("session_id", "")
        } else {
            val arr = data.optJSONArray("video_data") ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { rows.add(it) }
            val selectorRows = data.optJSONArray("selector_rows")
            if (selectorRows != null && (page == 1 || selectorRows.length() > 0)) {
                val extractedGenres = ArrayList<GenreItem>()
                val seenSlugs = HashSet<String>()
                val extractedGroups = ArrayList<CatalogFilterGroup>()
                for (i in 0 until selectorRows.length()) {
                    val row = selectorRows.optJSONObject(i) ?: continue
                    val rowType = row.optString("type")
                    val items = row.optJSONArray("items") ?: continue
                    if (rowType == "category_dim_theme") {
                        for (j in 0 until items.length()) {
                            val item = items.optJSONObject(j) ?: continue
                            val slug = item.optString("selector_item_id")
                            val label = cleanTitle(item.optString("show_name"))
                            if (Regex("^cate_\\d{1,8}$").matches(slug) && label.isNotEmpty() && seenSlugs.add(slug)) {
                                extractedGenres.add(GenreItem(slug, label))
                            }
                        }
                    } else if (rowType == "sort" || rowType == "gender" || rowType == "creation_status") {
                        val opts = ArrayList<GenreItem>()
                        val seenOpts = HashSet<String>()
                        for (j in 0 until items.length()) {
                            val item = items.optJSONObject(j) ?: continue
                            val slug = item.optString("selector_item_id").trim()
                            val label = cleanTitle(item.optString("show_name"))
                            if (slug.isNotEmpty() && label.isNotEmpty() && seenOpts.add(slug)) {
                                opts.add(GenreItem(slug, label))
                            }
                        }
                        if (opts.size >= 2) {
                            val groupLabel = when (rowType) {
                                "sort" -> "排序"
                                "gender" -> "频道"
                                else -> "状态"
                            }
                            extractedGroups.add(CatalogFilterGroup(type = rowType, label = groupLabel, items = opts))
                        }
                    }
                }
                if (extractedGenres.isNotEmpty()) {
                    genres = extractedGenres
                    catalogGenres[category.key] = genres
                }
                if (extractedGroups.isNotEmpty()) {
                    filterGroups = extractedGroups
                    catalogFilterGroups[category.key] = filterGroups
                }
            }
            hasMore = data.optBoolean("has_more", false)
            nextOffset = data.optInt("next_offset", -1)
            nextSessionId = data.optString("session_id", "")
        }

        val seen = HashSet<String>()
        val summaries = ArrayList<DramaSummary>()
        val nowSec = System.currentTimeMillis() / 1000L
        for ((idx, v) in rows.withIndex()) {
            val id = v.optString("series_id", "").trim()
            val title = cleanTitle(
                v.optString("title").ifEmpty { v.optString("series_title").ifEmpty { v.optString("series_name") } }
            )
            val contentType = v.optInt("content_type", -1)
            if (!Regex("^\\d{1,30}$").matches(id) || title.isEmpty() || !seen.add(id) || contentType !in allowedTypes) continue
            val tags = ArrayList<String>()
            val subList = v.optJSONArray("sub_title_list")
            if (subList != null) {
                for (j in 0 until minOf(subList.length(), 4)) {
                    val c = cleanTitle(subList.optJSONObject(j)?.optString("content"))
                    if (c.isNotEmpty()) tags.add(c)
                }
            }
            val rawCat = v.opt("category_schema")
            val categoryNames = DramaTagger.parseCategoryNames(rawCat)
            val displayTags = DramaTagger.pickDisplayTags(categoryNames)
            val parsedGender = DramaTagger.parseGender(rawCat)
            val officialRating = DramaTagger.parseOfficialRating(v)
            val platformScore = DramaTagger.parsePlatformScore(v)
            ratingCache.put(id, officialRating, platformScore, parsedGender)
            val cachedRating = ratingCache.get(id)
            val gender = if (parsedGender >= 0) parsedGender else (cachedRating?.gender ?: -1)
            val createTimeSec = v.optLong("create_time", 0L).coerceAtLeast(0L)
            val isNewTag = DramaTagger.parseNewTag(v) || (createTimeSec > 0L && (nowSec - createTimeSec) in 0L..(7L * 86400L))
            val ep1Vid = v.optString("vid", "").trim().takeIf { Regex("^\\d{6,30}$").matches(it) } ?: ""
            val mergedTags = (categoryNames + tags).distinct()
            summaries.add(
                DramaSummary(
                    seriesId = id,
                    title = title,
                    cover = compatibleCover(v.optString("cover")),
                    episodeCount = v.optInt("episode_cnt", 0),
                    description = cleanTitle(v.optString("video_desc").ifEmpty { v.optString("series_intro") }),
                    tags = mergedTags,
                    rank = if (ranking != null) ((page - 1) * 20 + idx + 1) else null,
                    categoryNames = categoryNames,
                    displayTags = displayTags,
                    gender = gender,
                    createTimeSec = createTimeSec,
                    isNewTag = isNewTag,
                    officialRating = officialRating ?: cachedRating?.rating,
                    platformScore = platformScore ?: cachedRating?.platformScore,
                    initialVid = ep1Vid
                )
            )
        }

        if (hasMore && nextOffset > cursor.offset && nextSessionId.isNotEmpty()) {
            cursors[page + 1] = CursorState(nextOffset, nextSessionId)
        } else {
            cursors.remove(page + 1)
        }
        ratingCache.saveIfDirty()

        return CatalogPageResult(
            items = summaries,
            genres = genres,
            filterGroups = filterGroups,
            page = page,
            hasMore = hasMore && page < 50 && cursors.containsKey(page + 1)
        )
    }

    private fun fetchWebCatalog(category: CatalogCategory, genre: String, page: Int): CatalogPageResult {
        val url = if (genre.isNotEmpty()) {
            "$SITE/category/${category.key}/$genre${if (page > 1) "?page=$page" else ""}"
        } else {
            "$SITE/category/${category.key}${if (page > 1) "?page=$page" else ""}"
        }
        val html = executePlainGetText(url, mapOf("User-Agent" to WEB_UA, "Referer" to "$SITE/"))
        val router = extractRouterData(html)
        val loader = router.optJSONObject("loaderData") ?: error("网站目录数据缺失")
        var data: JSONObject? = null
        val keys = loader.keys()
        while (keys.hasNext()) {
            val valObj = loader.optJSONObject(keys.next()) ?: continue
            if (valObj.optJSONObject("categoryRoute")?.optString("contentType") == category.key) {
                data = valObj
                break
            }
        }
        val pageData = data ?: error("网站目录解析失败")
        val list = pageData.optJSONArray("recommendList") ?: JSONArray()
        val seen = HashSet<String>()
        val items = ArrayList<DramaSummary>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val id = item.optString("series_id")
            val title = cleanTitle(item.optString("series_name"))
            if (!Regex("^\\d{6,}$").matches(id) || title.isEmpty() || !seen.add(id)) continue
            val tagsArr = item.optJSONArray("tags")
            val tags = ArrayList<String>()
            if (tagsArr != null) {
                for (j in 0 until minOf(tagsArr.length(), 4)) {
                    val t = cleanTitle(tagsArr.optString(j))
                    if (t.isNotEmpty()) tags.add(t)
                }
            }
            items.add(
                DramaSummary(
                    seriesId = id,
                    title = title,
                    cover = compatibleCover(item.optString("series_cover")),
                    episodeCount = item.optInt("episode_cnt", 0),
                    tags = tags,
                    episodeLabel = cleanTitle(item.optString("episode_right_text"))
                )
            )
        }
        val pagination = pageData.optJSONObject("pagination")
        val totalPages = pagination?.optInt("totalPages", 1) ?: 1
        return CatalogPageResult(items = items, genres = emptyList(), page = page, hasMore = page < totalPages)
    }

    // ---- Search ----

    fun parseSeriesIdFromInput(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (Regex("^\\d{6,30}$").matches(trimmed)) return trimmed
        val httpMatch = Regex("https?://[^\\s]+").find(trimmed)?.value
            ?.trimEnd(',', '.', ';', '!', '?', ')', ']', '}', '，', '。', '！', '？', '；', '、', '》', '」', '”', '’', '"', '\'')
            ?: return null
        val url = httpMatch.toHttpUrlOrNull() ?: return null
        if (!url.host.equals("hongguoduanju.com", ignoreCase = true) &&
            !url.host.endsWith(".hongguoduanju.com", ignoreCase = true)
        ) {
            return null
        }
        url.queryParameter("series_id")?.takeIf { Regex("^\\d{6,30}$").matches(it) }?.let { return it }
        url.queryParameter("book_id")?.takeIf { Regex("^\\d{6,30}$").matches(it) }?.let { return it }
        Regex("^/(?:player|book|series)/(\\d{6,30})").find(url.encodedPath)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    private fun parseSearchVideoItem(
        video: JSONObject,
        fallbackTitle: String = "",
        fallbackDesc: String = ""
    ): DramaSummary? {
        val sid = video.optString("series_id").trim()
        if (!Regex("^\\d{6,30}$").matches(sid)) return null
        if (video.optBoolean("disable_play", false)) return null
        val epCnt = video.optInt("episode_cnt", video.optInt("episode_count", 0))
        if (epCnt <= 0) return null
        val title = cleanTitle(
            video.optString("title")
                .ifBlank { video.optString("series_name") }
                .ifBlank { fallbackTitle }
        )
        if (title.isEmpty()) return null
        val cover = compatibleCover(video.optString("cover").ifBlank { video.optString("series_cover") })
        val desc = cleanTitle(
            video.optString("series_intro")
                .ifBlank { video.optString("video_desc") }
                .ifBlank { fallbackDesc }
        )
        val detailObj = video.optJSONObject("video_detail")
        val followedCnt = video.optLong("followed_cnt", 0L)
            .takeIf { it > 0L }
            ?: detailObj?.optLong("followed_cnt", 0L)
            ?: 0L
        val playCnt = video.optLong("play_cnt", 0L)
            .takeIf { it > 0L }
            ?: detailObj?.optLong("series_play_cnt", 0L)
            ?: 0L
        return DramaSummary(
            seriesId = sid,
            title = title,
            cover = cover,
            episodeCount = epCnt,
            description = desc,
            followedCount = followedCnt,
            seriesPlayCount = playCnt
        )
    }

    internal fun parseAppSearchTab(tab: JSONObject, page: Int): SearchPageResult {
        val cells = tab.optJSONArray("data") ?: JSONArray()
        val seen = HashSet<String>()
        val items = ArrayList<DramaSummary>()
        val officialSeriesIds = LinkedHashSet<String>()
        val officialOtherVersionIds = LinkedHashSet<String>()

        for (i in 0 until cells.length()) {
            val cell = cells.optJSONObject(i) ?: continue
            val hlTitle = cell.optJSONObject("search_high_light")?.optJSONObject("title")?.optString("text")
            val cellFallbackTitle = hlTitle?.takeIf { it.isNotBlank() } ?: cell.optString("cell_name")
            val cellFallbackDesc = cell.optString("series_intro")

            val vArr = cell.optJSONArray("video_data")
            if (vArr != null) {
                for (j in 0 until vArr.length()) {
                    val candidate = vArr.optJSONObject(j) ?: continue
                    val parsed = parseSearchVideoItem(
                        video = candidate,
                        fallbackTitle = if (j == 0) cellFallbackTitle else "",
                        fallbackDesc = if (j == 0) cellFallbackDesc else ""
                    ) ?: continue
                    if (seen.add(parsed.seriesId)) {
                        items.add(parsed)
                    }
                }
            }

            val lynxRaw = cell.optString("lynx_data", "")
            if (lynxRaw.isNotBlank()) {
                val preservedLynx = Regex("(\"(?:series_id|vid)\"\\s*:\\s*)(-?\\d{6,})(?=\\s*[,}\\]])")
                    .replace(lynxRaw, "$1\"$2\"")
                val lynxObj = runCatching { JSONObject(preservedLynx) }.getOrNull() ?: continue
                val lynxName = lynxObj.optString("cell_name", cell.optString("cell_name"))
                val lynxUrl = lynxObj.optString("cell_url", cell.optString("cell_url"))
                val isOfficialSeries = lynxName.contains("系列") || lynxUrl.contains("same_ip_same_series")
                val isOfficialOtherVersion = lynxName.contains("其他版本") || lynxUrl.contains("same_ip_diff_series")
                val cellDataArr = lynxObj.optJSONArray("cell_data") ?: continue
                for (k in 0 until cellDataArr.length()) {
                    val sub = cellDataArr.optJSONObject(k) ?: continue
                    val subVideos = sub.optJSONArray("video_data") ?: continue
                    for (m in 0 until subVideos.length()) {
                        val candidate = subVideos.optJSONObject(m) ?: continue
                        val parsed = parseSearchVideoItem(candidate) ?: continue
                        if (isOfficialSeries) {
                            officialSeriesIds.add(parsed.seriesId)
                        } else if (isOfficialOtherVersion) {
                            officialOtherVersionIds.add(parsed.seriesId)
                        }
                        if (seen.add(parsed.seriesId)) {
                            items.add(parsed)
                        }
                    }
                }
            }
        }

        val hasMore = tab.optBoolean("has_more", false) && page < 50
        val nextCursor = SearchCursor(
            searchId = tab.optString("search_id", ""),
            passback = tab.optString("passback", ""),
            nextOffset = if (tab.has("next_offset")) tab.optInt("next_offset") else null
        )
        return SearchPageResult(
            items = items,
            page = page,
            hasMore = hasMore,
            cursor = nextCursor,
            officialSeriesIds = officialSeriesIds,
            officialOtherVersionIds = officialOtherVersionIds
        )
    }

    suspend fun searchDramas(
        keyword: String,
        page: Int = 1,
        cursor: SearchCursor? = null
    ): SearchPageResult = withContext(Dispatchers.IO) {
        val cleanKw = cleanTitle(keyword).take(80)
        require(cleanKw.isNotEmpty()) { "请输入搜索关键词" }
        try {
            val identity = activeIdentity()
            val cookie = currentCookieHeader()
            val signed = LegacySigner.signedSearchRequest(
                keyword = cleanKw,
                page = page,
                searchId = cursor?.searchId,
                passback = cursor?.passback,
                nextOffset = cursor?.nextOffset,
                identity = identity,
                cookieHeader = cookie,
                isLoggedIn = !cookie.isNullOrBlank()
            )
            val payload = executeSignedJson(
                signed = signed,
                method = "GET",
                timeoutMs = 8000L,
                preserveLargeFields = listOf("series_id", "vid")
            )
            if (payload.optInt("code", 0) != 0) error("App 搜索错误")
            val tabs = payload.optJSONArray("search_tabs")
                ?: payload.optJSONObject("data")?.optJSONArray("search_tabs")
                ?: error("App 搜索结构异常")
            var targetTab: JSONObject? = null
            for (i in 0 until tabs.length()) {
                val t = tabs.optJSONObject(i) ?: continue
                if (t.optInt("tab_type", -1) == 11) {
                    targetTab = t
                    break
                }
            }
            val tab = targetTab ?: error("未找到短剧搜索结果")
            parseAppSearchTab(tab, page)
        } catch (_: Exception) {
            searchWebsite(cleanKw, page)
        }
    }

    private fun searchWebsite(keyword: String, page: Int): SearchPageResult {
        val encoded = URLEncoder.encode(keyword, StandardCharsets.UTF_8.name())
        val url = "$SITE/api/search/result?query=$encoded&page=$page"
        val raw = executePlainGetText(url, mapOf("User-Agent" to WEB_UA, "Referer" to "$SITE/"))
        val json = JSONObject(raw)
        val list = json.optJSONArray("searchList") ?: JSONArray()
        val seen = HashSet<String>()
        val items = ArrayList<DramaSummary>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val videoData = item.optJSONObject("video_data")?.takeIf { it.length() > 0 } ?: item
            if (videoData.optBoolean("disable_play", false)) continue
            val hasEpField = videoData.has("episode_cnt") || videoData.has("episode_count")
            val epCnt = videoData.optInt("episode_cnt", videoData.optInt("episode_count", 0))
            if (hasEpField && epCnt <= 0) continue
            val sid = videoData.optString("series_id").ifEmpty { item.optString("series_id") }.trim()
            val title = cleanTitle(
                videoData.optString("series_name").ifEmpty { videoData.optString("series_title").ifEmpty { item.optString("name") } }
            )
            if (!Regex("^\\d{6,}$").matches(sid) || title.isEmpty() || !seen.add(sid)) continue
            items.add(
                DramaSummary(
                    seriesId = sid,
                    title = title,
                    cover = compatibleCover(videoData.optString("series_cover").ifEmpty { videoData.optString("cover") }),
                    episodeCount = epCnt.coerceAtLeast(0),
                    description = cleanTitle(videoData.optString("series_intro"))
                )
            )
        }
        return SearchPageResult(items = items, page = page, hasMore = items.size >= 8 && page < 10, cursor = null)
    }

    // ---- Series Detail & Live Zero-Cache Related Dramas ----

    fun peekSeriesDetail(seriesId: String): DramaDetail? {
        val cached = detailCache[seriesId] ?: return null
        return if (cached.first > System.currentTimeMillis()) cached.second else null
    }

    fun warmDetailCache(detail: DramaDetail) {
        if (detail.seriesId.isNotBlank() && detail.episodes.isNotEmpty()) {
            detailCache.putIfAbsent(detail.seriesId, (System.currentTimeMillis() + 300_000L) to detail)
            pruneTimedCache(detailCache, 80) { expiresAt, now -> expiresAt <= now }
        }
    }

    private fun mergeCandidates(
        base: List<DramaSummary>,
        incoming: List<DramaSummary>
    ): List<DramaSummary> {
        val map = LinkedHashMap<String, DramaSummary>()
        for (item in base) {
            if (item.seriesId.isNotBlank()) {
                val prev = map[item.seriesId]
                map[item.seriesId] = if (prev == null) item else SeriesSeasonMatcher.preferBetterSummary(prev, item)
            }
        }
        for (item in incoming) {
            if (item.seriesId.isNotBlank()) {
                val prev = map[item.seriesId]
                map[item.seriesId] = if (prev == null) item else SeriesSeasonMatcher.preferBetterSummary(prev, item)
            }
        }
        return map.values.toList()
    }

    suspend fun fetchRelatedDramas(current: DramaSummary): RelatedDramaBundle = withContext(Dispatchers.IO) {
        val keyword = SeriesSeasonMatcher.extractSearchKeyword(current.title)
        if (keyword.isBlank() || SeriesSeasonMatcher.normalizeForMatch(keyword).length < 2) {
            return@withContext RelatedDramaBundle(
                keyword = current.title,
                seasons = emptyList(),
                related = emptyList()
            )
        }

        val appP1Job = async { runCatching { searchDramas(keyword = keyword, page = 1) } }
        val webP1Job = async { runCatching { searchWebsite(keyword = keyword, page = 1) } }
        val appP1Res = appP1Job.await()
        val webP1Res = webP1Job.await()
        val appP1 = appP1Res.getOrNull()
        val webP1 = webP1Res.getOrNull()
        if (appP1 == null && webP1 == null) {
            throw (appP1Res.exceptionOrNull() ?: webP1Res.exceptionOrNull() ?: IllegalStateException("相关作品搜索失败"))
        }

        var merged = mergeCandidates(appP1?.items.orEmpty(), webP1?.items.orEmpty())
        val officialSeriesIds = LinkedHashSet<String>().apply {
            appP1?.officialSeriesIds?.let { addAll(it) }
        }
        val officialOtherVersionIds = LinkedHashSet<String>().apply {
            appP1?.officialOtherVersionIds?.let { addAll(it) }
        }

        val initialClassified = SeriesSeasonMatcher.classifyRelatedDramas(
            current = current,
            searchCandidates = merged,
            officialSeriesIds = officialSeriesIds,
            officialOtherVersionIds = officialOtherVersionIds
        )

        var nextPage = 2
        var hasMore = (appP1?.hasMore == true) || (webP1?.hasMore == true)
        var cursor: SearchCursor? = appP1?.cursor

        if (appP1 != null && appP1.hasMore && initialClassified.second.size < 6) {
            val appP2 = runCatching {
                searchDramas(keyword = keyword, page = 2, cursor = appP1.cursor)
            }.getOrNull()
            if (appP2 != null) {
                merged = mergeCandidates(merged, appP2.items)
                officialSeriesIds.addAll(appP2.officialSeriesIds)
                officialOtherVersionIds.addAll(appP2.officialOtherVersionIds)
                nextPage = 3
                hasMore = appP2.hasMore
                cursor = appP2.cursor
            }
        }

        var finalClassified = SeriesSeasonMatcher.classifyRelatedDramas(
            current = current,
            searchCandidates = merged,
            officialSeriesIds = officialSeriesIds,
            officialOtherVersionIds = officialOtherVersionIds
        )

        if (finalClassified.first.size < 2) {
            val shortPrefix = SeriesSeasonMatcher.extractShortPrefixKeyword(keyword)
            if (shortPrefix != null) {
                val extraWeb = runCatching { searchWebsite(keyword = shortPrefix, page = 1) }.getOrNull()
                if (extraWeb != null && extraWeb.items.isNotEmpty()) {
                    merged = mergeCandidates(merged, extraWeb.items)
                    finalClassified = SeriesSeasonMatcher.classifyRelatedDramas(
                        current = current,
                        searchCandidates = merged,
                        officialSeriesIds = officialSeriesIds,
                        officialOtherVersionIds = officialOtherVersionIds
                    )
                }
            }
        }

        RelatedDramaBundle(
            keyword = keyword,
            seasons = finalClassified.first,
            related = finalClassified.second,
            nextPage = nextPage,
            hasMore = hasMore,
            cursor = cursor,
            officialSeriesIds = officialSeriesIds,
            officialOtherVersionIds = officialOtherVersionIds
        )
    }

    suspend fun fetchMoreRelatedDramas(
        current: DramaSummary,
        bundle: RelatedDramaBundle
    ): RelatedDramaBundle = withContext(Dispatchers.IO) {
        if (!bundle.hasMore || bundle.keyword.isBlank()) return@withContext bundle

        val pageRes = if (bundle.cursor != null) {
            searchDramas(keyword = bundle.keyword, page = bundle.nextPage, cursor = bundle.cursor)
        } else {
            searchWebsite(keyword = bundle.keyword, page = bundle.nextPage)
        }

        val existing = bundle.seasons.map { it.summary } + bundle.related.map { it.summary }
        val existingIds = existing.mapTo(HashSet()) { it.seriesId }
        val newUniqueCount = pageRes.items.count { it.seriesId !in existingIds }
        val merged = mergeCandidates(existing, pageRes.items)
        val officialSeriesIds = (bundle.officialSeriesIds + pageRes.officialSeriesIds)
        val officialOtherVersionIds = (bundle.officialOtherVersionIds + pageRes.officialOtherVersionIds)

        val classified = SeriesSeasonMatcher.classifyRelatedDramas(
            current = current,
            searchCandidates = merged,
            officialSeriesIds = officialSeriesIds,
            officialOtherVersionIds = officialOtherVersionIds
        )
        val moreAvailable = if (pageRes.cursor != null) {
            pageRes.hasMore
        } else {
            pageRes.hasMore && newUniqueCount > 0
        }

        bundle.copy(
            seasons = classified.first,
            related = classified.second,
            nextPage = bundle.nextPage + 1,
            hasMore = moreAvailable,
            cursor = pageRes.cursor,
            officialSeriesIds = officialSeriesIds,
            officialOtherVersionIds = officialOtherVersionIds
        )
    }

    suspend fun fetchSeriesDetail(
        seriesId: String,
        forceRefresh: Boolean = false,
        anonymous: Boolean = false
    ): DramaDetail = withContext(Dispatchers.IO) {
        require(Regex("^\\d{6,30}$").matches(seriesId)) { "无效剧集编号" }
        val cached = detailCache[seriesId]
        if (!forceRefresh && cached != null && cached.first > System.currentTimeMillis()) {
            return@withContext cached.second
        }

        val appResult = runCatching { fetchSeriesDetailFromApp(seriesId, anonymous = anonymous) }.getOrNull()
        val result = appResult ?: fetchSeriesDetailFromWeb(seriesId)
        detailCache[seriesId] = (System.currentTimeMillis() + 300_000L) to result
        pruneTimedCache(detailCache, 80) { expiresAt, now -> expiresAt <= now }
        result
    }

    private suspend fun fetchSeriesDetailFromWeb(seriesId: String): DramaDetail = coroutineScope {
        val headers = mapOf("User-Agent" to WEB_UA, "Referer" to "$SITE/")
        val playerJob = async {
            parseWebSeriesDetail(
                executePlainGetText("$SITE/player/$seriesId", headers, timeoutMs = 4_500L),
                seriesId
            )
        }
        val detailJob = async {
            delay(500L)
            parseWebSeriesDetail(
                executePlainGetText("$SITE/detail?series_id=$seriesId", headers, timeoutMs = 4_500L),
                seriesId
            )
        }
        try {
            select<DramaDetail> {
                playerJob.onAwait { d -> detailJob.cancel(); d }
                detailJob.onAwait { d -> playerJob.cancel(); d }
            }
        } catch (firstErr: Exception) {
            // If the earlier route failed fast, give the remaining route a chance
            val second = runCatching {
                if (playerJob.isActive) playerJob.await() else if (detailJob.isActive) detailJob.await() else null
            }.getOrNull()
            playerJob.cancel()
            detailJob.cancel()
            second ?: throw firstErr
        }
    }

    private fun parseWebSeriesDetail(html: String, seriesId: String): DramaDetail {
        val loader = extractRouterData(html).optJSONObject("loaderData") ?: error("剧集详情数据缺失")
        val data = loader.optJSONObject("player_(series_id)/(vid)/page")
            ?: loader.optJSONObject("player_(series_id)/page")
            ?: loader.optJSONObject("detail_page")
            ?: error("未能解析剧集信息")
        if (data.has("isSuccess") && !data.optBoolean("isSuccess", true)) {
            error("官网剧集暂不可用")
        }
        val detail = data.optJSONObject("seriesDetail") ?: error("剧集详情为空")
        val actualSid = detail.optString("series_id", "").trim()
        if (actualSid.isNotEmpty() && actualSid != seriesId) {
            error("官网返回剧集标识不匹配")
        }
        val vids = detail.optJSONArray("vid_list") ?: error("分集列表为空")
        val numericPattern = Regex("^\\d{1,30}$")
        val webTokenPattern = Regex("^v1_[A-Za-z0-9_-]{10,64}$")
        val episodes = ArrayList<EpisodeItem>(vids.length())
        for (i in 0 until vids.length()) {
            val vid = vids.optString(i, "").trim()
            if (numericPattern.matches(vid)) {
                episodes.add(EpisodeItem(vid = vid, index = i + 1, title = "第${i + 1}集"))
            }
        }
        if (episodes.isEmpty()) {
            val accessibleLimit = detail.optInt("accessible_episode_cnt", 0)
            val limit = if (accessibleLimit > 0) minOf(vids.length(), accessibleLimit) else vids.length()
            for (i in 0 until limit) {
                val vid = vids.optString(i, "").trim()
                if (webTokenPattern.matches(vid)) {
                    episodes.add(EpisodeItem(vid = vid, index = i + 1, title = "第${i + 1}集"))
                }
            }
        }
        require(episodes.isNotEmpty()) { "暂无可播分集" }
        return DramaDetail(
            seriesId = seriesId,
            title = cleanTitle(detail.optString("series_name")).ifEmpty { "未命名短剧" },
            cover = compatibleCover(detail.optString("series_cover")),
            description = cleanTitle(detail.optString("series_intro")),
            episodeLabel = cleanTitle(detail.optString("episode_right_text")),
            episodes = episodes
        )
    }

    private fun buildDramaDetailFromVideoData(vd: JSONObject, seriesId: String): DramaDetail? {
        val actualSid = vd.optString("series_id", "").trim()
        if (actualSid.isNotEmpty() && actualSid != seriesId) return null
        val vl = vd.optJSONArray("video_list") ?: return null
        val rawEps = ArrayList<Triple<Int, Boolean, EpisodeItem>>(vl.length())
        for (i in 0 until vl.length()) {
            val item = vl.optJSONObject(i) ?: continue
            val vid = item.optString("vid", "").trim()
            if (!Regex("^\\d{1,30}$").matches(vid)) continue
            val idx = item.optInt("vid_index", i + 1).coerceAtLeast(1)
            val digg = item.optLong("digged_count", 0L).coerceAtLeast(0L)
            val cmt = item.optLong("comment_count", 0L).coerceAtLeast(0L)
            val isNewly = item.optBoolean("is_newly_update", false)
            rawEps.add(
                Triple(
                    idx,
                    isNewly,
                    EpisodeItem(vid = vid, index = idx, title = "第${idx}集", diggCount = digg, commentCount = cmt)
                )
            )
        }
        if (rawEps.isEmpty()) return null
        val sortedRows = rawEps.sortedBy { it.first }
        val sortedEps = sortedRows.mapIndexed { idx, pair ->
            pair.third.copy(index = idx + 1, title = "第${idx + 1}集")
        }
        val newlyCount = sortedRows.count { it.second }
        val followedCnt = vd.optLong("followed_cnt", 0L).coerceAtLeast(0L)
        val seriesPlayCnt = vd.optLong("series_play_cnt", 0L).coerceAtLeast(0L)
        val epLabel = cleanTitle(vd.optString("episode_right_text")).ifEmpty { "全${sortedEps.size}集" }
        val isCompleted = parseCompletedStatus(epLabel)
        val createTimeSec = vd.optLong("create_time", 0L).coerceAtLeast(0L)
        val rawCat = vd.opt("category_schema")
        val categoryNames = DramaTagger.parseCategoryNames(rawCat)
        val displayTags = DramaTagger.pickDisplayTags(categoryNames)
        val parsedGender = DramaTagger.parseGender(rawCat)
        val gender = if (parsedGender >= 0) parsedGender else (ratingCache.get(seriesId)?.gender ?: -1)
        val quality = buildQuality(
            seriesId = seriesId,
            episodeDiggs = sortedEps.map { it.diggCount },
            episodeComments = sortedEps.map { it.commentCount },
            followedCount = followedCnt,
            seriesPlayCount = seriesPlayCnt,
            createTimeSec = createTimeSec,
            isCompleted = isCompleted,
            newlyUpdatedCount = newlyCount
        )
        return DramaDetail(
            seriesId = seriesId,
            title = cleanTitle(vd.optString("series_title")).ifEmpty { "未命名短剧" },
            cover = compatibleCover(vd.optString("series_cover").ifEmpty { vd.optString("cover_url") }),
            description = cleanTitle(vd.optString("series_intro")),
            episodeLabel = epLabel,
            episodes = sortedEps,
            followedCount = followedCnt,
            seriesPlayCount = seriesPlayCnt,
            quality = quality,
            categoryNames = categoryNames,
            displayTags = displayTags,
            gender = gender,
            createTimeSec = createTimeSec,
            isCompleted = isCompleted
        )
    }

    private fun parseDirectoryAllItemsDetail(data: JSONObject, seriesId: String): DramaDetail? {
        val itemList = data.optJSONArray("item_data_list") ?: return null
        val episodes = ArrayList<EpisodeItem>(itemList.length())
        val seen = HashSet<String>(itemList.length())
        for (i in 0 until itemList.length()) {
            val row = itemList.optJSONObject(i) ?: continue
            val vid = row.optString("item_id", "").trim()
            if (!Regex("^\\d{1,30}$").matches(vid) || !seen.add(vid)) continue
            val epIdx = episodes.size + 1
            val epTitle = cleanTitle(row.optString("title")).ifEmpty { "第${epIdx}集" }
            episodes.add(EpisodeItem(vid = vid, index = epIdx, title = epTitle))
        }
        if (episodes.isEmpty()) return null
        val bookInfo = data.optJSONObject("book_info")
        val epLabel = cleanTitle(bookInfo?.optString("sub_info")).ifEmpty { "全${episodes.size}集" }
        return DramaDetail(
            seriesId = seriesId,
            title = cleanTitle(bookInfo?.optString("book_name")).ifEmpty { "未命名短剧" },
            cover = compatibleCover(bookInfo?.optString("thumb_url")),
            description = cleanTitle(bookInfo?.optString("abstract")),
            episodeLabel = epLabel,
            episodes = episodes
        )
    }

    private suspend fun fetchSeriesDetailFromApp(
        seriesId: String,
        anonymous: Boolean = false
    ): DramaDetail {
        detailThrottleMutex.withLock {
            val wait = detailReadyAtMs - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            detailReadyAtMs = System.currentTimeMillis() + 240L
        }
        var identity = if (anonymous) {
            registrar.getOrRegister(forceFresh = false, bypassCooldown = true)
        } else {
            activeIdentity()
        }
        var activeCookie = if (anonymous) null else currentCookieHeader()
        val videoDetailBody = JSONObject().apply {
            put("series_id", seriesId)
            put("biz_param", JSONObject().apply {
                put("caller_scene", "single_col")
                put("detail_page_version", 0)
                put("from_video_id", "")
                put("need_all_video_definition", false)
                put("need_mp4_align", false)
                put("source", 4)
                put("video_id_type", 1)
            })
        }.toString()

        var lastErr: Exception? = null
        var refreshedDevice = false
        suspend fun rotateIdentityIfNeeded() {
            if (refreshedDevice) return
            refreshedDevice = true
            activeCookie = null
            runCatching {
                identity = if (anonymous) {
                    registrar.registerTemporary()
                } else {
                    registrar.getOrRegister(forceFresh = true, bypassCooldown = true)
                }
            }
        }

        // Route 1: Primary POST /novel/player/video_detail/v1/ with player signing (Argus + Ladon)
        val playerDetailHosts = listOf(
            "api5-normal-sinfonlineb.fqnovel.com",
            "api5-normal-sinfonlinea.fqnovel.com",
            "api5-normal-sinfonlinec.fqnovel.com"
        )
        for (host in playerDetailHosts) {
            val signed = LegacySigner.buildPlayerVideoDetailRequest(
                payloadJson = videoDetailBody,
                identity = identity,
                hostOverride = host,
                cookieHeader = activeCookie
            )
            try {
                val res = executeSignedJson(
                    signed = signed,
                    method = "POST",
                    timeoutMs = 10_000L,
                    preserveLargeFields = listOf("series_id", "vid")
                )
                val bizCode = res.optInt("code", -1)
                if (bizCode == 110001) {
                    rotateIdentityIfNeeded()
                    continue
                }
                if (bizCode != 0) continue
                val vd = res.optJSONObject("data")?.optJSONObject("video_data") ?: continue
                buildDramaDetailFromVideoData(vd, seriesId)?.let { return it }
            } catch (e: Exception) {
                lastErr = e
                if (e is EmptyResponseException) {
                    rotateIdentityIfNeeded()
                }
            }
        }

        // Route 2: Fallback GET /novel/player/multi_video_detail/v1/ with metadata signing
        for (host in listOf("api5-normal-sinfonlineb.fqnovel.com", "api5-normal-sinfonlinea.fqnovel.com")) {
            val signed = LegacySigner.signedMetadataRequest(
                apiPath = LegacySigner.MULTI_VIDEO_DETAIL_PATH,
                values = mapOf("series_id" to seriesId, "req_type" to "0"),
                payloadJson = null,
                host = host,
                cookieHeader = activeCookie,
                identity = identity
            )
            try {
                val res = executeSignedJson(
                    signed = signed,
                    method = "GET",
                    timeoutMs = 9_000L,
                    preserveLargeFields = listOf("series_id", "vid")
                )
                if (res.optInt("code", -1) != 0) continue
                val data = res.optJSONObject("data") ?: continue
                val vd = data.optJSONObject(seriesId)?.optJSONObject("video_data")
                    ?: data.optJSONObject("video_data")
                    ?: continue
                buildDramaDetailFromVideoData(vd, seriesId)?.let { return it }
            } catch (e: Exception) {
                lastErr = e
            }
        }

        // Route 3: Directory items fallback GET /reading/bookapi/directory/all_items/v
        runCatching {
            val signed = LegacySigner.signedMetadataRequest(
                apiPath = LegacySigner.DIRECTORY_ALL_ITEMS_PATH,
                values = mapOf("book_id" to seriesId, "need_version" to "1"),
                payloadJson = null,
                host = "api5-normal-sinfonlineb.fqnovel.com",
                cookieHeader = activeCookie,
                identity = identity
            )
            val res = executeSignedJson(
                signed = signed,
                method = "GET",
                timeoutMs = 8_000L,
                preserveLargeFields = listOf("item_id", "book_id")
            )
            if (res.optInt("code", -1) == 0) {
                val data = res.optJSONObject("data")
                if (data != null) {
                    parseDirectoryAllItemsDetail(data, seriesId)?.let { return it }
                }
            }
        }.onFailure { if (it is Exception) lastErr = it }

        throw (lastErr ?: IllegalStateException("剧集分集列表加载失败"))
    }

    // ---- Playback URL Resolution (Multi-Host V5/Legacy + Web Direct MP4 + Preload Fallback) ----

    suspend fun fetchEpisodePlayInfo(
        vid: String,
        preferredQuality: QualityPreference = QualityPreference.AUTO,
        seriesId: String? = null,
        bypassCooldown: Boolean = false,
        isBackground: Boolean = false
    ): EpisodePlayResult = withContext(Dispatchers.IO) {
        val isNumericVid = Regex("^\\d{1,30}$").matches(vid)
        val isWebTokenVid = Regex("^v1_[A-Za-z0-9_-]{10,64}$").matches(vid)
        require(isNumericVid || isWebTokenVid) { "分集编号无效" }
        val prefetched = prefetchedVariantsCache[vid]?.takeIf {
            System.currentTimeMillis() - it.first < 10 * 60_000L
        }?.second
        if (!bypassCooldown && !prefetched.isNullOrEmpty() && (isBackground || canReusePrefetchedVariants(prefetched, preferredQuality))) {
            return@withContext EpisodePlayResult(vid = vid, variants = rankPlayVariants(prefetched, preferredQuality))
        }

        if (isWebTokenVid) {
            val webVariant = fetchPlayUrlFromWeb(vid, seriesId)
                ?: throw IllegalStateException("该公开剧集片源暂不可用，请重试")
            return@withContext EpisodePlayResult(vid = vid, variants = listOf(webVariant))
        }

        if (isBackground) {
            var waitCycles = 0
            while (foregroundPlaybackWaiters.get() > 0 && waitCycles < 16) {
                delay(120L)
                waitCycles++
            }
            playbackMutex.withLock {
                val wait = playbackReadyAtMs - System.currentTimeMillis()
                if (wait > 0) delay(wait)
                playbackReadyAtMs = System.currentTimeMillis() + 500L
            }
        } else {
            foregroundPlaybackWaiters.incrementAndGet()
            try {
                playbackMutex.withLock {
                    val wait = playbackReadyAtMs - System.currentTimeMillis()
                    if (wait > 0) delay(wait)
                    playbackReadyAtMs = System.currentTimeMillis() + 80L
                }
            } finally {
                foregroundPlaybackWaiters.decrementAndGet()
            }
        }

        fun buildPlayPayload(deviceLevel: Int, drScene: String): String = JSONObject().apply {
            put("biz_param", JSONObject().apply {
                put("detail_page_version", 0)
                put("device_level", deviceLevel)
                put("disable_digg_stat", false)
                put("disable_video_relate_book", false)
                put("need_all_video_definition", true)
                put("need_mp4_align", false)
                put("use_os_player", false)
                put("use_server_dns", false)
                put("video_platform", 1024)
            })
            put("mixed_video_id_map", JSONObject().apply {
                put("1004", JSONArray(listOf(vid)))
            })
            put("dr_scene", drScene)
        }.toString()

        val singleVideoModelPayload = JSONObject().apply {
            put("biz_param", JSONObject().apply {
                put("detail_page_version", 0)
                put("device_level", 3)
                put("disable_digg_stat", false)
                put("from_video_id", "")
                put("need_all_video_definition", true)
                put("need_mp4_align", false)
                put("source", 9)
                put("use_os_player", false)
                put("use_server_dns", false)
                put("video_platform", 3)
            })
            put("content_type", 1004)
            put("video_id", vid)
        }.toString()

        val preloadPayload = buildPlayPayload(deviceLevel = 2, drScene = "preload")
        val playerPayload = buildPlayPayload(deviceLevel = 1, drScene = "player")

        // Model endpoints require anonymous identity with NO account cookies
        var identity = registrar.getOrRegister(forceFresh = false, bypassCooldown = bypassCooldown)
        var lastErr: Exception? = null
        var v5ReturnedDataButUnusable = false
        var refreshedDevice = false

        suspend fun recordPlaybackFailure(
            e: Exception,
            allowRefresh: Boolean,
            refreshOnBizUnavailable: Boolean
        ) {
            if (e !is EmptyResponseException || lastErr == null) {
                lastErr = e
            }
            if (e !is EmptyResponseException && e !is java.io.IOException &&
                e.message?.contains("(110001)") != true
            ) {
                v5ReturnedDataButUnusable = true
            }
            val shouldRefresh = allowRefresh && !refreshedDevice && (
                e is EmptyResponseException ||
                    e.message?.contains("(110001)") == true ||
                    (refreshOnBizUnavailable && e.message?.contains("接口暂未提供") == true)
                )
            if (shouldRefresh) {
                refreshedDevice = true
                runCatching {
                    identity = registrar.registerTemporary()
                }
                delay(300L)
            }
        }

        val cascadeDeadlineMs = if (isBackground) Long.MAX_VALUE else System.currentTimeMillis() + 10_000L
        fun remainingTimeoutMs(baseMs: Long): Long =
            if (isBackground) baseMs else minOf(baseMs, (cascadeDeadlineMs - System.currentTimeMillis()).coerceAtLeast(1_500L))
        fun budgetAvailable(): Boolean = isBackground || System.currentTimeMillis() < cascadeDeadlineMs

        val reqTimeoutMs = if (isBackground) 3_500L else 6_000L

        suspend fun runAppPlayTier(
            hosts: List<String>,
            method: String,
            timeoutMs: Long = reqTimeoutMs,
            enableHedgeRace: Boolean = false,
            allowRefresh: Boolean = false,
            refreshOnBizUnavailable: Boolean = false,
            buildRequest: (host: String, currentIdentity: DeviceIdentity) -> MetadataSignedRequest
        ): EpisodePlayResult? {
            if (hosts.isEmpty()) return null
            suspend fun callHost(host: String): EpisodePlayResult {
                val signed = buildRequest(host, identity)
                val resp = executeSignedJson(signed, method = method, timeoutMs = remainingTimeoutMs(timeoutMs))
                return resolvePlayResponse(resp, vid, preferredQuality)
            }

            var startIdx = 0
            if (enableHedgeRace && !isBackground && hosts.size >= 2) {
                val primaryHost = hosts[0]
                val secondaryHost = hosts[1]
                startIdx = 2
                val hedgedWinner = coroutineScope {
                    val primaryStartMs = System.currentTimeMillis()
                    val primaryTask = async {
                        try {
                            Result.success(callHost(primaryHost))
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Result.failure(e)
                        }
                    }
                    val fastOutcome = withTimeoutOrNull(1_200L) { primaryTask.await() }
                    if (fastOutcome != null) {
                        fastOutcome.getOrNull()?.let { result ->
                            playbackHostSelector.recordSuccess(primaryHost, (System.currentTimeMillis() - primaryStartMs).coerceAtLeast(1L))
                            return@coroutineScope result
                        }
                        fastOutcome.exceptionOrNull()?.let { err ->
                            val ex = (err as? Exception) ?: RuntimeException(err)
                            if (ex !is ByteVc2OnlyException && ex !is IncompleteEncryptionException) {
                                playbackHostSelector.recordFailure(primaryHost)
                            }
                            recordPlaybackFailure(ex, allowRefresh = allowRefresh, refreshOnBizUnavailable = refreshOnBizUnavailable)
                        }
                        null
                    } else {
                        val secondaryStartMs = System.currentTimeMillis()
                        val secondaryTask = async {
                            try {
                                Result.success(callHost(secondaryHost))
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                Result.failure(e)
                            }
                        }
                        val firstFinished = select {
                            primaryTask.onAwait { true to it }
                            secondaryTask.onAwait { false to it }
                        }
                        val (firstIsPrimary, firstOutcome) = firstFinished
                        val firstHost = if (firstIsPrimary) primaryHost else secondaryHost
                        val firstLatency = System.currentTimeMillis() - if (firstIsPrimary) primaryStartMs else secondaryStartMs
                        val secondTask = if (firstIsPrimary) secondaryTask else primaryTask
                        val secondHost = if (firstIsPrimary) secondaryHost else primaryHost
                        val secondStart = if (firstIsPrimary) secondaryStartMs else primaryStartMs
                        val winner = firstOutcome.getOrNull()
                        if (winner != null) {
                            secondTask.cancel()
                            playbackHostSelector.recordSuccess(firstHost, firstLatency.coerceAtLeast(1L))
                            return@coroutineScope winner
                        }
                        firstOutcome.exceptionOrNull()?.let { err ->
                            val ex = (err as? Exception) ?: RuntimeException(err)
                            if (ex !is ByteVc2OnlyException && ex !is IncompleteEncryptionException) {
                                playbackHostSelector.recordFailure(firstHost)
                            }
                        }
                        val secondOutcome = secondTask.await()
                        val secondWinner = secondOutcome.getOrNull()
                        if (secondWinner != null) {
                            playbackHostSelector.recordSuccess(secondHost, (System.currentTimeMillis() - secondStart).coerceAtLeast(1L))
                            return@coroutineScope secondWinner
                        }
                        secondOutcome.exceptionOrNull()?.let { err ->
                            val ex = (err as? Exception) ?: RuntimeException(err)
                            if (ex !is ByteVc2OnlyException && ex !is IncompleteEncryptionException) {
                                playbackHostSelector.recordFailure(secondHost)
                            }
                            recordPlaybackFailure(ex, allowRefresh = allowRefresh, refreshOnBizUnavailable = refreshOnBizUnavailable)
                        }
                        null
                    }
                }
                if (hedgedWinner != null) return hedgedWinner
            }

            for (i in startIdx until hosts.size) {
                if (!budgetAvailable()) break
                val host = hosts[i]
                val startMs = System.currentTimeMillis()
                try {
                    val result = callHost(host)
                    playbackHostSelector.recordSuccess(host, (System.currentTimeMillis() - startMs).coerceAtLeast(1L))
                    return result
                } catch (e: Exception) {
                    if (e !is ByteVc2OnlyException && e !is IncompleteEncryptionException) {
                        playbackHostSelector.recordFailure(host)
                    }
                    recordPlaybackFailure(e, allowRefresh = allowRefresh, refreshOnBizUnavailable = refreshOnBizUnavailable)
                }
            }
            return null
        }

        // Tier 1: Primary V5 GET /reading/bookapi/video_tab/multi_video_model/v1/ (upstream policy revision 2)
        runAppPlayTier(
            hosts = playbackHostSelector.orderedHosts(LegacySigner.VIDEO_TAB_HOSTS, if (isBackground) 2 else 4),
            method = "GET",
            enableHedgeRace = true,
            allowRefresh = true,
            refreshOnBizUnavailable = true
        ) { host, id ->
            LegacySigner.buildV5VideoTabRequest(
                vid = vid,
                identity = id,
                hostOverride = host,
                cookieHeader = null
            )
        }?.let { return@withContext it }

        // Tier 1b: Legacy player-signed (Argus + Ladon) GET /reading/bookapi/video_tab/multi_video_model/v1/ fallback
        if (!v5ReturnedDataButUnusable && budgetAvailable()) {
            runAppPlayTier(
                hosts = playbackHostSelector.orderedHosts(LegacySigner.VIDEO_TAB_HOSTS, if (isBackground) 1 else 2),
                method = "GET"
            ) { host, id ->
                LegacySigner.buildPlayerVideoTabRequest(
                    vid = vid,
                    identity = id,
                    hostOverride = host,
                    cookieHeader = null
                )
            }?.let { return@withContext it }
        }

        // Tier 2: V5 POST /novel/player/video_model/v1/ fallback
        if (!v5ReturnedDataButUnusable && budgetAvailable()) {
            runAppPlayTier(
                hosts = playbackHostSelector.orderedHosts(LegacySigner.PRELOAD_PLAYBACK_HOSTS, if (isBackground) 1 else 2),
                method = "POST"
            ) { host, id ->
                LegacySigner.buildV5PlaybackRequest(
                    payloadJson = singleVideoModelPayload,
                    identity = id,
                    hostOverride = host,
                    cookieHeader = null,
                    apiPath = LegacySigner.VIDEO_MODEL_PATH,
                    currentAppProfile = true
                )
            }?.let { return@withContext it }
        }

        // Tier 3: V5 POST preload/v1 fallback
        if (!v5ReturnedDataButUnusable && budgetAvailable()) {
            runAppPlayTier(
                hosts = playbackHostSelector.orderedHosts(LegacySigner.PRELOAD_PLAYBACK_HOSTS, if (isBackground) 1 else 2),
                method = "POST"
            ) { host, id ->
                LegacySigner.buildV5PlaybackRequest(
                    payloadJson = preloadPayload,
                    identity = id,
                    hostOverride = host,
                    cookieHeader = null,
                    apiPath = LegacySigner.PRELOAD_PLAYBACK_PATH,
                    currentAppProfile = true
                )
            }?.let { return@withContext it }
        }

        // Tier 4: V5 GET /novel/player/video_model/v1/ fallback (foreground only)
        if (!isBackground && !v5ReturnedDataButUnusable && budgetAvailable()) {
            runAppPlayTier(
                hosts = playbackHostSelector.orderedHosts(LegacySigner.PRELOAD_PLAYBACK_HOSTS, 2),
                method = "GET"
            ) { host, id ->
                LegacySigner.buildV5SingleVideoModelGetRequest(
                    vid = vid,
                    identity = id,
                    hostOverride = host,
                    cookieHeader = null
                )
            }?.let { return@withContext it }
        }

        // Tier 4b: Single-episode fallback GET /reading/bookapi/video_tab/video_model/v1/ (upstream v10.3)
        if (lastErr is EmptyResponseException && budgetAvailable()) {
            runCatching {
                val signed = LegacySigner.buildPlayerSingleTabRequest(
                    vid = vid,
                    identity = identity,
                    cookieHeader = null
                )
                val resp = executeSignedJson(
                    signed = signed,
                    method = "GET",
                    timeoutMs = remainingTimeoutMs(reqTimeoutMs),
                    preserveLargeFields = listOf("vid", "episode_id", "video_id")
                )
                resolveSingleEpisodeResponse(resp, vid, preferredQuality)
            }.onSuccess {
                return@withContext it
            }.onFailure { err ->
                val ex = (err as? Exception) ?: RuntimeException(err)
                if (ex.message?.contains("(110001)") == true) {
                    runCatching {
                        identity = registrar.registerTemporary()
                        val retrySigned = LegacySigner.buildPlayerSingleTabRequest(
                            vid = vid,
                            identity = identity,
                            cookieHeader = null
                        )
                        val retryResp = executeSignedJson(
                            signed = retrySigned,
                            method = "GET",
                            timeoutMs = remainingTimeoutMs(reqTimeoutMs),
                            preserveLargeFields = listOf("vid", "episode_id", "video_id")
                        )
                        return@withContext resolveSingleEpisodeResponse(retryResp, vid, preferredQuality)
                    }
                }
                if (ex !is EmptyResponseException || lastErr == null) {
                    lastErr = ex
                }
            }
        }

        // Tier 5: Official Web Direct MP4 (legacy VideoObject or protectedPlayback /api/video/protected/fallback-play-info)
        if (!isBackground || v5ReturnedDataButUnusable) {
            val webVariant = runCatching { fetchPlayUrlFromWeb(vid, seriesId) }.getOrNull()
            if (webVariant != null) {
                return@withContext EpisodePlayResult(vid = vid, variants = listOf(webVariant))
            }
        }

        // Tier 6: App Legacy API only if V5/video_tab suffered transport/empty failures (foreground only)
        if (!isBackground && !v5ReturnedDataButUnusable && budgetAvailable()) {
            runAppPlayTier(
                hosts = playbackHostSelector.orderedHosts(LegacySigner.PLAYBACK_HOSTS, 2),
                method = "POST"
            ) { host, id ->
                LegacySigner.buildLegacyPlaybackRequest(
                    payloadJson = playerPayload,
                    identity = id,
                    hostOverride = host,
                    cookieHeader = null
                )
            }?.let { return@withContext it }
        }

        if (!prefetched.isNullOrEmpty()) {
            return@withContext EpisodePlayResult(vid = vid, variants = rankPlayVariants(prefetched, preferredQuality))
        }

        throw (lastErr ?: IllegalStateException("本集暂无可用片源"))
    }

    internal fun resolveSingleEpisodeResponse(
        resp: JSONObject,
        vid: String,
        preferredQuality: QualityPreference
    ): EpisodePlayResult {
        val dataObj = resp.optJSONObject("data")
        val modelRaw = dataObj?.opt("video_model")
        val model: JSONObject = when (modelRaw) {
            is JSONObject -> modelRaw
            is String -> {
                val trimmed = modelRaw.trim()
                val jsonText = if (trimmed.startsWith("{")) {
                    trimmed
                } else {
                    String(ByteHelpers.base64Decode(trimmed), StandardCharsets.UTF_8)
                }
                val preserved = Regex("(\"(?:vid|episode_id|video_id)\"\\s*:\\s*)(-?\\d{16,})(?=\\s*[,}\\]])")
                    .replace(jsonText, "$1\"$2\"")
                JSONObject(preserved)
            }
            else -> error("单集播放信息无效")
        }
        val rows = listOfNotNull(resp, dataObj, model)
        for (row in rows) {
            val bizCode = row.optInt("Code", row.optInt("code", 0))
            if (bizCode != 0) {
                error("接口暂未提供本集播放信息 ($bizCode)")
            }
            for (flagName in listOf("can_play", "has_permission")) {
                if (row.has(flagName)) {
                    val v = row.opt(flagName)?.toString()?.trim().orEmpty()
                    if (v.equals("false", ignoreCase = true) || v == "0") {
                        error("接口暂未提供本集播放信息")
                    }
                }
            }
            val rawVideoId = row.opt("video_id")?.takeIf { it != JSONObject.NULL }?.toString()?.trim().orEmpty()
            val numericVideoId = rawVideoId.takeIf { Regex("^[1-9]\\d*$").matches(it) }
            val idsToCheck = listOf(
                row.opt("vid")?.takeIf { it != JSONObject.NULL }?.toString()?.trim().orEmpty(),
                row.opt("episode_id")?.takeIf { it != JSONObject.NULL }?.toString()?.trim().orEmpty(),
                numericVideoId.orEmpty()
            )
            if (idsToCheck.any { it.isNotEmpty() && it != "0" && it != vid }) {
                error("返回的分集编号与请求不符")
            }
        }
        val videoListAny = model.opt("video_list")
        val hasVideoList = when (videoListAny) {
            is JSONObject -> videoListAny.length() > 0
            is JSONArray -> videoListAny.length() > 0
            else -> false
        }
        if (hasVideoList) {
            return try {
                parseModel(model, vid, preferredQuality, inline = true, requireEncryptionMetadata = true)
            } catch (e: IncompleteEncryptionException) {
                fetchFallbackPlayModel(model, vid, preferredQuality, cause = e)
            } catch (e: ByteVc2OnlyException) {
                fetchFallbackPlayModel(model, vid, preferredQuality, cause = e)
            }
        }
        return fetchFallbackPlayModel(model, vid, preferredQuality, cause = null)
    }

    internal fun resolvePlayResponse(
        resp: JSONObject,
        vid: String,
        preferredQuality: QualityPreference
    ): EpisodePlayResult {
        val bizCode = resp.optInt("Code", resp.optInt("code", 0))
        if (bizCode != 0) {
            error("接口暂未提供本集播放信息 ($bizCode)")
        }
        val dataObj = resp.optJSONObject("data") ?: error("播放响应缺少 data")
        val modelRaw = dataObj.opt("video_model")?.takeIf { it != JSONObject.NULL }
            ?: run {
                val entries = dataObj.optJSONObject("1004") ?: dataObj.optJSONObject("video_model_data") ?: dataObj
                val entry = entries.optJSONObject(vid) ?: error("未返回所选分集信息")
                entry.opt("video_model")
            }
        val model = when (modelRaw) {
            is JSONObject -> modelRaw
            is String -> JSONObject(modelRaw)
            else -> error("分集 video_model 格式异常")
        }

        val videoListAny = model.opt("video_list")
        val hasVideoList = when (videoListAny) {
            is JSONObject -> videoListAny.length() > 0
            is JSONArray -> videoListAny.length() > 0
            else -> false
        }
        if (hasVideoList) {
            try {
                return parseModel(model, vid, preferredQuality, inline = true, requireEncryptionMetadata = true)
            } catch (e: IncompleteEncryptionException) {
                return fetchFallbackPlayModel(model, vid, preferredQuality, cause = e)
            } catch (e: ByteVc2OnlyException) {
                return fetchFallbackPlayModel(model, vid, preferredQuality, cause = e)
            }
        }

        return fetchFallbackPlayModel(model, vid, preferredQuality, cause = null)
    }

    private fun fetchFallbackPlayModel(
        model: JSONObject,
        vid: String,
        preferredQuality: QualityPreference,
        cause: Exception?
    ): EpisodePlayResult {
        val rawFallback = parseFallbackApi(model.opt("fallback_api"))
            ?: if (cause != null) throw cause else error("未返回本集片源地址")
        val checkedUrl = checkDomain(rawFallback, VOD_FALLBACK_DOMAINS)
        val parsedUrl = checkedUrl.toHttpUrlOrNull() ?: error("备用片源地址无效")
        val candidates = listOf(
            parsedUrl.newBuilder().setQueryParameter("codec_type", "1").build().toString(),
            parsedUrl.newBuilder().setQueryParameter("codec_type", "3").build().toString(),
            parsedUrl.newBuilder().setQueryParameter("codec_type", "0").setQueryParameter("force_codec", "h264").build().toString(),
            checkedUrl
        ).distinct()

        var lastErr: Exception? = cause
        for (url in candidates) {
            try {
                val rawText = executePlainGetText(
                    url,
                    mapOf("Accept" to "application/json", "User-Agent" to LegacySigner.VIDEO_UA),
                    timeoutMs = 10_000L
                )
                if (rawText.isBlank()) continue
                val outer = JSONObject(rawText)
                val info = outer.optJSONObject("video_info")?.optJSONObject("data") ?: continue
                return parseModel(info, vid, preferredQuality, inline = false, requireEncryptionMetadata = false)
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw (lastErr ?: IllegalStateException("备用片源数据为空"))
    }

    private fun fetchPlayUrlFromWeb(vid: String, seriesId: String?): PlayVariant? {
        val hasNumericSid = !seriesId.isNullOrBlank() && Regex("^\\d{1,30}$").matches(seriesId)
        val referer = if (hasNumericSid) "$SITE/player/$seriesId" else "$SITE/"
        val fallbackBody = JSONObject().apply {
            put("item_id", vid)
            put("force_refresh", false)
        }.toString()
        val fallbackHeaders = mapOf(
            "User-Agent" to WEB_UA,
            "Referer" to referer,
            "Origin" to SITE,
            "Accept" to "application/json"
        )
        runCatching {
            val res = executePlainPostJson(
                "$SITE/api/video/protected/fallback-play-info",
                fallbackBody,
                fallbackHeaders,
                timeoutMs = 5_000L
            )
            val baseResp = res.optJSONObject("base_resp")
            if (baseResp == null || baseResp.optInt("StatusCode", 0) == 0) {
                val urlExpire = res.optLong("url_expire", 0L)
                val serverTime = res.optLong("server_time", 0L)
                val expired = urlExpire > 0L && serverTime > 0L && urlExpire <= serverTime
                val mainUrl = cleanUrl(res.optString("main_url"))
                if (!expired && mainUrl.isNotEmpty()) {
                    val checked = checkDomain(mainUrl, WEB_MEDIA_DOMAINS)
                    return PlayVariant(
                        url = checked,
                        contentKeyHex = null,
                        codec = "h264",
                        quality = "官网直链",
                        width = 0,
                        height = 0,
                        userAgent = WEB_UA,
                        referer = "$SITE/"
                    )
                }
            }
        }

        val candidates = ArrayList<String>()
        if (hasNumericSid) {
            candidates.add("$SITE/player/$seriesId/$vid")
        }
        candidates.add("$SITE/player/_/$vid")
        val headers = mapOf("User-Agent" to WEB_UA, "Referer" to "$SITE/")

        for (pageUrl in candidates) {
            val html = runCatching { executePlainGetText(pageUrl, headers, timeoutMs = 4_500L) }.getOrNull() ?: continue
            val router = runCatching { extractRouterData(html) }.getOrNull() ?: continue
            val data = router.optJSONObject("loaderData")?.optJSONObject("player_(series_id)/(vid)/page") ?: continue
            if (data.has("isSuccess") && !data.optBoolean("isSuccess", true)) continue
            if (data.optBoolean("protectedPlayback", false)) continue
            val seo = data.optJSONObject("publicVideoSeo") ?: continue
            if (!seo.optBoolean("available", false)) continue
            if (seo.optString("itemId") != vid) continue

            val ldScripts = Regex("<script\\b([^>]*)>([\\s\\S]*?)</script\\s*>", RegexOption.IGNORE_CASE).findAll(html)
            for (match in ldScripts) {
                val attrs = match.groupValues[1]
                if (!attrs.contains("application/ld+json", ignoreCase = true)) continue
                val videoObj = runCatching { JSONObject(match.groupValues[2]) }.getOrNull() ?: continue
                if (videoObj.optString("@type") != "VideoObject") continue
                val rawContent = cleanUrl(videoObj.optString("contentUrl"))
                    .replace(Regex("([?&])Range=[^&]*", RegexOption.IGNORE_CASE), "$1")
                    .replace(Regex("[?&]$"), "")
                val checked = runCatching { checkDomain(rawContent, WEB_MEDIA_DOMAINS) }.getOrNull() ?: continue
                return PlayVariant(
                    url = checked,
                    contentKeyHex = null,
                    codec = "h264",
                    quality = "官网直链",
                    width = 0,
                    height = 0,
                    userAgent = WEB_UA,
                    referer = "$SITE/"
                )
            }
        }
        if (vid.startsWith("v1_")) {
            val publicUrl = "$SITE/video/public/$vid/360p.mp4"
            return PlayVariant(
                url = publicUrl,
                contentKeyHex = null,
                codec = "h264",
                quality = "360p",
                width = 360,
                height = 640,
                userAgent = WEB_UA,
                referer = referer
            )
        }
        return null
    }

    private fun parseFallbackApi(value: Any?): String? {
        return when (value) {
            is String -> {
                val trimmed = value.trim()
                if (trimmed.startsWith("{")) JSONObject(trimmed).optString("fallback_api").takeIf { it.isNotEmpty() }
                else trimmed.takeIf { it.isNotEmpty() }
            }
            is JSONArray -> value.optString(0).takeIf { it.isNotEmpty() }
            is JSONObject -> value.optString("fallback_api").takeIf { it.isNotEmpty() }
            else -> null
        }
    }

    private data class CandidateRow(
        val item: JSONObject,
        val codec: String,
        val codecRank: Int,
        val quality: String,
        val pixels: Int,
        val width: Int,
        val height: Int
    )

    private fun extractVideoListItems(videoListAny: Any?): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        when (videoListAny) {
            is JSONObject -> {
                val keys = videoListAny.keys()
                while (keys.hasNext()) {
                    videoListAny.optJSONObject(keys.next())?.let { out.add(it) }
                }
            }
            is JSONArray -> {
                for (i in 0 until videoListAny.length()) {
                    videoListAny.optJSONObject(i)?.let { out.add(it) }
                }
            }
        }
        return out
    }

    private fun parseModel(
        info: JSONObject,
        vid: String,
        preferredQuality: QualityPreference,
        inline: Boolean,
        requireEncryptionMetadata: Boolean
    ): EpisodePlayResult {
        val rawItems = extractVideoListItems(info.opt("video_list"))
        if (rawItems.isEmpty()) error("片源列表为空")
        val rows = ArrayList<CandidateRow>()
        var sawByteVc2 = false
        for (item in rawItems) {
            val hasUrl = item.optString("main_url").isNotEmpty() ||
                item.optString("backup_url").isNotEmpty() ||
                (item.optJSONArray("backup_url_list")?.length() ?: 0) > 0
            if (!hasUrl) continue
            val meta = item.optJSONObject("video_meta")
            val codec = (item.optString("codec_type").ifEmpty { meta?.optString("codec_type").orEmpty() }).lowercase().trim()
            if (codec == "bytevc2") {
                sawByteVc2 = true
                continue // Android MediaCodec generally lacks ByteVC2 decoder
            }
            val codecRank = when (codec) {
                "h264", "avc", "avc1" -> 0
                "hevc", "h265", "h265_hvc1", "hvc1", "hev1", "bytevc1" -> 1
                else -> continue
            }
            val w = item.optInt("vwidth", item.optInt("width", meta?.optInt("vwidth", meta.optInt("width", 0)) ?: 0))
            val h = item.optInt("vheight", item.optInt("height", meta?.optInt("vheight", meta.optInt("height", 0)) ?: 0))
            val quality = item.optString("quality_desc")
                .ifEmpty { item.optString("definition") }
                .ifEmpty { meta?.optString("definition").orEmpty() }
                .ifEmpty { if (h > 0) "${minOf(w, h)}p" else "" }
            val pixels = if (w > 0 && h > 0) minOf(w, h) else Regex("\\d+").find(quality)?.value?.toIntOrNull() ?: 0
            rows.add(CandidateRow(item, if (codec == "bytevc1") "hevc" else codec, codecRank, quality, pixels, w, h))
        }

        if (rows.isEmpty()) {
            if (sawByteVc2) throw ByteVc2OnlyException("本集仅提供 ByteVC2 编码片源，暂不支持播放")
            error("本集暂未提供兼容的 H.264/HEVC 片源")
        }

        val targetMinPx = preferredQuality.targetPixels

        val sorted = if (preferredQuality == QualityPreference.AUTO || targetMinPx <= 0) {
            rows.sortedWith(compareBy<CandidateRow> { it.codecRank }.thenByDescending { it.pixels })
        } else {
            rows.sortedWith(
                compareBy<CandidateRow> { it.pixels <= 0 }
                    .thenBy { kotlin.math.abs(it.pixels - targetMinPx) }
                    .thenByDescending { it.pixels >= targetMinPx }
                    .thenBy { it.codecRank }
            )
        }

        val seedBase64 = info.optString("key_seed", "")
        val seedBytes = if (seedBase64.isNotEmpty()) ByteHelpers.base64Decode(seedBase64) else null
        val variants = ArrayList<PlayVariant>()
        val seen = HashSet<String>()
        var incompleteEncryption = false

        for (row in sorted) {
            val item = row.item
            val spade = item.optString("spade_a").ifEmpty { item.optJSONObject("encrypt_info")?.optString("spade_a").orEmpty() }
            val encryptFlag = item.optJSONObject("encrypt_info")?.opt("encrypt") ?: item.opt("encrypt")
            val explicitlyUnencrypted = encryptFlag == false || encryptFlag == 0 || encryptFlag == "0" || encryptFlag == "false"
            if (requireEncryptionMetadata && spade.isEmpty() && !explicitlyUnencrypted) {
                if (encryptFlag == null || encryptFlag == JSONObject.NULL) incompleteEncryption = true
                continue
            }
            val keyHex = if (spade.isNotEmpty()) {
                runCatching { ByteHelpers.bytesToHex(SpadeDecryptor.deriveContentKey(spade)) }.getOrNull() ?: continue
            } else null

            val candidates = ArrayList<String>()
            item.optString("main_url").takeIf { it.isNotEmpty() }?.let { candidates.add(it) }
            item.optString("backup_url").takeIf { it.isNotEmpty() }?.let { candidates.add(it) }
            val blist = item.optJSONArray("backup_url_list")
            if (blist != null) {
                for (i in 0 until blist.length()) blist.optString(i).takeIf { it.isNotEmpty() }?.let { candidates.add(it) }
            }

            for (rawUrl in candidates) {
                runCatching {
                    val decoded = if (seedBytes != null) SpadeDecryptor.decryptSpadeUrl(rawUrl, seedBytes) else cleanUrl(rawUrl)
                    val checked = checkDomain(decoded, MEDIA_DOMAINS)
                    val id = "$checked:${keyHex.orEmpty()}"
                    if (seen.add(id)) {
                        variants.add(
                            PlayVariant(
                                url = checked,
                                contentKeyHex = keyHex,
                                codec = row.codec,
                                quality = row.quality.ifEmpty { if (row.pixels > 0) "${row.pixels}p" else "自动" },
                                width = row.width,
                                height = row.height,
                                userAgent = if (inline) LegacySigner.PLAYBACK_UA else LegacySigner.VIDEO_UA
                            )
                        )
                    }
                }
            }
        }

        if (variants.isEmpty()) {
            if (incompleteEncryption) throw IncompleteEncryptionException("本集缺少解密元数据")
            error("本集片源地址或密钥无法解析")
        }
        return EpisodePlayResult(vid = vid, variants = rankPlayVariants(variants, preferredQuality))
    }

    private class EmptyResponseException(message: String) : RuntimeException(message)
    private class IncompleteEncryptionException(message: String) : RuntimeException(message)
    private class ByteVc2OnlyException(message: String) : RuntimeException(message)
}
