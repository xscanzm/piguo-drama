// SPDX-License-Identifier: GPL-3.0-only
import Combine
import Foundation

public final class AccountManager: ObservableObject {
    private static let webBase = "https://hongguoduanju.com"
    private static let webUA =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36"
    private static let desktopUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private static let qrQuery =
        "next=https%3A%2F%2Fhongguoduanju.com%2F&aid=513755&passport_jssdk_type=normal&passport_jssdk_version=3.4.10&account_sdk_source=web"
    private static let allowedAuthDomains = [
        "hongguoduanju.com", "fqnovel.com", "snssdk.com", "bytedance.com",
        "douyin.com", "toutiao.com", "zijieapi.com", "bytegoofy.com", "amemv.com"
    ]

    public let httpClient: HttpClient
    private let localStore: LocalStore
    private let apiClient: HongguoApiClient

    @Published public private(set) var syncing = false
    @Published public private(set) var sessionExpired = false

    private let lock = NSLock()
    private var smsCookieMap: [String: String] = [:]
    private var qrCookieMap: [String: String] = [:]
    private var smsCsrfToken = ""
    private var smsXTtToken = ""
    private var qrXTtToken = ""
    private var lastProgressUploadMs: [String: Int64] = [:]

    public init(httpClient: HttpClient = .shared, localStore: LocalStore, apiClient: HongguoApiClient) {
        self.httpClient = httpClient
        self.localStore = localStore
        self.apiClient = apiClient
        if let saved = localStore.authSession, !saved.deviceId.isEmpty, !saved.iid.isEmpty, !saved.cdid.isEmpty {
            apiClient.registrar.pinIdentity(DeviceIdentity(deviceId: saved.deviceId, iid: saved.iid, cdid: saved.cdid))
        }
    }

    private func isAllowedAuthHost(_ url: URL) -> Bool {
        guard let host = url.host?.lowercased() else { return false }
        return Self.allowedAuthDomains.contains { host == $0 || host.hasSuffix(".\($0)") }
    }

    private func normalizePhone(_ raw: String) -> String {
        let digits = raw.filter(\.isNumber)
        if digits.count == 11 && digits.hasPrefix("1") { return "+86\(digits)" }
        if raw.trimmingCharacters(in: .whitespaces).hasPrefix("+") { return "+\(digits)" }
        return "+86\(digits)"
    }

    private func maskPhone(_ raw: String) -> String {
        var digits = raw.filter(\.isNumber)
        if digits.hasPrefix("86") && digits.count > 11 { digits.removeFirst(2) }
        guard digits.count == 11 else { return raw }
        return "\(digits.prefix(3))****\(digits.suffix(4))"
    }

    private func absorbCookies(_ lines: [String], into target: inout [String: String], captureCsrf: Bool = false) {
        for line in lines {
            let pair = String(line.split(separator: ";", maxSplits: 1)[0]).trimmingCharacters(in: .whitespaces)
            guard let eq = pair.firstIndex(of: "=") else { continue }
            let k = String(pair[..<eq]).trimmingCharacters(in: .whitespaces)
            let v = String(pair[pair.index(after: eq)...]).trimmingCharacters(in: .whitespaces)
            if !k.isEmpty && !v.isEmpty && v.lowercased() != "deleted" {
                target[k] = v
                if captureCsrf && (k == "passport_csrf_token" || k == "passport_csrf_token_default") {
                    smsCsrfToken = v
                }
            }
        }
    }

    private func cookieHeader(_ jar: [String: String]) -> String {
        jar.map { "\($0.key)=\($0.value)" }.joined(separator: "; ")
    }

    private func isSecurityChallenge(data: JSONVal?, errorCode: Int, desc: String) -> Bool {
        if let d = data {
            if !d.optString("captcha").isEmpty || !d.optString("verify_center_decision_conf").isEmpty ||
                !d.optString("verify_ticket").isEmpty || !d.optString("desc_url").isEmpty { return true }
        }
        if [7, 1101, 1105, 1106, 4002, 4003, 4012, 4020, 4050, 95152].contains(errorCode) { return true }
        if desc.contains("账号安全") || desc.contains("暂时不支持") || desc.contains("风险") { return true }
        return desc.contains("验证") && !desc.contains("验证码错误") && !desc.contains("已过期")
    }

    public func fetchQrLoginCode() async -> Result<QrCodeSession, Error> {
        do {
            lock.lock(); qrCookieMap.removeAll(); qrXTtToken = ""; lock.unlock()
            let resp = try await httpClient.execute(
                url: "\(Self.webBase)/passport/web/get_qrcode/?\(Self.qrQuery)",
                headers: ["User-Agent": Self.desktopUA, "Referer": "\(Self.webBase)/", "Origin": Self.webBase],
                timeoutSec: 12
            )
            lock.lock(); absorbCookies(resp.setCookies, into: &qrCookieMap); lock.unlock()
            guard resp.isSuccessful, let json = JSONVal.parse(resp.text) else {
                throw PiguoError.message("获取二维码失败 (HTTP \(resp.statusCode))")
            }
            guard json.optString("message").lowercased() == "success", let data = json.optObj("data") else {
                throw PiguoError.message(json.optObj("data")?.optString("description").ifEmpty { "获取二维码失败" } ?? "获取二维码失败")
            }
            let token = data.optString("token").trimmingCharacters(in: .whitespaces)
            let qrRaw = data.optString("qrcode").trimmingCharacters(in: .whitespaces)
            guard !token.isEmpty && !qrRaw.isEmpty else { throw PiguoError.message("二维码数据缺失") }
            let b64 = qrRaw.contains("base64,") ? String(qrRaw.components(separatedBy: "base64,").last ?? qrRaw) : qrRaw
            guard let png = ByteHelpers.base64Decode(b64) else { throw PiguoError.message("二维码解码失败") }
            let cw = data.optObj("copywriting")
            let title = cw?.optString("title").ifEmpty { "请使用已登录账号的手机扫码" } ?? "请使用已登录账号的手机扫码"
            let rawDesc = cw?.optString("desc") ?? ""
            let cleanDesc = rawDesc.replacingOccurrences(of: "\\[/?color[^\\]]*]", with: "", options: .regularExpression)
                .ifEmpty { "请使用红果短剧 App 或抖音 App 扫码登录" }
            return .success(QrCodeSession(token: token, pngBytes: png, qrcodeIndexUrl: data.optString("qrcode_index_url"), expireAtSec: data.optLong("expire_time"), title: title, desc: cleanDesc))
        } catch {
            return .failure(error)
        }
    }

    public func pollQrLoginStatus(token: String) async -> QrPollResult {
        guard !token.trimmingCharacters(in: .whitespaces).isEmpty else { return .error("二维码令牌无效") }
        do {
            lock.lock(); let ck = cookieHeader(qrCookieMap); lock.unlock()
            var headers = ["User-Agent": Self.desktopUA, "Referer": "\(Self.webBase)/", "Origin": Self.webBase]
            if !ck.isEmpty { headers["Cookie"] = ck }
            let resp = try await httpClient.execute(
                url: "\(Self.webBase)/passport/web/check_qrconnect/?\(Self.qrQuery)&token=\(ByteHelpers.encodeUrlComponent(token))",
                headers: headers,
                timeoutSec: 10
            )
            lock.lock()
            absorbCookies(resp.setCookies, into: &qrCookieMap)
            if let tok = resp.header("x-tt-token")?.trimmingCharacters(in: .whitespaces), !tok.isEmpty { qrXTtToken = tok }
            lock.unlock()
            guard resp.isSuccessful, let json = JSONVal.parse(resp.text) else {
                return .error("扫码状态查询失败 (HTTP \(resp.statusCode))")
            }
            guard let data = json.optObj("data") else { return .waiting }
            let errCode = data.optInt("error_code")
            let status = data.optString("status").lowercased()
            switch status {
            case "new": return .waiting
            case "scanned": return .scanned
            case "expired": return .expired
            case "refused": return .error("已取消扫码登录")
            case "confirmed":
                let redirect = data.optString("redirect_url").trimmingCharacters(in: .whitespaces)
                lock.lock(); let hasSess = qrCookieMap["sessionid"] != nil || qrCookieMap["sessionid_ss"] != nil; lock.unlock()
                if !redirect.isEmpty && !hasSess { await followQrRedirects(redirect) }
                lock.lock(); let finalCk = cookieHeader(qrCookieMap); let finalTok = qrXTtToken; lock.unlock()
                return .confirmed(await completeWebLogin(rawCookies: finalCk, xTtToken: finalTok))
            default:
                if errCode == 4001 { return .expired }
                if errCode != 0 { return .error(data.optString("description").ifEmpty { "扫码异常 (\(errCode))" }) }
                return .waiting
            }
        } catch {
            return .error(ErrorMessages.friendly(error, fallback: "扫码状态检测失败"))
        }
    }

    private func followQrRedirects(_ startUrl: String) async {
        var current = startUrl
        for _ in 0..<6 {
            guard let parsed = URL(string: current), isAllowedAuthHost(parsed) else { return }
            lock.lock(); let ck = cookieHeader(qrCookieMap); lock.unlock()
            var headers = ["User-Agent": Self.desktopUA, "Referer": "\(Self.webBase)/"]
            if !ck.isEmpty { headers["Cookie"] = ck }
            guard let resp = try? await httpClient.execute(url: current, headers: headers, timeoutSec: 10, followRedirects: false) else { return }
            lock.lock()
            absorbCookies(resp.setCookies, into: &qrCookieMap)
            if let tok = resp.header("x-tt-token")?.trimmingCharacters(in: .whitespaces), !tok.isEmpty { qrXTtToken = tok }
            lock.unlock()
            if (300...399).contains(resp.statusCode), let loc = resp.header("Location")?.trimmingCharacters(in: .whitespaces), !loc.isEmpty,
               let resolved = URL(string: loc, relativeTo: parsed)?.absoluteURL, isAllowedAuthHost(resolved) {
                current = resolved.absoluteString
            } else { return }
        }
    }

    public func sendSmsCode(_ rawPhone: String) async -> SmsSendResult {
        let normalized = normalizePhone(rawPhone)
        guard normalized.filter(\.isNumber).count >= 11 else { return .error(message: "请输入正确的 11 位手机号") }
        guard let identity = try? await apiClient.activeIdentity(bypassCooldown: true) else {
            return .needsWebVerify(reason: "设备初始化受限，请直接用「扫码登录」或「官网页面登录」")
        }
        let formBody = Array(ByteHelpers.encodeQueryParams([
            ("mobile", LegacySigner.mixModeXor5Hex(normalized)),
            ("type", LegacySigner.mixModeXor5Hex("24")),
            ("unbind_exist", LegacySigner.mixModeXor5Hex("-1")),
            ("mix_mode", "1"),
            ("account_sdk_source", "app")
        ]).utf8)
        var lastErr = "发送验证码失败，请尝试扫码或官网登录"
        for host in LegacySigner.passportHosts.prefix(4) {
            do {
                lock.lock(); let ck = cookieHeader(smsCookieMap); let csrf = smsCsrfToken; lock.unlock()
                let signed = try LegacySigner.signedAppRequest(
                    apiPath: "/passport/mobile/send_code/v1/",
                    values: [("account_sdk_source", "app")],
                    bodyBytes: formBody,
                    contentType: "application/x-www-form-urlencoded; charset=utf-8",
                    identity: identity,
                    host: host,
                    cookieHeader: ck.isEmpty ? nil : ck,
                    csrfToken: csrf.isEmpty ? nil : csrf
                )
                let resp = try await httpClient.execute(url: signed.url, method: "POST", headers: signed.headers, body: formBody, timeoutSec: 10)
                lock.lock(); absorbCookies(resp.setCookies, into: &smsCookieMap, captureCsrf: true); lock.unlock()
                guard let json = JSONVal.parse(resp.text) else { lastErr = "短信接口返回空响应"; continue }
                let msg = json.optString("message")
                let data = json.optObj("data")
                if msg.lowercased() == "success" { return .sent(message: "验证码已发送至 \(maskPhone(rawPhone))") }
                let errCode = data?.optInt("error_code", json.optInt("error_code")) ?? 0
                let desc = (data?.optString("description") ?? "").ifEmpty { msg }
                if isSecurityChallenge(data: data, errorCode: errCode, desc: desc) {
                    return .needsWebVerify(reason: desc.ifBlank { "触发官方安全验证，请直接用扫码或官网登录完成" })
                }
                return .error(message: desc.ifBlank { "发送失败 (\(errCode))" })
            } catch {
                lastErr = error.localizedDescription
            }
        }
        return .needsWebVerify(reason: "\(lastErr)，建议直接使用扫码或官网登录")
    }

    public func verifySmsLogin(rawPhone: String, rawCode: String) async -> LoginResult {
        let code = rawCode.trimmingCharacters(in: .whitespaces)
        guard code.count >= 4 else { return .error(message: "请输入收到的短信验证码") }
        let normalized = normalizePhone(rawPhone)
        guard let identity = try? await apiClient.activeIdentity(bypassCooldown: true) else {
            return .needsWebVerify(reason: "设备初始化受限，请改用扫码或官网登录")
        }
        let formBody = Array(ByteHelpers.encodeQueryParams([
            ("mobile", LegacySigner.mixModeXor5Hex(normalized)),
            ("code", LegacySigner.mixModeXor5Hex(code)),
            ("mix_mode", "1"),
            ("account_sdk_source", "app")
        ]).utf8)
        var lastErr = "登录失败"
        for host in LegacySigner.passportHosts.prefix(3) {
            for path in ["/passport/mobile/sms_login/", "/passport/mobile/sms_login_only/"] {
                do {
                    lock.lock(); let ck = cookieHeader(smsCookieMap); let csrf = smsCsrfToken; lock.unlock()
                    let signed = try LegacySigner.signedAppRequest(
                        apiPath: path, values: [("account_sdk_source", "app")], bodyBytes: formBody,
                        contentType: "application/x-www-form-urlencoded; charset=utf-8", identity: identity, host: host,
                        cookieHeader: ck.isEmpty ? nil : ck, csrfToken: csrf.isEmpty ? nil : csrf
                    )
                    let resp = try await httpClient.execute(url: signed.url, method: "POST", headers: signed.headers, body: formBody, timeoutSec: 12)
                    lock.lock()
                    absorbCookies(resp.setCookies, into: &smsCookieMap, captureCsrf: true)
                    if let tok = resp.header("x-tt-token")?.trimmingCharacters(in: .whitespaces), !tok.isEmpty { smsXTtToken = tok }
                    let finalCk = cookieHeader(smsCookieMap); let finalCsrf = smsCsrfToken; let finalTok = smsXTtToken
                    lock.unlock()
                    guard let json = JSONVal.parsePreservingLargeInts(resp.text, fieldNames: ["user_id"]) else { lastErr = "登录接口返回空响应"; continue }
                    let msg = json.optString("message")
                    guard msg.lowercased() == "success", let data = json.optObj("data") else {
                        let dataObj = json.optObj("data")
                        let errCode = dataObj?.optInt("error_code") ?? 0
                        let desc = (dataObj?.optString("description") ?? "").ifEmpty { msg }
                        if isSecurityChallenge(data: dataObj, errorCode: errCode, desc: desc) {
                            return .needsWebVerify(reason: desc.ifBlank { "触发官方二次校验，请改用扫码或官网登录" })
                        }
                        lastErr = desc.ifBlank { "验证码登录失败 (\(errCode))" }; continue
                    }
                    let uid = data.optString("user_id_str").ifEmpty { data.optString("user_id") }.trimmingCharacters(in: .whitespaces)
                    guard !uid.isEmpty && uid != "0" && (finalCk.contains("sessionid=") || finalCk.contains("sessionid_ss=")) else {
                        return .needsWebVerify(reason: "未获取到有效登录态，请用扫码或官网登录")
                    }
                    let profile = AccountProfile(userId: uid, nickname: data.optString("name").ifEmpty { data.optString("screen_name").ifEmpty { "红果用户" } }, avatarUrl: data.optString("avatar_url"), phoneMasked: maskPhone(rawPhone))
                    let session = AuthSession(cookieHeader: finalCk, csrfToken: finalCsrf, xTtToken: finalTok, profile: profile, deviceId: identity.deviceId, iid: identity.iid, cdid: identity.cdid)
                    localStore.saveAuthSession(session)
                    await MainActor.run { self.sessionExpired = false }
                    apiClient.registrar.pinIdentity(identity)
                    apiClient.resetFeedStateForAccountChange()
                    apiClient.hydrateDislikedSeriesIds(localStore.feedPreferences.dislikedSeriesIds)
                    apiClient.hydrateSeenState(entryIds: localStore.recentSeenFeedEntryIds(), seriesIds: localStore.recentSeenSeriesIds())
                    lock.lock(); smsCookieMap.removeAll(); smsXTtToken = ""; lock.unlock()
                    Task { _ = await self.syncCloudLibrary() }
                    return .success(profile: profile)
                } catch { lastErr = error.localizedDescription }
            }
        }
        return .error(message: lastErr)
    }

    public func completeWebLogin(rawCookies: String, xTtToken: String = "") async -> LoginResult {
        var jar: [String: String] = [:]
        for pair in rawCookies.split(separator: ";") {
            let p = String(pair)
            guard let eq = p.firstIndex(of: "=") else { continue }
            let k = String(p[..<eq]).trimmingCharacters(in: .whitespaces)
            let v = String(p[p.index(after: eq)...]).trimmingCharacters(in: .whitespaces)
            if !k.isEmpty && !v.isEmpty { jar[k] = v }
        }
        guard jar["sessionid"] != nil || jar["sessionid_ss"] != nil else {
            return .error(message: "尚未检测到官网登录状态")
        }
        let ck = cookieHeader(jar)
        do {
            let resp = try await httpClient.execute(
                url: "\(Self.webBase)/passport/account/info/v2/?aid=513755&passport_jssdk_version=3.4.10&passport_jssdk_type=normal&account_sdk_source=web&is_from_ttaccountsdk=1&language=zh",
                headers: ["User-Agent": Self.webUA, "Referer": "\(Self.webBase)/", "Origin": Self.webBase, "Cookie": ck],
                timeoutSec: 12
            )
            guard resp.isSuccessful, let json = JSONVal.parsePreservingLargeInts(resp.text, fieldNames: ["user_id"]) else {
                throw PiguoError.message("验证失败 (HTTP \(resp.statusCode))")
            }
            guard json.optString("message").lowercased() == "success", let data = json.optObj("data") else {
                return .error(message: json.optObj("data")?.optString("description").ifEmpty { "官网登录验证失败，请重试" } ?? "官网登录验证失败，请重试")
            }
            let uid = data.optString("user_id_str").ifEmpty { data.optString("user_id") }.trimmingCharacters(in: .whitespaces)
            guard !uid.isEmpty && uid != "0" else { return .error(message: "未能识别红果账号编号") }
            let identity = try? await apiClient.activeIdentity(bypassCooldown: true)
            let profile = AccountProfile(userId: uid, nickname: data.optString("name").ifEmpty { data.optString("screen_name").ifEmpty { "红果用户" } }, avatarUrl: data.optString("avatar_url"), phoneMasked: data.optString("mobile"))
            let session = AuthSession(cookieHeader: ck, csrfToken: jar["passport_csrf_token"] ?? jar["passport_csrf_token_default"] ?? "", xTtToken: xTtToken.trimmingCharacters(in: .whitespaces), profile: profile, deviceId: identity?.deviceId ?? "", iid: identity?.iid ?? "", cdid: identity?.cdid ?? "")
            localStore.saveAuthSession(session)
            await MainActor.run { self.sessionExpired = false }
            if let id = identity { apiClient.registrar.pinIdentity(id) }
            apiClient.resetFeedStateForAccountChange()
            apiClient.hydrateDislikedSeriesIds(localStore.feedPreferences.dislikedSeriesIds)
            apiClient.hydrateSeenState(entryIds: localStore.recentSeenFeedEntryIds(), seriesIds: localStore.recentSeenSeriesIds())
            Task { _ = await self.syncCloudLibrary() }
            return .success(profile: profile)
        } catch {
            return .error(message: ErrorMessages.friendly(error, fallback: "官网登录校验失败"))
        }
    }

    public func logout() {
        localStore.clearAuthSession()
        DispatchQueue.main.async { self.sessionExpired = false }
        lock.lock()
        smsCookieMap.removeAll(); qrCookieMap.removeAll()
        smsCsrfToken = ""; smsXTtToken = ""; qrXTtToken = ""
        lastProgressUploadMs.removeAll()
        lock.unlock()
        apiClient.resetFeedStateForAccountChange()
        apiClient.hydrateDislikedSeriesIds(localStore.feedPreferences.dislikedSeriesIds)
        apiClient.hydrateSeenState(entryIds: localStore.recentSeenFeedEntryIds(), seriesIds: localStore.recentSeenSeriesIds())
    }

    @discardableResult
    public func toggleFavoriteAndSync(_ summary: DramaSummary) -> Bool {
        let added = localStore.toggleFavorite(summary)
        syncFavoriteToggleAsync(seriesId: summary.seriesId, added: added)
        return added
    }

    public func syncFavoriteToggleAsync(seriesId: String, added: Bool) {
        guard let session = localStore.authSession, seriesId.range(of: "^\\d{1,30}$", options: .regularExpression) != nil else { return }
        Task {
            do {
                let identity: DeviceIdentity
                if !session.deviceId.isEmpty && !session.iid.isEmpty && !session.cdid.isEmpty {
                    identity = DeviceIdentity(deviceId: session.deviceId, iid: session.iid, cdid: session.cdid)
                } else {
                    identity = try await apiClient.activeIdentity()
                }
                let nowSec = ByteHelpers.nowSec()
                let opType = added ? 0 : 1
                let body = Array(JSONVal.encodeDict([
                    "book_id_list": [seriesId],
                    "modify_time": [nowSec],
                    "is_cancelled": !added,
                    "update_bookshelf_video_list": [["book_id": seriesId, "modify_time": nowSec, "video_shelf_operate_type": opType, "book_type": 2]]
                ]).utf8)
                for path in ["/reading/bookapi/bookshelf/video/update/v1/", "/reading/bookapi/bookshelf/video/update/v"] {
                    let signed = try LegacySigner.signedAppRequest(apiPath: path, bodyBytes: body, identity: identity, host: "api5-normal-sinfonlineb.fqnovel.com", cookieHeader: session.cookieHeader, xTtToken: session.xTtToken.isEmpty ? nil : session.xTtToken)
                    let resp = try await httpClient.execute(url: signed.url, method: "POST", headers: signed.headers, body: body, timeoutSec: 8)
                    if resp.isSuccessful && !resp.text.isEmpty { break }
                }
            } catch {}
        }
    }

    @discardableResult
    public func syncCloudLibrary() async -> Bool {
        guard let session = localStore.authSession else { return false }
        var already = false
        await MainActor.run {
            if self.syncing { already = true } else { self.syncing = true }
        }
        if already { return false }
        defer { DispatchQueue.main.async { self.syncing = false } }

        do {
            let identity: DeviceIdentity
            if !session.deviceId.isEmpty && !session.iid.isEmpty && !session.cdid.isEmpty {
                identity = DeviceIdentity(deviceId: session.deviceId, iid: session.iid, cdid: session.cdid)
            } else {
                identity = try await apiClient.activeIdentity()
            }
            // 1. Watch history
            if let signed = try? LegacySigner.signedAppRequest(
                apiPath: "/reading/bookapi/read_history/list/v1/",
                values: [("book_type", "2"), ("limit", "0"), ("offset", "0"), ("last_min_read_timestamp_ms", "0"), ("full_field", "true"), ("is_first_load", "true"), ("query_soft_deleted", "false")],
                identity: identity, host: "api5-normal-sinfonlinea.fqnovel.com", cookieHeader: session.cookieHeader, xTtToken: session.xTtToken.isEmpty ? nil : session.xTtToken
            ), let resp = try? await httpClient.execute(url: signed.url, headers: signed.headers, timeoutSec: 10),
               resp.isSuccessful, let json = JSONVal.parsePreservingLargeInts(resp.text, fieldNames: ["book_id", "series_id"]),
               json.optInt("code", -1) == 0 {
                var entries: [WatchHistoryEntry] = []
                for row in json.optObj("data")?.optArr("data_list") ?? [] {
                    if row.optBool("is_delete") { continue }
                    let sid = row.optString("book_id_str").ifEmpty { row.optString("series_id").ifEmpty { row.optString("book_id") } }.trimmingCharacters(in: .whitespaces)
                    guard sid.range(of: "^\\d{1,30}$", options: .regularExpression) != nil else { continue }
                    let rawTime = row.optLong("read_timestamp_ms", row.optLong("last_watch_time", ByteHelpers.nowMs()))
                    let updatedAt = (rawTime >= 1 && rawTime <= 9_999_999_999) ? rawTime * 1000 : rawTime
                    entries.append(WatchHistoryEntry(
                        seriesId: sid,
                        title: row.optString("series_title").ifEmpty { row.optString("book_name").ifEmpty { "剧集 \(sid)" } },
                        cover: apiClient.compatibleCover(row.optString("series_cover_url").ifEmpty { row.optString("thumb_url").ifEmpty { row.optString("cover") } }),
                        totalEpisodes: row.optInt("episode_cnt", row.optInt("episode_count")),
                        lastEpisodeIndex: max(1, row.optInt("vid_index", 1)),
                        positionMs: max(0, row.optLong("current_play_position", row.optLong("current_play_time"))),
                        durationMs: max(0, row.optLong("duration", row.optLong("current_total_time"))),
                        updatedAt: updatedAt
                    ))
                }
                localStore.mergeRemoteHistory(entries)
            }
            // 2. Favorites/bookshelf (5 pages x 50)
            var allFavs: [FavoriteEntry] = []
            var seen = Set<String>()
            var offset = 0
            for _ in 0..<5 {
                var listData: JSONVal? = nil
                for path in ["/reading/bookapi/bookshelf/video/list/v1/", "/reading/bookapi/bookshelf/video/list/v"] {
                    if let signed = try? LegacySigner.signedAppRequest(
                        apiPath: path,
                        values: [("offset", String(offset)), ("limit", "50")],
                        identity: identity, host: "api5-normal-sinfonlineb.fqnovel.com", cookieHeader: session.cookieHeader, xTtToken: session.xTtToken.isEmpty ? nil : session.xTtToken
                    ), let resp = try? await httpClient.execute(url: signed.url, headers: signed.headers, timeoutSec: 10),
                       resp.isSuccessful, let json = JSONVal.parsePreservingLargeInts(resp.text, fieldNames: ["book_id", "series_id"]),
                       json.optInt("code", -1) == 0, let d = json.optObj("data") {
                        listData = d
                        break
                    }
                }
                guard let d = listData else { break }
                let arr = d.optArr("video_list") ?? d.optArr("data_list") ?? d.optArr("books") ?? []
                for row in arr {
                    let sid = row.optString("series_id").ifEmpty { row.optString("book_id_str").ifEmpty { row.optString("book_id") } }.trimmingCharacters(in: .whitespaces)
                    guard sid.range(of: "^\\d{1,30}$", options: .regularExpression) != nil, seen.insert(sid).inserted else { continue }
                    let title = row.optString("series_title").ifEmpty { row.optString("series_name").ifEmpty { row.optString("book_name").ifEmpty { row.optString("title") } } }
                    guard !title.isEmpty else { continue }
                    allFavs.append(FavoriteEntry(seriesId: sid, title: title, cover: apiClient.compatibleCover(row.optString("series_cover").ifEmpty { row.optString("cover") }), totalEpisodes: row.optInt("episode_cnt"), description: row.optString("series_intro")))
                }
                if arr.count < 50 { break }
                offset += arr.count
            }
            if !allFavs.isEmpty { localStore.mergeRemoteFavorites(allFavs) }
            return true
        } catch {
            return false
        }
    }

    public func reportWatchProgressAsync(seriesId: String, vid: String, episodeIndex: Int, positionMs: Int64, force: Bool = false) {
        guard let session = localStore.authSession, positionMs >= 3000, !vid.isEmpty else { return }
        let now = ByteHelpers.nowMs()
        lock.lock()
        if !force, let prev = lastProgressUploadMs[seriesId], now - prev < 10_000 {
            lock.unlock(); return
        }
        lastProgressUploadMs[seriesId] = now
        lock.unlock()

        Task {
            do {
                let identity: DeviceIdentity
                if !session.deviceId.isEmpty && !session.iid.isEmpty && !session.cdid.isEmpty {
                    identity = DeviceIdentity(deviceId: session.deviceId, iid: session.iid, cdid: session.cdid)
                } else {
                    identity = try await apiClient.activeIdentity()
                }
                let body = Array(JSONVal.encodeDict([
                    "series_id": seriesId, "book_id": seriesId, "vid": vid, "item_id": vid,
                    "vid_index": episodeIndex, "current_play_position": positionMs,
                    "current_play_time": positionMs, "read_timestamp_ms": now
                ]).utf8)
                let signed = try LegacySigner.signedAppRequest(
                    apiPath: "/reading/bookapi/read_progress/upload/v", bodyBytes: body, identity: identity,
                    host: "api5-normal-sinfonlineb.fqnovel.com", cookieHeader: session.cookieHeader,
                    xTtToken: session.xTtToken.isEmpty ? nil : session.xTtToken
                )
                _ = try await httpClient.execute(url: signed.url, method: "POST", headers: signed.headers, body: body, timeoutSec: 8)
            } catch {}
        }
    }
}
