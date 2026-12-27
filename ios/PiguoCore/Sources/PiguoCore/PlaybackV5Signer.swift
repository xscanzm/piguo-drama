// SPDX-License-Identifier: GPL-3.0-only
// Port of jackotom/hongguo-drama src/native/playback-v5.js
// (originally from N3urda/hongguoTV Signer.kt, AesV3.kt, V5Constants.kt & drpys).
import Foundation

public struct SignedRequest: Sendable {
    public let url: String
    public let headers: [String: String]
}

public enum PlaybackV5Signer {
    public static let field21: Int64 = 369

    private static let processNonce = ByteHelpers.base64UrlNoPadding(ByteHelpers.randomBytes(18))
    private static let deviceToken = "A" + processNonce
    private static let processStarted = ByteHelpers.nowMs()
    private static let magic = ByteHelpers.hexToBytes("2d4b4fca49750d433fb5ae2c226dcc56")
    private static let signKey = ByteHelpers.hexToBytes("b23c2a470a20d105dc3f8c4438f8272ed46d6c89ffdcdedd5108698d26e9489d")
    private static let sbox = ByteHelpers.hexToBytes(
        "53290fe9e51f316f90f74a7e034d367784ab49237cd0135cdc632c322fd3be0e" +
            "2624a417ecd9151a7ff64f60730a87f9445ec6ada2f865d22b696c4188f24c0d" +
            "f37b75510b939f6bc2fe6883e68bc8c722181ba0bdb08c9871b50c9a16b46eea" +
            "8eed20ba4b8a14e0fcf1468dbbef05a93e5a9d7dcf06898635c1fd99f5de287a" +
            "80c594daaab19b6279fbd75070cb52eb2555c456e39e7839853874e2f0013ac0" +
            "b64742d8ca10e4b79c955de8b843ce4ed464a6a72ed508091c92e7b3eedd1e1d" +
            "d12afac321618fa3d65f9167c982f43d66a53c6a1997585b346dbf9672ff37cd" +
            "bc073b2dae11453304df00815476b2a13fccdb30b957a8acafe1274002485912" +
            "38922563e36406d37a24100b7902a028044e218453c2a399199c9d13dc40c55b" +
            "a67e502273850ebdc1a2e2188b8f2d9e3cb909b8c46a2a9f4a6dd93007eafa65" +
            "b7b3a881aa908cc74f0ad76bbbb58617c37012ca05a469fd44e62eecf1e4272c" +
            "e860c0ae5eadf99b20d8f0234174006f3f110d7657d01645d4eff8f71471cbfe" +
            "1cb2f52648727bf3c9de55153e031b4d61757db63dbf7782eeafe9018a889136" +
            "2fb14759ac32bab03b349aeb5a377c5156be4c8dfbe13a684bda39cf836697c8" +
            "94545fe0f2491acea9fc6252f4ff1e0fe72bd2df6e67a7f635e5bcc6d1a5dd95" +
            "1d89960887a18eb40c785cdb1f80ed42299333ab98cdd67f316cd54346585dcc" +
            "d759fb722789b08807cc0fda293f7e5e1819bb0353517020b31d3d00374952be" +
            "a2c421e862040a9ec892a05b266b7a0d0cc316f483b81af39715657ffe32ad8d" +
            "e0c13077646035236ee5363e5f900e9a7cf850a81cd9960b6df73317226f99ea" +
            "a6fff15cec34acb98246639b918ab2851466a7cdfc4ad1b52c2ae95a58d3734e" +
            "47ddd5b7560193f644ef9c408b7dee39b4d6aabf4de761e3252d4c7ba3843187" +
            "745d55e6a5db05d42b45caed43c0c5d0b64bfa9d94a4a9d8f2f0e1a108dcfd28" +
            "8fd2bc1fc7bd675412138169cb09249875ba3b68cfb11180afae104fc9789571" +
            "c6dfce02413886796ae21e3c488cc21b9f423a066c2eabf98e2fdeeb5776e4f5" +
            "d09a515ba58cbbab3e37b09fd4f6d9244df80512e84cd7956be301cf64f1429d" +
            "58577cc241f3a2c655144f81aaf95a4e108da894b38970561ae9002619fbbac9" +
            "1fa922ed202bfc62cb08e0de2a7f3631435f8b47c8a3c563b4db4071ce74c46d" +
            "a6fa696a9e282d1e825d663b93bfd56c48dce1884bb10fccea063929f746443f" +
            "d830a4232e53da21a1f2d1bdfebc3a02c10a1b8ad31d04fd616590d272ac737e" +
            "98eb33af60528716bee78ec0ee8699031177277d9cff32542c67caf5f4459168" +
            "1335ae0e178f3409a7803db83892dde5b9b7f0c750e24aef077badd678a09b85" +
            "0b84ec1597e4963cb5e675df1c0d6fb618496ecd76c35c798325590c2fb27a5e"
    )
    private static let hashTable: [UInt32] = [
        0xebb64faf, 0x07aadcc2, 0xcf3187bf, 0xe01138ff,
        0x6d0bfcff, 0x5a30a3be, 0xb41ad638, 0x34180eb8,
        0xf233eb6f, 0xb1a584cc, 0xccc30dc7, 0x47d1db51,
        0xd55653de, 0x70a84fa1, 0x57473c12, 0xf76f0288,
        0x2c077f0a, 0xda0dcad0, 0xfbb86f6c, 0xfdc4cf00,
        0x688a020d, 0xe676c6a6, 0x8cd6338b, 0x1a3c8d0e,
        0xcce8b06b, 0x6ad0ed0b, 0xa0522717, 0xdc71ac83,
        0x2285db71, 0xd5b4dda6, 0x736f8650, 0x6560306c,
        0x617ce2a6, 0xe423417e, 0x0a40e143, 0x544e4032,
        0x88dffb2a, 0x716c1ae0, 0x4c467a88, 0x05b23bb3,
        0xe1d0b866, 0xbaa3dcb8, 0xae3374d3, 0xc3381a50,
        0x1702f75b, 0xfe6da368, 0xf0b4cf48, 0x4e0ffbb8,
        0x72aad10d, 0x26c53a3d, 0xf2bce0f6, 0xb4557581,
        0x4a257fdd, 0x8c3182a2, 0xab0b3b86, 0x3d5dfb14,
        0x4f103634, 0xd37b52d7, 0x444eff16, 0xeb0a33d1,
        0x6ca86f6e, 0x00284ba7, 0x08387cfa, 0x5fb37586
    ]

    private static func getIv(_ initial: UInt32, _ bytes: [UInt8]) -> UInt32 {
        var value = initial
        for i in 0..<bytes.count {
            let b = UInt32(bytes[i])
            if (i & 1) == 0 {
                value = (value >> 4) ^ value ^ (value << 6) ^ b
            } else {
                value = ~((value >> 7) ^ value ^ (b | (value << 12)))
            }
        }
        return value
    }

    private static func branch(_ query: [UInt8], _ body: [UInt8], _ ts: UInt32) -> UInt32 {
        getIv(getIv(getIv(0x20230928, query), body), ByteHelpers.le32(ts)) & 15
    }

    private static func sumMd5(_ bytes: [UInt8]) -> UInt32 {
        var check: UInt32 = 0x20220420
        for i in 0..<12 {
            let b = UInt32(bytes[i])
            let temp = (check >> ((i & 1) == 0 ? 3 : 5)) ^ check
            if (i & 1) == 0 {
                check = (b ^ (check << 7)) ^ temp
            } else {
                check = ~(b | (check << 11)) ^ temp
            }
        }
        return (check | 4) ^ 0x1000000
    }

    private static func hashF13(_ query: [UInt8], _ body: [UInt8], _ ts: UInt32) throws -> [UInt8] {
        guard branch(query, body, ts) == 12 else {
            throw PiguoError.message("Unsupported v5 hash branch")
        }
        let seed: UInt32 = 0x9d4a97c2
        let count = seed &+ ts
        let rotTable = Int(bitPattern: UInt(count &+ 1))
        let table = hashTable.map { ByteHelpers.ror32($0, rotTable) }
        let shift = Int((count &+ 2) & 7)
        let pad: [UInt8] = [0xfa, 0x45, 0x61, 0xd7].map { v in
            let u = UInt32(v)
            return UInt8(((u | (u << 8)) >> shift) & 0xFF)
        }
        let data = ByteHelpers.concat(query, body, ByteHelpers.le32(ts), pad, ByteHelpers.hexToBytes("00000000000001a0"))
        let baseLen = data.count / 4
        var schedule = [UInt32](repeating: 0, count: baseLen + 112)
        for i in 0..<baseLen {
            schedule[i] = ByteHelpers.readUInt32BE(data, i * 4)
        }
        for i in 0..<112 {
            let x = schedule[i + 1]
            let y = schedule[i + 14]
            let rx = ByteHelpers.rol32(x, 14) ^ ByteHelpers.rol32(x, 25) ^ (x >> 3)
            let ry = ByteHelpers.rol32(y, 13) ^ ByteHelpers.rol32(y, 15) ^ (y >> 10)
            schedule[baseLen + i] = schedule[i] &+ schedule[i + 9] &+ rx &+ ry
        }

        let rotInit = Int(bitPattern: UInt(count))
        let initial: [UInt32] = [
            0x7aba4fc8, 0x67166507, 0x6403fa00, 0x340f512f,
            984304912, 3005047866, 2874125293, 2152413264
        ].map { ByteHelpers.ror32($0, rotInit) }
        var state = initial

        for i in 0..<96 {
            let base = seed &+ UInt32(i)
            let n1 = ((state[4] ^ state[0]) & state[1]) ^ state[4]
            let n2 = ByteHelpers.rol32(state[1], 26) ^ ByteHelpers.rol32(state[1], 21) ^ ByteHelpers.rol32(state[1], 7)
            let n4 = schedule[Int(base & 127)] &+ n1 &+ n2 &+ table[Int(base & 63)] &+ state[6]
            let n5 = ByteHelpers.rol32(state[3], 30) ^ ByteHelpers.rol32(state[3], 19) ^ ByteHelpers.rol32(state[3], 10)
            let n6 = (state[3] & state[5]) | ((state[3] | state[5]) & state[2])
            let old = state[7]
            var k = 7
            while k >= 1 {
                state[k] = state[k - 1]
                k -= 1
            }
            state[0] = old &+ n4
            state[7] = n5 &+ n6 &+ n4
        }

        var output = [UInt8](repeating: 0, count: 32)
        for i in 0..<8 {
            ByteHelpers.writeUInt32BE(&output, i * 4, state[i] &+ initial[i])
        }
        let folded = ByteHelpers.xor(Array(output[0..<16]), Array(output[16..<32]))
        return ByteHelpers.concat(folded, ByteHelpers.le32(sumMd5(folded) | 0x20))
    }

    private struct CarrierV5 {
        let box: [UInt8]
        let con: [Int]
        let order: [Int]
        let keys: [[UInt8]]

        init(key: [UInt8], ts: UInt32) {
            let word = Int(ts & 3)
            box = Array(PlaybackV5Signer.sbox[(word * 256)..<((word + 1) * 256)])
            con = [
                [2, 0, 3, 1],
                [1, 3, 2, 0],
                [3, 2, 1, 0],
                [2, 3, 1, 0]
            ][word]
            order = [
                [0, 9, 14, 15, 4, 13, 2, 7, 8, 1, 6, 3, 12, 5, 10, 11],
                [0, 9, 14, 11, 4, 13, 2, 3, 8, 1, 6, 15, 12, 5, 10, 7],
                [0, 9, 14, 3, 4, 13, 2, 15, 8, 1, 6, 11, 12, 5, 10, 7],
                [0, 9, 14, 15, 4, 13, 2, 3, 8, 1, 6, 11, 12, 5, 10, 7]
            ][word]
            let initial: UInt32 = [0xbbb5de72, 0xd4638d5b, 0x92a5f73b, 0x89f8a1c9][word]
            let initBytes = ByteHelpers.le32(initial)
            let init16 = ByteHelpers.concat(initBytes, initBytes, initBytes, initBytes)
            var expanded = [UInt8](repeating: 0, count: 48)
            let mk = ByteHelpers.xor(init16, key)
            expanded.replaceSubrange(0..<16, with: mk)
            var rounds = 8
            for i in 4..<12 {
                let at = 4 * (i - 1)
                var a = Int(expanded[at])
                var b = Int(expanded[at + 1])
                var c = Int(expanded[at + 2])
                var d = Int(expanded[at + 3])
                if (i & 3) == 0 {
                    let temp = (Int(initial >> (rounds & 24)) ^ Int(box[b])) & 0xFF
                    b = Int(box[c])
                    c = Int(box[d])
                    d = Int(box[a])
                    a = temp
                }
                rounds += 2
                expanded[at + 4] = UInt8((a ^ Int(expanded[at - 12])) & 0xFF)
                expanded[at + 5] = UInt8((b ^ Int(expanded[at - 11])) & 0xFF)
                expanded[at + 6] = UInt8((c ^ Int(expanded[at - 10])) & 0xFF)
                expanded[at + 7] = UInt8((d ^ Int(expanded[at - 9])) & 0xFF)
            }
            keys = (0..<12).map { i in Array(expanded[(i * 4)..<(i * 4 + 4)]) }
        }

        private func block(_ value: [UInt8]) -> [UInt8] {
            var rows = (0..<4).map { i in (0..<4).map { j in Int(value[i * 4 + j]) } }
            func add(_ offset: Int) {
                for i in 0..<4 {
                    for j in 0..<4 {
                        rows[i][j] ^= Int(keys[offset + i][con[j]])
                    }
                }
            }
            add(0)
            for round in 1...2 {
                let before = (0..<4).map { i in (0..<4).map { j in Int(box[rows[i][j]]) } }
                var flat = [Int](repeating: 0, count: 16)
                for i in 0..<4 {
                    let src = before[con[i]]
                    for j in 0..<4 { flat[i * 4 + j] = src[j] }
                }
                rows = (0..<4).map { i in (0..<4).map { j in flat[order[i * 4 + j]] } }
                if round == 1 {
                    let saved = rows
                    rows = (0..<4).map { i in (0..<4).map { j in saved[i][con[j]] } }
                    let xt: (Int) -> Int = { x in ((x << 1) ^ ((x & 128) != 0 ? 0x1b : 0)) & 255 }
                    for i in 0..<4 {
                        let t = rows[0][i] ^ rows[1][i] ^ rows[2][i] ^ rows[3][i]
                        let u = rows[0][i]
                        rows[0][i] ^= t ^ xt(rows[0][i] ^ rows[1][i])
                        rows[1][i] ^= t ^ xt(rows[1][i] ^ rows[2][i])
                        rows[2][i] ^= t ^ xt(rows[2][i] ^ rows[3][i])
                        rows[3][i] ^= t ^ xt(rows[3][i] ^ u)
                    }
                }
                add(round * 4)
            }
            for i in 0..<4 {
                for j in 0..<4 {
                    rows[i][j] ^= Int(keys[4 + i][j])
                }
            }
            var out = [UInt8](repeating: 0, count: 16)
            for i in 0..<4 {
                for j in 0..<4 { out[i * 4 + j] = UInt8(rows[i][j] & 0xFF) }
            }
            return out
        }

        func encrypt(_ source: [UInt8], iv: [UInt8]) throws -> [UInt8] {
            guard source.count >= 248 else {
                throw PiguoError.message("V5 carrier requires at least 248 bytes")
            }
            let wire = [6, 5, 3, 4, 2, 7, 1, 0]
            let compact = [1, 7, 3, 6, 2, 0, 4, 5]
            var plaintext = [UInt8](repeating: 0, count: 32)
            for i in 0..<31 {
                var acc = 0
                for j in 0..<8 {
                    let s = Int(source[i * 8 + j])
                    acc |= ((s >> wire[j]) & 1) << compact[j]
                }
                plaintext[i] = UInt8(acc & 0xFF)
            }
            plaintext[31] = 1
            let first = block(ByteHelpers.xor(Array(plaintext[0..<16]), iv))
            let second = block(ByteHelpers.xor(Array(plaintext[16..<32]), first))
            let key = ByteHelpers.concat(first, second)
            var output = source
            for i in 0..<31 {
                let k = Int(key[i])
                for j in 0..<8 {
                    let at = i * 8 + j
                    let o = Int(output[at])
                    let wShift = wire[j]
                    let clearMask = ~(1 << wShift)
                    let bitVal = (k >> compact[j]) & 1
                    let inserted = bitVal << wShift
                    output[at] = UInt8(((o & clearMask) | inserted) & 0xFF)
                }
            }
            return ByteHelpers.concat([key[31]], output)
        }
    }

    private static func xmxor(_ data: [UInt8], _ key: [UInt8]) -> [UInt8] {
        var encoded = [UInt8](repeating: 0, count: data.count)
        for i in 0..<data.count {
            let at = (i * 4) & 28
            let d0 = Int(key[at])
            let d1 = Int(key[at + 1])
            let b = Int(data[i])
            var value = (~((((b << 4) | (b >> 4)) & 255) &+ d0)) ^ d1
            value = (((value & 255) << 3) | ((value & 255) >> 5)) & 255
            encoded[data.count - i - 1] = UInt8((~(((value &+ d1) & 255) ^ d0)) & 0xFF)
        }
        let last = Int(encoded[encoded.count - 1]) ^ Int(encoded[encoded.count - 2])
        let first = Int(encoded[0])
        encoded[0] = UInt8(((~last) &+ first) & 0xFF)
        encoded[1] = UInt8(((Int(encoded[0]) ^ Int(encoded[encoded.count - 1]) ^ 254) &+ Int(encoded[1])) & 0xFF)
        let e1 = Int(encoded[1])
        let rotE1 = ((e1 << 3) | (e1 >> 5)) & 255
        let mix2 = (last &- first) ^ rotE1 ^ 2
        encoded[2] = UInt8((Int(encoded[2]) &+ mix2) & 0xFF)
        if encoded.count > 4 {
            for i in 0..<(encoded.count - 4) {
                let e2 = Int(encoded[i + 2])
                let temp = (((e2 << 3) | (e2 >> 5)) & 255) ^ Int(encoded[i + 1]) ^ (i + 3)
                encoded[i + 3] = UInt8(((~temp) &+ Int(encoded[i + 3])) & 0xFF)
            }
        }
        encoded[encoded.count - 1] = encoded[encoded.count - 1] ^ encoded[encoded.count - 2]
        var sum = 0
        for i in 1..<encoded.count {
            sum &+= Int(encoded[i])
        }
        encoded[0] = UInt8(((Int(encoded[0]) ^ Int(encoded[1])) &+ sum) & 0xFF)
        return encoded
    }

    private static func medusa(
        query: [UInt8],
        f13: [UInt8],
        ts: UInt32,
        who: [String: String],
        field21: Int64 = PlaybackV5Signer.field21,
        nowMs: Int64
    ) throws -> String {
        let flags = [UInt8](repeating: 0, count: 8)
        let brandRaw = who["device_brand"] ?? ""
        let brand = brandRaw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "HONOR" : brandRaw
        let envLaunch = Int64(ByteHelpers.randomInt(bound: 21) + 100)
        let envPid = Int64(ByteHelpers.randomInt(bound: 2000) + 10001)
        let device = ProtoWriter()
            .putSint(1, 1)
            .putSint(2, 2)
            .putString(3, "8662")
            .putString(4, who["device_id"] ?? "")
            .putString(5, deviceToken)
            .putString(6, "!noperm!")
            .putSint(7, -888888)
            .putSint(8, -888888)
            .putSint(9, 3)
            .putSint(10, -888888)
            .putString(11, "!notset!")
            .putString(12, "Asia/Shanghai,8")
            .putString(13, "zh_CN")
            .putSint(14, 4)
            .putFloat(16, 0).putFloat(17, 0).putFloat(18, 0).putFloat(19, 0).putFloat(20, 0).putFloat(21, 0)
            .putString(22, who["os_version"] ?? "")
            .putSint(23, 41)
            .putSint(24, 36)
            .putSint(25, processStarted)
            .putSint(26, processStarted)
            .putSint(27, processStarted)
            .putSint(28, nowMs)
            .putSint(29, -1)
            .putString(30, who["device_type"] ?? "")
            .putString(31, brand)
            .putString(32, who["device_type"] ?? "")
            .putString(33, who["device_type"] ?? "")
            .putString(34, brand)
            .putString(35, brand)
            .putString(36, brand)
            .putSint(38, 31)
            .toByteArray()
        let innerEnv = ProtoWriter()
            .putSint(1, Int64(Int32(bitPattern: ts)))
            .putSint(2, -2)
            .putSint(4, 200)
            .toByteArray()
        let env = ProtoWriter()
            .putSint(1, envLaunch)
            .putSint(2, 247235599)
            .putSint(3, 247235596)
            .putSint(5, 7)
            .putString(6, "v04.10.03.04-bugfix")
            .putSint(7, envPid)
            .putString(8, who["channel"] ?? "")
            .putBytes(12, device)
            .putBytes(13, innerEnv)
            .putString(14, who["version_name"] ?? "")
            .toByteArray()
        let nested15 = ProtoWriter()
            .putSint(1, 305)
            .putSint(2, 4)
            .putSint(3, 694367)
            .putSint(5, 1621072674)
            .toByteArray()
        let message = ProtoWriter()
            .putBytes(1, magic)
            .putSint(2, 5)
            .putSint(3, Int64(ByteHelpers.randomUInt32()))
            .putString(4, "8662")
            .putString(5, who["device_id"] ?? "")
            .putString(6, "646637794")
            .putString(7, who["version_name"] ?? "")
            .putString(8, "v04.10.03-ml-android")
            .putSint(9, 0x040a0300)
            .putBytes(10, flags)
            .putSint(12, Int64(Int32(bitPattern: ts)))
            .putBytes(13, f13)
            .putBytes(14, Array(query[0..<6]))
            .putBytes(15, nested15)
            .putString(16, deviceToken)
            .putSint(17, Int64(Int32(bitPattern: ts)))
            .putString(20, "none")
            .putSint(21, field21)
            .putBytes(23, env)
            .putString(24, "{\"cmr\":16777216,\"cmr2\":16777216,\"un_h\":11,\"vpn\":0,\"kd\":0,\"dyn\":\"\",\"do\":1,\"tk\":true}")
            .toByteArray()

        let nonce = ByteHelpers.randomUInt32()
        let high = (nonce >> 16) & 255
        let hash = Sm3.digest(ByteHelpers.concat(signKey, ByteHelpers.le32(nonce), signKey))
        let seed = ByteHelpers.le32(~(((high << 11) | (nonce >> 24)) ^ (high >> 5) ^ high))
        var transformed = Array(ByteHelpers.concat(flags, xmxor(message, hash)).reversed())
        for i in 0..<transformed.count {
            transformed[i] ^= seed[(~i) & 3]
        }
        let q0 = UInt32(query[0] & 63)
        let f0 = UInt32(f13[0] & 63)
        let check: UInt32 = 0x18000001 | (q0 << 14) | (f0 << 8)
        let packed = ByteHelpers.concat(
            [0xca],
            ByteHelpers.le32(ByteHelpers.randomUInt32()),
            ByteHelpers.le32(check),
            transformed,
            [UInt8((nonce >> 16) & 0xFF), UInt8((nonce >> 24) & 0xFF)]
        )
        let encrypted = try CarrierV5(key: ByteHelpers.md5(Array(signKey[0..<16])), ts: ts)
            .encrypt(packed, iv: ByteHelpers.md5(Array(signKey[16..<32])))
        var prefix = ByteHelpers.concat(ByteHelpers.le32(5), magic)
        let time = ByteHelpers.le32(ts)
        for i in 0..<prefix.count {
            prefix[i] ^= time[i & 3]
        }
        return ByteHelpers.base64Encode(
            ByteHelpers.concat(
                prefix,
                [UInt8(nonce & 0xFF), UInt8((nonce >> 8) & 0xFF), 0, 1],
                encrypted
            )
        )
    }

    private static func helios(ts: UInt32) -> String {
        let nonce = ByteHelpers.le32(ByteHelpers.randomUInt32())
        let hexDigest = ByteHelpers.bytesToHex(ByteHelpers.md5(ByteHelpers.concat(nonce, Array("8662".utf8))))
        let ascii = Array(hexDigest.utf8)
        var words: [UInt64] = (0..<4).map { i in ByteHelpers.readUInt64LE(ascii, i * 8) }
        var table = [UInt64](repeating: 0, count: 35)
        table[0] = words[0]
        var b0 = words.removeFirst()
        var b8 = words.removeFirst()
        for i in 0..<34 {
            var value = (ByteHelpers.ror64(b8, 8) &+ b0) ^ UInt64(i)
            words.append(value)
            value ^= ByteHelpers.ror64(b0, 61)
            table[i + 1] = value
            b0 = value
            b8 = words.removeFirst()
        }
        let text = Array("\(Int32(bitPattern: ts))-646637794-8662".utf8)
        let padding = 16 - (text.count % 16)
        var data = text
        data.append(contentsOf: [UInt8](repeating: UInt8(padding), count: padding))
        var output = [UInt8](repeating: 0, count: data.count)
        var at = 0
        while at < data.count {
            var a = ByteHelpers.readUInt64LE(data, at)
            var b = ByteHelpers.readUInt64LE(data, at + 8)
            for i in 0..<34 {
                b = table[i] ^ (a &+ ByteHelpers.ror64(b, 8))
                a = b ^ ByteHelpers.ror64(a, 61)
            }
            ByteHelpers.writeUInt64LE(&output, at, a)
            ByteHelpers.writeUInt64LE(&output, at + 8, b)
            at += 16
        }
        return ByteHelpers.base64Encode(ByteHelpers.concat(nonce, output))
    }

    public static func sign(
        baseUrl: String,
        values: [(String, String)],
        gzipBody: [UInt8]?,
        nowMs: Int64 = ByteHelpers.nowMs()
    ) throws -> SignedRequest {
        let ts = UInt32(truncatingIfNeeded: nowMs / 1000)
        let hasBody = gzipBody != nil
        let bodyHash = ByteHelpers.md5(gzipBody ?? [])
        var dict = [String: String](minimumCapacity: values.count)
        for (k, v) in values { dict[k] = v }

        for offset in 0..<1024 {
            let ticket = String(nowMs + Int64(offset))
            var ordered = values
            if let idx = ordered.firstIndex(where: { $0.0 == "_rticket" }) {
                ordered[idx].1 = ticket
            } else {
                ordered.append(("_rticket", ticket))
            }
            let query = ByteHelpers.encodeQueryParams(ordered)
            let queryHash = Sm3.digest(Array(query.utf8))
            if branch(queryHash, bodyHash, ts) != 12 { continue }
            let f13 = try hashF13(queryHash, bodyHash, ts)
            var headers: [String: String] = [
                "x-khronos": String(Int32(bitPattern: ts)),
                "x-helios": helios(ts: ts),
                "x-medusa": try medusa(query: queryHash, f13: f13, ts: ts, who: dict, field21: field21, nowMs: nowMs)
            ]
            if hasBody {
                headers["x-ss-stub"] = ByteHelpers.bytesToHex(bodyHash, uppercase: true)
            }
            return SignedRequest(url: "\(baseUrl)?\(query)", headers: headers)
        }
        throw PiguoError.message("Unable to select V5 playback signature branch within 1024 tickets")
    }
}
