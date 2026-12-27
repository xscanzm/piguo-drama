// SPDX-License-Identifier: GPL-3.0-only
import Darwin
import Foundation
import PiguoCore

/// Streaming URLSession range reader with bounded memory, cancellation, and 403 Referer retry.
private final class URLSessionRangeDataSource: NSObject, RawRangeDataSource, URLSessionDataDelegate {
    private let remoteURL: URL
    private let userAgent: String
    private let initialReferer: String
    private let timeoutSec: TimeInterval

    private lazy var delegateQueue: OperationQueue = {
        let q = OperationQueue()
        q.maxConcurrentOperationCount = 1
        q.qualityOfService = .userInitiated
        return q
    }()

    private lazy var session: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.urlCache = nil
        cfg.httpShouldSetCookies = false
        cfg.timeoutIntervalForRequest = timeoutSec
        cfg.timeoutIntervalForResource = 60
        return URLSession(configuration: cfg, delegate: self, delegateQueue: delegateQueue)
    }()

    private let condition = NSCondition()
    private var currentTask: URLSessionDataTask?
    private var retriedReferer = false
    private var activeReferer: String
    private var currentOffset: Int64 = 0
    private var currentLength: Int64 = -1

    private var headersReceived = false
    private var statusCode = 0
    private var remainingLength: Int64 = -1
    private var totalLength: Int64 = -1
    private var responseError: Error?
    private var finished = false
    private var closed = false
    private var suspended = false

    private var chunks: [Data] = []
    private var chunkReadOffset = 0
    private var bufferedBytes = 0
    private let highWater = 1024 * 1024
    private let lowWater = 256 * 1024

    private(set) var lastTotalLength: Int64 = -1
    private(set) var lastStatusCode: Int = 0

    init(url: URL, userAgent: String, referer: String, timeoutSec: TimeInterval = 15) {
        self.remoteURL = url
        self.userAgent = userAgent
        self.initialReferer = referer
        self.activeReferer = referer
        self.timeoutSec = timeoutSec
        super.init()
    }

    func open(offset: Int64, length: Int64) throws -> Int64 {
        close()
        condition.lock()
        closed = false
        headersReceived = false
        finished = false
        responseError = nil
        statusCode = 0
        remainingLength = -1
        totalLength = -1
        chunks.removeAll()
        chunkReadOffset = 0
        bufferedBytes = 0
        suspended = false
        retriedReferer = false
        activeReferer = initialReferer
        currentOffset = offset
        currentLength = length
        startTaskLocked(offset: offset, length: length, referer: activeReferer)
        while !headersReceived && responseError == nil && !closed {
            if !condition.wait(until: Date().addingTimeInterval(timeoutSec + 2)) {
                responseError = PiguoError.message("视频 CDN 响应超时")
                break
            }
        }
        let err = responseError
        let code = statusCode
        let rem = remainingLength
        lastTotalLength = totalLength
        lastStatusCode = code
        condition.unlock()

        if let err {
            close()
            throw err
        }
        if code == 403 || code == 404 || code >= 400 {
            close()
            throw PiguoError.message("视频地址返回 HTTP \(code)")
        }
        return rem
    }

    private func startTaskLocked(offset: Int64, length: Int64, referer: String) {
        var req = URLRequest(url: remoteURL, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeoutSec)
        req.httpMethod = "GET"
        if !userAgent.isEmpty { req.setValue(userAgent, forHTTPHeaderField: "User-Agent") }
        if !referer.isEmpty { req.setValue(referer, forHTTPHeaderField: "Referer") }
        req.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        if offset > 0 || length > 0 {
            if length > 0 {
                let end = offset + length - 1
                req.setValue("bytes=\(offset)-\(end)", forHTTPHeaderField: "Range")
            } else {
                req.setValue("bytes=\(offset)-", forHTTPHeaderField: "Range")
            }
        }
        let task = session.dataTask(with: req)
        currentTask = task
        task.resume()
    }

    func read(into buffer: inout [UInt8], offset: Int, length: Int) throws -> Int {
        guard length > 0 else { return 0 }
        condition.lock()
        while chunks.isEmpty && !finished && responseError == nil && !closed {
            if !condition.wait(until: Date().addingTimeInterval(timeoutSec + 2)) {
                responseError = PiguoError.message("视频流读取超时")
                break
            }
        }
        if closed {
            condition.unlock()
            return -1
        }
        if let err = responseError, chunks.isEmpty {
            condition.unlock()
            throw err
        }
        guard !chunks.isEmpty else {
            condition.unlock()
            return -1
        }

        let first = chunks[0]
        let available = first.count - chunkReadOffset
        let take = min(length, available)
        let startIdx = first.startIndex + chunkReadOffset
        buffer.withUnsafeMutableBufferPointer { dst in
            if let base = dst.baseAddress {
                first.copyBytes(to: base.advanced(by: offset), from: startIdx..<(startIdx + take))
            }
        }
        chunkReadOffset += take
        bufferedBytes -= take
        if chunkReadOffset >= first.count {
            chunks.removeFirst()
            chunkReadOffset = 0
        }
        if suspended && bufferedBytes <= lowWater, let task = currentTask {
            suspended = false
            task.resume()
        }
        condition.unlock()
        return take
    }

    func close() {
        condition.lock()
        closed = true
        let task = currentTask
        currentTask = nil
        chunks.removeAll()
        chunkReadOffset = 0
        bufferedBytes = 0
        condition.broadcast()
        condition.unlock()
        task?.cancel()
    }

    deinit {
        close()
        session.invalidateAndCancel()
    }

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        condition.lock()
        guard dataTask == currentTask, !closed else {
            condition.unlock()
            completionHandler(.cancel)
            return
        }
        let http = response as? HTTPURLResponse
        let code = http?.statusCode ?? 200
        if code == 403 && !retriedReferer {
            retriedReferer = true
            let nextRef = activeReferer.isEmpty ? "https://novelquickapp.com/" : ""
            activeReferer = nextRef
            currentTask = nil
            startTaskLocked(offset: currentOffset, length: currentLength, referer: nextRef)
            condition.unlock()
            completionHandler(.cancel)
            return
        }
        statusCode = code
        var total: Int64 = -1
        if let cr = http?.value(forHTTPHeaderField: "Content-Range") {
            if let slash = cr.lastIndex(of: "/"),
               let parsed = Int64(cr[cr.index(after: slash)...].trimmingCharacters(in: .whitespaces)),
               parsed > 0 {
                total = parsed
            }
        }
        let contentLen = response.expectedContentLength > 0 ? response.expectedContentLength : -1
        if code == 206 {
            remainingLength = contentLen > 0 ? contentLen : (total > 0 ? max(0, total - currentOffset) : -1)
            totalLength = total > 0 ? total : (contentLen > 0 ? currentOffset + contentLen : -1)
        } else {
            if currentOffset > 0 && code == 200 {
                // Server ignored Range header
                remainingLength = -1
                totalLength = contentLen
            } else {
                remainingLength = contentLen
                totalLength = contentLen
            }
        }
        headersReceived = true
        condition.broadcast()
        condition.unlock()
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard !data.isEmpty else { return }
        condition.lock()
        guard dataTask == currentTask, !closed else {
            condition.unlock()
            return
        }
        chunks.append(data)
        bufferedBytes += data.count
        if !suspended && bufferedBytes >= highWater {
            suspended = true
            dataTask.suspend()
        }
        condition.broadcast()
        condition.unlock()
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        condition.lock()
        guard task == currentTask else {
            condition.unlock()
            return
        }
        if let error, !closed {
            let nsErr = error as NSError
            if nsErr.code != NSURLErrorCancelled {
                responseError = error
            }
        }
        finished = true
        headersReceived = true
        condition.broadcast()
        condition.unlock()
    }
}

/// Lightweight 127.0.0.1 loopback HTTP/1.1 Range proxy feeding decrypted CENC MP4 bytes to AVPlayer.
final class LocalLoopbackProxy {
    static let shared = LocalLoopbackProxy()

    private struct StreamEntry {
        let variant: PlayVariant
        let keyBytes: [UInt8]?
    }

    private let lock = NSLock()
    private let sessionToken = UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
    private let planCache = CencPlanCache(maxEntries: 24)
    private var entries: [String: StreamEntry] = [:]
    private var entryOrder: [String] = []
    private var listenFD: Int32 = -1
    private var port: UInt16 = 0
    private var running = false
    private let acceptQueue = DispatchQueue(label: "io.github.hongguo.proxy.accept", qos: .userInitiated)
    private let workerQueue = DispatchQueue(label: "io.github.hongguo.proxy.workers", qos: .userInitiated, attributes: .concurrent)

    var onStreamingUnsupported: ((String) -> Void)?

    private init() {
        ensureRunning()
    }

    func ensureRunning() {
        lock.lock()
        if running && listenFD >= 0 && port > 0 {
            lock.unlock()
            return
        }
        lock.unlock()

        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { return }
        var yes: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &yes, socklen_t(MemoryLayout<Int32>.size))

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = 0
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))

        let bindOk = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bindOk == 0, Darwin.listen(fd, 32) == 0 else {
            Darwin.close(fd)
            return
        }

        var assigned = sockaddr_in()
        var len = socklen_t(MemoryLayout<sockaddr_in>.size)
        let nameOk = withUnsafeMutablePointer(to: &assigned) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.getsockname(fd, $0, &len)
            }
        }
        guard nameOk == 0 else {
            Darwin.close(fd)
            return
        }
        let actualPort = UInt16(bigEndian: assigned.sin_port)

        lock.lock()
        listenFD = fd
        port = actualPort
        running = true
        lock.unlock()

        acceptQueue.async { [weak self] in
            self?.acceptLoop(fd: fd)
        }
    }

    func registerStream(variant: PlayVariant) -> URL? {
        ensureRunning()
        let keyBytes: [UInt8]? = variant.contentKeyHex.flatMap { hex in
            let b = ByteHelpers.hexToBytes(hex)
            return b.count == 16 ? b : nil
        }
        let id = ByteHelpers.bytesToHex(Array(ByteHelpers.md5(Array("\(variant.url)|\(variant.contentKeyHex ?? "")".utf8))))
        lock.lock()
        entries[id] = StreamEntry(variant: variant, keyBytes: keyBytes)
        entryOrder.removeAll { $0 == id }
        entryOrder.append(id)
        while entryOrder.count > 32 {
            let old = entryOrder.removeFirst()
            entries.removeValue(forKey: old)
        }
        let p = port
        let tok = sessionToken
        lock.unlock()
        guard p > 0 else { return nil }
        return URL(string: "http://127.0.0.1:\(p)/\(tok)/\(id).mp4")
    }

    func clearPlanCache() {
        planCache.clear()
    }

    private func acceptLoop(fd: Int32) {
        while true {
            var clientAddr = sockaddr_in()
            var clientLen = socklen_t(MemoryLayout<sockaddr_in>.size)
            let clientFD = withUnsafeMutablePointer(to: &clientAddr) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    Darwin.accept(fd, $0, &clientLen)
                }
            }
            if clientFD < 0 {
                lock.lock()
                let stillRunning = running && listenFD == fd
                lock.unlock()
                if !stillRunning { break }
                if errno == EINTR { continue }
                usleep(20_000)
                continue
            }
            var yes: Int32 = 1
            setsockopt(clientFD, SOL_SOCKET, SO_NOSIGPIPE, &yes, socklen_t(MemoryLayout<Int32>.size))
            workerQueue.async { [weak self] in
                self?.handleClient(fd: clientFD)
            }
        }
    }

    private func handleClient(fd: Int32) {
        defer { Darwin.close(fd) }
        guard let reqText = readHttpHeader(fd: fd) else { return }
        let lines = reqText.components(separatedBy: "\r\n")
        guard let requestLine = lines.first else { return }
        let parts = requestLine.split(separator: " ")
        guard parts.count >= 2 else { return }
        let method = String(parts[0]).uppercased()
        guard method == "GET" || method == "HEAD" else {
            sendSimple(fd, status: "405 Method Not Allowed")
            return
        }
        let rawPath = String(parts[1]).split(separator: "?", maxSplits: 1)[0]
        let segments = rawPath.split(separator: "/").map(String.init)
        guard segments.count == 2, segments[0] == sessionToken else {
            sendSimple(fd, status: "403 Forbidden")
            return
        }
        let streamId = segments[1].replacingOccurrences(of: ".mp4", with: "")
        lock.lock()
        let entry = entries[streamId]
        lock.unlock()
        guard let entry, let remoteURL = URL(string: entry.variant.url) else {
            sendSimple(fd, status: "404 Not Found")
            return
        }

        var rangeHeader: String? = nil
        for line in lines.dropFirst() {
            if line.lowercased().hasPrefix("range:") {
                rangeHeader = String(line.dropFirst(6)).trimmingCharacters(in: .whitespaces)
                break
            }
        }

        let source = URLSessionRangeDataSource(
            url: remoteURL,
            userAgent: entry.variant.userAgent,
            referer: entry.variant.referer
        )
        defer { source.close() }

        if let key16 = entry.keyBytes {
            serveEncrypted(fd: fd, method: method, rangeHeader: rangeHeader, variantURL: entry.variant.url, key16: key16, source: source)
        } else {
            servePlain(fd: fd, method: method, rangeHeader: rangeHeader, source: source)
        }
    }

    private func serveEncrypted(
        fd: Int32,
        method: String,
        rangeHeader: String?,
        variantURL: String,
        key16: [UInt8],
        source: URLSessionRangeDataSource
    ) {
        let engine = CencStreamEngine(cacheKey: variantURL, key16: key16, planCache: planCache, rawSource: source)
        defer { engine.close() }
        do {
            let plan = try engine.ensurePlanOnly()
            let total = plan.totalLength
            guard total > 0 else {
                sendSimple(fd, status: "502 Bad Gateway")
                return
            }
            let (start, end, isPartial) = parseRange(rangeHeader, total: total)
            guard start >= 0 && start < total && end >= start else {
                sendSimple(fd, status: "416 Range Not Satisfiable", extra: "Content-Range: bytes */\(total)\r\n")
                return
            }
            let contentLen = end - start + 1
            let header = buildVideoResponseHeader(status: isPartial ? "206 Partial Content" : "200 OK", start: start, end: end, total: total, length: contentLen, isPartial: isPartial)
            guard sendAll(fd, Array(header.utf8)) else { return }
            if method == "HEAD" { return }

            _ = try engine.open(position: start, length: contentLen)
            var buf = [UInt8](repeating: 0, count: 64 * 1024)
            var sent: Int64 = 0
            while sent < contentLen {
                let want = Int(min(Int64(buf.count), contentLen - sent))
                let n = try engine.read(into: &buf, offset: 0, length: want)
                if n <= 0 { break }
                if !sendSlice(fd, buf, length: n) { break }
                sent += Int64(n)
            }
        } catch is StreamingNotSupportedError {
            sendSimple(fd, status: "501 Not Implemented")
            onStreamingUnsupported?(variantURL)
        } catch {
            sendSimple(fd, status: "502 Bad Gateway")
        }
    }

    private func servePlain(fd: Int32, method: String, rangeHeader: String?, source: URLSessionRangeDataSource) {
        do {
            let parsedRange = parseInitialRange(rangeHeader)
            let reqStart = parsedRange.start
            let reqLen = parsedRange.length
            let rem = try source.open(offset: reqStart, length: reqLen)
            let total = source.lastTotalLength
            let isPartial = (rangeHeader != nil && source.lastStatusCode == 206) || (reqStart > 0 && source.lastStatusCode == 206)
            var headerLines = "HTTP/1.1 \(isPartial ? "206 Partial Content" : "200 OK")\r\n"
            headerLines += "Content-Type: video/mp4\r\n"
            headerLines += "Accept-Ranges: bytes\r\n"
            headerLines += "Connection: close\r\n"
            if rem > 0 { headerLines += "Content-Length: \(rem)\r\n" }
            if isPartial && total > 0 && rem > 0 {
                headerLines += "Content-Range: bytes \(reqStart)-\(reqStart + rem - 1)/\(total)\r\n"
            }
            headerLines += "\r\n"
            guard sendAll(fd, Array(headerLines.utf8)) else { return }
            if method == "HEAD" { return }

            var buf = [UInt8](repeating: 0, count: 64 * 1024)
            while true {
                let n = try source.read(into: &buf, offset: 0, length: buf.count)
                if n <= 0 { break }
                if !sendSlice(fd, buf, length: n) { break }
            }
        } catch {
            sendSimple(fd, status: "502 Bad Gateway")
        }
    }

    private func buildVideoResponseHeader(status: String, start: Int64, end: Int64, total: Int64, length: Int64, isPartial: Bool) -> String {
        var h = "HTTP/1.1 \(status)\r\n"
        h += "Content-Type: video/mp4\r\n"
        h += "Accept-Ranges: bytes\r\n"
        h += "Content-Length: \(length)\r\n"
        if isPartial {
            h += "Content-Range: bytes \(start)-\(end)/\(total)\r\n"
        }
        h += "Connection: close\r\n\r\n"
        return h
    }

    private func parseInitialRange(_ header: String?) -> (start: Int64, length: Int64) {
        guard let h = header, h.lowercased().hasPrefix("bytes=") else { return (0, -1) }
        let spec = String(h.dropFirst(6)).split(separator: ",", maxSplits: 1)[0].trimmingCharacters(in: .whitespaces)
        let parts = spec.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
        guard parts.count == 2 else { return (0, -1) }
        if let start = Int64(parts[0]) {
            if let end = Int64(parts[1]), end >= start {
                return (start, end - start + 1)
            }
            return (start, -1)
        }
        return (0, -1)
    }

    private func parseRange(_ header: String?, total: Int64) -> (start: Int64, end: Int64, isPartial: Bool) {
        guard let h = header, h.lowercased().hasPrefix("bytes=") else {
            return (0, total - 1, false)
        }
        let spec = String(h.dropFirst(6)).split(separator: ",", maxSplits: 1)[0].trimmingCharacters(in: .whitespaces)
        let parts = spec.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
        guard parts.count == 2 else { return (0, total - 1, false) }
        let sStr = String(parts[0]).trimmingCharacters(in: .whitespaces)
        let eStr = String(parts[1]).trimmingCharacters(in: .whitespaces)
        if sStr.isEmpty {
            if let suffix = Int64(eStr), suffix > 0 {
                let start = max(0, total - suffix)
                return (start, total - 1, true)
            }
            return (0, total - 1, false)
        }
        guard let start = Int64(sStr) else { return (0, total - 1, false) }
        let end = Int64(eStr).map { min($0, total - 1) } ?? (total - 1)
        return (start, end, true)
    }

    private func readHttpHeader(fd: Int32) -> String? {
        var data = Data()
        var buf = [UInt8](repeating: 0, count: 1024)
        let marker = Data([13, 10, 13, 10])
        while data.count < 16_384 {
            let n = Darwin.recv(fd, &buf, buf.count, 0)
            if n <= 0 { break }
            data.append(contentsOf: buf[0..<n])
            if let range = data.range(of: marker) {
                return String(data: data[..<range.lowerBound], encoding: .utf8)
            }
        }
        return nil
    }

    private func sendSimple(_ fd: Int32, status: String, extra: String = "") {
        let resp = "HTTP/1.1 \(status)\r\n\(extra)Content-Length: 0\r\nConnection: close\r\n\r\n"
        _ = sendAll(fd, Array(resp.utf8))
    }

    private func sendAll(_ fd: Int32, _ bytes: [UInt8]) -> Bool {
        sendSlice(fd, bytes, length: bytes.count)
    }

    private func sendSlice(_ fd: Int32, _ bytes: [UInt8], length: Int) -> Bool {
        var sent = 0
        return bytes.withUnsafeBytes { raw in
            guard let base = raw.baseAddress else { return false }
            while sent < length {
                let n = Darwin.send(fd, base.advanced(by: sent), length - sent, 0)
                if n <= 0 { return false }
                sent += n
            }
            return true
        }
    }
}
