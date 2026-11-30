// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import io.github.hongguo.mobile.ui.components.formatDownloadProgressText
import io.github.hongguo.mobile.ui.components.formatTransferSpeed
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AppUpdateAndWarmCacheTest {

    @Test
    fun semVerCompareHandlesPrefixesMultiDigitSegmentsAndSuffixes() {
        assertEquals("1.1.1", AppUpdateChecker.normalizeVersion("v1.1.1"))
        assertEquals("1.2.0", AppUpdateChecker.normalizeVersion("V1.2.0-beta.1+build7"))

        assertTrue(AppUpdateChecker.isNewerVersion("v1.2.0", "1.1.1"))
        assertTrue(AppUpdateChecker.isNewerVersion("1.10.0", "1.2.0"))
        assertTrue(AppUpdateChecker.isNewerVersion("2.0", "1.9.9"))
        assertFalse(AppUpdateChecker.isNewerVersion("v1.1.1", "1.1.1"))
        assertFalse(AppUpdateChecker.isNewerVersion("1.1.0", "1.1.1"))
        assertEquals(0, AppUpdateChecker.compareSemVer("1.2", "1.2.0"))
    }

    @Test
    fun githubReleaseJsonPicksPreferredApkAssetOrDeterministicFallback() {
        val fullJson = """
            {
              "tag_name": "v1.2.0",
              "name": "皮果刷剧 v1.2.0",
              "body": "- 新增应用内更新\n- 冷启动预缓存 10 个视频",
              "html_url": "https://github.com/xscanzm/piguo-drama/releases/tag/v1.2.0",
              "published_at": "2026-11-21T15:00:00Z",
              "assets": [
                {
                  "name": "checksums.txt",
                  "size": 128,
                  "browser_download_url": "https://github.com/xscanzm/piguo-drama/releases/download/v1.2.0/checksums.txt"
                },
                {
                  "name": "other-build.apk",
                  "size": 4100000,
                  "browser_download_url": "https://github.com/xscanzm/piguo-drama/releases/download/v1.2.0/other-build.apk"
                },
                {
                  "name": "app-release.apk",
                  "size": 3890123,
                  "browser_download_url": "https://github.com/xscanzm/piguo-drama/releases/download/v1.2.0/app-release.apk"
                }
              ]
            }
        """.trimIndent()
        val parsed = AppUpdateChecker.parseGithubReleaseJson(fullJson)
        assertNotNull(parsed)
        assertEquals("v1.2.0", parsed!!.tagName)
        assertEquals("1.2.0", parsed.versionName)
        assertEquals(3890123L, parsed.assetSizeBytes)
        assertEquals(
            "https://github.com/xscanzm/piguo-drama/releases/download/v1.2.0/app-release.apk",
            parsed.downloadUrl
        )

        val fallbackApkJson = """
            {
              "tag_name": "v1.2.1",
              "assets": [
                {
                  "name": "piguo-universal.apk",
                  "size": 4000000,
                  "browser_download_url": "https://github.com/xscanzm/piguo-drama/releases/download/v1.2.1/piguo-universal.apk"
                }
              ]
            }
        """.trimIndent()
        val parsedFallback = AppUpdateChecker.parseGithubReleaseJson(fallbackApkJson)
        assertNotNull(parsedFallback)
        assertEquals(
            "https://github.com/xscanzm/piguo-drama/releases/download/v1.2.1/piguo-universal.apk",
            parsedFallback!!.downloadUrl
        )

        val noAssetsJson = """{"tag_name": "v1.3.0", "assets": []}"""
        val parsedNoAssets = AppUpdateChecker.parseGithubReleaseJson(noAssetsJson)
        assertNotNull(parsedNoAssets)
        assertEquals(
            "https://github.com/xscanzm/piguo-drama/releases/download/v1.3.0/app-release.apk",
            parsedNoAssets!!.downloadUrl
        )

        assertNull(AppUpdateChecker.parseGithubReleaseJson("not-json"))
        assertNull(AppUpdateChecker.parseGithubReleaseJson("""{"name":"no tag"}"""))
    }

    @Test
    fun redirectLocationParsesReleaseTagDeterministically() {
        val parsed = AppUpdateChecker.parseRedirectLocationToRelease(
            "https://github.com/xscanzm/piguo-drama/releases/tag/v1.2.5"
        )
        assertNotNull(parsed)
        assertEquals("v1.2.5", parsed!!.tagName)
        assertEquals("1.2.5", parsed.versionName)
        assertEquals(
            "https://github.com/xscanzm/piguo-drama/releases/download/v1.2.5/app-release.apk",
            parsed.downloadUrl
        )
        assertEquals("https://github.com/xscanzm/piguo-drama/releases/tag/v1.2.5", parsed.htmlUrl)

        val relative = AppUpdateChecker.parseRedirectLocationToRelease("/xscanzm/piguo-drama/releases/tag/v1.4.0?from=latest")
        assertNotNull(relative)
        assertEquals("1.4.0", relative!!.versionName)
        assertEquals("https://github.com/xscanzm/piguo-drama/releases/tag/v1.4.0", relative.htmlUrl)

        assertNull(AppUpdateChecker.parseRedirectLocationToRelease("https://github.com/xscanzm/piguo-drama"))

        val htmlMatch = AppUpdateChecker.parseTagFromHtmlOrUrl(
            """<a href="https://github.com/xscanzm/piguo-drama/releases/tag/v1.3.2">v1.3.2</a>"""
        )
        assertNotNull(htmlMatch)
        assertEquals("v1.3.2", htmlMatch!!.tagName)
        assertEquals("1.3.2", htmlMatch.versionName)
    }

    @Test
    fun buildDownloadCandidatesIncludesDirectAndMirrorsForGithubOnly() {
        val ghUrl = "https://github.com/xscanzm/piguo-drama/releases/download/v1.2.1/app-release.apk"
        val candidates = AppUpdateChecker.buildDownloadCandidates(ghUrl)
        assertEquals(1 + GITHUB_MIRROR_CHANNELS.size, candidates.size)
        assertEquals("GitHub 直连" to ghUrl, candidates[0])
        assertEquals("https://gh-proxy.org/$ghUrl", candidates[1].second)

        val cdnUrl = "https://cdn.example.com/app-release.apk"
        assertEquals(listOf("GitHub 直连" to cdnUrl), AppUpdateChecker.buildDownloadCandidates(cdnUrl))
    }

    @Test
    fun feedWarmCacheStorePersistsDedupesEvictsPrunesAndClears() {
        val dir = Files.createTempDirectory("warm_feed_test").toFile()
        try {
            assertEquals(2, FeedWarmCacheStore.DEFAULT_MAX_ENTRIES)
            assertEquals(4L * 60L * 60L * 1000L, FeedWarmCacheStore.DEFAULT_TTL_MS)

            val file = dir.resolve("warm_feed_cache.json")
            val store = FeedWarmCacheStore(file, maxEntries = 3)
            val now = 1_700_000_000_000L

            fun entry(
                sid: String,
                vid: String,
                q: String = "auto",
                accountKey: String = "u1",
                cachedAt: Long = now
            ) = WarmFeedEntry(
                summary = DramaSummary(seriesId = sid, title = "短剧$sid", initialVid = vid),
                vid = vid,
                episodeIndex = 1,
                qualityKey = q,
                cachedAt = cachedAt,
                accountKey = accountKey
            )

            store.upsert(entry("s1", "v1"))
            store.upsert(entry("s2", "v2"))
            store.upsert(entry("s2", "v2_new")) // dedup overwrite
            store.upsert(entry("s3", "v3", q = "720p"))
            // Adding s4 exceeds maxEntries=3 -> evicts oldest (s1)
            val count = store.upsert(entry("s4", "v4"))
            assertEquals(3, count)
            assertEquals(setOf("s2", "s3", "s4"), store.seriesIdsSnapshot())
            assertEquals(
                setOf("v2_new_auto.mp4", "v3_720p.mp4", "v4_auto.mp4"),
                store.protectedFilenames()
            )

            // Reload from disk with maxEntries=3 verified
            val reloaded = FeedWarmCacheStore(file, maxEntries = 3)
            assertEquals(3, reloaded.size())
            assertEquals(setOf("s2", "s3", "s4"), reloaded.seriesIdsSnapshot())

            // Account isolation + 4h TTL prune with sufficient capacity to hold test cases
            val pruneStore = FeedWarmCacheStore(file, maxEntries = 10)
            pruneStore.upsert(entry("s_legacy", "v_leg", accountKey = "", cachedAt = now))
            pruneStore.upsert(entry("s_other_acct", "v_oth", accountKey = "u2", cachedAt = now))
            pruneStore.upsert(entry("s_expired", "v_exp", accountKey = "u1", cachedAt = now - FeedWarmCacheStore.DEFAULT_TTL_MS - 1L))
            val acctRemaining = pruneStore.pruneForAccount(
                accountKey = "u1",
                excludedSeriesIds = setOf("s2"),
                nowMs = now
            ) { it.summary.seriesId != "s4" }
            assertEquals(listOf("s3"), acctRemaining.map { it.summary.seriesId })
            assertEquals(1, pruneStore.size())

            // Remove & clear
            assertEquals(0, pruneStore.remove("s3"))
            pruneStore.upsert(entry("s5", "v5"))
            pruneStore.clear()
            assertEquals(0, pruneStore.size())
            assertEquals(0, FeedWarmCacheStore(file, maxEntries = 3).size())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun updateDialogProgressFormattingNeverThrowsOnPercentOrDynamicLabels() {
        val info = AppUpdateInfo(
            tagName = "v1.2.4",
            versionName = "1.2.4",
            title = "皮果刷剧 v1.2.4",
            releaseNotes = "",
            downloadUrl = "https://github.com/xscanzm/piguo-drama/releases/download/v1.2.4/app-release.apk",
            htmlUrl = "https://github.com/xscanzm/piguo-drama/releases/tag/v1.2.4",
            assetSizeBytes = 3_894_745L
        )

        val connecting = UpdateStatus.Downloading(
            info = info,
            downloadedBytes = 0L,
            totalBytes = info.assetSizeBytes,
            channelLabel = "正在连接 加速线路 1...",
            speedBytesPerSec = 0L,
            connecting = true
        )
        assertEquals("正在连接 加速线路 1...", formatDownloadProgressText(connecting))

        val partial = UpdateStatus.Downloading(
            info = info,
            downloadedBytes = 1_572_864L,
            totalBytes = 3_894_745L,
            channelLabel = "加速线路 1",
            speedBytesPerSec = 512L * 1024L,
            connecting = false
        )
        val partialText = formatDownloadProgressText(partial)
        assertTrue(partialText.contains("加速线路 1"))
        assertTrue(partialText.contains("(40%)"))
        assertTrue(partialText.contains("512 KB/s"))

        val done = UpdateStatus.Downloading(
            info = info,
            downloadedBytes = 3_894_745L,
            totalBytes = 3_894_745L,
            channelLabel = "GitHub 直连",
            speedBytesPerSec = 2L * 1024L * 1024L,
            connecting = false
        )
        val doneText = formatDownloadProgressText(done)
        assertTrue(doneText.contains("(100%)"))
        assertTrue(doneText.contains("2.0 MB/s"))

        val unknownTotal = UpdateStatus.Downloading(
            info = info,
            downloadedBytes = 1_048_576L,
            totalBytes = 0L,
            channelLabel = "节点 100%",
            speedBytesPerSec = 256L * 1024L,
            connecting = false
        )
        val unknownText = formatDownloadProgressText(unknownTotal)
        assertTrue(unknownText.contains("节点 100%"))
        assertTrue(unknownText.contains("已下载 1.00 MB"))
        assertEquals(" · 1 KB/s", formatTransferSpeed(10L))
    }

    @Test
    fun openOutputStreamEnsuringParentRecreatesDeletedCacheDirectory() {
        val root = Files.createTempDirectory("update_dir_guard").toFile()
        try {
            val updatesDir = File(root, "cache/updates")
            updatesDir.mkdirs()
            assertTrue(updatesDir.isDirectory)

            // Simulate ROM/system cache cleaner deleting cache/updates while the app is still running
            assertTrue(updatesDir.deleteRecursively())
            assertFalse(updatesDir.exists())

            val partApk = File(updatesDir, "piguo-drama-v1.5.2.part.apk")
            val payload = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3, 4)
            partApk.openOutputStreamEnsuringParent().use { it.write(payload) }

            assertTrue(updatesDir.isDirectory)
            assertTrue(partApk.isFile)
            assertArrayEquals(payload, partApk.readBytes())

            // Simulate a stray file occupying the directory path
            assertTrue(updatesDir.deleteRecursively())
            updatesDir.parentFile?.mkdirs()
            updatesDir.writeText("stray-file")
            assertTrue(updatesDir.isFile)

            partApk.openOutputStreamEnsuringParent().use { it.write(payload) }
            assertTrue(updatesDir.isDirectory)
            assertArrayEquals(payload, partApk.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun allMainSourceDirectFileOutputStreamsEnsureParentDirectory() {
        val mainJavaDir = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
        assertNotNull("Could not locate app/src/main/java directory", mainJavaDir)

        val forbiddenOutputStream = Regex("""\.outputStream\s*\(""")
        val forbiddenFileOutputStream = Regex("""\bFileOutputStream\s*\(""")
        val violations = mutableListOf<String>()

        mainJavaDir!!.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "FileStorageHelpers.kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { idx, rawLine ->
                    val codeLine = rawLine.substringBefore("//")
                    if (forbiddenOutputStream.containsMatchIn(codeLine) || forbiddenFileOutputStream.containsMatchIn(codeLine)) {
                        violations.add("${file.path}:${idx + 1}: ${rawLine.trim()}")
                    }
                }
            }

        assertTrue(
            "Direct File.outputStream() or FileOutputStream(...) calls risk ENOENT when Android cache subdirs are cleaned at runtime; " +
                "use File.openOutputStreamEnsuringParent() from FileStorageHelpers.kt instead:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }
}
