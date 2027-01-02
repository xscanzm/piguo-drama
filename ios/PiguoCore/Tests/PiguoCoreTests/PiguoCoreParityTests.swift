// SPDX-License-Identifier: GPL-3.0-only
import XCTest
@testable import PiguoCore

final class PiguoCoreParityTests: XCTestCase {

    func testSm3MatchesReferenceVectors() {
        XCTAssertEqual(
            ByteHelpers.bytesToHex(Sm3.digest([])),
            "1ab21d8355cfa17f8e61194831e81a8f22bec8c728fefb747ed035eb5082aa2b"
        )
        XCTAssertEqual(
            ByteHelpers.bytesToHex(Sm3.digest(Array("abc".utf8))),
            "66c7f0f462eeedd9d1f2d46bdc10e4e24167c4875cf2f7a2297da02b8f4ba8e0"
        )
    }

    func testV5SignerMatchesDesktopReferenceTicketAndStub() throws {
        let nodeGzipBody = ByteHelpers.hexToBytes("1f8b080000000000000aab562a492d2e51b232ac0500b4747afa0a000000")
        let values: [(String, String)] = [
            ("aid", "8662"),
            ("app_name", "novelread"),
            ("version_code", "74332"),
            ("version_name", "7.4.3.32"),
            ("channel", "vivo_8662_64"),
            ("device_platform", "android"),
            ("device_type", "PGT-AN10"),
            ("os_version", "12"),
            ("update_version_code", "74332"),
            ("iid", "1234567890"),
            ("cdid", "11111111-1111-4111-8111-111111111111"),
            ("device_id", "9876543210")
        ]
        let signed = try PlaybackV5Signer.sign(
            baseUrl: "https://api5-normal-sinfonlineb.fqnovel.com/novel/player/multi_video_model/player/v1",
            values: values,
            gzipBody: nodeGzipBody,
            nowMs: 1_700_000_000_000
        )
        XCTAssertEqual(signed.headers["x-khronos"], "1700000000")
        XCTAssertNil(signed.headers["x-ss-req-ticket"])
        XCTAssertEqual(signed.headers["x-ss-stub"], "654AE4E85BFDF40203C28E3971496134")
        XCTAssertTrue(signed.url.hasSuffix("&_rticket=1700000000003"), "Unexpected url: \(signed.url)")
        XCTAssertEqual(ByteHelpers.base64Decode(signed.headers["x-helios"]!)?.count, 36)
        let medusaSize = ByteHelpers.base64Decode(signed.headers["x-medusa"]!)?.count ?? 0
        XCTAssertGreaterThan(medusaSize, 520)
    }

    func testGzipRoundTrip() {
        let sample = Array("hello piguo ipad streaming world!".utf8)
        let zipped = ByteHelpers.gzip(sample)
        XCTAssertEqual(zipped.first, 0x1F)
        XCTAssertEqual(ByteHelpers.gunzip(zipped), sample)
    }

    func testSpadeUrlDecryptMatchesNodeVector() throws {
        let decrypted = try SpadeDecryptor.decryptSpadeUrl(
            "qAABAPW4u/AiZrjqQ7olmwLbECm5AqNSjJKSq+RWAOeDoqixS4m7nGwJvm0XzxbeQxyaPA==",
            seed: Array("0123456789abcdef".utf8)
        )
        XCTAssertEqual(decrypted, "https://v1.douyinvod.com/test.mp4")
    }

    func testLegacyAndV5VideoTabHeaders() throws {
        let identity = DeviceIdentity(deviceId: "9876543210", iid: "1234567890", cdid: "11111111-1111-4111-8111-111111111111")
        let vtab = try LegacySigner.buildV5VideoTabRequest(vid: "7680666554572229656", identity: identity)
        XCTAssertTrue(vtab.url.contains("/reading/bookapi/video_tab/multi_video_model/v1/?"))
        XCTAssertNil(vtab.body)
        XCTAssertNil(vtab.headers["x-ss-stub"])
        XCTAssertNotNil(vtab.headers["x-medusa"])

        let meta = try LegacySigner.signedMetadataRequest(apiPath: "/reading/bookapi/bookmall/cell/change/v", values: [("selected_items", "all")])
        XCTAssertTrue(meta.headers["x-gorgon"]?.hasPrefix("8404") == true)

        let search = try LegacySigner.signedSearchRequest(keyword: "总裁", page: 1, identity: identity)
        XCTAssertTrue(search.url.contains("query=%E6%80%BB%E8%A3%81"))
        XCTAssertTrue(search.headers["x-gorgon"]?.hasPrefix("8404") == true)
    }

    func testCodecRankingPrefersH264ThenHvc1ThenHev1() {
        let variants = [
            PlayVariant(url: "https://a/1.mp4", contentKeyHex: "00", codec: "hev1", quality: "1080p", width: 1080, height: 1920, userAgent: "ua"),
            PlayVariant(url: "https://a/2.mp4", contentKeyHex: "00", codec: "hvc1", quality: "1080p", width: 1080, height: 1920, userAgent: "ua"),
            PlayVariant(url: "https://a/3.mp4", contentKeyHex: "00", codec: "h264", quality: "1080p", width: 1080, height: 1920, userAgent: "ua")
        ]
        let ranked = rankPlayVariants(variants, preferredQuality: .auto)
        XCTAssertEqual(ranked.map(\.codec), ["h264", "hvc1", "hev1"])
    }

    private func mp4Box(_ typ: String, _ body: [UInt8]) -> [UInt8] {
        var out = [UInt8](repeating: 0, count: 8 + body.count)
        ByteHelpers.writeUInt32BE(&out, 0, UInt32(out.count))
        let tb = Array(typ.utf8)
        out.replaceSubrange(4..<8, with: tb[0..<4])
        if !body.isEmpty { out.replaceSubrange(8..<out.count, with: body) }
        return out
    }

    private final class InMemoryRangeSource: RawRangeDataSource {
        let data: [UInt8]
        var cursor = 0
        var end = 0
        init(_ data: [UInt8]) { self.data = data }
        func open(offset: Int64, length: Int64) throws -> Int64 {
            let s = Int(offset)
            let avail = max(0, data.count - s)
            let rem = length < 0 ? avail : min(Int(length), avail)
            cursor = s; end = s + rem
            return Int64(rem)
        }
        func read(into buffer: inout [UInt8], offset: Int, length: Int) throws -> Int {
            guard cursor < end else { return -1 }
            let take = min(length, end - cursor)
            for i in 0..<take { buffer[offset + i] = data[cursor + i] }
            cursor += take
            return take
        }
        func close() {}
    }

    func testMp4CencDecryptorAndStreamingEngineParity() throws {
        let key = ByteHelpers.hexToBytes("00112233445566778899aabbccddeeff")
        let nonce = ByteHelpers.hexToBytes("1122334455667788")
        let plainSample = Array("HELLO_CENC_VIDEO_SAMPLE_PAYLOAD_FOR_IPAD_STREAMING!".utf8)
        var iv16 = [UInt8](repeating: 0, count: 16)
        iv16.replaceSubrange(0..<8, with: nonce)
        let encSample = ByteHelpers.aesCtrBytes(key: key, iv: iv16, data: plainSample)

        let ftyp = mp4Box("ftyp", Array("isom\0\0\u{02}\0isom".utf8))
        let avcC = mp4Box("avcC", [1, 66, 0, 30])
        let sinf = mp4Box("sinf", mp4Box("frma", Array("avc1".utf8)))
        let encv = mp4Box("encv", ByteHelpers.concat([UInt8](repeating: 0, count: 78), avcC, sinf))
        let stsd = mp4Box("stsd", ByteHelpers.concat([0, 0, 0, 0, 0, 0, 0, 1], encv))
        let stsz = mp4Box("stsz", ByteHelpers.concat([0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1], ByteHelpers.be32(UInt32(encSample.count))))
        let stsc = mp4Box("stsc", ByteHelpers.concat([0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1]))
        let senc = mp4Box("senc", ByteHelpers.concat([0, 0, 0, 0, 0, 0, 0, 1], nonce))

        func build(_ chunkOffset: Int) -> [UInt8] {
            let stco = mp4Box("stco", ByteHelpers.concat([0, 0, 0, 0, 0, 0, 0, 1], ByteHelpers.be32(UInt32(chunkOffset))))
            let stbl = mp4Box("stbl", ByteHelpers.concat(stsd, stsz, stsc, stco, senc))
            let moov = mp4Box("moov", mp4Box("trak", mp4Box("mdia", mp4Box("minf", stbl))))
            let mdat = mp4Box("mdat", encSample)
            return ByteHelpers.concat(ftyp, moov, mdat)
        }
        let probe = build(0)
        let mdatOff = probe.count - encSample.count
        let encrypted = build(mdatOff)

        let fullDec = try Mp4CencDecryptor.decryptBytes(encrypted, key16: key)
        XCTAssertEqual(Array(fullDec[(fullDec.count - plainSample.count)..<fullDec.count]), plainSample)

        let engine = CencStreamEngine(cacheKey: "t1", key16: key, planCache: CencPlanCache(), rawSource: InMemoryRangeSource(encrypted))
        let total = try engine.open(position: 0)
        XCTAssertEqual(total, Int64(encrypted.count))
        var streamOut = [UInt8](repeating: 0, count: encrypted.count)
        var got = 0
        while got < encrypted.count {
            let n = try engine.read(into: &streamOut, offset: got, length: 19)
            if n <= 0 { break }
            got += n
        }
        XCTAssertEqual(got, encrypted.count)
        XCTAssertEqual(Array(streamOut[mdatOff..<(mdatOff + plainSample.count)]), plainSample)

        // Mid-sample random access seek (byte offset 17 inside encrypted sample)
        let seekRem = try engine.open(position: Int64(mdatOff + 17))
        XCTAssertEqual(seekRem, Int64(plainSample.count - 17))
        var tail = [UInt8](repeating: 0, count: plainSample.count - 17)
        let tn = try engine.read(into: &tail, offset: 0, length: tail.count)
        XCTAssertEqual(tn, tail.count)
        XCTAssertEqual(tail, Array(plainSample[17...]))
    }

    func testQualityEvaluatorParity() {
        let sDiggs: [Int64] = (0..<90).map { $0 == 0 ? 98_510 : ($0 == 1 ? 49_611 : 32_000) }
        let sReport = DramaQualityEvaluator.evaluate(episodeDiggs: sDiggs, followedCount: 945_254, seriesPlayCount: 2_120_105)
        XCTAssertEqual(sReport?.grade, "S")
        XCTAssertFalse(sReport?.tailCollapsed ?? true)

        let collapsedDiggs: [Int64] = (0..<80).map { $0 == 0 ? 260_000 : ($0 == 1 ? 120_000 : ($0 < 16 ? 60_000 : 12_000)) }
        let collapsed = DramaQualityEvaluator.evaluate(episodeDiggs: collapsedDiggs, followedCount: 1_500_000, seriesPlayCount: 20_000_000)!
        XCTAssertTrue(collapsed.tailCollapsed)
        XCTAssertLessThanOrEqual(collapsed.score, 79.0)

        let darkDiggs: [Int64] = (0..<60).map { $0 == 0 ? 28_000 : ($0 == 1 ? 15_000 : 9_000) }
        XCTAssertTrue(DramaQualityEvaluator.evaluate(episodeDiggs: darkDiggs, followedCount: 150_000, seriesPlayCount: 5_000_000)!.isDarkHorse)

        XCTAssertEqual(DramaQualityEvaluator.formatCompactCount(31_912), "3.2万")
        XCTAssertEqual(DramaQualityEvaluator.formatCompactCount(120_000_000), "1.20亿")
        XCTAssertNil(DramaQualityEvaluator.evaluate(episodeDiggs: [1000, 900, 800, 700], followedCount: 10000, seriesPlayCount: 50000))
    }

    func testDramaTaggerAndSeasonMatcherParity() {
        XCTAssertEqual(DramaTagger.pickDisplayTags(["家庭", "家庭伦理", "业界精英", "现代", "亲情"]), ["家庭", "业界精英"])
        XCTAssertEqual(DramaTagger.pickDisplayTags(["剧情", "都市", "豪门"]), ["豪门", "剧情"])
        let ratingJson = JSONVal.parse("{\"secondary_info_list\":[{\"content\":\"评分9.6\"}]}")!
        XCTAssertEqual(DramaTagger.parseOfficialRating(ratingJson)!, 9.6, accuracy: 0.001)

        let s1 = SeriesSeasonMatcher.parseTitle("兽语启星光第一季")
        XCTAssertEqual(s1.baseTitle, "兽语启星光")
        XCTAssertEqual(s1.seasonNumber, 1)
        let yr = SeriesSeasonMatcher.parseTitle("冰封1976：我带妹妹闯出活路")
        XCTAssertNil(yr.seasonNumber)
        XCTAssertEqual(SeriesSeasonMatcher.extractShortPrefixKeyword(yr.baseTitle), "冰封1976")
    }

    func testLocalBackupInteropWithAndroidJson() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("piguo_backup_test_\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = LocalStore(baseDirectory: dir, useKeychain: false)
        let androidSample = """
        {
          "version": 1,
          "exportedAtMs": 1700000000000,
          "settings": { "quality": "720p", "playbackSpeed": 1.5, "autoPlayNext": true },
          "history": [{ "seriesId": "7673348226", "title": "测试剧", "totalEpisodes": 60, "lastEpisodeIndex": 5, "positionMs": 12000, "durationMs": 90000, "updatedAt": 1700000000000 }],
          "favorites": [{ "seriesId": "7673348226", "title": "测试剧", "totalEpisodes": 60, "addedAt": 1700000000000 }],
          "feedPreferences": { "dislikedSeriesIds": ["111"], "dislikedTags": ["虐恋"] },
          "searchHistory": ["甜宠"]
        }
        """
        let summary = try LocalBackupManager.importFromJson(androidSample, store: store)
        XCTAssertEqual(summary.historyCount, 1)
        XCTAssertEqual(summary.favoritesCount, 1)
        XCTAssertEqual(store.settings.quality, "720p")
        XCTAssertEqual(store.settings.playbackSpeed, 1.5, accuracy: 0.01)
    }

    func testNewDramaCategoryAndSearchHeaders() throws {
        XCTAssertEqual(CatalogCategory.newDrama.rawValue, "new-drama-rank")
        XCTAssertEqual(CatalogCategory.newDrama.label, "新剧榜")
        XCTAssertTrue(CatalogCategory.newDrama.isRanking)
        XCTAssertTrue(LegacySigner.playbackHosts.contains("api3-normal-hl.fqnovel.com"))

        let identity = DeviceIdentity(deviceId: "9876543210", iid: "1234567890", cdid: "11111111-1111-4111-8111-111111111111")
        let search = try LegacySigner.signedSearchRequest(keyword: "测试", page: 1, identity: identity)
        XCTAssertEqual(search.headers["passport-sdk-version"], "6031190")
        XCTAssertEqual(search.headers["x-tt-store-region"], "cn")
        XCTAssertEqual(search.headers["x-tt-store-region-src"], "did")
    }

    func testTieredSeenFeedAndLegacyJsonCompatibility() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("piguo_seen_test_\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = LocalStore(baseDirectory: dir, useKeychain: false)

        let baseMs: Int64 = 1_750_000_000_000
        let dayMs: Int64 = 86_400_000

        store.markFeedSeen(seriesId: "s_flash", feedEntryId: "e1", tier: LocalStore.tierFlash, nowMs: baseMs)
        store.markFeedSeen(seriesId: "s_watched", feedEntryId: "e2", tier: LocalStore.tierWatched, nowMs: baseMs)
        store.markFeedSeen(seriesId: "s_empty_tier", feedEntryId: "e3", tier: "", nowMs: baseMs)
        store.markFeedSeen(seriesId: "s_done", feedEntryId: "e4", tier: LocalStore.tierCompleted, nowMs: baseMs)

        // Upgrade-only: completed must not downgrade to flash, empty feedEntryId keeps previous value
        store.markFeedSeen(seriesId: "s_done", feedEntryId: "", tier: LocalStore.tierFlash, nowMs: baseMs + dayMs)
        store.markFeedSeen(seriesId: "s_watched", feedEntryId: "e2_new", tier: LocalStore.tierFlash, nowMs: baseMs + dayMs)

        // At +4d: all 4 active
        let at4d = Set(store.recentSeenIds(nowMs: baseMs + 4 * dayMs))
        XCTAssertEqual(at4d, Set(["s_flash", "s_watched", "s_empty_tier", "s_done"]))
        XCTAssertEqual(store.activeSeenCount(nowMs: baseMs + 4 * dayMs), 4)

        // At +6d: flash expired, watched / empty / completed remain active
        let at6d = Set(store.recentSeenIds(nowMs: baseMs + 6 * dayMs))
        XCTAssertEqual(at6d, Set(["s_watched", "s_empty_tier", "s_done"]))

        // At +31d: watched and empty expired, completed remains active permanently
        let at31d = Set(store.recentSeenIds(nowMs: baseMs + 31 * dayMs))
        XCTAssertEqual(at31d, Set(["s_done"]))

        // At +365d: completed still active
        let at365d = Set(store.recentSeenIds(nowMs: baseMs + 365 * dayMs))
        XCTAssertEqual(at365d, Set(["s_done"]))

        // feedEntryIds ascending order with overwritten e2_new and preserved e4
        let entryIds = store.recentSeenFeedEntryIds(limit: 10)
        XCTAssertEqual(entryIds, ["e1", "e3", "e2_new", "e4"])
        XCTAssertEqual(store.recentSeenFeedEntryIds(limit: 2), ["e2_new", "e4"])
        XCTAssertEqual(store.recentSeenSeriesIds(limit: 2), ["s_watched", "s_done"])

        store.flushSeenFeed()
        store.clearSeenFeed()
        XCTAssertEqual(store.activeSeenCount(nowMs: baseMs), 0)

        // Legacy JSON decoding without new fields
        let oldSeenJson = """
        {"seriesId":"legacy_1","recFilterInfo":"rf","seenAt":1700000000000}
        """
        let oldSeen = try JSONDecoder().decode(SeenFeedEntry.self, from: Data(oldSeenJson.utf8))
        XCTAssertEqual(oldSeen.feedEntryId, "")
        XCTAssertEqual(oldSeen.tier, "")

        let oldDramaJson = """
        {"seriesId":"legacy_2","title":"旧版剧"}
        """
        let oldDrama = try JSONDecoder().decode(DramaSummary.self, from: Data(oldDramaJson.utf8))
        XCTAssertEqual(oldDrama.genreCode, 0)
        XCTAssertEqual(oldDrama.artStyle, "")
    }

    func testInterleaveMix622AndBuffers() {
        let reals = (1...14).map { DramaSummary(seriesId: "r\($0)", title: "真人\($0)") }
        let comics = (1...6).map { DramaSummary(seriesId: "c\($0)", title: "漫剧\($0)") }
        let ais = (1...6).map { DramaSummary(seriesId: "a\($0)", title: "AI\($0)") }
        let split = HomeFeedPolicy.interleaveMix622(realItems: reals, comicItems: comics, aiItems: ais, maxOutput: 20)
        XCTAssertEqual(split.merged.count, 20)
        let prefix10 = split.merged.prefix(10).map { String($0.seriesId.prefix(1)) }
        XCTAssertEqual(prefix10, ["r", "r", "c", "r", "r", "a", "r", "r", "c", "a"])
        XCTAssertEqual(split.remReal.count, 2)
        XCTAssertEqual(split.remComic.count, 2)
        XCTAssertEqual(split.remAi.count, 2)

        let shortSplit = HomeFeedPolicy.interleaveMix622(
            realItems: Array(reals.prefix(1)),
            comicItems: Array(comics.prefix(2)),
            aiItems: [],
            maxOutput: 10
        )
        XCTAssertEqual(shortSplit.merged.count, 3)
        XCTAssertTrue(shortSplit.remReal.isEmpty)
        XCTAssertTrue(shortSplit.remComic.isEmpty)
        XCTAssertTrue(shortSplit.remAi.isEmpty)
    }

    func testRerankForDiversityAndDislikedTagMatching() {
        let batch = [
            DramaSummary(seriesId: "1", title: "霸总爱上我第一季", displayTags: ["甜宠"]),
            DramaSummary(seriesId: "2", title: "霸总爱上我第二季", displayTags: ["甜宠"]),
            DramaSummary(seriesId: "3", title: "甜妻归来", displayTags: ["甜宠"]),
            DramaSummary(seriesId: "4", title: "仙帝重生", displayTags: ["玄幻"]),
            DramaSummary(seriesId: "5", title: "无标签漫剧", genreCode: 3, artStyle: "2d")
        ]
        let reranked = HomeFeedPolicy.rerankForDiversity(items: batch, recentPrimaryTags: ["甜宠"])
        // Same-series duplicate season suppressed
        XCTAssertEqual(reranked.count, 4)
        XCTAssertFalse(reranked.contains(where: { $0.seriesId == "2" }))
        // Should not start with previous primary tag "甜宠"
        XCTAssertNotEqual(reranked.first?.displayTags.first, "甜宠")

        // Public matchesAnyDislikedTag checks tags, displayTags, categoryNames case-insensitively with trim
        let sample = DramaSummary(seriesId: "9", title: "测试", tags: [" Romance "], displayTags: ["甜宠"], categoryNames: ["都市"])
        XCTAssertTrue(HomeFeedPolicy.matchesAnyDislikedTag(sample, Set(["romance"])))
        XCTAssertTrue(HomeFeedPolicy.matchesAnyDislikedTag(sample, Set([" 甜宠 "])))
        XCTAssertTrue(HomeFeedPolicy.matchesAnyDislikedTag(sample, Set(["都市"])))
        XCTAssertFalse(HomeFeedPolicy.matchesAnyDislikedTag(sample, Set(["悬疑"])))
    }

    func testFeedConsumptionTrackerFifoAndChannelScope() {
        let tracker = FeedConsumptionTracker(thresholdMs: 1_000)
        for i in 1...6 {
            tracker.registerFeedItem(seriesId: "s\(i)", entryId: "e\(i)", channelKey: i <= 2 ? "real-drama" : "comic-drama")
            tracker.recordPlaybackDelta(seriesId: "s\(i)", deltaMs: 1_000)
        }
        // Queue bounded to 5, so e1 was evicted and e2..e6 remain
        let firstComic = tracker.peekPendingConsumed(channelKey: "comic-drama")
        XCTAssertEqual(firstComic?.entryId, "e3")
        XCTAssertEqual(tracker.peekPendingConsumed(channelKey: "real-drama")?.entryId, "e2")
        tracker.acknowledgeConsumed(firstComic)
        XCTAssertEqual(tracker.peekPendingConsumed(channelKey: "comic-drama")?.entryId, "e4")
    }
}
