import AVFoundation
import KareokeCore
import SwiftUI
import UIKit

struct DevicePairingSheetView: View {
    @Bindable var app: AppState
    let palette: Palette
    @Environment(\.dismiss) private var dismiss

    @State private var showingScanner = false
    @State private var manualCode = ""
    @State private var showManualInput = false

    private var client: DevicePairingClient { app.devicePairing }

    private var statusTitle: String {
        switch client.phase {
        case .connected: return L("pairing.status.connected")
        case .connecting: return L("pairing.status.connecting")
        case .reconnecting: return L("pairing.status.reconnecting")
        case .idle: return L("pairing.status.idle")
        }
    }

    private var badgeText: String {
        switch client.phase {
        case .connected: return L("pairing.badge.connected")
        case .connecting: return L("pairing.badge.connecting")
        case .reconnecting: return L("pairing.badge.reconnecting")
        case .idle: return L("pairing.badge.idle")
        }
    }

    private var detailMessage: String {
        if !client.message.isEmpty { return client.message }
        switch client.phase {
        case .idle: return L("pairing.desc.idle")
        case .connected: return L("pairing.desc.connected")
        case .reconnecting: return L("pairing.desc.reconnecting")
        case .connecting: return ""
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(L("pairing.title"))
                    .font(.system(size: 19, weight: .bold))
                    .foregroundStyle(palette.ink)
                Spacer()
                MorandiStatusBadge(
                    text: badgeText,
                    bg: client.phase == .connected ? palette.tint : palette.surfaceVariant,
                    fg: client.phase == .connected ? palette.primary : palette.secondary,
                    dot: client.phase == .connected ? palette.primary : palette.muted
                )
            }

            VStack(alignment: .leading, spacing: 6) {
                Text(statusTitle)
                    .font(.system(size: 15.5, weight: .bold))
                    .foregroundStyle(palette.ink)
                if !detailMessage.isEmpty {
                    Text(detailMessage)
                        .font(.system(size: 13.5))
                        .foregroundStyle(palette.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 20, style: .continuous))

            Button {
                Haptics.confirm()
                if client.phase == .connected {
                    client.sendLibrary()
                } else {
                    showingScanner = true
                }
            } label: {
                Text(client.phase == .connected ? L("pairing.send_all") : L("pairing.scan"))
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 48, fontSize: 15))
            .disabled(client.busy || client.phase == .connecting)

            if client.phase != .idle {
                Button {
                    Haptics.tick()
                    client.disconnect()
                } label: {
                    Text(L("pairing.disconnect"))
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .danger, height: 44, fontSize: 14))
                .disabled(client.busy)
            } else if showManualInput {
                HStack(spacing: 8) {
                    TextField(L("pairing.manual_placeholder"), text: $manualCode)
                        .font(.system(size: 16, weight: .semibold, design: .monospaced))
                        .foregroundStyle(palette.ink)
                        .keyboardType(.numberPad)
                        .submitLabel(.go)
                        .onSubmit {
                            Haptics.confirm()
                            client.connect(code: manualCode)
                        }
                        .padding(.horizontal, 12)
                        .frame(height: 40)
                        .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 12, style: .continuous))

                    Button(L("pairing.manual_connect")) {
                        Haptics.confirm()
                        client.connect(code: manualCode)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 40, horizontalPadding: 14, fontSize: 13))
                    .disabled(client.busy || client.phase != .idle || manualCode.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }

            HStack(spacing: 8) {
                Button {
                    dismiss()
                } label: {
                    Text(L("common.close"))
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 44, fontSize: 14))

                if client.phase == .idle && !showManualInput {
                    Button(L("pairing.manual_input")) {
                        showManualInput = true
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 44, horizontalPadding: 14, fontSize: 13))
                }
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .background(palette.bg)
        .presentationDetents([.height(client.phase != .idle || showManualInput ? 375 : 325)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
        .fullScreenCover(isPresented: $showingScanner) {
            QRScannerSheet(palette: palette) { code in
                showingScanner = false
                client.connect(code: code)
            } onFallbackManual: {
                showingScanner = false
                showManualInput = true
            }
        }
        .onChange(of: client.phase) { _, newPhase in
            if newPhase == .connected {
                showManualInput = false
                manualCode = ""
            }
        }
    }
}

private struct QRScannerSheet: View {
    let palette: Palette
    let onDetected: (String) -> Void
    let onFallbackManual: () -> Void
    @Environment(\.dismiss) private var dismiss

    @State private var permissionStatus: AVAuthorizationStatus = AVCaptureDevice.authorizationStatus(for: .video)
    @State private var cameraAvailable = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back) != nil

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            if cameraAvailable && permissionStatus == .authorized {
                CameraPreviewRepresentable(onDetected: onDetected)
                    .ignoresSafeArea()

                VStack {
                    Spacer()
                    RoundedRectangle(cornerRadius: 24, style: .continuous)
                        .strokeBorder(Color.white.opacity(0.85), lineWidth: 2.5)
                        .frame(width: 240, height: 240)
                    Text(L("pairing.scan_hint"))
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .background(.black.opacity(0.55), in: Capsule())
                        .padding(.top, 20)
                    Spacer()
                }
            } else {
                VStack(spacing: 16) {
                    Image(systemName: cameraAvailable ? "camera.fill" : "qrcode.viewfinder")
                        .font(.system(size: 42))
                        .foregroundStyle(palette.primary)

                    Text(!cameraAvailable ? L("pairing.no_camera") : L("pairing.cam_permission"))
                        .font(.system(size: 15, weight: .medium))
                        .foregroundStyle(.white)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 32)

                    if cameraAvailable && (permissionStatus == .denied || permissionStatus == .restricted) {
                        Button(L("pairing.open_settings")) {
                            if let url = URL(string: UIApplication.openSettingsURLString) {
                                UIApplication.shared.open(url)
                            }
                        }
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 44))
                    }

                    Button(L("pairing.manual_input")) {
                        onFallbackManual()
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 44))
                }
            }

            VStack {
                HStack {
                    Button {
                        dismiss()
                    } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundStyle(.white)
                            .frame(width: 40, height: 40)
                            .background(.black.opacity(0.55), in: Circle())
                    }
                    Spacer()
                }
                .padding(.horizontal, 20)
                .padding(.top, 16)
                Spacer()
            }
        }
        .task {
            cameraAvailable = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back) != nil
            if cameraAvailable && AVCaptureDevice.authorizationStatus(for: .video) == .notDetermined {
                _ = await AVCaptureDevice.requestAccess(for: .video)
            }
            permissionStatus = AVCaptureDevice.authorizationStatus(for: .video)
        }
    }
}

private struct CameraPreviewRepresentable: UIViewRepresentable {
    let onDetected: (String) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onDetected: onDetected)
    }

    func makeUIView(context: Context) -> PreviewView {
        let view = PreviewView()
        context.coordinator.start(in: view)
        return view
    }

    func updateUIView(_ uiView: PreviewView, context: Context) {}

    static func dismantleUIView(_ uiView: PreviewView, coordinator: Coordinator) {
        coordinator.stop()
    }

    final class PreviewView: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }

    final class Coordinator: NSObject, AVCaptureMetadataOutputObjectsDelegate {
        private let onDetected: (String) -> Void
        private let session = AVCaptureSession()
        private let sessionQueue = DispatchQueue(label: "io.github.ryotakx.kingofkge.ios.qr-scanner")
        private var finished = false

        init(onDetected: @escaping (String) -> Void) {
            self.onDetected = onDetected
        }

        func start(in view: PreviewView) {
            view.previewLayer.session = session
            view.previewLayer.videoGravity = .resizeAspectFill

            sessionQueue.async { [weak self] in
                guard let self,
                      let camera = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
                      let input = try? AVCaptureDeviceInput(device: camera),
                      self.session.canAddInput(input) else { return }
                self.session.addInput(input)
                let output = AVCaptureMetadataOutput()
                guard self.session.canAddOutput(output) else { return }
                self.session.addOutput(output)
                output.setMetadataObjectsDelegate(self, queue: .main)
                if output.availableMetadataObjectTypes.contains(.qr) {
                    output.metadataObjectTypes = [.qr]
                }
                self.session.startRunning()
            }
        }

        func stop() {
            sessionQueue.async { [weak self] in
                self?.session.stopRunning()
            }
        }

        func metadataOutput(_ output: AVCaptureMetadataOutput,
                            didOutput metadataObjects: [AVMetadataObject],
                            from connection: AVCaptureConnection) {
            guard !finished,
                  let readable = metadataObjects.first as? AVMetadataMachineReadableCodeObject,
                  let text = readable.stringValue,
                  text.hasPrefix("K2.") else { return }
            finished = true
            stop()
            Task { @MainActor in
                Haptics.confirm()
                onDetected(text)
            }
        }
    }
}
