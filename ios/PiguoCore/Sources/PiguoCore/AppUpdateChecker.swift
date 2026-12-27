// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public struct AppUpdateInfo: Sendable {
    public let tagName: String
    public let versionName: String
    public let title: String
    public let releaseNotes: String
    public let downloadUrl: String
    public let htmlUrl: String
    public let assetSizeBytes: Int64
}

public enum AppUpdateChecker {
    public static let githubRepo = "xscanzm/piguo-drama"
    public static let latestReleaseApiUrl = "https://api.github.com/repos/\(githubRepo)/releases/latest"
    public static let latestReleasePageUrl = "https://github.com/\(githubRepo)/releases/latest"

    public static func normalizeVersion(_ raw: String) -> String {
        raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "^[vV]", with: "", options: .regularExpression)
            .split(separator: "-", maxSplits: 1).first.map(String.init) ?? ""
    }

    public static func compareSemVer(_ a: String, _ b: String) -> Int {
        let pa = normalizeVersion(a).split(separator: ".").map { max(0, Int($0) ?? 0) }
        let pb = normalizeVersion(b).split(separator: ".").map { max(0, Int($0) ?? 0) }
        let n = max(pa.count, pb.count)
        for i in 0..<n {
            let va = i < pa.count ? pa[i] : 0
            let vb = i < pb.count ? pb[i] : 0
            if va != vb { return va < vb ? -1 : 1 }
        }
        return 0
    }

    public static func isNewerVersion(latest: String, current: String) -> Bool {
        compareSemVer(latest, current) > 0
    }

    public static func parseGithubReleaseJson(_ rawJson: String) -> AppUpdateInfo? {
        guard let obj = JSONVal.parse(rawJson) else { return nil }
        let tag = obj.optString("tag_name").trimmingCharacters(in: .whitespaces)
        let version = normalizeVersion(tag)
        guard !tag.isEmpty && !version.isEmpty else { return nil }

        var ipaUrl = ""
        var ipaSize: Int64 = 0
        for asset in obj.optArr("assets") ?? [] {
            let name = asset.optString("name").lowercased()
            let url = asset.optString("browser_download_url")
            guard url.hasPrefix("https://") else { continue }
            if name.hasSuffix(".ipa") {
                ipaUrl = url
                ipaSize = max(0, asset.optLong("size"))
                break
            }
        }
        let htmlUrl = obj.optString("html_url").ifEmpty { "https://github.com/\(githubRepo)/releases/tag/\(tag)" }
        return AppUpdateInfo(
            tagName: tag,
            versionName: version,
            title: obj.optString("name").ifEmpty { "皮果刷剧 \(tag)" },
            releaseNotes: obj.optString("body"),
            downloadUrl: ipaUrl.ifEmpty { htmlUrl },
            htmlUrl: htmlUrl,
            assetSizeBytes: ipaSize
        )
    }

    public static func fetchLatestRelease(httpClient: HttpClient = .shared) async throws -> AppUpdateInfo {
        let resp = try await httpClient.execute(
            url: latestReleaseApiUrl,
            headers: [
                "Accept": "application/vnd.github+json",
                "User-Agent": "PiguoDrama-iPad"
            ],
            timeoutSec: 8
        )
        guard resp.statusCode == 200, let info = parseGithubReleaseJson(resp.text) else {
            throw PiguoError.message("检查更新失败 (HTTP \(resp.statusCode))")
        }
        return info
    }
}
