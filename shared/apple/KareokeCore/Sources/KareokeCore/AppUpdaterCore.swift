import CryptoKit
import Foundation

public struct ReleaseInfo: Equatable, Sendable {
    public let version: String
    public let tag: String
    public let notes: String
    public let htmlURL: URL
    public let assetName: String?
    public let assetURL: URL?
    public let assetSize: Int64
    public let sha256URL: URL?

    public init(
        version: String,
        tag: String,
        notes: String,
        htmlURL: URL,
        assetName: String?,
        assetURL: URL?,
        assetSize: Int64,
        sha256URL: URL?
    ) {
        self.version = version
        self.tag = tag
        self.notes = notes
        self.htmlURL = htmlURL
        self.assetName = assetName
        self.assetURL = assetURL
        self.assetSize = assetSize
        self.sha256URL = sha256URL
    }
}

public enum AppUpdaterCore {
    nonisolated public static let latestReleaseURL = URL(string: "https://api.github.com/repos/ryotakx/king-of-kge/releases/latest")!
    nonisolated public static let fallbackReleasePage = URL(string: "https://github.com/ryotakx/king-of-kge/releases")!

    public static var currentVersion: String {
        (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? "1.6.0"
    }

    nonisolated public static func isTrustedGithubURL(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https",
              let host = url.host?.lowercased(), !host.isEmpty else { return false }
        return host == "github.com" || host == "api.github.com" || host.hasSuffix(".githubusercontent.com")
    }

    nonisolated public static func isNewerVersion(_ remote: String, than current: String) -> Bool {
        func parts(_ raw: String) -> [Int] {
            var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if s.lowercased().hasPrefix("v") { s.removeFirst() }
            if let cut = s.firstIndex(where: { $0 == "-" || $0 == "+" }) {
                s = String(s[..<cut])
            }
            return s.split(separator: ".").map { Int($0) ?? 0 }
        }
        let r = parts(remote)
        let c = parts(current)
        let count = max(r.count, c.count)
        for i in 0..<count {
            let rv = i < r.count ? r[i] : 0
            let cv = i < c.count ? c[i] : 0
            if rv != cv { return rv > cv }
        }
        return false
    }

    nonisolated public static func parseSha256Sum(_ text: String, filename: String) -> String? {
        let target = URL(fileURLWithPath: filename).lastPathComponent
        for rawLine in text.split(whereSeparator: \.isNewline) {
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !line.isEmpty else { continue }
            let fields = line.split(maxSplits: 1, omittingEmptySubsequences: true, whereSeparator: { $0 == " " || $0 == "\t" })
            guard fields.count == 2 else { continue }
            let digest = String(fields[0]).lowercased()
            var file = String(fields[1]).trimmingCharacters(in: .whitespacesAndNewlines)
            if file.hasPrefix("*") { file.removeFirst() }
            let base = URL(fileURLWithPath: file).lastPathComponent
            if (file == target || base == target),
               digest.count == 64,
               digest.allSatisfy({ ("0"..."9").contains($0) || ("a"..."f").contains($0) }) {
                return digest
            }
        }
        return nil
    }

    nonisolated public static func parseReleasePayload(
        _ data: Data,
        assetExtension: String,
        preferredKeyword: String
    ) throws -> ReleaseInfo {
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tag = json["tag_name"] as? String else {
            throw LibraryError(LBG("update.err.invalid_response"))
        }
        let version = tag.lowercased().hasPrefix("v") ? String(tag.dropFirst()) : tag
        let notes = (json["body"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let htmlString = json["html_url"] as? String ?? ""
        let htmlURL = (URL(string: htmlString).flatMap { isTrustedGithubURL($0) ? $0 : nil }) ?? fallbackReleasePage

        var assetName: String?
        var assetURL: URL?
        var assetSize: Int64 = 0
        var shaURL: URL?

        if let assets = json["assets"] as? [[String: Any]] {
            for asset in assets {
                guard let name = asset["name"] as? String,
                      let rawURL = asset["browser_download_url"] as? String,
                      let url = URL(string: rawURL), isTrustedGithubURL(url) else { continue }
                if name == "SHA256SUMS.txt" {
                    shaURL = url
                } else if name.lowercased().hasSuffix(assetExtension) && (assetURL == nil || name.lowercased().contains(preferredKeyword)) {
                    assetName = name
                    assetURL = url
                    assetSize = (asset["size"] as? NSNumber)?.int64Value ?? 0
                }
            }
        }
        return ReleaseInfo(
            version: version,
            tag: tag,
            notes: notes,
            htmlURL: htmlURL,
            assetName: assetName,
            assetURL: assetURL,
            assetSize: assetSize,
            sha256URL: shaURL
        )
    }

    nonisolated public static func sha256Hex(of fileURL: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: fileURL)
        defer { try? handle.close() }
        var hasher = SHA256()
        while let chunk = try handle.read(upToCount: 64 * 1024), !chunk.isEmpty {
            hasher.update(data: chunk)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }
}
