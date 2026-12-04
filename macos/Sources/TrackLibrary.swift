import AVFoundation
import CryptoKit
import Foundation
import SQLite3

struct Practice: Codable, Equatable, Sendable {
    var position: UInt64 = 0
    var pitch = 0.0
    var speed = 1.0
    var mix = 0.0
    var enabled = false
    var a: UInt64 = 0
    var b: UInt64 = 0
    var lead = 1.0
    var gap = 0.0
    var rounds = 0

    func start(rate: UInt32) -> UInt64 {
        let leadFrames = UInt64((lead * Double(rate)).rounded())
        return a > leadFrames ? a - leadFrames : 0
    }
}

struct Song: Codable, Identifiable, Sendable {
    let id: String
    let frameHash: String?
    let ext: String
    let frames: UInt64
    let rate: UInt32
    let channels: UInt32
    let bytes: UInt64
    let imported: Date
    var title: String
    var artist: String
    var lyrics: Lyrics?
    var accompaniment: String?
    var practice = Practice()

    var duration: Double { Double(frames) / Double(rate) }
    var info: KAudioInfo { KAudioInfo(sampleRate: rate, channels: channels, frames: frames) }
    var sourceKey: String { frameHash.map { "flac:" + $0 } ?? id }
}

struct PlayableSong: Sendable {
    let song: Song
    let audio: URL
    let accompaniment: URL?
}

struct ImportResult: Sendable {
    var added = 0
    var reused = 0
    var details: [String] = []
    var importedSongIDs: [String] = []
}

struct LibraryStorage: Sendable {
    var original: Int64 = 0
    var accompaniment: Int64 = 0
    var cache: Int64 = 0
    var total: Int64 { original + accompaniment + cache }
}

private final class SongDatabase {
    let connection: OpaquePointer
    private let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    init(_ file: URL) throws {
        var db: OpaquePointer?
        let status = sqlite3_open_v2(file.path, &db, SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE, nil)
        guard status == SQLITE_OK, let db else {
            sqlite3_close(db)
            throw LibraryError("无法打开本机曲库。")
        }
        let schema = """
            CREATE TABLE IF NOT EXISTS songs (id TEXT PRIMARY KEY, payload BLOB NOT NULL);
            CREATE TABLE IF NOT EXISTS peer_deleted (source TEXT PRIMARY KEY);
            """
        guard sqlite3_exec(db, schema, nil, nil, nil) == SQLITE_OK else {
            sqlite3_close(db)
            throw LibraryError("无法初始化本机曲库。")
        }
        connection = db
    }

    deinit { sqlite3_close(connection) }

    private func statement<T>(_ sql: String, _ run: (OpaquePointer) throws -> T) throws -> T {
        var query: OpaquePointer?
        guard sqlite3_prepare_v2(connection, sql, -1, &query, nil) == SQLITE_OK, let query else {
            throw LibraryError("无法访问本机曲库。")
        }
        defer { sqlite3_finalize(query) }
        return try run(query)
    }

    func read() throws -> [Song] {
        try statement("SELECT payload FROM songs") { query in
            var songs: [Song] = []
            var result = sqlite3_step(query)
            while result == SQLITE_ROW {
                guard let data = sqlite3_column_blob(query, 0) else { throw LibraryError("曲库记录不完整。") }
                let bytes = Data(bytes: data, count: Int(sqlite3_column_bytes(query, 0)))
                songs.append(try JSONDecoder().decode(Song.self, from: bytes))
                result = sqlite3_step(query)
            }
            guard result == SQLITE_DONE else { throw LibraryError("无法读取本机曲库。") }
            return songs
        }
    }

    func save(_ song: Song) throws {
        let payload = try JSONEncoder().encode(song)
        try statement("INSERT INTO songs VALUES (?, ?) ON CONFLICT(id) DO UPDATE SET payload=excluded.payload") { query in
            let result = payload.withUnsafeBytes { sqlite3_bind_blob(query, 2, $0.baseAddress, Int32($0.count), transient) }
            guard result == SQLITE_OK, sqlite3_bind_text(query, 1, song.id, -1, transient) == SQLITE_OK,
                  sqlite3_step(query) == SQLITE_DONE else { throw LibraryError("曲库写入失败，请检查磁盘空间。") }
        }
    }

    func removedSources() throws -> Set<String> {
        try values("SELECT source FROM peer_deleted")
    }

    private func values(_ sql: String) throws -> Set<String> {
        try statement(sql) { query in
            var keys = Set<String>()
            var result = sqlite3_step(query)
            while result == SQLITE_ROW {
                if let key = sqlite3_column_text(query, 0) { keys.insert(String(cString: key)) }
                result = sqlite3_step(query)
            }
            guard result == SQLITE_DONE else { throw LibraryError("无法读取本机删除记录。") }
            return keys
        }
    }

    func clearRemoval(_ source: String) throws {
        try set("DELETE FROM peer_deleted WHERE source = ?", source)
    }

    func remove(_ song: Song) throws {
        try set("DELETE FROM songs WHERE id = ?", song.id)
    }

    private func transaction(_ work: () throws -> Void) throws {
        guard sqlite3_exec(connection, "BEGIN IMMEDIATE", nil, nil, nil) == SQLITE_OK else {
            throw LibraryError("无法锁定本机曲库。")
        }
        do {
            try work()
            guard sqlite3_exec(connection, "COMMIT", nil, nil, nil) == SQLITE_OK else {
                throw LibraryError("无法保存本机删除记录。")
            }
        } catch {
            sqlite3_exec(connection, "ROLLBACK", nil, nil, nil)
            throw error
        }
    }

    private func set(_ sql: String, _ key: String) throws {
        try statement(sql) { query in
            guard sqlite3_bind_text(query, 1, key, -1, transient) == SQLITE_OK,
                  sqlite3_step(query) == SQLITE_DONE else { throw LibraryError("无法写入本机删除记录。") }
        }
    }
}

actor TrackLibrary {
    private struct AudioIdentity {
        let sha: String
        let frames: String?
        let ext: String
        var key: String { frames.map { "flac:" + $0 } ?? sha }
    }

    private struct FileStamp: Equatable {
        let size: Int
        let modification: Date?
        let identity: String?
    }

    private let database: SongDatabase
    private let assets: URL
    private let staging: URL
    private let cache: URL
    private let romajiDir: URL
    private var songs: [String: Song]
    private var checkedFiles: [URL: (FileStamp, AudioIdentity)] = [:]
    private var cachedHashes: [URL: (FileStamp, String)] = [:]
    private let manager = FileManager.default

    init(root: URL? = nil) throws {
        let manager = FileManager.default
        let support = try root ?? manager.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                              appropriateFor: nil, create: true).appendingPathComponent("Kareoke")
        assets = support.appendingPathComponent("Audio", isDirectory: true)
        staging = support.appendingPathComponent("Staging", isDirectory: true)
        romajiDir = support.appendingPathComponent("Romaji", isDirectory: true)
        cache = if let root { root.appendingPathComponent("Cache", isDirectory: true) } else {
            try manager.url(for: .cachesDirectory, in: .userDomainMask, appropriateFor: nil,
                            create: true).appendingPathComponent("Kareoke", isDirectory: true)
        }
        for directory in [assets, staging, cache, romajiDir] {
            try manager.createDirectory(at: directory, withIntermediateDirectories: true)
        }
        database = try SongDatabase(support.appendingPathComponent("Library.sqlite3"))
        songs = Dictionary(uniqueKeysWithValues: try database.read().map { ($0.id, $0) })
    }

    nonisolated var romajiDirectory: URL { romajiDir }

    func song(_ id: String) -> Song? {
        songs[id]
    }

    func hasAnyRomaji(for song: Song) -> Bool {
        if RomajiStore.exists(for: song.id, in: romajiDir) { return true }
        guard let lyrics = song.lyrics else { return false }
        let bundled = Lyrics.romajiAssets(for: song.id)
        guard !bundled.isEmpty else { return false }
        let lines = RomajiAligner.extractLyricLines(lyrics)
        return lines.contains { bundled.tokens(for: $0.text) != nil || bundled.lineReading(for: $0.text) != nil }
    }

    func storeAutoLyrics(_ text: String, for id: String) throws -> Bool {
        guard var song = songs[id], song.lyrics == nil else { return false }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        song.lyrics = Lyrics.parseText(trimmed)
        try persist(song)
        return true
    }

    func saveAutoRomaji(_ lines: [String: String], source: String, for id: String) throws -> Bool {
        guard songs[id] != nil, !RomajiStore.exists(for: id, in: romajiDir) else { return false }
        try RomajiStore.save(lines: lines, source: source, for: id, in: romajiDir)
        return true
    }

    func list() -> [Song] {
        songs.values.sorted { $0.imported == $1.imported ? $0.id < $1.id : $0.imported > $1.imported }
    }

    func storage() -> LibraryStorage {
        func bytes(_ url: URL) -> Int64 {
            Int64((try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
        }
        var result = LibraryStorage()
        for song in songs.values {
            result.original += Int64(song.bytes)
            if let file = song.accompaniment { result.accompaniment += bytes(assets.appendingPathComponent(file)) }
            if song.ext != "wav" && song.ext != "flac" { result.cache += bytes(cache.appendingPathComponent(song.id + ".wav")) }
        }
        return result
    }

    func publishGenerated(_ source: URL, for id: String) throws {
        guard let song = songs[id], song.accompaniment == nil else { return }
        try importAccompaniment(source, song: id)
    }

    func scan(_ folder: LinkedFolder) throws -> (LinkedFolder, ImportCheck) {
        var folder = folder
        let url = try folder.resolve()
        let result = try withFileAccess(url) {
            let (candidates, unavailable) = try ImportCandidate.scan(url)
            return check(candidates, unavailable: unavailable)
        }
        return (folder, result)
    }

    func check(_ candidates: [ImportCandidate], unavailable: [String] = []) -> ImportCheck {
        var result = ImportCheck(unavailable: unavailable)
        var groups: [String: [(ImportCandidate, AudioIdentity)]] = [:]
        var order: [String] = []
        for candidate in candidates {
            do {
                let identity = try withFileAccess(candidate.audio) { try previewIdentity(candidate.audio) }
                if groups[identity.key] == nil { order.append(identity.key) }
                groups[identity.key, default: []].append((candidate, identity))
            } catch {
                result.unavailable.append(candidate.audio.lastPathComponent + " — " + error.localizedDescription)
            }
        }
        let byFrames = Dictionary(songs.values.compactMap { song in song.frameHash.map { ($0, song) } },
                                  uniquingKeysWith: { first, _ in first })
        for key in order {
            guard let matches = groups[key], let (first, identity) = matches.first else { continue }
            result.duplicates += matches.count - 1
            let existing = songs[identity.sha] ?? identity.frames.flatMap { byFrames[$0] }
            let lyrics = Set(matches.compactMap { $0.0.lyrics })
            let backing = Set(matches.compactMap { $0.0.accompaniment })
            let lyric = existing?.lyrics == nil ? uniqueSidecar(lyrics, limit: 2 * 1024 * 1024) : nil
            let accompaniment = existing?.accompaniment == nil ? uniqueSidecar(backing, limit: 300 * 1024 * 1024) : nil
            if existing != nil && lyric == nil && accompaniment == nil {
                result.inLibrary += 1
                continue
            }
            result.items.append(ImportItem(candidate: ImportCandidate(audio: first.audio, lyrics: lyric,
                accompaniment: accompaniment, ambiguous: matches.contains { $0.0.ambiguous } ||
                    (lyrics.count > 1 && lyric == nil && existing?.lyrics == nil) ||
                    (backing.count > 1 && accompaniment == nil && existing?.accompaniment == nil)),
                supplementsExisting: existing != nil))
        }
        return result
    }

    private func uniqueSidecar(_ urls: Set<URL>, limit: Int) -> URL? {
        guard urls.count > 1 else { return urls.first }
        let candidates = urls.sorted { $0.path < $1.path }
        var fingerprints: Set<String> = []
        for url in candidates {
            let hash = try? withFileAccess(url) {
                guard try fileStamp(url).size <= limit else { throw LibraryError("配套文件过大。") }
                return try sha256(url)
            }
            guard let hash else { return nil }
            fingerprints.insert(hash)
            if fingerprints.count > 1 { return nil }
        }
        return candidates.first
    }

    func add(_ candidates: [ImportCandidate], from linked: LinkedFolder? = nil) throws -> ImportResult {
        let work = {
            var result = ImportResult()
            for candidate in candidates {
                do {
                    let existing = try self.importOriginal(candidate.audio)
                    if existing.reused { result.reused += 1 } else { result.added += 1 }
                    let song = existing.song
                    var touched = !existing.reused || song.lyrics == nil
                    if let url = candidate.lyrics {
                        do {
                            try self.importLyrics(url, song: song.id, replace: false)
                            touched = true
                        }
                        catch { result.details.append("\(url.lastPathComponent) — \(error.localizedDescription)") }
                    }
                    if touched { result.importedSongIDs.append(song.id) }
                    if let url = candidate.accompaniment, song.accompaniment == nil {
                        do { try self.importAccompaniment(url, song: song.id) }
                        catch { result.details.append("\(url.lastPathComponent) — \(error.localizedDescription)") }
                    }
                } catch {
                    result.details.append("\(candidate.audio.lastPathComponent) — \(error.localizedDescription)")
                }
            }
            return result
        }
        guard var linked else { return work() }
        let folderURL = try linked.resolve()
        return withFileAccess(folderURL, work)
    }

    func prepare(_ id: String) throws -> PlayableSong {
        guard let song = songs[id] else { throw LibraryError("曲目已移除。") }
        let original = originalURL(song)
        let audio = try prepareAudio(original, ext: song.ext, identity: song.id)
        return PlayableSong(song: song, audio: audio,
                            accompaniment: song.accompaniment.map { assets.appendingPathComponent($0) })
    }

    func savePractice(_ id: String, _ practice: Practice) throws {
        guard var song = songs[id], song.practice != practice else { return }
        song.practice = practice
        try persist(song)
    }

    func rename(_ id: String, title: String, artist: String) throws {
        guard var song = songs[id] else { throw LibraryError("曲目已移除。") }
        let title = cleanTag(title)
        guard !title.isEmpty else { throw LibraryError("请输入歌名。") }
        song.title = title
        song.artist = cleanArtist(artist)
        try persist(song)
    }

    func remove(_ id: String) throws {
        guard let song = songs[id] else { return }
        try database.remove(song)
        songs[id] = nil
        try? manager.removeItem(at: originalURL(song))
        try? manager.removeItem(at: cache.appendingPathComponent(id + ".wav"))
        if let accompaniment = song.accompaniment {
            try? manager.removeItem(at: assets.appendingPathComponent(accompaniment))
        }
        RomajiStore.delete(for: id, in: romajiDir)
    }

    func importLyrics(_ source: URL, song id: String, replace: Bool) throws {
        guard var song = songs[id] else { throw LibraryError("曲目已移除。") }
        let incoming = try withFileAccess(source) { try Lyrics.read(source) }
        if let existing = song.lyrics, !replace {
            guard existing.raw == incoming.raw || existing.normalized == incoming.normalized else {
                throw LibraryError("与已有歌词不同，已保留曲库版本。")
            }
            return
        }
        song.lyrics = incoming
        try persist(song)
        if replace {
            RomajiStore.delete(for: id, in: romajiDir)
        }
    }

    func changeLyricsOffset(_ id: String, by offset: Int64) throws {
        guard var song = songs[id], var lyrics = song.lyrics else { return }
        lyrics.offset = min(30_000, max(-30_000, lyrics.offset + offset))
        song.lyrics = lyrics
        try persist(song)
    }

    func importAccompaniment(_ source: URL, song id: String) throws {
        guard var song = songs[id] else { throw LibraryError("曲目已移除。") }
        let temp = staging.appendingPathComponent(UUID().uuidString)
        defer { try? manager.removeItem(at: temp) }
        try withFileAccess(source) { try stage(source, at: temp, limit: 300 * 1024 * 1024) }
        guard kAudioValidateCompanion(temp.path, song.info) else {
            throw LibraryError("伴奏必须是有效的 FLAC，且采样率、声道与总帧数须匹配原曲。")
        }
        let previous = song.accompaniment
        let name = id + "." + UUID().uuidString + ".instrumental.flac"
        song.accompaniment = name
        let destination = assets.appendingPathComponent(name)
        try manager.moveItem(at: temp, to: destination)
        do { try persist(song) }
        catch {
            try? manager.removeItem(at: destination)
            throw error
        }
        if let previous { try? manager.removeItem(at: assets.appendingPathComponent(previous)) }
    }

    func peerPreview(_ remote: [PeerTrack], remoteDeleted: Set<String>, direction: PeerDirection,
                     includeRomaji: Bool = true) -> PeerPreview {
        let wanted = direction == .receive ? Set(remote.map(\.key)) : nil
        let local = list().filter { wanted?.contains($0.sourceKey) ?? true }.compactMap { try? peerDescriptor($0) }
        let localByKey = Dictionary(uniqueKeysWithValues: local.map { ($0.key, $0) })
        let remoteByKey = Dictionary(uniqueKeysWithValues: remote.map { ($0.key, $0) })
        let order = direction == .send ? local : remote
        let kinds = PeerAssetKind.syncAssets(includeRomaji: includeRomaji)
        let differences = order.compactMap { track -> PeerDifference? in
            let onMac = localByKey[track.key]
            let onPhone = remoteByKey[track.key]
            var received: [PeerAssetKind] = []
            var sent: [PeerAssetKind] = []
            let warnings: [String] = []
            for kind in kinds {
                let macAsset = onMac?.asset(kind)
                let phoneAsset = onPhone?.asset(kind)
                if macAsset != nil && phoneAsset != nil { continue }
                if macAsset == nil, phoneAsset != nil, direction != .send {
                    received.append(kind)
                } else if macAsset != nil, phoneAsset == nil, direction != .receive {
                    sent.append(kind)
                }
            }
            let entry = PeerDifference(track: track, received: received, localTrack: onMac, sent: sent, warnings: warnings)
            return entry.transferable || !warnings.isEmpty ? entry : nil
        }
        return PeerPreview(localCount: local.count, remoteCount: remote.count, differences: differences)
    }

    func peerContent(_ descriptor: PeerTrack, kind: PeerAssetKind) throws -> PeerContent {
        guard let song = matchingPeer(descriptor) else { throw LibraryError("曲目已移除。") }
        guard let asset = descriptor.asset(kind), try peerDescriptor(song).asset(kind) == asset else {
            throw LibraryError("Mac 文件已变化，请刷新预览。")
        }
        switch kind {
        case .audio:
            let current = try peerDescriptor(song)
            guard current.title == descriptor.title, current.artist == descriptor.artist else {
                throw LibraryError("Mac 曲目信息已变化，请刷新预览。")
            }
            return .file(originalURL(song))
        case .lyrics:
            guard let lyrics = song.lyrics else { throw LibraryError("找不到要发送的歌词。") }
            return .text(Data(lyrics.raw.utf8))
        case .accompaniment:
            guard let name = song.accompaniment else { throw LibraryError("找不到要发送的伴奏。") }
            return .file(assets.appendingPathComponent(name))
        case .romaji:
            let url = try RomajiStore.fileURL(for: song.id, in: romajiDir)
            guard manager.fileExists(atPath: url.path) else { throw LibraryError("找不到要发送的罗马音。") }
            return .file(url)
        }
    }

    private func peerDescriptor(_ song: Song) throws -> PeerTrack {
        let original = originalURL(song)
        let audio = PeerAsset(sha: song.id, bytes: UInt64(try fileStamp(original).size))
        var lyrics: PeerAsset?
        if let text = song.lyrics {
            let bytes = Data(text.raw.utf8)
            let digest = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
            let descriptor = PeerAsset(sha: digest, bytes: UInt64(bytes.count), offset: text.offset,
                                       format: text.lines().contains { $0.time != nil } ? "lrc" : "text")
            if descriptor.validate(.lyrics) { lyrics = descriptor }
        }
        var backing: PeerAsset?
        if let name = song.accompaniment {
            let url = assets.appendingPathComponent(name)
            if let stamp = try? fileStamp(url), let digest = try? peerHash(url) {
                backing = PeerAsset(sha: digest, bytes: UInt64(stamp.size),
                                    source: (try? isKimAccompaniment(url)) == true ? "kim" : "unknown")
            }
        }
        var romajiAsset: PeerAsset?
        if RomajiStore.exists(for: song.id, in: romajiDir),
           let rURL = try? RomajiStore.fileURL(for: song.id, in: romajiDir),
           let stamp = try? fileStamp(rURL), let digest = try? peerHash(rURL) {
            let descriptor = PeerAsset(sha: digest, bytes: UInt64(stamp.size))
            if descriptor.validate(.romaji) { romajiAsset = descriptor }
        }
        let track = PeerTrack(key: song.sourceKey, title: String(song.title.unicodeScalars.prefix(256)),
                              artist: String(song.artist.unicodeScalars.prefix(256)), format: song.ext,
                              frameHash: song.frameHash, rate: song.rate, channels: song.channels, frames: song.frames,
                              audio: audio, lyrics: lyrics, accompaniment: backing, romaji: romajiAsset)
        guard track.valid else { throw LibraryError("曲目不符合目前的同步资产要求。") }
        return track
    }

    func peerStage(_ device: String, track: PeerTrack, asset: PeerAsset, kind: PeerAssetKind) throws -> URL {
        guard UUID(uuidString: device) != nil, track.valid, asset.validate(kind) else {
            throw LibraryError("同步资产身份无效。")
        }
        let root = staging.appendingPathComponent("Peer", isDirectory: true)
        try manager.createDirectory(at: root, withIntermediateDirectories: true)
        let expiry = Date().addingTimeInterval(-24 * 60 * 60)
        let files = try manager.contentsOfDirectory(at: root, includingPropertiesForKeys: [.contentModificationDateKey])
        for file in files where ((try? file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantFuture) < expiry {
            try? manager.removeItem(at: file)
        }
        let identity = Data("\(device)/\(track.key)/\(kind.rawValue)/\(asset.sha)".utf8)
        let name = SHA256.hash(data: identity).map { String(format: "%02x", $0) }.joined()
        let destination = root.appendingPathComponent(name + ".part")
        let partialBytes = UInt64(max(0, (try? fileStamp(destination).size) ?? 0))
        let available = try root.resourceValues(forKeys: [.volumeAvailableCapacityKey]).volumeAvailableCapacity
        if let available, available >= 0, UInt64(available) < asset.bytes * 2 - min(partialBytes, asset.bytes) {
            throw LibraryError("Mac 存储空间不足，无法暂存并导入同步文件。")
        }
        return destination
    }

    func peerHasAsset(_ track: PeerTrack, kind: PeerAssetKind) throws -> Bool {
        let local = matchingPeer(track)
        switch kind {
        case .audio: return local != nil
        case .lyrics: return local?.lyrics != nil
        case .accompaniment: return local?.accompaniment != nil
        case .romaji: return local.map { RomajiStore.exists(for: $0.id, in: romajiDir) } ?? false
        }
    }

    func publishPeerAsset(_ file: URL, track: PeerTrack, kind: PeerAssetKind, asset: PeerAsset) throws {
        guard track.valid, asset.validate(kind), track.asset(kind) == asset,
              UInt64(try fileStamp(file).size) == asset.bytes, try sha256(file) == asset.sha else {
            throw LibraryError("同步文件大小或内容校验失败。")
        }
        let current = matchingPeer(track)
        if kind == .audio {
            if current != nil { return }
            let identity = try audioIdentity(file)
            guard identity.key == track.key, identity.ext == track.format else { throw LibraryError("原曲音源校验失败。") }
            _ = try importOriginal(file, peer: track)
            return
        }
        guard var song = current else { throw LibraryError("请先导入原曲。") }
        switch kind {
        case .audio: break
        case .lyrics:
            var incoming = try Lyrics.read(file)
            incoming.offset = asset.offset ?? 0
            if let local = song.lyrics {
                if local == incoming { return }
                throw LibraryError("本机已保存歌词。")
            }
            song.lyrics = incoming
            try persist(song)
        case .accompaniment:
            if let local = song.accompaniment {
                if try peerHash(assets.appendingPathComponent(local)) == asset.sha { return }
                throw LibraryError("本机已保存伴奏。")
            }
            try importAccompaniment(file, song: song.id)
        case .romaji:
            if RomajiStore.exists(for: song.id, in: romajiDir) { return }
            let data = try Data(contentsOf: file)
            try RomajiStore.saveValidatedPeerData(data, for: song.id, in: romajiDir)
        }
    }

    private func matchingPeer(_ track: PeerTrack) -> Song? {
        songs[track.audio.sha] ?? track.frameHash.flatMap { hash in songs.values.first { $0.frameHash == hash } }
    }

    private func peerHash(_ file: URL) throws -> String {
        let stamp = try fileStamp(file)
        if let cached = cachedHashes[file], cached.0 == stamp { return cached.1 }
        let hash = try sha256(file)
        guard try stamp == fileStamp(file) else { throw LibraryError("文件在比较期间发生变化。") }
        if cachedHashes.count >= 4096 { cachedHashes.removeAll(keepingCapacity: true) }
        cachedHashes[file] = (stamp, hash)
        return hash
    }

    private func persist(_ song: Song) throws {
        try database.save(song)
        songs[song.id] = song
    }

    private func originalURL(_ song: Song) -> URL {
        assets.appendingPathComponent(song.id + "." + song.ext)
    }

    private func previewIdentity(_ source: URL) throws -> AudioIdentity {
        let before = try fileStamp(source)
        if let cached = checkedFiles[source], cached.0 == before { return cached.1 }
        let decoded = staging.appendingPathComponent(UUID().uuidString)
        let identity: AudioIdentity
        if source.pathExtension.lowercased() == "ncm" {
            defer { try? manager.removeItem(at: decoded) }
            try NCMDecoder.decode(source, into: decoded)
            identity = try audioIdentity(decoded)
        } else {
            guard UInt64(before.size) <= NCMDecoder.audioLimit else { throw LibraryError("文件超过导入大小限制。") }
            identity = try audioIdentity(source)
        }
        guard try before == fileStamp(source) else { throw LibraryError("文件仍在修改，请稍后重试。") }
        if before.modification != nil {
            if checkedFiles.count >= 4096 { checkedFiles.removeAll(keepingCapacity: true) }
            checkedFiles[source] = (before, identity)
        }
        return identity
    }

    private func audioIdentity(_ source: URL) throws -> AudioIdentity {
        let ext = try audioExtension(source)
        if ext == "flac", try isKimAccompaniment(source) { throw LibraryError("请从曲目菜单导入 Kim 伴奏。") }
        return AudioIdentity(sha: try sha256(source), frames: ext == "flac" ? try sha256(source, flacFramesOnly: true) : nil,
                             ext: ext)
    }

    private func importOriginal(_ source: URL, peer: PeerTrack? = nil) throws -> (song: Song, reused: Bool) {
        guard !ImportCandidate.isCompanion(source) else { throw LibraryError("请从曲目菜单导入伴奏。") }
        let folder = staging.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try manager.createDirectory(at: folder, withIntermediateDirectories: false)
        defer { try? manager.removeItem(at: folder) }
        let staged = folder.appendingPathComponent("incoming")
        try withFileAccess(source) {
            let before = try fileStamp(source)
            if source.pathExtension.lowercased() == "ncm" {
                try NCMDecoder.decode(source, into: staged)
            } else {
                try stage(source, at: staged, limit: NCMDecoder.audioLimit)
            }
            guard try before == fileStamp(source) else { throw LibraryError("文件仍在修改，请稍后重试。") }
        }
        let identity = try audioIdentity(staged)
        let (ext, hash, frameHash) = (identity.ext, identity.sha, identity.frames)
        if let existing = songs[hash] ?? frameHash.flatMap({ hash in songs.values.first { $0.frameHash == hash } }) {
            return (existing, true)
        }
        let typed = folder.appendingPathComponent("original." + ext)
        try manager.moveItem(at: staged, to: typed)
        let playable = try prepareAudio(typed, ext: ext, identity: hash)
        var info = KAudioInfo()
        guard let audio = kAudioOpen(playable.path, &info) else { throw LibraryError("无法解码原曲。") }
        defer { kAudioClose(audio) }
        guard kAudioValidate(audio) else { throw LibraryError("音频数据损坏或尚未下载完成。") }
        let (title, artist) = audioTags(typed, filename: peer?.title ?? source.deletingPathExtension().lastPathComponent)
        let song = Song(id: hash, frameHash: frameHash, ext: ext, frames: info.frames, rate: info.sampleRate,
                        channels: info.channels, bytes: UInt64(try fileStamp(typed).size),
                        imported: Date(), title: peer.map { cleanTag($0.title) }.flatMap { $0.isEmpty ? nil : $0 } ?? title,
                        artist: peer.map { cleanArtist($0.artist) } ?? artist)
        let destination = originalURL(song)
        if manager.fileExists(atPath: destination.path) {
            guard try sha256(destination) == hash else { throw LibraryError("曲库内的副本校验失败。") }
        } else {
            try manager.moveItem(at: typed, to: destination)
        }
        try persist(song)
        return (song, false)
    }

    private func prepareAudio(_ file: URL, ext: String, identity: String) throws -> URL {
        guard ext != "flac", ext != "wav" else { return file }
        let destination = cache.appendingPathComponent(identity + ".wav")
        if manager.fileExists(atPath: destination.path) { return destination }
        let temp = cache.appendingPathComponent(UUID().uuidString + ".wav")
        defer { try? manager.removeItem(at: temp) }
        try decodeCompressed(file, into: temp)
        try manager.moveItem(at: temp, to: destination)
        return destination
    }

    private func fileStamp(_ url: URL) throws -> FileStamp {
        let fresh = URL(fileURLWithPath: url.path)
        let values = try fresh.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey,
                                                         .fileResourceIdentifierKey, .isRegularFileKey, .isSymbolicLinkKey])
        guard let size = values.fileSize, size > 0, values.isRegularFile == true, values.isSymbolicLink == false else {
            throw LibraryError("文件不可读取或为空。")
        }
        return FileStamp(size: size, modification: values.contentModificationDate,
                         identity: values.fileResourceIdentifier.map { String(describing: $0) })
    }

    private func stage(_ source: URL, at destination: URL, limit: UInt64) throws {
        let before = try fileStamp(source)
        guard UInt64(before.size) <= limit else { throw LibraryError("文件超过导入大小限制。") }
        let reader = try FileHandle(forReadingFrom: source)
        defer { try? reader.close() }
        guard manager.createFile(atPath: destination.path, contents: nil) else {
            throw LibraryError("无法创建导入临时文件。")
        }
        let writer = try FileHandle(forWritingTo: destination)
        defer { try? writer.close() }
        var count: UInt64 = 0
        while let chunk = try reader.read(upToCount: 64 * 1024), !chunk.isEmpty {
            count += UInt64(chunk.count)
            guard count <= limit else { throw LibraryError("文件超过导入大小限制。") }
            try writer.write(contentsOf: chunk)
        }
        guard count == before.size, try before == fileStamp(source) else {
            throw LibraryError("文件仍在修改，请稍后重试。")
        }
        try writer.synchronize()
    }
}
