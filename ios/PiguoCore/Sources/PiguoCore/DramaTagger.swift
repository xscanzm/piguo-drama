// SPDX-License-Identifier: GPL-3.0-only
import Foundation

public enum DramaTagger {
    private static let generic: Set<String> = ["现代", "古代", "都市", "剧情", "架空", "未来"]
    private static let newTagTexts: Set<String> = ["新剧", "红果首发"]
    private static let genderRegex = try! NSRegularExpression(pattern: "[?&]gender=(\\d)")
    private static let ratingRegex = try! NSRegularExpression(pattern: "^评分\\s*(\\d+(?:\\.\\d)?)$")

    private static func toCategoryArray(_ raw: Any?) -> [JSONVal]? {
        guard let raw else { return nil }
        if let arr = raw as? [Any] { return arr.map { JSONVal($0) } }
        if let s = raw as? String {
            let trimmed = s.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix("["), let parsed = JSONVal.parse(trimmed)?.array {
                return parsed.map { JSONVal($0) }
            }
        }
        if let jv = raw as? JSONVal { return toCategoryArray(jv.raw) }
        return nil
    }

    public static func parseCategoryNames(_ raw: Any?) -> [String] {
        guard let arr = toCategoryArray(raw) else { return [] }
        var seen = Set<String>()
        var out: [String] = []
        for item in arr {
            let name = item.optString("name").trimmingCharacters(in: .whitespacesAndNewlines)
            if !name.isEmpty && seen.insert(name).inserted {
                out.append(name)
            }
        }
        return out
    }

    public static func parseGender(_ raw: Any?) -> Int {
        guard let arr = toCategoryArray(raw) else { return -1 }
        for item in arr {
            let schema = item.optString("schema")
            let ns = schema as NSString
            if let match = genderRegex.firstMatch(in: schema, range: NSRange(location: 0, length: ns.length)),
               match.numberOfRanges > 1 {
                let valStr = ns.substring(with: match.range(at: 1))
                if let val = Int(valStr), (0...2).contains(val) {
                    return val
                }
            }
        }
        return -1
    }

    public static func pickDisplayTags(_ names: [String]) -> [String] {
        guard !names.isEmpty else { return [] }
        let firstIdx = names.firstIndex(where: { !generic.contains($0) }) ?? 0
        let tag1 = names[firstIdx]

        var tag2: String? = nil
        if firstIdx + 1 < names.count {
            for i in (firstIdx + 1)..<names.count {
                let cand = names[i]
                if generic.contains(cand) { continue }
                if cand == tag1 || cand.contains(tag1) || tag1.contains(cand) { continue }
                tag2 = cand
                break
            }
        }
        if tag2 == nil {
            for cand in names {
                if !generic.contains(cand) || cand == "现代" || cand == "古代" { continue }
                if cand == tag1 || cand.contains(tag1) || tag1.contains(cand) { continue }
                tag2 = cand
                break
            }
        }
        return tag2 != nil ? [tag1, tag2!] : [tag1]
    }

    private static func extractReasonObject(_ v: JSONVal) -> JSONVal? {
        guard let raw = v.opt("recommend_reason_list") else { return nil }
        if let d = raw as? [String: Any] { return JSONVal(d) }
        if let s = raw as? String {
            let trimmed = s.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix("{") { return JSONVal.parse(trimmed) }
        }
        return nil
    }

    public static func parseOfficialRating(_ v: JSONVal) -> Float? {
        func findInArray(_ arr: [JSONVal]?) -> Float? {
            guard let arr else { return nil }
            for item in arr {
                let content = item.optString("content").trimmingCharacters(in: .whitespacesAndNewlines)
                let ns = content as NSString
                if let match = ratingRegex.firstMatch(in: content, range: NSRange(location: 0, length: ns.length)),
                   match.numberOfRanges > 1,
                   let rating = Float(ns.substring(with: match.range(at: 1))),
                   (1.0...10.0).contains(rating) {
                    return rating
                }
            }
            return nil
        }
        if let direct = findInArray(v.optArr("secondary_info_list")) { return direct }
        guard let rr = extractReasonObject(v) else { return nil }
        return findInArray(rr.optArr("secondary_info_list"))
    }

    public static func parsePlatformScore(_ v: JSONVal) -> Float? {
        let score = v.optDouble("score")
        if score.isNaN || score < 1.0 || score > 10.0 { return nil }
        return Float(score)
    }

    public static func parseNewTag(_ v: JSONVal) -> Bool {
        let direct = v.optObj("tag_info")?.optString("text").trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if newTagTexts.contains(direct) { return true }
        let nested = extractReasonObject(v)?.optObj("tag_info")?.optString("text").trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return newTagTexts.contains(nested)
    }
}
