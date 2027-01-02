// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import io.github.hongguo.mobile.AppContainer
import io.github.hongguo.mobile.core.DramaDetail
import io.github.hongguo.mobile.core.DramaSummary
import io.github.hongguo.mobile.core.QualityPreference
import io.github.hongguo.mobile.core.RelatedDramaBundle
import io.github.hongguo.mobile.core.ResumePlaybackState
import io.github.hongguo.mobile.core.SeriesSeasonMatcher
import io.github.hongguo.mobile.core.SeenFeedStore
import io.github.hongguo.mobile.core.WatchHistoryEntry
import io.github.hongguo.mobile.core.friendlyErrorMessage
import io.github.hongguo.mobile.core.isHistoryCompleted
import io.github.hongguo.mobile.core.isSeriesCompleted
import io.github.hongguo.mobile.core.resolveSeriesEndSuggestion
import io.github.hongguo.mobile.core.shouldRecordWatchHistory
import io.github.hongguo.mobile.player.ActivePlaybackMeta
import io.github.hongguo.mobile.player.PlaybackRemoteCommand
import io.github.hongguo.mobile.player.ResolvedMediaSource
import io.github.hongguo.mobile.player.SleepTimerManager
import io.github.hongguo.mobile.player.SleepTimerMode
import io.github.hongguo.mobile.player.SleepTimerState
import io.github.hongguo.mobile.player.isForegroundSafeToPreload
import io.github.hongguo.mobile.ui.components.DramaDetailSheet
import io.github.hongguo.mobile.ui.components.DramaQualitySheet
import io.github.hongguo.mobile.ui.components.EpisodePickerSheet
import io.github.hongguo.mobile.ui.components.FullscreenBatteryTimeBadge
import io.github.hongguo.mobile.ui.components.LandscapeFullscreenEffect
import io.github.hongguo.mobile.ui.components.SpeedQualitySheet
import io.github.hongguo.mobile.ui.components.VerticalDramaPlayer
import io.github.hongguo.mobile.ui.components.enterPipMode
import io.github.hongguo.mobile.ui.theme.CoralRed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class EpisodeLoadState(
    val media: ResolvedMediaSource? = null,
    val loading: Boolean = false,
    val error: String? = null
)

internal fun shouldHoldFullSeriesControlsVisible(
    autoCleanEnabled: Boolean,
    isUserPaused: Boolean,
    anySheetOpen: Boolean,
    isFullscreen: Boolean,
    hasLoadError: Boolean
): Boolean {
    return !autoCleanEnabled || isUserPaused || anySheetOpen || isFullscreen || hasLoadError
}

@Composable
fun DramaSeriesPlayerScreen(
    container: AppContainer,
    seriesId: String,
    initialEpisodeIndex: Int,
    initialPositionMs: Long,
    autoResumed: Boolean = false,
    autoRestarted: Boolean = false,
    onBack: () -> Unit,
    onSwitchSeries: (seriesId: String) -> Unit = {},
    onSearchAll: (keyword: String) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val settings by container.localStore.settings.collectAsState()
    val favorites by container.localStore.favorites.collectAsState()
    val history by container.localStore.history.collectAsState()
    val inPip by container.isInPipMode.collectAsState()
    val networkStatus by container.networkMonitor.status.collectAsState()
    val sleepState by container.sleepTimer.state.collectAsState()

    var detail by remember(seriesId) { mutableStateOf<DramaDetail?>(container.apiClient.peekSeriesDetail(seriesId)) }
    var detailLoading by remember(seriesId) { mutableStateOf(detail == null) }
    var detailError by remember { mutableStateOf<String?>(null) }
    var detailRetryTick by remember { mutableIntStateOf(0) }

    val qualityPref = remember(settings.quality) {
        QualityPreference.entries.firstOrNull { it.key == settings.quality } ?: QualityPreference.AUTO
    }
    val effectiveQuality = remember(settings.quality, settings.cellularAutoLowQuality, networkStatus.isWifi) {
        container.mediaCache.effectiveQuality(settings, networkStatus.isWifi)
    }

    LaunchedEffect(seriesId, detailRetryTick) {
        if (detail == null || detailRetryTick > 0) {
            detailLoading = true
            detailError = null
            try {
                detail = container.apiClient.fetchSeriesDetail(seriesId, forceRefresh = detailRetryTick > 0)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                detailError = friendlyErrorMessage(e, "剧集信息加载失败，请重试")
            } finally {
                detailLoading = false
            }
        }
    }

    val loadedDetail = detail
    if (loadedDetail == null || loadedDetail.episodes.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .padding(12.dp)
                    .size(40.dp)
                    .background(Color.White.copy(alpha = 0.12f), CircleShape)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = Color.White)
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (detailLoading) {
                    CircularProgressIndicator(color = CoralRed)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        Text(
                            text = detailError ?: if (loadedDetail != null) "暂无可播分集" else "加载失败",
                            color = Color.White,
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { detailRetryTick++ },
                            colors = ButtonDefaults.buttonColors(containerColor = CoralRed)
                        ) { Text("重试") }
                    }
                }
            }
        }
        return
    }

    val startPage = (initialEpisodeIndex - 1).coerceIn(0, (loadedDetail.episodes.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(initialPage = startPage, pageCount = { loadedDetail.episodes.size })
    val episodeStates = remember(loadedDetail.seriesId) { mutableStateMapOf<String, EpisodeLoadState>() }
    val autoRecoveredVids = remember(loadedDetail.seriesId) { mutableStateMapOf<String, Int>() }
    val forceDownloadVids = remember(loadedDetail.seriesId) { mutableStateMapOf<String, Boolean>() }
    val episodeRetryTicks = remember(loadedDetail.seriesId) { mutableStateMapOf<String, Int>() }
    val consumedRetryBypassTicks = remember(loadedDetail.seriesId) { mutableMapOf<String, Int>() }
    val livePositions = remember(loadedDetail.seriesId) { mutableStateMapOf<Int, Long>() }
    var qualityResumePos by remember(loadedDetail.seriesId) { mutableStateOf<Pair<Int, Long>?>(null) }
    var replayTrigger by remember(loadedDetail.seriesId) { mutableIntStateOf(0) }
    var showSeriesEndedCard by remember(loadedDetail.seriesId) { mutableStateOf(false) }
    var showAutoResumeBanner by remember(loadedDetail.seriesId, autoResumed) { mutableStateOf(autoResumed) }
    var showAutoRestartBanner by remember(loadedDetail.seriesId, autoRestarted) { mutableStateOf(autoRestarted) }
    val busOwnerId = remember(loadedDetail.seriesId) { "series_${loadedDetail.seriesId}_${System.nanoTime()}" }
    var isCurEpPlaying by remember(loadedDetail.seriesId) { mutableStateOf(false) }
    var isCurEpUserPaused by remember(loadedDetail.seriesId) { mutableStateOf(false) }
    var curPositionMs by remember(loadedDetail.seriesId) { mutableLongStateOf(0L) }
    var curDurationMs by remember(loadedDetail.seriesId) { mutableLongStateOf(0L) }
    var curEpBufferedAheadMs by remember(loadedDetail.seriesId) { mutableLongStateOf(0L) }
    var curEpBufferedToEnd by remember(loadedDetail.seriesId) { mutableStateOf(false) }
    var bgActiveEpisodeIdx by remember(loadedDetail.seriesId) { mutableStateOf<Int?>(null) }
    var autoCleanHidden by remember(loadedDetail.seriesId) { mutableStateOf(false) }
    var isInitialAutoCleanPending by remember(loadedDetail.seriesId) { mutableStateOf(true) }
    var remoteCmdSeq by remember(loadedDetail.seriesId) { mutableIntStateOf(0) }
    var remoteCommandTrigger by remember(loadedDetail.seriesId) { mutableStateOf<Pair<Int, PlaybackRemoteCommand>?>(null) }
    val initialSleepTrigger = remember { sleepState.triggerCount }
    var showSleepEndedHint by remember { mutableStateOf(false) }
    val feedPrefs by container.localStore.feedPreferences.collectAsState()

    fun flushCurrentCloudProgress(force: Boolean) {
        val epIdx = (bgActiveEpisodeIdx ?: (pagerState.currentPage + 1)).coerceIn(1, loadedDetail.episodes.size)
        val ep = loadedDetail.episodes.getOrNull(epIdx - 1) ?: return
        val pos = livePositions[ep.index] ?: curPositionMs
        if (pos >= 3000L) {
            container.accountManager.reportWatchProgressAsync(
                seriesId = loadedDetail.seriesId,
                vid = ep.vid,
                episodeIndex = ep.index,
                positionMs = pos,
                force = force
            )
        }
    }

    fun exitExplicitly() {
        flushCurrentCloudProgress(force = true)
        container.localStore.clearResumePlayback()
        onBack()
    }

    LaunchedEffect(showAutoResumeBanner, showAutoRestartBanner) {
        if (showAutoResumeBanner || showAutoRestartBanner) {
            delay(3_500L)
            showAutoResumeBanner = false
            showAutoRestartBanner = false
        }
    }

    LaunchedEffect(sleepState.triggerCount) {
        if (sleepState.triggerCount > initialSleepTrigger) {
            showSleepEndedHint = true
            delay(3_000L)
            showSleepEndedHint = false
        }
    }

    var cleanMode by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var fullscreenControlsVisible by remember(isFullscreen) { mutableStateOf(true) }
    var fullscreenHudVisible by remember(isFullscreen) { mutableStateOf(true) }
    var isFullscreenLocked by remember(isFullscreen) { mutableStateOf(false) }
    var longPressActive by remember { mutableStateOf(false) }
    var curVideoW by remember { mutableIntStateOf(0) }
    var curVideoH by remember { mutableIntStateOf(0) }
    var showEpisodeSheet by remember { mutableStateOf(false) }
    var showDetailSheet by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showQualitySheet by remember { mutableStateOf(false) }

    val curEpForClean = loadedDetail.episodes.getOrNull(pagerState.currentPage)
    val curEpLoadState = curEpForClean?.let { episodeStates[it.vid] }
    val anySheetOpen = showEpisodeSheet || showDetailSheet || showSpeedSheet || showQualitySheet || showSeriesEndedCard
    val holdControlsVisible = shouldHoldFullSeriesControlsVisible(
        autoCleanEnabled = settings.autoCleanFullSeriesPlayer,
        isUserPaused = isCurEpUserPaused,
        anySheetOpen = anySheetOpen,
        isFullscreen = isFullscreen,
        hasLoadError = curEpLoadState?.error != null
    )

    LaunchedEffect(settings.autoCleanFullSeriesPlayer, holdControlsVisible, isCurEpPlaying, autoCleanHidden) {
        if (!settings.autoCleanFullSeriesPlayer || holdControlsVisible) {
            autoCleanHidden = false
        } else if (isCurEpPlaying && !autoCleanHidden) {
            val waitMs = if (isInitialAutoCleanPending) 3_000L else 900L
            delay(waitMs)
            isInitialAutoCleanPending = false
            autoCleanHidden = true
        }
    }

    val effectiveCleanMode = if (settings.autoCleanFullSeriesPlayer) autoCleanHidden else cleanMode
    var usedInitialPos by remember { mutableStateOf(false) }
    var topBarHeightPx by remember { mutableIntStateOf(0) }
    var relatedBundle by remember(loadedDetail.seriesId) { mutableStateOf<RelatedDramaBundle?>(null) }
    var relatedLoading by remember(loadedDetail.seriesId) { mutableStateOf(false) }
    var relatedLoadingMore by remember(loadedDetail.seriesId) { mutableStateOf(false) }
    var relatedError by remember(loadedDetail.seriesId) { mutableStateOf<String?>(null) }
    var relatedReloadTick by remember(loadedDetail.seriesId) { mutableIntStateOf(0) }

    fun openDetailSheet() {
        if (relatedBundle == null && !relatedLoading) {
            relatedReloadTick++
        }
        showDetailSheet = true
    }

    fun openEpisodeSheet() {
        if (relatedBundle == null && !relatedLoading) {
            relatedReloadTick++
        }
        showEpisodeSheet = true
    }

    val currentSummary = remember(loadedDetail) {
        DramaSummary(
            seriesId = loadedDetail.seriesId,
            title = loadedDetail.title,
            cover = loadedDetail.cover,
            episodeCount = loadedDetail.episodes.size,
            description = loadedDetail.description,
            tags = loadedDetail.categoryNames,
            episodeLabel = loadedDetail.episodeLabel,
            followedCount = loadedDetail.followedCount,
            seriesPlayCount = loadedDetail.seriesPlayCount,
            quality = loadedDetail.quality,
            categoryNames = loadedDetail.categoryNames,
            displayTags = loadedDetail.displayTags,
            gender = loadedDetail.gender,
            createTimeSec = loadedDetail.createTimeSec
        )
    }

    LaunchedEffect(loadedDetail.seriesId, relatedReloadTick) {
        if (relatedReloadTick > 0) {
            relatedLoading = true
            relatedError = null
            try {
                relatedBundle = container.apiClient.fetchRelatedDramas(currentSummary)
            } catch (e: Exception) {
                relatedError = e.message ?: "相关推荐加载失败"
            } finally {
                relatedLoading = false
            }
        }
    }

    DisposableEffect(busOwnerId, loadedDetail.seriesId) {
        container.mediaCache.setSeriesPlayerActive(true)
        container.mediaCache.setActiveForegroundSeries(loadedDetail.seriesId)
        onDispose {
            flushCurrentCloudProgress(force = true)
            container.mediaCache.setForegroundPlaybackReady(true)
            container.mediaCache.setActiveForegroundSeries(null)
            container.mediaCache.setSeriesPlayerActive(false)
            container.playbackControlBus.clearIfOwner(busOwnerId)
            container.localStore.flushWatchHistory()
            container.localStore.flushResumePlayback()
        }
    }

    val activeMetaPage = ((bgActiveEpisodeIdx?.minus(1)) ?: pagerState.currentPage)
        .coerceIn(0, (loadedDetail.episodes.size - 1).coerceAtLeast(0))
    val activeEpState = loadedDetail.episodes.getOrNull(activeMetaPage)?.let { episodeStates[it.vid] }

    LaunchedEffect(
        activeEpState?.loading,
        activeEpState?.error,
        activeEpState?.media?.isLocalFile,
        isCurEpUserPaused,
        isCurEpPlaying,
        curEpBufferedAheadMs,
        curEpBufferedToEnd
    ) {
        val safeToPreload = isForegroundSafeToPreload(
            isLoading = activeEpState?.loading == true,
            hasError = activeEpState?.error != null,
            isUserPaused = isCurEpUserPaused,
            isLocalFile = activeEpState?.media?.isLocalFile == true,
            firstFrameRendered = isCurEpPlaying || curEpBufferedAheadMs > 0L,
            bufferedAheadMs = curEpBufferedAheadMs,
            isBufferedToEnd = curEpBufferedToEnd
        )
        container.mediaCache.setForegroundPlaybackReady(safeToPreload)
    }

    LaunchedEffect(pagerState.currentPage) {
        val fgNow = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (bgActiveEpisodeIdx != null && (fgNow || bgActiveEpisodeIdx == pagerState.currentPage + 1)) {
            bgActiveEpisodeIdx = null
        }
        curPositionMs = livePositions[pagerState.currentPage + 1] ?: 0L
        curDurationMs = 0L
        curEpBufferedAheadMs = 0L
        curEpBufferedToEnd = false
    }

    LaunchedEffect(
        loadedDetail.seriesId,
        loadedDetail.title,
        loadedDetail.cover,
        activeMetaPage,
        loadedDetail.episodes.size,
        curPositionMs,
        curDurationMs,
        settings.playbackSpeed,
        isCurEpPlaying,
        curVideoW,
        curVideoH
    ) {
        container.playbackControlBus.updateMeta(
            ActivePlaybackMeta(
                ownerId = busOwnerId,
                seriesId = loadedDetail.seriesId,
                title = loadedDetail.title,
                coverUrl = loadedDetail.cover,
                episodeIndex = activeMetaPage + 1,
                totalEpisodes = loadedDetail.episodes.size,
                positionMs = curPositionMs,
                durationMs = curDurationMs,
                playbackSpeed = settings.playbackSpeed,
                isPlaying = isCurEpPlaying,
                canSkipPrev = activeMetaPage > 0,
                canSkipNext = activeMetaPage + 1 < loadedDetail.episodes.size,
                videoWidth = curVideoW,
                videoHeight = curVideoH,
                active = true
            )
        )
    }

    fun navigateToEpisodePage(targetPage: Int) {
        val safeTarget = targetPage.coerceIn(0, (loadedDetail.episodes.size - 1).coerceAtLeast(0))
        val targetEp = loadedDetail.episodes.getOrNull(safeTarget)
        val foregroundActive = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (!foregroundActive && targetEp != null) {
            bgActiveEpisodeIdx = targetEp.index
            scope.launch {
                if (episodeStates[targetEp.vid]?.media == null) {
                    runCatching {
                        val resolved = container.mediaCache.resolvePlayableSource(
                            vid = targetEp.vid,
                            quality = effectiveQuality,
                            seriesId = loadedDetail.seriesId
                        )
                        episodeStates[targetEp.vid] = EpisodeLoadState(media = resolved, loading = false)
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        episodeStates[targetEp.vid] = EpisodeLoadState(
                            loading = false,
                            error = friendlyErrorMessage(err, "片源加载失败，请点击重试")
                        )
                    }
                }
                pagerState.scrollToPage(safeTarget)
            }
        } else {
            bgActiveEpisodeIdx = null
            scope.launch {
                if (foregroundActive && !inPip) {
                    pagerState.animateScrollToPage(
                        safeTarget,
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                    )
                } else {
                    pagerState.scrollToPage(safeTarget)
                }
            }
        }
    }

    LaunchedEffect(busOwnerId) {
        container.playbackControlBus.commands.collect { cmd ->
            if (container.playbackControlBus.meta.value.ownerId != busOwnerId) return@collect
            when (cmd) {
                PlaybackRemoteCommand.NEXT_EPISODE -> {
                    val cur = (bgActiveEpisodeIdx?.minus(1) ?: pagerState.currentPage)
                    if (cur + 1 < loadedDetail.episodes.size) {
                        navigateToEpisodePage(cur + 1)
                    }
                }
                PlaybackRemoteCommand.PREVIOUS_EPISODE -> {
                    val cur = (bgActiveEpisodeIdx?.minus(1) ?: pagerState.currentPage)
                    if (cur - 1 >= 0) {
                        navigateToEpisodePage(cur - 1)
                    }
                }
                else -> {
                    remoteCommandTrigger = (++remoteCmdSeq) to cmd
                }
            }
        }
    }

    LandscapeFullscreenEffect(isFullscreen)
    BackHandler(enabled = isFullscreen) {
        isFullscreen = false
    }
    BackHandler(enabled = !isFullscreen) {
        exitExplicitly()
    }

    // Resolve current episode & preload next 1-2 episodes
    val curEpVidForLoad = loadedDetail.episodes.getOrNull(pagerState.currentPage)?.vid
    val curEpRetryTick = curEpVidForLoad?.let { episodeRetryTicks[it] } ?: 0
    LaunchedEffect(curEpVidForLoad, loadedDetail, effectiveQuality, curEpRetryTick) {
        showSeriesEndedCard = false
        if (pagerState.currentPage >= (loadedDetail.episodes.size - 2).coerceAtLeast(0) &&
            relatedBundle == null &&
            !relatedLoading
        ) {
            scope.launch {
                runCatching {
                    val fetched = container.apiClient.fetchRelatedDramas(currentSummary)
                    if (relatedBundle == null) relatedBundle = fetched
                }
            }
        }
        if (episodeStates.size > 35) {
            val keepStart = (pagerState.currentPage - 15).coerceAtLeast(0)
            val keepEnd = (pagerState.currentPage + 15).coerceAtMost(loadedDetail.episodes.lastIndex)
            val keepVids = (keepStart..keepEnd).mapTo(HashSet()) { loadedDetail.episodes[it].vid }
            val toRemove = episodeStates.keys.filter { it !in keepVids }
            toRemove.forEach { episodeStates.remove(it) }
        }
        val ep = loadedDetail.episodes.getOrNull(pagerState.currentPage) ?: return@LaunchedEffect
        if (ep.index < 2) {
            container.localStore.clearResumePlayback()
        } else {
            container.localStore.saveResumePlayback(
                ResumePlaybackState(
                    seriesId = loadedDetail.seriesId,
                    title = loadedDetail.title,
                    cover = loadedDetail.cover,
                    vid = ep.vid,
                    qualityKey = effectiveQuality.key,
                    episodeIndex = ep.index,
                    totalEpisodes = loadedDetail.episodes.size,
                    positionMs = livePositions[ep.index] ?: 0L,
                    durationMs = 0L
                )
            )
        }
        val curState = episodeStates[ep.vid]
        val bypassForRetry = shouldBypassCacheForRetry(ep.vid, curEpRetryTick, consumedRetryBypassTicks)
        if (bypassForRetry) {
            consumedRetryBypassTicks[ep.vid] = curEpRetryTick
        }
        if (curState?.media == null && curState?.loading != true) {
            val forceFull = forceDownloadVids[ep.vid] == true
            val quickPeek = if (!bypassForRetry && !forceFull) container.mediaCache.peekResolvedSource(ep.vid, effectiveQuality) else null
            if (quickPeek != null) {
                episodeStates[ep.vid] = EpisodeLoadState(media = quickPeek, loading = false)
            } else {
                var markedLoading = true
                episodeStates[ep.vid] = EpisodeLoadState(loading = true)
                try {
                    val resolved = container.mediaCache.resolvePlayableSource(
                        vid = ep.vid,
                        quality = effectiveQuality,
                        seriesId = loadedDetail.seriesId,
                        bypassCooldown = bypassForRetry,
                        forceFullDownload = forceFull
                    )
                    markedLoading = false
                    episodeStates[ep.vid] = EpisodeLoadState(media = resolved, loading = false)
                } catch (ce: CancellationException) {
                    if (markedLoading) {
                        episodeStates[ep.vid]?.let { st ->
                            if (st.loading && st.media == null) {
                                episodeStates[ep.vid] = st.copy(loading = false)
                            }
                        }
                    }
                    throw ce
                } catch (e: Exception) {
                    markedLoading = false
                    episodeStates[ep.vid] = EpisodeLoadState(
                        loading = false,
                        error = friendlyErrorMessage(e, "片源加载失败，请点击重试")
                    )
                }
            }
        }
        if (settings.preloadNextEpisode) {
            val nextVids = listOfNotNull(
                loadedDetail.episodes.getOrNull(pagerState.currentPage + 1)?.vid,
                loadedDetail.episodes.getOrNull(pagerState.currentPage + 2)?.vid
            )
            for (nv in nextVids) {
                if (episodeStates[nv]?.media == null) {
                    container.mediaCache.peekResolvedSource(nv, effectiveQuality)?.let { peeked ->
                        episodeStates[nv] = EpisodeLoadState(media = peeked, loading = false)
                    }
                }
            }
            if (nextVids.isNotEmpty()) {
                container.mediaCache.preloadInBackground(
                    vids = nextVids,
                    quality = effectiveQuality,
                    seriesId = loadedDetail.seriesId,
                    wifiOnly = settings.wifiOnlyPreload,
                    cancelStaleSeries = true,
                    onEpisodeReady = { readyVid, readyMedia ->
                        scope.launch {
                            val existing = episodeStates[readyVid]
                            if (existing?.media == null) {
                                episodeStates[readyVid] = EpisodeLoadState(media = readyMedia, loading = false)
                            }
                        }
                    }
                )
            }
        }
    }

    val isFav = favorites.any { it.seriesId == loadedDetail.seriesId }
    val topBarVisible = !effectiveCleanMode && !longPressActive && !inPip && (!isFullscreen || fullscreenControlsVisible)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        VerticalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            key = { idx -> loadedDetail.episodes.getOrNull(idx)?.vid ?: idx },
            userScrollEnabled = !isFullscreen && !inPip,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val ep = loadedDetail.episodes[page]
            val st = episodeStates[ep.vid] ?: EpisodeLoadState()
            val isActive = page == activeMetaPage
            val qResume = qualityResumePos
            val startPos = when {
                qResume != null && qResume.first == page -> qResume.second
                !usedInitialPos && ep.index == initialEpisodeIndex -> initialPositionMs
                else -> 0L
            }
            var bottomContentHeightPx by remember { mutableIntStateOf(0) }
            val measuredTopClearanceDp = with(density) { topBarHeightPx.toDp() }
            val effectiveTopClearanceDp = if (!effectiveCleanMode && measuredTopClearanceDp > 0.dp) {
                measuredTopClearanceDp + 6.dp
            } else 44.dp
            val measuredBottomClearanceDp = with(density) { bottomContentHeightPx.toDp() }
            val effectiveBottomClearanceDp = if (!effectiveCleanMode && measuredBottomClearanceDp > 0.dp) {
                measuredBottomClearanceDp + 8.dp
            } else 44.dp

            Box(modifier = Modifier.fillMaxSize()) {
                VerticalDramaPlayer(
                    mediaSource = st.media,
                    isLoading = st.loading,
                    errorMessage = st.error,
                    coverUrl = loadedDetail.cover,
                    isActive = isActive,
                    onBufferedAheadUpdate = { ahead ->
                        if (isActive) curEpBufferedAheadMs = ahead
                    },
                    onBufferedToEndChange = { toEnd ->
                        if (isActive) curEpBufferedToEnd = toEnd
                    },
                    enableFullscreenEpisodeSwipe = true,
                    onSwipePrevEpisode = if (page > 0) {
                        { navigateToEpisodePage(page - 1) }
                    } else null,
                    onSwipeNextEpisode = if (page + 1 < loadedDetail.episodes.size) {
                        { navigateToEpisodePage(page + 1) }
                    } else null,
                    initialPositionMs = startPos,
                    playbackSpeed = settings.playbackSpeed,
                    mediaCache = container.mediaCache,
                    playerPool = container.playerPool,
                    fitModeFill = settings.fitModeFill,
                    isInPipMode = inPip,
                    backgroundAudioPlay = settings.backgroundAudioPlay,
                    sleepTriggerCount = sleepState.triggerCount,
                    topSafeClearanceDp = effectiveTopClearanceDp,
                    bottomOverlayClearanceDp = effectiveBottomClearanceDp,
                    replayTrigger = if (isActive) replayTrigger else 0,
                    canAutoRecover = (autoRecoveredVids[ep.vid] ?: 0) < 1,
                    onAutoRecover = {
                        val count = autoRecoveredVids[ep.vid] ?: 0
                        if (count < 1) {
                            autoRecoveredVids[ep.vid] = count + 1
                            forceDownloadVids[ep.vid] = true
                            st.media?.takeIf { it.isLocalFile }?.uri?.path?.let { p ->
                                java.io.File(p).takeIf(java.io.File::exists)?.delete()
                            }
                            container.mediaCache.invalidateSource(ep.vid, effectiveQuality)
                            episodeStates.remove(ep.vid)
                            episodeRetryTicks[ep.vid] = (episodeRetryTicks[ep.vid] ?: 0) + 1
                        }
                    },
                    onRetry = {
                        autoRecoveredVids.remove(ep.vid)
                        forceDownloadVids.remove(ep.vid)
                        st.media?.takeIf { it.isLocalFile }?.uri?.path?.let { p ->
                            java.io.File(p).takeIf(java.io.File::exists)?.delete()
                        }
                        container.mediaCache.invalidateSource(ep.vid, effectiveQuality)
                        episodeStates.remove(ep.vid)
                        episodeRetryTicks[ep.vid] = (episodeRetryTicks[ep.vid] ?: 0) + 1
                    },
                    onEnded = {
                        if (container.sleepTimer.consumeEpisodeEndTrigger()) return@VerticalDramaPlayer
                        val isBackgroundOrPip = inPip || !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                        if (settings.autoPlayNext && page + 1 < loadedDetail.episodes.size) {
                            navigateToEpisodePage(page + 1)
                        } else if (page + 1 >= loadedDetail.episodes.size && isActive) {
                            container.localStore.clearResumePlayback()
                            container.localStore.markFeedSeen(loadedDetail.seriesId, tier = SeenFeedStore.TIER_COMPLETED)
                            container.feedSessionStore.markTailSoftRefreshForAll()
                            if (!isBackgroundOrPip) {
                                if (relatedBundle == null && !relatedLoading) {
                                    relatedReloadTick++
                                }
                                showSeriesEndedCard = true
                            }
                        }
                    },
                    onProgressUpdate = { pos, dur ->
                        if (ep.index == initialEpisodeIndex) usedInitialPos = true
                        if (qualityResumePos?.first == page) qualityResumePos = null
                        val prevPos = livePositions[ep.index]
                        if (isActive && prevPos != null && pos > prevPos && (pos - prevPos) <= 5_000L) {
                            container.apiClient.consumptionTracker.recordPlaybackDelta(
                                seriesId = loadedDetail.seriesId,
                                deltaMs = pos - prevPos
                            )
                        }
                        livePositions[ep.index] = pos
                        if (isActive) {
                            curPositionMs = pos
                            if (dur > 0L) curDurationMs = dur
                            if (ep.index < 2 || isSeriesCompleted(ep.index, loadedDetail.episodes.size, pos, dur)) {
                                if (isSeriesCompleted(ep.index, loadedDetail.episodes.size, pos, dur)) {
                                    container.localStore.markFeedSeen(loadedDetail.seriesId, tier = SeenFeedStore.TIER_COMPLETED)
                                }
                                container.localStore.clearResumePlayback()
                            } else {
                                container.localStore.saveResumePlayback(
                                    ResumePlaybackState(
                                        seriesId = loadedDetail.seriesId,
                                        title = loadedDetail.title,
                                        cover = loadedDetail.cover,
                                        vid = ep.vid,
                                        qualityKey = effectiveQuality.key,
                                        episodeIndex = ep.index,
                                        totalEpisodes = loadedDetail.episodes.size,
                                        positionMs = pos,
                                        durationMs = dur
                                    )
                                )
                            }
                        }
                        val alreadyInHistory = container.localStore.getLastWatchEntry(loadedDetail.seriesId) != null
                        if (shouldRecordWatchHistory(ep.index, pos, alreadyInHistory)) {
                            container.localStore.recordWatchProgress(
                                seriesId = loadedDetail.seriesId,
                                title = loadedDetail.title,
                                cover = loadedDetail.cover,
                                totalEpisodes = loadedDetail.episodes.size,
                                episodeIndex = ep.index,
                                positionMs = pos,
                                durationMs = dur
                            )
                            container.accountManager.reportWatchProgressAsync(
                                seriesId = loadedDetail.seriesId,
                                vid = ep.vid,
                                episodeIndex = ep.index,
                                positionMs = pos
                            )
                        }
                    },
                    onLongPressSpeedChange = { longPressActive = it },
                    isFullscreen = isFullscreen,
                    onToggleFullscreen = { fs -> isFullscreen = fs },
                    onControlsVisibilityChange = { vis ->
                        if (isActive) fullscreenControlsVisible = vis
                    },
                    fullscreenHudVisible = fullscreenHudVisible,
                    onFullscreenHudVisibleChange = { fullscreenHudVisible = it },
                    isFullscreenLocked = isFullscreenLocked,
                    onFullscreenLockedChange = { isFullscreenLocked = it },
                    anySheetOpen = anySheetOpen,
                    onVideoAspectKnown = { w, h ->
                        if (isActive) {
                            curVideoW = w
                            curVideoH = h
                        }
                    },
                    onFlushProgress = {
                        container.localStore.flushWatchHistory()
                        container.localStore.flushResumePlayback()
                    },
                    currentEpisodeIndex = page + 1,
                    totalEpisodes = loadedDetail.episodes.size,
                    topControlsVisible = topBarVisible,
                    onPlaybackPlayingChange = { playing ->
                        if (isActive) isCurEpPlaying = playing
                    },
                    remoteCommandTrigger = if (isActive) remoteCommandTrigger else null,
                    onUserPausedChange = { paused ->
                        if (isActive) isCurEpUserPaused = paused
                    },
                    canDowngradeQuality = effectiveQuality != QualityPreference.P480 && effectiveQuality != QualityPreference.P360,
                    onQuickDowngradeQuality = {
                        val savedPos = livePositions[ep.index] ?: 0L
                        qualityResumePos = pagerState.currentPage to savedPos
                        container.localStore.updateSettings { it.copy(quality = QualityPreference.P480.key) }
                        episodeStates.clear()
                    },
                    sleepVolumeMultiplier = sleepState.volumeMultiplier,
                    skipEndingSec = settings.skipEndingSec,
                    showAutoCleanProgressLine = settings.showAutoCleanProgressLine,
                    screenWakeController = container.screenWakeController,
                    onRevealHudTransient = {
                        isInitialAutoCleanPending = false
                        autoCleanHidden = false
                        cleanMode = false
                    },
                    showSeekBar = !effectiveCleanMode,
                    showFullscreenHint = !effectiveCleanMode,
                    modifier = if (isFullscreen || inPip) Modifier else Modifier.navigationBarsPadding()
                )

                if (!effectiveCleanMode && !isFullscreen && !inPip) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(120.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                                )
                            )
                    )
                }

                // Right action rail
                AnimatedVisibility(
                    visible = !effectiveCleanMode && !longPressActive && !isFullscreen && !inPip,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(end = 12.dp, bottom = 74.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        FeedActionIcon(
                            icon = if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            label = if (isFav) "已追剧" else "追剧",
                            tint = if (isFav) CoralRed else Color.White,
                            onClick = {
                                container.accountManager.toggleFavoriteAndSync(
                                    DramaSummary(
                                        seriesId = loadedDetail.seriesId,
                                        title = loadedDetail.title,
                                        cover = loadedDetail.cover,
                                        episodeCount = loadedDetail.episodes.size,
                                        description = loadedDetail.description
                                    )
                                )
                            }
                        )
                        FeedActionIcon(
                            icon = Icons.AutoMirrored.Filled.List,
                            label = "选集",
                            onClick = { openEpisodeSheet() }
                        )
                        FeedActionIcon(
                            icon = Icons.Default.Speed,
                            label = "${settings.playbackSpeed}x",
                            onClick = { showSpeedSheet = true }
                        )
                        if (!settings.autoCleanFullSeriesPlayer) {
                            FeedActionIcon(
                                icon = Icons.Default.VisibilityOff,
                                label = "清屏",
                                onClick = { cleanMode = true }
                            )
                        }
                    }
                }

                if (!settings.autoCleanFullSeriesPlayer && cleanMode && !inPip) {
                    IconButton(
                        onClick = { cleanMode = false },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .navigationBarsPadding()
                            .padding(end = 14.dp, bottom = 36.dp)
                            .size(40.dp)
                            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                    ) {
                        Icon(Icons.Default.Visibility, contentDescription = "恢复界面", tint = Color.White)
                    }
                }

                // Bottom-left compact drama title (tap to view details)
                AnimatedVisibility(
                    visible = !effectiveCleanMode && !longPressActive && !isFullscreen && !inPip,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .navigationBarsPadding()
                        .onSizeChanged { bottomContentHeightPx = it.height }
                        .fillMaxWidth(0.76f)
                        .padding(start = 14.dp, bottom = 36.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { openDetailSheet() }
                    ) {
                        Text(
                            text = loadedDetail.title,
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "查看短剧详情",
                            tint = Color.White.copy(alpha = 0.72f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Top bar (auto-hides during active fullscreen or auto-clean playback)
        DramaSeriesTopBar(
            visible = topBarVisible,
            title = loadedDetail.title,
            currentEpisodeNumber = pagerState.currentPage + 1,
            totalEpisodes = loadedDetail.episodes.size,
            isFullscreen = isFullscreen,
            playbackSpeed = settings.playbackSpeed,
            sleepState = sleepState,
            onBackClick = { if (isFullscreen) isFullscreen = false else exitExplicitly() },
            onTitleClick = { if (isFullscreen) openDetailSheet() else openEpisodeSheet() },
            onOpenSpeedSheet = { showSpeedSheet = true },
            onEnterPip = {
                isFullscreen = false
                context.enterPipMode(
                    videoWidth = curVideoW,
                    videoHeight = curVideoH,
                    isPlaying = isCurEpPlaying,
                    canSkipPrev = pagerState.currentPage > 0,
                    canSkipNext = pagerState.currentPage + 1 < loadedDetail.episodes.size
                )
            },
            onOpenEpisodeSheet = { openEpisodeSheet() },
            onNextEpisode = {
                navigateToEpisodePage(pagerState.currentPage + 1)
            },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .onSizeChanged { topBarHeightPx = it.height }
                .fillMaxWidth()
                .then(
                    if (isFullscreen) Modifier.displayCutoutPadding() else Modifier.statusBarsPadding()
                )
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )

        AnimatedVisibility(
            visible = (showAutoResumeBanner || showAutoRestartBanner || showSleepEndedHint) && !inPip,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .then(if (isFullscreen) Modifier.displayCutoutPadding() else Modifier.statusBarsPadding())
                .padding(top = if (effectiveCleanMode || (isFullscreen && !topBarVisible)) 16.dp else 56.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                if (showAutoResumeBanner) {
                    Text(
                        text = "已续播《${loadedDetail.title}》第${initialEpisodeIndex}集",
                        color = Color.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = "回首页",
                        color = CoralRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            showAutoResumeBanner = false
                            exitExplicitly()
                        }
                    )
                } else if (showAutoRestartBanner) {
                    Text(
                        text = "《${loadedDetail.title}》上次已播完，已为您重头播放",
                        color = Color.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                } else if (showSleepEndedHint) {
                    Text(
                        text = "睡眠定时已到，已自动暂停播放",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        if (showSeriesEndedCard && !inPip) {
            SeriesEndedOverlay(
                loadedDetail = loadedDetail,
                history = history,
                dislikedSeriesIds = feedPrefs.dislikedSeriesIds,
                relatedBundle = relatedBundle,
                relatedLoading = relatedLoading,
                onSwitchSeries = { targetId ->
                    showSeriesEndedCard = false
                    container.localStore.clearResumePlayback()
                    onSwitchSeries(targetId)
                },
                onReplayEpisode = {
                    showSeriesEndedCard = false
                    replayTrigger++
                },
                onExitToHome = {
                    showSeriesEndedCard = false
                    exitExplicitly()
                },
                onOpenDetailSheet = {
                    showSeriesEndedCard = false
                    openDetailSheet()
                }
            )
        }
    }

    if (showDetailSheet) {
        val historyMap = remember(history) { history.associateBy { it.seriesId } }
        val activeBundle = relatedBundle
        DramaDetailSheet(
            summary = currentSummary,
            detail = loadedDetail,
            detailLoading = false,
            isFavorite = isFav,
            seasons = activeBundle?.seasons.orEmpty(),
            related = activeBundle?.related.orEmpty(),
            relatedKeyword = activeBundle?.keyword ?: SeriesSeasonMatcher.extractSearchKeyword(currentSummary.title),
            relatedLoading = relatedLoading,
            relatedLoadingMore = relatedLoadingMore,
            hasMoreRelated = activeBundle?.hasMore == true,
            relatedError = relatedError,
            historyBySeriesId = historyMap,
            primaryActionLabel = "选集列表",
            onToggleFavorite = { container.accountManager.toggleFavoriteAndSync(currentSummary) },
            onPrimaryAction = {
                showDetailSheet = false
                showEpisodeSheet = true
            },
            onOpenQualitySheet = loadedDetail.quality?.let {
                {
                    showDetailSheet = false
                    showQualitySheet = true
                }
            },
            onSelectDrama = { targetId ->
                showDetailSheet = false
                container.localStore.clearResumePlayback()
                onSwitchSeries(targetId)
            },
            onRetryRelated = { relatedReloadTick++ },
            onLoadMoreRelated = {
                val curBundle = relatedBundle
                if (curBundle != null && curBundle.hasMore && !relatedLoadingMore) {
                    scope.launch {
                        relatedLoadingMore = true
                        runCatching {
                            relatedBundle = container.apiClient.fetchMoreRelatedDramas(currentSummary, curBundle)
                        }
                        relatedLoadingMore = false
                    }
                }
            },
            onSearchAll = { kw ->
                showDetailSheet = false
                container.localStore.clearResumePlayback()
                onSearchAll(kw)
            },
            onDismiss = { showDetailSheet = false }
        )
    }

    if (showEpisodeSheet) {
        val watchedEp = container.localStore.getLastWatchEntry(loadedDetail.seriesId)?.lastEpisodeIndex ?: 0
        val offlineBatchMap by container.mediaCache.offlineBatchStatus.collectAsState()
        val batchStatus = offlineBatchMap[loadedDetail.seriesId]
        val cachedVids = remember(loadedDetail.seriesId, effectiveQuality.key, batchStatus?.completed) {
            loadedDetail.episodes
                .filter { ep -> container.mediaCache.hasLocalFile(ep.vid, effectiveQuality.key) }
                .mapTo(HashSet()) { it.vid }
        }
        EpisodePickerSheet(
            detail = loadedDetail,
            currentEpisodeIndex = pagerState.currentPage + 1,
            watchedUpToEpisode = watchedEp,
            seasons = relatedBundle?.seasons.orEmpty(),
            onSwitchSeason = { targetId ->
                showEpisodeSheet = false
                container.localStore.clearResumePlayback()
                onSwitchSeries(targetId)
            },
            cachedEpisodeVids = cachedVids,
            offlineBatchStatus = batchStatus,
            onCacheNextEpisodes = { count ->
                val startIdx = pagerState.currentPage
                val eps = loadedDetail.episodes.drop(startIdx).take(count)
                if (eps.isNotEmpty()) {
                    container.mediaCache.enqueueOfflineBatch(
                        seriesId = loadedDetail.seriesId,
                        episodes = eps,
                        quality = effectiveQuality,
                        localStore = container.localStore
                    )
                }
            },
            onCancelOfflineBatch = {
                container.mediaCache.cancelOfflineBatch(loadedDetail.seriesId)
            },
            onSelectEpisode = { chosen ->
                val target = (chosen - 1).coerceIn(0, (loadedDetail.episodes.size - 1).coerceAtLeast(0))
                bgActiveEpisodeIdx = null
                scope.launch { pagerState.scrollToPage(target) }
            },
            onDismiss = { showEpisodeSheet = false }
        )
    }

    if (showQualitySheet && loadedDetail.quality != null) {
        val curEp = loadedDetail.episodes.getOrNull(pagerState.currentPage)
        DramaQualitySheet(
            title = loadedDetail.title,
            report = loadedDetail.quality!!,
            currentEpisodeIndex = curEp?.index,
            currentEpisodeDigg = curEp?.diggCount,
            episodeDiggs = loadedDetail.episodes.map { it.diggCount },
            tags = loadedDetail.categoryNames,
            episodeComments = loadedDetail.episodes.map { it.commentCount },
            onJumpToEpisode = { chosen ->
                val target = (chosen - 1).coerceIn(0, (loadedDetail.episodes.size - 1).coerceAtLeast(0))
                bgActiveEpisodeIdx = null
                scope.launch { pagerState.scrollToPage(target) }
            },
            onDismiss = { showQualitySheet = false }
        )
    }

    if (showSpeedSheet) {
        val curEpForSheet = loadedDetail.episodes.getOrNull(pagerState.currentPage)
        val curMediaForSheet = curEpForSheet?.let { episodeStates[it.vid]?.media }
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
                isFullscreen = false
                context.enterPipMode(
                    videoWidth = curVideoW,
                    videoHeight = curVideoH,
                    isPlaying = isCurEpPlaying,
                    canSkipPrev = pagerState.currentPage > 0,
                    canSkipNext = pagerState.currentPage + 1 < loadedDetail.episodes.size
                )
            },
            onSelectSpeed = { spd -> container.localStore.updateSettings { it.copy(playbackSpeed = spd) } },
            onSelectQuality = { q ->
                if (q.key != settings.quality) {
                    val curEp = loadedDetail.episodes.getOrNull(pagerState.currentPage)
                    val savedPos = curEp?.let { livePositions[it.index] } ?: 0L
                    qualityResumePos = pagerState.currentPage to savedPos
                    container.localStore.updateSettings { it.copy(quality = q.key) }
                    episodeStates.clear()
                }
            },
            onDismiss = { showSpeedSheet = false }
        )
    }
}

@Composable
private fun DramaSeriesTopBar(
    visible: Boolean,
    title: String,
    currentEpisodeNumber: Int,
    totalEpisodes: Int,
    isFullscreen: Boolean,
    playbackSpeed: Float,
    sleepState: SleepTimerState,
    onBackClick: () -> Unit,
    onTitleClick: () -> Unit,
    onOpenSpeedSheet: () -> Unit,
    onEnterPip: () -> Unit,
    onOpenEpisodeSheet: () -> Unit,
    onNextEpisode: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            IconButton(
                onClick = onBackClick,
                modifier = Modifier
                    .size(38.dp)
                    .background(Color.Black.copy(alpha = 0.4f), CircleShape)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = if (isFullscreen) "退出全屏" else "返回", tint = Color.White)
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (isFullscreen) {
                    "$title · 第${currentEpisodeNumber}/${totalEpisodes}集"
                } else {
                    "第${currentEpisodeNumber}/${totalEpisodes}集"
                },
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onTitleClick)
            )
            if (sleepState.mode != SleepTimerMode.OFF) {
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(CoralRed.copy(alpha = 0.28f))
                        .clickable(onClick = onOpenSpeedSheet)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = SleepTimerManager.formatRemaining(sleepState),
                        color = Color(0xFFFFD0D8),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            if (isFullscreen) {
                Spacer(Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black.copy(alpha = 0.48f))
                            .clickable(onClick = onOpenSpeedSheet)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("${playbackSpeed}x / 画质", color = Color.White, fontSize = 12.sp)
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
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black.copy(alpha = 0.48f))
                            .clickable(onClick = onOpenEpisodeSheet)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("选集", color = Color.White, fontSize = 12.sp)
                    }
                    if (currentEpisodeNumber < totalEpisodes) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(CoralRed.copy(alpha = 0.88f))
                                .clickable(onClick = onNextEpisode)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("下一集", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    FullscreenBatteryTimeBadge(enabled = true)
                }
            }
        }
    }
}

@Composable
private fun SeriesEndedOverlay(
    loadedDetail: DramaDetail,
    history: List<WatchHistoryEntry>,
    dislikedSeriesIds: List<String>,
    relatedBundle: RelatedDramaBundle?,
    relatedLoading: Boolean,
    onSwitchSeries: (String) -> Unit,
    onReplayEpisode: () -> Unit,
    onExitToHome: () -> Unit,
    onOpenDetailSheet: () -> Unit
) {
    val excludedForEnd = remember(history, dislikedSeriesIds) {
        buildSet {
            addAll(dislikedSeriesIds)
            for (h in history) {
                if (isHistoryCompleted(h)) add(h.seriesId)
            }
        }
    }
    val endSuggestion = remember(relatedBundle, loadedDetail.seriesId, excludedForEnd) {
        resolveSeriesEndSuggestion(relatedBundle, loadedDetail.seriesId, excludedForEnd)
    }
    var endCountdownSec by remember { mutableIntStateOf(5) }
    var endCountdownCancelled by remember { mutableStateOf(false) }

    LaunchedEffect(endCountdownCancelled, relatedLoading, endSuggestion) {
        if (endCountdownCancelled || relatedLoading) return@LaunchedEffect
        endCountdownSec = 5
        while (endCountdownSec > 0) {
            delay(1_000L)
            endCountdownSec -= 1
        }
        val nextSeason = endSuggestion.nextSeason
        if (nextSeason != null) {
            onSwitchSeries(nextSeason.summary.seriesId)
        } else {
            onExitToHome()
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.68f))
            .clickable(onClick = {})
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .widthIn(max = 360.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF1A1A20).copy(alpha = 0.97f))
                .padding(horizontal = 20.dp, vertical = 20.dp)
        ) {
            Text(
                text = "本季已全部看完",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "共 ${loadedDetail.episodes.size} 集 · 《${loadedDetail.title}》",
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            val nextSeason = endSuggestion.nextSeason
            val recDrama = endSuggestion.recommended
            if (nextSeason != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .border(0.8.dp, CoralRed.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(10.dp)
                ) {
                    if (nextSeason.summary.cover.isNotEmpty()) {
                        AsyncImage(
                            model = nextSeason.summary.cover,
                            contentDescription = nextSeason.summary.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(48.dp)
                                .height(64.dp)
                                .clip(RoundedCornerShape(8.dp))
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "下一季 · ${nextSeason.displayLabel}",
                            color = CoralRed,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = nextSeason.summary.title,
                            color = Color.White,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (nextSeason.summary.episodeCount > 0) {
                            Text(
                                text = "共 ${nextSeason.summary.episodeCount} 集",
                                color = Color.White.copy(alpha = 0.6f),
                                fontSize = 11.sp
                            )
                        }
                    }
                }
                val nextLabel = if (!endCountdownCancelled && !relatedLoading) {
                    "立即播放下一季 (${endCountdownSec}s)"
                } else "立即播放下一季"
                Button(
                    onClick = { onSwitchSeries(nextSeason.summary.seriesId) },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRed),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(nextLabel, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = onReplayEpisode,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("重播本集", color = Color.White, fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = onExitToHome,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("返回首页", color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
                    }
                }
            } else {
                if (recDrama != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .clickable { onSwitchSeries(recDrama.summary.seriesId) }
                            .padding(10.dp)
                    ) {
                        if (recDrama.summary.cover.isNotEmpty()) {
                            AsyncImage(
                                model = recDrama.summary.cover,
                                contentDescription = recDrama.summary.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .width(48.dp)
                                    .height(64.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = recDrama.badge.ifBlank { "同题材推荐" },
                                color = Color(0xFF8EC5FF),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = recDrama.summary.title,
                                color = Color.White,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (recDrama.summary.episodeCount > 0) {
                                Text(
                                    text = "共 ${recDrama.summary.episodeCount} 集",
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
                val homeLabel = if (!endCountdownCancelled && !relatedLoading) {
                    "返回首页 (${endCountdownSec}s)"
                } else "返回首页"
                Button(
                    onClick = onExitToHome,
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRed),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(homeLabel, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (recDrama != null) {
                        OutlinedButton(
                            onClick = { onSwitchSeries(recDrama.summary.seriesId) },
                            border = BorderStroke(1.dp, CoralRed.copy(alpha = 0.55f)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1.2f)
                        ) {
                            Text("播下一部推荐", color = CoralRed, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    } else {
                        OutlinedButton(
                            onClick = onOpenDetailSheet,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1.2f)
                        ) {
                            Text("查看相关推荐", color = Color.White, fontSize = 12.5.sp, maxLines = 1)
                        }
                    }
                    OutlinedButton(
                        onClick = onReplayEpisode,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("重播本集", color = Color.White, fontSize = 12.5.sp, maxLines = 1)
                    }
                }
            }

            if (!endCountdownCancelled && !relatedLoading) {
                Text(
                    text = "取消自动跳转",
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { endCountdownCancelled = true }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }
}
