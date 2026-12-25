import CryptoKit
import SwiftUI
import UIKit
import ZeehoCoui

/// The shared Kotlin controller owns navigation, state, and safe-area handling.
struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController(delegate: IosSystemSurfaces.shared, carPlay: NativeCarPlayDelegate.shared, screenCast: NativeScreenCastDelegate.shared, meterApps: NativeMeterApps.shared)
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

private final class NativeMeterApps: NSObject, IosMeterAppsDelegate {
    static let shared = NativeMeterApps()

    func wifiAddress() -> String? { ReceiverConfiguration.wifiIPv4Address() }

    func sign(seed: Data, challenge: Data) -> Data? {
        guard let key = try? Curve25519.Signing.PrivateKey(rawRepresentation: seed) else { return nil }
        return try? key.signature(for: challenge)
    }
}
