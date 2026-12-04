import SwiftUI
import UIKit

/// Semantic Morandi color tokens across 6 themes x (light, dark) modes, aligned with Android ThemePalette.
struct Palette: Equatable {
    static let names = ["forest", "ocean", "iris", "amber", "rose", "slate"]

    let name: String
    let isDark: Bool
    let bg: Color
    let surface: Color
    let surfaceVariant: Color
    let surfaceElevated: Color
    let tint: Color
    let primary: Color
    let onPrimary: Color
    let ink: Color
    let secondary: Color
    let muted: Color
    let outline: Color
    let danger: Color
    let dangerTint: Color
    let swatchAccent: Color

    var pill: Color { surfaceVariant }

    static func isDark(appearance: String, scheme: ColorScheme) -> Bool {
        if appearance == "dark" { return true }
        if appearance == "light" { return false }
        return scheme == .dark
    }

    init(_ name: String, dark: Bool) {
        let resolvedName = Self.names.contains(name) ? name : "forest"
        self.name = resolvedName
        self.isDark = dark

        // bg, surface, surfaceVariant, surfaceElevated, surfaceAccentTint,
        // primary, onPrimary, ink, inkSecondary, inkMuted, outlineSubtle, danger, dangerTint
        let light: [[UInt32]] = [
            [0xF7F7F2, 0xFFFFFF, 0xECF0E8, 0xFFFFFF, 0xE2EFE8, 0x286B50, 0xFFFFFF, 0x1F2622, 0x58635B, 0x859188, 0xDCE3DA, 0xB34039, 0xF7E5E4],
            [0xF3F7FB, 0xFFFFFF, 0xE7EFF6, 0xFFFFFF, 0xDFECF5, 0x315F85, 0xFFFFFF, 0x1E252B, 0x576470, 0x83919D, 0xD8E3EC, 0xB34039, 0xF7E5E4],
            [0xF8F5FB, 0xFFFFFF, 0xEFEAF5, 0xFFFFFF, 0xEBE2F4, 0x72538A, 0xFFFFFF, 0x25202A, 0x62596B, 0x8E8498, 0xE2D9EC, 0xB34039, 0xF7E5E4],
            [0xFBF7F0, 0xFFFFFF, 0xF3EBD9, 0xFFFFFF, 0xF2E5C9, 0x805A23, 0xFFFFFF, 0x2B231E, 0x6A5B52, 0x98887D, 0xE9DDD0, 0xB34039, 0xF7E5E4],
            [0xFDF7F7, 0xFFFFFF, 0xF5E9E8, 0xFFFFFF, 0xF3E2E3, 0x9B485E, 0xFFFFFF, 0x2C2022, 0x6D5A5D, 0x9A8588, 0xECDCDE, 0xB34039, 0xF7E5E4],
            [0xF7F7F6, 0xFFFFFF, 0xECEEED, 0xFFFFFF, 0xE5E8E6, 0x52565D, 0xFFFFFF, 0x202221, 0x5D615F, 0x8A8E8C, 0xDFE2E0, 0xB34039, 0xF7E5E4]
        ]
        let night: [[UInt32]] = [
            [0x111513, 0x1B221E, 0x242D28, 0x202824, 0x1F352B, 0x72C69B, 0x0C2117, 0xEAEFEA, 0xA4B0A7, 0x6E7B72, 0x2C3630, 0xE27A72, 0x3A2322],
            [0x111519, 0x1B2229, 0x242D36, 0x212931, 0x1F3140, 0x7DB4DE, 0x0D1E2B, 0xEAF0F5, 0xA2B0BC, 0x6E7D8A, 0x2C3640, 0xE27A72, 0x3A2322],
            [0x151218, 0x201B25, 0x2B2432, 0x27212E, 0x32263D, 0xB59BD1, 0x1C1324, 0xF0ECF4, 0xB1A6BC, 0x7D7389, 0x372F40, 0xE27A72, 0x3A2322],
            [0x181411, 0x241E19, 0x302821, 0x2B241E, 0x3A3020, 0xD2AC68, 0x24150D, 0xF4EEE8, 0xB9ABA0, 0x86786D, 0x3D332B, 0xE27A72, 0x3A2322],
            [0x181314, 0x241C1D, 0x302527, 0x2B2123, 0x3C272B, 0xE49BAB, 0x2B1216, 0xF5ECEE, 0xBBA8AB, 0x887578, 0x3E3033, 0xE27A72, 0x3A2322],
            [0x141514, 0x1E201F, 0x282B2A, 0x232625, 0x2F3331, 0xB7BBC3, 0x171A18, 0xEEEEEE, 0xA9AEAB, 0x747976, 0x343836, 0xE27A72, 0x3A2322]
        ]

        let idx = Self.names.firstIndex(of: resolvedName) ?? 0
        let raw = (dark ? night : light)[idx]
        let tokens = raw.map { Self.color($0) }
        bg = tokens[0]
        surface = tokens[1]
        surfaceVariant = tokens[2]
        surfaceElevated = tokens[3]
        tint = tokens[4]
        primary = tokens[5]
        onPrimary = tokens[6]
        ink = tokens[7]
        secondary = tokens[8]
        muted = tokens[9]
        outline = tokens[10]
        danger = tokens[11]
        dangerTint = tokens[12]
        swatchAccent = Self.color(light[idx][5])
    }

    private static func color(_ hex: UInt32) -> Color {
        Color(
            .sRGB,
            red: Double(hex >> 16) / 255.0,
            green: Double((hex >> 8) & 255) / 255.0,
            blue: Double(hex & 255) / 255.0,
            opacity: 1.0
        )
    }
}

@MainActor enum Haptics {
    static func tick() {
        UISelectionFeedbackGenerator().selectionChanged()
    }

    static func confirm() {
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
    }
}

func playbackTime(_ seconds: Double) -> String {
    let clamped = max(0, Int(seconds.isFinite ? seconds : 0))
    return String(format: "%02d:%02d", clamped / 60, clamped % 60)
}

func exactTime(_ frames: UInt64, rate: UInt32) -> String {
    let safeRate = max(1, Double(rate > 0 ? rate : 44_100))
    let millis = max(0, Int((Double(frames) * 1000.0 / safeRate).rounded()))
    let minutes = millis / 60_000
    let seconds = (millis % 60_000) / 1000
    let centis = (millis % 1000) / 10
    return String(format: "%02d:%02d.%02d", minutes, seconds, centis)
}

func formatBytes(_ bytes: Int64) -> String {
    ByteCountFormatter.string(fromByteCount: max(0, bytes), countStyle: .file)
}

@MainActor func pitchBadgeText(_ semitones: Double) -> String {
    let pitch = Int(semitones.rounded())
    if pitch == 0 { return L("pitch.original") }
    return pitch > 0 ? L("pitch.up.short", pitch) : L("pitch.down.short", -pitch)
}

@MainActor func pitchFullText(_ semitones: Double) -> String {
    let pitch = Int(semitones.rounded())
    if pitch == 0 { return L("pitch.original") }
    return pitch > 0 ? L("pitch.up.full", pitch) : L("pitch.down.full", -pitch)
}

@MainActor func trackTuningSummary(pitch: Double, speed: Double) -> String {
    let roundedPitch = Int(pitch.rounded())
    let speedChanged = abs(speed - 1.0) >= 0.005
    if roundedPitch == 0 && !speedChanged { return "" }
    var parts: [String] = []
    if roundedPitch != 0 {
        parts.append(pitchBadgeText(pitch))
    }
    if speedChanged {
        parts.append(String(format: "%.2f×", speed))
    }
    return parts.joined(separator: " · ")
}

enum VocalMixHelper {
    static let defaultHalfMicPercent = 30
    static let presets = [0, 15, 30, 50, 100]

    static func clampVocalPercent(_ value: Int) -> Int {
        min(100, max(0, value))
    }

    static func clampHalfMicPercent(_ value: Int) -> Int {
        min(99, max(1, value))
    }

    static func vocalPercent(fromMix mix: Double) -> Int {
        clampVocalPercent(Int(((1.0 - min(1.0, max(0.0, mix))) * 100.0).rounded()))
    }

    static func mix(fromVocalPercent vocalPercent: Int) -> Double {
        1.0 - Double(clampVocalPercent(vocalPercent)) / 100.0
    }

    static func modeIndex(for vocalPercent: Int) -> Int {
        if vocalPercent >= 100 { return 0 }
        if vocalPercent <= 0 { return 2 }
        return 1
    }

    @MainActor static func pillLabel(for vocalPercent: Int) -> String {
        if vocalPercent >= 100 { return L("mix.original") }
        if vocalPercent <= 0 { return L("mix.pure") }
        return L("mix.half_fmt", vocalPercent)
    }

    @MainActor static func readoutLabel(for vocalPercent: Int) -> String {
        let clamped = clampVocalPercent(vocalPercent)
        return L("mix.readout.fmt", clamped, 100 - clamped)
    }

    @MainActor static func miniPlayerBadge(for vocalPercent: Int) -> String {
        if vocalPercent >= 100 { return "" }
        if vocalPercent <= 0 { return L("mix.pure") }
        return L("mix.half_fmt", vocalPercent)
    }
}

enum TonalVariant {
    case prominent
    case tint
    case neutral
    case danger
}

struct SpringPressButtonStyle: ButtonStyle {
    var scale: CGFloat = 0.965
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed && !reduceMotion ? scale : 1.0)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.72), value: configuration.isPressed)
    }
}

struct TonalCapsuleButtonStyle: ButtonStyle {
    let palette: Palette
    var variant: TonalVariant = .tint
    var height: CGFloat = 44
    var horizontalPadding: CGFloat = 16
    var fontSize: CGFloat = 14
    var fullWidth = false

    func makeBody(configuration: Configuration) -> some View {
        BodyView(
            configuration: configuration,
            palette: palette,
            variant: variant,
            height: height,
            horizontalPadding: horizontalPadding,
            fontSize: fontSize,
            fullWidth: fullWidth
        )
    }

    private struct BodyView: View {
        let configuration: Configuration
        let palette: Palette
        let variant: TonalVariant
        let height: CGFloat
        let horizontalPadding: CGFloat
        let fontSize: CGFloat
        let fullWidth: Bool
        @Environment(\.isEnabled) private var isEnabled
        @Environment(\.accessibilityReduceMotion) private var reduceMotion

        private var fg: Color {
            switch variant {
            case .prominent: return palette.onPrimary
            case .tint: return palette.primary
            case .neutral: return palette.ink
            case .danger: return palette.danger
            }
        }

        private var bg: Color {
            switch variant {
            case .prominent: return palette.primary
            case .tint: return palette.tint
            case .neutral: return palette.surfaceVariant
            case .danger: return palette.dangerTint
            }
        }

        var body: some View {
            configuration.label
                .font(.system(size: fontSize, weight: .bold))
                .lineLimit(1)
                .minimumScaleFactor(0.85)
                .padding(.horizontal, horizontalPadding)
                .frame(maxWidth: fullWidth ? .infinity : nil)
                .frame(minHeight: height)
                .foregroundStyle(fg)
                .background(Capsule().fill(bg))
                .opacity(isEnabled ? (configuration.isPressed ? 0.85 : 1.0) : 0.45)
                .scaleEffect(configuration.isPressed && !reduceMotion ? 0.965 : 1.0)
                .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.72), value: configuration.isPressed)
        }
    }
}

struct TonalIconButtonStyle: ButtonStyle {
    let palette: Palette
    var size: CGFloat = 44
    var width: CGFloat? = nil
    var cornerRadius: CGFloat? = nil
    var active = false
    var prominent = false

    func makeBody(configuration: Configuration) -> some View {
        BodyView(
            configuration: configuration,
            palette: palette,
            size: size,
            width: width ?? size,
            cornerRadius: cornerRadius ?? (size / 2),
            active: active,
            prominent: prominent
        )
    }

    private struct BodyView: View {
        let configuration: Configuration
        let palette: Palette
        let size: CGFloat
        let width: CGFloat
        let cornerRadius: CGFloat
        let active: Bool
        let prominent: Bool
        @Environment(\.isEnabled) private var isEnabled
        @Environment(\.accessibilityReduceMotion) private var reduceMotion

        var body: some View {
            let bg = prominent ? palette.primary : (active ? palette.tint : palette.surfaceVariant)
            let fg = prominent ? palette.onPrimary : (active ? palette.primary : palette.ink)
            configuration.label
                .foregroundStyle(fg)
                .frame(width: width, height: size)
                .background(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous).fill(bg))
                .opacity(isEnabled ? (configuration.isPressed ? 0.84 : 1.0) : 0.45)
                .scaleEffect(configuration.isPressed && !reduceMotion ? 0.94 : 1.0)
                .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.72), value: configuration.isPressed)
        }
    }
}

/// Sliding segmented pill control matching Android SegmentedPillView.
struct SegmentedPillControl<Selection: Hashable>: View {
    struct Item: Identifiable {
        let id: Selection
        let title: String
    }

    let items: [Item]
    @Binding var selection: Selection
    let palette: Palette
    var primaryIndicator = true
    var height: CGFloat = 40

    @Namespace private var indicatorSpace
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: 2) {
            ForEach(items) { item in
                let selected = selection == item.id
                Button {
                    Haptics.tick()
                    if selection != item.id {
                        withAnimation(reduceMotion ? nil : .spring(response: 0.30, dampingFraction: 0.82)) {
                            selection = item.id
                        }
                    } else if items.count == 2, let other = items.first(where: { $0.id != item.id }) {
                        withAnimation(reduceMotion ? nil : .spring(response: 0.30, dampingFraction: 0.82)) {
                            selection = other.id
                        }
                    }
                } label: {
                    Text(item.title)
                        .font(.system(size: 13.5, weight: .bold))
                        .lineLimit(1)
                        .foregroundStyle(
                            selected
                                ? (primaryIndicator ? palette.onPrimary : palette.ink)
                                : palette.secondary
                        )
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background {
                            if selected {
                                Capsule()
                                    .fill(primaryIndicator ? palette.primary : palette.surface)
                                    .matchedGeometryEffect(id: "pill-indicator", in: indicatorSpace)
                            }
                        }
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .padding(3)
        .frame(height: height)
        .background(palette.surfaceVariant, in: Capsule())
    }
}

/// Lightweight 3-bar audio activity indicator matching Android WaveformBarsView.
struct WaveformBarsView: View {
    let color: Color
    let playing: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30.0, paused: !playing || reduceMotion)) { timeline in
            let now = timeline.date.timeIntervalSinceReferenceDate
            HStack(alignment: .bottom, spacing: 2.5) {
                ForEach(0..<3, id: \.self) { index in
                    let level: CGFloat = {
                        if !playing || reduceMotion {
                            return index == 1 ? 0.56 : 0.34
                        }
                        let phase = (now / 0.17) + Double(index) * 1.45
                        return CGFloat(0.32 + 0.62 * (0.5 + 0.5 * sin(phase)))
                    }()
                    RoundedRectangle(cornerRadius: 1.6, style: .continuous)
                        .fill(color)
                        .frame(width: 3, height: max(3, 15 * level))
                }
            }
            .frame(width: 18, height: 16, alignment: .bottom)
        }
        .accessibilityHidden(true)
    }
}

/// FlClash-inspired grouped tonal card container.
struct MorandiCard<Content: View>: View {
    let palette: Palette
    var cornerRadius: CGFloat = 22
    var padding: CGFloat = 18
    var fill: Color? = nil
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            content()
        }
        .padding(padding)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .fill(fill ?? palette.surface)
                .overlay {
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .strokeBorder(palette.outline, lineWidth: 1)
                }
        )
    }
}

/// Smooth custom slider without system tick clutter, matching Android Material 3 / Morandi geometry.
struct MorandiSlider: View {
    @Binding var value: Double
    let range: ClosedRange<Double>
    var step: Double = 0.01
    let palette: Palette
    var onEditingChanged: ((Bool) -> Void)? = nil

    @State private var dragging = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var fraction: Double {
        let span = max(0.0001, range.upperBound - range.lowerBound)
        return min(1, max(0, (value - range.lowerBound) / span))
    }

    var body: some View {
        GeometryReader { area in
            let inset: CGFloat = 11
            let trackW = max(1, area.size.width - 2 * inset)
            let thumbX = inset + trackW * fraction
            let trackH: CGFloat = dragging ? 7 : 6
            let thumbD: CGFloat = dragging ? 22 : 18

            ZStack(alignment: .leading) {
                Capsule()
                    .fill(palette.outline)
                    .frame(width: trackW, height: trackH)
                    .offset(x: inset)

                Capsule()
                    .fill(palette.primary)
                    .frame(width: max(trackH, trackW * fraction), height: trackH)
                    .offset(x: inset)

                if dragging {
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
                            .frame(width: thumbD * 0.40, height: thumbD * 0.40)
                    }
                    .shadow(color: Color.black.opacity(palette.isDark ? 0.35 : 0.14), radius: 3, y: 1)
                    .position(x: thumbX, y: area.size.height / 2)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { event in
                        if !dragging {
                            dragging = true
                            onEditingChanged?(true)
                        }
                        let nextFraction = min(1, max(0, (event.location.x - inset) / trackW))
                        let raw = range.lowerBound + (range.upperBound - range.lowerBound) * nextFraction
                        let snapped = (raw / step).rounded() * step
                        value = min(range.upperBound, max(range.lowerBound, snapped))
                    }
                    .onEnded { _ in
                        dragging = false
                        onEditingChanged?(false)
                    }
            )
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.76), value: dragging)
        }
        .frame(height: 32)
        .accessibilityElement(children: .ignore)
        .accessibilityValue(String(format: "%.2f", value))
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: value = min(range.upperBound, value + step)
            case .decrement: value = max(range.lowerBound, value - step)
            @unknown default: break
            }
        }
    }
}

/// Press-and-hold repeating button (340ms initial delay, 90ms repeat interval) for ±0.05s AB fine-tuning.
struct RepeatNudgeButton: View {
    let label: String
    let palette: Palette
    let accessibilityText: String
    let action: () -> Void

    @State private var repeatTask: Task<Void, Never>?
    @State private var pressing = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Text(label)
            .font(.system(size: 12.5, weight: .bold, design: .monospaced))
            .foregroundStyle(palette.ink)
            .frame(maxWidth: .infinity, minHeight: 34)
            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(palette.surface))
            .scaleEffect(pressing && !reduceMotion ? 0.96 : 1.0)
            .animation(reduceMotion ? nil : .spring(response: 0.22, dampingFraction: 0.72), value: pressing)
            .contentShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in
                        guard !pressing else { return }
                        pressing = true
                        Haptics.tick()
                        action()
                        repeatTask?.cancel()
                        repeatTask = Task { @MainActor in
                            try? await Task.sleep(for: .milliseconds(340))
                            while !Task.isCancelled {
                                action()
                                try? await Task.sleep(for: .milliseconds(90))
                            }
                        }
                    }
                    .onEnded { _ in
                        pressing = false
                        repeatTask?.cancel()
                        repeatTask = nil
                    }
            )
            .onDisappear {
                pressing = false
                repeatTask?.cancel()
                repeatTask = nil
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(accessibilityText)
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { action() }
    }
}

/// Wrapping horizontal layout for phrase-aligned Japanese lyrics + romaji tokens.
struct WrappingFlowLayout: Layout {
    var horizontalSpacing: CGFloat = 4
    var verticalSpacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        var x: CGFloat = 0
        var y: CGFloat = 0
        var rowHeight: CGFloat = 0
        var totalWidth: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if x > 0 && x + size.width > maxWidth {
                totalWidth = max(totalWidth, x - horizontalSpacing)
                x = 0
                y += rowHeight + verticalSpacing
                rowHeight = 0
            }
            x += size.width + horizontalSpacing
            rowHeight = max(rowHeight, size.height)
        }
        totalWidth = max(totalWidth, max(0, x - horizontalSpacing))
        return CGSize(width: proposal.width ?? totalWidth, height: y + rowHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX
        var y = bounds.minY
        var rowHeight: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if x > bounds.minX && x + size.width > bounds.maxX {
                x = bounds.minX
                y += rowHeight + verticalSpacing
                rowHeight = 0
            }
            subview.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
            x += size.width + horizontalSpacing
            rowHeight = max(rowHeight, size.height)
        }
    }
}

/// Spring-animated Morandi capsule switch matching Android MaterialSwitch styling.
struct MorandiToggle: View {
    @Binding var isOn: Bool
    let palette: Palette
    var accessibilityLabel: String = ""

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Button {
            Haptics.tick()
            withAnimation(reduceMotion ? nil : .spring(response: 0.28, dampingFraction: 0.78)) {
                isOn.toggle()
            }
        } label: {
            ZStack(alignment: isOn ? .trailing : .leading) {
                Capsule()
                    .fill(isOn ? palette.primary : palette.surfaceVariant)
                    .frame(width: 48, height: 28)
                    .overlay {
                        Capsule()
                            .strokeBorder(isOn ? Color.clear : palette.outline, lineWidth: 1)
                    }

                Circle()
                    .fill(isOn ? palette.onPrimary : palette.muted)
                    .frame(width: 22, height: 22)
                    .shadow(color: .black.opacity(0.12), radius: 2, y: 1)
                    .padding(3)
            }
            .contentShape(Capsule())
        }
        .buttonStyle(SpringPressButtonStyle(scale: 0.94))
        .accessibilityLabel(accessibilityLabel)
        .accessibilityValue(isOn ? "On" : "Off")
        .accessibilityAddTraits(.isToggle)
    }
}

/// Three-segment proportional storage bar matching Android StorageBarView.
struct StorageBarView: View {
    let storage: LibraryStorage
    let palette: Palette

    var body: some View {
        GeometryReader { area in
            let width = max(1, area.size.width)
            let total = max(1, storage.total)
            let wOrig = storage.total > 0 ? width * (CGFloat(storage.original) / CGFloat(total)) : 0
            let wAcc = storage.total > 0 ? width * (CGFloat(storage.accompaniment) / CGFloat(total)) : 0
            let wCache = storage.total > 0 ? max(0, width - wOrig - wAcc) : 0

            ZStack(alignment: .leading) {
                Capsule().fill(palette.surfaceVariant)
                if storage.total > 0 {
                    HStack(spacing: 1.5) {
                        if wOrig > 0 {
                            Rectangle().fill(palette.primary).frame(width: wOrig)
                        }
                        if wAcc > 0 {
                            Rectangle().fill(palette.primary.opacity(0.50)).frame(width: wAcc)
                        }
                        if wCache > 0 {
                            Rectangle().fill(palette.muted).frame(width: wCache)
                        }
                    }
                    .clipShape(Capsule())
                }
            }
        }
        .frame(height: 10)
    }
}

/// Option row card inside bottom sheets matching Android ActionSheetHelper.
struct MorandiOptionCard: View {
    let icon: String
    let title: String
    var subtitle: String? = nil
    let palette: Palette
    var destructive = false
    var highlighted = false
    var disabled = false
    let action: () -> Void

    var body: some View {
        Button {
            Haptics.tick()
            action()
        } label: {
            HStack(spacing: 12) {
                Image(systemName: icon)
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(destructive ? palette.danger : palette.primary)
                    .frame(width: 24)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 15.5, weight: .bold))
                        .foregroundStyle(destructive ? palette.danger : (highlighted ? palette.primary : palette.ink))
                    if let subtitle, !subtitle.isEmpty {
                        Text(subtitle)
                            .font(.system(size: 12.5))
                            .foregroundStyle(palette.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                Spacer(minLength: 4)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 13)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(destructive ? palette.dangerTint : (highlighted ? palette.tint : palette.surfaceVariant))
            )
        }
        .buttonStyle(SpringPressButtonStyle())
        .disabled(disabled)
        .opacity(disabled ? 0.45 : 1)
    }
}

struct MorandiStatusBadge: View {
    let text: String
    let bg: Color
    let fg: Color
    let dot: Color

    var body: some View {
        HStack(spacing: 6) {
            Circle().fill(dot).frame(width: 7, height: 7)
            Text(text)
                .font(.system(size: 12, weight: .bold))
                .foregroundStyle(fg)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 5)
        .background(bg, in: Capsule())
    }
}
