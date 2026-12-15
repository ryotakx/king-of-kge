import CryptoKit
import Foundation
import KareokeCore
import Network
import Observation
import Security
import UIKit

struct PairingAddress: Equatable, Sendable {
    let hosts: [String]
    let port: UInt16
    let fingerprint: Data
    let ticket: String
    let fingerprintID: String
    let isPin: Bool

    init(hosts: [String], port: UInt16, fingerprint: Data, ticket: String, fingerprintID: String, isPin: Bool = false) {
        self.hosts = hosts
        self.port = port
        self.fingerprint = fingerprint
        self.ticket = ticket
        self.fingerprintID = fingerprintID
        self.isPin = isPin
    }

    static func parse(_ code: String) throws -> PairingAddress {
        guard code.hasPrefix("K2."), code.count <= 1024 else {
            throw LibraryError("Invalid QR code")
        }
        guard let decoded = Data(pairingBase64: String(code.dropFirst(3))) else {
            throw LibraryError("Invalid QR base64")
        }
        struct Payload: Decodable {
            let h: [String]
            let p: Int
            let f: String
            let t: String
        }
        let value = try JSONDecoder().decode(Payload.self, from: decoded)
        guard let ticketData = Data(pairingBase64: value.t), ticketData.count == 24 else {
            throw LibraryError("Invalid QR fields")
        }
        let validated = try validate(hosts: value.h, port: value.p, fingerprintB64: value.f)
        return PairingAddress(
            hosts: validated.hosts,
            port: validated.port,
            fingerprint: validated.fingerprint,
            ticket: value.t,
            fingerprintID: value.f,
            isPin: false
        )
    }

    static func fromBonjour(hostsCSV: String, portString: String, fingerprintB64: String, pin: String) throws -> PairingAddress {
        let digits = pin.filter(\.isNumber)
        guard digits.count == 6, pin.allSatisfy(\.isNumber) else {
            throw LibraryError("Invalid pairing PIN")
        }
        guard let port = Int(portString.trimmingCharacters(in: .whitespacesAndNewlines)) else {
            throw LibraryError("Invalid port")
        }
        let hosts = hostsCSV
            .split(separator: ",")
            .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        let validated = try validate(hosts: hosts, port: port, fingerprintB64: fingerprintB64)
        return PairingAddress(
            hosts: validated.hosts,
            port: validated.port,
            fingerprint: validated.fingerprint,
            ticket: digits,
            fingerprintID: fingerprintB64,
            isPin: true
        )
    }

    private static func validate(hosts: [String], port: Int, fingerprintB64: String) throws -> (hosts: [String], port: UInt16, fingerprint: Data) {
        guard (1...6).contains(hosts.count), (1...65535).contains(port),
              let pin = Data(pairingBase64: fingerprintB64), pin.count == 32 else {
            throw LibraryError("Invalid QR fields")
        }
        for host in hosts {
            let parts = host.split(separator: ".", omittingEmptySubsequences: false)
            guard parts.count == 4 else { throw LibraryError("Invalid IP") }
            let nums = parts.compactMap { part -> Int? in
                guard !part.isEmpty, part.count <= 3, let num = Int(part), (0...255).contains(num) else { return nil }
                return num
            }
            guard nums.count == 4 else { throw LibraryError("Invalid IP") }
            let isPrivateLan = nums[0] == 10
                || (nums[0] == 172 && (16...31).contains(nums[1]))
                || (nums[0] == 192 && nums[1] == 168)
            if !isPrivateLan {
                throw LibraryError("Invalid LAN address")
            }
        }
        return (hosts, UInt16(port), pin)
    }
}

/// Sequential TLS client connection with certificate SHA-256 fingerprint pinning.
final class PeerClientConnection: @unchecked Sendable {
    private let connection: NWConnection
    private let queue: DispatchQueue
    private var pending: (id: UUID, result: CheckedContinuation<Data, Error>)?
    private var terminal: Error?

    init(host: String, port: UInt16, fingerprint: Data, queue: DispatchQueue) {
        self.queue = queue
        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv12)
        sec_protocol_options_set_verify_block(tls.securityProtocolOptions, { _, trust, complete in
            let secTrust = sec_trust_copy_ref(trust).takeRetainedValue()
            guard let chain = SecTrustCopyCertificateChain(secTrust) as? [SecCertificate],
                  let leaf = chain.first else {
                complete(false)
                return
            }
            let der = SecCertificateCopyData(leaf) as Data
            let digest = Data(SHA256.hash(data: der))
            let ok = digest.count == fingerprint.count &&
                zip(digest, fingerprint).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
            complete(ok)
        }, queue)
        let tcp = NWProtocolTCP.Options()
        tcp.connectionTimeout = 4
        tcp.enableKeepalive = true
        let params = NWParameters(tls: tls, tcp: tcp)
        #if !targetEnvironment(simulator)
        params.requiredInterfaceType = .wifi
        #endif
        self.connection = NWConnection(
            host: NWEndpoint.Host(host),
            port: NWEndpoint.Port(rawValue: port)!,
            using: params
        )
    }

    /// Loopback / local testing initializer allowing non-Wi-Fi interfaces (e.g. simulator localhost tests).
    init(testHost: String, port: UInt16, fingerprint: Data, queue: DispatchQueue) {
        self.queue = queue
        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv12)
        sec_protocol_options_set_verify_block(tls.securityProtocolOptions, { _, trust, complete in
            let secTrust = sec_trust_copy_ref(trust).takeRetainedValue()
            guard let chain = SecTrustCopyCertificateChain(secTrust) as? [SecCertificate],
                  let leaf = chain.first else {
                complete(false)
                return
            }
            let der = SecCertificateCopyData(leaf) as Data
            let digest = Data(SHA256.hash(data: der))
            let ok = digest.count == fingerprint.count &&
                zip(digest, fingerprint).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
            complete(ok)
        }, queue)
        let tcp = NWProtocolTCP.Options()
        tcp.connectionTimeout = 4
        let params = NWParameters(tls: tls, tcp: tcp)
        self.connection = NWConnection(
            host: NWEndpoint.Host(testHost),
            port: NWEndpoint.Port(rawValue: port)!,
            using: params
        )
    }

    func start() async throws {
        _ = try await operation(timeout: 6) { [self] id in
            self.connection.stateUpdateHandler = { [weak self] state in
                guard let self else { return }
                switch state {
                case .ready: self.finish(id, .success(Data()))
                case .failed(let error), .waiting(let error): self.stop(error)
                case .cancelled: self.stop(CancellationError())
                default: break
                }
            }
            self.connection.start(queue: self.queue)
        }
    }

    func send(_ data: Data, timeout: Double = 15) async throws {
        _ = try await operation(timeout: timeout) { id in
            self.connection.send(content: data, completion: .contentProcessed { error in
                if let error { self.stop(error) }
                else { self.finish(id, .success(Data())) }
            })
        }
    }

    func read(_ count: Int, timeout: Double = 60) async throws -> Data {
        try await operation(timeout: timeout) { id in
            self.connection.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, error in
                if let error { self.stop(error) }
                else if let data, data.count == count { self.finish(id, .success(data)) }
                else { self.stop(LibraryError(LBG("pairing.err.mac_closed"))) }
            }
        }
    }

    func close() {
        queue.async { self.stop(CancellationError()) }
    }

    private func operation(timeout: Double, action: @escaping @Sendable (UUID) -> Void) async throws -> Data {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { result in
                self.queue.async { [self] in
                    if let error = self.terminal { result.resume(throwing: error); return }
                    guard self.pending == nil else {
                        result.resume(throwing: LibraryError(LBG("pairing.err.busy")))
                        return
                    }
                    let id = UUID()
                    self.pending = (id, result)
                    action(id)
                    self.queue.asyncAfter(deadline: .now() + timeout) { [weak self] in
                        guard let self, self.pending?.id == id else { return }
                        self.stop(LibraryError(LBG("pairing.err.timeout")))
                    }
                }
            }
        } onCancel: { self.close() }
    }

    private func finish(_ id: UUID, _ result: Result<Data, Error>) {
        guard let operation = pending, operation.id == id else { return }
        pending = nil
        operation.result.resume(with: result)
    }

    private func stop(_ error: Error) {
        guard terminal == nil else { return }
        terminal = error
        connection.stateUpdateHandler = nil
        connection.cancel()
        if let operation = pending {
            finish(operation.id, .failure(error))
        }
    }
}

@MainActor @Observable final class DevicePairingClient {
    enum Phase: Equatable {
        case idle, connecting, connected, reconnecting
    }

    private(set) var phase: Phase = .idle
    private(set) var busy = false
    private(set) var message = ""
    private(set) var isTransferring = false

    @ObservationIgnored private let queue = DispatchQueue(label: "io.github.ryotakx.kingofkge.ios.device-pairing")
    @ObservationIgnored private var sessionTask: Task<Void, Never>?
    @ObservationIgnored private var activeConnection: PeerClientConnection?
    @ObservationIgnored private var sendRequested = false
    @ObservationIgnored private var disconnectRequested = false
    @ObservationIgnored private var library: TrackLibrary?
    @ObservationIgnored private var onLibraryChanged: (@MainActor () async -> Void)?
    @ObservationIgnored private var onTransferStateChanged: (@MainActor (Bool) -> Void)?
    @ObservationIgnored private var bgTaskID: UIBackgroundTaskIdentifier = .invalid

    func configure(library: TrackLibrary?,
                   onLibraryChanged: @escaping @MainActor () async -> Void,
                   onTransferStateChanged: @escaping @MainActor (Bool) -> Void) {
        self.library = library
        self.onLibraryChanged = onLibraryChanged
        self.onTransferStateChanged = onTransferStateChanged
    }

    func connect(qrCode: String, allowAnyInterface: Bool = false) {
        connect(code: qrCode, allowAnyInterface: allowAnyInterface)
    }

    func connect(code: String, allowAnyInterface: Bool = false) {
        let trimmed = code.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasPrefix("K2.") {
            let address: PairingAddress
            do {
                address = try PairingAddress.parse(trimmed)
            } catch {
                if phase == .idle {
                    message = L("pairing.failed_rescan")
                }
                return
            }
            stopSessionInternal()
            disconnectRequested = false
            sendRequested = false
            busy = false
            phase = .connecting
            message = ""
            sessionTask = Task { [weak self] in
                await self?.runSession(addresses: [address], allowAnyInterface: allowAnyInterface)
            }
            return
        }

        let digits = trimmed.filter(\.isNumber)
        guard digits.count == 6,
              trimmed.allSatisfy({ $0.isNumber || $0.isWhitespace || $0 == "-" }) else {
            if phase == .idle {
                message = L("pairing.pin_invalid")
            }
            return
        }

        stopSessionInternal()
        disconnectRequested = false
        sendRequested = false
        busy = false
        phase = .connecting
        message = L("pairing.searching_mac")
        sessionTask = Task { [weak self] in
            guard let self else { return }
            let targets = await self.discoverPairingTargets(pin: digits)
            guard !Task.isCancelled, !self.disconnectRequested else { return }
            guard !targets.isEmpty else {
                self.resetToIdle(message: L("pairing.mac_not_found"))
                return
            }
            self.message = ""
            await self.runSession(addresses: targets, allowAnyInterface: allowAnyInterface)
        }
    }

    private func discoverPairingTargets(pin: String, timeout: Double = 5.0) async -> [PairingAddress] {
        let q = self.queue
        let params = NWParameters()
        params.includePeerToPeer = false
        let browser = NWBrowser(for: .bonjourWithTXTRecord(type: "_kareoke-sync._tcp", domain: nil), using: params)
        final class DiscoveryState: @unchecked Sendable {
            var targets: [String: PairingAddress] = [:]
            var finished = false
            var graceScheduled = false
            var continuation: CheckedContinuation<[PairingAddress], Never>?

            func complete(browser: NWBrowser) {
                guard !finished else { return }
                finished = true
                browser.stateUpdateHandler = nil
                browser.browseResultsChangedHandler = nil
                browser.cancel()
                continuation?.resume(returning: Array(targets.values))
                continuation = nil
            }
        }
        let state = DiscoveryState()
        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                q.async {
                    if Task.isCancelled {
                        continuation.resume(returning: [])
                        return
                    }
                    state.continuation = continuation
                    browser.browseResultsChangedHandler = { results, _ in
                        guard !state.finished else { return }
                        for result in results {
                            guard case .bonjour(let txt) = result.metadata,
                                  let f = txt["f"],
                                  let h = txt["h"],
                                  let p = txt["p"],
                                  let addr = try? PairingAddress.fromBonjour(hostsCSV: h, portString: p, fingerprintB64: f, pin: pin) else {
                                continue
                            }
                            state.targets[addr.fingerprintID] = addr
                        }
                        if !state.targets.isEmpty && !state.graceScheduled {
                            state.graceScheduled = true
                            q.asyncAfter(deadline: .now() + 0.35) {
                                state.complete(browser: browser)
                            }
                        }
                    }
                    browser.stateUpdateHandler = { bwState in
                        if case .failed = bwState {
                            state.complete(browser: browser)
                        }
                    }
                    browser.start(queue: q)
                    q.asyncAfter(deadline: .now() + timeout) {
                        state.complete(browser: browser)
                    }
                }
            }
        } onCancel: {
            q.async {
                state.complete(browser: browser)
            }
        }
    }

    func sendLibrary() {
        guard phase == .connected, !busy, !sendRequested, !disconnectRequested else { return }
        sendRequested = true
        busy = true
        message = L("pairing.preparing_send")
    }

    func disconnect() {
        guard phase != .idle else { return }
        if phase == .connected && !busy && !disconnectRequested {
            disconnectRequested = true
            busy = true
            message = L("pairing.disconnecting")
        } else {
            stopSessionInternal()
            resetToIdle(message: "")
        }
    }

    private func stopSessionInternal() {
        sessionTask?.cancel()
        sessionTask = nil
        activeConnection?.close()
        activeConnection = nil
        setTransferActive(false)
    }

    private func resetToIdle(message: String) {
        phase = .idle
        busy = false
        sendRequested = false
        disconnectRequested = false
        self.message = message
        setTransferActive(false)
    }

    private func setTransferActive(_ active: Bool) {
        guard isTransferring != active else { return }
        isTransferring = active
        IdleTimerCoordinator.shared.set(.deviceTransfer, active: active)
        if active {
            if bgTaskID == .invalid {
                bgTaskID = UIApplication.shared.beginBackgroundTask(withName: "KareokePeerSync") { [weak self] in
                    Task { @MainActor in
                        guard let self, self.bgTaskID != .invalid else { return }
                        UIApplication.shared.endBackgroundTask(self.bgTaskID)
                        self.bgTaskID = .invalid
                    }
                }
            }
        } else if bgTaskID != .invalid {
            UIApplication.shared.endBackgroundTask(bgTaskID)
            bgTaskID = .invalid
        }
        onTransferStateChanged?(active)
    }

    private func runSession(addresses: [PairingAddress], allowAnyInterface: Bool) async {
        let clientID = UUID().uuidString.lowercased()
        var resumeToken: String?
        var lockedAddress: PairingAddress?
        var preferredHost: String?
        var wasConnected = false

        while !Task.isCancelled && !disconnectRequested {
            let candidates = lockedAddress.map { [$0] } ?? addresses
            var rejected = false

            candidateLoop: for address in candidates {
                var hosts = address.hosts
                if let preferred = preferredHost, let idx = hosts.firstIndex(of: preferred) {
                    hosts.remove(at: idx)
                    hosts.insert(preferred, at: 0)
                }

                var candidateRejected = false
                for host in hosts {
                    if Task.isCancelled || disconnectRequested || candidateRejected { break }
                    let conn = allowAnyInterface
                        ? PeerClientConnection(testHost: host, port: address.port, fingerprint: address.fingerprint, queue: queue)
                        : PeerClientConnection(host: host, port: address.port, fingerprint: address.fingerprint, queue: queue)
                    activeConnection = conn
                    do {
                        try await conn.start()
                        let greeting: [String: Any] = [
                            "action": resumeToken == nil ? (address.isPin ? "pair_pin" : "pair") : "resume",
                            "client": clientID,
                            "token": resumeToken ?? address.ticket,
                            "name": UIDevice.current.name
                        ]
                        let greetingData = try JSONSerialization.data(withJSONObject: greeting)
                        try await conn.send(PeerFraming.frame(greetingData), timeout: 8)
                        let lenBytes = try await conn.read(4, timeout: 8)
                        let length = PeerFraming.length(lenBytes)
                        guard (1...4096).contains(length) else { throw LibraryError("Invalid Mac greeting") }
                        let replyData = try await conn.read(length, timeout: 8)
                        guard let reply = try JSONSerialization.jsonObject(with: replyData) as? [String: Any],
                              let status = reply["status"] as? String else {
                            throw LibraryError("Invalid Mac greeting JSON")
                        }
                        if status == "rejected" {
                            candidateRejected = true
                            rejected = true
                            conn.close()
                            if activeConnection === conn { activeConnection = nil }
                            break
                        }
                        guard status == "connected" else { throw LibraryError("Invalid Mac status") }
                        if resumeToken == nil {
                            guard let token = reply["token"] as? String,
                                  let rawToken = Data(pairingBase64: token), rawToken.count == 32 else {
                                throw LibraryError("Invalid resume token")
                            }
                            resumeToken = token
                        }
                        rejected = false
                        lockedAddress = address
                        preferredHost = host
                        wasConnected = true
                        phase = .connected
                        busy = false
                        if message.isEmpty || message == L("pairing.same_wifi") || message == L("pairing.searching_mac") {
                            message = ""
                        }

                        try await serveLoop(connection: conn, clientID: address.fingerprintID)
                        conn.close()
                        if activeConnection === conn { activeConnection = nil }
                        setTransferActive(false)
                        if disconnectRequested { break candidateLoop }
                    } catch {
                        conn.close()
                        if activeConnection === conn { activeConnection = nil }
                        setTransferActive(false)
                        if candidateRejected { break }
                        if resumeToken != nil && wasConnected {
                            wasConnected = false
                            sendRequested = false
                            busy = false
                            phase = .reconnecting
                            message = ""
                            break candidateLoop
                        }
                    }
                }
                if resumeToken != nil { break }
            }

            if rejected && resumeToken == nil {
                let isInitialPinRejection = resumeToken == nil && addresses.first?.isPin == true
                resetToIdle(message: isInitialPinRejection ? L("pairing.pin_wrong") : L("pairing.ended_rescan"))
                return
            }
            if disconnectRequested {
                resetToIdle(message: "")
                return
            }
            if resumeToken != nil {
                phase = .reconnecting
                busy = false
            } else {
                phase = .connecting
                if !allowAnyInterface {
                    message = L("pairing.same_wifi")
                }
            }
            try? await Task.sleep(for: .seconds(2))
        }
        resetToIdle(message: "")
    }

    private func serveLoop(connection: PeerClientConnection, clientID: String) async throws {
        var offered = false
        var receiving = false
        var snapshot: [PeerSyncEntry]?

        defer {
            setTransferActive(false)
        }

        while !Task.isCancelled {
            let request = try await readControl(from: connection)
            let op = request["op"] as? String ?? ""
            switch op {
            case "poll":
                if disconnectRequested {
                    try await writeControl(["status": "closed"], on: connection)
                    return
                }
                if offered || receiving {
                    try await writeControl(["status": "busy"], on: connection)
                } else if sendRequested {
                    sendRequested = false
                    guard let library else {
                        try await writeControl(["status": "ok"], on: connection)
                        continue
                    }
                    let entries = try await library.peerSnapshot()
                    snapshot = entries
                    offered = true
                    busy = true
                    setTransferActive(true)
                    try await writeControl(["status": "offered", "count": entries.count], on: connection)
                } else {
                    try await writeControl(["status": "ok"], on: connection)
                }

            case "end-link":
                try await writeControl(["status": "ok"], on: connection)
                disconnectRequested = true
                return

            case "begin-send":
                if offered || receiving {
                    try await writeControl(["status": "busy"], on: connection)
                } else {
                    receiving = true
                    busy = true
                    setTransferActive(true)
                    message = L("pairing.receiving")
                    try await writeControl(["status": "ok"], on: connection)
                }

            case "manifest":
                guard offered || receiving else {
                    try await writeControl(["status": "not-offered"], on: connection)
                    continue
                }
                let cursor = request["cursor"] as? Int ?? -1
                if snapshot == nil && cursor == 0 {
                    snapshot = try await library?.peerSnapshot() ?? []
                }
                let list = snapshot ?? []
                guard cursor >= 0 && cursor <= list.count else {
                    try await writeControl(["status": "invalid-cursor"], on: connection)
                    continue
                }
                let end = min(list.count, cursor + 16)
                let slice = list[cursor..<end].map(\.track)
                var reply: [String: Any] = [
                    "status": "ok",
                    "items": try slice.map { try JSONSerialization.jsonObject(with: JSONEncoder().encode($0)) },
                    "excluded": [String](),
                    "pushProtocol": 1,
                    "romajiSync": true
                ]
                if end < list.count { reply["next"] = end }
                try await writeControl(reply, on: connection)

            case "push-finished", "end-send":
                let isSending = (op == "push-finished")
                guard isSending ? offered : receiving else {
                    try await writeControl(["status": "not-offered"], on: connection)
                    continue
                }
                guard let count = request["received"] as? Int,
                      let skipped = request["skipped"] as? Int,
                      let failed = request["failed"] as? Int,
                      count >= 0, skipped >= 0, failed >= 0,
                      (!isSending || skipped <= (snapshot?.count ?? 0)) else {
                    try await writeControl(["status": "invalid-asset"], on: connection)
                    continue
                }
                offered = false
                receiving = false
                snapshot = nil
                setTransferActive(false)
                busy = sendRequested
                var summary = isSending
                    ? L("pairing.sent_summary", count, skipped)
                    : L("pairing.received_summary", count, skipped)
                if failed > 0 { summary += L("pairing.failed_suffix", failed) }
                message = summary
                try await writeControl(["status": "ok"], on: connection)

            case "get":
                guard offered,
                      let key = request["key"] as? String,
                      let kindRaw = request["kind"] as? String,
                      let kind = PeerAssetKind(rawValue: kindRaw),
                      let sha = request["sha"] as? String,
                      let offsetNum = request["offset"] as? NSNumber else {
                    try await writeControl(["status": offered ? "asset-changed" : "not-offered"], on: connection)
                    continue
                }
                let offset = offsetNum.uint64Value
                guard let entry = snapshot?.first(where: { $0.track.key == key }),
                      let asset = entry.asset(kind),
                      offset <= asset.bytes,
                      asset.sha == sha else {
                    try await writeControl(["status": "asset-changed"], on: connection)
                    continue
                }
                let title = entry.track.title
                message = title.isEmpty ? L("pairing.sending") : "\(L("pairing.sending")) · \(title)"
                switch kind {
                case .lyrics:
                    guard let songID = entry.lyricsSongID, let library,
                          let data = await library.verifyLiveLyrics(
                            songID: songID,
                            expectedOffset: entry.lyricsOffset,
                            expectedBytes: asset.bytes,
                            expectedSHA: sha
                          ) else {
                        try await writeControl(["status": "asset-changed"], on: connection)
                        continue
                    }
                    try await writeControl(["status": "ready", "bytes": asset.bytes, "offset": offset], on: connection)
                    var cursor = Int(offset)
                    while cursor < data.count {
                        let count = min(65536, data.count - cursor)
                        let chunk = Data(data[cursor..<(cursor + count)])
                        try await connection.send(PeerFraming.frame(chunk, type: 2), timeout: 30)
                        cursor += count
                    }
                case .audio, .accompaniment, .romaji:
                    let fileURL: URL? = switch kind {
                    case .audio: entry.audioFile
                    case .accompaniment: entry.accompanimentFile
                    case .romaji: entry.romajiFile
                    case .lyrics: nil
                    }
                    guard let fileURL,
                          let size = try? fileURL.resourceValues(forKeys: [.fileSizeKey]).fileSize,
                          UInt64(size) == asset.bytes else {
                        try await writeControl(["status": "asset-changed"], on: connection)
                        continue
                    }
                    try await writeControl(["status": "ready", "bytes": asset.bytes, "offset": offset], on: connection)
                    try await Self.streamFile(url: fileURL, offset: offset, bytes: asset.bytes, on: connection)
                }

            case "put":
                guard receiving else {
                    try await writeControl(["status": "not-offered"], on: connection)
                    continue
                }
                try await handlePut(request: request, on: connection, clientID: clientID)

            default:
                try await writeControl(["status": "unsupported"], on: connection)
            }
        }
    }

    private func handlePut(request: [String: Any], on connection: PeerClientConnection, clientID: String) async throws {
        guard let trackObj = request["track"] as? [String: Any],
              let kindRaw = request["kind"] as? String,
              let kind = PeerAssetKind(rawValue: kindRaw),
              let trackData = try? JSONSerialization.data(withJSONObject: trackObj),
              let track = try? JSONDecoder().decode(PeerTrack.self, from: trackData),
              track.valid,
              let asset = track.asset(kind),
              let library else {
            try await writeControl(["status": "invalid-asset"], on: connection)
            return
        }

        let presence = await library.peerHasAsset(audioSHA: track.audio.sha, key: track.key, kind: kind)
        if !presence.trackExists && kind != .audio {
            try await writeControl(["status": "audio-missing"], on: connection)
            return
        }
        if presence.assetExists {
            try await writeControl(["status": "exists"], on: connection)
            return
        }

        let staged: URL
        do {
            staged = try await library.peerStage(
                device: clientID,
                key: track.key,
                kind: kind,
                sha: asset.sha,
                bytes: asset.bytes
            )
        } catch {
            try await writeControl(["status": "no-space"], on: connection)
            return
        }

        message = track.title.isEmpty ? L("pairing.receiving") : "\(L("pairing.receiving")) · \(track.title)"
        try await Self.receiveFile(staged: staged, totalBytes: asset.bytes, connection: connection) { readyOffset in
            try await self.writeControl(["status": "ready", "bytes": asset.bytes, "offset": readyOffset], on: connection)
        }

        defer { try? FileManager.default.removeItem(at: staged) }
        do {
            try await library.publishPeerAsset(staged, track: track, kind: kind, asset: asset)
            await onLibraryChanged?()
            try await writeControl(["status": "saved"], on: connection)
        } catch let err as LibraryError where err.message == "checksum" {
            try await writeControl(["status": "checksum"], on: connection)
        } catch {
            try await writeControl(["status": "commit-rejected"], on: connection)
        }
    }

    nonisolated private static func streamFile(
        url: URL,
        offset: UInt64,
        bytes: UInt64,
        on connection: PeerClientConnection
    ) async throws {
        try await Task.detached(priority: .utility) {
            let handle = try FileHandle(forReadingFrom: url)
            defer { try? handle.close() }
            try handle.seek(toOffset: offset)
            var remaining = bytes - offset
            while remaining > 0 {
                try Task.checkCancellation()
                let count = min(65536, Int(remaining))
                guard let chunk = try handle.read(upToCount: count), chunk.count == count else {
                    throw LibraryError("Asset changed while reading")
                }
                try await connection.send(PeerFraming.frame(chunk, type: 2), timeout: 30)
                remaining -= UInt64(count)
            }
        }.value
    }

    nonisolated private static func receiveFile(
        staged: URL,
        totalBytes: UInt64,
        connection: PeerClientConnection,
        sendReady: @escaping @Sendable (UInt64) async throws -> Void
    ) async throws {
        try await Task.detached(priority: .utility) {
            let fm = FileManager.default
            if !fm.fileExists(atPath: staged.path) {
                fm.createFile(atPath: staged.path, contents: nil)
            }
            let handle = try FileHandle(forWritingTo: staged)
            var closeNeeded = true
            defer { if closeNeeded { try? handle.close() } }
            var offset = try handle.seekToEnd()
            if offset > totalBytes {
                try handle.truncate(atOffset: 0)
                try handle.seek(toOffset: 0)
                offset = 0
            }
            try await sendReady(offset)
            while offset < totalBytes {
                try Task.checkCancellation()
                let header = try await connection.read(5, timeout: 60)
                let count = PeerFraming.length(header.dropFirst())
                guard header.first == 2, count > 0, count <= 65536, UInt64(count) <= totalBytes - offset else {
                    throw LibraryError("Invalid asset chunk")
                }
                let chunk = try await connection.read(count, timeout: 60)
                try handle.write(contentsOf: chunk)
                offset += UInt64(chunk.count)
            }
            try handle.synchronize()
            try handle.close()
            closeNeeded = false
        }.value
    }

    private func readControl(from connection: PeerClientConnection) async throws -> [String: Any] {
        let header = try await connection.read(5, timeout: 60)
        let count = PeerFraming.length(header.dropFirst())
        guard header.first == 1, count > 0, count <= 256 * 1024 else {
            throw LibraryError("Invalid sync frame")
        }
        let data = try await connection.read(count, timeout: 60)
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw LibraryError("Invalid sync JSON")
        }
        return json
    }

    private func writeControl(_ payload: [String: Any], on connection: PeerClientConnection) async throws {
        let data = try JSONSerialization.data(withJSONObject: payload)
        guard data.count <= 256 * 1024 else { throw LibraryError("Sync control frame exceeds limit") }
        try await connection.send(PeerFraming.frame(data, type: 1), timeout: 30)
    }
}
