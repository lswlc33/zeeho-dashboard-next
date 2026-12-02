import SwiftUI
import UIKit
import ZeehoCoui

/// The shared Kotlin controller owns navigation, state, and safe-area handling.
struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        if #available(iOS 16.0, *) {
            return CarPlayHostController()
        }
        return MainViewControllerKt.MainViewController(delegate: IosSystemSurfaces.shared)
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

@available(iOS 16.0, *)
private final class CarPlayHostController: UIViewController {
    private let carPlay = IosCarPlayPresenter()
    private var active = false

    override func viewDidLoad() {
        super.viewDidLoad()
        carPlay.owner = self
        let content = MainViewControllerKt.MainViewController(delegate: IosSystemSurfaces.shared, carPlay: carPlay)
        addChild(content)
        content.view.frame = view.bounds
        content.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(content.view)
        content.didMove(toParent: self)
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !active else { return }
        active = true
        carPlay.activate()
    }
}
