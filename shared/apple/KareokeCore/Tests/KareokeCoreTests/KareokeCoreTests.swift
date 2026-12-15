import CoreFoundation
import CryptoKit
import Foundation
import SQLite3
import XCTest
@testable import KareokeCore

final class KareokeCoreTests: XCTestCase {
    func testPracticeBackwardsCompatDecodesMissingVocalSolo() throws {
        let legacyJSON = #"{"position":1234,"pitch":-2.0,"speed":0.9,"mix":0.7,"enabled":true,"a":100,"b":500,"lead":1.5,"gap":0.5,"rounds":3}"#
        let decoded = try JSONDecoder().decode(Practice.self, from: Data(legacyJSON.utf8))
        XCTAssertEqual(decoded.position, 1234)
        XCTAssertEqual(decoded.pitch, -2.0)
        XCTAssertEqual(decoded.speed, 0.9)
        XCTAssertEqual(decoded.mix, 0.7)
        XCTAssertFalse(decoded.vocalSolo)
        XCTAssertTrue(decoded.enabled)
        XCTAssertEqual(decoded.rounds, 3)

        var updated = decoded
        updated.vocalSolo = true
        let encoded = try JSONEncoder().encode(updated)
        let roundTrip = try JSONDecoder().decode(Practice.self, from: encoded)
        XCTAssertEqual(roundTrip, updated)
    }

    func testSongDatabaseWALAndCorruptedRowResilience() throws {
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: tmp, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmp) }
        let dbURL = tmp.appendingPathComponent("lib.sqlite3")

        let db = try SongDatabase(dbURL)
        let validSong = Song(
            id: String(repeating: "a", count: 64),
            frameHash: nil,
            ext: "flac",
            frames: 441_000,
            rate: 44_100,
            channels: 2,
            bytes: 1_000_000,
            imported: Date(timeIntervalSince1970: 1_700_000_000),
            title: "Test Song",
            artist: "Test Artist",
            accompanimentSource: "kim",
            practice: Practice(pitch: 1.0, vocalSolo: true)
        )
        try db.save(validSong)

        var raw: OpaquePointer?
        XCTAssertEqual(sqlite3_open(dbURL.path, &raw), SQLITE_OK)
        defer { sqlite3_close(raw) }
        let badPayload = "not-valid-json"
        XCTAssertEqual(sqlite3_exec(raw, "INSERT INTO songs VALUES ('corrupted', X'7B626164');", nil, nil, nil), SQLITE_OK)
        _ = badPayload

        let loaded = try db.read()
        XCTAssertEqual(loaded.count, 1)
        XCTAssertEqual(loaded.first?.id, validSong.id)
        XCTAssertEqual(loaded.first?.accompanimentSource, "kim")
        XCTAssertTrue(loaded.first?.practice.vocalSolo == true)
    }

    func testLyricsLeadingOnlyTimestampsInlineStrippingAndOffset() {
        let raw = "[offset:100]\n[00:01.50]Hello [00:02.00]<00:02.50>world [00:03.00]\n[00:05.00][00:06.00]Twice\n"
        let lyrics = Lyrics.parseText(raw, offset: 200)
        let lines = lyrics.lines()
        XCTAssertEqual(lines.count, 3)
        XCTAssertEqual(lines[0].time, 1800)
        XCTAssertEqual(lines[0].text, "Hello world")
        XCTAssertEqual(lines[1].time, 5300)
        XCTAssertEqual(lines[1].text, "Twice")
        XCTAssertEqual(lines[2].time, 6300)
        XCTAssertEqual(lines[2].text, "Twice")
    }

    func testLyricsDecodeFallbackUTF16ShiftJISAndGB18030() throws {
        let sampleUTF16 = "[00:01.00]测试中文歌词\n"
        var utf16LEData = Data([0xFF, 0xFE])
        utf16LEData.append(sampleUTF16.data(using: .utf16LittleEndian)!)
        XCTAssertEqual(try Lyrics.decodeData(utf16LEData), sampleUTF16)

        let jpText = """
        [00:01.00]あいうえお かきくけこ
        [00:02.00]さしすせそ たちつてと
        [00:03.00]なにぬねの はひふへほ
        """
        let sjisEnc = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.shiftJIS.rawValue)))
        let sjisData = try XCTUnwrap(jpText.data(using: sjisEnc))
        let decodedJP = try Lyrics.decodeData(sjisData)
        XCTAssertTrue(decodedJP.contains("あいうえお"))

        let zhText = "[00:01.00]夜空中最亮的星 能否听清\n"
        let gbEnc = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)))
        let gbData = try XCTUnwrap(zhText.data(using: gbEnc))
        let decodedZH = try Lyrics.decodeData(gbData)
        XCTAssertTrue(decodedZH.contains("夜空中最亮的星"))
    }

    func testJapaneseDetectorNormalizesYRCJson() {
        let yrc = """
        {"t":1000,"c":[{"tx":"あいうえ"},{"tx":"お"}]}
        {"t":2000,"c":[{"tx":"かきくけ"},{"tx":"こさしす"}]}
        """
        XCTAssertTrue(JapaneseDetector.isJapaneseLyrics(yrc))
    }

    func testImportCandidateDirectoryScopedKeysDoNotCollide() {
        let aFlac = URL(fileURLWithPath: "/tmp/albumA/Track.flac")
        let aLrc = URL(fileURLWithPath: "/tmp/albumA/Track.lrc")
        let bMp3 = URL(fileURLWithPath: "/tmp/albumB/Track.mp3")
        let bLrc = URL(fileURLWithPath: "/tmp/albumB/Track.lrc")
        let paired = ImportCandidate.pair([aFlac, aLrc, bMp3, bLrc])
        XCTAssertEqual(paired.count, 2)
        XCTAssertTrue(paired.allSatisfy { !$0.ambiguous && $0.lyrics != nil })
        XCTAssertEqual(paired.first(where: { $0.audio == aFlac })?.lyrics, aLrc)
        XCTAssertEqual(paired.first(where: { $0.audio == bMp3 })?.lyrics, bLrc)
    }

    func testNCMDecoderRejectsInvalidHeader() throws {
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: tmp, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmp) }
        let src = tmp.appendingPathComponent("bad.ncm")
        let dst = tmp.appendingPathComponent("out.audio")
        try Data("NOTNCM123456".utf8).write(to: src)
        XCTAssertThrowsError(try NCMDecoder.decode(src, into: dst))
    }

    func testAppUpdaterCoreAndVocalMixCycle() throws {
        XCTAssertTrue(AppUpdaterCore.isNewerVersion("v1.6.0", than: "1.5.0"))
        XCTAssertFalse(AppUpdaterCore.isNewerVersion("1.6.0", than: "1.6.0"))
        let sums = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef  KingOfKge-1.6.0.ipa"
        XCTAssertEqual(AppUpdaterCore.parseSha256Sum(sums, filename: "KingOfKge-1.6.0.ipa")?.count, 64)
        let payload = Data(#"{"tag_name":"v1.6.0","html_url":"http://insecure.example.com"}"#.utf8)
        let info = try AppUpdaterCore.parseReleasePayload(payload, assetExtension: ".ipa", preferredKeyword: "ios")
        XCTAssertEqual(info.htmlURL, AppUpdaterCore.fallbackReleasePage)

        XCTAssertEqual(VocalMixHelper.modeIndex(for: 100, vocalSolo: true), 3)
        let s1 = VocalMixHelper.nextCycleState(vocalPercent: 100, vocalSolo: false, rememberedHalfMic: 30)
        XCTAssertEqual(s1.vocalPercent, 30)
        XCTAssertFalse(s1.vocalSolo)
        let s2 = VocalMixHelper.nextCycleState(vocalPercent: s1.vocalPercent, vocalSolo: s1.vocalSolo, rememberedHalfMic: 30)
        XCTAssertEqual(s2.vocalPercent, 0)
        XCTAssertFalse(s2.vocalSolo)
        let s3 = VocalMixHelper.nextCycleState(vocalPercent: s2.vocalPercent, vocalSolo: s2.vocalSolo, rememberedHalfMic: 30)
        XCTAssertTrue(s3.vocalSolo)
        let s4 = VocalMixHelper.nextCycleState(vocalPercent: s3.vocalPercent, vocalSolo: s3.vocalSolo, rememberedHalfMic: 30)
        XCTAssertEqual(s4.vocalPercent, 100)
        XCTAssertFalse(s4.vocalSolo)
    }

    func testKeepAwakeStateAndPlaybackEndMode() {
        var keepAwake = KeepAwakeState()
        XCTAssertFalse(keepAwake.isActive)
        XCTAssertTrue(keepAwake.set(.practicePlayback, active: true))
        XCTAssertTrue(keepAwake.set(.deviceTransfer, active: true))
        XCTAssertTrue(keepAwake.set(.practicePlayback, active: false))
        XCTAssertTrue(keepAwake.isActive)
        XCTAssertFalse(keepAwake.set(.deviceTransfer, active: false))
        XCTAssertFalse(keepAwake.isActive)

        XCTAssertEqual(PlaybackEndMode.stop.next, .repeatOne)
        XCTAssertEqual(PlaybackEndMode.repeatOne.next, .sequence)
        XCTAssertEqual(PlaybackEndMode.sequence.next, .stop)
    }

    func testAccompanimentModelCatalogAndOfflineDownloadLifecycle() async throws {
        XCTAssertEqual(AccompanimentModelCatalog.availableModels(for: .ios).map(\.id), [.htDemucs])
        XCTAssertEqual(AccompanimentModelCatalog.availableModels(for: .macos).map(\.id), [.htDemucs, .melBandRoformerKim])
        XCTAssertEqual(AccompanimentModelID.normalize("htdemucs"), "ht-demucs")
        XCTAssertEqual(AccompanimentModelID.normalize("htdemucs-v2"), "ht-demucs")
        XCTAssertEqual(AccompanimentModelID.normalize("kim"), "mel-band-roformer-kim")

        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("kareoke-model-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let suiteName = "KareokeCoreTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let validPayload = Data("synthetic-kim-onnx-model-bytes".utf8)
        let validSha = SHA256.hash(data: validPayload).map { String(format: "%02x", $0) }.joined()
        let sumsText = "\(validSha)  \(AccompanimentModelCatalog.melBandRoformerKim.assetFileName)\n"

        // 1. Download Kim via mock transport and verify atomic persistence
        let manager = await AccompanimentModelManager(
            platform: .macos,
            modelsDirectory: dir,
            defaults: defaults,
            downloader: { _, destination, _, _, onProgress in
                onProgress(Int64(validPayload.count / 2), Int64(validPayload.count))
                try validPayload.write(to: destination)
                onProgress(Int64(validPayload.count), Int64(validPayload.count))
            },
            shaSumsFetcher: { _ in sumsText }
        )

        await MainActor.run {
            XCTAssertFalse(manager.hasAnyReadyModel)
            manager.selectModel(.melBandRoformerKim)
            manager.download(.melBandRoformerKim)
        }

        for _ in 0..<50 {
            let busy = await MainActor.run { manager.state(for: .melBandRoformerKim).isBusy }
            if !busy { break }
            try await Task.sleep(for: .milliseconds(20))
        }

        let readyURL = await MainActor.run { manager.activeReadyModelURL }
        XCTAssertNotNil(readyURL)
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(readyURL)), validPayload)

        // 2. Re-open manager after simulated overwrite install -> model remains ready
        let reopened = await AccompanimentModelManager(
            platform: .macos,
            modelsDirectory: dir,
            defaults: defaults
        )
        await MainActor.run {
            XCTAssertEqual(reopened.selectedModelID, .melBandRoformerKim)
            XCTAssertTrue(reopened.isReady(.melBandRoformerKim))
        }

        // 3. Corrupted re-download must fail checksum without destroying existing ready file
        let corruptManager = await AccompanimentModelManager(
            platform: .macos,
            modelsDirectory: dir,
            defaults: defaults,
            downloader: { _, destination, _, _, _ in
                try Data("corrupted-bytes".utf8).write(to: destination)
            },
            shaSumsFetcher: { _ in sumsText }
        )
        await MainActor.run {
            corruptManager.download(.melBandRoformerKim)
        }
        for _ in 0..<50 {
            let busy = await MainActor.run { corruptManager.state(for: .melBandRoformerKim).isBusy }
            if !busy { break }
            try await Task.sleep(for: .milliseconds(20))
        }
        let preservedURL = await MainActor.run { corruptManager.readyModelURL(for: .melBandRoformerKim) }
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(preservedURL)), validPayload)
    }
}
