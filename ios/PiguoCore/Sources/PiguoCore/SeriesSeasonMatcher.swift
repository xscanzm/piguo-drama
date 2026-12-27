// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public struct ParsedSeasonTitle: Equatable, Sendable {
    public let rawTitle: String
    public let baseTitle: String
    public let normalizedBase: String
    public let seasonNumber: Int?
    public let seasonLabel: String
}

public struct SeriesSeasonItem: Equatable, Identifiable, Sendable {
    public var id: String { summary.seriesId }
    public let summary: DramaSummary
    public let seasonNumber: Int?
    public let displayLabel: String
    public let isCurrent: Bool
}

public enum RelatedDramaKind: Equatable, Sendable {
    case otherVersion
    case similar
}

public struct RelatedDramaItem: Equatable, Identifiable, Sendable {
    public var id: String { summary.seriesId }
    public let summary: DramaSummary
    public let kind: RelatedDramaKind
    public let badge: String
}

public struct RelatedDramaBundle: Sendable {
    public let keyword: String
    public let seasons: [SeriesSeasonItem]
    public let related: [RelatedDramaItem]
    public let nextPage: Int
    public let hasMore: Bool
    public let cursor: SearchCursor?
    public let officialSeriesIds: Set<String>
    public let officialOtherVersionIds: Set<String>

    public init(
        keyword: String,
        seasons: [SeriesSeasonItem],
        related: [RelatedDramaItem],
        nextPage: Int = 2,
        hasMore: Bool = false,
        cursor: SearchCursor? = nil,
        officialSeriesIds: Set<String> = [],
        officialOtherVersionIds: Set<String> = []
    ) {
        self.keyword = keyword
        self.seasons = seasons
        self.related = related
        self.nextPage = nextPage
        self.hasMore = hasMore
        self.cursor = cursor
        self.officialSeriesIds = officialSeriesIds
        self.officialOtherVersionIds = officialOtherVersionIds
    }
}

public enum SeriesSeasonMatcher {
    private static let stripNoise = try! NSRegularExpression(pattern: "[\\s：:·\\-—_~，,。.！!？?、（）()【】\\[\\]《》<>“”\"']+")
    private static let trailingSep = try! NSRegularExpression(pattern: "[\\s：:·\\-—_、，,]+$")
    private static let shortPrefixSplit = try! NSRegularExpression(pattern: "\\s*(?:[：:，,—－]|\\s+-\\s+)\\s*")

    private static let patternDiSeason = try! NSRegularExpression(
        pattern: "^(.*?)([\\s：:·\\-—_,，]*(?:[（(\\[【]\\s*)?第([一二三四五六七八九十两\\d]+)([季部篇辑])(?:(?:[：:·\\-—\\s]|之)[^）)\\]】]*)?(?:\\s*[）)\\]】])?)$"
    )
    private static let patternBracketPart = try! NSRegularExpression(
        pattern: "^(.*?)([\\s：:·\\-—_]*[（(\\[【]\\s*([上中下终])([季部篇集]?)\\s*[）)\\]】])$"
    )
    private static let patternSuffixPart = try! NSRegularExpression(
        pattern: "^(.*?)([\\s：:·\\-—_]*([上中下终])([季部篇集]))$"
    )
    private static let patternBracketNum = try! NSRegularExpression(
        pattern: "^(.*?)([\\s：:·\\-—_]*[（(\\[【]\\s*([一二三四五六七八九十两\\d]+)\\s*[）)\\]】])$"
    )
    private static let patternSequelSpinoff = try! NSRegularExpression(
        pattern: "^(.*?)([\\s：:·\\-—_]*(?:[（(\\[【]\\s*)?(续集|番外篇?)(?:\\s*[）)\\]】])?)$"
    )
    private static let patternNumWithSubtitle = try! NSRegularExpression(
        pattern: "^(.*?)([\\s·\\-—_]*(?<!\\d)(1[0-9]|20|[1-9])\\s*[：:·\\-—]\\s*(.+))$"
    )
    private static let patternTrailingNumOrRoman = try! NSRegularExpression(
        pattern: "^(.*?)([\\s：:·\\-—_]*(?:[（(\\[【]\\s*)?(?:(?<!\\d)(1[0-9]|20|[1-9])|(?<![A-Za-z\\u2160-\\u216F])(III|II|IV|IX|VIII|VII|VI|V|X|I|Ⅲ|Ⅱ|Ⅳ|Ⅴ|Ⅰ))(?:\\s*[）)\\]】])?)$"
    )

    private static let zhDigits: [Character: Int] = [
        "一": 1, "二": 2, "两": 2, "三": 3, "四": 4, "五": 5, "六": 6, "七": 7, "八": 8, "九": 9
    ]
    private static let romanMap: [String: Int] = [
        "I": 1, "II": 2, "III": 3, "IV": 4, "V": 5, "VI": 6, "VII": 7, "VIII": 8, "IX": 9, "X": 10,
        "Ⅰ": 1, "Ⅱ": 2, "Ⅲ": 3, "Ⅳ": 4, "Ⅴ": 5
    ]

    private static func matchEntire(_ regex: NSRegularExpression, _ text: String) -> [String]? {
        let ns = text as NSString
        guard let m = regex.firstMatch(in: text, range: NSRange(location: 0, length: ns.length)),
              m.range.location == 0 && m.range.length == ns.length else {
            return nil
        }
        return (0..<m.numberOfRanges).map { idx in
            let r = m.range(at: idx)
            return r.location != NSNotFound ? ns.substring(with: r) : ""
        }
    }

    private static func replaceAll(_ regex: NSRegularExpression, _ text: String, with template: String) -> String {
        let ns = text as NSString
        return regex.stringByReplacingMatches(in: text, range: NSRange(location: 0, length: ns.length), withTemplate: template)
    }

    public static func parseChineseOrArabicInt(_ token: String) -> Int? {
        let clean = token.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        if let v = Int(clean), (1...999).contains(v) { return v }
        if let v = romanMap[clean.uppercased()] { return v }
        if clean == "十" { return 10 }
        if let idx = clean.firstIndex(of: "十") {
            let left = String(clean[..<idx])
            let right = String(clean[clean.index(after: idx)...])
            let tens: Int
            if left.isEmpty { tens = 1 }
            else if left.count == 1, let v = zhDigits[left.first!] { tens = v }
            else { return nil }
            let ones: Int
            if right.isEmpty { ones = 0 }
            else if right.count == 1, let v = zhDigits[right.first!] { ones = v }
            else { return nil }
            return tens * 10 + ones
        }
        if clean.count == 1 { return zhDigits[clean.first!] }
        return nil
    }

    public static func normalizeForMatch(_ text: String) -> String {
        replaceAll(stripNoise, text, with: "").lowercased()
    }

    public static func normalizeForFuzzyMatch(_ text: String) -> String {
        normalizeForMatch(text)
            .replacingOccurrences(of: "她", with: "他")
            .replacingOccurrences(of: "它", with: "他")
            .replacingOccurrences(of: "妳", with: "你")
    }

    static func levenshteinDistanceAtMost1(_ a: String, _ b: String) -> Bool {
        if a == b { return true }
        let ca = Array(a)
        let cb = Array(b)
        if abs(ca.count - cb.count) > 1 { return false }
        if ca.count == cb.count {
            var diffs = 0
            for i in 0..<ca.count where ca[i] != cb[i] {
                diffs += 1
                if diffs > 1 { return false }
            }
            return true
        }
        let shorter = ca.count < cb.count ? ca : cb
        let longer = ca.count < cb.count ? cb : ca
        var i = 0, j = 0
        var skipped = false
        while i < shorter.count && j < longer.count {
            if shorter[i] == longer[j] {
                i += 1; j += 1
            } else if skipped {
                return false
            } else {
                skipped = true; j += 1
            }
        }
        return true
    }

    private static func isFuzzyBaseEquivalent(_ a: String, _ b: String) -> Bool {
        guard !a.isEmpty && !b.isEmpty else { return false }
        if a == b { return true }
        return a.count >= 6 && b.count >= 6 && levenshteinDistanceAtMost1(a, b)
    }

    public static func parseTitle(_ rawTitle: String) -> ParsedSeasonTitle {
        let trimmed = rawTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            return ParsedSeasonTitle(rawTitle: rawTitle, baseTitle: "", normalizedBase: "", seasonNumber: nil, seasonLabel: "")
        }
        func makeResult(_ rawBase: String, _ num: Int?, _ label: String) -> ParsedSeasonTitle? {
            let base = replaceAll(trailingSep, rawBase.trimmingCharacters(in: .whitespacesAndNewlines), with: "")
            let norm = normalizeForMatch(base)
            guard norm.count >= 2 else { return nil }
            return ParsedSeasonTitle(rawTitle: rawTitle, baseTitle: base, normalizedBase: norm, seasonNumber: num, seasonLabel: label)
        }

        if let m = matchEntire(patternDiSeason, trimmed), let num = parseChineseOrArabicInt(m[3]),
           let r = makeResult(m[1], num, "第\(num)\(m[4])") { return r }

        if let m = matchEntire(patternBracketPart, trimmed) {
            let part = m[3]
            let unit = m[4]
            let num: Int? = part == "上" ? 1 : part == "中" ? 2 : part == "下" ? 3 : part == "终" ? 99 : nil
            let label = unit.isEmpty ? "\(part)部" : "\(part)\(unit)"
            if let r = makeResult(m[1], num, label) { return r }
        }

        if let m = matchEntire(patternSuffixPart, trimmed) {
            let part = m[3]
            let unit = m[4]
            let num: Int? = part == "上" ? 1 : part == "中" ? 2 : part == "下" ? 3 : part == "终" ? 99 : nil
            if let r = makeResult(m[1], num, "\(part)\(unit)") { return r }
        }

        if let m = matchEntire(patternBracketNum, trimmed),
           let num = parseChineseOrArabicInt(m[3]), (1...30).contains(num) {
            let tc = m[1].trimmingCharacters(in: .whitespaces).last
            if tc != "第" && tc != "榜", let r = makeResult(m[1], num, "第\(num)季") { return r }
        }

        if let m = matchEntire(patternSequelSpinoff, trimmed) {
            let num = m[3] == "续集" ? 2 : 98
            if let r = makeResult(m[1], num, m[3]) { return r }
        }

        if let m = matchEntire(patternNumWithSubtitle, trimmed),
           let num = parseChineseOrArabicInt(m[3]), (1...20).contains(num) {
            let tc = m[1].trimmingCharacters(in: .whitespaces).last
            if tc != "第" && tc != "榜", let r = makeResult(m[1], num, "第\(num)季") { return r }
        }

        if let m = matchEntire(patternTrailingNumOrRoman, trimmed) {
            let tok = m[3].isEmpty ? m[4] : m[3]
            if let num = parseChineseOrArabicInt(tok), (1...20).contains(num) {
                let tc = m[1].trimmingCharacters(in: .whitespaces).last
                if tc != "第" && tc != "榜", let r = makeResult(m[1], num, "第\(num)季") { return r }
            }
        }

        let cleanBase = replaceAll(trailingSep, trimmed, with: "")
        return ParsedSeasonTitle(rawTitle: rawTitle, baseTitle: cleanBase, normalizedBase: normalizeForMatch(cleanBase), seasonNumber: nil, seasonLabel: "")
    }

    public static func extractSearchKeyword(_ rawTitle: String) -> String {
        parseTitle(rawTitle).baseTitle.ifBlank { rawTitle.trimmingCharacters(in: .whitespacesAndNewlines) }
    }

    public static func extractShortPrefixKeyword(_ baseTitle: String) -> String? {
        let clean = baseTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        let ns = clean as NSString
        guard let m = shortPrefixSplit.firstMatch(in: clean, range: NSRange(location: 0, length: ns.length)) else { return nil }
        let rawPrefix = ns.substring(to: m.range.location).trimmingCharacters(in: .whitespacesAndNewlines)
        let prefix = replaceAll(trailingSep, rawPrefix, with: "")
        guard prefix.count >= 4 && normalizeForMatch(prefix).count >= 4 && prefix != clean else { return nil }
        return prefix
    }

    public static func preferBetterSummary(_ a: DramaSummary, _ b: DramaSummary) -> DramaSummary {
        let pa = parseTitle(a.title)
        let pb = parseTitle(b.title)
        let betterTitle: String
        if pb.seasonNumber != nil && pa.seasonNumber == nil { betterTitle = b.title }
        else if pa.seasonNumber != nil && pb.seasonNumber == nil { betterTitle = a.title }
        else if b.title.count > a.title.count && !a.title.trimmingCharacters(in: .whitespaces).isEmpty { betterTitle = b.title }
        else { betterTitle = a.title.ifBlank { b.title } }
        var out = a
        out.title = betterTitle
        out.cover = a.cover.ifBlank { b.cover }
        out.episodeCount = max(a.episodeCount, b.episodeCount)
        out.description = b.description.count > a.description.count ? b.description : a.description.ifBlank { b.description }
        out.tags = a.tags.isEmpty ? b.tags : a.tags
        out.episodeLabel = a.episodeLabel.ifBlank { b.episodeLabel }
        out.followedCount = max(a.followedCount, b.followedCount)
        out.seriesPlayCount = max(a.seriesPlayCount, b.seriesPlayCount)
        out.quality = a.quality ?? b.quality
        out.categoryNames = a.categoryNames.isEmpty ? b.categoryNames : a.categoryNames
        out.displayTags = a.displayTags.isEmpty ? b.displayTags : a.displayTags
        out.gender = a.gender >= 0 ? a.gender : b.gender
        out.createTimeSec = a.createTimeSec > 0 ? a.createTimeSec : b.createTimeSec
        return out
    }

    public static func classifyRelatedDramas(
        current: DramaSummary,
        searchCandidates: [DramaSummary],
        officialSeriesIds: Set<String> = [],
        officialOtherVersionIds: Set<String> = []
    ) -> ([SeriesSeasonItem], [RelatedDramaItem]) {
        let curParsed = parseTitle(current.title)
        guard curParsed.normalizedBase.count >= 2 else { return ([], []) }
        let curFuzzy = normalizeForFuzzyMatch(curParsed.baseTitle)

        let currentInOther = !current.seriesId.isEmpty && officialOtherVersionIds.contains(current.seriesId)
        let effSeries = currentInOther ? officialOtherVersionIds : officialSeriesIds
        let effOther = currentInOther ? officialSeriesIds : officialOtherVersionIds

        var orderedIds: [String] = []
        var deduped: [String: DramaSummary] = [:]
        func upsert(_ cand: DramaSummary) {
            if let existing = deduped[cand.seriesId] {
                deduped[cand.seriesId] = preferBetterSummary(existing, cand)
            } else {
                orderedIds.append(cand.seriesId)
                deduped[cand.seriesId] = cand
            }
        }
        if !current.seriesId.isEmpty { upsert(current) }
        for cand in searchCandidates {
            if cand.seriesId.isEmpty { continue }
            if cand.episodeCount <= 0 && cand.seriesId != current.seriesId { continue }
            upsert(cand)
        }

        let effectiveCurrent = deduped[current.seriesId] ?? current
        let effectiveCurFuzzy = normalizeForFuzzyMatch(parseTitle(effectiveCurrent.title).baseTitle).ifEmpty { curFuzzy }
        let restrictOther = currentInOther && officialOtherVersionIds.count >= 2

        var sameSeriesRaw: [(DramaSummary, ParsedSeasonTitle)] = []
        var remaining: [(DramaSummary, ParsedSeasonTitle)] = []

        for sid in orderedIds {
            guard let item = deduped[sid] else { continue }
            let parsed = parseTitle(item.title)
            let candFuzzy = normalizeForFuzzyMatch(parsed.baseTitle)
            let isSame: Bool
            if item.seriesId == current.seriesId { isSame = true }
            else if effOther.contains(item.seriesId) { isSame = false }
            else if effSeries.contains(item.seriesId) { isSame = true }
            else if restrictOther { isSame = false }
            else { isSame = isFuzzyBaseEquivalent(effectiveCurFuzzy, candFuzzy) }
            if isSame { sameSeriesRaw.append((item, parsed)) }
            else { remaining.append((item, parsed)) }
        }

        let seasons: [SeriesSeasonItem]
        let relatedPool: [(DramaSummary, ParsedSeasonTitle)]
        if sameSeriesRaw.count >= 2 {
            let hasExplicitFirst = sameSeriesRaw.contains { $0.1.seasonNumber == 1 }
            seasons = sameSeriesRaw.map { item, parsed -> (Int, SeriesSeasonItem) in
                let sortOrder: Int
                let label: String
                if !parsed.seasonLabel.isEmpty {
                    sortOrder = parsed.seasonNumber ?? Int.max
                    label = parsed.seasonLabel
                } else if !hasExplicitFirst {
                    sortOrder = 1
                    label = "第1季"
                } else {
                    sortOrder = 0
                    label = "同系列"
                }
                return (sortOrder, SeriesSeasonItem(
                    summary: item,
                    seasonNumber: parsed.seasonNumber ?? sortOrder,
                    displayLabel: label,
                    isCurrent: item.seriesId == current.seriesId
                ))
            }.sorted { a, b in
                if a.0 != b.0 { return a.0 < b.0 }
                if a.1.isCurrent != b.1.isCurrent { return a.1.isCurrent }
                if a.1.summary.title.count != b.1.summary.title.count { return a.1.summary.title.count < b.1.summary.title.count }
                return a.1.summary.seriesId < b.1.summary.seriesId
            }.map { $0.1 }
            relatedPool = remaining
        } else {
            seasons = []
            relatedPool = orderedIds.compactMap { deduped[$0] }
                .filter { $0.seriesId != current.seriesId }
                .map { ($0, parseTitle($0.title)) }
        }

        var otherItems: [RelatedDramaItem] = []
        var similarItems: [RelatedDramaItem] = []
        for (item, parsed) in relatedPool where item.seriesId != current.seriesId {
            if effOther.contains(item.seriesId) {
                let badge = parsed.seasonLabel.isEmpty ? "其他版本" : "其他版本 · \(parsed.seasonLabel)"
                otherItems.append(RelatedDramaItem(summary: item, kind: .otherVersion, badge: badge))
            } else {
                similarItems.append(RelatedDramaItem(summary: item, kind: .similar, badge: parsed.seasonLabel))
            }
        }
        return (seasons, otherItems + similarItems)
    }

    public static func matchAndSortSeasons(current: DramaSummary, searchCandidates: [DramaSummary]) -> [SeriesSeasonItem] {
        classifyRelatedDramas(current: current, searchCandidates: searchCandidates).0
    }
}
