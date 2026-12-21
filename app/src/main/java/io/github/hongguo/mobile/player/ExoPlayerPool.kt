// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.player

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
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

internal const val AUDIO_FOCUS_GAIN = 1
internal const val AUDIO_FOCUS_LOSS = -1
internal const val AUDIO_FOCUS_LOSS_TRANSIENT = -2
internal const val AUDIO_FOCUS_LOSS_TRANSIENT_CAN_DUCK = -3
internal const val AUDIO_DUCK_MULTIPLIER = 0.2f

internal enum class AudioFocusRequestResult {
    GRANTED,
    DELAYED,
    FAILED
}

internal interface AudioFocusPlatformBridge {
    fun requestGain(requestGen: Long, listener: (requestGen: Long, focusChange: Int) -> Unit): AudioFocusRequestResult
    fun abandon()
    fun scheduleDeferredAbandon(delayMs: Long, action: () -> Unit)
    fun cancelDeferredAbandon()
}

internal class PlaybackAudioFocusController<T : Any>(
    private val bridge: AudioFocusPlatformBridge,
    private val onYieldPreviousPlayer: (prev: T) -> Unit,
    private val onPausePlayer: (player: T) -> Unit,
    private val onResumePlayer: (player: T) -> Unit,
    private val onVolumeMultiplier: (player: T, multiplier: Float) -> Unit,
    private val isPlayerPlayWhenReady: (player: T) -> Boolean,
    private val deferredAbandonDelayMs: Long = DEFERRED_ABANDON_DELAY_MS
) {
    companion object {
        internal const val DEFERRED_ABANDON_DELAY_MS = 350L
    }

    private var activeOwner: T? = null
    private var hasSystemFocus: Boolean = false
    private var resumeOnTransientGain: Boolean = false
    private var ducked: Boolean = false
    private var currentRequestGen: Long = 0L

    fun activate(player: T): Boolean {
        bridge.cancelDeferredAbandon()
        val prevToYield: T?
        val needRequest: Boolean
        val myGen: Long
        synchronized(this) {
            val prev = activeOwner
            prevToYield = if (prev != null && prev !== player) prev else null
            activeOwner = player
            ducked = false
            needRequest = !hasSystemFocus
            myGen = if (needRequest) ++currentRequestGen else currentRequestGen
            if (!needRequest) {
                resumeOnTransientGain = false
            }
        }
        prevToYield?.let(onYieldPreviousPlayer)
        if (needRequest) {
            val result = bridge.requestGain(myGen) { gen, change -> handleFocusChange(gen, change) }
            var shouldAbandonOrphan = false
            var granted = false
            synchronized(this) {
                if (myGen != currentRequestGen || activeOwner !== player) {
                    if (result != AudioFocusRequestResult.FAILED && activeOwner == null && myGen == currentRequestGen) {
                        hasSystemFocus = false
                        currentRequestGen++
                        shouldAbandonOrphan = true
                    }
                } else {
                    when (result) {
                        AudioFocusRequestResult.GRANTED -> {
                            hasSystemFocus = true
                            resumeOnTransientGain = false
                            granted = true
                        }
                        AudioFocusRequestResult.DELAYED -> {
                            hasSystemFocus = false
                            resumeOnTransientGain = true
                        }
                        AudioFocusRequestResult.FAILED -> {
                            hasSystemFocus = false
                            resumeOnTransientGain = false
                        }
                    }
                }
            }
            if (shouldAbandonOrphan) {
                bridge.abandon()
            }
            if (!granted) return false
        }
        onVolumeMultiplier(player, 1f)
        return true
    }

    fun deactivate(player: T, deferAbandon: Boolean = false) {
        var abandonImmediately = false
        var deferredGen: Long? = null
        synchronized(this) {
            if (activeOwner !== player) return
            activeOwner = null
            resumeOnTransientGain = false
            ducked = false
            if (deferAbandon && hasSystemFocus) {
                deferredGen = currentRequestGen
            } else {
                hasSystemFocus = false
                currentRequestGen++
                abandonImmediately = true
            }
        }
        if (abandonImmediately) {
            bridge.cancelDeferredAbandon()
            bridge.abandon()
        } else if (deferredGen != null) {
            val expectedGen = deferredGen!!
            bridge.scheduleDeferredAbandon(deferredAbandonDelayMs) {
                var shouldAbandon = false
                synchronized(this) {
                    if (activeOwner == null && hasSystemFocus && currentRequestGen == expectedGen) {
                        hasSystemFocus = false
                        currentRequestGen++
                        shouldAbandon = true
                    }
                }
                if (shouldAbandon) {
                    bridge.abandon()
                }
            }
        }
    }

    @Synchronized
    fun isOwner(player: T): Boolean = activeOwner === player && hasSystemFocus

    @Synchronized
    fun duckMultiplierFor(player: T): Float =
        if (activeOwner === player && ducked) AUDIO_DUCK_MULTIPLIER else 1f

    fun clear() {
        synchronized(this) {
            activeOwner = null
            resumeOnTransientGain = false
            ducked = false
            hasSystemFocus = false
            currentRequestGen++
        }
        bridge.cancelDeferredAbandon()
        bridge.abandon()
    }

    fun handleFocusChange(requestGen: Long, focusChange: Int) {
        val owner: T?
        var shouldPause = false
        var shouldResume = false
        var volumeMult: Float? = null
        var cancelDeferred = false
        synchronized(this) {
            if (requestGen != currentRequestGen) return
            owner = activeOwner
            when (focusChange) {
                AUDIO_FOCUS_GAIN -> {
                    hasSystemFocus = true
                    ducked = false
                    volumeMult = 1f
                    if (resumeOnTransientGain && owner != null) {
                        resumeOnTransientGain = false
                        shouldResume = true
                    }
                }
                AUDIO_FOCUS_LOSS -> {
                    hasSystemFocus = false
                    resumeOnTransientGain = false
                    ducked = false
                    shouldPause = true
                    cancelDeferred = owner == null
                }
                AUDIO_FOCUS_LOSS_TRANSIENT -> {
                    hasSystemFocus = false
                    resumeOnTransientGain = owner != null && (isPlayerPlayWhenReady(owner) || resumeOnTransientGain)
                    ducked = false
                    shouldPause = true
                }
                AUDIO_FOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    if (owner != null) {
                        ducked = true
                        volumeMult = AUDIO_DUCK_MULTIPLIER
                    }
                }
            }
        }
        if (cancelDeferred) {
            bridge.cancelDeferredAbandon()
        }
        if (owner == null) return
        volumeMult?.let { onVolumeMultiplier(owner, it) }
        if (shouldPause) onPausePlayer(owner)
        if (shouldResume) onResumePlayer(owner)
    }
}

private class AndroidAudioFocusPlatformBridge(
    private val context: Context,
    private val mainHandler: Handler
) : AudioFocusPlatformBridge {
    private var audioManager: AudioManager? = null
    private var activeRequest: AudioFocusRequest? = null
    private var pendingAbandonRunnable: Runnable? = null

    private fun manager(): AudioManager? {
        if (audioManager == null) {
            audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }
        return audioManager
    }

    override fun requestGain(requestGen: Long, listener: (Long, Int) -> Unit): AudioFocusRequestResult {
        val am = manager() ?: return AudioFocusRequestResult.GRANTED
        abandon()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                PlatformAudioAttributes.Builder()
                    .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                    .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener({ change -> listener(requestGen, change) }, mainHandler)
            .build()
        return when (am.requestAudioFocus(req)) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                activeRequest = req
                AudioFocusRequestResult.GRANTED
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                activeRequest = req
                AudioFocusRequestResult.DELAYED
            }
            else -> {
                activeRequest = null
                AudioFocusRequestResult.FAILED
            }
        }
    }

    override fun abandon() {
        val am = manager() ?: return
        val req = activeRequest ?: return
        activeRequest = null
        runCatching { am.abandonAudioFocusRequest(req) }
    }

    override fun scheduleDeferredAbandon(delayMs: Long, action: () -> Unit) {
        cancelDeferredAbandon()
        val r = Runnable {
            pendingAbandonRunnable = null
            action()
        }
        pendingAbandonRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    override fun cancelDeferredAbandon() {
        val r = pendingAbandonRunnable ?: return
        pendingAbandonRunnable = null
        mainHandler.removeCallbacks(r)
    }
}

/**
 * Reuses up to [maxPoolSize] warm ExoPlayer instances across VerticalPager pages
 * to reduce hardware decoder allocation churn during rapid episode swiping.
 * Owns a single app-wide AudioFocus coordinator so hot-standby promotion never
 * triggers self-inflicted AUDIOFOCUS_LOSS across adjacent players.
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
    private val baseVolumes = IdentityHashMap<ExoPlayer, Float>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val _hotStandbySupported = MutableStateFlow(true)
    val hotStandbySupported: StateFlow<Boolean> = _hotStandbySupported.asStateFlow()

    @Volatile
    private var appContextRef: Context? = null
    private val focusController by lazy {
        PlaybackAudioFocusController<ExoPlayer>(
            bridge = AndroidAudioFocusPlatformBridge(
                context = checkNotNull(appContextRef) { "ExoPlayerPool not initialized with Context" },
                mainHandler = mainHandler
            ),
            onYieldPreviousPlayer = { prev ->
                setStandbyMode(prev, true)
                prev.volume = 0f
                prev.playWhenReady = false
                prev.pause()
            },
            onPausePlayer = { p ->
                p.playWhenReady = false
                p.pause()
            },
            onResumePlayer = { p ->
                val base = synchronized(available) { baseVolumes[p] ?: 1f }
                p.volume = base
                p.playWhenReady = true
                if (p.playbackState == Player.STATE_READY && !p.isPlaying) {
                    p.play()
                }
            },
            onVolumeMultiplier = { p, mult ->
                val base = synchronized(available) { baseVolumes[p] ?: 1f }
                p.volume = (base * mult).coerceIn(0f, 1f)
            },
            isPlayerPlayWhenReady = { p -> p.playWhenReady }
        )
    }

    fun markHotStandbyDecoderUnsupported() {
        _hotStandbySupported.value = false
    }

    fun setStandbyMode(player: ExoPlayer, standby: Boolean) {
        synchronized(available) {
            loadControls[player]
        }?.standbyMode = standby
    }

    fun activatePlayer(player: ExoPlayer, baseVolume: Float): Boolean {
        val clamped = baseVolume.coerceIn(0f, 1f)
        synchronized(available) {
            baseVolumes[player] = clamped
        }
        setStandbyMode(player, false)
        val granted = focusController.activate(player)
        if (granted) {
            player.volume = (clamped * focusController.duckMultiplierFor(player)).coerceIn(0f, 1f)
        }
        return granted
    }

    fun updateActiveVolume(player: ExoPlayer, baseVolume: Float) {
        val clamped = baseVolume.coerceIn(0f, 1f)
        synchronized(available) {
            baseVolumes[player] = clamped
        }
        if (focusController.isOwner(player)) {
            player.volume = (clamped * focusController.duckMultiplierFor(player)).coerceIn(0f, 1f)
        }
    }

    fun deactivatePlayer(player: ExoPlayer, deferAbandon: Boolean = false) {
        if (appContextRef != null) {
            focusController.deactivate(player, deferAbandon = deferAbandon)
        }
    }

    fun isAudioFocusOwner(player: ExoPlayer): Boolean =
        appContextRef != null && focusController.isOwner(player)

    fun acquire(context: Context): ExoPlayer {
        val appCtx = context.applicationContext
        if (appContextRef == null) {
            appContextRef = appCtx
        }
        val pooled = synchronized(available) {
            var candidate = available.removeFirstOrNull()
            while (candidate != null && checkedOut.contains(candidate)) {
                candidate = available.removeFirstOrNull()
            }
            if (candidate != null) {
                checkedOut.add(candidate)
                loadControls[candidate]?.standbyMode = false
                baseVolumes[candidate] = 1f
            }
            candidate
        }
        if (pooled != null) return pooled

        val loadControl = StandbyCapableLoadControl()
        val renderersFactory = DefaultRenderersFactory(appCtx)
            .setEnableDecoderFallback(true)

        return ExoPlayer.Builder(appCtx, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(MEDIA_AUDIO_ATTRIBUTES, false)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_OFF
            }.also { created ->
                synchronized(available) {
                    checkedOut.add(created)
                    loadControls[created] = loadControl
                    baseVolumes[created] = 1f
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
        deactivatePlayer(player, deferAbandon = true)
        setStandbyMode(player, false)
        synchronized(available) { baseVolumes.remove(player) }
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
        if (appContextRef != null) {
            focusController.clear()
        }
        val toRelease = synchronized(available) {
            available.toList().also {
                available.clear()
                it.forEach { p ->
                    loadControls.remove(p)
                    baseVolumes.remove(p)
                }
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
