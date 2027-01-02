// SPDX-License-Identifier: GPL-3.0-only
import PiguoCore
import SwiftUI

struct HomeFeedView: View {
    let isVisible: Bool
    let onOpenSeries: (DramaSummary, Int, Int64) -> Void

    @EnvironmentObject private var container: AppContainer
    @EnvironmentObject private var localStore: LocalStore
    @EnvironmentObject private var accountManager: AccountManager

    @StateObject private var player = DramaPlayerController()

    private struct ChannelFeedSession {
        var items: [DramaSummary] = []
        var currentIndex: Int = 0
        var currentPage: Int = 0
        var hasMore: Bool = true
    }

    @State private var channel: String = "hot-drama"
    @State private var channelSessions: [String: ChannelFeedSession] = [:]
    @State private var items: [DramaSummary] = []
    @State private var currentIndex: Int = 0
    @State private var currentPage: Int = 0
    @State private var hasMore: Bool = true
    @State private var loading: Bool = false
    @State private var isLoadingMore: Bool = false
    @State private var errorMsg: String? = nil
    @State private var activeDetail: DramaDetail? = nil
    @State private var showDetailSheet = false
    @State private var showQualitySheet = false
    @State private var undoDisliked: DramaSummary? = nil
    @State private var showSidePanel = true
    @State private var pipTrigger = 0
    @State private var loadTask: Task<Void, Never>? = nil
    @State private var detailTask: Task<Void, Never>? = nil
    @State private var watchedPromotionTask: Task<Void, Never>? = nil
    @State private var loadSeq: Int = 0
    @State private var currentExposedDrama: DramaSummary? = nil
    @State private var currentItemShownAtMs: Int64 = 0
    @State private var currentExposedHadError: Bool = false
    @State private var lastConsumeWallMs: Int64 = 0

    private let channels: [(String, String)] = [
        ("hot-drama", "推荐"),
        ("real-drama", "短剧"),
        ("comic-drama", "漫剧"),
        ("ai-drama", "AI剧")
    ]

    private let qualityFilters: [(String, String)] = [
        ("all", "全部"),
        ("no_c", "去C级"),
        ("as_only", "仅A/S")
    ]

    private var currentDrama: DramaSummary? {
        guard items.indices.contains(currentIndex) else { return nil }
        let base = items[currentIndex]
        if let d = activeDetail, d.seriesId == base.seriesId {
            return HomeFeedPolicy.mergeDetailIntoSummary(base, detail: d)
        }
        return base
    }

    var body: some View {
        GeometryReader { geo in
            let isWide = geo.size.width >= 820
            ZStack {
                PiguoTheme.bgBlack.ignoresSafeArea()

                if isWide {
                    HStack(spacing: 0) {
                        videoStage(width: showSidePanel ? max(380, geo.size.width - 340) : geo.size.width, height: geo.size.height)
                        if showSidePanel, let drama = currentDrama {
                            Divider().overlay(Color.white.opacity(0.08))
                            sideInspector(drama: drama)
                                .frame(width: 340)
                                .background(PiguoTheme.surfaceDark)
                        }
                    }
                } else {
                    videoStage(width: geo.size.width, height: geo.size.height)
                }

                // Top channel & quality filter bar
                VStack {
                    HStack(spacing: 12) {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(channels, id: \.0) { key, label in
                                    Button {
                                        guard channel != key else { return }
                                        switchChannel(to: key)
                                    } label: {
                                        Text(label)
                                            .font(.system(size: 15, weight: channel == key ? .bold : .medium))
                                            .foregroundStyle(channel == key ? .white : .white.opacity(0.65))
                                            .padding(.horizontal, 12)
                                            .padding(.vertical, 6)
                                            .background(channel == key ? PiguoTheme.coralRed.opacity(0.85) : Color.black.opacity(0.35), in: Capsule())
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }

                        Menu {
                            ForEach(qualityFilters, id: \.0) { key, label in
                                Button {
                                    localStore.updateSettings { $0.feedQualityFilter = key }
                                    channelSessions.removeAll()
                                    startReload(force: true)
                                } label: {
                                    HStack {
                                        Text(label)
                                        if localStore.settings.feedQualityFilter == key {
                                            Image(systemName: "checkmark")
                                        }
                                    }
                                }
                            }
                        } label: {
                            let label = qualityFilters.first { $0.0 == localStore.settings.feedQualityFilter }?.1 ?? "全部"
                            Label(label, systemImage: "line.3.horizontal.decrease.circle")
                                .font(.caption.bold())
                                .foregroundStyle(.white)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 6)
                                .background(Color.black.opacity(0.45), in: Capsule())
                        }

                        if isWide {
                            Button {
                                withAnimation(.easeInOut(duration: 0.2)) { showSidePanel.toggle() }
                            } label: {
                                Image(systemName: showSidePanel ? "sidebar.right" : "info.circle")
                                    .font(.system(size: 16, weight: .semibold))
                                    .foregroundStyle(.white)
                                    .padding(8)
                                    .background(Color.black.opacity(0.45), in: Circle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 12)
                    Spacer()

                    // Undo dislike toast
                    if let undone = undoDisliked {
                        HStack(spacing: 12) {
                            Text("已减少推荐《\(undone.title)》")
                                .font(.caption)
                                .lineLimit(1)
                            Button("撤销") {
                                localStore.removeDislikedSeries(undone.seriesId)
                                container.apiClient.undoFeedDislikeLocal(seriesId: undone.seriesId)
                                items.insert(undone, at: min(currentIndex, items.count))
                                undoDisliked = nil
                                playCurrentItem()
                            }
                            .font(.caption.bold())
                            .foregroundStyle(PiguoTheme.goldAccent)
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 10)
                        .background(PiguoTheme.surfaceElevated.opacity(0.95), in: Capsule())
                        .padding(.bottom, 20)
                    }
                }
            }
        }
        .sheet(isPresented: $showDetailSheet) {
            if let drama = currentDrama {
                DramaDetailSheet(summary: drama) { s, ep in
                    player.pause()
                    onOpenSeries(s, ep, 0)
                }
            }
        }
        .sheet(isPresented: $showQualitySheet) {
            if let drama = currentDrama, let q = drama.quality {
                QualityBreakdownSheet(dramaTitle: drama.title, report: q, episodes: activeDetail?.episodes ?? []) { ep in
                    player.pause()
                    onOpenSeries(drama, ep, 0)
                }
            }
        }
        .task {
            player.attach(localStore: localStore, apiClient: container.apiClient, accountManager: accountManager)
            player.onEpisodeFinished = { goNext() }
            player.onRemoteNext = { goNext() }
            player.onRemotePrev = { goPrev() }
            player.onProgressTick = { _, _ in
                if let d = currentDrama, player.isPlaying {
                    let now = ByteHelpers.nowMs()
                    let delta: Int64
                    if lastConsumeWallMs > 0 {
                        delta = min(max(0, now - lastConsumeWallMs), FeedConsumptionTracker.maxTickDeltaMs)
                    } else {
                        delta = 400
                    }
                    lastConsumeWallMs = now
                    if delta > 0 {
                        container.apiClient.consumptionTracker.recordPlaybackDelta(seriesId: d.seriesId, deltaMs: delta)
                    }
                } else {
                    lastConsumeWallMs = 0
                }
            }
            if items.isEmpty {
                startReload(force: false)
            }
        }
        .onChange(of: player.errorText) { err in
            if err != nil {
                currentExposedHadError = true
                watchedPromotionTask?.cancel()
            }
        }
        .onChange(of: isVisible) { visible in
            if visible {
                if let drama = currentDrama {
                    if currentExposedDrama?.seriesId != drama.seriesId {
                        beginExposure(for: drama, channelKey: channel)
                    }
                    player.play()
                }
            } else {
                commitCurrentExposure(isLeaving: true)
                watchedPromotionTask?.cancel()
                lastConsumeWallMs = 0
                player.pause()
                player.deactivateRemoteCommands()
            }
        }
        .onDisappear {
            commitCurrentExposure(isLeaving: true)
            watchedPromotionTask?.cancel()
            detailTask?.cancel()
            loadTask?.cancel()
            saveCurrentSession()
            localStore.flushSeenFeed()
            player.pause()
            player.deactivateRemoteCommands()
        }
    }

    @ViewBuilder
    private func videoStage(width: CGFloat, height: CGFloat) -> some View {
        ZStack {
            // Ambient blurred backdrop
            if let cover = currentDrama?.cover, let url = URL(string: cover) {
                AsyncImage(url: url) { phase in
                    if case .success(let img) = phase {
                        img.resizable()
                            .aspectRatio(contentMode: .fill)
                            .frame(width: width, height: height)
                            .blur(radius: 44)
                            .opacity(0.35)
                            .clipped()
                    }
                }
                .allowsHitTesting(false)
            }

            if let drama = currentDrama {
                let stageW = min(width, height * (9.0 / 16.0))
                let isPortraitCompact = width < 600
                let renderedW = isPortraitCompact ? width : stageW

                ZStack {
                    VideoSurfaceView(
                        player: player.player,
                        fillScreen: localStore.settings.fitModeFill && isPortraitCompact,
                        autoPip: localStore.settings.autoPipOnLeave,
                        pipTrigger: pipTrigger
                    )
                    .frame(width: renderedW, height: height)
                    .clipped()
                    .contentShape(Rectangle())
                    .onTapGesture {
                        player.togglePlayPause()
                    }
                    .gesture(
                        DragGesture(minimumDistance: 36)
                            .onEnded { val in
                                if val.translation.height < -60 {
                                    goNext()
                                } else if val.translation.height > 60 {
                                    goPrev()
                                }
                            }
                    )

                    if player.isBuffering {
                        ProgressView()
                            .progressViewStyle(.circular)
                            .scaleEffect(1.3)
                            .tint(.white)
                    } else if !player.isPlaying && player.errorText == nil {
                        Image(systemName: "play.fill")
                            .font(.system(size: 54))
                            .foregroundStyle(.white.opacity(0.85))
                            .shadow(radius: 10)
                            .allowsHitTesting(false)
                    }

                    if let err = player.errorText {
                        VStack(spacing: 12) {
                            Text(err)
                                .font(.subheadline)
                                .foregroundStyle(.white)
                                .multilineTextAlignment(.center)
                            Button("重试") { playCurrentItem() }
                                .buttonStyle(.borderedProminent)
                                .tint(PiguoTheme.coralRed)
                        }
                        .padding()
                        .background(Color.black.opacity(0.75), in: RoundedRectangle(cornerRadius: 16))
                        .padding()
                    }

                    // Bottom overlay (compact & wide quick info)
                    VStack {
                        Spacer()
                        HStack(alignment: .bottom, spacing: 12) {
                            VStack(alignment: .leading, spacing: 6) {
                                Button { showDetailSheet = true } label: {
                                    HStack(spacing: 6) {
                                        Text(drama.title)
                                            .font(.headline.bold())
                                            .foregroundStyle(.white)
                                            .lineLimit(1)
                                        Image(systemName: "chevron.right")
                                            .font(.caption.bold())
                                            .foregroundStyle(.white.opacity(0.8))
                                    }
                                }
                                .buttonStyle(.plain)

                                HStack(spacing: 6) {
                                    if let q = drama.quality {
                                        Button { showQualitySheet = true } label: {
                                            QualityCompactBadge(report: q)
                                        }
                                        .buttonStyle(.plain)
                                    }
                                    ForEach(drama.displayTags.prefix(2), id: \.self) { t in
                                        Text(t)
                                            .font(.caption2.bold())
                                            .foregroundStyle(.white.opacity(0.9))
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(Color.white.opacity(0.2), in: RoundedRectangle(cornerRadius: 4))
                                    }
                                }

                                if !drama.description.isEmpty {
                                    Text(drama.description)
                                        .font(.caption)
                                        .foregroundStyle(.white.opacity(0.82))
                                        .lineLimit(2)
                                }

                                Button {
                                    player.pause()
                                    onOpenSeries(drama, max(1, drama.initialEpisodeIndex), player.currentTimeMs)
                                } label: {
                                    Label("看全集 · \(drama.episodeCount > 0 ? "共\(drama.episodeCount)集" : "立即追剧")", systemImage: "rectangle.stack.badge.play")
                                        .font(.caption.bold())
                                        .foregroundStyle(.white)
                                        .padding(.horizontal, 14)
                                        .padding(.vertical, 8)
                                        .background(PiguoTheme.coralRed.opacity(0.9), in: Capsule())
                                }
                                .buttonStyle(.plain)
                                .padding(.top, 2)
                            }

                            Spacer(minLength: 4)

                            VStack(spacing: 18) {
                                actionIcon(icon: "chevron.up", label: "上一部") { goPrev() }
                                    .opacity(currentIndex > 0 ? 1 : 0.35)
                                actionIcon(
                                    icon: localStore.isFavorite(drama.seriesId) ? "heart.fill" : "heart",
                                    label: localStore.isFavorite(drama.seriesId) ? "已追" : "追剧",
                                    tint: localStore.isFavorite(drama.seriesId) ? PiguoTheme.coralRed : .white
                                ) {
                                    accountManager.toggleFavoriteAndSync(drama)
                                }
                                actionIcon(icon: "hand.thumbsdown", label: "不看") { dislikeCurrent() }
                                actionIcon(icon: "pip.enter", label: "小窗") { pipTrigger += 1 }
                                actionIcon(icon: "chevron.down", label: "下一部") { goNext() }
                            }
                        }
                        .padding(.horizontal, 14)
                        .padding(.bottom, 18)
                        .background(
                            LinearGradient(colors: [.clear, .black.opacity(0.72)], startPoint: .top, endPoint: .bottom)
                        )
                    }
                    .frame(width: renderedW)
                }
            } else if loading {
                ProgressView("正在为你挑好剧...")
                    .tint(PiguoTheme.coralRed)
                    .foregroundStyle(PiguoTheme.textSecondary)
            } else if let err = errorMsg {
                VStack(spacing: 12) {
                    Text(err)
                        .foregroundStyle(PiguoTheme.textSecondary)
                        .multilineTextAlignment(.center)
                    HStack(spacing: 12) {
                        Button("换一批") { startReload(force: true) }
                            .buttonStyle(.borderedProminent)
                            .tint(PiguoTheme.coralRed)
                        if localStore.settings.feedQualityFilter != "all" {
                            Button("切回全部") {
                                localStore.updateSettings { $0.feedQualityFilter = "all" }
                                channelSessions.removeAll()
                                startReload(force: true)
                            }
                            .buttonStyle(.bordered)
                        }
                    }
                }
                .padding(.horizontal, 24)
            }
        }
        .frame(width: width, height: height)
        .clipped()
    }

    @ViewBuilder
    private func sideInspector(drama: DramaSummary) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack(alignment: .top, spacing: 12) {
                    AsyncImage(url: URL(string: drama.cover)) { phase in
                        if case .success(let img) = phase {
                            img.resizable().aspectRatio(contentMode: .fill)
                        } else {
                            PiguoTheme.surfaceElevated
                        }
                    }
                    .frame(width: 72, height: 96)
                    .clipShape(RoundedRectangle(cornerRadius: 10))

                    VStack(alignment: .leading, spacing: 6) {
                        Text(drama.title)
                            .font(.headline.bold())
                            .foregroundStyle(PiguoTheme.textPrimary)
                            .lineLimit(2)
                        Text(drama.episodeLabel.isEmpty ? "共 \(drama.episodeCount) 集" : drama.episodeLabel)
                            .font(.caption)
                            .foregroundStyle(PiguoTheme.textSecondary)
                        if let q = drama.quality {
                            Button { showQualitySheet = true } label: {
                                QualityCompactBadge(report: q)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                if !drama.description.isEmpty {
                    Text(drama.description)
                        .font(.subheadline)
                        .foregroundStyle(PiguoTheme.textSecondary)
                        .lineSpacing(4)
                }

                Button {
                    player.pause()
                    onOpenSeries(drama, max(1, drama.initialEpisodeIndex), player.currentTimeMs)
                } label: {
                    Label("进入全集沉浸播放", systemImage: "play.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(PiguoTheme.coralRed)

                HStack(spacing: 10) {
                    Button {
                        accountManager.toggleFavoriteAndSync(drama)
                    } label: {
                        let fav = localStore.isFavorite(drama.seriesId)
                        Label(fav ? "已追剧" : "加入追剧", systemImage: fav ? "heart.fill" : "heart")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                    .tint(localStore.isFavorite(drama.seriesId) ? PiguoTheme.coralRed : PiguoTheme.textPrimary)

                    Button { showDetailSheet = true } label: {
                        Label("详情", systemImage: "list.bullet")
                    }
                    .buttonStyle(.bordered)
                }

                if let q = drama.quality {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            Text("口碑速览")
                                .font(.subheadline.bold())
                            Spacer()
                            Button("走势图") { showQualitySheet = true }
                                .font(.caption.bold())
                                .foregroundStyle(PiguoTheme.goldAccent)
                        }
                        Text(q.verdict)
                            .font(.caption)
                            .foregroundStyle(PiguoTheme.goldAccent)
                        HStack(spacing: 12) {
                            Text("追剧 \(DramaQualityEvaluator.formatCompactCount(q.followedCount))")
                            Text("留存 \(Int((q.storyRetention * 100).rounded()))%")
                            Text("集均赞 \(DramaQualityEvaluator.formatCompactCount(q.avgEpisodeDigg))")
                        }
                        .font(.caption2)
                        .foregroundStyle(PiguoTheme.textSecondary)
                    }
                    .padding(12)
                    .background(PiguoTheme.surfaceElevated, in: RoundedRectangle(cornerRadius: 12))
                }

                if !player.availableVariants.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("清晰度")
                            .font(.subheadline.bold())
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(Array(player.availableVariants.enumerated()), id: \.offset) { _, v in
                                    let active = player.activeVariant == v
                                    Button {
                                        player.switchQuality(to: v)
                                    } label: {
                                        Text("\(v.quality) · \(v.codec.uppercased())")
                                            .font(.caption.bold())
                                            .padding(.horizontal, 10)
                                            .padding(.vertical, 6)
                                            .background(active ? PiguoTheme.coralRed : PiguoTheme.surfaceElevated, in: Capsule())
                                            .foregroundStyle(.white)
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }
                }

                HStack(spacing: 12) {
                    Button { goPrev() } label: {
                        Label("上一部", systemImage: "chevron.up")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                    .disabled(currentIndex <= 0)

                    Button { goNext() } label: {
                        Label("下一部", systemImage: "chevron.down")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                }
                .padding(.top, 4)

                Text("当前第 \(currentIndex + 1) / \(items.count) 部 · 键盘/触控下滑可切下一部")
                    .font(.caption2)
                    .foregroundStyle(PiguoTheme.textSecondary.opacity(0.75))
            }
            .padding(16)
            .padding(.top, 52)
        }
    }

    private func actionIcon(icon: String, label: String, tint: Color = .white, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 3) {
                Image(systemName: icon)
                    .font(.system(size: 22, weight: .semibold))
                    .foregroundStyle(tint)
                    .frame(width: 42, height: 42)
                    .background(Color.black.opacity(0.38), in: Circle())
                Text(label)
                    .font(.system(size: 10, weight: .medium))
                    .foregroundStyle(.white.opacity(0.9))
            }
        }
        .buttonStyle(.plain)
    }

    private func saveCurrentSession() {
        channelSessions[channel] = ChannelFeedSession(
            items: items,
            currentIndex: currentIndex,
            currentPage: currentPage,
            hasMore: hasMore
        )
    }

    private func switchChannel(to nextChannel: String) {
        commitCurrentExposure(isLeaving: true)
        watchedPromotionTask?.cancel()
        detailTask?.cancel()
        loadTask?.cancel()
        loadSeq += 1
        saveCurrentSession()

        channel = nextChannel
        activeDetail = nil
        errorMsg = nil
        isLoadingMore = false
        player.stop()

        if let saved = channelSessions[nextChannel], !saved.items.isEmpty {
            items = saved.items
            currentIndex = min(max(0, saved.currentIndex), saved.items.count - 1)
            currentPage = saved.currentPage
            hasMore = saved.hasMore
            loading = false
            if isVisible {
                playCurrentItem()
            }
        } else {
            items = []
            currentIndex = 0
            currentPage = 0
            hasMore = true
            startReload(force: false)
        }
    }

    private func beginExposure(for drama: DramaSummary, channelKey: String) {
        currentExposedDrama = drama
        currentItemShownAtMs = ByteHelpers.nowMs()
        currentExposedHadError = false
        watchedPromotionTask?.cancel()
        watchedPromotionTask = Task {
            try? await Task.sleep(nanoseconds: 1_600_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run {
                guard isVisible,
                      currentExposedDrama?.seriesId == drama.seriesId,
                      !currentExposedHadError,
                      player.errorText == nil else { return }
                localStore.markFeedSeen(
                    seriesId: drama.seriesId,
                    recFilterInfo: drama.recFilterInfo,
                    feedEntryId: drama.feedEntryId,
                    tier: LocalStore.tierWatched
                )
            }
        }
    }

    private func commitCurrentExposure(isLeaving: Bool) {
        guard let drama = currentExposedDrama, currentItemShownAtMs > 0 else { return }
        let dwellMs = max(0, ByteHelpers.nowMs() - currentItemShownAtMs)
        if dwellMs < 1_500 {
            if !currentExposedHadError && player.errorText == nil {
                localStore.markFeedSeen(
                    seriesId: drama.seriesId,
                    recFilterInfo: drama.recFilterInfo,
                    feedEntryId: drama.feedEntryId,
                    tier: LocalStore.tierFlash
                )
            }
        } else {
            localStore.markFeedSeen(
                seriesId: drama.seriesId,
                recFilterInfo: drama.recFilterInfo,
                feedEntryId: drama.feedEntryId,
                tier: LocalStore.tierWatched
            )
        }
        if isLeaving {
            watchedPromotionTask?.cancel()
            currentExposedDrama = nil
            currentItemShownAtMs = 0
            currentExposedHadError = false
        }
    }

    private func startReload(force: Bool) {
        commitCurrentExposure(isLeaving: true)
        watchedPromotionTask?.cancel()
        detailTask?.cancel()
        loadTask?.cancel()
        loadSeq += 1
        let seq = loadSeq
        let reqChannel = channel

        loading = true
        isLoadingMore = false
        errorMsg = nil
        currentPage = 0
        hasMore = true
        if force {
            items = []
            currentIndex = 0
            activeDetail = nil
            player.stop()
            channelSessions.removeValue(forKey: reqChannel)
        }

        loadTask = Task {
            await loadNextPage(forceRefresh: force, expectedSeq: seq, reqChannel: reqChannel, advanceAfterLoad: false)
            guard !Task.isCancelled, seq == loadSeq, channel == reqChannel else { return }
            loading = false
            saveCurrentSession()
            if !items.isEmpty && isVisible {
                playCurrentItem()
            }
        }
    }

    private func startLoadNextPage(advanceAfterLoad: Bool = false) {
        guard hasMore, !isLoadingMore else { return }
        loadTask?.cancel()
        loadSeq += 1
        let seq = loadSeq
        let reqChannel = channel
        isLoadingMore = true
        loadTask = Task {
            await loadNextPage(forceRefresh: false, expectedSeq: seq, reqChannel: reqChannel, advanceAfterLoad: advanceAfterLoad)
            guard !Task.isCancelled, seq == loadSeq, channel == reqChannel else { return }
            isLoadingMore = false
            saveCurrentSession()
        }
    }

    private func enrichItemsForQualityFilter(_ batch: [DramaSummary]) async -> [DramaSummary] {
        guard !batch.isEmpty else { return [] }
        let api = container.apiClient
        var indexed: [(Int, DramaSummary)] = []
        indexed.reserveCapacity(batch.count)
        let maxConcurrency = 4
        await withTaskGroup(of: (Int, DramaSummary).self) { group in
            for (idx, item) in batch.enumerated() {
                if Task.isCancelled { break }
                if idx >= maxConcurrency, let res = await group.next() {
                    indexed.append(res)
                }
                group.addTask {
                    if item.quality != nil && !item.initialVid.isEmpty {
                        return (idx, item)
                    }
                    if let peeked = api.peekSeriesDetail(item.seriesId) {
                        return (idx, HomeFeedPolicy.mergeDetailIntoSummary(item, detail: peeked))
                    }
                    if let fetched = try? await api.fetchSeriesDetail(seriesId: item.seriesId, anonymous: true) {
                        return (idx, HomeFeedPolicy.mergeDetailIntoSummary(item, detail: fetched))
                    }
                    return (idx, item)
                }
            }
            for await res in group {
                indexed.append(res)
            }
        }
        return indexed.sorted { $0.0 < $1.0 }.map(\.1)
    }

    private func loadNextPage(forceRefresh: Bool = false, expectedSeq: Int, reqChannel: String, advanceAfterLoad: Bool) async {
        guard hasMore else { return }
        let qualityFilter = localStore.settings.feedQualityFilter
        let dislikedTags = Set(localStore.feedPreferences.dislikedTags)
        let baseExcluded = HomeFeedPolicy.buildFeedExclusionSet(
            dislikedSeriesIds: localStore.feedPreferences.dislikedSeriesIds,
            favoriteIds: localStore.favorites.map(\.seriesId),
            historyIds: localStore.history.map(\.seriesId),
            recentSeenIds: localStore.recentSeenIds(),
            sessionExcludedIds: Set(items.map(\.seriesId))
        )

        var targetPage = currentPage + 1
        var localHasMore = true
        var lastPage = currentPage
        var freshFiltered: [DramaSummary] = []
        var seenFreshIds = Set<String>()
        var lastError: Error? = nil
        let maxAttempts = 1 + HomeFeedPolicy.maxQualityExtraPages

        for attempt in 0..<maxAttempts {
            if attempt > 0 {
                try? await Task.sleep(nanoseconds: 350_000_000)
            }
            guard !Task.isCancelled, expectedSeq == loadSeq, channel == reqChannel else { return }
            do {
                let res = try await container.apiClient.fetchRecommendFeed(
                    channelKey: reqChannel,
                    page: targetPage,
                    forceRefresh: forceRefresh && attempt == 0
                )
                guard !Task.isCancelled, expectedSeq == loadSeq, channel == reqChannel else { return }
                lastPage = res.page
                localHasMore = res.hasMore

                let uniqueBatch = res.items.filter { seenFreshIds.insert($0.seriesId).inserted }
                let preparedBatch: [DramaSummary]
                if qualityFilter != "all" && !uniqueBatch.isEmpty {
                    preparedBatch = await enrichItemsForQualityFilter(uniqueBatch)
                    guard !Task.isCancelled, expectedSeq == loadSeq, channel == reqChannel else { return }
                } else {
                    preparedBatch = uniqueBatch
                }

                let excludedWithBatch = baseExcluded.union(freshFiltered.map(\.seriesId))
                let matched = HomeFeedPolicy.filterRecommendedItems(
                    items: preparedBatch,
                    excludedIds: excludedWithBatch,
                    dislikedTags: dislikedTags,
                    qualityFilter: qualityFilter
                )
                freshFiltered.append(contentsOf: matched)

                let enough = qualityFilter != "all" ? freshFiltered.count >= 3 : !freshFiltered.isEmpty
                if enough || !localHasMore {
                    break
                }
                targetPage = res.page + 1
            } catch {
                lastError = error
                break
            }
        }

        guard !Task.isCancelled, expectedSeq == loadSeq, channel == reqChannel else { return }

        if !freshFiltered.isEmpty {
            let recentTags = items.suffix(4).map { HomeFeedPolicy.primaryDiversityKey($0) }.filter { !$0.isEmpty }
            let reranked = HomeFeedPolicy.rerankForDiversity(items: freshFiltered, recentPrimaryTags: recentTags)
            items.append(contentsOf: reranked)
        }
        if lastPage > currentPage {
            currentPage = lastPage
        }
        hasMore = localHasMore
        if items.isEmpty {
            if let err = lastError {
                errorMsg = ErrorMessages.friendly(err)
            } else {
                errorMsg = "暂无符合筛选条件的剧集，试试换一批或切回全部"
            }
        } else if advanceAfterLoad && currentIndex + 1 < items.count {
            commitCurrentExposure(isLeaving: true)
            currentIndex += 1
            playCurrentItem()
        }
    }

    private func playCurrentItem() {
        guard items.indices.contains(currentIndex) else { return }
        let drama = items[currentIndex]
        let activeChannel = channel
        activeDetail = nil
        lastConsumeWallMs = 0
        beginExposure(for: drama, channelKey: activeChannel)
        container.apiClient.recordFeedExposure(channelKey: activeChannel, entryId: drama.feedEntryId, seriesId: drama.seriesId)
        container.apiClient.consumptionTracker.registerFeedItem(seriesId: drama.seriesId, entryId: drama.feedEntryId, channelKey: activeChannel)

        detailTask?.cancel()
        detailTask = Task {
            let detail = try? await container.apiClient.fetchSeriesDetail(seriesId: drama.seriesId, anonymous: true)
            guard !Task.isCancelled, currentDrama?.seriesId == drama.seriesId, channel == activeChannel else { return }
            if let d = detail {
                activeDetail = d
                let merged = HomeFeedPolicy.mergeDetailIntoSummary(drama, detail: d)
                if items.indices.contains(currentIndex) && items[currentIndex].seriesId == drama.seriesId {
                    items[currentIndex] = merged
                }
            }
            let vid = drama.initialVid.isEmpty ? (detail?.episodes.first?.vid ?? "") : drama.initialVid
            guard !vid.isEmpty else {
                currentExposedHadError = true
                watchedPromotionTask?.cancel()
                player.errorText = "未获取到本集播放编号，请下滑切换下一部"
                player.isBuffering = false
                return
            }
            player.loadEpisode(
                seriesId: drama.seriesId,
                title: drama.title,
                cover: drama.cover,
                vid: vid,
                episodeIndex: max(1, drama.initialEpisodeIndex),
                totalEpisodes: detail?.episodes.count ?? drama.episodeCount,
                feedEntryId: drama.feedEntryId,
                channelKey: activeChannel
            )
        }
        if currentIndex >= items.count - 3 && hasMore && !isLoadingMore {
            startLoadNextPage(advanceAfterLoad: false)
        }
    }

    private func goNext() {
        if currentIndex + 1 < items.count {
            commitCurrentExposure(isLeaving: true)
            currentIndex += 1
            saveCurrentSession()
            playCurrentItem()
        } else if hasMore {
            startLoadNextPage(advanceAfterLoad: true)
        }
    }

    private func goPrev() {
        guard currentIndex > 0 else { return }
        commitCurrentExposure(isLeaving: true)
        currentIndex -= 1
        saveCurrentSession()
        playCurrentItem()
    }

    private func dislikeCurrent() {
        guard items.indices.contains(currentIndex) else { return }
        watchedPromotionTask?.cancel()
        currentExposedDrama = nil
        currentItemShownAtMs = 0
        currentExposedHadError = false
        let target = items.remove(at: currentIndex)
        undoDisliked = target
        localStore.addDislikedSeries(target.seriesId)
        Task { await container.apiClient.submitFeedDislike(target, channelKey: channel) }
        if currentIndex >= items.count { currentIndex = max(0, items.count - 1) }
        saveCurrentSession()
        if !items.isEmpty { playCurrentItem() }
        let capturedId = target.seriesId
        Task {
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            if undoDisliked?.seriesId == capturedId { undoDisliked = nil }
        }
    }
}
