import Foundation
import Observation

@MainActor
@Observable
final class AppLanguage {
    static let shared = AppLanguage()
    nonisolated static let storageKey = "app-language"

    var code: String {
        didSet {
            guard code == "zh-Hans" || code == "en" else { return }
            UserDefaults.standard.set(code, forKey: Self.storageKey)
        }
    }

    var isEnglish: Bool { code == "en" }

    private init() {
        if let saved = UserDefaults.standard.string(forKey: Self.storageKey),
           saved == "zh-Hans" || saved == "en" {
            self.code = saved
        } else {
            let preferred = Locale.preferredLanguages.first ?? ""
            self.code = preferred.lowercased().hasPrefix("en") ? "en" : "zh-Hans"
        }
    }

    var bundle: Bundle {
        let currentCode = code
        if let path = Bundle.main.path(forResource: currentCode, ofType: "lproj"),
           let localized = Bundle(path: path) {
            return localized
        }
        return .main
    }

    func string(_ key: String) -> String {
        bundle.localizedString(forKey: key, value: key, table: nil)
    }

    func format(_ key: String, _ args: [CVarArg]) -> String {
        String(format: string(key), locale: Locale(identifier: code), arguments: args)
    }
}

@MainActor func L(_ key: String) -> String {
    AppLanguage.shared.string(key)
}

@MainActor func L(_ key: String, _ args: CVarArg...) -> String {
    AppLanguage.shared.format(key, args)
}

private func resolveLanguageCode() -> String {
    if let saved = UserDefaults.standard.string(forKey: AppLanguage.storageKey),
       saved == "zh-Hans" || saved == "en" {
        return saved
    }
    let preferred = Locale.preferredLanguages.first ?? ""
    return preferred.lowercased().hasPrefix("en") ? "en" : "zh-Hans"
}

func LBG(_ key: String) -> String {
    let code = resolveLanguageCode()
    if let path = Bundle.main.path(forResource: code, ofType: "lproj"),
       let localized = Bundle(path: path) {
        return localized.localizedString(forKey: key, value: key, table: nil)
    }
    return Bundle.main.localizedString(forKey: key, value: key, table: nil)
}

func LBG(_ key: String, _ args: CVarArg...) -> String {
    let code = resolveLanguageCode()
    return String(format: LBG(key), locale: Locale(identifier: code), arguments: args)
}
