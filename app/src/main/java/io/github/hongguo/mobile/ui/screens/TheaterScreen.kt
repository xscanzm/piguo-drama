// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import io.github.hongguo.mobile.AppContainer
import io.github.hongguo.mobile.core.CatalogCategory
import io.github.hongguo.mobile.core.CatalogFilterGroup
import io.github.hongguo.mobile.core.DramaDetail
import io.github.hongguo.mobile.core.DramaSummary
import io.github.hongguo.mobile.core.GenreItem
import io.github.hongguo.mobile.core.RelatedDramaBundle
import io.github.hongguo.mobile.core.SearchCursor
import io.github.hongguo.mobile.core.SeriesSeasonMatcher
import io.github.hongguo.mobile.core.WatchHistoryEntry
import io.github.hongguo.mobile.core.friendlyErrorMessage
import io.github.hongguo.mobile.core.isHistoryCompleted
import io.github.hongguo.mobile.ui.components.CategoryTagChips
import io.github.hongguo.mobile.ui.components.DramaDetailSheet
import io.github.hongguo.mobile.ui.theme.BgBlack
import io.github.hongguo.mobile.ui.theme.CoralRed
import io.github.hongguo.mobile.ui.theme.GoldAccent
import io.github.hongguo.mobile.ui.theme.SurfaceDark
import io.github.hongguo.mobile.ui.theme.SurfaceElevated
import io.github.hongguo.mobile.ui.theme.TextPrimary
import io.github.hongguo.mobile.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TheaterScreen(
    container: AppContainer,
    focusSearchTrigger: Int,
    initialSearchKeyword: String? = null,
    onConsumeInitialSearchKeyword: () -> Unit = {},
    onOpenSeries: (seriesId: String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val clipboard = LocalClipboardManager.current
    val searchHistory by container.localStore.searchHistory.collectAsState()
    val history by container.localStore.history.collectAsState()
    val favorites by container.localStore.favorites.collectAsState()
    val historyMap = remember(history) { history.associateBy { it.seriesId } }
    val favoriteIds = remember(favorites) { favorites.mapTo(HashSet()) { it.seriesId } }

    var searchQuery by remember { mutableStateOf("") }
    var activeSearchKeyword by remember { mutableStateOf("") }
    var searchCursor by remember { mutableStateOf<SearchCursor?>(null) }
    var clipboardSeriesId by remember { mutableStateOf<String?>(null) }

    var selectedCategory by remember { mutableStateOf(CatalogCategory.HOT_DRAMA) }
    var selectedGenre by remember { mutableStateOf("") }
    var selectedSort by remember { mutableStateOf("hot_score") }
    var selectedGenderFilter by remember { mutableStateOf("") }
    var selectedCreationStatus by remember { mutableStateOf("") }
    var genres by remember { mutableStateOf<List<GenreItem>>(emptyList()) }
    var filterGroups by remember { mutableStateOf<List<CatalogFilterGroup>>(emptyList()) }
    var filtersExpanded by remember { mutableStateOf(false) }

    var items by remember { mutableStateOf<List<DramaSummary>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var previewDrama by remember { mutableStateOf<DramaSummary?>(null) }
    var previewDetail by remember { mutableStateOf<DramaDetail?>(null) }
    var previewDetailLoading by remember { mutableStateOf(false) }
    var previewRelated by remember { mutableStateOf<RelatedDramaBundle?>(null) }
    var previewRelatedLoading by remember { mutableStateOf(false) }
    var previewRelatedError by remember { mutableStateOf<String?>(null) }

    val gridState = rememberLazyGridState()
    val searchFocusRequester = remember { FocusRequester() }
    var requestJob by remember { mutableStateOf<Job?>(null) }
    var requestSeq by remember { mutableIntStateOf(0) }

    LaunchedEffect(previewDrama?.seriesId) {
        val target = previewDrama ?: return@LaunchedEffect
        previewDetail = container.apiClient.peekSeriesDetail(target.seriesId)
        previewDetailLoading = previewDetail == null
        previewRelated = null
        previewRelatedError = null
        previewRelatedLoading = true
        scope.launch {
            if (previewDetail == null) {
                previewDetail = runCatching {
                    container.apiClient.fetchSeriesDetail(target.seriesId, anonymous = true)
                }.getOrNull()
            }
            previewDetailLoading = false
        }
        runCatching {
            container.apiClient.fetchRelatedDramas(target)
        }.onSuccess {
            previewRelated = it
        }.onFailure {
            previewRelatedError = it.message ?: "相关推荐加载失败"
        }
        previewRelatedLoading = false
    }

    fun loadCatalog(reset: Boolean, isPullRefresh: Boolean = false) {
        requestJob?.cancel()
        val mySeq = ++requestSeq
        val cat = selectedCategory
        val genre = selectedGenre
        val sort = selectedSort
        val genderF = selectedGenderFilter
        val statusF = selectedCreationStatus
        requestJob = scope.launch {
            if (isPullRefresh) refreshing = true else loading = true
            errorMsg = null
            try {
                val targetPage = if (reset) 1 else page + 1
                val res = container.apiClient.fetchCatalog(
                    category = cat,
                    genre = genre,
                    page = targetPage,
                    forceRefresh = reset,
                    sort = sort,
                    genderFilter = genderF,
                    creationStatus = statusF
                )
                if (mySeq != requestSeq) return@launch
                if (reset) {
                    items = res.items
                    page = 1
                    genres = res.genres
                    filterGroups = res.filterGroups
                    gridState.scrollToItem(0)
                } else {
                    val seen = items.mapTo(HashSet()) { it.seriesId }
                    items = items + res.items.filter { seen.add(it.seriesId) }
                    page = res.page
                }
                hasMore = res.hasMore
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (mySeq == requestSeq) {
                    errorMsg = friendlyErrorMessage(e, "剧场加载失败，请稍后重试")
                }
            } finally {
                if (mySeq == requestSeq) {
                    loading = false
                    refreshing = false
                }
            }
        }
    }

    fun executeSearch(reset: Boolean, isPullRefresh: Boolean = false) {
        val kw = activeSearchKeyword.trim()
        if (kw.isEmpty()) return
        val directId = container.apiClient.parseSeriesIdFromInput(kw)
        if (reset && directId != null) {
            onOpenSeries(directId)
            return
        }
        if (reset) {
            container.localStore.addSearchHistory(kw)
        }
        requestJob?.cancel()
        val mySeq = ++requestSeq
        requestJob = scope.launch {
            if (isPullRefresh) refreshing = true else loading = true
            errorMsg = null
            try {
                val targetPage = if (reset) 1 else page + 1
                val res = container.apiClient.searchDramas(kw, targetPage, if (reset) null else searchCursor)
                if (mySeq != requestSeq) return@launch
                if (reset) {
                    items = res.items
                    page = 1
                    gridState.scrollToItem(0)
                } else {
                    val seen = items.mapTo(HashSet()) { it.seriesId }
                    items = items + res.items.filter { seen.add(it.seriesId) }
                    page = res.page
                }
                searchCursor = res.cursor
                hasMore = res.hasMore
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (mySeq == requestSeq) {
                    errorMsg = friendlyErrorMessage(e, "搜索失败，请稍后重试")
                }
            } finally {
                if (mySeq == requestSeq) {
                    loading = false
                    refreshing = false
                }
            }
        }
    }

    LaunchedEffect(
        selectedCategory,
        selectedGenre,
        selectedSort,
        selectedGenderFilter,
        selectedCreationStatus,
        activeSearchKeyword
    ) {
        if (activeSearchKeyword.isEmpty()) {
            loadCatalog(reset = true)
        } else {
            executeSearch(reset = true)
        }
    }

    LaunchedEffect(focusSearchTrigger, initialSearchKeyword) {
        val kw = initialSearchKeyword?.trim()
        if (!kw.isNullOrEmpty()) {
            searchQuery = kw
            searchCursor = null
            if (activeSearchKeyword == kw) {
                executeSearch(reset = true)
            } else {
                activeSearchKeyword = kw
            }
            onConsumeInitialSearchKeyword()
        } else if (focusSearchTrigger > 0) {
            delay(80L)
            runCatching { searchFocusRequester.requestFocus() }
            keyboard?.show()
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            items.isNotEmpty() && lastVisible >= items.size - 4 && hasMore && !loading
        }
    }

    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) {
            if (activeSearchKeyword.isEmpty()) loadCatalog(reset = false)
            else executeSearch(reset = false)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgBlack)
            .statusBarsPadding()
    ) {
        // Search bar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .height(44.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(SurfaceElevated)
                .padding(horizontal = 14.dp)
        ) {
            Icon(Icons.Default.Search, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (searchQuery.isEmpty()) {
                    Text(
                        "搜索短剧名 / 粘贴红果链接或剧集ID",
                        color = TextSecondary,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = {
                        searchQuery = it
                        if (it.isNotEmpty()) clipboardSeriesId = null
                    },
                    singleLine = true,
                    textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp),
                    cursorBrush = SolidColor(CoralRed),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        activeSearchKeyword = searchQuery.trim()
                    }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(searchFocusRequester)
                        .onFocusChanged { state ->
                            if (state.isFocused && searchQuery.isEmpty()) {
                                val clipText = runCatching { clipboard.getText()?.text.orEmpty() }.getOrDefault("")
                                clipboardSeriesId = container.apiClient.parseSeriesIdFromInput(clipText)
                            }
                        }
                )
            }
            if (searchQuery.isNotEmpty() || activeSearchKeyword.isNotEmpty()) {
                IconButton(
                    onClick = {
                        searchQuery = ""
                        activeSearchKeyword = ""
                        searchCursor = null
                    },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "清除", tint = TextSecondary, modifier = Modifier.size(18.dp))
                }
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "搜索",
                color = CoralRed,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable {
                    keyboard?.hide()
                    activeSearchKeyword = searchQuery.trim()
                }
            )
        }

        clipboardSeriesId?.let { clipSid ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CoralRed.copy(alpha = 0.16f))
                    .border(0.8.dp, CoralRed.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .clickable {
                        clipboardSeriesId = null
                        keyboard?.hide()
                        onOpenSeries(clipSid)
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(
                    text = "检测到剪贴板短剧 ($clipSid) · 点此直接播放",
                    color = Color(0xFFFFD0D8),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "关闭提示",
                    tint = TextSecondary,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable { clipboardSeriesId = null }
                )
            }
            Spacer(Modifier.height(4.dp))
        }

        if (activeSearchKeyword.isEmpty()) {
            if (searchHistory.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp)
                ) {
                    Text("最近搜索", color = TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text(
                        text = "清空",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable { container.localStore.clearSearchHistory() }
                    )
                }
                Spacer(Modifier.height(4.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(searchHistory, key = { it }) { kw ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(SurfaceDark)
                                .clickable {
                                    searchQuery = kw
                                    activeSearchKeyword = kw
                                    keyboard?.hide()
                                }
                                .padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp)
                        ) {
                            Text(kw, color = TextPrimary, fontSize = 12.sp, maxLines = 1)
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "移除",
                                tint = TextSecondary,
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable { container.localStore.removeSearchHistory(kw) }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            // Category pills
            LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(CatalogCategory.entries) { cat ->
                    val selected = cat == selectedCategory
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (selected) CoralRed else SurfaceDark)
                            .clickable {
                                if (selectedCategory != cat) {
                                    selectedCategory = cat
                                    selectedGenre = ""
                                    selectedSort = "hot_score"
                                    selectedGenderFilter = ""
                                    selectedCreationStatus = ""
                                    filterGroups = emptyList()
                                    filtersExpanded = false
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = cat.label,
                            color = if (selected) Color.White else TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }

            // Genre filter chips + collapsible sort/gender/status filters
            if (!selectedCategory.isRanking && (genres.isNotEmpty() || filterGroups.isNotEmpty())) {
                Spacer(Modifier.height(8.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (filterGroups.isNotEmpty()) {
                        item {
                            val hasCustomFilter = selectedSort != "hot_score" ||
                                selectedGenderFilter.isNotEmpty() ||
                                selectedCreationStatus.isNotEmpty()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (filtersExpanded || hasCustomFilter) CoralRed.copy(alpha = 0.2f) else SurfaceElevated)
                                    .clickable { filtersExpanded = !filtersExpanded }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = "筛选",
                                    tint = if (filtersExpanded || hasCustomFilter) CoralRed else TextSecondary,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "筛选",
                                    color = if (filtersExpanded || hasCustomFilter) CoralRed else TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (hasCustomFilter) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }
                    if (genres.isNotEmpty()) {
                        item {
                            GenreChip(
                                label = "全部题材",
                                selected = selectedGenre.isEmpty(),
                                onClick = { selectedGenre = "" }
                            )
                        }
                        items(genres, key = { it.slug }) { g ->
                            GenreChip(
                                label = g.label,
                                selected = selectedGenre == g.slug,
                                onClick = { selectedGenre = g.slug }
                            )
                        }
                    }
                }
                if (filtersExpanded && filterGroups.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    TheaterFilterRows(
                        groups = filterGroups,
                        selectedSort = selectedSort,
                        selectedGender = selectedGenderFilter,
                        selectedStatus = selectedCreationStatus,
                        onSelectSort = { selectedSort = it },
                        onSelectGender = { selectedGenderFilter = it },
                        onSelectStatus = { selectedCreationStatus = it }
                    )
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "搜索「$activeSearchKeyword」",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "返回剧场",
                    color = CoralRed,
                    fontSize = 13.sp,
                    modifier = Modifier.clickable {
                        searchQuery = ""
                        activeSearchKeyword = ""
                        searchCursor = null
                    }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        if (items.isEmpty() && loading) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(104.dp),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(9) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(0.75f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SurfaceElevated)
                        )
                        Spacer(Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.8f)
                                .height(13.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(SurfaceElevated)
                        )
                    }
                }
            }
        } else if (items.isEmpty() && errorMsg != null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Text(errorMsg ?: "加载失败", color = TextSecondary, fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            if (activeSearchKeyword.isEmpty()) loadCatalog(reset = true)
                            else executeSearch(reset = true)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CoralRed)
                    ) { Text("重试") }
                }
            }
        } else if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("没有找到相关短剧", color = TextSecondary, fontSize = 14.sp)
            }
        } else {
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = {
                    if (activeSearchKeyword.isEmpty()) loadCatalog(reset = true, isPullRefresh = true)
                    else executeSearch(reset = true, isPullRefresh = true)
                },
                modifier = Modifier.fillMaxSize()
            ) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(104.dp),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(items, key = { it.seriesId }) { drama ->
                        DramaPosterCard(
                            drama = drama,
                            watchHistory = historyMap[drama.seriesId],
                            isFavorite = drama.seriesId in favoriteIds,
                            onClick = { onOpenSeries(drama.seriesId) },
                            onLongClick = { previewDrama = drama }
                        )
                    }
                    if (loading) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp)
                            ) {
                                CircularProgressIndicator(color = CoralRed, modifier = Modifier.size(28.dp))
                            }
                        }
                    } else if (errorMsg != null) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp, horizontal = 8.dp)
                            ) {
                                Text(
                                    text = errorMsg.orEmpty(),
                                    color = TextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = "点击重试",
                                    color = CoralRed,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clickable {
                                        if (activeSearchKeyword.isEmpty()) loadCatalog(reset = false)
                                        else executeSearch(reset = false)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    previewDrama?.let { target ->
        val hist = historyMap[target.seriesId]
        val bundle = previewRelated
        DramaDetailSheet(
            summary = target,
            detail = previewDetail,
            detailLoading = previewDetailLoading,
            isFavorite = target.seriesId in favoriteIds,
            seasons = bundle?.seasons.orEmpty(),
            related = bundle?.related.orEmpty(),
            relatedKeyword = bundle?.keyword ?: SeriesSeasonMatcher.extractSearchKeyword(target.title),
            relatedLoading = previewRelatedLoading,
            relatedLoadingMore = false,
            hasMoreRelated = false,
            relatedError = previewRelatedError,
            historyBySeriesId = historyMap,
            primaryActionLabel = if (hist != null) "继续观看" else "立即播放",
            onToggleFavorite = { container.accountManager.toggleFavoriteAndSync(target) },
            onPrimaryAction = {
                previewDrama = null
                onOpenSeries(target.seriesId)
            },
            onOpenQualitySheet = null,
            onSelectDrama = { sid ->
                previewDrama = null
                onOpenSeries(sid)
            },
            onRetryRelated = {
                val cur = previewDrama
                previewDrama = null
                previewDrama = cur
            },
            onLoadMoreRelated = {},
            onSearchAll = { kw ->
                previewDrama = null
                searchQuery = kw
                activeSearchKeyword = kw
            },
            onDismiss = { previewDrama = null }
        )
    }
}

@Composable
private fun TheaterFilterRows(
    groups: List<CatalogFilterGroup>,
    selectedSort: String,
    selectedGender: String,
    selectedStatus: String,
    onSelectSort: (String) -> Unit,
    onSelectGender: (String) -> Unit,
    onSelectStatus: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (group in groups) {
            val currentSlug = when (group.type) {
                "sort" -> selectedSort
                "gender" -> selectedGender
                else -> selectedStatus
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    Text(group.label, color = TextSecondary, fontSize = 11.5.sp)
                }
                if (group.type != "sort") {
                    item {
                        GenreChip(
                            label = "不限",
                            selected = currentSlug.isEmpty(),
                            onClick = {
                                if (group.type == "gender") onSelectGender("") else onSelectStatus("")
                            }
                        )
                    }
                }
                items(group.items, key = { "${group.type}_${it.slug}" }) { opt ->
                    GenreChip(
                        label = opt.label,
                        selected = currentSlug == opt.slug,
                        onClick = {
                            when (group.type) {
                                "sort" -> onSelectSort(opt.slug)
                                "gender" -> onSelectGender(opt.slug)
                                else -> onSelectStatus(opt.slug)
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun GenreChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) CoralRed.copy(alpha = 0.2f) else SurfaceElevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (selected) CoralRed else TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DramaPosterCard(
    drama: DramaSummary,
    watchHistory: WatchHistoryEntry? = null,
    isFavorite: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    val statusBadge: Pair<String, Color>? = when {
        watchHistory != null && isHistoryCompleted(watchHistory) -> "已看完" to Color(0xFF7AD97A)
        watchHistory != null -> "看到第${watchHistory.lastEpisodeIndex}集" to CoralRed
        isFavorite -> "已追" to CoralRed
        else -> null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .clip(RoundedCornerShape(10.dp))
                .background(SurfaceElevated)
        ) {
            if (drama.cover.isNotEmpty()) {
                AsyncImage(
                    model = drama.cover,
                    contentDescription = drama.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(56.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
            )
            drama.rank?.let { r ->
                val badgeColor = when (r) {
                    1 -> CoralRed
                    2 -> Color(0xFFFF7A45)
                    3 -> GoldAccent
                    else -> Color.Black.copy(alpha = 0.65f)
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeColor)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (r <= 3) "TOP $r" else "$r",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (drama.rank == null && statusBadge != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = statusBadge.first,
                        color = statusBadge.second,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
            val epText = when {
                drama.episodeLabel.isNotEmpty() -> drama.episodeLabel
                drama.episodeCount > 0 -> "共${drama.episodeCount}集"
                else -> ""
            }
            val scoreBadge: Pair<String, Color>? = when {
                drama.officialRating != null && drama.officialRating in 1.0f..10.0f ->
                    "${"%.1f".format(drama.officialRating)}分" to GoldAccent
                drama.quality != null && !drama.quality.isPending ->
                    "${drama.quality.grade}级" to when (drama.quality.grade) {
                        "S" -> GoldAccent
                        "A" -> CoralRed
                        "B" -> Color(0xFF2F80ED)
                        else -> Color(0xFF9AA0A6)
                    }
                else -> null
            }
            if (epText.isNotEmpty() || scoreBadge != null) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                ) {
                    if (epText.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = epText,
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 10.sp
                            )
                        }
                    }
                    if (scoreBadge != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.68f))
                                .padding(horizontal = 5.dp, vertical = 1.5.dp)
                        ) {
                            Text(
                                text = scoreBadge.first,
                                color = scoreBadge.second,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
            CategoryTagChips(
                tags = drama.displayTags,
                gender = drama.gender,
                isNew = drama.isNewTag,
                small = true,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = drama.title,
            color = TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 17.sp
        )
        if (drama.rank != null && statusBadge != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = statusBadge.first,
                color = statusBadge.second,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
