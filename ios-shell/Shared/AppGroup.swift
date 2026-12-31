import Foundation

/// COUI owns an isolated App Group container.
/// Supports official builds as well as resigned IPAs (AltStore, SideStore, Sideloadly, personal teams)
/// by probing the default group, Info.plist overrides, ALTAppGroups, embedded.mobileprovision entitlements,
/// and bundle-derived candidates while strictly rejecting the legacy dashboard container.
public enum AppGroup {
    public static let defaultIdentifier = "group.io.github.lswlc33.zeehocoui.ios"
    private static let legacyPrefix = "group.io.github.lswlc33." + "dashboard"

    public struct ResolutionResult: Equatable, Sendable {
        public let identifier: String
        public let source: String
        public let available: Bool
    }

    public static func current(
        bundle: Bundle = .main,
        containerProbe: (String) -> URL? = { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }
    ) -> String {
        resolve(bundle: bundle, containerProbe: containerProbe).identifier
    }

    public static func resolution(
        bundle: Bundle = .main,
        containerProbe: (String) -> URL? = { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }
    ) -> [String: Any] {
        let result = resolve(bundle: bundle, containerProbe: containerProbe)
        return ["identifier": result.identifier, "source": result.source, "available": result.available]
    }

    public static func resolve(
        bundle: Bundle = .main,
        containerProbe: (String) -> URL? = { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }
    ) -> ResolutionResult {
        if containerProbe(defaultIdentifier) != nil {
            return ResolutionResult(identifier: defaultIdentifier, source: "coui_isolated", available: true)
        }

        let searchBundles = candidateBundles(from: bundle)

        // 1. Explicit Info.plist override (ZeehoAppGroupIdentifier)
        for target in searchBundles {
            if let explicit = target.object(forInfoDictionaryKey: "ZeehoAppGroupIdentifier") as? String,
               let candidate = sanitizedGroupIdentifier(explicit),
               containerProbe(candidate) != nil {
                return ResolutionResult(identifier: candidate, source: "info_plist", available: true)
            }
        }

        // 2. AltStore / SideStore resigned App Groups (ALTAppGroups)
        for target in searchBundles {
            if let groups = target.object(forInfoDictionaryKey: "ALTAppGroups") as? [String] {
                for raw in groups {
                    if let candidate = sanitizedGroupIdentifier(raw), containerProbe(candidate) != nil {
                        return ResolutionResult(identifier: candidate, source: "alt_app_groups", available: true)
                    }
                }
            }
        }

        // 3. Provisioning profile entitlements (Sideloadly / ESign / personal dev resigning)
        for target in searchBundles {
            for raw in provisioningProfileAppGroups(in: target) {
                if let candidate = sanitizedGroupIdentifier(raw), containerProbe(candidate) != nil {
                    return ResolutionResult(identifier: candidate, source: "provisioning_profile", available: true)
                }
            }
        }

        // 4. Derived from host app bundle identifier (covers tools that strip mobileprovision or rename bundle ID)
        for raw in derivedBundleCandidates(from: searchBundles) {
            if let candidate = sanitizedGroupIdentifier(raw), containerProbe(candidate) != nil {
                return ResolutionResult(identifier: candidate, source: "bundle_derived", available: true)
            }
        }

        return ResolutionResult(identifier: defaultIdentifier, source: "coui_isolated", available: false)
    }

    private static func sanitizedGroupIdentifier(_ raw: String) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("group."),
              !trimmed.contains("$("),
              !trimmed.contains("*"),
              trimmed.count <= 160,
              trimmed != legacyPrefix,
              !trimmed.hasPrefix(legacyPrefix + ".") else {
            return nil
        }
        return trimmed
    }

    /// Returns [bundle] plus its enclosing host .app bundle when running inside an app extension (.appex).
    private static func candidateBundles(from bundle: Bundle) -> [Bundle] {
        var result: [Bundle] = [bundle]
        var url = bundle.bundleURL
        if url.pathExtension == "appex" {
            // Typical layout: Host.app/PlugIns/Widgets.appex
            let parent = url.deletingLastPathComponent().deletingLastPathComponent()
            if parent.pathExtension == "app", let hostBundle = Bundle(url: parent), hostBundle != bundle {
                result.append(hostBundle)
            }
        } else {
            // Walk up at most 3 levels in case of nested bundle layout
            for _ in 0..<3 {
                url = url.deletingLastPathComponent()
                if url.pathExtension == "app", let hostBundle = Bundle(url: url), hostBundle != bundle {
                    result.append(hostBundle)
                    break
                }
            }
        }
        return result
    }

    private static func derivedBundleCandidates(from bundles: [Bundle]) -> [String] {
        var seen = Set<String>()
        var out: [String] = []
        func appendUnique(_ value: String) {
            if seen.insert(value).inserted { out.append(value) }
        }
        for target in bundles {
            guard let bid = target.bundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !bid.isEmpty else { continue }
            let base = stripExtensionSuffix(bid)
            appendUnique("group.\(base)")
            appendUnique("group.\(base).ios")
            if base != bid {
                appendUnique("group.\(bid)")
            }
        }
        return out
    }

    private static func stripExtensionSuffix(_ bundleId: String) -> String {
        for suffix in [".widgets", ".widget", ".broadcast", ".liveactivity", ".extension"] {
            if bundleId.hasSuffix(suffix) {
                return String(bundleId.dropLast(suffix.count))
            }
        }
        return bundleId
    }

    private static func provisioningProfileAppGroups(in bundle: Bundle) -> [String] {
        guard let url = bundle.url(forResource: "embedded", withExtension: "mobileprovision"),
              let data = try? Data(contentsOf: url),
              data.count <= 2 * 1024 * 1024 else {
            return []
        }
        let startMarker = Data("<plist".utf8)
        let endMarker = Data("</plist>".utf8)
        guard let start = data.range(of: startMarker)?.lowerBound,
              let end = data.range(of: endMarker, options: [], in: start..<data.endIndex)?.upperBound else {
            return []
        }
        let plistData = data.subdata(in: start..<end)
        guard let root = try? PropertyListSerialization.propertyList(from: plistData, options: [], format: nil) as? [String: Any],
              let entitlements = root["Entitlements"] as? [String: Any],
              let groups = entitlements["com.apple.security.application-groups"] as? [String] else {
            return []
        }
        return groups
    }
}
