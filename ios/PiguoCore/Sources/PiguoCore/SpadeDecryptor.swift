// SPDX-License-Identifier: GPL-3.0-only
// Port of spade_a / spadeUrl decryption from jackotom/hongguo-drama src/native/app-source.js.
import Foundation

public enum SpadeDecryptor {
    private static let kdfSalt = ByteHelpers.hexToBytes(
        "4dd4c2e6b83162090e52b3c7a6733ba41cb2462b829ab58a196b39db57177524" +
            "f49baf7f08e8d68d26a72e37c1a95a2f1f05a51892aef2949732b62a38aadd58"
    )

    public static func deriveContentKey(_ spadeA: String) throws -> [UInt8] {
        guard let raw = ByteHelpers.base64Decode(spadeA), raw.count >= 3 else {
            throw PiguoError.message("spade_a 过短或格式无效")
        }
        var v8 = raw.count - Int(raw[0] ^ raw[1] ^ raw[2]) + 47
        v8 = min(v8, raw.count - 1)
        guard v8 >= 33 else {
            throw PiguoError.message("spade_a 密钥长度无效")
        }
        var work = Array(raw[1..<(1 + v8)])
        var a = 85
        var b = 246
        for i in 0..<v8 {
            let old = Int(work[i])
            let previous = (i & 1) != 0 ? a : b
            if (i & 1) != 0 {
                a = old
            } else {
                b = old
            }
            let pop = i.nonzeroBitCount
            work[i] = UInt8((-21 - pop + (previous ^ old)) & 0xFF)
        }
        guard let hex = String(bytes: work[1..<33], encoding: .ascii),
              hex.range(of: "^[0-9a-fA-F]{32}$", options: .regularExpression) != nil else {
            throw PiguoError.message("App 视频密钥格式无效")
        }
        return ByteHelpers.hexToBytes(hex)
    }

    public static func decryptSpadeUrl(_ encoded: String, seed: [UInt8]) throws -> String {
        let trimmed = encoded.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return "" }
        guard let raw = ByteHelpers.base64Decode(trimmed), raw.count >= 5 else {
            throw PiguoError.message("spade URL 密文过短")
        }
        guard raw[0] == 0xA8 && raw[2] == 0x01 && raw[3] == 0x00 else {
            throw PiguoError.message("spade URL 头部格式错误")
        }
        let cipherLength = ((raw.count - 4) / 16) * 16
        guard cipherLength > 0 else {
            throw PiguoError.message("spade URL 密文缺少完整分组")
        }
        let h1 = ByteHelpers.sha512(seed)
        let h2 = ByteHelpers.sha512(ByteHelpers.concat(h1, kdfSalt))
        let plaintext = ByteHelpers.aesCbcDecrypt(
            key: Array(h2[0..<16]),
            iv: Array(h2[16..<32]),
            data: Array(raw[4..<(4 + cipherLength)]),
            padding: false
        )
        var end = plaintext.count
        if end > 0 {
            let padding = Int(plaintext[end - 1])
            if padding >= 1 && padding <= 16 && padding <= end {
                end -= padding
            }
        }
        while end > 0 && plaintext[end - 1] == 0 {
            end -= 1
        }
        return String(bytes: plaintext[0..<end], encoding: .utf8) ?? ""
    }
}
