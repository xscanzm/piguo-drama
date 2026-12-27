// SPDX-License-Identifier: GPL-3.0-only
// Ported from jackotom/hongguo-drama src/native/sm3.js (GB/T 32905 SM3).
import Foundation

public enum Sm3 {
    private static let iv: [UInt32] = [
        0x7380166f, 0x4914b2b9, 0x172442d7, 0xda8a0600,
        0xa96f30bc, 0x163138aa, 0xe38dee4d, 0xb0fb0e4e
    ]

    public static func digest(_ input: [UInt8]) -> [UInt8] {
        let paddedLen = ((input.count + 9 + 63) / 64) * 64
        var data = [UInt8](repeating: 0, count: paddedLen)
        if !input.isEmpty {
            data.replaceSubrange(0..<input.count, with: input)
        }
        data[input.count] = 0x80
        let bitLen = UInt64(input.count) &* 8
        ByteHelpers.writeUInt64BE(&data, paddedLen - 8, bitLen)

        var state = iv
        var words = [UInt32](repeating: 0, count: 68)

        var offset = 0
        while offset < paddedLen {
            for i in 0..<16 {
                words[i] = ByteHelpers.readUInt32BE(data, offset + i * 4)
            }
            for i in 16..<68 {
                let x = words[i - 16] ^ words[i - 9] ^ ByteHelpers.rol32(words[i - 3], 15)
                words[i] = x ^ ByteHelpers.rol32(x, 15) ^ ByteHelpers.rol32(x, 23)
                    ^ ByteHelpers.rol32(words[i - 13], 7) ^ words[i - 6]
            }

            var a = state[0]
            var b = state[1]
            var c = state[2]
            var d = state[3]
            var e = state[4]
            var f = state[5]
            var g = state[6]
            var h = state[7]

            for i in 0..<64 {
                let tj: UInt32 = i < 16 ? 0x79cc4519 : 0x7a879d8a
                let a12 = ByteHelpers.rol32(a, 12)
                let s1 = ByteHelpers.rol32(a12 &+ e &+ ByteHelpers.rol32(tj, i), 7)
                let s2 = s1 ^ a12
                let ff: UInt32 = i < 16 ? (a ^ b ^ c) : ((a & b) | (a & c) | (b & c))
                let gg: UInt32 = i < 16 ? (e ^ f ^ g) : ((e & f) | (~e & g))
                let t1 = ff &+ d &+ s2 &+ (words[i] ^ words[i + 4])
                let t2 = gg &+ h &+ s1 &+ words[i]
                d = c
                c = ByteHelpers.rol32(b, 9)
                b = a
                a = t1
                h = g
                g = ByteHelpers.rol32(f, 19)
                f = e
                e = t2 ^ ByteHelpers.rol32(t2, 9) ^ ByteHelpers.rol32(t2, 17)
            }

            state[0] ^= a
            state[1] ^= b
            state[2] ^= c
            state[3] ^= d
            state[4] ^= e
            state[5] ^= f
            state[6] ^= g
            state[7] ^= h
            offset += 64
        }

        var out = [UInt8](repeating: 0, count: 32)
        for i in 0..<8 {
            ByteHelpers.writeUInt32BE(&out, i * 4, state[i])
        }
        return out
    }
}
