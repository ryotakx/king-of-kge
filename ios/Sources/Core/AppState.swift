import Foundation
import Observation
import UIKit

enum LibrarySortField: String, CaseIterable {
    case imported
    case title
    case artist
}

enum LibrarySortDirection: String {
    case descending
    case ascending
}

enum MainTab: Int {
    case library = 0
    case settings = 1
}

enum ActiveSheet: Identifiable {
    case importMenu
    case sort
    case trackActions(Song)
    case rename(Song)
    case deleteConfirm(Song)
    case devicePairing
    case browserTransfer

    var id: String {
        switch self {
        case .importMenu: return "importMenu"
        case .sort: return "sort"
        case .trackActions(let s): return "trackActions-\(s.id)"
        case .rename(let s): return "rename-\(s.id)"
        case .deleteConfirm(let s): return "deleteConfirm-\(s.id)"
        case .devicePairing: return "devicePairing"
        case .browserTransfer: return "browserTransfer"
        }
    }
}

enum FilePickerTarget: Identifiable {
    case libraryImport
    case songLyrics(Song)
    case songAccompaniment(Song)

    var id: String {
        switch self {
        case .libraryImport: return "libraryImport"
        case .songLyrics(let s): return "lyrics-\(s.id)"
        case .songAccompaniment(let s): return "accomp-\(s.id)"
        }
    }
}

@MainActor @Observable final class AppState {
    let player = Playback()
    let devicePairing = DevicePairingClient()
    let updater = AppUpdater()

    var selectedTab: MainTab = .library
    var practiceExpanded = false
    var activeSheet: ActiveSheet?
    var filePicker: FilePickerTarget?

    var songs: [Song] = []
    var storage = LibraryStorage()
    var search = ""
    var searchVisible = false
    var hasAccompaniment = false
    var sortField: LibrarySortField = .imported {
        didSet { preferences.set(sortField.rawValue, forKey: "library-sort-field") }
    }
    var sortDirection: LibrarySortDirection = .descending {
        didSet { preferences.set(sortDirection.rawValue, forKey: "library-sort-direction") }
    }

    var autoGenerate = true
    var generating: String?
    var generationProgress = 0.0
    var generationFailures: [String: String] = [:]

    var busy = false
    var error: String?
    var toastMessage: String?
    var romajiRevision = 0

    @ObservationIgnored let library: TrackLibrary?
    @ObservationIgnored private let autoLyrics = AutoLyricsCoordinator()
    @ObservationIgnored private let preferences = UserDefaults.standard
    @ObservationIgnored private var initialized = false
    @ObservationIgnored private var selection = UUID()
    @ObservationIgnored private var playOnLoad = false
    @ObservationIgnored private(set) var loadingSong: Song?
    @ObservationIgnored private var generationTask: Task<Void, Never>?
    @ObservationIgnored private var requested: Set<String> = []
    @ObservationIgnored private var generationIsAutomatic = false
    @ObservationIgnored private var transferPausedGeneration = false
    @ObservationIgnored private var toastTask: Task<Void, Never>?
    @ObservationIgnored private var generationBgTask: UIBackgroundTaskIdentifier = .invalid
    @ObservationIgnored private var pendingAfterSheet: (() -> Void)?

    init() {
        do {
            library = try TrackLibrary()
        } catch {
            library = nil
            self.error = error.localizedDescription
        }
        autoGenerate = preferences.object(forKey: "auto-accompaniment") as? Bool ?? true
        if let rawField = preferences.string(forKey: "library-sort-field"),
           let storedField = LibrarySortField(rawValue: rawField) {
            sortField = storedField
        }
        if let rawDir = preferences.string(forKey: "library-sort-direction"),
           let storedDir = LibrarySortDirection(rawValue: rawDir) {
            sortDirection = storedDir
        }
        devicePairing.configure(
            library: library,
            onLibraryChanged: { [weak self] in
                self?.romajiRevision += 1
                await self?.refresh()
            },
            onTransferStateChanged: { [weak self] transferring in
                self?.handleTransferStateChanged(transferring)
            }
        )
    }

    var currentSong: Song? {
        guard let id = player.track?.song.id else { return nil }
        return songs.first { $0.id == id }
    }

    var shownSongs: [Song] {
        let filtered = songs.filter { song in
            (!hasAccompaniment || song.accompaniment != nil) &&
            (search.isEmpty || song.title.localizedStandardContains(search) || song.artist.localizedStandardContains(search))
        }
        let ascending = sortDirection == .ascending
        return filtered.sorted { a, b in
            switch sortField {
            case .title:
                let cmp = a.title.localizedStandardCompare(b.title)
                if cmp != .orderedSame { return ascending ? cmp == .orderedAscending : cmp == .orderedDescending }
                return a.id < b.id
            case .artist:
                let emptyA = a.artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                let emptyB = b.artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                if emptyA != emptyB { return !emptyA }
                if !emptyA {
                    let cmp = a.artist.localizedStandardCompare(b.artist)
                    if cmp != .orderedSame { return ascending ? cmp == .orderedAscending : cmp == .orderedDescending }
                }
                let titleCmp = a.title.localizedStandardCompare(b.title)
                if titleCmp != .orderedSame { return ascending ? titleCmp == .orderedAscending : titleCmp == .orderedDescending }
                return a.id < b.id
            case .imported:
                if a.imported != b.imported {
                    return ascending ? a.imported < b.imported : a.imported > b.imported
                }
                return a.id < b.id
            }
        }
    }

    var romajiDirectory: URL? { library?.romajiDirectory }

    func romajiAssets(for song: Song) -> Lyrics.RomajiAssets {
        Lyrics.romajiAssets(for: song.id, localDirectory: library?.romajiDirectory)
    }

    func restore() async {
        guard !initialized, let library else { return }
        initialized = true
        songs = await library.list()
        storage = await library.storage()
        if currentSong == nil, let song = preferredSong {
            loadWithoutPlaying(song)
        }
        startNextGeneration()
    }

    func remember() async {
        guard let song = player.track?.song, let library else { return }
        do { try await library.savePractice(song.id, player.practice) }
        catch { self.error = error.localizedDescription }
    }

    func showToast(_ text: String) {
        guard !text.isEmpty else { return }
        toastTask?.cancel()
        toastMessage = text
        toastTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(2.2))
            guard !Task.isCancelled else { return }
            self?.toastMessage = nil
        }
    }

    func dismissSheetThen(_ action: @escaping @MainActor () -> Void) {
        pendingAfterSheet = action
        activeSheet = nil
    }

    func runPendingAfterSheet() {
        let action = pendingAfterSheet
        pendingAfterSheet = nil
        action?()
    }

    /// Selects a track from the library: switches & auto-plays if new, or just expands practice if already current.
    func selectFromLibrary(_ song: Song) {
        if currentSong?.id == song.id && loadingSong == nil {
            practiceExpanded = true
            return
        }
        select(song, play: true, expandPractice: true)
    }

    private func loadWithoutPlaying(_ song: Song) {
        select(song, play: false, expandPractice: false)
    }

    func select(_ song: Song, play: Bool, expandPractice: Bool) {
        guard let library else { return }
        if loadingSong?.id == song.id {
            playOnLoad = playOnLoad || play
            if expandPractice { practiceExpanded = true }
            return
        }
        let expected = UUID()
        selection = expected
        if player.track?.song.id == song.id {
            loadingSong = nil
            if play && !player.active { player.toggle() }
            if expandPractice { practiceExpanded = true }
            return
        }
        loadingSong = song
        playOnLoad = play
        if expandPractice { practiceExpanded = true }
        player.pause()
        Task {
            await remember()
            do {
                let track = try await library.prepare(song.id)
                guard selection == expected else { return }
                loadingSong = nil
                preferences.set(song.id, forKey: "last-song")
                player.load(track, autoplay: playOnLoad)
                startNextGeneration()
            } catch {
                guard selection == expected else { return }
                loadingSong = nil
                self.error = error.localizedDescription
            }
        }
    }

    private var preferredSong: Song? {
        let previous = preferences.string(forKey: "last-song")
        return songs.first { $0.id == previous } ?? songs.first
    }

    func importPickedFiles(_ urls: [URL], target: FilePickerTarget) {
        guard let library, !urls.isEmpty else { return }
        switch target {
        case .libraryImport:
            busy = true
            Task {
                defer { busy = false }
                do {
                    let result = try await library.addFiles(urls)
                    await refresh()
                    if currentSong == nil, let song = preferredSong {
                        loadWithoutPlaying(song)
                    }
                    if result.added > 0 || result.reused > 0 {
                        showToast(L("library.import.summary", result.added, result.reused))
                    } else if let firstError = result.details.first {
                        error = firstError
                    }
                    enqueueAutoLyrics(result.importedSongIDs)
                } catch {
                    self.error = error.localizedDescription
                }
            }
        case .songLyrics(let song):
            guard let url = urls.first else { return }
            change {
                try await $0.importLyrics(url, song: song.id, replace: true)
            } onDone: { [weak self] in
                self?.romajiRevision += 1
                self?.showToast(L("practice.status.lyrics_imported"))
                self?.enqueueAutoLyrics([song.id])
            }
        case .songAccompaniment(let song):
            guard let url = urls.first else { return }
            change {
                try await $0.importAccompaniment(url, song: song.id)
            } onDone: { [weak self] in
                self?.showToast(L("practice.status.accomp_imported"))
            }
        }
    }

    func handleIncomingURL(_ url: URL) {
        let ext = url.pathExtension.lowercased()
        if ImportCandidate.audioExtensions.contains(ext) && !ImportCandidate.isCompanion(url) {
            importPickedFiles([url], target: .libraryImport)
        } else if ImportCandidate.isCompanion(url), let song = currentSong {
            importPickedFiles([url], target: .songAccompaniment(song))
        } else if ImportCandidate.lyricExtensions.contains(ext), let song = currentSong {
            importPickedFiles([url], target: .songLyrics(song))
        } else {
            importPickedFiles([url], target: .libraryImport)
        }
    }

    func rename(_ song: Song, title: String, artist: String) {
        change { try await $0.rename(song.id, title: title, artist: artist) } onDone: { [weak self] in
            self?.showToast(L("practice.status.updated_track", cleanTag(title)))
        }
    }

    func remove(_ song: Song) {
        if loadingSong?.id == song.id {
            selection = UUID()
            loadingSong = nil
        }
        if currentSong?.id == song.id {
            player.clear()
            preferences.removeObject(forKey: "last-song")
            practiceExpanded = false
        }
        requested.remove(song.id)
        if generating == song.id { generationTask?.cancel() }
        Task {
            guard let library else { return }
            do {
                try await library.remove(song.id)
                romajiRevision += 1
                await refresh()
                if currentSong == nil, let next = preferredSong {
                    loadWithoutPlaying(next)
                }
                showToast(songs.isEmpty ? L("library.empty.deleted") : L("library.deleted.status", song.title))
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    func offset(_ song: Song, by amount: Int64) {
        change { try await $0.changeLyricsOffset(song.id, by: amount) }
    }

    func refreshAfterBrowserImport(importedSongIDs: [String] = []) async {
        await refresh()
        if currentSong == nil, let song = preferredSong {
            loadWithoutPlaying(song)
        }
        enqueueAutoLyrics(importedSongIDs)
    }

    func manualFetchKind(for song: Song) -> ManualFetchKind {
        let current = songs.first { $0.id == song.id } ?? song
        guard let lyrics = current.lyrics else { return .lyrics }
        guard JapaneseDetector.isJapaneseLyrics(lyrics.raw) else { return .none }
        let assets = romajiAssets(for: current)
        if !assets.isEmpty {
            let lines = RomajiAligner.extractLyricLines(lyrics)
            let hasAny = lines.contains { assets.tokens(for: $0.text) != nil || assets.lineReading(for: $0.text) != nil }
            if hasAny { return .none }
        }
        return .romaji
    }

    func manualFetchLyricsOrRomaji(_ song: Song) {
        guard let library else { return }
        showToast(L("lyrics.fetch.loading"))
        Task {
            let outcome = await autoLyrics.fetchManual(songID: song.id, library: library)
            if outcome == .lyricsAndRomajiAdded || outcome == .lyricsAdded || outcome == .romajiAdded {
                romajiRevision += 1
                await refresh()
            }
            switch outcome {
            case .lyricsAndRomajiAdded: showToast(L("lyrics.fetch.found_both"))
            case .lyricsAdded: showToast(L("lyrics.fetch.found"))
            case .romajiAdded: showToast(L("lyrics.fetch.romaji_found"))
            case .notFoundLyrics: showToast(L("lyrics.fetch.not_found"))
            case .notFoundRomaji: showToast(L("lyrics.fetch.romaji_not_found"))
            case .networkError: showToast(L("lyrics.fetch.network_error"))
            case .alreadyComplete: break
            }
        }
    }

    private func enqueueAutoLyrics(_ songIDs: [String]) {
        guard let library, !songIDs.isEmpty else { return }
        Task { [weak self] in
            guard let self else { return }
            await autoLyrics.enqueueAuto(songIDs: songIDs, library: library) { [weak self] _, lyricsAdded, romajiAdded in
                guard let self else { return }
                if romajiAdded { self.romajiRevision += 1 }
                if lyricsAdded || romajiAdded {
                    await self.refresh()
                }
            }
        }
    }

    func setAutoGenerate(_ enabled: Bool) {
        autoGenerate = enabled
        preferences.set(enabled, forKey: "auto-accompaniment")
        if enabled {
            generationFailures.removeAll()
            startNextGeneration()
        } else if generationIsAutomatic {
            generationTask?.cancel()
        }
    }

    func generate(_ song: Song) {
        guard song.accompaniment == nil, generating != song.id else { return }
        generationFailures[song.id] = nil
        requested.insert(song.id)
        startNextGeneration()
    }

    private func handleTransferStateChanged(_ transferring: Bool) {
        transferPausedGeneration = transferring
        if transferring {
            if generationIsAutomatic { generationTask?.cancel() }
        } else {
            startNextGeneration()
        }
    }

    private func change(_ operation: @escaping (TrackLibrary) async throws -> Void,
                        onDone: (@MainActor () -> Void)? = nil) {
        guard let library else { return }
        Task {
            do {
                try await operation(library)
                await refresh()
                onDone?()
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    func refresh() async {
        guard let library else { return }
        songs = await library.list()
        storage = await library.storage()
        if let id = currentSong?.id {
            do { player.refresh(try await library.prepare(id)) }
            catch { self.error = error.localizedDescription }
        }
        startNextGeneration()
    }

    private func startNextGeneration() {
        guard generationTask == nil, !transferPausedGeneration, let library else { return }
        let pending = songs.filter { $0.accompaniment == nil && generationFailures[$0.id] == nil }
        let next = pending.first { requested.contains($0.id) }
            ?? (autoGenerate ? (pending.first { $0.id == currentSong?.id } ?? pending.first) : nil)
        guard let song = next else { return }
        generationIsAutomatic = requested.remove(song.id) == nil
        generating = song.id
        generationProgress = 0
        if generationBgTask == .invalid {
            generationBgTask = UIApplication.shared.beginBackgroundTask(withName: "KareokeAccompaniment") { [weak self] in
                Task { @MainActor in
                    self?.generationTask?.cancel()
                    if let self, self.generationBgTask != .invalid {
                        UIApplication.shared.endBackgroundTask(self.generationBgTask)
                        self.generationBgTask = .invalid
                    }
                }
            }
        }
        generationTask = Task { [self] in
            defer {
                generationTask = nil
                generating = nil
                generationIsAutomatic = false
                if generationBgTask != .invalid {
                    UIApplication.shared.endBackgroundTask(generationBgTask)
                    generationBgTask = .invalid
                }
                startNextGeneration()
            }
            let output = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".flac")
            defer { try? FileManager.default.removeItem(at: output) }
            do {
                let track = try await library.prepare(song.id)
                try Task.checkCancellation()
                let worker = Task.detached(priority: .utility) { [weak self] in
                    try generateAccompaniment(track, at: output) { value in
                        Task { @MainActor [weak self] in
                            if self?.generating == song.id { self?.generationProgress = value }
                        }
                    }
                }
                try await withTaskCancellationHandler { try await worker.value } onCancel: { worker.cancel() }
                try Task.checkCancellation()
                try await library.publishGenerated(output, for: song.id)
                await refresh()
            } catch is CancellationError {
                // Re-attempts when automatic generation or transfer completes.
            } catch {
                generationFailures[song.id] = error.localizedDescription
                songs = await library.list()
            }
        }
    }
}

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

    nonisolated static func isNewerVersion(_ remote: String, than current: String) -> Bool {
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

    nonisolated static func parseSha256Sum(_ text: String, filename: String) -> String? {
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

    nonisolated static func parseReleasePayload(_ data: Data) throws -> ReleaseInfo {
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tag = json["tag_name"] as? String else {
            throw LibraryError(LBG("update.err.invalid_response"))
        }
        let version = tag.lowercased().hasPrefix("v") ? String(tag.dropFirst()) : tag
        let notes = (json["body"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let htmlString = json["html_url"] as? String ?? ""
        let htmlURL = (URL(string: htmlString).flatMap { $0.scheme?.lowercased() == "https" ? $0 : nil }) ?? Self.fallbackReleasePage

        var ipaName: String?
        var ipaURL: URL?
        var ipaSize: Int64 = 0
        var shaURL: URL?

        if let assets = json["assets"] as? [[String: Any]] {
            for asset in assets {
                guard let name = asset["name"] as? String,
                      let rawURL = asset["browser_download_url"] as? String,
                      let url = URL(string: rawURL), url.scheme?.lowercased() == "https" else { continue }
                if name == "SHA256SUMS.txt" {
                    shaURL = url
                } else if name.lowercased().hasSuffix(".ipa") && (ipaURL == nil || name.lowercased().contains("ios")) {
                    ipaName = name
                    ipaURL = url
                    ipaSize = (asset["size"] as? NSNumber)?.int64Value ?? 0
                }
            }
        }
        return ReleaseInfo(
            version: version,
            tag: tag,
            notes: notes,
            htmlURL: htmlURL,
            assetName: ipaName,
            assetURL: ipaURL,
            assetSize: ipaSize,
            sha256URL: shaURL
        )
    }

    func checkForUpdates() {
        if case .checking = state { return }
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
}
