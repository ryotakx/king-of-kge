import Foundation
import KareokeCore

extension Song {
    var info: KAudioInfo { KAudioInfo(sampleRate: rate, channels: channels, frames: frames) }
}

final class CancellationFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var cancelled = false

    var isCancelled: Bool {
        lock.lock()
        defer { lock.unlock() }
        return cancelled
    }

    func cancel() {
        lock.lock()
        cancelled = true
        lock.unlock()
    }
}

private final class AccompanimentProgress {
    let update: (Double) -> Void
    let cancelFlag: CancellationFlag?

    init(_ update: @escaping (Double) -> Void, cancelFlag: CancellationFlag? = nil) {
        self.update = update
        self.cancelFlag = cancelFlag
    }
}

private let separationQueue = DispatchQueue(label: "io.github.ryotakx.kingofkge.macos.separation", qos: .utility)

func generateAccompaniment(
    _ track: PlayableSong,
    at output: URL,
    cancelFlag: CancellationFlag? = nil,
    update: @escaping (Double) -> Void
) throws {
    guard let model = Bundle.main.url(forResource: "htdemucs", withExtension: "onnx"),
          let runtime = Bundle.main.privateFrameworksURL?.appendingPathComponent("libonnxruntime.dylib"),
          FileManager.default.fileExists(atPath: runtime.path) else {
        throw LibraryError(LBG("err.accomp.missing_model_mac"))
    }
    let progress = AccompanimentProgress(update, cancelFlag: cancelFlag)
    var message = [CChar](repeating: 0, count: 512)
    let success = withExtendedLifetime(progress) {
        kAudioGenerateAccompaniment(
            runtime.path,
            model.path,
            track.audio.path,
            output.path,
            { completed, total, raw in
                guard let raw else { return true }
                let holder = Unmanaged<AccompanimentProgress>.fromOpaque(raw).takeUnretainedValue()
                if holder.cancelFlag?.isCancelled == true || Task<Never, Never>.isCancelled {
                    return false
                }
                if total > 0 {
                    holder.update(min(0.99, Double(completed) / Double(total)))
                }
                return true
            },
            Unmanaged.passUnretained(progress).toOpaque(),
            &message,
            UInt32(message.count)
        )
    }
    if cancelFlag?.isCancelled == true {
        throw CancellationError()
    }
    try Task.checkCancellation()
    if !success {
        throw LibraryError(LBG("err.accomp.failed", String(cString: message)))
    }
}

func generateAccompanimentAsync(
    _ track: PlayableSong,
    at output: URL,
    update: @escaping @Sendable (Double) -> Void
) async throws {
    let flag = CancellationFlag()
    try await withTaskCancellationHandler {
        try await withCheckedThrowingContinuation { continuation in
            separationQueue.async {
                do {
                    try generateAccompaniment(track, at: output, cancelFlag: flag, update: update)
                    continuation.resume()
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    } onCancel: {
        flag.cancel()
    }
}
