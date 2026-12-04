import CoreFoundation
import Foundation

struct Lyrics: Codable, Equatable, Sendable {
    let raw: String
    let normalized: String
    var offset: Int64 = 0

    struct Line: Equatable {
        let time: Int64?
        let text: String
    }

    struct RomajiAssets: Equatable, Sendable {
        struct Token: Equatable, Sendable {
            let surface: String
            let reading: String
        }

        let lines: [String: String]
        let aligned: [String: [[String]]]

        var isEmpty: Bool { lines.isEmpty && aligned.isEmpty }

        func tokens(for line: String) -> [Token]? {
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

        func lineReading(for line: String) -> String? {
            guard let value = lines[line], !value.isEmpty else { return nil }
            return value
        }
    }

    static func romaji(for song: String) -> [String: String] {
        guard let file = Bundle.main.url(forResource: song, withExtension: "json", subdirectory: "romaji"),
              let data = try? Data(contentsOf: file),
              let lyrics = try? JSONDecoder().decode([String: String].self, from: data) else { return [:] }
        return lyrics
    }

    static func romajiAssets(for song: String, localDirectory: URL? = nil) -> RomajiAssets {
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

    static func read(_ url: URL) throws -> Lyrics {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let limit = 2 * 1024 * 1024
        let data = try handle.read(upToCount: limit + 1) ?? Data()
        guard data.count <= limit else { throw LibraryError("歌词文件超过 2 MiB。") }
        let gb = CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue))
        guard let state = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .init(rawValue: gb)),
              !state.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw LibraryError("歌词为空或编码无法识别。")
        }
        return parseText(state)
    }

    static func parseText(_ state: String, offset: Int64 = 0) -> Lyrics {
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

    func lines() -> [Line] {
        let timestamp = #/\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]/#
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
            let stamps = line.matches(of: timestamp)
            guard let last = stamps.last else {
                plain.append(Line(time: nil, text: line))
                continue
            }
            let text = line[last.range.upperBound...].trimmingCharacters(in: .whitespaces)
            guard !text.isEmpty else { continue }
            for stamp in stamps {
                let minutes = Int64(stamp.output.1) ?? 0
                let seconds = Int64(stamp.output.2) ?? 0
                let fraction = stamp.output.3.map { Int64(String($0).padding(toLength: 3, withPad: "0", startingAt: 0)) ?? 0 } ?? 0
                let time = max(0, 60_000 * minutes + 1000 * seconds + fraction + fileOffset)
                timed.append(Line(time: max(0, time + offset), text: text))
            }
        }
        return timed.isEmpty ? plain : timed.sorted { ($0.time ?? 0) < ($1.time ?? 0) }
    }
}
