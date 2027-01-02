// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public struct ConsumedEntryTicket: Equatable, Sendable {
    public let entryId: String
    public let revision: Int
    public let channelKey: String

    public init(entryId: String, revision: Int, channelKey: String = "") {
        self.entryId = entryId
        self.revision = revision
        self.channelKey = channelKey
    }
}

public final class FeedConsumptionTracker {
    public static let minConsumedMs: Int64 = 180_000
    public static let maxTickDeltaMs: Int64 = 10_000
    public static let maxPendingQueue = 5

    private struct FeedItemMeta {
        let entryId: String
        let channelKey: String
    }

    private let lock = NSLock()
    private let thresholdMs: Int64
    private var entryBySeries: [String: FeedItemMeta] = [:]
    private var accumulatedMs: [String: Int64] = [:]
    private var pendingQueue: [ConsumedEntryTicket] = []
    private var nextRevision: Int = 0

    public init(thresholdMs: Int64 = minConsumedMs) {
        self.thresholdMs = thresholdMs
    }

    public func registerFeedItem(seriesId: String, entryId: String, channelKey: String = "") {
        let sid = seriesId.trimmingCharacters(in: .whitespaces)
        let eid = entryId.trimmingCharacters(in: .whitespaces)
        let ck = channelKey.trimmingCharacters(in: .whitespaces)
        guard !sid.isEmpty && !eid.isEmpty else { return }
        lock.lock()
        let resolvedChannel: String
        if ck.isEmpty, let existing = entryBySeries[sid], existing.entryId == eid, !existing.channelKey.isEmpty {
            resolvedChannel = existing.channelKey
        } else {
            resolvedChannel = ck
        }
        entryBySeries[sid] = FeedItemMeta(entryId: eid, channelKey: resolvedChannel)
        lock.unlock()
    }

    public func recordPlaybackDelta(seriesId: String, deltaMs: Int64) {
        let sid = seriesId.trimmingCharacters(in: .whitespaces)
        guard !sid.isEmpty && deltaMs > 0 else { return }
        let bounded = min(deltaMs, Self.maxTickDeltaMs)
        lock.lock()
        let prev = accumulatedMs[sid] ?? 0
        let next = prev + bounded
        accumulatedMs[sid] = next
        guard let meta = entryBySeries[sid] else {
            lock.unlock()
            return
        }
        if prev < thresholdMs && next >= thresholdMs {
            if !pendingQueue.contains(where: { $0.entryId == meta.entryId }) {
                nextRevision += 1
                pendingQueue.append(ConsumedEntryTicket(entryId: meta.entryId, revision: nextRevision, channelKey: meta.channelKey))
                while pendingQueue.count > Self.maxPendingQueue {
                    pendingQueue.removeFirst()
                }
            }
        }
        lock.unlock()
    }

    public func peekPendingConsumed(channelKey: String = "") -> ConsumedEntryTicket? {
        let clean = channelKey.trimmingCharacters(in: .whitespaces)
        lock.lock()
        defer { lock.unlock() }
        if clean.isEmpty {
            return pendingQueue.first
        }
        return pendingQueue.first { $0.channelKey == clean || $0.channelKey.isEmpty }
    }

    public func acknowledgeConsumed(_ ticket: ConsumedEntryTicket?) {
        guard let ticket else { return }
        lock.lock()
        pendingQueue.removeAll { $0.revision == ticket.revision && $0.entryId == ticket.entryId }
        lock.unlock()
    }

    public func reset() {
        lock.lock()
        entryBySeries.removeAll()
        accumulatedMs.removeAll()
        pendingQueue.removeAll()
        nextRevision += 1
        lock.unlock()
    }
}
