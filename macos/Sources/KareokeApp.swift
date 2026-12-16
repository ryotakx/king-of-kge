import AppKit
import Combine
import KareokeCore
import SwiftUI
import UniformTypeIdentifiers

@main struct KareokeApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @State private var workspace = Workspace()
    @AppStorage("sidebar-visible") private var sidebarVisible = true

    var body: some Scene {
        Window(L("app.name"), id: "main") {
            WorkspaceView(workspace: workspace, sidebarVisible: $sidebarVisible)
                .frame(minWidth: 780, minHeight: 580)
                .task {
                    delegate.workspace = workspace
                    delegate.flushPendingURLs()
                    await workspace.restore()
                }
        }
        .windowStyle(.hiddenTitleBar)
        .defaultSize(width: 1140, height: 760)
        .commands {
            CommandGroup(after: .appSettings) {
                Button(L("menu.settings")) { workspace.settings = true }.keyboardShortcut(",")
            }
            CommandGroup(replacing: .newItem) {
                Button(L("menu.import_files"), action: workspace.chooseFiles).keyboardShortcut("o")
                Button(L("menu.link_folder"), action: workspace.chooseFolder).keyboardShortcut("o", modifiers: [.command, .shift])
            }
            CommandGroup(after: .sidebar) {
                Button(sidebarVisible ? L("menu.hide_sidebar") : L("menu.show_sidebar")) {
                    sidebarVisible.toggle()
                }
                .keyboardShortcut("\\", modifiers: .command)
            }
            CommandMenu(L("menu.playback")) {
                let disabled = workspace.player.track == nil || workspace.loadingSong != nil
                Button(L("menu.play_pause")) {
                    workspace.player.toggle()
                }
                .disabled(disabled)

                Button(L("menu.replay")) {
                    workspace.player.replay()
                }
                .keyboardShortcut("r", modifiers: .command)
                .disabled(disabled)

                Button(L("menu.toggle_loop")) {
                    if !workspace.player.toggleLoop() {
                        workspace.showToast(L("loop.hint.invalid_apply"))
                    }
                }
                .keyboardShortcut("l", modifiers: .command)
                .disabled(disabled)

                Divider()

                Button(L("cd.prev_track")) {
                    workspace.skipTrack(delta: -1)
                }
                .keyboardShortcut("[", modifiers: .command)
                .disabled(!workspace.canSkipTracks)

                Button(L("cd.next_track")) {
                    workspace.skipTrack(delta: 1)
                }
                .keyboardShortcut("]", modifiers: .command)
                .disabled(!workspace.canSkipTracks)

                Button(L("menu.cycle_end_mode")) {
                    workspace.cyclePlaybackEndMode()
                }
                .keyboardShortcut("l", modifiers: [.command, .shift])
                .disabled(disabled)
            }
        }
    }
}

@MainActor private final class AppDelegate: NSObject, NSApplicationDelegate {
    weak var workspace: Workspace?
    private var pendingOpenURLs: [URL] = []
    private var keyMonitor: Any?

    func application(_ application: NSApplication, open urls: [URL]) {
        guard !urls.isEmpty else { return }
        if let workspace {
            workspace.handleIncomingURLs(urls)
        } else {
            pendingOpenURLs.append(contentsOf: urls)
        }
    }

    func flushPendingURLs() {
        guard let workspace, !pendingOpenURLs.isEmpty else { return }
        let urls = pendingOpenURLs
        pendingOpenURLs.removeAll()
        workspace.handleIncomingURLs(urls)
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        keyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard let workspace = self?.workspace, workspace.player.track != nil, workspace.loadingSong == nil,
                  let window = NSApp.mainWindow, event.window === window, window.attachedSheet == nil,
                  !(window.firstResponder is NSTextView),
                  event.modifierFlags.intersection([.command, .option, .control, .shift]).isEmpty,
                  let chars = event.charactersIgnoringModifiers?.lowercased() else {
                return event
            }
            guard !event.isARepeat else { return nil }
            switch chars {
            case " ":
                workspace.player.toggle()
                return nil
            case "r":
                workspace.player.replay()
                return nil
            case "l":
                if !workspace.player.toggleLoop() {
                    workspace.showToast(L("loop.hint.invalid_apply"))
                }
                return nil
            case "[":
                if workspace.canSkipTracks {
                    workspace.skipTrack(delta: -1)
                }
                return nil
            case "]":
                if workspace.canSkipTracks {
                    workspace.skipTrack(delta: 1)
                }
                return nil
            case "m":
                workspace.cyclePlaybackEndMode()
                return nil
            default:
                return event
            }
        }
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        guard let workspace else { return .terminateNow }
        workspace.player.pause()
        Task {
            await workspace.deviceLink.stop()
            await workspace.remember()
            sender.reply(toApplicationShouldTerminate: true)
        }
        return .terminateLater
    }
}

struct WorkspaceView: View {
    @Bindable var workspace: Workspace
    @Binding var sidebarVisible: Bool
    @AppStorage("theme") private var theme = "forest"
    @AppStorage("appearance") private var appearance = "system"
    @AppStorage("sidebar-width") private var sidebarWidth = 304.0
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @FocusState private var focus: WorkspaceFocus?
    @State private var afterSettings: (() -> Void)?
    @State private var pairing = false
    @State private var dragStartWidth: Double?
    @State private var dividerHovered = false
    private let saveTick = Timer.publish(every: 5, on: .main, in: .common).autoconnect()

    private var palette: Palette {
        Palette(theme, dark: Palette.isDark(appearance: appearance, scheme: scheme))
    }

    var body: some View {
        let targetSidebarWidth = CGFloat(min(400, max(260, sidebarWidth)))
        HStack(spacing: 0) {
            LibrarySidebarView(
                workspace: workspace,
                palette: palette,
                focus: $focus,
                pairingPresented: $pairing,
                onCollapseSidebar: {
                    withAnimation(reduceMotion ? nil : .spring(response: 0.30, dampingFraction: 0.86)) {
                        sidebarVisible = false
                    }
                }
            )
            .frame(width: targetSidebarWidth)
            .frame(width: sidebarVisible ? targetSidebarWidth : 0, alignment: .trailing)
            .clipped()
            .opacity(sidebarVisible ? 1 : 0)
            .allowsHitTesting(sidebarVisible)

            sidebarResizer
                .frame(width: sidebarVisible ? 8 : 0)
                .clipped()
                .opacity(sidebarVisible ? 1 : 0)
                .allowsHitTesting(sidebarVisible)

            detail
                .frame(minWidth: 470, maxWidth: .infinity, maxHeight: .infinity)
        }
        .ignoresSafeArea(.container, edges: .top)
        .background(palette.bg)
        .background(WindowStyler(palette: palette, appearance: appearance))
        .defaultFocus($focus, .library)
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .preferredColorScheme(appearance == "system" ? nil : appearance == "dark" ? .dark : .light)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.22), value: "\(theme)-\(palette.isDark)")
        .animation(reduceMotion ? nil : .spring(response: 0.30, dampingFraction: 0.86), value: sidebarVisible)
        .sheet(isPresented: $workspace.settings, onDismiss: {
            let action = afterSettings
            afterSettings = nil
            action?()
        }) {
            SettingsPanel(
                workspace: workspace,
                palette: palette,
                theme: $theme,
                appearance: $appearance,
                onCloseWithAction: { action in
                    afterSettings = action
                    workspace.settings = false
                },
                onOpenPairing: { pairing = true }
            )
        }
        .sheet(item: $workspace.preview) { preview in
            ImportPreviewView(preview: preview, palette: palette) { files in
                workspace.add(files, from: preview.folder)
            }
        }
        .sheet(item: $workspace.editing) { song in
            EditSongView(song: song, palette: palette) { title, artist in
                workspace.rename(song, title: title, artist: artist)
            }
        }
        .sheet(isPresented: $pairing) {
            PairingPanel(workspace: workspace, palette: palette)
        }
        .sheet(item: $workspace.deleting) { song in
            DeleteConfirmView(song: song, palette: palette) {
                workspace.remove(song)
            }
        }
        .sheet(item: $workspace.deletingLyrics) { song in
            DeleteLyricsConfirmView(song: song, palette: palette) {
                workspace.deleteLyrics(song)
            }
        }
        .alert(L("alert.unfinished.title"), isPresented: .init(get: { workspace.error != nil || workspace.player.failure != nil }, set: {
            if !$0 { workspace.error = nil; workspace.player.failure = nil }
        })) {
            Button(L("common.ok"), role: .cancel) {}
        } message: { Text(workspace.error ?? workspace.player.failure ?? "") }
        .onReceive(saveTick) { _ in Task { await workspace.remember() } }
        .onChange(of: workspace.canSkipTracks, initial: true) { _, _ in
            workspace.syncSkipCommands()
        }
        .onChange(of: workspace.modelManager.activeReadyModelSpec != nil) { wasReady, isReady in
            if !wasReady && isReady {
                workspace.onSelectedModelReady()
                workspace.showToast(L("model.toast.ready"))
            }
        }
        .overlay(alignment: .bottom) {
            if let toast = workspace.toastMessage {
                Text(toast)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(palette.onPrimary)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 9)
                    .background(palette.ink.opacity(0.88), in: Capsule())
                    .padding(.bottom, 26)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: workspace.toastMessage)
    }

    private var sidebarResizer: some View {
        ZStack {
            Rectangle()
                .fill(dividerHovered || dragStartWidth != nil ? palette.primary.opacity(0.45) : palette.outline)
                .frame(width: dividerHovered || dragStartWidth != nil ? 2 : 1)
        }
        .frame(width: 8)
        .contentShape(Rectangle())
        .onHover { hovering in
            dividerHovered = hovering
            if hovering {
                NSCursor.resizeLeftRight.push()
            } else {
                NSCursor.pop()
            }
        }
        .onTapGesture(count: 2) {
            withAnimation(reduceMotion ? nil : .spring(response: 0.28, dampingFraction: 0.80)) {
                sidebarWidth = 304
            }
        }
        .gesture(
            DragGesture(minimumDistance: 1)
                .onChanged { value in
                    let base = dragStartWidth ?? sidebarWidth
                    if dragStartWidth == nil { dragStartWidth = base }
                    sidebarWidth = min(400, max(260, base + value.translation.width))
                }
                .onEnded { _ in
                    dragStartWidth = nil
                }
        )
    }

    private var detail: some View {
        Group {
            if let song = workspace.loadingSong {
                VStack(spacing: 12) {
                    ProgressView()
                    Text(L("track.loading", song.title))
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(palette.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(palette.bg)
            } else if let song = workspace.currentSong {
                PracticeView(
                    workspace: workspace,
                    song: song,
                    palette: palette,
                    sidebarVisible: sidebarVisible,
                    onShowSidebar: {
                        withAnimation(reduceMotion ? nil : .spring(response: 0.30, dampingFraction: 0.85)) {
                            sidebarVisible = true
                        }
                    }
                )
                .id(song.id)
            } else {
                VStack(spacing: 0) {
                    if !sidebarVisible {
                        HStack {
                            Button {
                                withAnimation(reduceMotion ? nil : .spring(response: 0.30, dampingFraction: 0.86)) {
                                    sidebarVisible = true
                                }
                            } label: {
                                Image(systemName: "sidebar.left")
                                    .font(.system(size: 13.5, weight: .semibold))
                            }
                            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 36))
                            .accessibilityLabel(L("sidebar.expand"))
                            .help(L("sidebar.expand.help"))
                            Spacer()
                        }
                        .frame(height: 44)
                        .padding(.horizontal, 28)
                        .padding(.top, 36)
                    }
                    emptyDetailView
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(palette.bg)
            }
        }
    }

    @ViewBuilder
    private var emptyDetailView: some View {
        if !workspace.songs.isEmpty {
            VStack(spacing: 12) {
                ZStack {
                    Circle().fill(palette.tint).frame(width: 60, height: 60)
                    Image(systemName: "music.note")
                        .font(.system(size: 24, weight: .semibold))
                        .foregroundStyle(palette.primary)
                }
                Text(L("track.select.title"))
                    .font(.system(size: 18, weight: .bold))
                    .foregroundStyle(palette.ink)
                Text(L("track.select.desc"))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if workspace.busy {
            VStack(spacing: 12) {
                ProgressView()
                Text(L("track.library_loading"))
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(palette.secondary)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            VStack(spacing: 12) {
                ZStack {
                    Circle().fill(palette.tint).frame(width: 64, height: 64)
                    Image(systemName: "music.note.list")
                        .font(.system(size: 26, weight: .semibold))
                        .foregroundStyle(palette.primary)
                }
                Text(L("track.empty.title"))
                    .font(.system(size: 19, weight: .bold))
                    .foregroundStyle(palette.ink)
                Text(L("track.empty.desc"))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: 360)
                HStack(spacing: 10) {
                    Button(L("menu.import_files"), action: workspace.chooseFiles)
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 38, horizontalPadding: 18))
                    Button(L("menu.link_folder"), action: workspace.chooseFolder)
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 38, horizontalPadding: 18))
                }
                .padding(.top, 6)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

struct SongActions: View {
    let workspace: Workspace
    let song: Song

    var body: some View {
        Button(L("song.action.edit")) { workspace.editing = song }
        Button(L(song.lyrics == nil ? "song.action.import_lyrics" : "song.action.replace_lyrics")) {
            workspace.chooseSidecar(song, lyrics: true)
        }
        if song.lyrics != nil {
            Button(L("song.action.delete_lyrics"), role: .destructive) {
                workspace.deletingLyrics = song
            }
        }
        let fetchKind = workspace.manualFetchKind(for: song)
        if fetchKind != .none {
            Button(L(fetchKind == .lyrics ? "song.action.fetch_lyrics" : "song.action.fetch_romaji")) {
                workspace.manualFetchLyricsOrRomaji(song)
            }
        }
        Button(L(song.accompaniment == nil ? "song.action.import_accompaniment" : "song.action.replace_accompaniment")) {
            workspace.chooseSidecar(song, lyrics: false)
        }
        if song.accompaniment == nil {
            Button(L(workspace.generationFailures[song.id] == nil ? "song.action.generate_accompaniment" : "song.action.retry_accompaniment")) {
                workspace.generate(song)
            }.disabled(workspace.generating == song.id)
        }
        Divider()
        Button(L("song.action.remove"), role: .destructive) { workspace.deleting = song }
    }
}

struct SongActionsPopover: View {
    let workspace: Workspace
    let song: Song
    let palette: Palette
    let dismissPopover: () -> Void

    var body: some View {
        MorandiMenuPopover(palette: palette) {
            MorandiMenuRow(title: L("song.action.edit"), systemImage: "pencil", palette: palette) {
                dismissPopover()
                workspace.editing = song
            }
            MorandiMenuRow(
                title: L(song.lyrics == nil ? "song.action.import_lyrics" : "song.action.replace_lyrics"),
                systemImage: "text.quote",
                palette: palette
            ) {
                dismissPopover()
                workspace.chooseSidecar(song, lyrics: true)
            }
            if song.lyrics != nil {
                MorandiMenuRow(
                    title: L("song.action.delete_lyrics"),
                    systemImage: "text.badge.minus",
                    palette: palette,
                    destructive: true
                ) {
                    dismissPopover()
                    workspace.deletingLyrics = song
                }
            }
            let fetchKind = workspace.manualFetchKind(for: song)
            if fetchKind != .none {
                MorandiMenuRow(
                    title: L(fetchKind == .lyrics ? "song.action.fetch_lyrics" : "song.action.fetch_romaji"),
                    systemImage: "magnifyingglass",
                    palette: palette
                ) {
                    dismissPopover()
                    workspace.manualFetchLyricsOrRomaji(song)
                }
            }
            MorandiMenuRow(
                title: L(song.accompaniment == nil ? "song.action.import_accompaniment" : "song.action.replace_accompaniment"),
                systemImage: "music.quarternote.3",
                palette: palette
            ) {
                dismissPopover()
                workspace.chooseSidecar(song, lyrics: false)
            }
            if song.accompaniment == nil {
                MorandiMenuRow(
                    title: L(workspace.generationFailures[song.id] == nil ? "song.action.generate_accompaniment" : "song.action.retry_accompaniment"),
                    systemImage: "waveform",
                    palette: palette,
                    disabled: workspace.generating == song.id
                ) {
                    dismissPopover()
                    workspace.generate(song)
                }
            }
            MorandiMenuDivider(palette: palette)
            MorandiMenuRow(title: L("song.action.remove"), systemImage: "trash", palette: palette, destructive: true) {
                dismissPopover()
                workspace.deleting = song
            }
        }
    }
}

private struct DeleteConfirmView: View {
    let song: Song
    let palette: Palette
    let onConfirm: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(palette.dangerTint)
                        .frame(width: 40, height: 40)
                    Image(systemName: "trash")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(palette.danger)
                }
                Text(L("delete.title"))
                    .font(.system(size: 18.5, weight: .bold))
                    .foregroundStyle(palette.ink)
            }

            MorandiCard(palette: palette, padding: 14) {
                Text(L("delete.message", song.title))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            HStack {
                Spacer()
                Button(L("common.cancel")) { dismiss() }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 34, horizontalPadding: 14))
                    .keyboardShortcut(.cancelAction)
                Button(L("delete.confirm")) {
                    dismiss()
                    onConfirm()
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .danger, height: 34, horizontalPadding: 16))
                .keyboardShortcut(.defaultAction)
            }
        }
        .padding(24)
        .frame(width: 420)
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .background(palette.bg)
        .presentationBackground(palette.bg)
    }
}

private struct DeleteLyricsConfirmView: View {
    let song: Song
    let palette: Palette
    let onConfirm: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(palette.dangerTint)
                        .frame(width: 40, height: 40)
                    Image(systemName: "text.badge.minus")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(palette.danger)
                }
                Text(L("delete_lyrics.title"))
                    .font(.system(size: 18.5, weight: .bold))
                    .foregroundStyle(palette.ink)
            }

            MorandiCard(palette: palette, padding: 14) {
                Text(L("delete_lyrics.message", song.title))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            HStack {
                Spacer()
                Button(L("common.cancel")) { dismiss() }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 34, horizontalPadding: 14))
                    .keyboardShortcut(.cancelAction)
                Button(L("common.delete")) {
                    dismiss()
                    onConfirm()
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .danger, height: 34, horizontalPadding: 16))
                .keyboardShortcut(.defaultAction)
            }
        }
        .padding(24)
        .frame(width: 420)
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .background(palette.bg)
        .presentationBackground(palette.bg)
    }
}

private struct ImportPreviewView: View {
    let preview: ImportPreview
    let palette: Palette
    let onImport: ([ImportCandidate]) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var selected: Set<URL> = []
    @State private var showUnavailable = false

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .firstTextBaseline) {
                Text(preview.folder?.name ?? L("import_preview.default_title"))
                    .font(.system(size: 21, weight: .bold))
                    .foregroundStyle(palette.ink)
                Spacer()
                Text(L("import_preview.selected_count", selected.count))
                    .font(.system(size: 12.5, weight: .bold))
                    .foregroundStyle(palette.primary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(palette.tint, in: Capsule())
                    .monospacedDigit()
            }

            let summary = [preview.check.inLibrary == 0 ? nil : L("import_preview.in_library", preview.check.inLibrary),
                           preview.check.duplicates == 0 ? nil : L("import_preview.duplicates", preview.check.duplicates),
                           preview.check.unavailable.isEmpty ? nil : L("import_preview.unavailable", preview.check.unavailable.count)].compactMap { $0 }
            if !summary.isEmpty {
                Text(summary.joined(separator: "  ·  "))
                    .font(.subheadline)
                    .foregroundStyle(palette.secondary)
            }

            if preview.check.items.isEmpty {
                MorandiCard(palette: palette) {
                    VStack(spacing: 10) {
                        Image(systemName: "checkmark.circle")
                            .font(.system(size: 28, weight: .light))
                            .foregroundStyle(palette.primary)
                        Text(L("import_preview.empty"))
                            .font(.headline)
                            .foregroundStyle(palette.ink)
                    }
                    .frame(maxWidth: .infinity, minHeight: 190)
                }
            } else {
                ScrollView {
                    LazyVStack(spacing: 8) {
                        ForEach(preview.check.items) { item in
                            let candidate = item.candidate
                            let checked = selected.contains(item.id)
                            Button {
                                if checked { selected.remove(item.id) } else { selected.insert(item.id) }
                            } label: {
                                HStack(spacing: 12) {
                                    Image(systemName: checked ? "checkmark.circle.fill" : "circle")
                                        .font(.system(size: 17, weight: .semibold))
                                        .foregroundStyle(checked ? palette.primary : palette.muted)
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(candidate.audio.deletingPathExtension().lastPathComponent)
                                            .font(.system(size: 13.5, weight: .semibold))
                                            .foregroundStyle(palette.ink)
                                            .lineLimit(1)
                                        let details = [item.supplementsExisting ? L("import_preview.supplements") : nil,
                                            candidate.lyrics == nil ? nil : L("import_preview.lyrics"),
                                            candidate.accompaniment == nil ? nil : L("import_preview.accompaniment"),
                                            candidate.ambiguous ? L("import_preview.ambiguous") : nil].compactMap { $0 }
                                        if !details.isEmpty {
                                            Text(details.joined(separator: " · "))
                                                .font(.caption)
                                                .foregroundStyle(palette.secondary)
                                        }
                                    }
                                    Spacer()
                                }
                                .padding(.horizontal, 14)
                                .padding(.vertical, 10)
                                .background(
                                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                                        .fill(checked ? palette.tint : palette.surface)
                                        .overlay {
                                            RoundedRectangle(cornerRadius: 14, style: .continuous)
                                                .strokeBorder(checked ? palette.primary.opacity(0.24) : palette.outline, lineWidth: 1)
                                        }
                                )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }

            if !preview.check.unavailable.isEmpty {
                Button {
                    showUnavailable.toggle()
                } label: {
                    Label(L("import_preview.view_unavailable"), systemImage: "exclamationmark.triangle")
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 30, horizontalPadding: 12, fontSize: 12))
                .popover(isPresented: $showUnavailable, arrowEdge: .top) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(L("import_preview.view_unavailable"))
                            .font(.system(size: 13.5, weight: .bold))
                            .foregroundStyle(palette.ink)
                        ScrollView {
                            VStack(alignment: .leading, spacing: 4) {
                                ForEach(Array(preview.check.unavailable.enumerated()), id: \.offset) { _, note in
                                    Text(note)
                                        .font(.caption)
                                        .foregroundStyle(palette.secondary)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .frame(maxHeight: 180)
                    }
                    .padding(14)
                    .frame(width: 340)
                    .background(palette.bg)
                    .presentationBackground(palette.bg)
                }
            }

            HStack(spacing: 8) {
                if !preview.check.items.isEmpty {
                    Button(L("import_preview.select_all")) { selected = Set(preview.check.items.map(\.id)) }
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 32, horizontalPadding: 12, fontSize: 12.5))
                    Button(L("import_preview.clear_all")) { selected.removeAll() }
                        .disabled(selected.isEmpty)
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 32, horizontalPadding: 12, fontSize: 12.5))
                }
                Spacer()
                Button(preview.check.items.isEmpty ? L("common.done") : L("common.cancel")) { dismiss() }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 34, horizontalPadding: 14))
                    .keyboardShortcut(.cancelAction)
                if !preview.check.items.isEmpty {
                    Button(L("import_preview.import_n", selected.count)) {
                        onImport(preview.check.items.filter { selected.contains($0.id) }.map(\.candidate))
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 34, horizontalPadding: 18))
                    .keyboardShortcut(.defaultAction)
                    .disabled(selected.isEmpty)
                }
            }
        }
        .padding(24)
        .frame(width: 580, height: 440)
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .background(palette.bg)
        .presentationBackground(palette.bg)
        .onAppear { selected = Set(preview.check.items.map(\.id)) }
    }
}

private struct EditSongView: View {
    let palette: Palette
    @Environment(\.dismiss) private var dismiss
    @State private var title: String
    @State private var artist: String
    let onSave: (String, String) -> Void

    init(song: Song, palette: Palette, onSave: @escaping (String, String) -> Void) {
        self.palette = palette
        _title = State(initialValue: song.title)
        _artist = State(initialValue: song.artist)
        self.onSave = onSave
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(L("edit_song.title"))
                .font(.system(size: 19, weight: .bold))
                .foregroundStyle(palette.ink)

            MorandiCard(palette: palette, padding: 14) {
                VStack(alignment: .leading, spacing: 6) {
                    Text(L("edit_song.field.title")).font(.caption.weight(.semibold)).foregroundStyle(palette.secondary)
                    TextField(L("edit_song.field.title"), text: $title)
                        .textFieldStyle(.plain)
                        .padding(.horizontal, 12)
                        .frame(height: 36)
                        .background(palette.surfaceVariant.opacity(0.65), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
                VStack(alignment: .leading, spacing: 6) {
                    Text(L("edit_song.field.artist")).font(.caption.weight(.semibold)).foregroundStyle(palette.secondary)
                    TextField(L("edit_song.field.artist"), text: $artist)
                        .textFieldStyle(.plain)
                        .padding(.horizontal, 12)
                        .frame(height: 36)
                        .background(palette.surfaceVariant.opacity(0.65), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
            }

            HStack {
                Spacer()
                Button(L("common.cancel")) { dismiss() }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 34, horizontalPadding: 14))
                    .keyboardShortcut(.cancelAction)
                Button(L("common.save")) { onSave(title, artist); dismiss() }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 34, horizontalPadding: 18))
                    .keyboardShortcut(.defaultAction)
                    .disabled(title.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
        .padding(24)
        .frame(width: 410)
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .background(palette.bg)
        .presentationBackground(palette.bg)
    }
}
