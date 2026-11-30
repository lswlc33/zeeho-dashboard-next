import SwiftUI

@main
struct ZeehoCouiApp: App {
    var body: some Scene {
        WindowGroup {
            ComposeView()
                .ignoresSafeArea()
                .onOpenURL { IosSystemSurfaces.shared.handleOpenURL($0) }
        }
    }
}
