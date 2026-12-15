import KareokeCore
import SwiftUI

struct VocalMixSheetView: View {
    @Bindable var app: AppState
    let palette: Palette
    @Binding var preferredHalfMicPercent: Int
    @Environment(\.dismiss) private var dismiss

    @State private var vocalPercent: Int
    @State private var vocalSolo: Bool
    @State private var lastDispatch = Date.distantPast

    init(app: AppState, palette: Palette, preferredHalfMicPercent: Binding<Int>) {
        self.app = app
        self.palette = palette
        self._preferredHalfMicPercent = preferredHalfMicPercent
        let initial = VocalMixHelper.vocalPercent(fromMix: app.player.practice.mix)
        _vocalPercent = State(initialValue: initial)
        _vocalSolo = State(initialValue: app.player.practice.vocalSolo)
    }

    private var currentSong: Song? { app.currentSong }
    private var hasAccompaniment: Bool { currentSong?.accompaniment != nil }
    private var modelReady: Bool { app.modelManager.hasAnyReadyModel }
    private var isGenerating: Bool {
        guard let id = currentSong?.id else { return false }
        return app.generating == id
    }
    private var generatingPercent: Int {
        min(99, max(0, Int((app.generationProgress * 100.0).rounded())))
    }

    private var modeSelection: Binding<Int> {
        Binding(
            get: {
                guard hasAccompaniment else { return 0 }
                return VocalMixHelper.modeIndex(for: vocalPercent, vocalSolo: vocalSolo)
            },
            set: { idx in
                guard hasAccompaniment else { return }
                if idx == 3 {
                    vocalSolo = true
                    app.player.vocalSolo(true)
                    Task { await app.remember() }
                    return
                }
                vocalSolo = false
                app.player.vocalSolo(false)
                if idx == 0 {
                    vocalPercent = 100
                } else if idx == 1 {
                    vocalPercent = VocalMixHelper.clampHalfMicPercent(preferredHalfMicPercent)
                } else {
                    vocalPercent = 0
                }
                applyMix(commit: true)
            }
        )
    }

    private var displayPercent: Int { hasAccompaniment ? vocalPercent : 100 }
    private var displaySolo: Bool { hasAccompaniment && vocalSolo }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(L("mix.title"))
                    .font(.system(size: 19, weight: .bold))
                    .foregroundStyle(palette.ink)
                Spacer()
                Button {
                    Haptics.tick()
                    app.player.toggle()
                } label: {
                    Image(systemName: app.player.active ? "pause.fill" : "play.fill")
                        .font(.system(size: 14, weight: .bold))
                }
                .buttonStyle(TonalIconButtonStyle(palette: palette, size: 36))
                .accessibilityLabel(L("cd.play_pause"))
            }

            if !hasAccompaniment {
                noAccompanimentBanner
            }

            SegmentedPillControl(
                items: [
                    .init(id: 0, title: L("mix.original")),
                    .init(id: 1, title: L("mix.half_mic"), disabled: !hasAccompaniment),
                    .init(id: 2, title: L("mix.pure"), disabled: !hasAccompaniment),
                    .init(id: 3, title: L("mix.vocal_solo"), disabled: !hasAccompaniment)
                ],
                selection: modeSelection,
                palette: palette,
                primaryIndicator: true
            )

            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text(L("mix.level"))
                        .font(.system(size: 13.5))
                        .foregroundStyle(palette.secondary)
                    Spacer()
                    Text(VocalMixHelper.readoutLabel(for: displayPercent, vocalSolo: displaySolo))
                        .font(.system(size: 15, weight: .bold))
                        .monospacedDigit()
                        .foregroundStyle(!displaySolo && displayPercent == 100 ? palette.ink : palette.primary)
                }

                MorandiSlider(
                    value: Binding(
                        get: { Double(displayPercent) },
                        set: { raw in
                            guard hasAccompaniment else { return }
                            let next = VocalMixHelper.clampVocalPercent(Int(raw.rounded()))
                            if next != vocalPercent && (next == 0 || next == 100 || next == VocalMixHelper.defaultHalfMicPercent) {
                                Haptics.tick()
                            }
                            if vocalSolo {
                                vocalSolo = false
                                app.player.vocalSolo(false)
                            }
                            vocalPercent = next
                            if next > 0 && next < 100 {
                                preferredHalfMicPercent = next
                            }
                            let now = Date()
                            if now.timeIntervalSince(lastDispatch) >= 0.035 {
                                lastDispatch = now
                                applyMix(commit: false)
                            }
                        }
                    ),
                    range: 0...100,
                    step: 1,
                    palette: palette,
                    onEditingChanged: { editing in
                        if !editing && hasAccompaniment {
                            applyMix(commit: true)
                        }
                    }
                )
                .disabled(!hasAccompaniment || vocalSolo)
                .opacity(!hasAccompaniment ? 0.42 : (vocalSolo ? 0.55 : 1))

                HStack {
                    Text(L("mix.end.pure"))
                    Spacer()
                    Text(L("mix.end.original"))
                }
                .font(.system(size: 11.5))
                .foregroundStyle(palette.muted)
                .padding(.horizontal, 2)

                HStack(spacing: 6) {
                    ForEach(VocalMixHelper.presets, id: \.self) { preset in
                        let active = hasAccompaniment && !displaySolo && preset == displayPercent
                        Button {
                            guard hasAccompaniment else { return }
                            Haptics.tick()
                            if vocalSolo {
                                vocalSolo = false
                                app.player.vocalSolo(false)
                            }
                            vocalPercent = preset
                            if preset > 0 && preset < 100 {
                                preferredHalfMicPercent = preset
                            }
                            applyMix(commit: true)
                        } label: {
                            Text("\(preset)%")
                                .font(.system(size: 12.5, weight: .bold))
                                .monospacedDigit()
                                .foregroundStyle(active ? palette.onPrimary : palette.secondary)
                                .frame(maxWidth: .infinity)
                                .frame(height: 36)
                                .background(active ? palette.primary : palette.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        }
                        .buttonStyle(SpringPressButtonStyle())
                    }
                }
                .disabled(!hasAccompaniment)
                .opacity(!hasAccompaniment ? 0.42 : (vocalSolo ? 0.55 : 1))
            }
            .padding(16)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 20, style: .continuous))

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .background(palette.bg)
        .onChange(of: hasAccompaniment) { _, ready in
            if ready {
                vocalPercent = VocalMixHelper.vocalPercent(fromMix: app.player.practice.mix)
                vocalSolo = app.player.practice.vocalSolo
            }
        }
        .presentationDetents([.height(hasAccompaniment ? 355 : 490)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
    }

    @ViewBuilder
    private var noAccompanimentBanner: some View {
        VStack(alignment: .leading, spacing: 8) {
            if isGenerating {
                Text(L("mix.banner.generating_title", generatingPercent))
                    .font(.system(size: 14.5, weight: .bold))
                    .foregroundStyle(palette.ink)
                Text(L("mix.banner.generating_desc"))
                    .font(.system(size: 12.5))
                    .foregroundStyle(palette.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                ProgressView(value: app.generationProgress)
                    .tint(palette.primary)
                    .background(palette.surface)
            } else if !modelReady {
                Text(L("mix.banner.no_model_title"))
                    .font(.system(size: 14.5, weight: .bold))
                    .foregroundStyle(palette.ink)
                Text(L("mix.banner.no_model_desc"))
                    .font(.system(size: 12.5))
                    .foregroundStyle(palette.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                HStack(spacing: 8) {
                    Button(L("action.go_download_model")) {
                        Haptics.tick()
                        dismiss()
                        Task { @MainActor in
                            try? await Task.sleep(for: .milliseconds(280))
                            app.openModelDownloadSettings()
                        }
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 36, horizontalPadding: 12, fontSize: 13, fullWidth: true))

                    if let song = currentSong {
                        Button(L("action.import_accomp")) {
                            Haptics.tick()
                            dismiss()
                            Task { @MainActor in
                                try? await Task.sleep(for: .milliseconds(320))
                                app.filePicker = .songAccompaniment(song)
                            }
                        }
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 36, horizontalPadding: 12, fontSize: 13, fullWidth: true))
                    }
                }
            } else {
                Text(L("mix.banner.no_accomp_title"))
                    .font(.system(size: 14.5, weight: .bold))
                    .foregroundStyle(palette.ink)
                Text(L("mix.banner.no_accomp_desc"))
                    .font(.system(size: 12.5))
                    .foregroundStyle(palette.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                if let song = currentSong {
                    HStack(spacing: 8) {
                        Button(L("action.generate_accomp")) {
                            Haptics.tick()
                            app.generate(song)
                        }
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 36, horizontalPadding: 12, fontSize: 13, fullWidth: true))

                        Button(L("action.import_accomp")) {
                            Haptics.tick()
                            dismiss()
                            Task { @MainActor in
                                try? await Task.sleep(for: .milliseconds(320))
                                app.filePicker = .songAccompaniment(song)
                            }
                        }
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 36, horizontalPadding: 12, fontSize: 13, fullWidth: true))
                    }
                }
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }

    private func applyMix(commit: Bool) {
        guard hasAccompaniment else { return }
        let mix = VocalMixHelper.mix(fromVocalPercent: vocalPercent)
        app.player.mix(mix)
        if commit {
            Task { await app.remember() }
        }
    }
}
