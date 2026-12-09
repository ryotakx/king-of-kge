import Foundation

public func playbackTime(_ seconds: Double) -> String {
    let clamped = max(0, Int(seconds.isFinite ? seconds : 0))
    return String(format: "%02d:%02d", clamped / 60, clamped % 60)
}

public func exactTime(_ frames: UInt64, rate: UInt32) -> String {
    let safeRate = max(1, Double(rate > 0 ? rate : 44_100))
    let millis = max(0, Int((Double(frames) * 1000.0 / safeRate).rounded()))
    let minutes = millis / 60_000
    let seconds = (millis % 60_000) / 1000
    let centis = (millis % 1000) / 10
    return String(format: "%02d:%02d.%02d", minutes, seconds, centis)
}

public func formatBytes(_ bytes: Int64) -> String {
    ByteCountFormatter.string(fromByteCount: max(0, bytes), countStyle: .file)
}

@MainActor public func pitchBadgeText(_ semitones: Double) -> String {
    let pitch = Int(semitones.rounded())
    if pitch == 0 { return L("pitch.original") }
    return pitch > 0 ? L("pitch.up.short", pitch) : L("pitch.down.short", -pitch)
}

@MainActor public func pitchFullText(_ semitones: Double) -> String {
    let pitch = Int(semitones.rounded())
    if pitch == 0 { return L("pitch.original") }
    return pitch > 0 ? L("pitch.up.full", pitch) : L("pitch.down.full", -pitch)
}

@MainActor public func trackTuningSummary(pitch: Double, speed: Double) -> String {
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

public enum VocalMixHelper {
    public static let defaultHalfMicPercent = 30
    public static let presets = [0, 15, 30, 50, 100]

    public static func clampVocalPercent(_ value: Int) -> Int {
        min(100, max(0, value))
    }

    public static func clampHalfMicPercent(_ value: Int) -> Int {
        min(99, max(1, value))
    }

    public static func vocalPercent(fromMix mix: Double) -> Int {
        clampVocalPercent(Int(((1.0 - min(1.0, max(0.0, mix))) * 100.0).rounded()))
    }

    public static func mix(fromVocalPercent vocalPercent: Int) -> Double {
        1.0 - Double(clampVocalPercent(vocalPercent)) / 100.0
    }

    public static func modeIndex(for vocalPercent: Int, vocalSolo: Bool = false) -> Int {
        if vocalSolo { return 3 }
        if vocalPercent >= 100 { return 0 }
        if vocalPercent <= 0 { return 2 }
        return 1
    }

    public static func nextCycleState(
        vocalPercent: Int,
        vocalSolo: Bool,
        rememberedHalfMic: Int
    ) -> (vocalPercent: Int, vocalSolo: Bool) {
        switch modeIndex(for: vocalPercent, vocalSolo: vocalSolo) {
        case 0:
            return (clampHalfMicPercent(rememberedHalfMic), false)
        case 1:
            return (0, false)
        case 2:
            return (vocalPercent, true)
        default:
            return (100, false)
        }
    }

    @MainActor public static func pillLabel(for vocalPercent: Int, vocalSolo: Bool = false) -> String {
        if vocalSolo { return L("mix.vocal_solo") }
        if vocalPercent >= 100 { return L("mix.original") }
        if vocalPercent <= 0 { return L("mix.pure") }
        return L("mix.half_fmt", vocalPercent)
    }

    @MainActor public static func readoutLabel(for vocalPercent: Int, vocalSolo: Bool = false) -> String {
        if vocalSolo { return L("mix.readout.vocal_solo") }
        let clamped = clampVocalPercent(vocalPercent)
        return L("mix.readout.fmt", clamped, 100 - clamped)
    }

    @MainActor public static func miniPlayerBadge(for vocalPercent: Int, vocalSolo: Bool = false) -> String {
        if vocalSolo { return L("mix.vocal_solo") }
        if vocalPercent >= 100 { return "" }
        if vocalPercent <= 0 { return L("mix.pure") }
        return L("mix.half_fmt", vocalPercent)
    }
}
