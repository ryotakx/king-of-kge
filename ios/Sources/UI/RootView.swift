import Combine
import KareokeCore
import SwiftUI

struct RootView: View {
    @Bindable var app: AppState

    @AppStorage("theme") private var theme = "forest"
    @AppStorage("appearance") private var appearance = "system"
    @Environment(\.colorScheme) private var scheme
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var navSpace

    private let saveTick = Timer.publish(every: 5, on: .main, in: .common).autoconnect()

    private var palette: Palette {
        Palette(theme, dark: Palette.isDark(appearance: appearance, scheme: scheme))
    }

    private var bottomScrollInset: CGFloat {
        app.currentSong == nil ? 96 : 172
    }

    private var shouldKeepScreenAwakeForPractice: Bool {
        scenePhase == .active && app.practiceExpanded && app.player.active
    }

    var body: some View {
        ZStack {
            Group {
                switch app.selectedTab {
                case .library:
                    LibraryTabView(app: app, palette: palette, bottomInset: bottomScrollInset)
                case .settings:
                    SettingsTabView(
                        app: app,
                        palette: palette,
                        theme: $theme,
                        appearance: $appearance,
                        bottomInset: bottomScrollInset
                    )
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            // Floating Mini Player + Pill Navigation Bar
            if !app.practiceExpanded {
                VStack(spacing: 10) {
                    Spacer()

                    if let song = app.currentSong {
                        MiniPlayerBarView(
                            song: song,
                            player: app.player,
                            palette: palette,
                            onExpand: {
                                Haptics.tick()
                                withAnimation(reduceMotion ? nil : .spring(response: 0.34, dampingFraction: 0.86)) {
                                    app.practiceExpanded = true
                                }
                            },
                            onTogglePlayPause: {
                                Haptics.confirm()
                                app.player.toggle()
                            }
                        )
                        .padding(.horizontal, 16)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                    }

                    FloatingNavBarView(
                        selectedTab: $app.selectedTab,
                        palette: palette,
                        namespace: navSpace
                    )
                    .padding(.bottom, 12)
                }
            }

            // Library/Settings Toast Banner
            if !app.practiceExpanded, let toast = app.toastMessage {
                VStack {
                    Spacer()
                    Text(toast)
                        .font(.system(size: 13, weight: .bold))
                        .foregroundStyle(palette.ink)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 9)
                        .background(
                            Capsule()
                                .fill(palette.surfaceElevated)
                                .overlay { Capsule().strokeBorder(palette.outline, lineWidth: 1) }
                        )
                        .shadow(color: Color.black.opacity(0.10), radius: 8, y: 2)
                        .padding(.bottom, app.currentSong == nil ? 84 : 160)
                }
                .allowsHitTesting(false)
                .transition(.opacity.combined(with: .scale(scale: 0.94)))
            }

            // Full-Screen Immersive Practice Studio
            if app.practiceExpanded, let song = app.currentSong ?? app.loadingSong {
                PracticeScreenView(
                    app: app,
                    song: song,
                    palette: palette,
                    onCollapse: {
                        withAnimation(reduceMotion ? nil : .spring(response: 0.32, dampingFraction: 0.88)) {
                            app.practiceExpanded = false
                        }
                    }
                )
                .id(song.id)
                .zIndex(10)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .background(palette.bg.ignoresSafeArea())
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .preferredColorScheme(appearance == "system" ? nil : (appearance == "dark" ? .dark : .light))
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.22), value: "\(theme)-\(palette.isDark)")
        .animation(reduceMotion ? nil : .spring(response: 0.32, dampingFraction: 0.86), value: app.practiceExpanded)
        .task {
            await app.restore()
        }
        .onChange(of: shouldKeepScreenAwakeForPractice, initial: true) { _, keepAwake in
            IdleTimerCoordinator.shared.set(.practicePlayback, active: keepAwake)
        }
        .onChange(of: app.canSkipTracks, initial: true) { _, _ in
            app.syncSkipCommands()
        }
        .onChange(of: app.modelManager.hasAnyReadyModel) { wasReady, isReady in
            if !wasReady && isReady {
                app.onModelReady()
                app.showToast(L("model.toast.ready"))
            }
        }
        .onDisappear {
            IdleTimerCoordinator.shared.set(.practicePlayback, active: false)
        }
        .onReceive(saveTick) { _ in
            Task { await app.remember() }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background || phase == .inactive {
                Task { await app.remember() }
            }
        }
        .sheet(item: $app.activeSheet, onDismiss: {
            app.runPendingAfterSheet()
        }) { sheet in
            switch sheet {
            case .importMenu:
                ImportMenuSheetView(app: app, palette: palette)
            case .sort:
                SortSheetView(app: app, palette: palette)
            case .trackActions(let song):
                TrackActionSheetView(app: app, song: song, palette: palette)
            case .rename(let song):
                RenameSongSheetView(app: app, song: song, palette: palette)
            case .deleteConfirm(let song):
                DeleteConfirmSheetView(app: app, song: song, palette: palette)
            case .deleteLyricsConfirm(let song):
                DeleteLyricsConfirmSheetView(app: app, song: song, palette: palette)
            case .devicePairing:
                DevicePairingSheetView(app: app, palette: palette)
            case .browserTransfer:
                TransferSheetView(app: app, palette: palette)
            }
        }
        .sheet(item: $app.filePicker) { target in
            DocumentPicker(target: target) { urls in
                app.importPickedFiles(urls, target: target)
            }
        }
        .alert(
            L("alert.unfinished.title"),
            isPresented: Binding(
                get: { app.error != nil || app.player.failure != nil },
                set: { if !$0 { app.error = nil; app.player.failure = nil } }
            )
        ) {
            Button(L("common.ok"), role: .cancel) {}
        } message: {
            Text(app.error ?? app.player.failure ?? "")
        }
    }
}

private struct MiniPlayerBarView: View {
    let song: Song
    let player: Playback
    let palette: Palette
    let onExpand: () -> Void
    let onTogglePlayPause: () -> Void

    private var subtitleText: String {
        var parts: [String] = []
        let artist = song.artist.trimmingCharacters(in: .whitespacesAndNewlines)
        if !artist.isEmpty {
            parts.append(artist)
        }
        let tuned = trackTuningSummary(pitch: player.practice.pitch, speed: player.practice.speed)
        if !tuned.isEmpty {
            parts.append(tuned)
        } else if artist.isEmpty {
            parts.append(L("mini.default_sub"))
        }
        if song.accompaniment != nil {
            let mixBadge = VocalMixHelper.miniPlayerBadge(
                for: VocalMixHelper.vocalPercent(fromMix: player.practice.mix),
                vocalSolo: player.practice.vocalSolo
            )
            if !mixBadge.isEmpty { parts.append(mixBadge) }
        }
        if player.practice.enabled {
            parts.append(L("mini.looping"))
        }
        return parts.joined(separator: " · ")
    }

    var body: some View {
        HStack(spacing: 10) {
            Button(action: onExpand) {
                HStack(spacing: 12) {
                    WaveformBarsView(color: palette.primary, playing: player.active)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(song.title)
                            .font(.system(size: 15, weight: .bold))
                            .foregroundStyle(palette.ink)
                            .lineLimit(1)
                        Text(subtitleText)
                            .font(.system(size: 12))
                            .foregroundStyle(palette.secondary)
                            .lineLimit(1)
                    }
                    Spacer(minLength: 4)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(SpringPressButtonStyle())

            Button(action: onTogglePlayPause) {
                Image(systemName: player.active ? "pause.fill" : "play.fill")
                    .font(.system(size: 15, weight: .bold))
            }
            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 42, prominent: true))
            .accessibilityLabel(L("cd.play_pause"))
        }
        .padding(.leading, 14)
        .padding(.trailing, 10)
        .padding(.vertical, 10)
        .background(
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .fill(palette.surfaceElevated)
                .overlay {
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .strokeBorder(palette.outline, lineWidth: 1)
                }
        )
        .shadow(color: Color.black.opacity(palette.isDark ? 0.30 : 0.08), radius: 10, y: 3)
        .accessibilityElement(children: .contain)
        .accessibilityLabel(L("mini.cd", song.title))
    }
}

private struct FloatingNavBarView: View {
    @Binding var selectedTab: MainTab
    let palette: Palette
    let namespace: Namespace.ID

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: 0) {
            navTab(tab: .library, icon: "music.note.list", title: L("nav.library"))
            navTab(tab: .settings, icon: "gearshape.fill", title: L("nav.settings"))
        }
        .padding(4)
        .frame(width: 236, height: 56)
        .background(
            Capsule()
                .fill(palette.surfaceElevated)
                .overlay {
                    Capsule().strokeBorder(palette.outline, lineWidth: 1)
                }
        )
        .shadow(color: Color.black.opacity(palette.isDark ? 0.32 : 0.10), radius: 12, y: 4)
    }

    private func navTab(tab: MainTab, icon: String, title: String) -> some View {
        let selected = selectedTab == tab
        return Button {
            Haptics.tick()
            withAnimation(reduceMotion ? nil : .spring(response: 0.32, dampingFraction: 0.84)) {
                selectedTab = tab
            }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: icon)
                    .font(.system(size: 15, weight: .semibold))
                Text(title)
                    .font(.system(size: 14, weight: .bold))
            }
            .foregroundStyle(selected ? palette.primary : palette.secondary)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background {
                if selected {
                    Capsule()
                        .fill(palette.tint)
                        .matchedGeometryEffect(id: "floating-nav-pill", in: namespace)
                }
            }
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}
