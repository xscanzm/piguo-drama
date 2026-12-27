// SPDX-License-Identifier: GPL-3.0-only
// Streaming constant-memory CENC-AES-CTR MP4 sample decryptor & moov box rebuilder.
import Foundation

public enum Mp4CencDecryptor {
    private static let containerTypes: Set<String> = ["moov", "trak", "mdia", "minf", "stbl", "edts", "dinf", "udta", "meta"]
    private static let prunedTypes: Set<String> = ["senc", "saio", "saiz", "sgpd", "sbgp"]

    public static let maxHeaderMoovBytes: Int64 = 32 * 1024 * 1024
    private static let maxTableEntries = 2_000_000
    private static let streamBufferSize = 64 * 1024

    struct TopBox {
        let typ: String
        let off: Int64
        let size: Int64
        let hdr: Int
    }

    final class Mp4Box {
        let typ: String
        let off: Int
        let size: Int
        let hdr: Int
        let children: [Mp4Box]?
        init(typ: String, off: Int, size: Int, hdr: Int, children: [Mp4Box]?) {
            self.typ = typ; self.off = off; self.size = size; self.hdr = hdr; self.children = children
        }
    }

    public struct EncryptedSpan: Sendable {
        public let offset: Int64
        public let length: Int
        public let iv16: [UInt8]
    }

    struct ExtractedSpansResult {
        let spans: [EncryptedSpan]
        let sawEncryptedEntry: Bool
        let hasMvex: Bool
    }

    public struct StreamingMoovBuildResult: Sendable {
        public let moovOff: Int64
        public let totalLength: Int64
        public let moovPatch: [UInt8]
        public let spans: [EncryptedSpan]
    }

    @inline(__always)
    static func readU32(_ data: [UInt8], _ off: Int) -> Int64 {
        Int64(ByteHelpers.readUInt32BE(data, off))
    }

    @inline(__always)
    static func readU64(_ data: [UInt8], _ off: Int) -> Int64 {
        Int64(bitPattern: ByteHelpers.readUInt64BE(data, off))
    }

    @inline(__always)
    static func writeU32(_ data: inout [UInt8], _ off: Int, _ value: Int64) {
        ByteHelpers.writeUInt32BE(&data, off, UInt32(truncatingIfNeeded: value))
    }

    @inline(__always)
    static func writeU64(_ data: inout [UInt8], _ off: Int, _ value: Int64) {
        ByteHelpers.writeUInt64BE(&data, off, UInt64(bitPattern: value))
    }

    @inline(__always)
    static func asciiType(_ data: [UInt8], _ off: Int) -> String {
        String(bytes: data[off..<(off + 4)], encoding: .isoLatin1) ?? ""
    }

    private protocol RandomReader {
        var length: Int64 { get }
        func readAt(offset: Int64, count: Int) throws -> [UInt8]
    }

    private final class ByteArrayReader: RandomReader {
        let data: [UInt8]
        var length: Int64 { Int64(data.count) }
        init(_ data: [UInt8]) { self.data = data }
        func readAt(offset: Int64, count: Int) throws -> [UInt8] {
            let s = Int(offset)
            let e = s + count
            guard s >= 0 && e <= data.count else { throw PiguoError.message("MP4 数据越界") }
            return Array(data[s..<e])
        }
    }

    private final class FileHandleReader: RandomReader {
        let handle: FileHandle
        let length: Int64
        init(_ handle: FileHandle) throws {
            self.handle = handle
            let end = try handle.seekToEnd()
            self.length = Int64(end)
        }
        func readAt(offset: Int64, count: Int) throws -> [UInt8] {
            try handle.seek(toOffset: UInt64(offset))
            guard let data = try handle.read(upToCount: count), data.count == count else {
                throw PiguoError.message("MP4 文件读取意外结束")
            }
            return Array(data)
        }
    }

    private static func scanTopBoxes(_ reader: RandomReader) throws -> [TopBox] {
        let total = reader.length
        var boxes: [TopBox] = []
        var off: Int64 = 0
        while off + 8 <= total {
            let hdr8 = try reader.readAt(offset: off, count: 8)
            var size = readU32(hdr8, 0)
            let typ = asciiType(hdr8, 4)
            var hdr = 8
            if size == 1 {
                if off + 16 > total { break }
                let ext = try reader.readAt(offset: off + 8, count: 8)
                size = readU64(ext, 0)
                hdr = 16
            } else if size == 0 {
                size = total - off
            }
            if size < Int64(hdr) || off + size > total { break }
            boxes.append(TopBox(typ: typ, off: off, size: size, hdr: hdr))
            off += size
        }
        return boxes
    }

    static func parseBoxes(_ data: [UInt8], start: Int, end: Int) -> [Mp4Box] {
        var boxes: [Mp4Box] = []
        var off = start
        while off + 8 <= end {
            var size = readU32(data, off)
            let typ = asciiType(data, off + 4)
            var hdr = 8
            if size == 1 {
                if off + 16 > end { break }
                size = readU64(data, off + 8)
                hdr = 16
            } else if size == 0 {
                size = Int64(end - off)
            }
            if size < Int64(hdr) || size > Int64(end - off) { break }
            let sz = Int(size)
            let children = containerTypes.contains(typ) ? parseBoxes(data, start: off + hdr, end: off + sz) : nil
            boxes.append(Mp4Box(typ: typ, off: off, size: sz, hdr: hdr, children: children))
            off += sz
        }
        return boxes
    }

    private static func walkBoxes(_ boxes: [Mp4Box], _ out: inout [Mp4Box]) {
        for b in boxes {
            if let ch = b.children { walkBoxes(ch, &out) }
            out.append(b)
        }
    }

    private static func walkChildren(_ box: Mp4Box, _ out: inout [Mp4Box]) {
        for c in box.children ?? [] {
            out.append(c)
            walkChildren(c, &out)
        }
    }

    private static func clonePruned(_ box: Mp4Box) -> Mp4Box {
        let pruned = box.children?.filter { !prunedTypes.contains($0.typ) }.map { clonePruned($0) }
        return Mp4Box(typ: box.typ, off: box.off, size: box.size, hdr: box.hdr, children: pruned)
    }

    static func extractSpansWithFlags(_ moovBytes: [UInt8], _ moovTree: [Mp4Box], totalFileLen: Int64) throws -> ExtractedSpansResult {
        var allBoxes: [Mp4Box] = []
        walkBoxes(moovTree, &allBoxes)
        let hasMvex = allBoxes.contains { $0.typ == "mvex" }
        var sawEncryptedEntry = false
        for b in allBoxes where b.typ == "stsd" && b.size >= 16 {
            let count = min(max(Int(readU32(moovBytes, b.off + 12)), 0), 1024)
            var p = b.off + 16
            let stsdEnd = b.off + b.size
            for _ in 0..<count {
                if p + 8 > stsdEnd { break }
                let esize = readU32(moovBytes, p)
                if esize < 8 || Int64(p) + esize > Int64(stsdEnd) { break }
                let etyp = asciiType(moovBytes, p + 4)
                if etyp == "encv" || etyp == "enca" {
                    sawEncryptedEntry = true
                    break
                }
                p += Int(esize)
            }
        }

        let stbls = allBoxes.filter { $0.typ == "stbl" }
        var spans: [EncryptedSpan] = []

        for stbl in stbls {
            guard let children = stbl.children,
                  let stsz = children.first(where: { $0.typ == "stsz" }),
                  let stsc = children.first(where: { $0.typ == "stsc" }),
                  let senc = children.first(where: { $0.typ == "senc" }) else { continue }
            let stco = children.first(where: { $0.typ == "stco" })
            let co64 = children.first(where: { $0.typ == "co64" })
            if stco == nil && co64 == nil { continue }
            if stsz.size < 20 { continue }

            let ss = readU32(moovBytes, stsz.off + 12)
            let nLong = readU32(moovBytes, stsz.off + 16)
            guard (0...Int64(maxTableEntries)).contains(nLong) else { throw PiguoError.message("MP4 stsz 条目数异常") }
            let n = Int(nLong)
            if ss == 0 {
                guard 20 + nLong * 4 <= Int64(stsz.size) else { throw PiguoError.message("MP4 stsz 数据截断") }
            }
            var sizes = [Int](repeating: 0, count: n)
            for i in 0..<n {
                let rawSz = ss == 0 ? readU32(moovBytes, stsz.off + 20 + i * 4) : ss
                guard rawSz >= 0 && rawSz <= Int64(Int.max) else { throw PiguoError.message("MP4 sample 大小异常") }
                sizes[i] = Int(rawSz)
            }

            let chunkOffs: [Int64]
            if let stco {
                if stco.size < 16 { continue }
                let ncLong = readU32(moovBytes, stco.off + 12)
                guard (0...Int64(maxTableEntries)).contains(ncLong), 16 + ncLong * 4 <= Int64(stco.size) else {
                    throw PiguoError.message("MP4 stco 数据异常")
                }
                chunkOffs = (0..<Int(ncLong)).map { i in readU32(moovBytes, stco.off + 16 + i * 4) }
            } else {
                let c64 = co64!
                if c64.size < 16 { continue }
                let ncLong = readU32(moovBytes, c64.off + 12)
                guard (0...Int64(maxTableEntries)).contains(ncLong), 16 + ncLong * 8 <= Int64(c64.size) else {
                    throw PiguoError.message("MP4 co64 数据异常")
                }
                chunkOffs = (0..<Int(ncLong)).map { i in readU64(moovBytes, c64.off + 16 + i * 8) }
            }
            let nc = chunkOffs.count

            if stsc.size < 16 { continue }
            let nsLong = readU32(moovBytes, stsc.off + 12)
            guard (0...Int64(maxTableEntries)).contains(nsLong), 16 + nsLong * 12 <= Int64(stsc.size) else {
                throw PiguoError.message("MP4 stsc 数据异常")
            }
            let ns = Int(nsLong)
            var stscFirst = [Int](repeating: 0, count: ns)
            var stscSpc = [Int](repeating: 0, count: ns)
            for i in 0..<ns {
                let fc = readU32(moovBytes, stsc.off + 16 + i * 12)
                let spc = readU32(moovBytes, stsc.off + 20 + i * 12)
                guard (1...Int64(Int.max)).contains(fc), (0...Int64(maxTableEntries)).contains(spc) else {
                    throw PiguoError.message("MP4 stsc 索引异常")
                }
                stscFirst[i] = Int(fc)
                stscSpc[i] = Int(spc)
            }

            if senc.size < 16 { continue }
            let sencFlags = readU32(moovBytes, senc.off + 8) & 0xFFFFFF
            if (sencFlags & 0x02) != 0 {
                throw StreamingNotSupportedError("暂不支持 subsample 加密片源")
            }
            let scLong = readU32(moovBytes, senc.off + 12)
            guard (0...Int64(maxTableEntries)).contains(scLong) else { throw PiguoError.message("MP4 senc 条目数异常") }
            let sc = Int(scLong)
            let sencPayload = senc.size - 16
            let ivSize = (sc > 0 && Int64(sencPayload) >= scLong * 16) ? 16 : 8

            var chunkSpc = [Int](repeating: 1, count: nc)
            for i in 0..<ns {
                let fc = stscFirst[i]
                let spc = stscSpc[i]
                let nxt = i + 1 < ns ? stscFirst[i + 1] : (nc + 1)
                let startCi = max(0, fc - 1)
                let endCi = min(nxt - 1, nc)
                if startCi < endCi {
                    for ci in startCi..<endCi { chunkSpc[ci] = spc }
                }
            }

            var sampleOffs = [Int64](repeating: 0, count: n)
            var si = 0
            for ci in 0..<nc {
                var off = chunkOffs[ci]
                let spc = chunkSpc[ci]
                for _ in 0..<spc {
                    if si >= n { break }
                    sampleOffs[si] = off
                    off += Int64(sizes[si])
                    si += 1
                }
            }

            let count = min(si, sc)
            guard Int64(count) * Int64(ivSize) <= Int64(sencPayload) else {
                throw PiguoError.message("MP4 senc 数据截断")
            }
            for i in 0..<count {
                let off = sampleOffs[i]
                let sz = sizes[i]
                if off < 0 || sz <= 0 || off + Int64(sz) > totalFileLen { continue }
                var ivBuf = [UInt8](repeating: 0, count: 16)
                let srcStart = senc.off + 16 + i * ivSize
                ivBuf.replaceSubrange(0..<ivSize, with: moovBytes[srcStart..<(srcStart + ivSize)])
                spans.append(EncryptedSpan(offset: off, length: sz, iv16: ivBuf))
            }
        }

        spans.sort { $0.offset < $1.offset }
        return ExtractedSpansResult(spans: spans, sawEncryptedEntry: sawEncryptedEntry, hasMvex: hasMvex)
    }

    private static func rebuildMoov(
        moovBytes: inout [UInt8],
        moovFileOff: Int64,
        moovFileSize: Int64,
        moovTree: [Mp4Box],
        shiftChunkOffsets: Bool
    ) throws -> [UInt8] {
        guard let moovBox = moovTree.first(where: { $0.typ == "moov" }) else {
            throw PiguoError.message("MP4 缺少 moov box")
        }
        let tree = clonePruned(moovBox)
        var all: [Mp4Box] = []
        walkChildren(tree, &all)

        var patches: [Int: [UInt8]] = [:]
        for b in all where b.typ == "stsd" {
            guard b.size >= 16 else { throw PiguoError.message("MP4 stsd 头部截断") }
            let content = b.off + 8
            let countLong = readU32(moovBytes, content + 4)
            guard (0...1024).contains(countLong) else { throw PiguoError.message("MP4 stsd 条目数异常") }
            var p = content + 8
            let stsdEnd = b.off + b.size
            var entries: [[UInt8]] = []
            for _ in 0..<Int(countLong) {
                guard p + 8 <= stsdEnd else { throw PiguoError.message("MP4 stsd sample entry 越界") }
                let esizeLong = readU32(moovBytes, p)
                guard esizeLong >= 8 && Int64(p) + esizeLong <= Int64(stsdEnd) else {
                    throw PiguoError.message("MP4 stsd entry 大小异常")
                }
                let esize = Int(esizeLong)
                let etyp = asciiType(moovBytes, p + 4)
                if etyp == "encv" || etyp == "enca" {
                    let hdrSize = etyp == "encv" ? 78 : 28
                    guard 8 + hdrSize <= esize else { throw PiguoError.message("MP4 加密 sample entry 截断") }
                    let children = parseBoxes(moovBytes, start: p + 8 + hdrSize, end: p + esize)
                    var newType = "mp4a"
                    if etyp == "encv" {
                        let sinf = children.first(where: { $0.typ == "sinf" })
                        let frma = sinf.flatMap { parseBoxes(moovBytes, start: $0.off + $0.hdr, end: $0.off + $0.size).first(where: { $0.typ == "frma" }) }
                        let original = frma.flatMap { $0.size == $0.hdr + 4 ? asciiType(moovBytes, $0.off + $0.hdr) : nil }
                        let hasAvc = children.contains { $0.typ == "avcC" }
                        let hasHevc = children.contains { $0.typ == "hvcC" }
                        if let orig = original {
                            newType = orig
                        } else if hasAvc && !hasHevc {
                            newType = "avc1"
                        } else if hasHevc && !hasAvc {
                            newType = "hvc1"
                        } else {
                            throw PiguoError.message("无法确定加密视频的原始编码")
                        }
                        guard ["avc1", "avc3", "hvc1", "hev1"].contains(newType) else {
                            throw PiguoError.message("不支持的视频编码: \(newType)")
                        }
                    }
                    var entry = [UInt8](repeating: 0, count: 8 + hdrSize)
                    let tb = Array(newType.utf8)
                    entry.replaceSubrange(4..<8, with: tb[0..<4])
                    entry.replaceSubrange(8..<(8 + hdrSize), with: moovBytes[(p + 8)..<(p + 8 + hdrSize)])
                    var extra: [UInt8] = []
                    for ch in children where ch.typ != "sinf" {
                        extra.append(contentsOf: moovBytes[ch.off..<(ch.off + ch.size)])
                    }
                    var fullEntry = ByteHelpers.concat(entry, extra)
                    writeU32(&fullEntry, 0, Int64(fullEntry.count))
                    entries.append(fullEntry)
                } else {
                    entries.append(Array(moovBytes[p..<(p + esize)]))
                }
                p += esize
            }
            var stsdHdr = Array(moovBytes[b.off..<(b.off + 16)])
            writeU32(&stsdHdr, 12, Int64(entries.count))
            var fullStsd = ByteHelpers.concatList([stsdHdr] + entries)
            writeU32(&fullStsd, 0, Int64(fullStsd.count))
            patches[b.off] = fullStsd
        }

        func serialize(_ box: Mp4Box, source: [UInt8]) -> [UInt8] {
            guard let ch = box.children else {
                return patches[box.off] ?? Array(source[box.off..<(box.off + box.size)])
            }
            var body: [UInt8] = []
            for c in ch { body.append(contentsOf: serialize(c, source: source)) }
            var hdrb = Array(source[box.off..<(box.off + box.hdr)])
            if box.hdr == 8 {
                writeU32(&hdrb, 0, Int64(8 + body.count))
            } else {
                writeU32(&hdrb, 0, 1)
                writeU64(&hdrb, 8, Int64(16 + body.count))
            }
            return ByteHelpers.concat(hdrb, body)
        }

        let first = serialize(tree, source: moovBytes)
        if !shiftChunkOffsets {
            return first
        }
        let delta = moovFileSize - Int64(first.count)
        let moovEnd = moovFileOff + moovFileSize
        for b in all {
            if b.typ == "stco" && b.size >= 16 {
                let nc = Int(readU32(moovBytes, b.off + 12))
                if 16 + Int64(nc) * 4 <= Int64(b.size) {
                    for i in 0..<nc {
                        let v = readU32(moovBytes, b.off + 16 + i * 4)
                        if v >= moovEnd && v >= delta {
                            writeU32(&moovBytes, b.off + 16 + i * 4, v - delta)
                        }
                    }
                }
            } else if b.typ == "co64" && b.size >= 16 {
                let nc = Int(readU32(moovBytes, b.off + 12))
                if 16 + Int64(nc) * 8 <= Int64(b.size) {
                    for i in 0..<nc {
                        let v = readU64(moovBytes, b.off + 16 + i * 8)
                        if v >= moovEnd && v >= delta {
                            writeU64(&moovBytes, b.off + 16 + i * 8, v - delta)
                        }
                    }
                }
            }
        }
        return serialize(tree, source: moovBytes)
    }

    public static func buildStreamingMoovPlan(
        moovBytes: [UInt8],
        moovOff: Int64,
        totalLength: Int64
    ) throws -> StreamingMoovBuildResult {
        guard Int64(moovBytes.count) >= 16 && Int64(moovBytes.count) <= maxHeaderMoovBytes else {
            throw PiguoError.message("MP4 moov 大小异常: \(moovBytes.count)")
        }
        let moovTree = parseBoxes(moovBytes, start: 0, end: moovBytes.count)
        let extracted = try extractSpansWithFlags(moovBytes, moovTree, totalFileLen: totalLength)
        if extracted.hasMvex {
            throw StreamingNotSupportedError("暂不支持分段 fMP4 流式解密")
        }
        if extracted.sawEncryptedEntry && extracted.spans.isEmpty {
            throw StreamingNotSupportedError("MP4 缺少可用 CENC 样本索引")
        }
        var mutableMoov = moovBytes
        let rebuilt = try rebuildMoov(
            moovBytes: &mutableMoov,
            moovFileOff: moovOff,
            moovFileSize: Int64(moovBytes.count),
            moovTree: moovTree,
            shiftChunkOffsets: false
        )
        let delta = moovBytes.count - rebuilt.count
        let moovPatch: [UInt8]
        if delta == 0 {
            moovPatch = rebuilt
        } else if delta >= 8 {
            var padded = [UInt8](repeating: 0, count: moovBytes.count)
            padded.replaceSubrange(0..<rebuilt.count, with: rebuilt)
            writeU32(&padded, rebuilt.count, Int64(delta))
            padded[rebuilt.count + 4] = UInt8(ascii: "f")
            padded[rebuilt.count + 5] = UInt8(ascii: "r")
            padded[rebuilt.count + 6] = UInt8(ascii: "e")
            padded[rebuilt.count + 7] = UInt8(ascii: "e")
            moovPatch = padded
        } else {
            throw StreamingNotSupportedError("MP4 moov 差值无法原位对齐: \(delta)")
        }
        return StreamingMoovBuildResult(
            moovOff: moovOff,
            totalLength: totalLength,
            moovPatch: moovPatch,
            spans: extracted.spans
        )
    }

    private static func decryptStreamed(_ reader: RandomReader, key16: [UInt8], writeChunk: ([UInt8]) throws -> Void) throws {
        let total = reader.length
        let topBoxes = try scanTopBoxes(reader)
        guard let moovBox = topBoxes.first(where: { $0.typ == "moov" }) else {
            throw PiguoError.message("MP4 中未找到 moov box")
        }
        guard moovBox.size >= 16 && moovBox.size <= maxHeaderMoovBytes else {
            throw PiguoError.message("MP4 moov 大小异常")
        }
        var moovBytes = try reader.readAt(offset: moovBox.off, count: Int(moovBox.size))
        let moovTree = parseBoxes(moovBytes, start: 0, end: moovBytes.count)
        let spans = try extractSpansWithFlags(moovBytes, moovTree, totalFileLen: total).spans
        let newMoov = try rebuildMoov(
            moovBytes: &moovBytes,
            moovFileOff: moovBox.off,
            moovFileSize: moovBox.size,
            moovTree: moovTree,
            shiftChunkOffsets: true
        )

        func copyPlain(start: Int64, end: Int64) throws {
            var pos = start
            while pos < end {
                let chunk = Int(min(Int64(streamBufferSize), end - pos))
                let data = try reader.readAt(offset: pos, count: chunk)
                try writeChunk(data)
                pos += Int64(chunk)
            }
        }

        var spanIdx = 0
        for box in topBoxes {
            if box.typ == "moov" {
                try writeChunk(newMoov)
                let boxEnd = box.off + box.size
                while spanIdx < spans.count && spans[spanIdx].offset < boxEnd {
                    spanIdx += 1
                }
                continue
            }
            var cursor = box.off
            let boxEnd = box.off + box.size
            while spanIdx < spans.count && spans[spanIdx].offset < boxEnd {
                let span = spans[spanIdx]
                if span.offset + Int64(span.length) <= cursor {
                    spanIdx += 1
                    continue
                }
                let effStart = max(cursor, span.offset)
                if effStart > cursor {
                    try copyPlain(start: cursor, end: effStart)
                    cursor = effStart
                }
                let effEnd = min(boxEnd, span.offset + Int64(span.length))
                if effStart == span.offset && effEnd == span.offset + Int64(span.length) {
                    let enc = try reader.readAt(offset: effStart, count: span.length)
                    let dec = ByteHelpers.aesCtrBytes(key: key16, iv: span.iv16, data: enc)
                    guard dec.count == span.length else { throw PiguoError.message("AES-CTR 解密输出截断") }
                    try writeChunk(dec)
                    cursor = effEnd
                }
                spanIdx += 1
            }
            if cursor < boxEnd {
                try copyPlain(start: cursor, end: boxEnd)
            }
        }
    }

    public static func decryptBytes(_ data: [UInt8], key16: [UInt8]) throws -> [UInt8] {
        var out = [UInt8]()
        out.reserveCapacity(data.count)
        try decryptStreamed(ByteArrayReader(data), key16: key16) { chunk in
            out.append(contentsOf: chunk)
        }
        return out
    }

    public static func decryptFile(inputURL: URL, outputURL: URL, key16: [UInt8]) throws {
        try FileManager.default.createDirectory(at: outputURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        FileManager.default.createFile(atPath: outputURL.path, contents: nil)
        let inHandle = try FileHandle(forReadingFrom: inputURL)
        defer { try? inHandle.close() }
        let outHandle = try FileHandle(forWritingTo: outputURL)
        defer { try? outHandle.close() }
        let reader = try FileHandleReader(inHandle)
        try decryptStreamed(reader, key16: key16) { chunk in
            outHandle.write(Data(chunk))
        }
    }
}
