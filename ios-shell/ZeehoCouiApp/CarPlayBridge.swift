import Foundation
import UIKit
import ZeehoCoui

/// Kotlin/Native adapter for the real CarPlaySessionController facade.
/// The controller owns the verified accessory, RTSP session, and H264Surface preview.
final class NativeCarPlayDelegate: NSObject, IosCarPlayDelegate {
    static let shared = NativeCarPlayDelegate()

    private let controller = CarPlaySessionController.shared

    var previewView: UIView { controller.previewView }
    var onState: ((String, String) -> Void)?
    var onLog: ((String) -> Void)?
    var onPreviewState: ((String) -> Void)?
    var onOutputState: ((String) -> Void)?
    private var output: InstrumentCastServer?
    private var wantsOutput = false
    private var sourceReady = false

    private override init() {
        super.init()
        controller.onState = { [weak self] phase, message in
            guard let self else { return }
            if self.sourceReady && phase != .streaming { self.onPreviewState?("false") }
            self.sourceReady = phase == .streaming
            if phase == .idle || phase == .stopping || phase == .failed { self.wantsOutput = false }
            if !self.sourceReady { self.closeOutput() }
            self.onState?(phase.rawValue, message)
            self.startOutputIfReady()
        }
        controller.onInstrumentVideo = { [weak self] sample, keyframe in
            self?.output?.appendCompressed(sample, keyframe: keyframe)
        }
        controller.onLog = { [weak self] message in
            self?.onLog?(message)
        }
        controller.onPreviewState = { [weak self] ready in
            guard let self else { return }
            self.onPreviewState?(ready && self.sourceReady ? "true" : "false")
        }
    }

    @discardableResult
    func start(options: [String: String]) -> Bool {
        wantsOutput = false
        sourceReady = false
        closeOutput()
        return controller.start(options: options)
    }

    @discardableResult
    func stop() -> Bool {
        controller.stop()
    }

    @discardableResult
    func action(action: String) -> Bool {
        guard action == "start-output" else { return controller.action(action) }
        wantsOutput = true
        startOutputIfReady()
        return true
    }

    private func startOutputIfReady() {
        guard wantsOutput, sourceReady, output == nil else { return }
        let sender = InstrumentCastServer()
        output = sender
        onOutputState?("0") // A retry is pending, not the previous sender’s failure.
        sender.requestKeyframe = { [weak controller] in _ = controller?.action("keyframe") }
        sender.onOutput = { [weak self, weak sender] flags in
            DispatchQueue.main.async {
                guard let self, let sender, self.output === sender else { return }
                self.onOutputState?(String(flags))
            }
        }
        sender.start { [weak self, weak sender] error in
            guard error != nil else { return }
            DispatchQueue.main.async {
                guard let self, let sender, self.output === sender else { return }
                self.output = nil
                self.wantsOutput = false
                self.onOutputState?("failed")
            }
        }
    }

    private func closeOutput() {
        output?.stop()
        output = nil
        onOutputState?("0")
    }

    func wifiPassword(ssid: String) -> String {
        guard let password = try? WiFiCredentials.password(for: ssid) else { return "" }
        return password ?? ""
    }

    @discardableResult
    func saveWifiPassword(ssid: String, password: String) -> Bool {
        do {
            try WiFiCredentials.save(password, for: ssid)
            return true
        } catch {
            return false
        }
    }
}
