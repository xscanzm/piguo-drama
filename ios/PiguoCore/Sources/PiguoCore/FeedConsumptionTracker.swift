// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public struct ConsumedEntryTicket: Equatable, Sendable {
    public let entryId: String
    public let revision: Int
}

public final class FeedConsumptionTracker {
    public static let minConsumedMs: Int64 = 180_000
    public static let maxTickDeltaMs: Int64 = 10_000

    private let lock = NSLock()
    private let thresholdMs: Int64
    private var entryBySeries: [String: String] = [:]
    private var accumulatedMs: [String: Int64] = [:]
    private var pendingEntryId: String = ""
    private var pendingRevision: Int = 0

    public init(thresholdMs: Int64 = minConsumedMs) {
        self.thresholdMs = thresholdMs
    }

    public func registerFeedItem(seriesId: String, entryId: String) {
        let sid = seriesId.trimmingCharacters(in: .whitespaces)
        let eid = entryId.trimmingCharacters(in: .whitespaces)
        guard !sid.isEmpty && !eid.isEmpty else { return }
        lock.lock()
        entryBySeries[sid] = eid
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
        let eid = entryBySeries[sid] ?? ""
        if !eid.isEmpty && prev < thresholdMs && next >= thresholdMs {
            pendingEntryId = eid
            pendingRevision += 1
        }
        lock.unlock()
    }

    public func peekPendingConsumed() -> ConsumedEntryTicket? {
        lock.lock()
        defer { lock.unlock() }
        return pendingEntryId.isEmpty ? nil : ConsumedEntryTicket(entryId: pendingEntryId, revision: pendingRevision)
    }

    public func acknowledgeConsumed(_ ticket: ConsumedEntryTicket?) {
        guard let ticket else { return }
        lock.lock()
        if pendingRevision == ticket.revision && pendingEntryId == ticket.entryId {
            pendingEntryId = ""
        }
        lock.unlock()
    }

    public func reset() {
        lock.lock()
        entryBySeries.removeAll()
        accumulatedMs.removeAll()
        pendingEntryId = ""
        pendingRevision += 1
        lock.unlock()
    }
}
