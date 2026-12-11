// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.player

import androidx.media3.exoplayer.ExoPlayer

data class HandedOffPlayer(
    val seriesId: String,
    val episodeIndex: Int,
    val player: ExoPlayer,
    val mediaSource: ResolvedMediaSource,
    val positionMs: Long,
    val durationMs: Long,
    val videoWidth: Int,
    val videoHeight: Int,
    val isPlaying: Boolean,
    val depositedAtMs: Long = System.currentTimeMillis()
)

/**
 * Single-slot zero-black-screen ExoPlayer handoff between HomeFeed and DramaSeriesPlayerScreen
 * when opening the same series & episode. Automatically expires after 5 seconds.
 */
class PlayerHandoffSlot(private val pool: ExoPlayerPool) {
    private val lock = Any()
    private var slot: HandedOffPlayer? = null

    fun deposit(entry: HandedOffPlayer) {
        val evicted: ExoPlayer?
        synchronized(lock) {
            evicted = slot?.player?.takeIf { it !== entry.player }
            slot = entry
        }
        if (evicted != null) {
            pool.release(evicted)
        }
    }

    fun takeIfMatch(seriesId: String, episodeIndex: Int, nowMs: Long = System.currentTimeMillis()): HandedOffPlayer? {
        var expiredPlayer: ExoPlayer? = null
        val matched = synchronized(lock) {
            val cur = slot ?: return@synchronized null
            if (nowMs - cur.depositedAtMs > TTL_MS) {
                expiredPlayer = cur.player
                slot = null
                return@synchronized null
            }
            if (cur.seriesId == seriesId && cur.episodeIndex == episodeIndex) {
                slot = null
                cur
            } else {
                null
            }
        }
        if (expiredPlayer != null) {
            pool.release(expiredPlayer!!)
        }
        return matched
    }

    fun owns(player: ExoPlayer): Boolean = synchronized(lock) {
        slot?.player === player
    }

    fun clear() {
        val toRelease = synchronized(lock) {
            slot?.player.also { slot = null }
        }
        if (toRelease != null) {
            pool.release(toRelease)
        }
    }

    companion object {
        private const val TTL_MS = 5_000L
    }
}
