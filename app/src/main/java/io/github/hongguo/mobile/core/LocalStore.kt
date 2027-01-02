// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class LocalStore(private val dir: File) {
    constructor(context: Context) : this(File(context.filesDir, "hongguo_store"))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fileLocks = ConcurrentHashMap<String, Any>()
    private val pendingFileWrites = ConcurrentHashMap<String, Job>()

    @Volatile
    private var historyWriteJob: Job? = null
    @Volatile
    private var seenWriteJob: Job? = null
    @Volatile
    private var warmWriteJob: Job? = null
    @Volatile
    private var resumeWriteJob: Job? = null

    init {
        ensureWritableDir(dir)
    }

    // Global files (shared across accounts)
    private val settingsFile = File(dir, "settings.json")
    private val authFile = File(dir, "auth_session.json")
    private val webGuestCookiesFile = File(dir, "web_guest_cookies.json")
    private val searchHistoryFile = File(dir, "search_history.json")

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<UserSettings> = _settings.asStateFlow()

    private val _authSession = MutableStateFlow(loadAuthSession())
    val authSession: StateFlow<AuthSession?> = _authSession.asStateFlow()

    private val _searchHistory = MutableStateFlow(loadList<String>(searchHistoryFile))
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()

    // Account-scoped directory and files
    @Volatile
    private var currentAccountKey: String = sanitizeAccountKey(_authSession.value?.profile?.userId)
    @Volatile
    private var accountDir: File = accountDirFor(currentAccountKey).also {
        ensureWritableDir(it)
        migrateLegacyAccountFilesIfNeeded(it)
    }

    @Volatile
    private var historyFile = File(accountDir, "watch_history.json")
    @Volatile
    private var favoritesFile = File(accountDir, "favorites.json")
    @Volatile
    private var feedPrefsFile = File(accountDir, "feed_preferences.json")
    @Volatile
    private var resumeFile = File(accountDir, "resume_playback.json")
    @Volatile
    private var offlinePinsFile = File(accountDir, "offline_pins.json")

    private val seenFeedStore = SeenFeedStore(
        file = File(accountDir, "seen_feed.json"),
        deferLoad = true
    )
    private val warmFeedStore = FeedWarmCacheStore(
        file = File(accountDir, "warm_feed_cache.json"),
        persistOnWrite = false
    )

    private val _seenFeedCount = MutableStateFlow(0)
    val seenFeedCount: StateFlow<Int> = _seenFeedCount.asStateFlow()

    private val _warmFeedCount = MutableStateFlow(warmFeedStore.size())
    val warmFeedCount: StateFlow<Int> = _warmFeedCount.asStateFlow()

    private val _history = MutableStateFlow(loadList<WatchHistoryEntry>(historyFile))
    val history: StateFlow<List<WatchHistoryEntry>> = _history.asStateFlow()

    private val _favorites = MutableStateFlow(loadList<FavoriteEntry>(favoritesFile))
    val favorites: StateFlow<List<FavoriteEntry>> = _favorites.asStateFlow()

    private val _feedPreferences = MutableStateFlow(loadFeedPreferences())
    val feedPreferences: StateFlow<FeedPreferences> = _feedPreferences.asStateFlow()

    private val _resumePlayback = MutableStateFlow(loadResumePlayback())
    val resumePlayback: StateFlow<ResumePlaybackState?> = _resumePlayback.asStateFlow()

    private val _offlinePins = MutableStateFlow(loadList<OfflinePinEntry>(offlinePinsFile))
    val offlinePins: StateFlow<List<OfflinePinEntry>> = _offlinePins.asStateFlow()

    init {
        ioScope.launch {
            seenFeedStore.ensureLoaded()
            _seenFeedCount.value = seenFeedStore.countActive()
        }
    }

    private fun sanitizeAccountKey(rawUserId: String?): String {
        val clean = rawUserId?.trim().orEmpty()
        if (clean.isEmpty()) return "guest"
        return clean.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    private fun accountDirFor(accountKey: String): File =
        File(File(dir, "accounts"), accountKey)

    private fun migrateLegacyAccountFilesIfNeeded(targetDir: File) {
        val accountFiles = listOf(
            "watch_history.json",
            "favorites.json",
            "feed_preferences.json",
            "resume_playback.json",
            "seen_feed.json",
            "warm_feed_cache.json"
        )
        for (name in accountFiles) {
            val legacy = File(dir, name)
            val target = File(targetDir, name)
            val legacySafe = SafeAtomicFile(legacy)
            val targetSafe = SafeAtomicFile(target)
            if (legacySafe.exists() && !targetSafe.exists()) {
                val raw = legacySafe.readTextOrNull()
                if (raw != null) {
                    runCatching {
                        targetSafe.writeText(raw)
                        legacySafe.delete()
                    }
                }
            }
        }
    }

    private fun lockFor(file: File): Any =
        fileLocks.computeIfAbsent(file.absolutePath) { Any() }

    private inline fun <reified T> loadList(file: File): List<T> {
        val raw = SafeAtomicFile(file).readTextOrNull() ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<T>>(raw)
        }.getOrDefault(emptyList())
    }

    private fun loadSettings(): UserSettings {
        val raw = SafeAtomicFile(settingsFile).readTextOrNull() ?: return UserSettings()
        return runCatching {
            val loaded = json.decodeFromString<UserSettings>(raw)
            if (!loaded.fitModeUserChosen && loaded.fitModeFill) {
                loaded.copy(fitModeFill = false)
            } else {
                loaded
            }
        }.getOrDefault(UserSettings())
    }

    private fun loadAuthSession(): AuthSession? {
        val stored = SafeAtomicFile(authFile).readTextOrNull() ?: return null
        val decrypted = AuthSecretCipher.decryptIfNeeded(stored) ?: return null
        return runCatching {
            json.decodeFromString<AuthSession>(decrypted)
        }.getOrNull()
    }

    private fun loadFeedPreferences(): FeedPreferences {
        val raw = SafeAtomicFile(feedPrefsFile).readTextOrNull() ?: return FeedPreferences()
        return runCatching {
            json.decodeFromString<FeedPreferences>(raw)
        }.getOrDefault(FeedPreferences())
    }

    private fun loadResumePlayback(): ResumePlaybackState? {
        val raw = SafeAtomicFile(resumeFile).readTextOrNull() ?: return null
        if (raw.isBlank()) return null
        return runCatching {
            json.decodeFromString<ResumePlaybackState>(raw)
        }.getOrNull()
    }

    private fun writeAtomicLocked(file: File, content: String) {
        synchronized(lockFor(file)) {
            SafeAtomicFile(file).writeText(content)
        }
    }

    private fun deleteAtomicLocked(file: File) {
        synchronized(lockFor(file)) {
            SafeAtomicFile(file).delete()
        }
    }

    private fun persistLatestAsync(file: File, snapshotProvider: () -> String?) {
        val key = file.absolutePath
        pendingFileWrites[key]?.cancel()
        val job = ioScope.launch {
            runCatching {
                synchronized(lockFor(file)) {
                    val content = snapshotProvider()
                    if (content == null) {
                        SafeAtomicFile(file).delete()
                    } else {
                        SafeAtomicFile(file).writeText(content)
                    }
                }
            }
        }
        pendingFileWrites[key] = job
    }

    private fun switchAccountScopeLocked(nextAccountKey: String) {
        if (currentAccountKey == nextAccountKey) return
        historyWriteJob?.cancel()
        historyWriteJob = null
        seenWriteJob?.cancel()
        seenWriteJob = null
        warmWriteJob?.cancel()
        warmWriteJob = null
        resumeWriteJob?.cancel()
        resumeWriteJob = null

        pendingFileWrites.remove(historyFile.absolutePath)?.cancel()
        pendingFileWrites.remove(resumeFile.absolutePath)?.cancel()
        writeAtomicLocked(historyFile, json.encodeToString(_history.value))
        val oldResume = _resumePlayback.value
        if (oldResume != null) {
            writeAtomicLocked(resumeFile, json.encodeToString(oldResume))
        } else {
            deleteAtomicLocked(resumeFile)
        }
        seenFeedStore.flush()
        warmFeedStore.flush()

        currentAccountKey = nextAccountKey
        accountDir = accountDirFor(nextAccountKey).also { ensureWritableDir(it) }
        historyFile = File(accountDir, "watch_history.json")
        favoritesFile = File(accountDir, "favorites.json")
        feedPrefsFile = File(accountDir, "feed_preferences.json")
        resumeFile = File(accountDir, "resume_playback.json")
        offlinePinsFile = File(accountDir, "offline_pins.json")

        _history.value = loadList(historyFile)
        _favorites.value = loadList(favoritesFile)
        _feedPreferences.value = loadFeedPreferences()
        _resumePlayback.value = loadResumePlayback()
        _offlinePins.value = loadList(offlinePinsFile)
        seenFeedStore.switchFile(File(accountDir, "seen_feed.json"))
        warmFeedStore.switchFile(File(accountDir, "warm_feed_cache.json"))
        _seenFeedCount.value = seenFeedStore.countActive()
        _warmFeedCount.value = warmFeedStore.size()
    }

    @Synchronized
    fun recordWatchProgress(
        seriesId: String,
        title: String,
        cover: String,
        totalEpisodes: Int,
        episodeIndex: Int,
        positionMs: Long,
        durationMs: Long
    ) {
        val entry = WatchHistoryEntry(
            seriesId = seriesId,
            title = title,
            cover = cover,
            totalEpisodes = totalEpisodes,
            lastEpisodeIndex = episodeIndex,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            updatedAt = System.currentTimeMillis()
        )
        val next = (listOf(entry) + _history.value.filter { it.seriesId != seriesId }).take(150)
        _history.value = next
        val targetFile = historyFile
        historyWriteJob?.cancel()
        historyWriteJob = ioScope.launch {
            delay(5000L)
            persistLatestAsync(targetFile) { json.encodeToString(_history.value) }
        }
    }

    @Synchronized
    fun flushWatchHistory() {
        historyWriteJob?.cancel()
        historyWriteJob = null
        val targetFile = historyFile
        val snapshot = json.encodeToString(_history.value)
        persistLatestAsync(targetFile) { snapshot }
    }

    fun getLastWatchEntry(seriesId: String): WatchHistoryEntry? =
        _history.value.firstOrNull { it.seriesId == seriesId }

    @Synchronized
    fun removeHistory(seriesId: String) {
        val next = _history.value.filter { it.seriesId != seriesId }
        _history.value = next
        historyWriteJob?.cancel()
        val targetFile = historyFile
        persistLatestAsync(targetFile) { json.encodeToString(_history.value) }
    }

    @Synchronized
    fun clearHistory() {
        if (_history.value.isEmpty()) return
        _history.value = emptyList()
        historyWriteJob?.cancel()
        val targetFile = historyFile
        persistLatestAsync(targetFile) { json.encodeToString(_history.value) }
    }

    @Synchronized
    fun restoreHistoryEntry(entry: WatchHistoryEntry) {
        val existing = _history.value.firstOrNull { it.seriesId == entry.seriesId }
        if (existing != null && existing.updatedAt >= entry.updatedAt) return
        val next = (listOf(entry) + _history.value.filter { it.seriesId != entry.seriesId })
            .sortedByDescending { it.updatedAt }
            .take(150)
        _history.value = next
        historyWriteJob?.cancel()
        val targetFile = historyFile
        persistLatestAsync(targetFile) { json.encodeToString(_history.value) }
    }

    @Synchronized
    fun toggleFavorite(detail: DramaSummary): Boolean {
        val exists = _favorites.value.any { it.seriesId == detail.seriesId }
        val next = if (exists) {
            _favorites.value.filter { it.seriesId != detail.seriesId }
        } else {
            listOf(
                FavoriteEntry(
                    seriesId = detail.seriesId,
                    title = detail.title,
                    cover = detail.cover,
                    totalEpisodes = detail.episodeCount,
                    description = detail.description,
                    lastKnownEpisodes = detail.episodeCount
                )
            ) + _favorites.value
        }
        _favorites.value = next
        val targetFile = favoritesFile
        persistLatestAsync(targetFile) { json.encodeToString(_favorites.value) }
        return !exists
    }

    @Synchronized
    fun markFavoriteUpdateChecked(
        seriesId: String,
        latestEpisodeCount: Int,
        checkedAtMs: Long = System.currentTimeMillis()
    ) {
        if (latestEpisodeCount <= 0) return
        var changed = false
        val next = _favorites.value.map { fav ->
            if (fav.seriesId != seriesId) {
                fav
            } else {
                val baseline = maxOf(fav.lastKnownEpisodes, fav.totalEpisodes)
                val hasNew = baseline > 0 && latestEpisodeCount > baseline
                changed = true
                fav.copy(
                    totalEpisodes = maxOf(fav.totalEpisodes, latestEpisodeCount),
                    lastKnownEpisodes = maxOf(fav.lastKnownEpisodes, fav.totalEpisodes),
                    hasNewUpdate = fav.hasNewUpdate || hasNew,
                    lastCheckedAtMs = checkedAtMs
                )
            }
        }
        if (changed) {
            _favorites.value = next
            val targetFile = favoritesFile
            persistLatestAsync(targetFile) { json.encodeToString(_favorites.value) }
        }
    }

    @Synchronized
    fun clearFavoriteNewBadge(seriesId: String) {
        var changed = false
        val next = _favorites.value.map { fav ->
            if (fav.seriesId == seriesId && (fav.hasNewUpdate || fav.lastKnownEpisodes < fav.totalEpisodes)) {
                changed = true
                fav.copy(
                    lastKnownEpisodes = maxOf(fav.lastKnownEpisodes, fav.totalEpisodes),
                    hasNewUpdate = false
                )
            } else {
                fav
            }
        }
        if (changed) {
            _favorites.value = next
            val targetFile = favoritesFile
            persistLatestAsync(targetFile) { json.encodeToString(_favorites.value) }
        }
    }

    fun isFavorite(seriesId: String): Boolean =
        _favorites.value.any { it.seriesId == seriesId }

    @Synchronized
    fun updateSettings(transform: (UserSettings) -> UserSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        persistLatestAsync(settingsFile) { json.encodeToString(_settings.value) }
    }

    @Synchronized
    fun saveAuthSession(session: AuthSession) {
        val nextKey = sanitizeAccountKey(session.profile.userId)
        _authSession.value = session
        val encoded = json.encodeToString(session)
        writeAtomicLocked(authFile, AuthSecretCipher.encryptIfAvailable(encoded))
        switchAccountScopeLocked(nextKey)
    }

    @Synchronized
    fun clearAuthSession() {
        _authSession.value = null
        pendingFileWrites.remove(authFile.absolutePath)?.cancel()
        deleteAtomicLocked(authFile)
        switchAccountScopeLocked("guest")
    }

    fun activeAccountKey(): String = currentAccountKey

    fun loadWebGuestCookies(): Map<String, String> {
        val raw = SafeAtomicFile(webGuestCookiesFile).readTextOrNull() ?: return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, String>>(raw)
        }.getOrDefault(emptyMap())
    }

    fun saveWebGuestCookies(cookies: Map<String, String>) {
        val clean = cookies.entries
            .mapNotNull { (k, v) ->
                val ck = k.trim()
                val cv = v.trim()
                if (ck.isEmpty() || cv.isEmpty()) null else ck to cv
            }
            .toMap()
        persistLatestAsync(webGuestCookiesFile) { json.encodeToString(clean) }
    }

    @Synchronized
    fun dislikeSeries(seriesId: String, recFilterInfo: String = "") {
        val cur = _feedPreferences.value
        val nextIds = (listOf(seriesId) + cur.dislikedSeriesIds.filter { it != seriesId }).take(500)
        val cleanFilter = recFilterInfo.trim()
        val nextFilters = if (cleanFilter.isNotEmpty()) {
            (listOf(cleanFilter) + cur.dislikedRecFilters.filter { it != cleanFilter }).take(100)
        } else {
            cur.dislikedRecFilters
        }
        val next = cur.copy(dislikedSeriesIds = nextIds, dislikedRecFilters = nextFilters)
        _feedPreferences.value = next
        val targetFile = feedPrefsFile
        persistLatestAsync(targetFile) { json.encodeToString(_feedPreferences.value) }
        removeWarmFeedEntry(seriesId)
    }

    @Synchronized
    fun undislikeSeries(seriesId: String, recFilterInfo: String = "") {
        val cur = _feedPreferences.value
        val nextIds = cur.dislikedSeriesIds.filter { it != seriesId }
        val cleanFilter = recFilterInfo.trim()
        val nextFilters = if (cleanFilter.isNotEmpty()) {
            cur.dislikedRecFilters.filter { it != cleanFilter }
        } else {
            cur.dislikedRecFilters
        }
        if (nextIds.size == cur.dislikedSeriesIds.size && nextFilters.size == cur.dislikedRecFilters.size) return
        val next = cur.copy(dislikedSeriesIds = nextIds, dislikedRecFilters = nextFilters)
        _feedPreferences.value = next
        val targetFile = feedPrefsFile
        persistLatestAsync(targetFile) { json.encodeToString(_feedPreferences.value) }
    }

    fun markFeedSeen(
        seriesId: String,
        recFilterInfo: String = "",
        feedEntryId: String = "",
        tier: String = SeenFeedStore.TIER_WATCHED
    ) {
        seenFeedStore.markSeen(
            seriesId = seriesId,
            recFilterInfo = recFilterInfo,
            feedEntryId = feedEntryId,
            tier = tier
        )
        _seenFeedCount.value = seenFeedStore.countActive()
        seenWriteJob?.cancel()
        seenWriteJob = ioScope.launch {
            delay(1_000L)
            seenFeedStore.flush()
        }
        removeWarmFeedEntry(seriesId)
    }

    private fun scheduleWarmFeedFlush() {
        warmWriteJob?.cancel()
        warmWriteJob = ioScope.launch {
            delay(500L)
            warmFeedStore.flush()
        }
    }

    fun flushWarmFeed() {
        warmWriteJob?.cancel()
        warmWriteJob = null
        ioScope.launch {
            warmFeedStore.flush()
        }
    }

    fun warmFeedEntriesSnapshot(): List<WarmFeedEntry> = warmFeedStore.entriesSnapshot()

    fun warmFeedSeriesIds(): Set<String> = warmFeedStore.seriesIdsSnapshot()

    fun warmProtectedCacheFilenames(): Set<String> {
        val base = warmFeedStore.protectedFilenames()
        val resume = _resumePlayback.value
        val resumeSet = if (resume != null && resume.vid.isNotBlank()) {
            base + "${resume.vid}_${resume.qualityKey}.mp4"
        } else {
            base
        }
        return resumeSet + offlinePinnedFilenames()
    }

    fun offlinePinnedFilenames(): Set<String> =
        _offlinePins.value.mapTo(HashSet()) { "${it.vid}_${it.qualityKey}.mp4" }

    @Synchronized
    fun addOfflinePins(entries: List<OfflinePinEntry>) {
        if (entries.isEmpty()) return
        val existingByKey = LinkedHashMap<String, OfflinePinEntry>()
        for (e in _offlinePins.value) {
            existingByKey["${e.vid}_${e.qualityKey}"] = e
        }
        for (e in entries) {
            if (e.vid.isNotBlank() && e.qualityKey.isNotBlank()) {
                existingByKey["${e.vid}_${e.qualityKey}"] = e
            }
        }
        _offlinePins.value = existingByKey.values.toList().takeLast(300)
        val targetFile = offlinePinsFile
        persistLatestAsync(targetFile) { json.encodeToString(_offlinePins.value) }
    }

    @Synchronized
    fun removeOfflinePinsForSeries(seriesId: String) {
        val next = _offlinePins.value.filter { it.seriesId != seriesId }
        if (next.size == _offlinePins.value.size) return
        _offlinePins.value = next
        val targetFile = offlinePinsFile
        persistLatestAsync(targetFile) { json.encodeToString(_offlinePins.value) }
    }

    @Synchronized
    fun clearOfflinePins() {
        if (_offlinePins.value.isEmpty()) return
        _offlinePins.value = emptyList()
        val targetFile = offlinePinsFile
        persistLatestAsync(targetFile) { json.encodeToString(_offlinePins.value) }
    }

    @Synchronized
    fun saveResumePlayback(state: ResumePlaybackState) {
        if (state.seriesId.isBlank() ||
            state.episodeIndex < 2 ||
            isSeriesCompleted(state.episodeIndex, state.totalEpisodes, state.positionMs, state.durationMs)
        ) {
            clearResumePlayback()
            return
        }
        _resumePlayback.value = state
        val targetFile = resumeFile
        resumeWriteJob?.cancel()
        resumeWriteJob = ioScope.launch {
            delay(2_000L)
            persistLatestAsync(targetFile) {
                _resumePlayback.value?.let { json.encodeToString(it) }
            }
        }
    }

    @Synchronized
    fun clearResumePlayback() {
        resumeWriteJob?.cancel()
        resumeWriteJob = null
        _resumePlayback.value = null
        val targetFile = resumeFile
        persistLatestAsync(targetFile) { null }
    }

    @Synchronized
    fun flushResumePlayback() {
        resumeWriteJob?.cancel()
        resumeWriteJob = null
        val targetFile = resumeFile
        val snapshot = _resumePlayback.value
        persistLatestAsync(targetFile) { snapshot?.let { json.encodeToString(it) } }
    }

    fun upsertWarmFeedEntry(entry: WarmFeedEntry) {
        val n = warmFeedStore.upsert(entry)
        _warmFeedCount.value = n
        scheduleWarmFeedFlush()
    }

    fun removeWarmFeedEntry(seriesId: String) {
        val n = warmFeedStore.remove(seriesId)
        _warmFeedCount.value = n
        scheduleWarmFeedFlush()
    }

    fun pruneWarmFeedEntries(
        excludedIds: Set<String>,
        isValid: (WarmFeedEntry) -> Boolean
    ): List<WarmFeedEntry> {
        val remaining = warmFeedStore.prune(excludedIds, isValid)
        _warmFeedCount.value = remaining.size
        scheduleWarmFeedFlush()
        return remaining
    }

    fun pruneWarmFeedEntriesForAccount(
        accountKey: String,
        excludedIds: Set<String>,
        maxAgeMs: Long = FeedWarmCacheStore.DEFAULT_TTL_MS,
        nowMs: Long = System.currentTimeMillis(),
        isValid: (WarmFeedEntry) -> Boolean
    ): List<WarmFeedEntry> {
        val remaining = warmFeedStore.pruneForAccount(
            accountKey = accountKey,
            excludedSeriesIds = excludedIds,
            maxAgeMs = maxAgeMs,
            nowMs = nowMs,
            isValid = isValid
        )
        _warmFeedCount.value = remaining.size
        scheduleWarmFeedFlush()
        return remaining
    }

    fun clearWarmFeedCache() {
        warmFeedStore.clear()
        _warmFeedCount.value = 0
        scheduleWarmFeedFlush()
    }

    fun flushSeenFeed() {
        seenWriteJob?.cancel()
        seenWriteJob = null
        ioScope.launch {
            seenFeedStore.flush()
        }
    }

    fun seenSeriesIdsSnapshot(): Set<String> = seenFeedStore.seenIdsSnapshot()

    fun activeSeenIds(nowMs: Long = System.currentTimeMillis()): Set<String> =
        seenFeedStore.seenIdsForExclusion(nowMs)

    fun activeSeenCount(nowMs: Long = System.currentTimeMillis()): Int =
        seenFeedStore.countActive(nowMs)

    fun recentSeenFeedEntryIds(limit: Int = 100): List<String> =
        seenFeedStore.recentFeedEntryIds(limit)

    fun recentSeenSeriesIds(limit: Int = 120): List<String> =
        seenFeedStore.recentSeriesIds(limit)

    fun recentSeenSeriesIdsWithinDays(
        days: Int = 7,
        nowMs: Long = System.currentTimeMillis()
    ): Set<String> = seenFeedStore.seenIdsForExclusion(nowMs)

    fun recentSeenCountWithinDays(
        days: Int = 7,
        nowMs: Long = System.currentTimeMillis()
    ): Int = seenFeedStore.countActive(nowMs)

    fun recentSeenSeriesIdsSnapshot(limit: Int = 120): Set<String> = seenFeedStore.recentSeenIdsSnapshot(limit)

    fun recentRecFilters(limit: Int = 30): List<String> = seenFeedStore.recentRecFilters(limit)

    fun clearSeenFeed() {
        seenFeedStore.clear()
        _seenFeedCount.value = 0
        seenWriteJob?.cancel()
        seenWriteJob = null
        ioScope.launch {
            seenFeedStore.flush()
        }
    }

    @Synchronized
    fun dislikeTag(tag: String) {
        val clean = tag.trim()
        if (clean.isEmpty()) return
        val cur = _feedPreferences.value
        val nextTags = (listOf(clean) + cur.dislikedTags.filter { it != clean }).take(50)
        val next = cur.copy(dislikedTags = nextTags)
        _feedPreferences.value = next
        val targetFile = feedPrefsFile
        persistLatestAsync(targetFile) { json.encodeToString(_feedPreferences.value) }
    }

    @Synchronized
    fun removeDislikedTag(tag: String) {
        val cur = _feedPreferences.value
        val nextTags = cur.dislikedTags.filter { it != tag }
        if (nextTags.size == cur.dislikedTags.size) return
        val next = cur.copy(dislikedTags = nextTags)
        _feedPreferences.value = next
        val targetFile = feedPrefsFile
        persistLatestAsync(targetFile) { json.encodeToString(_feedPreferences.value) }
    }

    @Synchronized
    fun clearDislikes() {
        val next = FeedPreferences()
        _feedPreferences.value = next
        val targetFile = feedPrefsFile
        persistLatestAsync(targetFile) { json.encodeToString(_feedPreferences.value) }
    }

    @Synchronized
    fun addSearchHistory(keyword: String) {
        val clean = keyword.trim()
        if (clean.isEmpty()) return
        val next = (listOf(clean) + _searchHistory.value.filter { it != clean }).take(15)
        _searchHistory.value = next
        persistLatestAsync(searchHistoryFile) { json.encodeToString(_searchHistory.value) }
    }

    @Synchronized
    fun removeSearchHistory(keyword: String) {
        val next = _searchHistory.value.filter { it != keyword }
        _searchHistory.value = next
        persistLatestAsync(searchHistoryFile) { json.encodeToString(_searchHistory.value) }
    }

    @Synchronized
    fun clearSearchHistory() {
        _searchHistory.value = emptyList()
        persistLatestAsync(searchHistoryFile) { json.encodeToString(_searchHistory.value) }
    }

    @Synchronized
    fun mergeRemoteHistory(remote: List<WatchHistoryEntry>) {
        if (remote.isEmpty()) return
        val merged = HashMap<String, WatchHistoryEntry>()
        for (item in _history.value) merged[item.seriesId] = item
        for (item in remote) {
            val existing = merged[item.seriesId]
            if (existing == null || item.updatedAt > existing.updatedAt) {
                merged[item.seriesId] = item
            }
        }
        val sorted = merged.values.sortedByDescending { it.updatedAt }.take(150)
        _history.value = sorted
        historyWriteJob?.cancel()
        val targetFile = historyFile
        persistLatestAsync(targetFile) { json.encodeToString(_history.value) }
    }

    @Synchronized
    fun mergeRemoteFavorites(remote: List<FavoriteEntry>) {
        if (remote.isEmpty()) return
        val existingIds = _favorites.value.mapTo(HashSet()) { it.seriesId }
        val additions = remote.filter { existingIds.add(it.seriesId) }
        if (additions.isEmpty()) return
        val next = (_favorites.value + additions).sortedByDescending { it.addedAt }
        _favorites.value = next
        val targetFile = favoritesFile
        persistLatestAsync(targetFile) { json.encodeToString(_favorites.value) }
    }

    @Synchronized
    fun mergeFeedPreferences(incoming: FeedPreferences) {
        val cur = _feedPreferences.value
        val mergedIds = (cur.dislikedSeriesIds + incoming.dislikedSeriesIds).distinct().take(500)
        val mergedTags = (cur.dislikedTags + incoming.dislikedTags).distinct().take(50)
        val mergedFilters = (cur.dislikedRecFilters + incoming.dislikedRecFilters).distinct().take(100)
        _feedPreferences.value = FeedPreferences(
            dislikedSeriesIds = mergedIds,
            dislikedTags = mergedTags,
            dislikedRecFilters = mergedFilters
        )
        val targetFile = feedPrefsFile
        persistLatestAsync(targetFile) { json.encodeToString(_feedPreferences.value) }
    }

    @Synchronized
    fun mergeSearchHistory(keywords: List<String>) {
        if (keywords.isEmpty()) return
        val merged = (_searchHistory.value + keywords.map { it.trim() }.filter { it.isNotEmpty() })
            .distinct()
            .take(15)
        _searchHistory.value = merged
        persistLatestAsync(searchHistoryFile) { json.encodeToString(_searchHistory.value) }
    }
}
