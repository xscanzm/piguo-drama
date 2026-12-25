// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import io.github.hongguo.mobile.player.ScreenWakeController
import io.github.hongguo.mobile.player.SleepTimerManager
import io.github.hongguo.mobile.player.SleepTimerMode
import io.github.hongguo.mobile.ui.components.shouldKeepPlaybackScreenOn
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class ProductionHardeningTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        val out = ByteArray(total)
        ByteBuffer.wrap(out, 0, 4).order(ByteOrder.BIG_ENDIAN).putInt(total)
        System.arraycopy(type.toByteArray(StandardCharsets.ISO_8859_1), 0, out, 4, 4)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private fun fullBox(type: String, versionFlags: Int, payload: ByteArray): ByteArray {
        val inner = ByteArray(4 + payload.size)
        ByteBuffer.wrap(inner, 0, 4).order(ByteOrder.BIG_ENDIAN).putInt(versionFlags)
        System.arraycopy(payload, 0, inner, 4, payload.size)
        return box(type, inner)
    }

    private fun buildSyntheticCencMp4(
        key16: ByteArray,
        iv8: ByteArray,
        plainSample: ByteArray,
        useCo64: Boolean = false,
        sencFlags: Int = 0,
        corruptStszCount: Int? = null
    ): Pair<ByteArray, ByteArray> {
        val iv16 = ByteArray(16).apply { System.arraycopy(iv8, 0, this, 0, iv8.size) }
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key16, "AES"), IvParameterSpec(iv16))
        val encryptedSample = cipher.doFinal(plainSample)

        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isom".toByteArray(StandardCharsets.ISO_8859_1))

        val frma = box("frma", "avc1".toByteArray(StandardCharsets.ISO_8859_1))
        val sinf = box("sinf", frma)
        val encvHeader = ByteArray(78)
        val encvEntry = ByteHelpers.concat(encvHeader, sinf)
        val encvBox = box("encv", encvEntry)
        val stsdCount = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(1).array()
        val stsd = fullBox("stsd", 0, ByteHelpers.concat(stsdCount, encvBox))

        val stszBody = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0) // sample_size = 0 (table follows)
            putInt(corruptStszCount ?: 1)
            putInt(encryptedSample.size)
        }.array()
        val stsz = fullBox("stsz", 0, stszBody)

        val stscBody = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(1)
            putInt(1)
            putInt(1)
            putInt(1)
        }.array()
        val stsc = fullBox("stsc", 0, stscBody)

        val sencCount = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(1).array()
        val senc = fullBox("senc", sencFlags, ByteHelpers.concat(sencCount, iv8))

        fun buildMoovForOffset(chunkOff: Long): ByteArray {
            val chunkBox = if (useCo64) {
                val b = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).apply {
                    putInt(1)
                    putLong(chunkOff)
                }.array()
                fullBox("co64", 0, b)
            } else {
                val b = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
                    putInt(1)
                    putInt(chunkOff.toInt())
                }.array()
                fullBox("stco", 0, b)
            }
            val stbl = box("stbl", ByteHelpers.concat(stsd, stsz, stsc, chunkBox, senc))
            val minf = box("minf", stbl)
            val mdia = box("mdia", minf)
            val trak = box("trak", mdia)
            return box("moov", trak)
        }

        val placeholderMoov = buildMoovForOffset(0L)
        val mdatOffset = (ftyp.size + placeholderMoov.size + 8).toLong()
        val realMoov = buildMoovForOffset(mdatOffset)
        val mdat = box("mdat", encryptedSample)
        return ByteHelpers.concat(ftyp, realMoov, mdat) to encryptedSample
    }

    @Test
    fun streamingCencDecryptorSupportsStcoCo64ParityAndRejectsMalformedBoxes() {
        val key = ByteArray(16) { (it + 1).toByte() }
        val iv8 = ByteArray(8) { (0xA0 + it).toByte() }
        val plaintext = ByteArray(130 * 1024) { (it % 251).toByte() } // > 2 * 64KB buffer chunks

        for (useCo64 in listOf(false, true)) {
            val (mp4Bytes, encryptedSample) = buildSyntheticCencMp4(key, iv8, plaintext, useCo64 = useCo64)
            assertFalse(mp4Bytes.indexOfSlice(plaintext) >= 0)
            assertTrue(mp4Bytes.indexOfSlice(encryptedSample) >= 0)

            val decryptedBytes = Mp4CencDecryptor.decryptBytes(mp4Bytes, key)
            assertTrue("Decrypted output should restore plaintext payload (co64=$useCo64)", decryptedBytes.indexOfSlice(plaintext) >= 0)
            val outText = String(decryptedBytes, StandardCharsets.ISO_8859_1)
            assertTrue(outText.contains("avc1"))
            assertFalse(outText.contains("senc"))

            val dir = Files.createTempDirectory("mp4_stream_test").toFile()
            try {
                val inFile = File(dir, "in.mp4").apply { writeBytes(mp4Bytes) }
                val outFile = File(dir, "out.mp4")
                Mp4CencDecryptor.decryptFile(inFile, outFile, key)
                assertArrayEquals(decryptedBytes, outFile.readBytes())
            } finally {
                dir.deleteRecursively()
            }
        }

        // Subsample encryption must raise UnsupportedOperationException explicitly
        val (subsampleMp4, _) = buildSyntheticCencMp4(key, iv8, ByteArray(128), sencFlags = 0x02)
        try {
            Mp4CencDecryptor.decryptBytes(subsampleMp4, key)
            fail("Expected UnsupportedOperationException for subsample encryption")
        } catch (_: UnsupportedOperationException) {
            // expected
        }

        // Oversized truncated stsz entry count must be rejected cleanly
        val (corruptMp4, _) = buildSyntheticCencMp4(key, iv8, ByteArray(128), corruptStszCount = 500_000)
        try {
            Mp4CencDecryptor.decryptBytes(corruptMp4, key)
            fail("Expected IllegalArgumentException for truncated stsz")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    private fun ByteArray.indexOfSlice(needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > size) return -1
        outer@ for (i in 0..(size - needle.size)) {
            for (j in needle.indices) {
                if (this[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    @Test
    fun safeAtomicFileWritesRecoversFromBakAndDeletesCleanly() {
        val dir = Files.createTempDirectory("safe_atomic_test").toFile()
        try {
            val target = File(dir, "sample.json")
            val atomic = SafeAtomicFile(target)
            atomic.writeText("""{"v":1}""")
            assertEquals("""{"v":1}""", atomic.readTextOrNull())

            // Simulate primary file lost while .bak survives interrupted overwrite
            val bak = File(dir, "sample.json.bak")
            bak.writeText("""{"v":0}""")
            assertTrue(target.delete())
            assertEquals("""{"v":0}""", atomic.readTextOrNull())
            assertTrue(target.exists())

            atomic.delete()
            assertFalse(atomic.exists())
            assertFalse(target.exists())
            assertFalse(bak.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun localStoreIsolatesAccountsMigratesLegacyAndTracksPinsAndUpdates() {
        val dir = Files.createTempDirectory("local_store_test").toFile()
        try {
            // Legacy root files in guest root before v1.7.0
            File(dir, "favorites.json").writeText(
                """[{"seriesId":"7001","title":"旧收藏剧","totalEpisodes":40,"addedAt":1000}]"""
            )
            File(dir, "watch_history.json").writeText(
                """[{"seriesId":"7001","title":"旧收藏剧","lastEpisodeIndex":3,"positionMs":12000,"durationMs":60000,"updatedAt":2000}]"""
            )

            val store = LocalStore(dir)
            // Migrated cleanly into guest scope
            assertEquals(1, store.favorites.value.size)
            assertEquals("7001", store.favorites.value.first().seriesId)
            assertEquals(1, store.history.value.size)
            assertTrue(File(dir, "accounts/guest/favorites.json").exists())

            // Test update check & badge clearing
            store.markFavoriteUpdateChecked("7001", latestEpisodeCount = 46, checkedAtMs = 9_999L)
            val updatedFav = store.favorites.value.first()
            assertTrue(updatedFav.hasNewUpdate)
            assertEquals(46, updatedFav.totalEpisodes)
            assertEquals(40, updatedFav.lastKnownEpisodes)
            store.clearFavoriteNewBadge("7001")
            assertFalse(store.favorites.value.first().hasNewUpdate)

            // Offline pins persistence
            store.addOfflinePins(
                listOf(
                    OfflinePinEntry("7001", "v_1", "720p", 1),
                    OfflinePinEntry("7001", "v_2", "720p", 2)
                )
            )
            assertEquals(setOf("v_1_720p.mp4", "v_2_720p.mp4"), store.offlinePinnedFilenames())

            // Switching to a signed-in user isolates data cleanly
            store.saveAuthSession(
                AuthSession(
                    cookieHeader = "sessionid=secret_cookie",
                    xTtToken = "secret_token",
                    profile = AccountProfile(userId = "u_999", nickname = "测试号")
                )
            )
            assertTrue(store.favorites.value.isEmpty())
            assertTrue(store.history.value.isEmpty())
            assertTrue(store.offlinePinnedFilenames().isEmpty())

            // Signing back out restores guest account's state intact
            store.clearAuthSession()
            assertEquals(1, store.favorites.value.size)
            assertEquals(2, store.offlinePins.value.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun localBackupManagerRoundTripsWithoutLeakingAuthSecrets() {
        val srcDir = Files.createTempDirectory("backup_src").toFile()
        val dstDir = Files.createTempDirectory("backup_dst").toFile()
        try {
            val src = LocalStore(srcDir)
            src.saveAuthSession(
                AuthSession(
                    cookieHeader = "sessionid=TOP_SECRET_COOKIE; sid_tt=abc",
                    xTtToken = "TOP_SECRET_XTT",
                    profile = AccountProfile(userId = "uid_888", nickname = "隐私用户")
                )
            )
            src.updateSettings { it.copy(playbackSpeed = 2.5f, skipEndingSec = 5, autoPipOnLeave = false) }
            src.recordWatchProgress("9001", "好剧测试", "", 50, 12, 15_000L, 60_000L)
            src.toggleFavorite(DramaSummary("9001", "好剧测试", episodeCount = 50))
            src.dislikeSeries("9999")
            src.dislikeTag("狗血")
            src.addSearchHistory("逆袭")

            val exported = LocalBackupManager.exportToJson(src)
            assertFalse(exported.contains("TOP_SECRET_COOKIE"))
            assertFalse(exported.contains("TOP_SECRET_XTT"))
            assertFalse(exported.contains("uid_888"))
            assertFalse(exported.contains("cookieHeader"))

            val dst = LocalStore(dstDir)
            val summary = LocalBackupManager.importFromJson(exported, dst)
            assertEquals(1, summary.historyCount)
            assertEquals(1, summary.favoritesCount)
            assertEquals(1, summary.dislikedSeriesCount)
            assertEquals(1, summary.dislikedTagsCount)

            assertEquals(2.5f, dst.settings.value.playbackSpeed, 0.01f)
            assertEquals(5, dst.settings.value.skipEndingSec)
            assertFalse(dst.settings.value.autoPipOnLeave)
            assertEquals(12, dst.getLastWatchEntry("9001")?.lastEpisodeIndex)
            assertTrue(dst.isFavorite("9001"))
            assertTrue("9999" in dst.feedPreferences.value.dislikedSeriesIds)
            assertTrue("狗血" in dst.feedPreferences.value.dislikedTags)
            assertTrue("逆袭" in dst.searchHistory.value)
            assertNull(dst.authSession.value)
        } finally {
            srcDir.deleteRecursively()
            dstDir.deleteRecursively()
        }
    }

    @Test
    fun sleepTimerUsesMonotonicClockAndTenSecondFadeOutCurve() {
        val fakeClock = AtomicLong(1_000L)
        val manager = SleepTimerManager(
            elapsedRealtimeProvider = { fakeClock.get() },
            tickIntervalMs = 20L,
            dispatcher = Dispatchers.Default
        )
        manager.setMode(SleepTimerMode.MIN_15) // end at 1_000 + 900_000 = 901_000
        assertEquals(1.0f, manager.state.value.volumeMultiplier, 0.001f)

        // Move to 5 seconds before expiry -> fade window should reduce volume near ~0.525
        fakeClock.set(896_000L)
        val midDeadline = System.currentTimeMillis() + 1_000L
        while (manager.state.value.volumeMultiplier > 0.7f && System.currentTimeMillis() < midDeadline) {
            Thread.sleep(25L)
        }
        val midVol = manager.state.value.volumeMultiplier
        assertTrue("Expected fade-out multiplier in 0.3..0.7, got $midVol", midVol in 0.3f..0.7f)

        // Move past end -> triggers pause and resets multiplier to 1.0f
        fakeClock.set(901_500L)
        val endDeadline = System.currentTimeMillis() + 1_000L
        while (manager.state.value.triggerCount == 0 && System.currentTimeMillis() < endDeadline) {
            Thread.sleep(25L)
        }
        assertEquals(1, manager.state.value.triggerCount)
        assertEquals(SleepTimerMode.OFF, manager.state.value.mode)
        assertEquals(1.0f, manager.state.value.volumeMultiplier, 0.001f)
    }

    @Test
    fun crashSanitizerRedactsCookiesTokensAndPhoneNumbers() {
        val raw = """
            Cookie: sessionid=abc123456; ttwid=xyz987
            x-tt-token: my_super_secret_token
            sessionid_ss=secret_ss_val&foo=bar
            user phone 13812345678 failed login +8613987654321
        """.trimIndent()
        val sanitized = CrashDiagnostics.sanitizeCrashText(raw)
        assertFalse(sanitized.contains("abc123456"))
        assertFalse(sanitized.contains("my_super_secret_token"))
        assertFalse(sanitized.contains("secret_ss_val"))
        assertFalse(sanitized.contains("13812345678"))
        assertFalse(sanitized.contains("13987654321"))
        assertTrue(sanitized.contains("<redacted>"))
        assertTrue(sanitized.contains("138****5678"))
        assertTrue(sanitized.contains("139****4321"))
    }

    @Test
    fun apiClientUpgradesImageHttpsAndParsesShortDramaUrlsSafely() {
        val dir = Files.createTempDirectory("api_helpers_test").toFile()
        try {
            val api = HongguoApiClient(
                httpClient = OkHttpClient(),
                ratingCacheFile = File(dir, "ratings.json"),
                deviceIdentityFile = File(dir, "dev.json")
            )
            assertEquals(
                "https://p3-sign.byteimg.com/img/test.jpg",
                api.compatibleCover("http://p3-sign.byteimg.com/img/test.jpg")
            )
            assertEquals("", api.compatibleCover("http://example.com/poster.jpg"))
            assertEquals("https://example.com/poster.jpg", api.compatibleCover("https://example.com/poster.jpg"))

            assertEquals("7481234567890", api.parseSeriesIdFromInput("7481234567890"))
            assertEquals(
                "7481234567890",
                api.parseSeriesIdFromInput("快看这部剧 https://m.hongguoduanju.com/player/7481234567890?from=share，超好看！")
            )
            assertEquals(
                "7481234567891",
                api.parseSeriesIdFromInput("https://www.hongguoduanju.com/detail?book_id=7481234567891")
            )
            assertNull(api.parseSeriesIdFromInput("https://evilhongguoduanju.com/player/7481234567890"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun qualityEvaluatorHandlesZeroFollowersAndFutureTimestampsNeutrality() {
        val report = DramaQualityEvaluator.evaluate(
            DramaQualityInput(
                episodeDiggs = List(20) { 500L },
                followedCount = 0L,
                seriesPlayCount = 100_000L,
                createTimeSec = 2_000_000_000L,
                nowSec = 1_700_000_000L
            )
        )
        assertNotNull(report)
        // Must not inflate density to 100 from 1L floor when followedCount == 0
        assertTrue(report!!.sInter in 49f..51f)
        assertEquals(-1, report.ageDays)
    }

    @Test
    fun sourceHardeningGuardrailsHoldAcrossMainSources() {
        val mainJavaDir = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
        assertNotNull("Could not locate app/src/main/java", mainJavaDir)

        val mp4File = File(mainJavaDir!!, "io/github/hongguo/mobile/core/Mp4CencDecryptor.kt")
        assertFalse("Mp4CencDecryptor must stream without .readBytes()", mp4File.readText().contains(".readBytes("))

        val cencEngineFile = File(mainJavaDir, "io/github/hongguo/mobile/core/CencStreamEngine.kt")
        assertFalse("CencStreamEngine must stream without .readBytes()", cencEngineFile.readText().contains(".readBytes("))

        val cencDsFile = File(mainJavaDir, "io/github/hongguo/mobile/player/StreamingCencDataSource.kt")
        assertFalse("StreamingCencDataSource must not buffer streams via .readBytes()", cencDsFile.readText().contains(".readBytes("))

        val cacheFile = File(mainJavaDir, "io/github/hongguo/mobile/player/MediaCacheManager.kt")
        assertFalse("MediaCacheManager must use suspend delay() instead of Thread.sleep()", cacheFile.readText().contains("Thread.sleep("))

        val fgsText = File(mainJavaDir, "io/github/hongguo/mobile/player/PlaybackForegroundService.kt").readText()
        assertTrue(
            "PlaybackForegroundService must promote foreground before stopping on startForegroundService path",
            fgsText.contains("promoteForegroundSafe(buildPlaceholderNotification())")
        )

        val loginText = File(mainJavaDir, "io/github/hongguo/mobile/ui/components/LoginDialogs.kt").readText()
        assertTrue("WebLoginDialog must dispose WebView with destroy()", loginText.contains(".destroy()"))
    }

    @Test
    fun shouldKeepPlaybackScreenOn_blocksWakeWhenPausedOrInactiveOrPipOrError() {
        assertTrue(
            shouldKeepPlaybackScreenOn(
                isActive = true,
                isPlaying = true,
                isBuffering = false,
                isUserPaused = false,
                hasError = false,
                isInPipMode = false
            )
        )
        assertTrue(
            shouldKeepPlaybackScreenOn(
                isActive = true,
                isPlaying = false,
                isBuffering = true,
                isUserPaused = false,
                hasError = false,
                isInPipMode = false
            )
        )
        assertFalse(
            shouldKeepPlaybackScreenOn(
                isActive = true,
                isPlaying = true,
                isBuffering = false,
                isUserPaused = true,
                hasError = false,
                isInPipMode = false
            )
        )
        assertFalse(
            shouldKeepPlaybackScreenOn(
                isActive = false,
                isPlaying = true,
                isBuffering = true,
                isUserPaused = false,
                hasError = false,
                isInPipMode = false
            )
        )
        assertFalse(
            shouldKeepPlaybackScreenOn(
                isActive = true,
                isPlaying = true,
                isBuffering = false,
                isUserPaused = false,
                hasError = true,
                isInPipMode = false
            )
        )
        assertFalse(
            shouldKeepPlaybackScreenOn(
                isActive = true,
                isPlaying = true,
                isBuffering = false,
                isUserPaused = false,
                hasError = false,
                isInPipMode = true
            )
        )
        assertFalse(
            shouldKeepPlaybackScreenOn(
                isActive = true,
                isPlaying = false,
                isBuffering = false,
                isUserPaused = false,
                hasError = false,
                isInPipMode = false
            )
        )
    }

    @Test
    fun screenWakeController_refCountsMultiplePlayersAndClearsCleanly() {
        val controller = ScreenWakeController()
        assertFalse(controller.keepScreenOn.value)

        controller.setActive("page_0", true)
        assertTrue(controller.keepScreenOn.value)

        controller.setActive("page_1", true)
        controller.setActive("page_0", false)
        assertTrue("Releasing page_0 while page_1 is active must keep wake active", controller.keepScreenOn.value)

        controller.setActive("page_1", false)
        assertFalse(controller.keepScreenOn.value)

        controller.setActive("page_2", true)
        assertTrue(controller.keepScreenOn.value)
        controller.clearAll()
        assertFalse(controller.keepScreenOn.value)
    }

    @Test
    fun playbackStabilitySourceGuardrails() {
        val mainJavaDir = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
        assertNotNull("Could not locate app/src/main/java", mainJavaDir)

        val vdpText = File(mainJavaDir!!, "io/github/hongguo/mobile/ui/components/VerticalDramaPlayer.kt").readText()
        assertFalse(
            "VerticalDramaPlayer must drive wake via ScreenWakeController/Window FLAG_KEEP_SCREEN_ON, not View.keepScreenOn = shouldKeepScreenOn or true",
            vdpText.contains("keepScreenOn = shouldKeepScreenOn") || vdpText.contains("keepScreenOn = true")
        )
        assertFalse(
            "VerticalDramaPlayer must not lock isUserPaused on transient AUDIO_FOCUS_LOSS",
            vdpText.contains("PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS")
        )
        assertFalse(
            "VerticalDramaPlayer must keep single-owner ExoPlayer without PlayerHandoffSlot",
            vdpText.contains("PlayerHandoffSlot") || vdpText.contains("HandedOffPlayer")
        )

        val homeText = File(mainJavaDir, "io/github/hongguo/mobile/ui/screens/HomeFeedScreen.kt").readText()
        assertTrue(
            "HomeFeedScreen VerticalPager must define stable item keys",
            homeText.contains("key = { idx -> state.feedItems.getOrNull(idx)?.seriesId ?: idx }")
        )

        val seriesText = File(mainJavaDir, "io/github/hongguo/mobile/ui/screens/DramaSeriesPlayerScreen.kt").readText()
        assertTrue(
            "DramaSeriesPlayerScreen VerticalPager must define stable item keys",
            seriesText.contains("key = { idx -> loadedDetail.episodes.getOrNull(idx)?.vid ?: idx }")
        )
        assertTrue(
            "DramaSeriesPlayerScreen must wire foreground preload yield gate",
            seriesText.contains("isForegroundSafeToPreload") && !seriesText.contains("isWarmStandby")
        )
        assertTrue(
            "HomeFeedScreen must wire foreground preload yield gate",
            homeText.contains("isForegroundSafeToPreload") && !homeText.contains("isWarmStandby")
        )

        val poolText = File(mainJavaDir, "io/github/hongguo/mobile/player/ExoPlayerPool.kt").readText()
        assertTrue(
            "ExoPlayerPool must use Media3 native AudioFocus handling in single-active-player mode",
            poolText.contains(".setAudioAttributes(MEDIA_AUDIO_ATTRIBUTES, true)") &&
                !poolText.contains("PlaybackAudioFocusController") &&
                !poolText.contains("setAcceptsDelayedFocusGain")
        )
        assertTrue(
            "VerticalDramaPlayer must stay single-active-player, cancel bg writers, keep samePreparedAsset guard, and support 3-zone fullscreen episode swipe",
            vdpText.contains("val shouldPrepare = isActive && activeSource != null") &&
                vdpText.contains("exoPlayer.setAudioAttributes(ExoPlayerPool.MEDIA_AUDIO_ATTRIBUTES, true)") &&
                vdpText.contains("samePreparedAsset") &&
                vdpText.contains("mediaCache.cancelBackgroundWriters(") &&
                vdpText.contains("resolveFullscreenVerticalZone(") &&
                !vdpText.contains("isWarmStandby") &&
                !vdpText.contains("HOT_STANDBY")
        )
        assertTrue(
            "DramaSeriesPlayerScreen must clear bgActiveEpisodeIdx on sheet jumps",
            seriesText.split("bgActiveEpisodeIdx = null").size >= 5
        )

        val mediaCacheText = File(mainJavaDir, "io/github/hongguo/mobile/player/MediaCacheManager.kt").readText()
        assertTrue(
            "MediaCacheManager must persist total content length on HTTP open, enable cache fragmentation, and gate encrypted stream heads on exo_len",
            mediaCacheText.contains("ContentMetadataMutations.setContentLength") &&
                mediaCacheText.contains("FLAG_ALLOW_CACHE_FRAGMENTATION") &&
                mediaCacheText.contains("isStreamHeadReady(") &&
                mediaCacheText.contains("probeAndPersistTotalLength(")
        )

        val cencDsText = File(mainJavaDir, "io/github/hongguo/mobile/player/StreamingCencDataSource.kt").readText()
        assertTrue(
            "StreamingCencDataSource must enable cache fragmentation and support recovering missing exo_len",
            cencDsText.contains("FLAG_ALLOW_CACHE_FRAGMENTATION") &&
                cencDsText.contains("recoverMissingLength")
        )

        val resLayoutDir = File(mainJavaDir.parentFile, "res/layout")
        val shutterXml = File(resLayoutDir, "player_texture_view.xml").readText()
        assertTrue(
            "player_texture_view.xml must keep transparent shutter background to avoid black flash",
            shutterXml.contains("""app:shutter_background_color="@android:color/transparent"""")
        )
    }
}
