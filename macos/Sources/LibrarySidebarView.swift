import KareokeCore
import SwiftUI
import UniformTypeIdentifiers

enum WorkspaceFocus: Hashable {
    case search
    case library
}

struct LibrarySidebarView: View {
    @Bindable var workspace: Workspace
    let palette: Palette
    var focus: FocusState<WorkspaceFocus?>.Binding
    @Binding var pairingPresented: Bool
    let onCollapseSidebar: () -> Void

    @State private var dropTargeted = false
    @State private var showImportPopover = false
    @State private var showSortPopover = false
    @State private var showImportNotesPopover = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var shownSongs: [Song] { workspace.shownSongs }
    private var link: DeviceLink { workspace.deviceLink }

    var body: some View {
        VStack(spacing: 0) {
            headerSection
                .padding(.horizontal, 16)
                .padding(.top, 36)
                .padding(.bottom, 10)

            trackListSection
                .frame(maxWidth: .infinity, maxHeight: .infinity)

            if let result = workspace.importResult {
                importSummaryBanner(result)
                    .padding(.horizontal, 12)
                    .padding(.bottom, 8)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            if workspace.busy {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text(L("track.library_loading"))
                        .font(.caption)
                        .foregroundStyle(palette.secondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }

            bottomDock
                .padding(.horizontal, 12)
                .padding(.top, 6)
                .padding(.bottom, 12)
        }
        .background(palette.bg)
        .overlay {
            if dropTargeted {
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .strokeBorder(style: StrokeStyle(lineWidth: 2, dash: [7, 5]))
                    .foregroundStyle(palette.primary)
                    .background(palette.tint.opacity(0.65), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .overlay {
                        VStack(spacing: 8) {
                            Image(systemName: "tray.and.arrow.down")
                                .font(.system(size: 26, weight: .semibold))
                            Text(L("sidebar.drop_hint"))
                                .font(.system(size: 13.5, weight: .semibold))
                        }
                        .foregroundStyle(palette.primary)
                    }
                    .padding(10)
                    .allowsHitTesting(false)
            }
        }
        .dropDestination(for: URL.self) { files, _ in
            guard !files.isEmpty, !workspace.busy else { return false }
            workspace.previewFiles(files)
            return true
        } isTargeted: { targeted in
            withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.16)) {
                dropTargeted = targeted
            }
        }
    }

    private var headerSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .center, spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(L("app.name"))
                        .font(.system(size: 21, weight: .bold))
                        .foregroundStyle(palette.ink)
                        .accessibilityAddTraits(.isHeader)
                    Text(countSubtitle)
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(palette.muted)
                        .monospacedDigit()
                }
                Spacer(minLength: 4)
                Button {
                    showImportPopover.toggle()
                } label: {
                    Image(systemName: "plus")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(palette.primary)
                        .frame(width: 34, height: 34)
                        .background(palette.tint, in: Circle())
                }
                .buttonStyle(SpringPressButtonStyle())
                .disabled(workspace.busy)
                .accessibilityLabel(L("sidebar.import"))
                .help(L("sidebar.import.help"))
                .popover(isPresented: $showImportPopover, arrowEdge: .bottom) {
                    MorandiMenuPopover(palette: palette) {
                        MorandiMenuRow(title: L("menu.import_files"), systemImage: "doc.badge.plus", palette: palette) {
                            showImportPopover = false
                            workspace.chooseFiles()
                        }
                        MorandiMenuRow(title: L("menu.link_folder"), systemImage: "folder.badge.plus", palette: palette) {
                            showImportPopover = false
                            workspace.chooseFolder()
                        }
                        if !workspace.folders.isEmpty {
                            MorandiMenuDivider(palette: palette)
                            ForEach(workspace.folders) { folder in
                                MorandiMenuRow(title: L("sidebar.scan_folder", folder.name), systemImage: "arrow.clockwise", palette: palette) {
                                    showImportPopover = false
                                    workspace.scan(folder)
                                }
                            }
                        }
                    }
                }

                Button(action: onCollapseSidebar) {
                    Image(systemName: "sidebar.left")
                        .font(.system(size: 13, weight: .semibold))
                }
                .buttonStyle(TonalIconButtonStyle(palette: palette, size: 34))
                .accessibilityLabel(L("sidebar.collapse"))
                .help(L("sidebar.collapse.help"))
            }
            .frame(height: 44)

            // Search pill
            HStack(spacing: 8) {
                Button { focus.wrappedValue = .search } label: {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(focus.wrappedValue == .search ? palette.primary : palette.muted)
                }
                .buttonStyle(.plain)
                .keyboardShortcut("f")
                .accessibilityLabel(L("sidebar.search.label"))

                TextField(L("sidebar.search.placeholder"), text: $workspace.search)
                    .textFieldStyle(.plain)
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.ink)
                    .focused(focus, equals: .search)
                    .onSubmit {
                        if let song = shownSongs.first {
                            workspace.select(song)
                            focus.wrappedValue = .library
                        }
                    }
                    .onExitCommand {
                        if workspace.search.isEmpty { focus.wrappedValue = .library }
                        else { workspace.search = "" }
                    }

                if !workspace.search.isEmpty {
                    Button {
                        workspace.search = ""
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .font(.system(size: 13))
                            .foregroundStyle(palette.muted)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(L("sidebar.search.clear"))
                }
            }
            .padding(.horizontal, 12)
            .frame(height: 36)
            .background(palette.surface, in: Capsule())
            .overlay {
                Capsule().strokeBorder(focus.wrappedValue == .search ? palette.primary : palette.outline, lineWidth: 1)
            }

            // Sliding segmented filter pill + compact sort trigger
            HStack(spacing: 8) {
                SegmentedPillControl(
                    items: [
                        .init(id: false, title: L("sidebar.filter.all")),
                        .init(id: true, title: L("sidebar.filter.accompaniment"))
                    ],
                    selection: $workspace.hasAccompaniment,
                    palette: palette,
                    primaryIndicator: true,
                    height: 34
                )

                Button {
                    showSortPopover.toggle()
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: "arrow.up.arrow.down")
                            .font(.system(size: 11, weight: .bold))
                        Text(sortShortLabel)
                            .font(.system(size: 11.5, weight: .bold))
                            .lineLimit(1)
                    }
                    .foregroundStyle(isCustomSort ? palette.primary : palette.secondary)
                    .padding(.horizontal, 10)
                    .frame(height: 34)
                    .background(isCustomSort ? palette.tint : palette.surfaceVariant, in: Capsule())
                    .overlay {
                        Capsule().strokeBorder(isCustomSort ? palette.primary.opacity(0.24) : palette.outline, lineWidth: 1)
                    }
                }
                .buttonStyle(SpringPressButtonStyle())
                .accessibilityLabel(L("sort.title"))
                .help(L("sort.help"))
                .popover(isPresented: $showSortPopover, arrowEdge: .bottom) {
                    sortPopover
                }
            }
        }
    }

    private var isCustomSort: Bool {
        workspace.sortField != .imported || workspace.sortDirection != .descending
    }

    private var sortShortLabel: String {
        let fieldName: String = switch workspace.sortField {
        case .imported: L("sort.by_added")
        case .title: L("sort.by_name")
        case .artist: L("sort.by_artist")
        }
        let arrow = workspace.sortDirection == .ascending ? "↑" : "↓"
        return "\(fieldName) \(arrow)"
    }

    private var sortPopover: some View {
        MorandiMenuPopover(palette: palette, width: 236) {
            Text(L("sort.title"))
                .font(.system(size: 13.5, weight: .bold))
                .foregroundStyle(palette.ink)
                .padding(.horizontal, 8)
                .padding(.top, 4)
                .padding(.bottom, 4)

            SegmentedPillControl(
                items: [
                    .init(id: LibrarySortDirection.ascending, title: L("sort.asc")),
                    .init(id: LibrarySortDirection.descending, title: L("sort.desc"))
                ],
                selection: $workspace.sortDirection,
                palette: palette,
                primaryIndicator: true,
                height: 32
            )
            .padding(.horizontal, 4)
            .padding(.bottom, 6)

            ForEach(LibrarySortField.allCases, id: \.rawValue) { field in
                let label: String = switch field {
                case .imported: L("sort.by_added")
                case .title: L("sort.by_name")
                case .artist: L("sort.by_artist")
                }
                let selected = workspace.sortField == field
                MorandiMenuRow(
                    title: label,
                    systemImage: selected ? "checkmark" : "arrow.up.arrow.down",
                    palette: palette
                ) {
                    workspace.sortField = field
                    showSortPopover = false
                }
            }
        }
    }

    private var countSubtitle: String {
        if workspace.songs.isEmpty { return L("sidebar.count.empty") }
        if shownSongs.count != workspace.songs.count {
            return L("sidebar.count.filtered", shownSongs.count, workspace.songs.count)
        }
        return L("sidebar.count.total", workspace.songs.count)
    }

    private var trackListSection: some View {
        ScrollViewReader { reader in
            ScrollView {
                if shownSongs.isEmpty {
                    emptyListPlaceholder
                        .padding(.horizontal, 20)
                        .padding(.top, 48)
                } else {
                    LazyVStack(spacing: 8) {
                        ForEach(shownSongs) { song in
                            TrackCardRow(
                                song: song,
                                isSelected: song.id == workspace.selectedSongID,
                                isPlaying: song.id == workspace.currentSong?.id && workspace.player.active,
                                isGenerating: workspace.generating == song.id,
                                generationProgress: workspace.generationProgress,
                                generationFailed: workspace.generationFailures[song.id] != nil,
                                palette: palette,
                                workspace: workspace,
                                onSelect: {
                                    focus.wrappedValue = .library
                                    workspace.select(song)
                                },
                                onPlay: {
                                    focus.wrappedValue = .library
                                    workspace.select(song, play: true)
                                }
                            )
                            .id(song.id)
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.top, 4)
                    .padding(.bottom, 12)
                }
            }
            .scrollIndicators(.hidden)
            .focusable()
            .focusEffectDisabled()
            .focused(focus, equals: .library)
            .onKeyPress(.upArrow) {
                moveSelection(delta: -1, reader: reader)
                return .handled
            }
            .onKeyPress(.downArrow) {
                moveSelection(delta: 1, reader: reader)
                return .handled
            }
            .onKeyPress(.return) {
                if let id = workspace.selectedSongID, let song = shownSongs.first(where: { $0.id == id }) {
                    workspace.select(song, play: true)
                    return .handled
                }
                return .ignored
            }
            .onChange(of: workspace.selectedSongID) { _, id in
                guard let id else { return }
                withAnimation(reduceMotion ? nil : .easeOut(duration: 0.2)) {
                    reader.scrollTo(id)
                }
            }
            .accessibilityLabel(L("sidebar.list.label"))
        }
    }

    private func moveSelection(delta: Int, reader: ScrollViewProxy) {
        guard !shownSongs.isEmpty else { return }
        let currentIndex = shownSongs.firstIndex { $0.id == workspace.selectedSongID } ?? -1
        let nextIndex = min(shownSongs.count - 1, max(0, currentIndex + delta))
        let target = shownSongs[nextIndex]
        workspace.select(target)
        withAnimation(reduceMotion ? nil : .easeOut(duration: 0.18)) {
            reader.scrollTo(target.id)
        }
    }

    private var emptyListPlaceholder: some View {
        VStack(spacing: 10) {
            ZStack {
                Circle()
                    .fill(palette.surfaceVariant)
                    .frame(width: 48, height: 48)
                Image(systemName: workspace.songs.isEmpty ? "music.note.list" : "magnifyingglass")
                    .font(.system(size: 19, weight: .semibold))
                    .foregroundStyle(palette.primary)
            }
            Text(workspace.songs.isEmpty ? L("sidebar.empty.songs.title") : L("sidebar.empty.search.title"))
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(palette.ink)
            Text(workspace.songs.isEmpty ? L("sidebar.empty.songs.desc") : L("sidebar.empty.search.desc"))
                .font(.caption)
                .foregroundStyle(palette.secondary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
    }

    private func importSummaryBanner(_ result: ImportResult) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "tray.and.arrow.down.fill")
                .font(.caption.weight(.semibold))
                .foregroundStyle(palette.primary)
            Text(L("sidebar.import_banner.summary", result.added, result.reused))
                .font(.caption.weight(.semibold))
                .foregroundStyle(palette.ink)
            if !result.details.isEmpty {
                Button {
                    showImportNotesPopover.toggle()
                } label: {
                    Text(L("sidebar.import_banner.notes", result.details.count))
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(palette.primary)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(palette.surface.opacity(0.75), in: Capsule())
                }
                .buttonStyle(SpringPressButtonStyle())
                .popover(isPresented: $showImportNotesPopover, arrowEdge: .top) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(L("sidebar.import_banner.notes.title"))
                            .font(.system(size: 13.5, weight: .bold))
                            .foregroundStyle(palette.ink)
                        ScrollView {
                            VStack(alignment: .leading, spacing: 4) {
                                ForEach(Array(result.details.enumerated()), id: \.offset) { _, detail in
                                    Text(detail)
                                        .font(.caption)
                                        .foregroundStyle(palette.secondary)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .frame(maxHeight: 160)
                    }
                    .padding(14)
                    .frame(width: 300)
                    .background(palette.bg)
                    .presentationBackground(palette.bg)
                }
            }
            Spacer(minLength: 4)
            Button {
                withAnimation(reduceMotion ? nil : .easeOut(duration: 0.18)) {
                    workspace.importResult = nil
                }
            } label: {
                Image(systemName: "xmark")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(palette.secondary)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(L("sidebar.import_banner.close"))
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .background(palette.tint, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    private var bottomDock: some View {
        HStack(spacing: 8) {
            Button { pairingPresented = true } label: {
                HStack(spacing: 7) {
                    Circle()
                        .fill(linkStatusColor)
                        .frame(width: 7, height: 7)
                    Text(linkStatusLabel)
                        .font(.system(size: 12.5, weight: .semibold))
                        .lineLimit(1)
                    Spacer(minLength: 2)
                    Image(systemName: "iphone.and.arrow.forward")
                        .font(.system(size: 12, weight: .semibold))
                }
                .foregroundStyle(link.connected ? palette.primary : palette.ink)
                .padding(.horizontal, 13)
                .frame(height: 38)
                .background(link.connected ? palette.tint : palette.surface, in: Capsule())
                .overlay {
                    Capsule().strokeBorder(link.connected ? palette.primary.opacity(0.28) : palette.outline, lineWidth: 1)
                }
            }
            .buttonStyle(SpringPressButtonStyle())
            .accessibilityLabel(L("sidebar.link.title"))
            .help(L("sidebar.link.title"))

            Button { workspace.settings = true } label: {
                Image(systemName: "gearshape")
                    .font(.system(size: 14, weight: .semibold))
            }
            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 38))
            .accessibilityLabel(L("sidebar.settings.title"))
            .help(L("sidebar.settings.help"))
        }
    }

    private var linkStatusColor: Color {
        if link.connected { return palette.primary }
        if link.phone != nil { return palette.secondary }
        return palette.muted
    }

    private var linkStatusLabel: String {
        if let p = link.progress {
            return L(p.sending ? "sidebar.link.sending" : "sidebar.link.receiving", p.songIndex, p.songTotal, p.songTitle)
        }
        if let phone = link.phone {
            return link.connected ? L("sidebar.link.connected", phone) : L("sidebar.link.reconnecting")
        }
        return L("sidebar.link.title")
    }
}

private struct TrackCardRow: View {
    let song: Song
    let isSelected: Bool
    let isPlaying: Bool
    let isGenerating: Bool
    let generationProgress: Double
    let generationFailed: Bool
    let palette: Palette
    let workspace: Workspace
    let onSelect: () -> Void
    let onPlay: () -> Void

    @State private var hovered = false
    @State private var moreHovered = false
    @State private var showMorePopover = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var badgeSummary: String {
        let pitch = Int(song.practice.pitch.rounded())
        let speedChanged = abs(song.practice.speed - 1.0) >= 0.005
        var parts: [String] = []
        if pitch != 0 {
            parts.append(pitchBadgeText(Double(pitch)))
        }
        if speedChanged {
            parts.append(String(format: "%.2f×", song.practice.speed))
        }
        return parts.joined(separator: " · ")
    }

    var body: some View {
        HStack(spacing: 10) {
            HStack(spacing: 10) {
                if isSelected {
                    RoundedRectangle(cornerRadius: 2, style: .continuous)
                        .fill(palette.primary)
                        .frame(width: 3.5, height: 28)

                    WaveformBarsView(color: palette.primary, playing: isPlaying)
                }

                VStack(alignment: .leading, spacing: 4) {
                    Text(song.title)
                        .font(.system(size: 14, weight: .bold))
                        .foregroundStyle(isSelected ? palette.primary : palette.ink)
                        .lineLimit(1)

                    HStack(spacing: 5) {
                        Text(subtitleText)
                            .font(.system(size: 12))
                            .foregroundStyle(palette.secondary)
                            .lineLimit(1)
                            .monospacedDigit()

                        Spacer(minLength: 4)

                        if song.accompaniment != nil {
                            badgePill(L("track.badge.accompaniment"), bg: isSelected ? palette.surface : palette.tint, fg: palette.primary)
                        } else if isGenerating {
                            let pct = min(99, max(0, Int((generationProgress * 100.0).rounded())))
                            badgePill(L("track.badge.accomp_generating", pct), bg: palette.tint, fg: palette.primary)
                        } else if generationFailed {
                            badgePill(L("track.badge.accomp_failed"), bg: palette.dangerTint, fg: palette.danger)
                        }

                        if song.lyrics != nil {
                            badgePill(L("track.badge.lyrics"), bg: palette.surfaceVariant, fg: palette.secondary)
                        }

                        if !badgeSummary.isEmpty {
                            badgePill(badgeSummary, bg: palette.surfaceVariant, fg: palette.secondary)
                        }

                        if song.practice.enabled {
                            badgePill("AB", bg: palette.surfaceVariant, fg: palette.primary)
                        }
                    }
                }
            }
            .contentShape(Rectangle())
            .onTapGesture(count: 2, perform: onPlay)
            .simultaneousGesture(TapGesture(count: 1).onEnded(onSelect))

            Button {
                showMorePopover.toggle()
            } label: {
                Image(systemName: "ellipsis")
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(moreHovered || showMorePopover ? palette.primary : palette.muted)
                    .frame(width: 28, height: 28)
                    .background(
                        Circle().fill(
                            moreHovered || showMorePopover
                                ? (isSelected ? palette.surface : palette.surfaceVariant)
                                : (isSelected ? palette.surface.opacity(0.65) : palette.surfaceVariant.opacity(0.8))
                        )
                    )
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .onHover { moreHovered = $0 }
            .opacity(hovered || isSelected || showMorePopover ? 1 : 0)
            .allowsHitTesting(hovered || isSelected || showMorePopover)
            .accessibilityLabel(L("track.more.a11y", song.title))
            .help(L("track.more.help"))
            .popover(isPresented: $showMorePopover, arrowEdge: .trailing) {
                SongActionsPopover(workspace: workspace, song: song, palette: palette) {
                    showMorePopover = false
                }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .frame(minHeight: 60)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(isSelected ? palette.tint : palette.surface)
                .overlay {
                    if hovered && !isSelected {
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .fill(palette.ink.opacity(palette.isDark ? 0.05 : 0.025))
                    }
                }
                .overlay {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .strokeBorder(
                            isSelected ? palette.primary.opacity(0.24) : palette.outline.opacity(0.65),
                            lineWidth: 1
                        )
                }
        )
        .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .onHover { hovered = $0 }
        .contextMenu {
            SongActions(workspace: workspace, song: song)
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: isSelected)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(isSelected ? L("track.current.a11y", song.title) : song.title)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private var subtitleText: String {
        let duration = playbackTime(song.duration)
        if song.artist.isEmpty { return duration }
        return "\(song.artist) · \(duration)"
    }

    private func badgePill(_ text: String, bg: Color, fg: Color) -> some View {
        Text(text)
            .font(.system(size: 10.5, weight: .bold))
            .foregroundStyle(fg)
            .padding(.horizontal, 6.5)
            .padding(.vertical, 2)
            .background(bg, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
            .monospacedDigit()
    }
}
