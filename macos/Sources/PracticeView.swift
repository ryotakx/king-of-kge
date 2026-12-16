import AppKit
import KareokeCore
import SwiftUI

struct PracticeView: View {
    let workspace: Workspace
    let song: Song
    let palette: Palette
    var sidebarVisible = true
    var onShowSidebar: () -> Void = {}

    private enum Tool: Equatable { case tuning, mix, loop, offset, more }
    @State private var tool: Tool?
    @State private var scrub: Double?
    @State private var markA: UInt64?
    @State private var markB: UInt64?
    @State private var lyricAnchor: Int?
    @State private var lyricHover: Int?
    @State private var lyricSelection = false
    @State private var lines: [Lyrics.Line] = []
    @State private var followLyrics = true
    @State private var manualScrollResumeTask: Task<Void, Never>?
    @State private var romajiAssets = Lyrics.RomajiAssets(lines: [:], aligned: [:])
    @State private var hoveredTimeline = false
    @State private var scrubbingTimeline = false
    @State private var lastSpeedDispatch = Date.distantPast
    @State private var lastMixDispatch = Date.distantPast
    @AppStorage("show-romaji") private var showRomaji = true
    @AppStorage("half-mic") private var halfMic = 0.3
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var player: Playback { workspace.player }
    private var practice: Practice { player.practice }
    private var currentSong: Song { workspace.songs.first { $0.id == song.id } ?? song }
    private var lyricsOffsetMs: Int64 { currentSong.lyrics?.offset ?? 0 }
    private var hasTimedLyrics: Bool { lines.contains { $0.time != nil } }

    private var seconds: Double {
        scrub ?? Double(practice.position) / Double(max(1, song.rate))
    }

    private var activeLine: Int? {
        let now = Int64(seconds * 1000)
        return lines.lastIndex { $0.time.map { $0 <= now } ?? false }
    }

    private var selectionRange: ClosedRange<Int>? {
        guard lyricSelection, let anchor = lyricAnchor else { return nil }
        let end = lyricHover ?? anchor
        return min(anchor, end)...max(anchor, end)
    }

    var body: some View {
        VStack(spacing: 0) {
            heading
            if lyricSelection {
                selectionBanner
                    .padding(.horizontal, 28)
                    .padding(.bottom, 8)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
            lyricsStage
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            cockpitCard
                .padding(.horizontal, 20)
                .padding(.bottom, 12)
        }
        .background(palette.bg)
        .onChange(of: currentSong.lyrics, initial: true) { _, updated in
            lines = updated?.lines() ?? []
            lyricAnchor = nil
            lyricHover = nil
            lyricSelection = false
        }
        .onDisappear {
            manualScrollResumeTask?.cancel()
        }
        .task(id: "\(song.id)-\(workspace.romajiRevision)") {
            romajiAssets = workspace.romajiAssets(for: song)
        }
    }

    // MARK: - Top Header

    private var heading: some View {
        HStack(spacing: 12) {
            if !sidebarVisible {
                Button(action: onShowSidebar) {
                    Image(systemName: "sidebar.left")
                        .font(.system(size: 13.5, weight: .semibold))
                }
                .buttonStyle(TonalIconButtonStyle(palette: palette, size: 36))
                .accessibilityLabel(L("sidebar.expand"))
                .help(L("sidebar.expand.help"))
            }

            VStack(alignment: .leading, spacing: 3) {
                Text(currentSong.title)
                    .font(.system(size: 23, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .lineLimit(1)
                    .help(currentSong.title)
                    .accessibilityAddTraits(.isHeader)
                if !currentSong.artist.isEmpty {
                    Text(currentSong.artist)
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(palette.secondary)
                        .lineLimit(1)
                }
            }

            Spacer(minLength: 8)

            HStack(spacing: 8) {
                let endHighlighted = workspace.player.endMode != .stop
                Button {
                    workspace.cyclePlaybackEndMode()
                } label: {
                    Image(systemName: workspace.player.endMode.symbolName)
                        .font(.system(size: 13.5, weight: .bold))
                        .frame(width: 34, height: 34)
                        .foregroundStyle(endHighlighted ? palette.primary : palette.secondary)
                        .background(endHighlighted ? palette.tint : palette.surfaceVariant, in: Circle())
                }
                .buttonStyle(SpringPressButtonStyle())
                .accessibilityLabel(L("cd.playback_end_mode", workspace.player.endMode.title))
                .help(L("cd.playback_end_mode", workspace.player.endMode.title))

                if !romajiAssets.isEmpty {
                    Button {
                        withAnimation(reduceMotion ? nil : .easeOut(duration: 0.16)) {
                            showRomaji.toggle()
                        }
                    } label: {
                        Text("あ")
                            .font(.system(size: 13.5, weight: .bold))
                            .frame(width: 34, height: 34)
                            .foregroundStyle(showRomaji ? palette.primary : palette.secondary)
                            .background(showRomaji ? palette.tint : palette.surfaceVariant, in: Circle())
                    }
                    .buttonStyle(SpringPressButtonStyle())
                    .accessibilityLabel(L(showRomaji ? "practice.romaji.hide.a11y" : "practice.romaji.show.a11y"))
                    .help(L(showRomaji ? "practice.romaji.hide.help" : "practice.romaji.show.help"))
                }

                if hasTimedLyrics {
                    Button {
                        tool = (tool == .offset) ? nil : .offset
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "clock.arrow.2.circlepath")
                                .font(.system(size: 12, weight: .semibold))
                            Text(lyricsOffsetBadge)
                                .monospacedDigit()
                        }
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(
                        palette: palette,
                        variant: lyricsOffsetMs == 0 ? .neutral : .tint,
                        height: 34,
                        horizontalPadding: 12,
                        fontSize: 12.5
                    ))
                    .help(L("practice.offset.help"))
                    .popover(isPresented: presenting(.offset), arrowEdge: .bottom) {
                        lyricsOffsetPopover
                    }

                    Button {
                        withAnimation(reduceMotion ? nil : .spring(response: 0.28, dampingFraction: 0.82)) {
                            lyricSelection.toggle()
                            lyricAnchor = nil
                            lyricHover = nil
                        }
                    } label: {
                        Label(L(lyricSelection ? "practice.select_lines.exit" : "practice.select_lines.enter"), systemImage: "text.line.first.and.arrowtriangle.forward")
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(
                        palette: palette,
                        variant: lyricSelection ? .prominent : .neutral,
                        height: 34,
                        horizontalPadding: 12,
                        fontSize: 12.5
                    ))
                    .help(L("practice.select_lines.help"))
                }

                Button {
                    tool = (tool == .more) ? nil : .more
                } label: {
                    Image(systemName: "ellipsis")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundStyle(palette.ink)
                        .frame(width: 34, height: 34)
                        .background(palette.surfaceVariant, in: Circle())
                }
                .buttonStyle(SpringPressButtonStyle())
                .accessibilityLabel(L("track.more.a11y", currentSong.title))
                .help(L("track.more.help"))
                .popover(isPresented: presenting(.more), arrowEdge: .bottom) {
                    SongActionsPopover(workspace: workspace, song: currentSong, palette: palette) {
                        tool = nil
                    }
                }
            }
        }
        .frame(height: 44)
        .padding(.horizontal, 28)
        .padding(.top, 36)
        .padding(.bottom, 10)
    }

    private var lyricsOffsetBadge: String {
        if lyricsOffsetMs == 0 { return L("practice.offset.badge.default") }
        let sec = Double(lyricsOffsetMs) / 1000.0
        let sign = lyricsOffsetMs > 0 ? "+" : ""
        return L("practice.offset.badge.fmt", sign, sec)
    }

    // MARK: - Inline Multi-line Selection Banner

    private var selectionBanner: some View {
        HStack(spacing: 10) {
            Image(systemName: "repeat.1")
                .font(.system(size: 13, weight: .bold))
                .foregroundStyle(palette.primary)

            Text(selectionSummaryText)
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(palette.ink)

            Spacer(minLength: 8)

            if let range = selectionRange {
                Button(L("practice.select_lines.apply")) {
                    applyLyricRange(range)
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 30, horizontalPadding: 13, fontSize: 12.5))
            }

            Button(L("common.cancel")) {
                withAnimation(reduceMotion ? nil : .easeOut(duration: 0.18)) {
                    lyricSelection = false
                    lyricAnchor = nil
                    lyricHover = nil
                }
            }
            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 30, horizontalPadding: 12, fontSize: 12.5))
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .background(palette.tint, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(palette.primary.opacity(0.22), lineWidth: 1)
        }
    }

    private var selectionSummaryText: String {
        guard let anchor = lyricAnchor else { return L("practice.select_lines.prompt_anchor") }
        let range = selectionRange ?? (anchor...anchor)
        let count = range.count
        if count == 1 { return L("practice.select_lines.single", range.lowerBound + 1) }
        return L("practice.select_lines.range", count, range.lowerBound + 1, range.upperBound + 1)
    }

    // MARK: - Feathered Lyrics Stage

    private var lyricsStage: some View {
        Group {
            if lines.isEmpty {
                emptyLyricsView
            } else {
                ScrollViewReader { reader in
                    ZStack(alignment: .bottomTrailing) {
                        ScrollView {
                            LazyVStack(alignment: .leading, spacing: 6) {
                                Color.clear.frame(height: 36).id("lyrics-top")
                                ForEach(lines.indices, id: \.self) { index in
                                    LyricRowView(
                                        line: lines[index],
                                        index: index,
                                        isCurrent: index == activeLine,
                                        isAdjacent: activeLine.map { abs(index - $0) == 1 } ?? false,
                                        inSelection: selectionRange?.contains(index) ?? false,
                                        inActiveLoop: isLineInActiveLoop(lines[index]),
                                        showRomaji: showRomaji && !romajiAssets.isEmpty,
                                        romajiTokens: romajiAssets.tokens(for: lines[index].text),
                                        romajiFallback: romajiAssets.lineReading(for: lines[index].text),
                                        palette: palette,
                                        reduceMotion: reduceMotion,
                                        onTap: {
                                            if lyricSelection {
                                                handleSelectionTap(index)
                                            } else if let time = lines[index].time {
                                                player.seek(frame(time))
                                            }
                                        },
                                        onPlayFromHere: {
                                            if let time = lines[index].time {
                                                player.seek(frame(time))
                                                if !player.active { player.toggle() }
                                            }
                                        },
                                        onLoopSingleLine: {
                                            applyLyricRange(index...index)
                                        },
                                        onStartRangeFromHere: {
                                            withAnimation(reduceMotion ? nil : .spring(response: 0.28, dampingFraction: 0.82)) {
                                                lyricSelection = true
                                                lyricAnchor = index
                                                lyricHover = index
                                            }
                                        }
                                    )
                                    .id(index)
                                }
                                Color.clear.frame(height: 44)
                            }
                            .frame(maxWidth: 680, alignment: .leading)
                            .padding(.horizontal, 28)
                            .frame(maxWidth: .infinity, alignment: .center)
                        }
                        .scrollIndicators(.never)
                        .background {
                            ScrollWheelObserver {
                                pauseFollowForManualScroll()
                            }
                        }
                        .overlay(alignment: .top) {
                            LinearGradient(
                                colors: [palette.bg, palette.bg.opacity(0)],
                                startPoint: .top,
                                endPoint: .bottom
                            )
                            .frame(height: 44)
                            .allowsHitTesting(false)
                        }
                        .overlay(alignment: .bottom) {
                            LinearGradient(
                                colors: [palette.bg, palette.bg.opacity(0)],
                                startPoint: .bottom,
                                endPoint: .top
                            )
                            .frame(height: 44)
                            .allowsHitTesting(false)
                        }
                        .accessibilityLabel(L("practice.lyrics.a11y"))

                        if !followLyrics && hasTimedLyrics {
                            Button {
                                manualScrollResumeTask?.cancel()
                                withAnimation(reduceMotion ? nil : .spring(response: 0.28, dampingFraction: 0.80)) {
                                    followLyrics = true
                                }
                                scroll(reader, to: activeLine)
                            } label: {
                                HStack(spacing: 6) {
                                    Image(systemName: "scope")
                                        .font(.system(size: 12, weight: .bold))
                                    Text(L("practice.lyrics.back_to_current"))
                                }
                                .font(.system(size: 12.5, weight: .bold))
                                .foregroundStyle(palette.primary)
                                .padding(.horizontal, 14)
                                .padding(.vertical, 8)
                                .background(palette.surfaceElevated, in: Capsule())
                                .overlay {
                                    Capsule().strokeBorder(palette.outline, lineWidth: 1)
                                }
                                .shadow(color: Color.black.opacity(palette.isDark ? 0.35 : 0.08), radius: 8, y: 3)
                            }
                            .buttonStyle(SpringPressButtonStyle())
                            .padding(.trailing, 28)
                            .padding(.bottom, 14)
                            .transition(.scale(scale: 0.9).combined(with: .opacity))
                        }
                    }
                    .onChange(of: activeLine, initial: true) { _, index in
                        if followLyrics && !lyricSelection {
                            scroll(reader, to: index)
                        }
                    }
                    .onChange(of: song.id) { _, _ in
                        followLyrics = true
                        manualScrollResumeTask?.cancel()
                    }
                }
            }
        }
    }

    private var emptyLyricsView: some View {
        VStack(spacing: 12) {
            ZStack {
                Circle()
                    .fill(palette.tint)
                    .frame(width: 58, height: 58)
                Image(systemName: "quote.bubble")
                    .font(.system(size: 24, weight: .semibold))
                    .foregroundStyle(palette.primary)
            }
            Text(L("practice.lyrics.empty.title"))
                .font(.system(size: 17, weight: .bold))
                .foregroundStyle(palette.ink)
            Text(L("practice.lyrics.empty.desc"))
                .font(.system(size: 13.5))
                .foregroundStyle(palette.secondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: 340)
            Button(L("practice.lyrics.import_button")) {
                workspace.chooseSidecar(currentSong, lyrics: true)
            }
            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 38, horizontalPadding: 20))
            .padding(.top, 6)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func isLineInActiveLoop(_ line: Lyrics.Line) -> Bool {
        guard practice.enabled, practice.b > practice.a, let timeMs = line.time else { return false }
        let startMs = Int64((Double(practice.a) / Double(max(1, song.rate))) * 1000)
        let endMs = Int64((Double(practice.b) / Double(max(1, song.rate))) * 1000)
        return timeMs >= startMs - 150 && timeMs < endMs - 80
    }

    private func pauseFollowForManualScroll() {
        guard hasTimedLyrics else { return }
        if followLyrics {
            withAnimation(reduceMotion ? nil : .easeOut(duration: 0.18)) {
                followLyrics = false
            }
        }
        manualScrollResumeTask?.cancel()
        manualScrollResumeTask = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(3400))
            guard !Task.isCancelled else { return }
            withAnimation(reduceMotion ? nil : .easeOut(duration: 0.2)) {
                followLyrics = true
            }
        }
    }

    private func scroll(_ reader: ScrollViewProxy, to index: Int?) {
        guard !lines.isEmpty else { return }
        withAnimation(reduceMotion ? nil : .easeOut(duration: 0.24)) {
            if let index {
                reader.scrollTo(index, anchor: .center)
            } else {
                reader.scrollTo("lyrics-top", anchor: .top)
            }
        }
    }

    private func frame(_ time: Int64) -> UInt64 {
        min(song.frames, UInt64(max(0, Double(time) * Double(song.rate) / 1000.0)))
    }

    private func handleSelectionTap(_ index: Int) {
        guard let anchor = lyricAnchor else {
            lyricAnchor = index
            lyricHover = index
            return
        }
        if lyricHover != index {
            lyricHover = index
            applyLyricRange(min(anchor, index)...max(anchor, index))
        } else {
            applyLyricRange(anchor...anchor)
        }
    }

    private func applyLyricRange(_ range: ClosedRange<Int>) {
        guard let a = lines[range.lowerBound].time,
              let last = lines[range.upperBound].time else { return }
        let after = lines.dropFirst(range.upperBound + 1).first { ($0.time ?? 0) > last }?.time
        player.setRange(a: frame(a), b: after.map(frame) ?? song.frames)
        withAnimation(reduceMotion ? nil : .easeOut(duration: 0.18)) {
            lyricAnchor = nil
            lyricHover = nil
            lyricSelection = false
        }
    }

    // MARK: - Bottom Practice Cockpit Card

    private var cockpitCard: some View {
        VStack(spacing: 8) {
            integratedTimeline
            compactControlsRow
        }
        .padding(.horizontal, 16)
        .padding(.top, 10)
        .padding(.bottom, 10)
        .frame(maxWidth: 840)
        .background(
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .fill(palette.surface)
                .overlay {
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .strokeBorder(palette.outline, lineWidth: 1)
                }
                .shadow(color: Color.black.opacity(palette.isDark ? 0.28 : 0.06), radius: 12, y: 3)
        )
        .frame(maxWidth: .infinity)
    }

    private var integratedTimeline: some View {
        VStack(spacing: 3) {
            GeometryReader { area in
                let inset: CGFloat = 10
                let length = max(1, area.size.width - 2 * inset)
                let duration = max(0.001, song.duration)
                let cursor = length * min(1, max(0, seconds / duration))
                let hasBounds = practice.b > practice.a && song.frames > 0
                let pointA = hasBounds ? length * min(1, max(0, Double(practice.a) / Double(song.frames))) : 0
                let pointB = hasBounds ? length * min(1, max(0, Double(practice.b) / Double(song.frames))) : 0
                let active = hoveredTimeline || scrubbingTimeline
                let trackH: CGFloat = active ? 7 : 4.5
                let thumbD: CGFloat = scrubbingTimeline ? 18 : (hoveredTimeline ? 16 : 13.5)

                ZStack(alignment: .leading) {
                    Capsule()
                        .fill(palette.surfaceVariant)
                        .frame(width: length, height: trackH)

                    if hasBounds {
                        let loopColor = practice.enabled ? palette.primary.opacity(0.32) : palette.muted.opacity(0.26)
                        let markerColor = practice.enabled ? palette.primary : palette.muted
                        Capsule()
                            .fill(loopColor)
                            .frame(width: max(4, pointB - pointA), height: trackH + 3)
                            .offset(x: pointA)

                        RoundedRectangle(cornerRadius: 1.5, style: .continuous)
                            .fill(markerColor)
                            .frame(width: 2.5, height: 13)
                            .offset(x: pointA - 1.25)

                        RoundedRectangle(cornerRadius: 1.5, style: .continuous)
                            .fill(markerColor)
                            .frame(width: 2.5, height: 13)
                            .offset(x: pointB - 1.25)
                    }

                    Capsule()
                        .fill(palette.primary)
                        .frame(width: max(trackH, cursor), height: trackH)

                    Circle()
                        .fill(palette.primary)
                        .frame(width: thumbD, height: thumbD)
                        .overlay {
                            Circle()
                                .fill(palette.surface)
                                .frame(width: thumbD * 0.42, height: thumbD * 0.42)
                        }
                        .shadow(color: Color.black.opacity(palette.isDark ? 0.35 : 0.14), radius: 3, y: 1)
                        .offset(x: cursor - thumbD / 2)
                }
                .offset(x: inset)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
                .contentShape(Rectangle())
                .onHover { hoveredTimeline = $0 }
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { event in
                            scrubbingTimeline = true
                            scrub = song.duration * min(1, max(0, (event.location.x - inset) / length))
                        }
                        .onEnded { event in
                            scrubbingTimeline = false
                            seekTimeline(to: song.duration * min(1, max(0, (event.location.x - inset) / length)))
                            scrub = nil
                        }
                )
                .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.76), value: active)
            }
            .frame(height: 22)
            .focusable()
            .focusEffectDisabled()
            .onKeyPress(keys: [.leftArrow, .rightArrow]) { key in
                seekTimeline(to: seconds + (key.key == .leftArrow ? -0.5 : 0.5))
                return .handled
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(L("practice.timeline.a11y"))
            .accessibilityValue("\(exactTime(UInt64(max(0, seconds * Double(song.rate))), rate: song.rate)) / \(exactTime(song.frames, rate: song.rate))")
            .accessibilityAdjustableAction { direction in
                switch direction {
                case .increment: seekTimeline(to: seconds + 0.5)
                case .decrement: seekTimeline(to: seconds - 0.5)
                @unknown default: break
                }
            }

            HStack {
                Text(exactTime(UInt64(max(0, seconds * Double(song.rate))), rate: song.rate))
                    .foregroundStyle(palette.muted)
                Spacer()
                if let badge = loopTimelineStatusText {
                    Text(badge)
                        .fontWeight(.bold)
                        .foregroundStyle(practice.enabled ? palette.primary : palette.muted)
                }
                Spacer()
                Text(exactTime(song.frames, rate: song.rate))
                    .foregroundStyle(palette.muted)
            }
            .font(.system(size: 11.5, weight: .medium, design: .monospaced))
            .padding(.horizontal, 10)
        }
    }

    private var loopTimelineStatusText: String? {
        if practice.enabled {
            if player.waiting { return L("practice.status.waiting") }
            return "A–B · \(player.completed)/\(practice.rounds == 0 ? "∞" : String(practice.rounds))"
        }
        if practice.b > practice.a { return L("practice.status.ab_set") }
        if currentSong.accompaniment == nil, workspace.generating == currentSong.id {
            let pct = min(99, max(0, Int((workspace.generationProgress * 100.0).rounded())))
            return L("practice.accomp.generating", pct)
        }
        return nil
    }

    private func seekTimeline(to targetSeconds: Double) {
        let clamped = min(song.duration, max(0, targetSeconds))
        player.seek(UInt64(clamped * Double(song.rate)))
    }

    private var compactControlsRow: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) {
                HStack(spacing: 8) {
                    pitchSpeedPill
                }
                Spacer(minLength: 6)
                mainTransportRow
                Spacer(minLength: 6)
                HStack(spacing: 8) {
                    vocalMixPill
                    loopSheetPill
                }
            }
            VStack(spacing: 8) {
                mainTransportRow
                HStack(spacing: 8) {
                    pitchSpeedPill
                    vocalMixPill
                    loopSheetPill
                }
            }
        }
    }

    private var mainTransportRow: some View {
        HStack(spacing: 8) {
            Button {
                workspace.skipTrack(delta: -1)
            } label: {
                Image(systemName: "backward.end.fill")
                    .font(.system(size: 13.5, weight: .semibold))
            }
            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 34))
            .disabled(!workspace.canSkipTracks)
            .accessibilityLabel(L("cd.prev_track"))
            .help(L("cd.prev_track"))

            Button(action: player.replay) {
                Image(systemName: "arrow.counterclockwise")
                    .font(.system(size: 14.5, weight: .semibold))
            }
            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 36))
            .accessibilityLabel(L("practice.replay.a11y"))
            .help(L("practice.replay.help"))

            Button(action: player.toggle) {
                Image(systemName: player.active ? "pause.fill" : "play.fill")
                    .font(.system(size: 17, weight: .bold))
                    .contentTransition(.symbolEffect(.replace))
            }
            .buttonStyle(TonalIconButtonStyle(
                palette: palette,
                size: 40,
                width: 52,
                cornerRadius: 15,
                prominent: true
            ))
            .accessibilityLabel(L(player.active ? "practice.pause.a11y" : "practice.play.a11y"))
            .help(L("practice.play_pause.help"))

            Button {
                if !player.toggleLoop() {
                    openTool(.loop)
                }
            } label: {
                Image(systemName: "repeat")
                    .font(.system(size: 14.5, weight: .semibold))
            }
            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 36, active: practice.enabled))
            .accessibilityLabel(L(practice.enabled ? "practice.loop_toggle.on.a11y" : "practice.loop_toggle.off.a11y"))
            .help(L(practice.enabled ? "practice.loop_toggle.on.help" : "practice.loop_toggle.off.help"))

            Button {
                workspace.skipTrack(delta: 1)
            } label: {
                Image(systemName: "forward.end.fill")
                    .font(.system(size: 13.5, weight: .semibold))
            }
            .buttonStyle(TonalIconButtonStyle(palette: palette, size: 34))
            .disabled(!workspace.canSkipTracks)
            .accessibilityLabel(L("cd.next_track"))
            .help(L("cd.next_track"))
        }
    }

    private var pitchSpeedPill: some View {
        let changed = Int(practice.pitch.rounded()) != 0 || abs(practice.speed - 1.0) >= 0.005
        return Button {
            openTool(.tuning)
        } label: {
            HStack(spacing: 6) {
                Image(systemName: "slider.horizontal.3")
                    .font(.system(size: 12, weight: .semibold))
                Text("\(pitchBadgeText(practice.pitch)) · \(String(format: "%.2f×", practice.speed))")
                    .monospacedDigit()
                    .lineLimit(1)
            }
        }
        .buttonStyle(TonalCapsuleButtonStyle(
            palette: palette,
            variant: changed ? .tint : .neutral,
            height: 34,
            horizontalPadding: 12,
            fontSize: 12
        ))
        .help(L("practice.pitch_speed.help"))
        .popover(isPresented: presenting(.tuning), arrowEdge: .top) {
            tuningPopover
        }
    }

    @ViewBuilder
    private var vocalMixPill: some View {
        let hasAccomp = currentSong.accompaniment != nil
        SplitVocalMixPill(
            mix: hasAccomp ? practice.mix : 0,
            vocalSolo: hasAccomp && practice.vocalSolo,
            hasAccompaniment: hasAccomp,
            palette: palette,
            onCycle: cycleMix,
            onOpenSheet: { openTool(.mix) }
        )
        .popover(isPresented: presenting(.mix), arrowEdge: .top) {
            mixPopover
        }
    }

    private var loopSheetPill: some View {
        Button {
            openTool(.loop)
        } label: {
            HStack(spacing: 6) {
                Image(systemName: "arrow.trianglehead.2.clockwise.rotate.90")
                    .font(.system(size: 12, weight: .semibold))
                Text(L(practice.enabled ? "practice.loop_btn.active" : "practice.loop_btn.idle"))
                    .lineLimit(1)
            }
        }
        .buttonStyle(TonalCapsuleButtonStyle(
            palette: palette,
            variant: practice.enabled ? .tint : .neutral,
            height: 34,
            horizontalPadding: 13,
            fontSize: 12
        ))
        .help(L("practice.loop_btn.help"))
        .popover(isPresented: presenting(.loop), arrowEdge: .top) {
            loopPopover
        }
    }

    private func openTool(_ choice: Tool) {
        if choice == .loop {
            markA = practice.b > practice.a ? practice.a : nil
            markB = practice.b > practice.a ? practice.b : nil
        }
        tool = (tool == choice) ? nil : choice
    }

    private func cycleMix() {
        guard currentSong.accompaniment != nil else {
            openTool(.mix)
            return
        }
        let currentVocal = VocalMixHelper.vocalPercent(fromMix: practice.mix)
        let rememberedHalf = Int((halfMic * 100.0).rounded())
        let next = VocalMixHelper.nextCycleState(
            vocalPercent: currentVocal,
            vocalSolo: practice.vocalSolo,
            rememberedHalfMic: rememberedHalf
        )
        player.vocalSolo(next.vocalSolo)
        if !next.vocalSolo {
            player.mix(VocalMixHelper.mix(fromVocalPercent: next.vocalPercent))
        }
    }

    private func presenting(_ choice: Tool) -> Binding<Bool> {
        Binding(
            get: { tool == choice },
            set: { shown in
                if !shown, tool == choice { tool = nil }
            }
        )
    }

    // MARK: - Popover Studios

    private var tuningPopover: some View {
        let pitchInt = Int(practice.pitch.rounded())
        let speedBinding = Binding<Double>(
            get: { practice.speed },
            set: { next in
                let rounded = (next * 100.0).rounded() / 100.0
                let now = Date()
                if now.timeIntervalSince(lastSpeedDispatch) >= 0.05 {
                    lastSpeedDispatch = now
                    player.speed(rounded)
                }
            }
        )
        return VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                Text(L("tuning.title"))
                    .font(.system(size: 17, weight: .bold))
                    .foregroundStyle(palette.ink)
                Spacer()
                Button(action: player.toggle) {
                    Image(systemName: player.active ? "pause.fill" : "play.fill")
                        .font(.system(size: 12.5, weight: .bold))
                }
                .buttonStyle(TonalIconButtonStyle(palette: palette, size: 32))
                .accessibilityLabel(L("tuning.play_pause.a11y"))

                Button(L("common.reset")) {
                    player.pitch(0)
                    player.speed(1.0)
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 30, horizontalPadding: 12, fontSize: 12.5))
            }

            // Pitch Card
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text(L("tuning.pitch"))
                        .font(.system(size: 13))
                        .foregroundStyle(palette.secondary)
                    Spacer()
                    Text(pitchFullText(practice.pitch))
                        .font(.system(size: 15.5, weight: .bold))
                        .foregroundStyle(pitchInt == 0 ? palette.ink : palette.primary)
                        .monospacedDigit()
                }
                HStack(spacing: 8) {
                    Button(L("tuning.minus_one")) {
                        player.pitch(Double(max(-6, pitchInt - 1)))
                    }
                    .disabled(pitchInt <= -6)
                    .buttonStyle(PopoverSegmentButtonStyle(palette: palette, selected: false))

                    Button(L("pitch.original")) {
                        player.pitch(0)
                    }
                    .buttonStyle(PopoverSegmentButtonStyle(palette: palette, selected: pitchInt == 0))

                    Button(L("tuning.plus_one")) {
                        player.pitch(Double(min(6, pitchInt + 1)))
                    }
                    .disabled(pitchInt >= 6)
                    .buttonStyle(PopoverSegmentButtonStyle(palette: palette, selected: false))
                }
            }
            .padding(14)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 18, style: .continuous))

            // Speed Card
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text(L("tuning.speed"))
                        .font(.system(size: 13))
                        .foregroundStyle(palette.secondary)
                    Spacer()
                    Text(String(format: "%.2f×", practice.speed))
                        .font(.system(size: 15.5, weight: .bold))
                        .foregroundStyle(abs(practice.speed - 1.0) < 0.005 ? palette.ink : palette.primary)
                        .monospacedDigit()
                }
                MorandiSlider(value: speedBinding, range: 0.50...1.25, step: 0.01, palette: palette) { editing in
                    if !editing {
                        player.speed((practice.speed * 100.0).rounded() / 100.0)
                    }
                }
                HStack(spacing: 6) {
                    ForEach([0.66, 0.73, 0.82, 0.90, 1.00], id: \.self) { speed in
                        let active = abs(speed - practice.speed) < 0.005
                        Button(String(format: "%.2f×", speed)) {
                            player.speed(speed)
                        }
                        .buttonStyle(PopoverChipButtonStyle(palette: palette, selected: active))
                    }
                }
            }
            .padding(14)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        }
        .padding(18)
        .frame(width: 344)
        .background(palette.surface)
        .presentationBackground(palette.surface)
    }

    private var mixPopover: some View {
        let hasAccomp = currentSong.accompaniment != nil
        let modelReady = workspace.modelManager.activeReadyModelSpec != nil
        let isGenerating = workspace.generating == currentSong.id
        let genPct = min(99, max(0, Int((workspace.generationProgress * 100.0).rounded())))

        let vocalPercent = hasAccomp ? VocalMixHelper.vocalPercent(fromMix: practice.mix) : 100
        let vocalSolo = hasAccomp && practice.vocalSolo
        let modeBinding = Binding<Int>(
            get: {
                guard hasAccomp else { return 0 }
                return VocalMixHelper.modeIndex(for: vocalPercent, vocalSolo: vocalSolo)
            },
            set: { idx in
                guard hasAccomp else { return }
                if idx == 3 {
                    player.vocalSolo(true)
                    return
                }
                player.vocalSolo(false)
                if idx == 0 {
                    player.mix(0)
                } else if idx == 1 {
                    let safeHalf = (halfMic > 0.01 && halfMic < 0.99) ? halfMic : 0.30
                    player.mix(1.0 - safeHalf)
                } else {
                    player.mix(1)
                }
            }
        )
        let vocalBinding = Binding<Double>(
            get: { Double(vocalPercent) },
            set: { next in
                guard hasAccomp else { return }
                let clamped = VocalMixHelper.clampVocalPercent(Int(next.rounded()))
                if player.practice.vocalSolo { player.vocalSolo(false) }
                if clamped > 0 && clamped < 100 {
                    halfMic = Double(clamped) / 100.0
                }
                let now = Date()
                if now.timeIntervalSince(lastMixDispatch) >= 0.035 {
                    lastMixDispatch = now
                    player.mix(VocalMixHelper.mix(fromVocalPercent: clamped))
                }
            }
        )
        let readoutText = VocalMixHelper.readoutLabel(for: vocalPercent, vocalSolo: vocalSolo)

        return VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                Text(L("mix.title"))
                    .font(.system(size: 17, weight: .bold))
                    .foregroundStyle(palette.ink)
                Spacer()
                Button(action: player.toggle) {
                    Image(systemName: player.active ? "pause.fill" : "play.fill")
                        .font(.system(size: 12.5, weight: .bold))
                }
                .buttonStyle(TonalIconButtonStyle(palette: palette, size: 32))
                .accessibilityLabel(L("tuning.play_pause.a11y"))
            }

            if !hasAccomp {
                VStack(alignment: .leading, spacing: 8) {
                    if isGenerating {
                        Text(L("mix.banner.generating_title", genPct))
                            .font(.system(size: 13.5, weight: .bold))
                            .foregroundStyle(palette.ink)
                        Text(L("mix.banner.generating_desc"))
                            .font(.system(size: 12))
                            .foregroundStyle(palette.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                        ProgressView(value: workspace.generationProgress)
                            .tint(palette.primary)
                    } else if !modelReady {
                        Text(L("mix.banner.no_model_title"))
                            .font(.system(size: 13.5, weight: .bold))
                            .foregroundStyle(palette.ink)
                        Text(L("mix.banner.no_model_desc"))
                            .font(.system(size: 12))
                            .foregroundStyle(palette.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                        HStack(spacing: 8) {
                            Button(L("action.go_download_model")) {
                                tool = nil
                                workspace.openModelDownloadSettings()
                            }
                            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 32, horizontalPadding: 12, fontSize: 12, fullWidth: true))

                            Button(L("action.import_accomp")) {
                                tool = nil
                                workspace.chooseSidecar(currentSong, lyrics: false)
                            }
                            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 32, horizontalPadding: 12, fontSize: 12, fullWidth: true))
                        }
                    } else {
                        Text(L("mix.banner.no_accomp_title"))
                            .font(.system(size: 13.5, weight: .bold))
                            .foregroundStyle(palette.ink)
                        Text(L("mix.banner.no_accomp_desc"))
                            .font(.system(size: 12))
                            .foregroundStyle(palette.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                        HStack(spacing: 8) {
                            Button(L("action.generate_accomp")) {
                                workspace.generate(currentSong)
                            }
                            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 32, horizontalPadding: 12, fontSize: 12, fullWidth: true))

                            Button(L("action.import_accomp")) {
                                tool = nil
                                workspace.chooseSidecar(currentSong, lyrics: false)
                            }
                            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 32, horizontalPadding: 12, fontSize: 12, fullWidth: true))
                        }
                    }
                }
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            }

            SegmentedPillControl(
                items: [
                    .init(id: 0, title: L("mix.mode.original")),
                    .init(id: 1, title: L("mix.mode.half"), disabled: !hasAccomp),
                    .init(id: 2, title: L("mix.mode.pure"), disabled: !hasAccomp),
                    .init(id: 3, title: L("mix.vocal_solo"), disabled: !hasAccomp)
                ],
                selection: modeBinding,
                palette: palette,
                primaryIndicator: true,
                height: 36
            )

            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(L("mix.level"))
                        .font(.system(size: 13))
                        .foregroundStyle(palette.secondary)
                    Spacer()
                    Text(readoutText)
                        .font(.system(size: 14.5, weight: .bold))
                        .foregroundStyle(!vocalSolo && vocalPercent == 100 ? palette.ink : palette.primary)
                        .monospacedDigit()
                }
                MorandiSlider(value: vocalBinding, range: 0...100, step: 1, palette: palette) { editing in
                    if !editing && hasAccomp && !player.practice.vocalSolo {
                        player.mix(VocalMixHelper.mix(fromVocalPercent: VocalMixHelper.vocalPercent(fromMix: player.practice.mix)))
                    }
                }
                .disabled(!hasAccomp || vocalSolo)
                .opacity(!hasAccomp ? 0.42 : (vocalSolo ? 0.55 : 1))
                HStack {
                    Text(L("mix.end.pure"))
                    Spacer()
                    Text(L("mix.end.original"))
                }
                .font(.system(size: 11))
                .foregroundStyle(palette.muted)

                HStack(spacing: 6) {
                    ForEach(VocalMixHelper.presets, id: \.self) { percent in
                        Button("\(percent)%") {
                            guard hasAccomp else { return }
                            player.vocalSolo(false)
                            if percent > 0 && percent < 100 {
                                halfMic = Double(percent) / 100.0
                            }
                            player.mix(VocalMixHelper.mix(fromVocalPercent: percent))
                        }
                        .buttonStyle(PopoverChipButtonStyle(palette: palette, selected: hasAccomp && !vocalSolo && vocalPercent == percent))
                    }
                }
                .disabled(!hasAccomp)
                .padding(.top, 4)
                .opacity(!hasAccomp ? 0.42 : (vocalSolo ? 0.55 : 1))
            }
            .padding(14)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        }
        .padding(18)
        .frame(width: 376)
        .background(palette.surface)
        .presentationBackground(palette.surface)
    }

    private var loopPopover: some View {
        let aFrame = markA ?? (practice.b > practice.a ? practice.a : nil)
        let bFrame = markB ?? (practice.b > practice.a ? practice.b : nil)
        let minSpan = UInt64(max(1, song.rate / 2))
        let validBounds: Bool = {
            guard let a = aFrame, let b = bFrame else { return false }
            return b > a && b <= song.frames && (b - a) >= minSpan
        }()

        return VStack(alignment: .leading, spacing: 12) {
            Text(L("loop.title"))
                .font(.system(size: 17, weight: .bold))
                .foregroundStyle(palette.ink)

            HStack(spacing: 10) {
                anchorCard(
                    title: L("loop.start_a"),
                    frameValue: aFrame,
                    isStart: true,
                    setHere: {
                        let nextA = practice.position
                        markA = nextA
                        if let b = bFrame {
                            player.updateMarkers(a: nextA, b: b)
                        }
                    },
                    nudge: { delta in adjustMark(isStart: true, delta: delta) }
                )
                anchorCard(
                    title: L("loop.end_b"),
                    frameValue: bFrame,
                    isStart: false,
                    setHere: {
                        let nextB = practice.position
                        markB = nextB
                        if let a = aFrame {
                            player.updateMarkers(a: a, b: nextB)
                        }
                    },
                    nudge: { delta in adjustMark(isStart: false, delta: delta) }
                )
            }

            Text(loopBoundsHint(a: aFrame, b: bFrame, valid: validBounds))
                .font(.system(size: 12))
                .foregroundStyle(validBounds || aFrame == nil || bFrame == nil ? palette.secondary : palette.danger)

            if hasTimedLyrics {
                HStack(spacing: 8) {
                    Button(L("loop.current_line")) {
                        tool = nil
                        if let idx = activeLine {
                            applyLyricRange(idx...idx)
                        }
                    }
                    .disabled(activeLine == nil)
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 34, horizontalPadding: 12, fontSize: 12.5))

                    Button(L("loop.pick_lines")) {
                        tool = nil
                        withAnimation(reduceMotion ? nil : .spring(response: 0.28, dampingFraction: 0.82)) {
                            lyricSelection = true
                            lyricAnchor = nil
                            lyricHover = nil
                        }
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 34, horizontalPadding: 12, fontSize: 12.5))
                }
            }

            // Preparation L/G/N Card
            VStack(alignment: .leading, spacing: 10) {
                Text(L("loop.lead"))
                    .font(.system(size: 12))
                    .foregroundStyle(palette.secondary)
                HStack(spacing: 6) {
                    ForEach([0.0, 0.5, 1.0, 2.0, 3.0], id: \.self) { lead in
                        let label = lead == lead.rounded() ? "\(Int(lead))s" : String(format: "%.1fs", lead)
                        Button(label) {
                            player.configureLoop(lead: lead, gap: practice.gap, rounds: practice.rounds)
                        }
                        .buttonStyle(PopoverChipButtonStyle(palette: palette, selected: abs(practice.lead - lead) < 0.05))
                    }
                }

                Text(L("loop.gap"))
                    .font(.system(size: 12))
                    .foregroundStyle(palette.secondary)
                    .padding(.top, 2)
                HStack(spacing: 6) {
                    ForEach([0.0, 1.0, 2.0, 3.0, 5.0], id: \.self) { gap in
                        Button("\(Int(gap))s") {
                            player.configureLoop(lead: practice.lead, gap: gap, rounds: practice.rounds)
                        }
                        .buttonStyle(PopoverChipButtonStyle(palette: palette, selected: abs(practice.gap - gap) < 0.05))
                    }
                }

                HStack {
                    Text(L("loop.rounds"))
                        .font(.system(size: 12))
                        .foregroundStyle(palette.secondary)
                    Spacer()
                    Text(practice.rounds == 0 ? L("loop.rounds.infinite") : L("loop.rounds.fmt", practice.rounds))
                        .font(.system(size: 12.5, weight: .bold))
                        .foregroundStyle(palette.primary)
                        .monospacedDigit()
                }
                .padding(.top, 2)

                HStack(spacing: 6) {
                    ForEach([0, 3, 5, 10], id: \.self) { rounds in
                        Button(rounds == 0 ? "∞" : L("loop.rounds.short_fmt", rounds)) {
                            player.configureLoop(lead: practice.lead, gap: practice.gap, rounds: rounds)
                        }
                        .buttonStyle(PopoverChipButtonStyle(palette: palette, selected: practice.rounds == rounds))
                    }
                    Button("−") {
                        player.configureLoop(lead: practice.lead, gap: practice.gap, rounds: max(0, practice.rounds - 1))
                    }
                    .buttonStyle(PopoverChipButtonStyle(palette: palette, selected: false, fixedWidth: 34))

                    Button("+") {
                        player.configureLoop(lead: practice.lead, gap: practice.gap, rounds: min(99, practice.rounds + 1))
                    }
                    .buttonStyle(PopoverChipButtonStyle(palette: palette, selected: false, fixedWidth: 34))
                }
            }
            .padding(13)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 18, style: .continuous))

            Button {
                if practice.enabled {
                    player.disableLoop()
                    tool = nil
                } else if let a = aFrame, let b = bFrame, validBounds {
                    player.setRange(a: a, b: b)
                    tool = nil
                }
            } label: {
                Text(L(practice.enabled ? "loop.exit" : "loop.start"))
                    .frame(maxWidth: .infinity)
            }
            .disabled(!practice.enabled && !validBounds)
            .buttonStyle(TonalCapsuleButtonStyle(
                palette: palette,
                variant: practice.enabled ? .danger : .prominent,
                height: 40,
                horizontalPadding: 16,
                fontSize: 13.5
            ))
        }
        .padding(18)
        .frame(width: 416)
        .background(palette.surface)
        .presentationBackground(palette.surface)
    }

    private func anchorCard(
        title: String,
        frameValue: UInt64?,
        isStart: Bool,
        setHere: @escaping () -> Void,
        nudge: @escaping (Int64) -> Void
    ) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title)
                .font(.system(size: 11.5, weight: .bold))
                .foregroundStyle(palette.primary)
            Text(frameValue.map { exactTime($0, rate: song.rate) } ?? L("loop.unset"))
                .font(.system(size: 17, weight: .bold, design: .monospaced))
                .foregroundStyle(frameValue == nil ? palette.muted : palette.ink)
            Button(L("loop.set_here"), action: setHere)
                .buttonStyle(PopoverChipButtonStyle(palette: palette, selected: false))
            HStack(spacing: 6) {
                RepeatNudgeButton(
                    label: "−0.05s",
                    palette: palette,
                    accessibilityText: L("loop.nudge.early", title),
                    action: { nudge(-1) }
                )
                RepeatNudgeButton(
                    label: "+0.05s",
                    palette: palette,
                    accessibilityText: L("loop.nudge.late", title),
                    action: { nudge(1) }
                )
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    private func loopBoundsHint(a: UInt64?, b: UInt64?, valid: Bool) -> String {
        if a == nil && b == nil {
            return L("loop.hint.empty")
        }
        if a != nil && b == nil {
            return L("loop.hint.need_b")
        }
        if a == nil && b != nil {
            return L("loop.hint.need_a")
        }
        guard let a, let b else { return "" }
        if !valid {
            return L("loop.hint.invalid")
        }
        let span = Double(b - a) / Double(max(1, song.rate))
        return L("loop.hint.span", span)
    }

    private func adjustMark(isStart: Bool, delta: Int64) {
        let step = Int64((Double(song.rate) * 0.05).rounded())
        let minSpan = Int64(max(1, song.rate / 2))
        if isStart {
            let base = Int64(markA ?? (practice.b > practice.a ? practice.a : practice.position))
            let maxA = markB.map { max(0, Int64($0) - minSpan) } ?? Int64(song.frames)
            let nextA = UInt64(min(maxA, max(0, base + delta * step)))
            markA = nextA
            if let b = markB {
                player.updateMarkers(a: nextA, b: b)
            }
        } else {
            let base = Int64(markB ?? (practice.b > practice.a ? practice.b : practice.position))
            let minB = markA.map { min(Int64(song.frames), Int64($0) + minSpan) } ?? 0
            let nextB = UInt64(min(Int64(song.frames), max(minB, base + delta * step)))
            markB = nextB
            if let a = markA {
                player.updateMarkers(a: a, b: nextB)
            }
        }
    }

    private var lyricsOffsetPopover: some View {
        let sec = Double(lyricsOffsetMs) / 1000.0
        let sign = lyricsOffsetMs > 0 ? "+" : ""
        let valueLabel = L("offset.value.fmt", sign, sec)
        let deltas: [(String, Int64, Bool)] = [
            ("−0.5s", -500, false),
            ("−0.1s", -100, false),
            (L("offset.zero"), 0, true),
            ("+0.1s", 100, false),
            ("+0.5s", 500, false)
        ]

        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(L("offset.title"))
                    .font(.system(size: 16.5, weight: .bold))
                    .foregroundStyle(palette.ink)
                Spacer()
                Text(valueLabel)
                    .font(.system(size: 15.5, weight: .bold, design: .monospaced))
                    .foregroundStyle(palette.primary)
            }

            HStack(spacing: 6) {
                ForEach(deltas, id: \.0) { label, delta, isZero in
                    Button(label) {
                        let actual = isZero ? -lyricsOffsetMs : delta
                        if actual != 0 {
                            workspace.offset(currentSong, by: actual)
                        }
                    }
                    .buttonStyle(PopoverChipButtonStyle(palette: palette, selected: isZero && lyricsOffsetMs == 0))
                }
            }

            Text(L("offset.tip"))
                .font(.system(size: 11.5))
                .foregroundStyle(palette.muted)
        }
        .padding(18)
        .frame(width: 344)
        .background(palette.surface)
        .presentationBackground(palette.surface)
    }
}

// MARK: - Supporting Views & Styles

private struct LyricRowView: View {
    let line: Lyrics.Line
    let index: Int
    let isCurrent: Bool
    let isAdjacent: Bool
    let inSelection: Bool
    let inActiveLoop: Bool
    let showRomaji: Bool
    let romajiTokens: [Lyrics.RomajiAssets.Token]?
    let romajiFallback: String?
    let palette: Palette
    let reduceMotion: Bool
    let onTap: () -> Void
    let onPlayFromHere: () -> Void
    let onLoopSingleLine: () -> Void
    let onStartRangeFromHere: () -> Void

    @State private var hovered = false

    private var lineOpacity: Double {
        if line.time == nil { return 0.72 }
        if isCurrent || inSelection { return 1.0 }
        if isAdjacent { return 0.62 }
        return 0.36
    }

    private var textColor: Color {
        if isCurrent || inSelection { return palette.primary }
        return palette.ink
    }

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            RoundedRectangle(cornerRadius: 2, style: .continuous)
                .fill(palette.primary)
                .frame(width: 3, height: 22)
                .opacity((inActiveLoop || inSelection) ? 1 : 0)

            Group {
                if showRomaji, let tokens = romajiTokens {
                    WrappingFlowLayout(horizontalSpacing: 5, verticalSpacing: 6) {
                        ForEach(Array(tokens.enumerated()), id: \.offset) { _, token in
                            VStack(alignment: .center, spacing: 2) {
                                Text(token.surface)
                                    .font(.system(size: 21, weight: isCurrent ? .bold : .regular))
                                if !token.reading.isEmpty {
                                    Text(token.reading)
                                        .font(.system(size: 12, weight: .medium))
                                        .opacity(0.76)
                                }
                            }
                        }
                    }
                } else if showRomaji, let fallback = romajiFallback {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(line.text)
                            .font(.system(size: 21, weight: isCurrent ? .bold : .regular))
                        Text(fallback)
                            .font(.system(size: 12.5, weight: .medium))
                            .opacity(0.76)
                    }
                } else {
                    Text(line.text)
                        .font(.system(size: 21, weight: isCurrent ? .bold : .regular))
                }
            }
            .foregroundStyle(textColor)
            .opacity(lineOpacity)
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .background {
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(
                    inSelection
                        ? palette.tint
                        : (hovered && line.time != nil ? palette.surfaceVariant.opacity(0.55) : Color.clear)
                )
        }
        .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        .onHover { hovered = $0 }
        .onTapGesture {
            if line.time != nil { onTap() }
        }
        .contextMenu {
            if line.time != nil {
                Button(L("lyric.menu.play_from"), action: onPlayFromHere)
                Button(L("lyric.menu.loop_line"), action: onLoopSingleLine)
                Button(L("lyric.menu.start_range"), action: onStartRangeFromHere)
            }
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.20), value: isCurrent)
        .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: inSelection)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(line.time != nil ? .isButton : [])
    }
}

private struct SplitVocalMixPill: View {
    let mix: Double
    let vocalSolo: Bool
    let hasAccompaniment: Bool
    let palette: Palette
    let onCycle: () -> Void
    let onOpenSheet: () -> Void

    @State private var leftHovered = false
    @State private var rightHovered = false

    private var vocalPercent: Int {
        hasAccompaniment ? VocalMixHelper.vocalPercent(fromMix: mix) : 100
    }

    private var effectiveSolo: Bool {
        hasAccompaniment && vocalSolo
    }

    private var label: String {
        VocalMixHelper.pillLabel(for: vocalPercent, vocalSolo: effectiveSolo)
    }

    private var bg: Color {
        if effectiveSolo || vocalPercent <= 0 { return palette.primary }
        if vocalPercent >= 100 { return palette.surfaceVariant }
        return palette.tint
    }

    private var fg: Color {
        if effectiveSolo || vocalPercent <= 0 { return palette.onPrimary }
        if vocalPercent >= 100 { return palette.ink }
        return palette.primary
    }

    private var divColor: Color {
        if effectiveSolo || vocalPercent <= 0 { return palette.onPrimary.opacity(0.32) }
        if vocalPercent >= 100 { return palette.outline }
        return palette.primary.opacity(0.26)
    }

    var body: some View {
        HStack(spacing: 0) {
            Button {
                if hasAccompaniment {
                    onCycle()
                } else {
                    onOpenSheet()
                }
            } label: {
                Text(label)
                    .font(.system(size: 12, weight: .bold))
                    .monospacedDigit()
                    .lineLimit(1)
                    .padding(.horizontal, 11)
                    .frame(maxHeight: .infinity)
                    .background(leftHovered ? palette.ink.opacity(palette.isDark ? 0.08 : 0.05) : Color.clear)
            }
            .buttonStyle(.plain)
            .onHover { leftHovered = $0 }
            .help(L("mix.pill.help"))
            .accessibilityLabel(L("mix.pill.a11y", label))

            Rectangle()
                .fill(divColor)
                .frame(width: 1, height: 16)

            Button(action: onOpenSheet) {
                Image(systemName: "slider.vertical.3")
                    .font(.system(size: 12, weight: .bold))
                    .frame(width: 32, height: 34)
                    .background(rightHovered ? palette.ink.opacity(palette.isDark ? 0.08 : 0.05) : Color.clear)
            }
            .buttonStyle(.plain)
            .onHover { rightHovered = $0 }
            .help(L("mix.tune.help"))
            .accessibilityLabel(L("mix.tune.help"))
        }
        .foregroundStyle(fg)
        .frame(height: 34)
        .background(bg, in: Capsule())
        .clipShape(Capsule())
    }
}

private struct PopoverSegmentButtonStyle: ButtonStyle {
    let palette: Palette
    let selected: Bool

    func makeBody(configuration: Configuration) -> some View {
        BodyView(configuration: configuration, palette: palette, selected: selected)
    }

    private struct BodyView: View {
        let configuration: Configuration
        let palette: Palette
        let selected: Bool
        @Environment(\.isEnabled) private var isEnabled
        @Environment(\.accessibilityReduceMotion) private var reduceMotion
        @State private var hovered = false

        var body: some View {
            configuration.label
                .font(.system(size: 13, weight: .bold))
                .foregroundStyle(selected ? palette.onPrimary : palette.ink)
                .frame(maxWidth: .infinity, minHeight: 36)
                .background(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(selected ? palette.primary : palette.surface)
                        .overlay {
                            if hovered && isEnabled {
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .fill(palette.ink.opacity(palette.isDark ? 0.08 : 0.05))
                            }
                        }
                )
                .opacity(isEnabled ? 1 : 0.45)
                .scaleEffect(configuration.isPressed && !reduceMotion ? 0.96 : 1.0)
                .animation(reduceMotion ? nil : .spring(response: 0.22, dampingFraction: 0.72), value: configuration.isPressed)
                .onHover { hovered = $0 }
        }
    }
}

private struct PopoverChipButtonStyle: ButtonStyle {
    let palette: Palette
    let selected: Bool
    var fixedWidth: CGFloat? = nil

    func makeBody(configuration: Configuration) -> some View {
        BodyView(configuration: configuration, palette: palette, selected: selected, fixedWidth: fixedWidth)
    }

    private struct BodyView: View {
        let configuration: Configuration
        let palette: Palette
        let selected: Bool
        let fixedWidth: CGFloat?
        @Environment(\.isEnabled) private var isEnabled
        @Environment(\.accessibilityReduceMotion) private var reduceMotion
        @State private var hovered = false

        var body: some View {
            configuration.label
                .font(.system(size: 12, weight: .bold, design: .monospaced))
                .foregroundStyle(selected ? palette.onPrimary : palette.secondary)
                .frame(maxWidth: fixedWidth == nil ? .infinity : fixedWidth, minHeight: 32)
                .frame(width: fixedWidth)
                .background(
                    RoundedRectangle(cornerRadius: 11, style: .continuous)
                        .fill(selected ? palette.primary : palette.surface)
                        .overlay {
                            if hovered && isEnabled {
                                RoundedRectangle(cornerRadius: 11, style: .continuous)
                                    .fill(palette.ink.opacity(palette.isDark ? 0.08 : 0.05))
                            }
                        }
                )
                .opacity(isEnabled ? 1 : 0.45)
                .scaleEffect(configuration.isPressed && !reduceMotion ? 0.96 : 1.0)
                .animation(reduceMotion ? nil : .spring(response: 0.22, dampingFraction: 0.72), value: configuration.isPressed)
                .onHover { hovered = $0 }
        }
    }
}

/// Detects user scroll-wheel/trackpad gestures over the lyrics stage without blocking scrolling.
private struct ScrollWheelObserver: NSViewRepresentable {
    let onScroll: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onScroll: onScroll)
    }

    func makeNSView(context: Context) -> ObserverView {
        let view = ObserverView()
        context.coordinator.attach(to: view)
        return view
    }

    func updateNSView(_ view: ObserverView, context: Context) {
        context.coordinator.onScroll = onScroll
    }

    static func dismantleNSView(_ view: ObserverView, coordinator: Coordinator) {
        coordinator.detach()
    }

    final class ObserverView: NSView {}

    @MainActor final class Coordinator {
        var onScroll: () -> Void
        private var monitor: Any?

        init(onScroll: @escaping () -> Void) {
            self.onScroll = onScroll
        }

        func attach(to view: NSView) {
            detach()
            monitor = NSEvent.addLocalMonitorForEvents(matching: .scrollWheel) { [weak view, weak self] event in
                guard let view, let self, event.window === view.window, view.window != nil else { return event }
                let pointInView = view.convert(event.locationInWindow, from: nil)
                if view.bounds.contains(pointInView) && (abs(event.scrollingDeltaY) > 0.5 || abs(event.deltaY) > 0.05) {
                    self.onScroll()
                }
                return event
            }
        }

        func detach() {
            if let monitor {
                NSEvent.removeMonitor(monitor)
                self.monitor = nil
            }
        }
    }
}
