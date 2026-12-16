import Foundation

public enum PlaybackEndMode: String, CaseIterable, Codable, Sendable {
    case stop
    case repeatOne
    case sequence

    public static let storageKey = "playback-end-mode"

    public var next: PlaybackEndMode {
        switch self {
        case .stop: return .repeatOne
        case .repeatOne: return .sequence
        case .sequence: return .stop
        }
    }

    public var symbolName: String {
        switch self {
        case .stop: return "stop.circle"
        case .repeatOne: return "repeat.1"
        case .sequence: return "repeat"
        }
    }

    @MainActor public var title: String {
        switch self {
        case .stop: return L("playback.end_mode.stop")
        case .repeatOne: return L("playback.end_mode.repeat_one")
        case .sequence: return L("playback.end_mode.sequence")
        }
    }

    public static func load(from defaults: UserDefaults = .standard) -> PlaybackEndMode {
        guard let raw = defaults.string(forKey: storageKey),
              let mode = PlaybackEndMode(rawValue: raw) else {
            return .stop
        }
        return mode
    }

    public func save(to defaults: UserDefaults = .standard) {
        defaults.set(rawValue, forKey: Self.storageKey)
    }
}

public struct KeepAwakeState: Equatable, Sendable {
    public enum Reason: String, Hashable, Sendable {
        case practicePlayback
        case deviceTransfer
    }

    public private(set) var activeReasons: Set<Reason> = []

    public init(activeReasons: Set<Reason> = []) {
        self.activeReasons = activeReasons
    }

    public var isActive: Bool {
        !activeReasons.isEmpty
    }

    @discardableResult
    public mutating func set(_ reason: Reason, active: Bool) -> Bool {
        if active {
            activeReasons.insert(reason)
        } else {
            activeReasons.remove(reason)
        }
        return isActive
    }
}
