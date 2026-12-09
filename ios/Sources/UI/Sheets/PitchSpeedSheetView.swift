import KareokeCore
import SwiftUI

struct PitchSpeedSheetView: View {
    @Bindable var app: AppState
    let palette: Palette

    private static let speedPresets: [Double] = [0.66, 0.73, 0.82, 0.90, 1.00]
    @State private var semitones: Int
    @State private var speed: Double
    @State private var lastDispatch = Date.distantPast

    init(app: AppState, palette: Palette) {
        self.app = app
        self.palette = palette
        _semitones = State(initialValue: Int(app.player.practice.pitch.rounded()))
        _speed = State(initialValue: (app.player.practice.speed * 100.0).rounded() / 100.0)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Text(L("tuning.title"))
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

                Button(L("common.reset")) {
                    Haptics.confirm()
                    semitones = 0
                    speed = 1.0
                    app.player.pitch(0)
                    app.player.speed(1.0)
                    Task { await app.remember() }
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 34, horizontalPadding: 12, fontSize: 13))
            }
            .padding(.bottom, 4)

            // Pitch Card
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text(L("tuning.pitch"))
                        .font(.system(size: 13.5))
                        .foregroundStyle(palette.secondary)
                    Spacer()
                    Text(pitchFullText(Double(semitones)))
                        .font(.system(size: 17, weight: .bold))
                        .monospacedDigit()
                        .foregroundStyle(semitones == 0 ? palette.ink : palette.primary)
                }

                HStack(spacing: 8) {
                    stepButton(L("tuning.minus_one"), disabled: semitones <= -6) {
                        let next = max(-6, semitones - 1)
                        guard next != semitones else { return }
                        semitones = next
                        next == 0 ? Haptics.confirm() : Haptics.tick()
                        app.player.pitch(Double(semitones))
                        Task { await app.remember() }
                    }
                    stepButton(L("pitch.original"), weight: 0.9) {
                        Haptics.confirm()
                        semitones = 0
                        app.player.pitch(0)
                        Task { await app.remember() }
                    }
                    stepButton(L("tuning.plus_one"), disabled: semitones >= 6) {
                        let next = min(6, semitones + 1)
                        guard next != semitones else { return }
                        semitones = next
                        next == 0 ? Haptics.confirm() : Haptics.tick()
                        app.player.pitch(Double(semitones))
                        Task { await app.remember() }
                    }
                }
            }
            .padding(16)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 20, style: .continuous))

            // Speed Card
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text(L("tuning.speed"))
                        .font(.system(size: 13.5))
                        .foregroundStyle(palette.secondary)
                    Spacer()
                    Text(String(format: "%.2f×", speed))
                        .font(.system(size: 17, weight: .bold))
                        .monospacedDigit()
                        .foregroundStyle(abs(speed - 1.0) < 0.005 ? palette.ink : palette.primary)
                }

                MorandiSlider(
                    value: Binding(
                        get: { speed },
                        set: { val in
                            let rounded = (val * 100.0).rounded() / 100.0
                            speed = rounded
                            let now = Date()
                            if now.timeIntervalSince(lastDispatch) >= 0.075 {
                                lastDispatch = now
                                app.player.speed(rounded)
                            }
                        }
                    ),
                    range: 0.50...1.25,
                    step: 0.01,
                    palette: palette,
                    onEditingChanged: { editing in
                        if !editing {
                            app.player.speed(speed)
                            Task { await app.remember() }
                        }
                    }
                )

                HStack(spacing: 6) {
                    ForEach(Self.speedPresets, id: \.self) { preset in
                        let active = abs(preset - speed) < 0.005
                        Button {
                            Haptics.tick()
                            speed = preset
                            app.player.speed(preset)
                            Task { await app.remember() }
                        } label: {
                            Text(String(format: "%.2f×", preset))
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
            }
            .padding(16)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 20, style: .continuous))

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .background(palette.bg)
        .presentationDetents([.height(380)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
    }

    private func stepButton(_ label: String, weight: CGFloat = 1.0, disabled: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label)
                .font(.system(size: 14, weight: .bold))
                .foregroundStyle(palette.ink)
                .frame(maxWidth: .infinity)
                .frame(height: 44)
                .background(palette.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(SpringPressButtonStyle())
        .disabled(disabled)
        .opacity(disabled ? 0.42 : 1)
    }
}
