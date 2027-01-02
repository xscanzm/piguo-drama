// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import coil.imageLoader
import coil.request.ImageRequest
import io.github.hongguo.mobile.AppContainer
import io.github.hongguo.mobile.core.CatalogCategory
import io.github.hongguo.mobile.core.DramaDetail
import io.github.hongguo.mobile.core.DramaQualityEvaluator.formatCompactCount
import io.github.hongguo.mobile.core.DramaQualityReport
import io.github.hongguo.mobile.core.DramaSummary
import io.github.hongguo.mobile.core.FavoriteEntry
import io.github.hongguo.mobile.core.FeedPreferences
import io.github.hongguo.mobile.core.HomeFeedEndedAction
import io.github.hongguo.mobile.core.HomeFeedPolicy
import io.github.hongguo.mobile.core.HongguoApiClient
import io.github.hongguo.mobile.core.NetworkStatus
import io.github.hongguo.mobile.core.QualityPreference
import io.github.hongguo.mobile.core.RelatedDramaBundle
import io.github.hongguo.mobile.core.SeenFeedStore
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
import io.github.hongguo.mobile.player.isForegroundSafeToPreload
import io.github.hongguo.mobile.player.shouldSoftRefreshFeedSession
import io.github.hongguo.mobile.ui.components.CategoryTagChips
import io.github.hongguo.mobile.ui.components.DarkHorseBadge
import io.github.hongguo.mobile.ui.components.DramaDetailSheet
import io.github.hongguo.mobile.ui.components.DramaQualityBadge
import io.github.hongguo.mobile.ui.components.DramaQualitySheet
import io.github.hongguo.mobile.ui.components.EpisodePickerSheet
import io.github.hongguo.mobile.ui.components.FullscreenBatteryTimeBadge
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
import kotlinx.coroutines.channels.Channel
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
    val maxPagesToFetch = 1 + HomeFeedPolicy.MAX_QUALITY_EXTRA_PAGES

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
        if (qualityFilter != "all" && uniqueBatch.isNotEmpty()) {
            val sem = Semaphore(4)
            val resultChannel = Channel<DramaSummary>(uniqueBatch.size)
            var streamedFirst = false
            coroutineScope {
                for (item in uniqueBatch) {
                    launch {
                        val enrichedItem = if (item.quality != null && item.initialVid.isNotBlank()) {
                            item
                        } else {
                            val peeked = api.peekSeriesDetail(item.seriesId)
                            if (peeked != null) {
                                HomeFeedPolicy.mergeDetailIntoSummary(item, peeked)
                            } else {
                                val fetched = sem.withPermit {
                                    runCatching { api.fetchSeriesDetail(item.seriesId, anonymous = true) }.getOrNull()
                                }
                                if (fetched != null) HomeFeedPolicy.mergeDetailIntoSummary(item, fetched) else item
                            }
                        }
                        resultChannel.send(enrichedItem)
                    }
                }
                repeat(uniqueBatch.size) {
                    val prepared = resultChannel.receive()
                    freshRaw.add(prepared)
                    val matched = HomeFeedPolicy.filterRecommendedItems(
                        items = listOf(prepared),
                        excludedIds = effectiveExcluded,
                        dislikedTags = dislikedTags,
                        qualityFilter = qualityFilter
                    )
                    if (matched.isNotEmpty()) {
                        freshFiltered.addAll(matched)
                        if (reset && attempt == 0 && !streamedFirst) {
                            streamedFirst = true
                            onFirstChunkReady?.invoke(keptRaw + freshRaw, keptFiltered + freshFiltered)
                        }
                    }
                }
            }
            resultChannel.close()
        } else {
            freshRaw.addAll(uniqueBatch)
            val matched = HomeFeedPolicy.filterRecommendedItems(
                items = uniqueBatch,
                excludedIds = effectiveExcluded,
                dislikedTags = dislikedTags,
                qualityFilter = qualityFilter
            )
            freshFiltered.addAll(matched)
            if (reset && attempt == 0 && freshFiltered.isNotEmpty()) {
                onFirstChunkReady?.invoke(keptRaw + freshRaw, keptFiltered + freshFiltered)
            }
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

    val diversifiedFresh = HomeFeedPolicy.rerankForDiversity(
        items = freshFiltered,
        recentPrimaryTags = keptFiltered.takeLast(3).map { HomeFeedPolicy.primaryDiversityKey(it) }
    )
    val mergedRaw = if (replaceTailAfterCurrent) {
        HomeFeedPolicy.mergeLiveFirstPageAfterWarmStart(keptRaw, currentPage, freshRaw)
    } else {
        val seenOut = keptRaw.mapTo(HashSet()) { it.seriesId }
        keptRaw + freshRaw.filter { seenOut.add(it.seriesId) }
    }
    val mergedFiltered = if (replaceTailAfterCurrent) {
        HomeFeedPolicy.mergeLiveFirstPageAfterWarmStart(keptFiltered, currentPage, diversifiedFresh)
    } else {
        val seenOut = keptFiltered.mapTo(HashSet()) { it.seriesId }
        keptFiltered + diversifiedFresh.filter { seenOut.add(it.seriesId) }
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
    val seriesId: String,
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

@Stable
private class HomeFeedRuntimeState(
    val initialBoot: InitialFeedBoot,
    initialChannelIdx: Int,
    val initialSleepTrigger: Int
) {
    var selectedChannelIdx by mutableIntStateOf(initialChannelIdx)
    var rawFeedItems by mutableStateOf(initialBoot.rawItems)
    var feedItems by mutableStateOf(initialBoot.filteredItems)
    var currentPageNum by mutableIntStateOf(initialBoot.currentPageNum)
    var hasMore by mutableStateOf(initialBoot.hasMore)
    var feedLoading by mutableStateOf(false)
    var feedError by mutableStateOf<String?>(null)
    var feedLoadedOnce by mutableStateOf(initialBoot.feedLoadedOnce)
    val episodeStates = mutableStateMapOf<String, FeedEpisodeState>().apply {
        putAll(initialBoot.episodeStates)
    }
    val livePositions = mutableStateMapOf<String, Long>()
    val seriesRetryTicks = mutableStateMapOf<String, Int>()
    val consumedRetryBypassTicks = mutableMapOf<String, Int>()
    var feedGeneration by mutableIntStateOf(0)
    var feedConsecutiveFailures by mutableIntStateOf(0)
    var feedNextRetryAtMs by mutableLongStateOf(0L)
    var feedExhausted by mutableStateOf(false)
    var sessionExcludedIds by mutableStateOf(initialBoot.excludedIds)
    var handledInitialBoot by mutableStateOf(false)
    val preloadedNextEpisodeSeries = mutableSetOf<String>()
    val autoRecoveredSeries = mutableStateMapOf<String, Int>()
    val forceDownloadSeries = mutableStateMapOf<String, Boolean>()
    var curBufferedAheadMs by mutableLongStateOf(0L)
    var curBufferedToEnd by mutableStateOf(false)
    var feedLoadJob: Job? = null
    var feedLoadSeq: Int = 0
    val busOwnerId: String = "home_feed_${System.nanoTime()}"
    var remoteCmdSeq: Int = 0
    var remoteCommandTrigger by mutableStateOf<Pair<Int, PlaybackRemoteCommand>?>(null)
}

private fun saveHomeChannelSession(
    container: AppContainer,
    state: HomeFeedRuntimeState,
    pagerState: PagerState,
    settings: UserSettings,
    channelIdx: Int = state.selectedChannelIdx
) {
    container.feedSessionStore.selectedChannelIdx = channelIdx
    if (state.rawFeedItems.isEmpty() && !state.feedLoadedOnce) return
    val slots = HashMap<String, CachedEpisodeSlot>(state.episodeStates.size)
    for ((sid, st) in state.episodeStates) {
        if (st.media != null || st.detail != null) {
            val resolvedVid = st.detail?.episodes?.getOrNull(st.episodeIndex - 1)?.vid
                ?: state.rawFeedItems.firstOrNull { it.seriesId == sid }?.initialVid?.takeIf { it.isNotBlank() }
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
            feedItems = state.rawFeedItems,
            currentPage = pagerState.currentPage.coerceIn(0, (state.feedItems.size - 1).coerceAtLeast(0)),
            currentFeedApiPage = state.currentPageNum,
            hasMoreFeed = state.hasMore,
            loadedWarmStart = !state.initialBoot.fromSession && state.initialBoot.rawItems.isNotEmpty(),
            feedLoadedOnce = state.feedLoadedOnce,
            sessionExcludedIds = state.sessionExcludedIds,
            episodeSlots = slots,
            playbackSpeed = settings.playbackSpeed
        )
    )
}

private fun filterHomeFeedList(
    list: List<DramaSummary>,
    qualityFilter: String,
    excludedIds: Set<String>,
    feedPrefs: FeedPreferences
): List<DramaSummary> = HomeFeedPolicy.filterRecommendedItems(
    items = list,
    excludedIds = excludedIds + feedPrefs.dislikedSeriesIds,
    dislikedTags = feedPrefs.dislikedTags.toHashSet(),
    qualityFilter = qualityFilter
)

private fun launchHomeFeedLoad(
    scope: CoroutineScope,
    container: AppContainer,
    state: HomeFeedRuntimeState,
    pagerState: PagerState,
    settings: UserSettings,
    feedPrefs: FeedPreferences,
    channels: List<Pair<CatalogCategory, String>>,
    reset: Boolean,
    replaceTailAfterCurrent: Boolean = false,
    scrollToTopAfter: Boolean = false
) {
    state.feedLoadJob?.cancel()
    val mySeq = ++state.feedLoadSeq
    val cat = channels[state.selectedChannelIdx].first
    if (reset) {
        state.feedGeneration++
        state.feedConsecutiveFailures = 0
        state.feedNextRetryAtMs = 0L
        state.feedExhausted = false
    }
    state.feedLoadJob = scope.launch {
        state.feedLoading = true
        state.feedError = null
        try {
            val latestExcluded = HomeFeedPolicy.buildFeedExclusionSet(
                dislikedSeriesIds = container.localStore.feedPreferences.value.dislikedSeriesIds,
                favoriteIds = container.localStore.favorites.value.map { it.seriesId },
                historyIds = container.localStore.history.value.map { it.seriesId },
                recentSeenIds = container.localStore.activeSeenIds()
            )
            val activeExcluded = if (reset) {
                state.sessionExcludedIds = latestExcluded
                state.preloadedNextEpisodeSeries.clear()
                latestExcluded
            } else {
                val merged = state.sessionExcludedIds + latestExcluded
                state.sessionExcludedIds = merged
                merged
            }

            val prevFilteredSize = if (reset) 0 else state.feedItems.size
            val currentPageSnap = pagerState.currentPage.coerceIn(0, (state.feedItems.size - 1).coerceAtLeast(0))
            val batch = fetchFeedBatchStrict(
                api = container.apiClient,
                channelKey = cat.key,
                reset = reset,
                replaceTailAfterCurrent = replaceTailAfterCurrent,
                existingRaw = state.rawFeedItems,
                existingFiltered = state.feedItems,
                currentPage = currentPageSnap,
                startApiPage = state.currentPageNum + 1,
                qualityFilter = settings.feedQualityFilter,
                excludedIds = activeExcluded,
                dislikedTags = feedPrefs.dislikedTags.toHashSet(),
                onFirstChunkReady = { firstRaw, firstFiltered ->
                    if (mySeq == state.feedLoadSeq && reset && state.feedItems.isEmpty() && firstFiltered.isNotEmpty()) {
                        state.rawFeedItems = firstRaw
                        state.feedItems = firstFiltered
                        state.feedLoadedOnce = true
                        state.feedError = null
                    }
                }
            )
            if (mySeq != state.feedLoadSeq) return@launch

            state.currentPageNum = batch.lastPageNum
            val addedCount = batch.filteredItems.size - prevFilteredSize
            if (!reset && !replaceTailAfterCurrent && addedCount <= 0) {
                if (!batch.hasMore) {
                    state.feedExhausted = true
                    state.hasMore = false
                } else {
                    state.feedConsecutiveFailures++
                    state.feedNextRetryAtMs = System.currentTimeMillis() + computeFeedRetryBackoffMs(state.feedConsecutiveFailures)
                    state.hasMore = batch.hasMore
                }
            } else {
                state.feedConsecutiveFailures = 0
                state.feedNextRetryAtMs = 0L
                state.feedError = null
                state.feedExhausted = batch.exhausted
                state.hasMore = batch.hasMore
            }
            if (batch.filteredItems.isNotEmpty() || reset) {
                state.feedLoadedOnce = true
            }
            state.rawFeedItems = batch.rawItems
            state.feedItems = batch.filteredItems
            if (scrollToTopAfter && batch.filteredItems.isNotEmpty()) {
                pagerState.scrollToPage(0)
            }

            if (settings.feedQualityFilter == "all") {
                val toEnrich = batch.filteredItems.filter { it.quality == null }.take(3)
                if (toEnrich.isNotEmpty()) {
                    launch {
                        val enriched = enrichSummariesWithAnonymousDetails(container.apiClient, toEnrich)
                        if (mySeq != state.feedLoadSeq) return@launch
                        val byId = enriched.associateBy { it.seriesId }
                        state.rawFeedItems = state.rawFeedItems.map { byId[it.seriesId] ?: it }
                        state.feedItems = state.feedItems.map { byId[it.seriesId] ?: it }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (rateLimit: WebFeedRateLimitException) {
            if (mySeq == state.feedLoadSeq) {
                state.feedConsecutiveFailures++
                state.feedNextRetryAtMs = System.currentTimeMillis() + rateLimit.retryAfterSec * 1000L
                if (!replaceTailAfterCurrent || state.feedItems.isEmpty()) {
                    state.feedError = rateLimit.message ?: "推荐请求过于频繁，请稍后重试"
                }
            }
        } catch (e: Exception) {
            if (mySeq == state.feedLoadSeq) {
                state.feedConsecutiveFailures++
                state.feedNextRetryAtMs = System.currentTimeMillis() + computeFeedRetryBackoffMs(state.feedConsecutiveFailures)
                if (!replaceTailAfterCurrent || state.feedItems.isEmpty()) {
                    state.feedError = friendlyErrorMessage(e, "推荐流加载失败，请稍后重试")
                }
            }
        } finally {
            if (mySeq == state.feedLoadSeq) {
                state.feedLoading = false
            }
        }
    }
}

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
    val state = remember {
        val initChannel = container.feedSessionStore.selectedChannelIdx.coerceIn(0, channels.lastIndex)
        val boot = buildInitialFeedBoot(
            container = container,
            selectedChannelIdx = initChannel,
            currentAuthUserId = currentAuthUserId
        )
        HomeFeedRuntimeState(
            initialBoot = boot,
            initialChannelIdx = initChannel,
            initialSleepTrigger = sleepState.triggerCount
        )
    }
    val overlay = remember { HomeFeedOverlayState() }
    val pagerState = rememberPagerState(
        initialPage = state.initialBoot.initialPage,
        pageCount = { state.feedItems.size }
    )

    val effectiveQuality = remember(settings.quality, settings.cellularAutoLowQuality, networkStatus.isWifi) {
        container.mediaCache.effectiveQuality(settings, networkStatus.isWifi)
    }

    fun triggerLoadFeed(
        reset: Boolean,
        replaceTailAfterCurrent: Boolean = false,
        scrollToTopAfter: Boolean = false
    ) {
        launchHomeFeedLoad(
            scope = scope,
            container = container,
            state = state,
            pagerState = pagerState,
            settings = settings,
            feedPrefs = feedPrefs,
            channels = channels,
            reset = reset,
            replaceTailAfterCurrent = replaceTailAfterCurrent,
            scrollToTopAfter = scrollToTopAfter
        )
    }

    HomeFeedSessionEffects(
        container = container,
        state = state,
        overlay = overlay,
        pagerState = pagerState,
        channels = channels,
        settings = settings,
        feedPrefs = feedPrefs,
        favorites = favorites,
        history = history,
        currentAuthUserId = currentAuthUserId,
        isRouteVisible = isRouteVisible,
        refreshTrigger = refreshTrigger,
        networkStatus = networkStatus,
        sleepState = sleepState,
        onFullscreenChange = onFullscreenChange,
        onLoadFeed = { r, rep, scroll -> triggerLoadFeed(r, rep, scroll) }
    )

    HomeFeedPlaybackEffects(
        container = container,
        state = state,
        overlay = overlay,
        pagerState = pagerState,
        channels = channels,
        settings = settings,
        history = history,
        effectiveQuality = effectiveQuality,
        isRouteVisible = isRouteVisible,
        inPip = inPip
    )

    val topBarVisible = !overlay.cleanMode && !overlay.longPressActive && !inPip && (!overlay.isFullscreen || overlay.fullscreenControlsVisible)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (state.feedItems.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (state.feedLoading) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = CoralRed)
                        Spacer(Modifier.height(12.dp))
                        Text("正在加载热门短剧...", color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp)
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        val isQualityEmpty = settings.feedQualityFilter != "all" && state.feedError == null
                        Text(
                            text = if (isQualityEmpty) "当前筛选下暂未匹配到更多新剧" else (state.feedError ?: "暂无更多推荐短剧"),
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { triggerLoadFeed(reset = true) },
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
                key = { idx -> state.feedItems.getOrNull(idx)?.seriesId ?: idx },
                userScrollEnabled = !overlay.isFullscreen && !inPip,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val drama = state.feedItems[page]
                val epState = state.episodeStates[drama.seriesId] ?: FeedEpisodeState(episodeIndex = drama.initialEpisodeIndex)
                val isPageActive = isRouteVisible && page == pagerState.currentPage
                val totalEps = epState.detail?.episodes?.size ?: drama.episodeCount
                val lastHist = history.firstOrNull { it.seriesId == drama.seriesId }
                val resumePos = when {
                    overlay.qualityResumeBySeries?.first == drama.seriesId -> overlay.qualityResumeBySeries!!.second
                    lastHist != null && lastHist.lastEpisodeIndex == epState.episodeIndex -> lastHist.positionMs
                    else -> 0L
                }
                HomeFeedPagerPage(
                    container = container,
                    overlay = overlay,
                    drama = drama,
                    epState = epState,
                    isPageActive = isPageActive,
                    isFav = favorites.any { it.seriesId == drama.seriesId },
                    inPip = inPip,
                    topBarVisible = topBarVisible,
                    settings = settings,
                    effectiveQuality = effectiveQuality,
                    sleepState = sleepState,
                    resumePos = resumePos,
                    remoteCommandTrigger = if (isPageActive) state.remoteCommandTrigger else null,
                    canAutoRecover = (state.autoRecoveredSeries[drama.seriesId] ?: 0) < 1,
                    livePositionMs = state.livePositions[drama.seriesId],
                    onBufferedAheadUpdate = { ahead ->
                        if (isPageActive) state.curBufferedAheadMs = ahead
                    },
                    onBufferedToEndChange = { toEnd ->
                        if (isPageActive) state.curBufferedToEnd = toEnd
                    },
                    onSwipePrevDrama = if (page > 0) {
                        {
                            scope.launch {
                                pagerState.animateScrollToPage(
                                    page - 1,
                                    animationSpec = tween(180, easing = FastOutSlowInEasing)
                                )
                            }
                        }
                    } else null,
                    onSwipeNextDrama = if (page + 1 < state.feedItems.size) {
                        {
                            scope.launch {
                                pagerState.animateScrollToPage(
                                    page + 1,
                                    animationSpec = tween(180, easing = FastOutSlowInEasing)
                                )
                            }
                        }
                    } else null,
                    onAutoRecover = {
                        val count = state.autoRecoveredSeries[drama.seriesId] ?: 0
                        if (count < 1) {
                            state.autoRecoveredSeries[drama.seriesId] = count + 1
                            state.forceDownloadSeries[drama.seriesId] = true
                            epState.media?.takeIf { it.isLocalFile }?.uri?.path?.let { p ->
                                java.io.File(p).takeIf(java.io.File::exists)?.delete()
                            }
                            val targetVid = epState.detail?.episodes?.getOrNull(epState.episodeIndex - 1)?.vid
                                ?: drama.initialVid
                            if (targetVid.isNotBlank()) {
                                container.mediaCache.invalidateSource(targetVid, effectiveQuality)
                            }
                            container.mediaCache.clearFailedCooldown(drama.seriesId)
                            state.episodeStates[drama.seriesId] = epState.copy(media = null, loading = false, error = null)
                            state.seriesRetryTicks[drama.seriesId] = (state.seriesRetryTicks[drama.seriesId] ?: 0) + 1
                        }
                    },
                    onRetry = {
                        state.autoRecoveredSeries.remove(drama.seriesId)
                        state.forceDownloadSeries.remove(drama.seriesId)
                        epState.media?.takeIf { it.isLocalFile }?.uri?.path?.let { p ->
                            java.io.File(p).takeIf(java.io.File::exists)?.delete()
                        }
                        val targetVid = epState.detail?.episodes?.getOrNull(epState.episodeIndex - 1)?.vid
                            ?: drama.initialVid
                        if (targetVid.isNotBlank()) {
                            container.mediaCache.invalidateSource(targetVid, effectiveQuality)
                        }
                        container.mediaCache.clearFailedCooldown(drama.seriesId)
                        state.episodeStates[drama.seriesId] = epState.copy(media = null, loading = false, error = null)
                        state.seriesRetryTicks[drama.seriesId] = (state.seriesRetryTicks[drama.seriesId] ?: 0) + 1
                    },
                    onEnded = {
                        if (container.sleepTimer.consumeEpisodeEndTrigger()) return@HomeFeedPagerPage
                        if (!settings.autoPlayNext || !isPageActive) return@HomeFeedPagerPage
                        when (val action = resolveHomeFeedEndedAction(
                            currentEpisodeIndex = epState.episodeIndex,
                            totalEpisodes = totalEps,
                            currentPage = page,
                            feedSize = state.feedItems.size
                        )) {
                            is HomeFeedEndedAction.OpenNextEpisode -> {
                                onOpenSeriesPlayer(drama.seriesId, action.nextEpisodeIndex, 0L)
                            }
                            is HomeFeedEndedAction.AdvanceFeedPage -> {
                                scope.launch {
                                    pagerState.animateScrollToPage(
                                        action.nextPage,
                                        animationSpec = tween(180, easing = FastOutSlowInEasing)
                                    )
                                }
                            }
                            HomeFeedEndedAction.None -> Unit
                        }
                    },
                    onProgressUpdate = { pos, dur ->
                        if (overlay.qualityResumeBySeries?.first == drama.seriesId) {
                            overlay.qualityResumeBySeries = null
                        }
                        val prevPos = state.livePositions[drama.seriesId]
                        if (isPageActive && prevPos != null && pos > prevPos && (pos - prevPos) <= 5_000L) {
                            container.apiClient.consumptionTracker.recordPlaybackDelta(
                                seriesId = drama.seriesId,
                                deltaMs = pos - prevPos
                            )
                        }
                        state.livePositions[drama.seriesId] = pos
                        if (isPageActive && dur > 0L) {
                            overlay.curVideoDurationMs = dur
                        }
                        if (settings.preloadNextEpisode && dur > 0L && pos * 2L >= dur) {
                            val nextEp = epState.detail?.episodes?.firstOrNull {
                                it.index == epState.episodeIndex + 1
                            } ?: epState.detail?.episodes?.getOrNull(epState.episodeIndex)
                            if (nextEp != null && state.preloadedNextEpisodeSeries.add(drama.seriesId)) {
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
                    onQuickDowngradeQuality = {
                        val pos = state.livePositions[drama.seriesId] ?: 0L
                        overlay.qualityResumeBySeries = drama.seriesId to pos
                        container.localStore.updateSettings { it.copy(quality = QualityPreference.P480.key) }
                        val keys = state.episodeStates.keys.toList()
                        for (k in keys) {
                            state.episodeStates[k]?.let { st ->
                                state.episodeStates[k] = st.copy(media = null, loading = false, error = null)
                            }
                        }
                    },
                    onOpenSeries = { epIdx, posMs ->
                        onOpenSeriesPlayer(drama.seriesId, epIdx, posMs)
                    },
                    onDislike = {
                        val removedIdx = state.feedItems.indexOfFirst { it.seriesId == drama.seriesId }.coerceAtLeast(0)
                        val channelKey = channels[state.selectedChannelIdx].first.key
                        container.localStore.dislikeSeries(drama.seriesId, drama.recFilterInfo)
                        scope.launch { container.apiClient.submitFeedDislike(drama, channelKey = channelKey) }
                        overlay.lastDislikedSnapshot = epState
                        state.episodeStates.remove(drama.seriesId)
                        state.rawFeedItems = state.rawFeedItems.filter { it.seriesId != drama.seriesId }
                        val nextList = state.feedItems.filter { it.seriesId != drama.seriesId }
                        state.feedItems = nextList
                        if (nextList.isNotEmpty() && pagerState.currentPage >= nextList.size) {
                            scope.launch { pagerState.scrollToPage(nextList.lastIndex) }
                        }
                        overlay.lastDisliked = removedIdx to drama
                        overlay.dislikeBannerSeq++
                        if (nextList.size <= 2 && state.hasMore && !state.feedLoading) {
                            triggerLoadFeed(reset = false)
                        }
                    }
                )
            }
        }

        // Top floating channel tabs & filter / search buttons (auto-hides in fullscreen unless paused/scrubbing)
        val curTopDrama = state.feedItems.getOrNull(pagerState.currentPage)
        HomeFeedTopBar(
            container = container,
            overlay = overlay,
            visible = topBarVisible,
            curTopDrama = curTopDrama,
            channels = channels.map { it.second },
            selectedChannelIdx = state.selectedChannelIdx,
            onSelectChannel = { idx ->
                if (idx != state.selectedChannelIdx) {
                    saveHomeChannelSession(container, state, pagerState, settings, state.selectedChannelIdx)
                    state.selectedChannelIdx = idx
                }
            },
            onRefreshFeed = {
                container.feedSessionStore.invalidateChannel(state.selectedChannelIdx)
                state.episodeStates.clear()
                state.feedLoadedOnce = false
                triggerLoadFeed(reset = true, scrollToTopAfter = true)
            },
            onOpenSearch = { onOpenSearch(null) },
            onEnterPip = {
                overlay.updateFullscreen(false)
                context.enterPipMode(
                    videoWidth = overlay.curVideoW,
                    videoHeight = overlay.curVideoH,
                    isPlaying = overlay.isCurFeedPlaying,
                    canSkipPrev = pagerState.currentPage > 0,
                    canSkipNext = pagerState.currentPage + 1 < state.feedItems.size
                )
            },
            onOpenSeriesFromFullscreen = {
                if (curTopDrama != null) {
                    val d = state.episodeStates[curTopDrama.seriesId]?.detail
                    if (d != null) {
                        overlay.openEpisodeSheet(d)
                    } else {
                        val epIdx = state.episodeStates[curTopDrama.seriesId]?.episodeIndex ?: 1
                        val pos = state.livePositions[curTopDrama.seriesId] ?: 0L
                        overlay.updateFullscreen(false)
                        onOpenSeriesPlayer(curTopDrama.seriesId, epIdx, pos)
                    }
                }
            },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .onSizeChanged { overlay.topBarHeightPx = it.height }
                .fillMaxWidth()
                .then(
                    if (overlay.isFullscreen) Modifier.displayCutoutPadding() else Modifier.statusBarsPadding()
                )
                .padding(horizontal = 14.dp, vertical = 8.dp)
        )

        val atFeedTail = state.feedItems.isNotEmpty() && pagerState.currentPage >= state.feedItems.lastIndex
        val tailBannerVisible = atFeedTail &&
            overlay.lastDisliked == null &&
            !overlay.showSleepEndedHint &&
            !overlay.isFullscreen &&
            !overlay.cleanMode &&
            !inPip &&
            !state.feedLoading &&
            (state.feedError != null || state.feedExhausted)
        HomeFeedStatusBanners(
            overlay = overlay,
            inPip = inPip,
            sessionExpired = sessionExpired,
            tailBannerVisible = tailBannerVisible,
            feedLoading = state.feedLoading,
            feedExhausted = state.feedExhausted,
            feedError = state.feedError,
            onUndoDislike = { origIdx, removed ->
                container.localStore.undislikeSeries(removed.seriesId, removed.recFilterInfo)
                container.apiClient.undoFeedDislikeLocal(removed.seriesId)
                overlay.lastDislikedSnapshot?.let { snap ->
                    state.episodeStates[removed.seriesId] = snap
                }
                overlay.lastDislikedSnapshot = null
                if (state.rawFeedItems.none { it.seriesId == removed.seriesId }) {
                    val rMutable = state.rawFeedItems.toMutableList()
                    rMutable.add(origIdx.coerceIn(0, rMutable.size), removed)
                    state.rawFeedItems = rMutable
                }
                if (state.feedItems.none { it.seriesId == removed.seriesId }) {
                    val mutable = state.feedItems.toMutableList()
                    val insertAt = origIdx.coerceIn(0, mutable.size)
                    mutable.add(insertAt, removed)
                    state.feedItems = mutable
                    scope.launch { pagerState.scrollToPage(insertAt) }
                }
                overlay.lastDisliked = null
            },
            onDislikeTag = { tag ->
                container.localStore.dislikeTag(tag)
                val latestPrefs = container.localStore.feedPreferences.value
                state.feedItems = filterHomeFeedList(
                    list = state.feedItems,
                    qualityFilter = settings.feedQualityFilter,
                    excludedIds = state.sessionExcludedIds,
                    feedPrefs = latestPrefs
                )
                overlay.lastDisliked = null
            },
            onTailBannerClick = {
                if (state.feedExhausted) {
                    state.episodeStates.clear()
                    triggerLoadFeed(reset = true, scrollToTopAfter = true)
                } else if (state.feedError != null) {
                    state.feedConsecutiveFailures = 0
                    state.feedNextRetryAtMs = 0L
                    triggerLoadFeed(reset = false)
                }
            }
        )
    }

    HomeFeedModalSheets(
        container = container,
        overlay = overlay,
        episodeStates = state.episodeStates,
        livePositions = state.livePositions,
        curDramaForSheet = state.feedItems.getOrNull(pagerState.currentPage),
        canSkipPrevFeed = pagerState.currentPage > 0,
        canSkipNextFeed = pagerState.currentPage + 1 < state.feedItems.size,
        onOpenSeriesPlayer = { sid, epIdx, posMs -> onOpenSeriesPlayer(sid, epIdx, posMs) },
        onOpenSearch = onOpenSearch
    )
}

@Composable
private fun HomeFeedSessionEffects(
    container: AppContainer,
    state: HomeFeedRuntimeState,
    overlay: HomeFeedOverlayState,
    pagerState: PagerState,
    channels: List<Pair<CatalogCategory, String>>,
    settings: UserSettings,
    feedPrefs: FeedPreferences,
    favorites: List<FavoriteEntry>,
    history: List<WatchHistoryEntry>,
    currentAuthUserId: String?,
    isRouteVisible: Boolean,
    refreshTrigger: Int,
    networkStatus: NetworkStatus,
    sleepState: SleepTimerState,
    onFullscreenChange: (Boolean) -> Unit,
    onLoadFeed: (reset: Boolean, replaceTailAfterCurrent: Boolean, scrollToTopAfter: Boolean) -> Unit
) {
    LaunchedEffect(sleepState.triggerCount) {
        if (sleepState.triggerCount > state.initialSleepTrigger) {
            overlay.showSleepEndedHint = true
            delay(3_000L)
            overlay.showSleepEndedHint = false
        }
    }

    LaunchedEffect(
        state.selectedChannelIdx,
        state.feedItems,
        pagerState.currentPage,
        state.hasMore,
        state.feedLoadedOnce,
        state.episodeStates.size
    ) {
        saveHomeChannelSession(container, state, pagerState, settings, state.selectedChannelIdx)
    }

    DisposableEffect(state.busOwnerId) {
        onDispose {
            saveHomeChannelSession(container, state, pagerState, settings, state.selectedChannelIdx)
            container.mediaCache.setActiveForegroundSeries(null)
            container.mediaCache.setForegroundPlaybackReady(true)
            container.playbackControlBus.clearIfOwner(state.busOwnerId)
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

    LaunchedEffect(state.selectedChannelIdx, currentAuthUserId) {
        val prevAuthUserId = container.feedSessionStore.lastAuthUserId
        if (!state.handledInitialBoot) {
            state.handledInitialBoot = true
            container.feedSessionStore.selectedChannelIdx = state.selectedChannelIdx
            container.feedSessionStore.lastAuthUserId = currentAuthUserId
            if (state.initialBoot.fromSession && state.feedItems.isNotEmpty()) {
                if (state.initialBoot.needsSoftRefresh || !state.initialBoot.feedLoadedOnce) {
                    onLoadFeed(false, true, false)
                }
            } else if (state.selectedChannelIdx == 0 && state.feedItems.isNotEmpty()) {
                onLoadFeed(false, true, false)
            } else {
                onLoadFeed(true, false, false)
            }
        } else if (prevAuthUserId != currentAuthUserId) {
            container.feedSessionStore.invalidateAll()
            container.feedSessionStore.lastAuthUserId = currentAuthUserId
            state.rawFeedItems = emptyList()
            state.feedItems = emptyList()
            state.episodeStates.clear()
            state.feedLoadedOnce = false
            if (currentAuthUserId != null) {
                container.accountManager.awaitPendingCloudSync(timeoutMs = 2_000L)
            }
            onLoadFeed(true, false, false)
        } else {
            container.feedSessionStore.selectedChannelIdx = state.selectedChannelIdx
            val cached = container.feedSessionStore.sessionFor(state.selectedChannelIdx)
            val blockedIds = feedPrefs.dislikedSeriesIds.toHashSet()
            val blockedTags = feedPrefs.dislikedTags.asSequence()
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .toHashSet()
            val histAndFav = buildSet {
                for (h in history) add(h.seriesId)
                for (f in favorites) add(f.seriesId)
            }
            val latestSeenIds = container.localStore.activeSeenIds()
            val restoredFiltered = cached?.feedItems?.filterIndexed { idx, item ->
                val allowCurrentWatched = idx == cached.currentPage
                val tagOk = blockedTags.isEmpty() || !HomeFeedPolicy.matchesAnyDislikedTag(item, blockedTags)
                val qualityOk = HomeFeedPolicy.matchesQualityFilter(item.quality, settings.feedQualityFilter)
                item.seriesId !in blockedIds &&
                    (allowCurrentWatched || (item.seriesId !in histAndFav && item.seriesId !in latestSeenIds)) &&
                    tagOk &&
                    qualityOk
            }.orEmpty()
            if (cached != null && restoredFiltered.isNotEmpty()) {
                state.feedLoadJob?.cancel()
                state.feedLoadSeq++
                state.feedLoading = false
                state.feedError = null
                state.feedExhausted = false
                state.feedGeneration++
                state.episodeStates.clear()
                for ((sid, slot) in cached.episodeSlots) {
                    slot.fallbackDetail?.let { container.apiClient.warmDetailCache(it) }
                    val validMedia = slot.media?.let { m ->
                        if (m.isLocalFile) {
                            val exists = m.uri.path?.let { java.io.File(it).exists() } ?: true
                            if (exists) m else null
                        } else m
                    }
                    if (validMedia != null || slot.fallbackDetail != null) {
                        state.episodeStates[sid] = FeedEpisodeState(
                            detail = slot.fallbackDetail,
                            episodeIndex = slot.episodeIndex ?: 1,
                            media = validMedia,
                            loading = false,
                            error = null
                        )
                    }
                }
                val restoredIds = restoredFiltered.mapTo(HashSet()) { it.seriesId }
                val baseExcluded = cached.sessionExcludedIds + HomeFeedPolicy.buildFeedExclusionSet(
                    dislikedSeriesIds = blockedIds,
                    favoriteIds = favorites.map { it.seriesId },
                    historyIds = history.map { it.seriesId },
                    recentSeenIds = latestSeenIds
                )
                state.sessionExcludedIds = baseExcluded - restoredIds
                state.rawFeedItems = cached.feedItems
                state.feedItems = restoredFiltered
                state.currentPageNum = cached.currentFeedApiPage
                state.hasMore = cached.hasMoreFeed
                state.feedLoadedOnce = cached.feedLoadedOnce
                pagerState.scrollToPage(cached.currentPage.coerceIn(0, restoredFiltered.lastIndex))
                if (shouldSoftRefreshFeedSession(cached) || !cached.feedLoadedOnce) {
                    onLoadFeed(false, true, false)
                }
            } else {
                state.rawFeedItems = emptyList()
                state.feedItems = emptyList()
                state.episodeStates.clear()
                state.feedLoadedOnce = false
                onLoadFeed(true, false, false)
            }
        }
    }

    LaunchedEffect(settings.feedQualityFilter, feedPrefs) {
        if (state.rawFeedItems.isNotEmpty()) {
            val nextFiltered = filterHomeFeedList(
                list = state.rawFeedItems,
                qualityFilter = settings.feedQualityFilter,
                excludedIds = state.sessionExcludedIds,
                feedPrefs = feedPrefs
            )
            state.feedItems = nextFiltered
            if (nextFiltered.size < 2 && state.hasMore && !state.feedLoading) {
                onLoadFeed(false, false, false)
            }
        }
    }

    LaunchedEffect(refreshTrigger) {
        if (refreshTrigger > 0) {
            container.feedSessionStore.invalidateChannel(state.selectedChannelIdx)
            state.episodeStates.clear()
            state.feedLoadedOnce = false
            onLoadFeed(true, false, true)
        }
    }

    LaunchedEffect(networkStatus.isConnected) {
        if (networkStatus.isConnected && state.feedError != null) {
            state.feedConsecutiveFailures = 0
            state.feedNextRetryAtMs = 0L
        }
    }

    LaunchedEffect(
        pagerState.currentPage,
        state.feedItems.size,
        state.hasMore,
        state.feedLoading,
        isRouteVisible,
        networkStatus.isConnected,
        networkStatus.isWifi,
        settings.preloadNextEpisode,
        settings.wifiOnlyPreload,
        state.feedConsecutiveFailures,
        state.feedNextRetryAtMs,
        state.feedExhausted
    ) {
        if (!isRouteVisible || state.feedItems.isEmpty() || !state.hasMore || state.feedLoading || !networkStatus.isConnected || state.feedExhausted) {
            return@LaunchedEffect
        }
        val remaining = (state.feedItems.size - 1 - pagerState.currentPage).coerceAtLeast(0)
        val lowWaterMark = computeFeedLowWaterMark(
            isWifi = networkStatus.isWifi,
            wifiOnlyPreload = settings.wifiOnlyPreload,
            preloadEnabled = settings.preloadNextEpisode
        )
        if (remaining >= lowWaterMark) return@LaunchedEffect
        if (state.feedConsecutiveFailures >= 3 && remaining > 1) return@LaunchedEffect
        val waitMs = state.feedNextRetryAtMs - System.currentTimeMillis()
        if (waitMs > 0L) {
            delay(waitMs)
        }
        if (!state.feedLoading && isRouteVisible && networkStatus.isConnected && state.hasMore && !state.feedExhausted) {
            onLoadFeed(false, false, false)
        }
    }
}

@Composable
private fun HomeFeedPlaybackEffects(
    container: AppContainer,
    state: HomeFeedRuntimeState,
    overlay: HomeFeedOverlayState,
    pagerState: PagerState,
    channels: List<Pair<CatalogCategory, String>>,
    settings: UserSettings,
    history: List<WatchHistoryEntry>,
    effectiveQuality: QualityPreference,
    isRouteVisible: Boolean,
    inPip: Boolean
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val networkStatus by container.networkMonitor.status.collectAsState()

    val curFeedItem = state.feedItems.getOrNull(pagerState.currentPage)
    val curFeedState = curFeedItem?.let { state.episodeStates[it.seriesId] }
    val curFeedPlayableReady = curFeedState?.media != null && curFeedState.error == null
    val curFeedLivePosMs = curFeedItem?.let { state.livePositions[it.seriesId] } ?: 0L

    LaunchedEffect(
        isRouteVisible,
        inPip,
        settings.backgroundAudioPlay,
        curFeedItem?.seriesId,
        curFeedItem?.cover,
        curFeedState?.detail?.title,
        curFeedState?.episodeIndex,
        curFeedLivePosMs,
        overlay.curVideoDurationMs,
        settings.playbackSpeed,
        overlay.isCurFeedPlaying,
        pagerState.currentPage,
        state.feedItems.size,
        overlay.curVideoW,
        overlay.curVideoH
    ) {
        val shouldPublish = curFeedItem != null &&
            (isRouteVisible || inPip || (settings.backgroundAudioPlay && overlay.isCurFeedPlaying))
        if (shouldPublish) {
            val totalEps = curFeedState?.detail?.episodes?.size ?: curFeedItem!!.episodeCount
            container.playbackControlBus.updateMeta(
                ActivePlaybackMeta(
                    ownerId = state.busOwnerId,
                    seriesId = curFeedItem.seriesId,
                    title = curFeedState?.detail?.title?.ifBlank { curFeedItem.title } ?: curFeedItem.title,
                    coverUrl = curFeedState?.detail?.cover?.ifBlank { curFeedItem.cover } ?: curFeedItem.cover,
                    episodeIndex = curFeedState?.episodeIndex ?: curFeedItem.initialEpisodeIndex,
                    totalEpisodes = totalEps,
                    positionMs = curFeedLivePosMs,
                    durationMs = overlay.curVideoDurationMs,
                    playbackSpeed = settings.playbackSpeed,
                    isPlaying = overlay.isCurFeedPlaying,
                    canSkipPrev = pagerState.currentPage > 0,
                    canSkipNext = pagerState.currentPage + 1 < state.feedItems.size,
                    videoWidth = overlay.curVideoW,
                    videoHeight = overlay.curVideoH,
                    active = true
                )
            )
        } else {
            container.playbackControlBus.clearIfOwner(state.busOwnerId)
        }
    }

    LaunchedEffect(state.busOwnerId) {
        container.playbackControlBus.commands.collect { cmd ->
            if (container.playbackControlBus.meta.value.ownerId != state.busOwnerId) return@collect
            when (cmd) {
                PlaybackRemoteCommand.NEXT_EPISODE -> {
                    val nextPage = pagerState.currentPage + 1
                    if (nextPage < state.feedItems.size) {
                        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            pagerState.animateScrollToPage(
                                nextPage,
                                animationSpec = tween(180, easing = FastOutSlowInEasing)
                            )
                        } else {
                            pagerState.scrollToPage(nextPage)
                        }
                    }
                }
                PlaybackRemoteCommand.PREVIOUS_EPISODE -> {
                    val prevPage = pagerState.currentPage - 1
                    if (prevPage >= 0) {
                        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            pagerState.animateScrollToPage(
                                prevPage,
                                animationSpec = tween(180, easing = FastOutSlowInEasing)
                            )
                        } else {
                            pagerState.scrollToPage(prevPage)
                        }
                    }
                }
                else -> {
                    state.remoteCommandTrigger = (++state.remoteCmdSeq) to cmd
                }
            }
        }
    }

    LaunchedEffect(pagerState.currentPage, state.feedItems, isRouteVisible) {
        if (!isRouteVisible || state.feedItems.isEmpty()) return@LaunchedEffect
        val loader = context.imageLoader
        val start = pagerState.currentPage + 1
        val end = minOf(pagerState.currentPage + 4, state.feedItems.lastIndex)
        for (idx in start..end) {
            val cover = state.feedItems[idx].cover
            if (cover.isNotBlank()) {
                loader.enqueue(ImageRequest.Builder(context).data(cover).build())
            }
        }
    }

    val latestRouteVisible by rememberUpdatedState(isRouteVisible)
    LaunchedEffect(curFeedItem?.seriesId, curFeedPlayableReady, isRouteVisible, state.selectedChannelIdx) {
        if (!isRouteVisible || !curFeedPlayableReady) return@LaunchedEffect
        val cur = curFeedItem ?: return@LaunchedEffect
        val channelKey = channels[state.selectedChannelIdx].first.key
        delay(1500L)
        container.localStore.markFeedSeen(
            seriesId = cur.seriesId,
            recFilterInfo = cur.recFilterInfo,
            feedEntryId = cur.feedEntryId,
            tier = SeenFeedStore.TIER_WATCHED
        )
        container.apiClient.recordFeedExposure(channelKey, cur.feedEntryId, cur.seriesId)
    }
    DisposableEffect(curFeedItem?.seriesId, state.selectedChannelIdx) {
        val item = curFeedItem ?: return@DisposableEffect onDispose {}
        val channelKey = channels[state.selectedChannelIdx].first.key
        val enteredAtMs = System.currentTimeMillis()
        onDispose {
            val stillCurrent = state.feedItems.getOrNull(pagerState.currentPage)?.seriesId == item.seriesId
            val dweltMs = System.currentTimeMillis() - enteredAtMs
            if (latestRouteVisible && !stillCurrent && dweltMs in 80L..1_500L && state.episodeStates[item.seriesId]?.error == null) {
                container.localStore.markFeedSeen(
                    seriesId = item.seriesId,
                    recFilterInfo = item.recFilterInfo,
                    feedEntryId = item.feedEntryId,
                    tier = SeenFeedStore.TIER_FLASH
                )
                container.apiClient.recordFeedExposure(channelKey, item.feedEntryId, item.seriesId)
            }
        }
    }

    val curPageSeriesId = state.feedItems.getOrNull(pagerState.currentPage)?.seriesId
    val curPageRetryTick = curPageSeriesId?.let { state.seriesRetryTicks[it] } ?: 0
    val nextPageSeriesId = state.feedItems.getOrNull(pagerState.currentPage + 1)?.seriesId

    LaunchedEffect(curPageSeriesId, isRouteVisible) {
        overlay.isCurFeedUserPaused = false
        overlay.isCurFeedPlaying = false
        state.curBufferedAheadMs = 0L
        state.curBufferedToEnd = false
        container.mediaCache.setActiveForegroundSeries(if (isRouteVisible) curPageSeriesId else null)
    }

    LaunchedEffect(
        isRouteVisible,
        curPageSeriesId,
        overlay.isCurFeedPlaying,
        overlay.isCurFeedUserPaused,
        curFeedState?.loading,
        curFeedState?.media?.isLocalFile,
        curFeedState?.error,
        state.curBufferedAheadMs,
        state.curBufferedToEnd
    ) {
        val foregroundReady = !isRouteVisible ||
            curPageSeriesId == null ||
            curFeedState?.media?.isLocalFile == true ||
            isForegroundSafeToPreload(
                isLoading = curFeedState?.loading == true,
                hasError = curFeedState?.error != null,
                isUserPaused = overlay.isCurFeedUserPaused,
                isLocalFile = curFeedState?.media?.isLocalFile == true,
                firstFrameRendered = overlay.isCurFeedPlaying,
                bufferedAheadMs = state.curBufferedAheadMs,
                isBufferedToEnd = state.curBufferedToEnd
            )
        container.mediaCache.setForegroundPlaybackReady(foregroundReady)
    }

    LaunchedEffect(
        state.selectedChannelIdx,
        pagerState.currentPage,
        state.feedItems,
        settings.preloadNextEpisode,
        settings.wifiOnlyPreload,
        settings.quality,
        settings.cellularAutoLowQuality,
        networkStatus.isWifi
    ) {
        if (state.feedItems.isEmpty()) {
            container.mediaCache.pauseRollingFeedPrecache()
        } else {
            val upcomingCandidates = state.feedItems.drop((pagerState.currentPage + 1).coerceAtMost(state.feedItems.size))
            container.mediaCache.scheduleRollingFeedPrecache(
                channelKey = channels[state.selectedChannelIdx].first.key,
                candidates = upcomingCandidates,
                settings = settings,
                localStore = container.localStore,
                excludedIds = state.sessionExcludedIds,
                persistWarmStore = (state.selectedChannelIdx == 0),
                enabled = true,
                onImmediateNextReady = { readySeriesId, readyMedia, readyDetail, readyEpIdx ->
                    scope.launch {
                        val immediateNext = state.feedItems.getOrNull(pagerState.currentPage + 1)
                        if (immediateNext?.seriesId == readySeriesId) {
                            val prev = state.episodeStates[readySeriesId]
                            if (prev?.media == null) {
                                state.episodeStates[readySeriesId] = FeedEpisodeState(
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

    LaunchedEffect(curPageSeriesId, effectiveQuality, curPageRetryTick, state.feedGeneration) {
        val targetSid = curPageSeriesId ?: return@LaunchedEffect
        val curItem = state.feedItems.firstOrNull { it.seriesId == targetSid }
            ?: state.feedItems.getOrNull(pagerState.currentPage)
            ?: return@LaunchedEffect
        if (state.episodeStates.size > 40) {
            val keepStart = (pagerState.currentPage - 15).coerceAtLeast(0)
            val keepEnd = (pagerState.currentPage + 15).coerceAtMost(state.feedItems.lastIndex)
            val keepIds = (keepStart..keepEnd).mapTo(HashSet()) { state.feedItems[it].seriesId }
            val toRemove = state.episodeStates.keys.filter { it !in keepIds }
            toRemove.forEach { state.episodeStates.remove(it) }
        }
        val existing = state.episodeStates[curItem.seriesId]
        val bypassForRetry = shouldBypassCacheForRetry(curItem.seriesId, curPageRetryTick, state.consumedRetryBypassTicks)
        if (bypassForRetry) {
            state.consumedRetryBypassTicks[curItem.seriesId] = curPageRetryTick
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
                state.episodeStates[curItem.seriesId] = FeedEpisodeState(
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
                            state.episodeStates[curItem.seriesId]?.let { cur ->
                                state.episodeStates[curItem.seriesId] = cur.copy(detail = d, episodeIndex = epIdx)
                            }
                        }
                    }
                }
            } else {
                var markedLoading = true
                state.episodeStates[curItem.seriesId] = (existing ?: FeedEpisodeState(episodeIndex = curItem.initialEpisodeIndex))
                    .copy(loading = true, error = null)
                try {
                    if (lastHist == null && knownVid.isNotEmpty() && cachedDetail == null) {
                        scope.launch {
                            runCatching {
                                val d = container.apiClient.fetchSeriesDetail(curItem.seriesId, anonymous = true)
                                val resolvedEpIdx = d.episodes.firstOrNull { it.vid == knownVid }?.index
                                    ?: curItem.initialEpisodeIndex.coerceIn(1, d.episodes.size.coerceAtLeast(1))
                                state.episodeStates[curItem.seriesId]?.let { cur ->
                                    state.episodeStates[curItem.seriesId] = cur.copy(detail = d, episodeIndex = resolvedEpIdx)
                                }
                            }
                        }
                        val media = container.mediaCache.resolvePlayableSource(
                            vid = knownVid,
                            quality = effectiveQuality,
                            seriesId = curItem.seriesId,
                            bypassCooldown = bypassForRetry,
                            forceFullDownload = state.forceDownloadSeries[curItem.seriesId] == true
                        )
                        markedLoading = false
                        val latestState = state.episodeStates[curItem.seriesId]
                        val curDetail = latestState?.detail
                        val resolvedEpIdx = curDetail?.episodes?.firstOrNull { it.vid == knownVid }?.index
                            ?: latestState?.episodeIndex
                            ?: curItem.initialEpisodeIndex
                        state.episodeStates[curItem.seriesId] = FeedEpisodeState(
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
                            bypassCooldown = bypassForRetry,
                            forceFullDownload = state.forceDownloadSeries[curItem.seriesId] == true
                        )
                        markedLoading = false
                        state.episodeStates[curItem.seriesId] = FeedEpisodeState(
                            detail = detail,
                            episodeIndex = epIdx,
                            media = media,
                            loading = false,
                            error = null
                        )
                    }
                } catch (ce: CancellationException) {
                    if (markedLoading) {
                        state.episodeStates[curItem.seriesId]?.let { cur ->
                            if (cur.loading && cur.media == null) {
                                state.episodeStates[curItem.seriesId] = cur.copy(loading = false)
                            }
                        }
                    }
                    throw ce
                } catch (e: Exception) {
                    markedLoading = false
                    state.episodeStates[curItem.seriesId] = (
                        state.episodeStates[curItem.seriesId] ?: FeedEpisodeState(episodeIndex = curItem.initialEpisodeIndex)
                        ).copy(loading = false, error = friendlyErrorMessage(e, "片源准备失败，请点击重试"))
                }
            }
        }
    }

    LaunchedEffect(nextPageSeriesId, effectiveQuality, state.feedGeneration) {
        val nextSid = nextPageSeriesId ?: return@LaunchedEffect
        val nextItem = state.feedItems.firstOrNull { it.seriesId == nextSid } ?: return@LaunchedEffect
        if (state.episodeStates.containsKey(nextItem.seriesId)) return@LaunchedEffect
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
                state.episodeStates[nextItem.seriesId] = FeedEpisodeState(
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

    LaunchedEffect(overlay.showDetailSheetFor?.seriesId, overlay.showEpisodeSheetFor?.seriesId, overlay.detailSheetOpenSeq) {
        val target = overlay.showDetailSheetFor ?: overlay.showEpisodeSheetFor?.let { epDet ->
            state.rawFeedItems.firstOrNull { it.seriesId == epDet.seriesId }
                ?: DramaSummary(
                    seriesId = epDet.seriesId,
                    title = epDet.title,
                    cover = epDet.cover,
                    episodeCount = epDet.episodes.size,
                    description = epDet.description
                )
        } ?: return@LaunchedEffect
        val existingDetail = state.episodeStates[target.seriesId]?.detail ?: container.apiClient.peekSeriesDetail(target.seriesId)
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
                val curState = state.episodeStates[target.seriesId]
                val resolvedEpIdx = if (target.initialVid.isNotEmpty()) {
                    fetched.episodes.firstOrNull { it.vid == target.initialVid }?.index
                        ?: curState?.episodeIndex
                        ?: target.initialEpisodeIndex
                } else {
                    curState?.episodeIndex ?: target.initialEpisodeIndex
                }
                state.episodeStates[target.seriesId] = (curState ?: FeedEpisodeState()).copy(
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
}

@Composable
private fun HomeFeedPagerPage(
    container: AppContainer,
    overlay: HomeFeedOverlayState,
    drama: DramaSummary,
    epState: FeedEpisodeState,
    isPageActive: Boolean,
    isFav: Boolean,
    inPip: Boolean,
    topBarVisible: Boolean,
    settings: UserSettings,
    effectiveQuality: QualityPreference,
    sleepState: SleepTimerState,
    resumePos: Long,
    remoteCommandTrigger: Pair<Int, PlaybackRemoteCommand>?,
    canAutoRecover: Boolean,
    livePositionMs: Long?,
    onBufferedAheadUpdate: ((Long) -> Unit)? = null,
    onBufferedToEndChange: ((Boolean) -> Unit)? = null,
    onSwipePrevDrama: (() -> Unit)? = null,
    onSwipeNextDrama: (() -> Unit)? = null,
    onAutoRecover: () -> Unit,
    onRetry: () -> Unit,
    onEnded: () -> Unit,
    onProgressUpdate: (Long, Long) -> Unit,
    onQuickDowngradeQuality: () -> Unit,
    onOpenSeries: (Int, Long) -> Unit,
    onDislike: () -> Unit
) {
    val density = LocalDensity.current
    val totalEps = epState.detail?.episodes?.size ?: drama.episodeCount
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
            onBufferedAheadUpdate = onBufferedAheadUpdate,
            onBufferedToEndChange = onBufferedToEndChange,
            enableFullscreenEpisodeSwipe = true,
            onSwipePrevEpisode = onSwipePrevDrama,
            onSwipeNextEpisode = onSwipeNextDrama,
            swipePrevLabel = "上一部",
            swipeNextLabel = "下一部",
            swipeFirstLabel = "已是第一部",
            swipeLastLabel = "已是最后一部",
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
            canAutoRecover = canAutoRecover,
            onAutoRecover = onAutoRecover,
            onRetry = onRetry,
            onEnded = onEnded,
            onProgressUpdate = onProgressUpdate,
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
            anySheetOpen = overlay.showSpeedSheet || overlay.showEpisodeSheetFor != null ||
                overlay.showDetailSheetFor != null || overlay.showQualitySheetFor != null,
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
            remoteCommandTrigger = remoteCommandTrigger,
            onUserPausedChange = { paused ->
                if (isPageActive) overlay.isCurFeedUserPaused = paused
            },
            canDowngradeQuality = effectiveQuality != QualityPreference.P480 && effectiveQuality != QualityPreference.P360,
            onQuickDowngradeQuality = onQuickDowngradeQuality,
            sleepVolumeMultiplier = sleepState.volumeMultiplier,
            skipEndingSec = settings.skipEndingSec,
            showAutoCleanProgressLine = settings.showAutoCleanProgressLine,
            screenWakeController = container.screenWakeController,
            showSeekBar = !overlay.cleanMode,
            showFullscreenHint = !overlay.cleanMode
        )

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
                            onOpenSeries(epState.episodeIndex, livePositionMs ?: resumePos)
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
                    onClick = onDislike
                )
                FeedActionIcon(
                    icon = Icons.Default.VisibilityOff,
                    label = "清屏",
                    onClick = { overlay.cleanMode = true }
                )
            }
        }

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
                        seriesId = drama.seriesId,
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
                            onOpenSeries(epState.episodeIndex, livePositionMs ?: resumePos)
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
        recentSeenIds = container.localStore.activeSeenIds()
    )
    if (container.feedSessionStore.sessionFor(selectedChannelIdx) != null &&
        container.feedSessionStore.lastAuthUserId != currentAuthUserId
    ) {
        container.feedSessionStore.invalidateAll()
    }
    container.feedSessionStore.lastAuthUserId = currentAuthUserId

    val lowerBlockedTags = blockedTags.asSequence()
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .toHashSet()
    val latestSeenForRestore = container.localStore.activeSeenIds()
    fun passesUserFilters(summary: DramaSummary, checkHistFav: Boolean): Boolean {
        if (summary.seriesId in blockedIds) return false
        if (checkHistFav && (summary.seriesId in histAndFavIds || summary.seriesId in latestSeenForRestore)) return false
        val tagOk = lowerBlockedTags.isEmpty() || !HomeFeedPolicy.matchesAnyDislikedTag(summary, lowerBlockedTags)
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
    var curVideoDurationMs by mutableLongStateOf(0L)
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
    var lastDislikedSnapshot by mutableStateOf<FeedEpisodeState?>(null)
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (sleepState.mode != SleepTimerMode.OFF) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(CoralRed.copy(alpha = 0.28f))
                                .clickable { overlay.showSpeedSheet = true }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = SleepTimerManager.formatRemaining(sleepState),
                                color = Color(0xFFFFD0D8),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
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
                    FullscreenBatteryTimeBadge(enabled = true)
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState())
                        .padding(end = 6.dp)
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
                                fontSize = if (active) 15.5.sp else 14.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false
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
                    Text(
                        text = filterLabel,
                        color = filterText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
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
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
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
    canSkipPrevFeed: Boolean,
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
                        seriesId = target.seriesId,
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
            onJumpToEpisode = { chosenEp ->
                onOpenSeriesPlayer(target.seriesId, chosenEp, 0L)
            },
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
            skipEndingSec = settings.skipEndingSec,
            onToggleSkipEnding = { sec -> container.localStore.updateSettings { it.copy(skipEndingSec = sec) } },
            onEnterPip = {
                overlay.updateFullscreen(false)
                context.enterPipMode(
                    videoWidth = overlay.curVideoW,
                    videoHeight = overlay.curVideoH,
                    isPlaying = overlay.isCurFeedPlaying,
                    canSkipPrev = canSkipPrevFeed,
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
