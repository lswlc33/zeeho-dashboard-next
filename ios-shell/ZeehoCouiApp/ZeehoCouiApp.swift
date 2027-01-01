import SwiftUI

@main
struct ZeehoCouiApp: App {
    init() {
        IosSystemSurfaces.shared.registerChargeChecks()
        UserDefaults.standard.set(["zh-Hans"], forKey: "AppleLanguages")
    }

    var body: some Scene {
        WindowGroup {
            ComposeView()
                .ignoresSafeArea()
                .onOpenURL { IosSystemSurfaces.shared.handleOpenURL($0) }
        }
    }
}
