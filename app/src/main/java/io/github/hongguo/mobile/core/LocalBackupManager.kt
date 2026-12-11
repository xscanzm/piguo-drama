// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class LocalBackupSnapshot(
    val version: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val settings: UserSettings = UserSettings(),
    val history: List<WatchHistoryEntry> = emptyList(),
    val favorites: List<FavoriteEntry> = emptyList(),
    val feedPreferences: FeedPreferences = FeedPreferences(),
    val searchHistory: List<String> = emptyList()
)

data class BackupRestoreSummary(
    val historyCount: Int,
    val favoritesCount: Int,
    val dislikedSeriesCount: Int,
    val dislikedTagsCount: Int
)

object LocalBackupManager {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun exportToJson(store: LocalStore): String {
        val snapshot = LocalBackupSnapshot(
            version = 1,
            exportedAtMs = System.currentTimeMillis(),
            settings = store.settings.value,
            history = store.history.value,
            favorites = store.favorites.value,
            feedPreferences = store.feedPreferences.value,
            searchHistory = store.searchHistory.value
        )
        return json.encodeToString(snapshot)
    }

    fun importFromJson(rawJson: String, store: LocalStore): BackupRestoreSummary {
        val clean = rawJson.trim()
        require(clean.isNotEmpty()) { "备份文件为空" }
        val snapshot = runCatching {
            json.decodeFromString<LocalBackupSnapshot>(clean)
        }.getOrElse {
            throw IllegalArgumentException("备份文件格式无效，请选择皮果刷剧导出的 JSON 文件")
        }
        require(snapshot.version in 1..10) { "不支持的备份版本: ${snapshot.version}" }

        store.updateSettings { snapshot.settings }
        store.mergeRemoteHistory(snapshot.history)
        store.mergeRemoteFavorites(snapshot.favorites)
        store.mergeFeedPreferences(snapshot.feedPreferences)
        store.mergeSearchHistory(snapshot.searchHistory)

        return BackupRestoreSummary(
            historyCount = snapshot.history.size,
            favoritesCount = snapshot.favorites.size,
            dislikedSeriesCount = snapshot.feedPreferences.dislikedSeriesIds.size,
            dislikedTagsCount = snapshot.feedPreferences.dislikedTags.size
        )
    }
}
