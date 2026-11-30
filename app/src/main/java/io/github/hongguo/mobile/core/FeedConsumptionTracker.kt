// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import java.util.concurrent.ConcurrentHashMap

data class ConsumedEntryTicket(
    val entryId: String,
    val revision: Int
)

/**
 * Tracks real active playback dwell time per series across HomeFeed and DramaSeriesPlayer.
 * Mirrors web OneRec `immersive_consumed_entry_id` once a series reaches 180 seconds of playback.
 */
class FeedConsumptionTracker(
    private val thresholdMs: Long = MIN_CONSUMED_MS
) {
    private val lock = Any()
    private val entryBySeries = ConcurrentHashMap<String, String>()
    private val accumulatedMs = HashMap<String, Long>()
    private var pendingEntryId: String = ""
    private var pendingRevision: Int = 0

    fun registerFeedItem(seriesId: String, entryId: String) {
        val cleanSeriesId = seriesId.trim()
        val cleanEntryId = entryId.trim()
        if (cleanSeriesId.isEmpty() || cleanEntryId.isEmpty()) return
        entryBySeries[cleanSeriesId] = cleanEntryId
    }

    fun recordPlaybackDelta(seriesId: String, deltaMs: Long) {
        val cleanSeriesId = seriesId.trim()
        if (cleanSeriesId.isEmpty() || deltaMs <= 0L) return
        val boundedDelta = deltaMs.coerceAtMost(MAX_TICK_DELTA_MS)
        synchronized(lock) {
            val prev = accumulatedMs[cleanSeriesId] ?: 0L
            val next = prev + boundedDelta
            accumulatedMs[cleanSeriesId] = next
            val entryId = entryBySeries[cleanSeriesId].orEmpty()
            if (entryId.isNotEmpty() && prev < thresholdMs && next >= thresholdMs) {
                pendingEntryId = entryId
                pendingRevision += 1
            }
        }
    }

    fun peekPendingConsumed(): ConsumedEntryTicket? = synchronized(lock) {
        val id = pendingEntryId
        if (id.isEmpty()) null else ConsumedEntryTicket(entryId = id, revision = pendingRevision)
    }

    fun acknowledgeConsumed(ticket: ConsumedEntryTicket?) {
        if (ticket == null) return
        synchronized(lock) {
            if (pendingRevision == ticket.revision && pendingEntryId == ticket.entryId) {
                pendingEntryId = ""
            }
        }
    }

    fun reset() {
        synchronized(lock) {
            entryBySeries.clear()
            accumulatedMs.clear()
            pendingEntryId = ""
            pendingRevision += 1
        }
    }

    companion object {
        const val MIN_CONSUMED_MS = 180_000L
        const val MAX_TICK_DELTA_MS = 10_000L
    }
}
