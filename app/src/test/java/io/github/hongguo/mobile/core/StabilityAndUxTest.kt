// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import io.github.hongguo.mobile.player.CachedEpisodeSlot
import io.github.hongguo.mobile.player.ChannelFeedSession
import io.github.hongguo.mobile.player.FailureCooldownTracker
import io.github.hongguo.mobile.player.HomeFeedSessionStore
import io.github.hongguo.mobile.player.SleepTimerManager
import io.github.hongguo.mobile.player.SleepTimerMode
import io.github.hongguo.mobile.player.computeFeedLowWaterMark
import io.github.hongguo.mobile.player.computeFullLocalAheadCount
import io.github.hongguo.mobile.player.computeRollingPrecacheTargetCount
import io.github.hongguo.mobile.player.isStreamHeadSufficient
import io.github.hongguo.mobile.player.selectRollingPrecacheTargets
import io.github.hongguo.mobile.ui.components.shouldShowEpisodeSeekBar
import io.github.hongguo.mobile.ui.components.shouldShowEpisodeSwitchBadge
import io.github.hongguo.mobile.ui.components.shouldShowFullscreenControls
import io.github.hongguo.mobile.ui.screens.applyFeedFilterAndSoftFallback
import io.github.hongguo.mobile.ui.screens.computeFeedRetryBackoffMs
import io.github.hongguo.mobile.ui.screens.shouldBypassCacheForRetry
import io.github.hongguo.mobile.ui.screens.shouldHoldFullSeriesControlsVisible
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

class StabilityAndUxTest {

    @Test
    fun friendlyErrorMessageMapsNetworkErrorsAndPreservesCleanChinese() {
        assertEquals(
            "网络连接失败，请检查网络后重试",
            friendlyErrorMessage(UnknownHostException("api.fqnovel.com"))
        )
        assertEquals(
            "网络连接失败，请检查网络后重试",
            friendlyErrorMessage(RuntimeException("outer", ConnectException("refused")))
        )
        assertEquals(
            "网络请求超时，请检查网络或点击重试",
            friendlyErrorMessage(SocketTimeoutException("timeout"))
        )
        assertEquals(
            "网络请求超时，请检查网络或点击重试",
            friendlyErrorMessage(InterruptedIOException("canceled"))
        )
        assertEquals(
            "安全连接异常，请检查网络环境或系统时间",
            friendlyErrorMessage(SSLException("handshake failed"))
        )
        assertEquals(
            "暂无可播分集",
            friendlyErrorMessage(IllegalStateException("暂无可播分集"))
        )
        assertEquals(
            "加载失败，请稍后重试",
            friendlyErrorMessage(IllegalStateException("Unable to resolve host xyz"), fallback = "加载失败，请稍后重试")
        )
        assertEquals(
            "默认文案",
            friendlyErrorMessage(null, fallback = "默认文案")
        )
    }

    @Test
    fun friendlyPlaybackErrorMapsMedia3ErrorCodes() {
        assertTrue(friendlyPlaybackError(2001, "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED").contains("网络"))
        assertTrue(friendlyPlaybackError(2002, "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT").contains("网络"))
        assertTrue(friendlyPlaybackError(2004, "ERROR_CODE_IO_BAD_HTTP_STATUS").contains("片源"))
        assertTrue(friendlyPlaybackError(4001, "ERROR_CODE_DECODER_INIT_FAILED").contains("解码"))
        assertTrue(friendlyPlaybackError(1000, "ERROR_CODE_UNSPECIFIED").contains("ERROR_CODE_UNSPECIFIED"))
    }

    @Test
    fun formatRelativeWatchTimeCoversAllBuckets() {
        val now = 1_700_000_000_000L
        assertEquals("", formatRelativeWatchTime(0L, now))
        assertEquals("刚刚", formatRelativeWatchTime(now - 25_000L, now))
        assertEquals("5分钟前", formatRelativeWatchTime(now - 5 * 60_000L, now))
        assertEquals("3小时前", formatRelativeWatchTime(now - 3 * 3_600_000L, now))
        assertEquals("昨天", formatRelativeWatchTime(now - 26 * 3_600_000L, now))
        assertEquals("4天前", formatRelativeWatchTime(now - 4 * 24 * 3_600_000L, now))
        val old = formatRelativeWatchTime(now - 15 * 24 * 3_600_000L, now)
        assertTrue(Regex("^\\d{2}-\\d{2}$").matches(old))
    }

    @Test
    fun feedWarmCacheStoreDeferredFlushPersistsOnlyOnFlush() {
        val dir = Files.createTempDirectory("warm_deferred_test").toFile()
        try {
            val file = dir.resolve("warm_feed_cache.json")
            val store = FeedWarmCacheStore(file, maxEntries = 5, persistOnWrite = false)
            val entry = WarmFeedEntry(
                summary = DramaSummary(seriesId = "s10", title = "测试短剧", initialVid = "v10"),
                vid = "v10",
                episodeIndex = 1,
                qualityKey = "auto"
            )
            store.upsert(entry)
            // Deferred mode does not write synchronously on upsert
            assertFalse(file.exists())
            assertEquals(1, store.size())

            store.flush()
            assertTrue(file.exists())

            val reloaded = FeedWarmCacheStore(file, maxEntries = 5, persistOnWrite = false)
            assertEquals(setOf("s10"), reloaded.seriesIdsSnapshot())

            reloaded.clear()
            // Deferred clear also waits for flush
            assertEquals(1, FeedWarmCacheStore(file, maxEntries = 5).size())
            reloaded.flush()
            assertEquals(0, FeedWarmCacheStore(file, maxEntries = 5).size())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        val out = ByteArray(total)
        ByteBuffer.wrap(out, 0, 4).order(ByteOrder.BIG_ENDIAN).putInt(total)
        System.arraycopy(type.toByteArray(StandardCharsets.ISO_8859_1), 0, out, 4, 4)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    @Test
    fun mp4DecryptFileMatchesDecryptBytesStreamingOutput() {
        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isom".toByteArray(StandardCharsets.ISO_8859_1))
        val mvhd = box("mvhd", ByteArray(16))
        val sbgp = box("sbgp", ByteArray(8))
        val moovPayload = ByteArrayOutputStream().apply {
            write(mvhd)
            write(sbgp)
        }.toByteArray()
        val moov = box("moov", moovPayload)
        val mdat = box("mdat", byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        val inputBytes = ByteArrayOutputStream().apply {
            write(ftyp)
            write(moov)
            write(mdat)
        }.toByteArray()

        val key = ByteArray(16) { it.toByte() }
        val expectedBytes = Mp4CencDecryptor.decryptBytes(inputBytes.copyOf(), key)

        val dir = Files.createTempDirectory("cenc_stream_test").toFile()
        try {
            val inFile = dir.resolve("in.mp4")
            val outFile = dir.resolve("out.mp4")
            inFile.writeBytes(inputBytes)
            Mp4CencDecryptor.decryptFile(inFile, outFile, key)
            assertArrayEquals(expectedBytes, outFile.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun resumePlaybackPolicyRejectsEpisode1AndExpiredAndCompleted() {
        val now = 1_700_000_000_000L
        val base = ResumePlaybackState(
            seriesId = "7001",
            title = "霸总追妻",
            episodeIndex = 5,
            totalEpisodes = 60,
            positionMs = 30_000L,
            durationMs = 120_000L,
            updatedAt = now - 60_000L
        )
        assertTrue(isEligibleForAutoResume(base, autoResumeEnabled = true, nowMs = now))
        assertFalse(isEligibleForAutoResume(base, autoResumeEnabled = false, nowMs = now))
        assertFalse(isEligibleForAutoResume(null, autoResumeEnabled = true, nowMs = now))

        // Episode 1 must not trigger auto-resume
        assertFalse(isEligibleForAutoResume(base.copy(episodeIndex = 1), autoResumeEnabled = true, nowMs = now))

        // 7-day expiry boundary
        assertTrue(
            isEligibleForAutoResume(
                base.copy(updatedAt = now - RESUME_PLAYBACK_MAX_AGE_MS),
                autoResumeEnabled = true,
                nowMs = now
            )
        )
        assertFalse(
            isEligibleForAutoResume(
                base.copy(updatedAt = now - RESUME_PLAYBACK_MAX_AGE_MS - 1L),
                autoResumeEnabled = true,
                nowMs = now
            )
        )

        // Last episode < 90% is eligible, >= 90% is completed
        assertTrue(
            isEligibleForAutoResume(
                base.copy(episodeIndex = 60, positionMs = 89_000L, durationMs = 100_000L),
                autoResumeEnabled = true,
                nowMs = now
            )
        )
        assertFalse(
            isEligibleForAutoResume(
                base.copy(episodeIndex = 60, positionMs = 90_000L, durationMs = 100_000L),
                autoResumeEnabled = true,
                nowMs = now
            )
        )
    }

    @Test
    fun isHistoryCompletedMatchesLastEpisodeThreshold() {
        val mid = WatchHistoryEntry(
            seriesId = "1",
            title = "测试剧",
            totalEpisodes = 40,
            lastEpisodeIndex = 39,
            positionMs = 95_000L,
            durationMs = 100_000L
        )
        assertFalse(isHistoryCompleted(mid))
        assertFalse(isHistoryCompleted(mid.copy(lastEpisodeIndex = 40, positionMs = 85_000L)))
        assertTrue(isHistoryCompleted(mid.copy(lastEpisodeIndex = 40, positionMs = 90_000L)))
    }

    @Test
    fun resolveSeriesEndSuggestionPicksNextSeasonOrUnseenRecommended() {
        val s1 = SeriesSeasonItem(DramaSummary(seriesId = "s1", title = "传世 第1季"), 1, "第1季", false)
        val s2 = SeriesSeasonItem(DramaSummary(seriesId = "s2", title = "传世 第2季"), 2, "第2季", true)
        val s3 = SeriesSeasonItem(DramaSummary(seriesId = "s3", title = "传世 第3季"), 3, "第3季", false)
        val rSeen = RelatedDramaItem(DramaSummary(seriesId = "r1", title = "已看剧"), RelatedDramaKind.SIMILAR, "相似")
        val rFresh = RelatedDramaItem(DramaSummary(seriesId = "r2", title = "未看剧"), RelatedDramaKind.OTHER_VERSION, "同IP")

        val midBundle = RelatedDramaBundle(
            keyword = "传世",
            seasons = listOf(s1, s2, s3),
            related = listOf(rSeen, rFresh)
        )
        val midSuggestion = resolveSeriesEndSuggestion(midBundle, "s2", excludedSeriesIds = setOf("r1"))
        assertEquals("s3", midSuggestion.nextSeason?.summary?.seriesId)
        assertEquals("r2", midSuggestion.recommended?.summary?.seriesId)

        val lastBundle = RelatedDramaBundle(
            keyword = "传世",
            seasons = listOf(s1, s2.copy(isCurrent = false), s3.copy(isCurrent = true)),
            related = listOf(rSeen, rFresh)
        )
        val lastSuggestion = resolveSeriesEndSuggestion(lastBundle, "s3", excludedSeriesIds = setOf("r1"))
        assertEquals(null, lastSuggestion.nextSeason)
        assertEquals("r2", lastSuggestion.recommended?.summary?.seriesId)

        val emptySuggestion = resolveSeriesEndSuggestion(null, "s3")
        assertEquals(null, emptySuggestion.nextSeason)
        assertEquals(null, emptySuggestion.recommended)
    }

    @Test
    fun sleepTimerCountsDownEpisodesBeforeTriggering() {
        val mgr = SleepTimerManager()
        mgr.setMode(SleepTimerMode.AFTER_3_EPISODES)
        assertEquals("余3集", SleepTimerManager.formatRemaining(mgr.state.value))

        assertFalse(mgr.consumeEpisodeEndTrigger())
        assertEquals("余2集", SleepTimerManager.formatRemaining(mgr.state.value))
        assertEquals(0, mgr.state.value.triggerCount)

        assertFalse(mgr.consumeEpisodeEndTrigger())
        assertEquals("播完本集", SleepTimerManager.formatRemaining(mgr.state.value))
        assertEquals(0, mgr.state.value.triggerCount)

        assertTrue(mgr.consumeEpisodeEndTrigger())
        assertEquals(SleepTimerMode.OFF, mgr.state.value.mode)
        assertEquals("", SleepTimerManager.formatRemaining(mgr.state.value))
        assertEquals(1, mgr.state.value.triggerCount)
    }

    @Test
    fun fullscreenControlsStayHiddenAcrossEpisodeTransitionWhenHudHidden() {
        // Hidden HUD stays hidden even while the next episode is still loading/buffering
        assertFalse(
            shouldShowFullscreenControls(
                isInPipMode = false,
                isFullscreen = true,
                isScreenLocked = false,
                fullscreenHudVisible = false,
                isUserPaused = false,
                isScrubbing = false,
                hasError = false
            )
        )
        // Explicit triggers reveal controls
        assertTrue(
            shouldShowFullscreenControls(
                isInPipMode = false,
                isFullscreen = true,
                isScreenLocked = false,
                fullscreenHudVisible = true,
                isUserPaused = false,
                isScrubbing = false,
                hasError = false
            )
        )
        assertTrue(
            shouldShowFullscreenControls(
                isInPipMode = false,
                isFullscreen = true,
                isScreenLocked = false,
                fullscreenHudVisible = false,
                isUserPaused = true,
                isScrubbing = false,
                hasError = false
            )
        )
        assertTrue(
            shouldShowFullscreenControls(
                isInPipMode = false,
                isFullscreen = true,
                isScreenLocked = false,
                fullscreenHudVisible = false,
                isUserPaused = false,
                isScrubbing = true,
                hasError = false
            )
        )
        assertTrue(
            shouldShowFullscreenControls(
                isInPipMode = false,
                isFullscreen = true,
                isScreenLocked = false,
                fullscreenHudVisible = false,
                isUserPaused = false,
                isScrubbing = false,
                hasError = true
            )
        )
        // Locked fullscreen or PiP hides controls regardless
        assertFalse(
            shouldShowFullscreenControls(
                isInPipMode = false,
                isFullscreen = true,
                isScreenLocked = true,
                fullscreenHudVisible = true,
                isUserPaused = true,
                isScrubbing = true,
                hasError = true
            )
        )
        assertFalse(
            shouldShowFullscreenControls(
                isInPipMode = true,
                isFullscreen = false,
                isScreenLocked = false,
                fullscreenHudVisible = true,
                isUserPaused = true,
                isScrubbing = false,
                hasError = false
            )
        )
        // Normal portrait playback allows controls
        assertTrue(
            shouldShowFullscreenControls(
                isInPipMode = false,
                isFullscreen = false,
                isScreenLocked = false,
                fullscreenHudVisible = false,
                isUserPaused = false,
                isScrubbing = false,
                hasError = false
            )
        )
    }

    @Test
    fun episodeSwitchBadgeShowsWhenTopControlsHiddenAndSeekBarFollowsControlsAndScrubbing() {
        // Bottom seekbar stays hidden in clean playback & HUD-hidden fullscreen, appears when controls visible or scrubbing
        assertFalse(
            shouldShowEpisodeSeekBar(
                isInPipMode = false,
                showSeekBar = false,
                durationMs = 90_000L,
                controlsVisibleInFullscreen = true,
                isScrubbing = false
            )
        )
        assertFalse(
            shouldShowEpisodeSeekBar(
                isInPipMode = false,
                showSeekBar = true,
                durationMs = 90_000L,
                controlsVisibleInFullscreen = false,
                isScrubbing = false
            )
        )
        assertFalse(
            shouldShowEpisodeSeekBar(
                isInPipMode = true,
                showSeekBar = true,
                durationMs = 90_000L,
                controlsVisibleInFullscreen = true,
                isScrubbing = true
            )
        )
        assertFalse(
            shouldShowEpisodeSeekBar(
                isInPipMode = false,
                showSeekBar = true,
                durationMs = 0L,
                controlsVisibleInFullscreen = true,
                isScrubbing = true
            )
        )
        assertTrue(
            shouldShowEpisodeSeekBar(
                isInPipMode = false,
                showSeekBar = true,
                durationMs = 90_000L,
                controlsVisibleInFullscreen = true,
                isScrubbing = false
            )
        )
        assertTrue(
            shouldShowEpisodeSeekBar(
                isInPipMode = false,
                showSeekBar = false,
                durationMs = 90_000L,
                controlsVisibleInFullscreen = false,
                isScrubbing = true
            )
        )

        // Top-left episode switch badge ("第xx/xx集") shows only during the 10s switch pulse when top controls are hidden
        assertTrue(
            shouldShowEpisodeSwitchBadge(
                isInPipMode = false,
                totalEpisodes = 60,
                currentEpisodeIndex = 5,
                hasPlayableMedia = true,
                topControlsVisible = false,
                episodeChangePulseVisible = true
            )
        )
        assertFalse(
            shouldShowEpisodeSwitchBadge(
                isInPipMode = false,
                totalEpisodes = 60,
                currentEpisodeIndex = 5,
                hasPlayableMedia = true,
                topControlsVisible = true,
                episodeChangePulseVisible = true
            )
        )
        assertFalse(
            shouldShowEpisodeSwitchBadge(
                isInPipMode = false,
                totalEpisodes = 60,
                currentEpisodeIndex = 5,
                hasPlayableMedia = true,
                topControlsVisible = false,
                episodeChangePulseVisible = false
            )
        )
        assertFalse(
            shouldShowEpisodeSwitchBadge(
                isInPipMode = true,
                totalEpisodes = 60,
                currentEpisodeIndex = 5,
                hasPlayableMedia = true,
                topControlsVisible = false,
                episodeChangePulseVisible = true
            )
        )
        assertFalse(
            shouldShowEpisodeSwitchBadge(
                isInPipMode = false,
                totalEpisodes = 0,
                currentEpisodeIndex = 1,
                hasPlayableMedia = true,
                topControlsVisible = false,
                episodeChangePulseVisible = true
            )
        )
        assertFalse(
            shouldShowEpisodeSwitchBadge(
                isInPipMode = false,
                totalEpisodes = 60,
                currentEpisodeIndex = 5,
                hasPlayableMedia = false,
                topControlsVisible = false,
                episodeChangePulseVisible = true
            )
        )
    }

    @Test
    fun portraitAutoCleanStaysHiddenAcrossEpisodeLoadingTransition() {
        assertFalse(
            shouldHoldFullSeriesControlsVisible(
                autoCleanEnabled = true,
                isUserPaused = false,
                anySheetOpen = false,
                isFullscreen = false,
                hasLoadError = false
            )
        )
        assertTrue(
            shouldHoldFullSeriesControlsVisible(
                autoCleanEnabled = false,
                isUserPaused = false,
                anySheetOpen = false,
                isFullscreen = false,
                hasLoadError = false
            )
        )
        assertTrue(
            shouldHoldFullSeriesControlsVisible(
                autoCleanEnabled = true,
                isUserPaused = true,
                anySheetOpen = false,
                isFullscreen = false,
                hasLoadError = false
            )
        )
        assertTrue(
            shouldHoldFullSeriesControlsVisible(
                autoCleanEnabled = true,
                isUserPaused = false,
                anySheetOpen = true,
                isFullscreen = false,
                hasLoadError = false
            )
        )
        assertTrue(
            shouldHoldFullSeriesControlsVisible(
                autoCleanEnabled = true,
                isUserPaused = false,
                anySheetOpen = false,
                isFullscreen = true,
                hasLoadError = false
            )
        )
        assertTrue(
            shouldHoldFullSeriesControlsVisible(
                autoCleanEnabled = true,
                isUserPaused = false,
                anySheetOpen = false,
                isFullscreen = false,
                hasLoadError = true
            )
        )
    }

    @Test
    fun rollingFeedPrecachePolicyCoversTargetsTiersAndReplenishment() {
        assertEquals(15, computeRollingPrecacheTargetCount(isWifi = true, wifiOnlyPreload = true, preloadEnabled = true))
        assertEquals(4, computeRollingPrecacheTargetCount(isWifi = false, wifiOnlyPreload = false, preloadEnabled = true))
        assertEquals(0, computeRollingPrecacheTargetCount(isWifi = false, wifiOnlyPreload = true, preloadEnabled = true))
        assertEquals(0, computeRollingPrecacheTargetCount(isWifi = true, wifiOnlyPreload = false, preloadEnabled = false))

        assertEquals(10, computeFeedLowWaterMark(isWifi = true, wifiOnlyPreload = true, preloadEnabled = true))
        assertEquals(4, computeFeedLowWaterMark(isWifi = false, wifiOnlyPreload = false, preloadEnabled = true))
        assertEquals(3, computeFeedLowWaterMark(isWifi = false, wifiOnlyPreload = true, preloadEnabled = true))

        val candidates = (1..22).map { i ->
            DramaSummary(seriesId = "s$i", title = "剧$i", initialVid = "v$i")
        } + listOf(DramaSummary(seriesId = "s5", title = "重复s5", initialVid = "v5"))

        val initialWindow = selectRollingPrecacheTargets(
            upcomingCandidates = candidates,
            excludedSeriesIds = setOf("s2"),
            failedSeriesIds = setOf("s4"),
            targetCount = 15,
            fullLocalAheadCount = 2
        )
        assertEquals(15, initialWindow.size)
        // s1 and s3 become aheadIndex 0 & 1 -> full local download
        assertEquals(listOf("s1", "s3"), initialWindow.filter { it.fullLocalDownload }.map { it.summary.seriesId })
        assertEquals(listOf("s5", "s6", "s7"), initialWindow.drop(2).take(3).map { it.summary.seriesId })
        assertTrue(initialWindow.drop(2).none { it.fullLocalDownload })
        assertEquals("s17", initialWindow.last().summary.seriesId)

        // Simulate watching s1 and s3: window slides forward, promoting s5 & s6 to full download and adding s18 & s19
        val rolledWindow = selectRollingPrecacheTargets(
            upcomingCandidates = candidates.drop(3),
            excludedSeriesIds = setOf("s2", "s4"),
            failedSeriesIds = emptySet(),
            targetCount = 15,
            fullLocalAheadCount = 2
        )
        assertEquals(15, rolledWindow.size)
        assertEquals(listOf("s5", "s6"), rolledWindow.filter { it.fullLocalDownload }.map { it.summary.seriesId })
        assertEquals("s19", rolledWindow.last().summary.seriesId)
    }

    @Test
    fun rankPlayVariantsPrefersPlainStreamsAndMatchesRequestedQuality() {
        val enc720 = PlayVariant(url = "https://v.example/e720", contentKeyHex = "abcd", codec = "h264", quality = "720p", width = 720, height = 1280, userAgent = "ua")
        val plain720 = PlayVariant(url = "https://v.example/p720", contentKeyHex = null, codec = "h264", quality = "720p", width = 720, height = 1280, userAgent = "ua")
        val plain480 = PlayVariant(url = "https://v.example/p480", contentKeyHex = null, codec = "h264", quality = "480p", width = 480, height = 854, userAgent = "ua")
        val enc480 = PlayVariant(url = "https://v.example/e480", contentKeyHex = "ef01", codec = "h264", quality = "480p", width = 480, height = 854, userAgent = "ua")
        val plain360 = PlayVariant(url = "https://v.example/p360", contentKeyHex = null, codec = "h264", quality = "360p", width = 360, height = 640, userAgent = "ua")

        // AUTO prefers plain watchable (>= 480p) ahead of encrypted, and keeps high-res encrypted above 360p plain
        val autoRanked = rankPlayVariants(listOf(plain360, enc720, plain720, enc480), QualityPreference.AUTO)
        assertEquals(listOf(plain720, enc720, enc480, plain360), autoRanked)

        // 480p prefers 480p plain ahead of 480p encrypted
        val p480Ranked = rankPlayVariants(listOf(enc720, enc480, plain480), QualityPreference.P480)
        assertEquals(plain480, p480Ranked.first())
    }

    @Test
    fun canReusePrefetchedVariantsWorksForNonAutoQualities() {
        val single360 = listOf(PlayVariant(url = "https://v/360", contentKeyHex = null, codec = "h264", quality = "360p", width = 360, height = 640, userAgent = "ua"))
        val multi = listOf(
            PlayVariant(url = "https://v/720", contentKeyHex = null, codec = "h264", quality = "720p", width = 720, height = 1280, userAgent = "ua"),
            PlayVariant(url = "https://v/480", contentKeyHex = null, codec = "h264", quality = "480p", width = 480, height = 854, userAgent = "ua")
        )
        assertTrue(canReusePrefetchedVariants(single360, QualityPreference.AUTO))
        assertFalse(canReusePrefetchedVariants(single360, QualityPreference.P1080))
        assertTrue(canReusePrefetchedVariants(multi, QualityPreference.P480))
        assertTrue(canReusePrefetchedVariants(multi, QualityPreference.P1080))
    }

    @Test
    fun playbackHostSelectorPromotesFastHealthyHostAndDemotesFailedHost() {
        val selector = PlaybackHostSelector()
        val base = listOf("hostA", "hostB", "hostC", "hostD")
        assertEquals(listOf("hostA", "hostB", "hostC"), selector.orderedHosts(base, 3, nowMs = 1_000L))

        selector.recordFailure("hostA", nowMs = 1_000L)
        selector.recordSuccess("hostC", latencyMs = 80L, nowMs = 1_100L)
        selector.recordSuccess("hostB", latencyMs = 260L, nowMs = 1_200L)

        // hostC (80ms) first, hostB (260ms) second, hostD (untested) third, hostA (cooldown) last/excluded
        assertEquals(listOf("hostC", "hostB", "hostD"), selector.orderedHosts(base, 3, nowMs = 5_000L))
        assertEquals("hostA", selector.orderedHosts(base, 4, nowMs = 5_000L).last())

        // After cooldown expires (> 30s), hostA recovers behind tested healthy hosts or in base order among untested
        assertEquals(listOf("hostC", "hostB", "hostA"), selector.orderedHosts(base, 3, nowMs = 35_000L))
    }

    @Test
    fun failureCooldownTrackerExpiresAndClearsCleanly() {
        val tracker = FailureCooldownTracker(defaultCooldownMs = 90_000L)
        tracker.markFailed("s1", nowMs = 1_000L)
        tracker.markFailed("s2", cooldownMs = 5_000L, nowMs = 1_000L)

        assertTrue(tracker.isInCooldown("s1", nowMs = 50_000L))
        assertTrue(tracker.isInCooldown("s2", nowMs = 5_500L))
        assertEquals(setOf("s1", "s2"), tracker.activeFailedIds(nowMs = 5_500L))

        assertFalse(tracker.isInCooldown("s2", nowMs = 6_000L))
        assertEquals(setOf("s1"), tracker.activeFailedIds(nowMs = 6_000L))

        tracker.clear("s1")
        assertFalse(tracker.isInCooldown("s1", nowMs = 6_000L))
        assertTrue(tracker.activeFailedIds(nowMs = 6_000L).isEmpty())

        tracker.markFailed("s3", nowMs = 10_000L)
        tracker.clearAll()
        assertFalse(tracker.isInCooldown("s3", nowMs = 10_500L))
    }

    @Test
    fun streamHeadSufficiencyAcceptsShortCompleteClipsAndRejectsPartialSmallClips() {
        assertTrue(isStreamHeadSufficient(cachedBytes = 512L * 1024L, contentLength = -1L))
        assertTrue(isStreamHeadSufficient(cachedBytes = 320L * 1024L, contentLength = 320L * 1024L))
        assertFalse(isStreamHeadSufficient(cachedBytes = 320L * 1024L, contentLength = 2L * 1024L * 1024L))
        assertFalse(isStreamHeadSufficient(cachedBytes = 320L * 1024L, contentLength = -1L))
        assertFalse(isStreamHeadSufficient(cachedBytes = 4L * 1024L, contentLength = 4L * 1024L))
    }

    @Test
    fun fullLocalAheadCountAndRetryPoliciesBehaveDeterministically() {
        assertEquals(8, computeFullLocalAheadCount(isWifi = true, wifiOnlyPreload = true, preloadEnabled = true))
        assertEquals(1, computeFullLocalAheadCount(isWifi = false, wifiOnlyPreload = false, preloadEnabled = true))
        assertEquals(0, computeFullLocalAheadCount(isWifi = false, wifiOnlyPreload = true, preloadEnabled = true))
        assertEquals(0, computeFullLocalAheadCount(isWifi = true, wifiOnlyPreload = false, preloadEnabled = false))

        assertEquals(0L, computeFeedRetryBackoffMs(0))
        assertEquals(2_000L, computeFeedRetryBackoffMs(1))
        assertEquals(4_000L, computeFeedRetryBackoffMs(2))
        assertEquals(8_000L, computeFeedRetryBackoffMs(3))
        assertEquals(16_000L, computeFeedRetryBackoffMs(4))
        assertEquals(30_000L, computeFeedRetryBackoffMs(5))
        assertEquals(30_000L, computeFeedRetryBackoffMs(10))

        val consumed = mutableMapOf<String, Int>()
        assertFalse(shouldBypassCacheForRetry("s1", 0, consumed))
        assertTrue(shouldBypassCacheForRetry("s1", 1, consumed))
        consumed["s1"] = 1
        assertFalse(shouldBypassCacheForRetry("s1", 1, consumed))
        assertFalse(shouldBypassCacheForRetry("s2", 0, consumed))
        assertTrue(shouldBypassCacheForRetry("s1", 2, consumed))
    }

    @Test
    fun recommendFeedFallbackSucceedsOnPage2WhenPrimaryFails() {
        val dir = Files.createTempDirectory("feed_fallback_test").toFile()
        try {
            val identityFile = dir.resolve("device_identity.json")
            identityFile.writeText(
                """{"deviceId":"1234567890123","iid":"9876543210987","cdid":"cdid-fallback-test"}""",
                StandardCharsets.UTF_8
            )
            val appRecOffsets = ArrayList<String>()
            var mallPageCalls = 0
            val mockClient = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val req = chain.request()
                    val path = req.url.encodedPath
                    val jsonBody = when {
                        path.contains("get_mall_playlet_feed") -> {
                            mallPageCalls++
                            if (req.url.queryParameter("offset") == "0") {
                                """{"code":0,"data":{"has_more":true,"next_offset":10,"session_id":"sess-mall-1","cell_view":{"cell_data":[{"video_data":[{"series_id":"100001","title":"剧集一","vid":"200001"}]}]}}}"""
                            } else {
                                return@Interceptor Response.Builder()
                                    .request(req)
                                    .protocol(Protocol.HTTP_1_1)
                                    .code(500)
                                    .message("Server Error")
                                    .body("{}".toResponseBody("application/json".toMediaType()))
                                    .build()
                            }
                        }
                        path.contains("bookmall/cell/change/v1") -> {
                            appRecOffsets.add(req.url.queryParameter("offset").orEmpty())
                            """{"code":0,"data":{"has_more":true,"next_offset":12,"session_id":"sess-rec-1","cell_view":{"cell_data":[{"video_data":[{"series_id":"100002","title":"剧集二","vid":"200002"}]}]}}}"""
                        }
                        else -> """{"code":0,"data":{}}"""
                    }
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(jsonBody.toResponseBody("application/json".toMediaType()))
                        .build()
                })
                .build()

            val apiClient = HongguoApiClient(mockClient, deviceIdentityFile = identityFile)
            runBlocking {
                val page1 = apiClient.fetchRecommendFeed("hot-drama", page = 1, forceRefresh = true)
                assertEquals(1, page1.page)
                assertEquals(listOf("100001"), page1.items.map { it.seriesId })
                assertTrue(page1.hasMore)

                val page2 = apiClient.fetchRecommendFeed("hot-drama", page = 2, forceRefresh = false)
                assertEquals(2, page2.page)
                assertEquals(listOf("100002"), page2.items.map { it.seriesId })
                assertEquals(listOf("0"), appRecOffsets)
            }
            assertTrue(mallPageCalls >= 2)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun legacySignerAllowsTransparentGzipForFeedAndMetadataRequests() {
        val identity = DeviceIdentity(
            deviceId = "1234567890123",
            iid = "9876543210987",
            cdid = "cdid-gzip-test"
        )
        val metaSigned = LegacySigner.signedMetadataRequest(
            apiPath = "/reading/distribution/category/landpage/v/",
            values = mapOf("offset" to "0"),
            identity = identity
        )
        val appSigned = LegacySigner.signedAppRequest(
            apiPath = "/reading/playlet/shortbuy_api/get_mall_playlet_feed/v1/",
            values = mapOf("offset" to "0"),
            identity = identity
        )
        assertFalse(metaSigned.headers.containsKey("Accept-Encoding"))
        assertFalse(appSigned.headers.containsKey("Accept-Encoding"))
    }

    @Test
    fun seenFeedStoreRecentIdsSnapshotReturnsNewestSubsetOnly() {
        val store = SeenFeedStore(file = null, maxEntries = 200)
        for (i in 1..20) {
            store.markSeen("s$i")
        }
        // Re-marking s1 moves it to the newest tail
        store.markSeen("s1")
        val recent5 = store.recentSeenIdsSnapshot(5)
        assertEquals(setOf("s17", "s18", "s19", "s20", "s1"), recent5)
        assertEquals(20, store.seenIdsSnapshot().size)
        assertTrue(store.recentSeenIdsSnapshot(0).isEmpty())
    }

    @Test
    fun homeFeedSessionStorePreservesPerChannelStateAndInvalidates() {
        val store = HomeFeedSessionStore()
        val s1 = DramaSummary(seriesId = "101", title = "第一部", cover = "")
        val s2 = DramaSummary(seriesId = "102", title = "第二部", cover = "")
        store.selectedChannelIdx = 1
        store.updateChannel(
            0,
            ChannelFeedSession(
                feedItems = listOf(s1),
                currentPage = 0,
                currentFeedApiPage = 2,
                hasMoreFeed = true,
                feedLoadedOnce = true,
                episodeSlots = mapOf("101" to CachedEpisodeSlot(episodeIndex = 1, vid = "v101"))
            )
        )
        store.updateChannel(
            1,
            ChannelFeedSession(
                feedItems = listOf(s2),
                currentPage = 0,
                currentFeedApiPage = 1,
                hasMoreFeed = true,
                feedLoadedOnce = true
            )
        )
        assertEquals("101", store.sessionFor(0)?.feedItems?.firstOrNull()?.seriesId)
        assertEquals("102", store.sessionFor(1)?.feedItems?.firstOrNull()?.seriesId)
        store.invalidateChannel(0)
        assertNull(store.sessionFor(0))
        assertEquals("102", store.sessionFor(1)?.feedItems?.firstOrNull()?.seriesId)
        store.invalidateAll()
        assertNull(store.sessionFor(1))
    }

    @Test
    fun softSeenFallbackUpdatesExcludedIdsAndSurvivesPaginationAndTabReturn() {
        val seenIds = (1..513).map { "s$it" }
        val activeExcluded = seenIds.toHashSet()
        val recent30 = (484..513).map { "s$it" }.toHashSet()
        val rawPage1 = listOf(
            DramaSummary(seriesId = "s10", title = "古装逆袭10", cover = "", tags = listOf("古装", "逆袭")),
            DramaSummary(seriesId = "s20", title = "屏蔽爱情20", cover = "", tags = listOf("爱情", "甜宠")),
            DramaSummary(seriesId = "s500", title = "最近刚刷500", cover = "", tags = listOf("悬疑")),
            DramaSummary(seriesId = "s30", title = "都市战神30", cover = "", tags = listOf("都市")),
            DramaSummary(seriesId = "s40", title = "重生归来40", cover = "", tags = listOf("重生"))
        )

        val step1 = applyFeedFilterAndSoftFallback(
            accumulatedRaw = rawPage1,
            prevFilteredSize = 0,
            qualityFilter = "all",
            activeExcludedIds = activeExcluded,
            dislikedSeriesIds = emptySet(),
            dislikedTags = setOf("爱情"),
            recentSeenIds = recent30,
            historyAndFavIds = emptySet()
        )
        assertEquals(listOf("s10", "s30", "s40"), step1.filteredItems.map { it.seriesId })
        assertFalse(step1.filteredItems.any { "爱情" in it.tags })
        assertFalse("s10" in step1.updatedExcludedIds)
        assertFalse("s30" in step1.updatedExcludedIds)
        assertFalse("s40" in step1.updatedExcludedIds)
        assertTrue("s500" in step1.updatedExcludedIds)

        // Simulate loading page 2 after returning from another tab with restored updatedExcludedIds
        val rawPage2 = rawPage1 + listOf(
            DramaSummary(seriesId = "new1", title = "新剧1", cover = "", tags = listOf("玄幻")),
            DramaSummary(seriesId = "new2", title = "新剧2", cover = "", tags = listOf("玄幻")),
            DramaSummary(seriesId = "new3", title = "新剧3", cover = "", tags = listOf("玄幻")),
            DramaSummary(seriesId = "new4", title = "新剧4", cover = "", tags = listOf("甜宠", "爱情"))
        )
        val step2 = applyFeedFilterAndSoftFallback(
            accumulatedRaw = rawPage2,
            prevFilteredSize = step1.filteredItems.size,
            qualityFilter = "all",
            activeExcludedIds = step1.updatedExcludedIds,
            dislikedSeriesIds = emptySet(),
            dislikedTags = setOf("爱情"),
            recentSeenIds = recent30,
            historyAndFavIds = emptySet()
        )
        assertEquals(
            listOf("s10", "s30", "s40", "new1", "new2", "new3"),
            step2.filteredItems.map { it.seriesId }
        )
    }

    @Test
    fun backgroundEpisodePlayInfoReusesSingle720pPrefetchedVariantUnder1080p() {
        val dir = Files.createTempDirectory("bg_prefetch_reuse_test").toFile()
        try {
            val identityFile = dir.resolve("device_identity.json")
            identityFile.writeText(
                """{"deviceId":"1234567890123","iid":"9876543210987","cdid":"cdid-prefetch-test"}""",
                StandardCharsets.UTF_8
            )
            var videoModelCalls = 0
            val feedJson = """
                {
                  "code": 0,
                  "data": {
                    "has_more": true,
                    "next_offset": 6,
                    "session_id": "sess-1",
                    "cell_view": {
                      "cell_data": [
                        {
                          "video_data": [
                            {
                              "series_id": "700001",
                              "title": "测试短剧",
                              "vid": "800001",
                              "video_model": {
                                "video_list": {
                                  "video_1": {
                                    "main_url": "https://v3-default.fqnovelvod.com/sample720.mp4",
                                    "codec_type": "bytevc1",
                                    "definition": "720p",
                                    "vwidth": 720,
                                    "vheight": 1280,
                                    "encrypt_info": {
                                      "encrypt": false
                                    }
                                  }
                                }
                              }
                            }
                          ]
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()

            val mockClient = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val req = chain.request()
                    val path = req.url.encodedPath
                    if (path.contains("video_model") || path.contains("preload")) {
                        videoModelCalls++
                    }
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(feedJson.toResponseBody("application/json".toMediaType()))
                        .build()
                })
                .build()

            val apiClient = HongguoApiClient(mockClient, deviceIdentityFile = identityFile)
            runBlocking {
                val feed = apiClient.fetchRecommendFeed("hot-drama", page = 1, forceRefresh = true)
                assertEquals(listOf("700001"), feed.items.map { it.seriesId })
                val bgPlay = apiClient.fetchEpisodePlayInfo(
                    vid = "800001",
                    preferredQuality = QualityPreference.P1080,
                    seriesId = "700001",
                    isBackground = true
                )
                assertEquals("800001", bgPlay.vid)
                assertTrue(bgPlay.variants.isNotEmpty())
                assertEquals(0, videoModelCalls)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun liveFeedHeavyDedupSupplementDecryptAndWarmCacheEndToEnd() {
        Assume.assumeTrue("Set HG_LIVE_E2E=1 to run live E2E test", System.getenv("HG_LIVE_E2E") == "1")

        val dir = Files.createTempDirectory("hg_live_e2e").toFile()
        try {
            val httpClient = OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()
            val identityFile = dir.resolve("device_identity.json")
            val seenFile = dir.resolve("seen_feed.json")
            val warmFile = dir.resolve("warm_feed_cache.json")
            val mp4Dir = dir.resolve("mp4").apply { mkdirs() }

            val apiClient = HongguoApiClient(httpClient, deviceIdentityFile = identityFile)
            val seenStore = SeenFeedStore(seenFile, maxEntries = 600)
            val warmStore = FeedWarmCacheStore(warmFile, persistOnWrite = false)

            runBlocking {
                // 1. Seed 513 seen entries AND every series returned on page 1 so primary pool collides 100%
                val page1 = apiClient.fetchRecommendFeed("hot-drama", page = 1, forceRefresh = true)
                assertTrue("Expected live page 1 items", page1.items.isNotEmpty())
                for (i in 1..520) {
                    seenStore.markSeen("9000000000$i")
                }
                for (item in page1.items) {
                    seenStore.markSeen(item.seriesId, item.recFilterInfo)
                    apiClient.recordSeenRecFilter("hot-drama", item.recFilterInfo)
                }
                assertTrue("Expected >= 513 seen entries", seenStore.size() >= 513)

                // 2. Run primary + multi-source supplement + soft seen fallback while strictly blocking tag "爱情"
                var accumulatedRaw = page1.items
                var currentExcluded = seenStore.seenIdsSnapshot()
                var filtered = emptyList<DramaSummary>()
                val existingIds = accumulatedRaw.mapTo(HashSet()) { it.seriesId }

                for (step in 1..4) {
                    val primaryNext = runCatching {
                        apiClient.fetchRecommendFeed("hot-drama", page = step + 1, forceRefresh = false)
                    }.getOrNull()
                    if (primaryNext != null) {
                        accumulatedRaw = accumulatedRaw + primaryNext.items.filter { existingIds.add(it.seriesId) }
                    }
                    val sup = apiClient.fetchSupplementRecommendFeed("hot-drama")
                    accumulatedRaw = accumulatedRaw + sup.items.filter { existingIds.add(it.seriesId) }

                    val stepResult = applyFeedFilterAndSoftFallback(
                        accumulatedRaw = accumulatedRaw,
                        prevFilteredSize = 0,
                        qualityFilter = "all",
                        activeExcludedIds = currentExcluded,
                        dislikedSeriesIds = emptySet(),
                        dislikedTags = setOf("爱情"),
                        recentSeenIds = seenStore.recentSeenIdsSnapshot(30),
                        historyAndFavIds = emptySet()
                    )
                    filtered = stepResult.filteredItems
                    currentExcluded = stepResult.updatedExcludedIds
                    if (filtered.size >= 8) break
                }

                assertTrue("Expected >= 8 playable items under 513+ dedup, got ${filtered.size}", filtered.size >= 8)
                assertFalse(
                    "Disliked tag '爱情' must never pass into feed",
                    filtered.any { "爱情" in (it.tags + it.categoryNames) }
                )

                // 3. Pick 3 live items whose seriesId is NOT in recent80, resolve & decrypt real CDN MP4s, persist warmStore
                val recent80 = seenStore.recentSeenIdsSnapshot(80)
                val warmCandidates = filtered.filter { it.seriesId !in recent80 }.take(3)
                assertEquals("Need 3 warm candidates outside recent80", 3, warmCandidates.size)

                var decryptedCount = 0
                for (cand in warmCandidates) {
                    val detail = apiClient.peekSeriesDetail(cand.seriesId)
                        ?: apiClient.fetchSeriesDetail(cand.seriesId)
                    val vid = cand.initialVid.ifBlank { detail.episodes.first().vid }
                    val epIdx = detail.episodes.firstOrNull { it.vid == vid }?.index ?: cand.initialEpisodeIndex
                    val playInfo = apiClient.fetchEpisodePlayInfo(
                        vid = vid,
                        preferredQuality = QualityPreference.P720,
                        seriesId = cand.seriesId,
                        isBackground = true
                    )
                    val variant = playInfo.variants.first()
                    val encFile = File(mp4Dir, "${vid}.enc.tmp")
                    val outFile = File(mp4Dir, "${vid}_720p.mp4")

                    val dlReq = Request.Builder()
                        .url(variant.url)
                        .apply {
                            if (variant.userAgent.isNotEmpty()) header("User-Agent", variant.userAgent)
                            if (variant.referer.isNotEmpty()) header("Referer", variant.referer)
                        }
                        .get()
                        .build()
                    httpClient.newCall(dlReq).execute().use { resp ->
                        assertTrue("CDN download HTTP ${resp.code} failed", resp.isSuccessful)
                        val bytes = resp.body?.bytes() ?: ByteArray(0)
                        assertTrue("Expected > 50KB live segment, got ${bytes.size}", bytes.size > 50_000)
                        if (!variant.contentKeyHex.isNullOrEmpty()) {
                            encFile.writeBytes(bytes)
                            Mp4CencDecryptor.decryptFile(encFile, outFile, ByteHelpers.hexToBytes(variant.contentKeyHex!!))
                            encFile.delete()
                            decryptedCount++
                        } else {
                            outFile.writeBytes(bytes)
                        }
                    }

                    assertTrue("Decrypted/cached file must be > 50KB", outFile.length() > 50_000L)
                    assertTrue("Output MP4 must contain valid ftyp/moov and zero encv/enca boxes", isValidClearMp4(outFile))

                    warmStore.upsert(
                        WarmFeedEntry(
                            summary = cand,
                            detail = detail,
                            vid = vid,
                            episodeIndex = epIdx,
                            qualityKey = "720p"
                        )
                    )
                }

                warmStore.flush()
                seenStore.flush()
                assertTrue("Expected real CENC-decrypted streams on live feed", decryptedCount >= 1)

                // 4. Reload warm cache from disk & run startup prune against recentSeen(80)
                val reloadedWarm = FeedWarmCacheStore(warmFile, persistOnWrite = false)
                val remaining = reloadedWarm.prune(seenStore.recentSeenIdsSnapshot(80)) { entry ->
                    File(mp4Dir, "${entry.vid}_${entry.qualityKey}.mp4").let { it.exists() && it.length() > 1024L }
                }
                assertEquals(3, remaining.size)
                assertEquals(3, reloadedWarm.size())
                println("LIVE_E2E_PASS filtered=${filtered.size} decrypted=$decryptedCount warmCount=${reloadedWarm.size()}")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun isValidClearMp4(file: File): Boolean {
        val data = file.readBytes()
        if (data.size < 32) return false
        fun u32(off: Int): Long = ByteBuffer.wrap(data, off, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
        var off = 0
        var hasFtyp = false
        var hasMoov = false
        val containerTypes = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf", "udta", "meta")
        fun containsEncryptedSampleEntry(start: Int, end: Int): Boolean {
            var p = start
            while (p + 8 <= end) {
                var sz = u32(p)
                val typ = String(data, p + 4, 4, StandardCharsets.ISO_8859_1)
                var hdr = 8
                if (sz == 1L && p + 16 <= end) {
                    sz = ByteBuffer.wrap(data, p + 8, 8).order(ByteOrder.BIG_ENDIAN).long
                    hdr = 16
                } else if (sz == 0L) {
                    sz = (end - p).toLong()
                }
                if (sz < hdr || p + sz > end) break
                val iSz = sz.toInt()
                if (typ == "stsd" && iSz >= 16) {
                    val count = u32(p + 12).toInt()
                    var ep = p + 16
                    for (i in 0 until count) {
                        if (ep + 8 > p + iSz) break
                        val esz = u32(ep).toInt()
                        val etyp = String(data, ep + 4, 4, StandardCharsets.ISO_8859_1)
                        if (etyp == "encv" || etyp == "enca") return true
                        if (esz < 8) break
                        ep += esz
                    }
                } else if (typ in containerTypes) {
                    if (containsEncryptedSampleEntry(p + hdr, p + iSz)) return true
                }
                p += iSz
            }
            return false
        }
        while (off + 8 <= data.size) {
            var sz = u32(off)
            val typ = String(data, off + 4, 4, StandardCharsets.ISO_8859_1)
            var hdr = 8
            if (sz == 1L && off + 16 <= data.size) {
                sz = ByteBuffer.wrap(data, off + 8, 8).order(ByteOrder.BIG_ENDIAN).long
                hdr = 16
            } else if (sz == 0L) {
                sz = (data.size - off).toLong()
            }
            if (sz < hdr || off + sz > data.size) break
            val iSz = sz.toInt()
            if (typ == "ftyp") hasFtyp = true
            if (typ == "moov") {
                hasMoov = true
                if (containsEncryptedSampleEntry(off + hdr, off + iSz)) return false
            }
            off += iSz
        }
        return hasFtyp && hasMoov
    }
}
