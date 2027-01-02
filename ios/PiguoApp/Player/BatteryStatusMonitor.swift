// SPDX-License-Identifier: GPL-3.0-only
import Foundation
import SwiftUI
import UIKit

@MainActor
final class BatteryStatusMonitor: ObservableObject {
    private static var monitoringRefCount = 0

    private static let timeFormatter: DateFormatter = {
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        df.dateFormat = "HH:mm"
        return df
    }()

    @Published private(set) var batteryPercent: Int? = nil
    @Published private(set) var isCharging: Bool = false
    @Published private(set) var isFull: Bool = false
    @Published private(set) var isLowPowerMode: Bool = false
    @Published private(set) var timeString: String = BatteryStatusMonitor.formatCurrentTime()

    private var isStarted = false
    private var observers: [NSObjectProtocol] = []
    private var minuteTimerTask: Task<Void, Never>? = nil

    static func formatCurrentTime(_ date: Date = Date()) -> String {
        timeFormatter.string(from: date)
    }

    static func shouldShowFullscreenBatteryBadge(containerWidth: CGFloat) -> Bool {
        if UIDevice.current.userInterfaceIdiom == .phone {
            return true
        }
        guard let scene = UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene })
            .first(where: { $0.activationState == .foregroundActive || $0.activationState == .foregroundInactive }) else {
            return true
        }
        return containerWidth >= scene.screen.bounds.width * 0.9
    }

    func start() {
        guard !isStarted else { return }
        isStarted = true

        Self.monitoringRefCount += 1
        if Self.monitoringRefCount == 1 {
            UIDevice.current.isBatteryMonitoringEnabled = true
        }

        let center = NotificationCenter.default
        let names: [Notification.Name] = [
            UIDevice.batteryLevelDidChangeNotification,
            UIDevice.batteryStateDidChangeNotification,
            Notification.Name.NSProcessInfoPowerStateDidChange,
            UIApplication.significantTimeChangeNotification
        ]
        observers = names.map { name in
            center.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    if name == UIApplication.significantTimeChangeNotification {
                        self.refreshTime()
                    } else {
                        self.refreshBattery()
                    }
                }
            }
        }

        refreshBattery()
        refreshTime()
        startMinuteAlignedTimer()
    }

    func stop() {
        guard isStarted else { return }
        isStarted = false

        minuteTimerTask?.cancel()
        minuteTimerTask = nil

        let center = NotificationCenter.default
        for obs in observers {
            center.removeObserver(obs)
        }
        observers.removeAll()

        Self.monitoringRefCount = max(0, Self.monitoringRefCount - 1)
        if Self.monitoringRefCount == 0 {
            UIDevice.current.isBatteryMonitoringEnabled = false
        }
    }

    private func refreshBattery() {
        let level = UIDevice.current.batteryLevel
        let state = UIDevice.current.batteryState
        isLowPowerMode = ProcessInfo.processInfo.isLowPowerModeEnabled
        if level < 0 || state == .unknown {
            batteryPercent = nil
            isCharging = false
            isFull = false
            return
        }
        batteryPercent = max(0, min(100, Int((level * 100.0).rounded())))
        isCharging = (state == .charging || state == .full)
        isFull = (state == .full)
    }

    private func refreshTime() {
        timeString = Self.formatCurrentTime()
    }

    private func startMinuteAlignedTimer() {
        minuteTimerTask?.cancel()
        minuteTimerTask = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                let now = Date()
                let seconds = Calendar.current.component(.second, from: now)
                let delaySec = max(1.0, Double(60 - seconds) + 0.05)
                let nanos = UInt64(delaySec * 1_000_000_000.0)
                try? await Task.sleep(nanoseconds: nanos)
                guard !Task.isCancelled, let self else { break }
                self.refreshTime()
            }
        }
    }
}

struct FullscreenBatteryTimeBadge: View {
    @ObservedObject var monitor: BatteryStatusMonitor

    private let chargingGreen = Color(red: 0.290, green: 0.871, blue: 0.502) // #4ADE80
    private let lowAmber = Color(red: 0.984, green: 0.573, blue: 0.235)      // #FB923C
    private let lowPowerYellow = Color(red: 0.980, green: 0.800, blue: 0.082) // #FACC15

    var body: some View {
        HStack(spacing: 5) {
            Text(monitor.timeString)
                .font(.system(size: 12, weight: .semibold).monospacedDigit())
                .foregroundStyle(.white.opacity(0.92))

            if let pct = monitor.batteryPercent {
                let tint = batteryColor(percent: pct)
                Text("·")
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(.white.opacity(0.45))

                Image(systemName: batteryIconName(percent: pct))
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(tint)

                Text("\(pct)%")
                    .font(.system(size: 12, weight: .semibold).monospacedDigit())
                    .foregroundStyle(tint)
            }
        }
        .fixedSize()
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(Color.black.opacity(0.48), in: Capsule())
        .overlay(Capsule().stroke(Color.white.opacity(0.12), lineWidth: 0.5))
        .allowsHitTesting(false)
        .accessibilityElement(children: .combine)
    }

    private func batteryIconName(percent: Int) -> String {
        if monitor.isCharging {
            return "battery.100.bolt"
        }
        if percent >= 88 { return "battery.100" }
        if percent >= 63 { return "battery.75" }
        if percent >= 38 { return "battery.50" }
        if percent >= 13 { return "battery.25" }
        return "battery.0"
    }

    private func batteryColor(percent: Int) -> Color {
        if monitor.isCharging { return chargingGreen }
        if percent <= 10 { return PiguoTheme.coralRed }
        if percent <= 20 { return lowAmber }
        if monitor.isLowPowerMode { return lowPowerYellow }
        return .white.opacity(0.92)
    }
}
