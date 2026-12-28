import AVFoundation
import CoreGraphics
import CoreImage
import Foundation
import ImageIO
import Network
import ReplayKit
import Security
import VideoToolbox
import os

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

    private static var resolvedGroup: (identifier: String, url: URL)? {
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
        previewSeq = 0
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
    private let server = ReplayCastServer()
    private var commandTimer: DispatchSourceTimer?
    private var startedAt = 0.0

    override func broadcastStarted(withSetupInfo setupInfo: [String : NSObject]?) {
        startedAt = Date().timeIntervalSince1970
        ScreenCastShared.clearPreviewFrame()
        ScreenCastShared.publish("starting")
        startCommandTimer()
        server.start { [weak self] error in
            if let error {
                ScreenCastShared.publish("failed")
                self?.finishBroadcastWithError(error)
            } else {
                ScreenCastShared.publish("active")
            }
        }
    }

    override func broadcastPaused() {
        server.setPaused(true)
        ScreenCastShared.publish("paused")
    }

    override func broadcastResumed() {
        server.setPaused(false)
        ScreenCastShared.publish("active")
    }

    override func broadcastFinished() {
        stopCommandTimer()
        server.stop()
        ScreenCastShared.clearPreviewFrame()
        ScreenCastShared.publish("stopped")
    }

    private func startCommandTimer() {
        stopCommandTimer()
        let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
        timer.schedule(deadline: .now() + .milliseconds(500), repeating: .milliseconds(500))
        timer.setEventHandler { [weak self] in
            guard let self, ScreenCastShared.stopRequested(after: self.startedAt) else { return }
            ScreenCastShared.clearCommand()
            DispatchQueue.main.async { [weak self] in
                self?.finishBroadcastWithError(NSError(
                    domain: "ZeehoScreenCast",
                    code: 1,
                    userInfo: [NSLocalizedDescriptionKey: "Screen broadcast stopped"]
                ))
            }
        }
        timer.resume()
        commandTimer = timer
    }

    private func stopCommandTimer() {
        commandTimer?.cancel()
        commandTimer = nil
    }

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer, with sampleBufferType: RPSampleBufferType) {
        guard sampleBufferType == .video else { return }
        server.append(sampleBuffer)
    }
}

private final class ReplayCastServer {
    private let queue = DispatchQueue(label: "io.github.lswlc33.zeehocoui.broadcast", qos: .userInitiated)
    private let logger = Logger(subsystem: "io.github.lswlc33.zeehocoui.broadcast", category: "ReplayCast")
    private let previewContext = CIContext(options: [.cacheIntermediates: false, .useSoftwareRenderer: false])
    private let phoneUUID = UUID().uuidString
    private var listeners: [NWListener] = []
    private var connections: [NWConnection] = []
    private var keepaliveTimers: [DispatchSourceTimer] = []
    private var config: CastWire.CaptureConfig?
    private var encoder: VTCompressionSession?
    private var transferSession: VTPixelTransferSession?
    private var pixelPool: CVPixelBufferPool?
    private var poolWidth = 0
    private var poolHeight = 0
    private var rsaPrivateKey: SecKey?
    private var rsaPublicKeySPKI: Data?
    private var lastVideoBuffer: CVPixelBuffer?
    private var lastOrientation: CGImagePropertyOrientation = .up
    private var pendingDataConnection: NWConnection?
    private var pendingDataPulls = 0
    private var latestFrame: Data?
    private var sentFirstFrame = false
    private var previewSent = false
    private var lastPreviewAt: CFAbsoluteTime = 0
    private var frameIndex: Int32 = 0
    private var paused = false
    private var started = false
    private var startReported = false
    private var listenersReady = 0

    func start(completion: @escaping (Error?) -> Void) {
        queue.async {
            self.ensureSessionKeyPair()
            do {
                let endpoints = [(CastWire.portControl, "control"), (CastWire.portMedia, "media"), (CastWire.portData, "data")]
                for (port, name) in endpoints {
                    let listener = try NWListener(using: .tcp, on: NWEndpoint.Port(rawValue: UInt16(port))!)
                    listener.newConnectionHandler = { [weak self] connection in self?.accept(connection, channel: name) }
                    listener.stateUpdateHandler = { [weak self] state in
                        guard let self, !self.startReported else { return }
                        if case .ready = state {
                            self.listenersReady += 1
                            if self.listenersReady == endpoints.count {
                                self.startReported = true
                                self.logger.info("broadcast upload listeners ready on 10920/10921/10922")
                                completion(nil)
                            }
                        }
                        if case .failed = state {
                            self.startReported = true
                            self.stopLocked()
                            completion(NSError(domain: "ReplayCastListener", code: 1))
                        }
                    }
                    listener.start(queue: self.queue)
                    self.listeners.append(listener)
                }
            } catch {
                self.stopLocked()
                completion(error)
            }
        }
    }
    func setPaused(_ value: Bool) { queue.async { self.paused = value } }

    func append(_ sample: CMSampleBuffer) {
        let orientation = Self.sampleOrientation(sample)
        queue.async {
            guard !self.paused, let image = CMSampleBufferGetImageBuffer(sample) else { return }
            self.lastVideoBuffer = image
            self.lastOrientation = orientation
            // Always export a throttled preview frame to the shared App Group so the host app
            // preview card renders live screen content even before a vehicle connects.
            self.publishPreviewIfNeeded(image, orientation: orientation)
            self.encodeBuffer(image, orientation: orientation, pts: CMSampleBufferGetPresentationTimeStamp(sample), forceKeyFrame: self.latestFrame == nil)
        }
    }

    private static func sampleOrientation(_ sample: CMSampleBuffer) -> CGImagePropertyOrientation {
        guard let raw = CMGetAttachment(sample, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber,
              let orientation = CGImagePropertyOrientation(rawValue: raw.uint32Value) else { return .up }
        return orientation
    }

    private func encodeBuffer(_ image: CVPixelBuffer, orientation: CGImagePropertyOrientation, pts: CMTime, forceKeyFrame: Bool) {
        guard let encoder = self.encoder, let config = self.config else { return }
        guard let target = self.scaledPixelBuffer(from: image, orientation: orientation, width: config.width, height: config.height) else {
            self.logger.error("Failed to scale ReplayKit frame to negotiated encoder dimensions")
            return
        }
        let props: CFDictionary? = forceKeyFrame ? ([kVTEncodeFrameOptionKey_ForceKeyFrame: kCFBooleanTrue] as CFDictionary) : nil
        VTCompressionSessionEncodeFrame(encoder, imageBuffer: target, presentationTimeStamp: pts, duration: .invalid, frameProperties: props, sourceFrameRefcon: nil, infoFlagsOut: nil)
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

    private func prepareScaler(width: Int, height: Int) {
        if transferSession == nil {
            var session: VTPixelTransferSession?
            if VTPixelTransferSessionCreate(allocator: kCFAllocatorDefault, pixelTransferSessionOut: &session) == noErr, let session {
                VTSessionSetProperty(session, key: kVTPixelTransferPropertyKey_ScalingMode, value: kVTScalingMode_Letterbox)
                transferSession = session
            }
        }
        if pixelPool == nil || poolWidth != width || poolHeight != height {
            pixelPool = nil
            let attrs: [CFString: Any] = [
                kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA,
                kCVPixelBufferWidthKey: width,
                kCVPixelBufferHeightKey: height,
                kCVPixelBufferIOSurfacePropertiesKey: [:],
            ]
            var pool: CVPixelBufferPool?
            if CVPixelBufferPoolCreate(kCFAllocatorDefault, nil, attrs as CFDictionary, &pool) == kCVReturnSuccess {
                pixelPool = pool
                poolWidth = width
                poolHeight = height
            }
        }
    }

    private func scaledPixelBuffer(from source: CVPixelBuffer, orientation: CGImagePropertyOrientation, width: Int, height: Int) -> CVPixelBuffer? {
        if orientation == .up && CVPixelBufferGetWidth(source) == width && CVPixelBufferGetHeight(source) == height {
            return source
        }
        prepareScaler(width: width, height: height)
        guard let pool = pixelPool else { return nil }
        var dest: CVPixelBuffer?
        guard CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, pool, &dest) == kCVReturnSuccess, let dest else { return nil }
        if orientation == .up, let session = transferSession {
            guard VTPixelTransferSessionTransferImage(session, from: source, to: dest) == noErr else { return nil }
            return dest
        }
        autoreleasepool {
            let oriented = CIImage(cvPixelBuffer: source).oriented(orientation)
            let srcExtent = oriented.extent
            let targetRect = CGRect(x: 0, y: 0, width: width, height: height)
            let scale = min(targetRect.width / max(1, srcExtent.width), targetRect.height / max(1, srcExtent.height))
            let dx = (targetRect.width - srcExtent.width * scale) * 0.5 - srcExtent.origin.x * scale
            let dy = (targetRect.height - srcExtent.height * scale) * 0.5 - srcExtent.origin.y * scale
            let fitted = oriented.transformed(by: CGAffineTransform(scaleX: scale, y: scale).translatedBy(x: dx / scale, y: dy / scale))
            let composed = fitted.composited(over: CIImage(color: .black).cropped(to: targetRect))
            previewContext.render(composed, to: dest, bounds: targetRect, colorSpace: CGColorSpaceCreateDeviceRGB())
        }
        return dest
    }

    private func createEncoder(config: CastWire.CaptureConfig) {
        guard config.encoder == Int32(CastWire.codecAVC) else { return }
        var session: VTCompressionSession?
        let status = VTCompressionSessionCreate(allocator: kCFAllocatorDefault, width: Int32(config.width), height: Int32(config.height), codecType: kCMVideoCodecType_H264, encoderSpecification: nil, imageBufferAttributes: nil, compressedDataAllocator: nil, outputCallback: replayCastOutput, refcon: Unmanaged.passUnretained(self).toOpaque(), compressionSessionOut: &session)
        guard status == noErr, let session else {
            logger.error("VideoToolbox H.264 session creation failed: \(status)")
            return
        }
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_Baseline_AutoLevel)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: NSNumber(value: config.fps))
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_AverageBitRate, value: NSNumber(value: config.bitrate))
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: NSNumber(value: 1))
        let prepared = VTCompressionSessionPrepareToEncodeFrames(session)
        guard prepared == noErr else {
            VTCompressionSessionInvalidate(session)
            logger.error("VideoToolbox prepare failed")
            return
        }
        self.encoder = session
        prepareScaler(width: config.width, height: config.height)
    }

    private func ensureSessionKeyPair() {
        guard rsaPrivateKey == nil else { return }
        let attrs: [CFString: Any] = [
            kSecAttrKeyType: kSecAttrKeyTypeRSA,
            kSecAttrKeySizeInBits: 1024,
        ]
        var error: Unmanaged<CFError>?
        guard let priv = SecKeyCreateRandomKey(attrs as CFDictionary, &error),
              let pub = SecKeyCopyPublicKey(priv),
              let pkcs1 = SecKeyCopyExternalRepresentation(pub, &error) as Data? else { return }
        rsaPrivateKey = priv
        rsaPublicKeySPKI = Self.wrapRSAPublicKeySPKI(pkcs1)
    }

    private static func wrapRSAPublicKeySPKI(_ pkcs1: Data) -> Data {
        // ASN.1 SubjectPublicKeyInfo header for rsaEncryption OID (1.2.840.113549.1.1.1)
        let algId = Data([0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00])
        var bitStringBody = Data([0x00])
        bitStringBody.append(pkcs1)
        let bitString = asn1(tag: 0x03, content: bitStringBody)
        var seqBody = Data()
        seqBody.append(algId)
        seqBody.append(bitString)
        return asn1(tag: 0x30, content: seqBody)
    }

    private static func asn1(tag: UInt8, content: Data) -> Data {
        var out = Data([tag])
        let len = content.count
        if len < 128 {
            out.append(UInt8(len))
        } else if len < 256 {
            out.append(contentsOf: [0x81, UInt8(len)])
        } else {
            out.append(contentsOf: [0x82, UInt8((len >> 8) & 0xff), UInt8(len & 0xff)])
        }
        out.append(content)
        return out
    }

    private func signHuid(_ huid: String) -> Data? {
        ensureSessionKeyPair()
        guard let priv = rsaPrivateKey else { return nil }
        let payload = Data(huid.utf8)
        let blockSize = SecKeyGetBlockSize(priv)
        guard payload.count <= blockSize - 11 else { return nil }
        // PKCS#1 v1.5 block type 1 padding matching Java RSA/ECB/PKCS1Padding private-key encrypt.
        var padded = Data([0x00, 0x01])
        padded.append(Data(repeating: 0xff, count: blockSize - 3 - payload.count))
        padded.append(0x00)
        padded.append(payload)
        var error: Unmanaged<CFError>?
        return SecKeyCreateSignature(priv, .rsaSignatureRaw, padded as CFData, &error) as Data?
    }

    private func phoneInfoReply(for body: Data) -> Data? {
        guard let obj = try? JSONSerialization.jsonObject(with: body) as? [String: Any],
              let huid = obj["HUID"] as? String, !huid.isEmpty,
              let pubSpki = rsaPublicKeySPKI,
              let signed = signHuid(huid) else { return nil }
        let reply: [String: Any] = [
            "pxcVersion": "1.0.2",
            "phoneUUID": phoneUUID,
            "phoneBrand": "Apple",
            "phoneModel": "iPhone",
            "phoneOsVersion": ProcessInfo.processInfo.operatingSystemVersionString,
            "phoneOs": "Android",
            "package": "io.github.lswlc33.zeehocoui",
            "versionCode": Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "") ?? 87,
            "token": 0,
            "pubkey": pubSpki.base64EncodedString(),
            "encryptedHUID": signed.base64EncodedString(),
            "bluetoothName": "",
            "supportH264IFrame": true,
            "supportFunctionEx": 1073741952,
        ]
        return try? JSONSerialization.data(withJSONObject: reply)
    }

    private func startKeepalive(on connection: NWConnection) {
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + .seconds(1), repeating: .seconds(1))
        timer.setEventHandler { [weak self, weak connection] in
            guard let self, let connection else { return }
            try? self.send(CastWire.ControlFrame(type: CastWire.msgPing), on: connection)
        }
        timer.resume()
        keepaliveTimers.append(timer)
    }

    private func accept(_ connection: NWConnection, channel: String) {
        ScreenCastShared.log("\(channel)-connected")
        connections.append(connection)
        connection.start(queue: queue)
        receive(connection, channel: channel, buffer: Data())
    }

    private func receive(_ connection: NWConnection, channel: String, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] chunk, _, complete, error in
            guard let self else { connection.cancel(); return }
            var bytes = buffer
            if let chunk { bytes.append(chunk) }
            if error != nil {
                ScreenCastShared.log("connection-failed")
                self.logger.error("broadcast client connection failed")
                connection.cancel()
                return
            }
            do {
                let consumed = try self.consume(bytes, connection: connection, channel: channel)
                bytes.removeFirst(consumed)
                if complete { connection.cancel(); return }
                self.receive(connection, channel: channel, buffer: bytes)
            } catch {
                ScreenCastShared.log("protocol-failed")
                self.logger.error("broadcast client sent an invalid protocol frame")
                connection.cancel()
            }
        }
    }

    private func consume(_ bytes: Data, connection: NWConnection, channel: String) throws -> Int {
        if channel == "control" {
            guard bytes.count >= CastWire.controlHeader else { return 0 }
            let count = Int(bytes.readI32LE(at: 4))
            guard count >= CastWire.controlMin, count <= CastWire.controlMax else { throw CastWire.CodecError.invalidControlLength(count) }
            guard bytes.count >= count else { return 0 }
            guard let request = try CastWire.decodeControlFrame(bytes) else { return count }
            switch request.type {
            case CastWire.msgPing, CastWire.msgAck, CastWire.msgInfoA, CastWire.msgInfoB, CastWire.msgQuerySpeed, CastWire.msgRunningLog, 0x00010740, 0x00010040:
                try send(CastWire.ControlFrame(type: request.type + 1, code: request.code), on: connection)
                if request.type == CastWire.msgInfoB {
                    try send(CastWire.ControlFrame(type: CastWire.msgMirrorControl, body: Data("{\"control\":1}".utf8)), on: connection)
                    startKeepalive(on: connection)
                }
            case CastWire.msgClientInfoRequest:
                if let reply = phoneInfoReply(for: request.body) {
                    try send(CastWire.ControlFrame(type: CastWire.msgClientInfo, code: request.code, body: reply), on: connection)
                    ScreenCastShared.log("identity-replied")
                } else {
                    logger.error("control client info request missing HUID; request left unanswered")
                }
            case 0x00010450:
                let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
                let offsetMs = Int64(TimeZone.current.secondsFromGMT()) * 1000
                let payload: [String: Any] = ["time": nowMs, "currentTime": nowMs + offsetMs, "currentTimeZone": TimeZone.current.identifier]
                if let data = try? JSONSerialization.data(withJSONObject: payload) {
                    try send(CastWire.ControlFrame(type: request.type + 1, code: request.code, body: data), on: connection)
                }
            case CastWire.msgSerialCheck:
                // Serial check requires a verified vehicle serial. No fabricated identity/authorization.
                try send(CastWire.ControlFrame(type: CastWire.msgSerialAck, code: request.code), on: connection)
            case CastWire.msgStartSignal:
                logger.info("vehicle start signal received")
            default: break
            }
            return count
        }
        guard bytes.count >= CastWire.mediaHeader else { return 0 }
        let bodyLength = Int(bytes.readU16LE(at: 2))
        let count = CastWire.mediaHeader + bodyLength
        guard bytes.count >= count else { return 0 }
        guard let request = try CastWire.decodeMediaFrame(bytes) else { return count }
        if channel == "media" {
            try handleMedia(request, connection: connection)
            return count
        }
        guard request.command == CastWire.cmdPullFrame else { return count }
        pendingDataConnection = connection
        pendingDataPulls += 1
        flushPendingDataPull()
        return count
    }

    private func handleMedia(_ request: CastWire.MediaFrame, connection: NWConnection) throws {
        switch request.command {
        case CastWire.cmdConfigure:
            let next = try CastWire.CaptureConfig.parse(request.body)
            guard next.encoder == Int32(CastWire.codecAVC), next.fps > 0, next.bitrate > 0 else { throw NSError(domain: "ReplayCastConfiguration", code: 1) }
            if let encoder { VTCompressionSessionInvalidate(encoder); self.encoder = nil }
            latestFrame = nil
            sentFirstFrame = false
            started = false
            frameIndex = 0
            config = next
            createEncoder(config: next)
            guard encoder != nil else { throw NSError(domain: "ReplayCastConfiguration", code: 2) }
            ScreenCastShared.log("encoder-ready", count: Int(next.fps))
            logger.info("media configuration accepted by VideoToolbox")
            let fullReply = CastWire.CaptureConfig.encoderReply(codec: Int32(CastWire.codecAVC), width: next.width, height: next.height, extendedAck: next.extended)
            let response = next.extended ? fullReply : fullReply.prefix(8)
            try send(CastWire.MediaFrame(command: CastWire.cmdConfigureAck, serial: request.serial, body: Data(response)).encoded(), on: connection)
        case CastWire.cmdHeartbeatA:
            try send(CastWire.MediaFrame(command: CastWire.cmdHeartbeatAReply, serial: request.serial, body: CastWire.heartbeatReply).encoded(), on: connection)
        case CastWire.cmdHeartbeatB:
            try send(CastWire.MediaFrame(command: CastWire.cmdHeartbeatBReply, serial: request.serial).encoded(), on: connection)
        case CastWire.cmdViewConfig:
            try send(CastWire.MediaFrame(command: CastWire.cmdViewConfigReply, serial: request.serial, body: Data(CastWire.viewConfigReplyJSON.utf8)).encoded(), on: connection)
        case CastWire.cmdStart:
            guard config != nil, encoder != nil else {
                logger.error("start rejected: no matching ReplayKit frame has initialized the encoder")
                throw NSError(domain: "ReplayCastConfiguration", code: 3)
            }
            started = true
            logger.info("media start accepted; frame pull is active")
            try send(CastWire.MediaFrame(command: CastWire.cmdStartAck, serial: request.serial).encoded(), on: connection)
            if let last = lastVideoBuffer {
                let nowPts = CMTime(seconds: CFAbsoluteTimeGetCurrent(), preferredTimescale: 90_000)
                encodeBuffer(last, orientation: lastOrientation, pts: nowPts, forceKeyFrame: true)
            }
            flushPendingDataPull()
        default: break
        }
    }

    private func send(_ frame: CastWire.ControlFrame, on connection: NWConnection) throws { try send(frame.encoded(), on: connection) }
    private func send(_ data: Data, on connection: NWConnection) throws { connection.send(content: data, completion: .contentProcessed { _ in }) }

    fileprivate func encodedFrame(_ sample: CMSampleBuffer) {
        queue.async { [weak self] in
            guard let self, self.started else { return }
            guard CMSampleBufferDataIsReady(sample) else { return }
            guard let block = CMSampleBufferGetDataBuffer(sample) else { return }
            var total = 0
            var lengthAtOffset = 0
            var pointer: UnsafeMutablePointer<Int8>?
            let status = CMBlockBufferGetDataPointer(block, atOffset: 0, lengthAtOffsetOut: &lengthAtOffset, totalLengthOut: &total, dataPointerOut: &pointer)
            guard status == noErr, let pointer else { return }
            var output = Data()
            let bytes = UnsafeRawBufferPointer(start: pointer, count: total)
            var offset = 0
            while offset + 4 <= total {
                let b0 = UInt32(bytes[offset])
                let b1 = UInt32(bytes[offset + 1])
                let b2 = UInt32(bytes[offset + 2])
                let b3 = UInt32(bytes[offset + 3])
                let length = Int((b0 << 24) | (b1 << 16) | (b2 << 8) | b3)
                offset += 4
                guard offset + length <= total else { return }
                output.append(contentsOf: [0, 0, 0, 1])
                output.append(contentsOf: bytes[offset..<(offset + length)])
                offset += length
            }
            guard !output.isEmpty else { return }
            if let description = CMSampleBufferGetFormatDescription(sample), CMFormatDescriptionGetMediaSubType(description) == kCMVideoCodecType_H264 {
                let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]]
                if attachments?.first?[kCMSampleAttachmentKey_NotSync] as? Bool != true {
                    output = self.parameterSetsData(description) + output
                }
            }
            if self.latestFrame == nil { ScreenCastShared.log("first-frame", count: output.count) }
            self.latestFrame = output
            self.flushPendingDataPull()
        }
    }

    private func flushPendingDataPull() {
        guard started, pendingDataPulls > 0, let frame = latestFrame, let connection = pendingDataConnection else { return }
        pendingDataPulls -= 1
        var payload = CastWire.encodeFramePacket(frame, index: frameIndex, extended: config?.extended == true)
        if config?.extended == true { frameIndex &+= 1 }
        if !sentFirstFrame {
            if config?.extended != true {
                payload = Data(repeating: 0, count: 8) + payload
            }
            sentFirstFrame = true
            let byteCount = payload.count
            connection.send(content: payload, completion: .contentProcessed { error in
                ScreenCastShared.log(error == nil ? "first-frame-sent" : "connection-failed", count: byteCount)
            })
        } else {
            connection.send(content: payload, completion: .contentProcessed { _ in })
        }
    }

    private func parameterSetsData(_ description: CMFormatDescription) -> Data {
        var output = Data()
        for index in 0..<2 {
            var pointer: UnsafePointer<UInt8>?
            var size = 0
            var count = 0
            var header: Int32 = 0
            guard CMVideoFormatDescriptionGetH264ParameterSetAtIndex(description, parameterSetIndex: index, parameterSetPointerOut: &pointer, parameterSetSizeOut: &size, parameterSetCountOut: &count, nalUnitHeaderLengthOut: &header) == noErr, let pointer else { continue }
            output.append(contentsOf: [0, 0, 0, 1])
            output.append(UnsafeBufferPointer(start: pointer, count: size))
        }
        return output
    }

    private func stopLocked() {
        keepaliveTimers.forEach { $0.cancel() }
        keepaliveTimers.removeAll()
        listeners.forEach { $0.cancel() }
        listeners.removeAll()
        connections.forEach { $0.cancel() }
        connections.removeAll()
        if let encoder { VTCompressionSessionInvalidate(encoder); self.encoder = nil }
        if let transferSession { VTPixelTransferSessionInvalidate(transferSession); self.transferSession = nil }
        pixelPool = nil
        poolWidth = 0
        poolHeight = 0
        config = nil
        lastVideoBuffer = nil
        pendingDataConnection = nil
        pendingDataPulls = 0
        latestFrame = nil
        previewSent = false
        started = false
        startReported = false
        listenersReady = 0
    }

    func stop() { queue.async { self.stopLocked() } }
}

private let replayCastOutput: VTCompressionOutputCallback = { refcon, _, status, _, sampleBuffer in
    guard status == noErr, let sampleBuffer, let refcon else { return }
    Unmanaged<ReplayCastServer>.fromOpaque(refcon).takeUnretainedValue().encodedFrame(sampleBuffer)
}

private extension Data {
    func readI32LE(at offset: Int) -> Int32 {
        Int32(bitPattern: UInt32(self[offset]) | UInt32(self[offset + 1]) << 8 | UInt32(self[offset + 2]) << 16 | UInt32(self[offset + 3]) << 24)
    }
    func readU16LE(at offset: Int) -> UInt16 { UInt16(self[offset]) | UInt16(self[offset + 1]) << 8 }
}
