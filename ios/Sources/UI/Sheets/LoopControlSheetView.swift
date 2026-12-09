import KareokeCore
import SwiftUI

struct LoopControlSheetView: View {
    @Bindable var app: AppState
    let song: Song
    let palette: Palette
    let onLoopCurrentLyric: () -> Void
    let onPickLyricsRange: () -> Void
    @Environment(\.dismiss) private var dismiss

    private static let leadOptions: [Double] = [0.0, 0.5, 1.0, 2.0, 3.0]
    private static let gapOptions: [Double] = [0.0, 1.0, 2.0, 3.0, 5.0]
    private static let roundOptions: [Int] = [0, 3, 5, 10]

    @State private var loopA: UInt64?
    @State private var loopB: UInt64?
    @State private var leadSec: Double
    @State private var gapSec: Double
    @State private var rounds: Int
    @State private var validationWarning = false

    init(app: AppState, song: Song, palette: Palette,
         onLoopCurrentLyric: @escaping () -> Void,
         onPickLyricsRange: @escaping () -> Void) {
        self.app = app
        self.song = song
        self.palette = palette
        self.onLoopCurrentLyric = onLoopCurrentLyric
        self.onPickLyricsRange = onPickLyricsRange

        let p = app.player.practice
        let valid = p.b > p.a && p.b <= song.frames
        _loopA = State(initialValue: valid || p.a > 0 ? p.a : nil)
        _loopB = State(initialValue: valid || p.b > 0 ? p.b : nil)
        _leadSec = State(initialValue: min(3.0, max(0.0, p.lead)))
        _gapSec = State(initialValue: min(5.0, max(0.0, p.gap)))
        _rounds = State(initialValue: max(0, p.rounds))
    }

    private var rate: UInt32 { max(1, song.rate) }
    private var minSpanFrames: UInt64 { UInt64(rate) / 2 }
    private var hasValidBounds: Bool {
        guard let a = loopA, let b = loopB else { return false }
        return b > a && b <= song.frames && (b - a) >= minSpanFrames
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text(L("loop.title"))
                    .font(.system(size: 19, weight: .bold))
                    .foregroundStyle(palette.ink)

                // A and B anchor cards
                HStack(spacing: 12) {
                    anchorCard(isStart: true, frame: loopA)
                    anchorCard(isStart: false, frame: loopB)
                }

                Text(hintText)
                    .font(.system(size: 12.5))
                    .foregroundStyle(hintIsError ? palette.danger : palette.secondary)
                    .padding(.horizontal, 4)

                // Lyric shortcuts
                HStack(spacing: 8) {
                    Button(L("loop.current_lyric")) {
                        Haptics.tick()
                        dismiss()
                        onLoopCurrentLyric()
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 42, fontSize: 13.5))
                    .frame(maxWidth: .infinity)

                    Button(L("loop.pick_lyrics")) {
                        Haptics.tick()
                        dismiss()
                        onPickLyricsRange()
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 42, fontSize: 13.5))
                    .frame(maxWidth: .infinity)
                }

                // Preparation parameters card (L, G, N)
                VStack(alignment: .leading, spacing: 8) {
                    Text(L("loop.lead"))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                    HStack(spacing: 6) {
                        ForEach(Self.leadOptions, id: \.self) { val in
                            let label = val == val.rounded() ? "\(Int(val))s" : String(format: "%.1fs", val)
                            smallChip(label, selected: abs(val - leadSec) < 0.05) {
                                Haptics.tick()
                                leadSec = val
                                syncPrep()
                            }
                        }
                    }

                    Text(L("loop.gap"))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                        .padding(.top, 4)
                    HStack(spacing: 6) {
                        ForEach(Self.gapOptions, id: \.self) { val in
                            smallChip("\(Int(val))s", selected: abs(val - gapSec) < 0.05) {
                                Haptics.tick()
                                gapSec = val
                                syncPrep()
                            }
                        }
                    }

                    HStack {
                        Text(L("loop.rounds"))
                            .font(.system(size: 12.5))
                            .foregroundStyle(palette.secondary)
                        Spacer()
                        Text(rounds == 0 ? L("loop.rounds.infinite") : L("loop.round.chip", rounds))
                            .font(.system(size: 13, weight: .bold))
                            .monospacedDigit()
                            .foregroundStyle(palette.primary)
                    }
                    .padding(.top, 4)

                    HStack(spacing: 6) {
                        ForEach(Self.roundOptions, id: \.self) { val in
                            smallChip(val == 0 ? "∞" : L("loop.round.chip", val), selected: rounds == val) {
                                Haptics.tick()
                                rounds = val
                                syncPrep()
                            }
                        }

                        Button {
                            Haptics.tick()
                            rounds = max(0, rounds - 1)
                            syncPrep()
                        } label: {
                            Text("−")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(palette.ink)
                                .frame(width: 38, height: 34)
                                .background(palette.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        }
                        .buttonStyle(SpringPressButtonStyle())

                        Button {
                            Haptics.tick()
                            rounds = min(99, rounds + 1)
                            syncPrep()
                        } label: {
                            Text("+")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(palette.ink)
                                .frame(width: 38, height: 34)
                                .background(palette.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        }
                        .buttonStyle(SpringPressButtonStyle())
                    }
                }
                .padding(14)
                .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 20, style: .continuous))

                // Primary CTA
                if app.player.practice.enabled {
                    Button(L("loop.action.exit")) {
                        Haptics.confirm()
                        app.player.disableLoop()
                        Task { await app.remember() }
                        dismiss()
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .danger, height: 48, fontSize: 15))
                    .frame(maxWidth: .infinity)
                    .padding(.top, 2)
                } else {
                    Button(L("loop.action.start")) {
                        Haptics.confirm()
                        guard let a = loopA, let b = loopB, hasValidBounds else {
                            validationWarning = true
                            return
                        }
                        app.player.configureLoop(lead: leadSec, gap: gapSec, rounds: rounds)
                        app.player.setRange(a: a, b: b)
                        Task { await app.remember() }
                        dismiss()
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 48, fontSize: 15))
                    .frame(maxWidth: .infinity)
                    .padding(.top, 2)
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 20)
            .padding(.bottom, 20)
        }
        .scrollIndicators(.hidden)
        .background(palette.bg)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
    }

    private func anchorCard(isStart: Bool, frame: UInt64?) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(isStart ? L("loop.start") : L("loop.end"))
                .font(.system(size: 12, weight: .bold))
                .foregroundStyle(palette.primary)

            Text(frame.map { exactTime($0, rate: rate) } ?? L("loop.not_set"))
                .font(.system(size: 18, weight: .bold))
                .monospacedDigit()
                .foregroundStyle(palette.ink)
                .padding(.bottom, 2)

            Button {
                Haptics.tick()
                let now = app.player.practice.position
                if isStart { loopA = now } else { loopB = now }
                validationWarning = false
                applyMarkerChange()
            } label: {
                Text(L("loop.set_here"))
                    .font(.system(size: 12.5, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .frame(maxWidth: .infinity)
                    .frame(height: 34)
                    .background(palette.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            }
            .buttonStyle(SpringPressButtonStyle())

            HStack(spacing: 6) {
                RepeatNudgeButton(
                    label: "−0.05s",
                    palette: palette,
                    accessibilityText: L("loop.nudge.early", isStart ? L("loop.start") : L("loop.end"))
                ) {
                    nudgeMarker(isStart: isStart, direction: -1)
                }
                RepeatNudgeButton(
                    label: "+0.05s",
                    palette: palette,
                    accessibilityText: L("loop.nudge.late", isStart ? L("loop.start") : L("loop.end"))
                ) {
                    nudgeMarker(isStart: isStart, direction: 1)
                }
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }

    private func nudgeMarker(isStart: Bool, direction: Int) {
        let step = max(UInt64(1), UInt64((0.05 * Double(rate)).rounded()))
        validationWarning = false
        if isStart {
            let base = loopA ?? app.player.practice.position
            let maxA = loopB.map { $0 > minSpanFrames ? $0 - minSpanFrames : 0 } ?? song.frames
            let next: UInt64
            if direction < 0 {
                next = base > step ? base - step : 0
            } else {
                next = min(maxA, base + step)
            }
            loopA = next
        } else {
            let base = loopB ?? app.player.practice.position
            let minB = loopA.map { min(song.frames, $0 + minSpanFrames) } ?? 0
            let next: UInt64
            if direction < 0 {
                next = base > minB + step ? base - step : minB
            } else {
                next = min(song.frames, base + step)
            }
            loopB = next
        }
        applyMarkerChange()
    }

    private func applyMarkerChange() {
        let aVal = loopA ?? 0
        let bVal = loopB ?? 0
        if app.player.practice.enabled && hasValidBounds {
            app.player.configureLoop(lead: leadSec, gap: gapSec, rounds: rounds)
            app.player.setRange(a: aVal, b: bVal)
        } else {
            app.player.updateMarkers(a: aVal, b: bVal)
        }
        Task { await app.remember() }
    }

    private func syncPrep() {
        app.player.configureLoop(lead: leadSec, gap: gapSec, rounds: rounds)
        if app.player.practice.enabled, let a = loopA, let b = loopB, hasValidBounds {
            app.player.setRange(a: a, b: b)
        }
        Task { await app.remember() }
    }

    private func smallChip(_ label: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label)
                .font(.system(size: 12.5, weight: .bold))
                .foregroundStyle(selected ? palette.onPrimary : palette.ink)
                .frame(maxWidth: .infinity)
                .frame(height: 34)
                .background(selected ? palette.primary : palette.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
        .buttonStyle(SpringPressButtonStyle())
    }

    private var hintIsError: Bool {
        if validationWarning && !hasValidBounds { return true }
        if loopA != nil && loopB != nil && !hasValidBounds { return true }
        return false
    }

    private var hintText: String {
        if validationWarning && !hasValidBounds { return L("loop.hint.invalid_apply") }
        if loopA == nil && loopB == nil { return L("loop.hint.empty") }
        if loopA != nil && loopB == nil { return L("loop.hint.need_b") }
        if !hasValidBounds { return L("loop.hint.invalid") }
        let span = Double((loopB ?? 0) - (loopA ?? 0)) / Double(rate)
        return L("loop.hint.span", span)
    }
}
