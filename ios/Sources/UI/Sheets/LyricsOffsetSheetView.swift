import KareokeCore
import SwiftUI

struct LyricsOffsetSheetView: View {
    @Bindable var app: AppState
    let song: Song
    let palette: Palette

    @State private var offsetMs: Int64

    init(app: AppState, song: Song, palette: Palette) {
        self.app = app
        self.song = song
        self.palette = palette
        _offsetMs = State(initialValue: song.lyrics?.offset ?? 0)
    }

    private var offsetValueText: String {
        let sec = Double(offsetMs) / 1000.0
        let sign = offsetMs > 0 ? "+" : ""
        return L("offset.val.fmt", sign, sec)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(L("offset.title"))
                    .font(.system(size: 19, weight: .bold))
                    .foregroundStyle(palette.ink)
                Spacer()
                Text(offsetValueText)
                    .font(.system(size: 17, weight: .bold))
                    .monospacedDigit()
                    .foregroundStyle(palette.primary)
            }

            HStack(spacing: 6) {
                deltaButton("−0.5s", delta: -500)
                deltaButton("−0.1s", delta: -100)
                zeroButton()
                deltaButton("+0.1s", delta: 100)
                deltaButton("+0.5s", delta: 500)
            }

            Text(L("offset.tip"))
                .font(.system(size: 12.5))
                .foregroundStyle(palette.muted)

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .background(palette.bg)
        .presentationDetents([.height(225)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
    }

    private func deltaButton(_ label: String, delta: Int64) -> some View {
        Button {
            Haptics.tick()
            let next = min(30_000, max(-30_000, offsetMs + delta))
            let actual = next - offsetMs
            guard actual != 0 else { return }
            offsetMs = next
            app.offset(song, by: actual)
        } label: {
            Text(label)
                .font(.system(size: 13.5, weight: .bold))
                .foregroundStyle(palette.ink)
                .frame(maxWidth: .infinity)
                .frame(height: 44)
                .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(SpringPressButtonStyle())
    }

    private func zeroButton() -> some View {
        Button {
            Haptics.confirm()
            let actual = -offsetMs
            guard actual != 0 else { return }
            offsetMs = 0
            app.offset(song, by: actual)
        } label: {
            Text(L("offset.zero"))
                .font(.system(size: 13.5, weight: .bold))
                .foregroundStyle(palette.primary)
                .frame(maxWidth: .infinity)
                .frame(height: 44)
                .background(palette.tint, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(SpringPressButtonStyle())
    }
}
