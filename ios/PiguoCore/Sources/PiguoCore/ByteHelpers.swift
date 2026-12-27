// SPDX-License-Identifier: GPL-3.0-only
import CommonCrypto
import CryptoKit
import Foundation
import Security
import zlib

public enum ByteHelpers {
    public static func randomBytes(_ count: Int) -> [UInt8] {
        guard count > 0 else { return [] }
        var bytes = [UInt8](repeating: 0, count: count)
        let status = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
        if status != errSecSuccess {
            var rng = SystemRandomNumberGenerator()
            for i in 0..<count {
                bytes[i] = UInt8.random(in: 0...255, using: &rng)
            }
        }
        return bytes
    }

    public static func randomUInt32() -> UInt32 {
        let b = randomBytes(4)
        return (UInt32(b[0]) << 24) | (UInt32(b[1]) << 16) | (UInt32(b[2]) << 8) | UInt32(b[3])
    }

    public static func randomInt(bound: Int) -> Int {
        guard bound > 0 else { return 0 }
        return Int(randomUInt32() % UInt32(bound))
    }

    public static func hexToBytes(_ hex: String) -> [UInt8] {
        let chars = Array(hex.utf8)
        let len = chars.count
        guard len % 2 == 0 else { return [] }
        var out = [UInt8]()
        out.reserveCapacity(len / 2)
        var i = 0
        while i < len {
            let hi = hexNibble(chars[i])
            let lo = hexNibble(chars[i + 1])
            out.append(UInt8(((hi & 0x0F) << 4) | (lo & 0x0F)))
            i += 2
        }
        return out
    }

    private static func hexNibble(_ c: UInt8) -> Int {
        switch c {
        case 48...57: return Int(c - 48)
        case 65...70: return Int(c - 55)
        case 97...102: return Int(c - 87)
        default: return 0
        }
    }

    public static func bytesToHex(_ bytes: [UInt8], uppercase: Bool = false) -> String {
        let alphabet: [UInt8] = uppercase
            ? Array("0123456789ABCDEF".utf8)
            : Array("0123456789abcdef".utf8)
        var out = [UInt8]()
        out.reserveCapacity(bytes.count * 2)
        for b in bytes {
            out.append(alphabet[Int((b >> 4) & 0x0F)])
            out.append(alphabet[Int(b & 0x0F)])
        }
        return String(bytes: out, encoding: .ascii) ?? ""
    }

    public static func base64Encode(_ bytes: [UInt8]) -> String {
        Data(bytes).base64EncodedString()
    }

    public static func base64Decode(_ str: String) -> [UInt8]? {
        var normalized = str.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let rem = normalized.count % 4
        if rem == 2 {
            normalized += "=="
        } else if rem == 3 {
            normalized += "="
        }
        guard let data = Data(base64Encoded: normalized, options: [.ignoreUnknownCharacters]) else {
            return nil
        }
        return Array(data)
    }

    public static func base64UrlNoPadding(_ bytes: [UInt8]) -> String {
        base64Encode(bytes)
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    public static func md5(_ bytes: [UInt8]) -> [UInt8] {
        Array(Insecure.MD5.hash(data: bytes))
    }

    public static func sha512(_ bytes: [UInt8]) -> [UInt8] {
        Array(SHA512.hash(data: bytes))
    }

    public static func gzip(_ data: [UInt8]) -> [UInt8] {
        var stream = z_stream()
        let initStatus = deflateInit2_(
            &stream,
            Z_DEFAULT_COMPRESSION,
            Z_DEFLATED,
            MAX_WBITS + 16,
            8,
            Z_DEFAULT_STRATEGY,
            ZLIB_VERSION,
            Int32(MemoryLayout<z_stream>.size)
        )
        guard initStatus == Z_OK else { return [] }
        defer { deflateEnd(&stream) }

        var output = [UInt8]()
        let chunkSize = max(128, data.count + 64)
        var buffer = [UInt8](repeating: 0, count: chunkSize)

        var inputCopy = data
        inputCopy.withUnsafeMutableBytes { inRaw in
            if let base = inRaw.baseAddress?.assumingMemoryBound(to: Bytef.self) {
                stream.next_in = base
                stream.avail_in = uInt(data.count)
            } else {
                stream.next_in = nil
                stream.avail_in = 0
            }

            while true {
                let status: Int32 = buffer.withUnsafeMutableBytes { outRaw in
                    stream.next_out = outRaw.baseAddress!.assumingMemoryBound(to: Bytef.self)
                    stream.avail_out = uInt(chunkSize)
                    return deflate(&stream, Z_FINISH)
                }
                let produced = chunkSize - Int(stream.avail_out)
                if produced > 0 {
                    output.append(contentsOf: buffer[0..<produced])
                }
                if status == Z_STREAM_END || status != Z_OK {
                    break
                }
            }
        }
        return output
    }

    public static func gunzip(_ data: [UInt8], maxOutputBytes: Int = 2 * 1024 * 1024) -> [UInt8]? {
        guard !data.isEmpty else { return [] }
        var stream = z_stream()
        let initStatus = inflateInit2_(
            &stream,
            MAX_WBITS + 32,
            ZLIB_VERSION,
            Int32(MemoryLayout<z_stream>.size)
        )
        guard initStatus == Z_OK else { return nil }
        defer { inflateEnd(&stream) }

        var output = [UInt8]()
        let chunkSize = 8192
        var buffer = [UInt8](repeating: 0, count: chunkSize)
        var inputCopy = data
        var ok = true

        inputCopy.withUnsafeMutableBytes { inRaw in
            stream.next_in = inRaw.baseAddress!.assumingMemoryBound(to: Bytef.self)
            stream.avail_in = uInt(data.count)

            while true {
                let status: Int32 = buffer.withUnsafeMutableBytes { outRaw in
                    stream.next_out = outRaw.baseAddress!.assumingMemoryBound(to: Bytef.self)
                    stream.avail_out = uInt(chunkSize)
                    return inflate(&stream, Z_NO_FLUSH)
                }
                let produced = chunkSize - Int(stream.avail_out)
                if produced > 0 {
                    if output.count + produced > maxOutputBytes {
                        ok = false
                        break
                    }
                    output.append(contentsOf: buffer[0..<produced])
                }
                if status == Z_STREAM_END {
                    break
                }
                if status != Z_OK {
                    ok = false
                    break
                }
            }
        }
        return ok ? output : nil
    }

    public static func aesCbcEncrypt(key: [UInt8], iv: [UInt8], data: [UInt8], padding: Bool = true) -> [UInt8] {
        aesCbc(operation: CCOperation(kCCEncrypt), key: key, iv: iv, data: data, padding: padding)
    }

    public static func aesCbcDecrypt(key: [UInt8], iv: [UInt8], data: [UInt8], padding: Bool = false) -> [UInt8] {
        aesCbc(operation: CCOperation(kCCDecrypt), key: key, iv: iv, data: data, padding: padding)
    }

    private static func aesCbc(operation: CCOperation, key: [UInt8], iv: [UInt8], data: [UInt8], padding: Bool) -> [UInt8] {
        let outCap = data.count + kCCBlockSizeAES128
        var outBuf = [UInt8](repeating: 0, count: outCap)
        var moved = 0
        let options: CCOptions = padding ? CCOptions(kCCOptionPKCS7Padding) : 0
        let status = key.withUnsafeBytes { keyRaw in
            iv.withUnsafeBytes { ivRaw in
                data.withUnsafeBytes { dataRaw in
                    outBuf.withUnsafeMutableBytes { outRaw in
                        CCCrypt(
                            operation,
                            CCAlgorithm(kCCAlgorithmAES),
                            options,
                            keyRaw.baseAddress,
                            key.count,
                            ivRaw.baseAddress,
                            dataRaw.baseAddress,
                            data.count,
                            outRaw.baseAddress,
                            outCap,
                            &moved
                        )
                    }
                }
            }
        }
        guard status == kCCSuccess else { return [] }
        return Array(outBuf[0..<moved])
    }

    public static func aesCtrProcess(
        key: [UInt8],
        iv: [UInt8],
        input: UnsafePointer<UInt8>,
        length: Int,
        output: UnsafeMutablePointer<UInt8>
    ) -> Int {
        guard length > 0, key.count == 16, iv.count == 16 else { return 0 }
        var cryptor: CCCryptorRef?
        let createStatus = key.withUnsafeBytes { keyRaw in
            iv.withUnsafeBytes { ivRaw in
                CCCryptorCreateWithMode(
                    CCOperation(kCCDecrypt),
                    CCMode(kCCModeCTR),
                    CCAlgorithm(kCCAlgorithmAES),
                    CCPadding(ccNoPadding),
                    ivRaw.baseAddress,
                    keyRaw.baseAddress,
                    key.count,
                    nil,
                    0,
                    0,
                    CCModeOptions(kCCModeOptionCTR_BE),
                    &cryptor
                )
            }
        }
        guard createStatus == kCCSuccess, let ref = cryptor else { return -1 }
        defer { CCCryptorRelease(ref) }

        var moved = 0
        let updateStatus = CCCryptorUpdate(ref, input, length, output, length, &moved)
        guard updateStatus == kCCSuccess else { return -1 }
        var finalMoved = 0
        let finalStatus = CCCryptorFinal(ref, output.advanced(by: moved), length - moved, &finalMoved)
        guard finalStatus == kCCSuccess else { return -1 }
        return moved + finalMoved
    }

    public static func aesCtrBytes(key: [UInt8], iv: [UInt8], data: [UInt8]) -> [UInt8] {
        guard !data.isEmpty else { return [] }
        var out = [UInt8](repeating: 0, count: data.count)
        let produced = data.withUnsafeBufferPointer { inPtr in
            out.withUnsafeMutableBufferPointer { outPtr in
                aesCtrProcess(key: key, iv: iv, input: inPtr.baseAddress!, length: data.count, output: outPtr.baseAddress!)
            }
        }
        return produced == data.count ? out : []
    }

    @inline(__always)
    public static func rol32(_ value: UInt32, _ count: Int) -> UInt32 {
        let n = count & 31
        return n == 0 ? value : ((value << n) | (value >> (32 - n)))
    }

    @inline(__always)
    public static func ror32(_ value: UInt32, _ count: Int) -> UInt32 {
        rol32(value, -count)
    }

    @inline(__always)
    public static func rol64(_ value: UInt64, _ count: Int) -> UInt64 {
        let n = count & 63
        return n == 0 ? value : ((value << n) | (value >> (64 - n)))
    }

    @inline(__always)
    public static func ror64(_ value: UInt64, _ count: Int) -> UInt64 {
        rol64(value, -count)
    }

    public static func le32(_ value: UInt32) -> [UInt8] {
        [
            UInt8(value & 0xFF),
            UInt8((value >> 8) & 0xFF),
            UInt8((value >> 16) & 0xFF),
            UInt8((value >> 24) & 0xFF)
        ]
    }

    public static func be32(_ value: UInt32) -> [UInt8] {
        [
            UInt8((value >> 24) & 0xFF),
            UInt8((value >> 16) & 0xFF),
            UInt8((value >> 8) & 0xFF),
            UInt8(value & 0xFF)
        ]
    }

    public static func le64(_ value: UInt64) -> [UInt8] {
        [
            UInt8(value & 0xFF),
            UInt8((value >> 8) & 0xFF),
            UInt8((value >> 16) & 0xFF),
            UInt8((value >> 24) & 0xFF),
            UInt8((value >> 32) & 0xFF),
            UInt8((value >> 40) & 0xFF),
            UInt8((value >> 48) & 0xFF),
            UInt8((value >> 56) & 0xFF)
        ]
    }

    public static func be64(_ value: UInt64) -> [UInt8] {
        [
            UInt8((value >> 56) & 0xFF),
            UInt8((value >> 48) & 0xFF),
            UInt8((value >> 40) & 0xFF),
            UInt8((value >> 32) & 0xFF),
            UInt8((value >> 24) & 0xFF),
            UInt8((value >> 16) & 0xFF),
            UInt8((value >> 8) & 0xFF),
            UInt8(value & 0xFF)
        ]
    }

    public static func readUInt32LE(_ bytes: [UInt8], _ offset: Int) -> UInt32 {
        UInt32(bytes[offset])
            | (UInt32(bytes[offset + 1]) << 8)
            | (UInt32(bytes[offset + 2]) << 16)
            | (UInt32(bytes[offset + 3]) << 24)
    }

    public static func readUInt32BE(_ bytes: [UInt8], _ offset: Int) -> UInt32 {
        (UInt32(bytes[offset]) << 24)
            | (UInt32(bytes[offset + 1]) << 16)
            | (UInt32(bytes[offset + 2]) << 8)
            | UInt32(bytes[offset + 3])
    }

    public static func readUInt64LE(_ bytes: [UInt8], _ offset: Int) -> UInt64 {
        var v: UInt64 = 0
        for i in 0..<8 {
            v |= UInt64(bytes[offset + i]) << (i * 8)
        }
        return v
    }

    public static func readUInt64BE(_ bytes: [UInt8], _ offset: Int) -> UInt64 {
        var v: UInt64 = 0
        for i in 0..<8 {
            v = (v << 8) | UInt64(bytes[offset + i])
        }
        return v
    }

    public static func writeUInt32LE(_ bytes: inout [UInt8], _ offset: Int, _ value: UInt32) {
        bytes[offset] = UInt8(value & 0xFF)
        bytes[offset + 1] = UInt8((value >> 8) & 0xFF)
        bytes[offset + 2] = UInt8((value >> 16) & 0xFF)
        bytes[offset + 3] = UInt8((value >> 24) & 0xFF)
    }

    public static func writeUInt32BE(_ bytes: inout [UInt8], _ offset: Int, _ value: UInt32) {
        bytes[offset] = UInt8((value >> 24) & 0xFF)
        bytes[offset + 1] = UInt8((value >> 16) & 0xFF)
        bytes[offset + 2] = UInt8((value >> 8) & 0xFF)
        bytes[offset + 3] = UInt8(value & 0xFF)
    }

    public static func writeUInt64LE(_ bytes: inout [UInt8], _ offset: Int, _ value: UInt64) {
        for i in 0..<8 {
            bytes[offset + i] = UInt8((value >> (i * 8)) & 0xFF)
        }
    }

    public static func writeUInt64BE(_ bytes: inout [UInt8], _ offset: Int, _ value: UInt64) {
        for i in 0..<8 {
            bytes[offset + i] = UInt8((value >> ((7 - i) * 8)) & 0xFF)
        }
    }

    public static func xor(_ a: [UInt8], _ b: [UInt8]) -> [UInt8] {
        let len = min(a.count, b.count)
        var out = [UInt8](repeating: 0, count: len)
        for i in 0..<len {
            out[i] = a[i] ^ b[i]
        }
        return out
    }

    public static func concat(_ arrays: [UInt8]...) -> [UInt8] {
        concatList(arrays)
    }

    public static func concatList(_ arrays: [[UInt8]]) -> [UInt8] {
        let total = arrays.reduce(0) { $0 + $1.count }
        var out = [UInt8]()
        out.reserveCapacity(total)
        for arr in arrays {
            out.append(contentsOf: arr)
        }
        return out
    }

    public static func varint(_ value: Int64) -> [UInt8] {
        var n = UInt64(bitPattern: value)
        var out = [UInt8]()
        while n > 127 {
            out.append(UInt8((n & 127) | 128))
            n >>= 7
        }
        out.append(UInt8(n))
        return out
    }

    public static func zigzag(_ value: Int64) -> Int64 {
        let uv = UInt64(bitPattern: value)
        let res = value < 0 ? ((0 &- uv) &* 2 &- 1) : (uv &* 2)
        return Int64(bitPattern: res)
    }

    /// Matches JS encodeURIComponent(value).replace(/[!'()]/g, ...) used in playback-v5.js and ByteHelpers.kt.
    public static func encodeUrlComponent(_ value: String) -> String {
        let hex = Array("0123456789ABCDEF".utf8)
        var out = [UInt8]()
        for b in value.utf8 {
            let isUnreserved =
                (b >= 0x41 && b <= 0x5A) || // A-Z
                (b >= 0x61 && b <= 0x7A) || // a-z
                (b >= 0x30 && b <= 0x39) || // 0-9
                b == 0x2D || b == 0x5F || b == 0x2E || b == 0x7E || b == 0x2A // - _ . ~ *
            if isUnreserved {
                out.append(b)
            } else {
                out.append(0x25) // %
                out.append(hex[Int((b >> 4) & 0x0F)])
                out.append(hex[Int(b & 0x0F)])
            }
        }
        return String(bytes: out, encoding: .ascii) ?? ""
    }

    public static func encodeQueryParams(_ entries: [(String, String)]) -> String {
        entries.map { "\(encodeUrlComponent($0.0))=\(encodeUrlComponent($0.1))" }.joined(separator: "&")
    }

    public static func nowMs() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1000.0)
    }

    public static func nowSec() -> Int64 {
        Int64(Date().timeIntervalSince1970)
    }
}

final class ProtoWriter {
    private var bytes: [UInt8] = []

    @discardableResult
    func putVarint(_ tag: Int, _ value: Int64) -> ProtoWriter {
        bytes.append(contentsOf: ByteHelpers.varint(Int64(tag) << 3))
        bytes.append(contentsOf: ByteHelpers.varint(value))
        return self
    }

    @discardableResult
    func putSint(_ tag: Int, _ value: Int64) -> ProtoWriter {
        bytes.append(contentsOf: ByteHelpers.varint(Int64(tag) << 3))
        bytes.append(contentsOf: ByteHelpers.varint(ByteHelpers.zigzag(value)))
        return self
    }

    @discardableResult
    func putBytes(_ tag: Int, _ data: [UInt8]) -> ProtoWriter {
        if data.isEmpty { return self }
        bytes.append(contentsOf: ByteHelpers.varint((Int64(tag) << 3) | 2))
        bytes.append(contentsOf: ByteHelpers.varint(Int64(data.count)))
        bytes.append(contentsOf: data)
        return self
    }

    @discardableResult
    func putString(_ tag: Int, _ value: String) -> ProtoWriter {
        putBytes(tag, Array(value.utf8))
    }

    @discardableResult
    func putFloat(_ tag: Int, _ value: Float) -> ProtoWriter {
        bytes.append(contentsOf: ByteHelpers.varint((Int64(tag) << 3) | 5))
        bytes.append(contentsOf: ByteHelpers.le32(value.bitPattern))
        return self
    }

    func toByteArray() -> [UInt8] { bytes }
}
