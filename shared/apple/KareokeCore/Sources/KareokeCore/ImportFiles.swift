import CommonCrypto
import CoreFoundation
import CryptoKit
import Foundation

#if os(macOS)
public struct LinkedFolder: Codable, Identifiable, Sendable {
    public let id: UUID
    public var name: String
    public var bookmark: Data
    private var lastPath: String?

    public init(url: URL) throws {
        id = UUID()
        name = url.lastPathComponent
        bookmark = try Self.bookmark(for: url)
        lastPath = url.path
    }

    private static func bookmark(for url: URL) throws -> Data {
        try url.bookmarkData(options: [.withSecurityScope, .securityScopeAllowOnlyReadAccess],
                             includingResourceValuesForKeys: nil, relativeTo: nil)
    }

    public mutating func resolve() throws -> URL {
        var stale = false
        let url = try URL(resolvingBookmarkData: bookmark, options: [.withSecurityScope, .withoutUI],
                          relativeTo: nil, bookmarkDataIsStale: &stale)
        if stale {
            bookmark = try withFileAccess(url) { try Self.bookmark(for: url) }
            name = url.lastPathComponent
        }
        lastPath = url.path
        return url
    }

    public mutating func authorize(_ url: URL) throws {
        bookmark = try Self.bookmark(for: url)
        name = url.lastPathComponent
        lastPath = url.path
    }

    public var location: URL? {
        var copy = self
        if let known = try? copy.resolve() {
            return withFileAccess(known) { known.standardizedFileURL.resolvingSymlinksInPath() }
        }
        if let path = lastPath ?? (URL.resourceValues(forKeys: [.pathKey], fromBookmarkData: bookmark)?.allValues[.pathKey] as? String) {
            return URL(fileURLWithPath: path, isDirectory: true).standardizedFileURL
        }
        return nil
    }
}
#endif

public func withFileAccess<T>(_ url: URL, _ action: () throws -> T) rethrows -> T {
    let accessed = url.startAccessingSecurityScopedResource()
    defer { if accessed { url.stopAccessingSecurityScopedResource() } }
    return try action()
}

public struct ImportCandidate: Identifiable, Sendable {
    public let audio: URL
    public let lyrics: URL?
    public let accompaniment: URL?
    public let ambiguous: Bool
    public var id: URL { audio }

    public init(audio: URL, lyrics: URL?, accompaniment: URL?, ambiguous: Bool) {
        self.audio = audio
        self.lyrics = lyrics
        self.accompaniment = accompaniment
        self.ambiguous = ambiguous
    }

    public static let audioExtensions: Set<String> = ["mp3", "flac", "aac", "m4a", "wav", "ncm"]
    public static let lyricExtensions: Set<String> = ["lrc", "txt"]
    private static let keys: Set<URLResourceKey> = [
        .isRegularFileKey, .isSymbolicLinkKey,
        .isUbiquitousItemKey, .ubiquitousItemDownloadingStatusKey, .fileSizeKey
    ]

    public static func scan(_ folder: URL) throws -> ([ImportCandidate], [String]) {
        var unavailable: [String] = []
        guard let entries = FileManager.default.enumerator(
            at: folder,
            includingPropertiesForKeys: Array(keys),
            options: [.skipsHiddenFiles, .skipsPackageDescendants],
            errorHandler: { url, _ in
                unavailable.append(url.lastPathComponent)
                return true
            }
        ) else { throw LibraryError(LBG("err.folder.unreadable")) }
        var files: [URL] = []
        for case let file as URL in entries {
            let ext = file.pathExtension.lowercased()
            guard audioExtensions.contains(ext) || lyricExtensions.contains(ext) else { continue }
            guard let values = try? file.resourceValues(forKeys: keys), values.isRegularFile == true,
                  values.isSymbolicLink == false else { continue }
            if values.fileSize == 0 || (values.isUbiquitousItem == true &&
                    values.ubiquitousItemDownloadingStatus == .notDownloaded) {
                unavailable.append(file.lastPathComponent)
            } else {
                files.append(file)
            }
        }
        return (pair(files), unavailable)
    }

    public static func pair(_ files: [URL]) -> [ImportCandidate] {
        let groups = Dictionary(grouping: Set(files), by: key)
        return groups.values.flatMap { files -> [ImportCandidate] in
            let originals = files.filter { audioExtensions.contains($0.pathExtension.lowercased()) && !isCompanion($0) }
            let lyrics = files.filter { lyricExtensions.contains($0.pathExtension.lowercased()) }
            let accompaniments = files.filter(isCompanion)
            let ambiguous = originals.count > 1 || lyrics.count > 1 || accompaniments.count > 1
            return originals.map { url in
                ImportCandidate(
                    audio: url,
                    lyrics: originals.count == 1 && lyrics.count == 1 ? lyrics.first : nil,
                    accompaniment: originals.count == 1 && accompaniments.count == 1 ? accompaniments.first : nil,
                    ambiguous: ambiguous
                )
            }
        }.sorted { $0.audio.path.localizedStandardCompare($1.audio.path) == .orderedAscending }
    }

    public static func isCompanion(_ url: URL) -> Bool {
        url.lastPathComponent.lowercased().hasSuffix(".instrumental.flac")
    }

    public static func key(_ url: URL) -> String {
        var base = url.deletingPathExtension().lastPathComponent.precomposedStringWithCanonicalMapping.lowercased()
        if isCompanion(url) { base.removeLast(".instrumental".count) }
        let directory = url.deletingLastPathComponent().standardizedFileURL.path
        return directory + "\0" + base
    }
}

public struct ImportItem: Identifiable, Sendable {
    public let candidate: ImportCandidate
    public let supplementsExisting: Bool
    public var id: URL { candidate.id }

    public init(candidate: ImportCandidate, supplementsExisting: Bool) {
        self.candidate = candidate
        self.supplementsExisting = supplementsExisting
    }
}

public struct ImportCheck: Sendable {
    public var items: [ImportItem]
    public var duplicates: Int
    public var inLibrary: Int
    public var unavailable: [String]

    public init(items: [ImportItem] = [], duplicates: Int = 0, inLibrary: Int = 0, unavailable: [String] = []) {
        self.items = items
        self.duplicates = duplicates
        self.inLibrary = inLibrary
        self.unavailable = unavailable
    }
}

public func readExact(_ file: FileHandle, _ length: Int) throws -> Data {
    guard length > 0 else { return Data() }
    var data = Data()
    while data.count < length {
        guard let part = try file.read(upToCount: length - data.count), !part.isEmpty else {
            throw LibraryError(LBG("err.file.unexpected_eof"))
        }
        data.append(part)
    }
    return data
}

public func sha256(_ url: URL, flacFramesOnly: Bool = false) throws -> String {
    let file = try FileHandle(forReadingFrom: url)
    defer { try? file.close() }
    if flacFramesOnly {
        guard try readExact(file, 4) == Data("fLaC".utf8) else { throw LibraryError(LBG("err.flac.invalid_header")) }
        let length = try file.seekToEnd()
        try file.seek(toOffset: 4)
        while true {
            let header = [UInt8](try readExact(file, 4))
            let metadataBytes = UInt64(header[1]) << 16 | UInt64(header[2]) << 8 | UInt64(header[3])
            let next = try file.offset() + metadataBytes
            guard next < length else { throw LibraryError(LBG("err.flac.incomplete")) }
            try file.seek(toOffset: next)
            if header[0] & 0x80 != 0 { break }
        }
    }
    var digest = SHA256()
    while let data = try file.read(upToCount: 64 * 1024), !data.isEmpty {
        digest.update(data: data)
    }
    return digest.finalize().map { String(format: "%02x", $0) }.joined()
}

public enum NCMDecoder {
    // Compatible with Android NcmDecoder and magic-akari/ncmc (MIT).
    public static let audioLimit: UInt64 = 100 * 1024 * 1024
    private static let keyPrefix = Data("neteasecloudmusic".utf8)
    private static let core = Data("hzHRAmso5kInbaxW".utf8)

    public static func decode(_ source: URL, into destination: URL) throws {
        let input = try FileHandle(forReadingFrom: source)
        defer { try? input.close() }
        guard try readExact(input, 10).prefix(8) == Data("CTENFDAM".utf8) else {
            throw LibraryError(LBG("err.ncm.unsupported"))
        }
        let encryptedLength = try fieldLength(input)
        guard encryptedLength >= 16, encryptedLength <= 4096, encryptedLength % 16 == 0 else {
            throw LibraryError(LBG("err.ncm.invalid_key_length"))
        }
        let encrypted = try readExact(input, encryptedLength).map { $0 ^ 0x64 }
        var decrypted = [UInt8](repeating: 0, count: encrypted.count + 16)
        var written = 0
        let status = core.withUnsafeBytes { key in
            CCCrypt(
                CCOperation(kCCDecrypt),
                CCAlgorithm(kCCAlgorithmAES),
                CCOptions(kCCOptionECBMode | kCCOptionPKCS7Padding),
                key.baseAddress,
                core.count,
                nil,
                encrypted,
                encrypted.count,
                &decrypted,
                decrypted.count,
                &written
            )
        }
        guard status == kCCSuccess, written > keyPrefix.count,
              Data(decrypted.prefix(keyPrefix.count)) == keyPrefix else {
            throw LibraryError(LBG("err.ncm.invalid_key"))
        }
        let key = Array(decrypted[keyPrefix.count..<written])
        var state = Array(0..<256)
        var j = 0
        for i in 0..<256 {
            j = (j + state[i] + Int(key[i % key.count])) & 255
            state.swapAt(i, j)
        }
        let mask = (0..<256).map { i -> UInt8 in
            let a = (i + 1) & 255
            let b = (a + state[a]) & 255
            return UInt8(state[(state[a] + state[b]) & 255])
        }
        let metadata = try fieldLength(input)
        try input.seek(toOffset: input.offset() + UInt64(metadata) + 5)
        let artwork = try fieldLength(input)
        guard try fieldLength(input) <= artwork else { throw LibraryError(LBG("err.ncm.invalid_artwork")) }
        try input.seek(toOffset: input.offset() + UInt64(artwork))

        guard FileManager.default.createFile(atPath: destination.path, contents: nil) else {
            throw LibraryError(LBG("err.temp.create_failed"))
        }
        let output = try FileHandle(forWritingTo: destination)
        defer { try? output.close() }
        var offset = 0
        while var chunk = try input.read(upToCount: 64 * 1024), !chunk.isEmpty {
            guard UInt64(offset + chunk.count) <= audioLimit else { throw LibraryError(LBG("err.audio.too_large")) }
            for i in chunk.indices { chunk[i] ^= mask[(offset + i) & 255] }
            try output.write(contentsOf: chunk)
            offset += chunk.count
        }
        guard offset >= 12 else { throw LibraryError(LBG("err.ncm.incomplete_audio")) }
        try output.synchronize()
    }

    private static func fieldLength(_ input: FileHandle) throws -> Int {
        let bytes = [UInt8](try readExact(input, 4))
        let value = Int(bytes[0]) | Int(bytes[1]) << 8 | Int(bytes[2]) << 16 | Int(bytes[3]) << 24
        guard value <= 16 * 1024 * 1024 else { throw LibraryError(LBG("err.ncm.header_too_large")) }
        return value
    }
}
