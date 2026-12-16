import KareokeCore
import SwiftUI

struct PracticeScreenView: View {
    @Bindable var app: AppState
    let song: Song
    let palette: Palette
    let onCollapse: () -> Void

    private enum StudioSheet: Identifiable {
        case pitchSpeed
        case vocalMix
        case loopControl
        case lyricsOffset

        var id: String {
            switch self {
            case .pitchSpeed: return "pitchSpeed"
            case .vocalMix: return "vocalMix"
            case .loopControl: return "loopControl"
            case .lyricsOffset: return "lyricsOffset"
            }
        }
    }

    @State private var studioSheet: StudioSheet?
    @State private var scrubFrame: UInt64?
    @State private var lines: [Lyrics.Line] = []
    @State private var romajiAssets = Lyrics.RomajiAssets(lines: [:], aligned: [:])
    @State private var selectionMode = false
    @State private var selectionAnchor: Int?
    @State private var selectionEnd: Int?
    @State private var userScrollingLyrics = false
    @State private var manualScrollResumeTask: Task<Void, Never>?
    @State private var dragOffsetY: CGFloat = 0

    @AppStorage("show-romaji") private var showRomaji = true
    @AppStorage("half-mic-percent") private var preferredHalfMicPercent = VocalMixHelper.defaultHalfMicPercent
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var player: Playback { app.player }
    private var practice: Practice { player.practice }
    private var currentSong: Song { app.songs.first { $0.id == song.id } ?? song }
    private var hasTimedLyrics: Bool { lines.contains { $0.time != nil } }

    private var displayPositionFrames: UInt64 {
        scrubFrame ?? practice.position
    }

    private var currentSeconds: Double {
        Double(displayPositionFrames) / Double(max(1, currentSong.rate))
    }

    private var activeLyricIndex: Int? {
        let nowMs = Int64(currentSeconds * 1000.0)
        return lines.lastIndex { $0.time.map { $0 <= nowMs } ?? false }
    }

    private var selectionRange: ClosedRange<Int>? {
        guard selectionMode, let anchor = selectionAnchor else { return nil }
        let end = selectionEnd ?? anchor
        return min(anchor, end)...max(anchor, end)
    }

    var body: some View {
        VStack(spacing: 0) {
            headerBar
            if selectionMode {
                selectionBanner
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
            lyricsStage
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            cockpit
        }
        .background(palette.bg.ignoresSafeArea())
        .offset(y: dragOffsetY)
        .onChange(of: currentSong.lyrics, initial: true) { _, updated in
            lines = updated?.lines() ?? []
            exitSelectionMode()
        }
        .task(id: "\(song.id)-\(app.romajiRevision)") {
            romajiAssets = app.romajiAssets(for: song)
        }
        .onDisappear {
            manualScrollResumeTask?.cancel()
        }
        .sheet(item: $studioSheet) { sheet in
            switch sheet {
            case .pitchSpeed:
                PitchSpeedSheetView(app: app, palette: palette)
            case .vocalMix:
                VocalMixSheetView(
                    app: app,
                    palette: palette,
                    preferredHalfMicPercent: $preferredHalfMicPercent
                )
            case .loopControl:
                LoopControlSheetView(
                    app: app,
                    song: currentSong,
                    palette: palette,
                    onLoopCurrentLyric: { loopCurrentLyric() },
                    onPickLyricsRange: { enterSelectionMode(at: activeLyricIndex) }
                )
            case .lyricsOffset:
                LyricsOffsetSheetView(app: app, song: currentSong, palette: palette)
            }
        }
    }

    // MARK: - Header (supports pull-down to collapse)

    private var headerBar: some View {
        HStack(spacing: 8) {
            Button {
                Haptics.tick()
                onCollapse()
            } label: {
                Image(systemName: "chevron.down")
                    .font(.system(size: 16, weight: .bold))
            }
            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 44))
            .accessibilityLabel(L("cd.back_to_library"))

            VStack(spacing: 2) {
                Text(currentSong.title)
                    .font(.system(size: 17, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .lineLimit(1)
                if !currentSong.artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    Text(currentSong.artist)
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                        .lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 6)

            let endHighlighted = app.player.endMode != .stop
            Button {
                Haptics.tick()
                app.cyclePlaybackEndMode()
            } label: {
                Image(systemName: app.player.endMode.symbolName)
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(endHighlighted ? palette.primary : palette.secondary)
                    .frame(width: 34, height: 34)
                    .background(endHighlighted ? palette.tint : palette.surfaceVariant, in: Circle())
            }
            .buttonStyle(SpringPressButtonStyle())
            .accessibilityLabel(L("cd.playback_end_mode", app.player.endMode.title))

            if !romajiAssets.isEmpty {
                Button {
                    Haptics.tick()
                    withAnimation(reduceMotion ? nil : .easeOut(duration: 0.16)) {
                        showRomaji.toggle()
                    }
                } label: {
                    Text("あ")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundStyle(showRomaji ? palette.primary : palette.secondary)
                        .padding(.horizontal, 11)
                        .frame(height: 34)
                        .background(showRomaji ? palette.tint : palette.surfaceVariant, in: Capsule())
                }
                .buttonStyle(SpringPressButtonStyle())
                .accessibilityLabel(L("cd.toggle_romaji"))
            }

            Button {
                Haptics.tick()
                app.activeSheet = .trackActions(currentSong)
            } label: {
                Image(systemName: "ellipsis")
                    .font(.system(size: 16, weight: .semibold))
            }
            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 44))
            .accessibilityLabel(L("cd.more_song_options"))
        }
        .padding(.horizontal, 14)
        .padding(.top, 10)
        .padding(.bottom, 6)
        .contentShape(Rectangle())
        .gesture(
            DragGesture(minimumDistance: 12)
                .onChanged { value in
                    if value.translation.height > 0 {
                        dragOffsetY = value.translation.height * 0.65
                    }
                }
                .onEnded { value in
                    if value.translation.height > 96 {
                        dragOffsetY = 0
                        onCollapse()
                    } else {
                        withAnimation(reduceMotion ? nil : .spring(response: 0.25, dampingFraction: 0.8)) {
                            dragOffsetY = 0
                        }
                    }
                }
        )
    }

    // MARK: - Inline Multi-line Selection Banner

    private var selectionBanner: some View {
        HStack(spacing: 8) {
            Text(selectionBannerText)
                .font(.system(size: 13, weight: .bold))
                .foregroundStyle(palette.ink)
                .lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)

            Button {
                Haptics.confirm()
                applyInlineSelection()
            } label: {
                Text(L("practice.selection.apply"))
                    .font(.system(size: 13, weight: .bold))
                    .foregroundStyle(palette.onPrimary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(palette.primary, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
            .buttonStyle(SpringPressButtonStyle())
            .disabled(selectionRange == nil)
            .opacity(selectionRange == nil ? 0.45 : 1)

            Button {
                Haptics.tick()
                exitSelectionMode()
            } label: {
                Text(L("common.cancel"))
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(palette.secondary)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 6)
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(palette.tint, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .padding(.horizontal, 18)
        .padding(.vertical, 4)
    }

    private var selectionBannerText: String {
        guard let range = selectionRange else {
            return L("practice.selection.single", 1)
        }
        if range.lowerBound == range.upperBound {
            return L("practice.selection.single", range.lowerBound + 1)
        }
        let startMs = lines[range.lowerBound].time ?? 0
        let endMs = lineEndTimeMs(for: range.upperBound)
        let startText = playbackTime(Double(startMs) / 1000.0)
        let endText = playbackTime(Double(endMs) / 1000.0)
        return L("practice.selection.range", range.count, startText, endText)
    }

    // MARK: - Feathered Lyrics Stage

    private var lyricsStage: some View {
        ZStack(alignment: .bottom) {
            if lines.isEmpty {
                noLyricsView
            } else {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 6) {
                            ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                                let isActive = index == activeLyricIndex
                                let isSelected = selectionRange?.contains(index) ?? false
                                let inActiveLoop = isLineInActiveLoop(line)
                                lyricRow(
                                    index: index,
                                    line: line,
                                    isActive: isActive,
                                    isSelected: isSelected,
                                    inActiveLoop: inActiveLoop
                                )
                                .id(index)
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.top, 48)
                        .padding(.bottom, 56)
                    }
                    .scrollIndicators(.hidden)
                    .simultaneousGesture(
                        DragGesture(minimumDistance: 8)
                            .onChanged { _ in
                                pauseAutoFollowTemporarily()
                            }
                    )
                    .onChange(of: activeLyricIndex) { _, target in
                        guard hasTimedLyrics, !userScrollingLyrics, let target else { return }
                        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.28)) {
                            proxy.scrollTo(target, anchor: .center)
                        }
                    }
                    .overlay(alignment: .bottomTrailing) {
                        if userScrollingLyrics, hasTimedLyrics, let target = activeLyricIndex {
                            Button {
                                Haptics.tick()
                                manualScrollResumeTask?.cancel()
                                userScrollingLyrics = false
                                withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.28)) {
                                    proxy.scrollTo(target, anchor: .center)
                                }
                            } label: {
                                Text(L("practice.back_to_current"))
                                    .font(.system(size: 12.5, weight: .bold))
                                    .foregroundStyle(palette.primary)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 7)
                                    .background(
                                        Capsule()
                                            .fill(palette.surfaceElevated)
                                            .overlay {
                                                Capsule().strokeBorder(palette.outline, lineWidth: 1)
                                            }
                                    )
                            }
                            .buttonStyle(SpringPressButtonStyle())
                            .padding(.trailing, 18)
                            .padding(.bottom, 14)
                        }
                    }
                }
                .mask(
                    VStack(spacing: 0) {
                        LinearGradient(colors: [.clear, .black], startPoint: .top, endPoint: .bottom)
                            .frame(height: 36)
                        Color.black
                        LinearGradient(colors: [.black, .clear], startPoint: .top, endPoint: .bottom)
                            .frame(height: 36)
                    }
                )
            }

            if let notice = app.toastMessage ?? player.statusNotice {
                Text(notice)
                    .font(.system(size: 12.5, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 7)
                    .background(
                        Capsule()
                            .fill(palette.surfaceElevated)
                            .overlay { Capsule().strokeBorder(palette.outline, lineWidth: 1) }
                    )
                    .shadow(color: Color.black.opacity(0.08), radius: 6, y: 2)
                    .padding(.bottom, 10)
                    .transition(.opacity.combined(with: .scale(scale: 0.94)))
                    .onAppear {
                        if player.statusNotice != nil {
                            Task { @MainActor in
                                try? await Task.sleep(for: .seconds(2.2))
                                player.statusNotice = nil
                            }
                        }
                    }
            }
        }
    }

    private func isLineInActiveLoop(_ line: Lyrics.Line) -> Bool {
        guard practice.enabled, practice.b > practice.a, let timeMs = line.time else { return false }
        let rate = Double(max(1, currentSong.rate))
        let startMs = Int64((Double(practice.a) / rate) * 1000.0)
        let endMs = Int64((Double(practice.b) / rate) * 1000.0)
        return timeMs >= startMs - 150 && timeMs < endMs - 80
    }

    private func lyricRow(index: Int, line: Lyrics.Line, isActive: Bool, isSelected: Bool, inActiveLoop: Bool) -> some View {
        let tokens = showRomaji ? romajiAssets.tokens(for: line.text) : nil
        let lineReading = (showRomaji && tokens == nil) ? romajiAssets.lineReading(for: line.text) : nil

        return VStack(alignment: .center, spacing: 4) {
            if let tokens {
                WrappingFlowLayout(horizontalSpacing: 4, verticalSpacing: 6) {
                    ForEach(Array(tokens.enumerated()), id: \.offset) { _, token in
                        VStack(spacing: 1) {
                            Text(token.surface)
                                .font(.system(size: 19, weight: isActive ? .bold : .medium))
                                .foregroundStyle(isActive ? palette.primary : palette.ink.opacity(isSelected ? 0.95 : 0.62))
                            if !token.reading.isEmpty {
                                Text(token.reading)
                                    .font(.system(size: 11, weight: .medium))
                                    .foregroundStyle(isActive ? palette.primary.opacity(0.85) : palette.secondary.opacity(0.75))
                            }
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .center)
            } else {
                Text(line.text)
                    .font(.system(size: 19, weight: isActive ? .bold : .medium))
                    .foregroundStyle(isActive ? palette.primary : palette.ink.opacity(isSelected ? 0.95 : 0.62))
                    .multilineTextAlignment(.center)
                if let lineReading {
                    Text(lineReading)
                        .font(.system(size: 11.5, weight: .medium))
                        .foregroundStyle(isActive ? palette.primary.opacity(0.85) : palette.secondary.opacity(0.75))
                        .multilineTextAlignment(.center)
                }
            }
        }
        .scaleEffect(isActive && !reduceMotion ? 1.03 : 1.0)
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .frame(maxWidth: .infinity)
        .background(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(isSelected ? palette.tint : (inActiveLoop ? palette.tint.opacity(0.45) : Color.clear))
        )
        .overlay(alignment: .leading) {
            if inActiveLoop && !isSelected {
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(palette.primary)
                    .frame(width: 3)
                    .padding(.vertical, 6)
                    .padding(.leading, 4)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture {
            Haptics.tick()
            if selectionMode {
                updateSelectionRange(index)
            } else if let ms = line.time {
                let frame = UInt64(max(0.0, (Double(ms) / 1000.0) * Double(currentSong.rate)))
                player.seek(frame)
            }
        }
        .onLongPressGesture(minimumDuration: 0.4) {
            Haptics.confirm()
            enterSelectionMode(at: index)
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: isActive)
    }

    private var noLyricsView: some View {
        VStack(spacing: 0) {
            Spacer()
            Image(systemName: "quote.bubble")
                .font(.system(size: 36, weight: .medium))
                .foregroundStyle(palette.primary)
            Text(L("practice.no_lyrics.title"))
                .font(.system(size: 17, weight: .bold))
                .foregroundStyle(palette.ink)
                .padding(.top, 12)
            Text(L("practice.no_lyrics.desc"))
                .font(.system(size: 13.5))
                .foregroundStyle(palette.secondary)
                .multilineTextAlignment(.center)
                .padding(.top, 6)
            Button(L("practice.import_lyrics")) {
                Haptics.tick()
                app.filePicker = .songLyrics(currentSong)
            }
            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 44, horizontalPadding: 22))
            .padding(.top, 18)
            Spacer()
        }
        .padding(.horizontal, 28)
    }

    // MARK: - Bottom Practice Cockpit

    private var cockpit: some View {
        VStack(spacing: 0) {
            IntegratedTimelineView(
                durationFrames: currentSong.frames,
                positionFrames: displayPositionFrames,
                loopA: practice.a,
                loopB: practice.b,
                loopEnabled: practice.enabled,
                palette: palette,
                onScrubChanged: { frame in
                    scrubFrame = frame
                },
                onScrubEnded: { frame in
                    scrubFrame = nil
                    player.seek(frame)
                }
            )

            HStack {
                Text(exactTime(displayPositionFrames, rate: currentSong.rate))
                    .font(.system(size: 12))
                    .monospacedDigit()
                    .foregroundStyle(palette.muted)

                Spacer()

                Text(loopBadgeText)
                    .font(.system(size: 12, weight: .bold))
                    .monospacedDigit()
                    .foregroundStyle(palette.primary)

                Spacer()

                Text(exactTime(currentSong.frames, rate: currentSong.rate))
                    .font(.system(size: 12))
                    .monospacedDigit()
                    .foregroundStyle(palette.muted)
            }
            .padding(.horizontal, 6)
            .padding(.bottom, 8)

            // Transport Row: Prev | Replay | Play/Pause Squircle | Loop | Next
            HStack(spacing: 12) {
                Button {
                    Haptics.tick()
                    app.skipTrack(delta: -1)
                } label: {
                    Image(systemName: "backward.end.fill")
                        .font(.system(size: 16, weight: .semibold))
                }
                .buttonStyle(TonalIconButtonStyle(palette: palette, size: 42))
                .disabled(!app.canSkipTracks)
                .accessibilityLabel(L("cd.prev_track"))

                Button {
                    Haptics.tick()
                    player.replay()
                } label: {
                    Image(systemName: "arrow.counterclockwise")
                        .font(.system(size: 18, weight: .semibold))
                }
                .buttonStyle(TonalIconButtonStyle(palette: palette, size: 46))
                .accessibilityLabel(L("cd.replay"))

                Button {
                    Haptics.confirm()
                    player.toggle()
                } label: {
                    Image(systemName: player.active ? "pause.fill" : "play.fill")
                        .font(.system(size: 21, weight: .bold))
                }
                .buttonStyle(TonalIconButtonStyle(palette: palette, size: 54, width: 64, cornerRadius: 21, prominent: true))
                .accessibilityLabel(L("cd.play_pause"))

                Button {
                    Haptics.tick()
                    if !player.toggleLoop() {
                        app.showToast(L("practice.status.valid_ab_first"))
                        studioSheet = .loopControl
                    }
                } label: {
                    Image(systemName: "repeat")
                        .font(.system(size: 18, weight: .semibold))
                }
                .buttonStyle(TonalIconButtonStyle(palette: palette, size: 46, active: practice.enabled))
                .accessibilityLabel(L("cd.toggle_loop"))

                Button {
                    Haptics.tick()
                    app.skipTrack(delta: 1)
                } label: {
                    Image(systemName: "forward.end.fill")
                        .font(.system(size: 16, weight: .semibold))
                }
                .buttonStyle(TonalIconButtonStyle(palette: palette, size: 42))
                .disabled(!app.canSkipTracks)
                .accessibilityLabel(L("cd.next_track"))
            }
            .padding(.top, 2)
            .padding(.bottom, 14)

            // Studio Pills Row: Pitch/Speed | Vocal Mix (always shown) | AB Loop
            HStack(spacing: 8) {
                let tuningChanged = Int(practice.pitch.rounded()) != 0 || abs(practice.speed - 1.0) >= 0.005
                Button {
                    Haptics.tick()
                    studioSheet = .pitchSpeed
                } label: {
                    Text("\(pitchBadgeText(practice.pitch)) · \(String(format: "%.2f×", practice.speed))")
                        .font(.system(size: 13, weight: .bold))
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                        .foregroundStyle(tuningChanged ? palette.primary : palette.ink)
                        .frame(maxWidth: .infinity)
                        .frame(height: 40)
                        .padding(.horizontal, 10)
                        .background(tuningChanged ? palette.tint : palette.surfaceVariant, in: Capsule())
                }
                .buttonStyle(SpringPressButtonStyle())
                .accessibilityLabel(L("cd.pitch_speed"))

                let hasAccomp = currentSong.accompaniment != nil
                let vocalPercent = hasAccomp ? VocalMixHelper.vocalPercent(fromMix: practice.mix) : 100
                VocalMixPillView(
                    vocalPercent: vocalPercent,
                    vocalSolo: hasAccomp && practice.vocalSolo,
                    hasAccompaniment: hasAccomp,
                    palette: palette,
                    onQuickCycle: { quickCycleVocalMix() },
                    onOpenSheet: { studioSheet = .vocalMix }
                )
                .frame(width: 122, height: 40)

                Button {
                    Haptics.tick()
                    studioSheet = .loopControl
                } label: {
                    Text(L("practice.loop_button"))
                        .font(.system(size: 13, weight: .bold))
                        .foregroundStyle(practice.enabled ? palette.primary : palette.ink)
                        .padding(.horizontal, 14)
                        .frame(height: 40)
                        .background(practice.enabled ? palette.tint : palette.surfaceVariant, in: Capsule())
                }
                .buttonStyle(SpringPressButtonStyle())
                .accessibilityLabel(L("cd.loop_sheet"))
            }
        }
        .padding(.horizontal, 18)
        .padding(.top, 6)
        .padding(.bottom, 16)
    }

    private var loopBadgeText: String {
        if player.waiting {
            return L("practice.loop_waiting_rounds")
        }
        if practice.enabled {
            let round = player.completed + 1
            let total = practice.rounds == 0 ? "∞" : "\(practice.rounds)"
            return L("practice.loop_round_progress", round, total)
        }
        if practice.b > practice.a && practice.b <= currentSong.frames {
            return L("practice.loop_set_badge")
        }
        if currentSong.accompaniment == nil, app.generating == currentSong.id {
            let pct = min(99, max(0, Int((app.generationProgress * 100.0).rounded())))
            return L("practice.accomp.progress", pct)
        }
        return ""
    }

    // MARK: - Actions

    private func quickCycleVocalMix() {
        Haptics.tick()
        let currentVocal = VocalMixHelper.vocalPercent(fromMix: practice.mix)
        let next = VocalMixHelper.nextCycleState(
            vocalPercent: currentVocal,
            vocalSolo: practice.vocalSolo,
            rememberedHalfMic: preferredHalfMicPercent
        )
        player.vocalSolo(next.vocalSolo)
        let toastText: String
        if next.vocalSolo {
            toastText = L("mix.toast.vocal_solo")
        } else {
            let mix = VocalMixHelper.mix(fromVocalPercent: next.vocalPercent)
            player.mix(mix)
            if next.vocalPercent >= 100 {
                toastText = L("mix.toast.original")
            } else if next.vocalPercent <= 0 {
                toastText = L("mix.toast.pure")
            } else {
                toastText = L("mix.toast.half", next.vocalPercent)
            }
        }
        app.showToast(toastText)
        Task { await app.remember() }
    }

    private func pauseAutoFollowTemporarily() {
        userScrollingLyrics = true
        manualScrollResumeTask?.cancel()
        manualScrollResumeTask = Task { @MainActor in
            try? await Task.sleep(for: .seconds(3.2))
            guard !Task.isCancelled else { return }
            userScrollingLyrics = false
        }
    }

    private func enterSelectionMode(at index: Int?) {
        guard hasTimedLyrics else {
            app.showToast(L("practice.no_timed_lyrics"))
            return
        }
        let safeIndex = index ?? lines.firstIndex { $0.time != nil } ?? 0
        guard lines.indices.contains(safeIndex), lines[safeIndex].time != nil else {
            app.showToast(L("practice.no_timed_lyrics"))
            return
        }
        selectionMode = true
        selectionAnchor = safeIndex
        selectionEnd = safeIndex
    }

    private func updateSelectionRange(_ index: Int) {
        guard lines.indices.contains(index), lines[index].time != nil else { return }
        if selectionAnchor == nil {
            selectionAnchor = index
        }
        selectionEnd = index
    }

    private func exitSelectionMode() {
        selectionMode = false
        selectionAnchor = nil
        selectionEnd = nil
    }

    private func lineEndTimeMs(for index: Int) -> Int64 {
        let startMs = lines[index].time ?? 0
        if index + 1 < lines.count, let nextMs = lines[index + 1].time, nextMs > startMs {
            return nextMs
        }
        return Int64(currentSong.duration * 1000.0)
    }

    private func loopCurrentLyric() {
        guard hasTimedLyrics else {
            app.showToast(L("practice.no_timed_lyrics"))
            return
        }
        guard let idx = activeLyricIndex, let startMs = lines[idx].time else {
            app.showToast(L("practice.no_lyric_at_pos"))
            return
        }
        let endMs = lineEndTimeMs(for: idx)
        let rate = Double(max(1, currentSong.rate))
        let startFrame = UInt64((Double(startMs) / 1000.0) * rate)
        let endFrame = min(currentSong.frames, UInt64((Double(endMs) / 1000.0) * rate))
        guard endFrame > startFrame, endFrame - startFrame >= currentSong.rate / 2 else {
            app.showToast(L("practice.line_too_short"))
            return
        }
        player.setRange(a: startFrame, b: endFrame)
        app.showToast(L("practice.selection.toast_single", lines[idx].text))
    }

    private func applyInlineSelection() {
        guard let range = selectionRange,
              let startMs = lines[range.lowerBound].time else { return }
        let endMs = lineEndTimeMs(for: range.upperBound)
        let rate = Double(max(1, currentSong.rate))
        let startFrame = UInt64((Double(startMs) / 1000.0) * rate)
        let endFrame = min(currentSong.frames, UInt64((Double(endMs) / 1000.0) * rate))
        guard endFrame > startFrame, endFrame - startFrame >= currentSong.rate / 2 else {
            app.showToast(L("practice.selection_too_short"))
            return
        }
        player.setRange(a: startFrame, b: endFrame)
        exitSelectionMode()
        app.showToast(L("practice.selection.toast_applied"))
    }
}

/// Integrated timeline scrubber + AB range highlight matching Android IntegratedTimelineView.
struct IntegratedTimelineView: View {
    let durationFrames: UInt64
    let positionFrames: UInt64
    let loopA: UInt64
    let loopB: UInt64
    let loopEnabled: Bool
    let palette: Palette
    let onScrubChanged: (UInt64) -> Void
    let onScrubEnded: (UInt64) -> Void

    @State private var scrubbing = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var progress: Double {
        guard durationFrames > 0 else { return 0 }
        return min(1, max(0, Double(positionFrames) / Double(durationFrames)))
    }

    private var hasLoopBounds: Bool {
        durationFrames > 0 && loopB > loopA && loopB <= durationFrames
    }

    var body: some View {
        GeometryReader { area in
            let inset: CGFloat = 11
            let trackW = max(1, area.size.width - 2 * inset)
            let trackH: CGFloat = scrubbing ? 7 : 5
            let thumbD: CGFloat = scrubbing ? 20 : 15
            let thumbX = inset + trackW * progress

            ZStack(alignment: .leading) {
                Capsule()
                    .fill(palette.outline)
                    .frame(width: trackW, height: trackH)
                    .offset(x: inset)

                if hasLoopBounds {
                    let fracA = Double(loopA) / Double(durationFrames)
                    let fracB = Double(loopB) / Double(durationFrames)
                    let xA = inset + trackW * fracA
                    let xB = inset + trackW * fracB
                    RoundedRectangle(cornerRadius: trackH / 2, style: .continuous)
                        .fill(loopEnabled ? palette.primary.opacity(0.45) : palette.muted.opacity(0.35))
                        .frame(width: max(4, xB - xA), height: trackH + 2)
                        .offset(x: xA)

                    Capsule()
                        .fill(loopEnabled ? palette.primary : palette.muted)
                        .frame(width: 2.5, height: 14)
                        .position(x: xA, y: area.size.height / 2)

                    Capsule()
                        .fill(loopEnabled ? palette.primary : palette.muted)
                        .frame(width: 2.5, height: 14)
                        .position(x: xB, y: area.size.height / 2)
                }

                Capsule()
                    .fill(palette.primary)
                    .frame(width: max(trackH, trackW * progress), height: trackH)
                    .offset(x: inset)

                if scrubbing {
                    Circle()
                        .fill(palette.primary.opacity(0.18))
                        .frame(width: thumbD + 14, height: thumbD + 14)
                        .position(x: thumbX, y: area.size.height / 2)
                }

                Circle()
                    .fill(palette.primary)
                    .frame(width: thumbD, height: thumbD)
                    .overlay {
                        Circle()
                            .fill(palette.surface)
                            .frame(width: thumbD * 0.38, height: thumbD * 0.38)
                    }
                    .shadow(color: Color.black.opacity(palette.isDark ? 0.35 : 0.14), radius: 3, y: 1)
                    .position(x: thumbX, y: area.size.height / 2)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { event in
                        guard durationFrames > 0 else { return }
                        if !scrubbing { scrubbing = true }
                        let frac = min(1, max(0, (event.location.x - inset) / trackW))
                        let target = UInt64((Double(durationFrames) * frac).rounded())
                        onScrubChanged(target)
                    }
                    .onEnded { event in
                        guard durationFrames > 0 else { return }
                        scrubbing = false
                        let frac = min(1, max(0, (event.location.x - inset) / trackW))
                        let target = UInt64((Double(durationFrames) * frac).rounded())
                        onScrubEnded(target)
                    }
            )
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.76), value: scrubbing)
        }
        .frame(height: 36)
        .accessibilityLabel(L("cd.timeline"))
    }
}

/// Dual-zone Vocal / Backing pill matching Android VocalMixPillView.
struct VocalMixPillView: View {
    let vocalPercent: Int
    let vocalSolo: Bool
    let hasAccompaniment: Bool
    let palette: Palette
    let onQuickCycle: () -> Void
    let onOpenSheet: () -> Void

    private var effectivePercent: Int {
        hasAccompaniment ? vocalPercent : 100
    }

    private var effectiveSolo: Bool {
        hasAccompaniment && vocalSolo
    }

    private var labelText: String {
        VocalMixHelper.pillLabel(for: effectivePercent, vocalSolo: effectiveSolo)
    }

    private var bgColor: Color {
        if effectiveSolo || effectivePercent <= 0 { return palette.primary }
        if effectivePercent >= 100 { return palette.surfaceVariant }
        return palette.tint
    }

    private var fgColor: Color {
        if effectiveSolo || effectivePercent <= 0 { return palette.onPrimary }
        if effectivePercent >= 100 { return palette.ink }
        return palette.primary
    }

    var body: some View {
        HStack(spacing: 0) {
            Button {
                Haptics.tick()
                if hasAccompaniment {
                    onQuickCycle()
                } else {
                    onOpenSheet()
                }
            } label: {
                Text(labelText)
                    .font(.system(size: 12.5, weight: .bold))
                    .foregroundStyle(fgColor)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
                    .padding(.horizontal, 6)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .buttonStyle(SpringPressButtonStyle(scale: 0.96))
            .accessibilityLabel(L("mix.pill.cd", labelText))

            Rectangle()
                .fill(fgColor.opacity(0.22))
                .frame(width: 1, height: 18)

            Button {
                Haptics.tick()
                onOpenSheet()
            } label: {
                Image(systemName: "slider.horizontal.3")
                    .font(.system(size: 13.5, weight: .semibold))
                    .foregroundStyle(fgColor)
                    .frame(width: 38, height: 40)
            }
            .buttonStyle(SpringPressButtonStyle(scale: 0.92))
            .accessibilityLabel(L("mix.tune.cd"))
        }
        .background(bgColor, in: Capsule())
    }
}
