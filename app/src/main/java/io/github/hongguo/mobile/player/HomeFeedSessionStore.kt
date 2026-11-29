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
    val updatedAtMs: Long = 0L
)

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

    fun invalidateChannel(channelIdx: Int) = synchronized(lock) {
        channels.remove(channelIdx)
        Unit
    }

    fun invalidateAll() = synchronized(lock) {
        channels.clear()
    }
}
