import CryptoKit
import Foundation

enum PeerAssetKind: String, CaseIterable, Sendable {
    case audio, lyrics, accompaniment, romaji

    static let trackAssets: [Self] = [.audio, .lyrics, .accompaniment]

    static func syncAssets(includeRomaji: Bool) -> [Self] {
        includeRomaji ? [.audio, .lyrics, .accompaniment, .romaji] : trackAssets
    }

    var limit: UInt64 {
        switch self {
        case .audio: 100 * 1024 * 1024
        case .lyrics: 2 * 1024 * 1024
        case .accompaniment: 300 * 1024 * 1024
        case .romaji: UInt64(RomajiStore.maxBytes)
        }
    }

    var title: String {
        switch self {
        case .audio: LBG("peersync.kind.audio")
        case .lyrics: LBG("peersync.kind.lyrics")
        case .accompaniment: LBG("peersync.kind.accompaniment")
        case .romaji: LBG("peersync.kind.romaji")
        }
    }
}

struct PeerTransferProgress: Equatable, Sendable {
    let sending: Bool
    let songTitle: String
    let kindTitle: String
    let songIndex: Int
    let songTotal: Int
    let byteDone: UInt64
    let byteTotal: UInt64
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

private func validSHA256(_ value: String) -> Bool {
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
        } else { format != "flac" && key == audio.sha }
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

struct PeerDifference: Identifiable, Sendable {
    let track: PeerTrack
    let received: [PeerAssetKind]
    let localTrack: PeerTrack?
    let sent: [PeerAssetKind]
    let warnings: [String]

    var id: String { track.key }
    var bytes: UInt64 { received.reduce(0) { $0 + (track.asset($1)?.bytes ?? 0) } }
    var sendBytes: UInt64 { sent.reduce(0) { $0 + (localTrack?.asset($1)?.bytes ?? 0) } }
    var transferable: Bool { !received.isEmpty || !sent.isEmpty }
}

struct PeerPreview: Sendable {
    let localCount: Int
    let remoteCount: Int
    let differences: [PeerDifference]
}

enum PeerDirection {
    case send, receive
}

enum PeerContent: Sendable {
    case file(URL)
    case text(Data)
}

struct PeerTransferResult: Sendable {
    var completed = 0
    var sent = 0
    var skippedTracks = 0
    var warnings: [String] = []
}

struct PeerPushReceipt: Sendable {
    let received: Int
    let skipped: Int
    let warnings: [String]
}

enum PeerSync {
    private struct ManifestPage: Decodable {
        let status: String
        let items: [PeerTrack]?
        let excluded: [String]?
        let next: Int?
        let romajiSync: Bool?
    }

    private struct Snapshot {
        var tracks: [PeerTrack] = []
        var excluded = Set<String>()
        var romajiSync = false
    }

    private struct Download: Decodable {
        let status: String
        let bytes: UInt64?
        let offset: UInt64?
    }

    private struct PushStatus: Decodable {
        let status: String
        let count: Int?
    }

    enum Pulse {
        case idle, offered(Int), closed
    }

    static func poll(_ connection: PeerConnection) async throws -> Pulse {
        let reply: PushStatus = try await request(["op": "poll"], on: connection)
        switch reply.status {
        case "ok": return .idle
        case "closed": return .closed
        case "offered":
            if let count = reply.count, (0...10_000).contains(count) { return .offered(count) }
            fallthrough
        default: throw LibraryError(LBG("peersync.err.invalid_status"))
        }
    }

    static func endLink(_ connection: PeerConnection) async throws {
        let receipt: PushStatus = try await request(["op": "end-link"], on: connection)
        guard receipt.status == "ok" else { throw LibraryError(LBG("peersync.err.disconnect_unconfirmed")) }
    }

    static func sendPush(on connection: PeerConnection, device: String, library: TrackLibrary,
                         progress: @Sendable (PeerTransferProgress) -> Void) async throws -> PeerTransferResult {
        let begun: PushStatus = try await request(["op": "begin-send"], on: connection)
        guard begun.status == "ok" else { throw LibraryError(LBG("peersync.err.cannot_begin_send")) }
        let snapshot = try await manifest(connection)
        let preview = await library.peerPreview(snapshot.tracks, remoteDeleted: [], direction: .send, includeRomaji: snapshot.romajiSync)
        let entries = preview.differences.filter(\.transferable)
        var result = try await transfer(entries, snapshot: snapshot, on: connection, device: device,
                                         library: library, progress: progress)
        result.skippedTracks = preview.localCount - entries.count
        result.warnings += preview.differences.flatMap { entry in
            entry.warnings.map { "\(entry.track.title) · \($0)" }
        }
        let finished: PushStatus = try await request(["op": "end-send", "received": result.sent,
                                                     "skipped": result.skippedTracks, "failed": result.warnings.count],
                                                    on: connection)
        guard finished.status == "ok" else { throw LibraryError(LBG("peersync.err.receive_unconfirmed")) }
        return result
    }

    static func receivePush(on connection: PeerConnection, count: Int, device: String, library: TrackLibrary,
                            progress: @Sendable (PeerTransferProgress) -> Void) async throws -> PeerPushReceipt {
        let snapshot = try await manifest(connection)
        guard snapshot.tracks.count <= count else { throw LibraryError(LBG("peersync.err.invalid_manifest")) }
        let preview = await library.peerPreview(snapshot.tracks, remoteDeleted: [], direction: .receive, includeRomaji: snapshot.romajiSync)
        let entries = preview.differences.filter(\.transferable)
        let result = try await transfer(entries, snapshot: snapshot, on: connection, device: device,
                                        library: library, progress: progress)
        let skipped = snapshot.tracks.count - entries.count
        let unavailable = count - snapshot.tracks.count
        var warnings = result.warnings + preview.differences.flatMap { entry in
            entry.warnings.map { "\(entry.track.title) · \($0)" }
        }
        if unavailable > 0 { warnings.append(LBG("peersync.warn.unavailable_songs", unavailable)) }
        let reply: PushStatus = try await request(["op": "push-finished", "received": result.completed,
                                                   "skipped": skipped, "failed": result.warnings.count + unavailable],
                                                  on: connection)
        guard reply.status == "ok" else { throw LibraryError(LBG("peersync.err.receipt_unconfirmed")) }
        return PeerPushReceipt(received: result.completed, skipped: skipped, warnings: warnings)
    }

    private static func transfer(_ entries: [PeerDifference], snapshot: Snapshot, on connection: PeerConnection,
                                 device: String, library: TrackLibrary,
                                 progress: @Sendable (PeerTransferProgress) -> Void) async throws -> PeerTransferResult {
        let fresh = Dictionary(uniqueKeysWithValues: snapshot.tracks.map { ($0.key, $0) })
        let songTotal = entries.count
        var result = PeerTransferResult()
        for (songOffset, entry) in entries.enumerated() {
            let songIndex = songOffset + 1
            try Task.checkCancellation()
            for kind in entry.received {
                guard let update = fresh[entry.id], update.audio == entry.track.audio,
                      let asset = entry.track.asset(kind), update.asset(kind) == asset else {
                    result.warnings.append(LBG("peersync.warn.asset_changed", entry.track.title, kind.title))
                    continue
                }

                let staged: URL
                do {
                    if try await library.peerHasAsset(update, kind: kind) { continue }
                    staged = try await library.peerStage(device, track: update, asset: asset, kind: kind)
                } catch {
                    result.warnings.append("\(update.title) · \(kind.title) · \(error.localizedDescription)")
                    continue
                }
                progress(PeerTransferProgress(
                    sending: false,
                    songTitle: update.title,
                    kindTitle: kind.title,
                    songIndex: songIndex,
                    songTotal: songTotal,
                    byteDone: 0,
                    byteTotal: asset.bytes
                ))
                // An interrupted transfer can resume the staged file after verifying a fresh snapshot.
                let available = try await fetch(connection, track: update, kind: kind, asset: asset, at: staged) { value in
                    progress(PeerTransferProgress(
                        sending: false,
                        songTitle: update.title,
                        kindTitle: kind.title,
                        songIndex: songIndex,
                        songTotal: songTotal,
                        byteDone: value,
                        byteTotal: asset.bytes
                    ))
                }
                guard available else {
                    result.warnings.append(LBG("peersync.warn.phone_file_changed", update.title, kind.title))
                    continue
                }

                do {
                    defer { try? FileManager.default.removeItem(at: staged) }
                    try await library.publishPeerAsset(staged, track: update, kind: kind, asset: asset)
                    result.completed += 1
                } catch {
                    result.warnings.append("\(update.title) · \(kind.title) · \(error.localizedDescription)")
                }
            }
            guard let local = entry.localTrack else { continue }
            for kind in entry.sent {
                if fresh[local.key]?.asset(kind) != nil { continue }
                let content: PeerContent
                do { content = try await library.peerContent(local, kind: kind) }
                catch {
                    result.warnings.append("\(local.title) · \(kind.title) · \(error.localizedDescription)")
                    continue
                }
                progress(PeerTransferProgress(
                    sending: true,
                    songTitle: local.title,
                    kindTitle: kind.title,
                    songIndex: songIndex,
                    songTotal: songTotal,
                    byteDone: 0,
                    byteTotal: 1
                ))
                let failure = try await upload(connection, track: local, kind: kind, content: content) { value, total in
                    progress(PeerTransferProgress(
                        sending: true,
                        songTitle: local.title,
                        kindTitle: kind.title,
                        songIndex: songIndex,
                        songTotal: songTotal,
                        byteDone: value,
                        byteTotal: total
                    ))
                }
                if let failure { result.warnings.append("\(local.title) · \(kind.title) · \(failure)") }
                else { result.sent += 1 }
            }
        }
        return result
    }

    private static func manifest(_ connection: PeerConnection) async throws -> Snapshot {
        var snapshot = Snapshot()
        var keys = Set<String>()
        var cursor = 0
        while true {
            let page: ManifestPage = try await request(["op": "manifest", "cursor": cursor], on: connection)
            let excluded = page.excluded ?? []
            guard page.status == "ok", let items = page.items, items.count <= 16,
                  excluded.count <= 16, snapshot.tracks.count + items.count <= 10_000,
                  snapshot.excluded.count + excluded.count <= 10_000,
                  excluded.allSatisfy({ key in
                      validSHA256(key) || (key.hasPrefix("flac:") && validSHA256(String(key.dropFirst(5))))
                  }),
                  items.allSatisfy({ $0.valid && keys.insert($0.key).inserted }) else {
                throw LibraryError(LBG("peersync.err.invalid_manifest"))
            }
            snapshot.tracks += items
            snapshot.excluded.formUnion(excluded)
            if page.romajiSync == true { snapshot.romajiSync = true }
            guard let next = page.next else { break }
            guard next == cursor + max(items.count, excluded.count), next > cursor, next <= 10_000 else {
                throw LibraryError(LBG("peersync.err.invalid_manifest_page"))
            }
            cursor = next
        }
        return snapshot
    }

    private static func fetch(_ connection: PeerConnection, track: PeerTrack, kind: PeerAssetKind,
                              asset: PeerAsset, at file: URL, progress: (UInt64) -> Void) async throws -> Bool {
        let manager = FileManager.default
        if !manager.fileExists(atPath: file.path) && !manager.createFile(atPath: file.path, contents: nil) {
            throw LibraryError(LBG("peersync.err.stage_create_failed"))
        }
        let handle = try FileHandle(forWritingTo: file)
        defer { try? handle.close() }
        var offset = try handle.seekToEnd()
        if offset > asset.bytes {
            try handle.truncate(atOffset: 0)
            try handle.seek(toOffset: 0)
            offset = 0
        }
        let response: Download = try await request(
            ["op": "get", "key": track.key, "kind": kind.rawValue, "sha": asset.sha, "offset": offset],
            on: connection)
        if response.status == "asset-changed" { return false }
        guard response.status == "ready", response.offset == offset, response.bytes == asset.bytes else {
            throw LibraryError(LBG("peersync.reject.asset_changed"))
        }
        progress(offset)
        while offset < asset.bytes {
            let chunk = try await readFrame(connection, type: 2, limit: min(Int(asset.bytes - offset), 65536))
            try handle.write(contentsOf: chunk)
            offset += UInt64(chunk.count)
            progress(offset)
        }
        try handle.synchronize()
        return true
    }

    private static func upload(_ connection: PeerConnection, track: PeerTrack, kind: PeerAssetKind,
                               content: PeerContent,
                               progress: (UInt64, UInt64) -> Void) async throws -> String? {
        guard let asset = track.asset(kind) else { return LBG("peersync.err.mac_file_missing") }
        let file: FileHandle?
        let text: Data
        switch content {
        case .file(let url):
            file = try FileHandle(forReadingFrom: url)
            text = Data()
        case .text(let data):
            file = nil
            text = data
        }
        defer { try? file?.close() }
        let trackJSON = try JSONSerialization.jsonObject(with: JSONEncoder().encode(track))
        let message: [String: Any] = ["op": "put", "track": trackJSON, "kind": kind.rawValue]
        let response: Download = try await request(message, on: connection)
        if response.status == "exists" { return nil }
        guard response.status == "ready", let offset = response.offset, offset <= asset.bytes,
              response.bytes == asset.bytes else { return uploadFailure(response.status) }
        try file?.seek(toOffset: offset)
        var cursor = offset
        progress(cursor, asset.bytes)
        while cursor < asset.bytes {
            let count = min(65536, Int(asset.bytes - cursor))
            let bytes = try file?.read(upToCount: count) ?? (file == nil
                ? Data(text[Int(cursor)..<(Int(cursor) + count)]) : Data())
            guard bytes.count == count else { throw LibraryError(LBG("peersync.err.mac_file_changed")) }
            try await connection.send(PeerFraming.frame(bytes, type: 2))
            cursor += UInt64(count)
            progress(cursor, asset.bytes)
        }
        let receipt = try await JSONDecoder().decode(Download.self, from: readFrame(connection,
            type: 1, limit: 4096, timeout: 90))
        return receipt.status == "saved" ? nil : uploadFailure(receipt.status)
    }

    private static func uploadFailure(_ status: String) -> String {
        switch status {
        case "no-space": LBG("peersync.reject.no_space")
        case "deleted": LBG("peersync.reject.deleted")
        case "checksum": LBG("peersync.reject.checksum")
        case "asset-changed": LBG("peersync.reject.asset_changed")
        case "audio-missing": LBG("peersync.reject.audio_missing")
        case "commit-rejected": LBG("peersync.reject.commit_rejected")
        default: LBG("peersync.reject.default")
        }
    }

    private static func request<T: Decodable>(_ request: [String: Any], on connection: PeerConnection) async throws -> T {
        let bytes = try JSONSerialization.data(withJSONObject: request)
        try await connection.send(PeerFraming.frame(bytes, type: 1))
        return try JSONDecoder().decode(T.self, from: await readFrame(connection, type: 1, limit: 256 * 1024, timeout: 60))
    }

    private static func readFrame(_ connection: PeerConnection, type: UInt8, limit: Int, timeout: Double = 15) async throws -> Data {
        let header = try await connection.read(5, timeout: timeout)
        let count = PeerFraming.length(header.dropFirst())
        guard header.first == type, count > 0, count <= limit else { throw LibraryError(LBG("peersync.err.invalid_chunk")) }
        return try await connection.read(count)
    }
}
