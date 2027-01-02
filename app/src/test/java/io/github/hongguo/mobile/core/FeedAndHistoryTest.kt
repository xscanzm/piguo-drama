// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class FeedAndHistoryTest {

    @Test
    fun watchHistoryRequiresEpisode2OrExistingHistory() {
        assertFalse(shouldRecordWatchHistory(episodeIndex = 1, positionMs = 0L, alreadyInHistory = false))
        assertFalse(shouldRecordWatchHistory(episodeIndex = 1, positionMs = 45_000L, alreadyInHistory = false))
        assertTrue(shouldRecordWatchHistory(episodeIndex = 1, positionMs = 500L, alreadyInHistory = true))

        assertFalse(shouldRecordWatchHistory(episodeIndex = 2, positionMs = 2_999L, alreadyInHistory = false))
        assertTrue(shouldRecordWatchHistory(episodeIndex = 2, positionMs = 3_000L, alreadyInHistory = false))
        assertTrue(shouldRecordWatchHistory(episodeIndex = 5, positionMs = 4_000L, alreadyInHistory = false))
    }

    @Test
    fun homeFeedEndedActionAdvancesFromHighlightOrLastEpisodeCorrectly() {
        assertEquals(
            HomeFeedEndedAction.OpenNextEpisode(2),
            resolveHomeFeedEndedAction(currentEpisodeIndex = 1, totalEpisodes = 60, currentPage = 0, feedSize = 10)
        )
        assertEquals(
            HomeFeedEndedAction.OpenNextEpisode(5),
            resolveHomeFeedEndedAction(currentEpisodeIndex = 4, totalEpisodes = 60, currentPage = 1, feedSize = 10)
        )
        assertEquals(
            HomeFeedEndedAction.OpenNextEpisode(4),
            resolveHomeFeedEndedAction(currentEpisodeIndex = 3, totalEpisodes = 0, currentPage = 0, feedSize = 10)
        )
        assertEquals(
            HomeFeedEndedAction.AdvanceFeedPage(3),
            resolveHomeFeedEndedAction(currentEpisodeIndex = 60, totalEpisodes = 60, currentPage = 2, feedSize = 10)
        )
        assertEquals(
            HomeFeedEndedAction.None,
            resolveHomeFeedEndedAction(currentEpisodeIndex = 60, totalEpisodes = 60, currentPage = 9, feedSize = 10)
        )
    }

    @Test
    fun seenFeedStorePersistsLruEvictsAndClears() {
        val dir = Files.createTempDirectory("seen_feed_test").toFile()
        try {
            val file = dir.resolve("seen_feed.json")
            val store = SeenFeedStore(file, maxEntries = 3)

            store.markSeen("1001", """{"series_id":"1001"}""", nowMs = 100L)
            store.markSeen("1002", """{"series_id":"1002"}""", nowMs = 200L)
            store.markSeen("1003", "", nowMs = 300L)
            // Promote 1001 and keep its non-blank recFilterInfo
            store.markSeen("1001", "", nowMs = 400L)
            // Adding 1004 should evict 1002 (oldest remaining)
            val count = store.markSeen("1004", """{"series_id":"1004"}""", nowMs = 500L)
            assertEquals(3, count)

            val ids = store.seenIdsSnapshot()
            assertEquals(setOf("1001", "1003", "1004"), ids)
            assertEquals(
                listOf("""{"series_id":"1004"}""", """{"series_id":"1001"}"""),
                store.recentRecFilters(10)
            )

            store.flush()
            val reloaded = SeenFeedStore(file, maxEntries = 3)
            assertEquals(setOf("1001", "1003", "1004"), reloaded.seenIdsSnapshot())
            assertEquals(
                listOf("""{"series_id":"1004"}""", """{"series_id":"1001"}"""),
                reloaded.recentRecFilters(10)
            )

            reloaded.clear()
            assertEquals(0, reloaded.size())
            reloaded.flush()

            val afterClear = SeenFeedStore(file, maxEntries = 3)
            assertEquals(0, afterClear.size())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun deviceRegistrarLoadsPersistedIdentityWithoutNetworkAndIgnoresCorruptFile() {
        val dir = Files.createTempDirectory("device_id_test").toFile()
        try {
            val validFile = dir.resolve("device_identity.json")
            validFile.writeText(
                """{"deviceId":"1234567890123","iid":"9876543210987","cdid":"cdid-abc-123"}""",
                StandardCharsets.UTF_8
            )
            var networkCalled = false
            val offlineClient = OkHttpClient.Builder()
                .addInterceptor(Interceptor {
                    networkCalled = true
                    throw IOException("Network disabled in unit test")
                })
                .build()

            val registrar = DeviceRegistrar(offlineClient, validFile)
            val loaded = runBlocking { registrar.getOrRegister() }
            assertFalse("Expected persisted identity to avoid network registration", networkCalled)
            assertEquals("1234567890123", loaded.deviceId)
            assertEquals("9876543210987", loaded.iid)
            assertEquals("cdid-abc-123", loaded.cdid)

            // Corrupted or zeroed file must not crash construction and must fail cleanly on offline register
            val corruptFile = dir.resolve("corrupt_identity.json")
            corruptFile.writeText("""{"deviceId":"0","iid":"0","cdid":""}""", StandardCharsets.UTF_8)
            val corruptRegistrar = DeviceRegistrar(offlineClient, corruptFile)
            var threw = false
            try {
                runBlocking { corruptRegistrar.getOrRegister(bypassCooldown = true) }
            } catch (_: Exception) {
                threw = true
            }
            assertTrue("Expected corrupt identity not to be accepted as cached", threw)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun seenFeedStoreSevenDayWindowCountsAndFiltersAccurately() {
        val dir = Files.createTempDirectory("seen_feed_7d_test").toFile()
        try {
            val file = dir.resolve("seen_feed.json")
            val store = SeenFeedStore(file, maxEntries = 100)
            val now = 1_700_000_000_000L
            val dayMs = 24L * 60L * 60L * 1000L

            store.markSeen("s_old", nowMs = now - 8L * dayMs)
            store.markSeen("s_edge", nowMs = now - 7L * dayMs)
            store.markSeen("s_fresh1", nowMs = now - 2L * dayMs)
            store.markSeen("s_fresh2", nowMs = now)
            store.flush()

            assertEquals(4, store.size())
            assertEquals(setOf("s_edge", "s_fresh1", "s_fresh2"), store.seenIdsWithin(nowMs = now))
            assertEquals(3, store.countWithin(nowMs = now))

            val reloaded = SeenFeedStore(file, maxEntries = 100)
            assertEquals(setOf("s_edge", "s_fresh1", "s_fresh2"), reloaded.seenIdsWithin(nowMs = now))
            assertEquals(3, reloaded.countWithin(nowMs = now))

            reloaded.clear()
            assertEquals(0, reloaded.countWithin(nowMs = now))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun seenFeedStoreTieredWindowsUpgradeOnlyAndPersistFeedEntryId() {
        val dir = Files.createTempDirectory("seen_feed_tiered_test").toFile()
        try {
            val file = dir.resolve("seen_feed.json")
            // Legacy JSON without feedEntryId/tier should decode cleanly and behave as watched (30d)
            val now = 1_800_000_000_000L
            val dayMs = 24L * 60L * 60L * 1000L
            file.writeText(
                """[{"seriesId":"legacy_fresh","seenAt":${now - 20L * dayMs}},{"seriesId":"legacy_old","seenAt":${now - 35L * dayMs}}]""",
                StandardCharsets.UTF_8
            )
            val store = SeenFeedStore(file, maxEntries = 100)
            store.markSeen("flash_in", feedEntryId = "ef1", tier = SeenFeedStore.TIER_FLASH, nowMs = now - 4L * dayMs)
            store.markSeen("flash_out", feedEntryId = "ef2", tier = SeenFeedStore.TIER_FLASH, nowMs = now - 6L * dayMs)
            store.markSeen("watched_in", feedEntryId = "ew1", tier = SeenFeedStore.TIER_WATCHED, nowMs = now - 25L * dayMs)
            store.markSeen("completed_old", feedEntryId = "ec1", tier = SeenFeedStore.TIER_COMPLETED, nowMs = now - 90L * dayMs)
            // Attempt downgrade completed -> flash must be ignored
            store.markSeen("completed_old", feedEntryId = "", tier = SeenFeedStore.TIER_FLASH, nowMs = now - 10L * dayMs)
            store.flush()

            val reloaded = SeenFeedStore(file, maxEntries = 100)
            val active = reloaded.seenIdsForExclusion(nowMs = now)
            assertEquals(setOf("legacy_fresh", "flash_in", "watched_in", "completed_old"), active)
            assertEquals(4, reloaded.countActive(nowMs = now))
            assertTrue(reloaded.recentFeedEntryIds(10).containsAll(listOf("ef1", "ew1", "ec1")))
            assertTrue(reloaded.recentSeriesIds(10).contains("completed_old"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun videoViewportPreservesAspectRatioInFitAndCropModes() {
        // 9:16 portrait video (1080x1920) inside 20:9 phone container (1440x2950)
        val fitPortrait = computeVideoViewportSize(
            containerW = 1440f,
            containerH = 2950f,
            videoW = 1080,
            videoH = 1920,
            pixelRatio = 1f,
            cropToFill = false
        )
        assertEquals(1440f, fitPortrait.widthPx, 0.5f)
        assertEquals(2560f, fitPortrait.heightPx, 0.5f)

        val cropPortrait = computeVideoViewportSize(
            containerW = 1440f,
            containerH = 2950f,
            videoW = 1080,
            videoH = 1920,
            pixelRatio = 1f,
            cropToFill = true
        )
        assertEquals(2950f, cropPortrait.heightPx, 0.5f)
        assertEquals(2950f * (1080f / 1920f), cropPortrait.widthPx, 0.5f)

        // 16:9 landscape video (1920x1080) inside 20:9 phone container (1440x2950)
        val fitLandscape = computeVideoViewportSize(
            containerW = 1440f,
            containerH = 2950f,
            videoW = 1920,
            videoH = 1080,
            pixelRatio = 1f,
            cropToFill = false
        )
        assertEquals(1440f, fitLandscape.widthPx, 0.5f)
        assertEquals(810f, fitLandscape.heightPx, 0.5f)
    }
}
