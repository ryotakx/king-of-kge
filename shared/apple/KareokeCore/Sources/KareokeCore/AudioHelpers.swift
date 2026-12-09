import AVFoundation
import Foundation

public func audioExtension(_ url: URL) throws -> String {
    let file = try FileHandle(forReadingFrom: url)
    defer { try? file.close() }
    let header = [UInt8](try readExact(file, 12))
    if header.prefix(4).elementsEqual("fLaC".utf8) { return "flac" }
    if header.prefix(4).elementsEqual("RIFF".utf8), header[8..<12].elementsEqual("WAVE".utf8) { return "wav" }
    if header[4..<8].elementsEqual("ftyp".utf8) { return "m4a" }
    if header.prefix(3).elementsEqual("ID3".utf8) { return "mp3" }
    if header[0] == 0xff && header[1] & 0xf6 == 0xf0 { return "aac" }
    if header[0] == 0xff && header[1] & 0xe0 == 0xe0 { return "mp3" }
    throw LibraryError(LBG("err.audio.unsupported_format"))
}

public func decodeCompressed(_ source: URL, into destination: URL) throws {
    let input = try AVAudioFile(forReading: source, commonFormat: .pcmFormatInt16, interleaved: true)
    let format = input.processingFormat
    let identifier = input.fileFormat.streamDescription.pointee.mFormatID
    guard [kAudioFormatMPEG4AAC, kAudioFormatMPEGLayer3].contains(identifier),
          (22_050...192_000).contains(format.sampleRate), (1...2).contains(format.channelCount),
          let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 16_384) else {
        throw LibraryError(LBG("err.audio.decode_specs"))
    }
    let settings: [String: Any] = [
        AVFormatIDKey: kAudioFormatLinearPCM,
        AVSampleRateKey: format.sampleRate,
        AVNumberOfChannelsKey: format.channelCount,
        AVLinearPCMBitDepthKey: 16,
        AVLinearPCMIsFloatKey: false,
        AVLinearPCMIsBigEndianKey: false
    ]
    let output = try AVAudioFile(forWriting: destination, settings: settings,
                                 commonFormat: .pcmFormatInt16, interleaved: true)
    var decoded: Int64 = 0
    while true {
        buffer.frameLength = 0
        do {
            try input.read(into: buffer, frameCount: buffer.frameCapacity)
        } catch let error as NSError where decoded > 0 && error.domain == NSOSStatusErrorDomain && error.code == Int(kAudioFileEndOfFileError) {
            break
        }
        if buffer.frameLength == 0 { break }
        decoded += Int64(buffer.frameLength)
        guard decoded * Int64(format.channelCount) * 2 <= 1024 * 1024 * 1024 else {
            throw LibraryError(LBG("err.audio.decode_limit"))
        }
        try output.write(from: buffer)
    }
    guard decoded > 0 else { throw LibraryError(LBG("err.audio.decode_empty")) }
}

public func isKimAccompaniment(_ url: URL) throws -> Bool {
    let file = try FileHandle(forReadingFrom: url)
    defer { try? file.close() }
    try file.seek(toOffset: 4)
    while true {
        let header = [UInt8](try readExact(file, 4))
        let bytes = Int(header[1]) << 16 | Int(header[2]) << 8 | Int(header[3])
        if header[0] & 0x7f == 4 {
            let comments = try readExact(file, bytes)
            if comments.range(of: Data("KAREOKE_MODEL=mel-band-roformer-kim".utf8)) != nil { return true }
        } else {
            try file.seek(toOffset: file.offset() + UInt64(bytes))
        }
        if header[0] & 0x80 != 0 { return false }
    }
}

public func cleanTag(_ value: String) -> String {
    let cleaned = value.precomposedStringWithCanonicalMapping.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    return ["<unknown>", "unknown", "unknown artist", "未知歌手"].contains(cleaned.lowercased()) ? "" : cleaned
}

public func cleanArtist(_ value: String) -> String {
    cleanTag(value).split(whereSeparator: { ",，、;；/".contains($0) })
        .map { cleanTag(String($0)) }.filter { !$0.isEmpty }.joined(separator: " / ")
}

public func audioTags(_ source: URL, filename: String) -> (title: String, artist: String) {
    var handle: AudioFileID?
    var metadata: [String: String] = [:]
    if AudioFileOpenURL(source as CFURL, .readPermission, 0, &handle) == noErr, let handle {
        defer { AudioFileClose(handle) }
        var dictionary: Unmanaged<CFDictionary>?
        var size = UInt32(MemoryLayout.size(ofValue: dictionary))
        if AudioFileGetProperty(handle, kAudioFilePropertyInfoDictionary, &size, &dictionary) == noErr,
           let fields = dictionary?.takeRetainedValue() as? [String: Any] {
            for (key, value) in fields {
                if let value = value as? String { metadata[key.lowercased()] = value }
            }
        }
    }
    func split(_ full: String) -> (String, String) {
        let separators = [" - ", " – ", " — "]
        if let range = separators.compactMap({ full.range(of: $0) }).min(by: { $0.lowerBound < $1.lowerBound }),
           range.lowerBound > full.startIndex, range.upperBound < full.endIndex {
            return (String(full[range.upperBound...]), cleanArtist(String(full[..<range.lowerBound])))
        }
        return (full, "")
    }
    let fromName = split(cleanTag(filename))
    let title = cleanTag(metadata["title"] ?? "")
    let artist = cleanArtist(metadata["artist"] ?? metadata["album artist"] ?? "")
    if !title.isEmpty && !artist.isEmpty { return (title, artist) }
    if !title.isEmpty {
        let embedded = split(title)
        return (embedded.0, embedded.1.isEmpty ? fromName.1 : embedded.1)
    }
    return (fromName.0.isEmpty ? LBG("track.untitled") : fromName.0, artist.isEmpty ? fromName.1 : artist)
}
