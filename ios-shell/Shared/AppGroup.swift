import Foundation

/// COUI owns a separate container; resolves Info.plist override if present, falling back to defaultIdentifier.
public enum AppGroup {
    public static let defaultIdentifier = "group.io.github.lswlc33.zeehocoui.ios"

    public static func current(
        bundle: Bundle = .main,
        containerProbe: (String) -> URL? = { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }
    ) -> String {
        if containerProbe(defaultIdentifier) != nil {
            return defaultIdentifier
        }
        if let explicit = bundle.object(forInfoDictionaryKey: "ZeehoAppGroupIdentifier") as? String {
            let trimmed = explicit.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix("group.") && !trimmed.contains("$(") && trimmed.count <= 160 && containerProbe(trimmed) != nil {
                return trimmed
            }
        }
        return defaultIdentifier
    }

    public static func resolution(
        bundle: Bundle = .main,
        containerProbe: (String) -> URL? = { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }
    ) -> [String: Any] {
        let id = current(bundle: bundle, containerProbe: containerProbe)
        let source = id == defaultIdentifier ? "coui_isolated" : "info_plist"
        return ["identifier": id, "source": source, "available": containerProbe(id) != nil]
    }
}
