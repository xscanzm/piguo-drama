// SPDX-License-Identifier: GPL-3.0-only
import AVFoundation
import PiguoCore
import SwiftUI

struct SeriesLaunchTarget: Identifiable, Hashable {
    let id = UUID()
    let summary: DramaSummary
    let startEpisodeIndex: Int
    let startPositionMs: Int64

    static func == (lhs: SeriesLaunchTarget, rhs: SeriesLaunchTarget) -> Bool {
        lhs.id == rhs.id
    }

    func hash(into hasher: inout Hasher) {
        hasher.combine(id)
    }
}

final class AppContainer: ObservableObject {
    let localStore: LocalStore
    let apiClient: HongguoApiClient
    let accountManager: AccountManager

    init() {
        let store = LocalStore(baseDirectory: LocalStore.defaultAppDirectory(), useKeychain: true)
        let api = HongguoApiClient(
            httpClient: .shared,
            ratingCacheFile: store.ratingCacheFile,
            deviceIdentityFile: store.deviceIdentityFile,
            authSessionProvider: { [weak store] in store?.authSession },
            guestWebCookiesLoader: { [weak store] in store?.loadGuestWebCookies() ?? [:] },
            guestWebCookiesSaver: { [weak store] cookies in store?.saveGuestWebCookies(cookies) }
        )
        api.hydrateDislikedSeriesIds(store.feedPreferences.dislikedSeriesIds)
        api.hydrateSeenState(
            entryIds: store.recentSeenFeedEntryIds(),
            seriesIds: store.recentSeenSeriesIds()
        )
        self.localStore = store
        self.apiClient = api
        self.accountManager = AccountManager(httpClient: .shared, localStore: store, apiClient: api)
        LocalLoopbackProxy.shared.ensureRunning()
    }
}

@main
struct PiguoDramaApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var container = AppContainer()

    init() {
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .moviePlayback, options: [.allowAirPlay])
            try session.setActive(true)
        } catch {
            // Audio session activation may retry when playback begins
        }
    }

    var body: some Scene {
        WindowGroup {
            RootNavigationView()
                .environmentObject(container)
                .environmentObject(container.localStore)
                .environmentObject(container.accountManager)
                .preferredColorScheme(.dark)
                .tint(PiguoTheme.coralRed)
                .onChange(of: scenePhase) { phase in
                    if phase == .background {
                        container.localStore.flushSeenFeed()
                    }
                }
        }
    }
}
