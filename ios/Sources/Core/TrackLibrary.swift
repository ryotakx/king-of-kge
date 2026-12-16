import AVFoundation
import CryptoKit
import Foundation
import KareokeCore
import SQLite3

actor TrackLibrary: LyricsLibraryStore {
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
    private var cachedHashes: [URL: (FileStamp, String)] = [:]
    private let manager = FileManager.default

    init(root: URL? = nil) throws {
        let manager = FileManager.default
        let support = try root ?? manager.url(
            for: .applicationSupportDirectory,
            in: .userDomainMask,
            appropriateFor: nil,
            create: true
        ).appendingPathComponent("Kareoke", isDirectory: true)
        assets = support.appendingPathComponent("Audio", isDirectory: true)
        staging = support.appendingPathComponent("Staging", isDirectory: true)
        romajiDir = support.appendingPathComponent("Romaji", isDirectory: true)
        cache = if let root {
            root.appendingPathComponent("Cache", isDirectory: true)
        } else {
            try manager.url(
                for: .cachesDirectory,
                in: .userDomainMask,
                appropriateFor: nil,
                create: true
            ).appendingPathComponent("Kareoke", isDirectory: true)
        }
        for directory in [assets, staging, cache, romajiDir] {
            try manager.createDirectory(at: directory, withIntermediateDirectories: true)
        }
        var excludedSupport = support
        var resourceValues = URLResourceValues()
        resourceValues.isExcludedFromBackup = true
        try? excludedSupport.setResourceValues(resourceValues)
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
        var result = LibraryStorage(trackCount: songs.count)
        for song in songs.values {
            result.original += Int64(song.bytes)
            if let file = song.accompaniment { result.accompaniment += bytes(assets.appendingPathComponent(file)) }
            if song.ext != "wav" && song.ext != "flac" {
                result.cache += bytes(cache.appendingPathComponent(song.id + ".wav"))
            }
        }
        return result
    }

    func libraryModels() -> [LibraryModelEntry] {
        list().map { song in
            let model: String
            if let backing = song.accompaniment {
                if let source = song.accompanimentSource {
                    model = source
                } else {
                    let url = assets.appendingPathComponent(backing)
                    model = (try? isKimAccompaniment(url)) == true ? "kim" : "htdemucs"
                }
            } else {
                model = ""
            }
            return LibraryModelEntry(
                sha256: song.id,
                audio_sha256: song.frameHash ?? "",
                name: song.artist.isEmpty ? song.title : "\(song.artist) - \(song.title)",
                model: model
            )
        }
    }

    func publishGenerated(_ source: URL, for id: String,
                          sourceLabel: String = AccompanimentModelID.htDemucs.rawValue) throws {
        guard let song = songs[id], song.accompaniment == nil else { return }
        try importAccompaniment(source, song: id, sourceLabel: sourceLabel)
    }

    func addFiles(_ urls: [URL]) throws -> ImportResult {
        var result = ImportResult()
        let audioCandidates = ImportCandidate.pair(urls)
        let unmatchedLyrics = urls.filter { ImportCandidate.lyricExtensions.contains($0.pathExtension.lowercased()) }
            .filter { lyric in
                !audioCandidates.contains { $0.lyrics == lyric }
            }
        for candidate in audioCandidates {
            do {
                let existing = try importOriginal(candidate.audio)
                if existing.reused { result.reused += 1 } else { result.added += 1 }
                let song = existing.song
                var touched = !existing.reused || song.lyrics == nil
                if let url = candidate.lyrics {
                    do {
                        try importLyrics(url, song: song.id, replace: false)
                        touched = true
                    }
                    catch { result.details.append("\(url.lastPathComponent) — \(error.localizedDescription)") }
                }
                if touched { result.importedSongIDs.append(song.id) }
                if let url = candidate.accompaniment, song.accompaniment == nil {
                    do { try importAccompaniment(url, song: song.id) }
                    catch { result.details.append("\(url.lastPathComponent) — \(error.localizedDescription)") }
                }
            } catch {
                result.details.append("\(candidate.audio.lastPathComponent) — \(error.localizedDescription)")
            }
        }
        if audioCandidates.isEmpty && !unmatchedLyrics.isEmpty {
            result.details.append(LBG("err.import.select_audio_first"))
        }
        return result
    }

    func importBrowserParts(_ parts: [BrowserUploadedPart], english: Bool) -> BrowserImportSummary {
        var lyricsByKey: [String: [BrowserUploadedPart]] = [:]
        var backingByKey: [String: [BrowserUploadedPart]] = [:]
        var audioCountByKey: [String: Int] = [:]

        func baseKey(_ name: String) -> String {
            let trimmed = (name as NSString).deletingPathExtension
            return trimmed.precomposedStringWithCanonicalMapping.lowercased()
        }

        func isBacking(_ name: String) -> Bool {
            name.lowercased().hasSuffix(".instrumental.flac")
        }

        func isAudio(_ name: String) -> Bool {
            let low = name.lowercased()
            if isBacking(low) { return false }
            return [".ncm", ".flac", ".mp3", ".m4a", ".aac", ".wav"].contains { low.hasSuffix($0) }
        }

        for part in parts {
            let low = part.filename.lowercased()
            if isBacking(low) {
                let stripped = part.filename.replacingOccurrences(
                    of: #"(?i)\.instrumental(?=\.flac$)"#,
                    with: "",
                    options: .regularExpression
                )
                backingByKey[baseKey(stripped), default: []].append(part)
            } else if low.hasSuffix(".lrc") || low.hasSuffix(".txt") {
                lyricsByKey[baseKey(part.filename), default: []].append(part)
            } else if isAudio(low) {
                audioCountByKey[baseKey(part.filename), default: 0] += 1
            }
        }

        var summary = BrowserImportSummary()
        var detailLines: [String] = []
        for part in parts {
            guard isAudio(part.filename) else { continue }
            let key = baseKey(part.filename)
            do {
                let originalName = part.filename.replacingOccurrences(
                    of: #"(?i)\.ncm$"#,
                    with: "",
                    options: .regularExpression
                )
                let (song, existed) = try importOriginal(
                    part.fileURL,
                    displayFilename: originalName,
                    isNCM: part.filename.lowercased().hasSuffix(".ncm")
                )
                if let matches = backingByKey[key] {
                    if matches.count != 1 || audioCountByKey[key, default: 0] != 1 {
                        throw LibraryError(english ? "Ambiguous backing track match" : "伴奏匹配有歧义")
                    }
                    try importAccompaniment(matches[0].fileURL, song: song.id)
                }
                if existed {
                    summary.reused += 1
                    detailLines.append(english ? "Already in library: \(part.filename)" : "已存在：\(part.filename)")
                } else {
                    summary.added += 1
                    detailLines.append(english ? "Imported: \(part.filename)" : "已导入：\(part.filename)")
                }

                var shouldFetch = !existed || song.lyrics == nil
                if let matches = lyricsByKey[key] {
                    if matches.count != 1 || audioCountByKey[key, default: 0] != 1 {
                        summary.conflicts += 1
                        detailLines.append(english
                            ? "Ambiguous lyrics match; import manually: \(part.filename)"
                            : "歌词匹配有歧义，请手动导入：\(part.filename)")
                    } else {
                        do {
                            try importLyrics(matches[0].fileURL, song: song.id, replace: false)
                            shouldFetch = true
                        } catch let err as LibraryError where err.isLyricsConflict {
                            summary.conflicts += 1
                            detailLines.append(english
                                ? "Lyrics conflict (original lyrics kept): \(part.filename)"
                                : "歌词冲突（已保留原歌词）：\(part.filename)")
                        } catch {
                            summary.conflicts += 1
                            detailLines.append(english
                                ? "Audio imported; lyrics failed: \(part.filename)"
                                : "音频已导入，歌词失败：\(part.filename)")
                        }
                    }
                }
                if shouldFetch {
                    summary.importedSongIDs.append(song.id)
                }
            } catch {
                summary.failed += 1
                detailLines.append(english
                    ? "Failed: \(part.filename) (\(error.localizedDescription))"
                    : "失败：\(part.filename)（\(error.localizedDescription)）")
            }
        }
        summary.detail = detailLines.joined(separator: "\n")
        return summary
    }

    func prepare(_ id: String) throws -> PlayableSong {
        guard let song = songs[id] else { throw LibraryError(LBG("err.track.removed")) }
        let original = originalURL(song)
        let audio = try prepareAudio(original, ext: song.ext, identity: song.id)
        return PlayableSong(
            song: song,
            audio: audio,
            accompaniment: song.accompaniment.map { assets.appendingPathComponent($0) }
        )
    }

    func savePractice(_ id: String, _ practice: Practice) throws {
        guard var song = songs[id], song.practice != practice else { return }
        song.practice = practice
        try persist(song)
    }

    func rename(_ id: String, title: String, artist: String) throws {
        guard var song = songs[id] else { throw LibraryError(LBG("err.track.removed")) }
        let cleanTitle = cleanTag(title)
        guard !cleanTitle.isEmpty else { throw LibraryError(LBG("err.track.empty_title")) }
        song.title = cleanTitle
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

    func deleteLyrics(_ id: String) throws {
        guard var song = songs[id] else { throw LibraryError(LBG("err.track.removed")) }
        guard song.lyrics != nil else { return }
        song.lyrics = nil
        try persist(song)
        RomajiStore.delete(for: id, in: romajiDir)
    }

    func importLyrics(_ source: URL, song id: String, replace: Bool) throws {
        guard var song = songs[id] else { throw LibraryError(LBG("err.track.removed")) }
        let incoming = try withFileAccess(source) { try Lyrics.read(source) }
        if let existing = song.lyrics, !replace {
            guard existing.raw == incoming.raw || existing.normalized == incoming.normalized else {
                throw LibraryError(LBG("err.lyrics.conflict"), isLyricsConflict: true)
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

    func importAccompaniment(_ source: URL, song id: String, sourceLabel: String? = nil) throws {
        guard var song = songs[id] else { throw LibraryError(LBG("err.track.removed")) }
        let temp = staging.appendingPathComponent(UUID().uuidString)
        defer { try? manager.removeItem(at: temp) }
        try withFileAccess(source) { try stage(source, at: temp, limit: 300 * 1024 * 1024) }
        guard kAudioValidateCompanion(temp.path, song.info) else {
            throw LibraryError(LBG("err.accomp.invalid_flac"))
        }
        let detectedSource: String
        if let sourceLabel, !sourceLabel.isEmpty {
            detectedSource = AccompanimentModelID.normalize(sourceLabel)
        } else if (try? isKimAccompaniment(temp)) == true {
            detectedSource = AccompanimentModelID.melBandRoformerKim.rawValue
        } else {
            detectedSource = AccompanimentModelID.htDemucs.rawValue
        }
        let previous = song.accompaniment
        let name = id + "." + UUID().uuidString + ".instrumental.flac"
        song.accompaniment = name
        song.accompanimentSource = detectedSource
        let destination = assets.appendingPathComponent(name)
        try manager.moveItem(at: temp, to: destination)
        do {
            try persist(song)
        } catch {
            try? manager.removeItem(at: destination)
            throw error
        }
        if let previous { try? manager.removeItem(at: assets.appendingPathComponent(previous)) }
    }

    // MARK: - Peer Sync

    func peerSnapshot() throws -> [PeerSyncEntry] {
        let tracks = list()
        guard tracks.count <= 10_000 else { throw LibraryError(LBG("err.library.too_many_tracks")) }
        var entries: [PeerSyncEntry] = []
        var seen = Set<String>()
        for song in tracks {
            let original = originalURL(song)
            guard let stamp = try? fileStamp(original),
                  UInt64(stamp.size) <= 100 * 1024 * 1024 else { continue }
            guard seen.insert(song.sourceKey).inserted else { continue }
            let audioAsset = PeerAsset(sha: song.id, bytes: UInt64(stamp.size))
            var lyricsAsset: PeerAsset?
            if let text = song.lyrics {
                let bytes = Data(text.raw.utf8)
                let digest = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
                let descriptor = PeerAsset(
                    sha: digest,
                    bytes: UInt64(bytes.count),
                    offset: text.offset,
                    format: text.lines().contains { $0.time != nil } ? "lrc" : "text"
                )
                if descriptor.validate(.lyrics) { lyricsAsset = descriptor }
            }
            var backingAsset: PeerAsset?
            var backingURL: URL?
            if let name = song.accompaniment {
                let url = assets.appendingPathComponent(name)
                if let bStamp = try? fileStamp(url), let digest = try? peerHash(url) {
                    let source = song.accompanimentSource ?? ((try? isKimAccompaniment(url)) == true ? "kim" : "unknown")
                    let descriptor = PeerAsset(sha: digest, bytes: UInt64(bStamp.size), source: source)
                    if descriptor.validate(.accompaniment) {
                        backingAsset = descriptor
                        backingURL = url
                    }
                }
            }
            var romajiAsset: PeerAsset?
            var romajiURL: URL?
            if RomajiStore.exists(for: song.id, in: romajiDir),
               let rURL = try? RomajiStore.fileURL(for: song.id, in: romajiDir),
               let rStamp = try? fileStamp(rURL), let digest = try? peerHash(rURL) {
                let descriptor = PeerAsset(sha: digest, bytes: UInt64(rStamp.size))
                if descriptor.validate(.romaji) {
                    romajiAsset = descriptor
                    romajiURL = rURL
                }
            }
            let track = PeerTrack(
                key: song.sourceKey,
                title: String(song.title.unicodeScalars.prefix(256)),
                artist: String(song.artist.unicodeScalars.prefix(256)),
                format: song.ext,
                frameHash: song.frameHash,
                rate: song.rate,
                channels: song.channels,
                frames: song.frames,
                audio: audioAsset,
                lyrics: lyricsAsset,
                accompaniment: backingAsset,
                romaji: romajiAsset
            )
            guard track.valid else { continue }
            entries.append(PeerSyncEntry(
                track: track,
                audioFile: original,
                lyricsSongID: lyricsAsset == nil ? nil : song.id,
                lyricsOffset: song.lyrics?.offset ?? 0,
                accompanimentFile: backingURL,
                romajiFile: romajiURL
            ))
        }
        return entries
    }

    func verifyLiveLyrics(songID: String, expectedOffset: Int64, expectedBytes: UInt64, expectedSHA: String) -> Data? {
        guard let lyrics = songs[songID]?.lyrics, lyrics.offset == expectedOffset else { return nil }
        let data = Data(lyrics.raw.utf8)
        guard UInt64(data.count) == expectedBytes else { return nil }
        let digest = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        return digest == expectedSHA ? data : nil
    }

    func peerHasAsset(audioSHA: String, key: String, kind: PeerAssetKind) -> (trackExists: Bool, assetExists: Bool) {
        let existing = songs[audioSHA] ?? (key.hasPrefix("flac:") ? songs.values.first { $0.frameHash == String(key.dropFirst(5)) } : nil)
        guard let existing else { return (false, false) }
        switch kind {
        case .audio: return (true, true)
        case .lyrics: return (true, existing.lyrics != nil)
        case .accompaniment: return (true, existing.accompaniment != nil)
        case .romaji: return (true, RomajiStore.exists(for: existing.id, in: romajiDir))
        }
    }

    func peerStage(device: String, key: String, kind: PeerAssetKind, sha: String, bytes: UInt64) throws -> URL {
        guard !device.isEmpty, device.count <= 128,
              !device.contains("/"), !device.contains("\\"), !device.contains(".."),
              validSHA256(sha), (1...kind.limit).contains(bytes) else {
            throw LibraryError("invalid-asset")
        }
        let root = staging.appendingPathComponent("Peer", isDirectory: true)
        try manager.createDirectory(at: root, withIntermediateDirectories: true)
        let expiry = Date().addingTimeInterval(-24 * 60 * 60)
        let files = try manager.contentsOfDirectory(at: root, includingPropertiesForKeys: [.contentModificationDateKey, .fileSizeKey])
        var used: UInt64 = 0
        for file in files {
            let vals = try? file.resourceValues(forKeys: [.contentModificationDateKey, .fileSizeKey])
            if (vals?.contentModificationDate ?? .distantFuture) < expiry {
                try? manager.removeItem(at: file)
            } else {
                used += UInt64(max(0, vals?.fileSize ?? 0))
            }
        }
        let identity = Data("\(device)/\(key)/\(kind.rawValue)/\(sha)".utf8)
        let name = SHA256.hash(data: identity).map { String(format: "%02x", $0) }.joined()
        let destination = root.appendingPathComponent(name + ".part")
        let existing = UInt64(max(0, (try? fileStamp(destination).size) ?? 0))
        let free = UInt64(max(0, (try? root.resourceValues(forKeys: [.volumeAvailableCapacityKey]).volumeAvailableCapacity) ?? Int.max))
        if used + bytes - min(existing, bytes) > 1024 * 1024 * 1024 || free < bytes * 2 - min(existing, bytes) {
            throw LibraryError("no-space")
        }
        return destination
    }

    func publishPeerAsset(_ file: URL, track: PeerTrack, kind: PeerAssetKind, asset: PeerAsset) throws {
        guard track.valid, asset.validate(kind), track.asset(kind) == asset,
              UInt64(try fileStamp(file).size) == asset.bytes,
              try sha256(file) == asset.sha else {
            throw LibraryError("checksum")
        }
        let existing = matchingPeer(track)
        if kind == .audio {
            if existing != nil { return }
            let identity = try audioIdentity(file)
            guard identity.key == track.key, identity.ext == track.format else {
                throw LibraryError("commit-rejected")
            }
            _ = try importOriginal(file, peer: track)
            return
        }
        guard var song = existing else { throw LibraryError("audio-missing") }
        switch kind {
        case .audio: break
        case .lyrics:
            var incoming = try Lyrics.read(file)
            incoming.offset = asset.offset ?? 0
            if let local = song.lyrics {
                if local == incoming { return }
                throw LibraryError("commit-rejected")
            }
            song.lyrics = incoming
            try persist(song)
        case .accompaniment:
            if let local = song.accompaniment {
                if (try? peerHash(assets.appendingPathComponent(local))) == asset.sha { return }
                throw LibraryError("commit-rejected")
            }
            try importAccompaniment(file, song: song.id, sourceLabel: asset.source)
        case .romaji:
            if RomajiStore.exists(for: song.id, in: romajiDir) { return }
            let data = try Data(contentsOf: file)
            try RomajiStore.saveValidatedPeerData(data, for: song.id, in: romajiDir)
        }
    }

    // MARK: - Private Helpers

    private func matchingPeer(_ track: PeerTrack) -> Song? {
        songs[track.audio.sha] ?? track.frameHash.flatMap { hash in songs.values.first { $0.frameHash == hash } }
    }

    private func peerHash(_ file: URL) throws -> String {
        let stamp = try fileStamp(file)
        if let cached = cachedHashes[file], cached.0 == stamp { return cached.1 }
        let hash = try sha256(file)
        guard try stamp == fileStamp(file) else { throw LibraryError(LBG("err.file.changed_comparing")) }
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

    private func audioIdentity(_ source: URL) throws -> AudioIdentity {
        let ext = try audioExtension(source)
        if ext == "flac", try isKimAccompaniment(source) {
            throw LibraryError(LBG("err.import.accomp_from_menu"))
        }
        return AudioIdentity(
            sha: try sha256(source),
            frames: ext == "flac" ? try sha256(source, flacFramesOnly: true) : nil,
            ext: ext
        )
    }

    private static func hasNCMMagic(_ url: URL) -> Bool {
        guard let file = try? FileHandle(forReadingFrom: url) else { return false }
        defer { try? file.close() }
        guard let header = try? file.read(upToCount: 8), header.count == 8 else { return false }
        return header == Data("CTENFDAM".utf8)
    }

    private func importOriginal(_ source: URL, peer: PeerTrack? = nil,
                                displayFilename: String? = nil, isNCM: Bool = false) throws -> (song: Song, reused: Bool) {
        guard !ImportCandidate.isCompanion(source) else { throw LibraryError(LBG("err.import.accomp_from_menu")) }
        let folder = staging.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try manager.createDirectory(at: folder, withIntermediateDirectories: false)
        defer { try? manager.removeItem(at: folder) }
        let staged = folder.appendingPathComponent("incoming")
        try withFileAccess(source) {
            let before = try fileStamp(source)
            if source.pathExtension.lowercased() == "ncm" || isNCM || (peer == nil && Self.hasNCMMagic(source)) {
                try NCMDecoder.decode(source, into: staged)
            } else {
                try stage(source, at: staged, limit: NCMDecoder.audioLimit)
            }
            guard try before == fileStamp(source) else { throw LibraryError(LBG("err.file.modifying")) }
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
        guard let audio = kAudioOpen(playable.path, &info) else { throw LibraryError(LBG("err.audio.decode_original")) }
        defer { kAudioClose(audio) }
        guard kAudioValidate(audio) else { throw LibraryError(LBG("err.audio.corrupt")) }
        let fallbackName = peer?.title ?? displayFilename.map { ($0 as NSString).deletingPathExtension } ?? source.deletingPathExtension().lastPathComponent
        let (title, artist) = audioTags(typed, filename: fallbackName)
        let song = Song(
            id: hash,
            frameHash: frameHash,
            ext: ext,
            frames: info.frames,
            rate: info.sampleRate,
            channels: info.channels,
            bytes: UInt64(try fileStamp(typed).size),
            imported: Date(),
            title: peer.map { cleanTag($0.title) }.flatMap { $0.isEmpty ? nil : $0 } ?? title,
            artist: peer.map { cleanArtist($0.artist) } ?? artist
        )
        let destination = originalURL(song)
        if manager.fileExists(atPath: destination.path) {
            guard try sha256(destination) == hash else { throw LibraryError(LBG("err.library.checksum_mismatch")) }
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
        let values = try fresh.resourceValues(forKeys: [
            .fileSizeKey, .contentModificationDateKey, .fileResourceIdentifierKey, .isRegularFileKey, .isSymbolicLinkKey
        ])
        guard let size = values.fileSize, size > 0, values.isRegularFile == true, values.isSymbolicLink == false else {
            throw LibraryError(LBG("err.file.unreadable"))
        }
        return FileStamp(
            size: size,
            modification: values.contentModificationDate,
            identity: values.fileResourceIdentifier.map { String(describing: $0) }
        )
    }

    private func stage(_ source: URL, at destination: URL, limit: UInt64) throws {
        let before = try fileStamp(source)
        guard UInt64(before.size) <= limit else { throw LibraryError(LBG("err.file.size_limit")) }
        let reader = try FileHandle(forReadingFrom: source)
        defer { try? reader.close() }
        guard manager.createFile(atPath: destination.path, contents: nil) else {
            throw LibraryError(LBG("err.temp.create_failed"))
        }
        let writer = try FileHandle(forWritingTo: destination)
        defer { try? writer.close() }
        var count: UInt64 = 0
        while let chunk = try reader.read(upToCount: 64 * 1024), !chunk.isEmpty {
            count += UInt64(chunk.count)
            guard count <= limit else { throw LibraryError(LBG("err.file.size_limit")) }
            try writer.write(contentsOf: chunk)
        }
        guard count == before.size, try before == fileStamp(source) else {
            throw LibraryError(LBG("err.file.modifying"))
        }
        try writer.synchronize()
    }
}
