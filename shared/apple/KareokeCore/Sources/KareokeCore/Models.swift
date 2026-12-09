import Foundation
import SQLite3

public struct LibraryError: LocalizedError {
    public let message: String
    public let isLyricsConflict: Bool

    public init(_ message: String, isLyricsConflict: Bool = false) {
        self.message = message
        self.isLyricsConflict = isLyricsConflict
    }

    public var errorDescription: String? { message }
}

public struct Practice: Codable, Equatable, Sendable {
    public var position: UInt64
    public var pitch: Double
    public var speed: Double
    public var mix: Double
    public var vocalSolo: Bool
    public var enabled: Bool
    public var a: UInt64
    public var b: UInt64
    public var lead: Double
    public var gap: Double
    public var rounds: Int

    public init(
        position: UInt64 = 0,
        pitch: Double = 0.0,
        speed: Double = 1.0,
        mix: Double = 0.0,
        vocalSolo: Bool = false,
        enabled: Bool = false,
        a: UInt64 = 0,
        b: UInt64 = 0,
        lead: Double = 1.0,
        gap: Double = 0.0,
        rounds: Int = 0
    ) {
        self.position = position
        self.pitch = pitch
        self.speed = speed
        self.mix = mix
        self.vocalSolo = vocalSolo
        self.enabled = enabled
        self.a = a
        self.b = b
        self.lead = lead
        self.gap = gap
        self.rounds = rounds
    }

    private enum CodingKeys: String, CodingKey {
        case position, pitch, speed, mix, vocalSolo, enabled, a, b, lead, gap, rounds
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        position = try c.decodeIfPresent(UInt64.self, forKey: .position) ?? 0
        pitch = try c.decodeIfPresent(Double.self, forKey: .pitch) ?? 0.0
        speed = try c.decodeIfPresent(Double.self, forKey: .speed) ?? 1.0
        mix = try c.decodeIfPresent(Double.self, forKey: .mix) ?? 0.0
        vocalSolo = try c.decodeIfPresent(Bool.self, forKey: .vocalSolo) ?? false
        enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? false
        a = try c.decodeIfPresent(UInt64.self, forKey: .a) ?? 0
        b = try c.decodeIfPresent(UInt64.self, forKey: .b) ?? 0
        lead = try c.decodeIfPresent(Double.self, forKey: .lead) ?? 1.0
        gap = try c.decodeIfPresent(Double.self, forKey: .gap) ?? 0.0
        rounds = try c.decodeIfPresent(Int.self, forKey: .rounds) ?? 0
    }

    public func start(rate: UInt32) -> UInt64 {
        let leadFrames = UInt64((lead * Double(rate)).rounded())
        return a > leadFrames ? a - leadFrames : 0
    }
}

public struct Song: Codable, Identifiable, Equatable, Sendable {
    public let id: String
    public let frameHash: String?
    public let ext: String
    public let frames: UInt64
    public let rate: UInt32
    public let channels: UInt32
    public let bytes: UInt64
    public let imported: Date
    public var title: String
    public var artist: String
    public var lyrics: Lyrics?
    public var accompaniment: String?
    public var accompanimentSource: String?
    public var practice: Practice

    public init(
        id: String,
        frameHash: String?,
        ext: String,
        frames: UInt64,
        rate: UInt32,
        channels: UInt32,
        bytes: UInt64,
        imported: Date,
        title: String,
        artist: String,
        lyrics: Lyrics? = nil,
        accompaniment: String? = nil,
        accompanimentSource: String? = nil,
        practice: Practice = Practice()
    ) {
        self.id = id
        self.frameHash = frameHash
        self.ext = ext
        self.frames = frames
        self.rate = rate
        self.channels = channels
        self.bytes = bytes
        self.imported = imported
        self.title = title
        self.artist = artist
        self.lyrics = lyrics
        self.accompaniment = accompaniment
        self.accompanimentSource = accompanimentSource
        self.practice = practice
    }

    public var duration: Double { Double(frames) / Double(max(1, rate)) }
    public var sourceKey: String { frameHash.map { "flac:" + $0 } ?? id }
}

public struct PlayableSong: Sendable {
    public let song: Song
    public let audio: URL
    public let accompaniment: URL?

    public init(song: Song, audio: URL, accompaniment: URL?) {
        self.song = song
        self.audio = audio
        self.accompaniment = accompaniment
    }
}

public struct ImportResult: Sendable {
    public var added: Int
    public var reused: Int
    public var details: [String]
    public var importedSongIDs: [String]

    public init(added: Int = 0, reused: Int = 0, details: [String] = [], importedSongIDs: [String] = []) {
        self.added = added
        self.reused = reused
        self.details = details
        self.importedSongIDs = importedSongIDs
    }
}

public struct LibraryStorage: Sendable {
    public var trackCount: Int
    public var original: Int64
    public var accompaniment: Int64
    public var cache: Int64

    public init(trackCount: Int = 0, original: Int64 = 0, accompaniment: Int64 = 0, cache: Int64 = 0) {
        self.trackCount = trackCount
        self.original = original
        self.accompaniment = accompaniment
        self.cache = cache
    }

    public var total: Int64 { original + accompaniment + cache }
}

public struct BrowserUploadedPart: Sendable {
    public let filename: String
    public let fileURL: URL

    public init(filename: String, fileURL: URL) {
        self.filename = filename
        self.fileURL = fileURL
    }
}

public struct BrowserImportSummary: Sendable {
    public var added: Int
    public var reused: Int
    public var failed: Int
    public var conflicts: Int
    public var detail: String
    public var importedSongIDs: [String]

    public init(
        added: Int = 0,
        reused: Int = 0,
        failed: Int = 0,
        conflicts: Int = 0,
        detail: String = "",
        importedSongIDs: [String] = []
    ) {
        self.added = added
        self.reused = reused
        self.failed = failed
        self.conflicts = conflicts
        self.detail = detail
        self.importedSongIDs = importedSongIDs
    }

    public var jsonData: Data {
        jsonData(english: false)
    }

    public func jsonData(english: Bool) -> Data {
        let obj: [String: Any] = [
            "added": added,
            "reused": reused,
            "failed": failed,
            "conflicts": conflicts,
            "message": message(english: english)
        ]
        return (try? JSONSerialization.data(withJSONObject: obj)) ?? Data("{}".utf8)
    }

    public func message(english: Bool) -> String {
        if english {
            return "Added \(added), existing \(reused), failed \(failed), lyric conflicts \(conflicts).\n\(detail)"
        }
        return "新增 \(added) 首，已存在 \(reused) 首，失败 \(failed) 首，歌词冲突 \(conflicts) 首。\n\(detail)"
    }
}

public struct LibraryModelEntry: Encodable, Sendable {
    public let sha256: String
    public let audio_sha256: String
    public let name: String
    public let model: String

    public init(sha256: String, audio_sha256: String, name: String, model: String) {
        self.sha256 = sha256
        self.audio_sha256 = audio_sha256
        self.name = name
        self.model = model
    }
}

public final class SongDatabase {
    private let connection: OpaquePointer
    private let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    public init(_ file: URL) throws {
        var db: OpaquePointer?
        let status = sqlite3_open_v2(file.path, &db, SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE, nil)
        guard status == SQLITE_OK, let db else {
            sqlite3_close(db)
            throw LibraryError(LBG("err.db.open"))
        }
        let schema = """
            PRAGMA journal_mode=WAL;
            PRAGMA synchronous=NORMAL;
            PRAGMA busy_timeout=5000;
            CREATE TABLE IF NOT EXISTS songs (id TEXT PRIMARY KEY, payload BLOB NOT NULL);
            """
        guard sqlite3_exec(db, schema, nil, nil, nil) == SQLITE_OK else {
            sqlite3_close(db)
            throw LibraryError(LBG("err.db.init"))
        }
        connection = db
    }

    deinit { sqlite3_close(connection) }

    private func statement<T>(_ sql: String, _ run: (OpaquePointer) throws -> T) throws -> T {
        var query: OpaquePointer?
        guard sqlite3_prepare_v2(connection, sql, -1, &query, nil) == SQLITE_OK, let query else {
            throw LibraryError(LBG("err.db.access"))
        }
        defer { sqlite3_finalize(query) }
        return try run(query)
    }

    public func read() throws -> [Song] {
        try statement("SELECT payload FROM songs") { query in
            var songs: [Song] = []
            let decoder = JSONDecoder()
            var result = sqlite3_step(query)
            while result == SQLITE_ROW {
                if let data = sqlite3_column_blob(query, 0) {
                    let count = Int(sqlite3_column_bytes(query, 0))
                    if count > 0 {
                        let bytes = Data(bytes: data, count: count)
                        if let decoded = try? decoder.decode(Song.self, from: bytes) {
                            songs.append(decoded)
                        }
                    }
                }
                result = sqlite3_step(query)
            }
            guard result == SQLITE_DONE else { throw LibraryError(LBG("err.db.read")) }
            return songs
        }
    }

    public func save(_ song: Song) throws {
        let payload = try JSONEncoder().encode(song)
        try statement("INSERT INTO songs VALUES (?, ?) ON CONFLICT(id) DO UPDATE SET payload=excluded.payload") { query in
            let result = payload.withUnsafeBytes { sqlite3_bind_blob(query, 2, $0.baseAddress, Int32($0.count), transient) }
            guard result == SQLITE_OK, sqlite3_bind_text(query, 1, song.id, -1, transient) == SQLITE_OK,
                  sqlite3_step(query) == SQLITE_DONE else { throw LibraryError(LBG("err.db.write")) }
        }
    }

    public func remove(_ song: Song) throws {
        try statement("DELETE FROM songs WHERE id = ?") { query in
            guard sqlite3_bind_text(query, 1, song.id, -1, transient) == SQLITE_OK,
                  sqlite3_step(query) == SQLITE_DONE else { throw LibraryError(LBG("err.db.delete")) }
        }
    }
}
