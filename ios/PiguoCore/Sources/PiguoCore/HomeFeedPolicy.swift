// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public enum HomeFeedPolicy {
    public static let maxWarmStartItems = 1
    public static let maxQualityExtraPages = 2
    public static let recentSeenWindowDays = 7

    public static func matchesQualityFilter(_ quality: DramaQualityReport?, qualityFilter: String) -> Bool {
        switch qualityFilter {
        case "no_c": return quality == nil || quality?.isPending == true || quality?.grade != "C"
        case "as_only": return quality.map { !$0.isPending && ($0.grade == "S" || $0.grade == "A") } ?? false
        default: return true
        }
    }

    public static func mergeDetailIntoSummary(_ summary: DramaSummary, detail: DramaDetail) -> DramaSummary {
        var out = summary
        out.cover = summary.cover.ifBlank { detail.cover }
        out.episodeCount = max(detail.episodes.count, summary.episodeCount)
        out.description = summary.description.ifBlank { detail.description }
        out.episodeLabel = summary.episodeLabel.ifBlank { detail.episodeLabel }
        if summary.initialVid.trimmingCharacters(in: .whitespaces).isEmpty {
            let idx = max(0, summary.initialEpisodeIndex - 1)
            out.initialVid = idx < detail.episodes.count ? detail.episodes[idx].vid : (detail.episodes.first?.vid ?? "")
        }
        out.followedCount = max(detail.followedCount, summary.followedCount)
        out.seriesPlayCount = max(detail.seriesPlayCount, summary.seriesPlayCount)
        out.quality = detail.quality ?? summary.quality
        out.categoryNames = detail.categoryNames.isEmpty ? summary.categoryNames : detail.categoryNames
        out.displayTags = detail.displayTags.isEmpty ? summary.displayTags : detail.displayTags
        out.gender = detail.gender >= 0 ? detail.gender : summary.gender
        out.createTimeSec = detail.createTimeSec > 0 ? detail.createTimeSec : summary.createTimeSec
        return out
    }

    public static func buildFeedExclusionSet(
        dislikedSeriesIds: [String],
        favoriteIds: [String],
        historyIds: [String],
        recentSeenIds: [String],
        sessionExcludedIds: Set<String> = []
    ) -> Set<String> {
        var out = Set<String>()
        out.formUnion(dislikedSeriesIds)
        out.formUnion(favoriteIds)
        out.formUnion(historyIds)
        out.formUnion(recentSeenIds)
        out.formUnion(sessionExcludedIds)
        out.remove("")
        return out
    }

    public static func filterRecommendedItems(
        items: [DramaSummary],
        excludedIds: Set<String>,
        dislikedTags: Set<String>,
        qualityFilter: String
    ) -> [DramaSummary] {
        guard !items.isEmpty else { return [] }
        let lowerDisliked = Set(dislikedTags.map { $0.trimmingCharacters(in: .whitespaces).lowercased() }.filter { !$0.isEmpty })
        var seen = Set<String>()
        var out: [DramaSummary] = []
        for item in items {
            let sid = item.seriesId.trimmingCharacters(in: .whitespaces)
            guard !sid.isEmpty, !excludedIds.contains(sid), seen.insert(sid).inserted else { continue }
            if !lowerDisliked.isEmpty && matchesAnyDislikedTag(item, lowerDisliked) { continue }
            if !matchesQualityFilter(item.quality, qualityFilter: qualityFilter) { continue }
            out.append(item)
        }
        return out
    }

    private static func matchesAnyDislikedTag(_ item: DramaSummary, _ lowerDisliked: Set<String>) -> Bool {
        for t in item.tags where lowerDisliked.contains(t.trimmingCharacters(in: .whitespaces).lowercased()) { return true }
        for t in item.displayTags where lowerDisliked.contains(t.trimmingCharacters(in: .whitespaces).lowercased()) { return true }
        for c in item.categoryNames where lowerDisliked.contains(c.trimmingCharacters(in: .whitespaces).lowercased()) { return true }
        return false
    }
}
