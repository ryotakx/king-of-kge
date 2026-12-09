import AppKit
import CoreImage.CIFilterBuiltins
import KareokeCore
import SwiftUI

struct PairingPanel: View {
    let workspace: Workspace
    let palette: Palette
    @Environment(\.dismiss) private var dismiss
    @State private var copiedPin = false

    private var link: DeviceLink { workspace.deviceLink }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text(L("pairing.title"))
                    .font(.system(size: 21, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button(L("common.close")) { dismiss() }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 32, horizontalPadding: 14, fontSize: 13))
                    .keyboardShortcut(.cancelAction)
            }

            if let phone = link.phone {
                MorandiCard(palette: palette) {
                    HStack(spacing: 10) {
                        ZStack {
                            Circle()
                                .fill(link.connected ? palette.tint : palette.surfaceVariant)
                                .frame(width: 38, height: 38)
                            Image(systemName: link.connected ? "checkmark.circle.fill" : "wifi.slash")
                                .font(.system(size: 17, weight: .semibold))
                                .foregroundStyle(link.connected ? palette.primary : palette.secondary)
                        }
                        VStack(alignment: .leading, spacing: 3) {
                            Text(link.connected ? L("pairing.connected", phone) : L("pairing.reconnecting", phone))
                                .font(.system(size: 15, weight: .bold))
                                .foregroundStyle(palette.ink)
                            Text(link.connected ? L("pairing.desc.connected") : L("pairing.desc.reconnecting"))
                                .font(.system(size: 12.5))
                                .foregroundStyle(palette.secondary)
                        }
                    }
                }
            } else {
                MorandiCard(palette: palette) {
                    Text(L("pairing.desc.idle"))
                        .font(.system(size: 13))
                        .foregroundStyle(palette.secondary)

                    if let code = link.code, let image = qrImage(code) {
                        Image(decorative: image, scale: 1)
                            .interpolation(.none)
                            .resizable()
                            .frame(width: 210, height: 210)
                            .padding(14)
                            .background(.white, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .overlay {
                                RoundedRectangle(cornerRadius: 16, style: .continuous)
                                    .strokeBorder(palette.outline, lineWidth: 1)
                            }
                            .frame(maxWidth: .infinity)
                            .accessibilityLabel(L("pairing.qr.a11y"))

                        if let pin = link.pin {
                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(L("pairing.pin.label"))
                                        .font(.system(size: 11.5))
                                        .foregroundStyle(palette.secondary)
                                    Text("\(pin.prefix(3)) \(pin.dropFirst(3))")
                                        .font(.system(size: 22, weight: .bold, design: .monospaced))
                                        .tracking(2)
                                        .foregroundStyle(palette.ink)
                                        .monospacedDigit()
                                        .textSelection(.enabled)
                                }
                                Spacer()
                                Button(L(copiedPin ? "pairing.pin.copied" : "pairing.pin.copy")) {
                                    NSPasteboard.general.clearContents()
                                    NSPasteboard.general.setString(pin, forType: .string)
                                    copiedPin = true
                                    Task {
                                        try? await Task.sleep(for: .seconds(1.5))
                                        copiedPin = false
                                    }
                                }
                                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 32, horizontalPadding: 14, fontSize: 12.5))
                            }
                            .padding(.horizontal, 14)
                            .padding(.vertical, 10)
                            .background(palette.surfaceVariant.opacity(0.65), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        }
                    } else if link.preparing {
                        ProgressView()
                            .frame(maxWidth: .infinity, minHeight: 160)
                    } else {
                        Button(L("pairing.qr.retry")) { showPairing() }
                            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint))
                            .frame(maxWidth: .infinity)
                    }
                }
            }

            if !link.message.isEmpty {
                Text(link.message)
                    .font(.system(size: 12.5))
                    .foregroundStyle(palette.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if let p = link.progress {
                MorandiCard(palette: palette, padding: 14) {
                    HStack(spacing: 8) {
                        Text(L(p.sending ? "pairing.progress.sending" : "pairing.progress.receiving", p.songTitle, p.kindTitle))
                            .font(.system(size: 13, weight: .semibold))
                            .lineLimit(1)
                        Spacer()
                        Text(L("pairing.progress.songs_fmt", p.songIndex, p.songTotal))
                            .font(.system(size: 12.5, weight: .bold, design: .monospaced))
                            .foregroundStyle(palette.primary)
                            .monospacedDigit()
                    }
                    GeometryReader { area in
                        let fileFraction = p.byteTotal > 0 ? min(1.0, max(0.0, Double(p.byteDone) / Double(p.byteTotal))) : 0
                        let songProgress = (Double(max(0, p.songIndex - 1)) + fileFraction) / Double(max(1, p.songTotal))
                        Capsule()
                            .fill(palette.primary)
                            .frame(width: max(8, area.size.width * min(1.0, max(0.0, songProgress))))
                    }
                    .frame(height: 7)
                    .background(palette.surfaceVariant, in: Capsule())
                }
            }

            if !link.warnings.isEmpty {
                MorandiCard(palette: palette, padding: 12, fill: palette.surfaceVariant.opacity(0.65)) {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 4) {
                            ForEach(Array(link.warnings.enumerated()), id: \.offset) { _, warning in
                                Text(warning)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .font(.caption)
                    .foregroundStyle(palette.secondary)
                    .frame(maxHeight: 84)
                }
            }

            if link.phone != nil {
                HStack(spacing: 10) {
                    Button(L("pairing.disconnect")) { link.disconnect() }
                        .disabled(link.busy)
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .danger, height: 38, horizontalPadding: 16))
                    Spacer()
                    Button(L("pairing.send_all")) { link.sendLibrary() }
                        .disabled(!link.connected || link.busy || workspace.songs.isEmpty)
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 38, horizontalPadding: 18))
                }
            }
        }
        .padding(24)
        .frame(width: 470)
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .background(palette.bg)
        .presentationBackground(palette.bg)
        .onAppear { showPairing() }
        .onDisappear { link.hidePairing() }
    }

    private func showPairing() {
        link.showPairing(library: workspace.syncLibrary) { [weak workspace] in
            await workspace?.refreshAfterSync()
        }
    }

    private func qrImage(_ code: String) -> CGImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(code.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage else { return nil }
        return CIContext().createCGImage(output, from: output.extent)
    }
}
