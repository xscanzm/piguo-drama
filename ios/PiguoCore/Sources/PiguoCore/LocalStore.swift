// SPDX-License-Identifier: GPL-3.0-only
import Combine
import Foundation

public final class LocalStore: ObservableObject {
    public static let maxSeenFeedEntries = 5_000
    public static let tierFlash = "flash"
    public static let tierWatched = "watched"
    public static let tierCompleted = "completed"
    public static let flashWindowMs: Int64 = 5 * 86_400_000
    public static let watchedWindowMs: Int64 = 30 * 86_400_000

    public let baseDirectory: URL
    private let useKeychain: Bool
    private let lock = NSLock()
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    @Published public private(set) var settings: UserSettings = UserSettings()
    @Published public private(set) var history: [WatchHistoryEntry] = []
    @Published public private(set) var favorites: [FavoriteEntry] = []
    @Published public private(set) var authSession: AuthSession? = nil
    @Published public private(set) var feedPreferences: FeedPreferences = FeedPreferences()
    @Published public private(set) var searchHistory: [String] = []
    @Published public private(set) var resumeState: ResumePlaybackState? = nil
    private var seenFeed: [SeenFeedEntry] = []
    private var seenFeedFileURL: URL
    private var seenFeedDirty = false
    private var seenFeedFlushTask: Task<Void, Never>? = nil

    private let keychainSessionKey = "auth_session_json"

    public init(baseDirectory: URL, useKeychain: Bool = true) {
        self.baseDirectory = baseDirectory
        self.useKeychain = useKeychain
        self.seenFeedFileURL = baseDirectory.appendingPathComponent("accounts/guest/seen_feed.json")
        try? FileManager.default.createDirectory(at: baseDirectory, withIntermediateDirectories: true)
        loadGlobalState()
        loadAccountScopedState()
    }

    deinit {
        seenFeedFlushTask?.cancel()
        lock.lock()
        let shouldWrite = seenFeedDirty
        let snapshot = shouldWrite ? seenFeed : nil
        let targetURL = seenFeedFileURL
        seenFeedDirty = false
        lock.unlock()
        if let snapshot {
            writeJSON(snapshot, to: targetURL)
        }
    }

    public static func defaultAppDirectory() -> URL {
        let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return appSupport.appendingPathComponent("PiguoDrama", isDirectory: true)
    }

    public var ratingCacheFile: URL {
        baseDirectory.appendingPathComponent("official_ratings.json")
    }

    public var deviceIdentityFile: URL {
        baseDirectory.appendingPathComponent("device_identity.json")
    }

    public var guestWebCookiesFile: URL {
        baseDirectory.appendingPathComponent("guest_web_cookies.json")
    }

    private var accountScopeKey: String {
        let uid = authSession?.profile.userId.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return uid.isEmpty ? "guest" : "user_\(uid.filter { $0.isLetter || $0.isNumber || $0 == "_" })"
    }

    private var accountDir: URL {
        let dir = baseDirectory.appendingPathComponent("accounts/\(accountScopeKey)", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private func writeJSON<T: Encodable>(_ value: T, to url: URL) {
        guard let data = try? JSONEncoder().encode(value) else { return }
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: url, options: .atomic)
    }

    private func readJSON<T: Decodable>(_ type: T.Type, from url: URL) -> T? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        return try? decoder.decode(type, from: data)
    }

    private func loadGlobalState() {
        settings = readJSON(UserSettings.self, from: baseDirectory.appendingPathComponent("settings.json")) ?? UserSettings()
        if useKeychain, let data = KeychainStore.get(forKey: keychainSessionKey),
           let saved = try? decoder.decode(AuthSession.self, from: data) {
            authSession = saved
        } else if !useKeychain {
            authSession = readJSON(AuthSession.self, from: baseDirectory.appendingPathComponent("auth_session.json"))
        }
    }

    private func loadAccountScopedState() {
        let dir = accountDir
        history = readJSON([WatchHistoryEntry].self, from: dir.appendingPathComponent("history.json")) ?? []
        favorites = readJSON([FavoriteEntry].self, from: dir.appendingPathComponent("favorites.json")) ?? []
        feedPreferences = readJSON(FeedPreferences.self, from: dir.appendingPathComponent("feed_prefs.json")) ?? FeedPreferences()
        searchHistory = readJSON([String].self, from: dir.appendingPathComponent("search_history.json")) ?? []
        let targetSeenURL = dir.appendingPathComponent("seen_feed.json")
        let rawSeen = readJSON([SeenFeedEntry].self, from: targetSeenURL) ?? []
        var deduped: [SeenFeedEntry] = []
        var indexById: [String: Int] = [:]
        for entry in rawSeen.sorted(by: { $0.seenAt < $1.seenAt }) {
            let sid = entry.seriesId.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !sid.isEmpty else { continue }
            var normalized = entry
            normalized.seriesId = sid
            if let existingIdx = indexById[sid] {
                let prev = deduped[existingIdx]
                let prevTier = Self.normalizeTier(prev.tier)
                let nextTier = Self.normalizeTier(normalized.tier)
                if normalized.feedEntryId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    normalized.feedEntryId = prev.feedEntryId
                }
                if normalized.recFilterInfo.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    normalized.recFilterInfo = prev.recFilterInfo
                }
                if Self.tierRank(prevTier) > Self.tierRank(nextTier) {
                    normalized.tier = prevTier
                    if prevTier == Self.tierCompleted {
                        normalized.seenAt = max(prev.seenAt, normalized.seenAt)
                    }
                } else {
                    normalized.tier = nextTier
                }
                deduped.remove(at: existingIdx)
                indexById = Dictionary(uniqueKeysWithValues: deduped.enumerated().map { ($0.element.seriesId, $0.offset) })
            }
            indexById[sid] = deduped.count
            deduped.append(normalized)
        }
        if deduped.count > Self.maxSeenFeedEntries {
            deduped = Array(deduped.suffix(Self.maxSeenFeedEntries))
        }
        lock.lock()
        seenFeedFlushTask?.cancel()
        seenFeedFlushTask = nil
        seenFeedFileURL = targetSeenURL
        seenFeed = deduped
        seenFeedDirty = false
        lock.unlock()
        resumeState = readJSON(ResumePlaybackState.self, from: dir.appendingPathComponent("resume.json"))
    }

    private func publish(_ block: @escaping () -> Void) {
        if Thread.isMainThread {
            block()
        } else {
            DispatchQueue.main.async(execute: block)
        }
    }

    public func updateSettings(_ transform: (inout UserSettings) -> Void) {
        var next = settings
        transform(&next)
        writeJSON(next, to: baseDirectory.appendingPathComponent("settings.json"))
        publish { self.settings = next }
    }

    public func saveAuthSession(_ session: AuthSession) {
        flushSeenFeed()
        if useKeychain, let data = try? encoder.encode(session) {
            _ = KeychainStore.set(data, forKey: keychainSessionKey)
        } else {
            writeJSON(session, to: baseDirectory.appendingPathComponent("auth_session.json"))
        }
        let apply = {
            self.authSession = session
            self.loadAccountScopedState()
        }
        if Thread.isMainThread { apply() } else { DispatchQueue.main.sync(execute: apply) }
    }

    public func clearAuthSession() {
        flushSeenFeed()
        if useKeychain {
            KeychainStore.remove(forKey: keychainSessionKey)
        } else {
            try? FileManager.default.removeItem(at: baseDirectory.appendingPathComponent("auth_session.json"))
        }
        let apply = {
            self.authSession = nil
            self.loadAccountScopedState()
        }
        if Thread.isMainThread { apply() } else { DispatchQueue.main.sync(execute: apply) }
    }

    public func loadGuestWebCookies() -> [String: String] {
        readJSON([String: String].self, from: guestWebCookiesFile) ?? [:]
    }

    public func saveGuestWebCookies(_ cookies: [String: String]) {
        writeJSON(cookies, to: guestWebCookiesFile)
    }

    public func isFavorite(_ seriesId: String) -> Bool {
        favorites.contains { $0.seriesId == seriesId }
    }

    @discardableResult
    public func toggleFavorite(_ summary: DramaSummary) -> Bool {
        var next = favorites
        let added: Bool
        if let idx = next.firstIndex(where: { $0.seriesId == summary.seriesId }) {
            next.remove(at: idx)
            added = false
        } else {
            next.insert(
                FavoriteEntry(
                    seriesId: summary.seriesId,
                    title: summary.title,
                    cover: summary.cover,
                    totalEpisodes: summary.episodeCount,
                    description: summary.description,
                    addedAt: ByteHelpers.nowMs(),
                    lastKnownEpisodes: summary.episodeCount
                ),
                at: 0
            )
            added = true
        }
        writeJSON(next, to: accountDir.appendingPathComponent("favorites.json"))
        publish { self.favorites = next }
        return added
    }

    public func upsertHistory(
        seriesId: String,
        title: String,
        cover: String,
        totalEpisodes: Int,
        episodeIndex: Int,
        positionMs: Int64,
        durationMs: Int64
    ) {
        var next = history
        let entry = WatchHistoryEntry(
            seriesId: seriesId,
            title: title,
            cover: cover,
            totalEpisodes: totalEpisodes,
            lastEpisodeIndex: max(1, episodeIndex),
            positionMs: max(0, positionMs),
            durationMs: max(0, durationMs),
            updatedAt: ByteHelpers.nowMs()
        )
        next.removeAll { $0.seriesId == seriesId }
        next.insert(entry, at: 0)
        if next.count > 200 { next = Array(next.prefix(200)) }
        writeJSON(next, to: accountDir.appendingPathComponent("history.json"))
        publish { self.history = next }
    }

    public func removeHistory(_ seriesId: String) {
        var next = history
        next.removeAll { $0.seriesId == seriesId }
        writeJSON(next, to: accountDir.appendingPathComponent("history.json"))
        publish { self.history = next }
    }

    public func saveResumeState(_ state: ResumePlaybackState?) {
        let url = accountDir.appendingPathComponent("resume.json")
        if let state {
            writeJSON(state, to: url)
        } else {
            try? FileManager.default.removeItem(at: url)
        }
        publish { self.resumeState = state }
    }

    private static func normalizeTier(_ raw: String) -> String {
        switch raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case tierFlash: return tierFlash
        case tierCompleted: return tierCompleted
        default: return tierWatched
        }
    }

    private static func tierRank(_ tier: String) -> Int {
        switch tier {
        case tierFlash: return 1
        case tierCompleted: return 3
        default: return 2
        }
    }

    private static func isSeenEntryActive(_ entry: SeenFeedEntry, nowMs: Int64) -> Bool {
        switch normalizeTier(entry.tier) {
        case tierCompleted:
            return true
        case tierFlash:
            return entry.seenAt >= (nowMs - flashWindowMs)
        default:
            return entry.seenAt >= (nowMs - watchedWindowMs)
        }
    }

    public func markSeen(
        seriesId: String,
        recFilterInfo: String = "",
        feedEntryId: String = "",
        tier: String = LocalStore.tierWatched,
        nowMs: Int64 = ByteHelpers.nowMs()
    ) {
        markFeedSeen(seriesId: seriesId, recFilterInfo: recFilterInfo, feedEntryId: feedEntryId, tier: tier, nowMs: nowMs)
    }

    public func markFeedSeen(
        seriesId: String,
        recFilterInfo: String = "",
        feedEntryId: String = "",
        tier: String = LocalStore.tierWatched,
        nowMs: Int64 = ByteHelpers.nowMs()
    ) {
        let sid = seriesId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !sid.isEmpty else { return }
        let cleanFilter = recFilterInfo.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanEntryId = feedEntryId.trimmingCharacters(in: .whitespacesAndNewlines)
        let incomingTier = Self.normalizeTier(tier)

        lock.lock()
        var prev: SeenFeedEntry? = nil
        if let idx = seenFeed.firstIndex(where: { $0.seriesId == sid }) {
            prev = seenFeed.remove(at: idx)
        }
        let mergedFilter = cleanFilter.isEmpty ? (prev?.recFilterInfo ?? "") : cleanFilter
        let mergedEntryId = cleanEntryId.isEmpty ? (prev?.feedEntryId ?? "") : cleanEntryId
        let prevTier = prev.map { Self.normalizeTier($0.tier) }
        let mergedTier: String
        if let pt = prevTier, Self.tierRank(pt) > Self.tierRank(incomingTier) {
            mergedTier = pt
        } else {
            mergedTier = incomingTier
        }
        let mergedSeenAt: Int64
        if let p = prev, prevTier == Self.tierCompleted && incomingTier != Self.tierCompleted {
            mergedSeenAt = max(p.seenAt, nowMs)
        } else {
            mergedSeenAt = nowMs
        }
        seenFeed.append(SeenFeedEntry(
            seriesId: sid,
            recFilterInfo: mergedFilter,
            seenAt: mergedSeenAt,
            feedEntryId: mergedEntryId,
            tier: mergedTier
        ))
        if seenFeed.count > Self.maxSeenFeedEntries {
            seenFeed = Array(seenFeed.suffix(Self.maxSeenFeedEntries))
        }
        seenFeedDirty = true
        seenFeedFlushTask?.cancel()
        seenFeedFlushTask = Task.detached(priority: .utility) { [weak self] in
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard !Task.isCancelled, let self else { return }
            self.flushSeenFeed()
        }
        lock.unlock()
    }

    public func flushSeenFeed() {
        lock.lock()
        seenFeedFlushTask?.cancel()
        seenFeedFlushTask = nil
        guard seenFeedDirty else {
            lock.unlock()
            return
        }
        seenFeedDirty = false
        let snapshot = seenFeed
        let targetURL = seenFeedFileURL
        lock.unlock()
        writeJSON(snapshot, to: targetURL)
    }

    public func recentSeenIds(nowMs: Int64 = ByteHelpers.nowMs()) -> [String] {
        lock.lock()
        defer { lock.unlock() }
        return seenFeed.filter { Self.isSeenEntryActive($0, nowMs: nowMs) }.map { $0.seriesId }
    }

    public func activeSeenCount(nowMs: Int64 = ByteHelpers.nowMs()) -> Int {
        lock.lock()
        defer { lock.unlock() }
        return seenFeed.reduce(0) { count, entry in
            count + (Self.isSeenEntryActive(entry, nowMs: nowMs) ? 1 : 0)
        }
    }

    public func recentSeenFeedEntryIds(limit: Int = 100) -> [String] {
        guard limit > 0 else { return [] }
        lock.lock()
        let ordered = seenFeed.sorted { $0.seenAt < $1.seenAt }
        lock.unlock()
        var out: [String] = []
        var seen = Set<String>()
        for entry in ordered.reversed() {
            let eid = entry.feedEntryId.trimmingCharacters(in: .whitespacesAndNewlines)
            if !eid.isEmpty && seen.insert(eid).inserted {
                out.append(eid)
                if out.count >= limit { break }
            }
        }
        return out.reversed()
    }

    public func recentSeenSeriesIds(limit: Int = 120) -> [String] {
        guard limit > 0 else { return [] }
        lock.lock()
        let ordered = seenFeed.sorted { $0.seenAt < $1.seenAt }
        lock.unlock()
        var out: [String] = []
        var seen = Set<String>()
        for entry in ordered.reversed() {
            let sid = entry.seriesId.trimmingCharacters(in: .whitespacesAndNewlines)
            if !sid.isEmpty && seen.insert(sid).inserted {
                out.append(sid)
                if out.count >= limit { break }
            }
        }
        return out.reversed()
    }

    public func clearSeenFeed() {
        lock.lock()
        seenFeedFlushTask?.cancel()
        seenFeedFlushTask = nil
        seenFeed.removeAll()
        seenFeedDirty = true
        lock.unlock()
        flushSeenFeed()
    }

    public func addDislikedSeries(_ seriesId: String) {
        let sid = seriesId.trimmingCharacters(in: .whitespaces)
        guard !sid.isEmpty else { return }
        var next = feedPreferences
        next.dislikedSeriesIds.removeAll { $0 == sid }
        next.dislikedSeriesIds.append(sid)
        if next.dislikedSeriesIds.count > 500 {
            next.dislikedSeriesIds = Array(next.dislikedSeriesIds.suffix(500))
        }
        writeJSON(next, to: accountDir.appendingPathComponent("feed_prefs.json"))
        publish { self.feedPreferences = next }
    }

    public func removeDislikedSeries(_ seriesId: String) {
        var next = feedPreferences
        next.dislikedSeriesIds.removeAll { $0 == seriesId }
        writeJSON(next, to: accountDir.appendingPathComponent("feed_prefs.json"))
        publish { self.feedPreferences = next }
    }

    public func addSearchKeyword(_ keyword: String) {
        let clean = keyword.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        var next = searchHistory
        next.removeAll { $0 == clean }
        next.insert(clean, at: 0)
        if next.count > 20 { next = Array(next.prefix(20)) }
        writeJSON(next, to: accountDir.appendingPathComponent("search_history.json"))
        publish { self.searchHistory = next }
    }

    public func mergeRemoteHistory(_ incoming: [WatchHistoryEntry]) {
        guard !incoming.isEmpty else { return }
        var byId: [String: WatchHistoryEntry] = [:]
        for e in history { byId[e.seriesId] = e }
        for e in incoming {
            if let existing = byId[e.seriesId] {
                if e.updatedAt >= existing.updatedAt { byId[e.seriesId] = e }
            } else {
                byId[e.seriesId] = e
            }
        }
        let next = Array(byId.values.sorted { $0.updatedAt > $1.updatedAt }.prefix(200))
        writeJSON(next, to: accountDir.appendingPathComponent("history.json"))
        publish { self.history = next }
    }

    public func mergeRemoteFavorites(_ incoming: [FavoriteEntry]) {
        guard !incoming.isEmpty else { return }
        var byId: [String: FavoriteEntry] = [:]
        for e in favorites { byId[e.seriesId] = e }
        for e in incoming {
            if byId[e.seriesId] == nil {
                byId[e.seriesId] = e
            }
        }
        let next = byId.values.sorted { $0.addedAt > $1.addedAt }
        writeJSON(next, to: accountDir.appendingPathComponent("favorites.json"))
        publish { self.favorites = next }
    }

    public func mergeFeedPreferences(_ incoming: FeedPreferences) {
        var next = feedPreferences
        for id in incoming.dislikedSeriesIds where !next.dislikedSeriesIds.contains(id) {
            next.dislikedSeriesIds.append(id)
        }
        for t in incoming.dislikedTags where !next.dislikedTags.contains(t) {
            next.dislikedTags.append(t)
        }
        for r in incoming.dislikedRecFilters where !next.dislikedRecFilters.contains(r) {
            next.dislikedRecFilters.append(r)
        }
        writeJSON(next, to: accountDir.appendingPathComponent("feed_prefs.json"))
        publish { self.feedPreferences = next }
    }

    public func mergeSearchHistory(_ incoming: [String]) {
        var next = searchHistory
        for kw in incoming where !kw.isEmpty && !next.contains(kw) {
            next.append(kw)
        }
        if next.count > 20 { next = Array(next.prefix(20)) }
        writeJSON(next, to: accountDir.appendingPathComponent("search_history.json"))
        publish { self.searchHistory = next }
    }
}

public enum LocalBackupManager {
    public static func exportToJson(store: LocalStore) -> String {
        let snapshot = LocalBackupSnapshot(
            version: 1,
            exportedAtMs: ByteHelpers.nowMs(),
            settings: store.settings,
            history: store.history,
            favorites: store.favorites,
            feedPreferences: store.feedPreferences,
            searchHistory: store.searchHistory
        )
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        guard let data = try? encoder.encode(snapshot), let str = String(data: data, encoding: .utf8) else {
            return "{}"
        }
        return str
    }

    public static func importFromJson(_ rawJson: String, store: LocalStore) throws -> BackupRestoreSummary {
        let clean = rawJson.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, let data = clean.data(using: .utf8) else {
            throw PiguoError.message("备份文件为空")
        }
        guard let snapshot = try? JSONDecoder().decode(LocalBackupSnapshot.self, from: data) else {
            throw PiguoError.message("备份文件格式无效，请选择皮果刷剧导出的 JSON 文件")
        }
        guard (1...10).contains(snapshot.version) else {
            throw PiguoError.message("不支持的备份版本: \(snapshot.version)")
        }
        store.updateSettings { $0 = snapshot.settings }
        store.mergeRemoteHistory(snapshot.history)
        store.mergeRemoteFavorites(snapshot.favorites)
        store.mergeFeedPreferences(snapshot.feedPreferences)
        store.mergeSearchHistory(snapshot.searchHistory)
        return BackupRestoreSummary(
            historyCount: snapshot.history.count,
            favoritesCount: snapshot.favorites.count,
            dislikedSeriesCount: snapshot.feedPreferences.dislikedSeriesIds.count,
            dislikedTagsCount: snapshot.feedPreferences.dislikedTags.count
        )
    }
}
