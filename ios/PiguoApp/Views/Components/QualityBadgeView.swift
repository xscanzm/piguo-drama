// SPDX-License-Identifier: GPL-3.0-only
import PiguoCore
import SwiftUI

struct QualityCompactBadge: View {
    let report: DramaQualityReport

    var body: some View {
        let color = PiguoTheme.gradeColor(report.grade, isPending: report.isPending)
        HStack(spacing: 3) {
            if report.isPending {
                Text("新剧·待定")
            } else {
                Text(report.grade)
                    .fontWeight(.black)
                Text(String(format: "%.0f", report.score))
                    .fontWeight(.semibold)
            }
            if report.isDarkHorse {
                Text("黑马")
                    .font(.system(size: 9, weight: .bold))
                    .foregroundStyle(.black)
                    .padding(.horizontal, 3)
                    .padding(.vertical, 1)
                    .background(PiguoTheme.goldAccent, in: RoundedRectangle(cornerRadius: 3))
            }
        }
        .font(.system(size: 11))
        .foregroundStyle(color)
        .padding(.horizontal, 7)
        .padding(.vertical, 3)
        .background(Color.black.opacity(0.76), in: Capsule())
        .overlay(Capsule().stroke(color.opacity(0.55), lineWidth: 1))
    }
}

struct QualityBreakdownSheet: View {
    let dramaTitle: String
    let report: DramaQualityReport
    let episodes: [EpisodeItem]
    let onJumpEpisode: ((Int) -> Void)?

    @Environment(\.dismiss) private var dismiss
    @State private var selectedEpIndex: Int? = nil

    private var peakEpisode: EpisodeItem? {
        episodes.max(by: { $0.diggCount < $1.diggCount })
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    // Header Score Banner
                    HStack(alignment: .center, spacing: 16) {
                        ZStack {
                            Circle()
                                .fill(PiguoTheme.gradeColor(report.grade, isPending: report.isPending).opacity(0.18))
                                .frame(width: 76, height: 76)
                            VStack(spacing: 0) {
                                Text(report.isPending ? "待定" : report.grade)
                                    .font(.system(size: report.isPending ? 18 : 28, weight: .black))
                                    .foregroundStyle(PiguoTheme.gradeColor(report.grade, isPending: report.isPending))
                                if !report.isPending {
                                    Text(String(format: "%.1f", report.score))
                                        .font(.system(size: 13, weight: .semibold))
                                        .foregroundStyle(PiguoTheme.textPrimary)
                                }
                            }
                        }

                        VStack(alignment: .leading, spacing: 6) {
                            Text(dramaTitle)
                                .font(.headline)
                                .foregroundStyle(PiguoTheme.textPrimary)
                                .lineLimit(2)
                            Text(report.verdict)
                                .font(.subheadline)
                                .foregroundStyle(PiguoTheme.goldAccent)
                            HStack(spacing: 12) {
                                if let off = report.officialRating {
                                    Text(String(format: "官方评分 %.1f", off))
                                        .font(.caption.bold())
                                        .foregroundStyle(PiguoTheme.textSecondary)
                                }
                                Text("追剧 \(DramaQualityEvaluator.formatCompactCount(report.followedCount))")
                                    .font(.caption)
                                    .foregroundStyle(PiguoTheme.textSecondary)
                                Text("留存 \(Int((report.storyRetention * 100).rounded()))%")
                                    .font(.caption)
                                    .foregroundStyle(PiguoTheme.textSecondary)
                            }
                        }
                        Spacer()
                    }
                    .padding()
                    .background(PiguoTheme.surfaceDark, in: RoundedRectangle(cornerRadius: 16))

                    // Five-dim metrics
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 120), spacing: 10)], spacing: 10) {
                        metricCell("口碑分", String(format: "%.1f", report.qualityScore), PiguoTheme.coralRed)
                        metricCell("热度分", String(format: "%.1f", report.heatScore), PiguoTheme.goldAccent)
                        metricCell("中段留存", "\(Int((report.storyRetention * 100).rounded()))%", .mint)
                        metricCell("结局留存", "\(Int((report.endRetention * 100).rounded()))%", .cyan)
                        metricCell("稳定度", "\(Int(report.stability.rounded()))", .indigo)
                        metricCell("集均赞", DramaQualityEvaluator.formatCompactCount(report.avgEpisodeDigg), .orange)
                    }

                    // Episode Digg Trend Chart
                    if episodes.count >= 5 && episodes.contains(where: { $0.diggCount > 0 }) {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                Text("逐集点赞走势")
                                    .font(.headline)
                                Spacer()
                                if let peak = peakEpisode {
                                    Text("峰值：第\(peak.index)集 (\(DramaQualityEvaluator.formatCompactCount(peak.diggCount)))")
                                        .font(.caption)
                                        .foregroundStyle(PiguoTheme.goldAccent)
                                }
                            }
                            EpisodeTrendChart(episodes: episodes, selectedIndex: $selectedEpIndex)
                                .frame(height: 180)
                                .padding(.vertical, 8)

                            if let idx = selectedEpIndex,
                               let ep = episodes.first(where: { $0.index == idx }) {
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text("第 \(ep.index) 集")
                                            .font(.subheadline.bold())
                                        Text("点赞 \(DramaQualityEvaluator.formatCompactCount(ep.diggCount)) · 评论 \(DramaQualityEvaluator.formatCompactCount(ep.commentCount))")
                                            .font(.caption)
                                            .foregroundStyle(PiguoTheme.textSecondary)
                                    }
                                    Spacer()
                                    if let onJumpEpisode {
                                        Button("直达第 \(ep.index) 集") {
                                            dismiss()
                                            onJumpEpisode(ep.index)
                                        }
                                        .buttonStyle(.borderedProminent)
                                        .tint(PiguoTheme.coralRed)
                                    }
                                }
                                .padding(12)
                                .background(PiguoTheme.surfaceElevated, in: RoundedRectangle(cornerRadius: 12))
                            } else if let peak = peakEpisode, let onJumpEpisode {
                                Button {
                                    dismiss()
                                    onJumpEpisode(peak.index)
                                } label: {
                                    Label("直达高能第 \(peak.index) 集", systemImage: "bolt.fill")
                                        .frame(maxWidth: .infinity)
                                }
                                .buttonStyle(.borderedProminent)
                                .tint(PiguoTheme.coralRed)
                            }
                        }
                        .padding()
                        .background(PiguoTheme.surfaceDark, in: RoundedRectangle(cornerRadius: 16))
                    }
                }
                .padding()
            }
            .background(PiguoTheme.bgBlack)
            .navigationTitle("口碑数据拆解")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { dismiss() }
                }
            }
        }
    }

    private func metricCell(_ title: String, _ value: String, _ color: Color) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .font(.caption)
                .foregroundStyle(PiguoTheme.textSecondary)
            Text(value)
                .font(.system(size: 18, weight: .bold))
                .foregroundStyle(color)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(PiguoTheme.surfaceDark, in: RoundedRectangle(cornerRadius: 12))
    }
}

private struct EpisodeTrendChart: View {
    let episodes: [EpisodeItem]
    @Binding var selectedIndex: Int?

    var body: some View {
        let maxDigg = Double(max(1, episodes.map(\.diggCount).max() ?? 1))
        GeometryReader { geo in
            let w = geo.size.width
            let h = geo.size.height
            ZStack {
                Canvas { ctx, size in
                    guard episodes.count >= 2 else { return }
                    let stepX = size.width / CGFloat(episodes.count - 1)
                    var line = Path()
                    var fill = Path()
                    for (i, ep) in episodes.enumerated() {
                        let x = CGFloat(i) * stepX
                        let y = size.height - CGFloat(Double(ep.diggCount) / maxDigg) * (size.height - 16) - 8
                        if i == 0 {
                            line.move(to: CGPoint(x: x, y: y))
                            fill.move(to: CGPoint(x: x, y: size.height))
                            fill.addLine(to: CGPoint(x: x, y: y))
                        } else {
                            line.addLine(to: CGPoint(x: x, y: y))
                            fill.addLine(to: CGPoint(x: x, y: y))
                        }
                    }
                    fill.addLine(to: CGPoint(x: size.width, y: size.height))
                    fill.closeSubpath()
                    ctx.fill(fill, with: .linearGradient(
                        Gradient(colors: [PiguoTheme.coralRed.opacity(0.35), PiguoTheme.coralRed.opacity(0.02)]),
                        startPoint: .zero,
                        endPoint: CGPoint(x: 0, y: size.height)
                    ))
                    ctx.stroke(line, with: .color(PiguoTheme.coralRed), lineWidth: 2)

                    if let sel = selectedIndex, let i = episodes.firstIndex(where: { $0.index == sel }) {
                        let x = CGFloat(i) * stepX
                        let y = size.height - CGFloat(Double(episodes[i].diggCount) / maxDigg) * (size.height - 16) - 8
                        var vLine = Path()
                        vLine.move(to: CGPoint(x: x, y: 0))
                        vLine.addLine(to: CGPoint(x: x, y: size.height))
                        ctx.stroke(vLine, with: .color(PiguoTheme.goldAccent.opacity(0.7)), lineWidth: 1)
                        let dot = CGRect(x: x - 5, y: y - 5, width: 10, height: 10)
                        ctx.fill(Path(ellipseIn: dot), with: .color(PiguoTheme.goldAccent))
                    }
                }
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { value in
                            guard !episodes.isEmpty, w > 0 else { return }
                            let ratio = min(max(value.location.x / w, 0), 1)
                            let idx = Int((ratio * CGFloat(episodes.count - 1)).rounded())
                            selectedIndex = episodes[idx].index
                        }
                )
            }
            .frame(width: w, height: h)
        }
    }
}
