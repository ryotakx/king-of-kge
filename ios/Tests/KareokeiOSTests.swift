import AVFoundation
import CommonCrypto
import CryptoKit
import Foundation
import KareokeCore
import Network
import Security
import XCTest
@testable import Kareoke

final class KareokeiOSTests: XCTestCase {
    private func makeTempDir() throws -> URL {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("kareoke-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private func writeStereoSineWAV(at url: URL, sampleRate: Int = 44_100, seconds: Double = 2.0, freq: Double = 440.0) throws -> UInt64 {
        let frames = UInt64(Double(sampleRate) * seconds)
        let channels = 2
        let dataBytes = Int(frames) * channels * 2
        var header = Data()
        header.append(contentsOf: "RIFF".utf8)
        header.append(le32(UInt32(36 + dataBytes)))
        header.append(contentsOf: "WAVE".utf8)
        header.append(contentsOf: "fmt ".utf8)
        header.append(le32(16))
        header.append(le16(1)) // PCM
        header.append(le16(UInt16(channels)))
        header.append(le32(UInt32(sampleRate)))
        header.append(le32(UInt32(sampleRate * channels * 2)))
        header.append(le16(UInt16(channels * 2)))
        header.append(le16(16))
        header.append(contentsOf: "data".utf8)
        header.append(le32(UInt32(dataBytes)))

        var pcm = Data(capacity: header.count + dataBytes)
        pcm.append(header)
        for i in 0..<Int(frames) {
            let sample = sin(2.0 * Double.pi * freq * Double(i) / Double(sampleRate)) * 0.4
            let val = Int16(max(-32767.0, min(32767.0, sample * 32767.0)))
            pcm.append(le16(UInt16(bitPattern: val)))
            pcm.append(le16(UInt16(bitPattern: val)))
        }
        try pcm.write(to: url)
        return frames
    }

    private func le16(_ v: UInt16) -> Data {
        Data([UInt8(v & 0xff), UInt8((v >> 8) & 0xff)])
    }

    private func le32(_ v: UInt32) -> Data {
        Data([UInt8(v & 0xff), UInt8((v >> 8) & 0xff), UInt8((v >> 16) & 0xff), UInt8((v >> 24) & 0xff)])
    }

    func testAudioBridgeRenderAndDemucsFlacOutput() throws {
        let dir = try makeTempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let wav = dir.appendingPathComponent("sine.wav")
        let expectedFrames = try writeStereoSineWAV(at: wav, seconds: 1.5)

        var info = KAudioInfo()
        guard let engine = kAudioOpen(wav.path, &info) else {
            XCTFail("Failed to open synthetic WAV")
            return
        }
        defer { kAudioClose(engine) }
        XCTAssertEqual(info.sampleRate, 44_100)
        XCTAssertEqual(info.channels, 2)
        XCTAssertEqual(info.frames, expectedFrames)
        XCTAssertTrue(kAudioValidate(engine))
        XCTAssertTrue(kAudioConfigure(engine, 0, expectedFrames, 2.0, 0.9))

        var buffer = [Float](repeating: 0, count: 1024)
        let rendered = kAudioRender(engine, &buffer)
        XCTAssertGreaterThan(rendered, 0)

        // v1.7 strips .onnx models from app bundles; optionally exercise generation when KAREOKE_HTDEMUCS_FILE is provided.
        XCTAssertNil(Bundle.main.url(forResource: "htdemucs", withExtension: "onnx"), "htdemucs.onnx must not be bundled in app resources")
        if let modelPath = ProcessInfo.processInfo.environment["KAREOKE_HTDEMUCS_FILE"],
           !modelPath.isEmpty,
           FileManager.default.isReadableFile(atPath: modelPath) {
            let backing = dir.appendingPathComponent("sine.instrumental.flac")
            var errBuf = [CChar](repeating: 0, count: 512)
            let ok = kAudioGenerateAccompaniment(nil, modelPath, wav.path, backing.path, nil, nil, &errBuf, UInt32(errBuf.count))
            XCTAssertTrue(ok, "HT Demucs generation failed: \(String(cString: errBuf))")
            XCTAssertTrue(kAudioValidateCompanion(backing.path, info))
        }
    }

    func testLyricsAndNcmDecoder() throws {
        let dir = try makeTempDir()
        defer { try? FileManager.default.removeItem(at: dir) }

        let lrcURL = dir.appendingPathComponent("demo.lrc")
        let content = """
        [offset:100]
        {"t":1500,"c":[{"tx":"Line "},{"tx":"One"}]}
        [00:05.00]Line Two
        """
        try Data(content.utf8).write(to: lrcURL)
        var lyrics = try Lyrics.read(lrcURL)
        lyrics.offset = 200
        let parsed = lyrics.lines()
        XCTAssertEqual(parsed.count, 2)
        XCTAssertEqual(parsed[0].text, "Line One")
        XCTAssertEqual(parsed[0].time, 1800)
        XCTAssertEqual(parsed[1].text, "Line Two")
        XCTAssertEqual(parsed[1].time, 5300)

        // Build minimal synthetic NCM container encrypting a WAV
        let wavURL = dir.appendingPathComponent("src.wav")
        _ = try writeStereoSineWAV(at: wavURL, seconds: 0.5)
        let rawWav = try Data(contentsOf: wavURL)

        let rc4Key = Data("0123456789abcdef".utf8)
        let prefixedKey = Data("neteasecloudmusic".utf8) + rc4Key
        var encryptedKey = [UInt8](repeating: 0, count: prefixedKey.count + 16)
        var encLen = 0
        let core = Data("hzHRAmso5kInbaxW".utf8)
        let status = core.withUnsafeBytes { keyPtr in
            prefixedKey.withUnsafeBytes { inPtr in
                CCCrypt(
                    CCOperation(kCCEncrypt),
                    CCAlgorithm(kCCAlgorithmAES),
                    CCOptions(kCCOptionECBMode | kCCOptionPKCS7Padding),
                    keyPtr.baseAddress,
                    core.count,
                    nil,
                    inPtr.baseAddress,
                    prefixedKey.count,
                    &encryptedKey,
                    encryptedKey.count,
                    &encLen
                )
            }
        }
        XCTAssertEqual(status, CCCryptorStatus(kCCSuccess))
        let obfuscatedKey = Data(encryptedKey.prefix(encLen).map { $0 ^ 0x64 })

        var state = Array(0..<256)
        var j = 0
        for i in 0..<256 {
            j = (j + state[i] + Int(rc4Key[i % rc4Key.count])) & 255
            state.swapAt(i, j)
        }
        let mask = (0..<256).map { i -> UInt8 in
            let a = (i + 1) & 255
            let b = (a + state[a]) & 255
            return UInt8(state[(state[a] + state[b]) & 255])
        }
        var maskedWav = rawWav
        for i in maskedWav.indices { maskedWav[i] ^= mask[i & 255] }

        var ncm = Data("CTENFDAM\0\0".utf8)
        ncm.append(le32(UInt32(obfuscatedKey.count)))
        ncm.append(obfuscatedKey)
        ncm.append(le32(0)) // metadata len
        ncm.append(Data(repeating: 0, count: 5)) // crc + gap
        ncm.append(le32(0)) // artwork alloc len
        ncm.append(le32(0)) // artwork len
        ncm.append(maskedWav)

        let ncmURL = dir.appendingPathComponent("test.ncm")
        let decodedURL = dir.appendingPathComponent("decoded.wav")
        try ncm.write(to: ncmURL)
        try NCMDecoder.decode(ncmURL, into: decodedURL)
        XCTAssertEqual(try Data(contentsOf: decodedURL), rawWav)
    }

    func testTrackLibraryAndBrowserTransferServer() async throws {
        let dir = try makeTempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let library = try TrackLibrary(root: dir.appendingPathComponent("lib", isDirectory: true))

        let wavURL = dir.appendingPathComponent("Artist - Song.wav")
        _ = try writeStereoSineWAV(at: wavURL, seconds: 1.0)
        let lrcURL = dir.appendingPathComponent("Artist - Song.lrc")
        try Data("[00:00.50]Hello World\n".utf8).write(to: lrcURL)

        let server = try BrowserTransferServer(library: library, english: true, loopbackOnly: true) { _ in }
        defer { server.stop() }
        let baseURL = try XCTUnwrap(server.urlString)

        // GET /
        let (homeData, homeResp) = try await URLSession.shared.data(from: URL(string: baseURL + "/")!)
        XCTAssertEqual((homeResp as? HTTPURLResponse)?.statusCode, 200)
        XCTAssertTrue(String(data: homeData, encoding: .utf8)?.contains("King of Kge") == true)

        // POST /upload multipart
        let boundary = "----KareokeBoundary\(UUID().uuidString)"
        var body = Data()
        func appendPart(filename: String, payload: Data) {
            body.append(Data("--\(boundary)\r\n".utf8))
            body.append(Data("Content-Disposition: form-data; name=\"files\"; filename=\"\(filename)\"\r\n".utf8))
            body.append(Data("Content-Type: application/octet-stream\r\n\r\n".utf8))
            body.append(payload)
            body.append(Data("\r\n".utf8))
        }
        appendPart(filename: "Artist - Song.wav", payload: try Data(contentsOf: wavURL))
        appendPart(filename: "Artist - Song.lrc", payload: try Data(contentsOf: lrcURL))
        body.append(Data("--\(boundary)--\r\n".utf8))

        var request = URLRequest(url: URL(string: baseURL + "/upload")!)
        request.httpMethod = "POST"
        request.setValue("multipart/form-data; boundary=\"\(boundary)\"; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = body

        let (uploadData, uploadResp) = try await URLSession.shared.data(for: request)
        XCTAssertEqual((uploadResp as? HTTPURLResponse)?.statusCode, 200)
        let json = try XCTUnwrap(try JSONSerialization.jsonObject(with: uploadData) as? [String: Any])
        XCTAssertEqual(json["added"] as? Int, 1)

        // POST /upload with .ncm file staged as .part by BrowserTransferServer
        let ncmWav = dir.appendingPathComponent("ncm-src.wav")
        _ = try writeStereoSineWAV(at: ncmWav, seconds: 0.6, freq: 520.0)
        let ncmData = try makeSyntheticNCM(wrapping: try Data(contentsOf: ncmWav))
        var ncmBody = Data()
        ncmBody.append(Data("--\(boundary)\r\n".utf8))
        ncmBody.append(Data("Content-Disposition: form-data; name=\"files\"; filename=\"NCM Artist - NCM Song.ncm\"\r\n".utf8))
        ncmBody.append(Data("Content-Type: application/octet-stream\r\n\r\n".utf8))
        ncmBody.append(ncmData)
        ncmBody.append(Data("\r\n--\(boundary)--\r\n".utf8))

        var ncmRequest = URLRequest(url: URL(string: baseURL + "/upload")!)
        ncmRequest.httpMethod = "POST"
        ncmRequest.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        ncmRequest.httpBody = ncmBody

        let (ncmRespData, ncmResp) = try await URLSession.shared.data(for: ncmRequest)
        XCTAssertEqual((ncmResp as? HTTPURLResponse)?.statusCode, 200)
        let ncmJson = try XCTUnwrap(try JSONSerialization.jsonObject(with: ncmRespData) as? [String: Any])
        XCTAssertEqual(ncmJson["added"] as? Int, 1)

        // Reject cross-origin requests with 403
        var csrfRequest = URLRequest(url: URL(string: baseURL + "/library-models")!)
        csrfRequest.setValue("https://evil.com", forHTTPHeaderField: "Origin")
        let (_, csrfResp) = try await URLSession.shared.data(for: csrfRequest)
        XCTAssertEqual((csrfResp as? HTTPURLResponse)?.statusCode, 403)

        let songs = await library.list()
        XCTAssertEqual(songs.count, 2)
        let wavSong = try XCTUnwrap(songs.first { $0.title == "Song" })
        XCTAssertEqual(wavSong.artist, "Artist")
        XCTAssertNotNil(wavSong.lyrics)
        XCTAssertTrue(songs.contains { $0.title == "NCM Song" && $0.artist == "NCM Artist" })

        let storage = await library.storage()
        XCTAssertEqual(storage.trackCount, 2)
        XCTAssertGreaterThan(storage.original, 0)
    }

    private func makeSyntheticNCM(wrapping rawAudio: Data) throws -> Data {
        let rc4Key = Data("0123456789abcdef".utf8)
        let prefixedKey = Data("neteasecloudmusic".utf8) + rc4Key
        var encryptedKey = [UInt8](repeating: 0, count: prefixedKey.count + 16)
        var encLen = 0
        let core = Data("hzHRAmso5kInbaxW".utf8)
        let status = core.withUnsafeBytes { keyPtr in
            prefixedKey.withUnsafeBytes { inPtr in
                CCCrypt(
                    CCOperation(kCCEncrypt),
                    CCAlgorithm(kCCAlgorithmAES),
                    CCOptions(kCCOptionECBMode | kCCOptionPKCS7Padding),
                    keyPtr.baseAddress,
                    core.count,
                    nil,
                    inPtr.baseAddress,
                    prefixedKey.count,
                    &encryptedKey,
                    encryptedKey.count,
                    &encLen
                )
            }
        }
        XCTAssertEqual(status, CCCryptorStatus(kCCSuccess))
        let obfuscatedKey = Data(encryptedKey.prefix(encLen).map { $0 ^ 0x64 })

        var state = Array(0..<256)
        var j = 0
        for i in 0..<256 {
            j = (j + state[i] + Int(rc4Key[i % rc4Key.count])) & 255
            state.swapAt(i, j)
        }
        let mask = (0..<256).map { i -> UInt8 in
            let a = (i + 1) & 255
            let b = (a + state[a]) & 255
            return UInt8(state[(state[a] + state[b]) & 255])
        }
        var masked = rawAudio
        for i in masked.indices { masked[i] ^= mask[i & 255] }

        var ncm = Data("CTENFDAM\0\0".utf8)
        ncm.append(le32(UInt32(obfuscatedKey.count)))
        ncm.append(obfuscatedKey)
        ncm.append(le32(0))
        ncm.append(Data(repeating: 0, count: 5))
        ncm.append(le32(0))
        ncm.append(le32(0))
        ncm.append(masked)
        return ncm
    }

    func testPairingAddressParsingAndPinnedTLS() throws {
        let fingerprint = Data((0..<32).map { UInt8($0) })
        let ticket = Data((0..<24).map { UInt8($0 + 10) })
        let payload: [String: Any] = [
            "h": ["192.168.1.25"],
            "p": 54321,
            "f": fingerprint.pairingBase64,
            "t": ticket.pairingBase64
        ]
        let raw = try JSONSerialization.data(withJSONObject: payload)
        let qr = "K2." + raw.pairingBase64
        let parsed = try PairingAddress.parse(qr)
        XCTAssertEqual(parsed.hosts, ["192.168.1.25"])
        XCTAssertEqual(parsed.port, 54321)
        XCTAssertEqual(parsed.fingerprint, fingerprint)
        XCTAssertEqual(parsed.ticket, ticket.pairingBase64)

        XCTAssertThrowsError(try PairingAddress.parse("invalid"))
        let badPayload: [String: Any] = [
            "h": ["127.0.0.1"],
            "p": 54321,
            "f": fingerprint.pairingBase64,
            "t": ticket.pairingBase64
        ]
        let badQR = "K2." + (try JSONSerialization.data(withJSONObject: badPayload)).pairingBase64
        XCTAssertThrowsError(try PairingAddress.parse(badQR))
        let publicPayload: [String: Any] = [
            "h": ["8.8.8.8"],
            "p": 54321,
            "f": fingerprint.pairingBase64,
            "t": ticket.pairingBase64
        ]
        let publicQR = "K2." + (try JSONSerialization.data(withJSONObject: publicPayload)).pairingBase64
        XCTAssertThrowsError(try PairingAddress.parse(publicQR))
        let linkLocalPayload: [String: Any] = [
            "h": ["169.254.1.1"],
            "p": 54321,
            "f": fingerprint.pairingBase64,
            "t": ticket.pairingBase64
        ]
        let linkLocalQR = "K2." + (try JSONSerialization.data(withJSONObject: linkLocalPayload)).pairingBase64
        XCTAssertThrowsError(try PairingAddress.parse(linkLocalQR))
    }

    func testDevicePairingPinnedTLSHandshakeAndPoll() async throws {
        // Generate ephemeral self-signed EC P-256 certificate matching Mac PairingIdentity DER structure.
        let attributes = [
            kSecAttrKeyType: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeySizeInBits: 256
        ] as CFDictionary
        let key = try XCTUnwrap(SecKeyCreateRandomKey(attributes, nil))
        let pubKey = try XCTUnwrap(SecKeyCopyPublicKey(key))
        let point = try XCTUnwrap(SecKeyCopyExternalRepresentation(pubKey, nil) as Data?)

        func der(_ tag: UInt8, _ value: Data) -> Data {
            let size = value.count
            let len: [UInt8] = size < 128 ? [UInt8(size)] : (size < 256 ? [0x81, UInt8(size)] : [0x82, UInt8(size >> 8), UInt8(size & 0xff)])
            return Data([tag] + len) + value
        }
        let sigAlg = der(0x30, Data([0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x04, 0x03, 0x02]))
        let pubAlg = der(0x30, Data([0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07]))
        let cn = Data([0x06, 0x03, 0x55, 0x04, 0x03]) + der(0x0c, Data("KareokeTest".utf8))
        let subject = der(0x30, der(0x31, der(0x30, cn)))
        let fmt = DateFormatter()
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.timeZone = TimeZone(secondsFromGMT: 0)
        fmt.dateFormat = "yyyyMMddHHmmss'Z'"
        let d0 = der(0x18, Data(fmt.string(from: Date().addingTimeInterval(-3600)).utf8))
        let d1 = der(0x18, Data(fmt.string(from: Date().addingTimeInterval(3600)).utf8))
        let serial = Data([0x41, 0x01, 0x02, 0x03])
        let keyInfo = der(0x30, pubAlg + der(0x03, Data([0]) + point))
        let body = der(0x30, der(0x02, serial) + sigAlg + subject + der(0x30, d0 + d1) + subject + keyInfo)
        let sig = try XCTUnwrap(SecKeyCreateSignature(key, .ecdsaSignatureMessageX962SHA256, body as CFData, nil) as Data?)
        let certBytes = der(0x30, body + sigAlg + der(0x03, Data([0]) + sig))
        let cert = try XCTUnwrap(SecCertificateCreateWithData(nil, certBytes as CFData))
        let secId = try XCTUnwrap(SecIdentityCreate(nil, cert, key))
        let localIdentity = try XCTUnwrap(sec_identity_create(secId))
        let fingerprint = Data(SHA256.hash(data: certBytes))

        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv12)
        sec_protocol_options_set_local_identity(tls.securityProtocolOptions, localIdentity)
        let params = NWParameters(tls: tls, tcp: NWProtocolTCP.Options())
        let listener = try NWListener(using: params)
        let queue = DispatchQueue(label: "test.pairing.server")
        let readyPort = XCTestExpectation(description: "listener ready")
        let handshakeDone = XCTestExpectation(description: "client paired and polled")

        listener.stateUpdateHandler = { state in
            if case .ready = state { readyPort.fulfill() }
        }
        listener.newConnectionHandler = { conn in
            conn.start(queue: queue)
            conn.receive(minimumIncompleteLength: 4, maximumLength: 4) { lenData, _, _, _ in
                guard let lenData, lenData.count == 4 else { return }
                let len = PeerFraming.length(lenData)
                conn.receive(minimumIncompleteLength: len, maximumLength: len) { helloData, _, _, _ in
                    guard let helloData,
                          let hello = try? JSONSerialization.jsonObject(with: helloData) as? [String: Any],
                          hello["action"] as? String == "pair" else { return }
                    let resume = Data((0..<32).map { UInt8($0 + 1) }).pairingBase64
                    let reply = try! JSONSerialization.data(withJSONObject: ["status": "connected", "token": resume])
                    conn.send(content: PeerFraming.frame(reply), completion: .contentProcessed { _ in
                        let poll = try! JSONSerialization.data(withJSONObject: ["op": "poll"])
                        conn.send(content: PeerFraming.frame(poll, type: 1), completion: .contentProcessed { _ in
                            conn.receive(minimumIncompleteLength: 5, maximumLength: 5) { h, _, _, _ in
                                guard let h, h.first == 1 else { return }
                                let rlen = PeerFraming.length(h.dropFirst())
                                conn.receive(minimumIncompleteLength: rlen, maximumLength: rlen) { rdata, _, _, _ in
                                    if let rdata,
                                       let rjson = try? JSONSerialization.jsonObject(with: rdata) as? [String: Any],
                                       rjson["status"] as? String == "ok" {
                                        handshakeDone.fulfill()
                                    }
                                    conn.cancel()
                                }
                            }
                        })
                    })
                }
            }
        }
        listener.start(queue: queue)
        await fulfillment(of: [readyPort], timeout: 5.0)
        defer { listener.cancel() }

        let port = try XCTUnwrap(listener.port?.rawValue)
        let ticket = Data((0..<24).map { UInt8($0) })
        let conn = PeerClientConnection(testHost: "127.0.0.1", port: port, fingerprint: fingerprint, queue: DispatchQueue(label: "test.pairing.client"))
        try await conn.start()
        let greeting = try JSONSerialization.data(withJSONObject: [
            "action": "pair",
            "client": UUID().uuidString.lowercased(),
            "token": ticket.pairingBase64,
            "name": "iPhoneTest"
        ])
        try await conn.send(PeerFraming.frame(greeting))
        let lenBytes = try await conn.read(4)
        let replyLen = PeerFraming.length(lenBytes)
        let replyBytes = try await conn.read(replyLen)
        let replyObj = try XCTUnwrap(try JSONSerialization.jsonObject(with: replyBytes) as? [String: Any])
        XCTAssertEqual(replyObj["status"] as? String, "connected")

        let pollFrame = try await conn.read(5)
        let pollLen = PeerFraming.length(pollFrame.dropFirst())
        let pollBody = try await conn.read(pollLen)
        let pollObj = try XCTUnwrap(try JSONSerialization.jsonObject(with: pollBody) as? [String: Any])
        XCTAssertEqual(pollObj["op"] as? String, "poll")
        try await conn.send(PeerFraming.frame(JSONSerialization.data(withJSONObject: ["status": "ok"]), type: 1))
        await fulfillment(of: [handshakeDone], timeout: 5.0)
        conn.close()
    }

    func testPairingAddressFromBonjourAndPinHandshake() async throws {
        let fp = Data((0..<32).map { UInt8($0 + 3) })
        let parsed = try PairingAddress.fromBonjour(
            hostsCSV: "192.168.1.10, 10.0.0.5",
            portString: "55123",
            fingerprintB64: fp.pairingBase64,
            pin: "042918"
        )
        XCTAssertEqual(parsed.hosts, ["192.168.1.10", "10.0.0.5"])
        XCTAssertEqual(parsed.port, 55123)
        XCTAssertEqual(parsed.fingerprint, fp)
        XCTAssertEqual(parsed.ticket, "042918")
        XCTAssertTrue(parsed.isPin)

        XCTAssertThrowsError(try PairingAddress.fromBonjour(hostsCSV: "192.168.1.10", portString: "55123", fingerprintB64: fp.pairingBase64, pin: "12345"))
        XCTAssertThrowsError(try PairingAddress.fromBonjour(hostsCSV: "127.0.0.1", portString: "55123", fingerprintB64: fp.pairingBase64, pin: "042918"))

        // Ephemeral TLS listener enforcing 6-digit PIN handshake (`pair_pin`).
        let attributes = [
            kSecAttrKeyType: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeySizeInBits: 256
        ] as CFDictionary
        let key = try XCTUnwrap(SecKeyCreateRandomKey(attributes, nil))
        let pubKey = try XCTUnwrap(SecKeyCopyPublicKey(key))
        let point = try XCTUnwrap(SecKeyCopyExternalRepresentation(pubKey, nil) as Data?)

        func der(_ tag: UInt8, _ value: Data) -> Data {
            let size = value.count
            let len: [UInt8] = size < 128 ? [UInt8(size)] : (size < 256 ? [0x81, UInt8(size)] : [0x82, UInt8(size >> 8), UInt8(size & 0xff)])
            return Data([tag] + len) + value
        }
        let sigAlg = der(0x30, Data([0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x04, 0x03, 0x02]))
        let pubAlg = der(0x30, Data([0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07]))
        let cn = Data([0x06, 0x03, 0x55, 0x04, 0x03]) + der(0x0c, Data("KareokePinTest".utf8))
        let subject = der(0x30, der(0x31, der(0x30, cn)))
        let fmt = DateFormatter()
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.timeZone = TimeZone(secondsFromGMT: 0)
        fmt.dateFormat = "yyyyMMddHHmmss'Z'"
        let d0 = der(0x18, Data(fmt.string(from: Date().addingTimeInterval(-3600)).utf8))
        let d1 = der(0x18, Data(fmt.string(from: Date().addingTimeInterval(3600)).utf8))
        let serial = Data([0x41, 0x05, 0x06, 0x07])
        let keyInfo = der(0x30, pubAlg + der(0x03, Data([0]) + point))
        let body = der(0x30, der(0x02, serial) + sigAlg + subject + der(0x30, d0 + d1) + subject + keyInfo)
        let sig = try XCTUnwrap(SecKeyCreateSignature(key, .ecdsaSignatureMessageX962SHA256, body as CFData, nil) as Data?)
        let certBytes = der(0x30, body + sigAlg + der(0x03, Data([0]) + sig))
        let cert = try XCTUnwrap(SecCertificateCreateWithData(nil, certBytes as CFData))
        let secId = try XCTUnwrap(SecIdentityCreate(nil, cert, key))
        let localIdentity = try XCTUnwrap(sec_identity_create(secId))
        let fingerprint = Data(SHA256.hash(data: certBytes))

        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv12)
        sec_protocol_options_set_local_identity(tls.securityProtocolOptions, localIdentity)
        let listener = try NWListener(using: NWParameters(tls: tls, tcp: NWProtocolTCP.Options()))
        let queue = DispatchQueue(label: "test.pin.server")
        let ready = XCTestExpectation(description: "pin server ready")
        listener.stateUpdateHandler = { state in
            if case .ready = state { ready.fulfill() }
        }
        let expectedPin = "739201"
        listener.newConnectionHandler = { conn in
            conn.start(queue: queue)
            conn.receive(minimumIncompleteLength: 4, maximumLength: 4) { lenData, _, _, _ in
                guard let lenData, lenData.count == 4 else { return }
                let len = PeerFraming.length(lenData)
                conn.receive(minimumIncompleteLength: len, maximumLength: len) { helloData, _, _, _ in
                    guard let helloData,
                          let hello = try? JSONSerialization.jsonObject(with: helloData) as? [String: Any],
                          hello["action"] as? String == "pair_pin",
                          let supplied = hello["token"] as? String else { return }
                    let replyObj: [String: Any]
                    if supplied == expectedPin {
                        let resume = Data((0..<32).map { UInt8($0 + 9) }).pairingBase64
                        replyObj = ["status": "connected", "token": resume]
                    } else {
                        replyObj = ["status": "rejected"]
                    }
                    let reply = try! JSONSerialization.data(withJSONObject: replyObj)
                    conn.send(content: PeerFraming.frame(reply), completion: .contentProcessed { _ in
                        conn.cancel()
                    })
                }
            }
        }
        listener.start(queue: queue)
        await fulfillment(of: [ready], timeout: 5.0)
        defer { listener.cancel() }

        let port = try XCTUnwrap(listener.port?.rawValue)

        // Wrong PIN rejected
        let wrongConn = PeerClientConnection(testHost: "127.0.0.1", port: port, fingerprint: fingerprint, queue: DispatchQueue(label: "test.pin.client1"))
        try await wrongConn.start()
        let wrongGreeting = try JSONSerialization.data(withJSONObject: [
            "action": "pair_pin",
            "client": UUID().uuidString.lowercased(),
            "token": "000000",
            "name": "iPhoneTest"
        ])
        try await wrongConn.send(PeerFraming.frame(wrongGreeting))
        let wrongLen = PeerFraming.length(try await wrongConn.read(4))
        let wrongData = try await wrongConn.read(wrongLen)
        let wrongReply = try XCTUnwrap(try JSONSerialization.jsonObject(with: wrongData) as? [String: Any])
        XCTAssertEqual(wrongReply["status"] as? String, "rejected")
        wrongConn.close()

        // Valid PIN accepted with resume token
        let goodConn = PeerClientConnection(testHost: "127.0.0.1", port: port, fingerprint: fingerprint, queue: DispatchQueue(label: "test.pin.client2"))
        try await goodConn.start()
        let goodGreeting = try JSONSerialization.data(withJSONObject: [
            "action": "pair_pin",
            "client": UUID().uuidString.lowercased(),
            "token": expectedPin,
            "name": "iPhoneTest"
        ])
        try await goodConn.send(PeerFraming.frame(goodGreeting))
        let goodLen = PeerFraming.length(try await goodConn.read(4))
        let goodData = try await goodConn.read(goodLen)
        let goodReply = try XCTUnwrap(try JSONSerialization.jsonObject(with: goodData) as? [String: Any])
        XCTAssertEqual(goodReply["status"] as? String, "connected")
        let token = try XCTUnwrap(goodReply["token"] as? String)
        XCTAssertEqual(Data(pairingBase64: token)?.count, 32)
        goodConn.close()
    }

    func testAppUpdaterVersionAndReleaseParsing() throws {
        XCTAssertTrue(AppUpdater.isNewerVersion("v1.4.0", than: "1.3.0"))
        XCTAssertTrue(AppUpdater.isNewerVersion("1.4.1", than: "1.4.0"))
        XCTAssertFalse(AppUpdater.isNewerVersion("v1.4.0", than: "1.4.0"))
        XCTAssertFalse(AppUpdater.isNewerVersion("1.3.9", than: "1.4.0"))

        let sums = """
        \(String(repeating: "a", count: 64))  KingOfKge-1.4.0-android.apk
        \(String(repeating: "b", count: 64))  KingOfKge-1.4.0-ios-unsigned.ipa
        """
        XCTAssertEqual(
            AppUpdater.parseSha256Sum(sums, filename: "KingOfKge-1.4.0-ios-unsigned.ipa"),
            String(repeating: "b", count: 64)
        )
        XCTAssertNil(AppUpdater.parseSha256Sum(sums, filename: "missing.ipa"))

        let payload: [String: Any] = [
            "tag_name": "v1.4.0",
            "html_url": "https://evil.com/fake-release",
            "body": "Release notes here",
            "assets": [
                [
                    "name": "KingOfKge-1.4.0-ios-unsigned.ipa",
                    "size": 123456,
                    "browser_download_url": "https://github.com/ryotakx/king-of-kge/releases/download/v1.4.0/KingOfKge-1.4.0-ios-unsigned.ipa"
                ],
                [
                    "name": "evil.ipa",
                    "size": 999,
                    "browser_download_url": "https://evil.com/evil.ipa"
                ],
                [
                    "name": "SHA256SUMS.txt",
                    "size": 256,
                    "browser_download_url": "https://github.com/ryotakx/king-of-kge/releases/download/v1.4.0/SHA256SUMS.txt"
                ]
            ]
        ]
        let data = try JSONSerialization.data(withJSONObject: payload)
        let info = try AppUpdater.parseReleasePayload(data)
        XCTAssertEqual(info.version, "1.4.0")
        XCTAssertEqual(info.htmlURL, AppUpdater.fallbackReleasePage)
        XCTAssertEqual(info.assetName, "KingOfKge-1.4.0-ios-unsigned.ipa")
        XCTAssertEqual(info.assetSize, 123456)
        XCTAssertNotNil(info.sha256URL)
    }

    func testJapaneseDetectionMatchingAndRomajiAlignment() throws {
        let jp = """
        [00:00.00] 作词 : 米津玄師
        [00:01.00]夢ならばどれほどよかったでしょう
        [00:06.00]未だにあなたのことを夢にみる
        [00:12.00]忘れた物を取りに帰るように
        """
        XCTAssertTrue(JapaneseDetector.isJapaneseLyrics(jp))

        let cn = """
        [00:01.00]我的世界里の一点星光
        [00:05.00]还没有来得及告别
        [00:10.00]转身却走过春秋冬夏
        """
        XCTAssertFalse(JapaneseDetector.isJapaneseLyrics(cn))

        XCTAssertFalse(LyricsFetcher.isSearchableTitle("Track 01"))
        XCTAssertTrue(LyricsFetcher.scoreCandidate(
            localTitle: "Lemon", localArtist: "米津玄師", localDurationSec: 256,
            candTitle: "Lemon", candArtist: "米津玄師", candDurationSec: 256.5
        ) > 0)
        XCTAssertTrue(LyricsFetcher.scoreCandidate(
            localTitle: "Lemon", localArtist: "米津玄師", localDurationSec: 256,
            candTitle: "Lemon (Live)", candArtist: "米津玄師", candDurationSec: 256
        ) < 0)
        XCTAssertTrue(LyricsFetcher.scoreCandidate(
            localTitle: "晴天", localArtist: "周杰伦", localDurationSec: 269,
            candTitle: "晴天", candArtist: "某翻唱", candDurationSec: 269
        ) < 0)

        let local = Lyrics.parseText("""
        [00:15.00]真っ白な心に惹かれ
        [00:22.70]真実をさまよえば
        [00:30.40]真っ黒なところはぶち抜かれ
        [00:38.20]真新しい風に抱かれた
        """).lines()
        let neLrc = """
        [00:15.042]真っ白な⼼に惹かれ
        [00:22.763]真実をさまよえば
        [00:30.463]真っ⿊なところはぶち抜かれ
        [00:38.219]真新しい風にまた抱かれた
        """
        let neRoma = """
        [00:15.042] ma sshi ro na ko ko ro ni hi ka re
        [00:22.763] shi nn ji tsu wo sa ma yo e ba
        [00:30.463] ma kku ro na to ko ro wa bu chi nu ka re
        [00:38.219] ma a ta ra shi i ka ze ni ma ta da ka re ta
        """
        let aligned = RomajiAligner.align(localLines: local, neteaseLrc: neLrc, neteaseRomalrc: neRoma)
        XCTAssertEqual(aligned.count, 4)
        XCTAssertEqual(aligned["真っ白な心に惹かれ"], "ma sshi ro na ko ko ro ni hi ka re")
        XCTAssertEqual(aligned["真っ黒なところはぶち抜かれ"], "ma kku ro na to ko ro wa bu chi nu ka re")
        XCTAssertEqual(aligned["真新しい風に抱かれた"], "ma a ta ra shi i ka ze ni ma ta da ka re ta")

        let cleanLrc = """
        [00:02.67]夢ならばどれほどよかったでしょう
        [00:07.88]未だにあなたのことを夢にみる
        [00:13.21]忘れた物を取りに帰るように
        [00:18.55]古びた思い出の埃を払う
        """
        XCTAssertFalse(LyricsFetcher.looksBilingualOrNoisyLyrics(cleanLrc))

        let bilingualDupTs = """
        [00:02.67]夢ならばどれほどよかったでしょう
        [00:02.67]Nếu tất cả chỉ là một giấc mơ thì thật tốt biết bao
        [00:07.88]未だにあなたのことを夢にみる
        [00:07.88]Cho đến bây giờ tôi vẫn thấy hình bóng của em
        """
        XCTAssertTrue(LyricsFetcher.looksBilingualOrNoisyLyrics(bilingualDupTs))
    }

    func testRomajiStoreLifecycleAndPeerSyncValidation() async throws {
        let dir = try makeTempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let library = try TrackLibrary(root: dir.appendingPathComponent("lib", isDirectory: true))

        let wavURL = dir.appendingPathComponent("米津玄師 - Lemon.wav")
        _ = try writeStereoSineWAV(at: wavURL, seconds: 1.0)
        let lrcURL = dir.appendingPathComponent("米津玄師 - Lemon.lrc")
        try Data("[00:01.00]夢ならばどれほどよかったでしょう\n[00:05.00]未だにあなたのことを夢にみる\n[00:09.00]忘れた物を取りに帰るように\n".utf8).write(to: lrcURL)

        let res = try await library.addFiles([wavURL, lrcURL])
        XCTAssertEqual(res.added, 1)
        let songID = try XCTUnwrap(res.importedSongIDs.first)

        let savedOK = try await library.saveAutoRomaji([
            "夢ならばどれほどよかったでしょう": "yu me na ra ba",
            "未だにあなたのことを夢にみる": "i ma da ni",
            "忘れた物を取りに帰るように": "wa su re ta mo no wo"
        ], source: "netease", for: songID)
        XCTAssertTrue(savedOK)
        let romajiDir = await library.romajiDirectory
        XCTAssertTrue(RomajiStore.exists(for: songID, in: romajiDir))

        let snapshot = try await library.peerSnapshot()
        XCTAssertEqual(snapshot.count, 1)
        XCTAssertNotNil(snapshot[0].track.romaji)
        XCTAssertNotNil(snapshot[0].romajiFile)

        // Replacing lyrics clears stale romaji
        let cnLrcURL = dir.appendingPathComponent("replace.lrc")
        try Data("[00:01.00]新歌词\n".utf8).write(to: cnLrcURL)
        try await library.importLyrics(cnLrcURL, song: songID, replace: true)
        XCTAssertFalse(RomajiStore.exists(for: songID, in: romajiDir))

        // Invalid peer romaji bytes rejected
        XCTAssertThrowsError(try RomajiStore.saveValidatedPeerData(Data("{\"version\":2}".utf8), for: songID, in: romajiDir))

        // Delete lyrics clears lyrics + romaji while keeping audio intact
        try await library.deleteLyrics(songID)
        let afterDelete = await library.song(songID)
        XCTAssertNil(afterDelete?.lyrics)
        XCTAssertFalse(RomajiStore.exists(for: songID, in: romajiDir))
        let prepared = try await library.prepare(songID)
        XCTAssertEqual(prepared.song.id, songID)
    }

    private func writeStereoPCMFLAC(at url: URL, sampleRate: Int = 44_100, frames: Int, sampleAt: (Int) -> Float) throws {
        let format = try XCTUnwrap(AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: Double(sampleRate), channels: 2, interleaved: true))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(frames)))
        buffer.frameLength = AVAudioFrameCount(frames)
        let data = try XCTUnwrap(buffer.int16ChannelData?[0])
        for i in 0..<frames {
            let clamped = max(-1.0, min(1.0, Double(sampleAt(i))))
            let s = Int16((clamped * 32767.0).rounded())
            data[i * 2] = s
            data[i * 2 + 1] = s
        }
        let settings: [String: Any] = [
            AVFormatIDKey: kAudioFormatFLAC,
            AVSampleRateKey: Double(sampleRate),
            AVNumberOfChannelsKey: 2,
            AVEncoderBitDepthHintKey: 16
        ]
        let file = try AVAudioFile(forWriting: url, settings: settings, commonFormat: .pcmFormatInt16, interleaved: true)
        try file.write(from: buffer)
    }

    private func goertzelAmplitude(_ samples: ArraySlice<Float>, sampleRate: Double, freq: Double) -> Double {
        let n = Double(samples.count)
        let omega = 2.0 * Double.pi * freq / sampleRate
        let coeff = 2.0 * cos(omega)
        var s0 = 0.0
        var s1 = 0.0
        var s2 = 0.0
        for x in samples {
            s0 = Double(x) + coeff * s1 - s2
            s2 = s1
            s1 = s0
        }
        let magSq = s1 * s1 + s2 * s2 - s1 * s2 * coeff
        return (2.0 * sqrt(max(0.0, magSq))) / max(1.0, n)
    }

    func testVocalSoloAdaptiveCancellationAndLivePitchSpeed() throws {
        let dir = try makeTempDir()
        defer { try? FileManager.default.removeItem(at: dir) }

        let sampleRate = 44_100
        let totalFrames = sampleRate // 1.0s
        let vocalFreq = 880.0
        let backingFreq = 220.0
        let vocalAmp = 0.35
        let backingAmp = 0.45

        let origURL = dir.appendingPathComponent("mix.wav")
        do {
            let dataBytes = totalFrames * 4
            var pcm = Data(capacity: 44 + dataBytes)
            pcm.append(contentsOf: "RIFF".utf8)
            pcm.append(le32(UInt32(36 + dataBytes)))
            pcm.append(contentsOf: "WAVE".utf8)
            pcm.append(contentsOf: "fmt ".utf8)
            pcm.append(le32(16))
            pcm.append(le16(1))
            pcm.append(le16(2))
            pcm.append(le32(UInt32(sampleRate)))
            pcm.append(le32(UInt32(sampleRate * 4)))
            pcm.append(le16(4))
            pcm.append(le16(16))
            pcm.append(contentsOf: "data".utf8)
            pcm.append(le32(UInt32(dataBytes)))
            for i in 0..<totalFrames {
                let t = Double(i) / Double(sampleRate)
                let val = vocalAmp * sin(2.0 * Double.pi * vocalFreq * t) +
                          backingAmp * sin(2.0 * Double.pi * backingFreq * t)
                let s = Int16(max(-32767.0, min(32767.0, val * 32767.0)))
                pcm.append(le16(UInt16(bitPattern: s)))
                pcm.append(le16(UInt16(bitPattern: s)))
            }
            try pcm.write(to: origURL)
        }

        for (label, scale) in [("unity", 1.0), ("attenuated_068", 0.68)] {
            let backingURL = dir.appendingPathComponent("backing_\(label).flac")
            try writeStereoPCMFLAC(at: backingURL, sampleRate: sampleRate, frames: totalFrames) { i in
                let t = Double(i) / Double(sampleRate)
                return Float(scale * backingAmp * sin(2.0 * Double.pi * backingFreq * t))
            }

            var info = KAudioInfo()
            guard let engine = kAudioOpen(origURL.path, &info) else {
                XCTFail("Failed to open composite WAV")
                return
            }
            defer { kAudioClose(engine) }
            XCTAssertTrue(kAudioAttach(engine, backingURL.path))
            XCTAssertTrue(kAudioConfigure(engine, 0, UInt64(totalFrames), 0.0, 1.0))
            kAudioSetVocalSolo(engine, true)

            var out = [Float]()
            out.reserveCapacity(totalFrames * 2)
            var block = [Float](repeating: 0, count: 1024)
            while true {
                let n = kAudioRender(engine, &block)
                if n <= 0 { break }
                out.append(contentsOf: block.prefix(Int(n) * 2))
            }
            XCTAssertGreaterThanOrEqual(out.count, 30_000 * 2)
            // Extract left channel after estimator & fade settle (~0.25s..0.75s)
            var left = [Float]()
            for idx in stride(from: 11_025 * 2, to: 33_075 * 2, by: 2) {
                left.append(out[idx])
            }
            let residualBacking = goertzelAmplitude(left[...], sampleRate: Double(sampleRate), freq: backingFreq)
            let keptVocal = goertzelAmplitude(left[...], sampleRate: Double(sampleRate), freq: vocalFreq)
            XCTAssertLessThan(residualBacking, 0.05, "\(label) backing energy should be suppressed, got \(residualBacking)")
            XCTAssertGreaterThan(keptVocal, 0.22, "\(label) vocal energy should remain, got \(keptVocal)")
        }

        // Verify live pitch & speed switching mid-stream + parameter bounds check
        var info = KAudioInfo()
        guard let engine = kAudioOpen(origURL.path, &info) else {
            XCTFail("Failed to reopen WAV")
            return
        }
        defer { kAudioClose(engine) }
        XCTAssertTrue(kAudioConfigure(engine, 0, UInt64(totalFrames), 0.0, 1.0))
        var block = [Float](repeating: 0, count: 1024)
        XCTAssertGreaterThan(kAudioRender(engine, &block), 0)
        XCTAssertTrue(kAudioSetPitchAndSpeed(engine, 2.0, 0.85))
        XCTAssertFalse(kAudioSetPitchAndSpeed(engine, 9.0, 1.0))
        XCTAssertFalse(kAudioSetPitchAndSpeed(engine, 0.0, 2.0))
        XCTAssertGreaterThan(kAudioRender(engine, &block), 0)
    }

    @MainActor
    func testIdleTimerCoordinatorReferenceMergingAndPlaybackEndMode() {
        IdleTimerCoordinator.shared.set(.practicePlayback, active: false)
        IdleTimerCoordinator.shared.set(.deviceTransfer, active: false)
        XCTAssertFalse(IdleTimerCoordinator.shared.isKeepAwakeActive)

        IdleTimerCoordinator.shared.set(.practicePlayback, active: true)
        IdleTimerCoordinator.shared.set(.deviceTransfer, active: true)
        XCTAssertTrue(IdleTimerCoordinator.shared.isKeepAwakeActive)

        // Stopping device transfer must NOT disable screen-awake while practice is playing.
        IdleTimerCoordinator.shared.set(.deviceTransfer, active: false)
        XCTAssertTrue(IdleTimerCoordinator.shared.isKeepAwakeActive)
        XCTAssertEqual(IdleTimerCoordinator.shared.activeReasons, [.practicePlayback])

        IdleTimerCoordinator.shared.set(.practicePlayback, active: false)
        XCTAssertFalse(IdleTimerCoordinator.shared.isKeepAwakeActive)

        var mode = PlaybackEndMode.stop
        mode = mode.next
        XCTAssertEqual(mode, .repeatOne)
        mode = mode.next
        XCTAssertEqual(mode, .sequence)
        mode = mode.next
        XCTAssertEqual(mode, .stop)

        // Guard against writing mix/vocalSolo when no track / accompaniment is loaded.
        let playback = Playback()
        playback.mix(0.75)
        playback.vocalSolo(true)
        XCTAssertEqual(playback.practice.mix, 0.0)
        XCTAssertFalse(playback.practice.vocalSolo)
    }
}
