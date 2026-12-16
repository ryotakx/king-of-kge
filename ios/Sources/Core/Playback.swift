import AVFoundation
import Foundation
import KareokeCore
import MediaPlayer
import Observation

private final class AudioRing: @unchecked Sendable {
    let pointer: OpaquePointer
    init() throws {
        guard let pointer = kAudioRingOpen() else { throw LibraryError(LBG("err.playback.ring_open")) }
        self.pointer = pointer
    }
    deinit { kAudioRingClose(pointer) }
}

private final class AudioSegment: @unchecked Sendable {
    let start: UInt64
    let end: UInt64
    let includesA: Bool
    let graph = AVAudioEngine()

    private let audio: OpaquePointer
    private let ring: AudioRing
    private let queue = DispatchQueue(label: "io.github.ryotakx.kingofkge.ios.audio", qos: .userInitiated)
    private let stateLock = NSLock()
    private var anchorSource: UInt64
    private var anchorConsumed: UInt64 = 0
    private var anchorSpeed: Double
    private var timer: DispatchSourceTimer?
    private var renderResult: Int32 = 0

    init(track: PlayableSong, practice: Practice, start: UInt64, end: UInt64) throws {
        self.start = start
        self.end = end
        anchorSource = start
        anchorSpeed = practice.speed
        includesA = practice.enabled && start <= practice.a
        ring = try AudioRing()
        var info = KAudioInfo()
        guard let opened = kAudioOpen(track.audio.path, &info) else { throw LibraryError(LBG("err.playback.open_audio")) }
        do {
            if let companion = track.accompaniment,
               !kAudioAttach(opened, companion.path) { throw LibraryError(LBG("err.playback.open_accompaniment")) }
            kAudioSetMix(opened, Float(practice.mix))
            kAudioSetVocalSolo(opened, practice.vocalSolo)
            guard kAudioConfigure(opened, start, end, practice.pitch, practice.speed),
                  let format = AVAudioFormat(standardFormatWithSampleRate: Double(info.sampleRate), channels: 2) else {
                throw LibraryError(LBG("err.playback.configure"))
            }
            let buffer = ring
            let node = AVAudioSourceNode(format: format) { _, _, frames, buffers in
                kAudioRingConsume(buffer.pointer, buffers, frames)
                return noErr
            }
            graph.attach(node)
            graph.connect(node, to: graph.mainMixerNode, format: format)
        } catch {
            kAudioClose(opened)
            throw error
        }
        audio = opened
    }

    deinit {
        timer?.cancel()
        graph.stop()
        kAudioClose(audio)
    }

    func begin(onComplete: @escaping @MainActor (Bool) -> Void) throws {
        renderResult = kAudioRingFill(ring.pointer, audio)
        guard renderResult != -2 else { throw LibraryError(LBG("err.playback.read_data")) }
        try graph.start()
        let worker = DispatchSource.makeTimerSource(queue: queue)
        worker.schedule(deadline: .now(), repeating: .milliseconds(6), leeway: .milliseconds(2))
        worker.setEventHandler { [weak self] in
            guard let self else { return }
            if renderResult == 0 { renderResult = kAudioRingFill(ring.pointer, audio) }
            if renderResult < 0 && kAudioRingIsEmpty(ring.pointer) {
                self.timer?.cancel()
                let succeeded = renderResult == -1
                Task { @MainActor in onComplete(succeeded) }
            }
        }
        timer = worker
        worker.resume()
    }

    func setMix(_ mix: Double) {
        queue.async { [weak self] in
            guard let self else { return }
            kAudioSetMix(audio, Float(mix))
        }
    }

    func setVocalSolo(_ enabled: Bool) {
        queue.async { [weak self] in
            guard let self else { return }
            kAudioSetVocalSolo(audio, enabled)
        }
    }

    func setPitchAndSpeed(pitch: Double, speed: Double) -> Bool {
        guard kAudioSetPitchAndSpeed(audio, pitch, speed) else { return false }
        stateLock.lock()
        let consumed = kAudioRingConsumed(ring.pointer)
        let delta = consumed >= anchorConsumed ? consumed - anchorConsumed : 0
        anchorSource = min(end, anchorSource + UInt64(Double(delta) * anchorSpeed))
        anchorConsumed = consumed
        anchorSpeed = speed
        stateLock.unlock()
        return true
    }

    func attach(_ url: URL) {
        queue.async { [weak self] in
            guard let self else { return }
            _ = kAudioAttach(audio, url.path)
        }
    }

    var position: UInt64 {
        stateLock.lock()
        defer { stateLock.unlock() }
        let frames = kAudioRingConsumed(ring.pointer)
        let delta = frames >= anchorConsumed ? frames - anchorConsumed : 0
        return min(end, anchorSource + UInt64(Double(delta) * anchorSpeed))
    }
}

@MainActor @Observable final class Playback {
    private(set) var track: PlayableSong?
    private(set) var practice = Practice()
    private(set) var playing = false
    private(set) var waiting = false
    private(set) var completed = 0
    var endMode: PlaybackEndMode = PlaybackEndMode.load() {
        didSet {
            if oldValue != endMode {
                endMode.save()
            }
        }
    }
    var statusNotice: String?
    var failure: String?

    @ObservationIgnored var onSkipTrack: ((Int) -> Void)?
    @ObservationIgnored var onTrackCompleted: (() -> Void)?
    @ObservationIgnored private var segment: AudioSegment?
    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private var clock: Timer?
    @ObservationIgnored private var pending: Task<Void, Never>?
    @ObservationIgnored private var sessionConfigured = false
    @ObservationIgnored private var observersRegistered = false
    @ObservationIgnored private var pausedByInterruption = false
    @ObservationIgnored private var canSkipTracks = false
    @ObservationIgnored private var configObserver: NSObjectProtocol?

    var active: Bool { playing || waiting }

    init() {
        registerAudioObservers()
        setupRemoteCommands()
    }

    func load(_ track: PlayableSong, autoplay: Bool) {
        stopSegment()
        pausedByInterruption = false
        self.track = track
        practice = track.song.practice
        if track.accompaniment == nil {
            practice.mix = 0
            practice.vocalSolo = false
        }
        completed = 0
        updateNowPlaying()
        if autoplay { replay() }
    }

    func clear() {
        stopSegment()
        pausedByInterruption = false
        track = nil
        practice = Practice()
        completed = 0
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
    }

    func refresh(_ current: PlayableSong) {
        guard track?.song.id == current.song.id else { return }
        if let accompaniment = current.accompaniment, track?.accompaniment != accompaniment {
            segment?.attach(accompaniment)
            segment?.setMix(practice.mix)
            segment?.setVocalSolo(practice.vocalSolo)
        }
        track = current
    }

    func toggle() {
        if active {
            pause()
            return
        }
        guard let song = track?.song else { return }
        if practice.enabled && practice.position >= practice.b {
            replay()
        } else if practice.position >= song.frames {
            replay()
        } else {
            play(from: practice.position)
        }
    }

    func pause() {
        if let segment { practice.position = segment.position }
        stopSegment()
        pausedByInterruption = false
        updateNowPlaying()
    }

    func replay() {
        guard let song = track?.song else { return }
        completed = 0
        play(from: practice.enabled ? practice.start(rate: song.rate) : 0)
    }

    func seek(_ frame: UInt64) {
        guard let song = track?.song else { return }
        let wasActive = active
        stopSegment()
        practice.position = min(frame, song.frames)
        if practice.enabled && (frame < practice.start(rate: song.rate) || frame >= practice.b) {
            practice.enabled = false
            statusNotice = L("practice.status.loop_exited_seek")
        }
        updateNowPlaying()
        if wasActive && practice.position < song.frames {
            play(from: practice.position)
        }
    }

    func pitch(_ value: Double) {
        practice.pitch = value
        if let segment, playing, !segment.setPitchAndSpeed(pitch: practice.pitch, speed: practice.speed) {
            restartSegment()
        }
    }

    func speed(_ value: Double) {
        practice.speed = value
        if let segment, playing, !segment.setPitchAndSpeed(pitch: practice.pitch, speed: practice.speed) {
            restartSegment()
        }
        updateNowPlaying()
    }

    func mix(_ value: Double) {
        guard track?.accompaniment != nil else { return }
        practice.mix = value
        segment?.setMix(value)
    }

    func vocalSolo(_ enabled: Bool) {
        guard track?.accompaniment != nil else { return }
        practice.vocalSolo = enabled
        segment?.setVocalSolo(enabled)
    }

    func setCanSkipTracks(_ enabled: Bool) {
        canSkipTracks = enabled
        let center = MPRemoteCommandCenter.shared()
        center.previousTrackCommand.isEnabled = enabled
        center.nextTrackCommand.isEnabled = enabled
    }

    func setRange(a: UInt64, b: UInt64) {
        guard let song = track?.song, b <= song.frames, b > a, b - a >= UInt64(song.rate) / 2 else {
            failure = L("loop.hint.invalid_apply")
            return
        }
        let wasActive = active
        stopSegment()
        practice.a = a
        practice.b = b
        practice.enabled = true
        practice.position = practice.start(rate: song.rate)
        completed = 0
        updateNowPlaying()
        if wasActive { play(from: practice.position) }
    }

    func updateMarkers(a: UInt64, b: UInt64) {
        guard let song = track?.song else { return }
        let clampedA = min(a, song.frames)
        let clampedB = min(b, song.frames)
        let minSpan = UInt64(song.rate) / 2
        if practice.enabled && clampedB > clampedA && clampedB - clampedA >= minSpan {
            setRange(a: clampedA, b: clampedB)
            return
        }
        practice.a = clampedA
        practice.b = clampedB
        if practice.enabled {
            let wasActive = active
            pause()
            practice.enabled = false
            completed = 0
            if wasActive { play(from: practice.position) }
        }
    }

    @discardableResult
    func toggleLoop() -> Bool {
        if practice.enabled {
            disableLoop()
            statusNotice = L("practice.status.loop_exited")
            return true
        }
        guard let song = track?.song else { return false }
        let minSpan = UInt64(song.rate) / 2
        guard practice.b <= song.frames, practice.b > practice.a, practice.b - practice.a >= minSpan else {
            return false
        }
        setRange(a: practice.a, b: practice.b)
        return true
    }

    func configureLoop(lead: Double, gap: Double, rounds: Int) {
        practice.lead = lead
        practice.gap = gap
        practice.rounds = rounds
    }

    func disableLoop() {
        let wasActive = active
        pause()
        practice.enabled = false
        completed = 0
        if wasActive { play(from: practice.position) }
    }

    private func restartSegment() {
        guard let segment, playing else { return }
        play(from: segment.position, includesA: segment.includesA)
    }

    private func stopSegment() {
        generation = UUID()
        pending?.cancel()
        pending = nil
        clock?.invalidate()
        clock = nil
        if let configObserver {
            NotificationCenter.default.removeObserver(configObserver)
            self.configObserver = nil
        }
        segment?.graph.stop()
        segment = nil
        waiting = false
        playing = false
    }

    private func activateAudioSession() {
        let session = AVAudioSession.sharedInstance()
        do {
            if !sessionConfigured {
                try session.setCategory(.playback, mode: .default, options: [])
                sessionConfigured = true
            }
            try session.setActive(true)
        } catch {
            // Keep trying playback even if simulator audio session reports benign status.
        }
    }

    private func play(from frame: UInt64, includesA: Bool? = nil) {
        guard let track else { return }
        stopSegment()
        activateAudioSession()
        let end = practice.enabled ? practice.b : track.song.frames
        guard frame < end else { return }
        practice.position = frame
        let expected = generation
        do {
            let current = try AudioSegment(track: track, practice: practice, start: frame, end: end)
            segment = current
            configObserver = NotificationCenter.default.addObserver(
                forName: .AVAudioEngineConfigurationChange,
                object: current.graph,
                queue: .main
            ) { [weak self, weak current] _ in
                Task { @MainActor in
                    guard let self, let current, self.playing, self.segment === current else { return }
                    self.restartSegment()
                }
            }
            try current.begin { [weak self, weak current] succeeded in
                guard let self, let current, self.generation == expected else { return }
                self.complete(current, succeeded: succeeded, includesA: includesA ?? current.includesA)
            }
            playing = true
            updateNowPlaying()
            clock = Timer.scheduledTimer(withTimeInterval: 0.04, repeats: true) { [weak self, weak current] _ in
                Task { @MainActor in
                    guard let self, let current, self.generation == expected else { return }
                    self.practice.position = current.position
                }
            }
        } catch {
            stopSegment()
            failure = error.localizedDescription
            updateNowPlaying()
        }
    }

    private func complete(_ current: AudioSegment, succeeded: Bool, includesA: Bool) {
        practice.position = succeeded ? current.end : current.position
        stopSegment()
        guard succeeded else {
            failure = L("playback.err.interrupted")
            updateNowPlaying()
            return
        }
        guard practice.enabled, let song = track?.song else {
            switch endMode {
            case .stop:
                statusNotice = L("practice.status.playback_complete")
                updateNowPlaying()
            case .repeatOne:
                play(from: 0)
            case .sequence:
                updateNowPlaying()
                onTrackCompleted?()
            }
            return
        }
        if includesA { completed += 1 }
        guard practice.rounds == 0 || completed < practice.rounds else {
            updateNowPlaying()
            return
        }
        if practice.gap == 0 {
            play(from: practice.start(rate: song.rate))
            return
        }
        waiting = true
        updateNowPlaying()
        let expected = generation
        pending = Task { [weak self] in
            guard let self else { return }
            try? await Task.sleep(for: .seconds(practice.gap))
            guard !Task.isCancelled, generation == expected else { return }
            play(from: practice.start(rate: song.rate))
        }
    }

    private func registerAudioObservers() {
        guard !observersRegistered else { return }
        observersRegistered = true
        let center = NotificationCenter.default
        center.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: AVAudioSession.sharedInstance(),
            queue: .main
        ) { [weak self] note in
            guard let info = note.userInfo,
                  let rawType = info[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: rawType) else { return }
            let optionsRaw = info[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            Task { @MainActor in
                guard let self else { return }
                switch type {
                case .began:
                    if self.active {
                        self.pause()
                        self.pausedByInterruption = true
                        self.statusNotice = L("playback.audio_interrupted")
                    }
                case .ended:
                    let options = AVAudioSession.InterruptionOptions(rawValue: optionsRaw)
                    if self.pausedByInterruption && options.contains(.shouldResume) {
                        self.pausedByInterruption = false
                        self.toggle()
                    } else {
                        self.pausedByInterruption = false
                    }
                @unknown default:
                    break
                }
            }
        }

        center.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: AVAudioSession.sharedInstance(),
            queue: .main
        ) { [weak self] note in
            guard let info = note.userInfo,
                  let rawReason = info[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  let reason = AVAudioSession.RouteChangeReason(rawValue: rawReason) else { return }
            Task { @MainActor in
                guard let self else { return }
                if reason == .oldDeviceUnavailable && self.active {
                    self.pause()
                    self.statusNotice = L("playback.route_disconnected")
                } else if reason == .newDeviceAvailable && self.playing {
                    // Rebuild graph on route sample rate change to keep pitch/timing clean.
                    self.restartSegment()
                }
            }
        }
    }

    private func setupRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.isEnabled = true
        center.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                guard let self, self.track != nil, !self.active else { return }
                self.toggle()
            }
            return .success
        }
        center.pauseCommand.isEnabled = true
        center.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                guard let self, self.active else { return }
                self.pause()
            }
            return .success
        }
        center.togglePlayPauseCommand.isEnabled = true
        center.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                guard let self, self.track != nil else { return }
                self.toggle()
            }
            return .success
        }
        center.changePlaybackPositionCommand.isEnabled = true
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let posEvent = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            Task { @MainActor in
                guard let self, let song = self.track?.song else { return }
                let targetFrame = UInt64(max(0, posEvent.positionTime) * Double(max(1, song.rate)))
                self.seek(targetFrame)
            }
            return .success
        }
        center.previousTrackCommand.isEnabled = canSkipTracks
        center.previousTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                self?.onSkipTrack?(-1)
            }
            return .success
        }
        center.nextTrackCommand.isEnabled = canSkipTracks
        center.nextTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                self?.onSkipTrack?(1)
            }
            return .success
        }
    }

    private func updateNowPlaying() {
        guard let song = track?.song else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        let rate = Double(max(1, song.rate))
        let elapsed = Double(practice.position) / rate
        let duration = Double(song.frames) / rate
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: song.title,
            MPMediaItemPropertyArtist: song.artist.isEmpty ? L("playback.artist_label") : song.artist,
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: elapsed,
            MPNowPlayingInfoPropertyPlaybackRate: playing ? practice.speed : 0.0
        ]
        info[MPNowPlayingInfoPropertyDefaultPlaybackRate] = practice.speed
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }
}
