import Foundation
import Observation

public enum AccompanimentPlatform: Sendable {
    case ios
    case macos
}

public enum AccompanimentModelID: String, CaseIterable, Codable, Identifiable, Sendable {
    case htDemucs = "ht-demucs"
    case melBandRoformerKim = "mel-band-roformer-kim"

    public var id: String { rawValue }

    public static func normalize(_ raw: String?) -> String {
        let trimmed = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if trimmed.isEmpty { return "" }
        if trimmed == "ht-demucs" || trimmed == "htdemucs" ||
            trimmed == "htdemucs-v1" || trimmed == "htdemucs-v2" ||
            trimmed == "ht" || trimmed.contains("demucs") {
            return htDemucs.rawValue
        }
        if trimmed == "mel-band-roformer-kim" || trimmed == "kim" || trimmed.contains("roformer") {
            return melBandRoformerKim.rawValue
        }
        return trimmed
    }

    public static func resolve(_ raw: String?) -> AccompanimentModelID? {
        let normalized = normalize(raw)
        if normalized == htDemucs.rawValue { return .htDemucs }
        if normalized == melBandRoformerKim.rawValue { return .melBandRoformerKim }
        return nil
    }
}

public struct AccompanimentModelSpec: Equatable, Identifiable, Sendable {
    public let id: AccompanimentModelID
    public let assetFileName: String
    public let localFileName: String
    public let releaseTag: String
    public let downloadURL: URL
    public let sha256SumsURL: URL
    public let pinnedSha256: String
    public let approximateBytes: Int64
    public let maxBytes: Int64
    public let platforms: [AccompanimentPlatform]

    public init(
        id: AccompanimentModelID,
        assetFileName: String,
        localFileName: String,
        releaseTag: String,
        downloadURL: URL,
        sha256SumsURL: URL,
        pinnedSha256: String,
        approximateBytes: Int64,
        maxBytes: Int64,
        platforms: [AccompanimentPlatform]
    ) {
        self.id = id
        self.assetFileName = assetFileName
        self.localFileName = localFileName
        self.releaseTag = releaseTag
        self.downloadURL = downloadURL
        self.sha256SumsURL = sha256SumsURL
        self.pinnedSha256 = pinnedSha256
        self.approximateBytes = approximateBytes
        self.maxBytes = maxBytes
        self.platforms = platforms
    }
}

public enum AccompanimentModelCatalog {
    public static let releaseTag = "models-v1"
    public static let releaseBaseURL = "https://github.com/ryotakx/king-of-kge/releases/download/models-v1"

    public static let htDemucs = AccompanimentModelSpec(
        id: .htDemucs,
        assetFileName: "ht-demucs-unified-v1.onnx",
        localFileName: "ht-demucs-unified-v1.onnx",
        releaseTag: releaseTag,
        downloadURL: URL(string: "\(releaseBaseURL)/ht-demucs-unified-v1.onnx")!,
        sha256SumsURL: URL(string: "\(releaseBaseURL)/SHA256SUMS.txt")!,
        pinnedSha256: "d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a",
        approximateBytes: 165_612_636,
        maxBytes: 400 * 1024 * 1024,
        platforms: [.ios, .macos]
    )

    public static let melBandRoformerKim = AccompanimentModelSpec(
        id: .melBandRoformerKim,
        assetFileName: "mel-band-roformer-kim-unified-v1.onnx",
        localFileName: "mel-band-roformer-kim-unified-v1.onnx",
        releaseTag: releaseTag,
        downloadURL: URL(string: "\(releaseBaseURL)/mel-band-roformer-kim-unified-v1.onnx")!,
        sha256SumsURL: URL(string: "\(releaseBaseURL)/SHA256SUMS.txt")!,
        pinnedSha256: "",
        approximateBytes: 450 * 1024 * 1024,
        maxBytes: 1200 * 1024 * 1024,
        platforms: [.macos]
    )

    public static func availableModels(for platform: AccompanimentPlatform) -> [AccompanimentModelSpec] {
        switch platform {
        case .ios:
            return [htDemucs]
        case .macos:
            return [htDemucs, melBandRoformerKim]
        }
    }

    public static func spec(for id: AccompanimentModelID, platform: AccompanimentPlatform) -> AccompanimentModelSpec? {
        availableModels(for: platform).first { $0.id == id }
    }
}

public enum ModelDownloadState: Equatable, Sendable {
    case notDownloaded
    case downloading(progress: Double, written: Int64, total: Int64)
    case verifying
    case ready(bytes: Int64)
    case failed(String)

    public var isReady: Bool {
        if case .ready = self { return true }
        return false
    }

    public var isBusy: Bool {
        switch self {
        case .downloading, .verifying:
            return true
        default:
            return false
        }
    }
}

@MainActor
@Observable
public final class AccompanimentModelManager {
    public typealias FileDownloader = @Sendable (
        _ url: URL,
        _ destination: URL,
        _ expectedTotal: Int64,
        _ maxBytes: Int64,
        _ onProgress: @escaping @Sendable (Int64, Int64) -> Void
    ) async throws -> Void

    public typealias ShaSumsFetcher = @Sendable (_ url: URL) async throws -> String

    private static let selectedModelDefaultsKey = "selected-accompaniment-model-id"

    public let platform: AccompanimentPlatform
    public let modelsDirectory: URL
    public private(set) var selectedModelID: AccompanimentModelID
    public private(set) var states: [AccompanimentModelID: ModelDownloadState] = [:]

    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let downloader: FileDownloader
    @ObservationIgnored private let shaSumsFetcher: ShaSumsFetcher
    @ObservationIgnored private var downloadTasks: [AccompanimentModelID: Task<Void, Never>] = [:]

    public var availableSpecs: [AccompanimentModelSpec] {
        AccompanimentModelCatalog.availableModels(for: platform)
    }

    public var activeReadyModelSpec: AccompanimentModelSpec? {
        guard let spec = AccompanimentModelCatalog.spec(for: selectedModelID, platform: platform),
              isReady(spec.id) else {
            return nil
        }
        return spec
    }

    public var activeReadyModelURL: URL? {
        guard let spec = activeReadyModelSpec else { return nil }
        return readyModelURL(for: spec.id)
    }

    public var hasAnyReadyModel: Bool {
        availableSpecs.contains { isReady($0.id) }
    }

    public init(
        platform: AccompanimentPlatform,
        modelsDirectory: URL? = nil,
        defaults: UserDefaults = .standard,
        downloader: FileDownloader? = nil,
        shaSumsFetcher: ShaSumsFetcher? = nil
    ) {
        self.platform = platform
        self.defaults = defaults
        let resolvedDir: URL
        if let modelsDirectory {
            resolvedDir = modelsDirectory
        } else {
            let support = (try? FileManager.default.url(
                for: .applicationSupportDirectory,
                in: .userDomainMask,
                appropriateFor: nil,
                create: true
            )) ?? FileManager.default.temporaryDirectory
            switch platform {
            case .ios:
                resolvedDir = support.appendingPathComponent("Models", isDirectory: true)
            case .macos:
                resolvedDir = support
                    .appendingPathComponent("Kareoke", isDirectory: true)
                    .appendingPathComponent("Models", isDirectory: true)
            }
        }
        self.modelsDirectory = resolvedDir
        Self.ensurePersistentDirectory(resolvedDir, excludeFromBackup: platform == .ios)

        let storedRaw = defaults.string(forKey: Self.selectedModelDefaultsKey)
        if let resolved = AccompanimentModelID.resolve(storedRaw),
           AccompanimentModelCatalog.spec(for: resolved, platform: platform) != nil {
            self.selectedModelID = resolved
        } else {
            self.selectedModelID = .htDemucs
        }

        self.downloader = downloader ?? Self.defaultDownloadFile
        self.shaSumsFetcher = shaSumsFetcher ?? Self.defaultFetchShaSums
        refreshStates()
    }

    public func isReady(_ id: AccompanimentModelID) -> Bool {
        if case .ready = states[id] { return true }
        return false
    }

    public func state(for id: AccompanimentModelID) -> ModelDownloadState {
        states[id] ?? .notDownloaded
    }

    public func readyModelURL(for id: AccompanimentModelID) -> URL? {
        guard let spec = AccompanimentModelCatalog.spec(for: id, platform: platform) else { return nil }
        let url = fileURL(for: spec)
        guard let size = Self.fileSize(at: url), size > 0 else { return nil }
        return url
    }

    public func selectModel(_ id: AccompanimentModelID) {
        guard AccompanimentModelCatalog.spec(for: id, platform: platform) != nil else { return }
        selectedModelID = id
        defaults.set(id.rawValue, forKey: Self.selectedModelDefaultsKey)
    }

    public func refreshStates() {
        for spec in availableSpecs {
            if downloadTasks[spec.id] != nil { continue }
            if let size = Self.fileSize(at: fileURL(for: spec)), size > 0 {
                states[spec.id] = .ready(bytes: size)
            } else {
                states[spec.id] = .notDownloaded
            }
        }
    }

    public func download(_ id: AccompanimentModelID) {
        guard let spec = AccompanimentModelCatalog.spec(for: id, platform: platform) else { return }
        if state(for: id).isBusy { return }
        downloadTasks[id]?.cancel()

        Self.ensurePersistentDirectory(modelsDirectory, excludeFromBackup: platform == .ios)
        let destURL = fileURL(for: spec)
        let partURL = modelsDirectory.appendingPathComponent(spec.localFileName + ".part")
        let hadExisting = (Self.fileSize(at: destURL) ?? 0) > 0
        states[id] = .downloading(progress: 0, written: 0, total: spec.approximateBytes)

        let downloader = self.downloader
        let shaSumsFetcher = self.shaSumsFetcher
        let excludeFromBackup = (platform == .ios)

        downloadTasks[id] = Task { [weak self] in
            guard let self else { return }
            defer {
                self.downloadTasks[id] = nil
                try? FileManager.default.removeItem(at: partURL)
            }
            do {
                guard AppUpdaterCore.isTrustedGithubURL(spec.downloadURL) else {
                    throw LibraryError(LBG("model.err.untrusted_url"))
                }
                try? FileManager.default.removeItem(at: partURL)

                try await downloader(
                    spec.downloadURL,
                    partURL,
                    spec.approximateBytes,
                    spec.maxBytes
                ) { written, total in
                    Task { @MainActor [weak self] in
                        guard let self, self.downloadTasks[id] != nil else { return }
                        let denom = total > 0 ? total : spec.approximateBytes
                        let frac = denom > 0 ? min(1.0, max(0.0, Double(written) / Double(denom))) : 0
                        self.states[id] = .downloading(progress: frac, written: written, total: denom)
                    }
                }
                try Task.checkCancellation()

                self.states[id] = .verifying
                let expected = try await Self.resolveExpectedSha256(for: spec, fetcher: shaSumsFetcher)
                try Task.checkCancellation()

                let actual = try await Task.detached(priority: .utility) {
                    try AppUpdaterCore.sha256Hex(of: partURL)
                }.value
                try Task.checkCancellation()

                guard Self.constantTimeEqualASCII(actual.lowercased(), expected.lowercased()) else {
                    try? FileManager.default.removeItem(at: partURL)
                    throw LibraryError(LBG("model.err.checksum"))
                }

                if excludeFromBackup {
                    var values = URLResourceValues()
                    values.isExcludedFromBackup = true
                    var mutablePart = partURL
                    try? mutablePart.setResourceValues(values)
                }

                let manager = FileManager.default
                if manager.fileExists(atPath: destURL.path) {
                    _ = try manager.replaceItemAt(destURL, withItemAt: partURL)
                } else {
                    try manager.moveItem(at: partURL, to: destURL)
                }
                if excludeFromBackup {
                    var values = URLResourceValues()
                    values.isExcludedFromBackup = true
                    var mutableDest = destURL
                    try? mutableDest.setResourceValues(values)
                }

                let finalSize = Self.fileSize(at: destURL) ?? spec.approximateBytes
                self.states[id] = .ready(bytes: finalSize)
            } catch is CancellationError {
                try? FileManager.default.removeItem(at: partURL)
                if hadExisting, let existingSize = Self.fileSize(at: destURL), existingSize > 0 {
                    self.states[id] = .ready(bytes: existingSize)
                } else {
                    self.states[id] = .notDownloaded
                }
            } catch {
                try? FileManager.default.removeItem(at: partURL)
                if hadExisting, let existingSize = Self.fileSize(at: destURL), existingSize > 0 {
                    self.states[id] = .ready(bytes: existingSize)
                } else {
                    self.states[id] = .failed(error.localizedDescription)
                }
            }
        }
    }

    public func cancelDownload(_ id: AccompanimentModelID) {
        downloadTasks[id]?.cancel()
    }

    public func deleteModel(_ id: AccompanimentModelID) {
        downloadTasks[id]?.cancel()
        downloadTasks[id] = nil
        guard let spec = AccompanimentModelCatalog.spec(for: id, platform: platform) else { return }
        let destURL = fileURL(for: spec)
        let partURL = modelsDirectory.appendingPathComponent(spec.localFileName + ".part")
        try? FileManager.default.removeItem(at: destURL)
        try? FileManager.default.removeItem(at: partURL)
        states[id] = .notDownloaded
    }

    private func fileURL(for spec: AccompanimentModelSpec) -> URL {
        modelsDirectory.appendingPathComponent(spec.localFileName)
    }

    private static func ensurePersistentDirectory(_ dir: URL, excludeFromBackup: Bool) {
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        if excludeFromBackup {
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            var mutableDir = dir
            try? mutableDir.setResourceValues(values)
        }
    }

    private static func fileSize(at url: URL) -> Int64? {
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let number = attrs[.size] as? NSNumber else {
            return nil
        }
        return number.int64Value
    }

    private static func resolveExpectedSha256(
        for spec: AccompanimentModelSpec,
        fetcher: ShaSumsFetcher
    ) async throws -> String {
        let pinned = spec.pinnedSha256.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if isValidSha256Hex(pinned) {
            return pinned
        }
        guard AppUpdaterCore.isTrustedGithubURL(spec.sha256SumsURL) else {
            throw LibraryError(LBG("model.err.checksum"))
        }
        let sums = try await fetcher(spec.sha256SumsURL)
        guard let parsed = AppUpdaterCore.parseSha256Sum(sums, filename: spec.assetFileName) else {
            throw LibraryError(LBG("model.err.checksum"))
        }
        return parsed
    }

    private static func isValidSha256Hex(_ value: String) -> Bool {
        value.count == 64 && value.allSatisfy { ("0"..."9").contains($0) || ("a"..."f").contains($0) }
    }

    private static func constantTimeEqualASCII(_ a: String, _ b: String) -> Bool {
        let ab = Array(a.utf8)
        let bb = Array(b.utf8)
        guard ab.count == bb.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<ab.count {
            diff |= ab[i] ^ bb[i]
        }
        return diff == 0
    }

    private nonisolated static func defaultFetchShaSums(_ url: URL) async throws -> String {
        guard AppUpdaterCore.isTrustedGithubURL(url) else {
            throw LibraryError(LBG("model.err.untrusted_url"))
        }
        var request = URLRequest(url: url)
        request.timeoutInterval = 20
        request.setValue("KingOfKge/\(AppUpdaterCore.currentVersion)", forHTTPHeaderField: "User-Agent")
        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse,
              (200...299).contains(http.statusCode),
              let finalURL = http.url,
              AppUpdaterCore.isTrustedGithubURL(finalURL),
              data.count <= 2 * 1024 * 1024,
              let text = String(data: data, encoding: .utf8) else {
            throw LibraryError(LBG("model.err.checksum"))
        }
        return text
    }

    private nonisolated static func defaultDownloadFile(
        url: URL,
        destination: URL,
        expectedTotal: Int64,
        maxBytes: Int64,
        onProgress: @escaping @Sendable (Int64, Int64) -> Void
    ) async throws {
        guard AppUpdaterCore.isTrustedGithubURL(url) else {
            throw LibraryError(LBG("model.err.untrusted_url"))
        }
        let state = ModelSessionHolder()
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                let delegate = ModelDownloadDelegate(
                    destination: destination,
                    expectedTotal: expectedTotal,
                    maxBytes: maxBytes,
                    onProgress: onProgress,
                    onFinish: { result in
                        state.invalidate()
                        continuation.resume(with: result)
                    }
                )
                let config = URLSessionConfiguration.ephemeral
                config.timeoutIntervalForRequest = 30
                config.timeoutIntervalForResource = 1800
                let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
                var request = URLRequest(url: url)
                request.setValue("KingOfKge/\(AppUpdaterCore.currentVersion)", forHTTPHeaderField: "User-Agent")
                let task = session.downloadTask(with: request)
                state.set(session: session, task: task)
                task.resume()
            }
        } onCancel: {
            state.cancel()
        }
    }
}

private final class ModelSessionHolder: @unchecked Sendable {
    private let lock = NSLock()
    private var session: URLSession?
    private var task: URLSessionDownloadTask?
    private var cancelled = false

    func set(session: URLSession, task: URLSessionDownloadTask) {
        lock.lock()
        let wasCancelled = cancelled
        if !wasCancelled {
            self.session = session
            self.task = task
        }
        lock.unlock()
        if wasCancelled {
            task.cancel()
            session.invalidateAndCancel()
        }
    }

    func cancel() {
        lock.lock()
        cancelled = true
        let activeTask = task
        let activeSession = session
        task = nil
        session = nil
        lock.unlock()
        activeTask?.cancel()
        activeSession?.invalidateAndCancel()
    }

    func invalidate() {
        lock.lock()
        let activeSession = session
        task = nil
        session = nil
        lock.unlock()
        activeSession?.finishTasksAndInvalidate()
    }
}

private final class ModelDownloadDelegate: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    private let destination: URL
    private let expectedTotal: Int64
    private let maxBytes: Int64
    private let onProgress: @Sendable (Int64, Int64) -> Void
    private var onFinish: (@Sendable (Result<Void, Error>) -> Void)?
    private var lastUpdate = ContinuousClock.now
    private let finishLock = NSLock()

    init(
        destination: URL,
        expectedTotal: Int64,
        maxBytes: Int64,
        onProgress: @escaping @Sendable (Int64, Int64) -> Void,
        onFinish: @escaping @Sendable (Result<Void, Error>) -> Void
    ) {
        self.destination = destination
        self.expectedTotal = expectedTotal
        self.maxBytes = maxBytes
        self.onProgress = onProgress
        self.onFinish = onFinish
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        if totalBytesWritten > maxBytes {
            finish(.failure(LibraryError(LBG("model.err.too_large"))))
            downloadTask.cancel()
            return
        }
        let now = ContinuousClock.now
        guard now - lastUpdate >= .milliseconds(120) else { return }
        lastUpdate = now
        let total = totalBytesExpectedToWrite > 0 ? totalBytesExpectedToWrite : expectedTotal
        onProgress(totalBytesWritten, total)
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        if let url = request.url, AppUpdaterCore.isTrustedGithubURL(url) {
            completionHandler(request)
        } else {
            completionHandler(nil)
            finish(.failure(LibraryError(LBG("model.err.untrusted_url"))))
            task.cancel()
        }
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {
        if let http = downloadTask.response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            finish(.failure(LibraryError(LBG("update.err.http", http.statusCode))))
            return
        }
        do {
            let attrs = try FileManager.default.attributesOfItem(atPath: location.path)
            let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0
            if size <= 0 || size > maxBytes {
                throw LibraryError(LBG("model.err.too_large"))
            }
            try? FileManager.default.removeItem(at: destination)
            try FileManager.default.moveItem(at: location, to: destination)
            finish(.success(()))
        } catch {
            finish(.failure(error))
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let error else { return }
        let ns = error as NSError
        if ns.domain == NSURLErrorDomain && ns.code == NSURLErrorCancelled {
            finish(.failure(CancellationError()))
        } else {
            finish(.failure(error))
        }
    }

    private func finish(_ result: Result<Void, Error>) {
        finishLock.lock()
        let callback = onFinish
        onFinish = nil
        finishLock.unlock()
        callback?(result)
    }
}
