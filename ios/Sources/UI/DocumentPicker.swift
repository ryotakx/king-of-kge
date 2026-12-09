import KareokeCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct DocumentPicker: UIViewControllerRepresentable {
    let target: FilePickerTarget
    let onPick: ([URL]) -> Void
    @Environment(\.dismiss) private var dismiss

    func makeCoordinator() -> Coordinator {
        Coordinator(self)
    }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let types: [UTType]
        let allowMultiple: Bool
        switch target {
        case .libraryImport:
            types = [.audio, .plainText, UTType(filenameExtension: "ncm"), UTType(filenameExtension: "lrc"),
                     UTType(filenameExtension: "flac"), .data].compactMap { $0 }
            allowMultiple = true
        case .songLyrics:
            types = [UTType(filenameExtension: "lrc"), .plainText].compactMap { $0 }
            allowMultiple = false
        case .songAccompaniment:
            types = [UTType(filenameExtension: "flac"), .audio].compactMap { $0 }
            allowMultiple = false
        }
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: types, asCopy: true)
        picker.allowsMultipleSelection = allowMultiple
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let parent: DocumentPicker
        init(_ parent: DocumentPicker) { self.parent = parent }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            parent.onPick(urls)
            parent.dismiss()
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
            parent.dismiss()
        }
    }
}
