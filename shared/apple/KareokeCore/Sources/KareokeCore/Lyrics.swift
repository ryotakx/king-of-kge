import CoreFoundation
import Foundation

public struct Lyrics: Codable, Equatable, Sendable {
    public let raw: String
    public let normalized: String
    public var offset: Int64

    public init(raw: String, normalized: String, offset: Int64 = 0) {
        self.raw = raw
        self.normalized = normalized
        self.offset = offset
    }

    public struct Line: Equatable, Sendable {
        public let time: Int64?
        public let text: String

        public init(time: Int64?, text: String) {
            self.time = time
            self.text = text
        }
    }

    public struct RomajiAssets: Equatable, Sendable {
        public struct Token: Equatable, Sendable {
            public let surface: String
            public let reading: String

            public init(surface: String, reading: String) {
                self.surface = surface
                self.reading = reading
            }
        }

        public let lines: [String: String]
        public let aligned: [String: [[String]]]

        public init(lines: [String: String], aligned: [String: [[String]]]) {
            self.lines = lines
            self.aligned = aligned
        }

        public var isEmpty: Bool { lines.isEmpty && aligned.isEmpty }

        public func tokens(for line: String) -> [Token]? {
            guard let pairs = aligned[line], !pairs.isEmpty else { return nil }
            var result: [Token] = []
            var reconstructed = ""
            for pair in pairs {
                guard pair.count == 2 else { return nil }
                let surface = pair[0]
                let reading = pair[1]
                guard !surface.isEmpty else { return nil }
                reconstructed += surface
                result.append(Token(surface: surface, reading: reading))
            }
            return reconstructed == line ? result : nil
        }

        public func lineReading(for line: String) -> String? {
            guard let value = lines[line], !value.isEmpty else { return nil }
            return value
        }
    }

    public static func romaji(for song: String) -> [String: String] {
        guard let file = Bundle.main.url(forResource: song, withExtension: "json", subdirectory: "romaji"),
              let data = try? Data(contentsOf: file),
              let lyrics = try? JSONDecoder().decode([String: String].self, from: data) else { return [:] }
        return lyrics
    }

    public static func romajiAssets(for song: String, localDirectory: URL? = nil) -> RomajiAssets {
        if let localDirectory, let local = RomajiStore.loadAssets(for: song, in: localDirectory) {
            return local
        }
        let lines = romaji(for: song)
        let aligned: [String: [[String]]]
        if let file = Bundle.main.url(forResource: "\(song).aligned", withExtension: "json", subdirectory: "romaji"),
           let data = try? Data(contentsOf: file),
           let decoded = try? JSONDecoder().decode([String: [[String]]].self, from: data) {
            aligned = decoded
        } else {
            aligned = [:]
        }
        return RomajiAssets(lines: lines, aligned: aligned)
    }

    public static func read(_ url: URL) throws -> Lyrics {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let limit = 2 * 1024 * 1024
        let data = try handle.read(upToCount: limit + 1) ?? Data()
        guard data.count <= limit else { throw LibraryError(LBG("err.lyrics.too_large")) }
        return parseText(try decodeData(data))
    }

    public static func decodeData(_ data: Data) throws -> String {
        guard !data.isEmpty else { throw LibraryError(LBG("err.lyrics.unreadable")) }

        let decoded: String?
        if data.starts(with: [0xFE, 0xFF]) {
            decoded = String(data: data.dropFirst(2), encoding: .utf16BigEndian)
        } else if data.starts(with: [0xFF, 0xFE]) {
            decoded = String(data: data.dropFirst(2), encoding: .utf16LittleEndian)
        } else if data.starts(with: [0xEF, 0xBB, 0xBF]) {
            decoded = String(data: data.dropFirst(3), encoding: .utf8)
        } else if let utf8 = String(data: data, encoding: .utf8), !utf8.contains("\u{0000}") {
            decoded = utf8
        } else if data.contains(0x00) && data.count >= 2 && data.count % 2 == 0 {
            let evenZeros = stride(from: 0, to: min(data.count, 128), by: 2).filter { data[$0] == 0 }.count
            let oddZeros = stride(from: 1, to: min(data.count, 128), by: 2).filter { data[$0] == 0 }.count
            if evenZeros > oddZeros {
                decoded = String(data: data, encoding: .utf16BigEndian) ?? String(data: data, encoding: .utf16LittleEndian)
            } else {
                decoded = String(data: data, encoding: .utf16LittleEndian) ?? String(data: data, encoding: .utf16BigEndian)
            }
        } else {
            let sjisRaw = CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.shiftJIS.rawValue))
            let gbRaw = CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue))
            let sjis = String(data: data, encoding: .init(rawValue: sjisRaw))
            let gb = String(data: data, encoding: .init(rawValue: gbRaw))
            if let sjis, let gb {
                let sjisKana = kanaCount(sjis)
                let gbKana = kanaCount(gb)
                if (JapaneseDetector.isJapaneseLyrics(sjis) && !JapaneseDetector.isJapaneseLyrics(gb)) ||
                   (sjisKana >= 4 && sjisKana > gbKana * 2) {
                    decoded = sjis
                } else {
                    decoded = gb
                }
            } else {
                decoded = gb ?? sjis
            }
        }

        guard let state = decoded,
              !state.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw LibraryError(LBG("err.lyrics.unreadable"))
        }
        return state
    }

    private static func kanaCount(_ text: String) -> Int {
        var count = 0
        for scalar in text.unicodeScalars {
            let v = scalar.value
            if v != 0x30FC && v != 0x30FB && ((v >= 0x3040 && v <= 0x309F) || (v >= 0x30A0 && v <= 0x30FF)) {
                count += 1
            }
        }
        return count
    }

    public static func parseText(_ state: String, offset: Int64 = 0) -> Lyrics {
        let text = state.replacingOccurrences(of: "\u{feff}", with: "").replacingOccurrences(of: "\r\n", with: "\n")
        let normalized = text.split(separator: "\n", omittingEmptySubsequences: false).map { line in
            guard line.trimmingCharacters(in: .whitespaces).hasPrefix("{"),
                  let json = try? JSONSerialization.jsonObject(with: Data(line.utf8)) as? [String: Any],
                  let time = (json["t"] as? NSNumber)?.int64Value, (0...59_999_999).contains(time),
                  let words = json["c"] as? [[String: Any]] else { return String(line) }
            let content = words.compactMap { $0["tx"] as? String }.joined()
            return String(format: "[%02lld:%02lld.%03lld]", time / 60_000, time / 1000 % 60, time % 1000) + content
        }.joined(separator: "\n")
        return Lyrics(raw: state, normalized: normalized, offset: min(30_000, max(-30_000, offset)))
    }

    public func lines() -> [Line] {
        let leadingRegex = #/^\s*((?:\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]\s*)+)(.*)$/#
        let timestamp = #/\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]/#
        let inlineTag = #/\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]|<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>/#
        let offsetTag = #/(?i)\[offset:([+-]?\d+)\]/#
        var fileOffset: Int64 = 0
        var timed: [Line] = []
        var plain: [Line] = []
        for rawLine in normalized.split(separator: "\n") {
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !line.isEmpty else { continue }
            if let entry = line.firstMatch(of: offsetTag), let value = Int64(entry.output.1) {
                fileOffset = min(86_400_000, max(-86_400_000, value))
                continue
            }
            guard let leading = line.firstMatch(of: leadingRegex) else {
                plain.append(Line(time: nil, text: line))
                continue
            }
            let prefix = String(leading.output.1)
            let body = String(leading.output.2)
                .replacing(inlineTag, with: "")
                .trimmingCharacters(in: .whitespaces)
            guard !body.isEmpty else { continue }
            for stamp in prefix.matches(of: timestamp) {
                let minutes = Int64(stamp.output.1) ?? 0
                let seconds = Int64(stamp.output.2) ?? 0
                let fraction = stamp.output.3.map { Int64(String($0).padding(toLength: 3, withPad: "0", startingAt: 0)) ?? 0 } ?? 0
                let time = max(0, 60_000 * minutes + 1000 * seconds + fraction + fileOffset)
                timed.append(Line(time: max(0, time + offset), text: body))
            }
        }
        return timed.isEmpty ? plain : timed.sorted { ($0.time ?? 0) < ($1.time ?? 0) }
    }
}
