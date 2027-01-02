// SPDX-License-Identifier: GPL-3.0-only
import PiguoCore
import SwiftUI
import UniformTypeIdentifiers

struct BackupDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    var text: String

    init(text: String) { self.text = text }
    init(configuration: ReadConfiguration) throws {
        self.text = configuration.file.regularFileContents.flatMap { String(data: $0, encoding: .utf8) } ?? ""
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

struct ProfileView: View {
    @EnvironmentObject private var container: AppContainer
    @EnvironmentObject private var localStore: LocalStore
    @EnvironmentObject private var accountManager: AccountManager

    @State private var showQrLogin = false
    @State private var showSmsLogin = false
    @State private var showWebLogin = false
    @State private var showExporter = false
    @State private var showImporter = false
    @State private var exportDoc = BackupDocument(text: "{}")
    @State private var alertMsg: String? = nil
    @State private var cacheBytes: Int64 = 0
    @State private var activeSeenCount: Int = 0
    @State private var latestUpdate: AppUpdateInfo? = nil
    @State private var checkingUpdate = false

    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.7.8"
    }

    var body: some View {
        NavigationStack {
            Form {
                // Account section
                Section("账号与同步") {
                    if let session = localStore.authSession {
                        HStack(spacing: 12) {
                            Image(systemName: "person.crop.circle.fill")
                                .font(.system(size: 40))
                                .foregroundStyle(PiguoTheme.coralRed)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(session.profile.nickname).font(.headline)
                                Text(accountManager.sessionExpired ? "登录态已过期，请重新登录" : "已连接红果账号")
                                    .font(.caption)
                                    .foregroundStyle(accountManager.sessionExpired ? PiguoTheme.goldAccent : PiguoTheme.textSecondary)
                            }
                            Spacer()
                            Button(accountManager.syncing ? "同步中..." : "同步") {
                                Task {
                                    let ok = await accountManager.syncCloudLibrary()
                                    alertMsg = ok ? "已完成追剧与历史同步" : "同步失败，请稍后重试"
                                }
                            }
                            .disabled(accountManager.syncing)
                        }
                        Button("退出登录", role: .destructive) { accountManager.logout() }
                    } else {
                        Text("不用登录也能直接看剧；登录后可同步追剧与观看历史。")
                            .font(.caption)
                            .foregroundStyle(PiguoTheme.textSecondary)
                        Button { showQrLogin = true } label: {
                            Label("扫码登录（推荐，iPad 大屏最顺手）", systemImage: "qrcode")
                        }
                        Button { showWebLogin = true } label: {
                            Label("官网页面登录", systemImage: "globe")
                        }
                        Button { showSmsLogin = true } label: {
                            Label("手机号短信登录", systemImage: "message")
                        }
                    }
                }

                // Playback settings
                Section("播放偏好") {
                    Picker("默认清晰度", selection: Binding(
                        get: { QualityPreference.fromKey(localStore.settings.quality) },
                        set: { val in localStore.updateSettings { $0.quality = val.key } }
                    )) {
                        ForEach(QualityPreference.allCases) { q in
                            Text(q.label).tag(q)
                        }
                    }

                    Toggle("自动连播下一集", isOn: Binding(
                        get: { localStore.settings.autoPlayNext },
                        set: { v in localStore.updateSettings { $0.autoPlayNext = v } }
                    ))
                    Toggle("启动时提示续播未看完剧集", isOn: Binding(
                        get: { localStore.settings.autoResumeOnLaunch },
                        set: { v in localStore.updateSettings { $0.autoResumeOnLaunch = v } }
                    ))
                    Toggle("全集页自动清屏", isOn: Binding(
                        get: { localStore.settings.autoCleanFullSeriesPlayer },
                        set: { v in localStore.updateSettings { $0.autoCleanFullSeriesPlayer = v } }
                    ))
                    Toggle("清屏时保留底部细进度线", isOn: Binding(
                        get: { localStore.settings.showAutoCleanProgressLine },
                        set: { v in localStore.updateSettings { $0.showAutoCleanProgressLine = v } }
                    ))
                    Toggle("切回桌面自动画中画", isOn: Binding(
                        get: { localStore.settings.autoPipOnLeave },
                        set: { v in localStore.updateSettings { $0.autoPipOnLeave = v } }
                    ))
                    Toggle("自动跳过片尾 5 秒", isOn: Binding(
                        get: { localStore.settings.skipEndingSec > 0 },
                        set: { v in localStore.updateSettings { $0.skipEndingSec = v ? 5 : 0 } }
                    ))
                }

                // Storage & Backup
                Section("数据与备份（与 Android 互通）") {
                    Button {
                        exportDoc = BackupDocument(text: LocalBackupManager.exportToJson(store: localStore))
                        showExporter = true
                    } label: {
                        Label("导出本地 JSON 备份（不含登录凭据）", systemImage: "square.and.arrow.up")
                    }
                    Button {
                        showImporter = true
                    } label: {
                        Label("从 JSON 备份恢复", systemImage: "square.and.arrow.down")
                    }
                    Button(role: .destructive) {
                        DramaPlayerController.clearTempDecryptedCache()
                        cacheBytes = DramaPlayerController.tempCacheSizeBytes()
                        alertMsg = "已清理临时解密缓存"
                    } label: {
                        HStack {
                            Text("清理临时播放缓存")
                            Spacer()
                            Text(ByteCountFormatter.string(fromByteCount: cacheBytes, countStyle: .file))
                                .foregroundStyle(PiguoTheme.textSecondary)
                        }
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        Text("已记录去重 \(activeSeenCount) 部剧集（闪过5天/看过30天/看完永久）")
                            .font(.caption)
                            .foregroundStyle(PiguoTheme.textSecondary)
                        Button("清空已刷", role: .destructive) {
                            localStore.clearSeenFeed()
                            container.apiClient.resetFeedStateForAccountChange()
                            container.apiClient.hydrateDislikedSeriesIds(localStore.feedPreferences.dislikedSeriesIds)
                            activeSeenCount = localStore.activeSeenCount()
                            alertMsg = "已清空推荐去重记录"
                        }
                    }
                }

                // Version & Update
                Section("关于与更新") {
                    HStack {
                        Text("当前版本")
                        Spacer()
                        Text("v\(appVersion) (iPadOS 原生)")
                            .foregroundStyle(PiguoTheme.textSecondary)
                    }
                    Button {
                        Task { await checkUpdate() }
                    } label: {
                        HStack {
                            Text(checkingUpdate ? "正在检查..." : "检查 GitHub 最新版本")
                            Spacer()
                            if let u = latestUpdate {
                                Text(u.tagName).foregroundStyle(PiguoTheme.coralRed)
                            }
                        }
                    }
                    .disabled(checkingUpdate)

                    if let u = latestUpdate, let url = URL(string: u.htmlUrl) {
                        Link(destination: url) {
                            Label("打开 Releases 页面下载更新", systemImage: "arrow.up.right.square")
                        }
                    }
                    Text("开源协议 GPL-3.0 · 仅供个人学习与移动端技术研究")
                        .font(.caption2)
                        .foregroundStyle(PiguoTheme.textSecondary)
                }
            }
            .scrollContentBackground(.hidden)
            .background(PiguoTheme.bgBlack)
            .navigationTitle("我的")
            .onAppear {
                cacheBytes = DramaPlayerController.tempCacheSizeBytes()
                activeSeenCount = localStore.activeSeenCount()
            }
            .sheet(isPresented: $showQrLogin) { QrLoginSheet() }
            .sheet(isPresented: $showSmsLogin) { SmsLoginSheet() }
            .sheet(isPresented: $showWebLogin) { WebLoginSheet() }
            .fileExporter(
                isPresented: $showExporter,
                document: exportDoc,
                contentType: .json,
                defaultFilename: "piguo-backup.json"
            ) { result in
                if case .success = result { alertMsg = "备份文件已导出" }
            }
            .fileImporter(isPresented: $showImporter, allowedContentTypes: [.json]) { result in
                switch result {
                case .success(let url):
                    let access = url.startAccessingSecurityScopedResource()
                    defer { if access { url.stopAccessingSecurityScopedResource() } }
                    do {
                        let raw = try String(contentsOf: url, encoding: .utf8)
                        let s = try LocalBackupManager.importFromJson(raw, store: localStore)
                        alertMsg = "恢复完成：追剧 \(s.favoritesCount) 部、历史 \(s.historyCount) 部"
                    } catch {
                        alertMsg = ErrorMessages.friendly(error, fallback: "恢复失败")
                    }
                case .failure(let err):
                    alertMsg = ErrorMessages.friendly(err, fallback: "读取文件失败")
                }
            }
            .alert("提示", isPresented: Binding(get: { alertMsg != nil }, set: { if !$0 { alertMsg = nil } })) {
                Button("知道了", role: .cancel) {}
            } message: {
                Text(alertMsg ?? "")
            }
        }
    }

    private func checkUpdate() async {
        checkingUpdate = true
        defer { checkingUpdate = false }
        do {
            let info = try await AppUpdateChecker.fetchLatestRelease()
            latestUpdate = info
            if AppUpdateChecker.isNewerVersion(latest: info.versionName, current: appVersion) {
                alertMsg = "发现新版本 \(info.tagName)，可点下方链接前往 Releases 下载"
            } else {
                alertMsg = "当前已是最新版本（v\(appVersion)）"
            }
        } catch {
            alertMsg = ErrorMessages.friendly(error, fallback: "检查更新失败")
        }
    }
}
