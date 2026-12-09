import KareokeCore
import Network
import SwiftUI
import UIKit

struct TransferSheetView: View {
    @Bindable var app: AppState
    let palette: Palette
    @Environment(\.dismiss) private var dismiss

    private enum BadgeState { case starting, running, offline, error }

    @State private var server: BrowserTransferServer?
    @State private var badgeState: BadgeState = .starting
    @State private var statusText = ""
    @State private var urlText: String?
    @State private var progressText = ""
    @State private var logHistory = ""
    @State private var libraryChanged = false
    @State private var importedSongIDs: [String] = []
    @State private var pathMonitor: NWPathMonitor?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(L("transfer.title"))
                    .font(.system(size: 19, weight: .bold))
                    .foregroundStyle(palette.ink)
                Spacer()
                MorandiStatusBadge(
                    text: badgeLabel,
                    bg: badgeBackground,
                    fg: badgeForeground,
                    dot: badgeDot
                )
            }

            VStack(alignment: .leading, spacing: 10) {
                Text(statusText.isEmpty ? L("transfer.status.preparing") : statusText)
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
                    .fixedSize(horizontal: false, vertical: true)

                if let urlText {
                    Text(urlText)
                        .font(.system(size: 18, weight: .bold, design: .monospaced))
                        .foregroundStyle(palette.primary)
                        .textSelection(.enabled)

                    Button {
                        Haptics.tick()
                        UIPasteboard.general.string = urlText
                        app.showToast(L("transfer.url_copied"))
                    } label: {
                        Text(L("transfer.copy_url"))
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 44, fontSize: 14))
                }
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 20, style: .continuous))

            Text(progressText.isEmpty ? L("transfer.waiting_upload") : progressText)
                .font(.system(size: 13.5, weight: .bold))
                .foregroundStyle(palette.ink)
                .padding(.horizontal, 4)

            ScrollView {
                Text(logHistory.isEmpty ? L("transfer.log_placeholder") : logHistory)
                    .font(.system(size: 13))
                    .foregroundStyle(palette.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .textSelection(.enabled)
            }
            .frame(height: 125)
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(palette.surfaceVariant)
                    .overlay {
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .strokeBorder(palette.outline, lineWidth: 1)
                    }
            )

            Button {
                dismiss()
            } label: {
                Text(L("transfer.done_close"))
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 46, fontSize: 14))

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .background(palette.bg)
        .presentationDetents([.height(500)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
        .onAppear {
            startMonitor()
            startServer()
        }
        .onDisappear {
            pathMonitor?.cancel()
            pathMonitor = nil
            server?.stop()
            server = nil
            if libraryChanged {
                let ids = importedSongIDs
                libraryChanged = false
                importedSongIDs = []
                Task { await app.refreshAfterBrowserImport(importedSongIDs: ids) }
            }
        }
    }

    private var badgeLabel: String {
        switch badgeState {
        case .starting: return L("transfer.badge.starting")
        case .running: return L("transfer.badge.running")
        case .offline: return L("transfer.badge.offline")
        case .error: return L("transfer.badge.error")
        }
    }

    private var badgeBackground: Color {
        switch badgeState {
        case .running: return palette.tint
        case .error: return palette.dangerTint
        default: return palette.surfaceVariant
        }
    }

    private var badgeForeground: Color {
        switch badgeState {
        case .running: return palette.primary
        case .error: return palette.danger
        default: return palette.secondary
        }
    }

    private var badgeDot: Color {
        switch badgeState {
        case .running: return palette.primary
        case .error: return palette.danger
        default: return palette.muted
        }
    }

    private func startMonitor() {
        let monitor = NWPathMonitor(requiredInterfaceType: .wifi)
        monitor.pathUpdateHandler = { path in
            Task { @MainActor in
                if path.status == .satisfied && server == nil {
                    startServer()
                }
            }
        }
        monitor.start(queue: DispatchQueue(label: "io.github.ryotakx.kingofkge.ios.wifi-watch"))
        pathMonitor = monitor
    }

    private func startServer() {
        guard server == nil, let library = app.library else { return }
        let english = AppLanguage.shared.isEnglish
        do {
            let instance = try BrowserTransferServer(library: library, english: english) { event in
                Task { @MainActor in
                    if event.finished {
                        libraryChanged = true
                        importedSongIDs.append(contentsOf: event.importedSongIDs)
                        if !logHistory.isEmpty { logHistory += "\n" }
                        logHistory += event.message.trimmingCharacters(in: .whitespacesAndNewlines)
                        progressText = L("transfer.processed_next")
                    } else if event.message.hasPrefix(L("server.uploading")) {
                        progressText = L("transfer.receiving")
                    } else {
                        progressText = event.message
                    }
                }
            }
            server = instance
            urlText = instance.urlString
            badgeState = .running
            statusText = L("transfer.status.wifi_url")
            progressText = L("transfer.waiting_upload")
        } catch let err as LibraryError where err.message.contains("Wi-Fi") {
            badgeState = .offline
            statusText = L("transfer.status.connect_wifi")
            urlText = nil
            progressText = L("transfer.waiting_wifi")
        } catch {
            badgeState = .error
            statusText = L("transfer.status.error", error.localizedDescription)
            urlText = nil
            progressText = L("transfer.retry_hint")
        }
    }
}
