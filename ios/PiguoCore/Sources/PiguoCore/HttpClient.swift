// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public struct HttpResponseData: Sendable {
    public let statusCode: Int
    public let headers: [String: String]
    public let setCookies: [String]
    public let body: Data
    public let finalURL: URL?

    public func header(_ name: String) -> String? {
        let lower = name.lowercased()
        for (k, v) in headers where k.lowercased() == lower {
            return v
        }
        return nil
    }

    public var text: String {
        String(data: body, encoding: .utf8) ?? ""
    }

    public var isSuccessful: Bool {
        (200...299).contains(statusCode)
    }
}

private final class NoRedirectDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

public final class HttpClient: Sendable {
    public static let shared = HttpClient()

    private let session: URLSession
    private let noRedirectSession: URLSession
    private let noRedirectDelegate = NoRedirectDelegate()

    public init() {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.httpCookieAcceptPolicy = .never
        config.urlCache = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.timeoutIntervalForRequest = 12
        config.timeoutIntervalForResource = 25
        config.httpMaximumConnectionsPerHost = 8
        self.session = URLSession(configuration: config)

        let nrConfig = URLSessionConfiguration.ephemeral
        nrConfig.httpShouldSetCookies = false
        nrConfig.httpCookieAcceptPolicy = .never
        nrConfig.urlCache = nil
        nrConfig.requestCachePolicy = .reloadIgnoringLocalCacheData
        nrConfig.timeoutIntervalForRequest = 12
        nrConfig.timeoutIntervalForResource = 25
        self.noRedirectSession = URLSession(configuration: nrConfig, delegate: noRedirectDelegate, delegateQueue: nil)
    }

    public func execute(
        url urlString: String,
        method: String = "GET",
        headers: [String: String] = [:],
        body: [UInt8]? = nil,
        timeoutSec: TimeInterval = 10,
        followRedirects: Bool = true
    ) async throws -> HttpResponseData {
        guard let url = URL(string: urlString) else {
            throw PiguoError.message("地址格式无效")
        }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeoutSec)
        request.httpMethod = method
        request.httpShouldHandleCookies = false
        for (k, v) in headers {
            request.setValue(v, forHTTPHeaderField: k)
        }
        if let body {
            request.httpBody = Data(body)
        }
        let targetSession = followRedirects ? session : noRedirectSession
        let (data, response) = try await targetSession.data(for: request)
        guard let httpResp = response as? HTTPURLResponse else {
            throw PiguoError.message("服务器返回非 HTTP 响应")
        }
        var headerMap: [String: String] = [:]
        var setCookies: [String] = []
        for (kAny, vAny) in httpResp.allHeaderFields {
            let k = String(describing: kAny)
            let v = String(describing: vAny)
            headerMap[k] = v
            if k.lowercased() == "set-cookie" {
                setCookies.append(contentsOf: splitSetCookieHeader(v))
            }
        }
        if let reqUrl = httpResp.url {
            let stringFields = Dictionary(uniqueKeysWithValues: headerMap.map { ($0.key, $0.value) })
            let cookies = HTTPCookie.cookies(withResponseHeaderFields: stringFields, for: reqUrl)
            if !cookies.isEmpty {
                setCookies = cookies.map { "\($0.name)=\($0.value)" }
            }
        }
        return HttpResponseData(
            statusCode: httpResp.statusCode,
            headers: headerMap,
            setCookies: setCookies,
            body: data,
            finalURL: httpResp.url
        )
    }

    private func splitSetCookieHeader(_ header: String) -> [String] {
        // Basic fallback splitting merged Set-Cookie headers while preserving Expires=Day, DD ...
        var results: [String] = []
        var current = ""
        let parts = header.components(separatedBy: ",")
        for part in parts {
            let trimmed = part.trimmingCharacters(in: .whitespaces)
            if trimmed.contains("=") && !current.isEmpty {
                let firstToken = trimmed.split(separator: "=", maxSplits: 1)[0].trimmingCharacters(in: .whitespaces)
                let lowCur = current.lowercased()
                let isDateContinuation = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"].contains { trimmed.contains($0) }
                    && !firstToken.contains(" ")
                    && trimmed.contains("GMT")
                    && !firstToken.contains("_")
                    && (lowCur.hasSuffix("expires=mon") || lowCur.hasSuffix("expires=tue") || lowCur.hasSuffix("expires=wed")
                        || lowCur.hasSuffix("expires=thu") || lowCur.hasSuffix("expires=fri") || lowCur.hasSuffix("expires=sat")
                        || lowCur.hasSuffix("expires=sun"))
                if isDateContinuation {
                    current += ", " + part
                } else {
                    results.append(current)
                    current = trimmed
                }
            } else {
                current = current.isEmpty ? trimmed : (current + ", " + part)
            }
        }
        if !current.isEmpty { results.append(current) }
        return results
    }
}
