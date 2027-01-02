import Foundation
import CoreFoundation
import CryptoKit

// 小组件自己拉车况的最小客户端（照官方 `ZHEEHTTPSessionManager` + `ZHNetTool` 的做法）。
//
// ## 为什么放在 Shared
//
// 扩展要能独立发请求，就不能依赖主 App 的 `IOSBackgroundClient`（那个类在 Host 模块里，
// 且绑定后台任务语义）。这里只放**纯函数 + 一次有界 URLSession**，Host 与扩展都能链接，
// 密钥仍然只从 `WidgetCredential` 读、不写死在源码里（`ios-shell/` 会整体同步到公开仓库）。
//
// ## 签名算法
//
// 与 `IOSBackgroundSigning`（BackgroundSigning.swift）以及网页 `sign.js` 完全同一套：
//     sign = md5Hex(sha1Hex(排序后 query + param + SECRET))
// query 按 key 字典序、value 不编码、丢弃空值；param 固定为
// `appId=..&nonce=..&timestamp=<毫秒>`。**顺序不能变**，服务端按原串验签。
//
// 这里没有直接复用 `IOSBackgroundSigning`：那个枚举在 Host 模块里、`ios-shell/` 根目录，
// 扩展不链接 Host 源码（build-support.py 的 target 契约）。算法只有十行，两边各自一份
// 比把 Host 源码塞进扩展干净；差异必须保持为零，改动时两边一起看。
public enum WidgetSigning {
    public static let apiBase = "https://tapi.zeehoev.com"
    private static let nonceAlphabet = Array("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz")

    public static func hex(_ data: Data) -> String {
        data.map { String(format: "%02x", $0) }.joined()
    }
    public static func sha1Hex(_ text: String) -> String {
        hex(Data(Insecure.SHA1.hash(data: Data(text.utf8))))
    }
    public static func md5Hex(_ text: String) -> String {
        hex(Data(Insecure.MD5.hash(data: Data(text.utf8))))
    }
    public static func nonce(length: Int = 16) -> String {
        var generator = SystemRandomNumberGenerator()
        return String((0..<length).map { _ in nonceAlphabet.randomElement(using: &generator)! })
    }
    public static func param(appID: String, nonce: String, timestamp milliseconds: Int64) -> String {
        "appId=\(appID)&nonce=\(nonce)&timestamp=\(milliseconds)"
    }
    /// app 域 query 签名（小组件全部走 GET，不需要 body 那条）。
    public static func querySignature(query: [(String, String)], param: String, secret: String) -> String {
        let sorted = query.filter { !$0.1.isEmpty }.sorted { $0.0 < $1.0 }
            .map { "\($0.0)=\($0.1)" }.joined(separator: "&")
        return md5Hex(sha1Hex(sorted + param + secret))
    }
}

/// 小组件一次取数的结果。字段与 `SystemVehicleSnapshot` 一一对应，缺测保持 nil。
public struct WidgetFetchedVehicle: Equatable, Sendable {
    public var name: String?
    public var socPercent: Double?
    public var charging: Bool?
    /// 原始充电枚举：0=未充电，1=充电中，2=已充满；展示层仍使用 charging Bool。
    public var chargeStateCode: Int?
    public var chargeProgressPercent: Double?
    public var voltage: Double?
    public var current: Double?
    public var power: Double?
    public var lockState: Int?
    public var seatState: Int?
    public var online: Int?
    public var todayMileKm: Double?
    public var lastMileKm: Double?
    public var lastRideMinutes: Double?
    public var totalMileKm: Double?
    public var rangeKm: Double?
    public var integral: Double?
    public var unread: Int?
    public var tireFrontBar: Double?
    public var tireRearBar: Double?
    public var tireFrontTemp: Double?
    public var tireRearTemp: Double?
    /// 车况类采样的响应到达时刻（毫秒）。
    public var sampledAt: Int64
    /// 轻量充电探测只交付给调用方并记录实际观测，不替换完整展示缓存。
    let coreOnly: Bool
    /// 统计类字段的响应到达时刻（毫秒）；一个统计字段都没拿到时为 nil。
    public var statsUpdatedAt: Int64?
    var seed: SystemVehicleSnapshot?
    var generation: UUID?
    var grantAt: Int64 = 0
    var sensorType: String?
    var supplementDeadline: TimeInterval?
    var attempts: [WidgetFetchGroup: WidgetFetchAttempt] = [:]

    /// 核心车况没有任何数值时，车名/状态位/账号统计不足以替换已有完整快照。
    public var hasCoreMeasurements: Bool {
        socPercent != nil || voltage != nil || current != nil || power != nil
            || totalMileKm != nil || rangeKm != nil
    }

    public var hasStatistics: Bool {
        statsUpdatedAt != nil && (voltage != nil || current != nil || power != nil
            || lockState != nil || seatState != nil || online != nil
            || todayMileKm != nil || lastMileKm != nil || lastRideMinutes != nil
            || totalMileKm != nil || rangeKm != nil || integral != nil || unread != nil
            || tireFrontBar != nil || tireRearBar != nil
            || tireFrontTemp != nil || tireRearTemp != nil)
    }
}

private protocol WidgetStatValues {
    var todayMileKm: Double? { get }
    var lastMileKm: Double? { get }
    var lastRideMinutes: Double? { get }
    var totalMileKm: Double? { get }
    var socPercent: Double? { get }
    var rangeKm: Double? { get }
    var voltage: Double? { get }
    var current: Double? { get }
    var power: Double? { get }
    var charging: Bool? { get }
    var integral: Double? { get }
    var unread: Int? { get }
    var tireFrontBar: Double? { get }
    var tireRearBar: Double? { get }
    var tireFrontTemp: Double? { get }
    var tireRearTemp: Double? { get }
}

extension WidgetFetchedVehicle: WidgetStatValues {}
extension SystemVehicleSnapshot: WidgetStatValues {}

private extension WidgetStatValues {
    func hasField(_ field: WidgetStatField) -> Bool {
        switch field {
        case .today: return todayMileKm != nil
        case .last: return lastMileKm != nil
        case .duration: return lastRideMinutes != nil
        case .total: return totalMileKm != nil
        case .soc: return socPercent != nil
        case .range: return rangeKm != nil
        case .voltage: return voltage != nil
        case .current: return current != nil
        case .power: return power != nil
        case .chargeState: return charging != nil
        case .integral: return integral != nil
        case .unread: return unread != nil
        case .tireFront: return tireFrontBar != nil
        case .tireRear: return tireRearBar != nil
        case .tireTempFront: return tireFrontTemp != nil
        case .tireTempRear: return tireRearTemp != nil
        case .tirePair: return tireFrontBar != nil && tireRearBar != nil
        case .fullAt, .charged: return false
        }
    }
}

public struct WidgetHistorySample: Codable, Equatable, Sendable {
    public let ownerID: String
    public let sampledAt: Int64
    public let socPercent: Double?
    public let voltage: Double?
    public let current: Double?
    public let power: Double?
    public let chargeState: Int
    public let totalMileKm: Double?

    public init(ownerID: String, sampledAt: Int64, socPercent: Double?, voltage: Double?, current: Double?, power: Double?, chargeState: Int, totalMileKm: Double?) {
        self.ownerID = ownerID; self.sampledAt = sampledAt; self.socPercent = socPercent
        self.voltage = voltage; self.current = current; self.power = power
        self.chargeState = chargeState; self.totalMileKm = totalMileKm
    }
}

/// Independent WidgetKit refreshes are persisted until the host Kotlin ledger consumes them.
/// The key is owner scoped; samples contain no token or raw VIN.
public enum WidgetHistoryStore {
    private static let key = "zeehocoui.ios.widget-history.v1"
    private static let activeOwnerKey = "zeehocoui.ios.widget-history.active-owner.v1"
    private static let retentionMs: Int64 = 31 * 24 * 60 * 60 * 1000
    private static let maxSamples = 512

    public static func setActiveOwner(_ ownerID: String) {
        guard !ownerID.isEmpty else { return }
        let defaults = UserDefaults(suiteName: AppGroup.current())
        defaults?.set(ownerID, forKey: activeOwnerKey)
        defaults?.synchronize()
    }

    public static func append(_ vehicle: WidgetFetchedVehicle, ownerID: String, at date: Date = Date()) {
        guard !ownerID.isEmpty, vehicle.socPercent != nil || vehicle.voltage != nil || vehicle.current != nil || vehicle.power != nil else { return }
        let defaults = UserDefaults(suiteName: AppGroup.current())
        let decoder = JSONDecoder(); let encoder = JSONEncoder()
        let previous = defaults?.data(forKey: key).flatMap { try? decoder.decode([WidgetHistorySample].self, from: $0) } ?? []
        let now = Int64(date.timeIntervalSince1970 * 1000)
        let sample = WidgetHistorySample(ownerID: ownerID, sampledAt: vehicle.sampledAt > 0 ? vehicle.sampledAt : now,
            socPercent: vehicle.socPercent, voltage: vehicle.voltage, current: vehicle.current, power: vehicle.power,
            chargeState: vehicle.chargeStateCode ?? vehicle.charging.map { $0 ? 1 : 0 } ?? -1, totalMileKm: vehicle.totalMileKm)
        guard !previous.contains(where: { $0.ownerID == ownerID && $0.sampledAt == sample.sampledAt }) else { return }
        let retained = (previous + [sample]).filter { $0.sampledAt >= now - retentionMs }.suffix(maxSamples)
        guard let data = try? encoder.encode(Array(retained)) else { return }
        defaults?.set(data, forKey: key)
        defaults?.synchronize()
    }
}

public enum WidgetFetchError: Error, Equatable, Sendable {
    case noCredential
    case unauthorized
    case throttled(TimeInterval)
    case noData
    case server(Int)
    case network
    case decode

    var stopsRequests: Bool {
        switch self {
        case .unauthorized, .throttled: return true
        default: return false
        }
    }

    public var code: String {
        switch self {
        case .noData: return "no_data"
        case .noCredential: return "no_credential"
        case .unauthorized: return "http_401"
        case .throttled: return "http_429"
        case let .server(status): return "http_\(status)"
        case .network: return "network"
        case .decode: return "decode"
        }
    }
}

/// 扩展进程里的取数器。
///
/// 主页和电池并发，附加统计只取当前布局需要的项目。
public enum WidgetVehicleClient {
    private typealias JSONReply = Result<[String: Any], WidgetFetchError>
    private static let coreTimeout: TimeInterval = 5
    private static let statisticsBudget: TimeInterval = 1.5

    static func fetch(_ credential: WidgetCredential, at date: Date, coreOnly: Bool,
                      settings: SystemWidgetSettings?, batch: WidgetFetchCache.Record,
                      seed: SystemVehicleSnapshot?, force: Bool, until: TimeInterval?) async -> Result<WidgetFetchedVehicle, WidgetFetchError> {
        guard credential.isUsable(at: date) else { return .failure(.noCredential) }
        let session = makeSession()
        defer { session.finishTasksAndInvalidate() }
        var out: WidgetFetchedVehicle
        let fields: Set<WidgetStatField>
        if let seed {
            // 只补缺项，不重取核心；原字段的原始时钟在组装快照时保留。
            out = WidgetFetchedVehicle(sampledAt: seed.updatedAt, coreOnly: false)
            out.seed = seed
            out.sensorType = batch.sensorType
            fields = missingFields(settings, owner: batch.owner, vehicle: seed, at: date, attempts: batch.attempts)
        } else {
            switch await fetchCore(session, credential: credential, coreOnly: coreOnly) {
            case .failure(let error): return .failure(error)
            case .success(let core): out = core
            }
            guard out.hasCoreMeasurements else { return .failure(.noData) }
            let current = coreOnly ? nil : (try? SystemSnapshotStore.widgetSettings(expectedOwner: batch.owner))
            fields = coreOnly ? [] : requestedFields(current, owner: batch.owner, charging: out.charging == true)
                // 核心已经取过，按本次实际返回判缺，不能让上轮空值冷却遮住仍缺的字段。
                .filter { group($0) == .core || batch.attempts[group($0)]?.blocks(at: date, force: force, fullFetch: true) != true }
            let missingCore = fields.contains { group($0) == .core && !out.hasField($0) }
            out.attempts[.core] = WidgetFetchAttempt(error: nil, hasValue: !missingCore)
        }
        out.grantAt = batch.grantAt
        out.generation = batch.generation
        let homeAt = out.sampledAt
        let sensorType = out.sensorType ?? "EXTERNAL"
        // 所有附加请求（含串行 uid 探测）共用一个截止点，不为下一项重新计时。
        let deadline = until ?? (ProcessInfo.processInfo.systemUptime + statisticsBudget)
        out.supplementDeadline = coreOnly ? nil : deadline
        if !fields.isEmpty && !WidgetCredentialStore.permitsDelivery(owner: batch.owner, matching: credential) {
            return .failure(.noCredential)
        }
        let rideNeeded = fields.contains { group($0) == .ride }
        let tiresNeeded = fields.contains { group($0) == .tires }
        async let rideTask: JSONReply? = rideNeeded ? getJSON(session: session, path: "/v1.0/app/cfmotoserverapp/homeRideInfo",
            query: [("vinNo", credential.vin)], credential: credential, deadline: deadline) : nil
        async let tireTask: JSONReply? = tiresNeeded ? getJSON(session: session, path: "/v1.0/app/cfmotoserverapp/app/vehicle/tire/monitoring",
            query: [("sensorType", sensorType), ("vinNo", credential.vin)],
            credential: credential, deadline: deadline) : nil
        async let accountTask: AccountStats? = coreOnly ? nil : fetchAccountStats(
            session: session, credential: credential, owner: batch.owner, fields: fields, deadline: deadline)
        let (rideResult, tireResult, account) = await (rideTask, tireTask, accountTask)
        let statsAt = nowMs()
        let ride = rideResult.flatMap { value($0) }.flatMap { $0["data"] as? [String: Any] }
        let tires = tireResult.flatMap { value($0) }.flatMap { $0["data"] as? [String: Any] }

        // ---- 骑行（homeRideInfo）----
        if let ride, matchesVehicle(ride, credential.vin) {
            // 并发取数跨午夜时无法确认当日里程归属，不能用整批完成时间给昨日值续期。
            if SystemSnapshotFreshness.rideCalendar.isDate(Date(timeIntervalSince1970: Double(out.seed?.statsUpdatedAt ?? homeAt) / 1000),
                inSameDayAs: Date(timeIntervalSince1970: Double(statsAt) / 1000)) {
                out.todayMileKm = measurement(ride["rideMileageDay"], range: 0...10_000)
            }
            out.lastMileKm = measurement(ride["lastRideMileage"], range: 0...10_000)
            out.lastRideMinutes = measurement(ride["lastRidingTimeUnitMinute"], range: 0...10_000)
        }
        // ---- 胎压（tire/monitoring）----
        if let tires, matchesVehicle(tires, credential.vin), let rows = tires["realTimeData"] as? [[String: Any]] {
            for row in rows where matchesVehicle(row, credential.vin) {
                // sensorPosition 1=前轮 2=后轮；其它值忽略（不猜）。
                guard let position = number(row["sensorPosition"]), position == 1 || position == 2 else { continue }
                let pressure = number(row["tirePressure"]).flatMap { $0 > 0 && $0 <= 20 ? $0 : nil }
                let temp = number(row["tireTemp"]).flatMap { $0 >= -60 && $0 <= 200 ? $0 : nil }
                if position == 1 {
                    out.tireFrontBar = pressure
                    out.tireFrontTemp = temp
                } else if position == 2 {
                    out.tireRearBar = pressure
                    out.tireRearTemp = temp
                }
            }
        }
        out.integral = account?.integral
        out.unread = account?.unread
        for groupID in Set(fields.map(group)) where groupID != .core {
            let error: WidgetFetchError?
            switch groupID {
            case .ride: error = failure(rideResult)
            case .tires: error = failure(tireResult)
            case .integral: error = account?.integralError
            case .unread: error = account?.unreadError
            case .core: continue
            }
            out.attempts[groupID] = statisticAttempt(groupID, fields: fields, vehicle: out, error: error)
        }
        if let error = account?.probeError, error.stopsRequests {
            // 两个账号指标共用用户探测入口，切换槽位也要尊重该入口的冷却。
            let cooldown = WidgetFetchAttempt(error: error, hasValue: false)
            out.attempts[.integral] = cooldown
            out.attempts[.unread] = cooldown
        }
        // 单统计时钟只能取最早贡献时间；补项不能使旧统计续鲜。
        let prior = out.seed?.statsUpdatedAt
        out.statsUpdatedAt = hasAnyStatistic(out) ? min(prior ?? statsAt, statsAt) : prior
        return .success(out)
    }

    private static func fetchCore(_ session: URLSession, credential: WidgetCredential,
                                  coreOnly: Bool) async -> Result<WidgetFetchedVehicle, WidgetFetchError> {
        async let batteryTask = getJSON(session: session, path: "/v1.0/app/cfmotoserverapp/batteryInfo/\(credential.vin)",
                                        query: [], credential: credential)
        let homeResult = await getJSON(session: session, path: "/v1.0/app/cfmotoserverapp/vehicleHomePageV2/\(credential.vin)",
                                       query: [], credential: credential)
        let home: [String: Any]
        switch homeResult {
        case .failure(let error): return .failure(error)
        case .success(let object):
            guard let data = object["data"] as? [String: Any], matchesVehicle(data, credential.vin) else { return .failure(.decode) }
            home = data
        }
        let homeAt = nowMs()

        let batteryResult = await batteryTask
        if case .failure(let error) = batteryResult, error.stopsRequests { return .failure(error) }
        let battery = value(batteryResult).flatMap { $0["data"] as? [String: Any] }
        guard !Task.isCancelled else { return .failure(.network) }

        var out = WidgetFetchedVehicle(sampledAt: homeAt, coreOnly: coreOnly)
        out.sensorType = tireSensorType(home)
        // ---- 车况（vehicleHomePageV2）----
        out.socPercent = percent(number(home["bmssoc"]))
        // 只接受服务端明确的充电枚举；未知值保持 nil，不能把“未识别”显示成未充电。
        let chargeKeys = ["charging", "chargeState", "chargeStatus", "chargingStatus", "chargeCode",
                          "chargeStateStr", "chargeText", "chargeStatusText", "chargeStateDesc"]
        out.chargeStateCode = chargeKeys.lazy.compactMap { chargeCode(home[$0]) }.first
        out.charging = out.chargeStateCode.map { $0 == 1 }
        // vehicleType 才是 Android 小组件显示的车名（不是 vehicleName）。
        // 长度/字符必须在源头就按 `SystemVehicleSnapshot.validated()` 的判据裁掉：
        // 车名超 40 字符或含控制字符会让**整份快照**校验失败，用户看到的是
        // 「小组件突然空白」，而真正的原因只是车名太长。
        out.name = safeName(text(home["vehicleType"]))
        out.lockState = state(home["headLockState"])
        // 坐垫三态：字段缺失是「未知」而不是「未锁」，与 model.js 的 seatLock 一致。
        out.seatState = home["seatLockState"] == nil ? nil : state(home["seatLockState"])
        out.online = state(home["onlineStatus"])
        out.totalMileKm = measurement(home["totalRideMile"], range: 0...2_000_000)
        out.rangeKm = measurement(home["hmiRidableMile"], range: 0...2_000)
        // 充电进度需要厂商确认的会话时间语义；iOS 只做零散采样，未知时保持 nil。
        // ---- 电池（batteryInfo）----
        if let battery, matchesVehicle(battery, credential.vin) {
            let pack = (battery["batteryInfoList"] as? [[String: Any]])?.first
            func value(_ key: String) -> Any? { battery[key] ?? pack?[key] }
            // 只接受接口直接回报的瞬时值；iOS 零散采样不能用 P/V 或 V×I 补造另一项。
            out.voltage = measurement(value("voltage"), range: 0...200)
                ?? measurement(value("bmsVoltage"), range: 0...200)
            out.current = measurement(value("current"), range: -500...500)
            out.power = measurement(value("power"), range: -30_000...30_000)
            // 电池接口的 bmssoc / chargeState 比车况更新，有就覆盖（网页侧同样优先）。
            if let soc = percent(number(value("bmssoc"))) ?? percent(number(value("soc"))) { out.socPercent = soc }
            if let code = chargeKeys.lazy.compactMap({ chargeCode(value($0)) }).first {
                out.chargeStateCode = code
                out.charging = code == 1
            }
        }
        return .success(out)
    }

    private static func matchesVehicle(_ data: [String: Any], _ vin: String) -> Bool {
        guard let id = text(data["vinNo"]) ?? text(data["vin"]), !id.isEmpty else { return true }
        return id == vin
    }

    static func statisticAttempt(_ id: WidgetFetchGroup, fields: Set<WidgetStatField>,
                                 vehicle: WidgetFetchedVehicle, error: WidgetFetchError?,
                                 at date: Date = Date()) -> WidgetFetchAttempt {
        let complete = fields.allSatisfy { group($0) != id || vehicle.hasField($0) }
        // 单独请求 tirePair 时也可能只有一轮上报；补项请求还可能只要求缺的另一轮。
        if error == nil, !complete, WidgetStatField.allCases.contains(where: {
            group($0) == id && (vehicle.hasField($0) || vehicle.seed?.hasField($0) == true)
        }) { return WidgetFetchAttempt(partialAt: date) }
        return WidgetFetchAttempt(error: error, hasValue: complete, at: date)
    }

    static func group(_ field: WidgetStatField) -> WidgetFetchGroup {
        switch field {
        case .today, .last, .duration: return .ride
        case .tireFront, .tireRear, .tirePair, .tireTempFront, .tireTempRear: return .tires
        case .integral: return .integral
        case .unread: return .unread
        default: return .core
        }
    }

    static func allowsAccount(_ settings: SystemWidgetSettings?, owner: SystemSnapshotOwner) -> Bool {
        guard let settings, let hash = owner.accountHash else { return false }
        return settings.accountHash == hash && settings.design.accountStatsAllowed
            && settings.design.projectedOwner == owner.ownerIdentifierString
    }

    // 共享缓存取所有尺寸实际消费的并集，与 WidgetKit 展示共用同一份投影。
    static func requestedFields(_ settings: SystemWidgetSettings?, owner: SystemSnapshotOwner,
                                charging: Bool) -> Set<WidgetStatField> {
        var fields: Set<WidgetStatField> = [.soc, .range]
        guard let settings else { return fields }
        let design = settings.design
        let hidden = settings.statsHidden
        fields.formUnion(design.statFields(for: "small", statsHidden: hidden, charging: charging))
        fields.formUnion(design.statFields(for: "medium", statsHidden: hidden, charging: charging,
                                           daily: settings.mediumStats, plugged: settings.mediumChargingStats))
        fields.formUnion(design.statFields(for: "large", statsHidden: hidden, charging: charging,
                                           daily: settings.stats, plugged: settings.chargingStats))
        fields.subtract([.fullAt, .charged])
        if !allowsAccount(settings, owner: owner) { fields.subtract([.integral, .unread]) }
        return fields
    }

    static func missingFields(_ settings: SystemWidgetSettings?, owner: SystemSnapshotOwner,
                              vehicle: SystemVehicleSnapshot, at date: Date,
                              attempts: [WidgetFetchGroup: WidgetFetchAttempt],
                              maxAgeSeconds window: TimeInterval = WidgetDataSource.fetchCacheSeconds) -> Set<WidgetStatField> {
        let charging = vehicle.visibleCharging(at: date, maxAgeSeconds: window)
        let stats = SystemSnapshotFreshness.isFresh(vehicle.statsUpdatedAt, at: date, maxAgeSeconds: window)
        return requestedFields(settings, owner: owner, charging: charging == true).filter { field in
            guard attempts[group(field)]?.blocks(at: date, force: false) != true else { return false }
            switch field {
            case .soc: return vehicle.visibleSOCPercent(at: date, maxAgeSeconds: window) == nil
            case .chargeState: return charging == nil
            case .today: return vehicle.visibleTodayMile(at: date, maxAgeSeconds: window) == nil
            default: return !stats || !vehicle.hasField(field)
            }
        }
    }

    private struct AccountStats: Sendable {
        var integral: Double?
        var unread: Int?
        var integralError: WidgetFetchError?
        var unreadError: WidgetFetchError?
        var probeError: WidgetFetchError?
    }

    private static func fetchAccountStats(session: URLSession, credential: WidgetCredential,
                                          owner: SystemSnapshotOwner, fields: Set<WidgetStatField>,
                                          deadline: TimeInterval) async -> AccountStats? {
        guard fields.contains(.integral) || fields.contains(.unread) else { return nil }
        func permitted() -> Bool {
            !Task.isCancelled && ProcessInfo.processInfo.systemUptime < deadline
                && allowsAccount(try? SystemSnapshotStore.widgetSettings(expectedOwner: owner), owner: owner)
                && WidgetCredentialStore.permitsDelivery(owner: owner, matching: credential)
        }
        let probes = ["/v1.0/mine/cfmotoservermine/mine/myLikeInfo",
                      "/v1.0/mine/cfmotoservermine/mine/myfavoriteInfo",
                      "/v1.0/mine/cfmotoservermine/mine/myActivityInfo"]
        var uid: String?
        var probeError: WidgetFetchError?
        for path in probes {
            guard permitted() else { break }
            let reply = await getJSON(session: session, path: path, query: [], credential: credential, deadline: deadline)
            probeError = failure(reply)
            if probeError?.stopsRequests == true { break }
            guard let data = value(reply)?["data"] as? [String: Any] else { continue }
            uid = accountID(in: data)
            if uid != nil { break }
        }
        guard let uid, permitted() else {
            let error = probeError ?? .network
            return AccountStats(integralError: error, unreadError: error, probeError: probeError)
        }

        async let integralTask: JSONReply? = fields.contains(.integral) ? getJSON(session: session,
                                         path: "/v1.0/mine/cfmotoservermine/integral/totalIntegral",
                                         query: [("userId", uid)], credential: credential, deadline: deadline) : nil
        async let messageTask: JSONReply? = fields.contains(.unread) ? getJSON(session: session,
                                        path: "/v1.0/mine/cfmotoservermine/app/Message/list_v2",
                                        query: [("messageKind", "3"), ("page", "1"), ("pageSize", "1"),
                                                ("userId", uid)], credential: credential, deadline: deadline) : nil
        let (integralResult, messageResult) = await (integralTask, messageTask)
        let integral = integralResult.flatMap { value($0) }.flatMap { $0["data"] as? [String: Any] }
        let messages = messageResult.flatMap { value($0) }.flatMap { $0["data"] as? [String: Any] }
        // 未读取的是**总数** `noRead`，不是列表项里的 `unread`（那个是「1=已读」的反义字段）。
        let unread = messages.flatMap { number($0["noRead"]) }.flatMap { value -> Int? in
            guard (0.0...100_000.0).contains(value), value.rounded(.towardZero) == value else { return nil }
            return Int(value)
        }
        let total = integral.flatMap { measurement($0["integralTotal"], range: 0...100_000_000) }
        return AccountStats(integral: total, unread: unread, integralError: failure(integralResult),
                            unreadError: failure(messageResult))
    }

    private static func failure(_ reply: JSONReply?) -> WidgetFetchError? {
        if case .failure(let error)? = reply { return error }
        return nil
    }

    /// 从 myLikeInfo 系响应里取内部 uid（网页用 `ps0004_01_004_VO.id`）。
    private static func accountID(in data: [String: Any]) -> String? {
        func id(_ value: Any?) -> String? {
            if let object = value as? [String: Any] {
                if let text = text(object["id"]), !text.isEmpty { return text }
            }
            if let text = value as? String, !text.isEmpty { return text }
            return nil
        }
        if let vo = data["ps0004_01_004_VO"] as? [String: Any], let found = id(vo) { return found }
        // 备用：直接在 data 上找 id / userId。
        return id(data["id"]) ?? id(data["userId"])
    }

    private static func hasAnyStatistic(_ value: WidgetFetchedVehicle) -> Bool {
        value.voltage != nil || value.current != nil || value.power != nil
            || value.lockState != nil || value.seatState != nil || value.online != nil
            || value.todayMileKm != nil || value.lastMileKm != nil || value.lastRideMinutes != nil
            || value.totalMileKm != nil || value.rangeKm != nil
            || value.integral != nil || value.unread != nil
            || value.tireFrontBar != nil || value.tireRearBar != nil
            || value.tireFrontTemp != nil || value.tireRearTemp != nil
    }

    /// 胎压传感器类型：优先看车况接口自报，拿不到按外置（与网页 endpoints 的默认一致）。
    private static func tireSensorType(_ home: [String: Any]) -> String {
        guard let builtIn = home["builtInTirePressure"] as? Bool else { return "EXTERNAL" }
        return builtIn ? "INTERNAL" : "EXTERNAL"
    }

    private static func makeSession() -> URLSession {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = coreTimeout
        config.timeoutIntervalForResource = coreTimeout
        config.waitsForConnectivity = false
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.httpShouldSetCookies = false
        config.httpCookieAcceptPolicy = .never
        return URLSession(configuration: config)
    }

    /// 一次带签名的 GET。返回 `[String: Any]` 顶层对象（不解析 data，交给调用方）。
    private static func getJSON(session: URLSession, path: String, query: [(String, String)],
                                credential: WidgetCredential, deadline: TimeInterval? = nil) async -> JSONReply {
        guard !Task.isCancelled else { return .failure(.network) }
        let timestamp = nowMs()
        let param = WidgetSigning.param(appID: credential.appID,
                                        nonce: WidgetSigning.nonce(), timestamp: timestamp)
        let sign = WidgetSigning.querySignature(query: query, param: param, secret: credential.appSecret)
        var components = URLComponents(string: WidgetSigning.apiBase + path)
        if !query.isEmpty {
            components?.queryItems = query.map { URLQueryItem(name: $0.0, value: $0.1) }
        }
        guard let url = components?.url else { return .failure(.decode) }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("zh-CN", forHTTPHeaderField: "Accept-Language")
        request.setValue("2", forHTTPHeaderField: "interfaceversion")
        request.setValue("Bearer \(credential.token)", forHTTPHeaderField: "Authorization")
        request.setValue(param, forHTTPHeaderField: "cfmoto-x-param")
        request.setValue(sign, forHTTPHeaderField: "cfmoto-x-sign")
        request.setValue("0", forHTTPHeaderField: "cfmoto-x-sign-type")
        let reply: Result<Data, WidgetFetchError> = await withTaskGroup(of: Result<Data, WidgetFetchError>.self) { group in
            group.addTask { [request] in
                guard !Task.isCancelled, deadline.map({ ProcessInfo.processInfo.systemUptime < $0 }) ?? true else {
                    return .failure(.network)
                }
                do {
                    let (data, response) = try await session.data(for: request)
                    guard let http = response as? HTTPURLResponse else { return .failure(.decode) }
                    switch http.statusCode {
                    case 200...299: return .success(data)
                    case 401: return .failure(.unauthorized)
                    case 429:
                        let header = http.value(forHTTPHeaderField: "Retry-After") ?? ""
                        if let seconds = TimeInterval(header), seconds.isFinite, seconds > 0 {
                            return .failure(.throttled(seconds))
                        }
                        let parser = DateFormatter()
                        parser.locale = Locale(identifier: "en_US_POSIX")
                        parser.timeZone = TimeZone(secondsFromGMT: 0)
                        parser.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
                        return .failure(.throttled(max(1, parser.date(from: header)?.timeIntervalSinceNow ?? 300)))
                    default: return .failure(.server(http.statusCode))
                    }
                } catch { return .failure(.network) }
            }
            if let deadline {
                group.addTask {
                    let remaining = max(0, deadline - ProcessInfo.processInfo.systemUptime)
                    try? await Task.sleep(nanoseconds: UInt64(remaining * 1_000_000_000))
                    return .failure(.network)
                }
            }
            defer { group.cancelAll() }
            return await group.next() ?? .failure(.network)
        }
        return reply.flatMap { data in
            guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
                return .failure(.decode)
            }
            return .success(object)
        }
    }

    private static func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    private static func value<T>(_ result: Result<T, WidgetFetchError>) -> T? {
        if case .success(let value) = result { return value }
        return nil
    }

    /// 数值：排除 JSON 的 true/false（NSNumber 会把它们当 1/0）。
    private static func number(_ value: Any?) -> Double? {
        let parsed: Double
        if let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() {
            parsed = number.doubleValue
        } else if let text = value as? String,
                  !text.isEmpty, text == text.trimmingCharacters(in: .whitespacesAndNewlines),
                  let number = Double(text) {
            parsed = number
        } else {
            return nil
        }
        return parsed.isFinite ? parsed : nil
    }

    private static func text(_ value: Any?) -> String? {
        if let value = value as? String { return value }
        if let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() {
            return number.stringValue
        }
        return nil
    }

    /// 三态状态位：只认 "1" / "0"（也接受 true/false），其余（含 "ONLINE"）走 online 专用解析。
    private static func state(_ value: Any?) -> Int? {
        if let text = value as? String {
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if ["1", "true", "online", "on"].contains(trimmed) { return 1 }
            if ["0", "false", "offline", "off"].contains(trimmed) { return 0 }
            return nil
        }
        if let number = number(value) { return number == 1 ? 1 : (number == 0 ? 0 : nil) }
        return nil
    }

    private static func percent(_ value: Double?) -> Double? {
        guard let value = value, value >= 0, value <= 100 else { return nil }
        return value
    }

    /// 车名清洗：与 `SystemVehicleSnapshot.validated()` 的 safeName 判据完全一致
    /// （非空、≤40 字符、≤160 字节、无控制字符；另外拒掉 URL / @ / 车架号形态）。
    /// 不合格就当作没有车名——展示层会退回「几何面板」标题，比整份快照失败好。
    private static func safeName(_ value: String?) -> String? {
        guard let text = value else { return nil }
        let clean = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, clean.count <= 40, clean.utf8.count <= 160,
              !clean.unicodeScalars.contains(where: { CharacterSet.controlCharacters.contains($0) }),
              !clean.contains("@"), !clean.contains("://") else { return nil }
        return clean
    }

    /// 直接测量白名单：越界、非有限或缺失都保持未知。
    private static func measurement(_ value: Any?, range: ClosedRange<Double>) -> Double? {
        guard let value = number(value), range.contains(value) else { return nil }
        return value
    }

    /// 充电态严格三态解析：只有明确的 1/true 或 0/false 才能覆盖已有值。
    private static func chargeCode(_ value: Any?) -> Int? {
        if let bool = value as? Bool { return bool ? 1 : 0 }
        if let text = value as? String {
            switch text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
            case "1", "true", "charging", "充电", "充电中", "正在充电": return 1
            case "2", "full", "charged", "fully charged", "充满", "已充满", "充电完成": return 2
            case "0", "false", "未充电", "未在充电", "not charging": return 0
            default: return nil
            }
        }
        if let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() {
            return [0.0, 1.0, 2.0].contains(number.doubleValue) ? number.intValue : nil
        }
        return nil
    }

    private static func chargeState(_ value: Any?) -> Bool? {
        if let bool = value as? Bool { return bool }
        if let text = value as? String {
            switch text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
            case "1", "true": return true
            case "0", "false": return false
            default: return nil
            }
        }
        if let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() {
            switch number.stringValue {
            case "1": return true
            case "0": return false
            default: return nil
            }
        }
        return nil
    }
}
