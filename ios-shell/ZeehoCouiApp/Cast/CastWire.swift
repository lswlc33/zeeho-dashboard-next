import Foundation

/// Lightweight synchronous codec for Zeeho cast wire packets. All integer fields are little-endian.
/// Protocol baseline: app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/cast/CastWire.java.
public enum CastWire {
    public static let portData = 10920
    public static let portMedia = 10921
    public static let portControl = 10922
    public static let portStatus = 10930
    public static let fallbackGoIP = "192.168.0.1"

    public static let controlHeader = 16
    public static let controlMin = 16
    public static let controlMax = 262_144
    public static let mediaHeader = 8
    public static let mediaBodyMax = 65_535
    public static let captureConfigMinBytes = 30
    public static let defaultBitrate = 2_097_152
    public static let codecAVC = 2
    public static let maxFrameBytes = 32 * 1024 * 1024

    public static let msgPing: Int32 = 0x70000000
    public static let msgPong: Int32 = 0x70000001
    public static let msgAck: Int32 = 0x00010000
    public static let msgAckReply: Int32 = 0x00010001
    public static let msgInfoA: Int32 = 0x000106D0
    public static let msgInfoAReply: Int32 = 0x000106D1
    public static let msgInfoB: Int32 = 0x00020000
    public static let msgInfoBReply: Int32 = 0x00020001
    public static let msgSessionState: Int32 = 0x000204C0
    public static let msgDisplayConfigRotated: Int32 = 0x00020020
    public static let msgDisplayConfig: Int32 = 0x00020030
    public static let msgDisplayReset: Int32 = 0x00020050
    public static let msgDisplayMask: Int32 = 0x000205A0
    public static let msgMirrorControl: Int32 = 0x00020590
    public static let msgClientInfoRequest: Int32 = 0x00010010
    public static let msgClientInfo: Int32 = 0x00010011
    public static let msgSerialCheck: Int32 = 0x000103E0
    public static let msgSerialAck: Int32 = 0x000103E1
    public static let msgSerialResult: Int32 = 0x000201C0
    public static let msgQuerySpeed: Int32 = 0x00010690
    public static let msgRunningLog: Int32 = 0x00010780
    public static let msgRunningLogAck: Int32 = 0x00010781
    public static let msgStartSignal: Int32 = 0x00030020
    public static let msgUnsupported: Int32 = Int32(bitPattern: 0x80000010)
    public static let statusProbeRequest: Int32 = 0x70000010
    public static let statusProbeResponse: Int32 = 0x70000011
    public static let statusProbeConnectTimeoutMs = 4_000
    public static let statusProbeReadTimeoutMs = 4_000

    public static let cmdConfigure = 16
    public static let cmdConfigureAck = 17
    public static let cmdHeartbeatA = 48
    public static let cmdHeartbeatAReply = 49
    public static let cmdHeartbeatB = 64
    public static let cmdHeartbeatBReply = 65
    public static let cmdViewConfig = 96
    public static let cmdViewConfigReply = 97
    public static let cmdStart = 112
    public static let cmdStartAck = 113
    public static let cmdPullFrame = 114
    public static let heartbeatReply = Data([0x8a, 0x13, 0, 0, 1, 0, 0, 0])
    public static let viewConfigReplyJSON = "{\"viewAreaConfig\":{\"state\":0},\"supportFunction\":0}"

    public enum CodecError: Error, Equatable {
        case controlTooLarge
        case mediaCommandOutOfRange(Int)
        case mediaBodyTooLarge(Int)
        case truncatedFrameHeader
        case invalidControlLength(Int)
        case invalidControlChecksum
        case invalidMediaLength(Int)
        case truncatedFrameBody
        case truncatedFramePacket
        case invalidFrameLength(Int32)
        case captureConfigurationTooShort
        case invalidCaptureDimensions(Int, Int)
    }

    public struct ControlFrame: Equatable {
        public let type: Int32
        public let code: Int32
        public let body: Data
        public init(type: Int32, code: Int32 = 0, body: Data = Data()) { self.type = type; self.code = code; self.body = body }
        public var bodyText: String { String(decoding: body, as: UTF8.self) }
        public func encoded() throws -> Data { try CastWire.encodeControlFrame(self) }
    }

    public struct MediaFrame: Equatable {
        public let command: Int
        public let serial: Int32
        public let body: Data
        public init(command: Int, serial: Int32, body: Data = Data()) throws {
            guard (0...0xffff).contains(command) else { throw CodecError.mediaCommandOutOfRange(command) }
            guard body.count <= mediaBodyMax else { throw CodecError.mediaBodyTooLarge(body.count) }
            self.command = command; self.serial = serial; self.body = body
        }
        public var bodyText: String { String(decoding: body, as: UTF8.self) }
        public func encoded() -> Data { CastWire.encodeMediaFrame(self) }
        public static func emptyReply(command: Int, serial: Int32) throws -> MediaFrame { try MediaFrame(command: command, serial: serial) }
    }

    public struct FramePacket: Equatable {
        public let length: Int32
        public let index: Int32
        public let frame: Data
    }

    public struct CaptureConfig: Equatable {
        public let width: Int
        public let height: Int
        public let fps: Int32
        public let encoder: Int32
        public let bitrate: Int32
        public let extended: Bool
        public var supportsEnhancedPerformance: Bool { encoder == Int32(codecAVC) && fps == 60 && bitrate == 3 * Int32(defaultBitrate) }

        public static func parse(_ body: Data) throws -> CaptureConfig {
            guard body.count >= captureConfigMinBytes else { throw CodecError.captureConfigurationTooShort }
            let width = Int(body.readU16LE(at: 0)); let height = Int(body.readU16LE(at: 2))
            guard width >= 16 && height >= 16 else { throw CodecError.invalidCaptureDimensions(width, height) }
            let rawEncoder = body.readI32LE(at: 8)
            return CaptureConfig(width: width, height: height, fps: body.readI32LE(at: 4), encoder: rawEncoder == 0 ? Int32(codecAVC) : rawEncoder, bitrate: body.readI32LE(at: 20), extended: body[29] != 0)
        }

        public static func build(width: Int, height: Int, fps: Int32, encoder: Int32, bitrate: Int32, extended: Bool) -> Data {
            var out = Data(repeating: 0, count: captureConfigMinBytes)
            out.writeU16LE(UInt16(truncatingIfNeeded: width), at: 0); out.writeU16LE(UInt16(truncatingIfNeeded: height), at: 2)
            out.writeI32LE(fps, at: 4); out.writeI32LE(encoder, at: 8); out.writeI32LE(bitrate, at: 20)
            out[29] = extended ? 1 : 0
            return out
        }

        public static func encoderReply(codec: Int32, width: Int, height: Int, extendedAck: Bool) -> Data {
            var out = Data(repeating: 0, count: 9)
            out.writeI32LE(codec, at: 0); out.writeU16LE(UInt16(truncatingIfNeeded: width), at: 4); out.writeU16LE(UInt16(truncatingIfNeeded: height), at: 6)
            out[8] = extendedAck ? 1 : 0
            return out
        }
    }

    /// Drain every complete packet and normalize the retained slice for the next receive.
    static func drain(_ bytes: Data, control: Bool, consume: (Data) throws -> Void) throws -> Data {
        let header = control ? controlHeader : mediaHeader
        var start = bytes.startIndex
        while bytes.endIndex - start >= header {
            let size = control ? Int(bytes.readI32LE(at: start + 4)) : mediaHeader + Int(bytes.readU16LE(at: start + 2))
            if control, !(controlMin...controlMax).contains(size) { throw CodecError.invalidControlLength(size) }
            guard bytes.endIndex - start >= size else { break }
            try consume(bytes.subdata(in: start..<(start + size)))
            start += size
        }
        return Data(bytes[start...])
    }

    public static func encodeControlFrame(_ frame: ControlFrame) throws -> Data {
        let length = frame.body.count + controlHeader
        guard length <= controlMax else { throw CodecError.controlTooLarge }
        var out = Data(); out.reserveCapacity(length)
        out.appendI32LE(frame.type); out.appendI32LE(Int32(length)); out.appendI32LE(Int32(bitPattern: UInt32(length) ^ UInt32(bitPattern: frame.type))); out.appendI32LE(frame.code)
        out.append(frame.body)
        return out
    }

    /// Returns nil for clean EOF (empty Data); throws when a packet is incomplete. Trailing bytes are ignored.
    public static func decodeControlFrame(_ bytes: Data) throws -> ControlFrame? {
        if bytes.isEmpty { return nil }
        guard bytes.count >= controlHeader else { throw CodecError.truncatedFrameHeader }
        let type = bytes.readI32LE(at: 0); let length = bytes.readI32LE(at: 4); let checksum = bytes.readI32LE(at: 8); let code = bytes.readI32LE(at: 12)
        guard length >= controlMin && length <= controlMax else { throw CodecError.invalidControlLength(Int(length)) }
        guard (length ^ type) == checksum else { throw CodecError.invalidControlChecksum }
        guard bytes.count >= Int(length) else { throw CodecError.truncatedFrameBody }
        return ControlFrame(type: type, code: code, body: bytes.subdata(in: controlHeader..<Int(length)))
    }

    public static func encodeMediaFrame(_ frame: MediaFrame) -> Data {
        var out = Data(); out.reserveCapacity(mediaHeader + frame.body.count)
        out.appendU16LE(UInt16(frame.command)); out.appendU16LE(UInt16(frame.body.count)); out.appendI32LE(frame.serial); out.append(frame.body)
        return out
    }

    /// Returns nil for clean EOF (empty Data); throws when a packet is incomplete. Trailing bytes are ignored.
    public static func decodeMediaFrame(_ bytes: Data) throws -> MediaFrame? {
        if bytes.isEmpty { return nil }
        guard bytes.count >= mediaHeader else { throw CodecError.truncatedFrameHeader }
        let command = Int(bytes.readU16LE(at: 0)); let bodyLength = Int(bytes.readU16LE(at: 2)); let serial = bytes.readI32LE(at: 4)
        guard bodyLength <= mediaBodyMax else { throw CodecError.invalidMediaLength(bodyLength) }
        guard bytes.count >= mediaHeader + bodyLength else { throw CodecError.truncatedFrameBody }
        return try MediaFrame(command: command, serial: serial, body: bytes.subdata(in: mediaHeader..<mediaHeader + bodyLength))
    }

    public static func encodeFramePacket(_ frame: Data?, index: Int32, extended: Bool) -> Data {
        let payload = frame ?? Data(); let withIndex = extended && !payload.isEmpty
        var out = Data(); out.reserveCapacity((withIndex ? 8 : 4) + payload.count)
        out.appendI32LE(Int32(payload.count + (withIndex ? 4 : 0)))
        if withIndex { out.appendI32LE(index) }
        out.append(payload)
        return out
    }

    public static func decodeFramePacket(_ bytes: Data, extended: Bool) throws -> FramePacket {
        guard bytes.count >= 4 else { throw CodecError.truncatedFramePacket }
        let length = bytes.readI32LE(at: 0)
        guard length >= 0 && length <= maxFrameBytes else { throw CodecError.invalidFrameLength(length) }
        if length == 0 { return FramePacket(length: 0, index: -1, frame: Data()) }
        guard bytes.count >= 4 + Int(length) else { throw CodecError.truncatedFrameBody }
        if !extended { return FramePacket(length: length, index: -1, frame: bytes.subdata(in: 4..<4 + Int(length))) }
        let frameLength = Int(length) - 4
        guard frameLength >= 0 else { throw CodecError.truncatedFrameBody }
        return FramePacket(length: length, index: bytes.readI32LE(at: 4), frame: bytes.subdata(in: 8..<8 + frameLength))
    }
}

private extension Data {
    func readU16LE(at offset: Int) -> UInt16 { UInt16(self[offset]) | UInt16(self[offset + 1]) << 8 }
    func readI32LE(at offset: Int) -> Int32 { Int32(bitPattern: UInt32(self[offset]) | UInt32(self[offset + 1]) << 8 | UInt32(self[offset + 2]) << 16 | UInt32(self[offset + 3]) << 24) }
    mutating func appendU16LE(_ value: UInt16) { append(UInt8(truncatingIfNeeded: value)); append(UInt8(truncatingIfNeeded: value >> 8)) }
    mutating func appendI32LE(_ value: Int32) { let raw = UInt32(bitPattern: value); append(UInt8(truncatingIfNeeded: raw)); append(UInt8(truncatingIfNeeded: raw >> 8)); append(UInt8(truncatingIfNeeded: raw >> 16)); append(UInt8(truncatingIfNeeded: raw >> 24)) }
    mutating func writeU16LE(_ value: UInt16, at offset: Int) { self[offset] = UInt8(truncatingIfNeeded: value); self[offset + 1] = UInt8(truncatingIfNeeded: value >> 8) }
    mutating func writeI32LE(_ value: Int32, at offset: Int) { let raw = UInt32(bitPattern: value); self[offset] = UInt8(truncatingIfNeeded: raw); self[offset + 1] = UInt8(truncatingIfNeeded: raw >> 8); self[offset + 2] = UInt8(truncatingIfNeeded: raw >> 16); self[offset + 3] = UInt8(truncatingIfNeeded: raw >> 24) }
}
