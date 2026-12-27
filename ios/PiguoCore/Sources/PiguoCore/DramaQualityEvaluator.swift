// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public struct DramaQualityInput: Sendable {
    public let episodeDiggs: [Int64]
    public let episodeComments: [Int64]
    public let followedCount: Int64
    public let seriesPlayCount: Int64
    public let createTimeSec: Int64
    public let nowSec: Int64
    public let isCompleted: Bool?
    public let newlyUpdatedCount: Int
    public let officialRating: Float?
    public let platformScore: Float?

    public init(
        episodeDiggs: [Int64],
        episodeComments: [Int64] = [],
        followedCount: Int64,
        seriesPlayCount: Int64,
        createTimeSec: Int64 = 0,
        nowSec: Int64 = ByteHelpers.nowSec(),
        isCompleted: Bool? = nil,
        newlyUpdatedCount: Int = 0,
        officialRating: Float? = nil,
        platformScore: Float? = nil
    ) {
        self.episodeDiggs = episodeDiggs
        self.episodeComments = episodeComments
        self.followedCount = followedCount
        self.seriesPlayCount = seriesPlayCount
        self.createTimeSec = createTimeSec
        self.nowSec = nowSec
        self.isCompleted = isCompleted
        self.newlyUpdatedCount = newlyUpdatedCount
        self.officialRating = officialRating
        self.platformScore = platformScore
    }
}

public enum DramaQualityEvaluator {
    private static func logScore(_ x: Double, _ lo: Double, _ hi: Double) -> Double {
        if x <= lo { return 0 }
        if x >= hi { return 100 }
        return 100.0 * (log10(x) - log10(lo)) / (log10(hi) - log10(lo))
    }

    private static func linScore(_ x: Double, _ lo: Double, _ hi: Double) -> Double {
        min(max((x - lo) / (hi - lo) * 100.0, 0.0), 100.0)
    }

    private static func median(_ sorted: [Int64]) -> Double {
        guard !sorted.isEmpty else { return 0 }
        let mid = sorted.count / 2
        if sorted.count % 2 == 1 {
            return Double(sorted[mid])
        }
        return Double(sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private static func mean(_ values: ArraySlice<Int64>) -> Double {
        guard !values.isEmpty else { return 0 }
        var sum: Int64 = 0
        for v in values { sum += v }
        return Double(sum) / Double(values.count)
    }

    public static func evaluate(_ input: DramaQualityInput) -> DramaQualityReport? {
        let diggs = input.episodeDiggs.map { max(0, $0) }
        let n = diggs.count
        guard n >= 5 else { return nil }
        let totalDigg = diggs.reduce(0, +)
        guard totalDigg > 0 else { return nil }

        let ageDaysRaw: Double?
        if input.createTimeSec > 0 && input.createTimeSec <= input.nowSec {
            ageDaysRaw = max(1.0, Double(input.nowSec - input.createTimeSec) / 86400.0)
        } else {
            ageDaysRaw = nil
        }

        var mature = diggs
        if input.isCompleted == false {
            let trim = max(input.newlyUpdatedCount, 3)
            if mature.count - trim >= 5 {
                mature = Array(mature[0..<(mature.count - trim)])
            }
        }
        if let age = ageDaysRaw, age < 7.0 {
            let trim = max(1, Int(ceil(0.10 * Double(mature.count))))
            if mature.count - trim >= 5 {
                mature = Array(mature[0..<(mature.count - trim)])
            }
        }
        let k = mature.count

        let ep1 = diggs[0]
        let ep2 = diggs[1]
        let base = max(1.0, median(mature[1..<min(6, k)].sorted()))

        let startIdx = min(max(Int(floor(0.20 * Double(k))), 0), k - 1)
        let endIdx = min(max(Int(floor(0.85 * Double(k))), startIdx), k - 1)
        let midSlice = mature[startIdx...endIdx]
        let midTail = median(midSlice.sorted())
        let rMid = midTail / base

        let endCount = min(max(3, Int(ceil(0.12 * Double(k)))), k)
        let endMean = mean(mature[(k - endCount)..<k])
        let rEnd = endMean / base

        var cliffDrop = 0.0
        var cliffEpisode = -1
        if k >= 12 {
            let w = (0..<(k - 4)).map { i in mean(mature[i..<(i + 5)]) }
            if k - 10 >= 2 {
                for i in 2...(k - 10) {
                    if w[i] <= 0 { continue }
                    let drop = max(0.0, (w[i] - w[i + 5]) / w[i])
                    if drop > cliffDrop {
                        cliffDrop = drop
                        cliffEpisode = i + 5 + 1
                    }
                }
            }
        }

        let midMean = mean(midSlice)
        let cv: Double
        if midMean > 0 {
            let variance = midSlice.reduce(0.0) { acc, v in
                let d = Double(v) - midMean
                return acc + d * d
            } / Double(midSlice.count)
            cv = sqrt(variance) / midMean
        } else {
            cv = 0
        }

        let sMid = linScore(rMid, 0.12, 0.55)
        let sEnd = linScore(rEnd, 0.10, 0.55)
        let sCliff = 100.0 - linScore(cliffDrop, 0.35, 0.75)
        let sStab = 100.0 - linScore(cv, 0.25, 0.90)
        let sRet = 0.50 * sMid + 0.25 * sEnd + 0.15 * sCliff + 0.10 * sStab

        let hasFollowBase = input.followedCount > 0
        let followedSafe = Double(max(1, input.followedCount))
        let avgDigg = Double(totalDigg) / Double(n)
        let density = hasFollowBase ? avgDigg / followedSafe : 0.0
        let sDen = hasFollowBase ? linScore(density, 0.008, 0.030) : 50.0

        let comments = input.episodeComments.count == n ? input.episodeComments.map { max(0, $0) } : []
        let totalCmt = comments.reduce(0, +)
        let hasComments = comments.count == n && totalCmt > 0
        let commentPerFollow = (hasComments && hasFollowBase) ? (Double(totalCmt) / Double(n)) / followedSafe : 0.0
        let sInter: Double
        if hasComments && hasFollowBase {
            let sCmt = logScore(commentPerFollow, 0.0002, 0.003)
            sInter = 0.7 * sDen + 0.3 * sCmt
        } else {
            sInter = sDen
        }

        let official = input.officialRating.flatMap { (!$0.isNaN && $0 >= 1.0 && $0 <= 10.0) ? $0 : nil }
        let platform = input.platformScore.flatMap { (!$0.isNaN && $0 >= 1.0 && $0 <= 10.0) ? $0 : nil }
        let sOff = official.map { linScore(Double($0), 7.0, 9.5) }
        let sPlat = official == nil ? platform.map { linScore(Double($0), 7.6, 8.6) } : nil

        var qWeighted = 0.45 * sRet + 0.15 * sInter
        var qWeightSum = 0.45 + 0.15
        if let so = sOff {
            qWeighted += 0.25 * so
            qWeightSum += 0.25
        } else if let sp = sPlat {
            qWeighted += 0.15 * sp
            qWeightSum += 0.15
        }
        let qualityScore = qWeighted / qWeightSum

        let f: Double = (ageDaysRaw != nil && ageDaysRaw! < 30.0) ? pow(30.0 / ageDaysRaw!, 0.6) : 1.0
        let sHeatAvg = logScore(avgDigg * f, 1500.0, 35000.0)
        let sHeatFav = logScore(Double(max(0, input.followedCount)) * f, 30000.0, 1500000.0)
        let sHeatPlay = logScore(Double(max(0, input.seriesPlayCount)), 100000.0, 30000000.0)
        let heatScore = 0.4 * sHeatAvg + 0.4 * sHeatFav + 0.2 * sHeatPlay

        let raw = 0.75 * qualityScore + 0.25 * heatScore
        let cDigg = linScore(log10(Double(totalDigg) + 1.0), log10(2000.0), log10(300000.0)) / 100.0
        let cAge = ageDaysRaw.map { min(max($0 / 7.0, 0.3), 1.0) } ?? 1.0
        let confidence = cDigg * cAge
        let isRecent = ageDaysRaw != nil && ageDaysRaw! <= 30.0
        var finalScore = isRecent ? (confidence * raw + (1.0 - confidence) * 60.0) : raw
        let isPending = isRecent && confidence < 0.45

        if let off = official {
            if off >= 9.3 && rMid >= 0.22 {
                finalScore = max(finalScore, 65.0)
            }
            if off <= 7.5 {
                finalScore = min(finalScore, 64.9)
            }
        }

        let tailCollapsed = (rEnd < 0.18 || rMid < 0.22) && cDigg >= 0.6 && input.isCompleted != false
        if tailCollapsed && finalScore >= 80.0 {
            finalScore = 79.0
        }

        let grade: String
        if finalScore >= 82.0 { grade = "S" }
        else if finalScore >= 65.0 { grade = "A" }
        else if finalScore >= 46.0 { grade = "B" }
        else { grade = "C" }

        let isDarkHorse = input.followedCount < 300_000 && rMid >= 0.45 && (
            input.seriesPlayCount >= 3_000_000 ||
                (ageDaysRaw != nil && ageDaysRaw! <= 14.0 && Double(input.followedCount) / ageDaysRaw! >= 20_000.0)
        )

        let ageDaysInt = ageDaysRaw.map { Int($0.rounded()) } ?? -1
        let verdict: String
        if isPending { verdict = "上线\(ageDaysInt)天，数据积累中，评分仅供参考" }
        else if tailCollapsed { verdict = "前段吸引力强，但后段大量弃剧，谨慎入坑" }
        else if rEnd >= rMid * 1.1 && rEnd >= 0.40 { verdict = "中段稳定、结局回升，适合一口气追完" }
        else if cliffDrop >= 0.5 && cliffEpisode > 0 { verdict = "第\(cliffEpisode)集附近明显劝退，前面好看后面一般" }
        else if rMid >= 0.45 { verdict = "留存优秀，追剧黏性强" }
        else if rMid < 0.18 { verdict = "前几集强钩子，后续留存偏弱" }
        else { verdict = "表现中规中矩" }

        return DramaQualityReport(
            score: Float((finalScore * 10.0).rounded() / 10.0),
            grade: grade,
            isDarkHorse: isDarkHorse,
            episodeCount: n,
            followedCount: input.followedCount,
            seriesPlayCount: input.seriesPlayCount,
            totalDiggCount: totalDigg,
            avgEpisodeDigg: Int64(avgDigg.rounded()),
            storyRetention: Float(rMid),
            diggPerFollow: Float(density),
            ep1Digg: ep1,
            ep2Digg: ep2,
            midTailDigg: Int64(midTail.rounded()),
            tailCollapsed: tailCollapsed,
            qualityScore: Float((qualityScore * 10.0).rounded() / 10.0),
            heatScore: Float((heatScore * 10.0).rounded() / 10.0),
            confidence: Float(confidence),
            isPending: isPending,
            ageDays: ageDaysInt,
            createTimeSec: input.createTimeSec,
            isCompleted: input.isCompleted,
            endRetention: Float(rEnd),
            cliffDrop: Float(cliffDrop),
            cliffEpisode: cliffEpisode,
            stability: Float(sStab),
            baseDigg: Int64(base.rounded()),
            commentPerFollow: Float(commentPerFollow),
            officialRating: official,
            platformScore: platform,
            sRetMid: Float(sMid),
            sRetEnd: Float(sEnd),
            sCliff: Float(sCliff),
            sInter: Float(sInter),
            sHeatAvg: Float(sHeatAvg),
            sHeatFav: Float(sHeatFav),
            sHeatPlay: Float(sHeatPlay),
            verdict: verdict
        )
    }

    public static func evaluate(episodeDiggs: [Int64], followedCount: Int64, seriesPlayCount: Int64) -> DramaQualityReport? {
        evaluate(DramaQualityInput(episodeDiggs: episodeDiggs, followedCount: followedCount, seriesPlayCount: seriesPlayCount))
    }

    public static func formatCompactCount(_ count: Int64) -> String {
        if count <= 0 { return "0" }
        if count < 10_000 { return "\(count)" }
        if count < 100_000_000 { return String(format: "%.1f万", Double(count) / 10_000.0) }
        return String(format: "%.2f亿", Double(count) / 100_000_000.0)
    }
}
