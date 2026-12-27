// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public struct CachedOfficialRating: Codable, Equatable, Sendable {
    public var rating: Float?
    public var platformScore: Float?
    public var gender: Int
    public var updatedAtMs: Int64
}

public final class OfficialRatingCache {
    private let fileURL: URL?
    private let lock = NSLock()
    private var map: [String: CachedOfficialRating] = [:]
    private var dirty = false
    private let maxEntries = 2000

    public init(fileURL: URL? = nil) {
        self.fileURL = fileURL
        if let url = fileURL, let data = try? Data(contentsOf: url),
           let loaded = try? JSONDecoder().decode([String: CachedOfficialRating].self, from: data) {
            self.map = loaded
        }
    }

    public func get(_ seriesId: String) -> CachedOfficialRating? {
        lock.lock()
        defer { lock.unlock() }
        return map[seriesId]
    }

    public func put(_ seriesId: String, rating: Float?, platformScore: Float?, gender: Int) {
        guard !seriesId.isEmpty else { return }
        if rating == nil && platformScore == nil && gender < 0 { return }
        lock.lock()
        let prev = map[seriesId]
        let merged = CachedOfficialRating(
            rating: rating ?? prev?.rating,
            platformScore: platformScore ?? prev?.platformScore,
            gender: gender >= 0 ? gender : (prev?.gender ?? -1),
            updatedAtMs: ByteHelpers.nowMs()
        )
        if merged != prev {
            map[seriesId] = merged
            dirty = true
            if map.count > maxEntries {
                let overflow = map.count - maxEntries
                let oldest = map.sorted { $0.value.updatedAtMs < $1.value.updatedAtMs }.prefix(overflow)
                for (k, _) in oldest { map.removeValue(forKey: k) }
            }
        }
        lock.unlock()
    }

    public func saveIfDirty() {
        lock.lock()
        guard dirty, let url = fileURL else {
            lock.unlock()
            return
        }
        let snapshot = map
        dirty = false
        lock.unlock()
        if let data = try? JSONEncoder().encode(snapshot) {
            try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: url, options: .atomic)
        }
    }
}
