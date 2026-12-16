import Foundation
import KareokeCore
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

@MainActor final class IdleTimerCoordinator {
    static let shared = IdleTimerCoordinator()
    private var state = KeepAwakeState()

    var activeReasons: Set<KeepAwakeState.Reason> { state.activeReasons }
    var isKeepAwakeActive: Bool { state.isActive }

    func set(_ reason: KeepAwakeState.Reason, active: Bool) {
        let shouldKeepAwake = state.set(reason, active: active)
        if UIApplication.shared.isIdleTimerDisabled != shouldKeepAwake {
            UIApplication.shared.isIdleTimerDisabled = shouldKeepAwake
        }
    }
}

enum ActiveSheet: Identifiable {
    case importMenu
    case sort
    case trackActions(Song)
    case rename(Song)
    case deleteConfirm(Song)
    case deleteLyricsConfirm(Song)
    case devicePairing
    case browserTransfer

    var id: String {
        switch self {
        case .importMenu: return "importMenu"
        case .sort: return "sort"
        case .trackActions(let s): return "trackActions-\(s.id)"
        case .rename(let s): return "rename-\(s.id)"
        case .deleteConfirm(let s): return "deleteConfirm-\(s.id)"
        case .deleteLyricsConfirm(let s): return "deleteLyrics-\(s.id)"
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
    let modelManager = AccompanimentModelManager(platform: .ios)

    var selectedTab: MainTab = .library
    var practiceExpanded = false
    var activeSheet: ActiveSheet?
    var filePicker: FilePickerTarget?
    var scrollToModelSectionTrigger = 0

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

    var autoGenerate = false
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
        let storedAuto = preferences.object(forKey: "auto-accompaniment") as? Bool ?? false
        autoGenerate = storedAuto && modelManager.hasAnyReadyModel
        if storedAuto && !modelManager.hasAnyReadyModel {
            preferences.set(false, forKey: "auto-accompaniment")
        }
        if let rawField = preferences.string(forKey: "library-sort-field"),
           let storedField = LibrarySortField(rawValue: rawField) {
            sortField = storedField
        }
        if let rawDir = preferences.string(forKey: "library-sort-direction"),
           let storedDir = LibrarySortDirection(rawValue: rawDir) {
            sortDirection = storedDir
        }
        player.onSkipTrack = { [weak self] delta in
            self?.skipTrack(delta: delta)
        }
        player.onTrackCompleted = { [weak self] in
            self?.handleTrackCompleted()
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

    var canSkipTracks: Bool {
        shownSongs.count > 1
    }

    func syncSkipCommands() {
        player.setCanSkipTracks(canSkipTracks)
    }

    func adjacentSong(from currentID: String?, delta: Int) -> Song? {
        let ordered = shownSongs
        guard ordered.count > 1 else { return nil }
        let idx: Int
        if let currentID, let found = ordered.firstIndex(where: { $0.id == currentID }) {
            idx = found
        } else {
            idx = delta >= 0 ? -1 : 0
        }
        let nextIndex = ((idx + delta) % ordered.count + ordered.count) % ordered.count
        return ordered[nextIndex]
    }

    func skipTrack(delta: Int) {
        let activeID = currentSong?.id ?? loadingSong?.id
        guard let next = adjacentSong(from: activeID, delta: delta) else {
            showToast(L("playback.status.no_other_track"))
            return
        }
        select(next, play: true, expandPractice: practiceExpanded)
    }

    func handleTrackCompleted() {
        guard player.endMode == .sequence else { return }
        if let next = adjacentSong(from: currentSong?.id, delta: 1), next.id != currentSong?.id {
            select(next, play: true, expandPractice: practiceExpanded)
        } else {
            player.replay()
        }
    }

    func cyclePlaybackEndMode() {
        player.endMode = player.endMode.next
        showToast(player.endMode.title)
    }

    func openModelDownloadSettings() {
        practiceExpanded = false
        selectedTab = .settings
        scrollToModelSectionTrigger += 1
    }

    func deleteLocalModel(_ id: AccompanimentModelID) {
        let remainingReady = modelManager.availableSpecs.contains { $0.id != id && modelManager.isReady($0.id) }
        if !remainingReady {
            setAutoGenerate(false)
        }
        modelManager.deleteModel(id)
    }

    func onModelReady() {
        startNextGeneration()
    }

    func restore() async {
        guard !initialized, let library else { return }
        initialized = true
        songs = await library.list()
        storage = await library.storage()
        syncSkipCommands()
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
                        if !result.details.isEmpty {
                            let header = L("library.import.partial_errors", result.added, result.reused, result.details.count)
                            error = ([header] + result.details).joined(separator: "\n")
                        }
                    } else if !result.details.isEmpty {
                        error = result.details.joined(separator: "\n")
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

    func deleteLyrics(_ song: Song) {
        change { try await $0.deleteLyrics(song.id) } onDone: { [weak self] in
            self?.romajiRevision += 1
            self?.showToast(L("lyrics.deleted"))
        }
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
        if enabled && !modelManager.hasAnyReadyModel {
            autoGenerate = false
            preferences.set(false, forKey: "auto-accompaniment")
            if generationIsAutomatic {
                generationTask?.cancel()
            }
            showToast(L("model.toast.download_first"))
            return
        }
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
        guard modelManager.hasAnyReadyModel else {
            showToast(L("model.toast.download_first"))
            openModelDownloadSettings()
            return
        }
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
        syncSkipCommands()
        if let id = currentSong?.id {
            do { player.refresh(try await library.prepare(id)) }
            catch { self.error = error.localizedDescription }
        }
        startNextGeneration()
    }

    private func startNextGeneration() {
        guard generationTask == nil, !transferPausedGeneration, let library,
              let modelSpec = modelManager.activeReadyModelSpec,
              let modelURL = modelManager.activeReadyModelURL else { return }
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
                try await generateAccompanimentAsync(
                    track,
                    modelURL: modelURL,
                    modelID: modelSpec.id.rawValue,
                    at: output
                ) { [weak self] value in
                    Task { @MainActor [weak self] in
                        if self?.generating == song.id { self?.generationProgress = value }
                    }
                }
                try Task.checkCancellation()
                try await library.publishGenerated(output, for: song.id, sourceLabel: modelSpec.id.rawValue)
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

@MainActor @Observable final class AppUpdater {
    enum State: Equatable {
        case idle
        case checking
        case upToDate(String)
        case available(ReleaseInfo)
        case failed(String)
    }

    static let latestReleaseURL = AppUpdaterCore.latestReleaseURL
    static let fallbackReleasePage = AppUpdaterCore.fallbackReleasePage

    static var currentVersion: String { AppUpdaterCore.currentVersion }

    private(set) var state: State = .idle
    @ObservationIgnored private var activeTask: Task<Void, Never>?

    nonisolated static func isTrustedGithubURL(_ url: URL) -> Bool {
        AppUpdaterCore.isTrustedGithubURL(url)
    }

    nonisolated static func isNewerVersion(_ remote: String, than current: String) -> Bool {
        AppUpdaterCore.isNewerVersion(remote, than: current)
    }

    nonisolated static func parseSha256Sum(_ text: String, filename: String) -> String? {
        AppUpdaterCore.parseSha256Sum(text, filename: filename)
    }

    nonisolated static func parseReleasePayload(_ data: Data) throws -> ReleaseInfo {
        try AppUpdaterCore.parseReleasePayload(data, assetExtension: ".ipa", preferredKeyword: "ios")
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
