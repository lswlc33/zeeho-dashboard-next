import Foundation

/// COUI owns a separate container; never probe legacy/resigner groups.
public enum AppGroup {
    public static let defaultIdentifier = "group.io.github.lswlc33.zeehocoui.ios"
    public static func current(bundle: Bundle = .main, containerProbe: (String) -> URL? = { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }) -> String { defaultIdentifier }
    public static func resolution(bundle: Bundle = .main, containerProbe: (String) -> URL? = { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }) -> [String: Any] {
        ["identifier": defaultIdentifier, "source": "coui_isolated", "available": containerProbe(defaultIdentifier) != nil]
    }
}
