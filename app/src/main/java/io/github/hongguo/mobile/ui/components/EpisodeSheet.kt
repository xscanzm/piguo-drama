// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import io.github.hongguo.mobile.core.DramaDetail
import io.github.hongguo.mobile.core.DramaQualityEvaluator.formatCompactCount
import io.github.hongguo.mobile.core.QualityPreference
import io.github.hongguo.mobile.core.SeriesSeasonItem
import io.github.hongguo.mobile.player.OfflineBatchProgress
import io.github.hongguo.mobile.player.SleepTimerManager
import io.github.hongguo.mobile.player.SleepTimerMode
import io.github.hongguo.mobile.player.SleepTimerState
import io.github.hongguo.mobile.ui.theme.CoralRed
import io.github.hongguo.mobile.ui.theme.SurfaceDark
import io.github.hongguo.mobile.ui.theme.SurfaceElevated
import io.github.hongguo.mobile.ui.theme.TextPrimary
import io.github.hongguo.mobile.ui.theme.TextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpisodePickerSheet(
    detail: DramaDetail,
    currentEpisodeIndex: Int,
    watchedUpToEpisode: Int = 0,
    seasons: List<SeriesSeasonItem> = emptyList(),
    onSwitchSeason: ((String) -> Unit)? = null,
    cachedEpisodeVids: Set<String> = emptySet(),
    offlineBatchStatus: OfflineBatchProgress? = null,
    onCacheNextEpisodes: ((Int) -> Unit)? = null,
    onCancelOfflineBatch: (() -> Unit)? = null,
    onSelectEpisode: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val pageSize = 20
    val total = detail.episodes.size
    val totalRanges = ((total + pageSize - 1) / pageSize).coerceAtLeast(1)
    val initialRange = ((currentEpisodeIndex - 1) / pageSize).coerceIn(0, totalRanges - 1)
    var selectedRange by remember(detail.seriesId, currentEpisodeIndex) { mutableIntStateOf(initialRange) }

    val hotEpisodes = remember(detail.seriesId, detail.episodes) {
        if (detail.episodes.size < 10) {
            emptyList()
        } else {
            val bodyEps = detail.episodes.filter { it.index >= 3 && it.diggCount > 0L }
            if (bodyEps.size < 5) {
                emptyList()
            } else {
                val sortedCounts = bodyEps.map { it.diggCount }.sorted()
                val med = sortedCounts[sortedCounts.size / 2]
                val threshold = (med * 1.25).toLong().coerceAtLeast(1L)
                bodyEps.filter { it.diggCount >= threshold }
                    .sortedByDescending { it.diggCount }
                    .take(5)
                    .sortedBy { it.index }
            }
        }
    }
    val hotEpisodeIndices = remember(hotEpisodes) { hotEpisodes.mapTo(HashSet()) { it.index } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceDark,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = detail.title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (selectedRange != initialRange) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "回到第${currentEpisodeIndex}集",
                        color = CoralRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(CoralRed.copy(alpha = 0.16f))
                            .clickable { selectedRange = initialRange }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "共 $total 集",
                    color = TextSecondary,
                    fontSize = 13.sp
                )
            }
            if (detail.description.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = detail.description,
                    color = TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (seasons.size >= 2 && onSwitchSeason != null) {
                val seasonRowState = rememberLazyListState()
                LaunchedEffect(seasons) {
                    val curIdx = seasons.indexOfFirst { it.isCurrent }
                    if (curIdx >= 0) {
                        seasonRowState.animateScrollToItem(curIdx)
                    }
                }
                Spacer(Modifier.height(10.dp))
                LazyRow(
                    state = seasonRowState,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        Text(
                            text = "系列换季",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    rowItems(seasons, key = { it.summary.seriesId }) { item ->
                        val epText = if (item.summary.episodeCount > 0) " · ${item.summary.episodeCount}集" else ""
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (item.isCurrent) CoralRed.copy(alpha = 0.2f) else SurfaceElevated)
                                .border(
                                    1.dp,
                                    if (item.isCurrent) CoralRed else Color.White.copy(alpha = 0.08f),
                                    RoundedCornerShape(14.dp)
                                )
                                .clickable(enabled = !item.isCurrent) {
                                    onSwitchSeason(item.summary.seriesId)
                                    onDismiss()
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = "${item.displayLabel}$epText",
                                color = if (item.isCurrent) CoralRed else TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = if (item.isCurrent) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }

            if (hotEpisodes.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        Text(
                            text = "高能集",
                            color = Color(0xFFFFB800),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    items(hotEpisodes.size) { idx ->
                        val ep = hotEpisodes[idx]
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFFFB800).copy(alpha = 0.16f))
                                .border(0.8.dp, Color(0xFFFFB800).copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                                .clickable {
                                    onSelectEpisode(ep.index)
                                    onDismiss()
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "第${ep.index}集 · ${formatCompactCount(ep.diggCount)}",
                                color = Color(0xFFFFD54F),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            if (totalRanges > 1) {
                val rangeRowState = rememberLazyListState()
                LaunchedEffect(selectedRange) {
                    rangeRowState.animateScrollToItem(selectedRange.coerceIn(0, totalRanges - 1))
                }
                Spacer(Modifier.height(12.dp))
                LazyRow(
                    state = rangeRowState,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(totalRanges) { rIdx ->
                        val start = rIdx * pageSize + 1
                        val end = minOf((rIdx + 1) * pageSize, total)
                        val selected = rIdx == selectedRange
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (selected) CoralRed.copy(alpha = 0.2f) else SurfaceElevated)
                                .border(
                                    1.dp,
                                    if (selected) CoralRed else Color.Transparent,
                                    RoundedCornerShape(16.dp)
                                )
                                .clickable { selectedRange = rIdx }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "$start-$end",
                                color = if (selected) CoralRed else TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            if (offlineBatchStatus?.active == true) {
                Spacer(Modifier.height(10.dp))
                val batchTotal = offlineBatchStatus.total.coerceAtLeast(1)
                val progress = (offlineBatchStatus.completed.toFloat() / batchTotal.toFloat()).coerceIn(0f, 1f)
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceElevated)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "正在离线缓存 ${offlineBatchStatus.completed}/${offlineBatchStatus.total} 集",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (onCancelOfflineBatch != null) {
                            Text(
                                text = "取消",
                                color = CoralRed,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onCancelOfflineBatch() }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        color = CoralRed,
                        trackColor = Color.White.copy(alpha = 0.12f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                }
            } else if (onCacheNextEpisodes != null) {
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("离线缓存", color = TextSecondary, fontSize = 11.5.sp)
                    listOf(5, 10).forEach { count ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(SurfaceElevated)
                                .clickable { onCacheNextEpisodes(count) }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("后 $count 集", color = TextPrimary, fontSize = 11.5.sp)
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            val startIdx = (selectedRange * pageSize).coerceIn(0, total)
            val endIdx = minOf(startIdx + pageSize, total)
            val slice = if (startIdx < endIdx) detail.episodes.subList(startIdx, endIdx) else emptyList()

            LazyVerticalGrid(
                columns = GridCells.Adaptive(58.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
            ) {
                items(slice, key = { it.vid }) { ep ->
                    val isCurrent = ep.index == currentEpisodeIndex
                    val isHot = ep.index in hotEpisodeIndices
                    val isCached = ep.vid in cachedEpisodeVids
                    val isWatched = watchedUpToEpisode > 0 && ep.index < watchedUpToEpisode && !isCurrent
                    val tileBg = when {
                        isCurrent -> CoralRed
                        isWatched -> SurfaceElevated.copy(alpha = 0.5f)
                        else -> SurfaceElevated
                    }
                    val numColor = when {
                        isCurrent -> Color.White
                        isWatched -> TextSecondary.copy(alpha = 0.65f)
                        else -> Color.White
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(tileBg)
                            .then(
                                if (isHot && !isCurrent) {
                                    Modifier.border(1.dp, Color(0xFFFFB800).copy(alpha = 0.72f), RoundedCornerShape(10.dp))
                                } else Modifier
                            )
                            .clickable {
                                onSelectEpisode(ep.index)
                                onDismiss()
                            }
                    ) {
                        if (isCached) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp)
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF4ADE80))
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                if (isCurrent) {
                                    Icon(
                                        imageVector = Icons.Default.Equalizer,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                                Text(
                                    text = "${ep.index}",
                                    color = numColor,
                                    fontSize = 14.sp,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                            if (ep.diggCount > 0L) {
                                Text(
                                    text = if (isHot && !isCurrent) "★ ${formatCompactCount(ep.diggCount)}" else formatCompactCount(ep.diggCount),
                                    color = if (isHot && !isCurrent) Color(0xFFFFD54F) else numColor.copy(alpha = 0.68f),
                                    fontSize = 9.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedQualitySheet(
    currentSpeed: Float,
    currentQuality: QualityPreference,
    activeQualityInfo: String? = null,
    isCellularDowngraded: Boolean = false,
    fitModeFill: Boolean = false,
    onSelectFitMode: (Boolean) -> Unit = {},
    sleepTimerState: SleepTimerState = SleepTimerState(),
    onSelectSleepTimer: (SleepTimerMode) -> Unit = {},
    backgroundAudioPlay: Boolean = false,
    onToggleBackgroundAudio: (Boolean) -> Unit = {},
    skipEndingSec: Int = 0,
    onToggleSkipEnding: ((Int) -> Unit)? = null,
    onEnterPip: (() -> Unit)? = null,
    onSelectSpeed: (Float) -> Unit,
    onSelectQuality: (QualityPreference) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) onToggleBackgroundAudio(true)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceDark,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("播放倍速", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                speeds.chunked(4).forEach { speedRow ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        speedRow.forEach { spd ->
                            val selected = kotlin.math.abs(spd - currentSpeed) < 0.01f
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) CoralRed else SurfaceElevated)
                                    .clickable {
                                        onSelectSpeed(spd)
                                        onDismiss()
                                    }
                            ) {
                                Text(
                                    text = "${spd}x",
                                    color = Color.White,
                                    fontSize = 12.5.sp,
                                    maxLines = 1,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("清晰度偏好", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                val qualityBadgeText = when {
                    isCellularDowngraded -> "移动省流 · ${activeQualityInfo ?: "480P"}"
                    !activeQualityInfo.isNullOrBlank() -> "当前 $activeQualityInfo"
                    else -> ""
                }
                if (qualityBadgeText.isNotEmpty()) {
                    Text(
                        text = qualityBadgeText,
                        color = if (isCellularDowngraded) Color(0xFFFFD54F) else TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                QualityPreference.entries.chunked(3).forEach { rowItems ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        rowItems.forEach { q ->
                            val selected = q == currentQuality
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) CoralRed.copy(alpha = 0.2f) else SurfaceElevated)
                                    .border(1.dp, if (selected) CoralRed else Color.Transparent, RoundedCornerShape(10.dp))
                                    .clickable {
                                        onSelectQuality(q)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 6.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = q.label.substringBefore(" "),
                                    color = if (selected) CoralRed else TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("画面比例（竖屏模式）", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(false to "原比例（不裁边）", true to "等比铺满（裁左右）").forEach { (fillVal, title) ->
                    val selected = fitModeFill == fillVal
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) CoralRed.copy(alpha = 0.2f) else SurfaceElevated)
                            .border(1.dp, if (selected) CoralRed else Color.Transparent, RoundedCornerShape(10.dp))
                            .clickable { onSelectFitMode(fillVal) }
                            .padding(vertical = 10.dp)
                    ) {
                        Text(
                            text = title,
                            color = if (selected) CoralRed else TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            val remainText = SleepTimerManager.formatRemaining(sleepTimerState)
            Text(
                text = if (remainText.isNotEmpty()) "睡眠定时 · $remainText" else "睡眠定时",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(8.dp))
            val sleepRows = listOf(
                listOf(
                    SleepTimerMode.OFF,
                    SleepTimerMode.AFTER_EPISODE,
                    SleepTimerMode.AFTER_3_EPISODES,
                    SleepTimerMode.AFTER_5_EPISODES
                ),
                listOf(
                    SleepTimerMode.MIN_15,
                    SleepTimerMode.MIN_30,
                    SleepTimerMode.MIN_60
                )
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sleepRows.forEach { rowModes ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        rowModes.forEach { m ->
                            val selected = sleepTimerState.mode == m
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) CoralRed.copy(alpha = 0.2f) else SurfaceElevated)
                                    .border(1.dp, if (selected) CoralRed else Color.Transparent, RoundedCornerShape(10.dp))
                                    .clickable { onSelectSleepTimer(m) }
                                    .padding(vertical = 9.dp, horizontal = 2.dp)
                            ) {
                                Text(
                                    text = m.label,
                                    color = if (selected) CoralRed else TextPrimary,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("小窗与后台听剧", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (onEnterPip != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SurfaceElevated)
                            .clickable {
                                onDismiss()
                                onEnterPip()
                            }
                            .padding(vertical = 10.dp)
                    ) {
                        Text("小窗播放 (PiP)", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (backgroundAudioPlay) CoralRed.copy(alpha = 0.2f) else SurfaceElevated)
                        .border(1.dp, if (backgroundAudioPlay) CoralRed else Color.Transparent, RoundedCornerShape(10.dp))
                        .clickable {
                            if (!backgroundAudioPlay && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                val granted = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.POST_NOTIFICATIONS
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!granted) {
                                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    return@clickable
                                }
                            }
                            onToggleBackgroundAudio(!backgroundAudioPlay)
                        }
                        .padding(vertical = 10.dp)
                ) {
                    Text(
                        text = if (backgroundAudioPlay) "息屏听剧：开" else "息屏听剧：关",
                        color = if (backgroundAudioPlay) CoralRed else TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = if (backgroundAudioPlay) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
            if (onToggleSkipEnding != null) {
                Spacer(Modifier.height(8.dp))
                val skipOn = skipEndingSec > 0
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (skipOn) CoralRed.copy(alpha = 0.2f) else SurfaceElevated)
                        .border(1.dp, if (skipOn) CoralRed else Color.Transparent, RoundedCornerShape(10.dp))
                        .clickable { onToggleSkipEnding(if (skipOn) 0 else 5) }
                        .padding(vertical = 10.dp)
                ) {
                    Text(
                        text = if (skipOn) "跳过片尾 ${skipEndingSec} 秒：开" else "跳过片尾 5 秒：关",
                        color = if (skipOn) CoralRed else TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = if (skipOn) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
    }
}
