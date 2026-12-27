// SPDX-License-Identifier: GPL-3.0-only
import PiguoCore
import SwiftUI

struct LibraryView: View {
    let onOpenSeries: (DramaSummary, Int, Int64) -> Void

    @EnvironmentObject private var localStore: LocalStore
    @EnvironmentObject private var accountManager: AccountManager

    @State private var mode = 0 // 0 = 追剧, 1 = 历史
    @State private var query = ""

    private var filteredFavorites: [FavoriteEntry] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        return q.isEmpty ? localStore.favorites : localStore.favorites.filter { $0.title.lowercased().contains(q) }
    }

    private var filteredHistory: [WatchHistoryEntry] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        return q.isEmpty ? localStore.history : localStore.history.filter { $0.title.lowercased().contains(q) }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("分类", selection: $mode) {
                    Text("追剧 (\(localStore.favorites.count))").tag(0)
                    Text("历史 (\(localStore.history.count))").tag(1)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)

                if mode == 0 {
                    if filteredFavorites.isEmpty {
                        emptyView("还没有追剧", subtitle: "在推荐或剧场点喜欢，就会出现在这里")
                    } else {
                        ScrollView {
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 150, maximum: 220), spacing: 14)], spacing: 18) {
                                ForEach(filteredFavorites) { fav in
                                    let summary = DramaSummary(seriesId: fav.seriesId, title: fav.title, cover: fav.cover, episodeCount: fav.totalEpisodes, description: fav.description)
                                    let hist = localStore.history.first(where: { $0.seriesId == fav.seriesId })
                                    DramaPosterCard(drama: summary, badgeText: fav.hasNewUpdate ? "有更新" : (hist.map { "看到第\($0.lastEpisodeIndex)集" })) {
                                        onOpenSeries(summary, hist?.lastEpisodeIndex ?? 1, hist?.positionMs ?? 0)
                                    }
                                    .contextMenu {
                                        Button(role: .destructive) {
                                            accountManager.toggleFavoriteAndSync(summary)
                                        } label: {
                                            Label("取消追剧", systemImage: "heart.slash")
                                        }
                                    }
                                }
                            }
                            .padding(16)
                        }
                    }
                } else {
                    if filteredHistory.isEmpty {
                        emptyView("暂无观看记录", subtitle: "看过的剧集会自动保存进度，下次一键续播")
                    } else {
                        List {
                            ForEach(filteredHistory) { item in
                                Button {
                                    onOpenSeries(
                                        DramaSummary(seriesId: item.seriesId, title: item.title, cover: item.cover, episodeCount: item.totalEpisodes),
                                        item.lastEpisodeIndex,
                                        item.positionMs
                                    )
                                } label: {
                                    HStack(spacing: 12) {
                                        AsyncImage(url: URL(string: item.cover)) { phase in
                                            if case .success(let img) = phase {
                                                img.resizable().aspectRatio(contentMode: .fill)
                                            } else {
                                                PiguoTheme.surfaceElevated
                                            }
                                        }
                                        .frame(width: 58, height: 78)
                                        .clipShape(RoundedRectangle(cornerRadius: 8))

                                        VStack(alignment: .leading, spacing: 5) {
                                            Text(item.title)
                                                .font(.subheadline.bold())
                                                .foregroundStyle(PiguoTheme.textPrimary)
                                                .lineLimit(1)
                                            Text("看到第 \(item.lastEpisodeIndex) 集 · \(ErrorMessages.formatDuration(item.positionMs))")
                                                .font(.caption)
                                                .foregroundStyle(PiguoTheme.goldAccent)
                                            Text(ErrorMessages.formatRelativeWatchTime(updatedAtMs: item.updatedAt))
                                                .font(.caption2)
                                                .foregroundStyle(PiguoTheme.textSecondary)
                                        }
                                        Spacer()
                                        Image(systemName: "play.circle.fill")
                                            .font(.title2)
                                            .foregroundStyle(PiguoTheme.coralRed)
                                    }
                                    .padding(.vertical, 4)
                                }
                                .listRowBackground(PiguoTheme.surfaceDark)
                            }
                            .onDelete { idxs in
                                for idx in idxs {
                                    localStore.removeHistory(filteredHistory[idx].seriesId)
                                }
                            }
                        }
                        .listStyle(.insetGrouped)
                        .scrollContentBackground(.hidden)
                    }
                }
            }
            .background(PiguoTheme.bgBlack)
            .navigationTitle("追剧")
            .searchable(text: $query, prompt: "在追剧或历史中搜索")
        }
    }

    private func emptyView(_ title: String, subtitle: String) -> some View {
        VStack(spacing: 8) {
            Spacer()
            Image(systemName: "film.stack")
                .font(.system(size: 42))
                .foregroundStyle(PiguoTheme.textSecondary.opacity(0.45))
            Text(title).font(.headline).foregroundStyle(PiguoTheme.textPrimary)
            Text(subtitle).font(.caption).foregroundStyle(PiguoTheme.textSecondary)
            Spacer()
        }
    }
}
