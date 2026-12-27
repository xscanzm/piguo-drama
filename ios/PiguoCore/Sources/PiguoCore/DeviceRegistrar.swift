// SPDX-License-Identifier: GPL-3.0-only
// Port of jackotom/hongguo-drama src/native/playback-device.js.
import Foundation

public final class DeviceRegistrar {
    private static let registerUrls = [
        "https://log5-applog-lq.fqnovel.com/service/2/device_register/?tt_data=a&cronet_version=8d40f833_2026-03-03&ttnet_version=4.2.243.31-douyin&use_store_region_cookie=1",
        "https://log5-applog-lf.fqnovel.com/service/2/device_register/?tt_data=a&cronet_version=8d40f833_2026-03-03&ttnet_version=4.2.243.31-douyin&use_store_region_cookie=1",
        "https://log5-applog-hl.fqnovel.com/service/2/device_register/?tt_data=a&cronet_version=8d40f833_2026-03-03&ttnet_version=4.2.243.31-douyin&use_store_region_cookie=1",
        "https://log3-applog-lf.fqnovel.com/service/2/device_register/?tt_data=a&cronet_version=8d40f833_2026-03-03&ttnet_version=4.2.243.31-douyin&use_store_region_cookie=1",
        "https://log.snssdk.com/service/2/device_register/?tt_data=a&cronet_version=8d40f833_2026-03-03&ttnet_version=4.2.243.31-douyin&use_store_region_cookie=1"
    ]
    private static let kdfSalt = ByteHelpers.hexToBytes(
        "4dd4c2e6b83162090e52b3c7a6733ba41cb2462b829ab58a196b39db57177524" +
            "f49baf7f08e8d68d26a72e37c1a95a2f1f05a51892aef2949732b62a38aadd58"
    )
    private static let registerUA =
        "com.phoenix.read/72232 (Linux; U; Android 16; zh_CN; 25053RT47C; Build/BP2A.250605.031.A3)"

    private let httpClient: HttpClient
    private let identityFile: URL?
    private let lock = NSLock()
    private var cachedIdentity: DeviceIdentity?
    private var retryAfterMs: Int64 = 0

    public init(httpClient: HttpClient = .shared, identityFile: URL? = nil) {
        self.httpClient = httpClient
        self.identityFile = identityFile
        if let file = identityFile,
           let data = try? Data(contentsOf: file),
           let loaded = try? JSONDecoder().decode(DeviceIdentity.self, from: data),
           Self.isValidId(loaded.deviceId), Self.isValidId(loaded.iid), !loaded.cdid.isEmpty {
            self.cachedIdentity = loaded
        }
    }

    private static func isValidId(_ str: String) -> Bool {
        let trimmed = str.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.range(of: "^\\d{1,30}$", options: .regularExpression) != nil else { return false }
        return trimmed.contains { $0 >= "1" && $0 <= "9" }
    }

    private static func responseId(_ obj: JSONVal, name: String) -> String {
        let pref = obj.optString("\(name)_str").trimmingCharacters(in: .whitespacesAndNewlines)
        let candidate = pref.isEmpty ? obj.optString(name).trimmingCharacters(in: .whitespacesAndNewlines) : pref
        return isValidId(candidate) ? candidate : ""
    }

    private func persistIdentity(_ identity: DeviceIdentity) {
        guard let url = identityFile, let data = try? JSONEncoder().encode(identity) else { return }
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: url, options: .atomic)
    }

    public func pinIdentity(_ identity: DeviceIdentity) {
        lock.lock()
        cachedIdentity = identity
        retryAfterMs = 0
        lock.unlock()
    }

    public func getOrRegister(forceFresh: Bool = false, bypassCooldown: Bool = false) async throws -> DeviceIdentity {
        lock.lock()
        if !forceFresh, let cached = cachedIdentity {
            lock.unlock()
            return cached
        }
        let now = ByteHelpers.nowMs()
        if !bypassCooldown && now < retryAfterMs {
            lock.unlock()
            throw PiguoError.message("匿名播放设备注册冷却中，请稍后重试")
        }
        lock.unlock()

        let identity = try await registerInternal()
        lock.lock()
        cachedIdentity = identity
        retryAfterMs = 0
        lock.unlock()
        persistIdentity(identity)
        return identity
    }

    public func registerTemporary() async throws -> DeviceIdentity {
        try await registerInternal()
    }

    private func registerInternal() async throws -> DeviceIdentity {
        let now = ByteHelpers.nowMs()
        let cdid = UUID().uuidString.lowercased()
        let custom: [String: Any] = [
            "account_region_src": "fallback",
            "account_region": "cn",
            "host_bit": 64,
            "dragon_device_type": "phone"
        ]
        let header: [String: Any] = [
            "display_name": "红果免费短剧",
            "update_version_code": 73932,
            "manifest_version_code": 73932,
            "app_version_minor": "7.3.9.32",
            "aid": 8662,
            "channel": "update_64",
            "package": "com.phoenix.read",
            "app_version": "7.3.9.32",
            "version_code": 73932,
            "sdk_version": "3.7.0-rc.34-fanqie-xiaoshuo",
            "sdk_target_version": 29,
            "git_hash": "3a88f4e",
            "os": "Android",
            "os_version": "16",
            "os_api": 36,
            "device_model": "25053RT47C",
            "device_brand": "Redmi",
            "device_manufacturer": "Redmi",
            "cpu_abi": "arm64-v8a",
            "release_build": "b5e187f",
            "density_dpi": 520,
            "display_density": "mdpi",
            "resolution": "1280x2772",
            "language": "zh",
            "timezone": 8,
            "access": "wifi",
            "not_request_sender": 0,
            "carrier": "CHINA MOBILE",
            "mcc_mnc": "46000",
            "rom": "eng.root.20231116.160340",
            "rom_version": "W528JS release-keys",
            "cdid": cdid,
            "sig_hash": "56a962410c494bbaf0b58dba20cae56f",
            "openudid": ByteHelpers.bytesToHex(ByteHelpers.randomBytes(8)),
            "clientudid": UUID().uuidString.lowercased(),
            "ipv6_list": [String](),
            "region": "CN",
            "tz_name": "Asia/Shanghai",
            "tz_offset": 28800,
            "sim_region": "cn",
            "sim_serial_number": [String](),
            "oaid_may_support": false,
            "req_id": UUID().uuidString.lowercased(),
            "device_platform": "android",
            "custom": custom,
            "pre_installed_channel": "",
            "apk_first_install_time": now,
            "is_system_app": 0,
            "sdk_flavor": "china",
            "guest_mode": 0
        ]
        let payload = JSONVal.encodeDict([
            "magic_tag": "ss_app_log",
            "header": header,
            "_gen_time": now
        ])
        let compressed = ByteHelpers.gzip(Array(payload.utf8))
        let random = ByteHelpers.randomBytes(32)
        let derived = ByteHelpers.sha512(ByteHelpers.concat(ByteHelpers.sha512(random), Self.kdfSalt))
        let plaintext = ByteHelpers.concat(ByteHelpers.sha512(compressed), compressed)
        let encrypted = ByteHelpers.aesCbcEncrypt(
            key: Array(derived[0..<16]),
            iv: Array(derived[16..<32]),
            data: plaintext,
            padding: true
        )
        let data = ByteHelpers.concat(ByteHelpers.hexToBytes("746305100000"), random, encrypted)
        let stub = ByteHelpers.bytesToHex(ByteHelpers.md5(data), uppercase: true)

        var lastError: Error?
        for regUrl in Self.registerUrls {
            do {
                let resp = try await httpClient.execute(
                    url: regUrl,
                    method: "POST",
                    headers: [
                        "User-Agent": Self.registerUA,
                        "Accept": "application/json",
                        "Content-Type": "application/octet-stream;tt-data=a",
                        "log-encode-type": "gzip",
                        "x-ss-dp": "8662",
                        "x-ss-req-ticket": String(now),
                        "x-vc-bdturing-sdk-version": "4.0.3.cn",
                        "lc": "101",
                        "sdk-version": "2",
                        "passport-sdk-version": "5051452",
                        "x-neptune": "-8|50:51:59:30:40:47:49:39",
                        "x-ss-stub": stub
                    ],
                    body: data,
                    timeoutSec: 8,
                    followRedirects: false
                )
                guard resp.isSuccessful else {
                    throw PiguoError.message("设备注册失败 (HTTP \(resp.statusCode))")
                }
                let raw = resp.text
                guard !raw.isEmpty, let json = JSONVal.parsePreservingLargeInts(raw, fieldNames: ["device_id", "install_id"]) else {
                    throw PiguoError.message("设备注册返回空响应")
                }
                let code = json.optInt("code", json.optInt("Code", 0))
                guard code == 0 else {
                    throw PiguoError.message("设备注册被服务拒绝")
                }
                let did = Self.responseId(json, name: "device_id")
                let iid = Self.responseId(json, name: "install_id")
                guard !did.isEmpty && !iid.isEmpty else {
                    throw PiguoError.message("设备注册返回无效标识")
                }
                return DeviceIdentity(deviceId: did, iid: iid, cdid: cdid)
            } catch {
                lastError = error
            }
        }
        lock.lock()
        retryAfterMs = ByteHelpers.nowMs() + 3_000
        lock.unlock()
        throw lastError ?? PiguoError.message("设备注册失败")
    }
}
