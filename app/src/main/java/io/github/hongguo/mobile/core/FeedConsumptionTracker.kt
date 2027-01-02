// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import java.util.concurrent.ConcurrentHashMap

data class ConsumedEntryTicket(
    val entryId: String,
    val revision: Int,
    val channelKey: String = ""
)

/**
 * Tracks real active playback dwell time per series across HomeFeed and DramaSeriesPlayer.
 * Mirrors web OneRec `immersive_consumed_entry_id` using a bounded FIFO queue scoped by channel.
 */
class FeedConsumptionTracker(
    private val thresholdMs: Long = MIN_CONSUMED_MS
) {
    private data class FeedItemMeta(val entryId: String, val channelKey: String)

    private val lock = Any()
    private val entryBySeries = ConcurrentHashMap<String, FeedItemMeta>()
    private val accumulatedMs = HashMap<String, Long>()
    private val pendingQueue = ArrayDeque<ConsumedEntryTicket>()
    private var nextRevision: Int = 0

    fun registerFeedItem(seriesId: String, entryId: String, channelKey: String = "") {
        val cleanSeriesId = seriesId.trim()
        val cleanEntryId = entryId.trim()
        if (cleanSeriesId.isEmpty() || cleanEntryId.isEmpty()) return
        entryBySeries[cleanSeriesId] = FeedItemMeta(
            entryId = cleanEntryId,
            channelKey = channelKey.trim()
        )
    }

    fun recordPlaybackDelta(seriesId: String, deltaMs: Long) {
        val cleanSeriesId = seriesId.trim()
        if (cleanSeriesId.isEmpty() || deltaMs <= 0L) return
        val boundedDelta = deltaMs.coerceAtMost(MAX_TICK_DELTA_MS)
        synchronized(lock) {
            val prev = accumulatedMs[cleanSeriesId] ?: 0L
            val next = prev + boundedDelta
            accumulatedMs[cleanSeriesId] = next
            val meta = entryBySeries[cleanSeriesId] ?: return
            if (prev < thresholdMs && next >= thresholdMs) {
                if (pendingQueue.none { it.entryId == meta.entryId }) {
                    nextRevision += 1
                    pendingQueue.addLast(
                        ConsumedEntryTicket(
                            entryId = meta.entryId,
                            revision = nextRevision,
                            channelKey = meta.channelKey
                        )
                    )
                    while (pendingQueue.size > MAX_PENDING_QUEUE) {
                        pendingQueue.removeFirst()
                    }
                }
            }
        }
    }

    fun peekPendingConsumed(channelKey: String = ""): ConsumedEntryTicket? = synchronized(lock) {
        val cleanChannel = channelKey.trim()
        if (cleanChannel.isEmpty()) {
            pendingQueue.firstOrNull()
        } else {
            pendingQueue.firstOrNull { it.channelKey == cleanChannel || it.channelKey.isEmpty() }
        }
    }

    fun acknowledgeConsumed(ticket: ConsumedEntryTicket?) {
        if (ticket == null) return
        synchronized(lock) {
            pendingQueue.removeAll { it.revision == ticket.revision && it.entryId == ticket.entryId }
        }
    }

    fun reset() {
        synchronized(lock) {
            entryBySeries.clear()
            accumulatedMs.clear()
            pendingQueue.clear()
            nextRevision += 1
        }
    }

    companion object {
        const val MIN_CONSUMED_MS = 180_000L
        const val MAX_TICK_DELTA_MS = 10_000L
        const val MAX_PENDING_QUEUE = 5
    }
}
