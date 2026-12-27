// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public enum ErrorMessages {
    private static let cjkRegex = try! NSRegularExpression(pattern: "[\\u4E00-\\u9FFF]")
    private static let noiseRegex = try! NSRegularExpression(pattern: "(Exception:|Error:|Unable to resolve|Failed to connect|NSURLError|kCFError)", options: [.caseInsensitive])

    public static func friendly(_ error: Error?, fallback: String = "加载失败，请稍后重试") -> String {
        guard let error else { return fallback }
        let nsErr = error as NSError
        if nsErr.domain == NSURLErrorDomain {
            switch nsErr.code {
            case NSURLErrorTimedOut:
                return "网络请求超时，请检查网络或点击重试"
            case NSURLErrorNotConnectedToInternet,
                 NSURLErrorCannotFindHost,
                 NSURLErrorCannotConnectToHost,
                 NSURLErrorNetworkConnectionLost:
                return "网络连接失败，请检查网络后重试"
            case NSURLErrorSecureConnectionFailed,
                 NSURLErrorServerCertificateUntrusted,
                 NSURLErrorServerCertificateHasBadDate:
                return "安全连接异常，请检查网络环境或系统时间"
            default:
                break
            }
        }
        let raw = error.localizedDescription.trimmingCharacters(in: .whitespacesAndNewlines)
        if !raw.isEmpty && raw.count <= 80 {
            let ns = raw as NSString
            let range = NSRange(location: 0, length: ns.length)
            if cjkRegex.firstMatch(in: raw, range: range) != nil &&
                noiseRegex.firstMatch(in: raw, range: range) == nil {
                return raw
            }
        }
        return fallback
    }

    public static func formatRelativeWatchTime(updatedAtMs: Int64, nowMs: Int64 = ByteHelpers.nowMs()) -> String {
        guard updatedAtMs > 0 else { return "" }
        let diff = max(0, nowMs - updatedAtMs)
        let sec = diff / 1000
        if sec < 60 { return "刚刚" }
        let min = sec / 60
        if min < 60 { return "\(min)分钟前" }
        let hour = min / 60
        if hour < 24 { return "\(hour)小时前" }
        let day = hour / 24
        if day == 1 { return "昨天" }
        if day < 7 { return "\(day)天前" }
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        df.dateFormat = "MM-dd"
        return df.string(from: Date(timeIntervalSince1970: Double(updatedAtMs) / 1000.0))
    }

    public static func formatDuration(_ ms: Int64) -> String {
        let totalSec = max(0, ms / 1000)
        let m = totalSec / 60
        let s = totalSec % 60
        return String(format: "%02d:%02d", m, s)
    }
}
