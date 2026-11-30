package io.github.hongguo.mobile.player

import io.github.hongguo.mobile.core.DramaDetail
import io.github.hongguo.mobile.core.DramaSummary

data class CachedEpisodeSlot(
    val episodeIndex: Int? = null,
    val totalEpisodes: Int = 0,
    val vid: String? = null,
    val media: ResolvedMediaSource? = null,
    val fallbackDetail: DramaDetail? = null
)

data class ChannelFeedSession(
    val feedItems: List<DramaSummary> = emptyList(),
    val currentPage: Int = 0,
    val currentFeedApiPage: Int = 0,
    val hasMoreFeed: Boolean = true,
    val loadedWarmStart: Boolean = false,
    val feedLoadedOnce: Boolean = false,
    val sessionExcludedIds: Set<String> = emptySet(),
    val episodeSlots: Map<String, CachedEpisodeSlot> = emptyMap(),
    val playbackSpeed: Float = 1f,
    val updatedAtMs: Long = 0L,
    val needsTailSoftRefresh: Boolean = false
)

fun shouldSoftRefreshFeedSession(
    session: ChannelFeedSession,
    nowMs: Long = System.currentTimeMillis()
): Boolean {
    if (!session.feedLoadedOnce || session.feedItems.isEmpty()) return false
    if (session.needsTailSoftRefresh) return true
    if (session.updatedAtMs <= 0L) return false
    return (nowMs - session.updatedAtMs) >= HomeFeedSessionStore.SESSION_SOFT_REFRESH_TTL_MS
}

class HomeFeedSessionStore {
    @Volatile
    var selectedChannelIdx: Int = 0

    @Volatile
    var lastAuthUserId: String? = null

    private val lock = Any()
    private val channels = HashMap<Int, ChannelFeedSession>()

    fun sessionFor(channelIdx: Int): ChannelFeedSession? = synchronized(lock) {
        channels[channelIdx]
    }

    fun updateChannel(channelIdx: Int, session: ChannelFeedSession) = synchronized(lock) {
        channels[channelIdx] = session.copy(updatedAtMs = System.currentTimeMillis())
    }

    fun markTailSoftRefreshForAll() = synchronized(lock) {
        if (channels.isEmpty()) return@synchronized
        val keys = channels.keys.toList()
        for (key in keys) {
            val current = channels[key] ?: continue
            channels[key] = current.copy(needsTailSoftRefresh = true)
        }
    }

    fun invalidateChannel(channelIdx: Int) = synchronized(lock) {
        channels.remove(channelIdx)
        Unit
    }

    fun invalidateAll() = synchronized(lock) {
        channels.clear()
    }

    companion object {
        const val SESSION_SOFT_REFRESH_TTL_MS = 20L * 60L * 1000L
    }
}
