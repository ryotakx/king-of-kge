import Darwin
import Foundation
import KareokeCore
import Network

/// Temporary user-started Wi-Fi HTTP import server compatible with Android PhoneTransferServer.
final class BrowserTransferServer: @unchecked Sendable {
    static let port: UInt16 = 53987
    private static let maxTotal: Int = 800 * 1024 * 1024
    private static let maxFile: Int = 300 * 1024 * 1024

    struct Event: Sendable {
        let message: String
        let finished: Bool
        let importedSongIDs: [String]

        init(message: String, finished: Bool, importedSongIDs: [String] = []) {
            self.message = message
            self.finished = finished
            self.importedSongIDs = importedSongIDs
        }
    }

    let urlString: String?
    private let listener: NWListener
    private let library: TrackLibrary
    private let english: Bool
    private let allowedHosts: Set<String>
    private let queue = DispatchQueue(label: "io.github.ryotakx.kingofkge.ios.browser-transfer")
    private let onEvent: @Sendable (Event) -> Void
    private let stateLock = NSLock()
    private var running = true
    private var activeConnections = 0

    init(library: TrackLibrary, english: Bool, loopbackOnly: Bool = false,
         onEvent: @escaping @Sendable (Event) -> Void) throws {
        self.library = library
        self.english = english
        self.onEvent = onEvent

        let lanIP = loopbackOnly ? "127.0.0.1" : Self.wifiIPv4()
        guard let ip = lanIP else {
            throw LibraryError(english ? "Wi-Fi is not connected or has no IPv4 address" : "Wi-Fi 尚未连接或没有可用的 IPv4 地址")
        }
        self.allowedHosts = loopbackOnly ? ["127.0.0.1", "localhost"] : [ip.lowercased(), "127.0.0.1", "localhost"]

        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        let port = NWEndpoint.Port(rawValue: Self.port)!
        let nwListener: NWListener
        if loopbackOnly {
            params.requiredLocalEndpoint = NWEndpoint.hostPort(host: .ipv4(.loopback), port: port)
            nwListener = try NWListener(using: params)
        } else {
            nwListener = try NWListener(using: params, on: port)
        }
        self.listener = nwListener
        self.urlString = "http://\(ip):\(Self.port)"

        nwListener.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            if case .failed(let error) = state, self.isRunning() {
                let msg = self.english ? "Import service error: \(error.localizedDescription)" : "导入服务出错：\(error.localizedDescription)"
                self.onEvent(Event(message: msg, finished: false))
            }
        }
        nwListener.newConnectionHandler = { [weak self] conn in
            self?.handleConnection(conn)
        }
        nwListener.start(queue: queue)
    }

    func stop() {
        stateLock.withLock {
            running = false
        }
        queue.async {
            self.listener.cancel()
        }
    }

    private func isRunning() -> Bool {
        stateLock.withLock { running }
    }

    static func wifiIPv4() -> String? {
        var first: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&first) == 0, let first else { return nil }
        defer { freeifaddrs(first) }
        for link in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let info = link.pointee
            let name = String(cString: info.ifa_name)
            guard let addr = info.ifa_addr, addr.pointee.sa_family == AF_INET,
                  name.hasPrefix("en"),
                  (info.ifa_flags & UInt32(IFF_UP | IFF_RUNNING)) == UInt32(IFF_UP | IFF_RUNNING) else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count),
                              nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let ip = host.withUnsafeBufferPointer { String(cString: $0.baseAddress!) }
            if !ip.hasPrefix("169.254.") && !ip.hasPrefix("127.") {
                return ip
            }
        }
        return nil
    }

    private func handleConnection(_ connection: NWConnection) {
        let accepted = stateLock.withLock { () -> Bool in
            guard running, activeConnections < 4 else { return false }
            activeConnections += 1
            return true
        }
        guard accepted else {
            connection.cancel()
            return
        }
        connection.start(queue: queue)
        Task.detached { [weak self] in
            guard let self else { connection.cancel(); return }
            let stream = ConnectionStream(connection: connection, queue: self.queue)
            defer {
                stream.close()
                self.stateLock.withLock {
                    self.activeConnections = max(0, self.activeConnections - 1)
                }
            }
            do {
                try await self.processRequest(stream: stream)
            } catch {
                if self.isRunning() {
                    let msg = self.english ? "Import service error: \(error.localizedDescription)" : "导入服务出错：\(error.localizedDescription)"
                    self.onEvent(Event(message: msg, finished: false))
                }
            }
        }
    }

    private func isAllowedRequestHeaders(_ headers: [String: String]) -> Bool {
        if let hostHeader = headers["host"]?.trimmingCharacters(in: .whitespaces), !hostHeader.isEmpty {
            var hostOnly = hostHeader.lowercased()
            if let colon = hostOnly.lastIndex(of: ":") {
                hostOnly = String(hostOnly[..<colon])
            }
            guard allowedHosts.contains(hostOnly) else { return false }
        }
        if let fetchSite = headers["sec-fetch-site"]?.trimmingCharacters(in: .whitespaces),
           fetchSite.caseInsensitiveCompare("cross-site") == .orderedSame {
            return false
        }
        if let origin = headers["origin"]?.trimmingCharacters(in: .whitespaces), !origin.isEmpty {
            if origin.caseInsensitiveCompare("null") == .orderedSame { return false }
            guard let components = URLComponents(string: origin),
                  components.scheme?.lowercased() == "http",
                  let originHost = components.host?.lowercased(),
                  allowedHosts.contains(originHost),
                  components.port == Int(Self.port) else {
                return false
            }
        }
        return true
    }

    private static func extractMultipartBoundary(_ contentType: String) -> String? {
        let trimmed = contentType.trimmingCharacters(in: .whitespaces)
        guard trimmed.lowercased().hasPrefix("multipart/form-data") else { return nil }
        let params = contentType.split(separator: ";").dropFirst()
        for rawParam in params {
            let param = rawParam.trimmingCharacters(in: .whitespaces)
            guard let eq = param.firstIndex(of: "=") else { continue }
            let key = param[..<eq].trimmingCharacters(in: .whitespaces).lowercased()
            guard key == "boundary" else { continue }
            var boundary = String(param[param.index(after: eq)...]).trimmingCharacters(in: .whitespaces)
            if boundary.hasPrefix("\"") && boundary.hasSuffix("\"") && boundary.count >= 2 {
                boundary = String(boundary.dropFirst().dropLast())
            }
            guard !boundary.isEmpty, boundary.count <= 200,
                  !boundary.contains("\r"), !boundary.contains("\n") else {
                return nil
            }
            return boundary
        }
        return nil
    }

    private func processRequest(stream: ConnectionStream) async throws {
        let requestLine = try await stream.readLine()
        let parts = requestLine.split(separator: " ").map(String.init)
        guard parts.count >= 2 else { return }
        let method = parts[0]
        let rawTarget = parts[1]
        let path = rawTarget.firstIndex(of: "?").map { String(rawTarget[..<$0]) } ?? rawTarget

        var headers: [String: String] = [:]
        var headersEnded = false
        for _ in 0..<100 {
            let line = try await stream.readLine()
            if line.isEmpty {
                headersEnded = true
                break
            }
            guard let colon = line.firstIndex(of: ":") else {
                try await stream.sendResponse(status: 400, contentType: "text/plain; charset=utf-8", body: Data("Invalid header".utf8))
                return
            }
            let key = line[..<colon].lowercased()
            let value = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
            headers[key] = value
        }
        guard headersEnded else {
            try await stream.sendResponse(status: 400, contentType: "text/plain; charset=utf-8", body: Data("Too many headers".utf8))
            return
        }
        guard isAllowedRequestHeaders(headers) else {
            try await stream.sendResponse(status: 403, contentType: "text/plain; charset=utf-8", body: Data("Forbidden".utf8))
            return
        }

        if method == "GET" && path == "/library-models" {
            let entries = await library.libraryModels()
            let data = try JSONEncoder().encode(entries)
            try await stream.sendResponse(status: 200, contentType: "application/json; charset=utf-8", body: data)
            return
        }

        if method == "GET" && (path == "/transfer-filter.js" || path == "/transfer.css") {
            let isScript = path == "/transfer-filter.js"
            let name = isScript ? (english ? "filter-en" : "filter") : "transfer"
            let ext = isScript ? "js" : "css"
            let text = Self.loadAsset(name: name, ext: ext) ?? ""
            try await stream.sendResponse(
                status: 200,
                contentType: isScript ? "application/javascript; charset=utf-8" : "text/css; charset=utf-8",
                body: Data(text.utf8)
            )
            return
        }

        let jsonUpload = path == "/upload"
        guard path == "/" || jsonUpload else {
            try await stream.sendResponse(status: 404, contentType: "text/plain; charset=utf-8", body: Data("Not found".utf8))
            return
        }

        if method == "GET" && !jsonUpload {
            let html = Self.loadAsset(name: english ? "index-en" : "index", ext: "html") ?? "<html><body>Missing transfer page</body></html>"
            try await stream.sendResponse(status: 200, contentType: "text/html; charset=utf-8", body: Data(html.utf8))
            return
        }

        guard method == "POST" else {
            try await stream.sendResponse(status: 405, contentType: "text/plain; charset=utf-8", body: Data("Method not allowed".utf8))
            return
        }

        let contentType = headers["content-type"] ?? ""
        guard contentType.lowercased().hasPrefix("multipart/form-data"),
              headers["transfer-encoding"] == nil else {
            try await stream.sendResponse(status: 400, contentType: "text/plain; charset=utf-8", body: Data("Unsupported upload".utf8))
            return
        }
        guard let boundary = Self.extractMultipartBoundary(contentType) else {
            try await stream.sendResponse(status: 400, contentType: "text/plain; charset=utf-8", body: Data("Invalid boundary".utf8))
            return
        }
        guard let lenStr = headers["content-length"], let contentLength = Int(lenStr),
              contentLength >= 0, contentLength <= Self.maxTotal else {
            try await stream.sendResponse(status: 413, contentType: "text/plain; charset=utf-8", body: Data("Upload too large".utf8))
            return
        }

        let stageDir = FileManager.default.temporaryDirectory.appendingPathComponent("browser-import-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: stageDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: stageDir) }

        onEvent(Event(message: english ? "Computer is uploading…" : "电脑正在上传文件…", finished: false))

        do {
            let uploaded = try await stream.readMultipart(boundary: boundary, totalLength: contentLength, maxFile: Self.maxFile, stageDir: stageDir)
            let summary = await library.importBrowserParts(uploaded, english: english)
            if jsonUpload {
                try await stream.sendResponse(status: 200, contentType: "application/json; charset=utf-8", body: summary.jsonData(english: english))
            } else {
                let html = resultPage(summary.message(english: english))
                try await stream.sendResponse(status: 200, contentType: "text/html; charset=utf-8", body: Data(html.utf8))
            }
            let logText = summary.detail.trimmingCharacters(in: .whitespacesAndNewlines)
            onEvent(Event(
                message: logText.isEmpty ? (english ? "No songs to import" : "没有可导入的歌曲") : logText,
                finished: true,
                importedSongIDs: summary.importedSongIDs
            ))
        } catch {
            if jsonUpload {
                var failure = BrowserImportSummary()
                failure.failed = 1
                failure.detail = error.localizedDescription
                try? await stream.sendResponse(status: 400, contentType: "application/json; charset=utf-8", body: failure.jsonData(english: english))
            } else {
                try? await stream.sendResponse(status: 400, contentType: "text/plain; charset=utf-8", body: Data(error.localizedDescription.utf8))
            }
            onEvent(Event(message: (english ? "Import failed: " : "导入失败：") + error.localizedDescription, finished: true))
        }
    }

    private static func loadAsset(name: String, ext: String) -> String? {
        guard let url = Bundle.main.url(forResource: name, withExtension: ext, subdirectory: "transfer")
                ?? Bundle.main.url(forResource: name, withExtension: ext) else { return nil }
        return try? String(contentsOf: url, encoding: .utf8)
    }

    private func resultPage(_ result: String) -> String {
        let lang = english ? "en" : "zh-CN"
        let title = english ? "Import Results · King of Kge" : "导入结果 · K歌之王"
        let appName = english ? "King of Kge" : "K歌之王"
        let topbar = english ? "Browser Import" : "电脑导入"
        let heading = english ? "Import Results" : "导入结果"
        let more = english ? "Import More" : "继续导入"
        return """
        <!doctype html><html lang=\(lang)><meta charset=utf-8><meta name=viewport content='width=device-width, initial-scale=1'>
        <title>\(escape(title))</title><link rel=stylesheet href='/transfer.css'><body><div class=shell>
        <header class=topbar><a class=brand href='/'><span class=brand-mark aria-hidden=true>♪</span><span>\(escape(appName))</span></a><span class=topbar-label>\(escape(topbar))</span></header>
        <main class=result><h1>\(escape(heading))</h1><pre>\(escape(result))</pre>
        <a class=result-link href='/'>\(escape(more))</a></main></div></body></html>
        """
    }

    private func escape(_ text: String) -> String {
        text.replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
    }
}

private final class ConnectionStream: @unchecked Sendable {
    private let connection: NWConnection
    private let queue: DispatchQueue
    private var buffer = Data()
    private var eof = false

    init(connection: NWConnection, queue: DispatchQueue) {
        self.connection = connection
        self.queue = queue
    }

    func close() {
        connection.cancel()
    }

    func readLine() async throws -> String {
        while true {
            if let nl = buffer.firstIndex(of: 0x0a) {
                var lineData = buffer[..<nl]
                if lineData.last == 0x0d { lineData = lineData.dropLast() }
                buffer.removeSubrange(...nl)
                return String(data: lineData, encoding: .utf8) ?? ""
            }
            guard buffer.count <= 16384 else { throw LibraryError("Request header too long") }
            guard try await fillBuffer() else {
                throw LibraryError("Unexpected EOF")
            }
        }
    }

    func readMultipart(boundary: String, totalLength: Int, maxFile: Int, stageDir: URL) async throws -> [BrowserUploadedPart] {
        var remaining = totalLength
        func pullBytes() async throws -> Data {
            if buffer.isEmpty {
                guard remaining > 0 else { throw LibraryError("Unexpected EOF") }
                let chunk = try await receiveChunk(max: min(65536, remaining))
                remaining -= chunk.count
                return chunk
            } else {
                let take = min(buffer.count, remaining)
                let out = Data(buffer.prefix(take))
                buffer.removeFirst(take)
                remaining -= take
                return out
            }
        }

        // Accumulator backed by pullBytes
        var streamBuf = Data()
        func ensure(_ minCount: Int) async throws {
            while streamBuf.count < minCount {
                if remaining == 0 && buffer.isEmpty { throw LibraryError("Unexpected EOF") }
                streamBuf.append(try await pullBytes())
            }
        }

        func readPartHeaderLine() async throws -> String {
            while true {
                if let nl = streamBuf.firstIndex(of: 0x0a) {
                    var lineData = streamBuf[..<nl]
                    if lineData.last == 0x0d { lineData = lineData.dropLast() }
                    streamBuf.removeSubrange(...nl)
                    return String(data: lineData, encoding: .utf8) ?? ""
                }
                guard streamBuf.count <= 16384 else { throw LibraryError("Header too long") }
                try await ensure(streamBuf.count + 1)
            }
        }

        let firstBoundary = try await readPartHeaderLine()
        guard firstBoundary == "--" + boundary else { throw LibraryError("Invalid upload boundary") }

        let marker = Data(("\r\n--" + boundary).utf8)
        var parts: [BrowserUploadedPart] = []

        var partCount = 0
        while true {
            partCount += 1
            guard partCount <= 1000 else { throw LibraryError("Too many files") }
            var partHeaders: [String: String] = [:]
            var partHeadersEnded = false
            for _ in 0..<50 {
                let line = try await readPartHeaderLine()
                if line.isEmpty {
                    partHeadersEnded = true
                    break
                }
                if let colon = line.firstIndex(of: ":") {
                    partHeaders[line[..<colon].lowercased()] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
                }
            }
            guard partHeadersEnded else { throw LibraryError("Too many part headers") }
            let cd = partHeaders["content-disposition"] ?? ""
            var filename = ""
            if let range = cd.range(of: #"filename="([^"]*)""#, options: .regularExpression) {
                let raw = String(cd[range])
                if let q1 = raw.firstIndex(of: "\""), let q2 = raw.lastIndex(of: "\""), q1 < q2 {
                    filename = String(raw[raw.index(after: q1)..<q2])
                }
            }
            filename = filename.replacingOccurrences(of: "\\", with: "/")
            if let slash = filename.lastIndex(of: "/") {
                filename = String(filename[filename.index(after: slash)...])
            }

            let fileURL = stageDir.appendingPathComponent(UUID().uuidString + ".part")
            FileManager.default.createFile(atPath: fileURL.path, contents: nil)
            let handle = try FileHandle(forWritingTo: fileURL)
            var fileBytes = 0

            while true {
                if let matchRange = streamBuf.range(of: marker) {
                    let bodyPrefix = streamBuf[..<matchRange.lowerBound]
                    if !bodyPrefix.isEmpty {
                        fileBytes += bodyPrefix.count
                        guard fileBytes <= maxFile else {
                            try? handle.close()
                            throw LibraryError("Single file exceeds 300 MiB")
                        }
                        try handle.write(contentsOf: bodyPrefix)
                    }
                    streamBuf.removeSubrange(..<matchRange.upperBound)
                    break
                } else {
                    if streamBuf.count > marker.count {
                        let flushCount = streamBuf.count - marker.count
                        let chunk = streamBuf.prefix(flushCount)
                        fileBytes += chunk.count
                        guard fileBytes <= maxFile else {
                            try? handle.close()
                            throw LibraryError("Single file exceeds 300 MiB")
                        }
                        try handle.write(contentsOf: chunk)
                        streamBuf.removeFirst(flushCount)
                    }
                    try await ensure(streamBuf.count + 1)
                }
            }
            try handle.synchronize()
            try handle.close()

            if !filename.isEmpty {
                parts.append(BrowserUploadedPart(filename: filename, fileURL: fileURL))
            } else {
                try? FileManager.default.removeItem(at: fileURL)
            }

            try await ensure(2)
            let suffix = streamBuf.prefix(2)
            streamBuf.removeFirst(2)
            if suffix == Data("--".utf8) {
                break
            } else if suffix != Data("\r\n".utf8) {
                throw LibraryError("Corrupt upload boundary")
            }
        }
        return parts
    }

    func sendResponse(status: Int, contentType: String, body: Data) async throws {
        let reason = switch status {
        case 200: "OK"
        case 400: "Bad Request"
        case 403: "Forbidden"
        case 404: "Not Found"
        case 405: "Method Not Allowed"
        case 413: "Payload Too Large"
        default: "Error"
        }
        let header = "HTTP/1.1 \(status) \(reason)\r\nContent-Type: \(contentType)\r\nContent-Length: \(body.count)\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: same-origin\r\nX-Content-Type-Options: nosniff\r\nContent-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; form-action 'self'; base-uri 'none'\r\n\r\n"
        var packet = Data(header.utf8)
        packet.append(body)
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            connection.send(content: packet, completion: .contentProcessed { err in
                if let err { cont.resume(throwing: err) } else { cont.resume() }
            })
        }
    }

    private func fillBuffer() async throws -> Bool {
        if eof { return false }
        let chunk = try await receiveChunk(max: 65536)
        if chunk.isEmpty {
            eof = true
            return false
        }
        buffer.append(chunk)
        return true
    }

    private func receiveChunk(max: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { cont in
            queue.async { [self] in
                var finished = false
                let timeout = DispatchWorkItem { [weak self] in
                    guard !finished else { return }
                    finished = true
                    self?.connection.cancel()
                    cont.resume(throwing: LibraryError("Request timed out"))
                }
                self.queue.asyncAfter(deadline: .now() + 30, execute: timeout)
                self.connection.receive(minimumIncompleteLength: 1, maximumLength: max) { data, _, _, error in
                    self.queue.async {
                        guard !finished else { return }
                        finished = true
                        timeout.cancel()
                        if let error { cont.resume(throwing: error) }
                        else if let data, !data.isEmpty { cont.resume(returning: data) }
                        else { cont.resume(returning: Data()) }
                    }
                }
            }
        }
    }
}
