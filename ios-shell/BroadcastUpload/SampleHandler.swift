import AVFoundation
import CoreGraphics
import CoreImage
import Foundation
import ImageIO
import ReplayKit

private enum ScreenCastShared {
    private static let defaultGroup = "group.io.github.lswlc33.zeehocoui.ios"
    private static let legacyPrefix = "group.io.github.lswlc33." + "dashboard"
    private static let stateKey = "zeehocoui.screen-cast.state.v1"
    private static let commandKey = "zeehocoui.screen-cast.command.v1"
    private static let logKey = "zeehocoui.screen-cast.log.v1"
    private static let previewSeqKey = "zeehocoui.screen-cast.preview-seq.v1"
    private static let previewFileName = "screen-cast-preview.jpg"
    private static let logLock = NSLock()
    private static var previewSeq: Int64 = 0
    private static let groupCache = CastGroupCache()

    static func log(_ event: String, count: Int? = nil) {
        guard let defaults else { return }
        logLock.lock()
        defer { logLock.unlock() }
        var rows: [[String: Any]] = []
        if let text = defaults.string(forKey: logKey),
           let loaded = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [[String: Any]] {
            rows = loaded
        }
        var row: [String: Any] = ["event": event, "at": Int64(Date().timeIntervalSince1970 * 1000)]
        if let count { row["count"] = count }
        rows.append(row)
        if let data = try? JSONSerialization.data(withJSONObject: Array(rows.suffix(100))) {
            defaults.set(String(decoding: data, as: UTF8.self), forKey: logKey)
            defaults.synchronize()
        }
    }

    private static var resolvedGroup: CastGroupCache.Group? {
        groupCache.resolve(findGroup)
    }

    private static func findGroup() -> CastGroupCache.Group? {
        for identifier in candidates {
            if let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: identifier) {
                return (identifier, url)
            }
        }
        return nil
    }

    private static var defaults: UserDefaults? {
        guard let resolved = resolvedGroup else { return nil }
        return UserDefaults(suiteName: resolved.identifier)
    }

    private static var candidates: [String] {
        var seen = Set<String>()
        var result: [String] = []
        func add(_ raw: String?) {
            guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
                  trimmed.hasPrefix("group."),
                  !trimmed.contains("$("),
                  !trimmed.contains("*"),
                  trimmed.count <= 160,
                  trimmed != legacyPrefix,
                  !trimmed.hasPrefix(legacyPrefix + "."),
                  seen.insert(trimmed).inserted else { return }
            result.append(trimmed)
        }
        add(defaultGroup)
        var bundles: [Bundle] = [Bundle.main]
        var url = Bundle.main.bundleURL
        if url.pathExtension == "appex" {
            url = url.deletingLastPathComponent().deletingLastPathComponent()
            if let host = Bundle(url: url), host != Bundle.main { bundles.append(host) }
        }
        for bundle in bundles {
            add(bundle.object(forInfoDictionaryKey: "ZeehoAppGroupIdentifier") as? String)
            if let groups = bundle.object(forInfoDictionaryKey: "ALTAppGroups") as? [String] {
                groups.forEach { add($0) }
            }
            for raw in provisioningAppGroups(in: bundle) { add(raw) }
        }
        for bundle in bundles {
            guard let bid = bundle.bundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines), !bid.isEmpty else { continue }
            let base = stripSuffix(bid)
            add("group.\(base)")
            add("group.\(base).ios")
            if base != bid { add("group.\(bid)") }
        }
        return result
    }

    private static func stripSuffix(_ bid: String) -> String {
        for suffix in [".broadcast", ".widgets", ".widget", ".liveactivity", ".extension"] {
            if bid.hasSuffix(suffix) { return String(bid.dropLast(suffix.count)) }
        }
        return bid
    }

    private static func provisioningAppGroups(in bundle: Bundle) -> [String] {
        guard let url = bundle.url(forResource: "embedded", withExtension: "mobileprovision"),
              let data = try? Data(contentsOf: url), data.count <= 2 * 1024 * 1024 else { return [] }
        let startMarker = Data("<plist".utf8)
        let endMarker = Data("</plist>".utf8)
        guard let start = data.range(of: startMarker)?.lowerBound,
              let end = data.range(of: endMarker, options: [], in: start..<data.endIndex)?.upperBound else { return [] }
        let plist = data.subdata(in: start..<end)
        guard let root = try? PropertyListSerialization.propertyList(from: plist, options: [], format: nil) as? [String: Any],
              let ent = root["Entitlements"] as? [String: Any],
              let groups = ent["com.apple.security.application-groups"] as? [String] else { return [] }
        return groups
    }

    static func heartbeat() {
        defaults?.set(Date().timeIntervalSince1970, forKey: "zeehocoui.screen-cast.heartbeat.v1")
    }

    static func output(_ flags: Int) {
        defaults?.set(flags, forKey: InstrumentCastServer.outputKey)
    }

    static func publish(_ state: String) {
        guard let defaults else { return }
        log(state)
        defaults.set(state, forKey: stateKey)
        defaults.synchronize()
    }

    static func writePreviewFrame(_ jpeg: Data) {
        guard let resolved = resolvedGroup else { return }
        let target = resolved.url.appendingPathComponent(previewFileName)
        do {
            try jpeg.write(to: target, options: .atomic)
            previewSeq &+= 1
            if let defaults = UserDefaults(suiteName: resolved.identifier) {
                defaults.set(previewSeq, forKey: previewSeqKey)
            }
        } catch {}
    }

    static func clearPreviewFrame() {
        // Pause/resume and restart must invalidate host decodes even if polling missed the zero.
        previewSeq = CastPreviewSequence.newEpoch(after: previewSeq)
        guard let resolved = resolvedGroup else { return }
        let target = resolved.url.appendingPathComponent(previewFileName)
        try? FileManager.default.removeItem(at: target)
        if let defaults = UserDefaults(suiteName: resolved.identifier) {
            defaults.set(Int64(0), forKey: previewSeqKey)
            defaults.synchronize()
        }
    }

    static func stopRequested(after timestamp: Double) -> Bool {
        guard let defaults, let data = defaults.data(forKey: commandKey),
              let command = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              command["action"] as? String == "stop",
              let createdAt = command["createdAt"] as? Double,
              createdAt >= timestamp else { return false }
        return true
    }

    static func clearCommand() {
        defaults?.removeObject(forKey: commandKey)
        defaults?.synchronize()
    }
}

final class SampleHandler: RPBroadcastSampleHandler {
    private let server = InstrumentCastServer()
    private let previewContext = CIContext(options: [.cacheIntermediates: false, .useSoftwareRenderer: false])
    private var previewSent = false
    private var lastPreviewAt: CFAbsoluteTime = 0
    private var commandTimer: DispatchSourceTimer?
    private var startedAt = 0.0
    private var paused = false
    private var listening = false

    override func broadcastStarted(withSetupInfo setupInfo: [String : NSObject]?) {
        startedAt = Date().timeIntervalSince1970
        ScreenCastShared.clearPreviewFrame()
        ScreenCastShared.clearCommand()
        ScreenCastShared.output(0)
        ScreenCastShared.heartbeat()
        ScreenCastShared.publish("starting")
        server.log = ScreenCastShared.log
        server.onOutput = ScreenCastShared.output
        server.onPreview = { [weak self] image, orientation in
            self?.publishPreviewIfNeeded(image, orientation: orientation)
        }
        startCommandTimer()
        server.start { [weak self] error in
            guard let self, self.commandTimer != nil else { return }
            if let error {
                self.finish(state: "failed", error: error)
                return
            }
            self.listening = true
            if !self.paused { ScreenCastShared.publish("active") }
        }
    }

    override func broadcastPaused() {
        server.queue.async {
            guard self.commandTimer != nil else { return }
            self.paused = true
            self.server.setPaused(true)
            ScreenCastShared.clearPreviewFrame()
            self.lastPreviewAt = 0
            ScreenCastShared.publish("paused")
        }
    }

    override func broadcastResumed() {
        server.queue.async {
            guard self.commandTimer != nil else { return }
            self.paused = false
            self.server.setPaused(false)
            ScreenCastShared.publish(self.listening ? "active" : "starting")
        }
    }

    override func broadcastFinished() {
        server.queue.sync { finish(state: "stopped") }
    }

    private func finish(state: String, error: Error? = nil) {
        guard let timer = commandTimer else { return }
        timer.cancel()
        commandTimer = nil
        server.stopLocked()
        ScreenCastShared.clearPreviewFrame()
        ScreenCastShared.publish(state)
        if let error {
            DispatchQueue.main.async { self.finishBroadcastWithError(error) }
        }
    }

    private func startCommandTimer() {
        let timer = DispatchSource.makeTimerSource(queue: server.queue)
        timer.schedule(deadline: .now() + .seconds(1), repeating: .seconds(1))
        timer.setEventHandler { [weak self] in
            guard let self, self.commandTimer != nil else { return }
            ScreenCastShared.heartbeat()
            guard ScreenCastShared.stopRequested(after: self.startedAt) else { return }
            self.finish(state: "stopped", error: NSError(
                domain: "ZeehoScreenCast", code: 1,
                userInfo: [NSLocalizedDescriptionKey: "Screen broadcast stopped"]
            ))
        }
        commandTimer = timer
        timer.resume()
    }

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer, with sampleBufferType: RPSampleBufferType) {
        guard sampleBufferType == .video, let image = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        server.append(image, orientation: Self.sampleOrientation(sampleBuffer))
    }

    private static func sampleOrientation(_ sample: CMSampleBuffer) -> CGImagePropertyOrientation {
        guard let raw = CMGetAttachment(sample, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber,
              let orientation = CGImagePropertyOrientation(rawValue: raw.uint32Value) else { return .up }
        return orientation
    }

    private func publishPreviewIfNeeded(_ image: CVPixelBuffer, orientation: CGImagePropertyOrientation) {
        let now = CFAbsoluteTimeGetCurrent()
        if previewSent && now - lastPreviewAt < 0.15 { return }
        lastPreviewAt = now
        autoreleasepool {
            let rawImage = CIImage(cvPixelBuffer: image)
            let ciImage = orientation == .up ? rawImage : rawImage.oriented(orientation)
            let extent = ciImage.extent
            guard extent.width > 0, extent.height > 0 else { return }
            let maxEdge: CGFloat = 480
            let scale = min(1.0, maxEdge / max(extent.width, extent.height))
            let outputImage = scale < 1.0 ? ciImage.transformed(by: CGAffineTransform(scaleX: scale, y: scale)) : ciImage
            let colorSpace = CGColorSpaceCreateDeviceRGB()
            let options: [CIImageRepresentationOption: Any] = [
                CIImageRepresentationOption(rawValue: kCGImageDestinationLossyCompressionQuality as String): 0.65,
            ]
            if let jpeg = previewContext.jpegRepresentation(of: outputImage, colorSpace: colorSpace, options: options), !jpeg.isEmpty {
                ScreenCastShared.writePreviewFrame(jpeg)
                if !previewSent {
                    previewSent = true
                    ScreenCastShared.log("preview-ready", count: jpeg.count)
                }
            }
        }
    }
}
