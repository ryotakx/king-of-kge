import AVFoundation
import Foundation
import Observation

private final class AudioRing: @unchecked Sendable {
    let pointer: OpaquePointer
    init() throws {
        guard let pointer = kAudioRingOpen() else { throw LibraryError("无法分配播放缓冲区。") }
        self.pointer = pointer
    }
    deinit { kAudioRingClose(pointer) }
}

private final class AudioSegment: @unchecked Sendable {
    let start: UInt64
    let end: UInt64
    let speed: Double
    let includesA: Bool
    let graph = AVAudioEngine()

    private let audio: OpaquePointer
    private let ring: AudioRing
    private let queue = DispatchQueue(label: "io.github.ryotakx.kingofkge.macos.audio", qos: .userInitiated)
    private var timer: DispatchSourceTimer?
    private var renderResult: Int32 = 0

    init(track: PlayableSong, practice: Practice, start: UInt64, end: UInt64) throws {
        self.start = start
        self.end = end
        speed = practice.speed
        includesA = practice.enabled && start <= practice.a
        ring = try AudioRing()
        var info = KAudioInfo()
        guard let opened = kAudioOpen(track.audio.path, &info) else { throw LibraryError("无法读取此曲目的音频。") }
        do {
            if let companion = track.accompaniment,
               !kAudioAttach(opened, companion.path) { throw LibraryError("无法读取此曲目的伴奏。") }
            kAudioSetMix(opened, Float(practice.mix))
            guard kAudioConfigure(opened, start, end, practice.pitch, practice.speed),
                  let format = AVAudioFormat(standardFormatWithSampleRate: Double(info.sampleRate), channels: 2) else {
                throw LibraryError("无法设置播放区间。")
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
        let worker = DispatchSource.makeTimerSource(queue: queue)
        renderResult = kAudioRingFill(ring.pointer, audio)
        guard renderResult != -2 else { throw LibraryError("读取音频数据失败。") }
        try graph.start()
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

    func attach(_ url: URL) {
        queue.async { [weak self] in
            guard let self else { return }
            _ = kAudioAttach(audio, url.path)
        }
    }

    var position: UInt64 {
        let frames = kAudioRingConsumed(ring.pointer)
        return min(end, start + UInt64(Double(frames) * speed))
    }
}

@MainActor @Observable final class Playback {
    private(set) var track: PlayableSong?
    private(set) var practice = Practice()
    private(set) var playing = false
    private(set) var waiting = false
    private(set) var completed = 0
    var failure: String?
    @ObservationIgnored private var segment: AudioSegment?
    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private var clock: Timer?
    @ObservationIgnored private var pending: Task<Void, Never>?

    var active: Bool { playing || waiting }

    func load(_ track: PlayableSong, autoplay: Bool) {
        stopSegment()
        self.track = track
        practice = track.song.practice
        completed = 0
        if autoplay { replay() }
    }

    func clear() {
        stopSegment()
        track = nil
        practice = Practice()
        completed = 0
    }

    func refresh(_ current: PlayableSong) {
        guard track?.song.id == current.song.id else { return }
        if let accompaniment = current.accompaniment, track?.accompaniment != accompaniment {
            segment?.attach(accompaniment)
        }
        track = current
    }

    func toggle() {
        if active { pause(); return }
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
        }
        if wasActive && practice.position < song.frames { play(from: practice.position) }
    }

    func pitch(_ value: Double) {
        practice.pitch = value
        updateSound()
    }

    func speed(_ value: Double) {
        practice.speed = value
        updateSound()
    }

    func mix(_ value: Double) {
        practice.mix = value
        segment?.setMix(value)
    }

    func setRange(a: UInt64, b: UInt64) {
        guard let song = track?.song, b <= song.frames, b > a, b - a >= UInt64(song.rate) / 2 else {
            failure = "A 点需早于 B 点，循环至少 0.5 秒。"
            return
        }
        let wasActive = active
        stopSegment()
        practice.a = a
        practice.b = b
        practice.enabled = true
        practice.position = practice.start(rate: song.rate)
        completed = 0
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

    private func updateSound() {
        guard let segment, playing else { return }
        play(from: segment.position, includesA: segment.includesA)
    }

    private func stopSegment() {
        generation = UUID()
        pending?.cancel()
        pending = nil
        clock?.invalidate()
        clock = nil
        segment?.graph.stop()
        segment = nil
        waiting = false
        playing = false
    }

    private func play(from frame: UInt64, includesA: Bool? = nil) {
        guard let track else { return }
        stopSegment()
        let end = practice.enabled ? practice.b : track.song.frames
        guard frame < end else { return }
        practice.position = frame
        let expected = generation
        do {
            let current = try AudioSegment(track: track, practice: practice, start: frame, end: end)
            segment = current
            try current.begin { [weak self, weak current] succeeded in
                guard let self, let current, self.generation == expected else { return }
                self.complete(current, succeeded: succeeded, includesA: includesA ?? current.includesA)
            }
            playing = true
            clock = Timer.scheduledTimer(withTimeInterval: 0.04, repeats: true) { [weak self, weak current] _ in
                Task { @MainActor in
                    guard let self, let current, self.generation == expected else { return }
                    self.practice.position = current.position
                }
            }
        } catch {
            stopSegment()
            failure = error.localizedDescription
        }
    }

    private func complete(_ current: AudioSegment, succeeded: Bool, includesA: Bool) {
        practice.position = succeeded ? current.end : current.position
        stopSegment()
        guard succeeded else { failure = "音频读取中断。"; return }
        guard practice.enabled, let song = track?.song else { return }
        if includesA { completed += 1 }
        guard practice.rounds == 0 || completed < practice.rounds else { return }
        if practice.gap == 0 { play(from: practice.start(rate: song.rate)); return }
        waiting = true
        let expected = generation
        pending = Task { [weak self] in
            guard let self else { return }
            try? await Task.sleep(for: .seconds(practice.gap))
            guard !Task.isCancelled, generation == expected else { return }
            play(from: practice.start(rate: song.rate))
        }
    }
}
