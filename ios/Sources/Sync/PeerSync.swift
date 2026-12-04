import Foundation

enum PeerAssetKind: String, CaseIterable, Sendable {
    case audio, lyrics, accompaniment, romaji

    var limit: UInt64 {
        switch self {
        case .audio: 100 * 1024 * 1024
        case .lyrics: 2 * 1024 * 1024
        case .accompaniment: 300 * 1024 * 1024
        case .romaji: UInt64(RomajiStore.maxBytes)
        }
    }
}

struct PeerAsset: Codable, Equatable, Sendable {
    let sha: String
    let bytes: UInt64
    var offset: Int64?
    var format: String?
    var source: String?

    func validate(_ kind: PeerAssetKind) -> Bool {
        validSHA256(sha) && (1...kind.limit).contains(bytes) &&
            (kind != .lyrics || (-30_000...30_000).contains(offset ?? 0))
    }
}

func validSHA256(_ value: String) -> Bool {
    value.utf8.count == 64 && value.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
}

struct PeerTrack: Codable, Equatable, Sendable {
    let key: String
    let title: String
    let artist: String
    let format: String
    let frameHash: String?
    let rate: UInt32
    let channels: UInt32
    let frames: UInt64
    let audio: PeerAsset
    let lyrics: PeerAsset?
    let accompaniment: PeerAsset?
    let romaji: PeerAsset?

    init(key: String, title: String, artist: String, format: String, frameHash: String?,
         rate: UInt32, channels: UInt32, frames: UInt64,
         audio: PeerAsset, lyrics: PeerAsset?, accompaniment: PeerAsset?, romaji: PeerAsset? = nil) {
        self.key = key
        self.title = title
        self.artist = artist
        self.format = format
        self.frameHash = frameHash
        self.rate = rate
        self.channels = channels
        self.frames = frames
        self.audio = audio
        self.lyrics = lyrics
        self.accompaniment = accompaniment
        self.romaji = romaji
    }

    var valid: Bool {
        let validKey = if let frameHash {
            format == "flac" && validSHA256(frameHash) && key == "flac:" + frameHash
        } else {
            format != "flac" && key == audio.sha
        }
        return validKey && ["flac", "wav", "mp3", "m4a", "aac"].contains(format) &&
            title.utf8.count <= 1024 && artist.utf8.count <= 1024 &&
            rate > 0 && channels > 0 && frames > 0 &&
            audio.validate(.audio) && lyrics?.validate(.lyrics) != false &&
            accompaniment?.validate(.accompaniment) != false &&
            romaji?.validate(.romaji) != false
    }

    func asset(_ kind: PeerAssetKind) -> PeerAsset? {
        switch kind {
        case .audio: audio
        case .lyrics: lyrics
        case .accompaniment: accompaniment
        case .romaji: romaji
        }
    }
}

struct PeerSyncEntry: Sendable {
    let track: PeerTrack
    let audioFile: URL
    let lyricsSongID: String?
    let lyricsOffset: Int64
    let accompanimentFile: URL?
    let romajiFile: URL?

    func asset(_ kind: PeerAssetKind) -> PeerAsset? {
        track.asset(kind)
    }
}

extension Data {
    init?(pairingBase64 text: String) {
        var standard = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        standard.append(String(repeating: "=", count: (4 - standard.count % 4) % 4))
        self.init(base64Encoded: standard)
    }

    var pairingBase64: String {
        base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

enum PeerFraming {
    static func frame(_ payload: Data, type: UInt8? = nil) -> Data {
        let size = UInt32(payload.count)
        var frame = type.map { Data([$0]) } ?? Data()
        frame.append(contentsOf: [
            UInt8(truncatingIfNeeded: size >> 24),
            UInt8(truncatingIfNeeded: size >> 16),
            UInt8(truncatingIfNeeded: size >> 8),
            UInt8(truncatingIfNeeded: size)
        ])
        frame.append(payload)
        return frame
    }

    static func length(_ bytes: some Sequence<UInt8>) -> Int {
        bytes.reduce(0) { ($0 << 8) | Int($1) }
    }
}
