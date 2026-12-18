// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections
import java.util.IdentityHashMap

@OptIn(UnstableApi::class)
internal class StandbyCapableLoadControl(
    private val delegate: DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            8_000,
            20_000,
            250,
            600
        )
        .setBackBuffer(12_000, true)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()
) : LoadControl {
    companion object {
        internal const val STANDBY_MAX_BUFFER_US = 2_500_000L
    }

    @Volatile
    var standbyMode: Boolean = false

    override fun onPrepared(playerId: androidx.media3.exoplayer.analytics.PlayerId) {
        delegate.onPrepared(playerId)
    }

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>
    ) {
        delegate.onTracksSelected(parameters, trackGroups, trackSelections)
    }

    override fun onStopped(playerId: androidx.media3.exoplayer.analytics.PlayerId) {
        delegate.onStopped(playerId)
    }

    override fun onReleased(playerId: androidx.media3.exoplayer.analytics.PlayerId) {
        delegate.onReleased(playerId)
    }

    override fun getAllocator(): Allocator = delegate.allocator

    override fun getBackBufferDurationUs(playerId: androidx.media3.exoplayer.analytics.PlayerId): Long =
        delegate.getBackBufferDurationUs(playerId)

    override fun retainBackBufferFromKeyframe(playerId: androidx.media3.exoplayer.analytics.PlayerId): Boolean =
        delegate.retainBackBufferFromKeyframe(playerId)

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (standbyMode && parameters.bufferedDurationUs >= STANDBY_MAX_BUFFER_US) {
            return false
        }
        return delegate.shouldContinueLoading(parameters)
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean =
        delegate.shouldStartPlayback(parameters)

    override fun shouldContinuePreloading(
        timeline: Timeline,
        mediaPeriodId: MediaSource.MediaPeriodId,
        bufferedDurationUs: Long
    ): Boolean {
        if (standbyMode && bufferedDurationUs >= STANDBY_MAX_BUFFER_US) {
            return false
        }
        return delegate.shouldContinuePreloading(timeline, mediaPeriodId, bufferedDurationUs)
    }
}

/**
 * Reuses up to [maxPoolSize] warm ExoPlayer instances across VerticalPager pages
 * to reduce hardware decoder allocation churn during rapid episode swiping.
 * Tracks checked-out instances to prevent double-release or concurrent sharing.
 */
@OptIn(UnstableApi::class)
class ExoPlayerPool(private val maxPoolSize: Int = 3) {
    companion object {
        val MEDIA_AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
    }

    private val available = ArrayDeque<ExoPlayer>()
    private val checkedOut = Collections.newSetFromMap(IdentityHashMap<ExoPlayer, Boolean>())
    private val loadControls = IdentityHashMap<ExoPlayer, StandbyCapableLoadControl>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val _hotStandbySupported = MutableStateFlow(true)
    val hotStandbySupported: StateFlow<Boolean> = _hotStandbySupported.asStateFlow()

    fun markHotStandbyDecoderUnsupported() {
        _hotStandbySupported.value = false
    }

    fun setStandbyMode(player: ExoPlayer, standby: Boolean) {
        synchronized(available) {
            loadControls[player]
        }?.standbyMode = standby
    }

    fun acquire(context: Context): ExoPlayer {
        val pooled = synchronized(available) {
            var candidate = available.removeFirstOrNull()
            while (candidate != null && checkedOut.contains(candidate)) {
                candidate = available.removeFirstOrNull()
            }
            if (candidate != null) {
                checkedOut.add(candidate)
                loadControls[candidate]?.standbyMode = false
            }
            candidate
        }
        if (pooled != null) return pooled

        val appCtx = context.applicationContext
        val loadControl = StandbyCapableLoadControl()
        val renderersFactory = DefaultRenderersFactory(appCtx)
            .setEnableDecoderFallback(true)

        return ExoPlayer.Builder(appCtx, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(MEDIA_AUDIO_ATTRIBUTES, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_OFF
            }.also { created ->
                synchronized(available) {
                    checkedOut.add(created)
                    loadControls[created] = loadControl
                }
            }
    }

    fun release(player: ExoPlayer) {
        val owned = synchronized(available) { checkedOut.remove(player) }
        if (!owned) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { releaseOnMain(player) }
        } else {
            releaseOnMain(player)
        }
    }

    private fun releaseOnMain(player: ExoPlayer) {
        setStandbyMode(player, false)
        val resetOk = runCatching {
            player.playWhenReady = false
            player.stop()
            player.clearMediaItems()
            player.clearVideoSurface()
            player.playbackParameters = PlaybackParameters.DEFAULT
            player.volume = 1f
            player.repeatMode = Player.REPEAT_MODE_OFF
            player.setAudioAttributes(MEDIA_AUDIO_ATTRIBUTES, false)
        }.isSuccess

        if (!resetOk) {
            synchronized(available) { loadControls.remove(player) }
            runCatching { player.release() }
            return
        }

        val shouldRelease = synchronized(available) {
            if (available.size < maxPoolSize) {
                available.addLast(player)
                false
            } else {
                loadControls.remove(player)
                true
            }
        }
        if (shouldRelease) {
            runCatching { player.release() }
        }
    }

    fun clear() {
        val toRelease = synchronized(available) {
            available.toList().also {
                available.clear()
                it.forEach { p -> loadControls.remove(p) }
            }
        }
        if (toRelease.isEmpty()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            toRelease.forEach { runCatching { it.release() } }
        } else {
            mainHandler.post {
                toRelease.forEach { runCatching { it.release() } }
            }
        }
    }
}
