// SPDX-License-Identifier: GPL-3.0-only
import PiguoCore
import SwiftUI
import UIKit

struct TheaterView: View {
    let onOpenSeries: (DramaSummary, Int, Int64) -> Void

    @EnvironmentObject private var container: AppContainer
    @EnvironmentObject private var localStore: LocalStore

    @State private var category: CatalogCategory = .hotDrama
    @State private var selectedGenre: String = ""
    @State private var selectedSort: String = "hot_score"
    @State private var selectedGender: String = ""
    @State private var selectedStatus: String = ""
    @State private var genres: [GenreItem] = []
    @State private var filterGroups: [CatalogFilterGroup] = []
    @State private var showFilters = false

    @State private var items: [DramaSummary] = []
    @State private var page = 0
    @State private var hasMore = true
    @State private var loading = false
    @State private var errorMsg: String? = nil

    @State private var searchText = ""
    @State private var isSearchMode = false
    @State private var searchCursor: SearchCursor? = nil
    @State private var selectedDrama: DramaSummary? = nil
    @State private var clipboardSeriesId: String? = nil

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                // Clipboard quick jump banner
                if let clipId = clipboardSeriesId {
                    HStack {
                        Label("检测到剪贴板剧集链接/编号：\(clipId)", systemImage: "link")
                            .font(.caption)
                            .lineLimit(1)
                        Spacer()
                        Button("直达") {
                            clipboardSeriesId = nil
                            selectedDrama = DramaSummary(seriesId: clipId, title: "剧集 \(clipId)")
                        }
                        .font(.caption.bold())
                        .foregroundStyle(PiguoTheme.coralRed)
                        Button { clipboardSeriesId = nil } label: {
                            Image(systemName: "xmark").font(.caption2)
                        }
                        .foregroundStyle(PiguoTheme.textSecondary)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .background(PiguoTheme.surfaceElevated)
                }

                if !isSearchMode {
                    // Category pills
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(CatalogCategory.allCases) { cat in
                                Button {
                                    guard category != cat else { return }
                                    category = cat
                                    selectedGenre = ""
                                    selectedSort = "hot_score"
                                    selectedGender = ""
                                    selectedStatus = ""
                                    filterGroups = []
                                    showFilters = false
                                    Task { await reload(force: true) }
                                } label: {
                                    Text(cat.label)
                                        .font(.system(size: 14, weight: category == cat ? .bold : .medium))
                                        .foregroundStyle(category == cat ? .white : PiguoTheme.textSecondary)
                                        .padding(.horizontal, 14)
                                        .padding(.vertical, 7)
                                        .background(category == cat ? PiguoTheme.coralRed : PiguoTheme.surfaceElevated, in: Capsule())
                                }
                                .buttonStyle(.plain)
                            }
                            if !category.isRanking {
                                Button {
                                    withAnimation { showFilters.toggle() }
                                } label: {
                                    Label("筛选", systemImage: showFilters ? "chevron.up" : "slider.horizontal.3")
                                        .font(.system(size: 13, weight: .semibold))
                                        .foregroundStyle(PiguoTheme.goldAccent)
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 7)
                                        .background(PiguoTheme.surfaceElevated, in: Capsule())
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                    }

                    // Collapsible multi-dim filter panel
                    if showFilters && !category.isRanking {
                        VStack(alignment: .leading, spacing: 8) {
                            if !genres.isEmpty {
                                filterRow(label: "题材", items: [GenreItem(slug: "", label: "全部")] + genres, selection: selectedGenre) { slug in
                                    selectedGenre = slug
                                    Task { await reload(force: true) }
                                }
                            }
                            ForEach(filterGroups) { group in
                                let sel: String = group.type == "sort" ? selectedSort : (group.type == "gender" ? selectedGender : selectedStatus)
                                let rowItems = group.type == "sort" ? group.items : ([GenreItem(slug: "", label: "全部")] + group.items)
                                filterRow(label: group.label, items: rowItems, selection: sel) { slug in
                                    if group.type == "sort" { selectedSort = slug }
                                    else if group.type == "gender" { selectedGender = slug }
                                    else { selectedStatus = slug }
                                    Task { await reload(force: true) }
                                }
                            }
                        }
                        .padding(.vertical, 8)
                        .background(PiguoTheme.surfaceDark)
                    }
                }

                // Grid
                ScrollView {
                    if let err = errorMsg, items.isEmpty {
                        VStack(spacing: 12) {
                            Text(err).foregroundStyle(PiguoTheme.textSecondary)
                            Button("重试") { Task { await reload(force: true) } }
                                .buttonStyle(.borderedProminent)
                                .tint(PiguoTheme.coralRed)
                        }
                        .padding(.top, 80)
                    } else {
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 150, maximum: 220), spacing: 14)], spacing: 18) {
                            ForEach(items) { drama in
                                DramaPosterCard(drama: drama) {
                                    selectedDrama = drama
                                }
                                .onAppear {
                                    if drama.seriesId == items.last?.seriesId && hasMore && !loading {
                                        Task { await loadMore() }
                                    }
                                }
                            }
                        }
                        .padding(16)

                        if loading {
                            ProgressView()
                                .padding()
                        } else if !items.isEmpty && !hasMore {
                            Text("没有更多啦")
                                .font(.caption)
                                .foregroundStyle(PiguoTheme.textSecondary)
                                .padding(.bottom, 24)
                        }
                    }
                }
                .refreshable {
                    await reload(force: true)
                }
            }
            .background(PiguoTheme.bgBlack)
            .navigationTitle(isSearchMode ? "搜索结果" : "剧场")
            .searchable(text: $searchText, prompt: "搜剧名、关键词，或粘贴红果链接/剧集ID")
            .onSubmit(of: .search) {
                let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !q.isEmpty else { return }
                if let directId = container.apiClient.parseSeriesIdFromInput(q) {
                    selectedDrama = DramaSummary(seriesId: directId, title: "剧集 \(directId)")
                    return
                }
                localStore.addSearchKeyword(q)
                isSearchMode = true
                Task { await reload(force: true) }
            }
            .onChange(of: searchText) { newVal in
                if newVal.trimmingCharacters(in: .whitespaces).isEmpty && isSearchMode {
                    isSearchMode = false
                    Task { await reload(force: true) }
                }
            }
            .sheet(item: $selectedDrama) { drama in
                DramaDetailSheet(summary: drama) { s, ep in
                    onOpenSeries(s, ep, 0)
                }
            }
            .task {
                if items.isEmpty { await reload(force: false) }
                if let paste = UIPasteboard.general.string,
                   let sid = container.apiClient.parseSeriesIdFromInput(paste) {
                    clipboardSeriesId = sid
                }
            }
        }
    }

    private func filterRow(label: String, items: [GenreItem], selection: String, onSelect: @escaping (String) -> Void) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                Text(label)
                    .font(.caption.bold())
                    .foregroundStyle(PiguoTheme.textSecondary)
                    .frame(width: 36, alignment: .leading)
                ForEach(items) { item in
                    let active = selection == item.slug
                    Button { onSelect(item.slug) } label: {
                        Text(item.label)
                            .font(.caption)
                            .foregroundStyle(active ? .white : PiguoTheme.textSecondary)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .background(active ? PiguoTheme.coralRed.opacity(0.9) : PiguoTheme.surfaceElevated, in: Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
        }
    }

    private func reload(force: Bool) async {
        loading = true
        errorMsg = nil
        items = []
        page = 0
        hasMore = true
        searchCursor = nil
        await loadMore(forceRefresh: force)
        loading = false
    }

    private func loadMore(forceRefresh: Bool = false) async {
        guard hasMore else { return }
        loading = true
        defer { loading = false }
        let nextPage = page + 1
        do {
            if isSearchMode {
                let res = try await container.apiClient.searchDramas(keyword: searchText, page: nextPage, cursor: searchCursor)
                let newOnes = res.items.filter { cand in !items.contains(where: { $0.seriesId == cand.seriesId }) }
                items.append(contentsOf: newOnes)
                page = res.page
                hasMore = res.hasMore
                searchCursor = res.cursor
            } else {
                let res = try await container.apiClient.fetchCatalog(
                    category: category,
                    genre: selectedGenre,
                    page: nextPage,
                    forceRefresh: forceRefresh,
                    sort: selectedSort,
                    genderFilter: selectedGender,
                    creationStatus: selectedStatus
                )
                if !res.genres.isEmpty { genres = res.genres }
                if !res.filterGroups.isEmpty { filterGroups = res.filterGroups }
                let newOnes = res.items.filter { cand in !items.contains(where: { $0.seriesId == cand.seriesId }) }
                items.append(contentsOf: newOnes)
                page = res.page
                hasMore = res.hasMore
            }
        } catch {
            errorMsg = ErrorMessages.friendly(error)
        }
    }
}
