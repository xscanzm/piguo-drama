// SPDX-License-Identifier: GPL-3.0-only
// Port of jackotom/hongguo-drama App/Web catalog, search, detail & playback APIs.
import Foundation

public func playVariantPixels(_ v: PlayVariant) -> Int {
    if v.width > 0 && v.height > 0 { return min(v.width, v.height) }
    if let range = v.quality.range(of: "\\d+", options: .regularExpression),
       let val = Int(v.quality[range]) {
        return val
    }
    return 0
}

/// On iPadOS AVPlayer hardware-decodes H.264 and hvc1 cleanly; deprioritize hev1 tags.
public func playVariantCodecRank(_ codec: String) -> Int {
    switch codec.lowercased() {
    case "h264", "avc", "avc1": return 0
    case "h265_hvc1", "hvc1", "hevc", "h265", "bytevc1": return 1
    case "hev1": return 2
    default: return 3
    }
}

public func rankPlayVariants(_ variants: [PlayVariant], preferredQuality: QualityPreference) -> [PlayVariant] {
    guard variants.count > 1 else { return variants }
    let targetPx = preferredQuality.targetPixels
    if preferredQuality == .auto || targetPx <= 0 {
        return variants.sorted { a, b in
            func tier(_ v: PlayVariant) -> Int {
                let px = playVariantPixels(v)
                let watchable = px == 0 || px > 360
                let plain = v.contentKeyHex?.isEmpty ?? true
                if plain && watchable { return 0 }
                if !plain && watchable { return 1 }
                if plain { return 2 }
                return 3
            }
            let ta = tier(a), tb = tier(b)
            if ta != tb { return ta < tb }
            let ca = playVariantCodecRank(a.codec), cb = playVariantCodecRank(b.codec)
            if ca != cb { return ca < cb }
            return playVariantPixels(a) > playVariantPixels(b)
        }
    }
    return variants.sorted { a, b in
        let pa = playVariantPixels(a), pb = playVariantPixels(b)
        if (pa <= 0) != (pb <= 0) { return pa > 0 }
        let ba = abs(pa - targetPx) / 240, bb = abs(pb - targetPx) / 240
        if ba != bb { return ba < bb }
        let plainA = a.contentKeyHex?.isEmpty ?? true
        let plainB = b.contentKeyHex?.isEmpty ?? true
        if plainA != plainB { return plainA }
        let da = abs(pa - targetPx), db = abs(pb - targetPx)
        if da != db { return da < db }
        let geA = pa >= targetPx, geB = pb >= targetPx
        if geA != geB { return geA }
        return playVariantCodecRank(a.codec) < playVariantCodecRank(b.codec)
    }
}

private final class PlaybackHostSelector {
    private struct HostHealth {
        var lastSuccessAtMs: Int64 = 0
        var lastLatencyMs: Int64 = Int64.max
        var consecutiveFailures: Int = 0
        var cooldownUntilMs: Int64 = 0
    }

    private let lock = NSLock()
    private var stats: [String: HostHealth] = [:]

    func recordSuccess(_ host: String, latencyMs: Int64, nowMs: Int64 = ByteHelpers.nowMs()) {
        let clean = host.trimmingCharacters(in: .whitespaces)
        guard !clean.isEmpty else { return }
        let clamped = max(1, latencyMs)
        lock.lock()
        let prev = stats[clean]
        let ema = (prev != nil && prev!.lastSuccessAtMs > 0) ? (prev!.lastLatencyMs * 2 + clamped) / 3 : clamped
        stats[clean] = HostHealth(lastSuccessAtMs: nowMs, lastLatencyMs: ema, consecutiveFailures: 0, cooldownUntilMs: 0)
        lock.unlock()
    }

    func recordFailure(_ host: String, nowMs: Int64 = ByteHelpers.nowMs()) {
        let clean = host.trimmingCharacters(in: .whitespaces)
        guard !clean.isEmpty else { return }
        lock.lock()
        let fails = min((stats[clean]?.consecutiveFailures ?? 0) + 1, 5)
        let backoff: Int64 = fails == 1 ? 30_000 : (fails == 2 ? 60_000 : 120_000)
        let prev = stats[clean]
        stats[clean] = HostHealth(
            lastSuccessAtMs: prev?.lastSuccessAtMs ?? 0,
            lastLatencyMs: prev?.lastLatencyMs ?? Int64.max,
            consecutiveFailures: fails,
            cooldownUntilMs: nowMs + backoff
        )
        lock.unlock()
    }

    func orderedHosts(_ baseHosts: [String], limit: Int, nowMs: Int64 = ByteHelpers.nowMs()) -> [String] {
        guard !baseHosts.isEmpty && limit > 0 else { return [] }
        var seen = Set<String>()
        let unique = baseHosts.filter { seen.insert($0).inserted }
        lock.lock()
        let snapshot = stats
        lock.unlock()
        return unique.enumerated().sorted { a, b in
            let sa = snapshot[a.element]
            let sb = snapshot[b.element]
            let aCool = (sa?.cooldownUntilMs ?? 0) > nowMs
            let bCool = (sb?.cooldownUntilMs ?? 0) > nowMs
            if aCool != bCool { return !aCool }
            if !aCool {
                let aTested = (sa?.lastSuccessAtMs ?? 0) > 0
                let bTested = (sb?.lastSuccessAtMs ?? 0) > 0
                if aTested != bTested { return aTested }
                if aTested && sa!.lastLatencyMs != sb!.lastLatencyMs {
                    return sa!.lastLatencyMs < sb!.lastLatencyMs
                }
                return a.offset < b.offset
            }
            let fa = sa?.consecutiveFailures ?? 0
            let fb = sb?.consecutiveFailures ?? 0
            if fa != fb { return fa < fb }
            let ua = sa?.cooldownUntilMs ?? 0
            let ub = sb?.cooldownUntilMs ?? 0
            if ua != ub { return ua < ub }
            return a.offset < b.offset
        }.prefix(limit).map { $0.element }
    }
}

public final class HongguoApiClient {
    private static let site = "https://hongguoduanju.com"
    private static let webFeedApi = "\(site)/api/home/feed"
    private static let webFeedTabUrl = "\(site)/?tab=feed"
    private static let webUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
    private static let webFeedChromeUA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private static let categoryApi = "/reading/distribution/category/landpage/v/"
    private static let rankApi = "/reading/bookapi/bookmall/cell/change/v"
    private static let feedRecommendApi = "/reading/bookapi/bookmall/cell/change/v1/"
    private static let feedbackApi = "/reading/playlet/shortbuy_api/feedback/v1/"
    private static let feedRecommendCellId = "6952850996422770718"
    private static let maxWebShownIdsSent = 100
    private static let maxWebShownIdsKept = 200
    private static let maxFallbackSeenKept = 120
    private static let maxFallbackSeenSent = 40
    private static let webFeedPageCount = 20
    private static let hotMixRealKey = "hot-mix-real"
    private static let hotMixComicKey = "hot-mix-comic"
    private static let hotMixAiKey = "hot-mix-ai"
    private static let authCookieKeys: Set<String> = ["sessionid", "sessionid_ss", "sid_guard", "uid_tt", "sid_tt"]

    private static let categories: [String: (String, String)] = [
        "real-drama": ("default", "short_play"),
        "comic-drama": ("comic_series", "comic_series"),
        "ai-drama": ("ai_series", "ai_series")
    ]
    private static let ranks: [String: (String, String)] = [
        "hot-drama": ("all", "ranklist_hot_play_sc"),
        "new-drama-rank": ("all", "ranklist_new_rank_sc"),
        "hot-real-drama": ("human", "human_hot_play"),
        "hot-comic-drama": ("comic_series_rank", "comic_series_hot_play"),
        "hot-ai-drama": ("ai_playlet", "ai_playlet_hot_play")
    ]
    private static let feedSelectors: [String: String] = [
        "hot-drama": "all",
        "real-drama": "playlet",
        "comic-drama": "motion_comic",
        "ai-drama": "ai_playlet"
    ]
    private static let webFeedContentTypes: [String: Int?] = [
        "hot-drama": nil,
        "real-drama": 1,
        "comic-drama": 3,
        "ai-drama": 4
    ]
    private static let apiDomains = ["fqnovel.com", "snssdk.com"]
    private static let mediaDomains = ["qznovelvod.com", "fqnovelvod.com", "douyinvod.com"]
    private static let webMediaDomains = ["hongguoduanju.com", "qznovelvod.com", "fqnovelvod.com", "douyinvod.com"]
    private static let imageHttpsDomains = ["byteimg.com", "fqnovelpic.com", "snssdk.com", "douyinpic.com", "pstatp.com", "hongguoduanju.com"]
    private static let vodFallbackDomains = ["fqnovel.com", "snssdk.com", "bytedanceapi.com", "bytevod.com", "douyinvod.com", "qznovelvod.com", "fqnovelvod.com"]

    public let httpClient: HttpClient
    public let registrar: DeviceRegistrar
    public let ratingCache: OfficialRatingCache
    public let consumptionTracker = FeedConsumptionTracker()
    private let authSessionProvider: () -> AuthSession?
    private let guestWebCookiesLoader: () -> [String: String]
    private let guestWebCookiesSaver: ([String: String]) -> Void

    private struct CursorState {
        let offset: Int
        let sessionId: String
    }

    private final class WebFeedSessionState {
        var sessionId = ""
        var identityVersion = ""
        var hasMore = true
        var shownEntryIds: [String] = []
    }

    private let lock = NSLock()
    private let hostSelector = PlaybackHostSelector()
    private var catalogCursors: [String: [Int: CursorState]] = [:]
    private var appFallbackCursors: [String: CursorState] = [:]
    private var webFeedSessions: [String: WebFeedSessionState] = [:]
    private var hotMixBuffers: [String: [DramaSummary]] = [:]
    private var appFallbackSeenIds: [String: [String]] = [:]
    private var globalShownEntryIds: [String] = []
    private var globalFallbackSeenIds: [String] = []
    private var dislikedSeriesIdsForFallback: [String] = []
    private var guestWebCookieJar: [String: String] = [:]
    private var guestCookiesLoaded = false
    private var prefetchedVariantsCache: [String: (Int64, [PlayVariant])] = [:]
    private var catalogGenres: [String: [GenreItem]] = [:]
    private var catalogFilterGroups: [String: [CatalogFilterGroup]] = [:]
    private var detailCache: [String: (Int64, DramaDetail)] = [:]

    public init(
        httpClient: HttpClient = .shared,
        ratingCacheFile: URL? = nil,
        deviceIdentityFile: URL? = nil,
        authSessionProvider: @escaping () -> AuthSession? = { nil },
        guestWebCookiesLoader: @escaping () -> [String: String] = { [:] },
        guestWebCookiesSaver: @escaping ([String: String]) -> Void = { _ in }
    ) {
        self.httpClient = httpClient
        self.registrar = DeviceRegistrar(httpClient: httpClient, identityFile: deviceIdentityFile)
        self.ratingCache = OfficialRatingCache(fileURL: ratingCacheFile)
        self.authSessionProvider = authSessionProvider
        self.guestWebCookiesLoader = guestWebCookiesLoader
        self.guestWebCookiesSaver = guestWebCookiesSaver
    }

    private func currentCookieHeader() -> String? {
        guard let c = authSessionProvider()?.cookieHeader, !c.isEmpty else { return nil }
        return c
    }

    public func activeIdentity(forceFreshAnonymous: Bool = false, bypassCooldown: Bool = false) async throws -> DeviceIdentity {
        if !forceFreshAnonymous, let s = authSessionProvider(),
           !s.deviceId.isEmpty, !s.iid.isEmpty, !s.cdid.isEmpty {
            return DeviceIdentity(deviceId: s.deviceId, iid: s.iid, cdid: s.cdid)
        }
        return try await registrar.getOrRegister(forceFresh: forceFreshAnonymous, bypassCooldown: bypassCooldown)
    }

    // MARK: - Helpers

    private func cleanTitle(_ value: String?) -> String {
        guard let raw = value, !raw.isEmpty else { return "" }
        return raw
            .replacingOccurrences(of: "<[^>]*>", with: "", options: .regularExpression)
            .replacingOccurrences(of: "&amp;", with: "&")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&#39;", with: "'")
            .replacingOccurrences(of: "&#039;", with: "'")
            .replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func cleanUrl(_ value: String?) -> String {
        guard let raw = value, !raw.isEmpty else { return "" }
        return raw
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "\\/", with: "/")
            .replacingOccurrences(of: "\\u002F", with: "/", options: .caseInsensitive)
            .replacingOccurrences(of: "\\u0026", with: "&", options: .caseInsensitive)
            .replacingOccurrences(of: "&amp;", with: "&")
    }

    public func compatibleCover(_ raw: String?) -> String {
        let urlStr = cleanUrl(raw)
        let lower = urlStr.lowercased()
        guard lower.hasPrefix("http://") || lower.hasPrefix("https://"),
              var comps = URLComponents(string: urlStr),
              let host = comps.host?.lowercased() else {
            return ""
        }
        if comps.scheme?.lowercased() == "http" {
            guard Self.imageHttpsDomains.contains(where: { host == $0 || host.hasSuffix(".\($0)") }) else { return "" }
            comps.scheme = "https"
        }
        let path = comps.path
        if path.lowercased().hasSuffix(".heic") {
            let isByteImg = host == "fqnovelpic.com" || host.hasSuffix(".fqnovelpic.com") || host == "byteimg.com" || host.hasSuffix(".byteimg.com")
            if isByteImg && path.hasPrefix("/novel-pic/") && path.contains("~") {
                let basePath = String(path.split(separator: "~", maxSplits: 1)[0])
                return "https://p3-novel.byteimg.com\(basePath)~tplv-shrink:640:0.image"
            }
            return ""
        }
        return comps.url?.absoluteString ?? ""
    }

    private func checkDomain(_ rawUrl: String, allowedDomains: [String]) throws -> String {
        guard let url = URL(string: rawUrl),
              url.scheme?.lowercased() == "https",
              url.user == nil, url.password == nil,
              let host = url.host?.lowercased() else {
            throw PiguoError.message("不受支持的协议或地址")
        }
        guard allowedDomains.contains(where: { host == $0 || host.hasSuffix(".\($0)") }) else {
            throw PiguoError.message("返回了不受支持的服务域名: \(host)")
        }
        return url.absoluteString
    }

    private func executeSignedJson(
        _ signed: MetadataSignedRequest,
        method: String = "GET",
        timeoutSec: TimeInterval = 10,
        preserveLargeFields: [String] = []
    ) async throws -> JSONVal {
        let checked = try checkDomain(signed.url, allowedDomains: Self.apiDomains)
        let resp = try await httpClient.execute(
            url: checked,
            method: method,
            headers: signed.headers,
            body: method == "POST" ? (signed.body ?? []) : nil,
            timeoutSec: timeoutSec,
            followRedirects: false
        )
        if [301, 302, 303, 307, 308].contains(resp.statusCode) {
            throw PiguoError.message("App 接口发生不支持的跳转")
        }
        guard resp.statusCode == 200 else {
            throw PiguoError.message("App 接口请求失败 (HTTP \(resp.statusCode))")
        }
        let raw = resp.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !raw.isEmpty else {
            throw EmptyResponseError("App 接口返回空响应 (HTTP 200)")
        }
        guard let parsed = JSONVal.parsePreservingLargeInts(raw, fieldNames: preserveLargeFields) else {
            throw PiguoError.message("App 接口返回格式异常")
        }
        return parsed
    }

    private func extractRouterData(_ html: String) throws -> JSONVal {
        let ns = html as NSString
        guard let regex = try? NSRegularExpression(pattern: "(?:window\\.)?_ROUTER_DATA\\s*=\\s*\\{"),
              let match = regex.firstMatch(in: html, range: NSRange(location: 0, length: ns.length)) else {
            throw PiguoError.message("来源页面未返回目录数据")
        }
        let start = match.range.location + match.range.length - 1
        var depth = 0
        var quoted = false
        var escaped = false
        let utf16 = Array(html.utf16)
        var i = start
        while i < utf16.count {
            let ch = utf16[i]
            if quoted {
                if escaped { escaped = false }
                else if ch == 92 { escaped = true } // \
                else if ch == 34 { quoted = false } // "
            } else {
                if ch == 34 { quoted = true }
                else if ch == 123 { depth += 1 } // {
                else if ch == 125 { // }
                    depth -= 1
                    if depth == 0 {
                        let jsonStr = ns.substring(with: NSRange(location: start, length: i - start + 1))
                        if let parsed = JSONVal.parse(jsonStr) { return parsed }
                        break
                    }
                }
            }
            i += 1
        }
        throw PiguoError.message("来源页面数据不完整")
    }

    // MARK: - Feed State

    public func recordFeedExposure(channelKey: String, entryId: String, seriesId: String = "") {
        lock.lock()
        let cleanEntry = entryId.trimmingCharacters(in: .whitespaces)
        if !cleanEntry.isEmpty {
            let state = webFeedSessions[channelKey] ?? WebFeedSessionState()
            state.shownEntryIds.removeAll { $0 == cleanEntry }
            state.shownEntryIds.append(cleanEntry)
            if state.shownEntryIds.count > Self.maxWebShownIdsKept {
                state.shownEntryIds = Array(state.shownEntryIds.suffix(Self.maxWebShownIdsKept))
            }
            webFeedSessions[channelKey] = state

            globalShownEntryIds.removeAll { $0 == cleanEntry }
            globalShownEntryIds.append(cleanEntry)
            if globalShownEntryIds.count > Self.maxWebShownIdsKept {
                globalShownEntryIds = Array(globalShownEntryIds.suffix(Self.maxWebShownIdsKept))
            }
        }
        let cleanSid = seriesId.trimmingCharacters(in: .whitespaces)
        if !cleanSid.isEmpty {
            var arr = appFallbackSeenIds[channelKey] ?? []
            arr.removeAll { $0 == cleanSid }
            arr.append(cleanSid)
            if arr.count > Self.maxFallbackSeenKept { arr = Array(arr.suffix(Self.maxFallbackSeenKept)) }
            appFallbackSeenIds[channelKey] = arr

            globalFallbackSeenIds.removeAll { $0 == cleanSid }
            globalFallbackSeenIds.append(cleanSid)
            if globalFallbackSeenIds.count > Self.maxFallbackSeenKept {
                globalFallbackSeenIds = Array(globalFallbackSeenIds.suffix(Self.maxFallbackSeenKept))
            }
        }
        lock.unlock()
    }

    public func hydrateSeenState(entryIds: [String], seriesIds: [String]) {
        lock.lock()
        for raw in entryIds {
            let c = raw.trimmingCharacters(in: .whitespaces)
            if !c.isEmpty {
                globalShownEntryIds.removeAll { $0 == c }
                globalShownEntryIds.append(c)
            }
        }
        if globalShownEntryIds.count > Self.maxWebShownIdsKept {
            globalShownEntryIds = Array(globalShownEntryIds.suffix(Self.maxWebShownIdsKept))
        }
        for raw in seriesIds {
            let c = raw.trimmingCharacters(in: .whitespaces)
            if !c.isEmpty {
                globalFallbackSeenIds.removeAll { $0 == c }
                globalFallbackSeenIds.append(c)
            }
        }
        if globalFallbackSeenIds.count > Self.maxFallbackSeenKept {
            globalFallbackSeenIds = Array(globalFallbackSeenIds.suffix(Self.maxFallbackSeenKept))
        }
        lock.unlock()
    }

    public func recordFeedDislikeLocal(channelKey: String, entryId: String, seriesId: String) {
        if !entryId.isEmpty {
            if !channelKey.isEmpty {
                recordFeedExposure(channelKey: channelKey, entryId: entryId, seriesId: seriesId)
            } else {
                for key in Self.webFeedContentTypes.keys {
                    recordFeedExposure(channelKey: key, entryId: entryId, seriesId: seriesId)
                }
            }
        }
        let clean = seriesId.trimmingCharacters(in: .whitespaces)
        if !clean.isEmpty {
            lock.lock()
            dislikedSeriesIdsForFallback.removeAll { $0 == clean }
            dislikedSeriesIdsForFallback.append(clean)
            if dislikedSeriesIdsForFallback.count > 100 {
                dislikedSeriesIdsForFallback = Array(dislikedSeriesIdsForFallback.suffix(100))
            }
            lock.unlock()
        }
    }

    public func undoFeedDislikeLocal(seriesId: String) {
        lock.lock()
        dislikedSeriesIdsForFallback.removeAll { $0 == seriesId }
        lock.unlock()
    }

    public func hydrateDislikedSeriesIds(_ ids: [String]) {
        guard !ids.isEmpty else { return }
        lock.lock()
        for raw in ids {
            let c = raw.trimmingCharacters(in: .whitespaces)
            if !c.isEmpty && !dislikedSeriesIdsForFallback.contains(c) {
                dislikedSeriesIdsForFallback.append(c)
            }
        }
        if dislikedSeriesIdsForFallback.count > 100 {
            dislikedSeriesIdsForFallback = Array(dislikedSeriesIdsForFallback.suffix(100))
        }
        lock.unlock()
    }

    public func resetFeedStateForAccountChange() {
        lock.lock()
        webFeedSessions.removeAll()
        hotMixBuffers.removeAll()
        appFallbackCursors.removeAll()
        appFallbackSeenIds.removeAll()
        globalShownEntryIds.removeAll()
        globalFallbackSeenIds.removeAll()
        dislikedSeriesIdsForFallback.removeAll()
        lock.unlock()
        consumptionTracker.reset()
    }

    public func submitFeedDislike(_ summary: DramaSummary, reason: String = "不感兴趣", channelKey: String = "") async {
        recordFeedDislikeLocal(channelKey: channelKey, entryId: summary.feedEntryId, seriesId: summary.seriesId)
        do {
            let identity = try await activeIdentity()
            let payload = JSONVal.encodeDict(["scene": "VideoClips", "id": summary.seriesId, "reason": reason])
            let signed = try LegacySigner.signedAppRequest(
                apiPath: Self.feedbackApi,
                bodyBytes: Array(payload.utf8),
                identity: identity,
                host: LegacySigner.playbackHosts[0],
                cookieHeader: currentCookieHeader()
            )
            _ = try await executeSignedJson(signed, method: "POST", timeoutSec: 5)
        } catch {}
    }

    // MARK: - Recommend Feed

    public func fetchRecommendFeed(channelKey: String, page: Int = 1, forceRefresh: Bool = false) async throws -> CatalogPageResult {
        if forceRefresh && page == 1 {
            lock.lock()
            appFallbackCursors.removeValue(forKey: channelKey)
            lock.unlock()
        }
        do {
            let webRes: CatalogPageResult
            if channelKey == "hot-drama" {
                webRes = try await fetchHotMixWebFeed(page: page, forceRefresh: forceRefresh)
            } else {
                webRes = try await fetchWebRecommendFeed(channelKey: channelKey, page: page, forceRefresh: forceRefresh)
            }
            if !webRes.items.isEmpty || !webRes.hasMore {
                return webRes
            }
        } catch let rl as WebFeedRateLimitError {
            throw rl
        } catch {
            // Fall through only to App recommend endpoint with filter_ids
        }
        let selected = Self.feedSelectors[channelKey] ?? "all"
        return try await fetchAppRecommendFeed(channelKey: channelKey, selectedItem: selected, page: page)
    }

    private func parseCookieHeaderMap(_ header: String) -> [String: String] {
        var map: [String: String] = [:]
        for pair in header.split(separator: ";") {
            let trimmed = String(pair).trimmingCharacters(in: .whitespaces)
            guard let eq = trimmed.firstIndex(of: "=") else { continue }
            let k = String(trimmed[..<eq]).trimmingCharacters(in: .whitespaces)
            let v = String(trimmed[trimmed.index(after: eq)...]).trimmingCharacters(in: .whitespaces)
            if !k.isEmpty && !v.isEmpty { map[k] = v }
        }
        return map
    }

    private func resolveWebFeedCookieHeader() async -> (String, Bool) {
        lock.lock()
        if !guestCookiesLoaded {
            guestWebCookieJar = guestWebCookiesLoader()
            guestCookiesLoaded = true
        }
        let guestHasTtwid = !(guestWebCookieJar["ttwid"] ?? "").isEmpty
        lock.unlock()

        if let logged = currentCookieHeader(), !logged.isEmpty {
            var loggedMap = parseCookieHeaderMap(logged)
            let loggedHasTtwid = !(loggedMap["ttwid"] ?? "").isEmpty
            if !loggedHasTtwid && !guestHasTtwid {
                if let resp = try? await httpClient.execute(
                    url: Self.webFeedTabUrl,
                    headers: ["User-Agent": Self.webFeedChromeUA, "Accept": "text/html,application/xhtml+xml,*/*;q=0.8"],
                    timeoutSec: 8
                ) {
                    absorbWebSetCookies(resp.setCookies, protectAuthKeys: true)
                }
            }
            if !loggedHasTtwid {
                lock.lock()
                let ttwid = guestWebCookieJar["ttwid"] ?? ""
                lock.unlock()
                if !ttwid.isEmpty {
                    loggedMap["ttwid"] = ttwid
                }
            }
            let merged = loggedMap.map { "\($0.key)=\($0.value)" }.joined(separator: "; ")
            return (merged, true)
        }

        if !guestHasTtwid {
            if let resp = try? await httpClient.execute(
                url: Self.webFeedTabUrl,
                headers: ["User-Agent": Self.webFeedChromeUA, "Accept": "text/html,application/xhtml+xml,*/*;q=0.8"],
                timeoutSec: 8
            ) {
                absorbWebSetCookies(resp.setCookies, protectAuthKeys: false)
            }
        }
        lock.lock()
        let str = guestWebCookieJar.map { "\($0.key)=\($0.value)" }.joined(separator: "; ")
        lock.unlock()
        return (str, false)
    }

    private func absorbWebSetCookies(_ lines: [String], protectAuthKeys: Bool = false) {
        lock.lock()
        var changed = false
        for raw in lines {
            let pair = String(raw.split(separator: ";", maxSplits: 1)[0]).trimmingCharacters(in: .whitespaces)
            guard let eq = pair.firstIndex(of: "=") else { continue }
            let k = String(pair[..<eq]).trimmingCharacters(in: .whitespaces)
            let v = String(pair[pair.index(after: eq)...]).trimmingCharacters(in: .whitespaces)
            guard !k.isEmpty else { continue }
            if protectAuthKeys && Self.authCookieKeys.contains(k.lowercased()) {
                continue
            }
            if v.isEmpty || v.lowercased() == "deleted" {
                if guestWebCookieJar.removeValue(forKey: k) != nil { changed = true }
            } else if guestWebCookieJar[k] != v {
                guestWebCookieJar[k] = v; changed = true
            }
        }
        let snapshot = changed ? guestWebCookieJar : nil
        lock.unlock()
        if let snap = snapshot { guestWebCookiesSaver(snap) }
    }

    private func mergeShownEntryIdsLocked(channelShown: [String]) -> [String] {
        var out: [String] = []
        var seen = Set<String>()
        for eid in channelShown.reversed() {
            let c = eid.trimmingCharacters(in: .whitespaces)
            if !c.isEmpty && seen.insert(c).inserted {
                out.append(c)
                if out.count >= Self.maxWebShownIdsSent { return out.reversed() }
            }
        }
        for eid in globalShownEntryIds.reversed() {
            let c = eid.trimmingCharacters(in: .whitespaces)
            if !c.isEmpty && seen.insert(c).inserted {
                out.append(c)
                if out.count >= Self.maxWebShownIdsSent { return out.reversed() }
            }
        }
        return out.reversed()
    }

    private func parseWebFeedItem(_ itemObj: JSONVal, seen: inout Set<String>, nowSec: Int64) -> DramaSummary? {
        let entryId = itemObj.optString("entry_id").trimmingCharacters(in: .whitespaces)
        let recInfo = itemObj.optString("recommend_info").trimmingCharacters(in: .whitespaces)
        guard let det = itemObj.optObj("detail") else { return nil }
        let sid = det.optString("series_id").ifEmpty { det.optString("series_id_str") }.trimmingCharacters(in: .whitespaces)
        let title = cleanTitle(det.optString("series_name").ifEmpty { det.optString("series_title").ifEmpty { det.optString("title") } })
        guard sid.range(of: "^\\d{1,30}$", options: .regularExpression) != nil, !title.isEmpty, seen.insert(sid).inserted else { return nil }
        let tags = (det.optArr("tags") ?? []).prefix(6).map { cleanTitle($0.stringValue()) }.filter { !$0.isEmpty }
        let catRaw = det.opt("category_schema")
        let parsedCats = DramaTagger.parseCategoryNames(catRaw)
        let catNames = parsedCats.isEmpty ? tags : parsedCats
        let displayTags = DramaTagger.pickDisplayTags(catNames)
        let cached = ratingCache.get(sid)
        let parsedGender = DramaTagger.parseGender(catRaw)
        let createSec = max(0, det.optLong("create_time"))
        let isNew = createSec > 0 && (nowSec - createSec) >= 0 && (nowSec - createSec) <= 7 * 86400
        let genreCode = max(0, itemObj.optInt("genre", 0))
        let artStyle = itemObj.optString("motion_comic_art_style").trimmingCharacters(in: .whitespacesAndNewlines)
        return DramaSummary(
            seriesId: sid,
            title: title,
            cover: compatibleCover(det.optString("series_cover").ifEmpty { det.optString("cover") }),
            episodeCount: max(0, det.optInt("episode_cnt")),
            description: cleanTitle(det.optString("series_intro").ifEmpty { det.optString("intro") }),
            tags: Array(tags.prefix(4)),
            episodeLabel: cleanTitle(det.optString("episode_right_text")),
            recommendInfo: recInfo,
            categoryNames: catNames,
            displayTags: displayTags,
            gender: parsedGender >= 0 ? parsedGender : (cached?.gender ?? -1),
            createTimeSec: createSec,
            isNewTag: isNew,
            officialRating: cached?.rating,
            platformScore: cached?.platformScore,
            feedEntryId: entryId,
            genreCode: genreCode,
            artStyle: artStyle
        )
    }

    private struct HotMixSubFetchResult: Sendable {
        let items: [DramaSummary]
        let hasMore: Bool
        let attempted: Bool
        let succeeded: Bool
        let error: Error?
    }

    private func fetchHotMixWebFeed(page: Int, forceRefresh: Bool) async throws -> CatalogPageResult {
        if forceRefresh && page == 1 {
            lock.lock()
            hotMixBuffers.removeAll()
            webFeedSessions.removeValue(forKey: Self.hotMixRealKey)
            webFeedSessions.removeValue(forKey: Self.hotMixComicKey)
            webFeedSessions.removeValue(forKey: Self.hotMixAiKey)
            lock.unlock()
        }

        lock.lock()
        let realBuf0 = hotMixBuffers[Self.hotMixRealKey] ?? []
        let comicBuf0 = hotMixBuffers[Self.hotMixComicKey] ?? []
        let aiBuf0 = hotMixBuffers[Self.hotMixAiKey] ?? []
        let realCanFetch = webFeedSessions[Self.hotMixRealKey]?.hasMore ?? true
        let comicCanFetch = webFeedSessions[Self.hotMixComicKey]?.hasMore ?? true
        let aiCanFetch = webFeedSessions[Self.hotMixAiKey]?.hasMore ?? true
        lock.unlock()

        let needReal = realBuf0.count < 12 && realCanFetch
        let needComic = comicBuf0.count < 4 && comicCanFetch
        let needAi = aiBuf0.count < 4 && aiCanFetch

        let authPair: (String, Bool)?
        if needReal || needComic || needAi {
            authPair = await resolveWebFeedCookieHeader()
        } else {
            authPair = nil
        }

        func runSub(key: String, ct: Int, count: Int, existing: [DramaSummary], canFetch: Bool, shouldFetch: Bool) async -> HotMixSubFetchResult {
            guard shouldFetch else {
                return HotMixSubFetchResult(items: existing, hasMore: canFetch, attempted: false, succeeded: false, error: nil)
            }
            do {
                let res = try await fetchWebRecommendFeed(
                    channelKey: key,
                    page: page,
                    forceRefresh: false,
                    explicitContentType: ct,
                    count: count,
                    trackerChannelKey: "hot-drama",
                    preResolvedCookie: authPair
                )
                return HotMixSubFetchResult(items: existing + res.items, hasMore: res.hasMore, attempted: true, succeeded: true, error: nil)
            } catch {
                return HotMixSubFetchResult(items: existing, hasMore: canFetch, attempted: true, succeeded: false, error: error)
            }
        }

        async let realTask = runSub(key: Self.hotMixRealKey, ct: 1, count: 12, existing: realBuf0, canFetch: realCanFetch, shouldFetch: needReal)
        async let comicTask = runSub(key: Self.hotMixComicKey, ct: 3, count: 10, existing: comicBuf0, canFetch: comicCanFetch, shouldFetch: needComic)
        async let aiTask = runSub(key: Self.hotMixAiKey, ct: 4, count: 10, existing: aiBuf0, canFetch: aiCanFetch, shouldFetch: needAi)

        let realRes = await realTask
        let comicRes = await comicTask
        let aiRes = await aiTask

        let results = [realRes, comicRes, aiRes]
        let attempted = results.filter(\.attempted)
        let succeededCount = results.filter(\.succeeded).count

        let split = HomeFeedPolicy.interleaveMix622(
            realItems: realRes.items,
            comicItems: comicRes.items,
            aiItems: aiRes.items,
            maxOutput: Self.webFeedPageCount
        )

        lock.lock()
        hotMixBuffers[Self.hotMixRealKey] = split.remReal
        hotMixBuffers[Self.hotMixComicKey] = split.remComic
        hotMixBuffers[Self.hotMixAiKey] = split.remAi
        lock.unlock()

        if split.merged.isEmpty && !attempted.isEmpty && succeededCount == 0 {
            let rateLimits = attempted.compactMap { $0.error as? WebFeedRateLimitError }
            if rateLimits.count == attempted.count, let firstRL = rateLimits.first {
                throw firstRL
            }
            throw attempted.compactMap(\.error).last ?? PiguoError.message("官网推荐流暂不可用")
        }

        let overallHasMore = realRes.hasMore || comicRes.hasMore || aiRes.hasMore
            || !split.remReal.isEmpty || !split.remComic.isEmpty || !split.remAi.isEmpty
        return CatalogPageResult(
            items: split.merged,
            genres: [],
            page: page,
            hasMore: overallHasMore,
            source: "web_feed"
        )
    }

    private func fetchWebRecommendFeed(
        channelKey: String,
        page: Int,
        forceRefresh: Bool,
        explicitContentType: Int? = nil,
        count: Int = HongguoApiClient.webFeedPageCount,
        trackerChannelKey: String? = nil,
        preResolvedCookie: (String, Bool)? = nil,
        retried: Bool = false
    ) async throws -> CatalogPageResult {
        let resolved: (String, Bool)
        if let preResolvedCookie {
            resolved = preResolvedCookie
        } else {
            resolved = await resolveWebFeedCookieHeader()
        }
        let (cookieHeader, isLoggedIn) = resolved
        let effectiveTrackerChannel = trackerChannelKey ?? channelKey

        lock.lock()
        let state = webFeedSessions[channelKey] ?? WebFeedSessionState()
        webFeedSessions[channelKey] = state
        let snapSid = state.sessionId
        let snapVer = state.identityVersion
        let snapShown = mergeShownEntryIdsLocked(channelShown: state.shownEntryIds)
        lock.unlock()

        let action: String
        if forceRefresh && !snapSid.isEmpty { action = "refresh" }
        else if page <= 1 || snapSid.isEmpty { action = "initial" }
        else { action = "load_more" }

        let ticket = consumptionTracker.peekPendingConsumed(channelKey: effectiveTrackerChannel)
        var bodyDict: [String: Any] = [
            "action": action,
            "request_id": UUID().uuidString.lowercased(),
            "count": count
        ]
        if let ct = explicitContentType {
            bodyDict["content_type"] = ct
        } else if let ctOpt = Self.webFeedContentTypes[channelKey], let ct = ctOpt {
            bodyDict["content_type"] = ct
        }
        if !snapSid.isEmpty && action != "initial" { bodyDict["session_id"] = snapSid }
        if !snapShown.isEmpty { bodyDict["shown_entry_ids"] = snapShown }
        if let t = ticket { bodyDict["immersive_consumed_entry_id"] = t.entryId }

        var headers: [String: String] = [
            "User-Agent": Self.webFeedChromeUA,
            "Content-Type": "application/json",
            "Accept": "application/json",
            "Origin": Self.site,
            "Referer": Self.webFeedTabUrl
        ]
        if !cookieHeader.isEmpty { headers["Cookie"] = cookieHeader }

        let resp = try await httpClient.execute(
            url: Self.webFeedApi,
            method: "POST",
            headers: headers,
            body: Array(JSONVal.encodeDict(bodyDict).utf8),
            timeoutSec: 10
        )
        absorbWebSetCookies(resp.setCookies, protectAuthKeys: isLoggedIn)
        let retryAfter = resp.header("Retry-After").flatMap { Int($0.trimmingCharacters(in: .whitespaces)) }.map { min(max($0, 1), 60) } ?? 10
        if resp.statusCode == 429 {
            throw WebFeedRateLimitError(retryAfterSec: retryAfter, message: "推荐请求过于频繁，请 \(retryAfter) 秒后重试")
        }
        guard resp.isSuccessful else { throw PiguoError.message("官网推荐流请求失败 (HTTP \(resp.statusCode))") }
        let raw = resp.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !raw.isEmpty, let json = JSONVal.parsePreservingLargeInts(raw, fieldNames: ["series_id"]) else {
            throw EmptyResponseError("官网推荐流返回空响应")
        }
        let errCode = json.optString("error_code", "OK").trimmingCharacters(in: .whitespaces)
        if errCode == "RATE_LIMITED" {
            throw WebFeedRateLimitError(retryAfterSec: retryAfter, message: "推荐请求过于频繁，请 \(retryAfter) 秒后重试")
        }
        if (errCode == "SESSION_EXPIRED" || errCode == "CURSOR_INVALID") && action != "initial" && !retried {
            lock.lock(); state.sessionId = ""; state.identityVersion = ""; state.hasMore = true; lock.unlock()
            return try await fetchWebRecommendFeed(
                channelKey: channelKey,
                page: 1,
                forceRefresh: false,
                explicitContentType: explicitContentType,
                count: count,
                trackerChannelKey: trackerChannelKey,
                preResolvedCookie: preResolvedCookie,
                retried: true
            )
        }
        if !errCode.isEmpty && errCode.uppercased() != "OK" {
            throw PiguoError.message("官网推荐流返回异常: \(errCode)")
        }

        consumptionTracker.acknowledgeConsumed(ticket)
        let nextSid = json.optString("session_id").trimmingCharacters(in: .whitespaces)
        let respVer = json.optString("identity_version").trimmingCharacters(in: .whitespaces)
        let hasMore = json.optBool("has_more")
        let rawItems = json.optArr("items") ?? []

        if action == "load_more" && !snapVer.isEmpty && !respVer.isEmpty && snapVer != respVer && rawItems.isEmpty && !retried {
            lock.lock(); state.sessionId = ""; state.identityVersion = respVer; state.hasMore = true; lock.unlock()
            return try await fetchWebRecommendFeed(
                channelKey: channelKey,
                page: 1,
                forceRefresh: false,
                explicitContentType: explicitContentType,
                count: count,
                trackerChannelKey: trackerChannelKey,
                preResolvedCookie: preResolvedCookie,
                retried: true
            )
        }

        var seen = Set<String>()
        var items: [DramaSummary] = []
        let nowSec = ByteHelpers.nowSec()
        for itemObj in rawItems {
            if let summary = parseWebFeedItem(itemObj, seen: &seen, nowSec: nowSec) {
                items.append(summary)
                consumptionTracker.registerFeedItem(seriesId: summary.seriesId, entryId: summary.feedEntryId, channelKey: effectiveTrackerChannel)
            }
        }
        lock.lock()
        state.sessionId = nextSid
        if !respVer.isEmpty { state.identityVersion = respVer }
        state.hasMore = hasMore
        lock.unlock()
        return CatalogPageResult(items: items, genres: [], page: page, hasMore: hasMore && !nextSid.isEmpty, source: "web_feed")
    }

    private func fetchAppRecommendFeed(channelKey: String, selectedItem: String, page: Int) async throws -> CatalogPageResult {
        lock.lock()
        let cursor = appFallbackCursors[channelKey] ?? CursorState(offset: 0, sessionId: "")
        var filterIds: [String] = []
        for id in dislikedSeriesIdsForFallback.reversed().prefix(30) where !filterIds.contains(id) {
            filterIds.append(id)
        }
        var seenAdded = 0
        for id in (appFallbackSeenIds[channelKey] ?? []).reversed() where seenAdded < Self.maxFallbackSeenSent {
            if !filterIds.contains(id) {
                filterIds.append(id)
                seenAdded += 1
            }
        }
        for id in globalFallbackSeenIds.reversed() where seenAdded < Self.maxFallbackSeenSent {
            if !filterIds.contains(id) {
                filterIds.append(id)
                seenAdded += 1
            }
        }
        lock.unlock()
        let filterStr = filterIds.prefix(60).joined(separator: ",")

        var identity = try await activeIdentity()
        let cookie = currentCookieHeader()
        var payload: JSONVal?
        var lastErr: Error?
        var refreshed = false

        for host in LegacySigner.playbackHosts.prefix(4) {
            var values: [(String, String)] = [
                ("tab_type", "8"),
                ("cell_id", Self.feedRecommendCellId),
                ("client_req_type", "2"),
                ("selected_items", selectedItem),
                ("offset", String(cursor.offset)),
                ("limit", "12"),
                ("session_id", cursor.sessionId)
            ]
            if !filterStr.isEmpty { values.append(("filter_ids", filterStr)) }
            do {
                let signed = try LegacySigner.signedAppRequest(apiPath: Self.feedRecommendApi, values: values, identity: identity, host: host, cookieHeader: cookie)
                let res = try await executeSignedJson(signed, method: "GET", timeoutSec: 7.5, preserveLargeFields: ["series_id", "vid"])
                if res.optInt("code", -1) == 0 { payload = res; break }
            } catch {
                lastErr = error
                if error is EmptyResponseError && !refreshed && authSessionProvider() == nil {
                    refreshed = true
                    if let fresh = try? await registrar.getOrRegister(forceFresh: true, bypassCooldown: true) { identity = fresh }
                }
            }
        }
        guard let root = payload, let data = root.optObj("data"), let view = data.optObj("cell_view") else {
            throw lastErr ?? PiguoError.message("推荐流暂不可用")
        }
        var seen = Set<String>()
        var items: [DramaSummary] = []
        for cell in view.optArr("cell_data") ?? [] {
            let recFilterRaw = cell.optObj("cell_extra_data")?.optObj("rec_filter_info")?.stringify() ?? ""
            if let arr = cell.optArr("video_data") {
                for v in arr { if let s = parseFeedCellRow(v, recFilterRaw: recFilterRaw, seen: &seen) { items.append(s) } }
            } else if let v = cell.optObj("video_data"), let s = parseFeedCellRow(v, recFilterRaw: recFilterRaw, seen: &seen) {
                items.append(s)
            }
        }
        let hasMore = data.optBool("has_more", view.optBool("has_more"))
        let nextOffset = data.optInt("next_offset", view.optInt("next_offset", -1))
        let nextSid = data.optString("session_id", view.optString("session_id"))
        lock.lock()
        if hasMore && (nextOffset > cursor.offset || (!nextSid.isEmpty && nextSid != cursor.sessionId)) {
            appFallbackCursors[channelKey] = CursorState(offset: max(0, nextOffset), sessionId: nextSid)
        } else {
            appFallbackCursors.removeValue(forKey: channelKey)
        }
        let canContinue = hasMore && page < 50 && appFallbackCursors[channelKey] != nil
        lock.unlock()
        ratingCache.saveIfDirty()
        return CatalogPageResult(items: items, genres: [], page: page, hasMore: canContinue, source: "app_fallback")
    }

    private func parseFeedCellRow(_ v: JSONVal, recFilterRaw: String, seen: inout Set<String>) -> DramaSummary? {
        if v.optBool("disable_play") || v.optInt("content_type") == 6 { return nil }
        let det = v.optObj("video_detail")
        let sid = v.optString("series_id").ifEmpty { det?.optString("series_id_str") ?? "" }.ifEmpty { det?.optString("series_id") ?? "" }.trimmingCharacters(in: .whitespaces)
        let title = cleanTitle(v.optString("title").ifEmpty { v.optString("series_title").ifEmpty { v.optString("series_name").ifEmpty { det?.optString("series_title") ?? "" } } })
        guard sid.range(of: "^\\d{1,30}$", options: .regularExpression) != nil, !title.isEmpty, seen.insert(sid).inserted else { return nil }

        let vidCand = v.optString("vid").ifEmpty { v.optObj("highlight")?.optString("vid") ?? "" }.ifEmpty { det?.optString("first_vid") ?? "" }.trimmingCharacters(in: .whitespaces)
        let vid = vidCand.range(of: "^\\d{1,30}$", options: .regularExpression) != nil ? vidCand : ""
        let cover = compatibleCover(v.optString("cover").ifEmpty { v.optString("series_cover").ifEmpty { det?.optString("series_cover") ?? "" } })
        let desc = cleanTitle(v.optString("video_desc").ifEmpty { v.optString("series_intro").ifEmpty { det?.optString("series_intro") ?? "" } })
        let epCnt = v.optInt("episode_cnt", det?.optInt("episode_cnt") ?? 0)
        let epLabel = cleanTitle(det?.optString("episode_right_text"))

        var tags: [String] = []
        for item in (v.optArr("sub_title_list") ?? []).prefix(4) {
            let c = cleanTitle(item.optString("content"))
            if !c.isEmpty && !tags.contains(c) { tags.append(c) }
        }
        var heatText = ""
        for item in det?.optArr("series_sub_title_list") ?? [] {
            let s = cleanTitle(item.stringValue())
            if s.contains("热度") { heatText = s }
            else if !s.isEmpty && !tags.contains(s) && tags.count < 4 { tags.append(s) }
        }
        let followedCnt = max(0, det?.optLong("followed_cnt") ?? 0)
        let seriesPlayCnt = max(0, det?.optLong("series_play_cnt") ?? 0)
        let catRaw = v.opt("category_schema") ?? det?.opt("category_schema")
        let catNames = DramaTagger.parseCategoryNames(catRaw)
        let displayTags = DramaTagger.pickDisplayTags(catNames)
        let g1 = DramaTagger.parseGender(v.opt("category_schema"))
        let parsedGender = g1 >= 0 ? g1 : DramaTagger.parseGender(det?.opt("category_schema"))
        let officialRating = DramaTagger.parseOfficialRating(v)
        let platformScore = DramaTagger.parsePlatformScore(v)
        ratingCache.put(sid, rating: officialRating, platformScore: platformScore, gender: parsedGender)
        let cached = ratingCache.get(sid)
        let createSec = max(0, v.optLong("create_time") > 0 ? v.optLong("create_time") : (det?.optLong("create_time") ?? 0))
        let isCompleted = parseCompletedStatus(epLabel)
        let nowSec = ByteHelpers.nowSec()
        let isNew = DramaTagger.parseNewTag(v) || (createSec > 0 && (nowSec - createSec) >= 0 && (nowSec - createSec) <= 7 * 86400)

        var parsedQuality: DramaQualityReport? = nil
        var initEpIdx = 1
        if let detVideos = det?.optArr("video_list"), !detVideos.isEmpty {
            var rawEps: [(Int, Bool, EpisodeItem)] = []
            for (k, ep) in detVideos.enumerated() {
                let ev = ep.optString("vid").trimmingCharacters(in: .whitespaces)
                guard ev.range(of: "^\\d{1,30}$", options: .regularExpression) != nil else { continue }
                let idx = max(1, ep.optInt("vid_index", k + 1))
                rawEps.append((idx, ep.optBool("is_newly_update"), EpisodeItem(vid: ev, index: idx, title: "第\(idx)集", diggCount: max(0, ep.optLong("digged_count")), commentCount: max(0, ep.optLong("comment_count")))))
            }
            if !rawEps.isEmpty {
                let sortedRows = rawEps.sorted { $0.0 < $1.0 }
                let sortedEps = sortedRows.enumerated().map { idx, row in
                    EpisodeItem(vid: row.2.vid, index: idx + 1, title: "第\(idx + 1)集", diggCount: row.2.diggCount, commentCount: row.2.commentCount)
                }
                if !vid.isEmpty, let match = sortedEps.first(where: { $0.vid == vid }) { initEpIdx = match.index }
                let resolvedLabel = epLabel.ifEmpty { "全\(sortedEps.count)集" }
                let resolvedDone = isCompleted ?? parseCompletedStatus(resolvedLabel)
                parsedQuality = buildQuality(seriesId: sid, diggs: sortedEps.map(\.diggCount), comments: sortedEps.map(\.commentCount), followed: followedCnt, play: seriesPlayCnt, createTimeSec: createSec, isCompleted: resolvedDone, newlyCount: sortedRows.filter(\.1).count, officialRating: officialRating, platformScore: platformScore)
                let detail = DramaDetail(seriesId: sid, title: title, cover: cover, description: desc, episodeLabel: resolvedLabel, episodes: sortedEps, followedCount: followedCnt, seriesPlayCount: seriesPlayCnt, quality: parsedQuality, categoryNames: catNames, displayTags: displayTags, gender: parsedGender >= 0 ? parsedGender : (cached?.gender ?? -1), createTimeSec: createSec, isCompleted: resolvedDone)
                warmDetailCache(detail)
            }
        }
        // Cache embedded video_model if present
        if !vid.isEmpty, let modelRaw = v.opt("video_model") {
            let modelObj: JSONVal?
            if let d = modelRaw as? [String: Any] { modelObj = JSONVal(d) }
            else if let s = modelRaw as? String, s.trimmingCharacters(in: .whitespaces).hasPrefix("{") { modelObj = JSONVal.parse(s) }
            else { modelObj = nil }
            if let m = modelObj, let parsed = try? parseModel(m, vid: vid, preferredQuality: .auto, inline: true, requireEncryptionMetadata: true), !parsed.variants.isEmpty {
                lock.lock(); prefetchedVariantsCache[vid] = (ByteHelpers.nowMs(), parsed.variants); lock.unlock()
            }
        }
        var mergedTags = catNames
        for t in tags where !mergedTags.contains(t) { mergedTags.append(t) }
        return DramaSummary(
            seriesId: sid, title: title, cover: cover, episodeCount: epCnt, description: desc,
            tags: mergedTags, heat: heatText, episodeLabel: epLabel, initialVid: vid, initialEpisodeIndex: initEpIdx,
            recommendInfo: v.optString("recommend_info"), recFilterInfo: recFilterRaw,
            followedCount: followedCnt, seriesPlayCount: seriesPlayCnt, quality: parsedQuality,
            categoryNames: catNames, displayTags: displayTags, gender: parsedGender >= 0 ? parsedGender : (cached?.gender ?? -1),
            createTimeSec: createSec, isNewTag: isNew,
            officialRating: officialRating ?? cached?.rating, platformScore: platformScore ?? cached?.platformScore
        )
    }

    private func parseCompletedStatus(_ epLabel: String) -> Bool? {
        let t = epLabel.trimmingCharacters(in: .whitespaces)
        if t.isEmpty { return nil }
        if t.hasPrefix("全") { return true }
        if t.contains("更新") || t.contains("连载") { return false }
        return nil
    }

    private func buildQuality(seriesId: String, diggs: [Int64], comments: [Int64], followed: Int64, play: Int64, createTimeSec: Int64, isCompleted: Bool?, newlyCount: Int, officialRating: Float? = nil, platformScore: Float? = nil) -> DramaQualityReport? {
        let cached = ratingCache.get(seriesId)
        return DramaQualityEvaluator.evaluate(DramaQualityInput(
            episodeDiggs: diggs, episodeComments: comments, followedCount: followed, seriesPlayCount: play,
            createTimeSec: createTimeSec, isCompleted: isCompleted, newlyUpdatedCount: newlyCount,
            officialRating: officialRating ?? cached?.rating, platformScore: platformScore ?? cached?.platformScore
        ))
    }

    // MARK: - Catalog & Ranking

    public func fetchCatalog(
        category: CatalogCategory,
        genre: String = "",
        page: Int = 1,
        forceRefresh: Bool = false,
        sort: String = "hot_score",
        genderFilter: String = "",
        creationStatus: String = ""
    ) async throws -> CatalogPageResult {
        let scopeKey = "\(category.key):\(genre):\(sort):\(genderFilter):\(creationStatus)"
        if forceRefresh && page == 1 {
            lock.lock(); catalogCursors.removeValue(forKey: scopeKey); lock.unlock()
        }
        do {
            return try await fetchAppCatalog(category: category, genre: genre, page: page, scopeKey: scopeKey, sort: sort, genderFilter: genderFilter, creationStatus: creationStatus)
        } catch {
            if page == 1 && !category.isRanking && sort == "hot_score" && genderFilter.isEmpty && creationStatus.isEmpty {
                return try await fetchWebCatalog(category: category, genre: genre, page: page)
            }
            throw error
        }
    }

    private func fetchAppCatalog(
        category: CatalogCategory, genre: String, page: Int, scopeKey: String, sort: String, genderFilter: String, creationStatus: String
    ) async throws -> CatalogPageResult {
        lock.lock()
        let cursorOpt = page == 1 ? CursorState(offset: 0, sessionId: "") : catalogCursors[scopeKey]?[page]
        lock.unlock()
        guard let cursor = cursorOpt else { throw PiguoError.message("分页游标失效，请下拉刷新") }
        let identity = try await activeIdentity()
        let cookie = currentCookieHeader()
        let ranking = Self.ranks[category.key]

        func buildSigned(_ id: DeviceIdentity) throws -> MetadataSignedRequest {
            if let r = ranking {
                let values: [(String, String)] = [
                    ("tab_type", page == 1 ? "26" : "18"), ("client_req_type", "2"), ("client_template", "2"),
                    ("background_selected_items", ""), ("category_id", "0"), ("limit", "20"), ("cell_sub_id", "0"),
                    ("gender", "2"), ("cell_id", "7470092475068071998"), ("selected_items", r.0),
                    ("sub_selected_items", r.1), ("panel_selected_items", ""), ("offset", String(cursor.offset)),
                    ("session_id", cursor.sessionId), ("filter_ids", ""), ("unlimited_selector_change_type", "0")
                ]
                return try LegacySigner.signedMetadataRequest(apiPath: Self.rankApi, values: values, cookieHeader: cookie, identity: id)
            } else {
                let cp = Self.categories[category.key]!
                let selectItems: [String: Any] = [
                    "genre": [cp.1],
                    "sort": [sort.isEmpty ? "hot_score" : sort],
                    "category_dim_theme": genre.isEmpty ? [] : [genre],
                    "category_dim_role": [],
                    "category_dim_epoch": [],
                    "gender": genderFilter.isEmpty ? [] : [genderFilter],
                    "online_time": [],
                    "creation_status": creationStatus.isEmpty ? [] : [creationStatus]
                ]
                let bodyJson = JSONVal.encodeDict([
                    "filter_ids": "", "req_scene": cp.0, "offset": cursor.offset,
                    "need_selector_panel": page == 1, "limit": 15, "select_items": selectItems,
                    "session_id": cursor.sessionId, "req_type": page == 1 ? "default" : "only_content", "client_req_type": 3
                ])
                return try LegacySigner.buildV5PlaybackRequest(payloadJson: bodyJson, identity: id, cookieHeader: nil, apiPath: Self.categoryApi, currentAppProfile: true)
            }
        }

        let payload: JSONVal
        do {
            payload = try await executeSignedJson(buildSigned(identity), method: ranking != nil ? "GET" : "POST", timeoutSec: 7, preserveLargeFields: ["series_id", "vid"])
        } catch is EmptyResponseError {
            let freshId: DeviceIdentity?
            if authSessionProvider() == nil { freshId = try? await registrar.getOrRegister(forceFresh: true, bypassCooldown: true) }
            else if ranking == nil { freshId = try? await registrar.registerTemporary() }
            else { freshId = nil }
            guard let fid = freshId else { throw EmptyResponseError("App 目录返回空响应") }
            payload = try await executeSignedJson(buildSigned(fid), method: ranking != nil ? "GET" : "POST", timeoutSec: 7, preserveLargeFields: ["series_id", "vid"])
        }
        guard payload.optInt("code", -1) == 0, let data = payload.optObj("data") else {
            throw PiguoError.message("App 目录服务暂不可用")
        }

        let allowedTypes: Set<Int>
        switch category {
        case .hotDrama, .newDrama: allowedTypes = [1, 1004]
        case .realDrama, .hotReal: allowedTypes = [1]
        default: allowedTypes = [1004]
        }

        var rows: [JSONVal] = []
        lock.lock()
        var genres = catalogGenres[category.key] ?? []
        var filterGroups = catalogFilterGroups[category.key] ?? []
        lock.unlock()
        let hasMore: Bool
        let nextOffset: Int
        let nextSid: String

        if ranking != nil {
            guard let view = data.optObj("cell_view") else { throw PiguoError.message("榜单数据异常") }
            for cell in view.optArr("cell_data") ?? [] {
                if let arr = cell.optArr("video_data") { rows.append(contentsOf: arr) }
                else if let one = cell.optObj("video_data") { rows.append(one) }
            }
            hasMore = view.optBool("has_more")
            nextOffset = view.optInt("next_offset", -1)
            nextSid = view.optString("session_id")
        } else {
            rows.append(contentsOf: data.optArr("video_data") ?? [])
            if let selectorRows = data.optArr("selector_rows"), (page == 1 || !selectorRows.isEmpty) {
                var extGenres: [GenreItem] = []
                var seenSlugs = Set<String>()
                var extGroups: [CatalogFilterGroup] = []
                for row in selectorRows {
                    let rowType = row.optString("type")
                    let items = row.optArr("items") ?? []
                    if rowType == "category_dim_theme" {
                        for item in items {
                            let slug = item.optString("selector_item_id")
                            let label = cleanTitle(item.optString("show_name"))
                            if slug.range(of: "^cate_\\d{1,8}$", options: .regularExpression) != nil && !label.isEmpty && seenSlugs.insert(slug).inserted {
                                extGenres.append(GenreItem(slug: slug, label: label))
                            }
                        }
                    } else if rowType == "sort" || rowType == "gender" || rowType == "creation_status" {
                        var opts: [GenreItem] = []
                        var seenOpt = Set<String>()
                        for item in items {
                            let slug = item.optString("selector_item_id").trimmingCharacters(in: .whitespaces)
                            let label = cleanTitle(item.optString("show_name"))
                            if !slug.isEmpty && !label.isEmpty && seenOpt.insert(slug).inserted {
                                opts.append(GenreItem(slug: slug, label: label))
                            }
                        }
                        if opts.count >= 2 {
                            let label = rowType == "sort" ? "排序" : (rowType == "gender" ? "频道" : "状态")
                            extGroups.append(CatalogFilterGroup(type: rowType, label: label, items: opts))
                        }
                    }
                }
                lock.lock()
                if !extGenres.isEmpty { genres = extGenres; catalogGenres[category.key] = genres }
                if !extGroups.isEmpty { filterGroups = extGroups; catalogFilterGroups[category.key] = filterGroups }
                lock.unlock()
            }
            hasMore = data.optBool("has_more")
            nextOffset = data.optInt("next_offset", -1)
            nextSid = data.optString("session_id")
        }

        var seen = Set<String>()
        var summaries: [DramaSummary] = []
        let nowSec = ByteHelpers.nowSec()
        for (idx, v) in rows.enumerated() {
            let sid = v.optString("series_id").trimmingCharacters(in: .whitespaces)
            let title = cleanTitle(v.optString("title").ifEmpty { v.optString("series_title").ifEmpty { v.optString("series_name") } })
            let ct = v.optInt("content_type", -1)
            guard sid.range(of: "^\\d{1,30}$", options: .regularExpression) != nil, !title.isEmpty, seen.insert(sid).inserted, allowedTypes.contains(ct) else { continue }
            let tags = (v.optArr("sub_title_list") ?? []).prefix(4).map { cleanTitle($0.optString("content")) }.filter { !$0.isEmpty }
            let rawCat = v.opt("category_schema")
            let catNames = DramaTagger.parseCategoryNames(rawCat)
            let displayTags = DramaTagger.pickDisplayTags(catNames)
            let parsedGender = DramaTagger.parseGender(rawCat)
            let officialRating = DramaTagger.parseOfficialRating(v)
            let platformScore = DramaTagger.parsePlatformScore(v)
            ratingCache.put(sid, rating: officialRating, platformScore: platformScore, gender: parsedGender)
            let cached = ratingCache.get(sid)
            let createSec = max(0, v.optLong("create_time"))
            let isNew = DramaTagger.parseNewTag(v) || (createSec > 0 && (nowSec - createSec) >= 0 && (nowSec - createSec) <= 7 * 86400)
            let ep1VidCand = v.optString("vid").trimmingCharacters(in: .whitespaces)
            let ep1Vid = ep1VidCand.range(of: "^\\d{6,30}$", options: .regularExpression) != nil ? ep1VidCand : ""
            var mergedTags = catNames
            for t in tags where !mergedTags.contains(t) { mergedTags.append(t) }
            summaries.append(DramaSummary(
                seriesId: sid, title: title, cover: compatibleCover(v.optString("cover")),
                episodeCount: v.optInt("episode_cnt"),
                description: cleanTitle(v.optString("video_desc").ifEmpty { v.optString("series_intro") }),
                tags: mergedTags, rank: ranking != nil ? ((page - 1) * 20 + idx + 1) : nil,
                initialVid: ep1Vid, categoryNames: catNames, displayTags: displayTags,
                gender: parsedGender >= 0 ? parsedGender : (cached?.gender ?? -1),
                createTimeSec: createSec, isNewTag: isNew,
                officialRating: officialRating ?? cached?.rating, platformScore: platformScore ?? cached?.platformScore
            ))
        }
        lock.lock()
        var cmap = catalogCursors[scopeKey] ?? [1: CursorState(offset: 0, sessionId: "")]
        if hasMore && nextOffset > cursor.offset && !nextSid.isEmpty {
            cmap[page + 1] = CursorState(offset: nextOffset, sessionId: nextSid)
        } else {
            cmap.removeValue(forKey: page + 1)
        }
        let canContinue = hasMore && page < 50 && cmap[page + 1] != nil
        catalogCursors[scopeKey] = cmap
        lock.unlock()
        ratingCache.saveIfDirty()
        return CatalogPageResult(items: summaries, genres: genres, page: page, hasMore: canContinue, filterGroups: filterGroups)
    }

    private func fetchWebCatalog(category: CatalogCategory, genre: String, page: Int) async throws -> CatalogPageResult {
        let base = genre.isEmpty ? "\(Self.site)/category/\(category.key)" : "\(Self.site)/category/\(category.key)/\(genre)"
        let url = page > 1 ? "\(base)?page=\(page)" : base
        let resp = try await httpClient.execute(url: url, headers: ["User-Agent": Self.webUA, "Referer": "\(Self.site)/"], timeoutSec: 10)
        guard resp.isSuccessful else { throw PiguoError.message("HTTP \(resp.statusCode)") }
        let router = try extractRouterData(resp.text)
        guard let loader = router.optObj("loaderData")?.dict else { throw PiguoError.message("网站目录数据缺失") }
        var pageData: JSONVal?
        for (_, v) in loader {
            if let d = v as? [String: Any] {
                let jv = JSONVal(d)
                if jv.optObj("categoryRoute")?.optString("contentType") == category.key { pageData = jv; break }
            }
        }
        guard let pd = pageData else { throw PiguoError.message("网站目录解析失败") }
        var seen = Set<String>()
        var items: [DramaSummary] = []
        for item in pd.optArr("recommendList") ?? [] {
            let sid = item.optString("series_id")
            let title = cleanTitle(item.optString("series_name"))
            guard sid.range(of: "^\\d{6,}$", options: .regularExpression) != nil, !title.isEmpty, seen.insert(sid).inserted else { continue }
            let tags = (item.optArr("tags") ?? []).prefix(4).map { cleanTitle($0.stringValue()) }.filter { !$0.isEmpty }
            items.append(DramaSummary(seriesId: sid, title: title, cover: compatibleCover(item.optString("series_cover")), episodeCount: item.optInt("episode_cnt"), tags: tags, episodeLabel: cleanTitle(item.optString("episode_right_text"))))
        }
        let totalPages = pd.optObj("pagination")?.optInt("totalPages", 1) ?? 1
        return CatalogPageResult(items: items, genres: [], page: page, hasMore: page < totalPages)
    }

    // MARK: - Search

    public func parseSeriesIdFromInput(_ rawInput: String) -> String? {
        let trimmed = rawInput.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.range(of: "^\\d{6,30}$", options: .regularExpression) != nil { return trimmed }
        guard let range = trimmed.range(of: "https?://[^\\s]+", options: .regularExpression) else { return nil }
        let punct = CharacterSet(charactersIn: ",.;!?)]}，。！？；、》」”'\"")
        let urlStr = String(trimmed[range]).trimmingCharacters(in: punct)
        guard let comps = URLComponents(string: urlStr), let host = comps.host?.lowercased(),
              host == "hongguoduanju.com" || host.hasSuffix(".hongguoduanju.com") else { return nil }
        for key in ["series_id", "book_id"] {
            if let v = comps.queryItems?.first(where: { $0.name == key })?.value,
               v.range(of: "^\\d{6,30}$", options: .regularExpression) != nil { return v }
        }
        if let nsRange = try? NSRegularExpression(pattern: "^/(?:player|book|series)/(\\d{6,30})")
            .firstMatch(in: comps.path, range: NSRange(location: 0, length: (comps.path as NSString).length)),
           nsRange.numberOfRanges > 1 {
            return (comps.path as NSString).substring(with: nsRange.range(at: 1))
        }
        return nil
    }

    public func searchDramas(keyword: String, page: Int = 1, cursor: SearchCursor? = nil) async throws -> SearchPageResult {
        let cleanKw = String(cleanTitle(keyword).prefix(80))
        guard !cleanKw.isEmpty else { throw PiguoError.message("请输入搜索关键词") }
        do {
            let identity = try await activeIdentity()
            let cookie = currentCookieHeader()
            let signed = try LegacySigner.signedSearchRequest(
                keyword: cleanKw, page: page, searchId: cursor?.searchId, passback: cursor?.passback,
                nextOffset: cursor?.nextOffset, identity: identity, cookieHeader: cookie, isLoggedIn: cookie != nil
            )
            let payload = try await executeSignedJson(signed, method: "GET", timeoutSec: 8, preserveLargeFields: ["series_id", "vid"])
            guard payload.optInt("code", 0) == 0 else { throw PiguoError.message("App 搜索错误") }
            let tabs = payload.optArr("search_tabs") ?? payload.optObj("data")?.optArr("search_tabs") ?? []
            guard let tab = tabs.first(where: { $0.optInt("tab_type", -1) == 11 }) else { throw PiguoError.message("未找到短剧搜索结果") }
            return parseAppSearchTab(tab, page: page)
        } catch {
            return try await searchWebsite(keyword: cleanKw, page: page)
        }
    }

    private func parseSearchVideoItem(_ video: JSONVal, fallbackTitle: String = "", fallbackDesc: String = "") -> DramaSummary? {
        let sid = video.optString("series_id").trimmingCharacters(in: .whitespaces)
        guard sid.range(of: "^\\d{6,30}$", options: .regularExpression) != nil, !video.optBool("disable_play") else { return nil }
        let epCnt = video.optInt("episode_cnt", video.optInt("episode_count"))
        guard epCnt > 0 else { return nil }
        let title = cleanTitle(video.optString("title").ifBlank { video.optString("series_name").ifBlank { fallbackTitle } })
        guard !title.isEmpty else { return nil }
        let det = video.optObj("video_detail")
        return DramaSummary(
            seriesId: sid, title: title,
            cover: compatibleCover(video.optString("cover").ifBlank { video.optString("series_cover") }),
            episodeCount: epCnt,
            description: cleanTitle(video.optString("series_intro").ifBlank { video.optString("video_desc").ifBlank { fallbackDesc } }),
            followedCount: video.optLong("followed_cnt") > 0 ? video.optLong("followed_cnt") : (det?.optLong("followed_cnt") ?? 0),
            seriesPlayCount: video.optLong("play_cnt") > 0 ? video.optLong("play_cnt") : (det?.optLong("series_play_cnt") ?? 0)
        )
    }

    func parseAppSearchTab(_ tab: JSONVal, page: Int) -> SearchPageResult {
        var seen = Set<String>()
        var items: [DramaSummary] = []
        var offSeries = Set<String>()
        var offOther = Set<String>()
        for cell in tab.optArr("data") ?? [] {
            let hl = cell.optObj("search_high_light")?.optObj("title")?.optString("text") ?? ""
            let fbTitle = hl.isEmpty ? cell.optString("cell_name") : hl
            let fbDesc = cell.optString("series_intro")
            for (j, cand) in (cell.optArr("video_data") ?? []).enumerated() {
                if let p = parseSearchVideoItem(cand, fallbackTitle: j == 0 ? fbTitle : "", fallbackDesc: j == 0 ? fbDesc : ""),
                   seen.insert(p.seriesId).inserted {
                    items.append(p)
                }
            }
            let lynxRaw = cell.optString("lynx_data")
            if !lynxRaw.isEmpty, let lynx = JSONVal.parsePreservingLargeInts(lynxRaw, fieldNames: ["series_id", "vid"]) {
                let lName = lynx.optString("cell_name", cell.optString("cell_name"))
                let lUrl = lynx.optString("cell_url", cell.optString("cell_url"))
                let isSeries = lName.contains("系列") || lUrl.contains("same_ip_same_series")
                let isOther = lName.contains("其他版本") || lUrl.contains("same_ip_diff_series")
                for sub in lynx.optArr("cell_data") ?? [] {
                    for cand in sub.optArr("video_data") ?? [] {
                        guard let p = parseSearchVideoItem(cand) else { continue }
                        if isSeries { offSeries.insert(p.seriesId) }
                        else if isOther { offOther.insert(p.seriesId) }
                        if seen.insert(p.seriesId).inserted { items.append(p) }
                    }
                }
            }
        }
        let cursor = SearchCursor(
            searchId: tab.optString("search_id"),
            passback: tab.optString("passback"),
            nextOffset: tab.has("next_offset") ? tab.optInt("next_offset") : nil
        )
        return SearchPageResult(items: items, page: page, hasMore: tab.optBool("has_more") && page < 50, cursor: cursor, officialSeriesIds: offSeries, officialOtherVersionIds: offOther)
    }

    private func searchWebsite(keyword: String, page: Int) async throws -> SearchPageResult {
        let enc = ByteHelpers.encodeUrlComponent(keyword)
        let url = "\(Self.site)/api/search/result?query=\(enc)&page=\(page)"
        let resp = try await httpClient.execute(url: url, headers: ["User-Agent": Self.webUA, "Referer": "\(Self.site)/"], timeoutSec: 10)
        guard resp.isSuccessful, let json = JSONVal.parsePreservingLargeInts(resp.text, fieldNames: ["series_id"]) else {
            throw PiguoError.message("搜索服务暂不可用")
        }
        var seen = Set<String>()
        var items: [DramaSummary] = []
        for item in json.optArr("searchList") ?? [] {
            let vd = (item.optObj("video_data")?.count ?? 0) > 0 ? item.optObj("video_data")! : item
            if vd.optBool("disable_play") { continue }
            let hasEp = vd.has("episode_cnt") || vd.has("episode_count")
            let epCnt = vd.optInt("episode_cnt", vd.optInt("episode_count"))
            if hasEp && epCnt <= 0 { continue }
            let sid = vd.optString("series_id").ifEmpty { item.optString("series_id") }.trimmingCharacters(in: .whitespaces)
            let title = cleanTitle(vd.optString("series_name").ifEmpty { vd.optString("series_title").ifEmpty { item.optString("name") } })
            guard sid.range(of: "^\\d{6,}$", options: .regularExpression) != nil, !title.isEmpty, seen.insert(sid).inserted else { continue }
            items.append(DramaSummary(
                seriesId: sid, title: title,
                cover: compatibleCover(vd.optString("series_cover").ifEmpty { vd.optString("cover") }),
                episodeCount: max(0, epCnt), description: cleanTitle(vd.optString("series_intro"))
            ))
        }
        return SearchPageResult(items: items, page: page, hasMore: items.count >= 8 && page < 10)
    }

    // MARK: - Detail & Related

    public func peekSeriesDetail(_ seriesId: String) -> DramaDetail? {
        lock.lock(); defer { lock.unlock() }
        guard let c = detailCache[seriesId], c.0 > ByteHelpers.nowMs() else { return nil }
        return c.1
    }

    public func warmDetailCache(_ detail: DramaDetail) {
        guard !detail.seriesId.isEmpty && !detail.episodes.isEmpty else { return }
        lock.lock()
        detailCache[detail.seriesId] = (ByteHelpers.nowMs() + 300_000, detail)
        if detailCache.count > 80 {
            let oldest = detailCache.sorted { $0.value.0 < $1.value.0 }.prefix(detailCache.count - 80)
            for (k, _) in oldest { detailCache.removeValue(forKey: k) }
        }
        lock.unlock()
    }

    public func fetchRelatedDramas(current: DramaSummary) async throws -> RelatedDramaBundle {
        let keyword = SeriesSeasonMatcher.extractSearchKeyword(current.title)
        guard !keyword.isEmpty && SeriesSeasonMatcher.normalizeForMatch(keyword).count >= 2 else {
            return RelatedDramaBundle(keyword: current.title, seasons: [], related: [])
        }
        async let appRes = try? searchDramas(keyword: keyword, page: 1)
        async let webRes = try? searchWebsite(keyword: keyword, page: 1)
        let appP1 = await appRes
        let webP1 = await webRes
        var merged = (appP1?.items ?? []) + (webP1?.items ?? [])
        let offS = appP1?.officialSeriesIds ?? []
        let offO = appP1?.officialOtherVersionIds ?? []
        var classified = SeriesSeasonMatcher.classifyRelatedDramas(current: current, searchCandidates: merged, officialSeriesIds: offS, officialOtherVersionIds: offO)
        if classified.0.count < 2, let shortPfx = SeriesSeasonMatcher.extractShortPrefixKeyword(keyword),
           let extra = try? await searchWebsite(keyword: shortPfx, page: 1), !extra.items.isEmpty {
            merged += extra.items
            classified = SeriesSeasonMatcher.classifyRelatedDramas(current: current, searchCandidates: merged, officialSeriesIds: offS, officialOtherVersionIds: offO)
        }
        return RelatedDramaBundle(keyword: keyword, seasons: classified.0, related: classified.1, nextPage: 2, hasMore: (appP1?.hasMore ?? false) || (webP1?.hasMore ?? false), cursor: appP1?.cursor, officialSeriesIds: offS, officialOtherVersionIds: offO)
    }

    public func fetchSeriesDetail(seriesId: String, forceRefresh: Bool = false, anonymous: Bool = false) async throws -> DramaDetail {
        guard seriesId.range(of: "^\\d{6,30}$", options: .regularExpression) != nil else {
            throw PiguoError.message("无效剧集编号")
        }
        if !forceRefresh, let cached = peekSeriesDetail(seriesId) { return cached }
        let detail: DramaDetail
        if let app = try? await fetchSeriesDetailFromApp(seriesId: seriesId, anonymous: anonymous) {
            detail = app
        } else {
            detail = try await fetchSeriesDetailFromWeb(seriesId: seriesId)
        }
        warmDetailCache(detail)
        return detail
    }

    private func fetchSeriesDetailFromWeb(seriesId: String) async throws -> DramaDetail {
        let headers = ["User-Agent": Self.webUA, "Referer": "\(Self.site)/"]
        if let resp = try? await httpClient.execute(url: "\(Self.site)/player/\(seriesId)", headers: headers, timeoutSec: 5),
           resp.isSuccessful, let d = try? parseWebSeriesDetail(resp.text, seriesId: seriesId) {
            return d
        }
        let resp2 = try await httpClient.execute(url: "\(Self.site)/detail?series_id=\(seriesId)", headers: headers, timeoutSec: 5)
        guard resp2.isSuccessful else { throw PiguoError.message("剧集详情加载失败") }
        return try parseWebSeriesDetail(resp2.text, seriesId: seriesId)
    }

    private func parseWebSeriesDetail(_ html: String, seriesId: String) throws -> DramaDetail {
        guard let loader = try extractRouterData(html).optObj("loaderData") else { throw PiguoError.message("剧集详情数据缺失") }
        guard let data = loader.optObj("player_(series_id)/(vid)/page") ?? loader.optObj("player_(series_id)/page") ?? loader.optObj("detail_page") else {
            throw PiguoError.message("未能解析剧集信息")
        }
        if data.has("isSuccess") && !data.optBool("isSuccess", true) { throw PiguoError.message("官网剧集暂不可用") }
        guard let det = data.optObj("seriesDetail"), let vids = det.optArr("vid_list") else { throw PiguoError.message("剧集详情为空") }
        var eps: [EpisodeItem] = []
        for (i, v) in vids.enumerated() {
            let vid = v.stringValue().trimmingCharacters(in: .whitespaces)
            if vid.range(of: "^\\d{1,30}$", options: .regularExpression) != nil {
                eps.append(EpisodeItem(vid: vid, index: i + 1, title: "第\(i + 1)集"))
            }
        }
        if eps.isEmpty {
            let lim = det.optInt("accessible_episode_cnt")
            let count = lim > 0 ? min(vids.count, lim) : vids.count
            for i in 0..<count {
                let vid = vids[i].stringValue().trimmingCharacters(in: .whitespaces)
                if vid.range(of: "^v1_[A-Za-z0-9_-]{10,64}$", options: .regularExpression) != nil {
                    eps.append(EpisodeItem(vid: vid, index: i + 1, title: "第\(i + 1)集"))
                }
            }
        }
        guard !eps.isEmpty else { throw PiguoError.message("暂无可播分集") }
        return DramaDetail(
            seriesId: seriesId,
            title: cleanTitle(det.optString("series_name")).ifEmpty { "未命名短剧" },
            cover: compatibleCover(det.optString("series_cover")),
            description: cleanTitle(det.optString("series_intro")),
            episodeLabel: cleanTitle(det.optString("episode_right_text")),
            episodes: eps
        )
    }

    private func buildDramaDetailFromVideoData(_ vd: JSONVal, seriesId: String) -> DramaDetail? {
        let actualSid = vd.optString("series_id").trimmingCharacters(in: .whitespaces)
        if !actualSid.isEmpty && actualSid != seriesId { return nil }
        guard let vl = vd.optArr("video_list"), !vl.isEmpty else { return nil }
        var rawEps: [(Int, Bool, EpisodeItem)] = []
        for (i, item) in vl.enumerated() {
            let vid = item.optString("vid").trimmingCharacters(in: .whitespaces)
            guard vid.range(of: "^\\d{1,30}$", options: .regularExpression) != nil else { continue }
            let idx = max(1, item.optInt("vid_index", i + 1))
            rawEps.append((idx, item.optBool("is_newly_update"), EpisodeItem(vid: vid, index: idx, title: "第\(idx)集", diggCount: max(0, item.optLong("digged_count")), commentCount: max(0, item.optLong("comment_count")))))
        }
        guard !rawEps.isEmpty else { return nil }
        let sortedRows = rawEps.sorted { $0.0 < $1.0 }
        let sortedEps = sortedRows.enumerated().map { idx, row in
            EpisodeItem(vid: row.2.vid, index: idx + 1, title: "第\(idx + 1)集", diggCount: row.2.diggCount, commentCount: row.2.commentCount)
        }
        let followed = max(0, vd.optLong("followed_cnt"))
        let play = max(0, vd.optLong("series_play_cnt"))
        let epLabel = cleanTitle(vd.optString("episode_right_text")).ifEmpty { "全\(sortedEps.count)集" }
        let isDone = parseCompletedStatus(epLabel)
        let createSec = max(0, vd.optLong("create_time"))
        let rawCat = vd.opt("category_schema")
        let catNames = DramaTagger.parseCategoryNames(rawCat)
        let displayTags = DramaTagger.pickDisplayTags(catNames)
        let parsedGender = DramaTagger.parseGender(rawCat)
        let gender = parsedGender >= 0 ? parsedGender : (ratingCache.get(seriesId)?.gender ?? -1)
        let quality = buildQuality(seriesId: seriesId, diggs: sortedEps.map(\.diggCount), comments: sortedEps.map(\.commentCount), followed: followed, play: play, createTimeSec: createSec, isCompleted: isDone, newlyCount: sortedRows.filter(\.1).count)
        return DramaDetail(seriesId: seriesId, title: cleanTitle(vd.optString("series_title")).ifEmpty { "未命名短剧" }, cover: compatibleCover(vd.optString("series_cover").ifEmpty { vd.optString("cover_url") }), description: cleanTitle(vd.optString("series_intro")), episodeLabel: epLabel, episodes: sortedEps, followedCount: followed, seriesPlayCount: play, quality: quality, categoryNames: catNames, displayTags: displayTags, gender: gender, createTimeSec: createSec, isCompleted: isDone)
    }

    private func fetchSeriesDetailFromApp(seriesId: String, anonymous: Bool) async throws -> DramaDetail {
        var identity = anonymous ? try await registrar.getOrRegister(forceFresh: false, bypassCooldown: true) : try await activeIdentity()
        var activeCookie = anonymous ? nil : currentCookieHeader()
        let body = JSONVal.encodeDict([
            "series_id": seriesId,
            "biz_param": [
                "caller_scene": "single_col", "detail_page_version": 0, "from_video_id": "",
                "need_all_video_definition": false, "need_mp4_align": false, "source": 4, "video_id_type": 1
            ]
        ])
        var lastErr: Error?
        var refreshed = false
        for host in ["api5-normal-sinfonlineb.fqnovel.com", "api5-normal-sinfonlinea.fqnovel.com", "api5-normal-sinfonlinec.fqnovel.com"] {
            do {
                let signed = LegacySigner.buildPlayerVideoDetailRequest(payloadJson: body, identity: identity, hostOverride: host, cookieHeader: activeCookie)
                let res = try await executeSignedJson(signed, method: "POST", timeoutSec: 10, preserveLargeFields: ["series_id", "vid"])
                let biz = res.optInt("code", -1)
                if biz == 110001 && !refreshed {
                    refreshed = true; activeCookie = nil
                    if let f = try? await registrar.registerTemporary() { identity = f }
                    continue
                }
                if biz == 0, let vd = res.optObj("data")?.optObj("video_data"), let d = buildDramaDetailFromVideoData(vd, seriesId: seriesId) {
                    return d
                }
            } catch {
                lastErr = error
                if error is EmptyResponseError && !refreshed {
                    refreshed = true; activeCookie = nil
                    if let f = try? await registrar.registerTemporary() { identity = f }
                }
            }
        }
        for host in ["api5-normal-sinfonlineb.fqnovel.com", "api5-normal-sinfonlinea.fqnovel.com"] {
            if let signed = try? LegacySigner.signedMetadataRequest(apiPath: LegacySigner.multiVideoDetailPath, values: [("series_id", seriesId), ("req_type", "0")], host: host, cookieHeader: activeCookie, identity: identity),
               let res = try? await executeSignedJson(signed, method: "GET", timeoutSec: 9, preserveLargeFields: ["series_id", "vid"]),
               res.optInt("code", -1) == 0, let data = res.optObj("data"),
               let vd = data.optObj(seriesId)?.optObj("video_data") ?? data.optObj("video_data"),
               let d = buildDramaDetailFromVideoData(vd, seriesId: seriesId) {
                return d
            }
        }
        if let signed = try? LegacySigner.signedMetadataRequest(apiPath: LegacySigner.directoryAllItemsPath, values: [("book_id", seriesId), ("need_version", "1")], host: "api5-normal-sinfonlineb.fqnovel.com", cookieHeader: activeCookie, identity: identity),
           let res = try? await executeSignedJson(signed, method: "GET", timeoutSec: 8, preserveLargeFields: ["item_id", "book_id"]),
           res.optInt("code", -1) == 0, let data = res.optObj("data"),
           let list = data.optArr("item_data_list"), !list.isEmpty {
            var eps: [EpisodeItem] = []
            var seen = Set<String>()
            for row in list {
                let vid = row.optString("item_id").trimmingCharacters(in: .whitespaces)
                guard vid.range(of: "^\\d{1,30}$", options: .regularExpression) != nil, seen.insert(vid).inserted else { continue }
                let idx = eps.count + 1
                eps.append(EpisodeItem(vid: vid, index: idx, title: cleanTitle(row.optString("title")).ifEmpty { "第\(idx)集" }))
            }
            if !eps.isEmpty {
                let bi = data.optObj("book_info")
                return DramaDetail(seriesId: seriesId, title: cleanTitle(bi?.optString("book_name")).ifEmpty { "未命名短剧" }, cover: compatibleCover(bi?.optString("thumb_url")), description: cleanTitle(bi?.optString("abstract")), episodeLabel: cleanTitle(bi?.optString("sub_info")).ifEmpty { "全\(eps.count)集" }, episodes: eps)
            }
        }
        throw lastErr ?? PiguoError.message("剧集分集列表加载失败")
    }

    // MARK: - Playback URL Resolution

    public func fetchEpisodePlayInfo(
        vid: String,
        preferredQuality: QualityPreference = .auto,
        seriesId: String? = nil,
        bypassCooldown: Bool = false
    ) async throws -> EpisodePlayResult {
        let isNumeric = vid.range(of: "^\\d{1,30}$", options: .regularExpression) != nil
        let isWebToken = vid.range(of: "^v1_[A-Za-z0-9_-]{10,64}$", options: .regularExpression) != nil
        guard isNumeric || isWebToken else { throw PiguoError.message("分集编号无效") }

        lock.lock()
        let pref = prefetchedVariantsCache[vid].flatMap { ByteHelpers.nowMs() - $0.0 < 600_000 ? $0.1 : nil }
        lock.unlock()
        if !bypassCooldown, let p = pref, !p.isEmpty {
            return EpisodePlayResult(vid: vid, variants: rankPlayVariants(p, preferredQuality: preferredQuality))
        }
        if isWebToken {
            guard let webVar = await fetchPlayUrlFromWeb(vid: vid, seriesId: seriesId) else {
                throw PiguoError.message("该公开剧集片源暂不可用，请重试")
            }
            return EpisodePlayResult(vid: vid, variants: [webVar])
        }

        func buildPlayPayload(deviceLevel: Int, drScene: String) -> String {
            JSONVal.encodeDict([
                "biz_param": [
                    "detail_page_version": 0, "device_level": deviceLevel, "disable_digg_stat": false,
                    "disable_video_relate_book": false, "need_all_video_definition": true, "need_mp4_align": false,
                    "use_os_player": false, "use_server_dns": false, "video_platform": 1024
                ],
                "mixed_video_id_map": ["1004": [vid]],
                "dr_scene": drScene
            ])
        }
        let singlePayload = JSONVal.encodeDict([
            "biz_param": [
                "detail_page_version": 0, "device_level": 3, "disable_digg_stat": false, "from_video_id": "",
                "need_all_video_definition": true, "need_mp4_align": false, "source": 9,
                "use_os_player": false, "use_server_dns": false, "video_platform": 3
            ],
            "content_type": 1004, "video_id": vid
        ])
        let preloadPayload = buildPlayPayload(deviceLevel: 2, drScene: "preload")
        let playerPayload = buildPlayPayload(deviceLevel: 1, drScene: "player")

        var identity = try await registrar.getOrRegister(forceFresh: false, bypassCooldown: bypassCooldown)
        var lastErr: Error?
        var v5Unusable = false
        var refreshed = false

        func runTier(hosts: [String], method: String, allowRefresh: Bool = false, build: (String, DeviceIdentity) throws -> MetadataSignedRequest) async -> EpisodePlayResult? {
            for host in hosts {
                let startMs = ByteHelpers.nowMs()
                do {
                    let signed = try build(host, identity)
                    let resp = try await executeSignedJson(signed, method: method, timeoutSec: 6)
                    let res = try await resolvePlayResponse(resp, vid: vid, preferredQuality: preferredQuality)
                    hostSelector.recordSuccess(host, latencyMs: ByteHelpers.nowMs() - startMs)
                    return res
                } catch {
                    if !(error is ByteVc2OnlyError) && !(error is IncompleteEncryptionError) {
                        hostSelector.recordFailure(host)
                    }
                    if !(error is EmptyResponseError) || lastErr == nil { lastErr = error }
                    if !(error is EmptyResponseError) && (error as NSError).domain != NSURLErrorDomain && !error.localizedDescription.contains("(110001)") {
                        v5Unusable = true
                    }
                    if allowRefresh && !refreshed && (error is EmptyResponseError || error.localizedDescription.contains("(110001)") || error.localizedDescription.contains("接口暂未提供")) {
                        refreshed = true
                        if let fresh = try? await registrar.registerTemporary() { identity = fresh }
                    }
                }
            }
            return nil
        }

        // Tier 1: V5 GET video_tab/multi_video_model/v1/
        if let res = await runTier(hosts: hostSelector.orderedHosts(LegacySigner.videoTabHosts, limit: 4), method: "GET", allowRefresh: true, build: { host, id in
            try LegacySigner.buildV5VideoTabRequest(vid: vid, identity: id, hostOverride: host)
        }) { return res }

        // Tier 1b: Legacy player-signed GET video_tab
        if !v5Unusable, let res = await runTier(hosts: hostSelector.orderedHosts(LegacySigner.videoTabHosts, limit: 2), method: "GET", build: { host, id in
            LegacySigner.buildPlayerVideoTabRequest(vid: vid, identity: id, hostOverride: host)
        }) { return res }

        // Tier 2: V5 POST video_model/v1/
        if !v5Unusable, let res = await runTier(hosts: hostSelector.orderedHosts(LegacySigner.preloadPlaybackHosts, limit: 2), method: "POST", build: { host, id in
            try LegacySigner.buildV5PlaybackRequest(payloadJson: singlePayload, identity: id, hostOverride: host, apiPath: LegacySigner.videoModelPath, currentAppProfile: true)
        }) { return res }

        // Tier 3: V5 POST preload/v1
        if !v5Unusable, let res = await runTier(hosts: hostSelector.orderedHosts(LegacySigner.preloadPlaybackHosts, limit: 2), method: "POST", build: { host, id in
            try LegacySigner.buildV5PlaybackRequest(payloadJson: preloadPayload, identity: id, hostOverride: host, apiPath: LegacySigner.preloadPlaybackPath, currentAppProfile: true)
        }) { return res }

        // Tier 4: V5 GET video_model/v1/
        if !v5Unusable, let res = await runTier(hosts: hostSelector.orderedHosts(LegacySigner.preloadPlaybackHosts, limit: 2), method: "GET", build: { host, id in
            try LegacySigner.buildV5SingleVideoModelGetRequest(vid: vid, identity: id, hostOverride: host)
        }) { return res }

        // Tier 4b: Single-tab fallback
        if lastErr is EmptyResponseError {
            do {
                let signed = LegacySigner.buildPlayerSingleTabRequest(vid: vid, identity: identity)
                let resp = try await executeSignedJson(signed, method: "GET", timeoutSec: 6, preserveLargeFields: ["vid", "episode_id", "video_id"])
                return try await resolveSingleEpisodeResponse(resp, vid: vid, preferredQuality: preferredQuality)
            } catch {
                lastErr = error
            }
        }

        // Tier 5: Web Direct MP4
        if let webVar = await fetchPlayUrlFromWeb(vid: vid, seriesId: seriesId) {
            return EpisodePlayResult(vid: vid, variants: [webVar])
        }

        // Tier 6: Legacy multi_video_model/v1/
        if !v5Unusable, let res = await runTier(hosts: hostSelector.orderedHosts(LegacySigner.playbackHosts, limit: 2), method: "POST", build: { host, id in
            LegacySigner.buildLegacyPlaybackRequest(payloadJson: playerPayload, identity: id, hostOverride: host)
        }) { return res }

        if let p = pref, !p.isEmpty {
            return EpisodePlayResult(vid: vid, variants: rankPlayVariants(p, preferredQuality: preferredQuality))
        }
        throw lastErr ?? PiguoError.message("本集暂无可用片源")
    }

    private func resolveSingleEpisodeResponse(_ resp: JSONVal, vid: String, preferredQuality: QualityPreference) async throws -> EpisodePlayResult {
        let dataObj = resp.optObj("data")
        let modelRaw = dataObj?.opt("video_model")
        let model: JSONVal
        if let d = modelRaw as? [String: Any] { model = JSONVal(d) }
        else if let s = modelRaw as? String {
            let trimmed = s.trimmingCharacters(in: .whitespacesAndNewlines)
            let jsonText: String
            if trimmed.hasPrefix("{") { jsonText = trimmed }
            else if let decoded = ByteHelpers.base64Decode(trimmed), let str = String(bytes: decoded, encoding: .utf8) { jsonText = str }
            else { throw PiguoError.message("单集播放信息无效") }
            guard let parsed = JSONVal.parsePreservingLargeInts(jsonText, fieldNames: ["vid", "episode_id", "video_id"]) else {
                throw PiguoError.message("单集播放信息解析失败")
            }
            model = parsed
        } else {
            throw PiguoError.message("单集播放信息无效")
        }
        for row in [resp, dataObj, model].compactMap({ $0 }) {
            let biz = row.optInt("Code", row.optInt("code", 0))
            if biz != 0 { throw PiguoError.message("接口暂未提供本集播放信息 (\(biz))") }
            for flag in ["can_play", "has_permission"] where row.has(flag) {
                let s = row.optString(flag).lowercased()
                if s == "false" || s == "0" { throw PiguoError.message("接口暂未提供本集播放信息") }
            }
        }
        if !extractVideoListItems(model.opt("video_list")).isEmpty {
            do { return try parseModel(model, vid: vid, preferredQuality: preferredQuality, inline: true, requireEncryptionMetadata: true) }
            catch let e as IncompleteEncryptionError { return try await fetchFallbackPlayModel(model, vid: vid, preferredQuality: preferredQuality, cause: e) }
            catch let e as ByteVc2OnlyError { return try await fetchFallbackPlayModel(model, vid: vid, preferredQuality: preferredQuality, cause: e) }
        }
        return try await fetchFallbackPlayModel(model, vid: vid, preferredQuality: preferredQuality, cause: nil)
    }

    private func resolvePlayResponse(_ resp: JSONVal, vid: String, preferredQuality: QualityPreference) async throws -> EpisodePlayResult {
        let biz = resp.optInt("Code", resp.optInt("code", 0))
        if biz != 0 { throw PiguoError.message("接口暂未提供本集播放信息 (\(biz))") }
        guard let dataObj = resp.optObj("data") else { throw PiguoError.message("播放响应缺少 data") }
        let modelRaw: Any?
        if let direct = dataObj.opt("video_model") {
            modelRaw = direct
        } else {
            let entries = dataObj.optObj("1004") ?? dataObj.optObj("video_model_data") ?? dataObj
            guard let entry = entries.optObj(vid) else { throw PiguoError.message("未返回所选分集信息") }
            modelRaw = entry.opt("video_model")
        }
        let model: JSONVal
        if let d = modelRaw as? [String: Any] { model = JSONVal(d) }
        else if let s = modelRaw as? String, let parsed = JSONVal.parse(s) { model = parsed }
        else { throw PiguoError.message("分集 video_model 格式异常") }

        if !extractVideoListItems(model.opt("video_list")).isEmpty {
            do { return try parseModel(model, vid: vid, preferredQuality: preferredQuality, inline: true, requireEncryptionMetadata: true) }
            catch let e as IncompleteEncryptionError { return try await fetchFallbackPlayModel(model, vid: vid, preferredQuality: preferredQuality, cause: e) }
            catch let e as ByteVc2OnlyError { return try await fetchFallbackPlayModel(model, vid: vid, preferredQuality: preferredQuality, cause: e) }
        }
        return try await fetchFallbackPlayModel(model, vid: vid, preferredQuality: preferredQuality, cause: nil)
    }

    private func fetchFallbackPlayModel(_ model: JSONVal, vid: String, preferredQuality: QualityPreference, cause: Error?) async throws -> EpisodePlayResult {
        guard let rawFb = parseFallbackApi(model.opt("fallback_api")) else {
            throw cause ?? PiguoError.message("未返回本集片源地址")
        }
        let checked = try checkDomain(rawFb, allowedDomains: Self.vodFallbackDomains)
        func withQuery(_ base: String, _ params: [(String, String)]) -> String {
            guard var comps = URLComponents(string: base) else { return base }
            var items = comps.queryItems ?? []
            for (k, v) in params {
                items.removeAll { $0.name == k }
                items.append(URLQueryItem(name: k, value: v))
            }
            comps.queryItems = items
            return comps.url?.absoluteString ?? base
        }
        var cands = [
            withQuery(checked, [("codec_type", "1")]),
            withQuery(checked, [("codec_type", "3")]),
            withQuery(checked, [("codec_type", "0"), ("force_codec", "h264")]),
            checked
        ]
        var seen = Set<String>()
        cands = cands.filter { seen.insert($0).inserted }

        var lastErr = cause
        for url in cands {
            do {
                let resp = try await httpClient.execute(url: url, headers: ["Accept": "application/json", "User-Agent": LegacySigner.videoUA], timeoutSec: 10)
                guard resp.isSuccessful, let outer = JSONVal.parse(resp.text), let info = outer.optObj("video_info")?.optObj("data") else { continue }
                return try parseModel(info, vid: vid, preferredQuality: preferredQuality, inline: false, requireEncryptionMetadata: false)
            } catch {
                lastErr = error
            }
        }
        throw lastErr ?? PiguoError.message("备用片源数据为空")
    }

    private func fetchPlayUrlFromWeb(vid: String, seriesId: String?) async -> PlayVariant? {
        let hasSid = seriesId?.range(of: "^\\d{1,30}$", options: .regularExpression) != nil
        let referer = hasSid ? "\(Self.site)/player/\(seriesId!)" : "\(Self.site)/"
        let fbBody = JSONVal.encodeDict(["item_id": vid, "force_refresh": false])
        if let resp = try? await httpClient.execute(
            url: "\(Self.site)/api/video/protected/fallback-play-info",
            method: "POST",
            headers: ["User-Agent": Self.webUA, "Referer": referer, "Origin": Self.site, "Accept": "application/json", "Content-Type": "application/json"],
            body: Array(fbBody.utf8),
            timeoutSec: 5
        ), resp.isSuccessful, let res = JSONVal.parse(resp.text) {
            let statusOk = res.optObj("base_resp")?.optInt("StatusCode", 0) ?? 0 == 0
            let exp = res.optLong("url_expire"), srv = res.optLong("server_time")
            let expired = exp > 0 && srv > 0 && exp <= srv
            let mainUrl = cleanUrl(res.optString("main_url"))
            if statusOk && !expired && !mainUrl.isEmpty, let checked = try? checkDomain(mainUrl, allowedDomains: Self.webMediaDomains) {
                return PlayVariant(url: checked, contentKeyHex: nil, codec: "h264", quality: "官网直链", width: 0, height: 0, userAgent: Self.webUA, referer: "\(Self.site)/")
            }
        }
        if vid.hasPrefix("v1_") {
            return PlayVariant(url: "\(Self.site)/video/public/\(vid)/360p.mp4", contentKeyHex: nil, codec: "h264", quality: "360p", width: 360, height: 640, userAgent: Self.webUA, referer: referer)
        }
        return nil
    }

    private func parseFallbackApi(_ value: Any?) -> String? {
        if let s = value as? String {
            let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
            if t.hasPrefix("{") { return JSONVal.parse(t)?.optString("fallback_api").nilIfEmpty }
            return t.nilIfEmpty
        }
        if let arr = value as? [Any], let first = arr.first as? String { return first.nilIfEmpty }
        if let d = value as? [String: Any] { return JSONVal(d).optString("fallback_api").nilIfEmpty }
        return nil
    }

    private func extractVideoListItems(_ raw: Any?) -> [JSONVal] {
        if let d = raw as? [String: Any] {
            return d.values.compactMap { ($0 as? [String: Any]).map { JSONVal($0) } }
        }
        if let arr = raw as? [Any] {
            return arr.compactMap { ($0 as? [String: Any]).map { JSONVal($0) } }
        }
        return []
    }

    private func parseModel(_ info: JSONVal, vid: String, preferredQuality: QualityPreference, inline: Bool, requireEncryptionMetadata: Bool) throws -> EpisodePlayResult {
        let rawItems = extractVideoListItems(info.opt("video_list"))
        guard !rawItems.isEmpty else { throw PiguoError.message("片源列表为空") }

        struct CandidateRow {
            let item: JSONVal; let codec: String; let codecRank: Int; let quality: String; let pixels: Int; let width: Int; let height: Int
        }
        var rows: [CandidateRow] = []
        var sawByteVc2 = false
        for item in rawItems {
            let hasUrl = !item.optString("main_url").isEmpty || !item.optString("backup_url").isEmpty || !(item.optArr("backup_url_list") ?? []).isEmpty
            if !hasUrl { continue }
            let meta = item.optObj("video_meta")
            let rawCodec = item.optString("codec_type").ifEmpty { meta?.optString("codec_type") ?? "" }.lowercased().trimmingCharacters(in: .whitespaces)
            if rawCodec == "bytevc2" { sawByteVc2 = true; continue }
            let rank = playVariantCodecRank(rawCodec)
            if rank >= 3 { continue }
            let w = item.optInt("vwidth", item.optInt("width", meta?.optInt("vwidth", meta?.optInt("width") ?? 0) ?? 0))
            let h = item.optInt("vheight", item.optInt("height", meta?.optInt("vheight", meta?.optInt("height") ?? 0) ?? 0))
            let quality = item.optString("quality_desc").ifEmpty { item.optString("definition") }.ifEmpty { meta?.optString("definition") ?? "" }.ifEmpty { h > 0 ? "\(min(w, h))p" : "" }
            let px: Int
            if w > 0 && h > 0 { px = min(w, h) }
            else if let r = quality.range(of: "\\d+", options: .regularExpression), let n = Int(quality[r]) { px = n }
            else { px = 0 }
            rows.append(CandidateRow(item: item, codec: rawCodec == "bytevc1" ? "hevc" : rawCodec, codecRank: rank, quality: quality, pixels: px, width: w, height: h))
        }
        if rows.isEmpty {
            if sawByteVc2 { throw ByteVc2OnlyError("本集仅提供 ByteVC2 编码片源，暂不支持播放") }
            throw PiguoError.message("本集暂未提供兼容的 H.264/HEVC 片源")
        }

        let seedB64 = info.optString("key_seed")
        let seedBytes = seedB64.isEmpty ? nil : ByteHelpers.base64Decode(seedB64)
        var variants: [PlayVariant] = []
        var seen = Set<String>()
        var incomplete = false

        for row in rows {
            let item = row.item
            let spade = item.optString("spade_a").ifEmpty { item.optObj("encrypt_info")?.optString("spade_a") ?? "" }
            let encFlag = item.optObj("encrypt_info")?.opt("encrypt") ?? item.opt("encrypt")
            let flagStr = encFlag.map { String(describing: $0).lowercased() }
            let explicitUnenc = (flagStr == "false" || flagStr == "0")
            if requireEncryptionMetadata && spade.isEmpty && !explicitUnenc {
                if encFlag == nil { incomplete = true }
                continue
            }
            let keyHex: String?
            if !spade.isEmpty {
                guard let keyBytes = try? SpadeDecryptor.deriveContentKey(spade) else { continue }
                keyHex = ByteHelpers.bytesToHex(keyBytes)
            } else {
                keyHex = nil
            }
            var cands: [String] = []
            if !item.optString("main_url").isEmpty { cands.append(item.optString("main_url")) }
            if !item.optString("backup_url").isEmpty { cands.append(item.optString("backup_url")) }
            for b in item.optArr("backup_url_list") ?? [] {
                let s = b.stringValue()
                if !s.isEmpty { cands.append(s) }
            }
            for rawUrl in cands {
                let decoded: String
                if let sb = seedBytes {
                    guard let d = try? SpadeDecryptor.decryptSpadeUrl(rawUrl, seed: sb) else { continue }
                    decoded = d
                } else {
                    decoded = cleanUrl(rawUrl)
                }
                guard let checked = try? checkDomain(decoded, allowedDomains: Self.mediaDomains) else { continue }
                let id = "\(checked):\(keyHex ?? "")"
                if seen.insert(id).inserted {
                    variants.append(PlayVariant(
                        url: checked, contentKeyHex: keyHex, codec: row.codec,
                        quality: row.quality.ifEmpty { row.pixels > 0 ? "\(row.pixels)p" : "自动" },
                        width: row.width, height: row.height,
                        userAgent: inline ? LegacySigner.playbackUA : LegacySigner.videoUA
                    ))
                }
            }
        }
        if variants.isEmpty {
            if incomplete { throw IncompleteEncryptionError("本集缺少解密元数据") }
            throw PiguoError.message("本集片源地址或密钥无法解析")
        }
        return EpisodePlayResult(vid: vid, variants: rankPlayVariants(variants, preferredQuality: preferredQuality))
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
