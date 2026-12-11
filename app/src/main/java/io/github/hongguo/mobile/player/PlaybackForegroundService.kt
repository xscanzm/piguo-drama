// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.player

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Scale
import io.github.hongguo.mobile.HongguoApp
import io.github.hongguo.mobile.MainActivity
import io.github.hongguo.mobile.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

class PlaybackForegroundService : Service() {
    companion object {
        private const val CHANNEL_ID = "piguo_background_playback"
        private const val NOTIF_ID = 7001
        private const val ACTION_SYNC = "io.github.hongguo.mobile.service.SYNC"
        private const val ACTION_PREV = "io.github.hongguo.mobile.service.PREV"
        private const val ACTION_TOGGLE = "io.github.hongguo.mobile.service.TOGGLE"
        private const val ACTION_NEXT = "io.github.hongguo.mobile.service.NEXT"
        private const val ACTION_STOP = "io.github.hongguo.mobile.service.STOP"
        private const val EXTRA_STARTED_AS_FOREGROUND = "extra_started_fg"

        @Volatile
        private var isRunning = false
        @Volatile
        private var activeServiceRef: WeakReference<PlaybackForegroundService>? = null

        private fun canStartForegroundService(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
            return runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching true
                val appProcess = am.runningAppProcesses?.firstOrNull { it.processName == context.packageName }
                val imp = appProcess?.importance ?: ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                imp <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
            }.getOrDefault(true)
        }

        fun sync(context: Context, enabled: Boolean, meta: ActivePlaybackMeta) {
            val shouldRun = enabled && meta.active && meta.title.isNotBlank()
            if (shouldRun) {
                val runningInstance = activeServiceRef?.get()
                if (isRunning && runningInstance != null) {
                    runningInstance.refreshState(meta)
                    return
                }
                if (!canStartForegroundService(context)) return
                val intent = Intent(context, PlaybackForegroundService::class.java).apply {
                    action = ACTION_SYNC
                    putExtra(EXTRA_STARTED_AS_FOREGROUND, true)
                }
                runCatching {
                    context.startForegroundService(intent)
                    isRunning = true
                }.onFailure {
                    isRunning = false
                }
            } else {
                stop(context)
            }
        }

        fun stop(context: Context) {
            val runningInstance = activeServiceRef?.get()
            if (runningInstance != null) {
                val wasRunning = isRunning
                isRunning = false
                runningInstance.serviceScope.launch {
                    if (!runningInstance.foregroundPromoted && wasRunning) {
                        runningInstance.promoteForegroundSafe(runningInstance.buildPlaceholderNotification())
                    }
                    runningInstance.stopForegroundAndSelf()
                }
                return
            }
            if (!isRunning) return
            isRunning = false
            runCatching {
                context.stopService(Intent(context, PlaybackForegroundService::class.java))
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSession: MediaSession? = null
    private var coverLoadJob: Job? = null
    private var cachedCoverUrl: String = ""
    private var cachedCoverBitmap: Bitmap? = null
    private var foregroundPromoted = false

    override fun onCreate() {
        super.onCreate()
        activeServiceRef = WeakReference(this)
        ensureChannel()
        val bus = (application as? HongguoApp)?.container?.playbackControlBus
        mediaSession = MediaSession(this, "PiguoPlaybackSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    bus?.emitCommand(PlaybackRemoteCommand.PLAY)
                }

                override fun onPause() {
                    bus?.emitCommand(PlaybackRemoteCommand.PAUSE)
                }

                override fun onSkipToNext() {
                    bus?.emitCommand(PlaybackRemoteCommand.NEXT_EPISODE)
                }

                override fun onSkipToPrevious() {
                    bus?.emitCommand(PlaybackRemoteCommand.PREVIOUS_EPISODE)
                }

                override fun onSeekTo(pos: Long) {
                    bus?.emitCommand(PlaybackRemoteCommand.SeekTo(pos.coerceAtLeast(0L)))
                }

                override fun onStop() {
                    bus?.emitCommand(PlaybackRemoteCommand.STOP)
                    stopForegroundAndSelf()
                }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val bus = (application as? HongguoApp)?.container?.playbackControlBus
        val startedViaStartForeground = intent?.getBooleanExtra(EXTRA_STARTED_AS_FOREGROUND, false) == true

        when (intent?.action) {
            ACTION_PREV -> bus?.emitCommand(PlaybackRemoteCommand.PREVIOUS_EPISODE)
            ACTION_TOGGLE -> bus?.emitCommand(PlaybackRemoteCommand.TOGGLE_PLAY_PAUSE)
            ACTION_NEXT -> bus?.emitCommand(PlaybackRemoteCommand.NEXT_EPISODE)
            ACTION_STOP -> {
                bus?.emitCommand(PlaybackRemoteCommand.STOP)
                if (startedViaStartForeground && !foregroundPromoted) {
                    promoteForegroundSafe(buildPlaceholderNotification())
                }
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
        }

        val meta = bus?.meta?.value ?: ActivePlaybackMeta()
        if (!meta.active || meta.title.isBlank()) {
            // Android 8+ requires startForeground() within 5s whenever startForegroundService() was called.
            if (startedViaStartForeground && !foregroundPromoted) {
                promoteForegroundSafe(buildPlaceholderNotification())
            }
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        maybeLoadCoverBitmap(meta)
        updateMediaSession(meta)
        val notification = buildNotification(meta)
        if (!promoteForegroundSafe(notification)) {
            stopForegroundAndSelf()
        } else {
            isRunning = true
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        foregroundPromoted = false
        if (activeServiceRef?.get() === this) {
            activeServiceRef = null
        }
        coverLoadJob?.cancel()
        serviceScope.cancel()
        runCatching {
            mediaSession?.isActive = false
            mediaSession?.release()
        }
        mediaSession = null
        super.onDestroy()
    }

    private fun refreshState(meta: ActivePlaybackMeta) {
        serviceScope.launch {
            if (!meta.active || meta.title.isBlank()) {
                stopForegroundAndSelf()
                return@launch
            }
            maybeLoadCoverBitmap(meta)
            updateMediaSession(meta)
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID, buildNotification(meta))
        }
    }

    private fun promoteForegroundSafe(notification: Notification): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        foregroundPromoted = true
        true
    }.getOrDefault(false)

    private fun stopForegroundAndSelf() {
        isRunning = false
        foregroundPromoted = false
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun maybeLoadCoverBitmap(meta: ActivePlaybackMeta) {
        val url = meta.coverUrl.trim()
        if (url.isEmpty() || url == cachedCoverUrl) return
        cachedCoverUrl = url
        cachedCoverBitmap = null
        coverLoadJob?.cancel()
        coverLoadJob = serviceScope.launch {
            val req = ImageRequest.Builder(this@PlaybackForegroundService)
                .data(url)
                .size(256, 256)
                .scale(Scale.FILL)
                .allowHardware(false)
                .build()
            val result = runCatching { imageLoader.execute(req).drawable }.getOrNull()
            val bmp = (result as? BitmapDrawable)?.bitmap ?: return@launch
            if (cachedCoverUrl == url) {
                cachedCoverBitmap = bmp
                val curMeta = (application as? HongguoApp)?.container?.playbackControlBus?.meta?.value
                if (curMeta != null && curMeta.active && curMeta.coverUrl.trim() == url) {
                    updateMediaSession(curMeta)
                    getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification(curMeta))
                }
            }
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "后台听剧播控",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "用于息屏或后台听剧时保持播放与锁屏播控"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun updateMediaSession(meta: ActivePlaybackMeta) {
        val session = mediaSession ?: return
        val subtitle = if (meta.totalEpisodes > 0) {
            "第${meta.episodeIndex}/${meta.totalEpisodes}集"
        } else {
            "第${meta.episodeIndex}集"
        }
        val metaBuilder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, meta.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
        if (meta.durationMs > 0L) {
            metaBuilder.putLong(MediaMetadata.METADATA_KEY_DURATION, meta.durationMs)
        }
        cachedCoverBitmap?.let { bmp ->
            metaBuilder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, bmp)
        }
        session.setMetadata(metaBuilder.build())

        var actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SEEK_TO
        if (meta.canSkipPrev) {
            actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        }
        if (meta.canSkipNext) {
            actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        }
        val state = if (meta.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val pos = if (meta.durationMs > 0L) meta.positionMs.coerceIn(0L, meta.durationMs) else PlaybackState.PLAYBACK_POSITION_UNKNOWN
        val speed = if (meta.isPlaying) meta.playbackSpeed.coerceIn(0.5f, 3.0f) else 0f
        val pbState = PlaybackState.Builder()
            .setActions(actions)
            .setState(state, pos, speed)
            .build()
        session.setPlaybackState(pbState)
    }

    private fun serviceActionPendingIntent(actionName: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, PlaybackForegroundService::class.java).apply {
            action = actionName
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildPlaceholderNotification(): Notification {
        ensureChannel()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_drama)
            .setContentTitle("皮果刷剧")
            .setContentText("正在同步播放状态...")
            .build()
    }

    private fun buildNotification(meta: ActivePlaybackMeta): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val subtitle = if (meta.totalEpisodes > 0) {
            "第${meta.episodeIndex}/${meta.totalEpisodes}集 · 后台听剧中"
        } else {
            "第${meta.episodeIndex}集 · 后台听剧中"
        }

        val toggleIcon = if (meta.isPlaying) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
        val toggleLabel = if (meta.isPlaying) "暂停" else "播放"
        val toggleAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, toggleIcon),
            toggleLabel,
            serviceActionPendingIntent(ACTION_TOGGLE, 11)
        ).build()
        val stopAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_notif_close),
            "关闭",
            serviceActionPendingIntent(ACTION_STOP, 13)
        ).build()

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_drama)
            .setContentTitle(meta.title)
            .setContentText(subtitle)
            .setContentIntent(contentIntent)
            .setOngoing(meta.isPlaying)
            .setVisibility(Notification.VISIBILITY_PUBLIC)

        cachedCoverBitmap?.let { builder.setLargeIcon(it) }

        val compactList = ArrayList<Int>(3)
        var actionIdx = 0
        if (meta.canSkipPrev) {
            val prevAction = Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_notif_prev),
                "上一集",
                serviceActionPendingIntent(ACTION_PREV, 14)
            ).build()
            builder.addAction(prevAction)
            compactList.add(actionIdx++)
        }
        builder.addAction(toggleAction)
        compactList.add(actionIdx++)

        if (meta.canSkipNext) {
            val nextAction = Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_notif_next),
                "下一集",
                serviceActionPendingIntent(ACTION_NEXT, 12)
            ).build()
            builder.addAction(nextAction)
            compactList.add(actionIdx++)
        }
        builder.addAction(stopAction)

        val style = Notification.MediaStyle()
            .setShowActionsInCompactView(*compactList.take(3).toIntArray())
        mediaSession?.sessionToken?.let { style.setMediaSession(it) }
        builder.setStyle(style)
        return builder.build()
    }
}
