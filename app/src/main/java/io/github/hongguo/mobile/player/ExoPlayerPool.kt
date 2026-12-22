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
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Reuses up to [maxPoolSize] warm idle ExoPlayer instances across VerticalPager pages
 * to reduce hardware decoder allocation churn during rapid episode swiping.
 * Only one active page prepares and owns playback/AudioTrack/AudioFocus at a time
 * (managed natively by Media3) to avoid concurrent-player audio conflicts across ROMs.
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
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun acquire(context: Context): ExoPlayer {
        val pooled = synchronized(available) {
            var candidate = available.removeFirstOrNull()
            while (candidate != null && checkedOut.contains(candidate)) {
                candidate = available.removeFirstOrNull()
            }
            if (candidate != null) {
                checkedOut.add(candidate)
            }
            candidate
        }
        if (pooled != null) return pooled

        val appCtx = context.applicationContext
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                8_000,
                20_000,
                250,
                600
            )
            .setBackBuffer(12_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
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
            runCatching { player.release() }
            return
        }

        val shouldRelease = synchronized(available) {
            if (available.size < maxPoolSize) {
                available.addLast(player)
                false
            } else {
                true
            }
        }
        if (shouldRelease) {
            runCatching { player.release() }
        }
    }

    fun clear() {
        val toRelease = synchronized(available) {
            available.toList().also { available.clear() }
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
