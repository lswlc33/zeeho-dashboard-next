import AVFoundation
import CoreImage
import Foundation
import ImageIO
import Network
import Security
import VideoToolbox
import os

/// Container membership is fixed for the lifetime of a signed process. Retry failed probes.
final class CastGroupCache {
    typealias Group = (identifier: String, url: URL)
    private let lock = NSLock()
    private var group: Group?

    func resolve(_ probe: () -> Group?) -> Group? {
        lock.lock()
        defer { lock.unlock() }
        if let group { return group }
        group = probe()
        return group
    }
}

/// A single defaults value publishes both the capture epoch and its frame counter.
enum CastPreviewSequence {
    private static let counterBits = 20

    static func newEpoch(after sequence: Int64) -> Int64 {
        // Uptime also advances across extension restarts while the host stays alive.
        let milliseconds = Int64(DispatchTime.now().uptimeNanoseconds / 1_000_000)
        return max(milliseconds, (sequence >> counterBits) + 1) << counterBits
    }

    static func sameEpoch(_ a: Int64, _ b: Int64) -> Bool {
        (a >> counterBits) == (b >> counterBits)
    }
}

/// One transport for both producers. All socket and encoder transitions run on queue.
final class InstrumentCastServer {
    static let outputKey = "zeehocoui.screen-cast.output.v1"
    var onOutput: (Int) -> Void = { _ in }
    var log: (String, Int?) -> Void = { _, _ in }
    var onPreview: ((CVPixelBuffer, CGImagePropertyOrientation) -> Void)?
    var requestKeyframe: (() -> Void)?
    let queue = DispatchQueue(label: "io.github.lswlc33.zeehocoui.cast", qos: .userInitiated)
    private let logger = Logger(subsystem: "io.github.lswlc33.zeehocoui", category: "Cast")
    private let previewContext = CIContext(options: [.cacheIntermediates: false, .useSoftwareRenderer: false])
    private let phoneUUID = UUID().uuidString
    private var listeners: [NWListener] = []
    private var connections: [String: NWConnection] = [:]
    private var keepalive: DispatchSourceTimer?
    private var decoder: VTDecompressionSession?
    private var config: CastWire.CaptureConfig?
    private var encoder: VTCompressionSession?
    private var pixelPool: CVPixelBufferPool?
    private var poolWidth = 0
    private var poolHeight = 0
    private var rsaPrivateKey: SecKey?
    private var rsaPublicKeySPKI: Data?
    private var lastVideoBuffer: CVPixelBuffer?
    private var lastOrientation: CGImagePropertyOrientation = .up
    private var pendingDataPulls = 0
    private var sending = false
    private var sentFirstFrame = false
    private var pulled = false
    private var frameIndex: Int32 = 0
    private var paused = false
    private var started = false
    private var ready = Set<String>()
    private var generation = 1
    private var lastOutput = 0

    // These are independent facts: a start can precede a pull or vice versa.
    private func publish() {
        let flags = (ready.count == 3 ? 1 : 0) | (pulled ? 2 : 0) | (started ? 4 : 0) | (sentFirstFrame ? 8 : 0)
        guard flags != lastOutput else { return }
        lastOutput = flags
        onOutput(flags)
    }

    func start(completion: @escaping (Error?) -> Void) {
        queue.async {
            self.ensureSessionKeyPair()
            do {
                let endpoints = [(CastWire.portControl, "control"), (CastWire.portMedia, "media"), (CastWire.portData, "data")]
                for (port, name) in endpoints {
                    let parameters = NWParameters.tcp
                    parameters.requiredInterfaceType = .wifi
                    let listener = try NWListener(using: parameters, on: NWEndpoint.Port(rawValue: UInt16(port))!)
                    listener.newConnectionHandler = { [weak self, weak listener] connection in
                        guard let self, let listener, self.listeners.contains(where: { $0 === listener }) else { connection.cancel(); return }
                        self.accept(connection, channel: name)
                    }
                    listener.stateUpdateHandler = { [weak self, weak listener] state in
                        guard let self, let listener, self.listeners.contains(where: { $0 === listener }) else { return }
                        if case .ready = state, self.ready.insert(name).inserted, self.ready.count == endpoints.count {
                            self.publish()
                            completion(nil)
                        }
                        if case .failed(let error) = state {
                            self.stopLocked()
                            completion(error)
                        }
                    }
                    self.listeners.append(listener)
                    listener.start(queue: self.queue)
                }
            } catch {
                self.stopLocked()
                completion(error)
            }
        }
    }

    func setPaused(_ value: Bool) {
        dispatchPrecondition(condition: .onQueue(queue))
        paused = value
        if value { lastVideoBuffer = nil }
    }

    func append(_ image: CVPixelBuffer, orientation: CGImagePropertyOrientation) {
        queue.sync {
            guard !self.paused, !self.listeners.isEmpty else { return }
            self.onPreview?(image, orientation)
            self.lastVideoBuffer = image
            self.lastOrientation = orientation
            self.flushPendingDataPull()
        }
    }

    // CarPlay supplies compressed H.264/HEVC. Decode independently of display readiness,
    // then use the same negotiated size, H.264 encoder and pull path as ReplayKit.
    func appendCompressed(_ sample: CMSampleBuffer, keyframe: Bool) {
        queue.async {
            // Keep the opening IDR for the decoder. Only flushPendingDataPull may send it.
            guard !self.listeners.isEmpty, let format = CMSampleBufferGetFormatDescription(sample) else { return }
            if let decoder = self.decoder, !VTDecompressionSessionCanAcceptFormatDescription(decoder, formatDescription: format) {
                self.resetDecoder()
            }
            if self.decoder == nil {
                guard keyframe else { return }
                var callback = VTDecompressionOutputCallbackRecord(decompressionOutputCallback: { context, _, status, _, image, _, _ in
                    guard let context, status == noErr, let image else { return }
                    let server = Unmanaged<InstrumentCastServer>.fromOpaque(context).takeUnretainedValue()
                    server.lastVideoBuffer = image
                }, decompressionOutputRefCon: Unmanaged.passUnretained(self).toOpaque())
                guard VTDecompressionSessionCreate(allocator: kCFAllocatorDefault, formatDescription: format, decoderSpecification: nil, imageBufferAttributes: nil, outputCallback: &callback, decompressionSessionOut: &self.decoder) == noErr else {
                    self.requestKeyframe?()
                    return
                }
            }
            guard let decoder = self.decoder else { return }
            // No asynchronous or temporal flags: the callback completes on this queue before return.
            let result = VTDecompressionSessionDecodeFrame(decoder, sampleBuffer: sample, flags: [], frameRefcon: nil, infoFlagsOut: nil)
            guard result == noErr else {
                self.resetDecoder()
                self.requestKeyframe?()
                return
            }
            self.flushPendingDataPull()
        }
    }

    private func resetDecoder() {
        if let decoder { VTDecompressionSessionInvalidate(decoder); self.decoder = nil }
        lastVideoBuffer = nil
    }

    private func encodeBuffer(_ image: CVPixelBuffer, orientation: CGImagePropertyOrientation, pts: CMTime, forceKeyFrame: Bool) {
        guard let encoder = self.encoder, let config = self.config else { return }
        guard let target = self.scaledPixelBuffer(from: image, orientation: orientation, width: config.width, height: config.height) else {
            self.logger.error("Failed to scale ReplayKit frame to negotiated encoder dimensions")
            sending = false
            return
        }
        let props: CFDictionary? = forceKeyFrame ? ([kVTEncodeFrameOptionKey_ForceKeyFrame: kCFBooleanTrue] as CFDictionary) : nil
        let status = VTCompressionSessionEncodeFrame(encoder, imageBuffer: target, presentationTimeStamp: pts, duration: .invalid, frameProperties: props, sourceFrameRefcon: UnsafeMutableRawPointer(bitPattern: generation), infoFlagsOut: nil)
        if status != noErr { sending = false }
    }

    private func prepareScaler(width: Int, height: Int) {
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
        autoreleasepool {
            let raw = CIImage(cvPixelBuffer: source)
            let oriented = orientation == .up ? raw : raw.oriented(orientation)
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
        let status = VTCompressionSessionCreate(allocator: kCFAllocatorDefault, width: Int32(config.width), height: Int32(config.height), codecType: kCMVideoCodecType_H264, encoderSpecification: nil, imageBufferAttributes: nil, compressedDataAllocator: nil, outputCallback: instrumentCastOutput, refcon: Unmanaged.passUnretained(self).toOpaque(), compressionSessionOut: &session)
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
        keepalive?.cancel()
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + .seconds(1), repeating: .seconds(1))
        timer.setEventHandler { [weak self, weak connection] in
            guard let self, let connection, self.connections["control"] === connection else { return }
            try? self.send(CastWire.ControlFrame(type: CastWire.msgPing), on: connection)
        }
        timer.resume()
        keepalive = timer
    }

    private func accept(_ connection: NWConnection, channel: String) {
        if let old = connections[channel] { disconnect(old, channel: channel) }
        connections[channel] = connection
        connection.stateUpdateHandler = { [weak self, weak connection] state in
            guard let self, let connection, self.connections[channel] === connection else { return }
            switch state {
            case .ready:
                self.log("\(channel)-connected", nil)
                self.receive(connection, channel: channel, buffer: Data())
            case .waiting, .failed, .cancelled: self.disconnect(connection, channel: channel)
            default: break
            }
        }
        connection.start(queue: queue)
    }

    private func disconnect(_ connection: NWConnection, channel: String) {
        guard connections[channel] === connection else { return }
        log("connection-failed", nil)
        if channel == "data" {
            connections.removeValue(forKey: channel)?.cancel()
            resetVideo()
            publish()
            if started { requestKeyframe?() }
            return
        }
        closeSession()
    }

    private func receive(_ connection: NWConnection, channel: String, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] chunk, _, complete, error in
            guard let self, self.connections[channel] === connection else { return }
            do {
                var bytes = buffer
                if let chunk { bytes.append(chunk) }
                let remainder = try CastWire.drain(bytes, control: channel == "control") { packet in
                    try self.consume(packet, connection: connection, channel: channel)
                }
                if complete || error != nil { self.disconnect(connection, channel: channel); return }
                self.receive(connection, channel: channel, buffer: remainder)
            } catch {
                self.log("protocol-failed", nil)
                self.disconnect(connection, channel: channel)
            }
        }
    }

    private func consume(_ bytes: Data, connection: NWConnection, channel: String) throws {
        if channel == "control" {
            guard let request = try CastWire.decodeControlFrame(bytes) else { return }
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
                    log("identity-replied", nil)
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
            return
        }
        guard let request = try CastWire.decodeMediaFrame(bytes) else { return }
        if channel == "media" {
            try handleMedia(request, connection: connection)
            return
        }
        guard request.command == CastWire.cmdPullFrame else { return }
        pulled = true
        pendingDataPulls += 1
        publish()
        flushPendingDataPull()
    }

    private func handleMedia(_ request: CastWire.MediaFrame, connection: NWConnection) throws {
        switch request.command {
        case CastWire.cmdConfigure:
            let next = try CastWire.CaptureConfig.parse(request.body)
            guard next.encoder == Int32(CastWire.codecAVC), next.fps > 0, next.bitrate > 0 else { throw NSError(domain: "ReplayCastConfiguration", code: 1) }
            if let encoder { VTCompressionSessionInvalidate(encoder); self.encoder = nil }
            if config != nil { resetVideo() }
            started = false
            publish()
            config = next
            createEncoder(config: next)
            guard encoder != nil else { throw NSError(domain: "ReplayCastConfiguration", code: 2) }
            log("encoder-ready", Int(next.fps))
            logger.info("media configuration accepted by VideoToolbox")
            let fullReply = CastWire.CaptureConfig.encoderReply(codec: Int32(CastWire.codecAVC), width: next.width, height: next.height, extendedAck: next.extended)
            let response = next.extended ? fullReply : fullReply.prefix(8)
            send(try CastWire.MediaFrame(command: CastWire.cmdConfigureAck, serial: request.serial, body: Data(response)).encoded(), on: connection)
        case CastWire.cmdHeartbeatA:
            send(try CastWire.MediaFrame(command: CastWire.cmdHeartbeatAReply, serial: request.serial, body: CastWire.heartbeatReply).encoded(), on: connection)
        case CastWire.cmdHeartbeatB:
            send(try CastWire.MediaFrame(command: CastWire.cmdHeartbeatBReply, serial: request.serial).encoded(), on: connection)
        case CastWire.cmdViewConfig:
            send(try CastWire.MediaFrame(command: CastWire.cmdViewConfigReply, serial: request.serial, body: Data(CastWire.viewConfigReplyJSON.utf8)).encoded(), on: connection)
        case CastWire.cmdStart:
            guard config != nil, encoder != nil else {
                logger.error("start rejected: no matching ReplayKit frame has initialized the encoder")
                throw NSError(domain: "ReplayCastConfiguration", code: 3)
            }
            started = true
            publish()
            requestKeyframe?()
            logger.info("media start accepted; frame pull is active")
            send(try CastWire.MediaFrame(command: CastWire.cmdStartAck, serial: request.serial).encoded(), on: connection)
            flushPendingDataPull()
        default: break
        }
    }

    private func send(_ frame: CastWire.ControlFrame, on connection: NWConnection) throws { try send(frame.encoded(), on: connection) }
    private func send(_ data: Data, on connection: NWConnection) {
        connection.send(content: data, completion: .contentProcessed { [weak self] error in
            guard error != nil, let self, let channel = self.connections.first(where: { $0.value === connection })?.key else { return }
            self.disconnect(connection, channel: channel)
        })
    }

    private func flushPendingDataPull() {
        guard started, !paused, !sending, pendingDataPulls > 0, let image = lastVideoBuffer else { return }
        sending = true
        encodeBuffer(image, orientation: lastOrientation, pts: CMClockGetTime(CMClockGetHostTimeClock()), forceKeyFrame: !sentFirstFrame)
    }

    fileprivate func encodedFrame(_ sample: CMSampleBuffer?, generation: Int) {
        queue.async { [weak self] in
            guard let self, self.generation == generation, self.sending, let connection = self.connections["data"] else { return }
            guard let sample, let frame = self.annexB(sample) else { self.sending = false; return }
            var payload = CastWire.encodeFramePacket(frame, index: self.frameIndex, extended: self.config?.extended == true)
            if !self.sentFirstFrame && self.config?.extended != true { payload = Data(repeating: 0, count: 8) + payload }
            let byteCount = payload.count
            connection.send(content: payload, completion: .contentProcessed { [weak self] error in
                guard let self, self.generation == generation, self.connections["data"] === connection else { return }
                guard error == nil else { self.disconnect(connection, channel: "data"); return }
                self.sending = false
                self.pendingDataPulls -= 1
                self.frameIndex &+= 1
                if !self.sentFirstFrame {
                    self.sentFirstFrame = true
                    self.log("first-frame-sent", byteCount)
                    self.publish()
                }
                self.flushPendingDataPull()
            })
        }
    }

    private func annexB(_ sample: CMSampleBuffer) -> Data? {
        guard CMSampleBufferDataIsReady(sample) else { return nil }
        guard let block = CMSampleBufferGetDataBuffer(sample) else { return nil }
        var total = 0
        var lengthAtOffset = 0
        var pointer: UnsafeMutablePointer<Int8>?
        let status = CMBlockBufferGetDataPointer(block, atOffset: 0, lengthAtOffsetOut: &lengthAtOffset, totalLengthOut: &total, dataPointerOut: &pointer)
        guard status == noErr, lengthAtOffset == total, let pointer else { return nil }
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
            guard offset + length <= total else { return nil }
            output.append(contentsOf: [0, 0, 0, 1])
            output.append(contentsOf: bytes[offset..<(offset + length)])
            offset += length
        }
        guard !output.isEmpty else { return nil }
        if let description = CMSampleBufferGetFormatDescription(sample), CMFormatDescriptionGetMediaSubType(description) == kCMVideoCodecType_H264 {
            let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]]
            if attachments?.first?[kCMSampleAttachmentKey_NotSync] as? Bool != true {
                output = self.parameterSetsData(description) + output
            }
        }
        return output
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

    private func resetVideo() {
        generation &+= 1
        pendingDataPulls = 0
        frameIndex = 0
        sentFirstFrame = false
        sending = false
        pulled = false
        resetDecoder()
    }

    private func closeSession() {
        keepalive?.cancel()
        keepalive = nil
        connections.values.forEach { $0.cancel() }
        connections.removeAll()
        if let encoder { VTCompressionSessionInvalidate(encoder); self.encoder = nil }
        pixelPool = nil
        config = nil
        started = false
        resetVideo()
        publish()
    }

    func stopLocked() {
        dispatchPrecondition(condition: .onQueue(queue))
        listeners.forEach { $0.cancel() }
        listeners.removeAll()
        ready.removeAll()
        closeSession()
    }

    func stop() { queue.async { self.stopLocked() } }
}

private let instrumentCastOutput: VTCompressionOutputCallback = { refcon, frame, status, _, sampleBuffer in
    guard let refcon else { return }
    Unmanaged<InstrumentCastServer>.fromOpaque(refcon).takeUnretainedValue()
        .encodedFrame(status == noErr ? sampleBuffer : nil, generation: Int(bitPattern: frame))
}
