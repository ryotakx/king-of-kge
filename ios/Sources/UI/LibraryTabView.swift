import KareokeCore
import SwiftUI

struct LibraryTabView: View {
    @Bindable var app: AppState
    let palette: Palette
    let bottomInset: CGFloat

    @FocusState private var searchFocused: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(spacing: 0) {
            header
            if app.searchVisible {
                searchBar
                    .padding(.top, 10)
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }
            if app.busy {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text(L("library.importing"))
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(palette.secondary)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .padding(.top, 8)
            }
            filterAndSortRow
                .padding(.top, 10)
                .padding(.bottom, 10)

            contentArea
        }
        .padding(.horizontal, 18)
        .padding(.top, 12)
        .background(palette.bg)
    }

    private var header: some View {
        HStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                Text(L("app.name"))
                    .font(.system(size: 28, weight: .bold))
                    .foregroundStyle(palette.ink)
                Text(subtitleText)
                    .font(.system(size: 13))
                    .foregroundStyle(palette.muted)
            }
            .padding(.leading, 4)

            Spacer(minLength: 8)

            Button {
                Haptics.tick()
                withAnimation(reduceMotion ? nil : .spring(response: 0.26, dampingFraction: 0.82)) {
                    app.searchVisible.toggle()
                    if app.searchVisible {
                        searchFocused = true
                    } else {
                        app.search = ""
                        searchFocused = false
                    }
                }
            } label: {
                Image(systemName: app.searchVisible ? "xmark" : "magnifyingglass")
                    .font(.system(size: 16, weight: .semibold))
            }
            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 44))
            .accessibilityLabel(L("library.search.desc"))

            Button {
                Haptics.tick()
                app.activeSheet = .importMenu
            } label: {
                Image(systemName: "plus")
                    .font(.system(size: 18, weight: .bold))
            }
            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 44, prominent: true))
            .accessibilityLabel(L("library.import.desc"))
        }
    }

    private var subtitleText: String {
        if app.songs.isEmpty { return L("library.subtitle.offline") }
        let shown = app.shownSongs.count
        if shown == app.songs.count {
            return L("library.count.total", app.songs.count)
        }
        return L("library.count.filtered", shown, app.songs.count)
    }

    private var searchBar: some View {
        HStack(spacing: 8) {
            TextField(L("library.search.hint"), text: $app.search)
                .focused($searchFocused)
                .font(.system(size: 15))
                .foregroundStyle(palette.ink)
                .submitLabel(.search)
            if !app.search.isEmpty {
                Button {
                    app.search = ""
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: 16))
                        .foregroundStyle(palette.muted)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(L("library.search.clear"))
            }
        }
        .padding(.horizontal, 14)
        .frame(height: 44)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(palette.surface)
                .overlay {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .strokeBorder(palette.outline, lineWidth: 1)
                }
        )
    }

    private var filterAndSortRow: some View {
        HStack(spacing: 8) {
            filterChip(title: L("library.filter.all"), selected: !app.hasAccompaniment) {
                Haptics.tick()
                app.hasAccompaniment = false
            }
            filterChip(title: L("library.filter.accompaniment"), selected: app.hasAccompaniment) {
                Haptics.tick()
                app.hasAccompaniment = true
            }

            Spacer(minLength: 4)

            if !app.songs.isEmpty {
                let customSort = app.sortField != .imported || app.sortDirection != .descending
                Button {
                    Haptics.tick()
                    app.activeSheet = .sort
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "arrow.up.arrow.down")
                            .font(.system(size: 12, weight: .bold))
                        Text("\(sortFieldName) \(app.sortDirection == .ascending ? "↑" : "↓")")
                            .font(.system(size: 12.5, weight: .bold))
                            .lineLimit(1)
                    }
                    .foregroundStyle(customSort ? palette.primary : palette.secondary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 7)
                    .background(customSort ? palette.tint : palette.surfaceVariant, in: Capsule())
                }
                .buttonStyle(SpringPressButtonStyle())
                .accessibilityLabel(L("sort.button.cd", sortFieldName, L(app.sortDirection == .ascending ? "sort.asc" : "sort.desc")))
            }
        }
    }

    private var sortFieldName: String {
        switch app.sortField {
        case .imported: return L("sort.by_added")
        case .title: return L("sort.by_name")
        case .artist: return L("sort.by_artist")
        }
    }

    private func filterChip(title: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 13, weight: .bold))
                .foregroundStyle(selected ? palette.onPrimary : palette.secondary)
                .padding(.horizontal, 14)
                .padding(.vertical, 7)
                .background(selected ? palette.primary : palette.surfaceVariant, in: Capsule())
        }
        .buttonStyle(SpringPressButtonStyle())
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    @ViewBuilder
    private var contentArea: some View {
        let shown = app.shownSongs
        if app.songs.isEmpty {
            emptyLibraryView
        } else if shown.isEmpty {
            emptySearchView
        } else {
            ScrollView {
                LazyVStack(spacing: 8) {
                    ForEach(shown) { song in
                        TrackRowCard(
                            song: song,
                            isCurrent: app.currentSong?.id == song.id,
                            isPlaying: app.currentSong?.id == song.id && app.player.active,
                            isGenerating: app.generating == song.id,
                            generationProgress: app.generationProgress,
                            generationFailed: app.generationFailures[song.id] != nil,
                            palette: palette,
                            onSelect: {
                                Haptics.tick()
                                app.selectFromLibrary(song)
                            },
                            onMore: {
                                Haptics.tick()
                                app.activeSheet = .trackActions(song)
                            }
                        )
                    }
                }
                .padding(.top, 2)
                .padding(.bottom, bottomInset)
            }
            .scrollIndicators(.hidden)
        }
    }

    private var emptyLibraryView: some View {
        VStack(spacing: 0) {
            Spacer()
            Image(systemName: "music.note")
                .font(.system(size: 38, weight: .semibold))
                .foregroundStyle(palette.primary)
            Text(L("library.empty.title"))
                .font(.system(size: 18, weight: .bold))
                .foregroundStyle(palette.ink)
                .padding(.top, 14)
            Text(L("library.empty.desc"))
                .font(.system(size: 14))
                .foregroundStyle(palette.secondary)
                .multilineTextAlignment(.center)
                .lineSpacing(3)
                .padding(.top, 6)

            HStack(spacing: 12) {
                Button(L("import.mac.title")) {
                    Haptics.tick()
                    app.activeSheet = .devicePairing
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 46, horizontalPadding: 12, fullWidth: true))

                Button(L("import.phone.title")) {
                    Haptics.tick()
                    app.filePicker = .libraryImport
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 46, horizontalPadding: 12, fullWidth: true))
            }
            .padding(.top, 22)
            Spacer()
        }
        .padding(.horizontal, 16)
        .padding(.bottom, bottomInset * 0.7)
    }

    private var emptySearchView: some View {
        VStack(spacing: 0) {
            Spacer()
            Image(systemName: "magnifyingglass")
                .font(.system(size: 34, weight: .medium))
                .foregroundStyle(palette.primary)
            Text(L("library.search.empty"))
                .font(.system(size: 18, weight: .bold))
                .foregroundStyle(palette.ink)
                .padding(.top, 14)
            Text(L("library.search.empty.desc"))
                .font(.system(size: 14))
                .foregroundStyle(palette.secondary)
                .multilineTextAlignment(.center)
                .padding(.top, 6)
            Spacer()
        }
        .padding(.horizontal, 16)
        .padding(.bottom, bottomInset * 0.7)
    }
}

private struct TrackRowCard: View {
    let song: Song
    let isCurrent: Bool
    let isPlaying: Bool
    let isGenerating: Bool
    let generationProgress: Double
    let generationFailed: Bool
    let palette: Palette
    let onSelect: () -> Void
    let onMore: () -> Void

    var body: some View {
        HStack(spacing: 0) {
            Button(action: onSelect) {
                HStack(spacing: 10) {
                    if isCurrent {
                        RoundedRectangle(cornerRadius: 2, style: .continuous)
                            .fill(palette.primary)
                            .frame(width: 3.5, height: 28)

                        WaveformBarsView(color: palette.primary, playing: isPlaying)
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        Text(song.title)
                            .font(.system(size: 16, weight: .bold))
                            .foregroundStyle(isCurrent ? palette.primary : palette.ink)
                            .lineLimit(1)

                        HStack(spacing: 8) {
                            Text(metaSubtitle)
                                .font(.system(size: 13))
                                .foregroundStyle(palette.secondary)
                                .lineLimit(1)

                            Spacer(minLength: 4)

                            badgesRow
                        }
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            Button(action: onMore) {
                Image(systemName: "ellipsis")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(palette.muted)
                    .frame(width: 40, height: 40)
                    .contentShape(Rectangle())
            }
            .buttonStyle(SpringPressButtonStyle(scale: 0.90))
            .accessibilityLabel(L("track.more.a11y", song.title))
        }
        .padding(.leading, 14)
        .padding(.trailing, 8)
        .padding(.vertical, 13)
        .frame(minHeight: 68)
        .background(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .fill(isCurrent ? palette.tint : palette.surface)
        )
        .accessibilityElement(children: .contain)
        .accessibilityLabel(isCurrent ? L("track.current.a11y", song.title) : song.title)
    }

    private var metaSubtitle: String {
        let duration = playbackTime(song.duration)
        if song.artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return duration
        }
        return "\(song.artist) · \(duration)"
    }

    @ViewBuilder
    private var badgesRow: some View {
        let tuned = trackTuningSummary(pitch: song.practice.pitch, speed: song.practice.speed)
        if song.accompaniment != nil || isGenerating || generationFailed || song.lyrics != nil || !tuned.isEmpty || song.practice.enabled {
            HStack(spacing: 5) {
                if song.accompaniment != nil {
                    badge(L("track.badge.accompaniment"), bg: palette.tint, fg: palette.primary)
                } else if isGenerating {
                    let pct = min(99, max(0, Int((generationProgress * 100.0).rounded())))
                    badge(L("track.badge.accomp_generating", pct), bg: palette.tint, fg: palette.primary)
                } else if generationFailed {
                    badge(L("track.badge.accomp_failed"), bg: palette.dangerTint, fg: palette.danger)
                }
                if song.lyrics != nil {
                    badge(L("track.badge.lyrics"), bg: palette.surfaceVariant, fg: palette.secondary)
                }
                if !tuned.isEmpty {
                    badge(tuned, bg: palette.surfaceVariant, fg: palette.secondary)
                }
                if song.practice.enabled {
                    badge("AB", bg: palette.surfaceVariant, fg: palette.primary)
                }
            }
        }
    }

    private func badge(_ text: String, bg: Color, fg: Color) -> some View {
        Text(text)
            .font(.system(size: 11, weight: .bold))
            .foregroundStyle(fg)
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .background(bg, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }
}
