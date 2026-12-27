// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public enum ResumePlaybackPolicy {
    public static let maxAgeMs: Int64 = 7 * 24 * 60 * 60 * 1000

    public static func isSeriesCompleted(episodeIndex: Int, totalEpisodes: Int, positionMs: Int64, durationMs: Int64) -> Bool {
        guard totalEpisodes > 0, episodeIndex >= totalEpisodes, durationMs > 0 else { return false }
        return positionMs * 10 >= durationMs * 9
    }

    public static func isEligibleForAutoResume(
        state: ResumePlaybackState?,
        autoResumeEnabled: Bool,
        nowMs: Int64 = ByteHelpers.nowMs()
    ) -> Bool {
        guard autoResumeEnabled, let s = state else { return false }
        guard !s.seriesId.trimmingCharacters(in: .whitespaces).isEmpty, s.episodeIndex >= 2 else { return false }
        let age = nowMs - s.updatedAt
        guard age >= 0 && age <= maxAgeMs else { return false }
        return !isSeriesCompleted(episodeIndex: s.episodeIndex, totalEpisodes: s.totalEpisodes, positionMs: s.positionMs, durationMs: s.durationMs)
    }

    public static func isHistoryCompleted(_ entry: WatchHistoryEntry) -> Bool {
        isSeriesCompleted(episodeIndex: entry.lastEpisodeIndex, totalEpisodes: entry.totalEpisodes, positionMs: entry.positionMs, durationMs: entry.durationMs)
    }

    public struct SeriesEndSuggestion: Sendable {
        public let nextSeason: SeriesSeasonItem?
        public let recommended: RelatedDramaItem?
        public init(nextSeason: SeriesSeasonItem? = nil, recommended: RelatedDramaItem? = nil) {
            self.nextSeason = nextSeason
            self.recommended = recommended
        }
    }

    public static func resolveSeriesEndSuggestion(
        bundle: RelatedDramaBundle?,
        currentSeriesId: String,
        excludedSeriesIds: Set<String> = []
    ) -> SeriesEndSuggestion {
        guard let b = bundle else { return SeriesEndSuggestion() }
        let curIdx = b.seasons.firstIndex { $0.isCurrent || $0.summary.seriesId == currentSeriesId }
        let nextSeason: SeriesSeasonItem?
        if let idx = curIdx, idx + 1 < b.seasons.count {
            let cand = b.seasons[idx + 1]
            nextSeason = (!cand.summary.seriesId.isEmpty && cand.summary.seriesId != currentSeriesId) ? cand : nil
        } else {
            nextSeason = nil
        }
        let recommended = b.related.first { item in
            let sid = item.summary.seriesId
            return !sid.isEmpty && sid != currentSeriesId && !excludedSeriesIds.contains(sid)
        }
        return SeriesEndSuggestion(nextSeason: nextSeason, recommended: recommended)
    }
}
