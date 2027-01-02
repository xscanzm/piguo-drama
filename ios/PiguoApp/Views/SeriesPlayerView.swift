// SPDX-License-Identifier: GPL-3.0-only
import PiguoCore
import SwiftUI

struct SeriesPlayerView: View {
    let target: SeriesLaunchTarget
    let onClose: () -> Void

    @EnvironmentObject private var container: AppContainer
    @EnvironmentObject private var localStore: LocalStore
    @EnvironmentObject private var accountManager: AccountManager

    @StateObject private var player = DramaPlayerController()
    @StateObject private var batteryMonitor = BatteryStatusMonitor()

    @State private var currentSummary: DramaSummary
    @State private var detail: DramaDetail? = nil
    @State private var related: RelatedDramaBundle? = nil
    @State private var currentEpisodeIndex: Int
    @State private var loadingDetail = true
    @State private var showControls = true
    @State private var showSideEpisodes = true
    @State private var showEpisodeSheet = false
    @State private var showQualitySheet = false
    @State private var pipTrigger = 0
    @State private var hideTask: Task<Void, Never>? = nil
    @State private var episodeBadgeTask: Task<Void, Never>? = nil
    @State private var episodeBadgeVisible = false
    @State private var endSuggestion: ResumePlaybackPolicy.SeriesEndSuggestion? = nil
    @State private var isLongPressingSpeed = false
    @State private var activeLongPressRate: Float = 2.0
    @State private var savedRateBeforeLongPress: Float = 1.0
    @State private var wasPlayingBeforeLongPress = false
    @State private var draggingSeek = false
    @State private var seekSliderValue: Double = 0
    @State private var lastSavedSecond: Int = -1
    @State private var lastConsumeWallMs: Int64 = 0

    init(target: SeriesLaunchTarget, onClose: @escaping () -> Void) {
        self.target = target
        self.onClose = onClose
        _currentSummary = State(initialValue: target.summary)
        _currentEpisodeIndex = State(initialValue: target.startEpisodeIndex)
    }

    private var episodes: [EpisodeItem] { detail?.episodes ?? [] }

    var body: some View {
        GeometryReader { geo in
            let isWide = geo.size.width >= 820
            let isFullscreenWindow = BatteryStatusMonitor.shouldShowFullscreenBatteryBadge(containerWidth: geo.size.width)
            ZStack {
                Color.black.ignoresSafeArea()
                HStack(spacing: 0) {
                    playerStage(
                        width: (isWide && showSideEpisodes) ? max(420, geo.size.width - 330) : geo.size.width,
                        height: geo.size.height,
                        isWide: isWide,
                        isFullscreenWindow: isFullscreenWindow
                    )
                    if isWide && showSideEpisodes {
                        Divider().overlay(Color.white.opacity(0.08))
                        episodeSidePanel
                            .frame(width: 330)
                            .background(PiguoTheme.surfaceDark)
                    }
                }
            }
        }
        .statusBarHidden(true)
        .persistentSystemOverlays(showControls ? .automatic : .hidden)
        .sheet(isPresented: $showEpisodeSheet) {
            NavigationStack {
                episodeGridContent
                    .background(PiguoTheme.bgBlack)
                    .navigationTitle("选集（\(episodes.count)集）")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("完成") { showEpisodeSheet = false }
                        }
                    }
            }
        }
        .sheet(isPresented: $showQualitySheet) {
            if let q = detail?.quality ?? currentSummary.quality {
                QualityBreakdownSheet(dramaTitle: currentSummary.title, report: q, episodes: episodes) { epIdx in
                    playEpisode(index: epIdx, startMs: 0)
                }
            }
        }
        .onAppear {
            batteryMonitor.start()
        }
        .onChange(of: player.isPlaying) { playing in
            if playing {
                lastConsumeWallMs = ByteHelpers.nowMs()
                if showControls { scheduleAutoHide() }
            } else {
                lastConsumeWallMs = 0
                hideTask?.cancel()
            }
        }
        .onChange(of: showEpisodeSheet) { open in
            if open { hideTask?.cancel() } else if showControls { scheduleAutoHide() }
        }
        .onChange(of: showQualitySheet) { open in
            if open { hideTask?.cancel() } else if showControls { scheduleAutoHide() }
        }
        .onChange(of: player.errorText) { err in
            if err != nil {
                hideTask?.cancel()
                showControls = true
            }
        }
        .onChange(of: endSuggestion != nil) { showing in
            if showing {
                hideTask?.cancel()
                showControls = true
            }
        }
        .task {
            player.attach(localStore: localStore, apiClient: container.apiClient, accountManager: accountManager)
            player.onEpisodeFinished = { handleEpisodeFinished() }
            player.onRemoteNext = { goNextEpisode() }
            player.onRemotePrev = { goPrevEpisode() }
            player.onProgressTick = { pos, _ in
                if !draggingSeek { seekSliderValue = Double(pos) }
                let sec = Int(pos / 1000)
                if pos > 0 && sec % 5 == 0 && sec != lastSavedSecond {
                    lastSavedSecond = sec
                    player.persistCurrentProgress()
                }
                if player.isPlaying && !draggingSeek {
                    let now = ByteHelpers.nowMs()
                    let delta: Int64
                    if lastConsumeWallMs > 0 {
                        delta = min(max(0, now - lastConsumeWallMs), FeedConsumptionTracker.maxTickDeltaMs)
                    } else {
                        delta = 400
                    }
                    lastConsumeWallMs = now
                    if delta > 0 {
                        container.apiClient.consumptionTracker.recordPlaybackDelta(seriesId: currentSummary.seriesId, deltaMs: delta)
                    }
                } else {
                    lastConsumeWallMs = 0
                }
            }
            await loadSeries(target.summary, startEp: target.startEpisodeIndex, startPosMs: target.startPositionMs)
            scheduleAutoHide()
        }
        .onDisappear {
            hideTask?.cancel()
            episodeBadgeTask?.cancel()
            batteryMonitor.stop()
            player.persistCurrentProgress()
            localStore.flushSeenFeed()
            player.cleanup()
        }
    }

    @ViewBuilder
    private func playerStage(width: CGFloat, height: CGFloat, isWide: Bool, isFullscreenWindow: Bool) -> some View {
        ZStack {
            VideoSurfaceView(
                player: player.player,
                fillScreen: localStore.settings.fitModeFill && width < 600,
                autoPip: localStore.settings.autoPipOnLeave,
                pipTrigger: pipTrigger
            )
            .frame(width: width, height: height)
            .contentShape(Rectangle())
            .onTapGesture {
                withAnimation(.easeInOut(duration: 0.18)) { showControls.toggle() }
                if showControls { scheduleAutoHide() }
            }
            .onLongPressGesture(minimumDuration: 0.35, pressing: { pressing in
                if pressing {
                    guard !isLongPressingSpeed else { return }
                    savedRateBeforeLongPress = player.playbackRate
                    wasPlayingBeforeLongPress = player.isPlaying
                    activeLongPressRate = player.playbackRate >= 2.0 ? 3.0 : 2.0
                    isLongPressingSpeed = true
                    player.player.rate = activeLongPressRate
                } else if isLongPressingSpeed {
                    isLongPressingSpeed = false
                    if wasPlayingBeforeLongPress {
                        player.player.rate = savedRateBeforeLongPress
                    } else {
                        player.player.pause()
                    }
                }
            }, perform: {})
            .gesture(
                DragGesture(minimumDistance: 36)
                    .onEnded { val in
                        if val.translation.height < -60 { goNextEpisode() }
                        else if val.translation.height > 60 { goPrevEpisode() }
                    }
            )

            // Long-press speed indicator
            if isLongPressingSpeed {
                VStack {
                    Text(String(format: "%.0fx 倍速快进中", activeLongPressRate))
                        .font(.caption.bold())
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(Color.black.opacity(0.75), in: Capsule())
                        .padding(.top, 56)
                    Spacer()
                }
            }

            // Quiet episode badge on switch
            if episodeBadgeVisible && !showControls {
                VStack {
                    HStack {
                        Text("第\(currentEpisodeIndex)/\(max(episodes.count, currentSummary.episodeCount))集")
                            .font(.caption.bold())
                            .foregroundStyle(.white.opacity(0.9))
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .background(Color.black.opacity(0.5), in: Capsule())
                            .padding(.leading, 16)
                            .padding(.top, 16)
                        Spacer()
                    }
                    Spacer()
                }
            }

            if player.isBuffering {
                ProgressView()
                    .scaleEffect(1.3)
                    .tint(.white)
            }

            if let err = player.errorText {
                VStack(spacing: 12) {
                    Text(err).foregroundStyle(.white).multilineTextAlignment(.center)
                    Button("重试本集") {
                        if episodes.isEmpty {
                            Task { await loadSeries(currentSummary, startEp: currentEpisodeIndex, startPosMs: target.startPositionMs) }
                        } else {
                            playEpisode(index: currentEpisodeIndex, startMs: player.currentTimeMs)
                        }
                    }
                        .buttonStyle(.borderedProminent)
                        .tint(PiguoTheme.coralRed)
                }
                .padding()
                .background(Color.black.opacity(0.8), in: RoundedRectangle(cornerRadius: 16))
            }

            // End of series suggestion overlay
            if let suggestion = endSuggestion {
                VStack(spacing: 14) {
                    Text("本季已播完").font(.title3.bold())
                    if let nextSeason = suggestion.nextSeason {
                        Button {
                            endSuggestion = nil
                            Task { await loadSeries(nextSeason.summary, startEp: 1, startPosMs: 0) }
                        } label: {
                            Label("续播 \(nextSeason.displayLabel)：\(nextSeason.summary.title)", systemImage: "forward.end.fill")
                                .padding(.horizontal, 18)
                                .padding(.vertical, 10)
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(PiguoTheme.coralRed)
                    } else if let rec = suggestion.recommended {
                        Button {
                            endSuggestion = nil
                            Task { await loadSeries(rec.summary, startEp: 1, startPosMs: 0) }
                        } label: {
                            Label("接着看：\(rec.summary.title)", systemImage: "play.fill")
                                .padding(.horizontal, 18)
                                .padding(.vertical, 10)
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(PiguoTheme.coralRed)
                    }
                    Button("返回") { onClose() }.buttonStyle(.bordered)
                }
                .padding(24)
                .background(PiguoTheme.surfaceDark.opacity(0.95), in: RoundedRectangle(cornerRadius: 20))
                .padding()
            }

            // Auto-clean thin bottom progress bar
            if !showControls && localStore.settings.showAutoCleanProgressLine && player.durationMs > 0 {
                VStack {
                    Spacer()
                    ProgressView(value: Double(player.currentTimeMs), total: Double(max(1, player.durationMs)))
                        .tint(PiguoTheme.coralRed)
                        .frame(height: 2)
                }
            }

            // Full HUD Controls
            if showControls {
                VStack {
                    // Top bar
                    HStack(spacing: 12) {
                        Button {
                            player.persistCurrentProgress()
                            onClose()
                        } label: {
                            Image(systemName: "chevron.backward")
                                .font(.system(size: 18, weight: .bold))
                                .foregroundStyle(.white)
                                .padding(10)
                                .background(Color.black.opacity(0.45), in: Circle())
                        }
                        .buttonStyle(.plain)

                        VStack(alignment: .leading, spacing: 2) {
                            Text(currentSummary.title)
                                .font(.headline)
                                .foregroundStyle(.white)
                                .lineLimit(1)
                            Text("第\(currentEpisodeIndex)集 / 共\(max(episodes.count, currentSummary.episodeCount))集")
                                .font(.caption)
                                .foregroundStyle(.white.opacity(0.8))
                        }

                        Spacer()

                        if let q = detail?.quality ?? currentSummary.quality {
                            Button { showQualitySheet = true } label: {
                                QualityCompactBadge(report: q)
                            }
                            .buttonStyle(.plain)
                        }

                        Button { pipTrigger += 1 } label: {
                            Image(systemName: "pip.enter")
                                .foregroundStyle(.white)
                                .padding(9)
                                .background(Color.black.opacity(0.45), in: Circle())
                        }
                        .buttonStyle(.plain)

                        if isWide {
                            Button {
                                withAnimation { showSideEpisodes.toggle() }
                            } label: {
                                Image(systemName: showSideEpisodes ? "sidebar.right" : "list.bullet")
                                    .foregroundStyle(.white)
                                    .padding(9)
                                    .background(Color.black.opacity(0.45), in: Circle())
                            }
                            .buttonStyle(.plain)
                        }

                        if isFullscreenWindow {
                            FullscreenBatteryTimeBadge(monitor: batteryMonitor)
                        }
                    }
                    .padding()
                    .background(LinearGradient(colors: [.black.opacity(0.72), .clear], startPoint: .top, endPoint: .bottom))

                    Spacer()

                    // Bottom bar
                    VStack(spacing: 10) {
                        HStack(spacing: 10) {
                            Text(ErrorMessages.formatDuration(Int64(draggingSeek ? seekSliderValue : Double(player.currentTimeMs))))
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(.white.opacity(0.9))
                            Slider(
                                value: $seekSliderValue,
                                in: 0...Double(max(1, player.durationMs)),
                                onEditingChanged: { editing in
                                    draggingSeek = editing
                                    if !editing {
                                        player.seek(toMs: Int64(seekSliderValue))
                                        scheduleAutoHide()
                                    }
                                }
                            )
                            .tint(PiguoTheme.coralRed)
                            Text(ErrorMessages.formatDuration(player.durationMs))
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(.white.opacity(0.9))
                        }

                        HStack(spacing: 16) {
                            Button { goPrevEpisode() } label: {
                                Image(systemName: "backward.end.fill").font(.title3)
                            }
                            .disabled(currentEpisodeIndex <= 1)

                            Button {
                                player.togglePlayPause()
                                scheduleAutoHide()
                            } label: {
                                Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                                    .font(.title2)
                            }

                            Button { goNextEpisode() } label: {
                                Image(systemName: "forward.end.fill").font(.title3)
                            }
                            .disabled(!episodes.isEmpty && currentEpisodeIndex >= episodes.count)

                            Spacer()

                            // Speed menu
                            Menu {
                                ForEach([Float(0.75), 1.0, 1.25, 1.5, 2.0, 2.5, 3.0], id: \.self) { r in
                                    Button("\(String(format: r == floor(r) ? "%.0fx" : "%.2fx", r))") { player.setRate(r) }
                                }
                            } label: {
                                Text(String(format: player.playbackRate == floor(player.playbackRate) ? "%.0fx" : "%.2fx", player.playbackRate))
                                    .font(.caption.bold())
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 5)
                                    .background(Color.white.opacity(0.18), in: Capsule())
                            }

                            // Quality menu
                            if !player.availableVariants.isEmpty {
                                Menu {
                                    ForEach(Array(player.availableVariants.enumerated()), id: \.offset) { _, v in
                                        Button("\(v.quality) (\(v.codec.uppercased()))") { player.switchQuality(to: v) }
                                    }
                                } label: {
                                    Text(player.activeQualityLabel.isEmpty ? "画质" : player.activeQualityLabel)
                                        .font(.caption.bold())
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 5)
                                        .background(Color.white.opacity(0.18), in: Capsule())
                                }
                            }

                            // Sleep timer menu
                            Menu {
                                Button("关闭定时") { player.setSleepTimer(.off) }
                                Button("播完本集") { player.setSleepTimer(.episodes(1)) }
                                Button("播完 3 集") { player.setSleepTimer(.episodes(3)) }
                                Button("播完 5 集") { player.setSleepTimer(.episodes(5)) }
                                Button("15 分钟后") { player.setSleepTimer(.minutes(15)) }
                                Button("30 分钟后") { player.setSleepTimer(.minutes(30)) }
                                Button("60 分钟后") { player.setSleepTimer(.minutes(60)) }
                            } label: {
                                Label(player.sleepRemainingLabel.isEmpty ? "定时" : player.sleepRemainingLabel, systemImage: "moon.zzz")
                                    .font(.caption.bold())
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 5)
                                    .background(player.sleepTimerMode == .off ? Color.white.opacity(0.18) : PiguoTheme.coralRed.opacity(0.85), in: Capsule())
                            }

                            if !isWide {
                                Button { showEpisodeSheet = true } label: {
                                    Text("选集")
                                        .font(.caption.bold())
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 5)
                                        .background(PiguoTheme.coralRed.opacity(0.9), in: Capsule())
                                }
                            }
                        }
                        .foregroundStyle(.white)
                    }
                    .padding()
                    .background(LinearGradient(colors: [.clear, .black.opacity(0.8)], startPoint: .top, endPoint: .bottom))
                }
            }
        }
        .frame(width: width, height: height)
        .clipped()
    }

    private var episodeSidePanel: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(currentSummary.title)
                    .font(.headline.bold())
                    .lineLimit(1)
                Spacer()
                Button {
                    accountManager.toggleFavoriteAndSync(currentSummary)
                } label: {
                    Image(systemName: localStore.isFavorite(currentSummary.seriesId) ? "heart.fill" : "heart")
                        .foregroundStyle(localStore.isFavorite(currentSummary.seriesId) ? PiguoTheme.coralRed : PiguoTheme.textSecondary)
                }
                .buttonStyle(.plain)
            }
            .padding()
            Divider().overlay(Color.white.opacity(0.08))
            episodeGridContent
        }
    }

    private var episodeGridContent: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let seasons = related?.seasons, seasons.count >= 2 {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(seasons) { s in
                                Button {
                                    Task { await loadSeries(s.summary, startEp: 1, startPosMs: 0) }
                                } label: {
                                    Text(s.displayLabel)
                                        .font(.caption.bold())
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 6)
                                        .background(s.isCurrent ? PiguoTheme.coralRed : PiguoTheme.surfaceElevated, in: Capsule())
                                        .foregroundStyle(.white)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }

                if loadingDetail && episodes.isEmpty {
                    ProgressView("加载分集列表...")
                        .frame(maxWidth: .infinity)
                        .padding(.top, 40)
                } else {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 56), spacing: 8)], spacing: 8) {
                        ForEach(episodes) { ep in
                            let active = ep.index == currentEpisodeIndex
                            Button {
                                showEpisodeSheet = false
                                playEpisode(index: ep.index, startMs: 0)
                            } label: {
                                Text("\(ep.index)")
                                    .font(.subheadline.weight(active ? .bold : .medium))
                                    .frame(maxWidth: .infinity, minHeight: 42)
                                    .background(active ? PiguoTheme.coralRed : PiguoTheme.surfaceElevated, in: RoundedRectangle(cornerRadius: 8))
                                    .foregroundStyle(.white)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                if let rel = related?.related, !rel.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("相关好剧").font(.subheadline.bold()).padding(.top, 8)
                        ForEach(rel.prefix(4)) { r in
                            Button {
                                showEpisodeSheet = false
                                Task { await loadSeries(r.summary, startEp: 1, startPosMs: 0) }
                            } label: {
                                HStack(spacing: 10) {
                                    AsyncImage(url: URL(string: r.summary.cover)) { phase in
                                        if case .success(let img) = phase { img.resizable().aspectRatio(contentMode: .fill) }
                                        else { PiguoTheme.surfaceElevated }
                                    }
                                    .frame(width: 44, height: 60)
                                    .clipShape(RoundedRectangle(cornerRadius: 6))
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(r.summary.title).font(.caption.bold()).lineLimit(2).foregroundStyle(PiguoTheme.textPrimary)
                                        Text(r.summary.episodeCount > 0 ? "共\(r.summary.episodeCount)集" : r.badge).font(.caption2).foregroundStyle(PiguoTheme.textSecondary)
                                    }
                                    Spacer()
                                }
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .padding()
        }
    }

    private func loadSeries(_ summary: DramaSummary, startEp: Int, startPosMs: Int64) async {
        currentSummary = summary
        currentEpisodeIndex = max(1, startEp)
        loadingDetail = true
        endSuggestion = nil
        detail = nil
        related = nil
        player.errorText = nil
        do {
            let d = try await container.apiClient.fetchSeriesDetail(seriesId: summary.seriesId)
            detail = d
            currentSummary = HomeFeedPolicy.mergeDetailIntoSummary(summary, detail: d)
            loadingDetail = false
            playEpisode(index: min(max(1, startEp), d.episodes.count), startMs: startPosMs)
            related = try? await container.apiClient.fetchRelatedDramas(current: currentSummary)
        } catch {
            loadingDetail = false
            player.errorText = ErrorMessages.friendly(error, fallback: "加载分集失败，请重试")
        }
    }

    private func playEpisode(index: Int, startMs: Int64) {
        guard let ep = episodes.first(where: { $0.index == index }) else { return }
        currentEpisodeIndex = index
        endSuggestion = nil
        lastSavedSecond = -1
        lastConsumeWallMs = 0
        player.loadEpisode(
            seriesId: currentSummary.seriesId,
            title: currentSummary.title,
            cover: currentSummary.cover,
            vid: ep.vid,
            episodeIndex: ep.index,
            totalEpisodes: episodes.count,
            startPositionMs: startMs,
            feedEntryId: currentSummary.feedEntryId
        )
        episodeBadgeTask?.cancel()
        episodeBadgeVisible = true
        episodeBadgeTask = Task {
            try? await Task.sleep(nanoseconds: 6_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { episodeBadgeVisible = false }
        }
        scheduleAutoHide()
    }

    private func handleEpisodeFinished() {
        let isLastEpisode = !episodes.isEmpty && currentEpisodeIndex >= episodes.count
        if isLastEpisode {
            localStore.markFeedSeen(
                seriesId: currentSummary.seriesId,
                recFilterInfo: currentSummary.recFilterInfo,
                feedEntryId: currentSummary.feedEntryId,
                tier: LocalStore.tierCompleted
            )
        }
        guard localStore.settings.autoPlayNext else { return }
        if currentEpisodeIndex < episodes.count {
            playEpisode(index: currentEpisodeIndex + 1, startMs: 0)
        } else {
            endSuggestion = ResumePlaybackPolicy.resolveSeriesEndSuggestion(
                bundle: related,
                currentSeriesId: currentSummary.seriesId
            )
        }
    }

    private func goNextEpisode() {
        if currentEpisodeIndex < episodes.count {
            playEpisode(index: currentEpisodeIndex + 1, startMs: 0)
        }
    }

    private func goPrevEpisode() {
        if currentEpisodeIndex > 1 {
            playEpisode(index: currentEpisodeIndex - 1, startMs: 0)
        }
    }

    private func scheduleAutoHide() {
        hideTask?.cancel()
        guard localStore.settings.autoCleanFullSeriesPlayer,
              player.isPlaying,
              !draggingSeek,
              !isLongPressingSpeed,
              !showEpisodeSheet,
              !showQualitySheet,
              player.errorText == nil,
              endSuggestion == nil else { return }
        hideTask = Task {
            try? await Task.sleep(nanoseconds: 3_500_000_000)
            guard !Task.isCancelled,
                  player.isPlaying,
                  !draggingSeek,
                  !isLongPressingSpeed,
                  !showEpisodeSheet,
                  !showQualitySheet,
                  player.errorText == nil,
                  endSuggestion == nil else { return }
            await MainActor.run {
                withAnimation(.easeInOut(duration: 0.25)) { showControls = false }
            }
        }
    }
}
