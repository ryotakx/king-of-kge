import KareokeCore
import SwiftUI

struct TrackActionSheetView: View {
    @Bindable var app: AppState
    let song: Song
    let palette: Palette
    @Environment(\.dismiss) private var dismiss
    @State private var showOffsetSheet = false

    private var currentSong: Song {
        app.songs.first { $0.id == song.id } ?? song
    }

    private var sheetHeight: CGFloat {
        let extraCards = (currentSong.lyrics != nil ? 2 : 0)
            + (currentSong.accompaniment == nil ? 1 : 0)
            + (app.manualFetchKind(for: currentSong) != .none ? 1 : 0)
        return CGFloat(360 + extraCards * 62)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(currentSong.title)
                        .font(.system(size: 18, weight: .bold))
                        .foregroundStyle(palette.ink)
                        .lineLimit(1)
                    if !currentSong.artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text(currentSong.artist)
                            .font(.system(size: 13))
                            .foregroundStyle(palette.secondary)
                            .lineLimit(1)
                    }
                }
                .padding(.bottom, 6)

                MorandiOptionCard(
                    icon: "text.quote",
                    title: L("song.action.import_lyrics"),
                    palette: palette
                ) {
                    app.dismissSheetThen { app.filePicker = .songLyrics(currentSong) }
                }

                let fetchKind = app.manualFetchKind(for: currentSong)
                if fetchKind != .none {
                    MorandiOptionCard(
                        icon: "magnifyingglass",
                        title: L(fetchKind == .lyrics ? "song.action.fetch_lyrics" : "song.action.fetch_romaji"),
                        palette: palette
                    ) {
                        app.manualFetchLyricsOrRomaji(currentSong)
                        dismiss()
                    }
                }

                if currentSong.lyrics != nil {
                    MorandiOptionCard(
                        icon: "clock.arrow.2.circlepath",
                        title: L("song.action.lyrics_offset"),
                        palette: palette
                    ) {
                        showOffsetSheet = true
                    }

                    MorandiOptionCard(
                        icon: "text.badge.minus",
                        title: L("song.action.delete_lyrics"),
                        palette: palette,
                        destructive: true
                    ) {
                        app.dismissSheetThen { app.activeSheet = .deleteLyricsConfirm(currentSong) }
                    }
                }

                MorandiOptionCard(
                    icon: "music.quarternote.3",
                    title: L("song.action.import_accompaniment"),
                    palette: palette
                ) {
                    app.dismissSheetThen { app.filePicker = .songAccompaniment(currentSong) }
                }

                if currentSong.accompaniment == nil {
                    let failed = app.generationFailures[currentSong.id] != nil
                    MorandiOptionCard(
                        icon: "waveform",
                        title: L(failed ? "song.action.retry_accompaniment" : "song.action.generate_accompaniment"),
                        palette: palette,
                        disabled: app.generating == currentSong.id
                    ) {
                        app.generate(currentSong)
                        dismiss()
                    }
                }

                MorandiOptionCard(
                    icon: "pencil",
                    title: L("song.action.rename"),
                    palette: palette
                ) {
                    app.dismissSheetThen { app.activeSheet = .rename(currentSong) }
                }

                MorandiOptionCard(
                    icon: "trash",
                    title: L("song.action.delete"),
                    palette: palette,
                    destructive: true
                ) {
                    app.dismissSheetThen { app.activeSheet = .deleteConfirm(currentSong) }
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 20)
            .padding(.bottom, 16)
        }
        .scrollIndicators(.hidden)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(palette.bg)
        .presentationDetents([.height(min(sheetHeight, 620)), .large])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
        .sheet(isPresented: $showOffsetSheet) {
            LyricsOffsetSheetView(app: app, song: currentSong, palette: palette)
        }
    }
}

struct RenameSongSheetView: View {
    @Bindable var app: AppState
    let song: Song
    let palette: Palette
    @Environment(\.dismiss) private var dismiss

    @State private var title: String
    @State private var artist: String

    init(app: AppState, song: Song, palette: Palette) {
        self.app = app
        self.song = song
        self.palette = palette
        _title = State(initialValue: song.title)
        _artist = State(initialValue: song.artist)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(L("rename.title"))
                .font(.system(size: 19, weight: .bold))
                .foregroundStyle(palette.ink)

            VStack(spacing: 10) {
                TextField(L("rename.field.title"), text: $title)
                    .font(.system(size: 15))
                    .foregroundStyle(palette.ink)
                    .padding(.horizontal, 14)
                    .frame(height: 46)
                    .background(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .fill(palette.surfaceVariant)
                            .overlay {
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .strokeBorder(palette.outline, lineWidth: 1)
                            }
                    )

                TextField(L("rename.field.artist"), text: $artist)
                    .font(.system(size: 15))
                    .foregroundStyle(palette.ink)
                    .padding(.horizontal, 14)
                    .frame(height: 46)
                    .background(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .fill(palette.surfaceVariant)
                            .overlay {
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .strokeBorder(palette.outline, lineWidth: 1)
                            }
                    )
            }

            HStack(spacing: 10) {
                Button(L("common.cancel")) {
                    dismiss()
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 46))
                .frame(maxWidth: .infinity)

                Button(L("common.save")) {
                    Haptics.confirm()
                    app.rename(song, title: title, artist: artist)
                    dismiss()
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 46))
                .frame(maxWidth: .infinity)
                .disabled(title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .background(palette.bg)
        .presentationDetents([.height(270)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
    }
}

struct DeleteConfirmSheetView: View {
    @Bindable var app: AppState
    let song: Song
    let palette: Palette
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                ZStack {
                    Circle().fill(palette.dangerTint).frame(width: 40, height: 40)
                    Image(systemName: "trash")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(palette.danger)
                }
                Text(L("delete.title"))
                    .font(.system(size: 19, weight: .bold))
                    .foregroundStyle(palette.ink)
            }

            MorandiCard(palette: palette, padding: 14) {
                Text(L("delete.message", song.title))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            HStack(spacing: 10) {
                Button(L("common.cancel")) {
                    dismiss()
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 46))
                .frame(maxWidth: .infinity)

                Button(L("common.delete")) {
                    Haptics.confirm()
                    app.remove(song)
                    dismiss()
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .danger, height: 46))
                .frame(maxWidth: .infinity)
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .background(palette.bg)
        .presentationDetents([.height(275)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
    }
}

struct DeleteLyricsConfirmSheetView: View {
    @Bindable var app: AppState
    let song: Song
    let palette: Palette
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                ZStack {
                    Circle().fill(palette.dangerTint).frame(width: 40, height: 40)
                    Image(systemName: "text.badge.minus")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(palette.danger)
                }
                Text(L("delete_lyrics.title"))
                    .font(.system(size: 19, weight: .bold))
                    .foregroundStyle(palette.ink)
            }

            MorandiCard(palette: palette, padding: 14) {
                Text(L("delete_lyrics.message", song.title))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            HStack(spacing: 10) {
                Button(L("common.cancel")) {
                    dismiss()
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 46))
                .frame(maxWidth: .infinity)

                Button(L("common.delete")) {
                    Haptics.confirm()
                    app.deleteLyrics(song)
                    dismiss()
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .danger, height: 46))
                .frame(maxWidth: .infinity)
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .background(palette.bg)
        .presentationDetents([.height(275)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
    }
}
