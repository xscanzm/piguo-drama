// SPDX-License-Identifier: GPL-3.0-only
import AVFoundation
import AVKit
import Combine
import Foundation
import MediaPlayer
import PiguoCore
import UIKit

enum SleepTimerMode: Equatable {
    case off
    case minutes(Int)
    case episodes(Int)
}

@MainActor
final class DramaPlayerController: ObservableObject {
    let player = AVPlayer()

    @Published var isPlaying = false
    @Published var isBuffering = false
    @Published var errorText: String? = nil
    @Published var currentTimeMs: Int64 = 0
    @Published var durationMs: Int64 = 0
    @Published var playbackRate: Float = 1.0
    @Published var activeQualityLabel: String = ""
    @Published var availableVariants: [PlayVariant] = []
    @Published var activeVariant: PlayVariant? = nil
    @Published var sleepTimerMode: SleepTimerMode = .off
    @Published var sleepRemainingLabel: String = ""
    @Published var canPlayPiP = false

    private var timeObserver: Any?
    private var statusObservation: NSKeyValueObservation?
    private var bufferObservation: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?
    private var failObserver: NSObjectProtocol?
    private var loadTask: Task<Void, Never>?
    private var sleepTickTask: Task<Void, Never>?
    private var sleepDeadline: Date?
    private var sleepEpisodesLeft = 0
    private var didSkipOutroForCurrent = false
    private var currentTitle = ""
    private var currentSubtitle = ""
    private var currentSeriesId = ""
    private var currentVid = ""
    private var currentEpisodeIndex = 1
    private var currentTotalEpisodes = 0
    private var currentCover = ""
    private var triedFallbackDownload = false

    var onEpisodeFinished: (() -> Void)?
    var onRemotePrev: (() -> Void)?
    var onRemoteNext: (() -> Void)?
    var onProgressTick: ((Int64, Int64) -> Void)?

    private weak var localStore: LocalStore?
    private weak var apiClient: HongguoApiClient?
    private weak var accountManager: AccountManager?

    init() {
        player.automaticallyWaitsToMinimizeStalling = true
        player.actionAtItemEnd = .pause
        setupRemoteCommands()
        installTimeObserver()
        LocalLoopbackProxy.shared.onStreamingUnsupported = { [weak self] url in
            Task { @MainActor [weak self] in
                guard let self, self.activeVariant?.url == url, !self.triedFallbackDownload else { return }
                await self.fallbackDownloadAndDecryptCurrent()
            }
        }
    }

    func attach(localStore: LocalStore, apiClient: HongguoApiClient, accountManager: AccountManager) {
        self.localStore = localStore
        self.apiClient = apiClient
        self.accountManager = accountManager
        self.playbackRate = localStore.settings.playbackSpeed
    }

    private func installTimeObserver() {
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.4, preferredTimescale: 600), queue: .main) { [weak self] time in
            MainActor.assumeIsolated {
                guard let self else { return }
                let ms = Int64(max(0, time.seconds * 1000))
                self.currentTimeMs = ms
                if let dur = self.player.currentItem?.duration, dur.isNumeric && dur.seconds.isFinite && dur.seconds > 0 {
                    self.durationMs = Int64(dur.seconds * 1000)
                }
                self.isPlaying = self.player.rate > 0.01 && self.player.timeControlStatus == .playing
                self.isBuffering = self.player.timeControlStatus == .waitingToPlayAtSpecifiedRate
                self.updateNowPlaying()
                self.onProgressTick?(self.currentTimeMs, self.durationMs)
                self.checkSkipOutro()
            }
        }
    }

    private func checkSkipOutro() {
        guard let skipSec = localStore?.settings.skipEndingSec, skipSec > 0,
              durationMs > Int64((skipSec + 8) * 1000),
              !didSkipOutroForCurrent, isPlaying else { return }
        let remMs = durationMs - currentTimeMs
        if remMs > 0 && remMs <= Int64(skipSec * 1000) {
            didSkipOutroForCurrent = true
            handlePlaybackEnded()
        }
    }

    func loadEpisode(
        seriesId: String,
        title: String,
        cover: String,
        vid: String,
        episodeIndex: Int,
        totalEpisodes: Int,
        startPositionMs: Int64 = 0,
        preferredQuality: QualityPreference? = nil
    ) {
        loadTask?.cancel()
        currentSeriesId = seriesId
        currentTitle = title
        currentSubtitle = "第\(episodeIndex)集" + (totalEpisodes > 0 ? " / 共\(totalEpisodes)集" : "")
        currentCover = cover
        currentVid = vid
        currentEpisodeIndex = episodeIndex
        currentTotalEpisodes = totalEpisodes
        didSkipOutroForCurrent = false
        triedFallbackDownload = false
        errorText = nil
        isBuffering = true
        currentTimeMs = 0
        durationMs = 0

        guard let api = apiClient else { return }
        let pref = preferredQuality ?? QualityPreference.fromKey(localStore?.settings.quality ?? "auto")

        loadTask = Task { [weak self] in
            do {
                let result = try await api.fetchEpisodePlayInfo(vid: vid, preferredQuality: pref, seriesId: seriesId)
                guard !Task.isCancelled, let self else { return }
                self.availableVariants = result.variants
                guard let chosen = result.variants.first else {
                    throw PiguoError.message("本集暂无可用片源")
                }
                self.playVariant(chosen, startPositionMs: startPositionMs)
            } catch {
                guard !Task.isCancelled, let self else { return }
                self.isBuffering = false
                self.errorText = ErrorMessages.friendly(error, fallback: "本集片源加载失败，请点击重试")
            }
        }
    }

    func switchQuality(to variant: PlayVariant) {
        let pos = currentTimeMs
        playVariant(variant, startPositionMs: pos)
    }

    private func playVariant(_ variant: PlayVariant, startPositionMs: Int64) {
        activeVariant = variant
        activeQualityLabel = variant.quality
        errorText = nil
        isBuffering = true
        player.volume = 1.0

        LocalLoopbackProxy.shared.ensureRunning()
        guard let proxyURL = LocalLoopbackProxy.shared.registerStream(variant: variant) else {
            errorText = "本地播放代理启动失败"
            isBuffering = false
            return
        }
        replaceItem(url: proxyURL, startPositionMs: startPositionMs)
    }

    private func replaceItem(url: URL, startPositionMs: Int64) {
        if let endObs = endObserver { NotificationCenter.default.removeObserver(endObs) }
        if let failObs = failObserver { NotificationCenter.default.removeObserver(failObs) }

        let item = AVPlayerItem(url: url)
        item.preferredForwardBufferDuration = 12
        statusObservation = item.observe(\.status, options: [.new]) { [weak self] obsItem, _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                switch obsItem.status {
                case .readyToPlay:
                    self.isBuffering = false
                    if startPositionMs > 1000 {
                        let target = CMTime(seconds: Double(startPositionMs) / 1000.0, preferredTimescale: 600)
                        await self.player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero)
                    }
                    self.player.playImmediately(atRate: self.playbackRate)
                    self.isPlaying = true
                    self.updateNowPlaying()
                case .failed:
                    if !self.triedFallbackDownload, self.activeVariant?.contentKeyHex != nil {
                        await self.fallbackDownloadAndDecryptCurrent()
                    } else {
                        self.isBuffering = false
                        self.errorText = "视频播放异常，可切换清晰度或点击重试"
                    }
                default:
                    break
                }
            }
        }
        bufferObservation = item.observe(\.isPlaybackLikelyToKeepUp, options: [.new]) { [weak self] obsItem, _ in
            Task { @MainActor [weak self] in
                if obsItem.isPlaybackLikelyToKeepUp { self?.isBuffering = false }
            }
        }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in self?.handlePlaybackEnded() }
        }
        failObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if !self.triedFallbackDownload, self.activeVariant?.contentKeyHex != nil {
                    await self.fallbackDownloadAndDecryptCurrent()
                } else {
                    self.errorText = "播放中断，请点击重试"
                }
            }
        }
        player.replaceCurrentItem(with: item)
    }

    /// Fallback for fMP4 / subsample / moov delta 1-7 streams: download encrypted MP4, decrypt locally, play file:// URL.
    private func fallbackDownloadAndDecryptCurrent() async {
        guard let variant = activeVariant, let keyHex = variant.contentKeyHex, let url = URL(string: variant.url) else { return }
        let keyBytes = ByteHelpers.hexToBytes(keyHex)
        guard keyBytes.count == 16 else { return }
        triedFallbackDownload = true
        isBuffering = true
        errorText = nil
        let resumePos = currentTimeMs
        do {
            var req = URLRequest(url: url, timeoutInterval: 30)
            if !variant.userAgent.isEmpty { req.setValue(variant.userAgent, forHTTPHeaderField: "User-Agent") }
            if !variant.referer.isEmpty { req.setValue(variant.referer, forHTTPHeaderField: "Referer") }
            let (tmpURL, _) = try await URLSession.shared.download(for: req)
            let outURL = FileManager.default.temporaryDirectory.appendingPathComponent("piguo_dec_\(currentVid).mp4")
            try? FileManager.default.removeItem(at: outURL)
            try Mp4CencDecryptor.decryptFile(inputURL: tmpURL, outputURL: outURL, key16: keyBytes)
            try? FileManager.default.removeItem(at: tmpURL)
            replaceItem(url: outURL, startPositionMs: resumePos)
        } catch {
            isBuffering = false
            errorText = ErrorMessages.friendly(error, fallback: "片源解码失败，请切换画质重试")
        }
    }

    private func handlePlaybackEnded() {
        if case .episodes = sleepTimerMode {
            sleepEpisodesLeft -= 1
            if sleepEpisodesLeft <= 0 {
                stopSleepTimer()
                pause()
                return
            }
            sleepRemainingLabel = "剩余 \(sleepEpisodesLeft) 集"
        }
        if let onEpisodeFinished {
            onEpisodeFinished()
        } else {
            isPlaying = false
        }
    }

    func togglePlayPause() {
        if isPlaying {
            pause()
        } else {
            play()
        }
    }

    func play() {
        player.volume = 1.0
        player.playImmediately(atRate: playbackRate)
        isPlaying = true
        updateNowPlaying()
    }

    func pause() {
        player.pause()
        isPlaying = false
        updateNowPlaying()
    }

    func stop() {
        loadTask?.cancel()
        player.pause()
        player.replaceCurrentItem(with: nil)
        isPlaying = false
        isBuffering = false
    }

    func seek(toMs ms: Int64) {
        let clamped = max(0, min(ms, max(0, durationMs)))
        let t = CMTime(seconds: Double(clamped) / 1000.0, preferredTimescale: 600)
        player.seek(to: t, toleranceBefore: .zero, toleranceAfter: .zero)
        currentTimeMs = clamped
        updateNowPlaying()
    }

    func setRate(_ rate: Float) {
        playbackRate = rate
        if isPlaying { player.rate = rate }
        localStore?.updateSettings { $0.playbackSpeed = rate }
    }

    func setSleepTimer(_ mode: SleepTimerMode) {
        stopSleepTimer()
        sleepTimerMode = mode
        switch mode {
        case .off:
            sleepRemainingLabel = ""
        case .episodes(let count):
            sleepEpisodesLeft = count
            sleepRemainingLabel = "剩余 \(count) 集"
        case .minutes(let mins):
            let deadline = Date().addingTimeInterval(TimeInterval(mins * 60))
            sleepDeadline = deadline
            sleepTickTask = Task { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 500_000_000)
                    guard let self, let dl = self.sleepDeadline else { break }
                    let rem = dl.timeIntervalSinceNow
                    if rem <= 0 {
                        self.stopSleepTimer()
                        self.pause()
                        break
                    }
                    if rem <= 10 {
                        self.player.volume = Float(max(0.05, rem / 10.0))
                    }
                    let m = Int(rem) / 60
                    let s = Int(rem) % 60
                    self.sleepRemainingLabel = String(format: "%02d:%02d", m, s)
                }
            }
        }
    }

    func stopSleepTimer() {
        sleepTickTask?.cancel()
        sleepTickTask = nil
        sleepDeadline = nil
        sleepEpisodesLeft = 0
        sleepTimerMode = .off
        sleepRemainingLabel = ""
        player.volume = 1.0
    }

    private func setupRemoteCommands() {
        let cc = MPRemoteCommandCenter.shared()
        cc.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.play() }
            return .success
        }
        cc.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.pause() }
            return .success
        }
        cc.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.togglePlayPause() }
            return .success
        }
        cc.nextTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.onRemoteNext?() }
            return .success
        }
        cc.previousTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.onRemotePrev?() }
            return .success
        }
        cc.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            Task { @MainActor in self?.seek(toMs: Int64(e.positionTime * 1000)) }
            return .success
        }
    }

    private func updateNowPlaying() {
        guard !currentTitle.isEmpty else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: currentTitle,
            MPMediaItemPropertyArtist: currentSubtitle,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(currentTimeMs) / 1000.0,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? Double(playbackRate) : 0.0
        ]
        if durationMs > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = Double(durationMs) / 1000.0
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    func persistCurrentProgress() {
        guard !currentSeriesId.isEmpty, currentTimeMs >= 1000 else { return }
        localStore?.upsertHistory(
            seriesId: currentSeriesId,
            title: currentTitle,
            cover: currentCover,
            totalEpisodes: currentTotalEpisodes,
            episodeIndex: currentEpisodeIndex,
            positionMs: currentTimeMs,
            durationMs: durationMs
        )
        localStore?.saveResumeState(ResumePlaybackState(
            seriesId: currentSeriesId,
            title: currentTitle,
            cover: currentCover,
            vid: currentVid,
            qualityKey: localStore?.settings.quality ?? "auto",
            episodeIndex: currentEpisodeIndex,
            totalEpisodes: currentTotalEpisodes,
            positionMs: currentTimeMs,
            durationMs: durationMs
        ))
        accountManager?.reportWatchProgressAsync(
            seriesId: currentSeriesId,
            vid: currentVid,
            episodeIndex: currentEpisodeIndex,
            positionMs: currentTimeMs
        )
    }

    static func clearTempDecryptedCache() {
        let tmp = FileManager.default.temporaryDirectory
        if let files = try? FileManager.default.contentsOfDirectory(at: tmp, includingPropertiesForKeys: nil) {
            for f in files where f.lastPathComponent.hasPrefix("piguo_dec_") {
                try? FileManager.default.removeItem(at: f)
            }
        }
        LocalLoopbackProxy.shared.clearPlanCache()
    }

    static func tempCacheSizeBytes() -> Int64 {
        let tmp = FileManager.default.temporaryDirectory
        guard let files = try? FileManager.default.contentsOfDirectory(at: tmp, includingPropertiesForKeys: [.fileSizeKey]) else { return 0 }
        return files.filter { $0.lastPathComponent.hasPrefix("piguo_dec_") }.reduce(0) { acc, url in
            acc + Int64((try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
        }
    }
}
