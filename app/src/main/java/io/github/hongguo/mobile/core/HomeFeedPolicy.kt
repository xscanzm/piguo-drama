// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

object HomeFeedPolicy {
    const val MAX_WARM_START_ITEMS = 1
    const val MAX_QUALITY_EXTRA_PAGES = 2
    const val RECENT_SEEN_WINDOW_DAYS = 7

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

    private fun matchesAnyDislikedTag(item: DramaSummary, lowerDislikedTags: Set<String>): Boolean {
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
