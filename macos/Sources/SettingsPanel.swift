import AppKit
import CryptoKit
import SwiftUI

struct ReleaseInfo: Equatable, Sendable {
    let version: String
    let tag: String
    let notes: String
    let htmlURL: URL
    let assetName: String?
    let assetURL: URL?
    let assetSize: Int64
    let sha256URL: URL?
}

@MainActor @Observable final class AppUpdater {
    enum State: Equatable {
        case idle
        case checking
        case upToDate(String)
        case available(ReleaseInfo)
        case downloading(ReleaseInfo, Double, Int64, Int64)
        case verifying(ReleaseInfo)
        case ready(ReleaseInfo, URL)
        case failed(String)
    }

    static let latestReleaseURL = URL(string: "https://api.github.com/repos/ryotakx/king-of-kge/releases/latest")!
    static let fallbackReleasePage = URL(string: "https://github.com/ryotakx/king-of-kge/releases")!

    static var currentVersion: String {
        (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? "1.5.0"
    }

    private(set) var state: State = .idle
    @ObservationIgnored private var activeTask: Task<Void, Never>?
    @ObservationIgnored private var downloadSession: URLSession?
    @ObservationIgnored private var downloadTask: URLSessionDownloadTask?

    static func isNewerVersion(_ remote: String, than current: String) -> Bool {
        func parts(_ raw: String) -> [Int] {
            var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if s.lowercased().hasPrefix("v") { s.removeFirst() }
            if let cut = s.firstIndex(where: { $0 == "-" || $0 == "+" }) {
                s = String(s[..<cut])
            }
            return s.split(separator: ".").map { Int($0) ?? 0 }
        }
        let r = parts(remote)
        let c = parts(current)
        let count = max(r.count, c.count)
        for i in 0..<count {
            let rv = i < r.count ? r[i] : 0
            let cv = i < c.count ? c[i] : 0
            if rv != cv { return rv > cv }
        }
        return false
    }

    static func parseSha256Sum(_ text: String, filename: String) -> String? {
        let target = URL(fileURLWithPath: filename).lastPathComponent
        for rawLine in text.split(whereSeparator: \.isNewline) {
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !line.isEmpty else { continue }
            let fields = line.split(maxSplits: 1, omittingEmptySubsequences: true, whereSeparator: { $0 == " " || $0 == "\t" })
            guard fields.count == 2 else { continue }
            let digest = String(fields[0]).lowercased()
            var file = String(fields[1]).trimmingCharacters(in: .whitespacesAndNewlines)
            if file.hasPrefix("*") { file.removeFirst() }
            let base = URL(fileURLWithPath: file).lastPathComponent
            if (file == target || base == target),
               digest.count == 64,
               digest.allSatisfy({ ("0"..."9").contains($0) || ("a"..."f").contains($0) }) {
                return digest
            }
        }
        return nil
    }

    func checkForUpdates() {
        switch state {
        case .checking, .downloading, .verifying:
            return
        default:
            break
        }
        activeTask?.cancel()
        state = .checking
        let current = Self.currentVersion
        activeTask = Task {
            do {
                var req = URLRequest(url: Self.latestReleaseURL)
                req.timeoutInterval = 15
                req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
                req.setValue("KingOfKge/\(current)", forHTTPHeaderField: "User-Agent")
                let (data, resp) = try await URLSession.shared.data(for: req)
                try Task.checkCancellation()
                if let http = resp as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                    if http.statusCode == 404 {
                        state = .upToDate(current)
                        return
                    }
                    throw LibraryError(L("update.err.http", http.statusCode))
                }
                let info = try Self.parseReleasePayload(data)
                if Self.isNewerVersion(info.version, than: current) {
                    state = .available(info)
                } else {
                    state = .upToDate(current)
                }
            } catch is CancellationError {
                state = .idle
            } catch {
                state = .failed(error.localizedDescription)
            }
        }
    }

    func downloadAndOpen(_ info: ReleaseInfo) {
        guard let assetURL = info.assetURL, let assetName = info.assetName,
              assetURL.scheme?.lowercased() == "https" else {
            openInBrowser(info.htmlURL)
            return
        }
        cancelDownload(resetToAvailable: nil)
        state = .downloading(info, 0, 0, info.assetSize)
        activeTask = Task { [weak self] in
            guard let self else { return }
            do {
                let caches = try FileManager.default.url(for: .cachesDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
                let updatesDir = caches.appendingPathComponent("KareokeUpdates", isDirectory: true)
                try? FileManager.default.createDirectory(at: updatesDir, withIntermediateDirectories: true)
                if let old = try? FileManager.default.contentsOfDirectory(at: updatesDir, includingPropertiesForKeys: nil) {
                    for item in old { try? FileManager.default.removeItem(at: item) }
                }
                let safeName = URL(fileURLWithPath: assetName).lastPathComponent
                let partURL = updatesDir.appendingPathComponent(safeName + ".part")
                let destURL = updatesDir.appendingPathComponent(safeName)

                try await downloadFile(from: assetURL, to: partURL, expectedTotal: info.assetSize) { [weak self] written, total in
                    guard let self else { return }
                    let denom = total > 0 ? total : info.assetSize
                    let frac = denom > 0 ? min(1.0, max(0.0, Double(written) / Double(denom))) : 0
                    self.state = .downloading(info, frac, written, denom)
                }
                try Task.checkCancellation()

                if let shaURL = info.sha256URL, shaURL.scheme?.lowercased() == "https" {
                    state = .verifying(info)
                    var req = URLRequest(url: shaURL)
                    req.timeoutInterval = 15
                    req.setValue("KingOfKge/\(Self.currentVersion)", forHTTPHeaderField: "User-Agent")
                    let (shaData, shaResp) = try await URLSession.shared.data(for: req)
                    if let http = shaResp as? HTTPURLResponse, (200...299).contains(http.statusCode),
                       let text = String(data: shaData, encoding: .utf8),
                       let expected = Self.parseSha256Sum(text, filename: safeName) {
                        let actual = try await Task.detached(priority: .utility) {
                            try Self.sha256Hex(of: partURL)
                        }.value
                        guard actual == expected else {
                            try? FileManager.default.removeItem(at: partURL)
                            throw LibraryError(L("update.err.checksum"))
                        }
                    }
                }
                try Task.checkCancellation()

                try? FileManager.default.removeItem(at: destURL)
                try FileManager.default.moveItem(at: partURL, to: destURL)
                state = .ready(info, destURL)
                NSWorkspace.shared.open(destURL)
            } catch is CancellationError {
                state = .available(info)
            } catch {
                state = .failed(error.localizedDescription)
            }
        }
    }

    func cancelDownload(resetToAvailable info: ReleaseInfo? = nil) {
        downloadTask?.cancel()
        downloadTask = nil
        downloadSession?.invalidateAndCancel()
        downloadSession = nil
        activeTask?.cancel()
        activeTask = nil
        if let info {
            state = .available(info)
        }
    }

    func openInBrowser(_ url: URL) {
        NSWorkspace.shared.open(url)
    }

    private func downloadFile(from url: URL, to destination: URL, expectedTotal: Int64,
                              onProgress: @escaping @MainActor (Int64, Int64) -> Void) async throws {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                let delegate = DMGDownloadDelegate(
                    destination: destination,
                    expectedTotal: expectedTotal,
                    onProgress: { written, total in
                        Task { @MainActor in onProgress(written, total) }
                    },
                    onFinish: { result in
                        continuation.resume(with: result)
                    }
                )
                let config = URLSessionConfiguration.ephemeral
                config.timeoutIntervalForRequest = 30
                config.timeoutIntervalForResource = 600
                let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
                var req = URLRequest(url: url)
                req.setValue("KingOfKge/\(Self.currentVersion)", forHTTPHeaderField: "User-Agent")
                let task = session.downloadTask(with: req)
                self.downloadSession = session
                self.downloadTask = task
                task.resume()
            }
        } onCancel: {
            Task { @MainActor in
                self.downloadTask?.cancel()
                self.downloadSession?.invalidateAndCancel()
            }
        }
        downloadSession?.finishTasksAndInvalidate()
        downloadSession = nil
        downloadTask = nil
    }

    private nonisolated static func sha256Hex(of fileURL: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: fileURL)
        defer { try? handle.close() }
        var hasher = SHA256()
        while let chunk = try handle.read(upToCount: 64 * 1024), !chunk.isEmpty {
            hasher.update(data: chunk)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }

    static func parseReleasePayload(_ data: Data) throws -> ReleaseInfo {
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tag = json["tag_name"] as? String else {
            throw LibraryError(L("update.err.invalid_response"))
        }
        let version = tag.lowercased().hasPrefix("v") ? String(tag.dropFirst()) : tag
        let notes = (json["body"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let htmlString = json["html_url"] as? String ?? ""
        let htmlURL = (URL(string: htmlString).flatMap { $0.scheme?.lowercased() == "https" ? $0 : nil }) ?? Self.fallbackReleasePage

        var dmgName: String?
        var dmgURL: URL?
        var dmgSize: Int64 = 0
        var shaURL: URL?

        if let assets = json["assets"] as? [[String: Any]] {
            for asset in assets {
                guard let name = asset["name"] as? String,
                      let rawURL = asset["browser_download_url"] as? String,
                      let url = URL(string: rawURL), url.scheme?.lowercased() == "https" else { continue }
                if name == "SHA256SUMS.txt" {
                    shaURL = url
                } else if name.lowercased().hasSuffix(".dmg") && (dmgURL == nil || name.lowercased().contains("macos")) {
                    dmgName = name
                    dmgURL = url
                    dmgSize = (asset["size"] as? NSNumber)?.int64Value ?? 0
                }
            }
        }
        return ReleaseInfo(
            version: version,
            tag: tag,
            notes: notes,
            htmlURL: htmlURL,
            assetName: dmgName,
            assetURL: dmgURL,
            assetSize: dmgSize,
            sha256URL: shaURL
        )
    }
}

private final class DMGDownloadDelegate: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    private let destination: URL
    private let expectedTotal: Int64
    private let onProgress: @Sendable (Int64, Int64) -> Void
    private var onFinish: (@Sendable (Result<Void, Error>) -> Void)?
    private var lastUpdate = ContinuousClock.now

    init(destination: URL, expectedTotal: Int64,
         onProgress: @escaping @Sendable (Int64, Int64) -> Void,
         onFinish: @escaping @Sendable (Result<Void, Error>) -> Void) {
        self.destination = destination
        self.expectedTotal = expectedTotal
        self.onProgress = onProgress
        self.onFinish = onFinish
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64,
                    totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        let now = ContinuousClock.now
        guard now - lastUpdate >= .milliseconds(100) else { return }
        lastUpdate = now
        let total = totalBytesExpectedToWrite > 0 ? totalBytesExpectedToWrite : expectedTotal
        onProgress(totalBytesWritten, total)
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        if let http = downloadTask.response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            finish(.failure(NSError(domain: "AppUpdater", code: http.statusCode,
                                    userInfo: [NSLocalizedDescriptionKey: "HTTP \(http.statusCode)"])))
            return
        }
        do {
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
        guard let cb = onFinish else { return }
        onFinish = nil
        cb(result)
    }
}

struct SettingsPanel: View {
    @Bindable var workspace: Workspace
    let palette: Palette
    @Binding var theme: String
    @Binding var appearance: String
    let onCloseWithAction: (@escaping () -> Void) -> Void
    let onOpenPairing: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var copiedXattr = false

    var body: some View {
        let language = AppLanguage.shared
        VStack(spacing: 0) {
            HStack {
                Text(L("settings.title"))
                    .font(.system(size: 22, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button(L("common.done")) {
                    workspace.settings = false
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 32, horizontalPadding: 14, fontSize: 13))
                .keyboardShortcut(.cancelAction)
            }
            .padding(.horizontal, 24)
            .padding(.top, 20)
            .padding(.bottom, 14)

            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    appearanceCard
                    accompanimentCard
                    linkedFoldersCard
                    deviceSyncCard
                    storageCard
                    languageCard(language)
                    updateCard

                    Text(L("settings.version_fmt", AppUpdater.currentVersion))
                        .font(.caption)
                        .foregroundStyle(palette.muted)
                        .frame(maxWidth: .infinity)
                        .padding(.top, 4)
                        .padding(.bottom, 6)
                }
                .padding(.horizontal, 24)
                .padding(.bottom, 22)
            }
            .scrollIndicators(.hidden)
        }
        .frame(width: 540, height: 610)
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .background(palette.bg)
        .presentationBackground(palette.bg)
    }

    private var appearanceCard: some View {
        MorandiCard(palette: palette) {
            Text(L("settings.appearance"))
                .font(.system(size: 16, weight: .bold))
                .foregroundStyle(palette.ink)
                .accessibilityAddTraits(.isHeader)

            VStack(alignment: .leading, spacing: 8) {
                Text(L("settings.night_mode"))
                    .font(.system(size: 12.5, weight: .medium))
                    .foregroundStyle(palette.secondary)

                SegmentedPillControl(
                    items: [
                        .init(id: "system", title: L("settings.night_mode.system")),
                        .init(id: "light", title: L("settings.night_mode.light")),
                        .init(id: "dark", title: L("settings.night_mode.dark"))
                    ],
                    selection: $appearance,
                    palette: palette,
                    primaryIndicator: true,
                    height: 38
                )
            }

            VStack(alignment: .leading, spacing: 10) {
                Text(L("settings.theme_color"))
                    .font(.system(size: 12.5, weight: .medium))
                    .foregroundStyle(palette.secondary)

                HStack(spacing: 12) {
                    ForEach(Array(Palette.names.enumerated()), id: \.element) { index, choice in
                        let choicePalette = Palette(choice, dark: palette.isDark)
                        let selected = theme == choice
                        Button {
                            withAnimation(reduceMotion ? nil : .spring(response: 0.28, dampingFraction: 0.76)) {
                                theme = choice
                            }
                        } label: {
                            ZStack {
                                if selected {
                                    Circle()
                                        .strokeBorder(palette.primary, lineWidth: 2.5)
                                        .frame(width: 44, height: 44)
                                }
                                Circle()
                                    .fill(choicePalette.primary)
                                    .frame(width: 34, height: 34)
                                if selected {
                                    Image(systemName: "checkmark")
                                        .font(.system(size: 13, weight: .bold))
                                        .foregroundStyle(choicePalette.onPrimary)
                                }
                            }
                            .frame(maxWidth: .infinity, minHeight: 46)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(SpringPressButtonStyle(scale: 0.92))
                        .accessibilityLabel(L("settings.swatch.a11y", index + 1))
                        .accessibilityAddTraits(selected ? .isSelected : [])
                    }
                }
            }
        }
    }

    private var accompanimentCard: some View {
        let complete = workspace.songs.count { $0.accompaniment != nil }
        return MorandiCard(palette: palette) {
            Text(L("settings.accompaniment"))
                .font(.system(size: 16, weight: .bold))
                .foregroundStyle(palette.ink)
                .accessibilityAddTraits(.isHeader)

            HStack {
                Text(L("settings.auto_generate"))
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(palette.ink)
                    .accessibilityHidden(true)
                Spacer()
                MorandiToggle(
                    isOn: Binding(get: { workspace.autoGenerate }, set: workspace.setAutoGenerate),
                    palette: palette,
                    accessibilityLabel: L("settings.auto_generate")
                )
            }

            HStack {
                Text(L("settings.generated_count.label"))
                Spacer()
                Text(L("settings.generated_count.val", complete, workspace.songs.count))
                    .fontWeight(.bold)
                    .foregroundStyle(palette.ink)
                    .monospacedDigit()
            }
            .font(.system(size: 13))
            .foregroundStyle(palette.secondary)

            if let id = workspace.generating, let song = workspace.songs.first(where: { $0.id == id }) {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text(song.title).lineLimit(1)
                        Spacer()
                        Text("\(Int(workspace.generationProgress * 100))%")
                            .fontWeight(.bold)
                            .foregroundStyle(palette.primary)
                            .monospacedDigit()
                    }
                    .font(.system(size: 12.5))

                    GeometryReader { area in
                        Capsule()
                            .fill(palette.primary)
                            .frame(width: max(8, area.size.width * workspace.generationProgress))
                    }
                    .frame(height: 7)
                    .background(palette.surfaceVariant, in: Capsule())
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(L("settings.generating.a11y", song.title))
                    .accessibilityValue("\(Int(workspace.generationProgress * 100))%")
                }
            } else if let failed = workspace.songs.first(where: { workspace.generationFailures[$0.id] != nil }),
                      let message = workspace.generationFailures[failed.id] {
                HStack(spacing: 10) {
                    Text("「\(failed.title)」\(message)")
                        .font(.caption)
                        .foregroundStyle(palette.danger)
                    Spacer()
                    Button(L("common.retry")) {
                        workspace.generate(failed)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 30, horizontalPadding: 12, fontSize: 12))
                }
            }
        }
    }

    private var linkedFoldersCard: some View {
        MorandiCard(palette: palette) {
            HStack {
                Text(L("settings.linked_folders"))
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button(L("settings.link_folder_btn")) {
                    onCloseWithAction(workspace.chooseFolder)
                }
                .disabled(workspace.busy)
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 30, horizontalPadding: 12, fontSize: 12))
            }

            if workspace.folders.isEmpty {
                Text(L("settings.linked_folders.empty"))
                    .font(.system(size: 13))
                    .foregroundStyle(palette.secondary)
            } else {
                VStack(spacing: 8) {
                    ForEach(workspace.folders) { folder in
                        HStack(spacing: 10) {
                            Label(folder.name, systemImage: "folder.fill")
                                .font(.system(size: 13.5, weight: .medium))
                                .foregroundStyle(palette.ink)
                                .lineLimit(1)
                            Spacer()
                            Button(L("settings.scan")) {
                                onCloseWithAction { workspace.scan(folder) }
                            }
                            .disabled(workspace.busy)
                            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 28, horizontalPadding: 11, fontSize: 12))

                            Button(L("settings.unlink")) {
                                workspace.forget(folder)
                            }
                            .disabled(workspace.busy)
                            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .danger, height: 28, horizontalPadding: 11, fontSize: 12))
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .background(palette.surfaceVariant.opacity(0.65), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                }
            }
        }
    }

    private var deviceSyncCard: some View {
        let link = workspace.deviceLink
        return MorandiCard(palette: palette) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(L("settings.device_sync"))
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(palette.ink)
                        .accessibilityAddTraits(.isHeader)
                    if let phone = link.phone {
                        Text(link.connected ? L("settings.device_sync.connected", phone) : L("settings.device_sync.reconnecting", phone))
                            .font(.system(size: 12.5))
                            .foregroundStyle(link.connected ? palette.primary : palette.secondary)
                    } else {
                        Text(L("settings.device_sync.idle"))
                            .font(.system(size: 12.5))
                            .foregroundStyle(palette.secondary)
                    }
                }
                Spacer()
                Button(L("settings.device_sync.open")) {
                    onCloseWithAction(onOpenPairing)
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 34, horizontalPadding: 14, fontSize: 12.5))
            }
        }
    }

    private var storageCard: some View {
        let storage = workspace.storage
        let items = [
            (L("settings.storage.original"), storage.original, palette.primary),
            (L("settings.storage.accompaniment"), storage.accompaniment, palette.primary.opacity(0.50)),
            (L("settings.storage.cache"), storage.cache, palette.muted)
        ]

        return MorandiCard(palette: palette) {
            HStack {
                Text(L("settings.storage"))
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Text(L("settings.storage.songs", workspace.songs.count))
                    .font(.system(size: 11.5, weight: .bold))
                    .foregroundStyle(palette.primary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(palette.tint, in: Capsule())
                    .monospacedDigit()
            }

            Text(ByteCountFormatter.string(fromByteCount: storage.total, countStyle: .file))
                .font(.system(size: 22, weight: .bold))
                .foregroundStyle(palette.ink)
                .monospacedDigit()

            GeometryReader { measure in
                HStack(spacing: 1) {
                    ForEach(items, id: \.0) { _, bytes, color in
                        let width = storage.total > 0 ? measure.size.width * Double(bytes) / Double(storage.total) : 0
                        if width > 0 {
                            Rectangle()
                                .fill(color)
                                .frame(width: width)
                        }
                    }
                }
            }
            .frame(height: 9)
            .background(palette.surfaceVariant)
            .clipShape(Capsule())
            .accessibilityHidden(true)

            HStack(spacing: 12) {
                ForEach(items, id: \.0) { name, bytes, color in
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            RoundedRectangle(cornerRadius: 2.5, style: .continuous)
                                .fill(color)
                                .frame(width: 8, height: 8)
                            Text(name)
                                .foregroundStyle(palette.secondary)
                        }
                        Text(ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file))
                            .fontWeight(.bold)
                            .foregroundStyle(palette.ink)
                            .monospacedDigit()
                    }
                    .font(.caption)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }

    private func languageCard(_ language: AppLanguage) -> some View {
        MorandiCard(palette: palette) {
            VStack(alignment: .leading, spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(L("settings.language"))
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(palette.ink)
                        .accessibilityAddTraits(.isHeader)
                    Text(L("settings.language.desc"))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                }

                SegmentedPillControl(
                    items: [
                        .init(id: "zh-Hans", title: L("settings.language.zh")),
                        .init(id: "en", title: L("settings.language.en"))
                    ],
                    selection: Binding(get: { language.code }, set: { language.code = $0 }),
                    palette: palette,
                    primaryIndicator: true,
                    height: 36
                )
            }
        }
    }

    private var updateCard: some View {
        let updater = workspace.updater
        let checking: Bool = {
            if case .checking = updater.state { return true }
            if case .downloading = updater.state { return true }
            if case .verifying = updater.state { return true }
            return false
        }()

        return MorandiCard(palette: palette) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(L("settings.update"))
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(palette.ink)
                        .accessibilityAddTraits(.isHeader)
                    Text(L("update.current_version", AppUpdater.currentVersion))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                }
                Spacer()
                Button(L("update.check")) {
                    updater.checkForUpdates()
                }
                .disabled(checking)
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 34, horizontalPadding: 14, fontSize: 12.5))
            }

            switch updater.state {
            case .idle:
                EmptyView()
            case .checking:
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text(L("update.checking"))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                }
            case .upToDate(let current):
                HStack(spacing: 6) {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(palette.primary)
                    Text(L("update.up_to_date", current))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                }
            case .failed(let reason):
                Text(reason)
                    .font(.system(size: 12.5))
                    .foregroundStyle(palette.danger)
                    .fixedSize(horizontal: false, vertical: true)
            case .available(let info):
                releaseHeader(info)
                releaseNotesView(info.notes)
                HStack(spacing: 10) {
                    if info.assetURL != nil {
                        Button(L("update.download_open_dmg")) {
                            updater.downloadAndOpen(info)
                        }
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 34, horizontalPadding: 14, fontSize: 12.5))
                    }
                    Button(L("update.open_github")) {
                        updater.openInBrowser(info.htmlURL)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 34, horizontalPadding: 14, fontSize: 12.5))
                }
            case .downloading(let info, let fraction, let done, let total):
                releaseHeader(info)
                VStack(alignment: .leading, spacing: 6) {
                    GeometryReader { area in
                        Capsule()
                            .fill(palette.primary)
                            .frame(width: max(8, area.size.width * min(1.0, max(0.0, fraction))))
                    }
                    .frame(height: 7)
                    .background(palette.surfaceVariant, in: Capsule())

                    HStack {
                        let doneStr = ByteCountFormatter.string(fromByteCount: done, countStyle: .file)
                        let totalStr = total > 0 ? ByteCountFormatter.string(fromByteCount: total, countStyle: .file) : "—"
                        Text("\(doneStr) / \(totalStr)")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(palette.secondary)
                        Spacer()
                        Button(L("common.cancel")) {
                            updater.cancelDownload(resetToAvailable: info)
                        }
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 28, horizontalPadding: 12, fontSize: 12))
                    }
                }
            case .verifying(let info):
                releaseHeader(info)
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text(L("update.verifying"))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                }
            case .ready(let info, let dmgURL):
                releaseHeader(info)
                Text(L("update.macos_ready_hint"))
                    .font(.system(size: 12))
                    .foregroundStyle(palette.secondary)
                    .fixedSize(horizontal: false, vertical: true)

                let cmd = "xattr -dr com.apple.quarantine \"/Applications/K歌之王.app\""
                HStack(spacing: 8) {
                    Text(cmd)
                        .font(.system(size: 11, design: .monospaced))
                        .foregroundStyle(palette.ink)
                        .lineLimit(1)
                        .truncationMode(.middle)
                        .textSelection(.enabled)
                    Spacer()
                    Button(L(copiedXattr ? "pairing.pin.copied" : "pairing.pin.copy")) {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(cmd, forType: .string)
                        copiedXattr = true
                        Task {
                            try? await Task.sleep(for: .seconds(1.5))
                            copiedXattr = false
                        }
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 26, horizontalPadding: 10, fontSize: 11.5))
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .background(palette.surfaceVariant.opacity(0.7), in: RoundedRectangle(cornerRadius: 10, style: .continuous))

                HStack(spacing: 10) {
                    Button(L("update.reopen_dmg")) {
                        updater.openInBrowser(dmgURL)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 34, horizontalPadding: 14, fontSize: 12.5))

                    Button(L("update.open_github")) {
                        updater.openInBrowser(info.htmlURL)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 34, horizontalPadding: 14, fontSize: 12.5))
                }
            }
        }
    }

    @ViewBuilder
    private func releaseHeader(_ info: ReleaseInfo) -> some View {
        HStack(spacing: 8) {
            Text(L("update.new_version_found", info.version))
                .font(.system(size: 13.5, weight: .bold))
                .foregroundStyle(palette.primary)
            Spacer()
            if info.assetSize > 0 {
                Text(ByteCountFormatter.string(fromByteCount: info.assetSize, countStyle: .file))
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(palette.secondary)
            }
        }
    }

    @ViewBuilder
    private func releaseNotesView(_ notes: String) -> some View {
        if !notes.isEmpty {
            ScrollView {
                Text(notes)
                    .font(.system(size: 12))
                    .foregroundStyle(palette.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .textSelection(.enabled)
            }
            .frame(maxHeight: 110)
            .padding(10)
            .background(palette.surfaceVariant.opacity(0.65), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
    }
}
