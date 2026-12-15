import KareokeCore
import SwiftUI

struct SettingsTabView: View {
    @Bindable var app: AppState
    let palette: Palette
    @Binding var theme: String
    @Binding var appearance: String
    let bottomInset: CGFloat

    @State private var language = AppLanguage.shared
    @State private var showUpdateSheet = false
    @State private var confirmDeleteModel = false

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Text(L("settings.title"))
                        .font(.system(size: 28, weight: .bold))
                        .foregroundStyle(palette.ink)
                        .padding(.leading, 4)

                    appearanceCard
                    accompanimentCard
                        .id("accompaniment-model-card")
                    devicePairingCard
                    storageCard
                    languageCard
                    updateCard

                    Text(L("settings.version", L("app.name"), AppUpdater.currentVersion))
                        .font(.system(size: 12))
                        .foregroundStyle(palette.muted)
                        .frame(maxWidth: .infinity)
                        .padding(.top, 2)
                        .padding(.bottom, 8)
                }
                .padding(.horizontal, 18)
                .padding(.top, 12)
                .padding(.bottom, bottomInset)
            }
            .scrollIndicators(.hidden)
            .background(palette.bg)
            .onChange(of: app.scrollToModelSectionTrigger) { _, _ in
                withAnimation {
                    proxy.scrollTo("accompaniment-model-card", anchor: .top)
                }
            }
        }
        .sheet(isPresented: $showUpdateSheet) {
            UpdateSheetView(app: app, palette: palette)
        }
        .alert(L("model.delete.title"), isPresented: $confirmDeleteModel) {
            Button(L("common.cancel"), role: .cancel) {}
            Button(L("common.delete"), role: .destructive) {
                app.deleteLocalModel(.htDemucs)
                app.showToast(L("model.toast.deleted"))
            }
        } message: {
            Text(L("model.delete.message"))
        }
    }

    private var appearanceCard: some View {
        MorandiCard(palette: palette) {
            Text(L("settings.appearance"))
                .font(.system(size: 17, weight: .bold))
                .foregroundStyle(palette.ink)

            VStack(alignment: .leading, spacing: 8) {
                Text(L("settings.night_mode"))
                    .font(.system(size: 13))
                    .foregroundStyle(palette.secondary)

                SegmentedPillControl(
                    items: [
                        .init(id: "system", title: L("night.system")),
                        .init(id: "light", title: L("night.light")),
                        .init(id: "dark", title: L("night.dark"))
                    ],
                    selection: $appearance,
                    palette: palette,
                    primaryIndicator: true
                )
            }

            VStack(alignment: .leading, spacing: 8) {
                Text(L("settings.theme_color"))
                    .font(.system(size: 13))
                    .foregroundStyle(palette.secondary)

                HStack(spacing: 0) {
                    ForEach(Array(Palette.names.enumerated()), id: \.offset) { idx, name in
                        let swatch = Palette(name, dark: palette.isDark)
                        let selected = theme == name
                        Button {
                            Haptics.tick()
                            theme = name
                        } label: {
                            ZStack {
                                if selected {
                                    Circle()
                                        .strokeBorder(palette.primary, lineWidth: 2.5)
                                        .frame(width: 46, height: 46)
                                }
                                Circle()
                                    .fill(swatch.swatchAccent)
                                    .frame(width: 36, height: 36)
                                if selected {
                                    Image(systemName: "checkmark")
                                        .font(.system(size: 14, weight: .bold))
                                        .foregroundStyle(.white)
                                }
                            }
                            .frame(maxWidth: .infinity)
                            .frame(height: 50)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(SpringPressButtonStyle(scale: 0.92))
                        .accessibilityLabel(L(selected ? "settings.swatch.selected.cd" : "settings.swatch.cd", idx + 1))
                    }
                }
            }
        }
    }

    private var accompanimentCard: some View {
        let total = app.songs.count
        let completed = app.songs.filter { $0.accompaniment != nil }.count
        let activeSong = app.generating.flatMap { id in app.songs.first { $0.id == id } }
        let percent = Int((app.generationProgress * 100.0).rounded())
        let modelState = app.modelManager.state(for: .htDemucs)
        let modelReady = app.modelManager.hasAnyReadyModel

        return MorandiCard(palette: palette) {
            Text(L("settings.accompaniment"))
                .font(.system(size: 17, weight: .bold))
                .foregroundStyle(palette.ink)

            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text(L("model.ht.title"))
                        .font(.system(size: 15, weight: .bold))
                        .foregroundStyle(palette.ink)
                    Spacer()
                    Text(modelStatusLabel(for: modelState))
                        .font(.system(size: 11.5, weight: .bold))
                        .foregroundStyle(modelState.isReady || modelState.isBusy ? palette.primary : palette.secondary)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(
                            modelState.isReady || modelState.isBusy ? palette.tint : palette.surface,
                            in: Capsule()
                        )
                }

                switch modelState {
                case .downloading(let progress, let written, let expected):
                    let writtenStr = formatBytes(written)
                    Text(expected > 0
                         ? L("model.download.bytes_progress", writtenStr, formatBytes(expected))
                         : L("model.download.bytes_only", writtenStr))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                    ProgressView(value: progress)
                        .tint(palette.primary)
                        .background(palette.surface)
                    Button(L("model.action.cancel")) {
                        Haptics.tick()
                        app.modelManager.cancelDownload(.htDemucs)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 38, fontSize: 13.5, fullWidth: true))
                case .verifying:
                    Text(L("model.desc.verifying"))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                    ProgressView()
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Button(L("model.action.cancel")) {
                        Haptics.tick()
                        app.modelManager.cancelDownload(.htDemucs)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 38, fontSize: 13.5, fullWidth: true))
                case .ready:
                    Text(L("model.ht.desc"))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                    Button(L("model.action.delete")) {
                        Haptics.tick()
                        confirmDeleteModel = true
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 38, fontSize: 13.5, fullWidth: true))
                case .failed(let message):
                    Text(message)
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.danger)
                        .fixedSize(horizontal: false, vertical: true)
                    Button(L("model.action.download_ht")) {
                        Haptics.tick()
                        app.modelManager.download(.htDemucs)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 38, fontSize: 13.5, fullWidth: true))
                case .notDownloaded:
                    Text(L("model.ht.desc"))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                    Button(L("model.action.download_ht")) {
                        Haptics.tick()
                        app.modelManager.download(.htDemucs)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 38, fontSize: 13.5, fullWidth: true))
                }
            }
            .padding(14)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 16, style: .continuous))

            HStack {
                Text(L("settings.auto_accompaniment"))
                    .font(.system(size: 15.5))
                    .foregroundStyle(palette.ink)
                Spacer(minLength: 12)
                MorandiToggle(
                    isOn: Binding(
                        get: { modelReady && app.autoGenerate },
                        set: { app.setAutoGenerate($0) }
                    ),
                    palette: palette,
                    accessibilityLabel: L("settings.auto_accompaniment")
                )
                .opacity(modelReady ? 1 : 0.6)
            }

            Text(L("accompaniment.total", completed, total))
                .font(.system(size: 16, weight: .bold))
                .foregroundStyle(palette.ink)

            if !app.autoGenerate && activeSong == nil {
                Text(L("accompaniment.auto_disabled"))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
            } else if let activeSong {
                Text(L("accompaniment.active", activeSong.title, percent))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
                ProgressView(value: app.generationProgress)
                    .tint(palette.primary)
                    .background(palette.surfaceVariant)
            } else if total == 0 {
                Text(L("accompaniment.empty"))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
            } else if completed == total {
                Text(L("accompaniment.complete"))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
            } else {
                Text(L("accompaniment.waiting", total - completed))
                    .font(.system(size: 13.5))
                    .foregroundStyle(palette.secondary)
            }
        }
    }

    private func modelStatusLabel(for state: ModelDownloadState) -> String {
        switch state {
        case .notDownloaded, .failed:
            return L("model.status.missing")
        case .downloading(let progress, _, _):
            return L("model.status.downloading_pct", min(100, max(0, Int((progress * 100.0).rounded()))))
        case .verifying:
            return L("model.status.verifying")
        case .ready(let bytes):
            return L("model.status.ready_size", formatBytes(max(1, bytes)))
        }
    }

    private var devicePairingCard: some View {
        Button {
            Haptics.tick()
            app.activeSheet = .devicePairing
        } label: {
            MorandiCard(palette: palette) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text(L("pairing.title"))
                            .font(.system(size: 17, weight: .bold))
                            .foregroundStyle(palette.ink)
                        Spacer()
                        MorandiStatusBadge(
                            text: pairingBadgeText,
                            bg: app.devicePairing.phase == .connected ? palette.tint : palette.surfaceVariant,
                            fg: app.devicePairing.phase == .connected ? palette.primary : palette.secondary,
                            dot: app.devicePairing.phase == .connected ? palette.primary : palette.muted
                        )
                    }
                    Text(pairingSubtext)
                        .font(.system(size: 13))
                        .foregroundStyle(palette.secondary)
                        .multilineTextAlignment(.leading)
                }
            }
        }
        .buttonStyle(SpringPressButtonStyle())
    }

    private var pairingBadgeText: String {
        switch app.devicePairing.phase {
        case .idle: return L("pairing.badge.idle")
        case .connecting: return L("pairing.badge.connecting")
        case .connected: return L("pairing.badge.connected")
        case .reconnecting: return L("pairing.badge.reconnecting")
        }
    }

    private var pairingSubtext: String {
        if !app.devicePairing.message.isEmpty { return app.devicePairing.message }
        switch app.devicePairing.phase {
        case .idle: return L("pairing.card_sub.idle")
        case .connecting: return L("pairing.status.connecting")
        case .connected: return L("pairing.status.connected")
        case .reconnecting: return L("pairing.status.reconnecting")
        }
    }

    private var storageCard: some View {
        MorandiCard(palette: palette) {
            HStack {
                Text(L("settings.storage"))
                    .font(.system(size: 17, weight: .bold))
                    .foregroundStyle(palette.ink)
                Spacer()
                Text(L("storage.count_badge", app.storage.trackCount))
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(palette.primary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(palette.tint, in: Capsule())
            }

            Text(formatBytes(app.storage.total))
                .font(.system(size: 24, weight: .bold))
                .monospacedDigit()
                .foregroundStyle(palette.ink)

            StorageBarView(storage: app.storage, palette: palette)

            HStack(spacing: 8) {
                storageLegend(dot: palette.primary, title: L("storage.tracks"), value: app.storage.original)
                storageLegend(dot: palette.primary.opacity(0.50), title: L("storage.accompaniment"), value: app.storage.accompaniment)
                storageLegend(dot: palette.muted, title: L("storage.cache"), value: app.storage.cache)
            }
        }
    }

    private func storageLegend(dot: Color, title: String, value: Int64) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: 6) {
                RoundedRectangle(cornerRadius: 4, style: .continuous)
                    .fill(dot)
                    .frame(width: 8, height: 8)
                Text(title)
                    .font(.system(size: 12))
                    .foregroundStyle(palette.secondary)
            }
            Text(formatBytes(value))
                .font(.system(size: 14, weight: .bold))
                .monospacedDigit()
                .foregroundStyle(palette.ink)
                .padding(.leading, 14)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var languageCard: some View {
        MorandiCard(palette: palette) {
            Text(L("settings.language"))
                .font(.system(size: 17, weight: .bold))
                .foregroundStyle(palette.ink)

            SegmentedPillControl(
                items: [
                    .init(id: "zh-Hans", title: "中文"),
                    .init(id: "en", title: "English")
                ],
                selection: $language.code,
                palette: palette,
                primaryIndicator: true
            )
        }
    }

    private var updateCard: some View {
        Button {
            Haptics.tick()
            showUpdateSheet = true
            app.updater.checkForUpdates()
        } label: {
            MorandiCard(palette: palette) {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(L("settings.update"))
                            .font(.system(size: 17, weight: .bold))
                            .foregroundStyle(palette.ink)
                        Text(updateCardSubtext)
                            .font(.system(size: 13))
                            .foregroundStyle(updateCardAccent ? palette.primary : palette.secondary)
                            .multilineTextAlignment(.leading)
                    }
                    Spacer()
                    Image(systemName: "chevron.right")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(palette.muted)
                }
            }
        }
        .buttonStyle(SpringPressButtonStyle())
    }

    private var updateCardAccent: Bool {
        if case .available = app.updater.state { return true }
        return false
    }

    private var updateCardSubtext: String {
        switch app.updater.state {
        case .idle: return L("update.current_version", AppUpdater.currentVersion)
        case .checking: return L("update.checking")
        case .upToDate(let current): return L("update.up_to_date", current)
        case .available(let info): return L("update.new_version_found", info.version)
        case .failed: return L("update.current_version", AppUpdater.currentVersion)
        }
    }
}

private struct UpdateSheetView: View {
    @Bindable var app: AppState
    let palette: Palette
    @Environment(\.dismiss) private var dismiss

    private var updater: AppUpdater { app.updater }

    private var badgeText: String {
        switch updater.state {
        case .idle: return L("update.badge.idle")
        case .checking: return L("update.badge.checking")
        case .upToDate: return L("update.badge.latest")
        case .available: return L("update.badge.available")
        case .failed: return L("update.badge.failed")
        }
    }

    private var isAvailable: Bool {
        if case .available = updater.state { return true }
        return false
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(L("update.title"))
                    .font(.system(size: 19, weight: .bold))
                    .foregroundStyle(palette.ink)
                Spacer()
                MorandiStatusBadge(
                    text: badgeText,
                    bg: isAvailable ? palette.tint : palette.surfaceVariant,
                    fg: isAvailable ? palette.primary : palette.secondary,
                    dot: isAvailable ? palette.primary : palette.muted
                )
            }

            VStack(alignment: .leading, spacing: 6) {
                switch updater.state {
                case .idle, .checking:
                    HStack(spacing: 8) {
                        ProgressView().controlSize(.small)
                        Text(L("update.checking"))
                            .font(.system(size: 14.5, weight: .semibold))
                            .foregroundStyle(palette.ink)
                    }
                    Text(L("update.current_version", AppUpdater.currentVersion))
                        .font(.system(size: 13))
                        .foregroundStyle(palette.secondary)
                case .upToDate(let current):
                    Text(L("update.up_to_date", current))
                        .font(.system(size: 15, weight: .bold))
                        .foregroundStyle(palette.ink)
                    Text(L("update.up_to_date_desc"))
                        .font(.system(size: 13))
                        .foregroundStyle(palette.secondary)
                case .failed(let reason):
                    Text(L("update.check_failed"))
                        .font(.system(size: 15, weight: .bold))
                        .foregroundStyle(palette.danger)
                    Text(reason)
                        .font(.system(size: 13))
                        .foregroundStyle(palette.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                case .available(let info):
                    HStack {
                        Text(L("update.new_version_found", info.version))
                            .font(.system(size: 15.5, weight: .bold))
                            .foregroundStyle(palette.primary)
                        Spacer()
                        if info.assetSize > 0 {
                            Text(ByteCountFormatter.string(fromByteCount: info.assetSize, countStyle: .file))
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(palette.secondary)
                        }
                    }
                    Text(L("update.ios_sideloadly_hint"))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 20, style: .continuous))

            if case .available(let info) = updater.state {
                if !info.notes.isEmpty {
                    ScrollView {
                        Text(info.notes)
                            .font(.system(size: 12.5))
                            .foregroundStyle(palette.secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .textSelection(.enabled)
                    }
                    .frame(maxHeight: 115)
                    .padding(12)
                    .background(palette.surfaceVariant.opacity(0.65), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                }

                Button {
                    Haptics.confirm()
                    UIApplication.shared.open(info.htmlURL)
                } label: {
                    Text(L("update.open_github"))
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .prominent, height: 48, fontSize: 15))

                if let ipaURL = info.assetURL {
                    HStack(spacing: 8) {
                        ShareLink(item: ipaURL) {
                            Text(L("update.share_ipa_link"))
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 44, fontSize: 13.5))

                        Button {
                            Haptics.tick()
                            UIPasteboard.general.string = ipaURL.absoluteString
                            app.showToast(L("update.link_copied"))
                        } label: {
                            Text(L("update.copy_ipa_link"))
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 44, fontSize: 13.5))
                    }
                }
            } else {
                Button {
                    Haptics.tick()
                    updater.checkForUpdates()
                } label: {
                    Text(L("update.check_again"))
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 46, fontSize: 14.5))
                .disabled({
                    if case .checking = updater.state { return true }
                    return false
                }())
            }

            Button {
                dismiss()
            } label: {
                Text(L("common.close"))
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 44, fontSize: 14))

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .background(palette.bg)
        .presentationDetents([.height(isAvailable ? 470 : 310)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
    }
}
