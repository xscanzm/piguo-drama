// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public struct PiguoError: Error, LocalizedError {
    public let message: String
    public var errorDescription: String? { message }

    public init(_ message: String) {
        self.message = message
    }

    public static func message(_ text: String) -> PiguoError {
        PiguoError(text)
    }
}

public struct EmptyResponseError: Error, LocalizedError {
    public let message: String
    public var errorDescription: String? { message }
    public init(_ message: String) { self.message = message }
}

public struct ByteVc2OnlyError: Error, LocalizedError {
    public let message: String
    public var errorDescription: String? { message }
    public init(_ message: String) { self.message = message }
}

public struct IncompleteEncryptionError: Error, LocalizedError {
    public let message: String
    public var errorDescription: String? { message }
    public init(_ message: String) { self.message = message }
}

public struct StreamingNotSupportedError: Error, LocalizedError {
    public let message: String
    public var errorDescription: String? { message }
    public init(_ message: String) { self.message = message }
}

public struct WebFeedRateLimitError: Error, LocalizedError {
    public let retryAfterSec: Int
    public let message: String
    public var errorDescription: String? { message }
    public init(retryAfterSec: Int, message: String) {
        self.retryAfterSec = retryAfterSec
        self.message = message
    }
}

public enum CatalogCategory: String, CaseIterable, Identifiable, Codable, Sendable {
    case hotDrama = "hot-drama"
    case newDrama = "new-drama-rank"
    case realDrama = "real-drama"
    case comicDrama = "comic-drama"
    case aiDrama = "ai-drama"
    case hotReal = "hot-real-drama"
    case hotComic = "hot-comic-drama"
    case hotAi = "hot-ai-drama"

    public var id: String { rawValue }
    public var key: String { rawValue }

    public var label: String {
        switch self {
        case .hotDrama: return "热播总榜"
        case .newDrama: return "新剧榜"
        case .realDrama: return "短剧"
        case .comicDrama: return "漫剧"
        case .aiDrama: return "AI剧"
        case .hotReal: return "真人热榜"
        case .hotComic: return "漫剧热榜"
        case .hotAi: return "AI热榜"
        }
    }

    public var isRanking: Bool {
        switch self {
        case .hotDrama, .newDrama, .hotReal, .hotComic, .hotAi: return true
        case .realDrama, .comicDrama, .aiDrama: return false
        }
    }
}

public enum QualityPreference: String, CaseIterable, Identifiable, Codable, Sendable {
    case auto = "auto"
    case p1080 = "1080p"
    case p720 = "720p"
    case p540 = "540p"
    case p480 = "480p"
    case p360 = "360p"

    public var id: String { rawValue }
    public var key: String { rawValue }

    public var label: String {
        switch self {
        case .auto: return "自动 (1080P优先)"
        case .p1080: return "1080P 超清"
        case .p720: return "720P 高清"
        case .p540: return "540P 标清"
        case .p480: return "480P 流畅"
        case .p360: return "360P 省流"
        }
    }

    public var targetPixels: Int {
        switch self {
        case .auto: return 0
        case .p1080: return 1080
        case .p720: return 720
        case .p540: return 540
        case .p480: return 480
        case .p360: return 360
        }
    }

    public static func fromKey(_ key: String) -> QualityPreference {
        QualityPreference(rawValue: key.lowercased()) ?? .auto
    }
}

public struct DramaQualityReport: Codable, Equatable, Sendable {
    public var score: Float
    public var grade: String
    public var isDarkHorse: Bool = false
    public var episodeCount: Int
    public var followedCount: Int64
    public var seriesPlayCount: Int64
    public var totalDiggCount: Int64
    public var avgEpisodeDigg: Int64
    public var storyRetention: Float
    public var diggPerFollow: Float
    public var ep1Digg: Int64 = 0
    public var ep2Digg: Int64 = 0
    public var midTailDigg: Int64 = 0
    public var tailCollapsed: Bool = false
    public var qualityScore: Float = 0
    public var heatScore: Float = 0
    public var confidence: Float = 1
    public var isPending: Bool = false
    public var ageDays: Int = -1
    public var createTimeSec: Int64 = 0
    public var isCompleted: Bool? = nil
    public var endRetention: Float = 0
    public var cliffDrop: Float = 0
    public var cliffEpisode: Int = -1
    public var stability: Float = 0
    public var baseDigg: Int64 = 0
    public var commentPerFollow: Float = 0
    public var officialRating: Float? = nil
    public var platformScore: Float? = nil
    public var sRetMid: Float = 0
    public var sRetEnd: Float = 0
    public var sCliff: Float = 0
    public var sInter: Float = 0
    public var sHeatAvg: Float = 0
    public var sHeatFav: Float = 0
    public var sHeatPlay: Float = 0
    public var verdict: String = ""

    public init(
        score: Float,
        grade: String,
        isDarkHorse: Bool = false,
        episodeCount: Int,
        followedCount: Int64,
        seriesPlayCount: Int64,
        totalDiggCount: Int64,
        avgEpisodeDigg: Int64,
        storyRetention: Float,
        diggPerFollow: Float,
        ep1Digg: Int64 = 0,
        ep2Digg: Int64 = 0,
        midTailDigg: Int64 = 0,
        tailCollapsed: Bool = false,
        qualityScore: Float = 0,
        heatScore: Float = 0,
        confidence: Float = 1,
        isPending: Bool = false,
        ageDays: Int = -1,
        createTimeSec: Int64 = 0,
        isCompleted: Bool? = nil,
        endRetention: Float = 0,
        cliffDrop: Float = 0,
        cliffEpisode: Int = -1,
        stability: Float = 0,
        baseDigg: Int64 = 0,
        commentPerFollow: Float = 0,
        officialRating: Float? = nil,
        platformScore: Float? = nil,
        sRetMid: Float = 0,
        sRetEnd: Float = 0,
        sCliff: Float = 0,
        sInter: Float = 0,
        sHeatAvg: Float = 0,
        sHeatFav: Float = 0,
        sHeatPlay: Float = 0,
        verdict: String = ""
    ) {
        self.score = score
        self.grade = grade
        self.isDarkHorse = isDarkHorse
        self.episodeCount = episodeCount
        self.followedCount = followedCount
        self.seriesPlayCount = seriesPlayCount
        self.totalDiggCount = totalDiggCount
        self.avgEpisodeDigg = avgEpisodeDigg
        self.storyRetention = storyRetention
        self.diggPerFollow = diggPerFollow
        self.ep1Digg = ep1Digg
        self.ep2Digg = ep2Digg
        self.midTailDigg = midTailDigg
        self.tailCollapsed = tailCollapsed
        self.qualityScore = qualityScore
        self.heatScore = heatScore
        self.confidence = confidence
        self.isPending = isPending
        self.ageDays = ageDays
        self.createTimeSec = createTimeSec
        self.isCompleted = isCompleted
        self.endRetention = endRetention
        self.cliffDrop = cliffDrop
        self.cliffEpisode = cliffEpisode
        self.stability = stability
        self.baseDigg = baseDigg
        self.commentPerFollow = commentPerFollow
        self.officialRating = officialRating
        self.platformScore = platformScore
        self.sRetMid = sRetMid
        self.sRetEnd = sRetEnd
        self.sCliff = sCliff
        self.sInter = sInter
        self.sHeatAvg = sHeatAvg
        self.sHeatFav = sHeatFav
        self.sHeatPlay = sHeatPlay
        self.verdict = verdict
    }
}

public struct DramaSummary: Codable, Equatable, Identifiable, Sendable {
    public var id: String { seriesId }
    public var seriesId: String
    public var title: String
    public var cover: String = ""
    public var episodeCount: Int = 0
    public var description: String = ""
    public var tags: [String] = []
    public var rank: Int? = nil
    public var heat: String = ""
    public var episodeLabel: String = ""
    public var initialVid: String = ""
    public var initialEpisodeIndex: Int = 1
    public var recommendInfo: String = ""
    public var recFilterInfo: String = ""
    public var followedCount: Int64 = 0
    public var seriesPlayCount: Int64 = 0
    public var quality: DramaQualityReport? = nil
    public var categoryNames: [String] = []
    public var displayTags: [String] = []
    public var gender: Int = -1
    public var createTimeSec: Int64 = 0
    public var isNewTag: Bool = false
    public var officialRating: Float? = nil
    public var platformScore: Float? = nil
    public var feedEntryId: String = ""
    public var genreCode: Int = 0
    public var artStyle: String = ""

    public init(
        seriesId: String,
        title: String,
        cover: String = "",
        episodeCount: Int = 0,
        description: String = "",
        tags: [String] = [],
        rank: Int? = nil,
        heat: String = "",
        episodeLabel: String = "",
        initialVid: String = "",
        initialEpisodeIndex: Int = 1,
        recommendInfo: String = "",
        recFilterInfo: String = "",
        followedCount: Int64 = 0,
        seriesPlayCount: Int64 = 0,
        quality: DramaQualityReport? = nil,
        categoryNames: [String] = [],
        displayTags: [String] = [],
        gender: Int = -1,
        createTimeSec: Int64 = 0,
        isNewTag: Bool = false,
        officialRating: Float? = nil,
        platformScore: Float? = nil,
        feedEntryId: String = "",
        genreCode: Int = 0,
        artStyle: String = ""
    ) {
        self.seriesId = seriesId
        self.title = title
        self.cover = cover
        self.episodeCount = episodeCount
        self.description = description
        self.tags = tags
        self.rank = rank
        self.heat = heat
        self.episodeLabel = episodeLabel
        self.initialVid = initialVid
        self.initialEpisodeIndex = initialEpisodeIndex
        self.recommendInfo = recommendInfo
        self.recFilterInfo = recFilterInfo
        self.followedCount = followedCount
        self.seriesPlayCount = seriesPlayCount
        self.quality = quality
        self.categoryNames = categoryNames
        self.displayTags = displayTags
        self.gender = gender
        self.createTimeSec = createTimeSec
        self.isNewTag = isNewTag
        self.officialRating = officialRating
        self.platformScore = platformScore
        self.feedEntryId = feedEntryId
        self.genreCode = genreCode
        self.artStyle = artStyle
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        seriesId = try c.decode(String.self, forKey: .seriesId)
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        cover = try c.decodeIfPresent(String.self, forKey: .cover) ?? ""
        episodeCount = try c.decodeIfPresent(Int.self, forKey: .episodeCount) ?? 0
        description = try c.decodeIfPresent(String.self, forKey: .description) ?? ""
        tags = try c.decodeIfPresent([String].self, forKey: .tags) ?? []
        rank = try c.decodeIfPresent(Int.self, forKey: .rank)
        heat = try c.decodeIfPresent(String.self, forKey: .heat) ?? ""
        episodeLabel = try c.decodeIfPresent(String.self, forKey: .episodeLabel) ?? ""
        initialVid = try c.decodeIfPresent(String.self, forKey: .initialVid) ?? ""
        initialEpisodeIndex = try c.decodeIfPresent(Int.self, forKey: .initialEpisodeIndex) ?? 1
        recommendInfo = try c.decodeIfPresent(String.self, forKey: .recommendInfo) ?? ""
        recFilterInfo = try c.decodeIfPresent(String.self, forKey: .recFilterInfo) ?? ""
        followedCount = try c.decodeIfPresent(Int64.self, forKey: .followedCount) ?? 0
        seriesPlayCount = try c.decodeIfPresent(Int64.self, forKey: .seriesPlayCount) ?? 0
        quality = try c.decodeIfPresent(DramaQualityReport.self, forKey: .quality)
        categoryNames = try c.decodeIfPresent([String].self, forKey: .categoryNames) ?? []
        displayTags = try c.decodeIfPresent([String].self, forKey: .displayTags) ?? []
        gender = try c.decodeIfPresent(Int.self, forKey: .gender) ?? -1
        createTimeSec = try c.decodeIfPresent(Int64.self, forKey: .createTimeSec) ?? 0
        isNewTag = try c.decodeIfPresent(Bool.self, forKey: .isNewTag) ?? false
        officialRating = try c.decodeIfPresent(Float.self, forKey: .officialRating)
        platformScore = try c.decodeIfPresent(Float.self, forKey: .platformScore)
        feedEntryId = try c.decodeIfPresent(String.self, forKey: .feedEntryId) ?? ""
        genreCode = try c.decodeIfPresent(Int.self, forKey: .genreCode) ?? 0
        artStyle = try c.decodeIfPresent(String.self, forKey: .artStyle) ?? ""
    }
}

public struct GenreItem: Equatable, Identifiable, Sendable {
    public var id: String { slug }
    public let slug: String
    public let label: String
    public init(slug: String, label: String) {
        self.slug = slug
        self.label = label
    }
}

public struct CatalogFilterGroup: Equatable, Identifiable, Sendable {
    public var id: String { type }
    public let type: String
    public let label: String
    public let items: [GenreItem]
    public init(type: String, label: String, items: [GenreItem]) {
        self.type = type
        self.label = label
        self.items = items
    }
}

public struct CatalogPageResult: Sendable {
    public let items: [DramaSummary]
    public let genres: [GenreItem]
    public let page: Int
    public let hasMore: Bool
    public let source: String
    public let retryAfterSec: Int?
    public let filterGroups: [CatalogFilterGroup]

    public init(
        items: [DramaSummary],
        genres: [GenreItem],
        page: Int,
        hasMore: Bool,
        source: String = "web_feed",
        retryAfterSec: Int? = nil,
        filterGroups: [CatalogFilterGroup] = []
    ) {
        self.items = items
        self.genres = genres
        self.page = page
        self.hasMore = hasMore
        self.source = source
        self.retryAfterSec = retryAfterSec
        self.filterGroups = filterGroups
    }
}

public struct SearchCursor: Equatable, Sendable {
    public let searchId: String
    public let passback: String
    public let nextOffset: Int?
    public init(searchId: String = "", passback: String = "", nextOffset: Int? = nil) {
        self.searchId = searchId
        self.passback = passback
        self.nextOffset = nextOffset
    }
}

public struct SearchPageResult: Sendable {
    public let items: [DramaSummary]
    public let page: Int
    public let hasMore: Bool
    public let cursor: SearchCursor?
    public let officialSeriesIds: Set<String>
    public let officialOtherVersionIds: Set<String>

    public init(
        items: [DramaSummary],
        page: Int,
        hasMore: Bool,
        cursor: SearchCursor? = nil,
        officialSeriesIds: Set<String> = [],
        officialOtherVersionIds: Set<String> = []
    ) {
        self.items = items
        self.page = page
        self.hasMore = hasMore
        self.cursor = cursor
        self.officialSeriesIds = officialSeriesIds
        self.officialOtherVersionIds = officialOtherVersionIds
    }
}

public struct EpisodeItem: Codable, Equatable, Identifiable, Sendable {
    public var id: String { vid }
    public var vid: String
    public var index: Int
    public var title: String
    public var diggCount: Int64 = 0
    public var commentCount: Int64 = 0

    public init(vid: String, index: Int, title: String, diggCount: Int64 = 0, commentCount: Int64 = 0) {
        self.vid = vid
        self.index = index
        self.title = title
        self.diggCount = diggCount
        self.commentCount = commentCount
    }
}

public struct DramaDetail: Codable, Equatable, Sendable {
    public var seriesId: String
    public var title: String
    public var cover: String = ""
    public var description: String = ""
    public var episodeLabel: String = ""
    public var episodes: [EpisodeItem] = []
    public var followedCount: Int64 = 0
    public var seriesPlayCount: Int64 = 0
    public var quality: DramaQualityReport? = nil
    public var categoryNames: [String] = []
    public var displayTags: [String] = []
    public var gender: Int = -1
    public var createTimeSec: Int64 = 0
    public var isCompleted: Bool? = nil

    public init(
        seriesId: String,
        title: String,
        cover: String = "",
        description: String = "",
        episodeLabel: String = "",
        episodes: [EpisodeItem] = [],
        followedCount: Int64 = 0,
        seriesPlayCount: Int64 = 0,
        quality: DramaQualityReport? = nil,
        categoryNames: [String] = [],
        displayTags: [String] = [],
        gender: Int = -1,
        createTimeSec: Int64 = 0,
        isCompleted: Bool? = nil
    ) {
        self.seriesId = seriesId
        self.title = title
        self.cover = cover
        self.description = description
        self.episodeLabel = episodeLabel
        self.episodes = episodes
        self.followedCount = followedCount
        self.seriesPlayCount = seriesPlayCount
        self.quality = quality
        self.categoryNames = categoryNames
        self.displayTags = displayTags
        self.gender = gender
        self.createTimeSec = createTimeSec
        self.isCompleted = isCompleted
    }
}

public struct PlayVariant: Equatable, Sendable {
    public let url: String
    public let contentKeyHex: String?
    public let codec: String
    public let quality: String
    public let width: Int
    public let height: Int
    public let userAgent: String
    public let referer: String

    public init(
        url: String,
        contentKeyHex: String?,
        codec: String,
        quality: String,
        width: Int,
        height: Int,
        userAgent: String,
        referer: String = ""
    ) {
        self.url = url
        self.contentKeyHex = contentKeyHex
        self.codec = codec
        self.quality = quality
        self.width = width
        self.height = height
        self.userAgent = userAgent
        self.referer = referer
    }
}

public struct EpisodePlayResult: Sendable {
    public let vid: String
    public let variants: [PlayVariant]
    public init(vid: String, variants: [PlayVariant]) {
        self.vid = vid
        self.variants = variants
    }
}

public struct DeviceIdentity: Codable, Equatable, Sendable {
    public let deviceId: String
    public let iid: String
    public let cdid: String
    public init(deviceId: String, iid: String, cdid: String) {
        self.deviceId = deviceId
        self.iid = iid
        self.cdid = cdid
    }
}

public struct WatchHistoryEntry: Codable, Equatable, Identifiable, Sendable {
    public var id: String { seriesId }
    public var seriesId: String
    public var title: String
    public var cover: String = ""
    public var totalEpisodes: Int = 0
    public var lastEpisodeIndex: Int = 1
    public var positionMs: Int64 = 0
    public var durationMs: Int64 = 0
    public var updatedAt: Int64 = ByteHelpers.nowMs()

    public init(
        seriesId: String,
        title: String,
        cover: String = "",
        totalEpisodes: Int = 0,
        lastEpisodeIndex: Int = 1,
        positionMs: Int64 = 0,
        durationMs: Int64 = 0,
        updatedAt: Int64 = ByteHelpers.nowMs()
    ) {
        self.seriesId = seriesId
        self.title = title
        self.cover = cover
        self.totalEpisodes = totalEpisodes
        self.lastEpisodeIndex = lastEpisodeIndex
        self.positionMs = positionMs
        self.durationMs = durationMs
        self.updatedAt = updatedAt
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        seriesId = try c.decode(String.self, forKey: .seriesId)
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        cover = try c.decodeIfPresent(String.self, forKey: .cover) ?? ""
        totalEpisodes = try c.decodeIfPresent(Int.self, forKey: .totalEpisodes) ?? 0
        lastEpisodeIndex = try c.decodeIfPresent(Int.self, forKey: .lastEpisodeIndex) ?? 1
        positionMs = try c.decodeIfPresent(Int64.self, forKey: .positionMs) ?? 0
        durationMs = try c.decodeIfPresent(Int64.self, forKey: .durationMs) ?? 0
        updatedAt = try c.decodeIfPresent(Int64.self, forKey: .updatedAt) ?? ByteHelpers.nowMs()
    }
}

public struct FavoriteEntry: Codable, Equatable, Identifiable, Sendable {
    public var id: String { seriesId }
    public var seriesId: String
    public var title: String
    public var cover: String = ""
    public var totalEpisodes: Int = 0
    public var description: String = ""
    public var addedAt: Int64 = ByteHelpers.nowMs()
    public var lastKnownEpisodes: Int = 0
    public var hasNewUpdate: Bool = false
    public var lastCheckedAtMs: Int64 = 0

    public init(
        seriesId: String,
        title: String,
        cover: String = "",
        totalEpisodes: Int = 0,
        description: String = "",
        addedAt: Int64 = ByteHelpers.nowMs(),
        lastKnownEpisodes: Int = 0,
        hasNewUpdate: Bool = false,
        lastCheckedAtMs: Int64 = 0
    ) {
        self.seriesId = seriesId
        self.title = title
        self.cover = cover
        self.totalEpisodes = totalEpisodes
        self.description = description
        self.addedAt = addedAt
        self.lastKnownEpisodes = lastKnownEpisodes
        self.hasNewUpdate = hasNewUpdate
        self.lastCheckedAtMs = lastCheckedAtMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        seriesId = try c.decode(String.self, forKey: .seriesId)
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        cover = try c.decodeIfPresent(String.self, forKey: .cover) ?? ""
        totalEpisodes = try c.decodeIfPresent(Int.self, forKey: .totalEpisodes) ?? 0
        description = try c.decodeIfPresent(String.self, forKey: .description) ?? ""
        addedAt = try c.decodeIfPresent(Int64.self, forKey: .addedAt) ?? ByteHelpers.nowMs()
        lastKnownEpisodes = try c.decodeIfPresent(Int.self, forKey: .lastKnownEpisodes) ?? 0
        hasNewUpdate = try c.decodeIfPresent(Bool.self, forKey: .hasNewUpdate) ?? false
        lastCheckedAtMs = try c.decodeIfPresent(Int64.self, forKey: .lastCheckedAtMs) ?? 0
    }
}

public struct UserSettings: Codable, Equatable, Sendable {
    public var quality: String = QualityPreference.auto.key
    public var playbackSpeed: Float = 1.0
    public var autoPlayNext: Bool = true
    public var preloadNextEpisode: Bool = true
    public var wifiOnlyPreload: Bool = false
    public var cellularAutoLowQuality: Bool = false
    public var feedQualityFilter: String = "all"
    public var fitModeFill: Bool = false
    public var fitModeUserChosen: Bool = false
    public var backgroundAudioPlay: Bool = false
    public var autoResumeOnLaunch: Bool = true
    public var autoCleanFullSeriesPlayer: Bool = true
    public var autoPipOnLeave: Bool = true
    public var skipEndingSec: Int = 0
    public var showAutoCleanProgressLine: Bool = true

    public init() {}

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        quality = try c.decodeIfPresent(String.self, forKey: .quality) ?? QualityPreference.auto.key
        playbackSpeed = try c.decodeIfPresent(Float.self, forKey: .playbackSpeed) ?? 1.0
        autoPlayNext = try c.decodeIfPresent(Bool.self, forKey: .autoPlayNext) ?? true
        preloadNextEpisode = try c.decodeIfPresent(Bool.self, forKey: .preloadNextEpisode) ?? true
        wifiOnlyPreload = try c.decodeIfPresent(Bool.self, forKey: .wifiOnlyPreload) ?? false
        cellularAutoLowQuality = try c.decodeIfPresent(Bool.self, forKey: .cellularAutoLowQuality) ?? false
        feedQualityFilter = try c.decodeIfPresent(String.self, forKey: .feedQualityFilter) ?? "all"
        fitModeFill = try c.decodeIfPresent(Bool.self, forKey: .fitModeFill) ?? false
        fitModeUserChosen = try c.decodeIfPresent(Bool.self, forKey: .fitModeUserChosen) ?? false
        backgroundAudioPlay = try c.decodeIfPresent(Bool.self, forKey: .backgroundAudioPlay) ?? false
        autoResumeOnLaunch = try c.decodeIfPresent(Bool.self, forKey: .autoResumeOnLaunch) ?? true
        autoCleanFullSeriesPlayer = try c.decodeIfPresent(Bool.self, forKey: .autoCleanFullSeriesPlayer) ?? true
        autoPipOnLeave = try c.decodeIfPresent(Bool.self, forKey: .autoPipOnLeave) ?? true
        skipEndingSec = try c.decodeIfPresent(Int.self, forKey: .skipEndingSec) ?? 0
        showAutoCleanProgressLine = try c.decodeIfPresent(Bool.self, forKey: .showAutoCleanProgressLine) ?? true
    }
}

public struct ResumePlaybackState: Codable, Equatable, Sendable {
    public var seriesId: String
    public var title: String
    public var cover: String = ""
    public var vid: String = ""
    public var qualityKey: String = QualityPreference.auto.key
    public var episodeIndex: Int
    public var totalEpisodes: Int = 0
    public var positionMs: Int64 = 0
    public var durationMs: Int64 = 0
    public var updatedAt: Int64 = ByteHelpers.nowMs()

    public init(
        seriesId: String,
        title: String,
        cover: String = "",
        vid: String = "",
        qualityKey: String = QualityPreference.auto.key,
        episodeIndex: Int,
        totalEpisodes: Int = 0,
        positionMs: Int64 = 0,
        durationMs: Int64 = 0,
        updatedAt: Int64 = ByteHelpers.nowMs()
    ) {
        self.seriesId = seriesId
        self.title = title
        self.cover = cover
        self.vid = vid
        self.qualityKey = qualityKey
        self.episodeIndex = episodeIndex
        self.totalEpisodes = totalEpisodes
        self.positionMs = positionMs
        self.durationMs = durationMs
        self.updatedAt = updatedAt
    }
}

public struct AccountProfile: Codable, Equatable, Sendable {
    public var userId: String
    public var nickname: String = "红果用户"
    public var avatarUrl: String = ""
    public var phoneMasked: String = ""

    public init(userId: String, nickname: String = "红果用户", avatarUrl: String = "", phoneMasked: String = "") {
        self.userId = userId
        self.nickname = nickname
        self.avatarUrl = avatarUrl
        self.phoneMasked = phoneMasked
    }
}

public struct AuthSession: Codable, Equatable, Sendable {
    public var cookieHeader: String
    public var csrfToken: String = ""
    public var xTtToken: String = ""
    public var profile: AccountProfile
    public var deviceId: String = ""
    public var iid: String = ""
    public var cdid: String = ""
    public var updatedAt: Int64 = ByteHelpers.nowMs()

    public init(
        cookieHeader: String,
        csrfToken: String = "",
        xTtToken: String = "",
        profile: AccountProfile,
        deviceId: String = "",
        iid: String = "",
        cdid: String = "",
        updatedAt: Int64 = ByteHelpers.nowMs()
    ) {
        self.cookieHeader = cookieHeader
        self.csrfToken = csrfToken
        self.xTtToken = xTtToken
        self.profile = profile
        self.deviceId = deviceId
        self.iid = iid
        self.cdid = cdid
        self.updatedAt = updatedAt
    }
}

public struct FeedPreferences: Codable, Equatable, Sendable {
    public var dislikedSeriesIds: [String] = []
    public var dislikedTags: [String] = []
    public var dislikedRecFilters: [String] = []

    public init(
        dislikedSeriesIds: [String] = [],
        dislikedTags: [String] = [],
        dislikedRecFilters: [String] = []
    ) {
        self.dislikedSeriesIds = dislikedSeriesIds
        self.dislikedTags = dislikedTags
        self.dislikedRecFilters = dislikedRecFilters
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        dislikedSeriesIds = try c.decodeIfPresent([String].self, forKey: .dislikedSeriesIds) ?? []
        dislikedTags = try c.decodeIfPresent([String].self, forKey: .dislikedTags) ?? []
        dislikedRecFilters = try c.decodeIfPresent([String].self, forKey: .dislikedRecFilters) ?? []
    }
}

public struct SeenFeedEntry: Codable, Equatable, Sendable {
    public var seriesId: String
    public var recFilterInfo: String = ""
    public var seenAt: Int64 = ByteHelpers.nowMs()
    public var feedEntryId: String = ""
    public var tier: String = ""

    public init(
        seriesId: String,
        recFilterInfo: String = "",
        seenAt: Int64 = ByteHelpers.nowMs(),
        feedEntryId: String = "",
        tier: String = ""
    ) {
        self.seriesId = seriesId
        self.recFilterInfo = recFilterInfo
        self.seenAt = seenAt
        self.feedEntryId = feedEntryId
        self.tier = tier
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        seriesId = try c.decode(String.self, forKey: .seriesId)
        recFilterInfo = try c.decodeIfPresent(String.self, forKey: .recFilterInfo) ?? ""
        seenAt = try c.decodeIfPresent(Int64.self, forKey: .seenAt) ?? ByteHelpers.nowMs()
        feedEntryId = try c.decodeIfPresent(String.self, forKey: .feedEntryId) ?? ""
        tier = try c.decodeIfPresent(String.self, forKey: .tier) ?? ""
    }
}

public struct LocalBackupSnapshot: Codable, Equatable, Sendable {
    public var version: Int = 1
    public var exportedAtMs: Int64 = ByteHelpers.nowMs()
    public var settings: UserSettings = UserSettings()
    public var history: [WatchHistoryEntry] = []
    public var favorites: [FavoriteEntry] = []
    public var feedPreferences: FeedPreferences = FeedPreferences()
    public var searchHistory: [String] = []

    public init(
        version: Int = 1,
        exportedAtMs: Int64 = ByteHelpers.nowMs(),
        settings: UserSettings = UserSettings(),
        history: [WatchHistoryEntry] = [],
        favorites: [FavoriteEntry] = [],
        feedPreferences: FeedPreferences = FeedPreferences(),
        searchHistory: [String] = []
    ) {
        self.version = version
        self.exportedAtMs = exportedAtMs
        self.settings = settings
        self.history = history
        self.favorites = favorites
        self.feedPreferences = feedPreferences
        self.searchHistory = searchHistory
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        version = try c.decodeIfPresent(Int.self, forKey: .version) ?? 1
        exportedAtMs = try c.decodeIfPresent(Int64.self, forKey: .exportedAtMs) ?? ByteHelpers.nowMs()
        settings = try c.decodeIfPresent(UserSettings.self, forKey: .settings) ?? UserSettings()
        history = try c.decodeIfPresent([WatchHistoryEntry].self, forKey: .history) ?? []
        favorites = try c.decodeIfPresent([FavoriteEntry].self, forKey: .favorites) ?? []
        feedPreferences = try c.decodeIfPresent(FeedPreferences.self, forKey: .feedPreferences) ?? FeedPreferences()
        searchHistory = try c.decodeIfPresent([String].self, forKey: .searchHistory) ?? []
    }
}

public struct BackupRestoreSummary: Sendable {
    public let historyCount: Int
    public let favoritesCount: Int
    public let dislikedSeriesCount: Int
    public let dislikedTagsCount: Int
}

public enum SmsSendResult: Sendable {
    case sent(message: String)
    case needsWebVerify(reason: String)
    case error(message: String)
}

public enum LoginResult: Sendable {
    case success(profile: AccountProfile)
    case needsWebVerify(reason: String)
    case error(message: String)
}

public struct QrCodeSession: Sendable {
    public let token: String
    public let pngBytes: [UInt8]
    public let qrcodeIndexUrl: String
    public let expireAtSec: Int64
    public let title: String
    public let desc: String
}

public enum QrPollResult: Sendable {
    case waiting
    case scanned
    case expired
    case confirmed(LoginResult)
    case error(String)
}
