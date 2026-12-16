import AppKit
import Foundation
import KareokeCore
import Observation
import UniformTypeIdentifiers

struct ImportPreview: Identifiable {
    let id = UUID()
    let folder: LinkedFolder?
    let check: ImportCheck
}

enum LibrarySortField: String, CaseIterable {
    case imported
    case title
    case artist
}

enum LibrarySortDirection: String {
    case descending
    case ascending
}

@MainActor @Observable final class Workspace {
    let player = Playback()
    let deviceLink = DeviceLink()
    let updater = AppUpdater()
    let modelManager = AccompanimentModelManager(platform: .macos)
    var songs: [Song] = []
    var folders: [LinkedFolder] = []
    var preview: ImportPreview?
    var busy = false
    var error: String?
    var importResult: ImportResult?
    private(set) var selectedSongID: String?
    private(set) var loadingSong: Song?
    var settings = false
    var scrollToModelSectionTrigger = 0
    var search = ""
    var hasAccompaniment = false
    var sortField: LibrarySortField = .imported {
        didSet { preferences.set(sortField.rawValue, forKey: "library-sort-field") }
    }
    var sortDirection: LibrarySortDirection = .descending {
        didSet { preferences.set(sortDirection.rawValue, forKey: "library-sort-direction") }
    }
    var editing: Song?
    var deleting: Song?
    var deletingLyrics: Song?
    var autoGenerate = false
    var generating: String?
    var generationProgress = 0.0
    var generationFailures: [String: String] = [:]
    var storage = LibraryStorage()
    var romajiRevision = 0
    var toastMessage: String?

    @ObservationIgnored private let library: TrackLibrary?
    @ObservationIgnored private let autoLyrics = AutoLyricsCoordinator()
    @ObservationIgnored private let preferences = UserDefaults.standard
    @ObservationIgnored private var selection = UUID()
    @ObservationIgnored private var playOnLoad = false
    @ObservationIgnored private var initialized = false
    @ObservationIgnored private var generationTask: Task<Void, Never>?
    @ObservationIgnored private var requested: Set<String> = []
    @ObservationIgnored private var generationIsAutomatic = false
    @ObservationIgnored private var transferPausedGeneration = false
    @ObservationIgnored private var toastTask: Task<Void, Never>?

    init() {
        do { library = try TrackLibrary() }
        catch {
            library = nil
            self.error = error.localizedDescription
        }
        if let data = preferences.data(forKey: "linked-folders") {
            folders = (try? JSONDecoder().decode([LinkedFolder].self, from: data)) ?? []
        }
        let storedAuto = preferences.object(forKey: "auto-accompaniment") as? Bool ?? false
        autoGenerate = storedAuto && modelManager.activeReadyModelSpec != nil
        if storedAuto && modelManager.activeReadyModelSpec == nil {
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
        deviceLink.onTransferStateChanged = { [weak self] transferring in
            self?.handleTransferStateChanged(transferring)
        }
    }

    var shownSongs: [Song] {
        let filtered = songs.filter { song in
            (!hasAccompaniment || song.accompaniment != nil) && (search.isEmpty ||
                song.title.localizedStandardContains(search) || song.artist.localizedStandardContains(search))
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

    var currentSong: Song? {
        guard let id = player.track?.song.id else { return nil }
        return songs.first { $0.id == id }
    }

    var syncLibrary: TrackLibrary? { library }

    func romajiAssets(for song: Song) -> Lyrics.RomajiAssets {
        Lyrics.romajiAssets(for: song.id, localDirectory: library?.romajiDirectory)
    }

    func refreshAfterSync() async {
        romajiRevision += 1
        await refresh()
        if selectedSongID == nil, let song = preferredSong { select(song) }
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
        let activeID = currentSong?.id ?? loadingSong?.id ?? selectedSongID
        guard let next = adjacentSong(from: activeID, delta: delta) else {
            showToast(L("playback.status.no_other_track"))
            return
        }
        select(next, play: true)
    }

    func handleTrackCompleted() {
        guard player.endMode == .sequence else { return }
        if let next = adjacentSong(from: currentSong?.id, delta: 1), next.id != currentSong?.id {
            select(next, play: true)
        } else {
            player.replay()
        }
    }

    func cyclePlaybackEndMode() {
        player.endMode = player.endMode.next
        showToast(player.endMode.title)
    }

    func openModelDownloadSettings() {
        settings = true
        scrollToModelSectionTrigger += 1
    }

    func selectModel(_ id: AccompanimentModelID) {
        modelManager.selectModel(id)
        if !modelManager.isReady(id) && autoGenerate {
            setAutoGenerate(false)
        } else if modelManager.isReady(id) {
            startNextGeneration()
        }
    }

    func deleteLocalModel(_ id: AccompanimentModelID) {
        if modelManager.selectedModelID == id {
            setAutoGenerate(false)
        }
        modelManager.deleteModel(id)
    }

    func onSelectedModelReady() {
        startNextGeneration()
    }

    func restore() async {
        guard !initialized, let library else { return }
        initialized = true
        var seen: Set<URL> = []
        folders = folders.filter { folder in
            guard let location = folder.location else { return true }
            return seen.insert(location).inserted
        }
        saveFolders()
        songs = await library.list()
        storage = await library.storage()
        syncSkipCommands()
        if selectedSongID == nil, let song = preferredSong {
            select(song)
        }
        startNextGeneration()
    }

    func remember() async {
        guard let song = player.track?.song, let library else { return }
        do { try await library.savePractice(song.id, player.practice) }
        catch { self.error = error.localizedDescription }
    }

    func select(_ song: Song, play: Bool = false) {
        guard let library else { return }
        if loadingSong?.id == song.id {
            playOnLoad = playOnLoad || play
            return
        }
        selectedSongID = song.id
        let expected = UUID()
        selection = expected
        if player.track?.song.id == song.id {
            loadingSong = nil
            if play && !player.active { player.toggle() }
            return
        }
        loadingSong = song
        playOnLoad = play
        player.pause()
        Task {
            await remember()
            do {
                let track = try await library.prepare(song.id)
                guard selection == expected else { return }
                loadingSong = nil
                preferences.set(song.id, forKey: "last-song")
                player.load(track, autoplay: false)
                if playOnLoad { player.toggle() }
                startNextGeneration()
            } catch {
                guard selection == expected else { return }
                loadingSong = nil
                selectedSongID = currentSong?.id
                self.error = error.localizedDescription
            }
        }
    }

    private var preferredSong: Song? {
        let previous = preferences.string(forKey: "last-song")
        return songs.first { $0.id == previous } ?? songs.first
    }

    private var workspaceWindow: NSWindow? {
        NSApp.mainWindow ?? NSApp.windows.first { $0.identifier?.rawValue == "main" }
    }

    func chooseFiles() {
        guard !busy, let window = workspaceWindow else { return }
        let panel = NSOpenPanel()
        panel.message = L("panel.choose_files.message")
        panel.allowedContentTypes = (ImportCandidate.audioExtensions.union(ImportCandidate.lyricExtensions))
            .compactMap { UTType(filenameExtension: $0) }
        panel.allowsMultipleSelection = true
        panel.beginSheetModal(for: window) { [weak self] result in
            guard result == .OK else { return }
            self?.previewFiles(panel.urls)
        }
    }

    func previewFiles(_ files: [URL]) {
        guard !busy, let library else { return }
        let candidates = ImportCandidate.pair(files.filter(\.isFileURL))
        if candidates.isEmpty { error = L("err.import.no_audio_found"); return }
        busy = true
        Task {
            defer { busy = false }
            preview = ImportPreview(folder: nil, check: await library.check(candidates))
        }
    }

    func handleIncomingURLs(_ urls: [URL]) {
        let fileURLs = urls.filter(\.isFileURL)
        guard !fileURLs.isEmpty else { return }
        if fileURLs.count == 1, let url = fileURLs.first, let song = currentSong {
            let ext = url.pathExtension.lowercased()
            if ImportCandidate.isCompanion(url) {
                change { try await $0.importAccompaniment(url, song: song.id) } onDone: { [weak self] in
                    self?.showToast(L("practice.status.accomp_imported"))
                }
                return
            }
            if ImportCandidate.lyricExtensions.contains(ext) {
                change { try await $0.importLyrics(url, song: song.id, replace: true) } onDone: { [weak self] in
                    self?.romajiRevision += 1
                    self?.showToast(L("practice.status.lyrics_imported"))
                    self?.enqueueAutoLyrics([song.id])
                }
                return
            }
        }
        previewFiles(fileURLs)
    }

    func chooseFolder() {
        guard !busy, let window = workspaceWindow else { return }
        let panel = NSOpenPanel()
        panel.message = L("panel.choose_folder.message")
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.prompt = L("panel.choose_folder.prompt")
        panel.beginSheetModal(for: window) { [weak self] result in
            guard result == .OK, let self, let url = panel.url else { return }
            do {
                let selected = withFileAccess(url) { url.standardizedFileURL.resolvingSymlinksInPath() }
                if let existing = folders.firstIndex(where: { $0.location == selected }) {
                    try folders[existing].authorize(url)
                    saveFolders()
                    scan(folders[existing])
                    return
                }
                let folder = try LinkedFolder(url: url)
                folders.append(folder)
                saveFolders()
                scan(folder)
            } catch {
                self.error = L("err.folder.bookmark_save", url.lastPathComponent)
            }
        }
    }

    func scan(_ folder: LinkedFolder) {
        guard !busy, let library else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                let (resolved, check) = try await library.scan(folder)
                if let index = folders.firstIndex(where: { $0.id == resolved.id }) {
                    folders[index] = resolved
                    saveFolders()
                }
                preview = ImportPreview(folder: resolved, check: check)
            } catch { self.error = L("err.folder.read_failed", folder.name, error.localizedDescription) }
        }
    }

    func forget(_ folder: LinkedFolder) {
        folders.removeAll { $0.id == folder.id }
        saveFolders()
    }

    private func saveFolders() {
        do { preferences.set(try JSONEncoder().encode(folders), forKey: "linked-folders") }
        catch { self.error = error.localizedDescription }
    }

    func add(_ files: [ImportCandidate], from linked: LinkedFolder?) {
        guard !busy, let library else { return }
        preview = nil
        busy = true
        Task {
            defer { busy = false }
            do {
                let res = try await library.add(files, from: linked)
                importResult = res
                await refresh()
                if selectedSongID == nil, let song = preferredSong { select(song) }
                enqueueAutoLyrics(res.importedSongIDs)
            } catch { self.error = error.localizedDescription }
        }
    }

    func rename(_ song: Song, title: String, artist: String) {
        change { try await $0.rename(song.id, title: title, artist: artist) }
    }

    func remove(_ song: Song) {
        if selectedSongID == song.id {
            selection = UUID()
            selectedSongID = nil
            loadingSong = nil
        }
        if currentSong?.id == song.id {
            player.clear()
            preferences.removeObject(forKey: "last-song")
        }
        requested.remove(song.id)
        if generating == song.id { generationTask?.cancel() }
        Task {
            guard let library else { return }
            do {
                try await library.remove(song.id)
                romajiRevision += 1
                await refresh()
                if selectedSongID == nil, let song = preferredSong { select(song) }
            } catch { self.error = error.localizedDescription }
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

    func chooseSidecar(_ song: Song, lyrics: Bool) {
        guard let window = workspaceWindow else { return }
        let panel = NSOpenPanel()
        panel.allowedContentTypes = (lyrics ? ["lrc", "txt"] : ["flac"]).compactMap { UTType(filenameExtension: $0) }
        panel.prompt = L("panel.choose_sidecar.prompt")
        panel.message = L(lyrics ? "panel.choose_sidecar.lyrics_message" : "panel.choose_sidecar.accomp_message")
        panel.beginSheetModal(for: window) { [weak self] result in
            guard result == .OK, let url = panel.url else { return }
            self?.change { library in
                if lyrics { try await library.importLyrics(url, song: song.id, replace: true) }
                else { try await library.importAccompaniment(url, song: song.id) }
            } onDone: { [weak self] in
                if lyrics {
                    self?.romajiRevision += 1
                    self?.enqueueAutoLyrics([song.id])
                }
            }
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
            } catch { self.error = error.localizedDescription }
        }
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

    func showToast(_ text: String) {
        guard !text.isEmpty else { return }
        toastTask?.cancel()
        toastMessage = text
        toastTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(2.4))
            guard !Task.isCancelled else { return }
            self?.toastMessage = nil
        }
    }

    private func refresh() async {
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

    func setAutoGenerate(_ enabled: Bool) {
        if enabled && modelManager.activeReadyModelSpec == nil {
            autoGenerate = false
            preferences.set(false, forKey: "auto-accompaniment")
            if generationIsAutomatic { generationTask?.cancel() }
            showToast(L("model.toast.download_selected_first"))
            return
        }
        autoGenerate = enabled
        preferences.set(enabled, forKey: "auto-accompaniment")
        if enabled { generationFailures.removeAll(); startNextGeneration() }
        else if generationIsAutomatic { generationTask?.cancel() }
    }

    func generate(_ song: Song) {
        guard song.accompaniment == nil, generating != song.id else { return }
        guard modelManager.activeReadyModelSpec != nil else {
            showToast(L("model.toast.download_selected_first"))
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

    private func startNextGeneration() {
        guard generationTask == nil, !transferPausedGeneration, let library,
              let modelSpec = modelManager.activeReadyModelSpec,
              let modelURL = modelManager.activeReadyModelURL else { return }
        let pending = songs.filter { $0.accompaniment == nil && generationFailures[$0.id] == nil }
        let next = pending.first { requested.contains($0.id) } ?? (autoGenerate ?
            pending.first { $0.id == currentSong?.id } ?? pending.first : nil)
        guard let song = next else { return }
        generationIsAutomatic = requested.remove(song.id) == nil
        generating = song.id
        generationProgress = 0
        generationTask = Task { [self] in
            defer {
                generationTask = nil
                generating = nil
                generationIsAutomatic = false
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
                // The next scan will retry when automatic generation is enabled again.
            } catch {
                generationFailures[song.id] = error.localizedDescription
                songs = await library.list()
            }
        }
    }
}
