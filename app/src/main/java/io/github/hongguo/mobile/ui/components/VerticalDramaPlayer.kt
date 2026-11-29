// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.ui.components

import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.hongguo.mobile.R
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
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
import io.github.hongguo.mobile.player.ResolvedMediaSource
import io.github.hongguo.mobile.ui.theme.CoralRed
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class FullscreenGestureMode { NONE, SEEK, BRIGHTNESS, VOLUME }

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
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    var isPlaying by remember { mutableStateOf(false) }
    var isUserPaused by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(false) }
    var showMidBuffering by remember { mutableStateOf(false) }
    var showSlowNetworkHint by remember { mutableStateOf(false) }
    var isLongPressing by remember { mutableStateOf(false) }
    var localScreenLocked by remember(isFullscreen) { mutableStateOf(false) }
    var lockHintVisible by remember(isFullscreen) { mutableStateOf(false) }
    var localFullscreenHudVisible by remember(isFullscreen) { mutableStateOf(true) }
    val isScreenLocked = isFullscreenLocked ?: localScreenLocked
    val effectiveFullscreenHudVisible = fullscreenHudVisible ?: localFullscreenHudVisible
    var fullscreenHudPulse by remember { mutableIntStateOf(0) }
    var playerError by remember { mutableStateOf<String?>(null) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var bufferedPosMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }
    var firstFrameRendered by remember { mutableStateOf(false) }
    var videoWidth by remember { mutableIntStateOf(0) }
    var videoHeight by remember { mutableIntStateOf(0) }
    var videoPixelRatio by remember { mutableFloatStateOf(1f) }
    var fallbackIndex by remember(mediaSource) { mutableIntStateOf(0) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var lastHandledSleepTrigger by remember { mutableIntStateOf(sleepTriggerCount) }

    val latestMediaSource by rememberUpdatedState(mediaSource)
    val latestIsActive by rememberUpdatedState(isActive)
    val latestIsUserPaused by rememberUpdatedState(isUserPaused)
    val latestIsScreenLocked by rememberUpdatedState(isScreenLocked)
    val latestFullscreenHudVisible by rememberUpdatedState(effectiveFullscreenHudVisible)
    val latestOnFullscreenHudVisibleChange by rememberUpdatedState(onFullscreenHudVisibleChange)
    val latestOnFullscreenLockedChange by rememberUpdatedState(onFullscreenLockedChange)
    val latestPlayerError by rememberUpdatedState(playerError)
    val latestFlushProgress by rememberUpdatedState(onFlushProgress)
    val latestBackgroundAudio by rememberUpdatedState(backgroundAudioPlay)
    val latestInPip by rememberUpdatedState(isInPipMode)
    val latestOnVideoAspect by rememberUpdatedState(onVideoAspectKnown)
    val latestOnEnded by rememberUpdatedState(onEnded)
    val latestOnProgressUpdate by rememberUpdatedState(onProgressUpdate)
    val latestCanAutoRecover by rememberUpdatedState(canAutoRecover)
    val latestOnAutoRecover by rememberUpdatedState(onAutoRecover)
    val latestOnPlaybackPlayingChange by rememberUpdatedState(onPlaybackPlayingChange)
    val latestOnUserPausedChange by rememberUpdatedState(onUserPausedChange)
    val latestOnQuickDowngrade by rememberUpdatedState(onQuickDowngradeQuality)
    val latestTopControlsVisible by rememberUpdatedState(topControlsVisible)
    var showEpisodeBadgePulse by remember { mutableStateOf(false) }
    val canShowEpisodeBadge = !isInPipMode && totalEpisodes > 0 && currentEpisodeIndex >= 1 && mediaSource != null && playerError == null

    LaunchedEffect(topControlsVisible) {
        if (topControlsVisible) {
            showEpisodeBadgePulse = false
        }
    }
    LaunchedEffect(isActive, currentEpisodeIndex, totalEpisodes, canShowEpisodeBadge) {
        if (isActive && canShowEpisodeBadge && !latestTopControlsVisible) {
            showEpisodeBadgePulse = true
            delay(10_000L)
            showEpisodeBadgePulse = false
        } else {
            showEpisodeBadgePulse = false
        }
    }

    fun updateFullscreenHudVisible(visible: Boolean) {
        val cb = latestOnFullscreenHudVisibleChange
        if (cb != null) cb(visible) else localFullscreenHudVisible = visible
    }

    fun updateScreenLocked(locked: Boolean) {
        val cb = latestOnFullscreenLockedChange
        if (cb != null) cb(locked) else localScreenLocked = locked
    }

    LaunchedEffect(lockHintVisible, isScreenLocked) {
        if (lockHintVisible && isScreenLocked) {
            delay(3000L)
            lockHintVisible = false
        }
    }

    LaunchedEffect(
        isActive,
        isFullscreen,
        effectiveFullscreenHudVisible,
        isPlaying,
        isUserPaused,
        isScrubbing,
        isScreenLocked,
        fullscreenHudPulse
    ) {
        if (isActive && isFullscreen && effectiveFullscreenHudVisible && isPlaying && !isUserPaused && !isScrubbing && !isScreenLocked) {
            delay(3500L)
            updateFullscreenHudVisible(false)
        }
    }

    LaunchedEffect(mediaSource, isBuffering, isUserPaused, playerError, firstFrameRendered) {
        if (mediaSource != null && isBuffering && !isUserPaused && playerError == null && firstFrameRendered) {
            delay(300L)
            showMidBuffering = true
        } else {
            showMidBuffering = false
        }
    }

    LaunchedEffect(mediaSource, isBuffering, isUserPaused, playerError, canDowngradeQuality) {
        if (mediaSource != null && isBuffering && !isUserPaused && playerError == null && canDowngradeQuality && latestOnQuickDowngrade != null) {
            delay(5_000L)
            showSlowNetworkHint = true
        } else {
            showSlowNetworkHint = false
        }
    }

    LaunchedEffect(isUserPaused, isActive) {
        latestOnUserPausedChange(isActive && isUserPaused)
    }

    val activeSource = remember(mediaSource, fallbackIndex) {
        if (mediaSource == null) null
        else if (fallbackIndex == 0) mediaSource
        else mediaSource.fallbackSources.getOrNull(fallbackIndex - 1)
    }
    val latestActiveSource by rememberUpdatedState(activeSource)

    val isLandscapeVideo = (videoWidth * videoPixelRatio) > videoHeight && videoHeight > 0

    val exoPlayer = remember(context) { playerPool.acquire(context) }

    LaunchedEffect(replayTrigger) {
        if (replayTrigger > 0 && activeSource != null) {
            playerError = null
            isUserPaused = false
            exoPlayer.seekTo(0L)
            currentPosMs = 0L
            exoPlayer.playWhenReady = isActive
            if (isActive) exoPlayer.play()
        }
    }

    LaunchedEffect(remoteCommandTrigger) {
        val cmd = remoteCommandTrigger?.second ?: return@LaunchedEffect
        if (!isActive || activeSource == null || playerError != null) return@LaunchedEffect
        when (cmd) {
            PlaybackRemoteCommand.PLAY -> {
                isUserPaused = false
                exoPlayer.playWhenReady = true
                exoPlayer.play()
            }
            PlaybackRemoteCommand.PAUSE, PlaybackRemoteCommand.STOP -> {
                isUserPaused = true
                exoPlayer.playWhenReady = false
                latestFlushProgress()
            }
            PlaybackRemoteCommand.TOGGLE_PLAY_PAUSE -> {
                isUserPaused = !isUserPaused
                exoPlayer.playWhenReady = !isUserPaused
                if (isUserPaused) latestFlushProgress() else exoPlayer.play()
            }
            PlaybackRemoteCommand.NEXT_EPISODE -> Unit
        }
    }

    LaunchedEffect(sleepTriggerCount) {
        if (sleepTriggerCount > lastHandledSleepTrigger) {
            lastHandledSleepTrigger = sleepTriggerCount
            if (isActive && mediaSource != null) {
                isUserPaused = true
                exoPlayer.playWhenReady = false
                latestFlushProgress()
            }
        }
    }

    LaunchedEffect(activeSource) {
        if (activeSource == null) {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            firstFrameRendered = false
            videoWidth = 0
            videoHeight = 0
            videoPixelRatio = 1f
            playerError = null
            return@LaunchedEffect
        }
        playerError = null
        firstFrameRendered = false
        videoWidth = 0
        videoHeight = 0
        videoPixelRatio = 1f
        isUserPaused = false
        bufferedPosMs = 0L

        val dataSourceFactory = mediaCache.createPlaybackDataSourceFactory(activeSource)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        val item = MediaItem.Builder()
            .setUri(activeSource.uri)
            .apply {
                if (activeSource.cacheKey.isNotEmpty()) {
                    setCustomCacheKey(activeSource.cacheKey)
                }
            }
            .build()
        exoPlayer.setMediaSource(mediaSourceFactory.createMediaSource(item))
        if (initialPositionMs > 1000L) {
            exoPlayer.seekTo(initialPositionMs)
        }
        exoPlayer.prepare()
        exoPlayer.playWhenReady = isActive
    }

    LaunchedEffect(isActive, isUserPaused, activeSource) {
        if (activeSource != null) {
            if (isActive && !isUserPaused && playerError == null && exoPlayer.playbackState == Player.STATE_IDLE) {
                exoPlayer.prepare()
            }
            exoPlayer.playWhenReady = isActive && !isUserPaused
        }
        if (!isActive) {
            isLongPressing = false
            onLongPressSpeedChange(false)
            latestOnPlaybackPlayingChange(false)
            latestFlushProgress()
        }
    }

    LaunchedEffect(playbackSpeed, isLongPressing) {
        val targetSpeed = if (isLongPressing) 2.0f else playbackSpeed
        exoPlayer.playbackParameters = PlaybackParameters(targetSpeed)
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (latestIsActive) {
                    latestOnPlaybackPlayingChange(playing)
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                    isUserPaused = true
                }
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) {
                    val rotated = size.unappliedRotationDegrees == 90 || size.unappliedRotationDegrees == 270
                    val effW = if (rotated) size.height else size.width
                    val effH = if (rotated) size.width else size.height
                    videoWidth = effW
                    videoHeight = effH
                    videoPixelRatio = if (size.pixelWidthHeightRatio > 0f) size.pixelWidthHeightRatio else 1f
                    latestOnVideoAspect(effW, effH)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                } else if (playbackState == Player.STATE_ENDED) {
                    val endedDur = exoPlayer.duration.coerceAtLeast(0L)
                    latestOnProgressUpdate(endedDur, endedDur)
                    latestFlushProgress()
                    latestOnEnded()
                }
            }

            override fun onRenderedFirstFrame() {
                firstFrameRendered = true
            }

            override fun onPlayerError(error: PlaybackException) {
                val maxFallbacks = latestMediaSource?.fallbackSources?.size ?: 0
                if (fallbackIndex < maxFallbacks) {
                    fallbackIndex += 1
                } else if (latestCanAutoRecover && latestOnAutoRecover != null) {
                    latestOnAutoRecover?.invoke()
                } else {
                    playerError = friendlyPlaybackError(error.errorCode, error.errorCodeName)
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            latestOnUserPausedChange(false)
            latestOnPlaybackPlayingChange(false)
            latestFlushProgress()
            playerViewRef?.player = null
            exoPlayer.removeListener(listener)
            playerPool.release(exoPlayer)
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    latestFlushProgress()
                }
                Lifecycle.Event.ON_STOP -> {
                    latestFlushProgress()
                    if (!latestBackgroundAudio && !latestInPip) {
                        exoPlayer.pause()
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (latestIsActive &&
                        !latestIsUserPaused &&
                        latestActiveSource != null &&
                        latestPlayerError == null &&
                        exoPlayer.playbackState != Player.STATE_ENDED
                    ) {
                        exoPlayer.play()
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isActive, exoPlayer, activeSource) {
        var ticks = 0
        while (isActive && activeSource != null) {
            if (!isScrubbing) {
                currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                bufferedPosMs = exoPlayer.bufferedPosition.coerceAtLeast(0L)
                val dur = exoPlayer.duration
                if (dur > 0L) durationMs = dur
                if (++ticks % 4 == 0 && currentPosMs > 0L) {
                    latestOnProgressUpdate(currentPosMs, durationMs)
                }
            }
            delay(250L)
        }
    }

    val controlsVisibleInFullscreen = shouldShowFullscreenControls(
        isInPipMode = isInPipMode,
        isFullscreen = isFullscreen,
        isScreenLocked = isScreenLocked,
        fullscreenHudVisible = effectiveFullscreenHudVisible,
        isUserPaused = isUserPaused,
        isScrubbing = isScrubbing,
        hasError = playerError != null || errorMessage != null
    )
    LaunchedEffect(isActive, controlsVisibleInFullscreen, isFullscreen) {
        if (isActive) {
            onControlsVisibilityChange(controlsVisibleInFullscreen)
        }
    }

    val cropToFill = fitModeFill && !isLandscapeVideo && !isFullscreen
    val desiredResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    val shouldKeepScreenOn = isActive && (isPlaying || (isBuffering && !isUserPaused)) && playerError == null

    val latestControlsVisible by rememberUpdatedState(controlsVisibleInFullscreen)
    val latestDurationMs by rememberUpdatedState(durationMs)
    val latestCurrentPosMs by rememberUpdatedState(currentPosMs)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .pointerInput(mediaSource, isActive, isFullscreen, isInPipMode) {
                detectTapGestures(
                    onTap = {
                        if (isInPipMode) return@detectTapGestures
                        if (isFullscreen && latestIsScreenLocked) {
                            lockHintVisible = !lockHintVisible
                            return@detectTapGestures
                        }
                        if (isFullscreen) {
                            val nextHud = !latestFullscreenHudVisible
                            updateFullscreenHudVisible(nextHud)
                            if (nextHud) fullscreenHudPulse++
                            onTapScreen()
                            return@detectTapGestures
                        }
                        if (mediaSource != null && playerError == null) {
                            isUserPaused = !isUserPaused
                            exoPlayer.playWhenReady = !isUserPaused
                            if (isUserPaused) latestFlushProgress()
                        }
                        onTapScreen()
                    },
                    onDoubleTap = if (isFullscreen) {
                        {
                            if (!isInPipMode && !latestIsScreenLocked && mediaSource != null && playerError == null) {
                                isUserPaused = !isUserPaused
                                exoPlayer.playWhenReady = !isUserPaused
                                if (isUserPaused) latestFlushProgress()
                                updateFullscreenHudVisible(true)
                                fullscreenHudPulse++
                            }
                        }
                    } else null,
                    onLongPress = {
                        if (isFullscreen && latestIsScreenLocked) return@detectTapGestures
                        if (mediaSource != null && isActive) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            isLongPressing = true
                            onLongPressSpeedChange(true)
                        }
                    },
                    onPress = {
                        try {
                            awaitRelease()
                        } finally {
                            if (isLongPressing) {
                                isLongPressing = false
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

        val playerViewModifier = if (videoWidth > 0 && videoHeight > 0) {
            val vp = computeVideoViewportSize(
                containerW = boxWpx,
                containerH = boxHpx,
                videoW = videoWidth,
                videoH = videoHeight,
                pixelRatio = videoPixelRatio,
                cropToFill = cropToFill
            )
            val boxW = with(density) { vp.widthPx.toDp() }
            val boxH = with(density) { vp.heightPx.toDp() }
            Modifier
                .align(Alignment.Center)
                .requiredSize(boxW, boxH)
        } else {
            Modifier.fillMaxSize()
        }

        if (mediaSource != null) {
            val layoutKey = Triple(videoWidth, videoHeight, cropToFill)
            AndroidView(
                factory = { ctx ->
                    val pv = LayoutInflater.from(ctx).inflate(R.layout.player_texture_view, null, false) as PlayerView
                    pv.apply {
                        playerViewRef = this
                        useController = false
                        resizeMode = desiredResizeMode
                        keepScreenOn = shouldKeepScreenOn
                        tag = layoutKey
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        player = exoPlayer
                    }
                },
                update = { view ->
                    playerViewRef = view
                    if (view.player !== exoPlayer) view.player = exoPlayer
                    var needRelayout = view.tag != layoutKey
                    if (needRelayout) {
                        view.tag = layoutKey
                    }
                    if (view.resizeMode != desiredResizeMode) {
                        view.resizeMode = desiredResizeMode
                        needRelayout = true
                    }
                    if (needRelayout) {
                        view.requestLayout()
                    }
                    if (view.keepScreenOn != shouldKeepScreenOn) view.keepScreenOn = shouldKeepScreenOn
                },
                modifier = playerViewModifier
            )
        }

        // Portrait horizontal drag-to-seek gesture (never blocks vertical pager or bottom seekbar)
        if (!isFullscreen && !isScreenLocked && !isInPipMode && mediaSource != null && playerError == null && durationMs > 0L) {
            val portraitBottomSeekZonePx = with(density) { 44.dp.toPx() }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(isFullscreen, mediaSource, boxWpx, boxHpx) {
                        var totalDx = 0f
                        var seekBaseMs = 0L
                        var seekTargetMs = 0L
                        var ignoreDrag = false

                        detectHorizontalDragGestures(
                            onDragStart = { startOffset ->
                                ignoreDrag = startOffset.y > (boxHpx - portraitBottomSeekZonePx)
                                totalDx = 0f
                                if (!ignoreDrag) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    seekBaseMs = latestCurrentPosMs
                                    seekTargetMs = seekBaseMs
                                }
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                if (ignoreDrag) return@detectHorizontalDragGestures
                                change.consume()
                                totalDx += dragAmount
                                val dur = latestDurationMs.coerceAtLeast(1L)
                                val spanMs = minOf(dur.coerceAtLeast(15_000L), 90_000L)
                                val deltaMs = ((totalDx / boxWpx) * spanMs).toLong()
                                seekTargetMs = (seekBaseMs + deltaMs).coerceIn(0L, dur)
                                isScrubbing = true
                                scrubFraction = (seekTargetMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                                val sign = if (seekTargetMs >= seekBaseMs) "+" else "-"
                                val diffSec = abs(seekTargetMs - seekBaseMs) / 1000L
                                gestureHudText = "${formatDuration(seekTargetMs)} / ${formatDuration(dur)} ($sign${diffSec}s)"
                            },
                            onDragEnd = {
                                if (!ignoreDrag) {
                                    exoPlayer.seekTo(seekTargetMs)
                                    currentPosMs = seekTargetMs
                                    isScrubbing = false
                                }
                                gestureHudText = null
                            },
                            onDragCancel = {
                                if (!ignoreDrag) {
                                    isScrubbing = false
                                }
                                gestureHudText = null
                            }
                        )
                    }
            )
        }

        // Fullscreen drag gesture overlay: horizontal seek / left brightness / right volume
        if (isFullscreen && !isScreenLocked && !isInPipMode && mediaSource != null && playerError == null) {
            val bottomSeekZonePx = with(density) { 56.dp.toPx() }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(isFullscreen, mediaSource, boxWpx, boxHpx) {
                        var mode = FullscreenGestureMode.NONE
                        var totalDx = 0f
                        var seekBaseMs = 0L
                        var seekTargetMs = 0L
                        var brightnessVal = 0.5f
                        var volumeFloat = 0f
                        var maxVol = 15
                        var ignoreGesture = false

                        detectDragGestures(
                            onDragStart = { startOffset ->
                                mode = FullscreenGestureMode.NONE
                                totalDx = 0f
                                ignoreGesture = latestControlsVisible && startOffset.y > (boxHpx - bottomSeekZonePx)
                                if (!ignoreGesture) {
                                    seekBaseMs = latestCurrentPosMs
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
                                if (mode == FullscreenGestureMode.NONE) {
                                    if (abs(dragAmount.x) + abs(dragAmount.y) < 3f) return@detectDragGestures
                                    mode = when {
                                        abs(dragAmount.x) > abs(dragAmount.y) -> FullscreenGestureMode.SEEK
                                        change.position.x < boxWpx * 0.5f -> FullscreenGestureMode.BRIGHTNESS
                                        else -> FullscreenGestureMode.VOLUME
                                    }
                                }
                                when (mode) {
                                    FullscreenGestureMode.SEEK -> {
                                        totalDx += dragAmount.x
                                        val dur = latestDurationMs.coerceAtLeast(1L)
                                        val spanMs = minOf(dur.coerceAtLeast(15_000L), 90_000L)
                                        val deltaMs = ((totalDx / boxWpx) * spanMs).toLong()
                                        seekTargetMs = (seekBaseMs + deltaMs).coerceIn(0L, dur)
                                        isScrubbing = true
                                        scrubFraction = (seekTargetMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                                        val sign = if (seekTargetMs >= seekBaseMs) "+" else "-"
                                        val diffSec = abs(seekTargetMs - seekBaseMs) / 1000L
                                        gestureHudText = "${formatDuration(seekTargetMs)} / ${formatDuration(dur)} ($sign${diffSec}s)"
                                    }
                                    FullscreenGestureMode.BRIGHTNESS -> {
                                        brightnessVal = (brightnessVal - (dragAmount.y / boxHpx)).coerceIn(0.05f, 1.0f)
                                        context.findActivity()?.window?.let { win ->
                                            val attrs = win.attributes
                                            attrs.screenBrightness = brightnessVal
                                            win.attributes = attrs
                                        }
                                        gestureHudText = "亮度 ${(brightnessVal * 100f).roundToInt()}%"
                                    }
                                    FullscreenGestureMode.VOLUME -> {
                                        volumeFloat = (volumeFloat - (dragAmount.y / boxHpx) * maxVol).coerceIn(0f, maxVol.toFloat())
                                        val targetInt = volumeFloat.roundToInt()
                                        val curInt = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: targetInt
                                        if (targetInt != curInt) {
                                            audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, targetInt, 0)
                                        }
                                        gestureHudText = "音量 ${((volumeFloat / maxVol.toFloat()) * 100f).roundToInt()}%"
                                    }
                                    FullscreenGestureMode.NONE -> {}
                                }
                            },
                            onDragEnd = {
                                if (!ignoreGesture && mode == FullscreenGestureMode.SEEK) {
                                    exoPlayer.seekTo(seekTargetMs)
                                    currentPosMs = seekTargetMs
                                    isScrubbing = false
                                }
                                mode = FullscreenGestureMode.NONE
                                gestureHudText = null
                            },
                            onDragCancel = {
                                if (mode == FullscreenGestureMode.SEEK) {
                                    isScrubbing = false
                                }
                                mode = FullscreenGestureMode.NONE
                                gestureHudText = null
                            }
                        )
                    }
            )
        }

        if (!firstFrameRendered && coverUrl.isNotEmpty()) {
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

        if (isLoading || (mediaSource != null && isBuffering && !firstFrameRendered && playerError == null) || showMidBuffering) {
            CircularProgressIndicator(
                color = CoralRed,
                strokeWidth = 3.dp,
                modifier = Modifier
                    .size(44.dp)
                    .align(Alignment.Center)
            )
        }

        if (!isInPipMode && showSlowNetworkHint && latestOnQuickDowngrade != null && playerError == null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 86.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .border(0.8.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(18.dp))
                    .clickable {
                        showSlowNetworkHint = false
                        latestOnQuickDowngrade?.invoke()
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

        if (isFullscreen) {
            AnimatedVisibility(
                visible = !isInPipMode && !isScreenLocked && controlsVisibleInFullscreen && !isLoading && playerError == null && mediaSource != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.Center)
            ) {
                val showPlay = isUserPaused || !isPlaying
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.48f))
                        .clickable {
                            isUserPaused = !showPlay
                            exoPlayer.playWhenReady = showPlay
                            if (!showPlay) latestFlushProgress()
                            fullscreenHudPulse++
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (showPlay) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = if (showPlay) "播放" else "暂停",
                        tint = Color.White.copy(alpha = 0.94f),
                        modifier = Modifier.size(38.dp)
                    )
                }
            }
        } else {
            AnimatedVisibility(
                visible = !isInPipMode && isUserPaused && !isLoading && playerError == null && mediaSource != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "播放",
                        tint = Color.White.copy(alpha = 0.92f),
                        modifier = Modifier.size(42.dp)
                    )
                }
            }
        }

        // "全屏观看" button placed without colliding with top bar or bottom overlay at any resolution
        if (!isInPipMode && isLandscapeVideo && !isFullscreen && showFullscreenHint && mediaSource != null && playerError == null) {
            val fitViewport = computeVideoViewportSize(
                containerW = boxWpx,
                containerH = boxHpx,
                videoW = videoWidth,
                videoH = videoHeight,
                pixelRatio = videoPixelRatio,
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
            (isScreenLocked && lockHintVisible) || (!isScreenLocked && controlsVisibleInFullscreen)
            )
        if (showLockBtn) {
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (isScreenLocked) {
                        updateScreenLocked(false)
                        lockHintVisible = false
                        updateFullscreenHudVisible(true)
                        fullscreenHudPulse++
                    } else {
                        updateScreenLocked(true)
                        lockHintVisible = true
                        isUserPaused = false
                        exoPlayer.playWhenReady = true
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

        if (!isInPipMode && !gestureHudText.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            ) {
                Text(
                    text = gestureHudText.orEmpty(),
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        AnimatedVisibility(
            visible = !isInPipMode && isLongPressing,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = if (isFullscreen) 24.dp else 84.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.FastForward,
                    contentDescription = null,
                    tint = CoralRed,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "倍速播放中 2.0x",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        val displayErr = playerError ?: errorMessage
        if (displayErr != null && !isLoading) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
                    .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(16.dp))
                    .padding(20.dp)
            ) {
                Text(
                    text = displayErr,
                    color = Color.White,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )
                Button(
                    onClick = onRetry,
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRed)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("重新加载")
                }
            }
        }

        val showEpisodeBadge = shouldShowEpisodeSwitchBadge(
            isInPipMode = isInPipMode,
            totalEpisodes = totalEpisodes,
            currentEpisodeIndex = currentEpisodeIndex,
            hasPlayableMedia = mediaSource != null && playerError == null,
            topControlsVisible = topControlsVisible,
            episodeChangePulseVisible = showEpisodeBadgePulse
        )
        AnimatedVisibility(
            visible = showEpisodeBadge,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(450)),
            modifier = Modifier
                .align(Alignment.TopStart)
                .then(if (!isFullscreen) Modifier.statusBarsPadding() else Modifier)
                .padding(
                    start = if (isFullscreen) 24.dp else 14.dp,
                    top = if (isFullscreen) 14.dp else 12.dp
                )
        ) {
            val safeTotal = totalEpisodes.coerceAtLeast(1)
            val safeEp = currentEpisodeIndex.coerceIn(1, safeTotal)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.34f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "第${safeEp}/${safeTotal}集",
                    style = TextStyle(
                        color = Color.White.copy(alpha = 0.76f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                        shadow = Shadow(
                            color = Color.Black.copy(alpha = 0.55f),
                            offset = Offset(0f, 1f),
                            blurRadius = 2f
                        )
                    ),
                    maxLines = 1
                )
            }
        }

        if (shouldShowEpisodeSeekBar(
                isInPipMode = isInPipMode,
                showSeekBar = showSeekBar,
                durationMs = durationMs,
                controlsVisibleInFullscreen = controlsVisibleInFullscreen,
                isScrubbing = isScrubbing
            )
        ) {
            val fraction = if (isScrubbing) scrubFraction else (currentPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            val bufferedFraction = (bufferedPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            ThinVideoProgressBar(
                fraction = fraction,
                bufferedFraction = bufferedFraction,
                touchEnabled = !isScreenLocked,
                isScrubbing = isScrubbing,
                showTimeBar = isUserPaused || isFullscreen,
                currentMs = if (isScrubbing) (scrubFraction * durationMs).toLong() else currentPosMs,
                durationMs = durationMs,
                onScrubStart = { f ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    isScrubbing = true
                    scrubFraction = f
                    fullscreenHudPulse++
                },
                onScrubChange = { f ->
                    scrubFraction = f
                },
                onScrubEnd = { f ->
                    val targetMs = (f * durationMs).toLong()
                    exoPlayer.seekTo(targetMs)
                    currentPosMs = targetMs
                    isScrubbing = false
                    fullscreenHudPulse++
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = if (isFullscreen) 24.dp else 12.dp, vertical = if (isFullscreen) 10.dp else 4.dp)
            )
        }
    }
}

@Composable
private fun ThinVideoProgressBar(
    fraction: Float,
    bufferedFraction: Float,
    touchEnabled: Boolean = true,
    isScrubbing: Boolean,
    showTimeBar: Boolean = false,
    currentMs: Long,
    durationMs: Long,
    onScrubStart: (Float) -> Unit,
    onScrubChange: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var widthPx by remember { mutableIntStateOf(1) }
    var dragFraction by remember { mutableFloatStateOf(fraction) }
    val density = LocalDensity.current
    val latestOnScrubStart by rememberUpdatedState(onScrubStart)
    val latestOnScrubChange by rememberUpdatedState(onScrubChange)
    val latestOnScrubEnd by rememberUpdatedState(onScrubEnd)

    Column(modifier = modifier) {
        if (isScrubbing) {
            Text(
                text = "${formatDuration(currentMs)} / ${formatDuration(durationMs)}",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .background(Color.Black.copy(alpha = 0.68f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
            Spacer(Modifier.height(8.dp))
        } else if (showTimeBar) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 2.dp)
            ) {
                Text(
                    text = formatDuration(currentMs),
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = formatDuration(durationMs),
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 11.sp
                )
            }
        }

        val trackHeight = if (isScrubbing) 4.dp else 2.5.dp
        val thumbSize = if (isScrubbing) 11.dp else 6.dp
        val thumbHalfPx = with(density) { (thumbSize / 2).toPx() }
        val touchContainerModifier = Modifier
            .fillMaxWidth()
            .height(if (touchEnabled) 30.dp else 12.dp)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
            .let { base ->
                if (!touchEnabled) {
                    base
                } else {
                    base
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val f = (offset.x / widthPx.toFloat()).coerceIn(0f, 1f)
                                latestOnScrubEnd(f)
                            }
                        }
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = { offset ->
                                    dragFraction = (offset.x / widthPx.toFloat()).coerceIn(0f, 1f)
                                    latestOnScrubStart(dragFraction)
                                },
                                onHorizontalDrag = { change, _ ->
                                    change.consume()
                                    dragFraction = (change.position.x / widthPx.toFloat()).coerceIn(0f, 1f)
                                    latestOnScrubChange(dragFraction)
                                },
                                onDragEnd = { latestOnScrubEnd(dragFraction) },
                                onDragCancel = { latestOnScrubEnd(dragFraction) }
                            )
                        }
                }
            }

        val playedColor = if (isScrubbing) {
            Color(0xFFF0F2F6).copy(alpha = 0.90f)
        } else {
            Color(0xFFE0E4EC).copy(alpha = 0.74f)
        }

        Box(
            contentAlignment = Alignment.BottomStart,
            modifier = touchContainerModifier
        ) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(trackHeight)
                        .clip(RoundedCornerShape(trackHeight))
                        .background(Color(0xFF0A0A0D).copy(alpha = 0.44f))
                        .border(0.5.dp, Color.Black.copy(alpha = 0.20f), RoundedCornerShape(trackHeight))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.White.copy(alpha = 0.18f))
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(bufferedFraction.coerceIn(0f, 1f))
                            .height(trackHeight)
                            .background(Color.White.copy(alpha = 0.30f))
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction.coerceIn(0f, 1f))
                            .height(trackHeight)
                            .background(playedColor)
                    )
                }
                val thumbOffsetX = ((widthPx * fraction.coerceIn(0f, 1f)) - thumbHalfPx)
                    .coerceIn(0f, (widthPx - thumbHalfPx * 2).coerceAtLeast(0f))
                Box(
                    modifier = Modifier
                        .offset { IntOffset(thumbOffsetX.roundToInt(), 0) }
                        .size(thumbSize)
                        .clip(CircleShape)
                        .background(if (isScrubbing) Color.White.copy(alpha = 0.96f) else Color(0xFFE8EBF2).copy(alpha = 0.85f))
                )
            }
        }
    }
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%02d:%02d".format(min, sec)
}
