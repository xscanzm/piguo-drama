// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.ThumbDownOffAlt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import kotlinx.coroutines.delay
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.hongguo.mobile.AppContainer
import io.github.hongguo.mobile.core.CatalogCategory
import io.github.hongguo.mobile.core.DramaDetail
import io.github.hongguo.mobile.core.DramaQualityEvaluator.formatCompactCount
import io.github.hongguo.mobile.core.DramaQualityReport
import io.github.hongguo.mobile.core.DramaSummary
import io.github.hongguo.mobile.core.FavoriteEntry
import io.github.hongguo.mobile.core.HomeFeedEndedAction
import io.github.hongguo.mobile.core.HomeFeedPolicy
import io.github.hongguo.mobile.core.HongguoApiClient
import io.github.hongguo.mobile.core.QualityPreference
import io.github.hongguo.mobile.core.RelatedDramaBundle
import io.github.hongguo.mobile.core.SeriesSeasonMatcher
import io.github.hongguo.mobile.core.UserSettings
import io.github.hongguo.mobile.core.WatchHistoryEntry
import io.github.hongguo.mobile.core.WebFeedRateLimitException
import io.github.hongguo.mobile.core.friendlyErrorMessage
import io.github.hongguo.mobile.core.resolveHomeFeedEndedAction
import io.github.hongguo.mobile.player.ActivePlaybackMeta
import io.github.hongguo.mobile.player.CachedEpisodeSlot
import io.github.hongguo.mobile.player.ChannelFeedSession
import io.github.hongguo.mobile.player.PlaybackRemoteCommand
import io.github.hongguo.mobile.player.ResolvedMediaSource
import io.github.hongguo.mobile.player.SleepTimerManager
import io.github.hongguo.mobile.player.SleepTimerMode
import io.github.hongguo.mobile.player.SleepTimerState
import io.github.hongguo.mobile.player.computeFeedLowWaterMark
import io.github.hongguo.mobile.player.shouldSoftRefreshFeedSession
import io.github.hongguo.mobile.ui.components.CategoryTagChips
import io.github.hongguo.mobile.ui.components.DarkHorseBadge
import io.github.hongguo.mobile.ui.components.DramaDetailSheet
import io.github.hongguo.mobile.ui.components.DramaQualityBadge
import io.github.hongguo.mobile.ui.components.DramaQualitySheet
import io.github.hongguo.mobile.ui.components.EpisodePickerSheet
import io.github.hongguo.mobile.ui.components.LandscapeFullscreenEffect
import io.github.hongguo.mobile.ui.components.SpeedQualitySheet
import io.github.hongguo.mobile.ui.components.VerticalDramaPlayer
import io.github.hongguo.mobile.ui.components.enterPipMode
import io.github.hongguo.mobile.ui.theme.CoralRed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.roundToInt

private data class FeedEpisodeState(
    val detail: DramaDetail? = null,
    val episodeIndex: Int = 1,
    val media: ResolvedMediaSource? = null,
    val loading: Boolean = false,
    val error: String? = null
)

private data class InitialFeedBoot(
    val excludedIds: Set<String>,
    val rawItems: List<DramaSummary>,
    val filteredItems: List<DramaSummary>,
    val episodeStates: Map<String, FeedEpisodeState>,
    val initialPage: Int,
    val currentPageNum: Int,
    val hasMore: Boolean,
    val fromSession: Boolean,
    val feedLoadedOnce: Boolean,
    val needsSoftRefresh: Boolean = false
)

private data class FeedBatchResult(
    val rawItems: List<DramaSummary>,
    val filteredItems: List<DramaSummary>,
    val lastPageNum: Int,
    val hasMore: Boolean,
    val exhausted: Boolean
)

private suspend fun enrichSummariesWithAnonymousDetails(
    api: HongguoApiClient,
    items: List<DramaSummary>,
    maxConcurrency: Int = 4
): List<DramaSummary> {
    if (items.isEmpty()) return items
    val sem = Semaphore(maxConcurrency.coerceIn(1, 6))
    return coroutineScope {
        items.map { item ->
            async {
                if (item.quality != null && item.initialVid.isNotBlank()) {
                    return@async item
                }
                val peeked = api.peekSeriesDetail(item.seriesId)
                if (peeked != null) {
                    return@async HomeFeedPolicy.mergeDetailIntoSummary(item, peeked)
                }
                val fetched = sem.withPermit {
                    runCatching { api.fetchSeriesDetail(item.seriesId, anonymous = true) }.getOrNull()
                }
                if (fetched != null) HomeFeedPolicy.mergeDetailIntoSummary(item, fetched) else item
            }
        }.awaitAll()
    }
}

private suspend fun fetchFeedBatchStrict(
    api: HongguoApiClient,
    channelKey: String,
    reset: Boolean,
    replaceTailAfterCurrent: Boolean,
    existingRaw: List<DramaSummary>,
    existingFiltered: List<DramaSummary>,
    currentPage: Int,
    startApiPage: Int,
    qualityFilter: String,
    excludedIds: Set<String>,
    dislikedTags: Set<String>,
    onFirstChunkReady: ((raw: List<DramaSummary>, filtered: List<DramaSummary>) -> Unit)? = null
): FeedBatchResult {
    val keepCount = (currentPage + 1).coerceIn(0, existingFiltered.size)
    val keptFiltered = when {
        reset -> emptyList()
        replaceTailAfterCurrent -> existingFiltered.take(keepCount)
        else -> existingFiltered
    }
    val keptRaw = when {
        reset -> emptyList()
        replaceTailAfterCurrent -> keptFiltered
        else -> existingRaw
    }
    val keptIds = keptFiltered.mapTo(HashSet()) { it.seriesId }
    val effectiveExcluded = excludedIds + keptIds

    var targetPage = if (reset || replaceTailAfterCurrent) 1 else startApiPage.coerceAtLeast(1)
    val maxPagesToFetch = if (qualityFilter != "all") {
        1 + HomeFeedPolicy.MAX_QUALITY_EXTRA_PAGES
    } else {
        1 + HomeFeedPolicy.MAX_QUALITY_EXTRA_PAGES
    }

    val freshRaw = ArrayList<DramaSummary>()
    val freshFiltered = ArrayList<DramaSummary>()
    val seenFreshIds = HashSet<String>()
    var lastPageNum = targetPage
    var localHasMore = true

    for (attempt in 0 until maxPagesToFetch) {
        if (attempt > 0) {
            delay(350L)
        }
        val res = api.fetchRecommendFeed(
            channelKey = channelKey,
            page = targetPage,
            forceRefresh = (reset || replaceTailAfterCurrent) && attempt == 0
        )
        lastPageNum = res.page
        localHasMore = res.hasMore

        val uniqueBatch = res.items.filter { seenFreshIds.add(it.seriesId) }
        val preparedBatch = if (qualityFilter != "all" && uniqueBatch.isNotEmpty()) {
            enrichSummariesWithAnonymousDetails(api, uniqueBatch)
        } else {
            uniqueBatch
        }
        freshRaw.addAll(preparedBatch)

        val matched = HomeFeedPolicy.filterRecommendedItems(
            items = preparedBatch,
            excludedIds = effectiveExcluded,
            dislikedTags = dislikedTags,
            qualityFilter = qualityFilter
        )
        freshFiltered.addAll(matched)

        if (reset && attempt == 0 && freshFiltered.isNotEmpty()) {
            onFirstChunkReady?.invoke(keptRaw + freshRaw, keptFiltered + freshFiltered)
        }

        val enoughMatched = if (qualityFilter != "all") {
            freshFiltered.size >= 3
        } else {
            freshFiltered.isNotEmpty()
        }
        if (enoughMatched || !localHasMore) {
            break
        }
        targetPage = res.page + 1
    }

    val mergedRaw = if (replaceTailAfterCurrent) {
        HomeFeedPolicy.mergeLiveFirstPageAfterWarmStart(keptRaw, currentPage, freshRaw)
    } else {
        val seenOut = keptRaw.mapTo(HashSet()) { it.seriesId }
        keptRaw + freshRaw.filter { seenOut.add(it.seriesId) }
    }
    val mergedFiltered = if (replaceTailAfterCurrent) {
        HomeFeedPolicy.mergeLiveFirstPageAfterWarmStart(keptFiltered, currentPage, freshFiltered)
    } else {
        val seenOut = keptFiltered.mapTo(HashSet()) { it.seriesId }
        keptFiltered + freshFiltered.filter { seenOut.add(it.seriesId) }
    }

    return FeedBatchResult(
        rawItems = mergedRaw,
        filteredItems = mergedFiltered,
        lastPageNum = lastPageNum,
        hasMore = localHasMore,
        exhausted = !localHasMore && freshFiltered.isEmpty()
    )
}

private data class HomeQualitySheetTarget(
    val title: String,
    val report: DramaQualityReport,
    val episodeIndex: Int,
    val episodeDigg: Long,
    val episodeDiggs: List<Long>,
    val tags: List<String> = emptyList(),
    val episodeComments: List<Long> = emptyList()
)

internal fun computeFeedRetryBackoffMs(consecutiveFailures: Int): Long {
    if (consecutiveFailures <= 0) return 0L
    val exp = (consecutiveFailures - 1).coerceIn(0, 4)
    return (2_000L shl exp).coerceAtMost(30_000L)
}

internal fun shouldBypassCacheForRetry(
    seriesId: String,
    currentTick: Int,
    consumedTicks: Map<String, Int>
): Boolean = currentTick > 0 && consumedTicks[seriesId] != currentTick

@Composable
fun HomeFeedScreen(
    container: AppContainer,
    isRouteVisible: Boolean,
    refreshTrigger: Int = 0,
    onFullscreenChange: (Boolean) -> Unit,
    onOpenSeriesPlayer: (seriesId: String, episodeIndex: Int, positionMs: Long) -> Unit,
    onOpenSearch: (keyword: String?) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val settings by container.localStore.settings.collectAsState()
    val favorites by container.localStore.favorites.collectAsState()
    val history by container.localStore.history.collectAsState()
    val authSession by container.localStore.authSession.collectAsState()
    val sessionExpired by container.accountManager.sessionExpired.collectAsState()
    val feedPrefs by container.localStore.feedPreferences.collectAsState()
    val inPip by container.isInPipMode.collectAsState()
    val networkStatus by container.networkMonitor.status.collectAsState()
    val sleepState by container.sleepTimer.state.collectAsState()

    val channels = remember {
        listOf(
            CatalogCategory.HOT_DRAMA to "推荐",
            CatalogCategory.REAL_DRAMA to "短剧",
            CatalogCategory.COMIC_DRAMA to "漫剧",
            CatalogCategory.AI_DRAMA to "AI剧"
        )
    }

    val currentAuthUserId = authSession?.profile?.userId
    var selectedChannelIdx by remember {
        mutableIntStateOf(container.feedSessionStore.selectedChannelIdx.coerceIn(0, channels.lastIndex))
    }
    val initialBootState = remember {
        buildInitialFeedBoot(
            container = container,
            selectedChannelIdx = selectedChannelIdx,
            currentAuthUserId = currentAuthUserId
        )
    }

    var rawFeedItems by remember { mutableStateOf(initialBootState.rawItems) }
    var feedItems by remember { mutableStateOf(initialBootState.filteredItems) }
    var currentPageNum by remember { mutableIntStateOf(initialBootState.currentPageNum) }
    var hasMore by remember { mutableStateOf(initialBootState.hasMore) }
    var feedLoading by remember { mutableStateOf(false) }
    var feedError by remember { mutableStateOf<String?>(null) }
    var feedLoadedOnce by remember { mutableStateOf(initialBootState.feedLoadedOnce) }
    val pagerState = rememberPagerState(
        initialPage = initialBootState.initialPage,
        pageCount = { feedItems.size }
    )

    val episodeStates = remember {
        mutableStateMapOf<String, FeedEpisodeState>().apply {
            putAll(initialBootState.episodeStates)
        }
    }
    val livePositions = remember { mutableStateMapOf<String, Long>() }
    val overlay = remember { HomeFeedOverlayState() }
    val seriesRetryTicks = remember { mutableStateMapOf<String, Int>() }
    val consumedRetryBypassTicks = remember { mutableMapOf<String, Int>() }
    var feedGeneration by remember { mutableIntStateOf(0) }
    var feedConsecutiveFailures by remember { mutableIntStateOf(0) }
    var feedNextRetryAtMs by remember { mutableLongStateOf(0L) }
    var feedExhausted by remember { mutableStateOf(false) }
    var sessionExcludedIds by remember { mutableStateOf(initialBootState.excludedIds) }
    var handledInitialBoot by remember { mutableStateOf(false) }
    val preloadedNextEpisodeSeries = remember { mutableSetOf<String>() }
    val autoRecoveredSeries = remember { mutableStateMapOf<String, Int>() }
    var feedLoadJob by remember { mutableStateOf<Job?>(null) }
    var feedLoadSeq by remember { mutableIntStateOf(0) }
    val busOwnerId = remember { "home_feed_${System.nanoTime()}" }
    var remoteCmdSeq by remember { mutableIntStateOf(0) }
    var remoteCommandTrigger by remember { mutableStateOf<Pair<Int, PlaybackRemoteCommand>?>(null) }
    val initialSleepTrigger = remember { sleepState.triggerCount }

    LaunchedEffect(sleepState.triggerCount) {
        if (sleepState.triggerCount > initialSleepTrigger) {
            overlay.showSleepEndedHint = true
            delay(3_000L)
            overlay.showSleepEndedHint = false
        }
    }

    fun saveChannelSession(channelIdx: Int = selectedChannelIdx) {
        container.feedSessionStore.selectedChannelIdx = channelIdx
        if (rawFeedItems.isEmpty() && !feedLoadedOnce) return
        val slots = HashMap<String, CachedEpisodeSlot>(episodeStates.size)
        for ((sid, st) in episodeStates) {
            if (st.media != null || st.detail != null) {
                val resolvedVid = st.detail?.episodes?.getOrNull(st.episodeIndex - 1)?.vid
                    ?: rawFeedItems.firstOrNull { it.seriesId == sid }?.initialVid?.takeIf { it.isNotBlank() }
                slots[sid] = CachedEpisodeSlot(
                    episodeIndex = st.episodeIndex,
                    totalEpisodes = st.detail?.episodes?.size ?: 0,
                    vid = resolvedVid,
                    media = st.media,
                    fallbackDetail = st.detail
                )
            }
        }
        container.feedSessionStore.updateChannel(
            channelIdx,
            ChannelFeedSession(
                feedItems = rawFeedItems,
                currentPage = pagerState.currentPage.coerceIn(0, (feedItems.size - 1).coerceAtLeast(0)),
                currentFeedApiPage = currentPageNum,
                hasMoreFeed = hasMore,
                loadedWarmStart = !initialBootState.fromSession && initialBootState.rawItems.isNotEmpty(),
                feedLoadedOnce = feedLoadedOnce,
                sessionExcludedIds = sessionExcludedIds,
                episodeSlots = slots,
                playbackSpeed = settings.playbackSpeed
            )
        )
    }

    LaunchedEffect(selectedChannelIdx, feedItems, pagerState.currentPage, hasMore, feedLoadedOnce, episodeStates.size) {
        saveChannelSession(selectedChannelIdx)
    }

    DisposableEffect(busOwnerId) {
        onDispose {
            saveChannelSession(selectedChannelIdx)
            container.mediaCache.setActiveForegroundSeries(null)
            container.mediaCache.setForegroundPlaybackReady(true)
            container.playbackControlBus.clearIfOwner(busOwnerId)
            container.localStore.flushSeenFeed()
            container.localStore.flushWatchHistory()
        }
    }

    LaunchedEffect(overlay.dislikeBannerSeq) {
        if (overlay.dislikeBannerSeq > 0) {
            delay(5000L)
            overlay.lastDisliked = null
        }
    }

    LandscapeFullscreenEffect(overlay.isFullscreen && isRouteVisible)
    LaunchedEffect(overlay.isFullscreen, isRouteVisible) {
        onFullscreenChange(overlay.isFullscreen && isRouteVisible)
    }
    BackHandler(enabled = overlay.isFullscreen) {
        overlay.updateFullscreen(false)
    }

    val qualityPref = remember(settings.quality) {
        QualityPreference.entries.firstOrNull { it.key == settings.quality } ?: QualityPreference.AUTO
    }
    val effectiveQuality = remember(settings.quality, settings.cellularAutoLowQuality, networkStatus.isWifi) {
        container.mediaCache.effectiveQuality(settings, networkStatus.isWifi)
    }

    fun filterFeed(
        list: List<DramaSummary>,
        qualityFilter: String,
        excludedIds: Set<String> = sessionExcludedIds
    ): List<DramaSummary> {
        return HomeFeedPolicy.filterRecommendedItems(
            items = list,
            excludedIds = excludedIds + feedPrefs.dislikedSeriesIds,
            dislikedTags = feedPrefs.dislikedTags.toHashSet(),
            qualityFilter = qualityFilter
        )
    }

    fun loadFeed(
        reset: Boolean,
        replaceTailAfterCurrent: Boolean = false,
        scrollToTopAfter: Boolean = false
    ) {
        feedLoadJob?.cancel()
        val mySeq = ++feedLoadSeq
        val cat = channels[selectedChannelIdx].first
        if (reset) {
            feedGeneration++
            feedConsecutiveFailures = 0
            feedNextRetryAtMs = 0L
            feedExhausted = false
        }
        feedLoadJob = scope.launch {
            feedLoading = true
            feedError = null
            try {
                val activeExcluded = if (reset) {
                    val snapshot = HomeFeedPolicy.buildFeedExclusionSet(
                        dislikedSeriesIds = feedPrefs.dislikedSeriesIds,
                        favoriteIds = container.localStore.favorites.value.map { it.seriesId },
                        historyIds = container.localStore.history.value.map { it.seriesId },
                        recentSeenIds = container.localStore.recentSeenSeriesIdsWithinDays(HomeFeedPolicy.RECENT_SEEN_WINDOW_DAYS)
                    )
                    sessionExcludedIds = snapshot
                    preloadedNextEpisodeSeries.clear()
                    snapshot
                } else {
                    sessionExcludedIds
                }

                val prevFilteredSize = if (reset) 0 else feedItems.size
                val currentPageSnap = pagerState.currentPage.coerceIn(0, (feedItems.size - 1).coerceAtLeast(0))
                val batch = fetchFeedBatchStrict(
                    api = container.apiClient,
                    channelKey = cat.key,
                    reset = reset,
                    replaceTailAfterCurrent = replaceTailAfterCurrent,
                    existingRaw = rawFeedItems,
                    existingFiltered = feedItems,
                    currentPage = currentPageSnap,
                    startApiPage = currentPageNum + 1,
                    qualityFilter = settings.feedQualityFilter,
                    excludedIds = activeExcluded,
                    dislikedTags = feedPrefs.dislikedTags.toHashSet(),
                    onFirstChunkReady = { firstRaw, firstFiltered ->
                        if (mySeq == feedLoadSeq && reset && feedItems.isEmpty() && firstFiltered.isNotEmpty()) {
                            rawFeedItems = firstRaw
                            feedItems = firstFiltered
                            feedLoadedOnce = true
                            feedError = null
                        }
                    }
                )
                if (mySeq != feedLoadSeq) return@launch

                currentPageNum = batch.lastPageNum
                val addedCount = batch.filteredItems.size - prevFilteredSize
                if (!reset && !replaceTailAfterCurrent && addedCount <= 0) {
                    if (!batch.hasMore) {
                        feedExhausted = true
                        hasMore = false
                    } else {
                        feedConsecutiveFailures++
                        feedNextRetryAtMs = System.currentTimeMillis() + computeFeedRetryBackoffMs(feedConsecutiveFailures)
                        hasMore = batch.hasMore
                    }
                } else {
                    feedConsecutiveFailures = 0
                    feedNextRetryAtMs = 0L
                    feedError = null
                    feedExhausted = batch.exhausted
                    hasMore = batch.hasMore
                }
                if (batch.filteredItems.isNotEmpty() || reset) {
                    feedLoadedOnce = true
                }
                rawFeedItems = batch.rawItems
                feedItems = batch.filteredItems
                if (scrollToTopAfter && batch.filteredItems.isNotEmpty()) {
                    pagerState.scrollToPage(0)
                }

                if (settings.feedQualityFilter == "all") {
                    val toEnrich = batch.filteredItems.filter { it.quality == null }.take(3)
                    if (toEnrich.isNotEmpty()) {
                        launch {
                            val enriched = enrichSummariesWithAnonymousDetails(container.apiClient, toEnrich)
                            if (mySeq != feedLoadSeq) return@launch
                            val byId = enriched.associateBy { it.seriesId }
                            rawFeedItems = rawFeedItems.map { byId[it.seriesId] ?: it }
                            feedItems = feedItems.map { byId[it.seriesId] ?: it }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (rateLimit: WebFeedRateLimitException) {
                if (mySeq == feedLoadSeq) {
                    feedConsecutiveFailures++
                    feedNextRetryAtMs = System.currentTimeMillis() + rateLimit.retryAfterSec * 1000L
                    if (!replaceTailAfterCurrent || feedItems.isEmpty()) {
                        feedError = rateLimit.message ?: "推荐请求过于频繁，请稍后重试"
                    }
                }
            } catch (e: Exception) {
                if (mySeq == feedLoadSeq) {
                    feedConsecutiveFailures++
                    feedNextRetryAtMs = System.currentTimeMillis() + computeFeedRetryBackoffMs(feedConsecutiveFailures)
                    if (!replaceTailAfterCurrent || feedItems.isEmpty()) {
                        feedError = friendlyErrorMessage(e, "推荐流加载失败，请稍后重试")
                    }
                }
            } finally {
                if (mySeq == feedLoadSeq) {
                    feedLoading = false
                }
            }
        }
    }

    LaunchedEffect(selectedChannelIdx, authSession?.profile?.userId) {
        val prevAuthUserId = container.feedSessionStore.lastAuthUserId
        if (!handledInitialBoot) {
            handledInitialBoot = true
            container.feedSessionStore.selectedChannelIdx = selectedChannelIdx
            container.feedSessionStore.lastAuthUserId = currentAuthUserId
            if (initialBootState.fromSession && feedItems.isNotEmpty()) {
                if (initialBootState.needsSoftRefresh || !initialBootState.feedLoadedOnce) {
                    loadFeed(reset = false, replaceTailAfterCurrent = true)
                }
            } else if (selectedChannelIdx == 0 && feedItems.isNotEmpty()) {
                loadFeed(reset = false, replaceTailAfterCurrent = true)
            } else {
                loadFeed(reset = true)
            }
        } else if (prevAuthUserId != currentAuthUserId) {
            container.feedSessionStore.invalidateAll()
            container.feedSessionStore.lastAuthUserId = currentAuthUserId
            rawFeedItems = emptyList()
            feedItems = emptyList()
            episodeStates.clear()
            feedLoadedOnce = false
            if (currentAuthUserId != null) {
                container.accountManager.awaitPendingCloudSync(timeoutMs = 2_000L)
            }
            loadFeed(reset = true)
        } else {
            container.feedSessionStore.selectedChannelIdx = selectedChannelIdx
            val cached = container.feedSessionStore.sessionFor(selectedChannelIdx)
            val blockedIds = feedPrefs.dislikedSeriesIds.toHashSet()
            val blockedTags = feedPrefs.dislikedTags.toHashSet()
            val histAndFav = buildSet {
                for (h in history) add(h.seriesId)
                for (f in favorites) add(f.seriesId)
            }
            val restoredFiltered = cached?.feedItems?.filterIndexed { idx, item ->
                val allowCurrentWatched = idx == cached.currentPage
                val allTags = item.tags + item.categoryNames
                val tagOk = blockedTags.isEmpty() || allTags.none { it in blockedTags }
                val qualityOk = HomeFeedPolicy.matchesQualityFilter(item.quality, settings.feedQualityFilter)
                item.seriesId !in blockedIds &&
                    (allowCurrentWatched || item.seriesId !in histAndFav) &&
                    tagOk &&
                    qualityOk
            }.orEmpty()
            if (cached != null && restoredFiltered.isNotEmpty()) {
                feedLoadJob?.cancel()
                feedLoadSeq++
                feedLoading = false
                feedError = null
                feedExhausted = false
                feedGeneration++
                episodeStates.clear()
                for ((sid, slot) in cached.episodeSlots) {
                    slot.fallbackDetail?.let { container.apiClient.warmDetailCache(it) }
                    val validMedia = slot.media?.let { m ->
                        if (m.isLocalFile) {
                            val exists = m.uri.path?.let { java.io.File(it).exists() } ?: true
                            if (exists) m else null
                        } else m
                    }
                    if (validMedia != null || slot.fallbackDetail != null) {
                        episodeStates[sid] = FeedEpisodeState(
                            detail = slot.fallbackDetail,
                            episodeIndex = slot.episodeIndex ?: 1,
                            media = validMedia,
                            loading = false,
                            error = null
                        )
                    }
                }
                val restoredIds = restoredFiltered.mapTo(HashSet()) { it.seriesId }
                val baseExcluded = if (cached.sessionExcludedIds.isNotEmpty()) {
                    cached.sessionExcludedIds
                } else {
                    HomeFeedPolicy.buildFeedExclusionSet(
                        dislikedSeriesIds = blockedIds,
                        favoriteIds = favorites.map { it.seriesId },
                        historyIds = history.map { it.seriesId },
                        recentSeenIds = container.localStore.recentSeenSeriesIdsWithinDays(HomeFeedPolicy.RECENT_SEEN_WINDOW_DAYS)
                    )
                }
                sessionExcludedIds = baseExcluded - restoredIds
                rawFeedItems = cached.feedItems
                feedItems = restoredFiltered
                currentPageNum = cached.currentFeedApiPage
                hasMore = cached.hasMoreFeed
                feedLoadedOnce = cached.feedLoadedOnce
                pagerState.scrollToPage(cached.currentPage.coerceIn(0, restoredFiltered.lastIndex))
                if (shouldSoftRefreshFeedSession(cached) || !cached.feedLoadedOnce) {
                    loadFeed(reset = false, replaceTailAfterCurrent = true)
                }
            } else {
                rawFeedItems = emptyList()
                feedItems = emptyList()
                episodeStates.clear()
                feedLoadedOnce = false
                loadFeed(reset = true)
            }
        }
    }

    LaunchedEffect(settings.feedQualityFilter, feedPrefs) {
        if (rawFeedItems.isNotEmpty()) {
            val nextFiltered = filterFeed(rawFeedItems, settings.feedQualityFilter)
            feedItems = nextFiltered
            if (nextFiltered.size < 2 && hasMore && !feedLoading) {
                loadFeed(reset = false)
            }
        }
    }

    LaunchedEffect(refreshTrigger) {
        if (refreshTrigger > 0) {
            container.feedSessionStore.invalidateChannel(selectedChannelIdx)
            episodeStates.clear()
            feedLoadedOnce = false
            loadFeed(reset = true, scrollToTopAfter = true)
        }
    }

    LaunchedEffect(networkStatus.isConnected) {
        if (networkStatus.isConnected && feedError != null) {
            feedConsecutiveFailures = 0
            feedNextRetryAtMs = 0L
        }
    }

    // Proactively keep a deep feed buffer ahead so rolling 15-item precache always has candidates
    LaunchedEffect(
        pagerState.currentPage,
        feedItems.size,
        hasMore,
        feedLoading,
        isRouteVisible,
        networkStatus.isConnected,
        networkStatus.isWifi,
        settings.preloadNextEpisode,
        settings.wifiOnlyPreload,
        feedConsecutiveFailures,
        feedNextRetryAtMs,
        feedExhausted
    ) {
        if (!isRouteVisible || feedItems.isEmpty() || !hasMore || feedLoading || !networkStatus.isConnected || feedExhausted) {
            return@LaunchedEffect
        }
        val remaining = (feedItems.size - 1 - pagerState.currentPage).coerceAtLeast(0)
        val lowWaterMark = computeFeedLowWaterMark(
            isWifi = networkStatus.isWifi,
            wifiOnlyPreload = settings.wifiOnlyPreload,
            preloadEnabled = settings.preloadNextEpisode
        )
        if (remaining >= lowWaterMark) return@LaunchedEffect
        if (feedConsecutiveFailures >= 3 && remaining > 1) return@LaunchedEffect
        val waitMs = feedNextRetryAtMs - System.currentTimeMillis()
        if (waitMs > 0L) {
            delay(waitMs)
        }
        if (!feedLoading && isRouteVisible && networkStatus.isConnected && hasMore && !feedExhausted) {
            loadFeed(reset = false)
        }
    }

    // Record a series as seen only after genuine dwell (>= 1.5s) on a playable feed page
    val curFeedItem = feedItems.getOrNull(pagerState.currentPage)
    val curFeedState = curFeedItem?.let { episodeStates[it.seriesId] }
    val curFeedPlayableReady = curFeedState?.media != null && curFeedState.error == null
    LaunchedEffect(
        isRouteVisible,
        inPip,
        settings.backgroundAudioPlay,
        curFeedItem?.seriesId,
        curFeedState?.detail?.title,
        curFeedState?.episodeIndex,
        overlay.isCurFeedPlaying,
        pagerState.currentPage,
        feedItems.size,
        overlay.curVideoW,
        overlay.curVideoH
    ) {
        val shouldPublish = curFeedItem != null &&
            (isRouteVisible || inPip || (settings.backgroundAudioPlay && overlay.isCurFeedPlaying))
        if (shouldPublish) {
            val totalEps = curFeedState?.detail?.episodes?.size ?: curFeedItem!!.episodeCount
            container.playbackControlBus.updateMeta(
                ActivePlaybackMeta(
                    ownerId = busOwnerId,
                    seriesId = curFeedItem.seriesId,
                    title = curFeedState?.detail?.title?.ifBlank { curFeedItem.title } ?: curFeedItem.title,
                    episodeIndex = curFeedState?.episodeIndex ?: curFeedItem.initialEpisodeIndex,
                    totalEpisodes = totalEps,
                    isPlaying = overlay.isCurFeedPlaying,
                    canSkipNext = pagerState.currentPage + 1 < feedItems.size,
                    videoWidth = overlay.curVideoW,
                    videoHeight = overlay.curVideoH,
                    active = true
                )
            )
        } else {
            container.playbackControlBus.clearIfOwner(busOwnerId)
        }
    }

    LaunchedEffect(busOwnerId) {
        container.playbackControlBus.commands.collect { cmd ->
            if (container.playbackControlBus.meta.value.ownerId != busOwnerId) return@collect
            when (cmd) {
                PlaybackRemoteCommand.NEXT_EPISODE -> {
                    val nextPage = pagerState.currentPage + 1
                    if (nextPage < feedItems.size) {
                        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            pagerState.animateScrollToPage(nextPage)
                        } else {
                            pagerState.scrollToPage(nextPage)
                        }
                    }
                }
                else -> {
                    remoteCommandTrigger = (++remoteCmdSeq) to cmd
                }
            }
        }
    }

    LaunchedEffect(curFeedItem?.seriesId, curFeedPlayableReady, isRouteVisible, selectedChannelIdx) {
        if (!isRouteVisible || !curFeedPlayableReady) return@LaunchedEffect
        val cur = curFeedItem ?: return@LaunchedEffect
        val channelKey = channels[selectedChannelIdx].first.key
        delay(1500L)
        container.localStore.markFeedSeen(cur.seriesId, cur.recFilterInfo)
        container.apiClient.recordFeedExposure(channelKey, cur.feedEntryId, cur.seriesId)
    }

    val curPageSeriesId = feedItems.getOrNull(pagerState.currentPage)?.seriesId
    val curPageRetryTick = curPageSeriesId?.let { seriesRetryTicks[it] } ?: 0
    val nextPageSeriesId = feedItems.getOrNull(pagerState.currentPage + 1)?.seriesId

    LaunchedEffect(curPageSeriesId, isRouteVisible) {
        overlay.isCurFeedUserPaused = false
        overlay.isCurFeedPlaying = false
        container.mediaCache.setActiveForegroundSeries(if (isRouteVisible) curPageSeriesId else null)
    }

    // Pause background precache bandwidth competition while foreground playback is starting/buffering
    LaunchedEffect(
        isRouteVisible,
        curPageSeriesId,
        overlay.isCurFeedPlaying,
        overlay.isCurFeedUserPaused,
        curFeedState?.media?.isLocalFile,
        curFeedState?.error
    ) {
        val foregroundReady = !isRouteVisible ||
            curPageSeriesId == null ||
            overlay.isCurFeedPlaying ||
            overlay.isCurFeedUserPaused ||
            curFeedState?.error != null ||
            curFeedState?.media?.isLocalFile == true
        container.mediaCache.setForegroundPlaybackReady(foregroundReady)
    }

    // Unified rolling precache across all channels (15 items on Wi-Fi / 4 on cellular, tiered full + head)
    LaunchedEffect(
        selectedChannelIdx,
        pagerState.currentPage,
        feedItems,
        settings.preloadNextEpisode,
        settings.wifiOnlyPreload,
        settings.quality,
        settings.cellularAutoLowQuality,
        networkStatus.isWifi
    ) {
        if (feedItems.isEmpty()) {
            container.mediaCache.pauseRollingFeedPrecache()
        } else {
            val upcomingCandidates = feedItems.drop((pagerState.currentPage + 1).coerceAtMost(feedItems.size))
            container.mediaCache.scheduleRollingFeedPrecache(
                channelKey = channels[selectedChannelIdx].first.key,
                candidates = upcomingCandidates,
                settings = settings,
                localStore = container.localStore,
                excludedIds = sessionExcludedIds,
                persistWarmStore = (selectedChannelIdx == 0),
                enabled = true,
                onImmediateNextReady = { readySeriesId, readyMedia, readyDetail, readyEpIdx ->
                    scope.launch {
                        val immediateNext = feedItems.getOrNull(pagerState.currentPage + 1)
                        if (immediateNext?.seriesId == readySeriesId) {
                            val prev = episodeStates[readySeriesId]
                            if (prev?.media == null) {
                                episodeStates[readySeriesId] = FeedEpisodeState(
                                    detail = prev?.detail ?: readyDetail,
                                    episodeIndex = readyEpIdx,
                                    media = readyMedia,
                                    loading = false,
                                    error = null
                                )
                            }
                        }
                    }
                }
            )
        }
    }

    // Resolve current page's detail & playable video without keying on the entire feedItems list
    LaunchedEffect(curPageSeriesId, effectiveQuality, curPageRetryTick, feedGeneration) {
        val targetSid = curPageSeriesId ?: return@LaunchedEffect
        val curItem = feedItems.firstOrNull { it.seriesId == targetSid }
            ?: feedItems.getOrNull(pagerState.currentPage)
            ?: return@LaunchedEffect
        if (episodeStates.size > 40) {
            val keepStart = (pagerState.currentPage - 15).coerceAtLeast(0)
            val keepEnd = (pagerState.currentPage + 15).coerceAtMost(feedItems.lastIndex)
            val keepIds = (keepStart..keepEnd).mapTo(HashSet()) { feedItems[it].seriesId }
            val toRemove = episodeStates.keys.filter { it !in keepIds }
            toRemove.forEach { episodeStates.remove(it) }
        }
        val existing = episodeStates[curItem.seriesId]
        val bypassForRetry = shouldBypassCacheForRetry(curItem.seriesId, curPageRetryTick, consumedRetryBypassTicks)
        if (bypassForRetry) {
            consumedRetryBypassTicks[curItem.seriesId] = curPageRetryTick
        }
        if (existing?.media == null && existing?.loading != true) {
            val lastHist = history.firstOrNull { it.seriesId == curItem.seriesId }
            val cachedDetail = existing?.detail ?: container.apiClient.peekSeriesDetail(curItem.seriesId)
            val knownVid = curItem.initialVid.ifBlank {
                cachedDetail?.episodes?.getOrNull((curItem.initialEpisodeIndex - 1).coerceAtLeast(0))?.vid
                    ?: cachedDetail?.episodes?.firstOrNull()?.vid
                    ?: ""
            }
            val quickPeek = if (!bypassForRetry && lastHist == null && knownVid.isNotEmpty()) {
                container.mediaCache.peekResolvedSource(knownVid, effectiveQuality)
            } else null
            if (quickPeek != null) {
                val resolvedEpIdx = cachedDetail?.episodes?.firstOrNull { it.vid == knownVid }?.index
                    ?: existing?.episodeIndex
                    ?: curItem.initialEpisodeIndex
                episodeStates[curItem.seriesId] = FeedEpisodeState(
                    detail = cachedDetail,
                    episodeIndex = resolvedEpIdx,
                    media = quickPeek,
                    loading = false,
                    error = null
                )
                if (cachedDetail == null) {
                    scope.launch {
                        runCatching {
                            val d = container.apiClient.fetchSeriesDetail(curItem.seriesId, anonymous = true)
                            val epIdx = d.episodes.firstOrNull { it.vid == knownVid }?.index
                                ?: curItem.initialEpisodeIndex.coerceIn(1, d.episodes.size.coerceAtLeast(1))
                            episodeStates[curItem.seriesId]?.let { cur ->
                                episodeStates[curItem.seriesId] = cur.copy(detail = d, episodeIndex = epIdx)
                            }
                        }
                    }
                }
            } else {
                var markedLoading = true
                episodeStates[curItem.seriesId] = (existing ?: FeedEpisodeState(episodeIndex = curItem.initialEpisodeIndex))
                    .copy(loading = true, error = null)
                try {
                    if (lastHist == null && knownVid.isNotEmpty() && cachedDetail == null) {
                        // Fast path: resolve knownVid directly while loading full detail in background
                        scope.launch {
                            runCatching {
                                val d = container.apiClient.fetchSeriesDetail(curItem.seriesId, anonymous = true)
                                val resolvedEpIdx = d.episodes.firstOrNull { it.vid == knownVid }?.index
                                    ?: curItem.initialEpisodeIndex.coerceIn(1, d.episodes.size.coerceAtLeast(1))
                                episodeStates[curItem.seriesId]?.let { cur ->
                                    episodeStates[curItem.seriesId] = cur.copy(detail = d, episodeIndex = resolvedEpIdx)
                                }
                            }
                        }
                        val media = container.mediaCache.resolvePlayableSource(
                            vid = knownVid,
                            quality = effectiveQuality,
                            seriesId = curItem.seriesId,
                            bypassCooldown = bypassForRetry
                        )
                        markedLoading = false
                        val latestState = episodeStates[curItem.seriesId]
                        val curDetail = latestState?.detail
                        val resolvedEpIdx = curDetail?.episodes?.firstOrNull { it.vid == knownVid }?.index
                            ?: latestState?.episodeIndex
                            ?: curItem.initialEpisodeIndex
                        episodeStates[curItem.seriesId] = FeedEpisodeState(
                            detail = curDetail,
                            episodeIndex = resolvedEpIdx,
                            media = media,
                            loading = false,
                            error = null
                        )
                    } else {
                        val detail = cachedDetail ?: container.apiClient.fetchSeriesDetail(curItem.seriesId, anonymous = true)
                        val epIdx = (
                            lastHist?.lastEpisodeIndex
                                ?: detail.episodes.firstOrNull { it.vid == curItem.initialVid }?.index
                                ?: existing?.episodeIndex
                                ?: curItem.initialEpisodeIndex
                            ).coerceIn(1, detail.episodes.size.coerceAtLeast(1))
                        val vid = detail.episodes[epIdx - 1].vid
                        val media = container.mediaCache.resolvePlayableSource(
                            vid = vid,
                            quality = effectiveQuality,
                            seriesId = curItem.seriesId,
                            bypassCooldown = bypassForRetry
                        )
                        markedLoading = false
                        episodeStates[curItem.seriesId] = FeedEpisodeState(
                            detail = detail,
                            episodeIndex = epIdx,
                            media = media,
                            loading = false,
                            error = null
                        )
                    }
                } catch (ce: CancellationException) {
                    if (markedLoading) {
                        episodeStates[curItem.seriesId]?.let { cur ->
                            if (cur.loading && cur.media == null) {
                                episodeStates[curItem.seriesId] = cur.copy(loading = false)
                            }
                        }
                    }
                    throw ce
                } catch (e: Exception) {
                    markedLoading = false
                    episodeStates[curItem.seriesId] = (
                        episodeStates[curItem.seriesId] ?: FeedEpisodeState(episodeIndex = curItem.initialEpisodeIndex)
                        ).copy(loading = false, error = friendlyErrorMessage(e, "片源准备失败，请点击重试"))
                }
            }
        }
    }

    // Pre-prepare adjacent next page synchronously if cached, or preload resumed episode
    LaunchedEffect(nextPageSeriesId, effectiveQuality, feedGeneration) {
        val nextSid = nextPageSeriesId ?: return@LaunchedEffect
        val nextItem = feedItems.firstOrNull { it.seriesId == nextSid } ?: return@LaunchedEffect
        if (episodeStates.containsKey(nextItem.seriesId)) return@LaunchedEffect
        val nextHist = history.firstOrNull { it.seriesId == nextItem.seriesId }
        val nextDetail = container.apiClient.peekSeriesDetail(nextItem.seriesId)
        val nextVid = nextItem.initialVid.ifBlank {
            nextDetail?.episodes?.getOrNull((nextItem.initialEpisodeIndex - 1).coerceAtLeast(0))?.vid
                ?: nextDetail?.episodes?.firstOrNull()?.vid
                ?: ""
        }
        if (nextHist == null && nextVid.isNotEmpty()) {
            val nextPeek = container.mediaCache.peekResolvedSource(nextVid, effectiveQuality)
            if (nextPeek != null) {
                val nextEpIdx = nextDetail?.episodes?.firstOrNull { it.vid == nextVid }?.index
                    ?: nextItem.initialEpisodeIndex
                episodeStates[nextItem.seriesId] = FeedEpisodeState(
                    detail = nextDetail,
                    episodeIndex = nextEpIdx,
                    media = nextPeek,
                    loading = false,
                    error = null
                )
            }
        } else if (nextHist != null && settings.preloadNextEpisode) {
            scope.launch {
                runCatching {
                    val d = nextDetail ?: container.apiClient.fetchSeriesDetail(nextItem.seriesId, anonymous = true)
                    val idx = nextHist.lastEpisodeIndex.coerceIn(1, d.episodes.size)
                    container.mediaCache.preloadInBackground(
                        vids = listOf(d.episodes[idx - 1].vid),
                        quality = effectiveQuality,
                        seriesId = nextItem.seriesId,
                        wifiOnly = settings.wifiOnlyPreload
                    )
                }
            }
        }
    }

    val density = LocalDensity.current

    LaunchedEffect(overlay.showDetailSheetFor?.seriesId, overlay.showEpisodeSheetFor?.seriesId, overlay.detailSheetOpenSeq) {
        val target = overlay.showDetailSheetFor ?: overlay.showEpisodeSheetFor?.let { epDet ->
            rawFeedItems.firstOrNull { it.seriesId == epDet.seriesId }
                ?: DramaSummary(
                    seriesId = epDet.seriesId,
                    title = epDet.title,
                    cover = epDet.cover,
                    episodeCount = epDet.episodes.size,
                    description = epDet.description
                )
        } ?: return@LaunchedEffect
        val existingDetail = episodeStates[target.seriesId]?.detail ?: container.apiClient.peekSeriesDetail(target.seriesId)
        val effectiveTarget = if (existingDetail != null && existingDetail.title.isNotBlank()) {
            target.copy(
                title = existingDetail.title,
                episodeCount = existingDetail.episodes.size.coerceAtLeast(target.episodeCount)
            )
        } else target

        overlay.detailSheetRelated = null
        overlay.detailSheetRelatedError = null
        overlay.detailSheetRelatedLoading = true

        val detailDeferred = if (overlay.showDetailSheetFor != null && existingDetail == null) {
            overlay.detailSheetDetailLoading = true
            async { runCatching { container.apiClient.fetchSeriesDetail(target.seriesId, anonymous = true) }.getOrNull() }
        } else {
            overlay.detailSheetDetailLoading = false
            null
        }

        val initialRes = runCatching { container.apiClient.fetchRelatedDramas(effectiveTarget) }
        initialRes.onSuccess {
            overlay.detailSheetRelated = it
        }.onFailure {
            overlay.detailSheetRelatedError = it.message ?: "相关作品加载失败"
        }
        overlay.detailSheetRelatedLoading = false

        if (detailDeferred != null) {
            val fetched = detailDeferred.await()
            if (fetched != null) {
                val curState = episodeStates[target.seriesId]
                val resolvedEpIdx = if (target.initialVid.isNotEmpty()) {
                    fetched.episodes.firstOrNull { it.vid == target.initialVid }?.index
                        ?: curState?.episodeIndex
                        ?: target.initialEpisodeIndex
                } else {
                    curState?.episodeIndex ?: target.initialEpisodeIndex
                }
                episodeStates[target.seriesId] = (curState ?: FeedEpisodeState()).copy(
                    detail = fetched,
                    episodeIndex = resolvedEpIdx
                )
                if (fetched.title.isNotBlank() && fetched.title != effectiveTarget.title) {
                    val refinedTarget = effectiveTarget.copy(
                        title = fetched.title,
                        episodeCount = fetched.episodes.size.coerceAtLeast(effectiveTarget.episodeCount)
                    )
                    overlay.detailSheetRelatedLoading = true
                    overlay.detailSheetRelatedError = null
                    runCatching { container.apiClient.fetchRelatedDramas(refinedTarget) }
                        .onSuccess { overlay.detailSheetRelated = it }
                        .onFailure { err ->
                            if (overlay.detailSheetRelated == null) {
                                overlay.detailSheetRelatedError = err.message ?: "相关作品加载失败"
                            }
                        }
                    overlay.detailSheetRelatedLoading = false
                }
            }
            overlay.detailSheetDetailLoading = false
        }
    }

    val topBarVisible = !overlay.cleanMode && !overlay.longPressActive && !inPip && (!overlay.isFullscreen || overlay.fullscreenControlsVisible)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (feedItems.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (feedLoading) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = CoralRed)
                        Spacer(Modifier.height(12.dp))
                        Text("正在加载热门短剧...", color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp)
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        val isQualityEmpty = settings.feedQualityFilter != "all" && feedError == null
                        Text(
                            text = if (isQualityEmpty) "当前筛选下暂未匹配到更多新剧" else (feedError ?: "暂无更多推荐短剧"),
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { loadFeed(reset = true) },
                                colors = ButtonDefaults.buttonColors(containerColor = CoralRed)
                            ) {
                                Text("换一批")
                            }
                            if (isQualityEmpty) {
                                Button(
                                    onClick = {
                                        container.localStore.updateSettings { it.copy(feedQualityFilter = "all") }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.16f))
                                ) {
                                    Text("切回全部", color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        } else {
            VerticalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = !overlay.isFullscreen && !inPip,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val drama = feedItems[page]
                val epState = episodeStates[drama.seriesId] ?: FeedEpisodeState(episodeIndex = drama.initialEpisodeIndex)
                val isPageActive = isRouteVisible && page == pagerState.currentPage
                val isFav = favorites.any { it.seriesId == drama.seriesId }
                val totalEps = epState.detail?.episodes?.size ?: drama.episodeCount
                val lastHist = history.firstOrNull { it.seriesId == drama.seriesId }
                val resumePos = when {
                    overlay.qualityResumeBySeries?.first == drama.seriesId -> overlay.qualityResumeBySeries!!.second
                    lastHist != null && lastHist.lastEpisodeIndex == epState.episodeIndex -> lastHist.positionMs
                    else -> 0L
                }

                var descExpanded by remember(drama.seriesId) { mutableStateOf(false) }
                var bottomOverlayHeightPx by remember(drama.seriesId) { mutableIntStateOf(0) }
                val measuredTopClearanceDp = with(density) { overlay.topBarHeightPx.toDp() }
                val effectiveTopClearanceDp = if (!overlay.cleanMode && measuredTopClearanceDp > 0.dp) {
                    measuredTopClearanceDp + 6.dp
                } else 44.dp
                val measuredBottomClearanceDp = with(density) { bottomOverlayHeightPx.toDp() }
                val effectiveBottomClearanceDp = if (!overlay.cleanMode && measuredBottomClearanceDp > 0.dp) {
                    measuredBottomClearanceDp + 8.dp
                } else 44.dp

                Box(modifier = Modifier.fillMaxSize()) {
                    VerticalDramaPlayer(
                        mediaSource = epState.media,
                        isLoading = epState.loading,
                        errorMessage = epState.error,
                        coverUrl = epState.detail?.cover?.ifEmpty { drama.cover } ?: drama.cover,
                        isActive = isPageActive,
                        initialPositionMs = resumePos,
                        playbackSpeed = settings.playbackSpeed,
                        mediaCache = container.mediaCache,
                        playerPool = container.playerPool,
                        fitModeFill = settings.fitModeFill,
                        isInPipMode = inPip,
                        backgroundAudioPlay = settings.backgroundAudioPlay,
                        sleepTriggerCount = sleepState.triggerCount,
                        topSafeClearanceDp = effectiveTopClearanceDp,
                        bottomOverlayClearanceDp = effectiveBottomClearanceDp,
                        canAutoRecover = (autoRecoveredSeries[drama.seriesId] ?: 0) < 1,
                        onAutoRecover = {
                            val count = autoRecoveredSeries[drama.seriesId] ?: 0
                            if (count < 1) {
                                autoRecoveredSeries[drama.seriesId] = count + 1
                                val targetVid = epState.detail?.episodes?.getOrNull(epState.episodeIndex - 1)?.vid
                                    ?: drama.initialVid
                                if (targetVid.isNotBlank()) {
                                    container.mediaCache.invalidateSource(targetVid, effectiveQuality)
                                }
                                container.mediaCache.clearFailedCooldown(drama.seriesId)
                                episodeStates[drama.seriesId] = epState.copy(media = null, loading = false, error = null)
                                seriesRetryTicks[drama.seriesId] = (seriesRetryTicks[drama.seriesId] ?: 0) + 1
                            }
                        },
                        onRetry = {
                            autoRecoveredSeries.remove(drama.seriesId)
                            val targetVid = epState.detail?.episodes?.getOrNull(epState.episodeIndex - 1)?.vid
                                ?: drama.initialVid
                            if (targetVid.isNotBlank()) {
                                container.mediaCache.invalidateSource(targetVid, effectiveQuality)
                            }
                            container.mediaCache.clearFailedCooldown(drama.seriesId)
                            episodeStates[drama.seriesId] = epState.copy(media = null, loading = false, error = null)
                            seriesRetryTicks[drama.seriesId] = (seriesRetryTicks[drama.seriesId] ?: 0) + 1
                        },
                        onEnded = {
                            if (container.sleepTimer.consumeEpisodeEndTrigger()) return@VerticalDramaPlayer
                            if (!settings.autoPlayNext || !isPageActive) return@VerticalDramaPlayer
                            when (val action = resolveHomeFeedEndedAction(
                                currentEpisodeIndex = epState.episodeIndex,
                                totalEpisodes = totalEps,
                                currentPage = page,
                                feedSize = feedItems.size
                            )) {
                                is HomeFeedEndedAction.OpenNextEpisode -> {
                                    onOpenSeriesPlayer(drama.seriesId, action.nextEpisodeIndex, 0L)
                                }
                                is HomeFeedEndedAction.AdvanceFeedPage -> {
                                    scope.launch { pagerState.animateScrollToPage(action.nextPage) }
                                }
                                HomeFeedEndedAction.None -> Unit
                            }
                        },
                        onProgressUpdate = { pos, dur ->
                            if (overlay.qualityResumeBySeries?.first == drama.seriesId) {
                                overlay.qualityResumeBySeries = null
                            }
                            val prevPos = livePositions[drama.seriesId]
                            if (isPageActive && prevPos != null && pos > prevPos && (pos - prevPos) <= 5_000L) {
                                container.apiClient.consumptionTracker.recordPlaybackDelta(
                                    seriesId = drama.seriesId,
                                    deltaMs = pos - prevPos
                                )
                            }
                            livePositions[drama.seriesId] = pos
                            if (settings.preloadNextEpisode && dur > 0L && pos * 2L >= dur) {
                                val nextEp = epState.detail?.episodes?.firstOrNull {
                                    it.index == epState.episodeIndex + 1
                                } ?: epState.detail?.episodes?.getOrNull(epState.episodeIndex)
                                if (nextEp != null && preloadedNextEpisodeSeries.add(drama.seriesId)) {
                                    scope.launch {
                                        runCatching {
                                            container.mediaCache.preloadInBackground(
                                                vids = listOf(nextEp.vid),
                                                quality = effectiveQuality,
                                                seriesId = drama.seriesId,
                                                wifiOnly = settings.wifiOnlyPreload
                                            )
                                        }
                                    }
                                }
                            }
                        },
                        onLongPressSpeedChange = { overlay.longPressActive = it },
                        isFullscreen = overlay.isFullscreen,
                        onToggleFullscreen = { fs -> overlay.updateFullscreen(fs) },
                        onControlsVisibilityChange = { vis ->
                            if (isPageActive) overlay.fullscreenControlsVisible = vis
                        },
                        fullscreenHudVisible = overlay.fullscreenHudVisible,
                        onFullscreenHudVisibleChange = { overlay.fullscreenHudVisible = it },
                        isFullscreenLocked = overlay.isFullscreenLocked,
                        onFullscreenLockedChange = { overlay.isFullscreenLocked = it },
                        onVideoAspectKnown = { w, h ->
                            if (isPageActive) {
                                overlay.curVideoW = w
                                overlay.curVideoH = h
                            }
                        },
                        onFlushProgress = { container.localStore.flushSeenFeed() },
                        currentEpisodeIndex = epState.episodeIndex,
                        totalEpisodes = totalEps,
                        topControlsVisible = topBarVisible,
                        onPlaybackPlayingChange = { playing ->
                            if (isPageActive) overlay.isCurFeedPlaying = playing
                        },
                        remoteCommandTrigger = if (isPageActive) remoteCommandTrigger else null,
                        onUserPausedChange = { paused ->
                            if (isPageActive) overlay.isCurFeedUserPaused = paused
                        },
                        canDowngradeQuality = effectiveQuality != QualityPreference.P480 && effectiveQuality != QualityPreference.P360,
                        onQuickDowngradeQuality = {
                            val pos = livePositions[drama.seriesId] ?: 0L
                            overlay.qualityResumeBySeries = drama.seriesId to pos
                            container.localStore.updateSettings { it.copy(quality = QualityPreference.P480.key) }
                            val keys = episodeStates.keys.toList()
                            for (k in keys) {
                                episodeStates[k]?.let { st ->
                                    episodeStates[k] = st.copy(media = null, loading = false, error = null)
                                }
                            }
                        },
                        showSeekBar = !overlay.cleanMode,
                        showFullscreenHint = !overlay.cleanMode
                    )

                    // Bottom gradient scrim for readable overlay text
                    if (!overlay.cleanMode && !overlay.isFullscreen && !inPip) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(250.dp)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))
                                    )
                                )
                        )
                    }

                    // Right-side action rail
                    AnimatedVisibility(
                        visible = !overlay.cleanMode && !overlay.longPressActive && !overlay.isFullscreen && !inPip,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = 78.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            FeedActionIcon(
                                icon = if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                label = if (isFav) "已追剧" else "追剧",
                                tint = if (isFav) CoralRed else Color.White,
                                onClick = { container.accountManager.toggleFavoriteAndSync(drama) }
                            )
                            FeedActionIcon(
                                icon = Icons.AutoMirrored.Filled.List,
                                label = if (totalEps > 0) "${totalEps}集" else "选集",
                                onClick = {
                                    val d = epState.detail
                                    if (d != null) {
                                        overlay.openEpisodeSheet(d)
                                    } else {
                                        onOpenSeriesPlayer(
                                            drama.seriesId,
                                            epState.episodeIndex,
                                            livePositions[drama.seriesId] ?: resumePos
                                        )
                                    }
                                }
                            )
                            FeedActionIcon(
                                icon = Icons.Default.Speed,
                                label = "${settings.playbackSpeed}x",
                                onClick = { overlay.showSpeedSheet = true }
                            )
                            FeedActionIcon(
                                icon = Icons.Default.ThumbDownOffAlt,
                                label = "不看",
                                onClick = {
                                    val removedIdx = feedItems.indexOfFirst { it.seriesId == drama.seriesId }.coerceAtLeast(0)
                                    val channelKey = channels[selectedChannelIdx].first.key
                                    container.localStore.dislikeSeries(drama.seriesId, drama.recFilterInfo)
                                    scope.launch { container.apiClient.submitFeedDislike(drama, channelKey = channelKey) }
                                    episodeStates.remove(drama.seriesId)
                                    rawFeedItems = rawFeedItems.filter { it.seriesId != drama.seriesId }
                                    val nextList = feedItems.filter { it.seriesId != drama.seriesId }
                                    feedItems = nextList
                                    overlay.lastDisliked = removedIdx to drama
                                    overlay.dislikeBannerSeq++
                                    if (nextList.size <= 2 && hasMore && !feedLoading) {
                                        loadFeed(reset = false)
                                    }
                                }
                            )
                            FeedActionIcon(
                                icon = Icons.Default.VisibilityOff,
                                label = "清屏",
                                onClick = { overlay.cleanMode = true }
                            )
                        }
                    }

                    // Clean mode restore button
                    if (overlay.cleanMode && !inPip) {
                        IconButton(
                            onClick = { overlay.cleanMode = false },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 14.dp, bottom = 36.dp)
                                .size(40.dp)
                                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                        ) {
                            Icon(Icons.Default.Visibility, contentDescription = "恢复界面", tint = Color.White)
                        }
                    }

                    // Bottom-left drama info + leading S/A/B/C badge + "Watch Full Series" pill
                    AnimatedVisibility(
                        visible = !overlay.cleanMode && !overlay.longPressActive && !overlay.isFullscreen && !inPip,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .onSizeChanged { bottomOverlayHeightPx = it.height }
                            .fillMaxWidth(0.78f)
                            .padding(start = 14.dp, bottom = 34.dp)
                    ) {
                        val displayTitle = epState.detail?.title ?: drama.title
                        val qualityReport = epState.detail?.quality ?: drama.quality
                        val epDiggList = epState.detail?.episodes?.map { it.diggCount }.orEmpty()
                        val epCommentList = epState.detail?.episodes?.map { it.commentCount }.orEmpty()
                        val sheetTags = epState.detail?.categoryNames?.ifEmpty { null }
                            ?: drama.categoryNames.ifEmpty { drama.tags }
                        val curEpDigg = epState.detail?.episodes?.getOrNull(epState.episodeIndex - 1)?.diggCount
                            ?: qualityReport?.ep1Digg
                            ?: 0L
                        val openQualitySheet = {
                            if (qualityReport != null) {
                                overlay.showQualitySheetFor = HomeQualitySheetTarget(
                                    title = displayTitle,
                                    report = qualityReport,
                                    episodeIndex = epState.episodeIndex,
                                    episodeDigg = curEpDigg,
                                    episodeDiggs = epDiggList,
                                    tags = sheetTags,
                                    episodeComments = epCommentList
                                )
                            }
                        }
                        val statParts = buildList {
                            if (curEpDigg > 0L) add("本集赞 ${formatCompactCount(curEpDigg)}")
                            if (qualityReport != null && qualityReport.followedCount > 0L) {
                                add("${formatCompactCount(qualityReport.followedCount)}追剧")
                            }
                            if (qualityReport != null && qualityReport.storyRetention > 0f) {
                                add("留存 ${(qualityReport.storyRetention * 100f).roundToInt()}%")
                            }
                        }
                        Column {
                            if (qualityReport != null || statParts.isNotEmpty()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .let { if (qualityReport != null) it.clickable(onClick = openQualitySheet) else it }
                                ) {
                                    if (qualityReport != null) {
                                        DramaQualityBadge(
                                            report = qualityReport,
                                            prominent = true,
                                            onClick = openQualitySheet
                                        )
                                    }
                                    if (qualityReport?.isDarkHorse == true) {
                                        DarkHorseBadge(onClick = openQualitySheet)
                                    }
                                    if (statParts.isNotEmpty()) {
                                        Text(
                                            text = statParts.joinToString(" · "),
                                            color = Color.White.copy(alpha = 0.86f),
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                            }
                            val displayTags = epState.detail?.displayTags?.ifEmpty { null }
                                ?: drama.displayTags.ifEmpty { drama.tags.take(2) }
                            val tagGender = epState.detail?.gender?.takeIf { it >= 0 } ?: drama.gender
                            val tagIsNew = drama.isNewTag || ((qualityReport?.ageDays ?: -1) in 0..7)
                            if (displayTags.isNotEmpty() || tagIsNew) {
                                CategoryTagChips(
                                    tags = displayTags,
                                    gender = tagGender,
                                    isNew = tagIsNew
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { overlay.openDetailSheet(drama) }
                            ) {
                                Text(
                                    text = displayTitle,
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(Modifier.width(2.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "查看短剧详情",
                                    tint = Color.White.copy(alpha = 0.72f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            val desc = epState.detail?.description?.ifEmpty { drama.description } ?: drama.description
                            if (desc.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = desc,
                                    color = Color.White.copy(alpha = 0.85f),
                                    fontSize = 13.sp,
                                    maxLines = if (descExpanded) 5 else 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clickable { descExpanded = !descExpanded }
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color(0xFF1A1A20).copy(alpha = 0.72f))
                                    .border(0.8.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(18.dp))
                                    .clickable {
                                        onOpenSeriesPlayer(
                                            drama.seriesId,
                                            epState.episodeIndex,
                                            livePositions[drama.seriesId] ?: resumePos
                                        )
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (totalEps > 0) {
                                        "观看全集 · 第${epState.episodeIndex}集 / 共${totalEps}集"
                                    } else {
                                        "进入全集连播"
                                    },
                                    color = Color.White.copy(alpha = 0.94f),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(Modifier.width(3.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.78f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Top floating channel tabs & filter / search buttons (auto-hides in fullscreen unless paused/scrubbing)
        val curTopDrama = feedItems.getOrNull(pagerState.currentPage)
        HomeFeedTopBar(
            container = container,
            overlay = overlay,
            visible = topBarVisible,
            curTopDrama = curTopDrama,
            channels = channels.map { it.second },
            selectedChannelIdx = selectedChannelIdx,
            onSelectChannel = { idx ->
                if (idx != selectedChannelIdx) {
                    saveChannelSession(selectedChannelIdx)
                    selectedChannelIdx = idx
                }
            },
            onRefreshFeed = {
                container.feedSessionStore.invalidateChannel(selectedChannelIdx)
                episodeStates.clear()
                feedLoadedOnce = false
                loadFeed(reset = true, scrollToTopAfter = true)
            },
            onOpenSearch = { onOpenSearch(null) },
            onEnterPip = {
                overlay.updateFullscreen(false)
                context.enterPipMode(
                    videoWidth = overlay.curVideoW,
                    videoHeight = overlay.curVideoH,
                    isPlaying = overlay.isCurFeedPlaying,
                    canSkipNext = pagerState.currentPage + 1 < feedItems.size
                )
            },
            onOpenSeriesFromFullscreen = {
                if (curTopDrama != null) {
                    val d = episodeStates[curTopDrama.seriesId]?.detail
                    if (d != null) {
                        overlay.openEpisodeSheet(d)
                    } else {
                        val epIdx = episodeStates[curTopDrama.seriesId]?.episodeIndex ?: 1
                        val pos = livePositions[curTopDrama.seriesId] ?: 0L
                        overlay.updateFullscreen(false)
                        onOpenSeriesPlayer(curTopDrama.seriesId, epIdx, pos)
                    }
                }
            },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .onSizeChanged { overlay.topBarHeightPx = it.height }
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp)
        )

        val atFeedTail = feedItems.isNotEmpty() && pagerState.currentPage >= feedItems.lastIndex
        val tailBannerVisible = atFeedTail &&
            overlay.lastDisliked == null &&
            !overlay.showSleepEndedHint &&
            !overlay.isFullscreen &&
            !overlay.cleanMode &&
            !inPip &&
            !feedLoading &&
            (feedError != null || feedExhausted)
        HomeFeedStatusBanners(
            overlay = overlay,
            inPip = inPip,
            sessionExpired = sessionExpired,
            tailBannerVisible = tailBannerVisible,
            feedLoading = feedLoading,
            feedExhausted = feedExhausted,
            feedError = feedError,
            onUndoDislike = { origIdx, removed ->
                container.localStore.undislikeSeries(removed.seriesId, removed.recFilterInfo)
                if (rawFeedItems.none { it.seriesId == removed.seriesId }) {
                    val rMutable = rawFeedItems.toMutableList()
                    rMutable.add(origIdx.coerceIn(0, rMutable.size), removed)
                    rawFeedItems = rMutable
                }
                if (feedItems.none { it.seriesId == removed.seriesId }) {
                    val mutable = feedItems.toMutableList()
                    val insertAt = origIdx.coerceIn(0, mutable.size)
                    mutable.add(insertAt, removed)
                    feedItems = mutable
                    scope.launch { pagerState.scrollToPage(insertAt) }
                }
                overlay.lastDisliked = null
            },
            onDislikeTag = { tag ->
                container.localStore.dislikeTag(tag)
                feedItems = filterFeed(feedItems, settings.feedQualityFilter)
                overlay.lastDisliked = null
            },
            onTailBannerClick = {
                if (feedExhausted) {
                    episodeStates.clear()
                    loadFeed(reset = true, scrollToTopAfter = true)
                } else if (feedError != null) {
                    feedConsecutiveFailures = 0
                    feedNextRetryAtMs = 0L
                    loadFeed(reset = false)
                }
            }
        )
    }

    HomeFeedModalSheets(
        container = container,
        overlay = overlay,
        episodeStates = episodeStates,
        livePositions = livePositions,
        curDramaForSheet = feedItems.getOrNull(pagerState.currentPage),
        canSkipNextFeed = pagerState.currentPage + 1 < feedItems.size,
        onOpenSeriesPlayer = onOpenSeriesPlayer,
        onOpenSearch = onOpenSearch
    )
}

@Composable
fun FeedActionIcon(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(30.dp)
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun buildInitialFeedBoot(
    container: AppContainer,
    selectedChannelIdx: Int,
    currentAuthUserId: String?
): InitialFeedBoot {
    val prefs = container.localStore.feedPreferences.value
    val curSettings = container.localStore.settings.value
    val blockedIds = prefs.dislikedSeriesIds.toHashSet()
    val blockedTags = prefs.dislikedTags.toHashSet()
    val histAndFavIds = buildSet {
        for (h in container.localStore.history.value) add(h.seriesId)
        for (f in container.localStore.favorites.value) add(f.seriesId)
    }
    val excluded = HomeFeedPolicy.buildFeedExclusionSet(
        dislikedSeriesIds = blockedIds,
        favoriteIds = container.localStore.favorites.value.map { it.seriesId },
        historyIds = container.localStore.history.value.map { it.seriesId },
        recentSeenIds = container.localStore.recentSeenSeriesIdsWithinDays(HomeFeedPolicy.RECENT_SEEN_WINDOW_DAYS)
    )
    if (container.feedSessionStore.sessionFor(selectedChannelIdx) != null &&
        container.feedSessionStore.lastAuthUserId != currentAuthUserId
    ) {
        container.feedSessionStore.invalidateAll()
    }
    container.feedSessionStore.lastAuthUserId = currentAuthUserId

    fun passesUserFilters(summary: DramaSummary, checkHistFav: Boolean): Boolean {
        if (summary.seriesId in blockedIds) return false
        if (checkHistFav && summary.seriesId in histAndFavIds) return false
        val allTags = summary.tags + summary.categoryNames
        val tagOk = blockedTags.isEmpty() || allTags.none { it in blockedTags }
        val qualityOk = HomeFeedPolicy.matchesQualityFilter(summary.quality, curSettings.feedQualityFilter)
        return tagOk && qualityOk
    }

    val cachedSession = container.feedSessionStore.sessionFor(selectedChannelIdx)
    val restoredFiltered = cachedSession?.feedItems
        ?.filterIndexed { idx, item ->
            val allowCurrentWatched = idx == cachedSession.currentPage
            passesUserFilters(item, checkHistFav = !allowCurrentWatched)
        }
        .orEmpty()
    if (cachedSession != null && restoredFiltered.isNotEmpty()) {
        val restoredStates = LinkedHashMap<String, FeedEpisodeState>()
        for ((sid, slot) in cachedSession.episodeSlots) {
            slot.fallbackDetail?.let { container.apiClient.warmDetailCache(it) }
            val validMedia = slot.media?.let { m ->
                if (m.isLocalFile) {
                    val exists = m.uri.path?.let { java.io.File(it).exists() } ?: true
                    if (exists) m else null
                } else m
            }
            if (validMedia != null || slot.fallbackDetail != null) {
                restoredStates[sid] = FeedEpisodeState(
                    detail = slot.fallbackDetail,
                    episodeIndex = slot.episodeIndex ?: 1,
                    media = validMedia,
                    loading = false,
                    error = null
                )
            }
        }
        val restoredIds = restoredFiltered.mapTo(HashSet()) { it.seriesId }
        val restoredExcluded = (cachedSession.sessionExcludedIds.ifEmpty { excluded }) - restoredIds
        return InitialFeedBoot(
            excludedIds = restoredExcluded,
            rawItems = cachedSession.feedItems,
            filteredItems = restoredFiltered,
            episodeStates = restoredStates,
            initialPage = cachedSession.currentPage.coerceIn(0, restoredFiltered.lastIndex),
            currentPageNum = cachedSession.currentFeedApiPage,
            hasMore = cachedSession.hasMoreFeed,
            fromSession = true,
            feedLoadedOnce = cachedSession.feedLoadedOnce,
            needsSoftRefresh = shouldSoftRefreshFeedSession(cachedSession)
        )
    }

    val warmEntries = container.localStore.pruneWarmFeedEntriesForAccount(
        accountKey = container.localStore.activeAccountKey(),
        excludedIds = excluded
    ) { entry ->
        container.mediaCache.hasLocalFile(entry.vid, entry.qualityKey)
    }.filter { entry ->
        passesUserFilters(entry.summary, checkHistFav = true)
    }.take(HomeFeedPolicy.MAX_WARM_START_ITEMS)
    val warmStates = LinkedHashMap<String, FeedEpisodeState>()
    for (entry in warmEntries) {
        entry.detail?.let { container.apiClient.warmDetailCache(it) }
        val localMedia = container.mediaCache.peekLocalFileSource(entry.vid, entry.qualityKey)
        if (localMedia != null) {
            warmStates[entry.summary.seriesId] = FeedEpisodeState(
                detail = entry.detail,
                episodeIndex = entry.episodeIndex,
                media = localMedia,
                loading = false,
                error = null
            )
        }
    }
    val warmSummaries = warmEntries.map { it.summary }
    val warmIds = warmSummaries.mapTo(HashSet()) { it.seriesId }
    return InitialFeedBoot(
        excludedIds = excluded - warmIds,
        rawItems = warmSummaries,
        filteredItems = warmSummaries,
        episodeStates = warmStates,
        initialPage = 0,
        currentPageNum = 1,
        hasMore = true,
        fromSession = false,
        feedLoadedOnce = false
    )
}

private class HomeFeedOverlayState {
    var qualityResumeBySeries by mutableStateOf<Pair<String, Long>?>(null)
    var curVideoW by mutableIntStateOf(0)
    var curVideoH by mutableIntStateOf(0)
    var cleanMode by mutableStateOf(false)
    var isFullscreen by mutableStateOf(false)
        private set
    var fullscreenControlsVisible by mutableStateOf(true)
    var fullscreenHudVisible by mutableStateOf(true)
    var isFullscreenLocked by mutableStateOf(false)
    var longPressActive by mutableStateOf(false)
    var showEpisodeSheetFor by mutableStateOf<DramaDetail?>(null)
    var showDetailSheetFor by mutableStateOf<DramaSummary?>(null)
    var detailSheetDetailLoading by mutableStateOf(false)
    var detailSheetRelated by mutableStateOf<RelatedDramaBundle?>(null)
    var detailSheetRelatedLoading by mutableStateOf(false)
    var detailSheetRelatedLoadingMore by mutableStateOf(false)
    var detailSheetRelatedError by mutableStateOf<String?>(null)
    var detailSheetOpenSeq by mutableIntStateOf(0)
    var topBarHeightPx by mutableIntStateOf(0)
    var showQualitySheetFor by mutableStateOf<HomeQualitySheetTarget?>(null)
    var showSpeedSheet by mutableStateOf(false)
    var lastDisliked by mutableStateOf<Pair<Int, DramaSummary>?>(null)
    var dislikeBannerSeq by mutableIntStateOf(0)
    var isCurFeedPlaying by mutableStateOf(false)
    var isCurFeedUserPaused by mutableStateOf(false)
    var showSleepEndedHint by mutableStateOf(false)

    fun openDetailSheet(drama: DramaSummary) {
        detailSheetOpenSeq++
        showDetailSheetFor = drama
    }

    fun openEpisodeSheet(detail: DramaDetail) {
        detailSheetOpenSeq++
        showEpisodeSheetFor = detail
    }

    fun updateFullscreen(enabled: Boolean) {
        if (isFullscreen != enabled) {
            isFullscreen = enabled
            fullscreenControlsVisible = true
            fullscreenHudVisible = true
            isFullscreenLocked = false
        }
    }
}

@Composable
private fun HomeFeedTopBar(
    container: AppContainer,
    overlay: HomeFeedOverlayState,
    visible: Boolean,
    curTopDrama: DramaSummary?,
    channels: List<String>,
    selectedChannelIdx: Int,
    onSelectChannel: (Int) -> Unit,
    onRefreshFeed: () -> Unit,
    onOpenSearch: () -> Unit,
    onEnterPip: () -> Unit,
    onOpenSeriesFromFullscreen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by container.localStore.settings.collectAsState()
    val sleepState by container.sleepTimer.state.collectAsState()

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        if (overlay.isFullscreen) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                IconButton(
                    onClick = { overlay.updateFullscreen(false) },
                    modifier = Modifier
                        .size(38.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "退出全屏", tint = Color.White)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = curTopDrama?.title.orEmpty(),
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black.copy(alpha = 0.48f))
                            .clickable { overlay.showSpeedSheet = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("${settings.playbackSpeed}x / 画质", color = Color.White, fontSize = 12.sp)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black.copy(alpha = 0.48f))
                            .clickable(onClick = onEnterPip)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("小窗", color = Color.White, fontSize = 12.sp)
                    }
                    if (curTopDrama != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(CoralRed.copy(alpha = 0.88f))
                                .clickable(onClick = onOpenSeriesFromFullscreen)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("看全集", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    channels.forEachIndexed { idx, label ->
                        val active = idx == selectedChannelIdx
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clickable { onSelectChannel(idx) }
                        ) {
                            Text(
                                text = label,
                                color = if (active) Color.White else Color.White.copy(alpha = 0.6f),
                                fontSize = if (active) 16.sp else 14.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                            )
                            Spacer(Modifier.height(3.dp))
                            if (active) {
                                Box(
                                    modifier = Modifier
                                        .width(16.dp)
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(CoralRed)
                                )
                            }
                        }
                    }
                }

                val (filterLabel, filterBg, filterText) = when (settings.feedQualityFilter) {
                    "no_c" -> Triple("去C级", Color(0xFF2F80ED).copy(alpha = 0.32f), Color(0xFF8EC5FF))
                    "as_only" -> Triple("仅A/S", Color(0xFFFFB800).copy(alpha = 0.28f), Color(0xFFFFD54F))
                    else -> Triple("全部", Color.Black.copy(alpha = 0.38f), Color.White.copy(alpha = 0.85f))
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(filterBg)
                        .border(0.8.dp, filterText.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                        .clickable {
                            val next = when (settings.feedQualityFilter) {
                                "all" -> "no_c"
                                "no_c" -> "as_only"
                                else -> "all"
                            }
                            container.localStore.updateSettings { it.copy(feedQualityFilter = next) }
                        }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(filterLabel, color = filterText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                if (sleepState.mode != SleepTimerMode.OFF) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(CoralRed.copy(alpha = 0.28f))
                            .clickable { overlay.showSpeedSheet = true }
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = SleepTimerManager.formatRemaining(sleepState),
                            color = Color(0xFFFFD0D8),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                IconButton(
                    onClick = onRefreshFeed,
                    modifier = Modifier
                        .size(34.dp)
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "换一批", tint = Color.White, modifier = Modifier.size(19.dp))
                }
                Spacer(Modifier.width(6.dp))
                IconButton(
                    onClick = onOpenSearch,
                    modifier = Modifier
                        .size(34.dp)
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape)
                ) {
                    Icon(Icons.Default.Search, contentDescription = "搜索", tint = Color.White, modifier = Modifier.size(19.dp))
                }
            }
        }
    }
}

@Composable
private fun BoxScope.HomeFeedStatusBanners(
    overlay: HomeFeedOverlayState,
    inPip: Boolean,
    sessionExpired: Boolean,
    tailBannerVisible: Boolean,
    feedLoading: Boolean,
    feedExhausted: Boolean,
    feedError: String?,
    onUndoDislike: (Int, DramaSummary) -> Unit,
    onDislikeTag: (String) -> Unit,
    onTailBannerClick: () -> Unit
) {
    val dislikedPair = overlay.lastDisliked
    AnimatedVisibility(
        visible = sessionExpired && !tailBannerVisible && !overlay.isFullscreen && !overlay.cleanMode && !inPip && dislikedPair == null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 58.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black.copy(alpha = 0.78f))
                .padding(horizontal = 14.dp, vertical = 7.dp)
        ) {
            Text(
                text = "红果登录已过期，当前为游客推荐 · 请到「我的」重新登录",
                color = Color(0xFFFFD580),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }

    AnimatedVisibility(
        visible = dislikedPair != null && !overlay.isFullscreen && !overlay.cleanMode && !inPip,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 58.dp)
    ) {
        if (dislikedPair != null) {
            val (origIdx, removed) = dislikedPair
            val firstTag = removed.displayTags.firstOrNull() ?: removed.tags.firstOrNull()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text("已屏蔽此剧", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                Text(
                    text = "撤销",
                    color = Color(0xFF7AD97A),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { onUndoDislike(origIdx, removed) }
                )
                if (!firstTag.isNullOrBlank()) {
                    Text(
                        text = "屏蔽「$firstTag」",
                        color = CoralRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { onDislikeTag(firstTag) }
                    )
                }
            }
        }
    }

    AnimatedVisibility(
        visible = tailBannerVisible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 58.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black.copy(alpha = 0.78f))
                .clickable(enabled = !feedLoading, onClick = onTailBannerClick)
                .padding(horizontal = 14.dp, vertical = 7.dp)
        ) {
            if (feedLoading) {
                CircularProgressIndicator(
                    color = CoralRed,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(13.dp)
                )
                Text("正在加载更多推荐...", color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp)
            } else if (feedExhausted) {
                Text(
                    text = "已刷完本轮推荐 · 点击换一批",
                    color = CoralRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            } else {
                Text(
                    text = feedError ?: "更多推荐加载失败 · 点击重试",
                    color = Color(0xFFFFB4AB),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    AnimatedVisibility(
        visible = overlay.showSleepEndedHint && !inPip,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 58.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black.copy(alpha = 0.78f))
                .padding(horizontal = 14.dp, vertical = 7.dp)
        ) {
            Text(
                text = "睡眠定时已到，已自动暂停播放",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun HomeFeedModalSheets(
    container: AppContainer,
    overlay: HomeFeedOverlayState,
    episodeStates: MutableMap<String, FeedEpisodeState>,
    livePositions: Map<String, Long>,
    curDramaForSheet: DramaSummary?,
    canSkipNextFeed: Boolean,
    onOpenSeriesPlayer: (seriesId: String, episodeIndex: Int, positionMs: Long) -> Unit,
    onOpenSearch: (keyword: String?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.localStore.settings.collectAsState()
    val favorites by container.localStore.favorites.collectAsState()
    val history by container.localStore.history.collectAsState()
    val networkStatus by container.networkMonitor.status.collectAsState()
    val sleepState by container.sleepTimer.state.collectAsState()

    val qualityPref = remember(settings.quality) {
        QualityPreference.entries.firstOrNull { it.key == settings.quality } ?: QualityPreference.AUTO
    }
    val effectiveQuality = remember(settings.quality, settings.cellularAutoLowQuality, networkStatus.isWifi) {
        container.mediaCache.effectiveQuality(settings, networkStatus.isWifi)
    }

    overlay.showDetailSheetFor?.let { target ->
        val targetState = episodeStates[target.seriesId]
        val targetDetail = targetState?.detail
        val targetQuality = targetDetail?.quality ?: target.quality
        val targetTitle = targetDetail?.title ?: target.title
        val targetEpIdx = targetState?.episodeIndex ?: target.initialEpisodeIndex
        val historyMap = remember(history) { history.associateBy { it.seriesId } }
        val activeBundle = overlay.detailSheetRelated
        val effectiveTargetForRelated = if (targetDetail != null && targetDetail.title.isNotBlank()) {
            target.copy(
                title = targetDetail.title,
                episodeCount = targetDetail.episodes.size.coerceAtLeast(target.episodeCount)
            )
        } else target
        DramaDetailSheet(
            summary = target,
            detail = targetDetail,
            detailLoading = overlay.detailSheetDetailLoading,
            isFavorite = favorites.any { it.seriesId == target.seriesId },
            seasons = activeBundle?.seasons.orEmpty(),
            related = activeBundle?.related.orEmpty(),
            relatedKeyword = activeBundle?.keyword ?: SeriesSeasonMatcher.extractSearchKeyword(targetTitle),
            relatedLoading = overlay.detailSheetRelatedLoading,
            relatedLoadingMore = overlay.detailSheetRelatedLoadingMore,
            hasMoreRelated = activeBundle?.hasMore == true,
            relatedError = overlay.detailSheetRelatedError,
            historyBySeriesId = historyMap,
            primaryActionLabel = "观看全集",
            onToggleFavorite = { container.accountManager.toggleFavoriteAndSync(target) },
            onPrimaryAction = {
                overlay.showDetailSheetFor = null
                onOpenSeriesPlayer(
                    target.seriesId,
                    targetEpIdx,
                    livePositions[target.seriesId] ?: 0L
                )
            },
            onOpenQualitySheet = targetQuality?.let { q ->
                {
                    overlay.showDetailSheetFor = null
                    overlay.showQualitySheetFor = HomeQualitySheetTarget(
                        title = targetTitle,
                        report = q,
                        episodeIndex = targetEpIdx,
                        episodeDigg = targetDetail?.episodes?.getOrNull(targetEpIdx - 1)?.diggCount ?: q.ep1Digg,
                        episodeDiggs = targetDetail?.episodes?.map { it.diggCount }.orEmpty(),
                        tags = targetDetail?.categoryNames?.ifEmpty { null } ?: target.categoryNames.ifEmpty { target.tags },
                        episodeComments = targetDetail?.episodes?.map { it.commentCount }.orEmpty()
                    )
                }
            },
            onSelectDrama = { targetSeriesId ->
                overlay.showDetailSheetFor = null
                val hist = container.localStore.getLastWatchEntry(targetSeriesId)
                onOpenSeriesPlayer(
                    targetSeriesId,
                    hist?.lastEpisodeIndex ?: 1,
                    hist?.positionMs ?: 0L
                )
            },
            onRetryRelated = { overlay.detailSheetOpenSeq++ },
            onLoadMoreRelated = {
                val curBundle = overlay.detailSheetRelated
                if (curBundle != null && curBundle.hasMore && !overlay.detailSheetRelatedLoadingMore) {
                    scope.launch {
                        overlay.detailSheetRelatedLoadingMore = true
                        runCatching {
                            overlay.detailSheetRelated = container.apiClient.fetchMoreRelatedDramas(effectiveTargetForRelated, curBundle)
                        }
                        overlay.detailSheetRelatedLoadingMore = false
                    }
                }
            },
            onSearchAll = { kw ->
                overlay.showDetailSheetFor = null
                onOpenSearch(kw)
            },
            onDismiss = { overlay.showDetailSheetFor = null }
        )
    }

    overlay.showEpisodeSheetFor?.let { detail ->
        val epState = episodeStates[detail.seriesId]
        val watchedEp = history.firstOrNull { it.seriesId == detail.seriesId }?.lastEpisodeIndex ?: 0
        EpisodePickerSheet(
            detail = detail,
            currentEpisodeIndex = epState?.episodeIndex ?: 1,
            watchedUpToEpisode = watchedEp,
            seasons = overlay.detailSheetRelated?.seasons.orEmpty(),
            onSwitchSeason = { targetSeriesId ->
                overlay.showEpisodeSheetFor = null
                val hist = container.localStore.getLastWatchEntry(targetSeriesId)
                onOpenSeriesPlayer(
                    targetSeriesId,
                    hist?.lastEpisodeIndex ?: 1,
                    hist?.positionMs ?: 0L
                )
            },
            onSelectEpisode = { chosenIdx ->
                onOpenSeriesPlayer(detail.seriesId, chosenIdx, 0L)
            },
            onDismiss = { overlay.showEpisodeSheetFor = null }
        )
    }

    overlay.showQualitySheetFor?.let { target ->
        DramaQualitySheet(
            title = target.title,
            report = target.report,
            currentEpisodeIndex = target.episodeIndex,
            currentEpisodeDigg = target.episodeDigg,
            episodeDiggs = target.episodeDiggs,
            tags = target.tags,
            episodeComments = target.episodeComments,
            onDismiss = { overlay.showQualitySheetFor = null }
        )
    }

    if (overlay.showSpeedSheet) {
        val curMediaForSheet = curDramaForSheet?.let { episodeStates[it.seriesId]?.media }
        val activeQualityText = curMediaForSheet?.let { m ->
            listOf(m.qualityLabel, m.codec.uppercase())
                .filter { it.isNotBlank() && !it.equals("CACHED", ignoreCase = true) }
                .joinToString(" · ")
        }?.ifBlank { effectiveQuality.label.substringBefore(" ") }
            ?: effectiveQuality.label.substringBefore(" ")
        val isDowngraded = settings.cellularAutoLowQuality && !networkStatus.isWifi && qualityPref != effectiveQuality

        SpeedQualitySheet(
            currentSpeed = settings.playbackSpeed,
            currentQuality = qualityPref,
            activeQualityInfo = activeQualityText,
            isCellularDowngraded = isDowngraded,
            fitModeFill = settings.fitModeFill,
            onSelectFitMode = { fill ->
                container.localStore.updateSettings { it.copy(fitModeFill = fill, fitModeUserChosen = true) }
            },
            sleepTimerState = sleepState,
            onSelectSleepTimer = { mode -> container.sleepTimer.setMode(mode) },
            backgroundAudioPlay = settings.backgroundAudioPlay,
            onToggleBackgroundAudio = { on -> container.localStore.updateSettings { it.copy(backgroundAudioPlay = on) } },
            onEnterPip = {
                context.enterPipMode(
                    videoWidth = overlay.curVideoW,
                    videoHeight = overlay.curVideoH,
                    isPlaying = overlay.isCurFeedPlaying,
                    canSkipNext = canSkipNextFeed
                )
            },
            onSelectSpeed = { spd -> container.localStore.updateSettings { it.copy(playbackSpeed = spd) } },
            onSelectQuality = { q ->
                if (q.key != settings.quality) {
                    if (curDramaForSheet != null) {
                        val pos = livePositions[curDramaForSheet.seriesId] ?: 0L
                        overlay.qualityResumeBySeries = curDramaForSheet.seriesId to pos
                    }
                    container.localStore.updateSettings { it.copy(quality = q.key) }
                    val keys = episodeStates.keys.toList()
                    for (k in keys) {
                        episodeStates[k]?.let { st ->
                            episodeStates[k] = st.copy(media = null, loading = false, error = null)
                        }
                    }
                }
            },
            onDismiss = { overlay.showSpeedSheet = false }
        )
    }
}
