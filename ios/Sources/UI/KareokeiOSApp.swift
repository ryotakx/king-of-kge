import SwiftUI

@main
struct KareokeiOSApp: App {
    @State private var app = AppState()

    var body: some Scene {
        WindowGroup {
            RootView(app: app)
                .onOpenURL { url in
                    app.handleIncomingURL(url)
                }
        }
    }
}
