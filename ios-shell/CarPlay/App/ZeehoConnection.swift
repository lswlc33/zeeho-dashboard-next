import Darwin
import Foundation

enum ZeehoDisplayProfile: Int, CaseIterable, Sendable {
    case zeeho62 = 0
    case zeehoAE4i = 1
    static let standardSize = (width: 1024, height: 600)

    var title: String {
        switch self {
        case .zeeho62: "极核通用 6.2 寸"
        case .zeehoAE4i: "极核 AE4i Pro+"
        }
    }

    func outputSize(width: Int, height: Int) -> (width: Int, height: Int)? {
        switch self {
        case .zeeho62:
            // 480/488 是原厂可视区，按整屏 600 编码可避免上下留黑边。
            guard width == 1024, [480, 488, 600].contains(height) else { return nil }
            return Self.standardSize
        case .zeehoAE4i:
            guard (1024...2048).contains(width), (480...1080).contains(height),
                  width >= height, width.isMultiple(of: 2), height.isMultiple(of: 2) else { return nil }
            return (width, height)
        }
    }
}

struct ZeehoPhoneInfo {
    let package: String
    let versionCode: Int
    let model: String
    let systemVersion: String
    let width: Int
    let height: Int
    let rotation: Int

    func display(mode: Int) -> [String: Any] {
        ["displayRotation": mode == 2 ? 0 : rotation,
         "width": mode == 2 ? min(width, height) : width,
         "height": mode == 2 ? max(width, height) : height,
         "enableAccessibility": false, "enableAOAHid": false, "mode": mode]
    }
}

struct ZeehoPorts {
    let control: UInt16
    let auxiliary: UInt16
    let video: UInt16
    let announcement: UInt16
    static let ios = ZeehoPorts(control: 10922, auxiliary: 10711, video: 10710, announcement: 10930)
}

/// 极核 6.2 寸 H.264 专用 PXC 投屏会话。
final class ZeehoConnection: @unchecked Sendable {
    private let localIP: String
    private let targetIP: String
    private let profile: ZeehoDisplayProfile
    private let phone: ZeehoPhoneInfo
    private let ports: ZeehoPorts
    private let identityProvider: () throws -> ZeehoIdentity
    private let onKeyEvent: ((ZeehoKeyEvent) -> Void)?
    private let log: (String) -> Void
    private let condition = NSCondition()
    private var resources: [ZeehoSocket] = []
    private var timers: [DispatchSourceTimer] = []
    private var closed = false
    private var closeComplete = false
    private var failure: Error?
    private var identity: ZeehoIdentity?
    private var huid: String?
    private var signedHUID: Data?
    private var video: ZeehoSocket?
    private var reverseControl: ZeehoSocket?
    private var sentH264Prefix = false
    private var mediaStarted = false
    private var enhancedVideo = false
    private var outputSize: (width: Int, height: Int)?

    init(localIP: String, targetIP: String, profile: ZeehoDisplayProfile = .zeeho62, phone: ZeehoPhoneInfo,
         ports: ZeehoPorts = .ios, identityProvider: @escaping () throws -> ZeehoIdentity = ZeehoIdentity.load,
         onKeyEvent: ((ZeehoKeyEvent) -> Void)? = nil, log: @escaping (String) -> Void) {
        self.localIP = localIP; self.targetIP = targetIP; self.profile = profile; self.phone = phone
        self.ports = ports; self.identityProvider = identityProvider; self.onKeyEvent = onKeyEvent; self.log = log
    }

    func start() throws -> (width: Int, height: Int, enhancedVideo: Bool) {
        let loaded = try identityProvider()
        condition.lock(); identity = loaded; condition.unlock()
        // 先全部监听，再请求仪表反向连接；不使用所有网卡的通配地址。
        var listeners: [(UInt16, ZeehoSocket)] = []
        for port in [ports.control, ports.auxiliary, ports.video] {
            let server = try tracked(ZeehoSocket.create())
            try server.listen(localIP: localIP, port: port)
            listeners.append((port, server))
        }
        for (port, server) in listeners {
            Thread.detachNewThread { self.accept(server, port: port) }
        }
        log("极核 TCP 已监听 \(localIP):\(ports.control)/\(ports.auxiliary)/\(ports.video)，正在协商")
        let (announcement, announcementPort) = try connectAnnouncement()
        defer { announcement.close() }
        try announcement.write(ZeehoProtocol.control(0x70000010, payload: ZeehoProtocol.json([
            "phoneType": "iOS", "packageName": phone.package
        ])))
        log("已连上 \(targetIP):\(announcementPort)，等探针应答…")
        let reply: ZeehoProtocol.Control
        do {
            reply = try ZeehoProtocol.readControl { try announcement.readExactly($0, timeout: 3) }
        } catch {
            throw probeFailure(error, port: announcementPort)
        }
        guard reply.command == 0x70000011 else {
            throw ZeehoError.protocolFailure(String(format: "探针应答命令 0x%08x 不是 0x70000011", reply.command))
        }
        // Soft_Tool 的另一套「Soft_Motor 局域网投屏」用的是同一对探针命令，
        // 但应答是 16 个 0 字节；收到这种应答说明 PC 上没切到极核模式。
        if reply.payload.isEmpty || reply.payload.allSatisfy({ $0 == 0 }) {
            throw ZeehoError.protocolFailure(
                "Soft_Tool 现在是 Soft_Motor 投屏模式（回的是 16 个 0）。请勾选左侧「极核投屏模拟器（ZYNPG_JH）」后重新点「启动模拟终端」；"
                + "若已经勾了，说明 10930 还被另一个旧的 soft_tool.exe 占着，请把它们全部关掉再启动")
        }
        // 实车与极核模拟器都必须回可解析的 {"status":true}；空载荷、非 JSON、
        // 缺少布尔 status 或明确拒绝都属于未验证握手，必须失败闭环。
        guard let object = try? ZeehoProtocol.object(reply.payload),
              let status = object["status"] as? Bool else {
            throw ZeehoError.protocolFailure("仪表探针应答缺少可验证的 status=true")
        }
        guard status else {
            throw ZeehoError.protocolFailure("仪表未接受 iOS 投屏请求")
        }
        let deadline = Date().addingTimeInterval(20)
        condition.lock()
        defer { condition.unlock() }
        while !closed && failure == nil && (signedHUID == nil || video == nil || !mediaStarted || reverseControl == nil) {
            if !condition.wait(until: deadline) { throw ZeehoError.timeout("媒体会话未就绪，请退出官方投屏并重新开启仪表投屏") }
        }
        if failure == nil, closed {
            throw ZeehoError.protocolFailure(
                "PC 在媒体协商中途关掉了连接：没收到身份请求(0x10010)/媒体配置(0x10)/媒体启动(0x70)。"
                + "多半是 PC 侧会话已结束或 10930 上不是极核模拟器，看一眼 Soft_Tool 日志面板")
        }
        try checkLocked()
        guard let outputSize else { throw ZeehoError.protocolFailure("仪表尚未协商媒体尺寸") }
        log("极核 媒体协商完成，等待仪表逐帧请求")
        return (outputSize.width, outputSize.height, enhancedVideo)
    }

    private func connectAnnouncement() throws -> (ZeehoSocket, UInt16) {
        let first = ports.announcement
        var candidates = [first]
        if first == ZeehoPorts.ios.announcement {
            let range = first...(first + 9)
            let announced = try EasyConnDiscovery(allowed: range).findPort(targetIP: targetIP, check: checkHealth)
            log(announced.map { "极核 Bonjour 公告端口 \($0)" } ?? "极核 Bonjour 无匹配公告")
            candidates = announced.map { [$0] } ?? []
            candidates.append(contentsOf: range.filter { $0 != announced })
        }
        for (index, port) in candidates.enumerated() {
            let started = ProcessInfo.processInfo.systemUptime
            let socket = try tracked(ZeehoSocket.create())
            do {
                try socket.connect(localIP: localIP, remoteIP: targetIP, port: port)
                return (socket, port)
            } catch {
                socket.close()
                let elapsed = Int((ProcessInfo.processInfo.systemUptime - started) * 1_000)
                log("极核 TCP \(localIP) → \(targetIP):\(port) · \(elapsed)ms · \(error.localizedDescription)")
                if let failure = error as? ZeehoError, case .system(_, let code) = failure,
                   code == ECONNREFUSED, index + 1 < candidates.count {
                    continue
                }
                throw ZeehoError.channel("连接 \(targetIP):\(port)", error)
            }
        }
        throw ZeehoError.protocolFailure("没有可用的极核状态端口")
    }

    /// 把探针阶段的底层错误翻成能直接照做的提示。
    private func probeFailure(_ error: Error, port: UInt16) -> Error {
        guard let zeeho = error as? ZeehoError else {
            return ZeehoError.channel("等待探针应答", error)
        }
        switch zeeho {
        case .closed:
            return ZeehoError.protocolFailure("对端在回复探针之前关闭了连接（\(targetIP):\(port) 没有 ACK）。")
        case .timeout:
            return ZeehoError.protocolFailure("3 秒内没等到探针应答（\(targetIP):\(port)）。")
        default:
            return ZeehoError.channel("等待探针应答", error)
        }
    }

    func waitForH264Request() throws {
        _ = try readFrameRequest()
    }

    // 视频请求与发送由同一个会话任务顺序执行。
    func sendH264(_ accessUnit: Data) throws {
        let socket = try videoSocket()
        let packet = try ZeehoProtocol.h264(accessUnit, includePrefix: !sentH264Prefix)
        do {
            try socket.write(packet)
            sentH264Prefix = true
        } catch {
            throw terminalError(or: ZeehoError.channel("发送 H.264", error))
        }
    }

    private func videoSocket() throws -> ZeehoSocket {
        condition.lock()
        defer { condition.unlock() }
        try checkLocked()
        guard let video else { throw ZeehoError.closed }
        return video
    }

    private func readFrameRequest() throws -> (ZeehoSocket, TimeInterval) {
        let socket = try videoSocket()
        let pullStarted = ProcessInfo.processInfo.systemUptime
        let request: ZeehoProtocol.Auxiliary
        do {
            request = try ZeehoProtocol.readAuxiliary { try socket.readExactly($0, timeout: 5) }
        } catch {
            throw terminalError(or: ZeehoError.channel("等待视频拉帧请求", error))
        }
        let pullWait = ProcessInfo.processInfo.systemUptime - pullStarted
        guard request.command == 0x72, request.payload.isEmpty else {
            throw ZeehoError.protocolFailure(String(format: "视频通道收到 0x%04x（%d 字节），预期空载荷 0x72",
                                                     Int(request.command), request.payload.count))
        }
        return (socket, pullWait)
    }

    func checkHealth() throws {
        condition.lock()
        defer { condition.unlock() }
        try checkLocked()
    }

    private func terminalError(or fallback: Error) -> Error {
        do { try checkHealth() } catch { return error }
        return fallback
    }

    func close() {
        condition.lock()
        if closed {
            while !closeComplete { condition.wait() }
            condition.unlock()
            return
        }
        closed = true
        let sockets = resources
        let pendingTimers = timers
        let reverse = failure == nil ? reverseControl : nil
        resources.removeAll(); timers.removeAll()
        condition.broadcast()
        condition.unlock()
        pendingTimers.forEach { $0.cancel() }
        if let reverse {
            do {
                try sendMirrorControl(reverse, start: false, identifier: UInt32.max, timeout: 0.25)
                log("极核已发送停止投屏通知")
            } catch {
                log("极核停止通知发送失败：\(error.localizedDescription)")
            }
        }
        sockets.forEach { $0.close() }
        condition.lock()
        closeComplete = true
        condition.broadcast()
        condition.unlock()
    }

    private func tracked(_ socket: ZeehoSocket) throws -> ZeehoSocket {
        condition.lock()
        defer { condition.unlock() }
        if closed { socket.close(); throw ZeehoError.closed }
        resources.append(socket)
        return socket
    }

    private func accept(_ server: ZeehoSocket, port: UInt16) {
        do {
            while true {
                let socket = try tracked(server.accept(remoteIP: targetIP))
                log("极核 TCP\(port) 已回连")
                if port == ports.video {
                    condition.lock()
                    if video == nil && !closed { video = socket; condition.broadcast() }
                    else { socket.close() }
                    condition.unlock()
                } else {
                    Thread.detachNewThread { [self] in
                        do {
                            if port == ports.auxiliary { try auxiliary(socket) }
                            else { try control(socket) }
                        } catch {
                            let channel = port == ports.auxiliary ? "媒体控制 TCP\(port)" : "会话控制 TCP\(port)"
                            fail(ZeehoError.channel(channel, error))
                        }
                    }
                }
            }
        } catch { fail(error) }
    }

    private func control(_ socket: ZeehoSocket) throws {
        var reverseStarted = false
        var reportedUnsupported = false
        while true {
            // 连接在两条完整消息之间可以静默，收到半条消息后仍限制读取时间。
            var readingHeader = true
            let request = try ZeehoProtocol.readControl { count in
                defer { readingHeader = false }
                return try socket.readExactly(count, waitForFirstByte: readingHeader)
            }
            var payload = Data()
            switch request.command {
            case 0x10000, 0x20000, 0x10740, 0x10040, 0x70000000:
                break
            case 0x103b0 where profile == .zeehoAE4i:
                break
            case 0x103b1 where profile == .zeehoAE4i:
                continue
            case 0x10690, 0x10780:
                // 极核上报 FTP 速率和运行日志，投屏会话只确认收到。
                break
            case 0x103e0:
                // 0x103e1 是收件确认。序列号校验结果使用独立命令。
                log("极核收到序列号校验请求，等待仪表继续媒体协商")
            case 0x10350:
                do {
                    let button = try ZeehoProtocol.parseButtonEvent(request.payload)
                    onKeyEvent?(.pxcButton(code: button.code, type: button.type))
                } catch {
                    log("极核按键报文解析失败：\(error.localizedDescription)")
                }
            case 0x10490:
                onKeyEvent?(.switchFront)
            case 0x10010:
                let object = try ZeehoProtocol.object(request.payload)
                guard let name = object["HUName"] as? String, !name.isEmpty, name.utf8.count <= 128,
                      let huid = object["HUID"] as? String, !huid.isEmpty else {
                    throw ZeehoError.protocolFailure("仪表设备资料不完整")
                }
                if name == "TL-DASH-V2" {
                    throw ZeehoError.protocolFailure("目标报告台铃 TL-DASH-V2，请检查仪表配置")
                }
                condition.lock(); let identity = self.identity; condition.unlock()
                guard let identity else { throw ZeehoError.closed }
                let signature = try identity.sign(huid)
                payload = try ZeehoProtocol.json([
                    "pxcVersion": "1.0.2", "phoneUUID": identity.phoneID,
                    "phoneBrand": "iPhone", "phoneModel": phone.model,
                    "phoneOsVersion": phone.systemVersion, "phoneOs": "iOS",
                    "package": phone.package, "versionCode": phone.versionCode, "token": 0,
                    "pubkey": try identity.publicKey().base64EncodedString(),
                    "encryptedHUID": signature.base64EncodedString(), "bluetoothName": "",
                    "supportH264IFrame": true, "supportFunction": 128, "mirrorRequestReconnect": true
                ])
                try replyControl(socket, request, payload: payload)
                condition.lock()
                self.huid = huid; signedHUID = signature; condition.broadcast()
                condition.unlock()
                log("仪表报告 HUName=\(name.debugDescription)，已回应本机 RSA2048 身份")
                continue
            case 0x10450:
                let time = Int64(Date().timeIntervalSince1970 * 1_000)
                payload = try ZeehoProtocol.json([
                    "time": time, "currentTime": time + Int64(TimeZone.current.secondsFromGMT()) * 1_000,
                    "currentTimeZone": TimeZone.current.identifier
                ])
            case 0x80000010:
                // 这是“不支持”回应，不是请求。可选状态不被支持时，
                // 仍等待身份、媒体配置与启动三个必要条件，不触发额外状态发送。
                if !reportedUnsupported {
                    reportedUnsupported = true
                    log("仪表报告不支持某项控制消息，继续核对必要媒体协商")
                }
                continue
            case 0x20021, 0x20031, 0x204c1, 0x20491, 0x20051, 0x20591, 0x205a1, 0x70000001:
                continue // 回应不再回应，避免往返循环。
            default:
                throw ZeehoError.protocolFailure(String(format: "未支持的协商命令 0x%08x", request.command))
            }
            try replyControl(socket, request, payload: payload)
            if request.command == 0x20000 && !reverseStarted {
                reverseStarted = true
                try sendControl(socket, command: 0x204c0, identifier: 1, object: ["state": 0, "msg": ""])
                try sendControl(socket, command: 0x20020, identifier: 2, object: phone.display(mode: 2))
                try sendControl(socket, command: 0x20030, identifier: 3, object: phone.display(mode: 1))
                try socket.write(ZeehoProtocol.control(0x20050, identifier: 4))
                try sendControl(socket, command: 0x205a0, identifier: 5, object: ["isMaskVisible": false])
                try startZeehoMirror(socket)
                startHeartbeat(socket)
            }
        }
    }

    private func replyControl(_ socket: ZeehoSocket, _ request: ZeehoProtocol.Control, payload: Data) throws {
        try socket.write(ZeehoProtocol.control(request.command &+ 1, identifier: request.identifier, payload: payload))
    }

    private func sendControl(_ socket: ZeehoSocket, command: UInt32, identifier: UInt32,
                             object: [String: Any]) throws {
        try socket.write(ZeehoProtocol.control(command, identifier: identifier, payload: ZeehoProtocol.json(object)))
    }

    private func startZeehoMirror(_ socket: ZeehoSocket) throws {
        condition.lock()
        defer { condition.unlock() }
        try checkLocked()
        guard reverseControl == nil else { return }
        try sendMirrorControl(socket, start: true, identifier: 6, timeout: 0.25)
        reverseControl = socket
        log("极核已发送开始投屏通知")
        condition.broadcast()
    }

    private func sendMirrorControl(_ socket: ZeehoSocket, start: Bool, identifier: UInt32,
                                   timeout: TimeInterval) throws {
        let payload = try ZeehoProtocol.json(["control": start ? 1 : 0])
        try socket.write(ZeehoProtocol.control(0x20590, identifier: identifier, payload: payload), timeout: timeout)
    }

    private func startHeartbeat(_ socket: ZeehoSocket) {
        // iOS 成功抓包中同屏状态只在启动时发送，反向连接随后用 0x70000000 保活。
        let timer = DispatchSource.makeTimerSource(queue: DispatchQueue(label: "local.zynpg.jh.zeeho.heartbeat"))
        var identifier: UInt32 = 7
        timer.schedule(deadline: .now() + 2, repeating: 2)
        timer.setEventHandler { [weak self, weak socket] in
            guard let self, let socket else { return }
            do {
                try socket.write(ZeehoProtocol.control(0x70000000, identifier: identifier))
                identifier &+= 1
            } catch { self.fail(ZeehoError.channel("发送会话保活", error)) }
        }
        condition.lock()
        let stopped = closed
        if !stopped { timers.append(timer) }
        // 即便已经停止，也先激活再取消，避免释放未激活的 dispatch source。
        timer.resume()
        if stopped { timer.cancel() }
        condition.unlock()
    }

    private func auxiliary(_ socket: ZeehoSocket) throws {
        while true {
            // 此通道可能长时间空闲，停止通过 shutdown 唤醒。
            var readingHeader = true
            let request = try ZeehoProtocol.readAuxiliary { count in
                defer { readingHeader = false }
                return try socket.readExactly(count, waitForFirstByte: readingHeader)
            }
            var payload = Data()
            let response: UInt16
            switch request.command {
            case 0x10:
                guard request.payload.count >= 32 else {
                    throw ZeehoError.protocolFailure("媒体配置载荷不足 32 字节")
                }
                let width = Int(request.payload.uint16LE(0))
                let height = Int(request.payload.uint16LE(2))
                guard let size = profile.outputSize(width: width, height: height) else {
                    throw ZeehoError.protocolFailure("仪表媒体尺寸 \(width)×\(height) 与极核配置不符")
                }
                let deadline = Date().addingTimeInterval(5)
                condition.lock()
                while signedHUID == nil && !closed {
                    if !condition.wait(until: deadline) { break }
                }
                let signature = signedHUID, huid = self.huid, identity = self.identity
                condition.unlock()
                guard let signature, let huid, let identity else { throw ZeehoError.closed }
                // 回显有两种写法：原厂是 base64 文本，PC 模拟器早期直接贴裸签名。
                // 先按裸字节日比，再按 base64 比，两种都认，避免模拟器/实车任一端写法不同就协商失败。
                let tail = Data(request.payload.dropFirst(32))
                let echoed: Data
                if tail == signature {
                    echoed = tail
                } else if let decoded = Data(base64Encoded: tail, options: .ignoreUnknownCharacters),
                          decoded == signature {
                    echoed = decoded
                } else {
                    let text = String(data: tail, encoding: .utf8) ?? "<非 UTF-8>"
                    log("媒体身份回显不匹配：载荷 \(request.payload.count)B，尾部 \(tail.count)B（\(text.prefix(24))…），本机签名 \(signature.count)B")
                    throw ZeehoError.protocolFailure("媒体身份回显不匹配")
                }
                try identity.verify(echoed, huid: huid)
                payload.appendLE(UInt32(2))
                payload.appendLE(UInt16(size.width))
                payload.appendLE(UInt16(size.height))
                response = 0x11
                let enhanced = request.payload.uint32LE(4) == 60 && request.payload.uint32LE(8) == 2
                    && request.payload.uint32LE(20) == 6_291_456
                let matches = condition.withLock {
                    if let outputSize { return outputSize == size && enhancedVideo == enhanced }
                    outputSize = size
                    enhancedVideo = enhanced
                    return true
                }
                guard matches else { throw ZeehoError.protocolFailure("仪表在同一会话内更改了媒体尺寸") }
                log("媒体身份回显校验通过，仪表报告 \(width)×\(height)，回应 H.264 / \(size.width)×\(size.height)")
            case 0x70:
                let ready = condition.withLock { outputSize != nil }
                guard ready else { throw ZeehoError.protocolFailure("仪表在配置完成前请求媒体启动") }
                try socket.write(ZeehoProtocol.auxiliary(0x71, token: request.token))
                condition.lock(); mediaStarted = true; condition.broadcast(); condition.unlock()
                continue
            case 0x40: response = 0x41
            case 0x30:
                response = 0x31; payload.appendLE(UInt32(5002)); payload.appendLE(UInt32(1))
            case 0x60:
                response = 0x61; payload = try ZeehoProtocol.json(["supportFunction": 0])
            case 0x20:
                if let event = ZeehoProtocol.parseScreenEvent(request.payload), event.eventType == 4 {
                    onKeyEvent?(.systemKey(keyValue: event.keyValue))
                }
                continue
            default:
                response = 0x7f02
                log(String(format: "媒体控制通道暂不支持 0x%04x", request.command))
            }
            try socket.write(ZeehoProtocol.auxiliary(response, token: request.token, payload: payload))
        }
    }

    private func checkLocked() throws {
        if let failure { throw failure }
        if closed { throw ZeehoError.closed }
    }

    private func fail(_ error: Error) {
        condition.lock()
        let shouldFail = !closed && failure == nil
        if shouldFail { failure = error }
        condition.unlock()
        if shouldFail { close() }
    }
}

private final class EasyConnDiscovery: NSObject, NetServiceBrowserDelegate, NetServiceDelegate {
    private var services: [NetService] = []
    private var target = in_addr()
    private let allowed: ClosedRange<UInt16>
    private var port: UInt16?
    private var unavailable = false

    init(allowed: ClosedRange<UInt16>) { self.allowed = allowed }

    func findPort(targetIP: String, check: () throws -> Void) throws -> UInt16? {
        guard inet_pton(AF_INET, targetIP, &target) == 1 else { return nil }
        let browser = NetServiceBrowser()
        browser.delegate = self
        browser.searchForServices(ofType: "_EasyConn._tcp.", inDomain: "local.")
        defer {
            browser.stop()
            for service in services { service.stop() }
        }
        let deadline = ProcessInfo.processInfo.systemUptime + 0.8
        while port == nil && !unavailable && ProcessInfo.processInfo.systemUptime < deadline {
            try check()
            _ = RunLoop.current.run(mode: .default, before: Date(timeIntervalSinceNow: 0.05))
        }
        try check()
        return port
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        guard services.count < 8 else { return }
        services.append(service)
        service.delegate = self
        service.resolve(withTimeout: 0.8)
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didNotSearch errorDict: [String: NSNumber]) {
        unavailable = true
    }

    func netServiceDidResolveAddress(_ sender: NetService) {
        guard let candidate = UInt16(exactly: sender.port), allowed.contains(candidate),
              sender.addresses?.contains(where: matchesTarget) == true else { return }
        port = candidate
    }

    private func matchesTarget(_ data: Data) -> Bool {
        guard data.count >= MemoryLayout<sockaddr_in>.size else { return false }
        let address = data.withUnsafeBytes { $0.loadUnaligned(as: sockaddr_in.self) }
        return address.sin_family == sa_family_t(AF_INET) && address.sin_addr.s_addr == target.s_addr
    }
}
