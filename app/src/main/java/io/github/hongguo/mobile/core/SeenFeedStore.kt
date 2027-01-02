// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets

fun shouldRecordWatchHistory(
    episodeIndex: Int,
    positionMs: Long,
    alreadyInHistory: Boolean
): Boolean = alreadyInHistory || (episodeIndex >= 2 && positionMs >= 3_000L)

sealed class HomeFeedEndedAction {
    data class OpenNextEpisode(val nextEpisodeIndex: Int) : HomeFeedEndedAction()
    data class AdvanceFeedPage(val nextPage: Int) : HomeFeedEndedAction()
    data object None : HomeFeedEndedAction()
}

fun resolveHomeFeedEndedAction(
    currentEpisodeIndex: Int,
    totalEpisodes: Int,
    currentPage: Int,
    feedSize: Int
): HomeFeedEndedAction {
    val safeEp = currentEpisodeIndex.coerceAtLeast(1)
    return when {
        totalEpisodes <= 0 || safeEp < totalEpisodes -> HomeFeedEndedAction.OpenNextEpisode(safeEp + 1)
        currentPage + 1 < feedSize -> HomeFeedEndedAction.AdvanceFeedPage(currentPage + 1)
        else -> HomeFeedEndedAction.None
    }
}

class SeenFeedStore(
    private var file: File?,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    deferLoad: Boolean = false
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val entries = LinkedHashMap<String, SeenFeedEntry>()
    private val lock = Any()
    @Volatile
    private var dirty = false
    @Volatile
    private var loaded = false

    init {
        if (!deferLoad) {
            ensureLoaded()
        }
    }

    fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            loadFromCurrentFileLocked()
            loaded = true
        }
    }

    private fun loadFromCurrentFileLocked() {
        val sourceFile = file ?: return
        val raw = SafeAtomicFile(sourceFile).readTextOrNull() ?: return
        runCatching {
            val list = json.decodeFromString<List<SeenFeedEntry>>(raw)
            val limit = maxEntries.coerceAtLeast(1)
            val valid = list
                .filter { it.seriesId.isNotBlank() }
                .sortedBy { it.seenAt }
            val startIdx = (valid.size - limit).coerceAtLeast(0)
            for (i in startIdx until valid.size) {
                val item = valid[i]
                val cleanId = item.seriesId.trim()
                entries[cleanId] = item.copy(seriesId = cleanId)
            }
        }
    }

    fun switchFile(nextFile: File?) {
        flush()
        synchronized(lock) {
            file = nextFile
            entries.clear()
            dirty = false
            loadFromCurrentFileLocked()
            loaded = true
        }
    }

    fun markSeen(
        seriesId: String,
        recFilterInfo: String = "",
        nowMs: Long = System.currentTimeMillis(),
        feedEntryId: String = "",
        tier: String = TIER_WATCHED
    ): Int {
        ensureLoaded()
        val cleanId = seriesId.trim()
        if (cleanId.isEmpty()) return size()
        val limit = maxEntries.coerceAtLeast(1)
        val cleanEntryId = feedEntryId.trim()
        val normalizedIncomingTier = normalizeTier(tier)

        synchronized(lock) {
            val prev = entries.remove(cleanId)
            val mergedFilter = recFilterInfo.trim().ifEmpty { prev?.recFilterInfo.orEmpty() }
            val mergedEntryId = cleanEntryId.ifEmpty { prev?.feedEntryId.orEmpty() }
            val prevTier = prev?.let { normalizeTier(it.tier) }
            val mergedTier = if (prevTier != null && tierRank(prevTier) > tierRank(normalizedIncomingTier)) {
                prevTier
            } else {
                normalizedIncomingTier
            }
            val mergedSeenAt = if (prev != null && prevTier == TIER_COMPLETED && normalizedIncomingTier != TIER_COMPLETED) {
                maxOf(prev.seenAt, nowMs)
            } else {
                nowMs
            }
            entries[cleanId] = SeenFeedEntry(
                seriesId = cleanId,
                recFilterInfo = mergedFilter,
                seenAt = mergedSeenAt,
                feedEntryId = mergedEntryId,
                tier = mergedTier
            )
            while (entries.size > limit) {
                val it = entries.entries.iterator()
                if (!it.hasNext()) break
                it.next()
                it.remove()
            }
            dirty = true
            return entries.size
        }
    }

    fun seenIdsForExclusion(nowMs: Long = System.currentTimeMillis()): Set<String> {
        ensureLoaded()
        return synchronized(lock) {
            entries.values.asSequence()
                .filter { isEntryActive(it, nowMs) }
                .map { it.seriesId }
                .toHashSet()
        }
    }

    fun countActive(nowMs: Long = System.currentTimeMillis()): Int {
        ensureLoaded()
        return synchronized(lock) {
            entries.values.count { isEntryActive(it, nowMs) }
        }
    }

    fun recentFeedEntryIds(limit: Int = 100): List<String> {
        ensureLoaded()
        val cap = limit.coerceAtLeast(0)
        if (cap == 0) return emptyList()
        return synchronized(lock) {
            val out = ArrayList<String>(cap)
            val seen = HashSet<String>()
            val values = entries.values.toList()
            for (i in values.lastIndex downTo 0) {
                val eid = values[i].feedEntryId.trim()
                if (eid.isNotEmpty() && seen.add(eid)) {
                    out.add(eid)
                    if (out.size >= cap) break
                }
            }
            out.reverse()
            out
        }
    }

    fun recentSeriesIds(limit: Int = 120): List<String> {
        ensureLoaded()
        val cap = limit.coerceAtLeast(0)
        if (cap == 0) return emptyList()
        return synchronized(lock) {
            val keys = entries.keys.toList()
            val fromIndex = (keys.size - cap).coerceAtLeast(0)
            keys.subList(fromIndex, keys.size).toList()
        }
    }

    private fun normalizeTier(raw: String): String = when (raw.trim().lowercase()) {
        TIER_FLASH -> TIER_FLASH
        TIER_COMPLETED -> TIER_COMPLETED
        else -> TIER_WATCHED
    }

    private fun tierRank(tier: String): Int = when (tier) {
        TIER_FLASH -> 1
        TIER_COMPLETED -> 3
        else -> 2
    }

    private fun isEntryActive(entry: SeenFeedEntry, nowMs: Long): Boolean {
        return when (normalizeTier(entry.tier)) {
            TIER_COMPLETED -> true
            TIER_FLASH -> entry.seenAt >= (nowMs - FLASH_WINDOW_MS)
            else -> entry.seenAt >= (nowMs - WATCHED_WINDOW_MS)
        }
    }

    fun seenIdsSnapshot(): Set<String> {
        ensureLoaded()
        return synchronized(lock) {
            entries.keys.toHashSet()
        }
    }

    fun seenIdsWithin(
        windowMs: Long = RECENT_SEEN_WINDOW_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Set<String> {
        ensureLoaded()
        return synchronized(lock) {
            val cutoff = nowMs - windowMs.coerceAtLeast(0L)
            entries.values.asSequence()
                .filter { it.seenAt >= cutoff }
                .map { it.seriesId }
                .toHashSet()
        }
    }

    fun countWithin(
        windowMs: Long = RECENT_SEEN_WINDOW_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        ensureLoaded()
        return synchronized(lock) {
            val cutoff = nowMs - windowMs.coerceAtLeast(0L)
            entries.values.count { it.seenAt >= cutoff }
        }
    }

    fun recentSeenIdsSnapshot(limit: Int): Set<String> {
        ensureLoaded()
        return synchronized(lock) {
            if (limit <= 0 || entries.isEmpty()) return@synchronized emptySet()
            val keys = entries.keys.toList()
            val fromIndex = (keys.size - limit).coerceAtLeast(0)
            keys.subList(fromIndex, keys.size).toHashSet()
        }
    }

    fun recentRecFilters(limit: Int): List<String> {
        ensureLoaded()
        val cap = limit.coerceAtLeast(0)
        if (cap == 0) return emptyList()
        return synchronized(lock) {
            val out = ArrayList<String>(cap)
            val seenFilters = HashSet<String>()
            val values = entries.values.toList()
            for (i in values.lastIndex downTo 0) {
                val raw = values[i].recFilterInfo
                if (raw.isNotBlank() && seenFilters.add(raw)) {
                    out.add(raw)
                    if (out.size >= cap) break
                }
            }
            out
        }
    }

    fun size(): Int {
        ensureLoaded()
        return synchronized(lock) { entries.size }
    }

    fun clear() {
        ensureLoaded()
        synchronized(lock) {
            entries.clear()
            dirty = true
        }
    }

    fun flush() {
        val target = file ?: return
        val snapshot = synchronized(lock) {
            if (!loaded || !dirty) return
            dirty = false
            entries.values.toList()
        }
        runCatching {
            SafeAtomicFile(target).writeText(json.encodeToString(snapshot))
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 5_000
        const val TIER_FLASH = "flash"
        const val TIER_WATCHED = "watched"
        const val TIER_COMPLETED = "completed"
        const val FLASH_WINDOW_MS = 5L * 24L * 60L * 60L * 1000L
        const val WATCHED_WINDOW_MS = 30L * 24L * 60L * 60L * 1000L
        const val RECENT_SEEN_WINDOW_MS = 7L * 24L * 60L * 60L * 1000L
    }
}
