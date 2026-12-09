import KareokeCore
import SwiftUI

struct VocalMixSheetView: View {
    @Bindable var app: AppState
    let palette: Palette
    @Binding var preferredHalfMicPercent: Int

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

    private var modeSelection: Binding<Int> {
        Binding(
            get: { VocalMixHelper.modeIndex(for: vocalPercent, vocalSolo: vocalSolo) },
            set: { idx in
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

            SegmentedPillControl(
                items: [
                    .init(id: 0, title: L("mix.original")),
                    .init(id: 1, title: L("mix.half_mic")),
                    .init(id: 2, title: L("mix.pure")),
                    .init(id: 3, title: L("mix.vocal_solo"))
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
                    Text(VocalMixHelper.readoutLabel(for: vocalPercent, vocalSolo: vocalSolo))
                        .font(.system(size: 15, weight: .bold))
                        .monospacedDigit()
                        .foregroundStyle(!vocalSolo && vocalPercent == 100 ? palette.ink : palette.primary)
                }

                MorandiSlider(
                    value: Binding(
                        get: { Double(vocalPercent) },
                        set: { raw in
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
                        if !editing {
                            applyMix(commit: true)
                        }
                    }
                )
                .opacity(vocalSolo ? 0.55 : 1)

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
                        let active = !vocalSolo && preset == vocalPercent
                        Button {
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
                .opacity(vocalSolo ? 0.55 : 1)
            }
            .padding(16)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 20, style: .continuous))

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .background(palette.bg)
        .presentationDetents([.height(355)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
    }

    private func applyMix(commit: Bool) {
        let mix = VocalMixHelper.mix(fromVocalPercent: vocalPercent)
        app.player.mix(mix)
        if commit {
            Task { await app.remember() }
        }
    }
}
