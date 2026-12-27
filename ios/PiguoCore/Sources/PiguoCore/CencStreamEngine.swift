// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public protocol RawRangeDataSource: AnyObject {
    /// Opens at `offset` (`length < 0` means to end-of-stream).
    /// Returns remaining readable bytes (> 0) or -1 if unknown.
    func open(offset: Int64, length: Int64) throws -> Int64
    func read(into buffer: inout [UInt8], offset: Int, length: Int) throws -> Int
    func close()
}

public final class CencDecryptionPlan: @unchecked Sendable {
    public let totalLength: Int64
    public let moovOff: Int64
    public let moovPatch: [UInt8]
    public let prefixBytes: [UInt8]?
    public let sampleOffsets: [Int64]
    public let sampleLengths: [Int]
    public let sampleIvs: [UInt8]

    public var moovEnd: Int64 { moovOff + Int64(moovPatch.count) }
    public var prefixEnd: Int64 { prefixBytes.map { Int64($0.count) } ?? -1 }

    public init(
        totalLength: Int64,
        moovOff: Int64,
        moovPatch: [UInt8],
        prefixBytes: [UInt8]?,
        sampleOffsets: [Int64],
        sampleLengths: [Int],
        sampleIvs: [UInt8]
    ) {
        self.totalLength = totalLength
        self.moovOff = moovOff
        self.moovPatch = moovPatch
        self.prefixBytes = prefixBytes
        self.sampleOffsets = sampleOffsets
        self.sampleLengths = sampleLengths
        self.sampleIvs = sampleIvs
    }

    public func decryptInPlace(
        rawPos: Int64,
        buffer: inout [UInt8],
        bufferOff: Int,
        length: Int,
        key16: [UInt8]
    ) throws {
        guard length > 0, !sampleOffsets.isEmpty else { return }
        let endPos = rawPos + Int64(length)
        let lastEnd = sampleOffsets[sampleOffsets.count - 1] + Int64(sampleLengths[sampleLengths.count - 1])
        if endPos <= sampleOffsets[0] || rawPos >= lastEnd { return }

        var idx = findFirstSpanIndex(rawPos)
        var ivScratch = [UInt8](repeating: 0, count: 16)
        var blockScratch = [UInt8](repeating: 0, count: 16)
        var decScratch = [UInt8](repeating: 0, count: 64 * 1024)

        while idx < sampleOffsets.count {
            let sOff = sampleOffsets[idx]
            if sOff >= endPos { break }
            let sEnd = sOff + Int64(sampleLengths[idx])
            let overlapStart = max(rawPos, sOff)
            let overlapEnd = min(endPos, sEnd)
            if overlapEnd > overlapStart {
                let relOffset = overlapStart - sOff
                let count = Int(overlapEnd - overlapStart)
                let bufIdx = bufferOff + Int(overlapStart - rawPos)
                try decryptSpanSlice(
                    buf: &buffer,
                    bufIdx: bufIdx,
                    count: count,
                    spanIdx: idx,
                    relOffset: relOffset,
                    key16: key16,
                    ivScratch: &ivScratch,
                    blockScratch: &blockScratch,
                    decScratch: &decScratch
                )
            }
            idx += 1
        }
    }

    private func findFirstSpanIndex(_ pos: Int64) -> Int {
        var lo = 0
        var hi = sampleOffsets.count
        while lo < hi {
            let mid = (lo + hi) / 2
            if sampleOffsets[mid] <= pos {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        let prev = lo - 1
        if prev >= 0 && sampleOffsets[prev] + Int64(sampleLengths[prev]) > pos {
            return prev
        }
        return lo
    }

    private func decryptSpanSlice(
        buf: inout [UInt8],
        bufIdx: Int,
        count: Int,
        spanIdx: Int,
        relOffset: Int64,
        key16: [UInt8],
        ivScratch: inout [UInt8],
        blockScratch: inout [UInt8],
        decScratch: inout [UInt8]
    ) throws {
        var blockIdx = UInt64(bitPattern: relOffset) >> 4
        let byteInBlock = Int(relOffset & 0xF)
        let ivBase = spanIdx * 16
        var pos = bufIdx
        var rem = count

        if byteInBlock > 0 {
            let headLen = min(16 - byteInBlock, rem)
            Self.fillCounterBe128(sampleIvs, ivBase: ivBase, blockDelta: blockIdx, outIv16: &ivScratch)
            for i in 0..<byteInBlock { blockScratch[i] = 0 }
            for i in 0..<headLen { blockScratch[byteInBlock + i] = buf[pos + i] }
            let totalInput = byteInBlock + headLen
            let produced = blockScratch.withUnsafeBufferPointer { inPtr in
                decScratch.withUnsafeMutableBufferPointer { outPtr in
                    ByteHelpers.aesCtrProcess(key: key16, iv: ivScratch, input: inPtr.baseAddress!, length: totalInput, output: outPtr.baseAddress!)
                }
            }
            guard produced >= totalInput else { throw PiguoError.message("AES-CTR 解密输出截断") }
            for i in 0..<headLen { buf[pos + i] = decScratch[byteInBlock + i] }
            pos += headLen
            rem -= headLen
            blockIdx += 1
        }

        while rem > 0 {
            let chunk = min(rem, decScratch.count)
            let alignedChunk = rem > decScratch.count ? (chunk & ~0xF) : chunk
            Self.fillCounterBe128(sampleIvs, ivBase: ivBase, blockDelta: blockIdx, outIv16: &ivScratch)
            let produced = buf.withUnsafeBufferPointer { inPtr in
                decScratch.withUnsafeMutableBufferPointer { outPtr in
                    ByteHelpers.aesCtrProcess(
                        key: key16,
                        iv: ivScratch,
                        input: inPtr.baseAddress!.advanced(by: pos),
                        length: alignedChunk,
                        output: outPtr.baseAddress!
                    )
                }
            }
            guard produced >= alignedChunk else { throw PiguoError.message("AES-CTR 解密输出截断") }
            for i in 0..<alignedChunk { buf[pos + i] = decScratch[i] }
            pos += alignedChunk
            rem -= alignedChunk
            blockIdx += UInt64(alignedChunk >> 4)
        }
    }

    static func fillCounterBe128(_ baseIvSrc: [UInt8], baseIvOff: Int = 0, ivBase: Int? = nil, blockDelta: UInt64, outIv16: inout [UInt8]) {
        let srcOff = ivBase ?? baseIvOff
        for i in 0..<16 { outIv16[i] = baseIvSrc[srcOff + i] }
        if blockDelta == 0 { return }
        var carry = blockDelta
        var byteIdx = 15
        while byteIdx >= 0 && carry != 0 {
            let cur = UInt64(outIv16[byteIdx])
            let add = carry & 0xFF
            let sum = cur + add
            outIv16[byteIdx] = UInt8(sum & 0xFF)
            carry = (carry >> 8) + (sum >> 8)
            byteIdx -= 1
        }
    }

    static func fromMoovResult(
        moovOff: Int64,
        totalLength: Int64,
        moovPatch: [UInt8],
        spans: [Mp4CencDecryptor.EncryptedSpan],
        prefixBeforeMoov: [UInt8]?
    ) -> CencDecryptionPlan {
        var offsets = [Int64]()
        offsets.reserveCapacity(spans.count)
        var lengths = [Int]()
        lengths.reserveCapacity(spans.count)
        var ivs = [UInt8]()
        ivs.reserveCapacity(spans.count * 16)
        for sp in spans {
            offsets.append(sp.offset)
            lengths.append(sp.length)
            ivs.append(contentsOf: sp.iv16)
        }
        let merged: [UInt8]?
        if let pfx = prefixBeforeMoov, Int64(pfx.count) == moovOff {
            merged = ByteHelpers.concat(pfx, moovPatch)
        } else {
            merged = nil
        }
        return CencDecryptionPlan(
            totalLength: totalLength,
            moovOff: moovOff,
            moovPatch: moovPatch,
            prefixBytes: merged,
            sampleOffsets: offsets,
            sampleLengths: lengths,
            sampleIvs: ivs
        )
    }
}

public final class CencPlanCache: @unchecked Sendable {
    private let maxEntries: Int
    private let lock = NSLock()
    private var order: [String] = []
    private var map: [String: CencDecryptionPlan] = [:]

    public init(maxEntries: Int = 24) {
        self.maxEntries = maxEntries
    }

    public func get(_ key: String) -> CencDecryptionPlan? {
        lock.lock()
        defer { lock.unlock() }
        guard let plan = map[key] else { return nil }
        if let idx = order.firstIndex(of: key) {
            order.remove(at: idx)
            order.append(key)
        }
        return plan
    }

    public func put(_ key: String, plan: CencDecryptionPlan) {
        guard !key.isEmpty else { return }
        lock.lock()
        map[key] = plan
        order.removeAll { $0 == key }
        order.append(key)
        while order.count > maxEntries {
            let evicted = order.removeFirst()
            map.removeValue(forKey: evicted)
        }
        lock.unlock()
    }

    public func clear() {
        lock.lock()
        map.removeAll()
        order.removeAll()
        lock.unlock()
    }
}

public final class CencStreamEngine {
    private static let maxHeaderBoxSteps = 64
    private static let smallPrefixLimit: Int64 = 256
    private static let drainBoxLimit: Int64 = 256 * 1024

    private let cacheKey: String
    private let key16: [UInt8]
    private let planCache: CencPlanCache
    private let rawSource: RawRangeDataSource

    private var activePlan: CencDecryptionPlan?
    private var curPos: Int64 = 0
    private var bytesRemaining: Int64 = 0
    private var rawOpened = false
    private var rawCursor: Int64 = -1
    private var drainScratch = [UInt8](repeating: 0, count: 64 * 1024)

    public init(cacheKey: String, key16: [UInt8], planCache: CencPlanCache, rawSource: RawRangeDataSource) {
        self.cacheKey = cacheKey
        self.key16 = key16
        self.planCache = planCache
        self.rawSource = rawSource
    }

    public func open(position: Int64, length: Int64 = -1) throws -> Int64 {
        guard position >= 0 else { throw PiguoError.message("position 必须非负") }
        closeRawQuietly()
        let plan = try ensurePlan()
        activePlan = plan

        if position >= plan.totalLength {
            curPos = position
            bytesRemaining = 0
            return 0
        }
        let avail = plan.totalLength - position
        let resolvedRem = length < 0 ? avail : min(length, avail)
        curPos = position
        bytesRemaining = resolvedRem

        if !isInMemoryRegion(plan, position) {
            try ensureRawAt(position)
        }
        return resolvedRem
    }

    public func read(into buffer: inout [UInt8], offset: Int = 0, length: Int) throws -> Int {
        if length == 0 { return 0 }
        guard bytesRemaining > 0, let plan = activePlan, curPos < plan.totalLength else { return -1 }
        let maxToRead = Int(min(Int64(length), bytesRemaining, plan.totalLength - curPos))
        if maxToRead <= 0 { return -1 }

        if let pfx = plan.prefixBytes, curPos < plan.prefixEnd {
            let take = Int(min(Int64(maxToRead), plan.prefixEnd - curPos))
            let start = Int(curPos)
            for i in 0..<take { buffer[offset + i] = pfx[start + i] }
            curPos += Int64(take)
            bytesRemaining -= Int64(take)
            return take
        }
        if curPos >= plan.moovOff && curPos < plan.moovEnd {
            let take = Int(min(Int64(maxToRead), plan.moovEnd - curPos))
            let start = Int(curPos - plan.moovOff)
            for i in 0..<take { buffer[offset + i] = plan.moovPatch[start + i] }
            curPos += Int64(take)
            bytesRemaining -= Int64(take)
            return take
        }
        let rawLimit = curPos < plan.moovOff ? Int(min(Int64(maxToRead), plan.moovOff - curPos)) : maxToRead
        try ensureRawAt(curPos)
        let n = try rawSource.read(into: &buffer, offset: offset, length: rawLimit)
        if n <= 0 {
            bytesRemaining = 0
            return -1
        }
        rawCursor += Int64(n)
        try plan.decryptInPlace(rawPos: curPos, buffer: &buffer, bufferOff: offset, length: n, key16: key16)
        curPos += Int64(n)
        bytesRemaining -= Int64(n)
        return n
    }

    public func close() {
        bytesRemaining = 0
        closeRawQuietly()
    }

    public func ensurePlanOnly() throws -> CencDecryptionPlan {
        let plan = try ensurePlan()
        closeRawQuietly()
        return plan
    }

    private func isInMemoryRegion(_ plan: CencDecryptionPlan, _ pos: Int64) -> Bool {
        if plan.prefixBytes != nil && pos < plan.prefixEnd { return true }
        return pos >= plan.moovOff && pos < plan.moovEnd
    }

    private func ensureRawAt(_ pos: Int64) throws {
        if rawOpened && rawCursor == pos { return }
        closeRawQuietly()
        let rem = try rawSource.open(offset: pos, length: -1)
        if pos > 0 && rem <= 0 {
            rawSource.close()
            throw StreamingNotSupportedError("CDN 不支持 Range 分片读取 (offset=\(pos))")
        }
        rawOpened = true
        rawCursor = pos
    }

    private func closeRawQuietly() {
        if rawOpened {
            rawOpened = false
            rawCursor = -1
            rawSource.close()
        }
    }

    private func ensurePlan() throws -> CencDecryptionPlan {
        if let cached = planCache.get(cacheKey) { return cached }
        let rem0 = try rawSource.open(offset: 0, length: -1)
        if rem0 <= 0 {
            rawSource.close()
            throw StreamingNotSupportedError("服务器未返回内容长度，无法流式解密")
        }
        rawOpened = true
        rawCursor = 0
        let totalLen = rem0
        var hdrBuf = [UInt8](repeating: 0, count: 16)
        var prefixBytes: [UInt8] = []
        var prefixContiguous = true
        var boxOff: Int64 = 0
        var steps = 0

        while boxOff + 8 <= totalLen && steps < Self.maxHeaderBoxSteps {
            steps += 1
            let gotHdr = try readFullyInto(&hdrBuf, offset: 0, length: 8)
            if !gotHdr { break }
            var size = Mp4CencDecryptor.readU32(hdrBuf, 0)
            let typ = Mp4CencDecryptor.asciiType(hdrBuf, 4)
            var hdr = 8
            if size == 1 {
                if boxOff + 16 > totalLen { break }
                let gotExt = try readFullyInto(&hdrBuf, offset: 8, length: 8)
                if !gotExt { break }
                size = Mp4CencDecryptor.readU64(hdrBuf, 8)
                hdr = 16
            } else if size == 0 {
                size = totalLen - boxOff
            }
            if size < Int64(hdr) || boxOff + size > totalLen { break }

            if typ == "moov" {
                guard size >= 16 && size <= Mp4CencDecryptor.maxHeaderMoovBytes else {
                    closeRawQuietly()
                    throw PiguoError.message("MP4 moov 大小异常: \(size)")
                }
                var moovBytes = [UInt8](repeating: 0, count: Int(size))
                moovBytes.replaceSubrange(0..<hdr, with: hdrBuf[0..<hdr])
                let gotMoov = try readFullyInto(&moovBytes, offset: hdr, length: moovBytes.count - hdr)
                if !gotMoov {
                    closeRawQuietly()
                    throw PiguoError.message("读取 MP4 moov 索引意外结束")
                }
                let built = try Mp4CencDecryptor.buildStreamingMoovPlan(moovBytes: moovBytes, moovOff: boxOff, totalLength: totalLen)
                let pfx = (prefixContiguous && Int64(prefixBytes.count) == boxOff) ? prefixBytes : nil
                let plan = CencDecryptionPlan.fromMoovResult(
                    moovOff: built.moovOff,
                    totalLength: built.totalLength,
                    moovPatch: built.moovPatch,
                    spans: built.spans,
                    prefixBeforeMoov: pfx
                )
                planCache.put(cacheKey, plan: plan)
                return plan
            }

            let bodyLen = size - Int64(hdr)
            if size > Self.drainBoxLimit {
                closeRawQuietly()
                let tailPlan = try scanTailMoovPlan(startOff: boxOff + size, totalLen: totalLen)
                planCache.put(cacheKey, plan: tailPlan)
                return tailPlan
            }
            if prefixContiguous && boxOff + size <= Self.smallPrefixLimit {
                var body = [UInt8](repeating: 0, count: Int(bodyLen))
                let gotBody = try readFullyInto(&body, offset: 0, length: body.count)
                if !gotBody { break }
                prefixBytes.append(contentsOf: hdrBuf[0..<hdr])
                prefixBytes.append(contentsOf: body)
            } else {
                prefixContiguous = false
                let drained = try drainExact(bodyLen)
                if !drained { break }
            }
            boxOff += size
        }

        closeRawQuietly()
        throw StreamingNotSupportedError("未找到可用的 MP4 moov 盒")
    }

    private func scanTailMoovPlan(startOff: Int64, totalLen: Int64) throws -> CencDecryptionPlan {
        var scanOff = startOff
        var steps = 0
        var hdrBuf = [UInt8](repeating: 0, count: 16)
        while scanOff + 8 <= totalLen && steps < Self.maxHeaderBoxSteps {
            steps += 1
            let probeLen = min(16, totalLen - scanOff)
            let rem = try rawSource.open(offset: scanOff, length: probeLen)
            if rem <= 0 {
                rawSource.close()
                throw StreamingNotSupportedError("CDN 不支持 Range 探测 tail moov")
            }
            rawOpened = true
            rawCursor = scanOff
            let ok = try readFullyInto(&hdrBuf, offset: 0, length: Int(min(8, probeLen)))
            var hdr = 8
            var size = ok ? Mp4CencDecryptor.readU32(hdrBuf, 0) : 0
            let typ = ok ? Mp4CencDecryptor.asciiType(hdrBuf, 4) : ""
            if ok && size == 1 && probeLen >= 16 {
                let gotExtTail = try readFullyInto(&hdrBuf, offset: 8, length: 8)
                if !gotExtTail {
                    closeRawQuietly(); break
                }
                size = Mp4CencDecryptor.readU64(hdrBuf, 8)
                hdr = 16
            } else if ok && size == 0 {
                size = totalLen - scanOff
            }
            closeRawQuietly()
            if !ok || size < Int64(hdr) || scanOff + size > totalLen { break }

            if typ == "moov" {
                guard size >= 16 && size <= Mp4CencDecryptor.maxHeaderMoovBytes else {
                    throw PiguoError.message("MP4 moov 大小异常: \(size)")
                }
                let moovRem = try rawSource.open(offset: scanOff, length: size)
                if moovRem < size {
                    rawSource.close()
                    throw StreamingNotSupportedError("CDN 无法完整返回 tail moov")
                }
                rawOpened = true
                rawCursor = scanOff
                var moovBytes = [UInt8](repeating: 0, count: Int(size))
                let readOk = try readFullyInto(&moovBytes, offset: 0, length: moovBytes.count)
                closeRawQuietly()
                if !readOk { throw PiguoError.message("读取 tail moov 索引意外结束") }
                let built = try Mp4CencDecryptor.buildStreamingMoovPlan(moovBytes: moovBytes, moovOff: scanOff, totalLength: totalLen)
                return CencDecryptionPlan.fromMoovResult(
                    moovOff: built.moovOff,
                    totalLength: built.totalLength,
                    moovPatch: built.moovPatch,
                    spans: built.spans,
                    prefixBeforeMoov: nil
                )
            }
            scanOff += size
        }
        throw StreamingNotSupportedError("未找到后置 MP4 moov 盒")
    }

    private func readFullyInto(_ dst: inout [UInt8], offset: Int, length: Int) throws -> Bool {
        var done = 0
        while done < length {
            let n = try rawSource.read(into: &dst, offset: offset + done, length: length - done)
            if n <= 0 { return false }
            rawCursor += Int64(n)
            done += n
        }
        return true
    }

    private func drainExact(_ len: Int64) throws -> Bool {
        var rem = len
        while rem > 0 {
            let want = Int(min(rem, Int64(drainScratch.count)))
            let n = try rawSource.read(into: &drainScratch, offset: 0, length: want)
            if n <= 0 { return false }
            rawCursor += Int64(n)
            rem -= Int64(n)
        }
        return true
    }
}
