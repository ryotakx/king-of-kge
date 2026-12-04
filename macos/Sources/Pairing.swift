import CryptoKit
import Foundation
import Darwin
import Network
import Observation
import Security

extension Data {
    init?(pairingBase64 text: String) {
        var standard = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        standard.append(String(repeating: "=", count: (4 - standard.count % 4) % 4))
        self.init(base64Encoded: standard)
    }

    var pairingBase64: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
}

enum PeerFraming {
    static func frame(_ payload: Data, type: UInt8? = nil) -> Data {
        let size = UInt32(payload.count)
        var frame = type.map { Data([$0]) } ?? Data()
        frame.append(contentsOf: [UInt8(truncatingIfNeeded: size >> 24), UInt8(truncatingIfNeeded: size >> 16),
                                  UInt8(truncatingIfNeeded: size >> 8), UInt8(truncatingIfNeeded: size)])
        frame.append(payload)
        return frame
    }

    static func length(_ bytes: some Sequence<UInt8>) -> Int {
        bytes.reduce(0) { ($0 << 8) | Int($1) }
    }
}

/// A sequential connection. Network callbacks and continuation state live on one queue.
final class PeerConnection: @unchecked Sendable {
    private let connection: NWConnection
    private let queue: DispatchQueue
    private var pending: (id: UUID, result: CheckedContinuation<Data, Error>)?
    private var terminal: Error?

    init(_ connection: NWConnection, queue: DispatchQueue) {
        self.connection = connection
        self.queue = queue
    }

    func start() async throws {
        _ = try await operation(timeout: 10) { [self] id in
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

    func send(_ data: Data) async throws {
        _ = try await operation(timeout: 15) { id in
            self.connection.send(content: data, completion: .contentProcessed { error in
                if let error { self.stop(error) }
                else { self.finish(id, .success(Data())) }
            })
        }
    }

    func read(_ count: Int, timeout: Double = 15) async throws -> Data {
        try await operation(timeout: timeout) { id in
            self.connection.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, error in
                if let error { self.stop(error) }
                else if let data, data.count == count { self.finish(id, .success(data)) }
                else { self.stop(LibraryError(LBG("pairing.err.peer_closed"))) }
            }
        }
    }

    func close() { queue.async { self.stop(CancellationError()) } }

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

/// TLS is pinned to this process's certificate using the fingerprint in its QR code.
private struct PairingIdentity {
    let identity: sec_identity_t
    let fingerprint: String

    init() throws {
        let failure = LibraryError(LBG("pairing.err.tls_setup"))
        let attributes = [kSecAttrKeyType: kSecAttrKeyTypeECSECPrimeRandom,
                          kSecAttrKeySizeInBits: 256] as CFDictionary
        guard let key = SecKeyCreateRandomKey(attributes, nil),
              let publicKey = SecKeyCopyPublicKey(key),
              let point = SecKeyCopyExternalRepresentation(publicKey, nil) as Data? else { throw failure }

        let signatureAlgorithm = Self.der(0x30, Data([0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x04, 0x03, 0x02]))
        let publicKeyAlgorithm = Self.der(0x30, Data([
            0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01, // id-ecPublicKey
            0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07 // prime256v1
        ]))
        let commonName = Data([0x06, 0x03, 0x55, 0x04, 0x03]) + Self.der(0x0c, Data("Kareoke".utf8))
        let subject = Self.der(0x30, Self.der(0x31, Self.der(0x30, commonName)))
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyyMMddHHmmss'Z'"
        let now = Date()
        let dates = [-86_400.0, 86_400.0 * 365].map { seconds in
            Self.der(0x18, Data(formatter.string(from: now.addingTimeInterval(seconds)).utf8))
        }
        var serial = try secureRandom(16)
        serial[0] = (serial[0] & 0x3f) | 0x40
        let keyInfo = Self.der(0x30, publicKeyAlgorithm + Self.der(0x03, Data([0]) + point))
        let body = Self.der(0x30, Self.der(0x02, serial) + signatureAlgorithm + subject +
                            Self.der(0x30, dates[0] + dates[1]) + subject + keyInfo)
        guard let signature = SecKeyCreateSignature(key, .ecdsaSignatureMessageX962SHA256, body as CFData, nil) as Data? else {
            throw failure
        }
        let bytes = Self.der(0x30, body + signatureAlgorithm + Self.der(0x03, Data([0]) + signature))
        guard let cert = SecCertificateCreateWithData(nil, bytes as CFData),
              let reference = SecIdentityCreate(nil, cert, key),
              let local = sec_identity_create(reference) else { throw failure }
        identity = local
        fingerprint = Data(SHA256.hash(data: bytes)).pairingBase64
    }

    private static func der(_ tag: UInt8, _ value: Data) -> Data {
        let size = value.count
        let length: [UInt8] = if size < 128 { [UInt8(size)] }
        else if size < 256 { [0x81, UInt8(size)] }
        else { [0x82, UInt8(size >> 8), UInt8(truncatingIfNeeded: size)] }
        return Data([tag] + length) + value
    }
}

private func secureRandom(_ size: Int) throws -> Data {
    var bytes = Data(count: size)
    let status = bytes.withUnsafeMutableBytes { raw in
        SecRandomCopyBytes(kSecRandomDefault, size, raw.baseAddress!)
    }
    guard status == errSecSuccess else { throw LibraryError(LBG("pairing.err.credential")) }
    return bytes
}

private func lanAddresses() -> [String] {
    var first: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&first) == 0, let first else { return [] }
    defer { freeifaddrs(first) }
    return sequence(first: first, next: { $0.pointee.ifa_next }).compactMap { link in
        let info = link.pointee
        guard let address = info.ifa_addr, address.pointee.sa_family == AF_INET,
              String(cString: info.ifa_name).hasPrefix("en"),
              info.ifa_flags & UInt32(IFF_UP | IFF_RUNNING) == UInt32(IFF_UP | IFF_RUNNING) else { return nil }
        var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        guard getnameinfo(address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count),
                          nil, 0, NI_NUMERICHOST) == 0 else { return nil }
        return host.withUnsafeBufferPointer { String(cString: $0.baseAddress!) }
    }
}

@MainActor @Observable final class DeviceLink {
    private struct QR: Encodable {
        let h: [String]
        let p: UInt16
        let f: String
        let t: String
    }

    private struct Hello: Decodable {
        let action: String
        let client: UUID
        let name: String?
        let token: String
    }

    private struct Authorization {
        let client: UUID
        let name: String
        let resume: Data
        var initialTicket: Data?
        var initialPin: String?
    }

    private(set) var code: String?
    private(set) var pin: String?
    private(set) var phone: String?
    private(set) var connected = false
    private(set) var preparing = false
    private(set) var busy = false
    private(set) var message = ""
    private(set) var progress: PeerTransferProgress?
    private(set) var warnings: [String] = []

    @ObservationIgnored private var listener: NWListener?
    @ObservationIgnored private var connection: PeerConnection?
    @ObservationIgnored private var identity: PairingIdentity?
    @ObservationIgnored private var authorization: Authorization?
    @ObservationIgnored private var ticket: Data?
    @ObservationIgnored private var expiry: Date?
    @ObservationIgnored private var pinFailures = 0
    @ObservationIgnored private var refreshQR: Task<Void, Never>?
    @ObservationIgnored private var pending = 0
    @ObservationIgnored private var panelVisible = false
    @ObservationIgnored private var sendRequested = false
    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private var library: TrackLibrary?
    @ObservationIgnored private var refreshLibrary: (@MainActor () async -> Void)?
    @ObservationIgnored private var disconnectRequested = false
    private let queue = DispatchQueue(label: "io.github.ryotakx.kingofkge.macos.device-link")

    func showPairing(library: TrackLibrary?, refreshLibrary: @escaping @MainActor () async -> Void) {
        self.library = library
        self.refreshLibrary = refreshLibrary
        panelVisible = true
        guard authorization == nil else { return }
        if listener == nil { start() }
        else if let port = listener?.port { makeQR(port.rawValue) }
    }

    func hidePairing() {
        panelVisible = false
        refreshQR?.cancel()
        refreshQR = nil
        code = nil
        pin = nil
        pinFailures = 0
        preparing = false
        ticket = nil
        listener?.service = nil
        if authorization == nil { stopListener() }
    }

    func sendLibrary() {
        guard connected, !busy, !sendRequested else { return }
        sendRequested = true
        busy = true
        message = L("pairing.status.preparing_send")
    }

    func disconnect() {
        if connected, !busy {
            disconnectRequested = true
            busy = true
            message = L("pairing.status.disconnecting")
        } else {
            resetLink()
        }
    }

    private func resetLink() {
        authorization = nil
        phone = nil
        connection?.close()
        connection = nil
        connected = false
        preparing = false
        busy = false
        progress = nil
        sendRequested = false
        disconnectRequested = false
        warnings = []
        message = ""
        if panelVisible {
            if let port = listener?.port { makeQR(port.rawValue) }
            else { start() }
        } else { stopListener() }
    }

    func stop() async {
        panelVisible = false
        if connected, !busy {
            disconnect()
            let deadline = ContinuousClock.now + .seconds(2)
            while connected && ContinuousClock.now < deadline { try? await Task.sleep(for: .milliseconds(50)) }
        }
        resetLink()
    }

    private func start() {
        guard listener == nil else { return }
        do {
            let identity = try identity ?? PairingIdentity()
            self.identity = identity
            let tls = NWProtocolTLS.Options()
            sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv12)
            sec_protocol_options_set_local_identity(tls.securityProtocolOptions, identity.identity)
            let tcp = NWProtocolTCP.Options()
            tcp.enableKeepalive = true
            let parameters = NWParameters(tls: tls, tcp: tcp)
            let listener = try NWListener(using: parameters)
            self.listener = listener
            let generation = UUID()
            self.generation = generation
            listener.stateUpdateHandler = { [weak self, weak listener] state in
                Task { @MainActor in
                    guard let self, self.generation == generation else { return }
                    switch state {
                    case .ready:
                        if let port = listener?.port?.rawValue { self.makeQR(port) }
                    case .waiting, .failed:
                        self.stopListener()
                        self.message = L("pairing.err.lan_unavailable")
                    default: break
                    }
                }
            }
            let queue = self.queue
            listener.newConnectionHandler = { [weak self] raw in
                Task { @MainActor in
                    guard let self, self.generation == generation,
                          self.pending < 4, self.connection == nil,
                          self.ticket != nil || self.pin != nil || self.authorization != nil else {
                        raw.cancel()
                        return
                    }
                    self.pending += 1
                    await self.accept(PeerConnection(raw, queue: queue), generation: generation)
                }
            }
            preparing = true
            message = L("pairing.status.preparing_qr")
            listener.start(queue: queue)
        } catch {
            preparing = false
            message = error.localizedDescription
        }
    }

    private func stopListener() {
        generation = UUID()
        listener?.service = nil
        listener?.cancel()
        listener = nil
        refreshQR?.cancel()
        refreshQR = nil
        code = nil
        pin = nil
        pinFailures = 0
        preparing = false
        ticket = nil
    }

    private func makeQR(_ port: UInt16) {
        guard panelVisible, authorization == nil, let identity else { return }
        refreshQR?.cancel()
        preparing = false
        let addresses = Array(lanAddresses().prefix(6))
        guard !addresses.isEmpty else {
            message = L("pairing.err.wifi_required")
            return
        }
        do {
            let nonce = try secureRandom(24)
            let value = QR(h: addresses, p: port, f: identity.fingerprint, t: nonce.pairingBase64)
            code = "K2." + (try JSONEncoder().encode(value)).pairingBase64
            pin = String(format: "%06d", Int.random(in: 0..<1_000_000))
            pinFailures = 0
            ticket = nonce
            expiry = Date().addingTimeInterval(5 * 60)
            var txt = NWTXTRecord()
            txt["f"] = identity.fingerprint
            txt["h"] = addresses.joined(separator: ",")
            txt["p"] = String(port)
            listener?.service = NWListener.Service(type: "_kareoke-sync._tcp", txtRecord: txt)
            message = ""
            refreshQR = Task { [weak self] in
                try? await Task.sleep(for: .seconds(5 * 60))
                guard !Task.isCancelled else { return }
                self?.makeQR(port)
            }
        } catch { message = error.localizedDescription }
    }

    private func accept(_ peer: PeerConnection, generation: UUID) async {
        let accepted: Authorization
        let first: Bool
        var reserved = false
        var authenticated = false
        defer {
            pending -= 1
            if !authenticated {
                if reserved, connection === peer { connection = nil }
                peer.close()
            }
        }
        do {
            try await peer.start()
            let length = PeerFraming.length(try await peer.read(4, timeout: 5))
            guard (1...4096).contains(length) else { return }
            let hello = try JSONDecoder().decode(Hello.self, from: await peer.read(length, timeout: 5))
            guard self.generation == generation, connection == nil else { return }
            let suppliedDigits = hello.token.filter(\.isNumber)
            let suppliedData = Data(pairingBase64: hello.token)
            if let authorization, authorization.client == hello.client,
               ((hello.action == "resume" && suppliedData.map({ matches(authorization.resume, $0) }) == true) ||
                (hello.action == "pair" && authorization.initialTicket.flatMap({ t in suppliedData.map { matches(t, $0) } }) == true) ||
                (hello.action == "pair_pin" && authorization.initialPin.map({ suppliedDigits.count == 6 && matches(Data($0.utf8), Data(suppliedDigits.utf8)) }) == true)) {
                accepted = authorization
                first = hello.action != "resume"
            } else if authorization == nil, hello.action == "pair", let ticket,
                      let expiry, expiry > Date(), let supplied = suppliedData, matches(ticket, supplied) {
                let name = String((hello.name ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(64))
                accepted = Authorization(client: hello.client, name: name.isEmpty ? L("pairing.device.phone") : name,
                                         resume: try secureRandom(32), initialTicket: ticket, initialPin: nil)
                first = true
            } else if authorization == nil, hello.action == "pair_pin", let activePin = self.pin,
                      let expiry, expiry > Date() {
                if suppliedDigits.count == 6, matches(Data(activePin.utf8), Data(suppliedDigits.utf8)) {
                    let name = String((hello.name ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(64))
                    accepted = Authorization(client: hello.client, name: name.isEmpty ? "iPhone" : name,
                                             resume: try secureRandom(32), initialTicket: nil, initialPin: activePin)
                    first = true
                } else {
                    pinFailures += 1
                    if pinFailures >= 5, let port = listener?.port?.rawValue {
                        makeQR(port)
                    }
                    try await reply("rejected", token: nil, on: peer)
                    return
                }
            } else {
                try await reply("rejected", token: nil, on: peer)
                return
            }
            connection = peer
            reserved = true
            try await reply("connected", token: first ? accepted.resume.pairingBase64 : nil, on: peer)
            guard self.generation == generation, connection === peer else { return }
            authorization = accepted
            ticket = nil
            code = nil
            pin = nil
            pinFailures = 0
            listener?.service = nil
            refreshQR?.cancel()
            refreshQR = nil
            phone = accepted.name
            connected = true
            message = ""
            authenticated = true
            Task { [weak self] in await self?.run(peer, device: accepted.client.uuidString.lowercased()) }
        } catch { }
    }

    private func run(_ peer: PeerConnection, device: String) async {
        defer {
            peer.close()
            if connection === peer {
                connection = nil
                connected = false
                if disconnectRequested {
                    resetLink()
                } else {
                    if busy { message = L("pairing.status.interrupted") }
                    busy = false
                    progress = nil
                    sendRequested = false
                }
            }
        }
        do {
            while connection === peer {
                if disconnectRequested {
                    try await PeerSync.endLink(peer)
                    resetLink()
                    return
                }
                let pulse = try await PeerSync.poll(peer)
                guard connection === peer else { return }
                authorization?.initialTicket = nil
                authorization?.initialPin = nil
                if disconnectRequested, case .idle = pulse { continue }
                switch pulse {
                case .closed: resetLink(); return
                case .offered(let count):
                    guard let library else { throw LibraryError(L("pairing.err.library_unavailable")) }
                    busy = true
                    warnings = []
                    message = L("pairing.status.receiving")
                    let receipt = try await PeerSync.receivePush(on: peer, count: count, device: device, library: library,
                                                                 progress: reportProgress(for: peer))
                    guard connection === peer else { return }
                    warnings = receipt.warnings
                    message = L("pairing.summary.received", receipt.received, receipt.skipped)
                    progress = nil
                    busy = sendRequested
                    await refreshLibrary?()
                case .idle:
                    if sendRequested {
                        sendRequested = false
                        guard let library else { throw LibraryError(L("pairing.err.library_unavailable")) }
                        warnings = []
                        message = L("pairing.status.sending")
                        let result = try await PeerSync.sendPush(on: peer, device: device, library: library,
                                                                progress: reportProgress(for: peer))
                        guard connection === peer else { return }
                        warnings = result.warnings
                        message = L("pairing.summary.sent", result.sent, result.skippedTracks)
                        progress = nil
                        busy = false
                    } else {
                        try await Task.sleep(for: .seconds(1))
                    }
                }
            }
        } catch {
            if busy { await refreshLibrary?() }
        }
    }

    private func reportProgress(for peer: PeerConnection) -> @Sendable (PeerTransferProgress) -> Void {
        { [weak self] update in
            Task { @MainActor in
                guard let self, self.connection === peer, self.busy else { return }
                self.progress = update
            }
        }
    }

    private func reply(_ status: String, token: String?, on peer: PeerConnection) async throws {
        var value = ["status": status]
        value["token"] = token
        try await peer.send(PeerFraming.frame(JSONEncoder().encode(value)))
    }

    private func matches(_ expected: Data, _ supplied: Data) -> Bool {
        expected.count == supplied.count && zip(expected, supplied).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
    }
}
