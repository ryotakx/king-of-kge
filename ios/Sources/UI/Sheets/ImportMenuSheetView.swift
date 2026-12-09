import KareokeCore
import SwiftUI

struct ImportMenuSheetView: View {
    @Bindable var app: AppState
    let palette: Palette

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(L("library.import.desc"))
                .font(.system(size: 19, weight: .bold))
                .foregroundStyle(palette.ink)
                .padding(.bottom, 4)

            MorandiOptionCard(
                icon: "wifi",
                title: L("import.mac.title"),
                subtitle: L("import.mac.desc"),
                palette: palette,
                highlighted: true
            ) {
                app.dismissSheetThen { app.activeSheet = .devicePairing }
            }

            MorandiOptionCard(
                icon: "folder",
                title: L("import.phone.title"),
                subtitle: L("import.phone.desc"),
                palette: palette
            ) {
                app.dismissSheetThen { app.filePicker = .libraryImport }
            }

            MorandiOptionCard(
                icon: "desktopcomputer",
                title: L("import.browser.title"),
                subtitle: L("import.browser.desc"),
                palette: palette
            ) {
                app.dismissSheetThen { app.activeSheet = .browserTransfer }
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 16)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(palette.bg)
        .presentationDetents([.height(330)])
        .presentationDragIndicator(.visible)
        .presentationBackground(palette.bg)
        .presentationCornerRadius(28)
    }
}
