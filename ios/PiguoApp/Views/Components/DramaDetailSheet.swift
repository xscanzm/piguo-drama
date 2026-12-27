// SPDX-License-Identifier: GPL-3.0-only
import PiguoCore
import SwiftUI

struct DramaDetailSheet: View {
    let summary: DramaSummary
    let onPlay: (DramaSummary, Int) -> Void

    @EnvironmentObject private var container: AppContainer
    @EnvironmentObject private var localStore: LocalStore
    @EnvironmentObject private var accountManager: AccountManager
    @Environment(\.dismiss) private var dismiss

    @State private var detail: DramaDetail? = nil
    @State private var related: RelatedDramaBundle? = nil
    @State private var loading = true
    @State private var showQuality = false

    private var activeSummary: DramaSummary {
        if let detail {
            return HomeFeedPolicy.mergeDetailIntoSummary(summary, detail: detail)
        }
        return summary
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    // Header
                    HStack(alignment: .top, spacing: 16) {
                        AsyncImage(url: URL(string: activeSummary.cover)) { phase in
                            switch phase {
                            case .success(let img): img.resizable().aspectRatio(contentMode: .fill)
                            default: PiguoTheme.surfaceElevated
                            }
                        }
                        .frame(width: 112, height: 150)
                        .clipShape(RoundedRectangle(cornerRadius: 12))

                        VStack(alignment: .leading, spacing: 8) {
                            Text(activeSummary.title)
                                .font(.title3.bold())
                                .foregroundStyle(PiguoTheme.textPrimary)
                            HStack(spacing: 6) {
                                ForEach(activeSummary.displayTags.prefix(3), id: \.self) { t in
                                    Text(t)
                                        .font(.caption)
                                        .foregroundStyle(PiguoTheme.textSecondary)
                                        .padding(.horizontal, 8)
                                        .padding(.vertical, 3)
                                        .background(PiguoTheme.surfaceElevated, in: Capsule())
                                }
                            }
                            Text(activeSummary.episodeLabel.isEmpty ? "全\(activeSummary.episodeCount)集" : activeSummary.episodeLabel)
                                .font(.caption)
                                .foregroundStyle(PiguoTheme.textSecondary)
                            if let q = activeSummary.quality {
                                Button { showQuality = true } label: {
                                    QualityCompactBadge(report: q)
                                }
                                .buttonStyle(.plain)
                            }
                            Spacer(minLength: 4)
                            HStack(spacing: 10) {
                                Button {
                                    dismiss()
                                    onPlay(activeSummary, 1)
                                } label: {
                                    Label("开始观看", systemImage: "play.fill")
                                        .frame(maxWidth: .infinity)
                                }
                                .buttonStyle(.borderedProminent)
                                .tint(PiguoTheme.coralRed)

                                Button {
                                    accountManager.toggleFavoriteAndSync(activeSummary)
                                } label: {
                                    let fav = localStore.isFavorite(activeSummary.seriesId)
                                    Label(fav ? "已追" : "追剧", systemImage: fav ? "heart.fill" : "heart")
                                }
                                .buttonStyle(.bordered)
                                .tint(localStore.isFavorite(activeSummary.seriesId) ? PiguoTheme.coralRed : PiguoTheme.textPrimary)
                            }
                        }
                    }

                    if !activeSummary.description.isEmpty {
                        Text(activeSummary.description)
                            .font(.subheadline)
                            .foregroundStyle(PiguoTheme.textSecondary)
                            .lineSpacing(4)
                    }

                    // Seasons
                    if let seasons = related?.seasons, seasons.count >= 2 {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("系列分季")
                                .font(.headline)
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: 10) {
                                    ForEach(seasons) { s in
                                        Button {
                                            dismiss()
                                            onPlay(s.summary, 1)
                                        } label: {
                                            Text(s.displayLabel)
                                                .font(.subheadline.bold())
                                                .padding(.horizontal, 14)
                                                .padding(.vertical, 8)
                                                .background(s.isCurrent ? PiguoTheme.coralRed : PiguoTheme.surfaceElevated, in: Capsule())
                                                .foregroundStyle(.white)
                                        }
                                        .buttonStyle(.plain)
                                    }
                                }
                            }
                        }
                    }

                    // Episode Grid preview
                    if let eps = detail?.episodes, !eps.isEmpty {
                        VStack(alignment: .leading, spacing: 10) {
                            Text("选集（\(eps.count)集）")
                                .font(.headline)
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 64), spacing: 8)], spacing: 8) {
                                ForEach(eps) { ep in
                                    Button {
                                        dismiss()
                                        onPlay(activeSummary, ep.index)
                                    } label: {
                                        Text("\(ep.index)")
                                            .font(.subheadline.weight(.medium))
                                            .frame(maxWidth: .infinity, minHeight: 40)
                                            .background(PiguoTheme.surfaceElevated, in: RoundedRectangle(cornerRadius: 8))
                                            .foregroundStyle(PiguoTheme.textPrimary)
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    } else if loading {
                        ProgressView("加载分集信息...")
                            .frame(maxWidth: .infinity)
                            .padding()
                    }

                    // Related
                    if let rel = related?.related, !rel.isEmpty {
                        VStack(alignment: .leading, spacing: 10) {
                            Text("相关好剧")
                                .font(.headline)
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 120), spacing: 12)], spacing: 14) {
                                ForEach(rel.prefix(8)) { item in
                                    DramaPosterCard(drama: item.summary, badgeText: item.badge.isEmpty ? nil : item.badge) {
                                        dismiss()
                                        onPlay(item.summary, 1)
                                    }
                                }
                            }
                        }
                    }
                }
                .padding()
            }
            .background(PiguoTheme.bgBlack)
            .navigationTitle("剧集详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("关闭") { dismiss() }
                }
            }
            .sheet(isPresented: $showQuality) {
                if let q = activeSummary.quality {
                    QualityBreakdownSheet(dramaTitle: activeSummary.title, report: q, episodes: detail?.episodes ?? []) { epIdx in
                        dismiss()
                        onPlay(activeSummary, epIdx)
                    }
                }
            }
            .task {
                async let dTask = try? container.apiClient.fetchSeriesDetail(seriesId: summary.seriesId)
                async let rTask = try? container.apiClient.fetchRelatedDramas(current: summary)
                detail = await dTask
                related = await rTask
                loading = false
            }
        }
    }
}
