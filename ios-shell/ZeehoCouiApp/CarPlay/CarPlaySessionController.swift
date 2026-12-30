import Foundation
import Network
import CryptoKit
import UIKit
import CoreMedia

/// Public native facade for the new CarWithin virtual accessory and media receiver.
/// All protocol state is serialized on a private queue; UI callbacks run on main.
final class CarPlaySessionController {
    enum Phase: String { case idle = "Idle", starting = "Starting", connected = "Connected", streaming = "Streaming", stopping = "Stopping", failed = "Failed" }
    static let shared = CarPlaySessionController()
    let previewView = H264Surface(frame: .zero)
    var onState: ((Phase, String) -> Void)?
    var onLog: ((String) -> Void)?
    var onPreviewState: ((Bool) -> Void)?
    var onInstrumentVideo: ((CMSampleBuffer, Bool) -> Void)?
    private let queue = DispatchQueue(label: "io.github.lswlc33.zeehocoui.carplay")
    private let keepAlive = BackgroundKeepAlive()
    private var listener: NWListener?
    private var connections: [UUID: NWConnection] = [:]
    private var probe: SameDeviceProbe?
    private let generationLock = NSLock()
    private var generation = UUID()
    private var sessions: [UUID: Session] = [:]
    private func currentGeneration() -> UUID {
        generationLock.lock()
        defer { generationLock.unlock() }
        return generation
    }
    private func isCurrent(_ run: UUID) -> Bool {
        generationLock.lock()
        defer { generationLock.unlock() }
        return generation == run
    }
    private func advanceGeneration() -> UUID {
        generationLock.lock()
        defer { generationLock.unlock() }
        generation = UUID()
        return generation
    }
    private var config: ReceiverConfiguration?
    private var identity: AccessoryIdentity?
    private var airPlayCredentials: AirPlayCredentials?
    private var videoSourceID: UUID?
    private var sourceReady = false
    private init() {
        previewView.onLog = { [weak self] in self?.log($0) }
        previewView.onDisplayState = { [weak self] ready in self?.onPreviewState?(ready) }
        previewView.onKeyframeNeeded = { [weak self] reason in
            guard let self else { return }
            self.log(reason)
            self.queue.async { [weak self] in
                guard let self, !self.sessions.isEmpty else { return }
                let requested = self.sessions.values.contains { $0.media?.requestKeyFrame() == true }
                self.log(requested ? "已请求 CarPlay 发送关键帧" : "关键帧请求等待事件通道")
            }
        }
    }

    @discardableResult
    func start(options: [String: String]) -> Bool {
        dispatchPrecondition(condition: .onQueue(.main))
        videoSourceID = nil
        sourceReady = false
        previewView.reset()
        onPreviewState?(false)
        let run = queue.sync { stopOnQueue(emitIdle: false) }
        // Consume any staged identity before address validation so a failed start cannot leave private key files behind.
        guard let identity = (try? AccessoryIdentityStore.load()) ?? (try? AccessoryIdentityStore.loadFromBundle()) ?? (try? AccessoryIdentityStore.importFromDocuments()) else { keepAlive.stop(); fail("MFi accessory identity is unavailable"); return false }
        guard let address = options["address"] ?? ReceiverConfiguration.wifiIPv4Address() else { keepAlive.stop(); fail("Wi-Fi IPv4 address unavailable"); return false }
        let codec: VideoCodec = options["codec"] == "h265" ? .h265 : .h264
        let ssid = options["ssid"] ?? ""
        let password = options["password"] ?? ((try? WiFiCredentials.password(for: ssid)) ?? "")
        let config = ReceiverConfiguration(name: options["name"] ?? "Zeeho CarPlay", address: address, ssid: ssid, password: password, port: UInt16(options["port"] ?? "7000") ?? 7000, width: Int(options["width"] ?? "1280") ?? 1280, height: Int(options["height"] ?? "720") ?? 720, maxFPS: Int(options["fps"] ?? "60") ?? 60, videoCodec: codec, wifiChannel: UInt8(options["channel"] ?? "36") ?? 36, audioEnabled: options["audio"] != "false", browserAudio: false, externalMapEnabled: false, usesLocalIOS16Compatibility: ProcessInfo.processInfo.operatingSystemVersion.majorVersion < 17, widthPhysicalMM: 200, rightHandDrive: false, viewArea: .full, deviceID: options["deviceID"] ?? ReceiverConfiguration.persistentDeviceID())
        keepAlive.onLog = { [weak self] in self?.log($0) }
        _ = keepAlive.start()
        onState?(.starting, "正在启动本机 CarPlay 配件")
        queue.async { [weak self] in self?.begin(configuration: config, identity: identity, generation: run) }
        return true
    }

    private func begin(configuration: ReceiverConfiguration, identity: AccessoryIdentity, generation run: UUID) {
        guard isCurrent(run) else { return }
        self.config = configuration
        self.identity = identity
        do { airPlayCredentials = try AirPlayCredentials() }
        catch { fail("AirPlay 身份创建失败：\(error.localizedDescription)", generation: run); return }
        setPhase(.starting, "正在启动本机 CarPlay 配件（\(configuration.maxFPS) FPS）", generation: run)
        let probe = SameDeviceProbe()
        probe.onLog = { [weak self] in self?.log($0) }
        probe.onStage = { [weak self] message in
            self?.queue.async { [weak self] in
                guard let self, self.isCurrent(run) else { return }
                self.setPhase(.connected, message, generation: run)
            }
        }
        probe.onFinished = { [weak self] message in self?.fail(message, generation: run) }
        self.probe = probe
        startListener(configuration: configuration, identity: identity, generation: run) { [weak self, weak probe] livePort in
            guard let self, let probe, self.isCurrent(run) else { return }
            var live = configuration
            live.port = livePort
            DispatchQueue.main.async { [weak self, weak probe] in
                guard let self, let probe, self.isCurrent(run) else { return }
                probe.start(configuration: live, identity: identity, expectsLocalControl: true)
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 45) { [weak self] in
                guard let self, self.isCurrent(run), !self.sourceReady else { return }
                self.fail("CarPlay 45 秒内未收到视频关键帧", generation: run)
            }
        }
    }

    @discardableResult
    func stop() -> Bool {
        let stoppedGeneration = advanceGeneration()
        DispatchQueue.main.async { [weak self] in
            guard let self, self.isCurrent(stoppedGeneration) else { return }
            self.keepAlive.stop()
        }
        if Thread.isMainThread {
            onState?(.stopping, "正在停止 CarPlay")
        } else {
            DispatchQueue.main.async { [weak self] in
                guard let self, self.isCurrent(stoppedGeneration) else { return }
                self.onState?(.stopping, "正在停止 CarPlay")
            }
        }
        queue.async { [weak self] in
            guard let self, self.isCurrent(stoppedGeneration) else { return }
            _ = self.stopOnQueue(generation: stoppedGeneration)
        }
        return true
    }

    func openPreview() -> UIView { previewView }

    @discardableResult
    func action(_ action: String) -> Bool {
        switch action {
        case "stop": return stop()
        case "keyframe": requestKeyFrame(); return true
        default: return false
        }
    }

    private func requestKeyFrame() { queue.async { [weak self] in self?.sessions.values.forEach { _ = $0.media?.requestKeyFrame() } } }

    private func startListener(configuration: ReceiverConfiguration, identity: AccessoryIdentity, generation: UUID, usesAutomaticPort: Bool = false, onReady: @escaping (UInt16) -> Void) {
        do {
            let port: NWEndpoint.Port = usesAutomaticPort ? .any : (NWEndpoint.Port(rawValue: configuration.port) ?? .any)
            let listener = try NWListener(using: .tcp, on: port)
            self.listener = listener
            listener.stateUpdateHandler = { [weak self, weak listener] state in
                guard let self, let listener, self.isCurrent(generation), self.listener === listener else { return }
                if case .ready = state, let livePort = listener.port?.rawValue {
                    self.log("RTSP 接收端口已就绪：\(livePort)")
                    onReady(livePort)
                }
                if case .failed(let error) = state {
                    if !usesAutomaticPort, case .posix(.EADDRINUSE) = error {
                        self.log("端口 \(configuration.port) 已被占用，正在申请可用端口")
                        listener.cancel(); self.listener = nil
                        self.startListener(configuration: configuration, identity: identity, generation: generation, usesAutomaticPort: true, onReady: onReady)
                    } else { self.fail(error.localizedDescription, generation: generation) }
                }
            }
            listener.newConnectionHandler = { [weak self, weak listener] connection in
                guard let self, let listener, self.isCurrent(generation), self.listener === listener, self.connections.count < 8 else { connection.cancel(); return }
                let id = UUID()
                self.connections[id] = connection
                let session = Session(credentials: self.airPlayCredentials)
                self.sessions[id] = session
                if case let .hostPort(host, _) = connection.endpoint { session.peerAddress = "\(host)" }
                connection.stateUpdateHandler = { [weak self, weak connection] state in
                    guard let self, let connection, self.isCurrent(generation), self.connections[id] === connection, self.sessions[id] === session else { return }
                    switch state {
                    case .ready:
                        self.setPhase(.connected, "CarPlay 控制连接已建立", generation: generation)
                        self.receive(connection, id: id, session: session, configuration: configuration, identity: identity, generation: generation)
                    case .failed(let error):
                        self.log("CarPlay 控制连接错误：\(error.localizedDescription)")
                        session.media?.stop()
                        self.connections.removeValue(forKey: id)
                        self.sessions.removeValue(forKey: id)
                    case .cancelled:
                        session.media?.stop()
                        self.connections.removeValue(forKey: id)
                        self.sessions.removeValue(forKey: id)
                    default: break
                    }
                }
                connection.start(queue: self.queue)
            }
            listener.start(queue: queue)
        } catch { fail(error.localizedDescription, generation: generation) }
    }

    private final class Session {
        var parser = RTSPParser()
        var setup: PairSetup?
        var verify: PairVerify?
        var cipher: ControlCipher?
        var media: CarPlayMediaSession?
        var authenticated = false
        var peerAddress = "127.0.0.1"
        let verified = CarPlayMediaSession.VerifiedMediaStreams()
        init(credentials: AirPlayCredentials?) {
            if let credentials { setup = PairSetup(identifier: credentials.identifier, signingKey: credentials.signingKey) { try credentials.saveController($0, key: $1) }; verify = PairVerify(identifier: credentials.identifier, signingKey: credentials.signingKey) { try? credentials.controller($0) } }
        }
    }

    private func receive(_ connection: NWConnection, id: UUID, session: Session, configuration: ReceiverConfiguration, identity: AccessoryIdentity, generation run: UUID) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 32768) { [weak self, weak connection] data, _, complete, error in
            guard let self, let connection, self.isCurrent(run), self.connections[id] === connection, self.sessions[id] === session else { return }
            do {
                if let data, !data.isEmpty {
                    var input = data
                    while true {
                        let plaintext = try session.cipher?.receive(input) ?? input
                        guard let request = try session.parser.append(plaintext, maximumRequests: 1).first else { break }
                        let cipher = session.cipher
                        let response = try self.respond(request, session: session, configuration: configuration, identity: identity)
                        let encoded = response.encoded(for: request)
                        let wire = try cipher?.encrypt(encoded) ?? encoded
                        connection.send(content: wire, completion: .contentProcessed { _ in })
                        input = Data()
                        if session.cipher == nil, let keys = session.verify?.keys {
                            session.cipher = ControlCipher(readKey: keys.read, writeKey: keys.write)
                            self.log("Pair-Verify 已通过，已启用加密控制")
                            DispatchQueue.main.async { [weak self] in
                                guard let self, self.isCurrent(run) else { return }
                                self.probe?.didVerifyControl()
                            }
                            input = session.parser.takeBufferedData()
                        }
                    }
                }
                if complete || error != nil { connection.cancel(); return }
                self.receive(connection, id: id, session: session, configuration: configuration, identity: identity, generation: run)
            } catch {
                self.log("CarPlay 控制失败：\(error.localizedDescription)")
                connection.cancel()
            }
        }
    }

    private func respond(_ request: RTSPRequest, session: Session, configuration: ReceiverConfiguration, identity: AccessoryIdentity) throws -> RTSPResponse {
        switch (request.method, request.target.split(separator: "?").first.map(String.init) ?? request.target) {
        case ("OPTIONS", _): return RTSPResponse()
        case ("POST", "/pair-setup"):
            guard session.cipher == nil, let setup = session.setup else { throw ProtocolError.malformed("pair-setup unavailable") }; return RTSPResponse(body: try setup.handle(request.body), contentType: "application/pairing+tlv8")
        case ("POST", "/pair-verify"):
            guard session.cipher == nil, let verify = session.verify else { throw ProtocolError.malformed("pair-verify unavailable") }; let body = try verify.handle(request.body); return RTSPResponse(body: body, contentType: "application/pairing+tlv8")
        case ("POST", "/auth-setup"):
            let body = try MFiSAP.respond(to: request.body, identity: identity)
            session.authenticated = true
            return RTSPResponse(body: body)
        case ("GET", "/info"), ("POST", "/info"):
            return RTSPResponse(body: try PropertyListSerialization.data(fromPropertyList: CarPlayInfo.build(configuration), format: .binary, options: 0), contentType: "application/x-apple-binary-plist")
        case ("SETUP", _):
            guard session.cipher != nil, session.authenticated, let secret = session.verify?.mediaSecret else { throw ProtocolError.malformed("SETUP before authentication") }
            if session.media == nil {
                let media = CarPlayMediaSession(queue: queue, secret: secret, peerAddress: session.peerAddress, audioEnabled: configuration.audioEnabled, hevc: configuration.videoCodec == .h265, verifiedStreams: session.verified)
                media.onLog = { [weak self] in self?.log($0) }
                let run = currentGeneration()
                media.onStartupMilestone = { [weak self] milestone in
                    DispatchQueue.main.async { [weak self] in
                        guard let self, self.isCurrent(run) else { return }
                        self.probe?.noteStartupMilestone(milestone)
                    }
                }
                media.onVideoSourceState = { [weak self] sourceID, active in
                    DispatchQueue.main.async { [weak self] in
                        guard let self, self.isCurrent(run), active || self.videoSourceID == sourceID else { return }
                        self.videoSourceID = active ? sourceID : nil
                        self.sourceReady = false
                        self.previewView.reset()
                        self.onState?(.connected, active ? "CarPlay 等待视频关键帧" : "CarPlay 视频已断开")
                    }
                }
                media.onVideo = { [weak self, weak media] data, codec in
                    guard let sourceID = media?.videoSourceID else { return }
                    self?.deliverVideo(data, codec: codec, sourceID: sourceID, generation: run)
                }
                session.media = media
            }
            do {
                return RTSPResponse(body: try session.media!.setup(request.body), contentType: "application/x-apple-binary-plist")
            } catch let refusal as CarPlayMediaSession.VerifiedMediaStreams.Refusal {
                switch refusal {
                case .reusedID: log("CarPlay screen: retired stream ID; a fresh video SETUP is required")
                case .exhausted: log("CarPlay screen: stream ID history full; a new verified control session is required")
                }
                return RTSPResponse(status: 455, reason: "Method Not Valid in This State")
            }
        case ("RECORD", _):
            guard session.media != nil else { throw ProtocolError.malformed("RECORD before SETUP") }
            log("已接受 CarPlay RECORD，正在等待视频")
            return RTSPResponse()
        case ("POST", "/feedback"):
            if let feedback = try session.media?.feedback() {
                return RTSPResponse(body: feedback, contentType: "application/x-apple-binary-plist")
            }
            return RTSPResponse()
        case ("POST", "/command"):
            guard session.cipher != nil else { throw ProtocolError.malformed("command before verification") }
            if let plist = try? PropertyListSerialization.propertyList(from: request.body, format: nil), let command = plist as? [String: Any] {
                let type = command["type"] as? String ?? "unknown"
                log("CarPlay 命令：\(type)；字段：\(command.keys.sorted().joined(separator: ", "))")
            }
            return RTSPResponse()
        case ("TEARDOWN", _):
            if let media = session.media, (try? media.teardown(request.body)) == true {
                session.media = nil
                log("CarPlay TEARDOWN：已停止全部媒体")
            }
            return RTSPResponse()
        default:
            log("尚未实现：\(request.method) \(request.target.prefix(80))")
            return RTSPResponse(status: 501, reason: "Not Implemented")
        }
    }

    private func deliverVideo(_ data: Data, codec: VideoCodec, sourceID: UUID, generation: UUID) {
        DispatchQueue.main.async { [weak self] in
            guard let self, self.isCurrent(generation), self.videoSourceID == sourceID else { return }
            do {
                try self.previewView.enqueue(accessUnit: data, codec: codec) { sample, keyframe in
                    if !self.sourceReady {
                        guard keyframe else { return }
                        self.sourceReady = true
                        self.probe?.didReceiveVideo()
                        self.onState?(.streaming, "CarPlay 视频源已就绪")
                    }
                    self.onInstrumentVideo?(sample, keyframe)
                }
            } catch { self.log("视频帧无法加载：\(error.localizedDescription)") }
        }
    }
    @discardableResult
    private func stopOnQueue(emitIdle: Bool = true, generation token: UUID? = nil) -> UUID {
        let stoppedGeneration = token ?? advanceGeneration()
        probe?.stop()
        probe = nil
        listener?.cancel()
        listener = nil
        for connection in connections.values { connection.cancel() }
        connections.removeAll()
        sessions.values.forEach { $0.media?.stop() }
        sessions.removeAll()
        config = nil
        identity = nil
        airPlayCredentials = nil
        DispatchQueue.main.async { [weak self] in
            guard let self, self.isCurrent(stoppedGeneration) else { return }
            self.videoSourceID = nil
            self.sourceReady = false
            self.previewView.reset()
            self.onPreviewState?(false)
            if emitIdle { self.setPhase(.idle, "已停止", generation: stoppedGeneration) }
        }
        return stoppedGeneration
    }
    private func setPhase(_ phase: Phase, _ message: String, generation run: UUID? = nil) {
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            if let run, !self.isCurrent(run) { return }
            if phase == .connected, self.sourceReady { return }
            self.onState?(phase, message)
        }
    }
    private func log(_ message: String) { DispatchQueue.main.async { [weak self] in self?.onLog?(message) } }
    private func fail(_ message: String, generation run: UUID? = nil) {
        queue.async { [weak self] in
            guard let self, run == nil || run.map({ self.isCurrent($0) }) == true else { return }
            if var config = self.config, config.maxFPS > 30, let identity = self.identity {
                config.maxFPS = 30
                self.log("CarPlay 60 FPS 会话失败，回退 30 FPS：\(message)")
                let stopped = self.stopOnQueue(emitIdle: false)
                DispatchQueue.main.async { [weak self] in
                    guard let self, self.isCurrent(stopped) else { return }
                    self.previewView.reset()
                    self.onPreviewState?(false)
                    self.queue.async { [weak self] in
                        guard let self, self.isCurrent(stopped) else { return }
                        self.begin(configuration: config, identity: identity, generation: stopped)
                    }
                }
                return
            }
            let failedGeneration = self.stopOnQueue(emitIdle: false)
            self.setPhase(.failed, message, generation: failedGeneration)
            DispatchQueue.main.async { [weak self] in
                guard let self, self.isCurrent(failedGeneration) else { return }
                self.keepAlive.stop()
            }
        }
    }
}
