// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hongguo.mobile.ui.theme.CoralRed
import kotlin.math.roundToInt

internal enum class GestureHudKind { NONE, SEEK, BRIGHTNESS, VOLUME, EPISODE_SWITCH }

internal data class GestureHudState(
    val kind: GestureHudKind = GestureHudKind.NONE,
    val text: String = "",
    val progress: Float = 0f,
    val swipeDirection: Int = 0,
    val swipeCommitted: Boolean = false
)

@Composable
internal fun PlayerGestureHud(
    state: GestureHudState,
    modifier: Modifier = Modifier
) {
    if (state.kind == GestureHudKind.NONE || state.text.isBlank()) return
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.74f), RoundedCornerShape(14.dp))
            .padding(horizontal = 18.dp, vertical = 11.dp)
    ) {
        when (state.kind) {
            GestureHudKind.BRIGHTNESS -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Brightness6,
                        contentDescription = null,
                        tint = Color(0xFFFFD54F),
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = state.text,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Box(
                    modifier = Modifier
                        .width(116.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.24f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(state.progress.coerceIn(0f, 1f))
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color(0xFFFFD54F))
                    )
                }
            }
            GestureHudKind.VOLUME -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (state.progress <= 0.01f) {
                            Icons.AutoMirrored.Filled.VolumeOff
                        } else {
                            Icons.AutoMirrored.Filled.VolumeUp
                        },
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = state.text,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Box(
                    modifier = Modifier
                        .width(116.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.24f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(state.progress.coerceIn(0f, 1f))
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(CoralRed)
                    )
                }
            }
            GestureHudKind.SEEK -> {
                Text(
                    text = state.text,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            GestureHudKind.EPISODE_SWITCH -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val accent = if (state.swipeCommitted) CoralRed else Color.White.copy(alpha = 0.85f)
                    if (state.swipeDirection > 0) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowUp,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                    } else if (state.swipeDirection < 0) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = state.text,
                        color = Color.White,
                        fontSize = 14.5.sp,
                        fontWeight = if (state.swipeCommitted) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
            GestureHudKind.NONE -> Unit
        }
    }
}

@Composable
internal fun PlayerLongPressSpeedBadge(
    visible: Boolean,
    isFullscreen: Boolean,
    speedMultiplier: Float,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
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
                text = "倍速播放中 ${"%.1fx".format(speedMultiplier)}",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
internal fun PlayerCenterPlayPauseOverlay(
    isFullscreen: Boolean,
    visible: Boolean,
    showPlayIcon: Boolean,
    onToggleFullscreenPlay: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        if (isFullscreen) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.48f))
                    .clickable(onClick = onToggleFullscreenPlay),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (showPlayIcon) Icons.Default.PlayArrow else Icons.Default.Pause,
                    contentDescription = if (showPlayIcon) "播放" else "暂停",
                    tint = Color.White.copy(alpha = 0.94f),
                    modifier = Modifier.size(38.dp)
                )
            }
        } else {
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
}

@Composable
internal fun PlayerErrorCard(
    displayErr: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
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

@Composable
internal fun PlayerEpisodeSwitchBadge(
    visible: Boolean,
    isFullscreen: Boolean,
    currentEpisodeIndex: Int,
    totalEpisodes: Int,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(220)),
        exit = fadeOut(tween(450)),
        modifier = modifier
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
}

@Composable
internal fun PlayerAutoCleanProgressLine(
    fraction: Float,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.5.dp)
            .background(Color.White.copy(alpha = 0.14f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(1.5.dp)
                .background(CoralRed.copy(alpha = 0.72f))
        )
    }
}

@Composable
internal fun ThinVideoProgressBar(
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
