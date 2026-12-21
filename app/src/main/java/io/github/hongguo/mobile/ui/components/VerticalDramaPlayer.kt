// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.ui.components

import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.hongguo.mobile.R
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import io.github.hongguo.mobile.core.FullscreenButtonAnchor
import io.github.hongguo.mobile.core.computeFullscreenButtonPlacement
import io.github.hongguo.mobile.core.computeVideoViewportSize
import io.github.hongguo.mobile.core.friendlyPlaybackError
import io.github.hongguo.mobile.player.ExoPlayerPool
import io.github.hongguo.mobile.player.MediaCacheManager
import io.github.hongguo.mobile.player.PlaybackRemoteCommand
import io.github.hongguo.mobile.player.PlayerPageRole
import io.github.hongguo.mobile.player.ResolvedMediaSource
import io.github.hongguo.mobile.player.ScreenWakeController
import io.github.hongguo.mobile.ui.theme.CoralRed
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class FullscreenGestureMode { NONE, SEEK, BRIGHTNESS, VOLUME, EPISODE_SWITCH }

internal enum class FullscreenVerticalZone { LEFT_BRIGHTNESS, CENTER_EPISODE, RIGHT_VOLUME }

internal enum class FullscreenEpisodeSwipeAction {
    NONE,
    PREVIEW_PREV,
    PREVIEW_NEXT,
    COMMIT_PREV,
    COMMIT_NEXT,
    BOUNDARY_FIRST,
    BOUNDARY_LAST
}

internal fun resolveFullscreenVerticalZone(
    startX: Float,
    widthPx: Float,
    episodeSwipeEnabled: Boolean
): FullscreenVerticalZone {
    if (widthPx <= 0f) return FullscreenVerticalZone.LEFT_BRIGHTNESS
    val ratio = (startX / widthPx).coerceIn(0f, 1f)
    if (!episodeSwipeEnabled) {
        return if (ratio < 0.5f) FullscreenVerticalZone.LEFT_BRIGHTNESS else FullscreenVerticalZone.RIGHT_VOLUME
    }
    return when {
        ratio < 0.30f -> FullscreenVerticalZone.LEFT_BRIGHTNESS
        ratio > 0.70f -> FullscreenVerticalZone.RIGHT_VOLUME
        else -> FullscreenVerticalZone.CENTER_EPISODE
    }
}

internal fun resolveFullscreenVerticalSwipeAction(
    totalDy: Float,
    thresholdPx: Float,
    minPreviewPx: Float,
    canPrev: Boolean,
    canNext: Boolean
): FullscreenEpisodeSwipeAction {
    if (abs(totalDy) < minPreviewPx) return FullscreenEpisodeSwipeAction.NONE
    val wantNext = totalDy < 0f
    if (wantNext) {
        if (!canNext) return FullscreenEpisodeSwipeAction.BOUNDARY_LAST
        return if (abs(totalDy) >= thresholdPx) FullscreenEpisodeSwipeAction.COMMIT_NEXT else FullscreenEpisodeSwipeAction.PREVIEW_NEXT
    }
    if (!canPrev) return FullscreenEpisodeSwipeAction.BOUNDARY_FIRST
    return if (abs(totalDy) >= thresholdPx) FullscreenEpisodeSwipeAction.COMMIT_PREV else FullscreenEpisodeSwipeAction.PREVIEW_PREV
}

internal fun shouldShowFullscreenControls(
    isInPipMode: Boolean,
    isFullscreen: Boolean,
    isScreenLocked: Boolean,
    fullscreenHudVisible: Boolean,
    isUserPaused: Boolean,
    isScrubbing: Boolean,
    hasError: Boolean
): Boolean {
    if (isInPipMode) return false
    if (!isFullscreen) return true
    if (isScreenLocked) return false
    return fullscreenHudVisible || isUserPaused || isScrubbing || hasError
}

internal fun shouldShowEpisodeSeekBar(
    isInPipMode: Boolean,
    showSeekBar: Boolean,
    durationMs: Long,
    controlsVisibleInFullscreen: Boolean,
    isScrubbing: Boolean
): Boolean {
    if (isInPipMode || durationMs <= 0L) return false
    return (showSeekBar && controlsVisibleInFullscreen) || isScrubbing
}

internal fun shouldShowEpisodeSwitchBadge(
    isInPipMode: Boolean,
    totalEpisodes: Int,
    currentEpisodeIndex: Int,
    hasPlayableMedia: Boolean,
    topControlsVisible: Boolean,
    episodeChangePulseVisible: Boolean
): Boolean {
    if (isInPipMode || !hasPlayableMedia || topControlsVisible || !episodeChangePulseVisible) return false
    return totalEpisodes > 0 && currentEpisodeIndex >= 1
}

internal fun shouldKeepPlaybackScreenOn(
    isActive: Boolean,
    isPlaying: Boolean,
    isBuffering: Boolean,
    isUserPaused: Boolean,
    hasError: Boolean,
    isInPipMode: Boolean
): Boolean {
    if (!isActive || isUserPaused || hasError || isInPipMode) return false
    return isPlaying || isBuffering
}

private data class SourcePrepKey(
    val cacheKey: String,
    val uri: String,
    val fallbackIndex: Int,
    val targetSeekMs: Long
)

@Stable
private class PlayerUiState(
    initialSleepTriggerCount: Int
) {
    var isPlaying by mutableStateOf(false)
    var isUserPaused by mutableStateOf(false)
    var isBuffering by mutableStateOf(false)
    var showMidBuffering by mutableStateOf(false)
    var showSlowNetworkHint by mutableStateOf(false)
    var isLongPressing by mutableStateOf(false)
    var localScreenLocked by mutableStateOf(false)
    var lockHintVisible by mutableStateOf(false)
    var localFullscreenHudVisible by mutableStateOf(true)
    var fullscreenHudPulse by mutableIntStateOf(0)
    var playerError by mutableStateOf<String?>(null)
    var currentPosMs by mutableLongStateOf(0L)
    var bufferedPosMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var fallbackResumePosMs by mutableLongStateOf(0L)
    var seekUiLockUntilMs by mutableLongStateOf(0L)
    var isScrubbing by mutableStateOf(false)
    var scrubFraction by mutableFloatStateOf(0f)
    var firstFrameRendered by mutableStateOf(false)
    var videoWidth by mutableIntStateOf(0)
    var videoHeight by mutableIntStateOf(0)
    var videoPixelRatio by mutableFloatStateOf(1f)
    var fallbackIndex by mutableIntStateOf(0)
    var gestureHudState by mutableStateOf(GestureHudState())
    var playerViewRef: PlayerView? = null
    var preparedSourceKey: SourcePrepKey? = null
    var prepareRetryTick by mutableIntStateOf(0)
    var lastHandledSleepTrigger: Int = initialSleepTriggerCount
    var showEpisodeBadgePulse by mutableStateOf(false)
}

@Stable
private class PlayerLatestProps {
    var mediaSource: ResolvedMediaSource? = null
    var activeSource: ResolvedMediaSource? = null
    var isActive: Boolean = false
    var role: PlayerPageRole = PlayerPageRole.INACTIVE
    var isScreenLocked: Boolean = false
    var fullscreenHudVisible: Boolean = true
    var onFullscreenHudVisibleChange: ((Boolean) -> Unit)? = null
    var onFullscreenLockedChange: ((Boolean) -> Unit)? = null
    var onFlushProgress: () -> Unit = {}
    var backgroundAudio: Boolean = false
    var inPip: Boolean = false
    var onVideoAspect: (Int, Int) -> Unit = { _, _ -> }
    var onEnded: () -> Unit = {}
    var onProgressUpdate: (Long, Long) -> Unit = { _, _ -> }
    var onBufferedAheadUpdate: ((Long) -> Unit)? = null
    var canAutoRecover: Boolean = false
    var onAutoRecover: (() -> Unit)? = null
    var onRevealHudTransient: () -> Unit = {}
    var onPlaybackPlayingChange: (Boolean) -> Unit = {}
    var onUserPausedChange: (Boolean) -> Unit = {}
    var onQuickDowngrade: (() -> Unit)? = null
    var topControlsVisible: Boolean = false
    var controlsVisibleInFullscreen: Boolean = false
    var sleepVolumeMultiplier: Float = 1.0f
    var onSwipePrevEpisode: (() -> Unit)? = null
    var onSwipeNextEpisode: (() -> Unit)? = null
}

@OptIn(UnstableApi::class)
@Composable
fun VerticalDramaPlayer(
    mediaSource: ResolvedMediaSource?,
    isLoading: Boolean,
    errorMessage: String?,
    coverUrl: String,
    isActive: Boolean,
    initialPositionMs: Long,
    playbackSpeed: Float,
    mediaCache: MediaCacheManager,
    playerPool: ExoPlayerPool,
    fitModeFill: Boolean = false,
    isInPipMode: Boolean = false,
    backgroundAudioPlay: Boolean = false,
    sleepTriggerCount: Int = 0,
    onRetry: () -> Unit,
    onEnded: () -> Unit,
    onProgressUpdate: (positionMs: Long, durationMs: Long) -> Unit,
    onLongPressSpeedChange: (Boolean) -> Unit = {},
    onTapScreen: () -> Unit = {},
    isFullscreen: Boolean = false,
    onToggleFullscreen: (Boolean) -> Unit = {},
    onControlsVisibilityChange: (Boolean) -> Unit = {},
    fullscreenHudVisible: Boolean? = null,
    onFullscreenHudVisibleChange: ((Boolean) -> Unit)? = null,
    isFullscreenLocked: Boolean? = null,
    onFullscreenLockedChange: ((Boolean) -> Unit)? = null,
    onVideoAspectKnown: (width: Int, height: Int) -> Unit = { _, _ -> },
    onFlushProgress: () -> Unit = {},
    currentEpisodeIndex: Int = 1,
    totalEpisodes: Int = 0,
    topControlsVisible: Boolean = false,
    showSeekBar: Boolean = true,
    showFullscreenHint: Boolean = true,
    topSafeClearanceDp: Dp = 64.dp,
    bottomOverlayClearanceDp: Dp = 240.dp,
    replayTrigger: Int = 0,
    canAutoRecover: Boolean = false,
    onAutoRecover: (() -> Unit)? = null,
    onPlaybackPlayingChange: (Boolean) -> Unit = {},
    remoteCommandTrigger: Pair<Int, PlaybackRemoteCommand>? = null,
    onUserPausedChange: (Boolean) -> Unit = {},
    canDowngradeQuality: Boolean = false,
    onQuickDowngradeQuality: (() -> Unit)? = null,
    sleepVolumeMultiplier: Float = 1.0f,
    skipEndingSec: Int = 0,
    showAutoCleanProgressLine: Boolean = true,
    screenWakeController: ScreenWakeController? = null,
    onRevealHudTransient: () -> Unit = {},
    isWarmStandby: Boolean = false,
    onBufferedAheadUpdate: ((Long) -> Unit)? = null,
    enableFullscreenEpisodeSwipe: Boolean = false,
    onSwipePrevEpisode: (() -> Unit)? = null,
    onSwipeNextEpisode: (() -> Unit)? = null,
    swipePrevLabel: String = "上一集",
    swipeNextLabel: String = "下一集",
    swipeFirstLabel: String = "已是第一集",
    swipeLastLabel: String = "已是最后一集",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    val ui = remember(context) { PlayerUiState(sleepTriggerCount) }
    val latest = remember { PlayerLatestProps() }

    remember(isFullscreen) {
        ui.localScreenLocked = false
        ui.lockHintVisible = false
        ui.localFullscreenHudVisible = true
        Unit
    }
    remember(mediaSource) {
        ui.fallbackResumePosMs = 0L
        ui.fallbackIndex = 0
        Unit
    }

    val isScreenLocked = isFullscreenLocked ?: ui.localScreenLocked
    val effectiveFullscreenHudVisible = fullscreenHudVisible ?: ui.localFullscreenHudVisible
    val activeSource = remember(mediaSource, ui.fallbackIndex) {
        if (mediaSource == null) null
        else if (ui.fallbackIndex == 0) mediaSource
        else mediaSource.fallbackSources.getOrNull(ui.fallbackIndex - 1)
    }
    val controlsVisibleInFullscreen = shouldShowFullscreenControls(
        isInPipMode = isInPipMode,
        isFullscreen = isFullscreen,
        isScreenLocked = isScreenLocked,
        fullscreenHudVisible = effectiveFullscreenHudVisible,
        isUserPaused = ui.isUserPaused,
        isScrubbing = ui.isScrubbing,
        hasError = ui.playerError != null || errorMessage != null
    )
    val role = when {
        isActive -> PlayerPageRole.ACTIVE
        isWarmStandby -> PlayerPageRole.HOT_STANDBY
        else -> PlayerPageRole.INACTIVE
    }
    latest.mediaSource = mediaSource
    latest.activeSource = activeSource
    latest.isActive = isActive
    latest.role = role
    latest.isScreenLocked = isScreenLocked
    latest.fullscreenHudVisible = effectiveFullscreenHudVisible
    latest.onFullscreenHudVisibleChange = onFullscreenHudVisibleChange
    latest.onFullscreenLockedChange = onFullscreenLockedChange
    latest.onFlushProgress = onFlushProgress
    latest.backgroundAudio = backgroundAudioPlay
    latest.inPip = isInPipMode
    latest.onVideoAspect = onVideoAspectKnown
    latest.onEnded = onEnded
    latest.onProgressUpdate = onProgressUpdate
    latest.onBufferedAheadUpdate = onBufferedAheadUpdate
    latest.canAutoRecover = canAutoRecover
    latest.onAutoRecover = onAutoRecover
    latest.onRevealHudTransient = onRevealHudTransient
    latest.onPlaybackPlayingChange = onPlaybackPlayingChange
    latest.onUserPausedChange = onUserPausedChange
    latest.onQuickDowngrade = onQuickDowngradeQuality
    latest.topControlsVisible = topControlsVisible
    latest.controlsVisibleInFullscreen = controlsVisibleInFullscreen
    latest.sleepVolumeMultiplier = sleepVolumeMultiplier
    latest.onSwipePrevEpisode = onSwipePrevEpisode
    latest.onSwipeNextEpisode = onSwipeNextEpisode

    val canShowEpisodeBadge = !isInPipMode && totalEpisodes > 0 && currentEpisodeIndex >= 1 && mediaSource != null && ui.playerError == null

    LaunchedEffect(topControlsVisible) {
        if (topControlsVisible) {
            ui.showEpisodeBadgePulse = false
        }
    }
    LaunchedEffect(isActive, currentEpisodeIndex, totalEpisodes, canShowEpisodeBadge) {
        if (isActive && canShowEpisodeBadge && !latest.topControlsVisible) {
            ui.showEpisodeBadgePulse = true
            delay(10_000L)
            ui.showEpisodeBadgePulse = false
        } else {
            ui.showEpisodeBadgePulse = false
        }
    }

    fun updateFullscreenHudVisible(visible: Boolean) {
        val cb = latest.onFullscreenHudVisibleChange
        if (cb != null) cb(visible) else ui.localFullscreenHudVisible = visible
    }

    fun updateScreenLocked(locked: Boolean) {
        val cb = latest.onFullscreenLockedChange
        if (cb != null) cb(locked) else ui.localScreenLocked = locked
    }

    LaunchedEffect(ui.lockHintVisible, isScreenLocked) {
        if (ui.lockHintVisible && isScreenLocked) {
            delay(3000L)
            ui.lockHintVisible = false
        }
    }

    LaunchedEffect(
        isActive,
        isFullscreen,
        effectiveFullscreenHudVisible,
        ui.isPlaying,
        ui.isUserPaused,
        ui.isScrubbing,
        isScreenLocked,
        ui.fullscreenHudPulse
    ) {
        if (isActive && isFullscreen && effectiveFullscreenHudVisible && ui.isPlaying && !ui.isUserPaused && !ui.isScrubbing && !isScreenLocked) {
            delay(3500L)
            updateFullscreenHudVisible(false)
        }
    }

    LaunchedEffect(mediaSource, ui.isBuffering, ui.isUserPaused, ui.playerError, ui.firstFrameRendered) {
        if (mediaSource != null && ui.isBuffering && !ui.isUserPaused && ui.playerError == null && ui.firstFrameRendered) {
            delay(300L)
            ui.showMidBuffering = true
        } else {
            ui.showMidBuffering = false
        }
    }

    LaunchedEffect(mediaSource, ui.isBuffering, ui.isUserPaused, ui.playerError, canDowngradeQuality) {
        if (mediaSource != null && ui.isBuffering && !ui.isUserPaused && ui.playerError == null && canDowngradeQuality && latest.onQuickDowngrade != null) {
            delay(5_000L)
            ui.showSlowNetworkHint = true
        } else {
            ui.showSlowNetworkHint = false
        }
    }

    LaunchedEffect(ui.isUserPaused, isActive) {
        latest.onUserPausedChange(isActive && ui.isUserPaused)
    }

    val isLandscapeVideo = (ui.videoWidth * ui.videoPixelRatio) > ui.videoHeight && ui.videoHeight > 0

    val exoPlayer = remember(context) { playerPool.acquire(context) }

    LaunchedEffect(replayTrigger) {
        if (replayTrigger > 0 && activeSource != null) {
            ui.playerError = null
            ui.isUserPaused = false
            exoPlayer.seekTo(0L)
            ui.currentPosMs = 0L
            ui.seekUiLockUntilMs = System.currentTimeMillis() + 400L
            if (isActive && playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                exoPlayer.playWhenReady = true
                exoPlayer.play()
            } else {
                exoPlayer.playWhenReady = false
            }
        }
    }

    LaunchedEffect(remoteCommandTrigger) {
        val cmd = remoteCommandTrigger?.second ?: return@LaunchedEffect
        if (!isActive || activeSource == null || ui.playerError != null) return@LaunchedEffect
        when (cmd) {
            PlaybackRemoteCommand.PLAY -> {
                if (exoPlayer.playbackState == Player.STATE_ENDED) {
                    exoPlayer.seekTo(0L)
                    ui.currentPosMs = 0L
                }
                ui.isUserPaused = false
                if (playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                }
            }
            PlaybackRemoteCommand.PAUSE, PlaybackRemoteCommand.STOP -> {
                ui.isUserPaused = true
                exoPlayer.playWhenReady = false
                playerPool.deactivatePlayer(exoPlayer)
                latest.onFlushProgress()
            }
            PlaybackRemoteCommand.TOGGLE_PLAY_PAUSE -> {
                if (exoPlayer.playbackState == Player.STATE_ENDED) {
                    exoPlayer.seekTo(0L)
                    ui.currentPosMs = 0L
                    ui.isUserPaused = false
                    if (playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                        exoPlayer.playWhenReady = true
                        exoPlayer.play()
                    }
                } else {
                    val shouldPlay = ui.isUserPaused || !exoPlayer.playWhenReady
                    ui.isUserPaused = !shouldPlay
                    if (shouldPlay && playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                        exoPlayer.playWhenReady = true
                        exoPlayer.play()
                    } else if (!shouldPlay) {
                        exoPlayer.playWhenReady = false
                        playerPool.deactivatePlayer(exoPlayer)
                        latest.onFlushProgress()
                    }
                }
            }
            is PlaybackRemoteCommand.SeekTo -> {
                val dur = ui.durationMs.coerceAtLeast(exoPlayer.duration.coerceAtLeast(0L))
                val target = if (dur > 0L) cmd.positionMs.coerceIn(0L, dur) else cmd.positionMs.coerceAtLeast(0L)
                exoPlayer.seekTo(target)
                ui.currentPosMs = target
                ui.seekUiLockUntilMs = System.currentTimeMillis() + 400L
                latest.onFlushProgress()
            }
            PlaybackRemoteCommand.NEXT_EPISODE, PlaybackRemoteCommand.PREVIOUS_EPISODE -> Unit
        }
    }

    LaunchedEffect(sleepTriggerCount) {
        if (sleepTriggerCount > ui.lastHandledSleepTrigger) {
            ui.lastHandledSleepTrigger = sleepTriggerCount
            if (isActive && mediaSource != null) {
                ui.isUserPaused = true
                exoPlayer.playWhenReady = false
                playerPool.deactivatePlayer(exoPlayer)
                latest.onFlushProgress()
            }
        }
    }

    val shouldPrepare = role != PlayerPageRole.INACTIVE && activeSource != null
    LaunchedEffect(shouldPrepare, activeSource, ui.fallbackIndex, initialPositionMs, ui.prepareRetryTick) {
        val prepSource = if (shouldPrepare) activeSource else null
        if (prepSource == null) {
            ui.isLongPressing = false
            onLongPressSpeedChange(false)
            ui.isUserPaused = false
            ui.firstFrameRendered = false
            ui.isPlaying = false
            ui.isBuffering = false
            ui.videoWidth = 0
            ui.videoHeight = 0
            ui.videoPixelRatio = 1f
            ui.playerError = null
            ui.preparedSourceKey = null
            playerPool.deactivatePlayer(exoPlayer, deferAbandon = true)
            playerPool.setStandbyMode(exoPlayer, false)
            ui.playerViewRef?.player = null
            exoPlayer.playWhenReady = false
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            exoPlayer.clearVideoSurface()
            exoPlayer.setAudioAttributes(ExoPlayerPool.MEDIA_AUDIO_ATTRIBUTES, false)
            latest.onPlaybackPlayingChange(false)
            latest.onUserPausedChange(false)
            latest.onFlushProgress()
            return@LaunchedEffect
        }

        val targetSeekMs = when {
            ui.fallbackIndex > 0 && ui.fallbackResumePosMs > 1000L -> ui.fallbackResumePosMs
            ui.fallbackIndex == 0 && initialPositionMs > 1000L -> initialPositionMs
            else -> 0L
        }
        val prepKey = SourcePrepKey(
            cacheKey = prepSource.cacheKey,
            uri = prepSource.uri.toString(),
            fallbackIndex = ui.fallbackIndex,
            targetSeekMs = targetSeekMs
        )
        val samePreparedAsset = ui.preparedSourceKey?.let {
            it.cacheKey == prepKey.cacheKey &&
                it.uri == prepKey.uri &&
                it.fallbackIndex == prepKey.fallbackIndex
        } == true
        if (samePreparedAsset && exoPlayer.playbackState != Player.STATE_IDLE) {
            return@LaunchedEffect
        }

        val isForegroundNow = latest.role == PlayerPageRole.ACTIVE
        ui.preparedSourceKey = prepKey
        ui.playerError = null
        if (ui.fallbackIndex == 0) {
            ui.firstFrameRendered = false
            ui.videoWidth = prepSource.width
            ui.videoHeight = prepSource.height
            ui.videoPixelRatio = 1f
            if (prepSource.width > 0 && prepSource.height > 0) {
                latest.onVideoAspect(prepSource.width, prepSource.height)
            }
        }
        ui.isUserPaused = false
        ui.bufferedPosMs = 0L

        playerPool.setStandbyMode(exoPlayer, !isForegroundNow)
        exoPlayer.setAudioAttributes(ExoPlayerPool.MEDIA_AUDIO_ATTRIBUTES, false)
        if (!isForegroundNow) {
            exoPlayer.volume = 0f
        }

        val dataSourceFactory = mediaCache.createPlaybackDataSourceFactory(
            source = prepSource,
            isForeground = isForegroundNow
        )
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        val item = MediaItem.Builder()
            .setUri(prepSource.uri)
            .apply {
                if (prepSource.cacheKey.isNotEmpty()) {
                    setCustomCacheKey(prepSource.cacheKey)
                }
            }
            .build()
        exoPlayer.setMediaSource(mediaSourceFactory.createMediaSource(item))
        if (targetSeekMs > 1000L) {
            exoPlayer.seekTo(targetSeekMs)
            ui.currentPosMs = targetSeekMs
            ui.seekUiLockUntilMs = System.currentTimeMillis() + 400L
        } else {
            ui.currentPosMs = 0L
        }
        ui.playerViewRef?.let { pv ->
            if (pv.player !== exoPlayer) pv.player = exoPlayer
        }
        val shouldPlayNow = isForegroundNow && !ui.isUserPaused &&
            playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)
        exoPlayer.playWhenReady = shouldPlayNow
        exoPlayer.prepare()
        if (shouldPlayNow) {
            exoPlayer.play()
        }
    }

    LaunchedEffect(role, ui.isUserPaused, activeSource) {
        if (role == PlayerPageRole.INACTIVE || activeSource == null) return@LaunchedEffect
        val isStandby = role == PlayerPageRole.HOT_STANDBY
        exoPlayer.setAudioAttributes(ExoPlayerPool.MEDIA_AUDIO_ATTRIBUTES, false)

        if (role == PlayerPageRole.ACTIVE) {
            playerPool.setStandbyMode(exoPlayer, false)
            if (activeSource.cacheKey.isNotBlank()) {
                mediaCache.cancelBackgroundWriters(activeSource.cacheKey)
            }
            ui.playerViewRef?.let { pv ->
                if (pv.player !== exoPlayer) pv.player = exoPlayer
            }
            if (!ui.isUserPaused && ui.playerError == null) {
                if (exoPlayer.playbackState == Player.STATE_IDLE) {
                    if (ui.preparedSourceKey == null) {
                        ui.prepareRetryTick++
                        return@LaunchedEffect
                    }
                    exoPlayer.prepare()
                }
                if (exoPlayer.playbackState == Player.STATE_ENDED) {
                    exoPlayer.seekTo(0L)
                    ui.currentPosMs = 0L
                }
                val focusOk = playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)
                exoPlayer.playWhenReady = focusOk
                if (focusOk && exoPlayer.playbackState == Player.STATE_READY && !exoPlayer.isPlaying) {
                    exoPlayer.play()
                }
            } else {
                exoPlayer.playWhenReady = false
                playerPool.deactivatePlayer(exoPlayer)
            }
            latest.onPlaybackPlayingChange(exoPlayer.isPlaying)
        } else {
            ui.isLongPressing = false
            onLongPressSpeedChange(false)
            ui.isUserPaused = false
            playerPool.setStandbyMode(exoPlayer, isStandby)
            exoPlayer.volume = 0f
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
            playerPool.deactivatePlayer(exoPlayer, deferAbandon = true)
            latest.onPlaybackPlayingChange(false)
            latest.onUserPausedChange(false)
            latest.onFlushProgress()
        }
    }

    LaunchedEffect(sleepVolumeMultiplier, role) {
        if (role == PlayerPageRole.ACTIVE) {
            playerPool.updateActiveVolume(exoPlayer, sleepVolumeMultiplier)
        } else {
            exoPlayer.volume = 0f
        }
    }

    val longPressSpeedTarget = if (playbackSpeed >= 2.0f) 3.0f else 2.0f
    LaunchedEffect(playbackSpeed, ui.isLongPressing) {
        val targetSpeed = if (ui.isLongPressing) longPressSpeedTarget else playbackSpeed
        exoPlayer.playbackParameters = PlaybackParameters(targetSpeed)
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                ui.isPlaying = playing
                if (latest.isActive) {
                    latest.onPlaybackPlayingChange(playing)
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (latest.isActive && !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                    ui.isUserPaused = true
                }
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) {
                    val rotated = size.unappliedRotationDegrees == 90 || size.unappliedRotationDegrees == 270
                    val effW = if (rotated) size.height else size.width
                    val effH = if (rotated) size.width else size.height
                    ui.videoWidth = effW
                    ui.videoHeight = effH
                    ui.videoPixelRatio = if (size.pixelWidthHeightRatio > 0f) size.pixelWidthHeightRatio else 1f
                    latest.onVideoAspect(effW, effH)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                ui.isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    ui.durationMs = exoPlayer.duration.coerceAtLeast(0L)
                    if (latest.role == PlayerPageRole.ACTIVE &&
                        !ui.isUserPaused &&
                        ui.playerError == null &&
                        playerPool.isAudioFocusOwner(exoPlayer) &&
                        (!exoPlayer.playWhenReady || !exoPlayer.isPlaying)
                    ) {
                        exoPlayer.playWhenReady = true
                        exoPlayer.play()
                    }
                } else if (playbackState == Player.STATE_ENDED && latest.isActive) {
                    val endedDur = exoPlayer.duration.coerceAtLeast(0L)
                    latest.onProgressUpdate(endedDur, endedDur)
                    latest.onFlushProgress()
                    latest.onEnded()
                }
            }

            override fun onRenderedFirstFrame() {
                ui.firstFrameRendered = true
            }

            override fun onPlayerError(error: PlaybackException) {
                val isDecoderErr = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
                val maxFallbacks = latest.mediaSource?.fallbackSources?.size ?: 0
                if (!latest.isActive) {
                    if (isDecoderErr) {
                        playerPool.markHotStandbyDecoderUnsupported()
                        ui.preparedSourceKey = null
                    } else if (ui.fallbackIndex < maxFallbacks) {
                        ui.fallbackIndex += 1
                    } else {
                        ui.preparedSourceKey = null
                    }
                    return
                }
                if (isDecoderErr && playerPool.hotStandbySupported.value) {
                    playerPool.markHotStandbyDecoderUnsupported()
                }
                if (ui.fallbackIndex < maxFallbacks) {
                    ui.fallbackResumePosMs = maxOf(
                        ui.fallbackResumePosMs,
                        exoPlayer.currentPosition.coerceAtLeast(ui.currentPosMs)
                    )
                    ui.fallbackIndex += 1
                } else if (latest.canAutoRecover && latest.onAutoRecover != null) {
                    latest.onAutoRecover?.invoke()
                } else {
                    ui.playerError = friendlyPlaybackError(error.errorCode, error.errorCodeName)
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            latest.onUserPausedChange(false)
            latest.onPlaybackPlayingChange(false)
            latest.onFlushProgress()
            ui.playerViewRef?.player = null
            ui.playerViewRef = null
            exoPlayer.removeListener(listener)
            playerPool.release(exoPlayer)
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    latest.onFlushProgress()
                }
                Lifecycle.Event.ON_STOP -> {
                    latest.onFlushProgress()
                    if (!latest.backgroundAudio && !latest.inPip) {
                        exoPlayer.pause()
                        playerPool.deactivatePlayer(exoPlayer)
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (latest.isActive &&
                        !ui.isUserPaused &&
                        latest.activeSource != null &&
                        ui.playerError == null
                    ) {
                        ui.playerViewRef?.let { pv ->
                            if (pv.player !== exoPlayer) pv.player = exoPlayer
                        }
                        if (exoPlayer.playbackState == Player.STATE_IDLE) {
                            exoPlayer.prepare()
                        }
                        if (exoPlayer.playbackState == Player.STATE_ENDED) {
                            exoPlayer.seekTo(0L)
                            ui.currentPosMs = 0L
                        }
                        if (playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                            exoPlayer.playWhenReady = true
                            exoPlayer.play()
                        }
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isActive, exoPlayer, activeSource, skipEndingSec) {
        var ticks = 0
        var skipEndingTriggered = false
        while (isActive && activeSource != null) {
            if (!ui.isScrubbing) {
                if (System.currentTimeMillis() >= ui.seekUiLockUntilMs) {
                    ui.currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                }
                ui.bufferedPosMs = exoPlayer.bufferedPosition.coerceAtLeast(0L)
                val aheadMs = (ui.bufferedPosMs - ui.currentPosMs).coerceAtLeast(0L)
                latest.onBufferedAheadUpdate?.invoke(aheadMs)
                val dur = exoPlayer.duration
                if (dur > 0L) ui.durationMs = dur
                if (exoPlayer.isPlaying &&
                    exoPlayer.playbackState == Player.STATE_READY &&
                    !ui.firstFrameRendered
                ) {
                    val pv = ui.playerViewRef
                    if (pv != null && pv.player !== exoPlayer) {
                        pv.player = exoPlayer
                    } else if (ui.currentPosMs >= 120L && ui.videoWidth > 0) {
                        val tv = pv?.videoSurfaceView as? TextureView
                        if (tv == null || tv.isAvailable) {
                            ui.firstFrameRendered = true
                        }
                    }
                }
                if (++ticks % 4 == 0 && ui.currentPosMs > 0L) {
                    latest.onProgressUpdate(ui.currentPosMs, ui.durationMs)
                }
                if (!skipEndingTriggered &&
                    skipEndingSec > 0 &&
                    ui.durationMs > 20_000L &&
                    ui.isPlaying &&
                    exoPlayer.playbackState == Player.STATE_READY &&
                    (ui.durationMs - ui.currentPosMs) in 0L..(skipEndingSec * 1000L)
                ) {
                    skipEndingTriggered = true
                    latest.onProgressUpdate(ui.durationMs, ui.durationMs)
                    latest.onFlushProgress()
                    latest.onEnded()
                }
            }
            delay(250L)
        }
    }

    LaunchedEffect(isActive, controlsVisibleInFullscreen, isFullscreen) {
        if (isActive) {
            onControlsVisibilityChange(controlsVisibleInFullscreen)
        }
    }

    val cropToFill = fitModeFill && !isLandscapeVideo && !isFullscreen
    val desiredResizeMode = if (cropToFill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
    val shouldKeepScreenOn = shouldKeepPlaybackScreenOn(
        isActive = isActive,
        isPlaying = ui.isPlaying,
        isBuffering = ui.isBuffering,
        isUserPaused = ui.isUserPaused,
        hasError = ui.playerError != null || errorMessage != null,
        isInPipMode = isInPipMode
    )
    val wakeToken = remember { "vdp_${System.nanoTime()}" }
    DisposableEffect(screenWakeController, wakeToken, shouldKeepScreenOn) {
        screenWakeController?.setActive(wakeToken, shouldKeepScreenOn)
        onDispose {
            screenWakeController?.setActive(wakeToken, false)
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .pointerInput(mediaSource, isActive, isFullscreen, isInPipMode) {
                detectTapGestures(
                    onTap = { tapOffset ->
                        if (isInPipMode) return@detectTapGestures
                        if (isFullscreen && latest.isScreenLocked) {
                            ui.lockHintVisible = !ui.lockHintVisible
                            return@detectTapGestures
                        }
                        if (isFullscreen) {
                            val nextHud = !latest.fullscreenHudVisible
                            updateFullscreenHudVisible(nextHud)
                            if (nextHud) ui.fullscreenHudPulse++
                            onTapScreen()
                            return@detectTapGestures
                        }
                        val topRevealZonePx = with(density) { (topSafeClearanceDp + 56.dp).toPx() }
                        if (!latest.topControlsVisible && tapOffset.y <= topRevealZonePx) {
                            latest.onRevealHudTransient()
                            return@detectTapGestures
                        }
                        if (latest.isActive && mediaSource != null && ui.playerError == null) {
                            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                                exoPlayer.seekTo(0L)
                                ui.currentPosMs = 0L
                                ui.seekUiLockUntilMs = System.currentTimeMillis() + 400L
                                ui.isUserPaused = false
                                if (playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                                    exoPlayer.playWhenReady = true
                                    exoPlayer.play()
                                }
                            } else {
                                val shouldPlay = ui.isUserPaused || !exoPlayer.playWhenReady
                                ui.isUserPaused = !shouldPlay
                                if (shouldPlay && playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                                    exoPlayer.playWhenReady = true
                                    exoPlayer.play()
                                } else if (!shouldPlay) {
                                    exoPlayer.playWhenReady = false
                                    playerPool.deactivatePlayer(exoPlayer)
                                    latest.onFlushProgress()
                                }
                            }
                        }
                        onTapScreen()
                    },
                    onDoubleTap = if (isFullscreen) {
                        {
                            if (latest.isActive && !isInPipMode && !latest.isScreenLocked && mediaSource != null && ui.playerError == null) {
                                val shouldPlay = ui.isUserPaused || !exoPlayer.playWhenReady
                                ui.isUserPaused = !shouldPlay
                                if (shouldPlay && playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                                    exoPlayer.playWhenReady = true
                                    exoPlayer.play()
                                } else if (!shouldPlay) {
                                    exoPlayer.playWhenReady = false
                                    playerPool.deactivatePlayer(exoPlayer)
                                    latest.onFlushProgress()
                                }
                                updateFullscreenHudVisible(true)
                                ui.fullscreenHudPulse++
                            }
                        }
                    } else null,
                    onLongPress = {
                        if (isFullscreen && latest.isScreenLocked) return@detectTapGestures
                        if (mediaSource != null && isActive) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            ui.isLongPressing = true
                            onLongPressSpeedChange(true)
                        }
                    },
                    onPress = {
                        try {
                            awaitRelease()
                        } finally {
                            if (ui.isLongPressing) {
                                ui.isLongPressing = false
                                onLongPressSpeedChange(false)
                            }
                        }
                    }
                )
            }
    ) {
        val containerW = maxWidth
        val containerH = maxHeight
        val density = LocalDensity.current
        val boxWpx = with(density) { containerW.toPx() }.coerceAtLeast(1f)
        val boxHpx = with(density) { containerH.toPx() }.coerceAtLeast(1f)

        PlayerVideoSurface(
            shouldMount = shouldPrepare,
            exoPlayer = exoPlayer,
            desiredResizeMode = desiredResizeMode,
            onPlayerViewRef = { ui.playerViewRef = it }
        )

        if (!isFullscreen && !isScreenLocked && !isInPipMode && mediaSource != null && ui.playerError == null && ui.durationMs > 0L) {
            PortraitSeekGestureLayer(
                mediaSource = mediaSource,
                boxWpx = boxWpx,
                boxHpx = boxHpx,
                latestCurrentPosMs = ui.currentPosMs,
                latestDurationMs = ui.durationMs,
                onScrubFractionChange = { f ->
                    ui.isScrubbing = true
                    ui.scrubFraction = f
                },
                onHudStateChange = { ui.gestureHudState = it },
                onCommitSeek = { targetMs ->
                    exoPlayer.seekTo(targetMs)
                    ui.currentPosMs = targetMs
                    ui.seekUiLockUntilMs = System.currentTimeMillis() + 400L
                    ui.isScrubbing = false
                },
                onCancelSeek = {
                    if (ui.isScrubbing) ui.isScrubbing = false
                }
            )
        }

        if (isFullscreen && !isScreenLocked && !isInPipMode && mediaSource != null && ui.playerError == null) {
            FullscreenGestureLayer(
                mediaSource = mediaSource,
                boxWpx = boxWpx,
                boxHpx = boxHpx,
                audioManager = audioManager,
                latestControlsVisible = latest.controlsVisibleInFullscreen,
                latestCurrentPosMs = ui.currentPosMs,
                latestDurationMs = ui.durationMs,
                episodeSwipeEnabled = enableFullscreenEpisodeSwipe,
                canSwipePrev = onSwipePrevEpisode != null,
                canSwipeNext = onSwipeNextEpisode != null,
                swipePrevLabel = swipePrevLabel,
                swipeNextLabel = swipeNextLabel,
                swipeFirstLabel = swipeFirstLabel,
                swipeLastLabel = swipeLastLabel,
                onCommitSwipePrev = { latest.onSwipePrevEpisode?.invoke() },
                onCommitSwipeNext = { latest.onSwipeNextEpisode?.invoke() },
                onScrubFractionChange = { f ->
                    ui.isScrubbing = true
                    ui.scrubFraction = f
                },
                onHudStateChange = { ui.gestureHudState = it },
                onCommitSeek = { targetMs ->
                    exoPlayer.seekTo(targetMs)
                    ui.currentPosMs = targetMs
                    ui.seekUiLockUntilMs = System.currentTimeMillis() + 400L
                    ui.isScrubbing = false
                },
                onCancelSeek = {
                    if (ui.isScrubbing) ui.isScrubbing = false
                }
            )
        }

        val coverAlpha by animateFloatAsState(
            targetValue = if (ui.firstFrameRendered) 0f else 1f,
            animationSpec = tween(durationMillis = 60),
            label = "coverFade"
        )
        if (coverAlpha > 0.01f && coverUrl.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = coverAlpha }
            ) {
                AsyncImage(
                    model = coverUrl,
                    contentDescription = null,
                    contentScale = if (cropToFill) ContentScale.Crop else ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.28f))
                )
            }
        }

        if (isActive && (isLoading || (mediaSource != null && ui.isBuffering && !ui.firstFrameRendered && ui.playerError == null) || ui.showMidBuffering)) {
            CircularProgressIndicator(
                color = CoralRed,
                strokeWidth = 3.dp,
                modifier = Modifier
                    .size(44.dp)
                    .align(Alignment.Center)
            )
        }

        if (!isInPipMode && ui.showSlowNetworkHint && latest.onQuickDowngrade != null && ui.playerError == null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 86.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .border(0.8.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(18.dp))
                    .clickable {
                        ui.showSlowNetworkHint = false
                        latest.onQuickDowngrade?.invoke()
                    }
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text(
                    text = "网络较慢 · 切换 480P 流畅播",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        val showCenterOverlay = if (isFullscreen) {
            !isInPipMode && !isScreenLocked && controlsVisibleInFullscreen && !isLoading &&
                !(ui.isBuffering && !ui.isUserPaused && !ui.firstFrameRendered) &&
                ui.playerError == null && mediaSource != null
        } else {
            !isInPipMode && ui.isUserPaused && !isLoading && ui.playerError == null && mediaSource != null
        }
        val showPlay = ui.isUserPaused || (!ui.isPlaying && !ui.isBuffering)
        PlayerCenterPlayPauseOverlay(
            isFullscreen = isFullscreen,
            visible = showCenterOverlay,
            showPlayIcon = showPlay,
            onToggleFullscreenPlay = {
                if (!latest.isActive) return@PlayerCenterPlayPauseOverlay
                if (exoPlayer.playbackState == Player.STATE_ENDED) {
                    exoPlayer.seekTo(0L)
                    ui.currentPosMs = 0L
                    ui.seekUiLockUntilMs = System.currentTimeMillis() + 400L
                    ui.isUserPaused = false
                    if (playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                        exoPlayer.playWhenReady = true
                        exoPlayer.play()
                    }
                } else {
                    ui.isUserPaused = !showPlay
                    if (showPlay && playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                        exoPlayer.playWhenReady = true
                        exoPlayer.play()
                    } else if (!showPlay) {
                        exoPlayer.playWhenReady = false
                        playerPool.deactivatePlayer(exoPlayer)
                        latest.onFlushProgress()
                    }
                }
                ui.fullscreenHudPulse++
            },
            modifier = Modifier.align(Alignment.Center)
        )

        // "全屏观看" button placed without colliding with top bar or bottom overlay at any resolution
        if (!isInPipMode && isLandscapeVideo && !isFullscreen && showFullscreenHint && mediaSource != null && ui.playerError == null) {
            val fitViewport = computeVideoViewportSize(
                containerW = boxWpx,
                containerH = boxHpx,
                videoW = ui.videoWidth,
                videoH = ui.videoHeight,
                pixelRatio = ui.videoPixelRatio,
                cropToFill = false
            )
            val videoRenderedHDp = with(density) { fitViewport.heightPx.toDp() }
            val placement = computeFullscreenButtonPlacement(
                containerHDp = containerH.value,
                videoRenderedHDp = videoRenderedHDp.value,
                topBarClearanceDp = topSafeClearanceDp.value,
                bottomOverlayClearanceDp = bottomOverlayClearanceDp.value
            )
            val buttonModifier = when (placement.anchor) {
                FullscreenButtonAnchor.BELOW_VIDEO,
                FullscreenButtonAnchor.ABOVE_VIDEO -> Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = placement.topOffsetDp.dp)
                FullscreenButtonAnchor.INSIDE_VIDEO_TOP_END -> Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = placement.topOffsetDp.dp, end = 12.dp)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = buttonModifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF1F1F24).copy(alpha = 0.88f))
                    .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
                    .clickable { onToggleFullscreen(true) }
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Fullscreen,
                    contentDescription = "全屏观看",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "全屏观看",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Exit fullscreen button in landscape fullscreen mode
        if (!isInPipMode && isFullscreen && showFullscreenHint && controlsVisibleInFullscreen && !isScreenLocked) {
            IconButton(
                onClick = { onToggleFullscreen(false) },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp, bottom = 34.dp)
                    .size(40.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
            ) {
                Icon(Icons.Default.FullscreenExit, contentDescription = "退出全屏", tint = Color.White)
            }
        }

        // Fullscreen anti-misoperation lock / unlock button
        val showLockBtn = !isInPipMode && isFullscreen && (
            (isScreenLocked && ui.lockHintVisible) || (!isScreenLocked && controlsVisibleInFullscreen)
            )
        if (showLockBtn) {
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (isScreenLocked) {
                        updateScreenLocked(false)
                        ui.lockHintVisible = false
                        updateFullscreenHudVisible(true)
                        ui.fullscreenHudPulse++
                    } else {
                        updateScreenLocked(true)
                        ui.lockHintVisible = true
                        ui.isUserPaused = false
                        if (playerPool.activatePlayer(exoPlayer, latest.sleepVolumeMultiplier)) {
                            exoPlayer.playWhenReady = true
                            exoPlayer.play()
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 18.dp)
                    .size(42.dp)
                    .background(
                        if (isScreenLocked) CoralRed.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.5f),
                        CircleShape
                    )
            ) {
                Icon(
                    imageVector = if (isScreenLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                    contentDescription = if (isScreenLocked) "解锁屏幕" else "锁定屏幕防误触",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        if (!isInPipMode) {
            PlayerGestureHud(
                state = ui.gestureHudState,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        PlayerLongPressSpeedBadge(
            visible = !isInPipMode && ui.isLongPressing,
            isFullscreen = isFullscreen,
            speedMultiplier = longPressSpeedTarget,
            modifier = Modifier.align(Alignment.TopCenter)
        )

        val displayErr = ui.playerError ?: errorMessage
        if (displayErr != null && !isLoading) {
            PlayerErrorCard(
                displayErr = displayErr,
                onRetry = onRetry,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        val showEpisodeBadge = shouldShowEpisodeSwitchBadge(
            isInPipMode = isInPipMode,
            totalEpisodes = totalEpisodes,
            currentEpisodeIndex = currentEpisodeIndex,
            hasPlayableMedia = mediaSource != null && ui.playerError == null,
            topControlsVisible = topControlsVisible,
            episodeChangePulseVisible = ui.showEpisodeBadgePulse
        )
        PlayerEpisodeSwitchBadge(
            visible = showEpisodeBadge,
            isFullscreen = isFullscreen,
            currentEpisodeIndex = currentEpisodeIndex,
            totalEpisodes = totalEpisodes,
            modifier = Modifier.align(Alignment.TopStart)
        )

        val showFullSeekBar = shouldShowEpisodeSeekBar(
            isInPipMode = isInPipMode,
            showSeekBar = showSeekBar,
            durationMs = ui.durationMs,
            controlsVisibleInFullscreen = controlsVisibleInFullscreen,
            isScrubbing = ui.isScrubbing
        )
        if (showFullSeekBar) {
            val fraction = if (ui.isScrubbing) ui.scrubFraction else (ui.currentPosMs.toFloat() / ui.durationMs.toFloat()).coerceIn(0f, 1f)
            val bufferedFraction = (ui.bufferedPosMs.toFloat() / ui.durationMs.toFloat()).coerceIn(0f, 1f)
            ThinVideoProgressBar(
                fraction = fraction,
                bufferedFraction = bufferedFraction,
                touchEnabled = !isScreenLocked,
                isScrubbing = ui.isScrubbing,
                showTimeBar = ui.isUserPaused || isFullscreen,
                currentMs = if (ui.isScrubbing) (ui.scrubFraction * ui.durationMs).toLong() else ui.currentPosMs,
                durationMs = ui.durationMs,
                onScrubStart = { f ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    ui.isScrubbing = true
                    ui.scrubFraction = f
                    ui.fullscreenHudPulse++
                },
                onScrubChange = { f ->
                    ui.scrubFraction = f
                },
                onScrubEnd = { f ->
                    val targetMs = (f * ui.durationMs).toLong()
                    exoPlayer.seekTo(targetMs)
                    ui.currentPosMs = targetMs
                    ui.seekUiLockUntilMs = System.currentTimeMillis() + 400L
                    ui.isScrubbing = false
                    ui.fullscreenHudPulse++
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = if (isFullscreen) 24.dp else 12.dp, vertical = if (isFullscreen) 10.dp else 4.dp)
            )
        } else if (!isInPipMode && showAutoCleanProgressLine && !isFullscreen && ui.durationMs > 0L) {
            PlayerAutoCleanProgressLine(
                fraction = (ui.currentPosMs.toFloat() / ui.durationMs.toFloat()).coerceIn(0f, 1f),
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun androidx.compose.foundation.layout.BoxScope.PlayerVideoSurface(
    shouldMount: Boolean,
    exoPlayer: ExoPlayer,
    desiredResizeMode: Int,
    onPlayerViewRef: (PlayerView) -> Unit
) {
    if (shouldMount) {
        AndroidView(
            factory = { ctx ->
                val pv = LayoutInflater.from(ctx).inflate(R.layout.player_texture_view, null, false) as PlayerView
                pv.apply {
                    onPlayerViewRef(this)
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    resizeMode = desiredResizeMode
                    keepScreenOn = false
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    player = exoPlayer
                }
            },
            update = { view ->
                onPlayerViewRef(view)
                if (view.player !== exoPlayer) view.player = exoPlayer
                if (view.resizeMode != desiredResizeMode) {
                    view.resizeMode = desiredResizeMode
                }
                if (view.keepScreenOn) view.keepScreenOn = false
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun PortraitSeekGestureLayer(
    mediaSource: ResolvedMediaSource?,
    boxWpx: Float,
    boxHpx: Float,
    latestCurrentPosMs: Long,
    latestDurationMs: Long,
    onScrubFractionChange: (Float) -> Unit,
    onHudStateChange: (GestureHudState) -> Unit,
    onCommitSeek: (Long) -> Unit,
    onCancelSeek: () -> Unit
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val curPosState by rememberUpdatedState(latestCurrentPosMs)
    val durState by rememberUpdatedState(latestDurationMs)
    val portraitBottomSeekZonePx = with(density) { 44.dp.toPx() }
    val portraitEdgeExclPx = with(density) { 28.dp.toPx() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(mediaSource, boxWpx, boxHpx) {
                var totalDx = 0f
                var totalDy = 0f
                var seekBaseMs = 0L
                var seekTargetMs = 0L
                var ignoreDrag = false
                var angleLocked = false

                detectHorizontalDragGestures(
                    onDragStart = { startOffset ->
                        ignoreDrag = startOffset.y > (boxHpx - portraitBottomSeekZonePx) ||
                            startOffset.x < portraitEdgeExclPx ||
                            startOffset.x > (boxWpx - portraitEdgeExclPx)
                        totalDx = 0f
                        totalDy = 0f
                        angleLocked = false
                        if (!ignoreDrag) {
                            seekBaseMs = curPosState
                            seekTargetMs = seekBaseMs
                        }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        if (ignoreDrag) return@detectHorizontalDragGestures
                        val dy = change.positionChange().y
                        totalDx += dragAmount
                        totalDy += dy
                        if (!angleLocked) {
                            if (abs(totalDx) + abs(totalDy) < 10f) return@detectHorizontalDragGestures
                            if (abs(totalDx) <= abs(totalDy) * 1.4f) {
                                ignoreDrag = true
                                return@detectHorizontalDragGestures
                            }
                            angleLocked = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        change.consume()
                        val dur = durState.coerceAtLeast(1L)
                        val spanMs = minOf(dur.coerceAtLeast(15_000L), 90_000L)
                        val deltaMs = ((totalDx / boxWpx) * spanMs).toLong()
                        seekTargetMs = (seekBaseMs + deltaMs).coerceIn(0L, dur)
                        onScrubFractionChange((seekTargetMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f))
                        val sign = if (seekTargetMs >= seekBaseMs) "+" else "-"
                        val diffSec = abs(seekTargetMs - seekBaseMs) / 1000L
                        onHudStateChange(
                            GestureHudState(
                                kind = GestureHudKind.SEEK,
                                text = "${formatDuration(seekTargetMs)} / ${formatDuration(dur)} ($sign${diffSec}s)"
                            )
                        )
                    },
                    onDragEnd = {
                        if (!ignoreDrag && angleLocked) onCommitSeek(seekTargetMs) else onCancelSeek()
                        onHudStateChange(GestureHudState())
                    },
                    onDragCancel = {
                        onCancelSeek()
                        onHudStateChange(GestureHudState())
                    }
                )
            }
    )
}

@Composable
private fun FullscreenGestureLayer(
    mediaSource: ResolvedMediaSource?,
    boxWpx: Float,
    boxHpx: Float,
    audioManager: AudioManager?,
    latestControlsVisible: Boolean,
    latestCurrentPosMs: Long,
    latestDurationMs: Long,
    episodeSwipeEnabled: Boolean,
    canSwipePrev: Boolean,
    canSwipeNext: Boolean,
    swipePrevLabel: String,
    swipeNextLabel: String,
    swipeFirstLabel: String,
    swipeLastLabel: String,
    onCommitSwipePrev: () -> Unit,
    onCommitSwipeNext: () -> Unit,
    onScrubFractionChange: (Float) -> Unit,
    onHudStateChange: (GestureHudState) -> Unit,
    onCommitSeek: (Long) -> Unit,
    onCancelSeek: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val controlsState by rememberUpdatedState(latestControlsVisible)
    val curPosState by rememberUpdatedState(latestCurrentPosMs)
    val durState by rememberUpdatedState(latestDurationMs)
    val canPrevState by rememberUpdatedState(canSwipePrev)
    val canNextState by rememberUpdatedState(canSwipeNext)
    val prevLabelState by rememberUpdatedState(swipePrevLabel)
    val nextLabelState by rememberUpdatedState(swipeNextLabel)
    val firstLabelState by rememberUpdatedState(swipeFirstLabel)
    val lastLabelState by rememberUpdatedState(swipeLastLabel)
    val topBarExclPx = with(density) { 64.dp.toPx() }
    val bottomSeekZonePx = with(density) { 56.dp.toPx() }
    val minPreviewPx = with(density) { 12.dp.toPx() }
    val swipeThresholdPx = minOf(with(density) { 48.dp.toPx() }, boxHpx * 0.16f).coerceAtLeast(minPreviewPx + 12f)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(mediaSource, boxWpx, boxHpx, episodeSwipeEnabled) {
                var mode = FullscreenGestureMode.NONE
                var dragStartX = 0f
                var totalDx = 0f
                var totalDy = 0f
                var seekBaseMs = 0L
                var seekTargetMs = 0L
                var brightnessVal = 0.5f
                var volumeFloat = 0f
                var maxVol = 15
                var ignoreGesture = false
                var episodeAction = FullscreenEpisodeSwipeAction.NONE
                var commitHapticFired = false

                detectDragGestures(
                    onDragStart = { startOffset ->
                        mode = FullscreenGestureMode.NONE
                        dragStartX = startOffset.x
                        totalDx = 0f
                        totalDy = 0f
                        episodeAction = FullscreenEpisodeSwipeAction.NONE
                        commitHapticFired = false
                        ignoreGesture = controlsState && (
                            startOffset.y > (boxHpx - bottomSeekZonePx) ||
                                startOffset.y < topBarExclPx
                            )
                        if (!ignoreGesture) {
                            seekBaseMs = curPosState
                            seekTargetMs = seekBaseMs
                            val act = context.findActivity()
                            val curB = act?.window?.attributes?.screenBrightness ?: -1f
                            brightnessVal = if (curB >= 0f) {
                                curB.coerceIn(0.05f, 1.0f)
                            } else {
                                val sysB = runCatching {
                                    Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                                }.getOrDefault(128)
                                (sysB / 255f).coerceIn(0.05f, 1.0f)
                            }
                            maxVol = (audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
                            volumeFloat = (audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0).toFloat()
                        }
                    },
                    onDrag = { change, dragAmount ->
                        if (ignoreGesture) return@detectDragGestures
                        change.consume()
                        totalDx += dragAmount.x
                        totalDy += dragAmount.y
                        if (mode == FullscreenGestureMode.NONE) {
                            if (abs(totalDx) + abs(totalDy) < 10f) return@detectDragGestures
                            mode = if (abs(totalDx) > abs(totalDy) * 1.15f) {
                                FullscreenGestureMode.SEEK
                            } else {
                                when (resolveFullscreenVerticalZone(dragStartX, boxWpx, episodeSwipeEnabled)) {
                                    FullscreenVerticalZone.LEFT_BRIGHTNESS -> FullscreenGestureMode.BRIGHTNESS
                                    FullscreenVerticalZone.CENTER_EPISODE -> FullscreenGestureMode.EPISODE_SWITCH
                                    FullscreenVerticalZone.RIGHT_VOLUME -> FullscreenGestureMode.VOLUME
                                }
                            }
                        }
                        when (mode) {
                            FullscreenGestureMode.SEEK -> {
                                val dur = durState.coerceAtLeast(1L)
                                val spanMs = minOf(dur.coerceAtLeast(15_000L), 90_000L)
                                val deltaMs = ((totalDx / boxWpx) * spanMs).toLong()
                                seekTargetMs = (seekBaseMs + deltaMs).coerceIn(0L, dur)
                                onScrubFractionChange((seekTargetMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f))
                                val sign = if (seekTargetMs >= seekBaseMs) "+" else "-"
                                val diffSec = abs(seekTargetMs - seekBaseMs) / 1000L
                                onHudStateChange(
                                    GestureHudState(
                                        kind = GestureHudKind.SEEK,
                                        text = "${formatDuration(seekTargetMs)} / ${formatDuration(dur)} ($sign${diffSec}s)"
                                    )
                                )
                            }
                            FullscreenGestureMode.BRIGHTNESS -> {
                                brightnessVal = (brightnessVal - (dragAmount.y / boxHpx)).coerceIn(0.05f, 1.0f)
                                context.findActivity()?.window?.let { win ->
                                    val attrs = win.attributes
                                    attrs.screenBrightness = brightnessVal
                                    win.attributes = attrs
                                }
                                onHudStateChange(
                                    GestureHudState(
                                        kind = GestureHudKind.BRIGHTNESS,
                                        text = "${(brightnessVal * 100f).roundToInt()}%",
                                        progress = brightnessVal
                                    )
                                )
                            }
                            FullscreenGestureMode.VOLUME -> {
                                volumeFloat = (volumeFloat - (dragAmount.y / boxHpx) * maxVol).coerceIn(0f, maxVol.toFloat())
                                val targetInt = volumeFloat.roundToInt()
                                val curInt = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: targetInt
                                if (targetInt != curInt) {
                                    audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, targetInt, 0)
                                }
                                val pct = (volumeFloat / maxVol.toFloat()).coerceIn(0f, 1f)
                                onHudStateChange(
                                    GestureHudState(
                                        kind = GestureHudKind.VOLUME,
                                        text = "${(pct * 100f).roundToInt()}%",
                                        progress = pct
                                    )
                                )
                            }
                            FullscreenGestureMode.EPISODE_SWITCH -> {
                                val nextAction = resolveFullscreenVerticalSwipeAction(
                                    totalDy = totalDy,
                                    thresholdPx = swipeThresholdPx,
                                    minPreviewPx = minPreviewPx,
                                    canPrev = canPrevState,
                                    canNext = canNextState
                                )
                                val isCommit = nextAction == FullscreenEpisodeSwipeAction.COMMIT_PREV ||
                                    nextAction == FullscreenEpisodeSwipeAction.COMMIT_NEXT
                                if (isCommit && !commitHapticFired) {
                                    commitHapticFired = true
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                } else if (!isCommit) {
                                    commitHapticFired = false
                                }
                                episodeAction = nextAction
                                when (nextAction) {
                                    FullscreenEpisodeSwipeAction.PREVIEW_NEXT -> onHudStateChange(
                                        GestureHudState(
                                            kind = GestureHudKind.EPISODE_SWITCH,
                                            text = "继续上滑 切换$nextLabelState",
                                            swipeDirection = 1,
                                            swipeCommitted = false
                                        )
                                    )
                                    FullscreenEpisodeSwipeAction.COMMIT_NEXT -> onHudStateChange(
                                        GestureHudState(
                                            kind = GestureHudKind.EPISODE_SWITCH,
                                            text = "松开切换 $nextLabelState",
                                            swipeDirection = 1,
                                            swipeCommitted = true
                                        )
                                    )
                                    FullscreenEpisodeSwipeAction.PREVIEW_PREV -> onHudStateChange(
                                        GestureHudState(
                                            kind = GestureHudKind.EPISODE_SWITCH,
                                            text = "继续下滑 切换$prevLabelState",
                                            swipeDirection = -1,
                                            swipeCommitted = false
                                        )
                                    )
                                    FullscreenEpisodeSwipeAction.COMMIT_PREV -> onHudStateChange(
                                        GestureHudState(
                                            kind = GestureHudKind.EPISODE_SWITCH,
                                            text = "松开切换 $prevLabelState",
                                            swipeDirection = -1,
                                            swipeCommitted = true
                                        )
                                    )
                                    FullscreenEpisodeSwipeAction.BOUNDARY_FIRST -> onHudStateChange(
                                        GestureHudState(
                                            kind = GestureHudKind.EPISODE_SWITCH,
                                            text = firstLabelState,
                                            swipeDirection = 0,
                                            swipeCommitted = false
                                        )
                                    )
                                    FullscreenEpisodeSwipeAction.BOUNDARY_LAST -> onHudStateChange(
                                        GestureHudState(
                                            kind = GestureHudKind.EPISODE_SWITCH,
                                            text = lastLabelState,
                                            swipeDirection = 0,
                                            swipeCommitted = false
                                        )
                                    )
                                    FullscreenEpisodeSwipeAction.NONE -> onHudStateChange(GestureHudState())
                                }
                            }
                            FullscreenGestureMode.NONE -> {}
                        }
                    },
                    onDragEnd = {
                        if (!ignoreGesture) {
                            when (mode) {
                                FullscreenGestureMode.SEEK -> onCommitSeek(seekTargetMs)
                                FullscreenGestureMode.EPISODE_SWITCH -> when (episodeAction) {
                                    FullscreenEpisodeSwipeAction.COMMIT_PREV -> onCommitSwipePrev()
                                    FullscreenEpisodeSwipeAction.COMMIT_NEXT -> onCommitSwipeNext()
                                    else -> Unit
                                }
                                else -> Unit
                            }
                        } else if (mode == FullscreenGestureMode.SEEK) {
                            onCancelSeek()
                        }
                        mode = FullscreenGestureMode.NONE
                        episodeAction = FullscreenEpisodeSwipeAction.NONE
                        onHudStateChange(GestureHudState())
                    },
                    onDragCancel = {
                        if (mode == FullscreenGestureMode.SEEK) onCancelSeek()
                        mode = FullscreenGestureMode.NONE
                        episodeAction = FullscreenEpisodeSwipeAction.NONE
                        onHudStateChange(GestureHudState())
                    }
                )
            }
    )
}
