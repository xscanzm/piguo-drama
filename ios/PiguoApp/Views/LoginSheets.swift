// SPDX-License-Identifier: GPL-3.0-only
import PiguoCore
import SwiftUI
import UIKit
import WebKit

struct QrLoginSheet: View {
    @EnvironmentObject private var accountManager: AccountManager
    @Environment(\.dismiss) private var dismiss

    @State private var session: QrCodeSession? = nil
    @State private var statusText = "正在获取登录二维码..."
    @State private var loading = true
    @State private var pollTask: Task<Void, Never>? = nil

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                if let s = session, let uiImg = UIImage(data: Data(s.pngBytes)) {
                    Text(s.title)
                        .font(.headline)
                        .multilineTextAlignment(.center)
                    Image(uiImage: uiImg)
                        .interpolation(.none)
                        .resizable()
                        .scaledToFit()
                        .frame(width: 240, height: 240)
                        .padding(14)
                        .background(Color.white, in: RoundedRectangle(cornerRadius: 16))
                    Text(s.desc)
                        .font(.caption)
                        .foregroundStyle(PiguoTheme.textSecondary)
                        .multilineTextAlignment(.center)
                } else if loading {
                    ProgressView()
                        .scaleEffect(1.3)
                        .frame(width: 240, height: 240)
                }
                Text(statusText)
                    .font(.subheadline)
                    .foregroundStyle(PiguoTheme.goldAccent)
                Button("刷新二维码") {
                    Task { await fetchCode() }
                }
                .buttonStyle(.bordered)
            }
            .padding(24)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(PiguoTheme.bgBlack)
            .navigationTitle("扫码登录")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
            }
            .task { await fetchCode() }
            .onDisappear { pollTask?.cancel() }
        }
    }

    private func fetchCode() async {
        pollTask?.cancel()
        loading = true
        statusText = "正在获取登录二维码..."
        let res = await accountManager.fetchQrLoginCode()
        loading = false
        switch res {
        case .success(let s):
            session = s
            statusText = "请使用红果短剧或抖音 App 扫码"
            pollTask = Task {
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 2_000_000_000)
                    guard !Task.isCancelled else { break }
                    let pr = await accountManager.pollQrLoginStatus(token: s.token)
                    switch pr {
                    case .waiting:
                        continue
                    case .scanned:
                        statusText = "已扫码，请在手机上点击确认登录"
                    case .expired:
                        statusText = "二维码已过期，请点击刷新"
                        return
                    case .error(let msg):
                        statusText = msg
                        return
                    case .confirmed(let lr):
                        switch lr {
                        case .success:
                            dismiss()
                            return
                        case .needsWebVerify(let reason), .error(let reason):
                            statusText = reason
                            return
                        }
                    }
                }
            }
        case .failure(let err):
            statusText = ErrorMessages.friendly(err, fallback: "二维码获取失败")
        }
    }
}

struct SmsLoginSheet: View {
    @EnvironmentObject private var accountManager: AccountManager
    @Environment(\.dismiss) private var dismiss

    @State private var phone = ""
    @State private var code = ""
    @State private var statusText = ""
    @State private var sending = false
    @State private var loggingIn = false

    var body: some View {
        NavigationStack {
            Form {
                Section("手机号登录") {
                    TextField("11 位手机号", text: $phone)
                        .keyboardType(.phonePad)
                    HStack {
                        TextField("短信验证码", text: $code)
                            .keyboardType(.numberPad)
                        Button(sending ? "发送中..." : "获取验证码") {
                            Task { await sendCode() }
                        }
                        .disabled(sending || phone.filter(\.isNumber).count < 11)
                    }
                }
                if !statusText.isEmpty {
                    Section {
                        Text(statusText).font(.caption).foregroundStyle(PiguoTheme.goldAccent)
                    }
                }
                Section {
                    Button(loggingIn ? "登录中..." : "立即登录") {
                        Task { await login() }
                    }
                    .disabled(loggingIn || code.trimmingCharacters(in: .whitespaces).count < 4)
                    .frame(maxWidth: .infinity)
                    .foregroundStyle(PiguoTheme.coralRed)
                }
            }
            .scrollContentBackground(.hidden)
            .background(PiguoTheme.bgBlack)
            .navigationTitle("短信登录")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } }
            }
        }
    }

    private func sendCode() async {
        sending = true
        defer { sending = false }
        switch await accountManager.sendSmsCode(phone) {
        case .sent(let msg): statusText = msg
        case .needsWebVerify(let r): statusText = r
        case .error(let m): statusText = m
        }
    }

    private func login() async {
        loggingIn = true
        defer { loggingIn = false }
        switch await accountManager.verifySmsLogin(rawPhone: phone, rawCode: code) {
        case .success: dismiss()
        case .needsWebVerify(let r): statusText = r
        case .error(let m): statusText = m
        }
    }
}

struct WebLoginSheet: View {
    @EnvironmentObject private var accountManager: AccountManager
    @Environment(\.dismiss) private var dismiss

    @State private var statusText = "请在下方官网页面完成登录，成功后自动读取登录态"
    @State private var checking = false
    @State private var cookieStoreRef: WKHTTPCookieStore? = nil

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                HStack {
                    Text(statusText).font(.caption).foregroundStyle(PiguoTheme.goldAccent)
                    Spacer()
                    Button(checking ? "核验中..." : "我已登录") {
                        Task { await extractCookiesAndComplete() }
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(PiguoTheme.coralRed)
                    .disabled(checking)
                }
                .padding(12)
                .background(PiguoTheme.surfaceDark)

                OfficialWebLoginView(onCookieStoreReady: { store in
                    cookieStoreRef = store
                }, onAuthDetected: {
                    Task { await extractCookiesAndComplete() }
                })
            }
            .navigationTitle("官网页面登录")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } }
            }
        }
    }

    private func extractCookiesAndComplete() async {
        guard let store = cookieStoreRef, !checking else { return }
        checking = true
        defer { checking = false }
        let cookies = await withCheckedContinuation { cont in
            store.getAllCookies { list in cont.resume(returning: list) }
        }
        let filtered = cookies.filter {
            let d = $0.domain.lowercased()
            return d.contains("hongguoduanju.com") || d.contains("fqnovel.com") || d.contains("snssdk.com") || d.contains("bytedance.com")
        }
        let hasSession = filtered.contains { $0.name == "sessionid" || $0.name == "sessionid_ss" }
        guard hasSession else {
            statusText = "尚未检测到登录态，请先完成页面登录"
            return
        }
        let header = filtered.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
        switch await accountManager.completeWebLogin(rawCookies: header) {
        case .success:
            dismiss()
        case .needsWebVerify(let r), .error(let r):
            statusText = r
        }
    }
}

private struct OfficialWebLoginView: UIViewRepresentable {
    let onCookieStoreReady: (WKHTTPCookieStore) -> Void
    let onAuthDetected: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onAuthDetected: onAuthDetected)
    }

    func makeUIView(context: Context) -> WKWebView {
        let cfg = WKWebViewConfiguration()
        cfg.websiteDataStore = .default()
        let web = WKWebView(frame: .zero, configuration: cfg)
        web.customUserAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"
        web.navigationDelegate = context.coordinator
        onCookieStoreReady(cfg.websiteDataStore.httpCookieStore)
        if let url = URL(string: "https://hongguoduanju.com/") {
            web.load(URLRequest(url: url))
        }
        return web
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        let onAuthDetected: () -> Void
        init(onAuthDetected: @escaping () -> Void) { self.onAuthDetected = onAuthDetected }
        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies in
                if cookies.contains(where: { $0.name == "sessionid" || $0.name == "sessionid_ss" }) {
                    DispatchQueue.main.async { self.onAuthDetected() }
                }
            }
        }
    }
}
