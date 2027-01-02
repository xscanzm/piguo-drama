// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import io.github.hongguo.mobile.player.ChannelFeedSession
import io.github.hongguo.mobile.player.HomeFeedSessionStore
import io.github.hongguo.mobile.player.shouldSoftRefreshFeedSession
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class WebFeedRecommendationTest {

    private fun readRequestBody(req: Request): String {
        val body = req.body ?: return ""
        val buf = Buffer()
        body.writeTo(buf)
        return buf.readUtf8()
    }

    private fun jsonResponse(
        req: Request,
        code: Int = 200,
        body: String,
        headers: Map<String, List<String>> = emptyMap()
    ): Response {
        val builder = Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "ERR")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
        for ((k, vs) in headers) {
            for (v in vs) {
                builder.addHeader(k, v)
            }
        }
        return builder.build()
    }

    private fun resolveRepoFile(relativeFromRoot: String): File {
        val direct = File(relativeFromRoot)
        if (direct.exists()) return direct
        val parent = File("..", relativeFromRoot)
        if (parent.exists()) return parent
        error("Cannot locate repo file: $relativeFromRoot")
    }

    @Test
    fun webFeedLifecycleHeadersChannelsGuestCookiesDeferredExposureAndConsumedId() {
        val savedCookies = mutableMapOf<String, String>()
        var bootstrapHits = 0
        val feedRequests = mutableListOf<Pair<Request, JSONObject>>()
        var authSession: AuthSession? = null

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val urlStr = req.url.toString()
                when {
                    urlStr == "https://hongguoduanju.com/?tab=feed" -> {
                        bootstrapHits++
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .addHeader("Set-Cookie", "ttwid=guest_ttwid_abc; Path=/; HttpOnly")
                            .body("<html>ok</html>".toResponseBody("text/html; charset=utf-8".toMediaType()))
                            .build()
                    }
                    urlStr == "https://hongguoduanju.com/api/home/feed" -> {
                        val payload = JSONObject(readRequestBody(req))
                        feedRequests.add(req to payload)
                        val action = payload.optString("action")
                        val ct = if (payload.has("content_type") && !payload.isNull("content_type")) {
                            payload.getInt("content_type")
                        } else {
                            0
                        }
                        val pageIdx = feedRequests.size
                        val respJson = JSONObject().apply {
                            put("error_code", "OK")
                            put("request_id", payload.optString("request_id"))
                            put("session_id", "sess_${ct}_$pageIdx")
                            put("has_more", true)
                            put("identity_version", if (req.header("Cookie")?.contains("sessionid=") == true) "user_v1" else "guest_v1")
                            put(
                                "items",
                                JSONArray().put(
                                    JSONObject().apply {
                                        put("entry_id", "entry_${ct}_$pageIdx")
                                        put("recommend_info", """{"rec":"$action"}""")
                                        put(
                                            "detail",
                                            JSONObject().apply {
                                                put("series_id", "7400000000000000${ct}$pageIdx")
                                                put("series_name", "推荐测试剧_${ct}_$pageIdx")
                                                put("series_cover", "https://p3-novel.byteimg.com/cover.jpg")
                                                put("series_intro", "剧情简介")
                                                put("episode_cnt", 60)
                                                put("episode_right_text", "全60集")
                                                put("tags", JSONArray().put("玄幻").put("逆袭"))
                                                put("vid_list", JSONArray().put("v1_obfuscated_token"))
                                            }
                                        )
                                    }
                                )
                            )
                        }.toString()
                        jsonResponse(req, 200, respJson)
                    }
                    else -> error("Unexpected HTTP URL in web feed test: $urlStr")
                }
            })
            .build()

        val api = HongguoApiClient(
            httpClient = client,
            authSessionProvider = { authSession },
            guestWebCookiesLoader = { savedCookies.toMap() },
            guestWebCookiesSaver = { savedCookies.clear(); savedCookies.putAll(it) }
        )

        runBlocking {
            // 1. Guest initial request on real-drama bootstraps ttwid and uses Chrome UA + count=20
            val page1 = api.fetchRecommendFeed("real-drama", page = 1, forceRefresh = false)
            assertEquals("web_feed", page1.source)
            assertEquals(1, bootstrapHits)
            assertEquals("guest_ttwid_abc", savedCookies["ttwid"])
            assertEquals(1, page1.items.size)
            val firstItem = page1.items.first()
            assertEquals("740000000000000011", firstItem.seriesId)
            assertEquals("entry_1_1", firstItem.feedEntryId)
            assertEquals("", firstItem.initialVid)

            val (req1, body1) = feedRequests[0]
            assertEquals(HongguoApiClient.WEB_FEED_CHROME_UA, req1.header("User-Agent"))
            assertEquals("https://hongguoduanju.com", req1.header("Origin"))
            assertEquals("https://hongguoduanju.com/?tab=feed", req1.header("Referer"))
            assertTrue(req1.header("Cookie").orEmpty().contains("ttwid=guest_ttwid_abc"))
            assertEquals("initial", body1.getString("action"))
            assertEquals(20, body1.getInt("count"))
            assertEquals(1, body1.getInt("content_type"))
            assertFalse(body1.has("shown_entry_ids"))

            // 2. Fetching alone must NOT mark shown_entry_ids; dwelling >= 1.5s does via recordFeedExposure
            val page2BeforeExpose = api.fetchRecommendFeed("real-drama", page = 2, forceRefresh = false)
            assertEquals(1, page2BeforeExpose.items.size)
            assertEquals(1, bootstrapHits) // ttwid cached, not re-bootstrapped
            val (_, body2) = feedRequests[1]
            assertEquals("load_more", body2.getString("action"))
            assertEquals("sess_1_1", body2.getString("session_id"))
            assertFalse(body2.has("shown_entry_ids"))

            // Record exposure and accumulate >= 180s playback (plus oversized seek ignored/clamped)
            api.recordFeedExposure("real-drama", firstItem.feedEntryId, firstItem.seriesId)
            api.consumptionTracker.recordPlaybackDelta(firstItem.seriesId, 60_000L) // clamped to 10s
            assertEquals(null, api.consumptionTracker.peekPendingConsumed("real-drama"))
            repeat(17) {
                api.consumptionTracker.recordPlaybackDelta(firstItem.seriesId, 10_000L)
            }
            assertNotNull(api.consumptionTracker.peekPendingConsumed("real-drama"))

            // 3. Refresh sends shown_entry_ids + immersive_consumed_entry_id and clears consumed after OK
            api.fetchRecommendFeed("real-drama", page = 1, forceRefresh = true)
            val (_, body3) = feedRequests[2]
            assertEquals("refresh", body3.getString("action"))
            assertEquals("entry_1_1", body3.getJSONArray("shown_entry_ids").getString(0))
            assertEquals("entry_1_1", body3.getString("immersive_consumed_entry_id"))
            assertEquals(null, api.consumptionTracker.peekPendingConsumed("real-drama"))

            // 4. Subsequent request does NOT repeat already-acknowledged immersive_consumed_entry_id
            api.fetchRecommendFeed("real-drama", page = 2, forceRefresh = false)
            assertFalse(feedRequests[3].second.has("immersive_consumed_entry_id"))

            // 5. Logged-in Cookie retains sessionid and appends cached ttwid when missing; cross-channel shares shown_entry_ids
            authSession = AuthSession(
                cookieHeader = "sessionid=logged_sess_999",
                profile = AccountProfile(userId = "u999", nickname = "周一")
            )
            api.fetchRecommendFeed("comic-drama", page = 1)
            api.fetchRecommendFeed("ai-drama", page = 1)

            val comicReq = feedRequests[4]
            assertEquals(3, comicReq.second.getInt("content_type"))
            assertTrue(comicReq.first.header("Cookie").orEmpty().contains("sessionid=logged_sess_999"))
            assertTrue(comicReq.first.header("Cookie").orEmpty().contains("ttwid=guest_ttwid_abc"))
            assertEquals("entry_1_1", comicReq.second.getJSONArray("shown_entry_ids").getString(0))
            assertEquals(4, feedRequests[5].second.getInt("content_type"))
        }
    }

    @Test
    fun hotDramaMix622InterleavesBuffersLeftoversAndParsesGenreArtStyle() {
        val callCounts = mutableMapOf<Int, Int>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val payload = JSONObject(readRequestBody(req))
                val ct = payload.getInt("content_type")
                val callNum = (callCounts[ct] ?: 0) + 1
                callCounts[ct] = callNum
                val itemCount = if (ct == 1) 12 else 10
                val arr = JSONArray()
                for (i in 1..itemCount) {
                    arr.put(
                        JSONObject().apply {
                            put("entry_id", "e_${ct}_${callNum}_$i")
                            put("genre", if (ct == 1) 203 else 205)
                            put("motion_comic_art_style", if (ct == 4) "1" else if (ct == 3) "0" else "")
                            put(
                                "detail",
                                JSONObject().apply {
                                    put("series_id", "8${ct}${callNum}${i.toString().padStart(2, '0')}")
                                    put("series_name", "混排剧_${ct}_${callNum}_$i")
                                    put("tags", JSONArray().put(if (ct == 1) "都市" else if (ct == 3) "玄幻" else "科幻"))
                                }
                            )
                        }
                    )
                }
                val resp = JSONObject().apply {
                    put("error_code", "OK")
                    put("session_id", "mix_sess")
                    put("has_more", true)
                    put("items", arr)
                }.toString()
                jsonResponse(req, 200, resp)
            })
            .build()

        val api = HongguoApiClient(
            httpClient = client,
            guestWebCookiesLoader = { mapOf("ttwid" to "cached_ttwid") }
        )

        runBlocking {
            val p1 = api.fetchRecommendFeed("hot-drama", page = 1, forceRefresh = true)
            assertEquals("web_feed_mix", p1.source)
            assertEquals(20, p1.items.size)
            assertEquals(12, p1.items.count { it.genreCode == 203 })
            assertEquals(4, p1.items.count { it.genreCode == 205 && it.artStyle == "0" })
            assertEquals(4, p1.items.count { it.genreCode == 205 && it.artStyle == "1" })
            assertEquals(1, callCounts[1])
            assertEquals(1, callCounts[3])
            assertEquals(1, callCounts[4])

            // Page 2 should reuse buffered comic/ai items without re-fetching ct=3 or ct=4
            val p2 = api.fetchRecommendFeed("hot-drama", page = 2, forceRefresh = false)
            assertEquals(20, p2.items.size)
            assertEquals(2, callCounts[1])
            assertEquals(1, callCounts[3])
            assertEquals(1, callCounts[4])
        }
    }

    @Test
    fun webFeedRetriesOnceOnSessionExpiredAndRethrowsRateLimitWithoutFallback() {
        val actionsSeen = mutableListOf<String>()
        var mode = "session_expired_once"

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url == "https://hongguoduanju.com/api/home/feed") {
                    val payload = JSONObject(readRequestBody(req))
                    val action = payload.getString("action")
                    actionsSeen.add(action)
                    when (mode) {
                        "session_expired_once" -> {
                            if (action == "load_more") {
                                jsonResponse(req, 200, """{"error_code":"SESSION_EXPIRED"}""")
                            } else {
                                jsonResponse(
                                    req,
                                    200,
                                    """{
                                      "error_code":"OK",
                                      "session_id":"fresh_sess_${actionsSeen.size}",
                                      "has_more":true,
                                      "items":[
                                        {"entry_id":"e1","detail":{"series_id":"7111111111","series_name":"恢复剧","tags":["奇幻"]}}
                                      ]
                                    }""".trimIndent()
                                )
                            }
                        }
                        "rate_limit" -> {
                            jsonResponse(
                                req,
                                429,
                                """{"error_code":"RATE_LIMITED"}""",
                                headers = mapOf("Retry-After" to listOf("17"))
                            )
                        }
                        else -> error("Unexpected mode: $mode")
                    }
                } else {
                    error("Must NOT fall back to $url during rate limit or recovery")
                }
            })
            .build()

        val api = HongguoApiClient(
            httpClient = client,
            guestWebCookiesLoader = { mapOf("ttwid" to "cached_ttwid") }
        )

        runBlocking {
            val p1 = api.fetchRecommendFeed("real-drama", page = 1)
            assertEquals(1, p1.items.size)
            val p2Recovered = api.fetchRecommendFeed("real-drama", page = 2)
            assertEquals(1, p2Recovered.items.size)
            assertEquals(listOf("initial", "load_more", "initial"), actionsSeen)

            mode = "rate_limit"
            var caught: WebFeedRateLimitException? = null
            try {
                api.fetchRecommendFeed("hot-drama", page = 1, forceRefresh = true)
            } catch (e: WebFeedRateLimitException) {
                caught = e
            }
            assertNotNull("Expected WebFeedRateLimitException", caught)
            assertEquals(17, caught!!.retryAfterSec)
        }
    }

    @Test
    fun webFeedNonRateLimitErrorFallsBackOnlyToAppWithFilterIdsAndSkipsContentType6() {
        val dir = Files.createTempDirectory("web_feed_fallback_test").toFile()
        try {
            val identityFile = dir.resolve("device_identity.json")
            identityFile.writeText(
                """{"deviceId":"1234567890123","iid":"9876543210987","cdid":"cdid-fallback"}""",
                StandardCharsets.UTF_8
            )
            var fallbackFilterIds = ""
            var hitCatalogRank = false

            val client = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val req = chain.request()
                    val url = req.url.toString()
                    when {
                        url == "https://hongguoduanju.com/api/home/feed" -> {
                            jsonResponse(req, 502, """{"error":"bad gateway"}""")
                        }
                        url.contains("/reading/bookapi/bookmall/cell/change/v1/") -> {
                            fallbackFilterIds = req.url.queryParameter("filter_ids").orEmpty()
                            val appJson = """
                                {
                                  "code": 0,
                                  "data": {
                                    "has_more": false,
                                    "next_offset": 12,
                                    "session_id": "app_fb_1",
                                    "cell_view": {
                                      "cell_data": [
                                        {
                                          "video_data": [
                                            {"series_id":"6600001","title":"有声小说误入","content_type":6},
                                            {"series_id":"6600002","title":"真实短剧Fallback","content_type":1,"vid":"7700002"}
                                          ]
                                        }
                                      ]
                                    }
                                  }
                                }
                            """.trimIndent()
                            jsonResponse(req, 200, appJson)
                        }
                        else -> {
                            hitCatalogRank = true
                            error("Static rank/catalog endpoint must not be called: $url")
                        }
                    }
                })
                .build()

            val api = HongguoApiClient(
                httpClient = client,
                deviceIdentityFile = identityFile,
                guestWebCookiesLoader = { mapOf("ttwid" to "cached_ttwid") }
            )
            api.recordFeedDislikeLocal("hot-drama", "", "999888")

            runBlocking {
                val res = api.fetchRecommendFeed("hot-drama", page = 1)
                assertEquals("app_fallback", res.source)
                assertFalse(hitCatalogRank)
                assertTrue(fallbackFilterIds.contains("999888"))
                assertEquals(listOf("6600002"), res.items.map { it.seriesId })
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun homeFeedPolicyAndSessionStoreTtlBehaveDeterministically() {
        assertEquals(1, HomeFeedPolicy.MAX_WARM_START_ITEMS)
        assertEquals(2, HomeFeedPolicy.MAX_QUALITY_EXTRA_PAGES)
        assertEquals(30, HomeFeedPolicy.RECENT_SEEN_WINDOW_DAYS)
        assertEquals(5, HomeFeedPolicy.FLASH_SEEN_WINDOW_DAYS)

        val qualityC = DramaQualityReport(
            score = 52f,
            grade = "C",
            episodeCount = 60,
            followedCount = 10_000L,
            seriesPlayCount = 100_000L,
            totalDiggCount = 1_200L,
            avgEpisodeDigg = 20L,
            storyRetention = 0.25f,
            diggPerFollow = 0.12f,
            isPending = false
        )
        val qualityA = qualityC.copy(grade = "A", score = 84f)
        val qualityPending = qualityC.copy(grade = "B", isPending = true)

        assertTrue(HomeFeedPolicy.matchesQualityFilter(null, "no_c"))
        assertTrue(HomeFeedPolicy.matchesQualityFilter(qualityPending, "no_c"))
        assertFalse(HomeFeedPolicy.matchesQualityFilter(qualityC, "no_c"))
        assertFalse(HomeFeedPolicy.matchesQualityFilter(qualityPending, "as_only"))
        assertTrue(HomeFeedPolicy.matchesQualityFilter(qualityA, "as_only"))

        val store = HomeFeedSessionStore()
        val now = 2_000_000_000_000L
        val baseSession = ChannelFeedSession(
            feedItems = listOf(DramaSummary("1", "剧1")),
            feedLoadedOnce = true,
            updatedAtMs = now - (19L * 60L * 1000L)
        )
        assertFalse(shouldSoftRefreshFeedSession(baseSession, nowMs = now))
        assertTrue(
            shouldSoftRefreshFeedSession(
                baseSession.copy(updatedAtMs = now - HomeFeedSessionStore.SESSION_SOFT_REFRESH_TTL_MS),
                nowMs = now
            )
        )

        store.updateChannel(0, baseSession)
        store.markTailSoftRefreshForAll()
        assertTrue(shouldSoftRefreshFeedSession(store.sessionFor(0)!!, nowMs = System.currentTimeMillis()))
    }

    @Test
    fun homeFeedPolicyDiversityRerankDedupsSeasonsAndRotatesPrimaryTags() {
        val candidates = listOf(
            DramaSummary("1", "流放边关第二季", displayTags = listOf("古装")),
            DramaSummary("2", "流放边关第三季", displayTags = listOf("古装")),
            DramaSummary("3", "霸总甜宠A", displayTags = listOf("甜宠")),
            DramaSummary("4", "霸总甜宠B", displayTags = listOf("甜宠")),
            DramaSummary("5", "玄幻修仙", displayTags = listOf("玄幻"))
        )
        val reranked = HomeFeedPolicy.rerankForDiversity(candidates, recentPrimaryTags = listOf("古装"))
        assertEquals(4, reranked.size) // Season 3 suppressed in same batch
        assertEquals(1, reranked.count { it.title.startsWith("流放边关") })
        // Must not start with recent tag "古装" or have adjacent identical primary tags
        assertFalse(HomeFeedPolicy.primaryDiversityKey(reranked.first()) == "古装")
        for (i in 0 until reranked.lastIndex) {
            val k1 = HomeFeedPolicy.primaryDiversityKey(reranked[i])
            val k2 = HomeFeedPolicy.primaryDiversityKey(reranked[i + 1])
            assertFalse("Adjacent duplicate tag $k1 at index $i", k1.isNotEmpty() && k1 == k2)
        }
    }

    @Test
    fun consumptionTrackerQueuesMultipleEntriesScopedByChannel() {
        val tracker = FeedConsumptionTracker(thresholdMs = 10_000L)
        tracker.registerFeedItem("s1", "e1", "real-drama")
        tracker.registerFeedItem("s2", "e2", "comic-drama")
        tracker.recordPlaybackDelta("s1", 10_000L)
        tracker.recordPlaybackDelta("s2", 10_000L)

        val tReal = tracker.peekPendingConsumed("real-drama")
        val tComic = tracker.peekPendingConsumed("comic-drama")
        assertEquals("e1", tReal?.entryId)
        assertEquals("e2", tComic?.entryId)
        tracker.acknowledgeConsumed(tReal)
        assertEquals(null, tracker.peekPendingConsumed("real-drama"))
        assertEquals("e2", tracker.peekPendingConsumed("comic-drama")?.entryId)
    }

    @Test
    fun mainSourceGuardrailsEnforceAnonymousDetailsAndNoStaticFeedFallbacks() {
        val mediaCacheSrc = resolveRepoFile("app/src/main/java/io/github/hongguo/mobile/player/MediaCacheManager.kt").readText()
        val homeFeedSrc = resolveRepoFile("app/src/main/java/io/github/hongguo/mobile/ui/screens/HomeFeedScreen.kt").readText()
        val apiClientSrc = resolveRepoFile("app/src/main/java/io/github/hongguo/mobile/core/HongguoApiClient.kt").readText()

        val callPattern = Regex("fetchSeriesDetail\\(([^)]*)\\)")
        for ((name, src) in listOf("MediaCacheManager.kt" to mediaCacheSrc, "HomeFeedScreen.kt" to homeFeedSrc)) {
            val matches = callPattern.findAll(src).toList()
            assertTrue("Expected fetchSeriesDetail calls in $name", matches.isNotEmpty())
            for (m in matches) {
                val args = m.groupValues[1]
                assertTrue(
                    "$name contains non-anonymous fetchSeriesDetail call: ${m.value}",
                    args.contains("anonymous = true")
                )
            }
        }

        assertFalse(apiClientSrc.contains("fetchSupplementRecommendFeed"))
        assertFalse(apiClientSrc.contains("fetchMallPlayletFeed"))
        assertFalse(apiClientSrc.contains("MALL_PLAYLET_FEED_API"))
        assertFalse(apiClientSrc.contains("seedRecFilters"))
        val recMethodBlock = apiClientSrc.substringAfter("suspend fun fetchRecommendFeed(")
            .substringBefore("fun recordFeedExposure(")
        assertFalse(recMethodBlock.contains("CatalogCategory."))
        assertFalse(recMethodBlock.contains("fetchCatalog("))
        assertFalse(homeFeedSrc.contains("applyFeedFilterAndSoftFallback"))
    }
}
