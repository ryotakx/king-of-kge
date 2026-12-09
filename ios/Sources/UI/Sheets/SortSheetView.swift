import KareokeCore
import SwiftUI

struct SortSheetView: View {
    @Bindable var app: AppState
    let palette: Palette
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(L("sort.title"))
                .font(.system(size: 19, weight: .bold))
                .foregroundStyle(palette.ink)
                .padding(.bottom, 2)

            SegmentedPillControl(
                items: [
                    .init(id: LibrarySortDirection.ascending, title: L("sort.asc")),
                    .init(id: LibrarySortDirection.descending, title: L("sort.desc"))
                ],
                selection: $app.sortDirection,
                palette: palette,
                primaryIndicator: true
            )
            .padding(.bottom, 4)

            sortOption(.imported, title: L("sort.by_added"))
            sortOption(.title, title: L("sort.by_name"))
            sortOption(.artist, title: L("sort.by_artist"))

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

    private func sortOption(_ field: LibrarySortField, title: String) -> some View {
        let selected = app.sortField == field
        return MorandiOptionCard(
            icon: selected ? "checkmark" : "arrow.up.arrow.down",
            title: title,
            palette: palette,
            highlighted: selected
        ) {
            app.sortField = field
            dismiss()
        }
    }
}
