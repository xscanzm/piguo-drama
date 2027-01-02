// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

data class HotMixSplitResult(
    val merged: List<DramaSummary>,
    val remainingReal: List<DramaSummary>,
    val remainingComic: List<DramaSummary>,
    val remainingAi: List<DramaSummary>
)

object HomeFeedPolicy {
    const val MAX_WARM_START_ITEMS = 1
    const val MAX_QUALITY_EXTRA_PAGES = 2
    const val RECENT_SEEN_WINDOW_DAYS = 30
    const val FLASH_SEEN_WINDOW_DAYS = 5
    private val MIX_622_PATTERN = intArrayOf(1, 1, 3, 1, 1, 4, 1, 1, 3, 4)

    fun matchesQualityFilter(quality: DramaQualityReport?, qualityFilter: String): Boolean {
        return when (qualityFilter) {
            "no_c" -> quality == null || quality.isPending || quality.grade != "C"
            "as_only" -> quality?.let { !it.isPending && (it.grade == "S" || it.grade == "A") } == true
            else -> true
        }
    }

    fun mergeDetailIntoSummary(summary: DramaSummary, detail: DramaDetail): DramaSummary {
        val resolvedEpCount = detail.episodes.size.coerceAtLeast(summary.episodeCount)
        val resolvedVid = summary.initialVid.ifBlank {
            detail.episodes.getOrNull((summary.initialEpisodeIndex - 1).coerceAtLeast(0))?.vid
                ?: detail.episodes.firstOrNull()?.vid
                ?: ""
        }
        return summary.copy(
            cover = summary.cover.ifBlank { detail.cover },
            episodeCount = resolvedEpCount,
            description = summary.description.ifBlank { detail.description },
            episodeLabel = summary.episodeLabel.ifBlank { detail.episodeLabel },
            initialVid = resolvedVid,
            followedCount = detail.followedCount.coerceAtLeast(summary.followedCount),
            seriesPlayCount = detail.seriesPlayCount.coerceAtLeast(summary.seriesPlayCount),
            quality = detail.quality ?: summary.quality,
            categoryNames = detail.categoryNames.ifEmpty { summary.categoryNames },
            displayTags = detail.displayTags.ifEmpty { summary.displayTags },
            gender = if (detail.gender >= 0) detail.gender else summary.gender,
            createTimeSec = if (detail.createTimeSec > 0L) detail.createTimeSec else summary.createTimeSec
        )
    }

    fun buildFeedExclusionSet(
        dislikedSeriesIds: Collection<String>,
        favoriteIds: Collection<String>,
        historyIds: Collection<String>,
        recentSeenIds: Collection<String>,
        sessionExcludedIds: Collection<String> = emptySet()
    ): Set<String> {
        val out = LinkedHashSet<String>()
        out.addAll(dislikedSeriesIds)
        out.addAll(favoriteIds)
        out.addAll(historyIds)
        out.addAll(recentSeenIds)
        out.addAll(sessionExcludedIds)
        out.remove("")
        return out
    }

    fun filterRecommendedItems(
        items: List<DramaSummary>,
        excludedIds: Set<String>,
        dislikedTags: Set<String>,
        qualityFilter: String
    ): List<DramaSummary> {
        if (items.isEmpty()) return emptyList()
        val lowerDislikedTags = dislikedTags.asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toHashSet()
        val seenInBatch = HashSet<String>(items.size)
        val out = ArrayList<DramaSummary>(items.size)
        for (item in items) {
            val sid = item.seriesId.trim()
            if (sid.isEmpty()) continue
            if (sid in excludedIds || !seenInBatch.add(sid)) continue
            if (lowerDislikedTags.isNotEmpty() && matchesAnyDislikedTag(item, lowerDislikedTags)) continue
            if (!matchesQualityFilter(item.quality, qualityFilter)) continue
            out.add(item)
        }
        return out
    }

    fun mergeLiveFirstPageAfterWarmStart(
        existingItems: List<DramaSummary>,
        currentPage: Int,
        liveItems: List<DramaSummary>
    ): List<DramaSummary> {
        if (existingItems.isEmpty()) return liveItems.distinctBy { it.seriesId }
        val keepCount = (currentPage + 1).coerceIn(1, existingItems.size)
        val kept = existingItems.take(keepCount)
        val keptIds = kept.mapTo(HashSet()) { it.seriesId }
        val merged = ArrayList<DramaSummary>(kept.size + liveItems.size)
        merged.addAll(kept)
        for (item in liveItems) {
            if (keptIds.add(item.seriesId)) {
                merged.add(item)
            }
        }
        return merged
    }

    fun mergeTailSoftRefresh(
        existingItems: List<DramaSummary>,
        currentPage: Int,
        liveItems: List<DramaSummary>
    ): List<DramaSummary> {
        return mergeLiveFirstPageAfterWarmStart(
            existingItems = existingItems,
            currentPage = currentPage,
            liveItems = liveItems
        )
    }

    fun interleaveMix622(
        realItems: List<DramaSummary>,
        comicItems: List<DramaSummary>,
        aiItems: List<DramaSummary>,
        maxOutput: Int = 20
    ): HotMixSplitResult {
        val target = maxOutput.coerceAtLeast(1)
        val seenIds = HashSet<String>()
        fun dedupe(list: List<DramaSummary>): MutableList<DramaSummary> {
            val out = ArrayList<DramaSummary>(list.size)
            for (item in list) {
                val sid = item.seriesId.trim()
                if (sid.isNotEmpty() && seenIds.add(sid)) {
                    out.add(item)
                }
            }
            return out
        }
        val realQ = dedupe(realItems)
        val comicQ = dedupe(comicItems)
        val aiQ = dedupe(aiItems)
        var rIdx = 0
        var cIdx = 0
        var aIdx = 0
        val merged = ArrayList<DramaSummary>(target)
        var slot = 0
        while (merged.size < target) {
            val want = MIX_622_PATTERN[slot % MIX_622_PATTERN.size]
            slot += 1
            val picked = when (want) {
                1 -> when {
                    rIdx < realQ.size -> realQ[rIdx++]
                    cIdx < comicQ.size -> comicQ[cIdx++]
                    aIdx < aiQ.size -> aiQ[aIdx++]
                    else -> null
                }
                3 -> when {
                    cIdx < comicQ.size -> comicQ[cIdx++]
                    rIdx < realQ.size -> realQ[rIdx++]
                    aIdx < aiQ.size -> aiQ[aIdx++]
                    else -> null
                }
                else -> when {
                    aIdx < aiQ.size -> aiQ[aIdx++]
                    rIdx < realQ.size -> realQ[rIdx++]
                    cIdx < comicQ.size -> comicQ[cIdx++]
                    else -> null
                }
            } ?: break
            merged.add(picked)
        }
        return HotMixSplitResult(
            merged = merged,
            remainingReal = if (rIdx < realQ.size) realQ.subList(rIdx, realQ.size).toList() else emptyList(),
            remainingComic = if (cIdx < comicQ.size) comicQ.subList(cIdx, comicQ.size).toList() else emptyList(),
            remainingAi = if (aIdx < aiQ.size) aiQ.subList(aIdx, aiQ.size).toList() else emptyList()
        )
    }

    fun primaryDiversityKey(item: DramaSummary): String {
        val displayTag = item.displayTags.firstOrNull { it.isNotBlank() }?.trim()
            ?: DramaTagger.pickDisplayTags(item.categoryNames.ifEmpty { item.tags }).firstOrNull()?.trim()
        if (!displayTag.isNullOrEmpty()) return displayTag.lowercase()
        val firstRaw = item.categoryNames.firstOrNull { it.isNotBlank() }?.trim()
            ?: item.tags.firstOrNull { it.isNotBlank() }?.trim()
        if (!firstRaw.isNullOrEmpty()) return firstRaw.lowercase()
        return if (item.genreCode > 0) "g${item.genreCode}:${item.artStyle}" else ""
    }

    fun rerankForDiversity(
        items: List<DramaSummary>,
        recentPrimaryTags: Collection<String> = emptyList()
    ): List<DramaSummary> {
        if (items.size <= 1) return items
        // 1. Suppress duplicate seasons / same-IP versions within the same batch
        val seenBases = HashSet<String>(items.size)
        val uniqueSeries = ArrayList<DramaSummary>(items.size)
        for (item in items) {
            val base = SeriesSeasonMatcher.parseTitle(item.title).normalizedBase
            if (base.length >= 2) {
                if (seenBases.add(base)) {
                    uniqueSeries.add(item)
                }
            } else {
                uniqueSeries.add(item)
            }
        }
        if (uniqueSeries.size <= 1) return uniqueSeries

        // 2. Greedy round-robin avoiding consecutive items with the same primary tag
        val remaining = uniqueSeries.toMutableList()
        val out = ArrayList<DramaSummary>(uniqueSeries.size)
        var lastKey = recentPrimaryTags.lastOrNull()?.trim()?.lowercase().orEmpty()
        while (remaining.isNotEmpty()) {
            var pickIdx = -1
            if (lastKey.isNotEmpty()) {
                for (i in remaining.indices) {
                    val key = primaryDiversityKey(remaining[i])
                    if (key != lastKey) {
                        pickIdx = i
                        break
                    }
                }
            }
            if (pickIdx < 0) pickIdx = 0
            val chosen = remaining.removeAt(pickIdx)
            out.add(chosen)
            val chosenKey = primaryDiversityKey(chosen)
            if (chosenKey.isNotEmpty()) {
                lastKey = chosenKey
            }
        }
        return out
    }

    fun matchesAnyDislikedTag(item: DramaSummary, lowerDislikedTags: Set<String>): Boolean {
        for (tag in item.tags) {
            if (tag.trim().lowercase() in lowerDislikedTags) return true
        }
        for (tag in item.displayTags) {
            if (tag.trim().lowercase() in lowerDislikedTags) return true
        }
        for (cat in item.categoryNames) {
            if (cat.trim().lowercase() in lowerDislikedTags) return true
        }
        return false
    }
}
