import Foundation
import ZeehoCoui
import ZeehoSystemShared
import ReplayKit
import UIKit

/// Host-side ReplayKit sender bridge for the shared ScreenCast page.
///
/// The system picker still owns the broadcast prompt. A styled host control relays the
/// user's tap to its internal button because the bare picker can render as an empty hole
/// when embedded in the Compose host.
@objc public enum ScreenCastBridgeState: Int {
    case unavailable = 0
    case idle = 1
    case starting = 2
    case active = 3
    case paused = 4
    case stopping = 5
    case stopped = 6
    case failed = 7
}

@objc public protocol ScreenCastBridgeDelegate: AnyObject {
    func screenCastBridge(_ bridge: ScreenCastBridge, didChangeState state: ScreenCastBridgeState)
}

@objc(ScreenCastBridge)
public final class ScreenCastBridge: NSObject {
    public static let shared = ScreenCastBridge()

    public weak var delegate: ScreenCastBridgeDelegate?
    public let pickerView: RPSystemBroadcastPickerView
    private var pickerViewHost: ScreenCastPickerControl?
    private var previewViewHost: ScreenCastPreviewView?

    private let stateKey = "zeehocoui.screen-cast.state.v1"
    private let heartbeatKey = "zeehocoui.screen-cast.heartbeat.v1"
    private let commandKey = "zeehocoui.screen-cast.command.v1"
    private let previewSeqKey = "zeehocoui.screen-cast.preview-seq.v1"
    private static let previewFileName = "screen-cast-preview.jpg"
    private let extensionIdentifierKey = "ZeehoScreenCastExtensionBundleIdentifier"
    private let targetOverride: String?
    private var previousHeartbeat: Double?
    fileprivate var displayedSequence: Int64 = 0

    @objc public init(targetBundleIdentifier: String? = nil) {
        targetOverride = targetBundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines)
        // A zero-sized RPSystemBroadcastPickerView often lays out its system button
        // outside the visible area and shows as a blank hole in the Compose host.
        let picker = RPSystemBroadcastPickerView(frame: CGRect(x: 0, y: 0, width: 56, height: 56))
        picker.autoresizingMask = []
        picker.backgroundColor = .clear
        picker.isOpaque = false
        picker.tintColor = .label
        pickerView = picker
        super.init()
        pickerView.showsMicrophoneButton = false
        pickerView.preferredExtension = resolvedTargetBundleIdentifier
        publishObservedState()
    }

    /// The sender bundle id is supplied by the host build configuration or Info.plist.
    /// An absent id means this app was built without the dedicated sender target.
    @objc public var resolvedTargetBundleIdentifier: String? {
        let value = targetOverride ?? Bundle.main.object(forInfoDictionaryKey: extensionIdentifierKey) as? String
        let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return trimmed.isEmpty ? nil : trimmed
    }

    @objc public var targetAvailable: Bool {
        guard resolvedTargetBundleIdentifier != nil else { return false }
        return Self.resolvedGroup != nil
    }

    /// Embed this view in the Compose/UIKit host. The styled control presents ReplayKit's
    /// system prompt through the internal system button when the user taps it.
    @objc public func makePickerView() -> UIView {
        let host = pickerViewHost ?? ScreenCastPickerControl(picker: pickerView)
        host.render(status())
        pickerViewHost = host
        return host
    }

    /// Live preview view reading the latest throttled JPEG frame written by BroadcastUpload.
    @objc public func makePreviewView() -> UIView {
        if let host = previewViewHost { return host }
        let host = ScreenCastPreviewView(bridge: self)
        previewViewHost = host
        return host
    }

    @objc public func hasPreviewFrame() -> Bool {
        status() == .active && displayedSequence > 0
    }

    private static let groupCache = CastGroupCache()
    private static var resolvedGroup: CastGroupCache.Group? {
        groupCache.resolve {
            let resolution = AppGroup.resolve()
            guard resolution.available,
                  let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: resolution.identifier) else { return nil }
            return (resolution.identifier, url)
        }
    }

    fileprivate static func previewFileURL() -> URL? {
        resolvedGroup?.url.appendingPathComponent(previewFileName)
    }

    fileprivate func previewSequence() -> Int64 {
        (sharedDefaults?.object(forKey: previewSeqKey) as? NSNumber)?.int64Value ?? 0
    }

    /// Prepare the picker for the user gesture. This method deliberately does not tap it.
    @objc public func start() -> Bool {
        guard targetAvailable else {
            publish(.unavailable)
            return false
        }
        let last = status()
        if last == .failed || last == .stopped { previousHeartbeat = sharedDefaults?.double(forKey: heartbeatKey) }
        pickerView.preferredExtension = resolvedTargetBundleIdentifier
        publish(.starting)
        return true
    }

    /// Request the sender to stop through the App Group mailbox; the extension owns the stream.
    @objc public func stop() -> Bool {
        guard let defaults = sharedDefaults else {
            publish(.unavailable)
            return false
        }
        let command: [String: Any] = ["action": "stop", "createdAt": Date().timeIntervalSince1970]
        guard let data = try? JSONSerialization.data(withJSONObject: command) else { return false }
        defaults.set(data, forKey: commandKey)
        defaults.synchronize()
        publish(.stopping)
        return true
    }

    /// Read the extension-owned state from the dynamically resolved App Group.
    @objc public func status() -> ScreenCastBridgeState {
        guard targetAvailable else { return .unavailable }
        guard let defaults = sharedDefaults, let raw = defaults.string(forKey: stateKey),
              let value = State(rawValue: raw) else { return .idle }
        let heartbeat = defaults.double(forKey: heartbeatKey)
        // An expired sender may leave its raw state as active. When the user retries,
        // ignore that generation until a new heartbeat, just as for an explicit stop.
        if previousHeartbeat == heartbeat { return .idle }
        if [.starting, .active, .paused, .stopping].contains(value) {
            let age = Date().timeIntervalSince1970 - heartbeat
            guard (0...6).contains(age) else { return .stopped }
            if let data = defaults.data(forKey: commandKey),
               let command = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               command["action"] as? String == "stop" { return .stopping }
        }
        return value.bridgeState
    }

    fileprivate func statusForHost() -> Int32 {
        let current = status()
        DispatchQueue.main.async { [weak self] in self?.pickerViewHost?.render(current) }
        return Int32(current.rawValue)
    }

    fileprivate func outputState() -> Int32 {
        guard status() == .active else { return 0 }
        return Int32(sharedDefaults?.integer(forKey: InstrumentCastServer.outputKey) ?? 0)
    }

    @objc public func refreshStatus() { publishObservedState() }

    private enum State: String {
        case idle, starting, active, paused, stopping, stopped, failed
        var bridgeState: ScreenCastBridgeState {
            switch self {
            case .idle: return .idle
            case .starting: return .starting
            case .active: return .active
            case .paused: return .paused
            case .stopping: return .stopping
            case .stopped: return .stopped
            case .failed: return .failed
            }
        }
    }

    private var sharedDefaults: UserDefaults? {
        guard let group = Self.resolvedGroup else { return nil }
        return UserDefaults(suiteName: group.identifier)
    }

    private func publishObservedState() {
        publish(status())
    }

    private func publish(_ state: ScreenCastBridgeState) {
        delegate?.screenCastBridge(self, didChangeState: state)
        NotificationCenter.default.post(name: .screenCastBridgeStateDidChange, object: self, userInfo: ["state": state.rawValue])
    }
}

public extension Notification.Name {
    static let screenCastBridgeStateDidChange = Notification.Name("ZeehoScreenCastBridgeStateDidChange")
}

/// Swift adapter exposed to Kotlin/Compose; the ReplayKit picker remains system-owned.
final class NativeScreenCastDelegate: IosScreenCastDelegate {
    static let shared = NativeScreenCastDelegate()
    private let bridge = ScreenCastBridge.shared

    override var pickerView: UIView { bridge.makePickerView() }
    override var previewView: UIView { bridge.makePreviewView() }
    override var targetAvailable: Bool { bridge.targetAvailable }
    override func start() -> Bool { bridge.start() }
    override func stop() -> Bool { bridge.stop() }
    override func status() -> Int32 { bridge.statusForHost() }
    override func outputState() -> Int32 { bridge.outputState() }
    override func hasPreviewFrame() -> Bool { bridge.hasPreviewFrame() }
}


/// A visible host control that relays a user tap to RPSystemBroadcastPickerView's
/// system-owned button. The picker itself stays in the hierarchy but is covered.
private final class ScreenCastPickerControl: UIControl {
    private let picker: RPSystemBroadcastPickerView
    private let stack = UIStackView()
    private let icon = UIImageView(image: UIImage(systemName: "record.circle"))
    private let label = UILabel()
    private var displayedState: ScreenCastBridgeState?

    init(picker: RPSystemBroadcastPickerView) {
        self.picker = picker
        super.init(frame: .zero)
        backgroundColor = .secondarySystemBackground
        layer.cornerRadius = 12
        layer.cornerCurve = .continuous
        clipsToBounds = true
        isAccessibilityElement = true
        accessibilityTraits = .button

        picker.alpha = 0.01
        picker.isUserInteractionEnabled = false
        addSubview(picker)

        icon.tintColor = .label
        icon.contentMode = .scaleAspectFit
        icon.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            icon.widthAnchor.constraint(equalToConstant: 24),
            icon.heightAnchor.constraint(equalToConstant: 24),
        ])
        label.textColor = .label
        label.font = .preferredFont(forTextStyle: .headline)
        label.adjustsFontForContentSizeCategory = true
        label.numberOfLines = 1
        label.adjustsFontSizeToFitWidth = true
        label.minimumScaleFactor = 0.8
        stack.isUserInteractionEnabled = false

        stack.axis = .horizontal
        stack.alignment = .center
        stack.spacing = 8
        stack.addArrangedSubview(icon)
        stack.addArrangedSubview(label)
        stack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: centerYAnchor),
            stack.leadingAnchor.constraint(greaterThanOrEqualTo: leadingAnchor, constant: 16),
            stack.trailingAnchor.constraint(lessThanOrEqualTo: trailingAnchor, constant: -16),
        ])
        addTarget(self, action: #selector(activate), for: .touchUpInside)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func render(_ state: ScreenCastBridgeState) {
        guard state != displayedState else { return }
        displayedState = state
        let chinese = Locale.preferredLanguages.first?.hasPrefix("zh") == true
        let presentation: (symbol: String, title: String, color: UIColor)
        switch state {
        case .unavailable:
            presentation = ("xmark.circle", chinese ? "广播不可用" : "Broadcast Unavailable", .secondaryLabel)
        case .starting:
            presentation = ("clock", chinese ? "正在启动广播" : "Starting Broadcast", .label)
        case .active:
            presentation = ("record.circle.fill", chinese ? "正在广播 · 管理" : "Manage Broadcast", .systemRed)
        case .paused:
            presentation = ("pause.circle.fill", chinese ? "广播已暂停 · 管理" : "Broadcast Paused · Manage", .systemOrange)
        case .stopping:
            presentation = ("stop.circle", chinese ? "正在结束广播" : "Stopping Broadcast", .secondaryLabel)
        case .failed, .stopped:
            presentation = ("arrow.clockwise.circle", chinese ? "重新开始广播" : "Restart Broadcast", .label)
        case .idle:
            presentation = ("record.circle", chinese ? "开始屏幕广播" : "Start Broadcast", .label)
        }
        isEnabled = state != .unavailable && state != .stopping
        icon.image = UIImage(systemName: presentation.symbol)
        icon.tintColor = presentation.color
        label.text = presentation.title
        accessibilityLabel = presentation.title
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        picker.frame = bounds
    }

    override var isHighlighted: Bool {
        didSet { alpha = isHighlighted ? 0.72 : 1 }
    }

    @objc private func activate() {
        if let control = Self.systemControl(in: picker) {
            control.sendActions(for: .touchUpInside)
        }
    }

    private static func systemControl(in view: UIView) -> UIControl? {
        if let button = view as? UIButton { return button }
        for child in view.subviews {
            if let found = systemControl(in: child) { return found }
        }
        return nil
    }
}

/// Native preview surface that displays the throttled ReplayKit JPEG frames from the App Group.
private final class ScreenCastPreviewView: UIView {
    private weak var bridge: ScreenCastBridge?
    private let imageView = UIImageView()
    private var timer: Timer?
    private var loadingFrame = false
    private var generation: UInt64 = 0

    init(bridge: ScreenCastBridge) {
        self.bridge = bridge
        super.init(frame: .zero)
        backgroundColor = .clear
        clipsToBounds = true
        imageView.contentMode = .scaleAspectFit
        imageView.backgroundColor = .clear
        imageView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(imageView)
        NSLayoutConstraint.activate([
            imageView.leadingAnchor.constraint(equalTo: leadingAnchor),
            imageView.trailingAnchor.constraint(equalTo: trailingAnchor),
            imageView.topAnchor.constraint(equalTo: topAnchor),
            imageView.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil {
            startPolling()
            refreshFrame()
        } else {
            stopPolling()
        }
    }

    private func startPolling() {
        guard timer == nil else { return }
        let next = Timer.scheduledTimer(withTimeInterval: 0.15, repeats: true) { [weak self] _ in
            self?.refreshFrame()
        }
        RunLoop.main.add(next, forMode: .common)
        timer = next
    }

    private func stopPolling() {
        timer?.invalidate()
        timer = nil
        clearFrame()
    }

    private func clearFrame() {
        generation &+= 1
        imageView.image = nil
        bridge?.displayedSequence = 0
    }

    private func refreshFrame() {
        guard let bridge, bridge.status() == .active else { return clearFrame() }
        let seq = bridge.previewSequence()
        guard seq > 0 else { return clearFrame() }
        if bridge.displayedSequence > 0 && !CastPreviewSequence.sameEpoch(seq, bridge.displayedSequence) { clearFrame() }
        guard !loadingFrame, seq != bridge.displayedSequence else { return }
        loadingFrame = true
        let ticket = generation
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let image = autoreleasepool { () -> UIImage? in
                guard let url = ScreenCastBridge.previewFileURL(), let data = try? Data(contentsOf: url),
                      let frame = UIImage(data: data) else { return nil }
                return frame.preparingForDisplay() ?? frame
            }
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                self.loadingFrame = false
                guard self.window != nil, self.generation == ticket else { return }
                guard let bridge = self.bridge, bridge.status() == .active else { return self.clearFrame() }
                let latest = bridge.previewSequence()
                // A newer frame in the same capture must not starve a slow decoder.
                guard latest >= seq, CastPreviewSequence.sameEpoch(latest, seq) else { return self.clearFrame() }
                guard let image else { return self.clearFrame() }
                self.imageView.image = image
                bridge.displayedSequence = seq
            }
        }
    }

    deinit {
        stopPolling()
    }
}
