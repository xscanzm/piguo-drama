// SPDX-License-Identifier: GPL-3.0-only
import Foundation

/// Lightweight dynamic JSON wrapper mirroring org.json opt* semantics for API parsing.
public struct JSONVal {
    public let raw: Any

    public init(_ raw: Any) {
        self.raw = raw
    }

    public static func parse(_ text: String) -> JSONVal? {
        guard let data = text.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed]) else {
            return nil
        }
        return JSONVal(obj)
    }

    public static func parsePreservingLargeInts(_ text: String, fieldNames: [String]) -> JSONVal? {
        var processed = text
        if !fieldNames.isEmpty {
            let escaped = fieldNames.map { NSRegularExpression.escapedPattern(for: $0) }.joined(separator: "|")
            let pattern = "(\"(?:\(escaped))\"\\s*:\\s*)(-?\\d{16,})(?=\\s*[,}\\]])"
            if let regex = try? NSRegularExpression(pattern: pattern) {
                let range = NSRange(processed.startIndex..<processed.endIndex, in: processed)
                processed = regex.stringByReplacingMatches(in: processed, range: range, withTemplate: "$1\"$2\"")
            }
        }
        return parse(processed)
    }

    public var isNull: Bool { raw is NSNull }

    public var dict: [String: Any]? { raw as? [String: Any] }
    public var array: [Any]? { raw as? [Any] }

    public var count: Int {
        if let d = dict { return d.count }
        if let a = array { return a.count }
        return 0
    }

    public func has(_ key: String) -> Bool {
        guard let d = dict else { return false }
        return d[key] != nil
    }

    public func opt(_ key: String) -> Any? {
        guard let d = dict, let v = d[key], !(v is NSNull) else { return nil }
        return v
    }

    public func optVal(_ key: String) -> JSONVal? {
        opt(key).map { JSONVal($0) }
    }

    public func optObj(_ key: String) -> JSONVal? {
        guard let d = opt(key) as? [String: Any] else { return nil }
        return JSONVal(d)
    }

    public func optArr(_ key: String) -> [JSONVal]? {
        guard let a = opt(key) as? [Any] else { return nil }
        return a.map { JSONVal($0) }
    }

    public func optString(_ key: String, _ fallback: String = "") -> String {
        guard let v = opt(key) else { return fallback }
        if let s = v as? String { return s }
        if let n = v as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() {
                return n.boolValue ? "true" : "false"
            }
            return n.stringValue
        }
        return fallback
    }

    public func optInt(_ key: String, _ fallback: Int = 0) -> Int {
        guard let v = opt(key) else { return fallback }
        if let n = v as? NSNumber { return n.intValue }
        if let s = v as? String {
            return Int(s.trimmingCharacters(in: .whitespaces)) ?? (Double(s).map { Int($0) } ?? fallback)
        }
        return fallback
    }

    public func optLong(_ key: String, _ fallback: Int64 = 0) -> Int64 {
        guard let v = opt(key) else { return fallback }
        if let n = v as? NSNumber { return n.int64Value }
        if let s = v as? String {
            return Int64(s.trimmingCharacters(in: .whitespaces)) ?? (Double(s).map { Int64($0) } ?? fallback)
        }
        return fallback
    }

    public func optDouble(_ key: String, _ fallback: Double = .nan) -> Double {
        guard let v = opt(key) else { return fallback }
        if let n = v as? NSNumber { return n.doubleValue }
        if let s = v as? String { return Double(s.trimmingCharacters(in: .whitespaces)) ?? fallback }
        return fallback
    }

    public func optBool(_ key: String, _ fallback: Bool = false) -> Bool {
        guard let v = opt(key) else { return fallback }
        if let n = v as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() {
                return n.boolValue
            }
            return n.intValue != 0
        }
        if let s = v as? String {
            let low = s.trimmingCharacters(in: .whitespaces).lowercased()
            if low == "true" || low == "1" { return true }
            if low == "false" || low == "0" { return false }
        }
        return fallback
    }

    public func stringValue(_ fallback: String = "") -> String {
        if let s = raw as? String { return s }
        if let n = raw as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() { return n.boolValue ? "true" : "false" }
            return n.stringValue
        }
        return fallback
    }

    public func stringify() -> String {
        guard JSONSerialization.isValidJSONObject(raw),
              let data = try? JSONSerialization.data(withJSONObject: raw, options: []),
              let str = String(data: data, encoding: .utf8) else {
            return ""
        }
        return str
    }

    public static func encodeDict(_ dict: [String: Any]) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: dict, options: []),
              let str = String(data: data, encoding: .utf8) else {
            return "{}"
        }
        return str
    }
}

public extension String {
    func ifEmpty(_ fallback: () -> String) -> String {
        isEmpty ? fallback() : self
    }

    func ifBlank(_ fallback: () -> String) -> String {
        trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? fallback() : self
    }
}
