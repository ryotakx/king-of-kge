import Foundation

public enum PeerAssetKind: String, CaseIterable, Sendable {
    case audio, lyrics, accompaniment, romaji

    public static let trackAssets: [Self] = [.audio, .lyrics, .accompaniment]

    public static func syncAssets(includeRomaji: Bool) -> [Self] {
        includeRomaji ? [.audio, .lyrics, .accompaniment, .romaji] : trackAssets
    }

    public var limit: UInt64 {
        switch self {
        case .audio: 100 * 1024 * 1024
        case .lyrics: 2 * 1024 * 1024
        case .accompaniment: 300 * 1024 * 1024
        case .romaji: UInt64(RomajiStore.maxBytes)
        }
    }

    public var title: String {
        switch self {
        case .audio: LBG("peersync.kind.audio")
        case .lyrics: LBG("peersync.kind.lyrics")
        case .accompaniment: LBG("peersync.kind.accompaniment")
        case .romaji: LBG("peersync.kind.romaji")
        }
    }
}

public struct PeerTransferProgress: Equatable, Sendable {
    public let sending: Bool
    public let songTitle: String
    public let kindTitle: String
    public let songIndex: Int
    public let songTotal: Int
    public let byteDone: UInt64
    public let byteTotal: UInt64

    public init(sending: Bool, songTitle: String, kindTitle: String, songIndex: Int, songTotal: Int, byteDone: UInt64, byteTotal: UInt64) {
        self.sending = sending
        self.songTitle = songTitle
        self.kindTitle = kindTitle
        self.songIndex = songIndex
        self.songTotal = songTotal
        self.byteDone = byteDone
        self.byteTotal = byteTotal
    }
}

public struct PeerAsset: Codable, Equatable, Sendable {
    public let sha: String
    public let bytes: UInt64
    public var offset: Int64?
    public var format: String?
    public var source: String?

    public init(sha: String, bytes: UInt64, offset: Int64? = nil, format: String? = nil, source: String? = nil) {
        self.sha = sha
        self.bytes = bytes
        self.offset = offset
        self.format = format
        self.source = source
    }

    public func validate(_ kind: PeerAssetKind) -> Bool {
        validSHA256(sha) && (1...kind.limit).contains(bytes) &&
            (kind != .lyrics || (-30_000...30_000).contains(offset ?? 0))
    }
}

public func validSHA256(_ value: String) -> Bool {
    value.utf8.count == 64 && value.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
}

public struct PeerTrack: Codable, Equatable, Sendable {
    public let key: String
    public let title: String
    public let artist: String
    public let format: String
    public let frameHash: String?
    public let rate: UInt32
    public let channels: UInt32
    public let frames: UInt64
    public let audio: PeerAsset
    public let lyrics: PeerAsset?
    public let accompaniment: PeerAsset?
    public let romaji: PeerAsset?

    public init(
        key: String,
        title: String,
        artist: String,
        format: String,
        frameHash: String?,
        rate: UInt32,
        channels: UInt32,
        frames: UInt64,
        audio: PeerAsset,
        lyrics: PeerAsset?,
        accompaniment: PeerAsset?,
        romaji: PeerAsset? = nil
    ) {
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

    public var valid: Bool {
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

    public func asset(_ kind: PeerAssetKind) -> PeerAsset? {
        switch kind {
        case .audio: audio
        case .lyrics: lyrics
        case .accompaniment: accompaniment
        case .romaji: romaji
        }
    }
}

public struct PeerSyncEntry: Sendable {
    public let track: PeerTrack
    public let audioFile: URL
    public let lyricsSongID: String?
    public let lyricsOffset: Int64
    public let accompanimentFile: URL?
    public let romajiFile: URL?

    public init(
        track: PeerTrack,
        audioFile: URL,
        lyricsSongID: String?,
        lyricsOffset: Int64,
        accompanimentFile: URL?,
        romajiFile: URL?
    ) {
        self.track = track
        self.audioFile = audioFile
        self.lyricsSongID = lyricsSongID
        self.lyricsOffset = lyricsOffset
        self.accompanimentFile = accompanimentFile
        self.romajiFile = romajiFile
    }

    public func asset(_ kind: PeerAssetKind) -> PeerAsset? {
        track.asset(kind)
    }
}

public struct PeerDifference: Identifiable, Sendable {
    public let track: PeerTrack
    public let received: [PeerAssetKind]
    public let localTrack: PeerTrack?
    public let sent: [PeerAssetKind]
    public let warnings: [String]

    public init(track: PeerTrack, received: [PeerAssetKind], localTrack: PeerTrack?, sent: [PeerAssetKind], warnings: [String]) {
        self.track = track
        self.received = received
        self.localTrack = localTrack
        self.sent = sent
        self.warnings = warnings
    }

    public var id: String { track.key }
    public var bytes: UInt64 { received.reduce(0) { $0 + (track.asset($1)?.bytes ?? 0) } }
    public var sendBytes: UInt64 { sent.reduce(0) { $0 + (localTrack?.asset($1)?.bytes ?? 0) } }
    public var transferable: Bool { !received.isEmpty || !sent.isEmpty }
}

public struct PeerPreview: Sendable {
    public let localCount: Int
    public let remoteCount: Int
    public let differences: [PeerDifference]

    public init(localCount: Int, remoteCount: Int, differences: [PeerDifference]) {
        self.localCount = localCount
        self.remoteCount = remoteCount
        self.differences = differences
    }
}

public enum PeerDirection: Sendable {
    case send, receive
}

public enum PeerContent: Sendable {
    case file(URL)
    case text(Data)
}

public struct PeerTransferResult: Sendable {
    public var completed: Int
    public var sent: Int
    public var skippedTracks: Int
    public var warnings: [String]

    public init(completed: Int = 0, sent: Int = 0, skippedTracks: Int = 0, warnings: [String] = []) {
        self.completed = completed
        self.sent = sent
        self.skippedTracks = skippedTracks
        self.warnings = warnings
    }
}

public struct PeerPushReceipt: Sendable {
    public let received: Int
    public let skipped: Int
    public let warnings: [String]

    public init(received: Int, skipped: Int, warnings: [String]) {
        self.received = received
        self.skipped = skipped
        self.warnings = warnings
    }
}

public extension Data {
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

public enum PeerFraming {
    public static func frame(_ payload: Data, type: UInt8? = nil) -> Data {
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

    public static func length(_ bytes: some Sequence<UInt8>) -> Int {
        bytes.reduce(0) { ($0 << 8) | Int($1) }
    }
}
