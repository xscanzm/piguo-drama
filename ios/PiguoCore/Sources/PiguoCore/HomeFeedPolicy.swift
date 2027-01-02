// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public struct HotMixSplitResult: Sendable {
    public let merged: [DramaSummary]
    public let remReal: [DramaSummary]
    public let remComic: [DramaSummary]
    public let remAi: [DramaSummary]

    public init(
        merged: [DramaSummary],
        remReal: [DramaSummary],
        remComic: [DramaSummary],
        remAi: [DramaSummary]
    ) {
        self.merged = merged
        self.remReal = remReal
        self.remComic = remComic
        self.remAi = remAi
    }
}

public enum HomeFeedPolicy {
    public static let maxWarmStartItems = 1
    public static let maxQualityExtraPages = 2
    public static let recentSeenWindowDays = 30
    public static let flashSeenWindowDays = 5
    private static let mix622Pattern: [Int] = [1, 1, 3, 1, 1, 4, 1, 1, 3, 4]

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

    public static func interleaveMix622(
        realItems: [DramaSummary],
        comicItems: [DramaSummary],
        aiItems: [DramaSummary],
        maxOutput: Int = 20
    ) -> HotMixSplitResult {
        let target = max(1, maxOutput)
        var seenIds = Set<String>()
        func dedupe(_ list: [DramaSummary]) -> [DramaSummary] {
            var out: [DramaSummary] = []
            out.reserveCapacity(list.count)
            for item in list {
                let sid = item.seriesId.trimmingCharacters(in: .whitespacesAndNewlines)
                if !sid.isEmpty && seenIds.insert(sid).inserted {
                    out.append(item)
                }
            }
            return out
        }
        let realQ = dedupe(realItems)
        let comicQ = dedupe(comicItems)
        let aiQ = dedupe(aiItems)
        var rIdx = 0
        var cIdx = 0
        var aIdx = 0
        var merged: [DramaSummary] = []
        merged.reserveCapacity(target)
        var slot = 0
        while merged.count < target {
            let want = mix622Pattern[slot % mix622Pattern.count]
            slot += 1
            let picked: DramaSummary?
            switch want {
            case 1:
                if rIdx < realQ.count { picked = realQ[rIdx]; rIdx += 1 }
                else if cIdx < comicQ.count { picked = comicQ[cIdx]; cIdx += 1 }
                else if aIdx < aiQ.count { picked = aiQ[aIdx]; aIdx += 1 }
                else { picked = nil }
            case 3:
                if cIdx < comicQ.count { picked = comicQ[cIdx]; cIdx += 1 }
                else if rIdx < realQ.count { picked = realQ[rIdx]; rIdx += 1 }
                else if aIdx < aiQ.count { picked = aiQ[aIdx]; aIdx += 1 }
                else { picked = nil }
            default:
                if aIdx < aiQ.count { picked = aiQ[aIdx]; aIdx += 1 }
                else if rIdx < realQ.count { picked = realQ[rIdx]; rIdx += 1 }
                else if cIdx < comicQ.count { picked = comicQ[cIdx]; cIdx += 1 }
                else { picked = nil }
            }
            guard let item = picked else { break }
            merged.append(item)
        }
        return HotMixSplitResult(
            merged: merged,
            remReal: rIdx < realQ.count ? Array(realQ[rIdx...]) : [],
            remComic: cIdx < comicQ.count ? Array(comicQ[cIdx...]) : [],
            remAi: aIdx < aiQ.count ? Array(aiQ[aIdx...]) : []
        )
    }

    public static func primaryDiversityKey(_ item: DramaSummary) -> String {
        if let display = item.displayTags.first(where: { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) {
            return display.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        }
        let source = item.categoryNames.isEmpty ? item.tags : item.categoryNames
        if let picked = DramaTagger.pickDisplayTags(source).first?.trimmingCharacters(in: .whitespacesAndNewlines),
           !picked.isEmpty {
            return picked.lowercased()
        }
        if let firstRaw = item.categoryNames.first(where: { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty })
            ?? item.tags.first(where: { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) {
            return firstRaw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        }
        return item.genreCode > 0 ? "g\(item.genreCode):\(item.artStyle)" : ""
    }

    public static func rerankForDiversity(
        items: [DramaSummary],
        recentPrimaryTags: [String] = []
    ) -> [DramaSummary] {
        guard items.count > 1 else { return items }
        var seenBases = Set<String>()
        var uniqueSeries: [DramaSummary] = []
        uniqueSeries.reserveCapacity(items.count)
        for item in items {
            let base = SeriesSeasonMatcher.parseTitle(item.title).normalizedBase
            if base.count >= 2 {
                if seenBases.insert(base).inserted {
                    uniqueSeries.append(item)
                }
            } else {
                uniqueSeries.append(item)
            }
        }
        guard uniqueSeries.count > 1 else { return uniqueSeries }

        var remaining = uniqueSeries
        var out: [DramaSummary] = []
        out.reserveCapacity(uniqueSeries.count)
        var lastKey = recentPrimaryTags.last?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        while !remaining.isEmpty {
            var pickIdx = -1
            if !lastKey.isEmpty {
                for i in remaining.indices {
                    if primaryDiversityKey(remaining[i]) != lastKey {
                        pickIdx = i
                        break
                    }
                }
            }
            if pickIdx < 0 { pickIdx = 0 }
            let chosen = remaining.remove(at: pickIdx)
            out.append(chosen)
            let chosenKey = primaryDiversityKey(chosen)
            if !chosenKey.isEmpty {
                lastKey = chosenKey
            }
        }
        return out
    }

    public static func matchesAnyDislikedTag(_ item: DramaSummary, _ lowerDisliked: Set<String>) -> Bool {
        guard !lowerDisliked.isEmpty else { return false }
        let normalizedDisliked = Set(lowerDisliked.map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }.filter { !$0.isEmpty })
        guard !normalizedDisliked.isEmpty else { return false }
        for t in item.tags where normalizedDisliked.contains(t.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()) { return true }
        for t in item.displayTags where normalizedDisliked.contains(t.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()) { return true }
        for c in item.categoryNames where normalizedDisliked.contains(c.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()) { return true }
        return false
    }
}
