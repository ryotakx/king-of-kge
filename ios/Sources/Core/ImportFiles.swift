import CommonCrypto
import CoreFoundation
import CryptoKit
import Foundation

struct LibraryError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

func withFileAccess<T>(_ url: URL, _ action: () throws -> T) rethrows -> T {
    let accessed = url.startAccessingSecurityScopedResource()
    defer { if accessed { url.stopAccessingSecurityScopedResource() } }
    return try action()
}

struct ImportCandidate: Identifiable, Sendable {
    let audio: URL
    let lyrics: URL?
    let accompaniment: URL?
    let ambiguous: Bool
    var id: URL { audio }

    static let audioExtensions: Set<String> = ["mp3", "flac", "aac", "m4a", "wav", "ncm"]
    static let lyricExtensions: Set<String> = ["lrc", "txt"]

    static func pair(_ files: [URL]) -> [ImportCandidate] {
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

    static func isCompanion(_ url: URL) -> Bool {
        url.lastPathComponent.lowercased().hasSuffix(".instrumental.flac")
    }

    static func key(_ url: URL) -> String {
        var base = url.deletingPathExtension().lastPathComponent.precomposedStringWithCanonicalMapping.lowercased()
        if isCompanion(url) { base.removeLast(".instrumental".count) }
        return base
    }
}

func readExact(_ file: FileHandle, _ length: Int) throws -> Data {
    guard length > 0 else { return Data() }
    var data = Data()
    while data.count < length {
        guard let part = try file.read(upToCount: length - data.count), !part.isEmpty else {
            throw LibraryError("文件提前结束。")
        }
        data.append(part)
    }
    return data
}

func sha256(_ url: URL, flacFramesOnly: Bool = false) throws -> String {
    let file = try FileHandle(forReadingFrom: url)
    defer { try? file.close() }
    if flacFramesOnly {
        guard try readExact(file, 4) == Data("fLaC".utf8) else { throw LibraryError("FLAC 文件头无效。") }
        let length = try file.seekToEnd()
        try file.seek(toOffset: 4)
        while true {
            let header = [UInt8](try readExact(file, 4))
            let metadataBytes = UInt64(header[1]) << 16 | UInt64(header[2]) << 8 | UInt64(header[3])
            let next = try file.offset() + metadataBytes
            guard next < length else { throw LibraryError("FLAC 音频数据不完整。") }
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

enum NCMDecoder {
    // Compatible with Android NcmDecoder and magic-akari/ncmc (MIT).
    static let audioLimit: UInt64 = 100 * 1024 * 1024
    private static let keyPrefix = Data("neteasecloudmusic".utf8)
    private static let core = Data("hzHRAmso5kInbaxW".utf8)

    static func decode(_ source: URL, into destination: URL) throws {
        let input = try FileHandle(forReadingFrom: source)
        defer { try? input.close() }
        guard try readExact(input, 10).prefix(8) == Data("CTENFDAM".utf8) else {
            throw LibraryError("不是受支持的 NCM 文件。")
        }
        let encryptedLength = try fieldLength(input)
        guard encryptedLength >= 16, encryptedLength <= 4096, encryptedLength % 16 == 0 else {
            throw LibraryError("NCM 密钥长度无效。")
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
              Data(decrypted.prefix(keyPrefix.count)) == keyPrefix else { throw LibraryError("NCM 密钥无效。") }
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
        guard try fieldLength(input) <= artwork else { throw LibraryError("NCM 封面长度无效。") }
        try input.seek(toOffset: input.offset() + UInt64(artwork))

        guard FileManager.default.createFile(atPath: destination.path, contents: nil) else {
            throw LibraryError("无法创建导入临时文件。")
        }
        let output = try FileHandle(forWritingTo: destination)
        defer { try? output.close() }
        var offset = 0
        while var chunk = try input.read(upToCount: 64 * 1024), !chunk.isEmpty {
            guard UInt64(offset + chunk.count) <= audioLimit else { throw LibraryError("音频超过 100 MiB。") }
            for i in chunk.indices { chunk[i] ^= mask[(offset + i) & 255] }
            try output.write(contentsOf: chunk)
            offset += chunk.count
        }
        guard offset >= 12 else { throw LibraryError("NCM 音频不完整。") }
        try output.synchronize()
    }

    private static func fieldLength(_ input: FileHandle) throws -> Int {
        let bytes = [UInt8](try readExact(input, 4))
        let value = Int(bytes[0]) | Int(bytes[1]) << 8 | Int(bytes[2]) << 16 | Int(bytes[3]) << 24
        guard value <= 16 * 1024 * 1024 else { throw LibraryError("NCM 头部过大。") }
        return value
    }
}
