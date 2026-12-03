import SwiftUI

struct SettingsPanel: View {
    @Bindable var workspace: Workspace
    let palette: Palette
    @Binding var theme: String
    @Binding var appearance: String
    let onCloseWithAction: (@escaping () -> Void) -> Void
    let onOpenPairing: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let language = AppLanguage.shared
        VStack(spacing: 0) {
            HStack {
                Text(L("settings.title"))
                    .font(.system(size: 22, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button(L("common.done")) {
                    workspace.settings = false
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 32, horizontalPadding: 14, fontSize: 13))
                .keyboardShortcut(.cancelAction)
            }
            .padding(.horizontal, 24)
            .padding(.top, 20)
            .padding(.bottom, 14)

            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    appearanceCard
                    accompanimentCard
                    linkedFoldersCard
                    deviceSyncCard
                    storageCard
                    languageCard(language)

                    Text(L("settings.version"))
                        .font(.caption)
                        .foregroundStyle(palette.muted)
                        .frame(maxWidth: .infinity)
                        .padding(.top, 4)
                        .padding(.bottom, 6)
                }
                .padding(.horizontal, 24)
                .padding(.bottom, 22)
            }
            .scrollIndicators(.hidden)
        }
        .frame(width: 540, height: 610)
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .background(palette.bg)
        .presentationBackground(palette.bg)
    }

    private var appearanceCard: some View {
        MorandiCard(palette: palette) {
            Text(L("settings.appearance"))
                .font(.system(size: 16, weight: .bold))
                .foregroundStyle(palette.ink)
                .accessibilityAddTraits(.isHeader)

            VStack(alignment: .leading, spacing: 8) {
                Text(L("settings.night_mode"))
                    .font(.system(size: 12.5, weight: .medium))
                    .foregroundStyle(palette.secondary)

                SegmentedPillControl(
                    items: [
                        .init(id: "system", title: L("settings.night_mode.system")),
                        .init(id: "light", title: L("settings.night_mode.light")),
                        .init(id: "dark", title: L("settings.night_mode.dark"))
                    ],
                    selection: $appearance,
                    palette: palette,
                    primaryIndicator: true,
                    height: 38
                )
            }

            VStack(alignment: .leading, spacing: 10) {
                Text(L("settings.theme_color"))
                    .font(.system(size: 12.5, weight: .medium))
                    .foregroundStyle(palette.secondary)

                HStack(spacing: 12) {
                    ForEach(Array(Palette.names.enumerated()), id: \.element) { index, choice in
                        let choicePalette = Palette(choice, dark: palette.isDark)
                        let selected = theme == choice
                        Button {
                            withAnimation(reduceMotion ? nil : .spring(response: 0.28, dampingFraction: 0.76)) {
                                theme = choice
                            }
                        } label: {
                            ZStack {
                                if selected {
                                    Circle()
                                        .strokeBorder(palette.primary, lineWidth: 2.5)
                                        .frame(width: 44, height: 44)
                                }
                                Circle()
                                    .fill(choicePalette.primary)
                                    .frame(width: 34, height: 34)
                                if selected {
                                    Image(systemName: "checkmark")
                                        .font(.system(size: 13, weight: .bold))
                                        .foregroundStyle(choicePalette.onPrimary)
                                }
                            }
                            .frame(maxWidth: .infinity, minHeight: 46)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(SpringPressButtonStyle(scale: 0.92))
                        .accessibilityLabel(L("settings.swatch.a11y", index + 1))
                        .accessibilityAddTraits(selected ? .isSelected : [])
                    }
                }
            }
        }
    }

    private var accompanimentCard: some View {
        let complete = workspace.songs.count { $0.accompaniment != nil }
        return MorandiCard(palette: palette) {
            Text(L("settings.accompaniment"))
                .font(.system(size: 16, weight: .bold))
                .foregroundStyle(palette.ink)
                .accessibilityAddTraits(.isHeader)

            HStack {
                Text(L("settings.auto_generate"))
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(palette.ink)
                    .accessibilityHidden(true)
                Spacer()
                MorandiToggle(
                    isOn: Binding(get: { workspace.autoGenerate }, set: workspace.setAutoGenerate),
                    palette: palette,
                    accessibilityLabel: L("settings.auto_generate")
                )
            }

            HStack {
                Text(L("settings.generated_count.label"))
                Spacer()
                Text(L("settings.generated_count.val", complete, workspace.songs.count))
                    .fontWeight(.bold)
                    .foregroundStyle(palette.ink)
                    .monospacedDigit()
            }
            .font(.system(size: 13))
            .foregroundStyle(palette.secondary)

            if let id = workspace.generating, let song = workspace.songs.first(where: { $0.id == id }) {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text(song.title).lineLimit(1)
                        Spacer()
                        Text("\(Int(workspace.generationProgress * 100))%")
                            .fontWeight(.bold)
                            .foregroundStyle(palette.primary)
                            .monospacedDigit()
                    }
                    .font(.system(size: 12.5))

                    GeometryReader { area in
                        Capsule()
                            .fill(palette.primary)
                            .frame(width: max(8, area.size.width * workspace.generationProgress))
                    }
                    .frame(height: 7)
                    .background(palette.surfaceVariant, in: Capsule())
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(L("settings.generating.a11y", song.title))
                    .accessibilityValue("\(Int(workspace.generationProgress * 100))%")
                }
            } else if let failed = workspace.songs.first(where: { workspace.generationFailures[$0.id] != nil }),
                      let message = workspace.generationFailures[failed.id] {
                HStack(spacing: 10) {
                    Text("「\(failed.title)」\(message)")
                        .font(.caption)
                        .foregroundStyle(palette.danger)
                    Spacer()
                    Button(L("common.retry")) {
                        workspace.generate(failed)
                    }
                    .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 30, horizontalPadding: 12, fontSize: 12))
                }
            }
        }
    }

    private var linkedFoldersCard: some View {
        MorandiCard(palette: palette) {
            HStack {
                Text(L("settings.linked_folders"))
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button(L("settings.link_folder_btn")) {
                    onCloseWithAction(workspace.chooseFolder)
                }
                .disabled(workspace.busy)
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 30, horizontalPadding: 12, fontSize: 12))
            }

            if workspace.folders.isEmpty {
                Text(L("settings.linked_folders.empty"))
                    .font(.system(size: 13))
                    .foregroundStyle(palette.secondary)
            } else {
                VStack(spacing: 8) {
                    ForEach(workspace.folders) { folder in
                        HStack(spacing: 10) {
                            Label(folder.name, systemImage: "folder.fill")
                                .font(.system(size: 13.5, weight: .medium))
                                .foregroundStyle(palette.ink)
                                .lineLimit(1)
                            Spacer()
                            Button(L("settings.scan")) {
                                onCloseWithAction { workspace.scan(folder) }
                            }
                            .disabled(workspace.busy)
                            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .neutral, height: 28, horizontalPadding: 11, fontSize: 12))

                            Button(L("settings.unlink")) {
                                workspace.forget(folder)
                            }
                            .disabled(workspace.busy)
                            .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .danger, height: 28, horizontalPadding: 11, fontSize: 12))
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .background(palette.surfaceVariant.opacity(0.65), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                }
            }
        }
    }

    private var deviceSyncCard: some View {
        let link = workspace.deviceLink
        return MorandiCard(palette: palette) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(L("settings.device_sync"))
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(palette.ink)
                        .accessibilityAddTraits(.isHeader)
                    if let phone = link.phone {
                        Text(link.connected ? L("settings.device_sync.connected", phone) : L("settings.device_sync.reconnecting", phone))
                            .font(.system(size: 12.5))
                            .foregroundStyle(link.connected ? palette.primary : palette.secondary)
                    } else {
                        Text(L("settings.device_sync.idle"))
                            .font(.system(size: 12.5))
                            .foregroundStyle(palette.secondary)
                    }
                }
                Spacer()
                Button(L("settings.device_sync.open")) {
                    onCloseWithAction(onOpenPairing)
                }
                .buttonStyle(TonalCapsuleButtonStyle(palette: palette, variant: .tint, height: 34, horizontalPadding: 14, fontSize: 12.5))
            }
        }
    }

    private var storageCard: some View {
        let storage = workspace.storage
        let items = [
            (L("settings.storage.original"), storage.original, palette.primary),
            (L("settings.storage.accompaniment"), storage.accompaniment, palette.primary.opacity(0.50)),
            (L("settings.storage.cache"), storage.cache, palette.muted)
        ]

        return MorandiCard(palette: palette) {
            HStack {
                Text(L("settings.storage"))
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Text(L("settings.storage.songs", workspace.songs.count))
                    .font(.system(size: 11.5, weight: .bold))
                    .foregroundStyle(palette.primary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(palette.tint, in: Capsule())
                    .monospacedDigit()
            }

            Text(ByteCountFormatter.string(fromByteCount: storage.total, countStyle: .file))
                .font(.system(size: 22, weight: .bold))
                .foregroundStyle(palette.ink)
                .monospacedDigit()

            GeometryReader { measure in
                HStack(spacing: 1) {
                    ForEach(items, id: \.0) { _, bytes, color in
                        let width = storage.total > 0 ? measure.size.width * Double(bytes) / Double(storage.total) : 0
                        if width > 0 {
                            Rectangle()
                                .fill(color)
                                .frame(width: width)
                        }
                    }
                }
            }
            .frame(height: 9)
            .background(palette.surfaceVariant)
            .clipShape(Capsule())
            .accessibilityHidden(true)

            HStack(spacing: 12) {
                ForEach(items, id: \.0) { name, bytes, color in
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            RoundedRectangle(cornerRadius: 2.5, style: .continuous)
                                .fill(color)
                                .frame(width: 8, height: 8)
                            Text(name)
                                .foregroundStyle(palette.secondary)
                        }
                        Text(ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file))
                            .fontWeight(.bold)
                            .foregroundStyle(palette.ink)
                            .monospacedDigit()
                    }
                    .font(.caption)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }

    private func languageCard(_ language: AppLanguage) -> some View {
        MorandiCard(palette: palette) {
            VStack(alignment: .leading, spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(L("settings.language"))
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(palette.ink)
                        .accessibilityAddTraits(.isHeader)
                    Text(L("settings.language.desc"))
                        .font(.system(size: 12.5))
                        .foregroundStyle(palette.secondary)
                }

                SegmentedPillControl(
                    items: [
                        .init(id: "zh-Hans", title: L("settings.language.zh")),
                        .init(id: "en", title: L("settings.language.en"))
                    ],
                    selection: Binding(get: { language.code }, set: { language.code = $0 }),
                    palette: palette,
                    primaryIndicator: true,
                    height: 36
                )
            }
        }
    }
}
