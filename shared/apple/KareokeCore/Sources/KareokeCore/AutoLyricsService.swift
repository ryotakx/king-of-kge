import CryptoKit
import Foundation

public protocol LyricsLibraryStore: Actor {
    func song(_ id: String) -> Song?
    func storeAutoLyrics(_ text: String, for songID: String) throws -> Bool
    func hasAnyRomaji(for song: Song) -> Bool
    func saveAutoRomaji(_ lines: [String: String], source: String, for songID: String) throws -> Bool
}

public enum ManualFetchKind: Equatable, Sendable {
    case none
    case lyrics
    case romaji
}

public enum ManualFetchOutcome: Equatable, Sendable {
    case lyricsAndRomajiAdded
    case lyricsAdded
    case romajiAdded
    case notFoundLyrics
    case notFoundRomaji
    case networkError
    case alreadyComplete
}

public enum JapaneseDetector {
    private static let timestampRegex = try! NSRegularExpression(pattern: #"\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]"#)
    private static let tagRegex = try! NSRegularExpression(pattern: #"^\[(?:ti|ar|al|by|offset|re|ve|length|tool):.*\]$"#, options: [.caseInsensitive])
    private static let creditRegex = try! NSRegularExpression(
        pattern: #"^(?:作[词詞]|作曲|[编編]曲|制作人|混音|母[带帶]|和声|吉[他タ]|贝斯|鼓|弦[乐樂]|监制|统筹|lyricist|lyrics|composer|composed|arranged|arrangement|producer|vocal|mix(?:ing)?|master(?:ing)?|词|曲|詞)\s*[:：]|^纯音乐[，,、\s]*请欣赏"#,
        options: [.caseInsensitive]
    )

    public static func isCreditOrMetaLine(_ rawLine: String) -> Bool {
        let trimmed = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty || trimmed.hasPrefix("{") { return true }
        let fullRange = NSRange(trimmed.startIndex..<trimmed.endIndex, in: trimmed)
        if tagRegex.firstMatch(in: trimmed, range: fullRange) != nil { return true }
        let stripped = timestampRegex.stringByReplacingMatches(in: trimmed, range: fullRange, withTemplate: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if stripped.isEmpty { return true }
        let strippedRange = NSRange(stripped.startIndex..<stripped.endIndex, in: stripped)
        return creditRegex.firstMatch(in: stripped, range: strippedRange) != nil
    }

    public static func isJapaneseLyrics(_ rawText: String) -> Bool {
        guard !rawText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return false }
        var kanaCount = 0
        var hangulCount = 0
        var letterCount = 0
        let normalized = Lyrics.parseText(rawText).normalized
        for lineSub in normalized.split(whereSeparator: \.isNewline) {
            let trimmed = String(lineSub).trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty || trimmed.hasPrefix("{") { continue }
            let fullRange = NSRange(trimmed.startIndex..<trimmed.endIndex, in: trimmed)
            if tagRegex.firstMatch(in: trimmed, range: fullRange) != nil { continue }
            let stripped = timestampRegex.stringByReplacingMatches(in: trimmed, range: fullRange, withTemplate: "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if stripped.isEmpty { continue }
            let strippedRange = NSRange(stripped.startIndex..<stripped.endIndex, in: stripped)
            if creditRegex.firstMatch(in: stripped, range: strippedRange) != nil { continue }
            for scalar in stripped.unicodeScalars {
                if isKana(scalar.value) {
                    kanaCount += 1
                    letterCount += 1
                } else if isHangul(scalar.value) {
                    hangulCount += 1
                    letterCount += 1
                } else if CharacterSet.letters.contains(scalar) {
                    letterCount += 1
                }
            }
        }
        return kanaCount >= 8 && letterCount > 0 && Double(kanaCount) / Double(letterCount) >= 0.08 && kanaCount > hangulCount
    }

    public static func containsJapaneseChar(_ text: String) -> Bool {
        text.unicodeScalars.contains { isKana($0.value) || isIdeograph($0.value) }
    }

    private static func isKana(_ v: UInt32) -> Bool {
        if v == 0x30FC || v == 0x30FB { return false }
        return (v >= 0x3040 && v <= 0x309F) || (v >= 0x30A0 && v <= 0x30FF)
    }

    private static func isHangul(_ v: UInt32) -> Bool {
        (v >= 0xAC00 && v <= 0xD7AF) || (v >= 0x1100 && v <= 0x11FF) || (v >= 0x3130 && v <= 0x318F)
    }

    private static func isIdeograph(_ v: UInt32) -> Bool {
        (v >= 0x4E00 && v <= 0x9FFF) || (v >= 0x3400 && v <= 0x4DBF) || (v >= 0xF900 && v <= 0xFAFF)
    }
}

public enum RomajiStore {
    public static let maxBytes = 512 * 1024

    public struct Payload: Codable, Equatable, Sendable {
        public let version: Int
        public let source: String?
        public let lines: [String: String]

        public init(version: Int, source: String?, lines: [String: String]) {
            self.version = version
            self.source = source
            self.lines = lines
        }
    }

    public static func fileURL(for songID: String, in directory: URL) throws -> URL {
        guard !songID.isEmpty, !songID.contains("/"), !songID.contains("\\"), !songID.contains("..") else {
            throw LibraryError("Invalid song ID")
        }
        return directory.appendingPathComponent(songID + ".json")
    }

    public static func exists(for songID: String, in directory: URL) -> Bool {
        guard let url = try? fileURL(for: songID, in: directory),
              let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let size = (attrs[.size] as? NSNumber)?.intValue else { return false }
        return size > 0 && size <= maxBytes
    }

    public static func save(lines: [String: String], source: String = "netease", for songID: String, in directory: URL) throws {
        var cleaned: [String: String] = [:]
        for (k, v) in lines {
            let val = v.trimmingCharacters(in: .whitespacesAndNewlines)
            if !k.isEmpty && !val.isEmpty { cleaned[k] = val }
        }
        guard !cleaned.isEmpty else { throw LibraryError("Empty romaji lines") }
        let jsonText = serializeCanonical(source: source, lines: cleaned)
        let data = Data(jsonText.utf8)
        guard data.count <= maxBytes else { throw LibraryError("Romaji payload exceeds 512 KiB") }
        try writeAtomic(data, for: songID, in: directory)
    }

    public static func saveValidatedPeerData(_ data: Data, for songID: String, in directory: URL) throws {
        guard !data.isEmpty, data.count <= maxBytes else { throw LibraryError("Invalid romaji size") }
        guard String(data: data, encoding: .utf8) != nil else { throw LibraryError("Invalid UTF-8 romaji") }
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let version = obj["version"] as? Int, version == 1,
              let lines = obj["lines"] as? [String: Any], !lines.isEmpty else {
            throw LibraryError("Invalid romaji JSON")
        }
        for (_, val) in lines {
            guard let text = val as? String, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                throw LibraryError("Invalid romaji entry")
            }
        }
        try writeAtomic(data, for: songID, in: directory)
    }

    public static func loadAssets(for songID: String, in directory: URL) -> Lyrics.RomajiAssets? {
        guard let url = try? fileURL(for: songID, in: directory),
              let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let size = (attrs[.size] as? NSNumber)?.intValue,
              size > 0, size <= maxBytes,
              let data = try? Data(contentsOf: url),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return nil
        }
        let lines: [String: String]
        if let wrapped = obj["lines"] as? [String: String] {
            lines = wrapped
        } else if obj["version"] == nil, obj["aligned"] == nil, let flat = obj as? [String: String] {
            lines = flat
        } else {
            lines = [:]
        }
        let aligned = (obj["aligned"] as? [String: [[String]]]) ?? [:]
        guard !lines.isEmpty || !aligned.isEmpty else { return nil }
        return Lyrics.RomajiAssets(lines: lines, aligned: aligned)
    }

    public static func delete(for songID: String, in directory: URL) {
        guard let url = try? fileURL(for: songID, in: directory) else { return }
        try? FileManager.default.removeItem(at: url)
    }

    public static func serializeCanonical(source: String, lines: [String: String]) -> String {
        let sortedKeys = lines.keys.sorted { $0.compare($1, options: .literal) == .orderedAscending }
        var out = "{\"version\":1,\"source\":" + quoteJSON(source) + ",\"lines\":{"
        for (idx, key) in sortedKeys.enumerated() {
            if idx > 0 { out.append(",") }
            out.append(quoteJSON(key))
            out.append(":")
            out.append(quoteJSON(lines[key] ?? ""))
        }
        out.append("}}")
        return out
    }

    private static func quoteJSON(_ s: String) -> String {
        var out = "\""
        for scalar in s.unicodeScalars {
            switch scalar.value {
            case 0x22: out += "\\\""
            case 0x5C: out += "\\\\"
            case 0x08: out += "\\b"
            case 0x0C: out += "\\f"
            case 0x0A: out += "\\n"
            case 0x0D: out += "\\r"
            case 0x09: out += "\\t"
            case 0x00..<0x20: out += String(format: "\\u%04x", scalar.value)
            default: out.unicodeScalars.append(scalar)
            }
        }
        out += "\""
        return out
    }

    private static func writeAtomic(_ data: Data, for songID: String, in directory: URL) throws {
        let fm = FileManager.default
        try fm.createDirectory(at: directory, withIntermediateDirectories: true)
        let dest = try fileURL(for: songID, in: directory)
        let temp = directory.appendingPathComponent("\(songID).\(UUID().uuidString).part")
        defer { try? fm.removeItem(at: temp) }
        try data.write(to: temp, options: .atomic)
        if fm.fileExists(atPath: dest.path) {
            _ = try fm.replaceItemAt(dest, withItemAt: temp)
        } else {
            try fm.moveItem(at: temp, to: dest)
        }
    }
}

public enum RomajiAligner {
    private static let pairToleranceMs: Int64 = 50
    private static let fallbackToleranceMs: Int64 = 1500
    private static let minMatchedLines = 3
    private static let minCoverageRatio = 0.40

    public static func normalizeLyricLine(_ text: String) -> String {
        let nfkc = text.precomposedStringWithCompatibilityMapping.lowercased()
        var scalars = String.UnicodeScalarView()
        for scalar in nfkc.unicodeScalars {
            if CharacterSet.alphanumerics.contains(scalar) {
                scalars.append(scalar)
            }
        }
        return String(scalars)
    }

    public static func cleanRomaji(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    public static func extractLyricLines(_ lyrics: Lyrics) -> [Lyrics.Line] {
        let parsed = lyrics.lines()
        let timed = parsed.filter { $0.time != nil }
        if !timed.isEmpty { return timed }
        return parsed.filter { !JapaneseDetector.isCreditOrMetaLine($0.text) }
    }

    public static func align(localLines: [Lyrics.Line], neteaseLrc: String, neteaseRomalrc: String) -> [String: String] {
        guard !localLines.isEmpty,
              !neteaseRomalrc.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return [:] }
        let neLrc = Lyrics.parseText(neteaseLrc).lines().filter { $0.time != nil }
        let neRoma = Lyrics.parseText(neteaseRomalrc).lines().filter { $0.time != nil }
        guard !neRoma.isEmpty else { return [:] }

        var byNormalizedText: [String: String] = [:]
        var timedRomaji: [(timeMs: Int64, romaji: String)] = []
        var usedLrc = [Bool](repeating: false, count: neLrc.count)

        for romaLine in neRoma {
            guard let rTime = romaLine.time else { continue }
            let cleaned = cleanRomaji(romaLine.text)
            guard !cleaned.isEmpty else { continue }
            timedRomaji.append((rTime, cleaned))

            var bestIdx = -1
            var bestDiff = Int64.max
            for i in neLrc.indices where !usedLrc[i] {
                let candidate = neLrc[i]
                guard let lTime = candidate.time, !JapaneseDetector.isCreditOrMetaLine(candidate.text) else { continue }
                let diff = abs(lTime - rTime)
                if diff <= pairToleranceMs && diff < bestDiff {
                    bestDiff = diff
                    bestIdx = i
                }
            }
            if bestIdx >= 0 {
                usedLrc[bestIdx] = true
                let key = normalizeLyricLine(neLrc[bestIdx].text)
                if !key.isEmpty && byNormalizedText[key] == nil {
                    byNormalizedText[key] = cleaned
                }
            }
        }

        var aligned: [String: String] = [:]
        var totalJapaneseLines = 0
        var matchedJapaneseLines = 0

        for line in localLines {
            if JapaneseDetector.isCreditOrMetaLine(line.text) { continue }
            let isJp = JapaneseDetector.containsJapaneseChar(line.text)
            if isJp { totalJapaneseLines += 1 }

            let norm = normalizeLyricLine(line.text)
            var reading = norm.isEmpty ? nil : byNormalizedText[norm]

            if reading == nil, isJp, let localTime = line.time, !timedRomaji.isEmpty {
                var bestDiff = Int64.max
                var bestRoma: String?
                for candidate in timedRomaji {
                    let diff = abs(candidate.timeMs - localTime)
                    if diff <= fallbackToleranceMs && diff < bestDiff {
                        bestDiff = diff
                        bestRoma = candidate.romaji
                    }
                }
                reading = bestRoma
            }

            if let reading, !reading.isEmpty {
                aligned[line.text] = reading
                if isJp { matchedJapaneseLines += 1 }
            }
        }

        guard totalJapaneseLines > 0, matchedJapaneseLines >= minMatchedLines,
              Double(matchedJapaneseLines) / Double(totalJapaneseLines) >= minCoverageRatio else {
            return [:]
        }
        return aligned
    }
}

public enum LyricsFetcher {
    private static let timeoutSeconds: TimeInterval = 8
    private static let maxResponseBytes = 2 * 1024 * 1024
    private static let unsearchableRegex = try! NSRegularExpression(pattern: #"^(?:track|audio|recording|song|untitled)[\s_-]*\d*$"#, options: [.caseInsensitive])
    private static let parentheticalSuffixRegex = try! NSRegularExpression(
        pattern: #"\s*[\[(（【](?:remaster(?:ed)?|feat\.?[^\])）】]*|ft\.?[^\])）】]*|ver\.?[^\])）】]*|explicit|clean|deluxe|bonus)[\])）】]\s*$"#,
        options: [.caseInsensitive]
    )
    private static let versionTags: Set<String> = [
        "live", "现场", "現場", "cover", "翻唱", "instrumental", "伴奏", "offvocal", "karaoke", "remix", "dj", "acoustic"
    ]

    public struct FetchLyricsResult: Sendable {
        public let lyricsText: String?
        public let source: String?
        public let isSynced: Bool
        public let neteaseLrc: String?
        public let neteaseRomalrc: String?
        public let networkOrRateLimitError: Bool
    }

    public struct FetchRomajiResult: Sendable {
        public let lines: [String: String]
        public let networkOrRateLimitError: Bool
    }

    private struct BlockedError: Error {}

    private struct ScoredCandidate {
        let score: Double
        let dict: [String: Any]
    }

    public static func isSearchableTitle(_ title: String) -> Bool {
        let clean = title.precomposedStringWithCompatibilityMapping.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return false }
        let range = NSRange(clean.startIndex..<clean.endIndex, in: clean)
        if unsearchableRegex.firstMatch(in: clean, range: range) != nil { return false }
        return clean.unicodeScalars.contains { CharacterSet.letters.contains($0) }
    }

    public static func normalizeForMatch(_ text: String) -> String {
        var nfkc = text.precomposedStringWithCompatibilityMapping
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
            .replacingOccurrences(of: "（", with: "(")
            .replacingOccurrences(of: "）", with: ")")
            .replacingOccurrences(of: "【", with: "[")
            .replacingOccurrences(of: "】", with: "]")
        let range = NSRange(nfkc.startIndex..<nfkc.endIndex, in: nfkc)
        let stripped = parentheticalSuffixRegex.stringByReplacingMatches(in: nfkc, range: range, withTemplate: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if !stripped.isEmpty { nfkc = stripped }
        return nfkc.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    public static func extractVersionTags(_ text: String) -> Set<String> {
        let nfkc = text.precomposedStringWithCompatibilityMapping.lowercased()
        var tags = Set<String>()
        if nfkc.replacingOccurrences(of: " ", with: "").contains("offvocal") {
            tags.insert("offvocal")
        }
        let tokens = nfkc.components(separatedBy: CharacterSet.alphanumerics.inverted)
        for token in tokens where versionTags.contains(token) {
            tags.insert(token)
        }
        for tag in ["现场", "現場", "翻唱", "伴奏"] where nfkc.contains(tag) {
            tags.insert(tag)
        }
        return tags
    }

    public static func artistTokens(_ artist: String) -> [String] {
        let nfkc = artist.precomposedStringWithCompatibilityMapping.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !nfkc.isEmpty else { return [] }
        let replaced = nfkc
            .replacingOccurrences(of: "(?i)\\bfeat\\.?\\b", with: "/", options: .regularExpression)
            .replacingOccurrences(of: "(?i)\\bft\\.?\\b", with: "/", options: .regularExpression)
        let separators = CharacterSet(charactersIn: "/,、&;")
        return replaced.components(separatedBy: separators)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
    }

    public static func scoreCandidate(localTitle: String, localArtist: String, localDurationSec: Double,
                                      candTitle: String, candArtist: String, candDurationSec: Double) -> Double {
        guard !candTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return -1 }

        if localDurationSec > 0 && candDurationSec > 0 {
            let tolerance = max(5.0, localDurationSec * 0.04)
            if abs(candDurationSec - localDurationSec) > tolerance { return -1 }
        }

        let localVersions = extractVersionTags(localTitle)
        let candVersions = extractVersionTags(candTitle)
        for tag in candVersions where !localVersions.contains(tag) {
            return -1
        }

        let compactLocal = compactAlnum(normalizeForMatch(localTitle))
        let compactCand = compactAlnum(normalizeForMatch(candTitle))
        guard !compactLocal.isEmpty, !compactCand.isEmpty else { return -1 }

        var titleScore: Double
        if compactLocal == compactCand {
            titleScore = 100.0
        } else if min(compactLocal.count, compactCand.count) >= 2 &&
                    (compactCand.contains(compactLocal) || compactLocal.contains(compactCand)) {
            titleScore = 82.0
        } else {
            let sim = similarity(compactLocal, compactCand)
            guard sim >= 0.72 else { return -1 }
            titleScore = sim * 80.0
        }

        let localArtists = artistTokens(localArtist)
        if !localArtists.isEmpty {
            let compactCandArtist = compactAlnum(candArtist)
            guard !compactCandArtist.isEmpty else { return -1 }
            let matched = localArtists.contains { token in
                let compactToken = compactAlnum(token)
                return !compactToken.isEmpty &&
                    (compactCandArtist.contains(compactToken) || compactToken.contains(compactCandArtist))
            }
            guard matched else { return -1 }
            titleScore += 20.0
        }

        if localDurationSec > 0 && candDurationSec > 0 {
            titleScore -= abs(candDurationSec - localDurationSec) * 0.5
        }
        return titleScore
    }

    public static func isValidLyricsContent(_ rawLyrics: String) -> Bool {
        let trimmed = rawLyrics.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        let normalized = Lyrics.parseText(trimmed).normalized
        let timestampRegex = try! NSRegularExpression(pattern: #"\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]"#)
        var validLines = 0
        var totalChars = 0
        for lineSub in normalized.split(whereSeparator: \.isNewline) {
            let raw = String(lineSub)
            let range = NSRange(raw.startIndex..<raw.endIndex, in: raw)
            let stripped = timestampRegex.stringByReplacingMatches(in: raw, range: range, withTemplate: "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if stripped.isEmpty || JapaneseDetector.isCreditOrMetaLine(stripped) { continue }
            let lower = stripped.lowercased()
            if lower == "instrumental" || lower == "纯音乐" { continue }
            validLines += 1
            totalChars += stripped.count
        }
        return validLines >= 3 && totalChars >= 20
    }

    public static func looksBilingualOrNoisyLyrics(_ syncedLyrics: String) -> Bool {
        let timed = Lyrics.parseText(syncedLyrics).lines().filter { $0.time != nil }
        guard timed.count >= 4 else { return false }
        var sameTs = 0
        var arrowLines = 0
        for i in timed.indices {
            if timed[i].text.contains("→") {
                arrowLines += 1
            }
            if i > 0, let prev = timed[i - 1].time, let curr = timed[i].time, abs(curr - prev) <= 20 {
                sameTs += 1
            }
        }
        return sameTs * 5 >= timed.count || arrowLines >= 3
    }

    public static func fetchLyrics(title: String, artist: String, durationSec: Double) async -> FetchLyricsResult {
        guard isSearchableTitle(title) else {
            return FetchLyricsResult(lyricsText: nil, source: nil, isSynced: false,
                                     neteaseLrc: nil, neteaseRomalrc: nil, networkOrRateLimitError: false)
        }
        var bestPlain: String?
        var hadError = false

        do {
            let lrclib = try await queryLrclib(title: title, artist: artist, durationSec: durationSec)
            for cand in lrclib {
                if let synced = cand.dict["syncedLyrics"] as? String,
                   !synced.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                   Lyrics.parseText(synced).lines().contains(where: { $0.time != nil }),
                   isValidLyricsContent(synced) {
                    return FetchLyricsResult(lyricsText: synced, source: "lrclib", isSynced: true,
                                             neteaseLrc: nil, neteaseRomalrc: nil, networkOrRateLimitError: false)
                }
                if bestPlain == nil, let plain = cand.dict["plainLyrics"] as? String, isValidLyricsContent(plain) {
                    bestPlain = plain
                }
            }
        } catch is BlockedError {
            hadError = true
        } catch {
            hadError = true
        }

        do {
            let ne = try await queryNeteaseCandidates(title: title, artist: artist, durationSec: durationSec)
            for cand in ne.prefix(3) {
                guard let idNum = cand.dict["id"] as? NSNumber else { continue }
                guard let lyricResp = try await fetchNeteaseLyricJson(songID: idNum.int64Value) else { continue }
                let rawLrc = (lyricResp["lrc"] as? [String: Any])?["lyric"] as? String ?? ""
                let normalizedLrc = Lyrics.parseText(rawLrc).normalized
                if Lyrics.parseText(normalizedLrc).lines().contains(where: { $0.time != nil }),
                   isValidLyricsContent(normalizedLrc) {
                    let rawRoma = (lyricResp["romalrc"] as? [String: Any])?["lyric"] as? String
                    let cleanRoma = rawRoma?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false ? rawRoma : nil
                    return FetchLyricsResult(lyricsText: normalizedLrc, source: "netease", isSynced: true,
                                             neteaseLrc: normalizedLrc, neteaseRomalrc: cleanRoma, networkOrRateLimitError: false)
                }
            }
        } catch is BlockedError {
            hadError = true
        } catch {
            hadError = true
        }

        if let bestPlain {
            return FetchLyricsResult(lyricsText: bestPlain, source: "lrclib", isSynced: false,
                                     neteaseLrc: nil, neteaseRomalrc: nil, networkOrRateLimitError: false)
        }
        return FetchLyricsResult(lyricsText: nil, source: nil, isSynced: false,
                                 neteaseLrc: nil, neteaseRomalrc: nil, networkOrRateLimitError: hadError)
    }

    public static func fetchNeteaseRomaji(title: String, artist: String, durationSec: Double,
                                          localLines: [Lyrics.Line]) async -> FetchRomajiResult {
        guard isSearchableTitle(title), !localLines.isEmpty else {
            return FetchRomajiResult(lines: [:], networkOrRateLimitError: false)
        }
        do {
            let candidates = try await queryNeteaseCandidates(title: title, artist: artist, durationSec: durationSec)
            for cand in candidates.prefix(3) {
                guard let idNum = cand.dict["id"] as? NSNumber else { continue }
                guard let lyricResp = try await fetchNeteaseLyricJson(songID: idNum.int64Value) else { continue }
                let rawLrc = (lyricResp["lrc"] as? [String: Any])?["lyric"] as? String ?? ""
                let rawRoma = (lyricResp["romalrc"] as? [String: Any])?["lyric"] as? String ?? ""
                if rawRoma.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { continue }
                let aligned = RomajiAligner.align(localLines: localLines, neteaseLrc: rawLrc, neteaseRomalrc: rawRoma)
                if !aligned.isEmpty {
                    return FetchRomajiResult(lines: aligned, networkOrRateLimitError: false)
                }
            }
            return FetchRomajiResult(lines: [:], networkOrRateLimitError: false)
        } catch {
            return FetchRomajiResult(lines: [:], networkOrRateLimitError: true)
        }
    }

    private static func queryLrclib(title: String, artist: String, durationSec: Double) async throws -> [ScoredCandidate] {
        let version = (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "1.6.0"
        let ua = "KingOfKge/\(version) (https://github.com/ryotakx/king-of-kge)"
        let primaryArtist = artistTokens(artist).first ?? ""
        var out: [ScoredCandidate] = []
        var seenIDs = Set<Int64>()

        if !primaryArtist.isEmpty && durationSec > 0 {
            var comps = URLComponents(string: "https://lrclib.net/api/get")!
            comps.queryItems = [
                URLQueryItem(name: "track_name", value: title),
                URLQueryItem(name: "artist_name", value: primaryArtist),
                URLQueryItem(name: "duration", value: String(Int(durationSec.rounded())))
            ]
            if let url = comps.url {
                let (status, data) = try await httpGet(url, userAgent: ua)
                if status == 200, let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                    let id = (obj["id"] as? NSNumber)?.int64Value
                    if id == nil || seenIDs.insert(id!).inserted {
                        addIfMatch(&out, obj: obj, localTitle: title, localArtist: artist, localDurationSec: durationSec, netease: false)
                    }
                }
            }
        }

        let hasCleanSynced = out.contains { cand in
            guard let synced = cand.dict["syncedLyrics"] as? String else { return false }
            return !synced.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !looksBilingualOrNoisyLyrics(synced)
        }

        if !hasCleanSynced {
            var comps = URLComponents(string: "https://lrclib.net/api/search")!
            var items = [URLQueryItem(name: "track_name", value: title)]
            if !primaryArtist.isEmpty {
                items.append(URLQueryItem(name: "artist_name", value: primaryArtist))
            }
            comps.queryItems = items
            if let url = comps.url {
                let (status, data) = try await httpGet(url, userAgent: ua)
                if status == 200, let arr = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]] {
                    for obj in arr {
                        if let id = (obj["id"] as? NSNumber)?.int64Value, !seenIDs.insert(id).inserted {
                            continue
                        }
                        addIfMatch(&out, obj: obj, localTitle: title, localArtist: artist, localDurationSec: durationSec, netease: false)
                    }
                }
            }
        }

        return out.sorted { $0.score > $1.score }
    }

    private static func queryNeteaseCandidates(title: String, artist: String, durationSec: Double) async throws -> [ScoredCandidate] {
        let primaryArtist = artistTokens(artist).first ?? ""
        let query = primaryArtist.isEmpty ? title : "\(title) \(primaryArtist)"
        var comps = URLComponents(string: "https://music.163.com/api/search/get/web")!
        comps.queryItems = [
            URLQueryItem(name: "s", value: query),
            URLQueryItem(name: "type", value: "1"),
            URLQueryItem(name: "limit", value: "8")
        ]
        guard let url = comps.url else { return [] }
        let (status, data) = try await httpGet(url, userAgent: "Mozilla/5.0", referer: "https://music.163.com/")
        guard status == 200, let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return [] }
        if let code = (root["code"] as? NSNumber)?.intValue,
           code == -460 || code == 406 || code == 429 || code >= 500 {
            throw BlockedError()
        }
        guard let result = root["result"] as? [String: Any], let songs = result["songs"] as? [[String: Any]] else { return [] }
        var out: [ScoredCandidate] = []
        for song in songs {
            addIfMatch(&out, obj: song, localTitle: title, localArtist: artist, localDurationSec: durationSec, netease: true)
        }
        return out.sorted { $0.score > $1.score }
    }

    private static func fetchNeteaseLyricJson(songID: Int64) async throws -> [String: Any]? {
        var comps = URLComponents(string: "https://music.163.com/api/song/lyric")!
        comps.queryItems = [
            URLQueryItem(name: "id", value: String(songID)),
            URLQueryItem(name: "lv", value: "-1"),
            URLQueryItem(name: "tv", value: "-1"),
            URLQueryItem(name: "rv", value: "-1")
        ]
        guard let url = comps.url else { return nil }
        let (status, data) = try await httpGet(url, userAgent: "Mozilla/5.0", referer: "https://music.163.com/")
        guard status == 200, let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        if let code = (root["code"] as? NSNumber)?.intValue,
           code == -460 || code == 406 || code == 429 || code >= 500 {
            throw BlockedError()
        }
        return root
    }

    private static func addIfMatch(_ out: inout [ScoredCandidate], obj: [String: Any],
                                   localTitle: String, localArtist: String, localDurationSec: Double, netease: Bool) {
        if !netease && (obj["instrumental"] as? Bool == true) { return }
        let candTitle = (netease ? obj["name"] as? String : obj["trackName"] as? String) ?? ""
        let candArtist: String
        let candDurationSec: Double
        if netease {
            candDurationSec = ((obj["duration"] as? NSNumber)?.doubleValue ?? 0.0) / 1000.0
            let artists = (obj["artists"] as? [[String: Any]]) ?? []
            candArtist = artists.compactMap { $0["name"] as? String }.joined(separator: " / ")
        } else {
            candArtist = (obj["artistName"] as? String) ?? ""
            candDurationSec = (obj["duration"] as? NSNumber)?.doubleValue ?? 0.0
        }
        var score = scoreCandidate(localTitle: localTitle, localArtist: localArtist, localDurationSec: localDurationSec,
                                   candTitle: candTitle, candArtist: candArtist, candDurationSec: candDurationSec)
        if score >= 0 {
            if !netease, let synced = obj["syncedLyrics"] as? String, !synced.isEmpty {
                score += 10.0
                if looksBilingualOrNoisyLyrics(synced) {
                    score -= 35.0
                }
            }
            out.append(ScoredCandidate(score: score, dict: obj))
        }
    }

    private static func httpGet(_ url: URL, userAgent: String, referer: String? = nil) async throws -> (Int, Data) {
        guard url.scheme?.lowercased() == "https" else { throw BlockedError() }
        var req = URLRequest(url: url)
        req.timeoutInterval = timeoutSeconds
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        if let referer { req.setValue(referer, forHTTPHeaderField: "Referer") }

        let (data, resp): (Data, URLResponse)
        do {
            (data, resp) = try await URLSession.shared.data(for: req)
        } catch {
            throw BlockedError()
        }
        guard let http = resp as? HTTPURLResponse else { throw BlockedError() }
        if http.statusCode == 403 || http.statusCode == 429 || http.statusCode >= 500 {
            throw BlockedError()
        }
        guard data.count <= maxResponseBytes else { throw BlockedError() }
        return (http.statusCode, data)
    }

    private static func compactAlnum(_ text: String) -> String {
        let nfkc = text.precomposedStringWithCompatibilityMapping.lowercased()
        var scalars = String.UnicodeScalarView()
        for scalar in nfkc.unicodeScalars where CharacterSet.alphanumerics.contains(scalar) {
            scalars.append(scalar)
        }
        return String(scalars)
    }

    private static func similarity(_ a: String, _ b: String) -> Double {
        let aChars = Array(a)
        let bChars = Array(b)
        let maxLen = max(aChars.count, bChars.count)
        guard maxLen > 0 else { return 1.0 }
        var prev = Array(0...bChars.count)
        var curr = [Int](repeating: 0, count: bChars.count + 1)
        for i in 1...aChars.count {
            curr[0] = i
            for j in 1...bChars.count {
                let cost = aChars[i - 1] == bChars[j - 1] ? 0 : 1
                curr[j] = min(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            prev = curr
        }
        return 1.0 - Double(prev[bChars.count]) / Double(maxLen)
    }
}

public actor AutoLyricsCoordinator {
    private var inFlight: Set<String> = []

    public init() {}

    public func enqueueAuto(songIDs: [String], library: any LyricsLibraryStore,
                            onSongEnriched: @escaping @MainActor (String, Bool, Bool) async -> Void) {
        let accepted = songIDs.filter { !$0.isEmpty && inFlight.insert($0).inserted }
        guard !accepted.isEmpty else { return }

        Task(priority: .utility) { [weak self] in
            defer {
                Task { await self?.release(accepted) }
            }
            var circuitTripped = false
            for (index, id) in accepted.enumerated() {
                if circuitTripped { break }
                if index > 0 {
                    try? await Task.sleep(for: .milliseconds(300))
                }
                let result = await self?.processSong(id, library: library) ?? .empty
                if result.networkError {
                    circuitTripped = true
                } else if result.lyricsAdded || result.romajiAdded {
                    await onSongEnriched(id, result.lyricsAdded, result.romajiAdded)
                }
            }
        }
    }

    public func fetchManual(songID: String, library: any LyricsLibraryStore) async -> ManualFetchOutcome {
        let before = await library.song(songID)
        let hadLyrics = before?.lyrics != nil
        let result = await processSong(songID, library: library)
        if result.lyricsAdded && result.romajiAdded { return .lyricsAndRomajiAdded }
        if result.lyricsAdded { return .lyricsAdded }
        if result.romajiAdded { return .romajiAdded }
        if result.alreadyComplete { return .alreadyComplete }
        if result.networkError { return .networkError }
        return hadLyrics ? .notFoundRomaji : .notFoundLyrics
    }

    private func release(_ ids: [String]) {
        for id in ids { inFlight.remove(id) }
    }

    private struct ProcessResult {
        static let empty = ProcessResult(lyricsAdded: false, romajiAdded: false, networkError: false, alreadyComplete: false)
        let lyricsAdded: Bool
        let romajiAdded: Bool
        let networkError: Bool
        let alreadyComplete: Bool
    }

    private func processSong(_ id: String, library: any LyricsLibraryStore) async -> ProcessResult {
        guard var song = await library.song(id) else { return .empty }
        var lyricsAdded = false
        var romajiAdded = false
        var networkError = false
        var cachedNeLrc: String?
        var cachedNeRomalrc: String?

        if song.lyrics == nil {
            let fetched = await LyricsFetcher.fetchLyrics(title: song.title, artist: song.artist, durationSec: song.duration)
            networkError = fetched.networkOrRateLimitError
            if let text = fetched.lyricsText {
                if (try? await library.storeAutoLyrics(text, for: id)) == true {
                    lyricsAdded = true
                    cachedNeLrc = fetched.neteaseLrc
                    cachedNeRomalrc = fetched.neteaseRomalrc
                }
                if let refreshed = await library.song(id) {
                    song = refreshed
                }
            }
        }

        guard let currentLyrics = song.lyrics else {
            return ProcessResult(lyricsAdded: false, romajiAdded: false, networkError: networkError, alreadyComplete: false)
        }
        guard JapaneseDetector.isJapaneseLyrics(currentLyrics.normalized) else {
            return ProcessResult(lyricsAdded: lyricsAdded, romajiAdded: false, networkError: networkError, alreadyComplete: !lyricsAdded)
        }
        if await library.hasAnyRomaji(for: song) {
            return ProcessResult(lyricsAdded: lyricsAdded, romajiAdded: false, networkError: networkError, alreadyComplete: !lyricsAdded)
        }

        let localLines = RomajiAligner.extractLyricLines(currentLyrics)
        var aligned: [String: String] = [:]
        if let neLrc = cachedNeLrc, let neRoma = cachedNeRomalrc {
            aligned = RomajiAligner.align(localLines: localLines, neteaseLrc: neLrc, neteaseRomalrc: neRoma)
        }
        if aligned.isEmpty {
            let romaRes = await LyricsFetcher.fetchNeteaseRomaji(
                title: song.title, artist: song.artist, durationSec: song.duration, localLines: localLines
            )
            networkError = networkError || romaRes.networkOrRateLimitError
            aligned = romaRes.lines
        }

        if !aligned.isEmpty, (try? await library.saveAutoRomaji(aligned, source: "netease", for: id)) == true {
            romajiAdded = true
        }
        return ProcessResult(lyricsAdded: lyricsAdded, romajiAdded: romajiAdded, networkError: networkError, alreadyComplete: false)
    }
}
