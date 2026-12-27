// SPDX-License-Identifier: GPL-3.0-only
import PiguoCore
import SwiftUI

enum MainTab: String, CaseIterable, Identifiable {
    case home
    case theater
    case library
    case profile

    var id: String { rawValue }

    var title: String {
        switch self {
        case .home: return "推荐"
        case .theater: return "剧场"
        case .library: return "追剧"
        case .profile: return "我的"
        }
    }

    var systemImage: String {
        switch self {
        case .home: return "play.rectangle.fill"
        case .theater: return "square.grid.2x2.fill"
        case .library: return "heart.fill"
        case .profile: return "person.crop.circle.fill"
        }
    }
}

struct RootNavigationView: View {
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @EnvironmentObject private var localStore: LocalStore

    @State private var selectedTab: MainTab = .home
    @State private var playerTarget: SeriesLaunchTarget? = nil
    @State private var showResumePrompt = false
    @State private var checkedAutoResume = false

    var body: some View {
        Group {
            if horizontalSizeClass == .regular {
                // iPad landscape / wide Split View: sleek collapsible sidebar rail
                HStack(spacing: 0) {
                    VStack(spacing: 8) {
                        VStack(spacing: 4) {
                            Image(systemName: "play.tv.fill")
                                .font(.system(size: 24, weight: .bold))
                                .foregroundStyle(PiguoTheme.coralRed)
                            Text("皮果")
                                .font(.system(size: 11, weight: .bold))
                                .foregroundStyle(PiguoTheme.textSecondary)
                        }
                        .padding(.top, 20)
                        .padding(.bottom, 16)

                        ForEach(MainTab.allCases) { tab in
                            let active = selectedTab == tab
                            Button {
                                selectedTab = tab
                            } label: {
                                VStack(spacing: 4) {
                                    Image(systemName: tab.systemImage)
                                        .font(.system(size: 20, weight: active ? .bold : .regular))
                                    Text(tab.title)
                                        .font(.system(size: 11, weight: active ? .semibold : .regular))
                                }
                                .frame(width: 64, height: 56)
                                .foregroundStyle(active ? PiguoTheme.coralRed : PiguoTheme.textSecondary)
                                .background(active ? PiguoTheme.coralRed.opacity(0.14) : .clear, in: RoundedRectangle(cornerRadius: 14))
                            }
                            .buttonStyle(.plain)
                        }
                        Spacer()
                    }
                    .frame(width: 78)
                    .background(PiguoTheme.surfaceDark)

                    Divider().overlay(Color.white.opacity(0.08))

                    tabContent
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
                .background(PiguoTheme.bgBlack)
            } else {
                // Compact Split View / iPad Slide Over / iPhone
                TabView(selection: $selectedTab) {
                    HomeFeedView(isVisible: selectedTab == .home && playerTarget == nil, onOpenSeries: openSeries)
                        .tabItem { Label(MainTab.home.title, systemImage: MainTab.home.systemImage) }
                        .tag(MainTab.home)
                    TheaterView(onOpenSeries: openSeries)
                        .tabItem { Label(MainTab.theater.title, systemImage: MainTab.theater.systemImage) }
                        .tag(MainTab.theater)
                    LibraryView(onOpenSeries: openSeries)
                        .tabItem { Label(MainTab.library.title, systemImage: MainTab.library.systemImage) }
                        .tag(MainTab.library)
                    ProfileView()
                        .tabItem { Label(MainTab.profile.title, systemImage: MainTab.profile.systemImage) }
                        .tag(MainTab.profile)
                }
            }
        }
        .fullScreenCover(item: $playerTarget) { target in
            SeriesPlayerView(target: target) {
                playerTarget = nil
            }
        }
        .onAppear {
            if !checkedAutoResume {
                checkedAutoResume = true
                if ResumePlaybackPolicy.isEligibleForAutoResume(
                    state: localStore.resumeState,
                    autoResumeEnabled: localStore.settings.autoResumeOnLaunch
                ) {
                    showResumePrompt = true
                }
            }
        }
        .alert("继续上次观看？", isPresented: $showResumePrompt) {
            Button("取消", role: .cancel) {}
            Button("继续观看") {
                if let rs = localStore.resumeState {
                    openSeries(
                        DramaSummary(seriesId: rs.seriesId, title: rs.title, cover: rs.cover, episodeCount: rs.totalEpisodes),
                        episodeIndex: rs.episodeIndex,
                        positionMs: rs.positionMs
                    )
                }
            }
        } message: {
            if let rs = localStore.resumeState {
                Text("《\(rs.title)》第 \(rs.episodeIndex) 集 · \(ErrorMessages.formatDuration(rs.positionMs))")
            }
        }
    }

    @ViewBuilder
    private var tabContent: some View {
        switch selectedTab {
        case .home:
            HomeFeedView(isVisible: playerTarget == nil, onOpenSeries: openSeries)
        case .theater:
            TheaterView(onOpenSeries: openSeries)
        case .library:
            LibraryView(onOpenSeries: openSeries)
        case .profile:
            ProfileView()
        }
    }

    private func openSeries(_ summary: DramaSummary, episodeIndex: Int = 1, positionMs: Int64 = 0) {
        playerTarget = SeriesLaunchTarget(summary: summary, startEpisodeIndex: max(1, episodeIndex), startPositionMs: max(0, positionMs))
    }
}
