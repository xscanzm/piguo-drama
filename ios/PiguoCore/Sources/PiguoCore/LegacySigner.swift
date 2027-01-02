// SPDX-License-Identifier: GPL-3.0-only
// Port of jackotom/hongguo-drama src/native/app-source.js (metadata/search/legacy signing)
// and src/native/playback-signature.js (Argus/Ladon/Simon).
import Foundation

public struct MetadataSignedRequest: Sendable {
    public let url: String
    public let headers: [String: String]
    public let body: [UInt8]?
}

public enum LegacySigner {
    public static let videoApi = "https://api5-normal-sinfonlineb.fqnovel.com/novel/player/multi_video_model/v1/"
    public static let playerApi = "https://api5-normal-sinfonlineb.fqnovel.com/novel/player/multi_video_model/player/v1"
    public static let currentPlaybackHost = "reading.snssdk.com"
    public static let preloadPlaybackPath = "/novel/player/multi_video_model/preload/v1"
    public static let videoModelPath = "/novel/player/video_model/v1/"
    public static let videoDetailPath = "/novel/player/video_detail/v1/"
    public static let multiVideoDetailPath = "/novel/player/multi_video_detail/v1/"
    public static let directoryAllItemsPath = "/reading/bookapi/directory/all_items/v"
    public static let singleTabHost = "api5-normal-sinfonlinea.fqnovel.com"
    public static let singleTabPath = "/reading/bookapi/video_tab/video_model/v1/"
    public static let searchApi = "https://api5-normal-sinfonlinea.fqnovel.com/reading/bookapi/search/tab/v"

    public static let preloadPlaybackHosts = [
        "reading.snssdk.com",
        "api5-normal-sinfonlinea.fqnovel.com",
        "api5-normal-sinfonlineb.fqnovel.com",
        "api5-normal-sinfonlinec.fqnovel.com",
        "api5-normal-lq.fqnovel.com",
        "api3-normal-lf.fqnovel.com"
    ]

    public static let playbackHosts = [
        "api5-normal-sinfonlineb.fqnovel.com",
        "api5-normal-sinfonlinea.fqnovel.com",
        "api5-normal-sinfonlinec.fqnovel.com",
        "api5-normal-lf.fqnovel.com",
        "api5-normal-hl.fqnovel.com",
        "api5-normal-lq.fqnovel.com",
        "api3-normal-hl.fqnovel.com"
    ]

    public static let videoTabHosts = [
        "api5-normal-sinfonlinec.fqnovel.com",
        "api5-normal-sinfonlineb.fqnovel.com",
        "api5-normal-hl.fqnovel.com",
        "api3-normal-lq.fqnovel.com",
        "api5-normal-lq.fqnovel.com",
        "api3-normal-lf.fqnovel.com",
        "api5-normal-sinfonlinea.fqnovel.com"
    ]

    public static let passportHosts = [
        "security.snssdk.com",
        "is.snssdk.com",
        "api5-normal-sinfonlineb.fqnovel.com",
        "api3-normal-lf.fqnovel.com",
        "api5-normal-lf.fqnovel.com"
    ]

    public static let videoUA =
        "com.phoenix.read/71332 (Linux; U; Android 16; zh_CN; 25053RT47C; Build/BP2A.250605.031.A3; Cronet/TTNetVersion:04657795 2026-01-23 QuicVersion:c67e9834 2025-09-08)"
    public static let searchUA =
        "com.phoenix.read/72232 (Linux; U; Android 16; zh_CN; 25053RT47C; Build/BP2A.250605.031.A3)"
    public static let playbackUA =
        "com.phoenix.read/73932 (Linux; U; Android 12; zh_CN_#Hans; PGT-AN10; Build/V417IR;tt-ok/3.12.13.20)"

    private static let processNonce = ByteHelpers.base64UrlNoPadding(ByteHelpers.randomBytes(18))
    private static let processStarted = ByteHelpers.nowMs()

    private static func localId() -> String {
        let bytes = ByteHelpers.randomBytes(6)
        var extra: UInt64 = 0
        for b in bytes {
            extra = (extra << 8) | UInt64(b)
        }
        return String(1_000_000_000_000_000 &+ extra)
    }

    private static let baseDevice: [(String, String)] = [
        ("ac", "wifi"),
        ("channel", "update_64"),
        ("aid", "8662"),
        ("app_name", "novelread"),
        ("version_code", "71332"),
        ("version_name", "7.1.3.32"),
        ("device_platform", "android"),
        ("os", "android"),
        ("ssmix", "a"),
        ("device_type", "25053RT47C"),
        ("device_brand", "Redmi"),
        ("language", "zh"),
        ("os_api", "36"),
        ("os_version", "16"),
        ("manifest_version_code", "71332"),
        ("resolution", "1280*2772"),
        ("dpi", "520"),
        ("update_version_code", "71332"),
        ("host_abi", "arm64-v8a"),
        ("dragon_device_type", "phone"),
        ("pv_player", "71332"),
        ("compliance_status", "0"),
        ("need_personal_recommend", "1"),
        ("player_so_load", "1"),
        ("is_android_pad_screen", "0")
    ]

    private static let metadataDevice: [(String, String)] = {
        var list = baseDevice
        setParam(&list, "version_code", "73532")
        setParam(&list, "version_name", "7.3.5.32")
        setParam(&list, "manifest_version_code", "73532")
        setParam(&list, "update_version_code", "73532")
        setParam(&list, "pv_player", "73532")
        setParam(&list, "iid", localId())
        setParam(&list, "device_id", localId())
        return list
    }()

    private static func setParam(_ list: inout [(String, String)], _ key: String, _ value: String) {
        if let idx = list.firstIndex(where: { $0.0 == key }) {
            list[idx].1 = value
        } else {
            list.append((key, value))
        }
    }

    private static func mergeParams(_ base: [(String, String)], _ extra: [(String, String)]) -> [(String, String)] {
        var out = base
        for (k, v) in extra {
            setParam(&out, k, v)
        }
        return out
    }

    private static let branch2Sv: [UInt32] = [
        0xa7aefe20, 0x7149f1d6, 0x47e4ca07, 0xe9b58f67,
        0x93b924de, 0xc614d0f5, 0x38afe0ef, 0xb2bbad73,
        0xe24444c3, 0x9d3aec9b, 0xdf7b37e4, 0xd8b16d40,
        0xf8ac31b8, 0x76b9a90b, 0x31d833ee, 0x953fce64,
        0x353595a4, 0x4609c13b, 0x36925008, 0x8c6d0925,
        0x5df5c177, 0x1cfbf52b, 0x8a4fa7f0, 0x114ca35e,
        0x8193f984, 0x7a7a8733, 0x316ab4d5, 0x3c20cfc9,
        0xa6d84453, 0x3a18500c, 0x798ec47a, 0x97a76b28,
        0x66c4ff96, 0x51716443, 0x0dd2fc3b, 0xb5696da7,
        0xbbeb3ac5, 0x5c53d204, 0xd32608ce, 0x7279b9ec,
        0xf4188ecf, 0xf7d793db, 0x332cc491, 0xab76ae15,
        0x9bebe727, 0x18a01384, 0x5be9f8a7, 0x5f90a754,
        0x39b663c0, 0x36673c83, 0x7c92f514, 0x9d7d94d7,
        0xe2e8d9aa, 0x5f7e9ea9, 0x7abd4551, 0x569e05da,
        0x40a25632, 0x3df5a9a5, 0xbab37d80, 0x454286dc,
        0x3f5d4e78, 0x03d7b75d, 0xb1fe4af7, 0xa5ab26a3
    ]

    private static let branch2Orders = ByteHelpers.hexToBytes(
        "0f0704000908030a060b050d0e010c020f05080c0009020103070e060b0a0d04" +
            "060500070c000a04080f010b0d09020e060b02050403080101070a000d0c090e" +
            "0d070e0f0b0208030c0509010004060a0d0902060f0b0a040807000c0503010e" +
            "0c090f07060f030e020d0405010b0a000c050a090e0802040407030f01060b00" +
            "0b0f0408020a0700090d06010e03050c0b060a0508020c03070f0e090d000104" +
            "0906080f050800040a0b030d01020c0e090d0c0604070a03030f00080105020e" +
            "01000d0f090a0b0e0402080703060c0501080a0c0f0905060b000304020e070d" +
            "04080f000c0f0e0d0a01060207090503040205080d0b0a0606000e0f070c0903" +
            "0a08040f000b01060d0c0709030e05020a070b050f00020e0108030d0c060904" +
            "0d070f08050f06040b0a0e0c090002030d0c020704010b0e0e08060f09050003"
    )

    private static let medusaSbox = ByteHelpers.base64Decode(
        "+n0Ia5xZs0sEXznQOEqRmQBnpiCf9U2Ccybu3xhmgzOAAxn72f6uqqmwUsYL83kl" +
            "Tni0NqxdGieeiNu9PGPsSRXBMB/cuFbUbM3KCUPINaPvHvSW0vwOcnuUhNHqRVpi" +
            "Aj/TEoE0K91+5ijypUYTATsh9mE3KSoN7Yyvv51cuyR2D3XkU4nhmI2xmmVwT1RM" +
            "WKtub4sjxAcRDLrPoKSO2AU9FLLadMPX577Wf95IFj6FkKFVt3dCIsmGUC4X+WQx" +
            "LJvxbRxEaOPpqJOXyzJX6+Vxaq3AzMfF/WAdoi1Hp+JRaV56zgpBtpWP97mH4DoG" +
            "EIq1+FvV8LyS/3wvwugbQOwb2r26mJEMsiuDQTRn+wrYdrVGBVlhI3WQhyrjUBVM" +
            "rLF5667llUcEaPCGPVGLD8qO5LlO8hKCvA7V9+8oJc9bXelqVQLhM76T5/WtnT45" +
            "JKji+hdX0HoNCDDWuKON/QeaxB5uImSX0h2wv0VmP2zd2yeApxHcpsVS+MC2yFwA" +
            "c2B7oBkTqsk1SEvTpM2fmfMQREBUfin0Bh+iq6EvPPavhWI2IX9e3yAas7Tm/3KE" +
            "j2UmlFp36kN4x0rMLBRrxuh0U/zUHM4xcAMYjJY4MonxOl/X+alpt2M3WMI7w3HL" +
            "npIBigtNiJu7T21v4P6lSd5WFgntnMEt7oF92XzRLkJbTcGmXepE/UVOG6E/0Ynh" +
            "fS+q26utWcuxzpooyeD2cDlK1/8w9d28VzsRjbLuALbmGlp8+d7EzS6Au7lMpZ+E" +
            "CMZvQmzwJ+eLOpxR+2chdUExp8ogQyq3v9l68rX4jCwjg0+PYKAEEzcU4wHFY2Zc" +
            "dIHfWL1okD3SszT0GZMyKdZJrg1L2AeerB4tC0C4crp2EHGo5FYdSP7lwkeR2ocm" +
            "nR+Ia8CYviUJlzOjhRZef9xuVOn3qcjow3fQgivsAmKKkg4+sA8F8/GWeDiGNhg8" +
            "JM8KtFPMYWWkx5TVFX5t73kiNRJqjlIGVXtGZFCV4gzt0xcDopuZ6xz8r9Rzafpf" +
            "9ywev8jh8592gHFIqpStZPuJxmDDMrNN0uBE3V+oscdoIzTJbRJ/t+sVvqnReJOg" +
            "DJKk10fjisJwqyZBmnmn2BSFj8BvVtCMEbkuPOKdzw7eA11GPs04Qw8zWtkaZWwi" +
            "O/wwpojqN6K0jY5RnNZA7vn4hPSul+nKCkVnVwQvg1zVxcSCtqORmB9KrJaBbssb" +
            "CQivGJVJfVTt+hYxOtq4ZvWl8f4QAQZ0zGPffCgl9s6yT4vlvIdpu4YhBwA25wtQ" +
            "WZsc6GJYGWHyvSdeuh3mmUI9DSq13Fsp8C1MU3tqc04/df9LoTUXVXI5INOw/e8C" +
            "7Hd+5CvbkMEFnnrUUmskEw=="
    ) ?? []

    private static func getIv(_ iv: UInt32, _ data: [UInt8]) -> UInt32 {
        var value = iv
        for i in 0..<data.count {
            let b = UInt32(data[i])
            if (i & 1) == 0 {
                value = (value >> 4) ^ value ^ (value << 6) ^ b
            } else {
                value = ~((value >> 7) ^ value ^ (b | (value << 12)))
            }
        }
        return value
    }

    private static func sumMd5(_ data: [UInt8]) -> UInt32 {
        var check: UInt32 = 0x20220420
        for i in 0..<12 {
            let b = UInt32(data[i])
            let temp = ((i & 1) == 0 ? (check >> 3) : (check >> 5)) ^ check
            check = (i & 1) == 0 ? (b ^ (check << 7)) : ~(b | (check << 11))
            check ^= temp
        }
        return (check | 4) ^ 0x1000000
    }

    private static func md5V3Step(_ kind: Int, _ a: UInt32, _ b: UInt32, _ c: UInt32, _ d: UInt32, _ m: UInt32, _ shift: Int, _ constant: UInt32) -> UInt32 {
        let f: UInt32
        switch kind {
        case 0: f = (b & c) | (~b & d)
        case 1: f = (b & d) | (c & ~d)
        case 2: f = b ^ c ^ d
        default: f = c ^ (b | ~d)
        }
        return b &+ ByteHelpers.rol32(a &+ f &+ m &+ constant, shift)
    }

    private static func md5SumV3(_ message: [UInt8], _ countV2: UInt32, _ orders: [UInt8], _ countV1: Int) -> [UInt8] {
        let sv = branch2Sv.map { ByteHelpers.ror32($0, countV1) }
        let c2 = Int(bitPattern: UInt(countV2))
        let start: [UInt32] = [
            ByteHelpers.ror32(0x79e0f2fb, c2),
            ByteHelpers.ror32(0xc8b52570, c2),
            ByteHelpers.ror32(0xebc2f8cd, c2),
            ByteHelpers.ror32(0x7c104d93, c2)
        ]
        let endCount = Int((countV2 &+ 6) & 255)
        let end: [UInt32] = [
            ByteHelpers.ror32(0x19be4866, endCount),
            ByteHelpers.ror32(0xe85986b4, endCount),
            ByteHelpers.ror32(0xe19b326e, endCount),
            ByteHelpers.ror32(0x71d1d7d4, endCount)
        ]
        let m = (0..<16).map { i in ByteHelpers.readUInt32LE(message, i * 4) }
        var a = start[0]
        var b = start[1]
        var c = start[2]
        var d = start[3]

        func run(_ kind: Int, _ shifts: [Int], _ offset: Int) {
            for i in 0..<16 {
                let ord = Int(orders[offset + i])
                let phase = i & 3
                let next: UInt32
                switch phase {
                case 0: next = md5V3Step(kind, a, b, c, d, m[ord], shifts[i], sv[offset + i])
                case 1: next = md5V3Step(kind, d, a, b, c, m[ord], shifts[i], sv[offset + i])
                case 2: next = md5V3Step(kind, c, d, a, b, m[ord], shifts[i], sv[offset + i])
                default: next = md5V3Step(kind, b, c, d, a, m[ord], shifts[i], sv[offset + i])
                }
                switch phase {
                case 0: a = next
                case 1: d = next
                case 2: c = next
                default: b = next
                }
            }
        }

        run(0, [7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22], 0)
        run(1, [5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20], 16)
        run(2, [4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23], 32)
        run(3, [6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21], 48)

        var ret = [UInt8](repeating: 0, count: 16)
        ByteHelpers.writeUInt32LE(&ret, 0, (start[0] &+ a) ^ end[0])
        ByteHelpers.writeUInt32LE(&ret, 4, (start[1] &+ b) ^ end[1])
        ByteHelpers.writeUInt32LE(&ret, 8, (start[2] &+ c) ^ end[2])
        ByteHelpers.writeUInt32LE(&ret, 12, (start[3] &+ d) ^ end[3])
        return ByteHelpers.concat(ret, ByteHelpers.le32(sumMd5(ret)))
    }

    private static func branch2F13(_ iv: UInt32, _ querySm3: [UInt8], _ bodyMd5: [UInt8], _ tsBytes: [UInt8], _ khronos: UInt32) -> [UInt8] {
        let v = (iv & 13) &* 86
        let ivV0 = Int(((v >> 15) & 255) + ((v >> 8) & 255))
        let n1: UInt32 = [0x8980f29b, 0xeb549c7f, 0xb08726db, 0xd40cb5e6, 0xe8f559e4][ivV0]
        let countV1 = Int((n1 &+ khronos &+ 1) & 255)
        let countV2 = n1 &+ khronos
        let shift = Int((countV2 &+ 5) & 7)
        let seed: [UInt32] = [0x84, 0x96, 0x77, 0x9d, 0xd4, 0x15, 0x0b, 0xf8]
        let pad = seed.map { s in UInt8(((s | (s << 8)) >> shift) & 255) }
        let input = ByteHelpers.concat(querySm3, bodyMd5, tsBytes, pad, ByteHelpers.hexToBytes("a0010000"))
        let orders = Array(branch2Orders[(ivV0 << 6)..<((ivV0 + 1) << 6)])
        return md5SumV3(input, countV2, orders, countV1)
    }

    private static func hashF13Legacy(_ querySm3: [UInt8], _ bodyMd5: [UInt8], _ tsBytes: [UInt8], _ khronos: UInt32) -> [UInt8] {
        let iv = getIv(getIv(getIv(0x20230928, querySm3), bodyMd5), tsBytes)
        let low = iv & 15
        let ivV0 = Int((low &* 171) >> 9)
        let br = Int(low) - ivV0 * 3
        if br == 2 {
            return branch2F13(iv, querySm3, bodyMd5, tsBytes, khronos)
        }
        if br != 0 {
            return ByteHelpers.concat(
                Array(querySm3[0..<16]),
                bodyMd5,
                ByteHelpers.le32(sumMd5(ByteHelpers.concat(querySm3, bodyMd5)))
            )
        }
        let ivV1List: [UInt32] = [0xc4a78580, 0xb3c0fd39, 0xc58c5686, 0xc9aa3ba7, 0xf5a7adf2, 0x963c2ed1]
        let ivV1 = ivV1List[ivV0]
        let countV1 = Int((ivV1 &+ khronos &+ 1) & 255)
        let countV2 = ivV1 &+ khronos
        let tt02: [UInt32] = [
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
        let tt = tt02.map { ByteHelpers.ror32($0, countV1) }
        let n0 = Int((countV2 &+ 2) & 7)
        let seed: [UInt32] = [0xfa, 0x45, 0x61, 0xd7]
        let pad = seed.map { s in UInt8(((s | (s << 8)) >> n0) & 255) }
        let data = ByteHelpers.concat(querySm3, bodyMd5, tsBytes, pad, ByteHelpers.hexToBytes("00000000000001a0"))
        let baseLen = data.count / 4
        var di = [UInt32](repeating: 0, count: baseLen + 112)
        for i in 0..<baseLen { di[i] = ByteHelpers.readUInt32BE(data, i * 4) }
        var di0 = di[0]
        for i in 0..<112 {
            let di1 = di[i + 1]
            let di14 = di[i + 14]
            let r1 = ByteHelpers.rol32(di1, 14) ^ ByteHelpers.rol32(di1, 25) ^ (di1 >> 3)
            let r2 = ByteHelpers.rol32(di14, 13) ^ ByteHelpers.rol32(di14, 15) ^ (di14 >> 10)
            di[baseLen + i] = di0 &+ di[i + 9] &+ r1 &+ r2
            di0 = di1
        }
        let initRot = Int(countV2 & 31)
        let initState: [UInt32] = [
            0x7aba4fc8, 0x67166507, 0x6403fa00, 0x340f512f,
            984304912, 3005047866, 2874125293, 2152413264
        ].map { ByteHelpers.ror32($0, initRot) }
        let chosen = [
            [101, 5, 7, 6, 3, 2, 1, 0, 5, 4, 3],
            [96, 0, 6, 7, 5, 3, 2, 1, 5, 4, 4],
            [96, 7, 6, 2, 1, 4, 0, 5, 4, 3, 5],
            [99, 3, 6, 2, 4, 5, 1, 0, 0, 7, 6],
            [96, 0, 5, 6, 7, 3, 1, 2, 5, 4, 4],
            [100, 2, 0, 3, 5, 4, 6, 7, 2, 1, 5]
        ][ivV0]
        var d = initState
        for i in 0..<chosen[0] {
            let base = ivV1 &+ UInt32(i)
            let n0v = di[Int(base & 127)]
            let n1 = ((d[chosen[3]] ^ d[chosen[4]]) & d[chosen[1]]) ^ d[chosen[3]]
            let n2 = ByteHelpers.rol32(d[chosen[1]], 26) ^ ByteHelpers.rol32(d[chosen[1]], 21) ^ ByteHelpers.rol32(d[chosen[1]], 7)
            let n4 = n0v &+ n1 &+ n2 &+ tt[Int(base & 63)] &+ d[chosen[5]]
            let n5 = ByteHelpers.rol32(d[chosen[2]], 30) ^ ByteHelpers.rol32(d[chosen[2]], 19) ^ ByteHelpers.rol32(d[chosen[2]], 10)
            let n6 = (d[chosen[2]] & d[chosen[6]]) | ((d[chosen[2]] | d[chosen[6]]) & d[chosen[7]])
            let n7 = n5 &+ n6
            let old = d[chosen[9]]
            var k = 7
            while k >= 1 {
                d[k] = d[k - 1]
                k -= 1
            }
            d[0] = old
            d[chosen[10]] = n7 &+ n4
            d[chosen[8]] = old &+ n4
        }
        var ret = [UInt8](repeating: 0, count: 32)
        for i in 0..<8 {
            ByteHelpers.writeUInt32BE(&ret, i * 4, d[i] &+ initState[i])
        }
        let folded = ByteHelpers.xor(Array(ret[0..<16]), Array(ret[16..<32]))
        return ByteHelpers.concat(folded, ByteHelpers.le32(sumMd5(folded)))
    }

    private static func reverseBits(_ value: Int) -> Int {
        var result = 0
        for i in 0..<8 {
            result = (result << 1) | ((value >> i) & 1)
        }
        return result
    }

    // Matches upstream LegacySigner.kt RC4 quirk (no swap in KSA, s[(y+y)&255] in PRGA).
    private static func rc4Gorgon(_ data: [UInt8], _ key: [Int]) -> [UInt8] {
        var s = Array(0..<256)
        var j = 0
        for i in 0..<256 {
            j = (j + s[i] + key[i % key.count]) & 255
            s[i] = s[j]
        }
        var i = 0
        j = 0
        return data.map { byte in
            i = (i + 1) & 255
            let x = s[i]
            j += x
            let y = s[j & 255]
            s[i] = y
            return UInt8((Int(byte) ^ s[(y + y) & 255]) & 0xFF)
        }
    }

    private static func xGorgon(query: String, body: [UInt8]?, timestamp: UInt32, random: Int) -> String {
        let sdk = ByteHelpers.le32(67503104)
        let qMd5 = Array(ByteHelpers.md5(Array(query.utf8))[0..<4])
        let bMd5: [UInt8] = (body != nil && !(body!.isEmpty)) ? Array(ByteHelpers.md5(body!)[0..<4]) : [0, 0, 0, 0]
        let input = ByteHelpers.concat(qMd5, bMd5, [0, 0, 0, 0], sdk, ByteHelpers.be32(timestamp))
        let key = [0x4a, 0x40, 0x16, (random >> 8) & 255, 0x47, 0x6c, 0x01, random & 255]
        var out = rc4Gorgon(input, key)
        for i in 0..<out.count {
            var value = Int(out[i])
            value = ((value >> 4) | (value << 4)) & 255
            let next = Int(out[i + 1 < out.count ? i + 1 : 0])
            out[i] = UInt8((~(reverseBits((next ^ value) & 255) ^ 20)) & 255)
        }
        return ByteHelpers.bytesToHex(
            ByteHelpers.concat([0x84, 0x04, UInt8(random & 255), UInt8((random >> 8) & 255), 0x40, 0x01], out)
        )
    }

    private struct AesV3 {
        let box: [UInt8]
        let con2: [Int]
        let order: [Int]
        let keys: [[Int]]

        init(key: [UInt8], khronos: UInt32) {
            let wordSize = Int(khronos & 3)
            box = Array(LegacySigner.medusaSbox[(wordSize * 256)..<((wordSize + 1) * 256)])
            con2 = [[1, 0, 2, 3], [2, 0, 3, 1], [0, 1, 3, 2], [1, 0, 2, 3]][wordSize]
            order = [
                [0, 9, 14, 11, 4, 13, 2, 7, 8, 1, 6, 15, 12, 5, 10, 3],
                [0, 9, 14, 15, 4, 13, 2, 7, 8, 1, 6, 3, 12, 5, 10, 11],
                [0, 9, 14, 7, 4, 13, 2, 11, 8, 1, 6, 3, 12, 5, 10, 15],
                [0, 9, 14, 11, 4, 13, 2, 7, 8, 1, 6, 15, 12, 5, 10, 3]
            ][wordSize]
            let initWord: UInt32 = [0xca025ddc, 0x823dc546, 0xc9420583, 0xc298225f][wordSize]
            let initBytes = ByteHelpers.le32(initWord)
            let initial = ByteHelpers.concat(initBytes, initBytes, initBytes, initBytes)
            let mk = (0..<initial.count).map { i in initial[i] ^ key[i % key.count] }
            var expanded = [UInt8](repeating: 0, count: 48)
            expanded.replaceSubrange(0..<16, with: mk)
            var rounds = 8
            for i in 4..<12 {
                let at = 4 * (i - 1)
                var a = Int(expanded[at])
                var b = Int(expanded[at + 1])
                var c = Int(expanded[at + 2])
                var d = Int(expanded[at + 3])
                if (i & 3) == 0 {
                    let t = (Int(initWord >> (rounds & 24)) ^ Int(box[b])) & 255
                    b = Int(box[c])
                    c = Int(box[d])
                    d = Int(box[a])
                    a = t
                }
                rounds += 2
                expanded[at + 4] = UInt8((a ^ Int(expanded[at - 12])) & 0xFF)
                expanded[at + 5] = UInt8((b ^ Int(expanded[at - 11])) & 0xFF)
                expanded[at + 6] = UInt8((c ^ Int(expanded[at - 10])) & 0xFF)
                expanded[at + 7] = UInt8((d ^ Int(expanded[at - 9])) & 0xFF)
            }
            keys = (0..<12).map { i in (0..<4).map { j in Int(expanded[i * 4 + j]) } }
        }

        private func block(_ value: [UInt8]) -> [UInt8] {
            var rows = (0..<4).map { i in (0..<4).map { j in Int(value[i * 4 + j]) } }
            func addCon(_ offset: Int) {
                for i in 0..<4 { for j in 0..<4 { rows[i][j] ^= keys[offset + i][con2[j]] } }
            }
            addCon(0)
            for round in 1...2 {
                for i in 0..<4 { for j in 0..<4 { rows[i][j] = Int(box[rows[i][j]]) } }
                let old = rows
                for i in 0..<4 { rows[i] = old[con2[i]] }
                let b = (0..<16).map { idx in rows[idx / 4][idx % 4] }
                for idx in 0..<16 { rows[idx / 4][idx % 4] = b[order[idx]] }
                if round == 1 {
                    let beforeMix = rows
                    for i in 0..<4 { rows[i] = (0..<4).map { j in beforeMix[i][con2[j]] } }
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
                addCon(round * 4)
            }
            for i in 0..<4 { for j in 0..<4 { rows[i][j] ^= keys[4 + i][j] } }
            var out = [UInt8](repeating: 0, count: 16)
            for i in 0..<4 { for j in 0..<4 { out[i * 4 + j] = UInt8(rows[i][j] & 0xFF) } }
            return out
        }

        func encrypt(_ data: [UInt8], iv: [UInt8]) -> [UInt8] {
            var plaintext = [UInt8](repeating: 0, count: 32)
            for i in 0..<31 {
                let at = i * 8
                let n0 = (Int(data[at]) >> 4) & 2
                let n1 = n0 | (Int(data[at + 1]) & 64)
                let n2 = n1 | ((Int(data[at + 2]) >> 2) & 1)
                let n3 = n2 | ((Int(data[at + 3]) << 3) & 128)
                let n4 = n3 | ((Int(data[at + 4]) >> 1) & 4)
                let n5 = n4 | ((Int(data[at + 5]) << 3) & 16)
                let n6 = n5 | ((Int(data[at + 6]) << 5) & 32)
                plaintext[i] = UInt8((n6 | ((Int(data[at + 7]) >> 4) & 8)) & 0xFF)
            }
            plaintext[31] = 1
            let first = block(ByteHelpers.xor(Array(plaintext[0..<16]), iv))
            let second = block(ByteHelpers.xor(Array(plaintext[16..<32]), first))
            let key = ByteHelpers.concat(first, second)
            var out = data
            for i in 0..<31 {
                let at = i * 8
                let k = Int(key[i])
                out[at] = UInt8(((Int(out[at]) & 0xdf) | ((k << 4) & 32)) & 0xFF)
                out[at + 1] = UInt8(((Int(out[at + 1]) & 0xbf) | (k & 64)) & 0xFF)
                out[at + 2] = UInt8(((Int(out[at + 2]) & 0xfb) | ((k << 2) & 4)) & 0xFF)
                out[at + 3] = UInt8(((Int(out[at + 3]) & 0xef) | ((k >> 3) & 16)) & 0xFF)
                out[at + 4] = UInt8(((Int(out[at + 4]) & 0xf7) | ((k + k) & 8)) & 0xFF)
                out[at + 5] = UInt8(((Int(out[at + 5]) & 0xfd) | ((k >> 3) & 2)) & 0xFF)
                out[at + 6] = UInt8(((Int(out[at + 6]) & 0xfe) | ((k >> 5) & 1)) & 0xFF)
                out[at + 7] = UInt8(((Int(out[at + 7]) & 0x7f) | ((k << 4) & 128)) & 0xFF)
            }
            return ByteHelpers.concat([key[31]], out)
        }
    }

    private static func xmxorLegacy(_ data: [UInt8], _ key: [UInt8]) -> [UInt8] {
        var encoded = [UInt8](repeating: 0, count: data.count)
        for i in 0..<data.count {
            let at = (i * 4) & 28
            let d0 = Int(key[at])
            let d1 = Int(key[at + 1])
            let b = Int(data[i])
            var d2 = (((b << 4) | (b >> 4)) & 255) &+ d0
            d2 = (~d2) ^ d1
            d2 = (((d2 & 255) << 3) | ((d2 & 255) >> 5)) & 255
            d2 = (d2 &+ d1) & 255
            d2 = (d2 ^ d0) & 255
            encoded[data.count - i - 1] = UInt8((~d2) & 255)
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
        for i in 0..<(encoded.count - 1) { sum &+= Int(encoded[i + 1]) }
        encoded[0] = UInt8(((Int(encoded[0]) ^ Int(encoded[1])) &+ sum) & 0xFF)
        return encoded
    }

    private static func deviceProto(_ deviceId: String) -> [UInt8] {
        ProtoWriter()
            .putSint(1, 1).putSint(2, 2).putString(3, "8662").putString(4, deviceId)
            .putString(5, processNonce).putString(6, "!noperm!")
            .putSint(7, -888888).putSint(8, -888888).putSint(9, 3).putSint(10, -888888)
            .putString(11, "!notset!").putString(12, "Asia/Shanghai,8").putString(13, "zh_CN")
            .putSint(14, 4)
            .putFloat(16, 0).putFloat(17, 0).putFloat(18, 0).putFloat(19, 0).putFloat(20, 0).putFloat(21, 0)
            .putString(22, "16").putSint(23, 41).putSint(24, 36)
            .putSint(25, processStarted).putSint(26, processStarted).putSint(27, processStarted).putSint(28, processStarted)
            .putSint(29, -1).putString(30, "25053RT47C").putString(31, "Redmi")
            .putString(32, "25053RT47C").putString(33, "25053RT47C").putString(34, "Xiaomi")
            .putString(35, "Redmi").putString(36, "Redmi").putSint(38, 31)
            .toByteArray()
    }

    private static func buildMedusaLegacy(url: String, body: [UInt8]?, khronos: UInt32, deviceId: String, versionName: String) -> String {
        let bodyMd5: [UInt8] = (body != nil && !(body!.isEmpty)) ? ByteHelpers.md5(body!) : [UInt8](repeating: 0, count: 16)
        let queryPart = url.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).count > 1
            ? String(url.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false)[1])
            : url
        let queryBytes = Array(queryPart.utf8)
        let querySm3 = Sm3.digest(queryBytes)
        let tsBytes = ByteHelpers.le32(khronos)
        let queryBodyTs = hashF13Legacy(querySm3, bodyMd5, tsBytes, khronos)
        let nested = ProtoWriter().putSint(1, 111).putSint(2, 10).putSint(3, 694367).putSint(5, 586952199).toByteArray()
        let messageRand = Int64(ByteHelpers.randomUInt32())
        let envLaunch = Int64(ByteHelpers.randomInt(bound: 21) + 100)
        let envPid = Int64(ByteHelpers.randomInt(bound: 2000) + 10001)
        let innerEnv = ProtoWriter()
            .putSint(1, ByteHelpers.nowSec())
            .putSint(2, -2)
            .putSint(4, 200)
            .toByteArray()
        let env = ProtoWriter()
            .putSint(1, envLaunch).putSint(2, 146331399).putSint(3, 146331396).putSint(5, 7)
            .putString(6, "v04.06.04.03-bugfix").putSint(7, envPid)
            .putBytes(12, deviceProto(deviceId)).putBytes(13, innerEnv).putString(14, versionName)
            .toByteArray()
        let queryHash = Sm3.digest(ByteHelpers.concat(queryBytes, bodyMd5, Array("none".utf8)))
        let kSigned = Int64(Int32(bitPattern: khronos))
        let message = ProtoWriter()
            .putBytes(1, ByteHelpers.hexToBytes("f7e85ffad7d7dc3bd62ac87057cf6118"))
            .putSint(2, 3).putSint(3, messageRand).putString(4, "8662").putString(5, deviceId)
            .putString(6, "1588093228").putString(7, versionName).putString(8, "v04.06.04-ml-android")
            .putSint(9, 67503104).putBytes(10, ByteHelpers.hexToBytes("4001000000000000"))
            .putSint(12, kSigned).putBytes(13, queryBodyTs).putBytes(14, Array(querySm3[0..<6]))
            .putBytes(15, nested).putString(16, processNonce).putSint(17, kSigned)
            .putBytes(19, queryHash).putString(20, "none").putSint(21, 312).putBytes(23, env)
            .putString(24, "{\"cmr\":16777216,\"cmr2\":16777216,\"un_h\":1879194040,\"vpn\":0,\"kd\":0,\"fkd\":3672518972,\"pd\":-1872573247,\"dyn\":\"\",\"do\":0,\"tk\":true}")
            .toByteArray()

        let random = ByteHelpers.randomUInt32()
        let signKey = ByteHelpers.hexToBytes("8ebdfa3806ecc5cee79423e6029ed82540bc2218bb7eaef71cb691f7aa8aa2f5")
        let hash = Sm3.digest(ByteHelpers.concat(signKey, ByteHelpers.le32(random), signKey))
        let d1 = (random >> 16) & 255
        let d2 = ~(((d1 << 11) | (random >> 24)) ^ (d1 >> 5) ^ d1)
        let seed = ByteHelpers.le32(d2)
        var transformed = Array(ByteHelpers.concat(ByteHelpers.hexToBytes("4001000000000000"), xmxorLegacy(message, hash)).reversed())
        for i in 0..<transformed.count {
            transformed[i] ^= seed[(~i) & 3]
        }
        let check = (UInt32(querySm3[0] & 63) << 14) | 0x18000001 | (UInt32(queryBodyTs[0] & 63) << 8)
        let packed = ByteHelpers.concat(
            [0x35],
            ByteHelpers.le32(ByteHelpers.randomUInt32()),
            ByteHelpers.le32(check),
            transformed,
            [UInt8((random >> 16) & 255), UInt8((random >> 24) & 255)]
        )
        let encrypted = AesV3(key: ByteHelpers.hexToBytes("f1593376766ea98d34f31b057a9d5be4"), khronos: khronos)
            .encrypt(packed, iv: ByteHelpers.hexToBytes("1fe109a4125283f418de9e051a969e12"))
        let version = ByteHelpers.hexToBytes("03000000f7e85ffad7d7dc3bd62ac87057cf6118")
        var prefix = [UInt8](repeating: 0, count: 20)
        var off = 0
        while off < 20 {
            ByteHelpers.writeUInt32LE(&prefix, off, ByteHelpers.readUInt32LE(version, off) ^ khronos)
            off += 4
        }
        return ByteHelpers.base64Encode(
            ByteHelpers.concat(prefix, [UInt8(random & 255), UInt8((random >> 8) & 255), 0, 1], encrypted)
        )
    }

    private static func heliosLegacy(_ khronos: UInt32) -> String {
        let random = ByteHelpers.randomUInt32()
        let data = ByteHelpers.concat(ByteHelpers.le32(random), Array("8662".utf8))
        let ascii = Array(ByteHelpers.bytesToHex(ByteHelpers.md5(data)).utf8)
        var words: [UInt64] = (0..<4).map { i in ByteHelpers.readUInt64LE(ascii, i * 8) }
        var table = [UInt64](repeating: 0, count: 35)
        table[0] = words[0]
        var b0 = words.removeFirst()
        var b8 = words.removeFirst()
        for i in 0..<34 {
            var x8 = (ByteHelpers.ror64(b8, 8) &+ b0) ^ UInt64(i)
            words.append(x8)
            x8 ^= ByteHelpers.ror64(b0, 61)
            table[i + 1] = x8
            b0 = x8
            b8 = words.removeFirst()
        }
        let text = Array("\(Int32(bitPattern: khronos))-1588093228-8662".utf8)
        let padLen = 16 - (text.count % 16)
        var pad = text
        pad.append(contentsOf: [UInt8](repeating: UInt8(padLen), count: padLen))
        var output = [UInt8](repeating: 0, count: pad.count)
        var at = 0
        while at < pad.count {
            var a = ByteHelpers.readUInt64LE(pad, at)
            var b = ByteHelpers.readUInt64LE(pad, at + 8)
            for i in 0..<34 {
                b = table[i] ^ (a &+ ByteHelpers.ror64(b, 8))
                a = b ^ ByteHelpers.ror64(a, 61)
            }
            ByteHelpers.writeUInt64LE(&output, at, a)
            ByteHelpers.writeUInt64LE(&output, at + 8, b)
            at += 16
        }
        return ByteHelpers.base64Encode(ByteHelpers.concat(ByteHelpers.le32(random), output))
    }

    private static func branchOf(_ url: String, _ body: [UInt8]?, _ khronos: UInt32) -> UInt32 {
        let bodyMd5: [UInt8] = (body != nil && !(body!.isEmpty)) ? ByteHelpers.md5(body!) : [UInt8](repeating: 0, count: 16)
        let queryPart = url.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).count > 1
            ? String(url.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false)[1])
            : url
        let q = Sm3.digest(Array(queryPart.utf8))
        let iv = getIv(getIv(getIv(0x20230928, q), bodyMd5), ByteHelpers.le32(khronos))
        let low = iv & 15
        return low &- (((low &* 171) >> 9) &* 3)
    }

    public static func mixModeXor5Hex(_ plain: String) -> String {
        let xored = Array(plain.utf8).map { $0 ^ 0x05 }
        return ByteHelpers.bytesToHex(xored, uppercase: false)
    }

    public static func signedMetadataRequest(
        apiPath: String,
        values: [(String, String)],
        payloadJson: String? = nil,
        host: String = "api5-normal-sinfonlineb.fqnovel.com",
        cookieHeader: String? = nil,
        identity: DeviceIdentity? = nil
    ) throws -> MetadataSignedRequest {
        let body = payloadJson.map { Array($0.utf8) }
        var deviceList = metadataDevice
        if let id = identity {
            setParam(&deviceList, "iid", id.iid)
            setParam(&deviceList, "device_id", id.deviceId)
            setParam(&deviceList, "cdid", id.cdid)
        }
        let activeDeviceId = deviceList.first(where: { $0.0 == "device_id" })?.1 ?? ""
        let nowMs = ByteHelpers.nowMs()
        let khronos = UInt32(truncatingIfNeeded: nowMs / 1000)
        var query = ""
        var url = ""
        var ticket = nowMs
        var found = false
        for n in 0..<128 {
            ticket = nowMs + Int64(n)
            var params = mergeParams(values, deviceList)
            setParam(&params, "ts", String(Int32(bitPattern: khronos)))
            setParam(&params, "_rticket", String(ticket))
            query = ByteHelpers.encodeQueryParams(params)
            url = "https://\(host)\(apiPath)?\(query)"
            if branchOf(url, body, khronos) == 0 {
                found = true
                break
            }
        }
        guard found else { throw PiguoError.message("无法生成 App 目录请求签名") }
        var headers: [String: String] = [
            "User-Agent": videoUA.replacingOccurrences(of: "71332", with: "73532"),
            "Accept": "application/json",
            "x-xs-from-web": "0",
            "sdk-version": "2",
            "x-ss-dp": "8662",
            "x-tt-store-region": "cn",
            "x-tt-store-region-src": "did",
            "x-ss-req-ticket": String(ticket),
            "x-khronos": String(Int32(bitPattern: khronos)),
            "x-gorgon": xGorgon(query: query, body: body, timestamp: khronos, random: ByteHelpers.randomInt(bound: 65536)),
            "x-ladon": ByteHelpers.base64Encode(ByteHelpers.be32(khronos)),
            "x-argus": ByteHelpers.base64Encode(ByteHelpers.le32(khronos)),
            "x-helios": heliosLegacy(khronos),
            "x-medusa": buildMedusaLegacy(url: url, body: body, khronos: khronos, deviceId: activeDeviceId, versionName: "7.3.5.32"),
            "x-tt-dt": ""
        ]
        if let c = cookieHeader, !c.isEmpty { headers["Cookie"] = c }
        if let b = body {
            headers["Content-Type"] = "application/json; charset=utf-8"
            headers["x-ss-stub"] = ByteHelpers.bytesToHex(ByteHelpers.md5(b), uppercase: true)
        }
        return MetadataSignedRequest(url: url, headers: headers, body: body)
    }

    public static func signedAppRequest(
        apiPath: String,
        values: [(String, String)] = [],
        bodyBytes: [UInt8]? = nil,
        contentType: String = "application/json; charset=utf-8",
        identity: DeviceIdentity,
        host: String = "api5-normal-sinfonlineb.fqnovel.com",
        cookieHeader: String? = nil,
        csrfToken: String? = nil,
        xTtToken: String? = nil,
        isLoggedIn: Bool? = nil
    ) throws -> MetadataSignedRequest {
        let loggedIn = isLoggedIn ?? !(cookieHeader?.isEmpty ?? true)
        var device = baseDevice
        setParam(&device, "version_code", "73932")
        setParam(&device, "version_name", "7.3.9.32")
        setParam(&device, "manifest_version_code", "73932")
        setParam(&device, "update_version_code", "73932")
        setParam(&device, "pv_player", "73932")
        setParam(&device, "iid", identity.iid)
        setParam(&device, "device_id", identity.deviceId)
        setParam(&device, "cdid", identity.cdid)

        let nowMs = ByteHelpers.nowMs()
        let khronos = UInt32(truncatingIfNeeded: nowMs / 1000)
        var query = ""
        var url = ""
        var ticket = nowMs
        var found = false
        for n in 0..<128 {
            ticket = nowMs + Int64(n)
            var params = mergeParams(values, device)
            setParam(&params, "ts", String(Int32(bitPattern: khronos)))
            setParam(&params, "_rticket", String(ticket))
            query = ByteHelpers.encodeQueryParams(params)
            url = "https://\(host)\(apiPath)?\(query)"
            if branchOf(url, bodyBytes, khronos) == 0 {
                found = true
                break
            }
        }
        guard found else { throw PiguoError.message("无法生成 App 请求签名") }
        var headers: [String: String] = [
            "User-Agent": videoUA.replacingOccurrences(of: "71332", with: "73932"),
            "Accept": "application/json",
            "x-xs-from-web": "0",
            "sdk-version": "2",
            "passport-sdk-version": "5051452",
            "x-ss-dp": "8662",
            "x-tt-store-region": "cn",
            "x-tt-store-region-src": loggedIn ? "uid" : "did",
            "x-ss-req-ticket": String(ticket),
            "x-khronos": String(Int32(bitPattern: khronos)),
            "x-gorgon": xGorgon(query: query, body: bodyBytes, timestamp: khronos, random: ByteHelpers.randomInt(bound: 65536)),
            "x-ladon": ByteHelpers.base64Encode(ByteHelpers.be32(khronos)),
            "x-argus": ByteHelpers.base64Encode(ByteHelpers.le32(khronos)),
            "x-helios": heliosLegacy(khronos),
            "x-medusa": buildMedusaLegacy(url: url, body: bodyBytes, khronos: khronos, deviceId: identity.deviceId, versionName: "7.3.9.32"),
            "x-tt-dt": ""
        ]
        if let c = cookieHeader, !c.isEmpty { headers["Cookie"] = c }
        if let csrf = csrfToken, !csrf.isEmpty { headers["x-tt-passport-csrf-token"] = csrf }
        if let tok = xTtToken, !tok.isEmpty { headers["x-tt-token"] = tok }
        if let b = bodyBytes {
            headers["Content-Type"] = contentType
            headers["x-ss-stub"] = ByteHelpers.bytesToHex(ByteHelpers.md5(b), uppercase: true)
        }
        return MetadataSignedRequest(url: url, headers: headers, body: bodyBytes)
    }

    public static func signedSearchRequest(
        keyword: String,
        page: Int,
        searchId: String? = nil,
        passback: String? = nil,
        nextOffset: Int? = nil,
        identity: DeviceIdentity,
        cookieHeader: String? = nil,
        isLoggedIn: Bool? = nil
    ) throws -> MetadataSignedRequest {
        let loggedIn = isLoggedIn ?? !(cookieHeader?.isEmpty ?? true)
        var device = baseDevice
        setParam(&device, "version_code", "72232")
        setParam(&device, "version_name", "7.2.2.32")
        setParam(&device, "manifest_version_code", "72232")
        setParam(&device, "update_version_code", "72232")
        setParam(&device, "pv_player", "72232")
        setParam(&device, "iid", identity.iid)
        setParam(&device, "device_id", identity.deviceId)
        setParam(&device, "cdid", identity.cdid)

        let nowMs = ByteHelpers.nowMs()
        let khronos = UInt32(truncatingIfNeeded: nowMs / 1000)
        let offset = nextOffset ?? ((page - 1) * 20)
        var query = ""
        var url = ""
        var ticket = nowMs
        var found = false
        for n in 0..<128 {
            ticket = nowMs + Int64(n)
            var params = device
            setParam(&params, "query", String(keyword.prefix(80)))
            setParam(&params, "count", "20")
            setParam(&params, "tab_type", "11")
            setParam(&params, "bookshelf_search_plan", "4")
            setParam(&params, "use_correct", "true")
            setParam(&params, "user_is_login", loggedIn ? "1" : "0")
            if let sid = searchId, !sid.isEmpty { setParam(&params, "search_id", sid) }
            if let pb = passback, !pb.isEmpty { setParam(&params, "passback", pb) }
            setParam(&params, "offset", String(offset))
            setParam(&params, "ts", String(Int32(bitPattern: khronos)))
            setParam(&params, "_rticket", String(ticket))
            query = ByteHelpers.encodeQueryParams(params)
            url = "\(searchApi)?\(query)"
            if branchOf(url, nil, khronos) == 0 {
                found = true
                break
            }
        }
        guard found else { throw PiguoError.message("无法生成搜索请求签名") }
        var headers: [String: String] = [
            "User-Agent": searchUA,
            "Accept": "application/json; charset=utf-8,application/x-protobuf",
            "x-ss-req-ticket": String(ticket),
            "x-tt-request-tag": "t=0;n=0",
            "sdk-version": "2",
            "passport-sdk-version": "6031190",
            "x-tt-store-region": "cn",
            "x-tt-store-region-src": "did",
            "x-xs-from-web": "0",
            "x-khronos": String(Int32(bitPattern: khronos)),
            "x-ladon": ByteHelpers.base64Encode(ByteHelpers.be32(khronos)),
            "x-argus": ByteHelpers.base64Encode(ByteHelpers.le32(khronos)),
            "x-gorgon": xGorgon(query: query, body: nil, timestamp: khronos, random: ByteHelpers.randomInt(bound: 65536)),
            "x-helios": heliosLegacy(khronos),
            "x-medusa": buildMedusaLegacy(url: url, body: nil, khronos: khronos, deviceId: identity.deviceId, versionName: "7.2.2.32"),
            "x-tt-dt": ""
        ]
        if let c = cookieHeader, !c.isEmpty { headers["Cookie"] = c }
        return MetadataSignedRequest(url: url, headers: headers, body: nil)
    }

    // ---- playback-signature.js (Argus/Ladon/Simon) ----

    private static let licenseId: Int64 = 1611921764
    private static let argusSignKey = ByteHelpers.hexToBytes("fc78e0a9657a0c748ce51559903ccf03510e51d3cff232d71343e88a321c5304")
    private static let argusAesKey = ByteHelpers.hexToBytes("d31e3718288a1027baab59f146a09a9c")
    private static let argusAesIv = ByteHelpers.hexToBytes("ea180a0336ed352fcd24e4d50018ae54")
    private static let argusMagic8 = ByteHelpers.hexToBytes("f2f7fcfff2f7fcff")
    private static let argusTail9 = ByteHelpers.hexToBytes("eafb2cfe8568519154")

    private static func pad16(_ data: [UInt8]) -> [UInt8] {
        let pad = 16 - (data.count % 16)
        var out = data
        out.append(contentsOf: [UInt8](repeating: UInt8(pad), count: pad))
        return out
    }

    private static func simonKeyExpansion(_ key: [UInt64]) -> [UInt64] {
        var expanded = [UInt64](repeating: 0, count: 72)
        for i in 0..<4 { expanded[i] = key[i] }
        let constant: UInt64 = 0x3dc94c3a046d678b
        for i in 4..<72 {
            var tmp = ByteHelpers.ror64(expanded[i - 1], 3) ^ expanded[i - 3]
            tmp ^= ByteHelpers.ror64(tmp, 1)
            let bit = (constant >> ((i - 4) % 62)) & 1
            expanded[i] = (~expanded[i - 4]) ^ tmp ^ bit ^ 3
        }
        return expanded
    }

    private static func simonEncrypt(_ left: UInt64, _ right: UInt64, _ key: [UInt64]) -> (UInt64, UInt64) {
        var x = left
        var y = right
        for rk in simonKeyExpansion(key) {
            let prev = y
            y = x ^ (ByteHelpers.rol64(y, 1) & ByteHelpers.rol64(y, 8)) ^ ByteHelpers.rol64(y, 2) ^ rk
            x = prev
        }
        return (x, y)
    }

    private static func queryParam(_ query: String, _ name: String) -> String? {
        for part in query.split(separator: "&") {
            let pieces = part.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            let k = String(pieces[0]).replacingOccurrences(of: "+", with: " ").removingPercentEncoding ?? String(pieces[0])
            if k == name {
                if pieces.count < 2 { return "" }
                return String(pieces[1]).replacingOccurrences(of: "+", with: " ").removingPercentEncoding ?? String(pieces[1])
            }
        }
        return nil
    }

    private static func argusSign(query: String, stubHex: String, ts: Int64, aid: Int64, deviceId: String, randField: UInt32) -> String {
        let bodyHash: [UInt8]
        if stubHex.isEmpty {
            bodyHash = Array(Sm3.digest([UInt8](repeating: 0, count: 16))[0..<6])
        } else if stubHex.range(of: "^(?:[a-fA-F\\d]{2})+$", options: .regularExpression) != nil {
            bodyHash = Array(Sm3.digest(ByteHelpers.hexToBytes(stubHex))[0..<6])
        } else {
            bodyHash = Array(Sm3.digest([])[0..<6])
        }
        let queryHash = Array(Sm3.digest(query.isEmpty ? [UInt8](repeating: 0, count: 16) : Array(query.utf8))[0..<6])

        let p15 = ProtoWriter().putVarint(1, 1).putVarint(2, 1).putVarint(3, 1).putVarint(7, 0xc792eccc).toByteArray()
        let p23 = ProtoWriter().putString(1, "NX551J").putVarint(2, 8196).putVarint(4, 0x80e0d800).toByteArray()
        let bean = ProtoWriter()
            .putVarint(1, 1077940818).putVarint(2, 2).putVarint(3, Int64(randField))
            .putString(4, String(aid == 0 ? 1967 : aid)).putString(5, deviceId)
            .putString(6, String(licenseId))
            .putString(7, queryParam(query, "version_name") ?? "")
            .putString(8, "v04.04.05-ov-android")
            .putVarint(9, 134744640).putBytes(10, [UInt8](repeating: 0, count: 8)).putVarint(11, 0).putVarint(12, ts << 1)
            .putBytes(13, bodyHash).putBytes(14, queryHash)
            .putBytes(15, p15).putString(16, "").putString(20, "none").putVarint(21, 738)
            .putBytes(23, p23).putVarint(25, 2)
            .toByteArray()

        let protobuf = pad16(bean)
        let key = (0..<4).map { i in ByteHelpers.readUInt64LE(argusSignKey, i * 8) }
        var blocks: [[UInt8]] = []
        var at = 0
        while at < protobuf.count {
            let (l, r) = simonEncrypt(
                ByteHelpers.readUInt64LE(protobuf, at),
                ByteHelpers.readUInt64LE(protobuf, at + 8),
                key
            )
            blocks.append(ByteHelpers.le64(l))
            blocks.append(ByteHelpers.le64(r))
            at += 16
        }
        var framed = ByteHelpers.concatList([argusMagic8] + blocks + [argusTail9])
        for i in 8..<framed.count {
            framed[i] ^= argusMagic8[i % 8]
        }
        let padded = pad16(ByteHelpers.concat(Array(framed.reversed()), Array("ao".utf8)))
        let enc = ByteHelpers.aesCbcEncrypt(key: argusAesKey, iv: argusAesIv, data: padded, padding: false)
        return ByteHelpers.base64Encode(ByteHelpers.concat(ByteHelpers.hexToBytes("f281"), enc))
    }

    private static func ladonEncrypt(ts: Int64, aid: Int64, randomBytes: [UInt8]) -> String {
        let aidText = String(aid)
        let digestHex = ByteHelpers.bytesToHex(ByteHelpers.md5(ByteHelpers.concat(randomBytes, Array(aidText.utf8))))
        let ascii = Array(digestHex.utf8)
        let words = (0..<4).map { i in ByteHelpers.readUInt64LE(ascii, i * 8) }
        var table = [UInt64](repeating: 0, count: 35)
        table[0] = words[0]
        var queue = [words[2], words[3]]
        var b0 = words[0]
        var b8 = words[1]
        for i in 0..<34 {
            var x8 = (ByteHelpers.ror64(b8, 8) &+ b0) ^ UInt64(i)
            queue.append(x8)
            x8 ^= ByteHelpers.rol64(b0, 3)
            table[i + 1] = x8
            b0 = x8
            b8 = queue.removeFirst()
        }
        let input = pad16(Array("\(ts)-\(licenseId)-\(aidText)".utf8))
        var out = [UInt8](repeating: 0, count: input.count)
        var at = 0
        while at < input.count {
            var a = ByteHelpers.readUInt64LE(input, at)
            var b = ByteHelpers.readUInt64LE(input, at + 8)
            for i in 0..<34 {
                b = table[i] ^ (a &+ ByteHelpers.ror64(b, 8))
                a = b ^ ByteHelpers.rol64(a, 3)
            }
            ByteHelpers.writeUInt64LE(&out, at, a)
            ByteHelpers.writeUInt64LE(&out, at + 8, b)
            at += 16
        }
        return ByteHelpers.base64Encode(ByteHelpers.concat(randomBytes, out))
    }

    private static func v5ProfileParams(_ identity: DeviceIdentity, currentAppProfile: Bool) -> [(String, String)] {
        if currentAppProfile {
            return [
                ("aid", "8662"),
                ("app_name", "novelread"),
                ("version_code", "74532"),
                ("version_name", "7.4.5.32"),
                ("update_version_code", "74532"),
                ("manifest_version_code", "74532"),
                ("os", "android"),
                ("ssmix", "a"),
                ("channel", "update_64"),
                ("device_platform", "android"),
                ("device_type", "25053RT47C"),
                ("device_brand", "Redmi"),
                ("os_version", "16"),
                ("os_api", "36"),
                ("ac", "wifi"),
                ("language", "zh"),
                ("host_abi", "arm64-v8a"),
                ("iid", identity.iid),
                ("cdid", identity.cdid),
                ("device_id", identity.deviceId)
            ]
        } else {
            return [
                ("aid", "8662"),
                ("app_name", "novelread"),
                ("version_code", "74332"),
                ("version_name", "7.4.3.32"),
                ("channel", "vivo_8662_64"),
                ("device_platform", "android"),
                ("device_type", "PGT-AN10"),
                ("os_version", "12"),
                ("update_version_code", "74332"),
                ("iid", identity.iid),
                ("cdid", identity.cdid),
                ("device_id", identity.deviceId)
            ]
        }
    }

    public static func buildV5PlaybackRequest(
        payloadJson: String,
        identity: DeviceIdentity,
        alternateHost: Bool = false,
        hostOverride: String? = nil,
        cookieHeader: String? = nil,
        apiPath: String = "/novel/player/multi_video_model/v1/",
        currentAppProfile: Bool = true
    ) throws -> MetadataSignedRequest {
        let gzipBody = ByteHelpers.gzip(Array(payloadJson.utf8))
        let targetHost = hostOverride ?? (alternateHost ? "api5-normal-sinfonlinea.fqnovel.com" : "api5-normal-sinfonlineb.fqnovel.com")
        let base = "https://\(targetHost)\(apiPath)"
        let signed = try PlaybackV5Signer.sign(
            baseUrl: base,
            values: v5ProfileParams(identity, currentAppProfile: currentAppProfile),
            gzipBody: gzipBody
        )
        let ua = (currentAppProfile && apiPath == preloadPlaybackPath) ? "okhttp/4.12.0" : playbackUA
        var headers = signed.headers
        headers["User-Agent"] = ua
        headers["Accept"] = "application/json"
        headers["Content-Type"] = "application/json; charset=utf-8"
        headers["Content-Encoding"] = "gzip"
        if let c = cookieHeader, !c.isEmpty { headers["Cookie"] = c }
        return MetadataSignedRequest(url: signed.url, headers: headers, body: gzipBody)
    }

    public static func buildV5SingleVideoModelGetRequest(
        vid: String,
        identity: DeviceIdentity,
        hostOverride: String = currentPlaybackHost,
        cookieHeader: String? = nil
    ) throws -> MetadataSignedRequest {
        let base = "https://\(hostOverride)\(videoModelPath)"
        var values = v5ProfileParams(identity, currentAppProfile: true)
        values.append(contentsOf: [
            ("video_id", vid),
            ("video_id_type", "0"),
            ("device_level", "1"),
            ("need_all_video_definition", "1"),
            ("need_mp4_align", "0"),
            ("use_os_player", "0"),
            ("video_platform", "1024"),
            ("source", "0")
        ])
        let signed = try PlaybackV5Signer.sign(baseUrl: base, values: values, gzipBody: nil)
        var headers = signed.headers
        headers["User-Agent"] = playbackUA
        headers["Accept"] = "application/json"
        if let c = cookieHeader, !c.isEmpty { headers["Cookie"] = c }
        return MetadataSignedRequest(url: signed.url, headers: headers, body: nil)
    }

    public static func buildV5VideoTabRequest(
        vid: String,
        identity: DeviceIdentity,
        hostOverride: String = videoTabHosts[0],
        cookieHeader: String? = nil
    ) throws -> MetadataSignedRequest {
        let base = "https://\(hostOverride)/reading/bookapi/video_tab/multi_video_model/v1/"
        var values = v5ProfileParams(identity, currentAppProfile: true)
        values.append(contentsOf: [
            ("video_id", vid),
            ("video_id_type", "0"),
            ("device_level", "1"),
            ("need_all_video_definition", "1"),
            ("need_mp4_align", "0"),
            ("use_os_player", "0"),
            ("video_platform", "1024"),
            ("source", "0"),
            ("from_video_id", "")
        ])
        let signed = try PlaybackV5Signer.sign(baseUrl: base, values: values, gzipBody: nil)
        var headers = signed.headers
        headers["User-Agent"] = videoUA.replacingOccurrences(of: "71332", with: "73932")
        headers["Accept"] = "application/json; charset=utf-8"
        headers["Accept-Language"] = "zh-CN,zh;q=0.9"
        if let c = cookieHeader, !c.isEmpty { headers["Cookie"] = c }
        return MetadataSignedRequest(url: signed.url, headers: headers, body: nil)
    }

    public static func buildLegacyPlaybackRequest(
        payloadJson: String,
        identity: DeviceIdentity,
        hostOverride: String = "api5-normal-sinfonlineb.fqnovel.com",
        cookieHeader: String? = nil
    ) -> MetadataSignedRequest {
        var params = baseDevice
        setParam(&params, "version_code", "74332")
        setParam(&params, "version_name", "7.4.3.32")
        setParam(&params, "manifest_version_code", "74332")
        setParam(&params, "update_version_code", "74332")
        setParam(&params, "pv_player", "74332")
        setParam(&params, "device_id", identity.deviceId)
        setParam(&params, "iid", identity.iid)
        setParam(&params, "cdid", identity.cdid)
        return buildPlayerSignedRequest(
            apiUrl: "https://\(hostOverride)/novel/player/multi_video_model/v1/",
            queryParams: params,
            rawBody: Array(payloadJson.utf8),
            gzip: true,
            userAgent: videoUA.replacingOccurrences(of: "71332", with: "74332"),
            extraHeaders: [
                "x-tt-dt": "",
                "x-tt-store-region": "cn",
                "x-tt-store-region-src": "did",
                "Connection": "close"
            ],
            cookieHeader: cookieHeader
        )
    }

    public static func buildPlayerSignedRequest(
        apiUrl: String,
        queryParams: [(String, String)],
        rawBody: [UInt8]? = nil,
        gzip: Bool = true,
        userAgent: String = videoUA,
        accept: String = "application/json; charset=utf-8,application/x-protobuf",
        extraHeaders: [String: String] = [:],
        cookieHeader: String? = nil
    ) -> MetadataSignedRequest {
        let shouldGzip = (rawBody != nil) && gzip
        let body = shouldGzip ? ByteHelpers.gzip(rawBody!) : rawBody
        let nowMs = ByteHelpers.nowMs()
        let khronos = nowMs / 1000
        var params = queryParams
        setParam(&params, "ts", String(khronos))
        setParam(&params, "_rticket", String(nowMs))
        let query = ByteHelpers.encodeQueryParams(params)
        let aid = params.first(where: { $0.0 == "aid" }).flatMap { Int64($0.1) } ?? 8662
        let deviceId = params.first(where: { $0.0 == "device_id" })?.1 ?? ""
        let stub = (body != nil && !(body!.isEmpty)) ? ByteHelpers.bytesToHex(ByteHelpers.md5(body!), uppercase: false) : ""
        let ladon = ladonEncrypt(ts: khronos, aid: aid, randomBytes: ByteHelpers.randomBytes(4))
        let argus = argusSign(query: query, stubHex: stub, ts: khronos, aid: aid, deviceId: deviceId, randField: ByteHelpers.randomUInt32())
        var headers: [String: String] = [
            "User-Agent": userAgent,
            "Accept": accept,
            "x-ss-req-ticket": String(khronos * 1000),
            "sdk-version": "2",
            "x-xs-from-web": "0",
            "passport-sdk-version": "5051452",
            "x-ss-dp": String(aid),
            "x-khronos": String(khronos),
            "x-ladon": ladon,
            "x-argus": argus,
            "Content-Type": "application/json; charset=UTF-8"
        ]
        if !stub.isEmpty { headers["x-ss-stub"] = stub }
        if shouldGzip { headers["Content-Encoding"] = "gzip" }
        for (k, v) in extraHeaders { headers[k] = v }
        if let c = cookieHeader, !c.isEmpty { headers["Cookie"] = c }
        return MetadataSignedRequest(url: "\(apiUrl)?\(query)", headers: headers, body: body)
    }

    public static func buildPlayerVideoTabRequest(
        vid: String,
        identity: DeviceIdentity,
        hostOverride: String = videoTabHosts[0],
        cookieHeader: String? = nil
    ) -> MetadataSignedRequest {
        var values = v5ProfileParams(identity, currentAppProfile: false)
        values.append(contentsOf: [
            ("video_id", vid),
            ("video_id_type", "0"),
            ("device_level", "1"),
            ("need_all_video_definition", "1"),
            ("need_mp4_align", "0"),
            ("use_os_player", "0"),
            ("video_platform", "1024"),
            ("source", "0"),
            ("from_video_id", "")
        ])
        return buildPlayerSignedRequest(
            apiUrl: "https://\(hostOverride)/reading/bookapi/video_tab/multi_video_model/v1/",
            queryParams: values,
            rawBody: nil,
            gzip: false,
            userAgent: videoUA,
            cookieHeader: cookieHeader
        )
    }

    public static func buildPlayerSingleTabRequest(
        vid: String,
        identity: DeviceIdentity,
        hostOverride: String = singleTabHost,
        cookieHeader: String? = nil
    ) -> MetadataSignedRequest {
        var values = v5ProfileParams(identity, currentAppProfile: false)
        values.append(contentsOf: [
            ("video_id", vid),
            ("video_id_type", "0"),
            ("device_level", "1"),
            ("need_all_video_definition", "true"),
            ("need_mp4_align", "false"),
            ("use_os_player", "false"),
            ("video_platform", "1024"),
            ("source", "0"),
            ("from_video_id", "")
        ])
        return buildPlayerSignedRequest(
            apiUrl: "https://\(hostOverride)\(singleTabPath)",
            queryParams: values,
            rawBody: nil,
            gzip: false,
            userAgent: videoUA.replacingOccurrences(of: "71332", with: "74332"),
            cookieHeader: cookieHeader
        )
    }

    public static func buildPlayerVideoDetailRequest(
        payloadJson: String,
        identity: DeviceIdentity,
        hostOverride: String = "api5-normal-sinfonlineb.fqnovel.com",
        cookieHeader: String? = nil
    ) -> MetadataSignedRequest {
        buildPlayerSignedRequest(
            apiUrl: "https://\(hostOverride)\(videoDetailPath)",
            queryParams: v5ProfileParams(identity, currentAppProfile: true),
            rawBody: Array(payloadJson.utf8),
            gzip: true,
            userAgent: videoUA,
            cookieHeader: cookieHeader
        )
    }
}
