import Foundation

// AppIntent 的实体 id 只有匿名 owner；不得把完整 VIN、token、账号名放入配置 archive。
public struct SystemWidgetVehicle: Equatable, Sendable {
    public let owner: SystemSnapshotOwner
    public let name: String?
    public let suffix: String?
    public var id: String { owner.accountVINHash + "." + owner.scopeID }
    public init(owner: SystemSnapshotOwner, name: String?, suffix: String?) {
        self.owner = owner; self.name = name; self.suffix = suffix
    }
}

/// Shared WidgetKit scheduling policy.
///
/// `enabled` controls timeline scheduling only. It never grants independent network access:
/// WidgetDataSource still requires an owner-bound WidgetCredential and its approval gate.
public struct SystemWidgetRefreshConfiguration: Codable, Equatable, Sendable {
    public var enabled: Bool
    public var intervalSeconds: Int

    public static let defaultIntervalSeconds = 5 * 60
    public static let defaultConfiguration = SystemWidgetRefreshConfiguration()

    public init(enabled: Bool = true, intervalSeconds: Int = SystemWidgetRefreshConfiguration.defaultIntervalSeconds) {
        self.enabled = enabled
        self.intervalSeconds = intervalSeconds
    }

    public var isValid: Bool {
        intervalSeconds >= 60 && intervalSeconds <= 60 * 60 && intervalSeconds % 5 == 0
    }

    public func validated() throws -> SystemWidgetRefreshConfiguration {
        guard isValid else { throw SystemSnapshotError("invalid_widget_refresh_configuration") }
        return self
    }
}

/// A local odometer comparison, never an estimate of route feasibility. Zero disables the target.
public struct SystemWidgetDesign: Codable, Hashable, Sendable {
    public var smallStyle: String = "garage"
    public var mediumStyle: String = "garage"
    public var largeStyle: String = "digital"
    public var tripKm: Int = 0
    public var reserveKm: Int = 10
    public var showArt: Bool = true
    public var lockPrivacy: Bool = false
    public var autoCompact: Bool = true
    public var showReceipt: Bool = true
    public var liveGauge: Bool = false
    public var accent: String = "auto"

    public init() {}

    public var targetKm: Int? { tripKm == 0 ? nil : tripKm + reserveKm }

    public func difference(rangeKm: Double?) -> Int? {
        guard let targetKm, let rangeKm else { return nil }
        return Int(rangeKm.rounded(.down)) - targetKm
    }

    var isValid: Bool {
        let layouts = ["garage", "line", "digital", "controls"]
        return [smallStyle, mediumStyle, largeStyle].allSatisfy(layouts.contains)
            && (0...200).contains(tripKm) && (0...100).contains(reserveKm)
            && ["auto", "mint", "blue", "amber"].contains(accent)
    }
}

public struct SystemWidgetSettings: Codable, Equatable, Sendable {
    public let accountHash: String
    public var vehicleID: String?
    public var showName: Bool
    public var showTime: Bool
    /// 深浅色：-1 跟随系统、0 浅色、1 深色（与 Android widget_dark 同语义）。
    public var darkMode: Int
    /// 4×4 大号六格统计顺序（空表示沿用该档默认顺序）。
    public var stats: [WidgetStatField]
    /// 4×2 中号两格统计顺序；与大号各自保存，改一个尺寸不会重排另一个。
    public var mediumStats: [WidgetStatField]
    public var statsHidden: Bool
    /// 4×4 充电态独立六格；空表示沿用日常配置（与 Android 4×4 充电配置同语义）。
    public var chargingStats: [WidgetStatField]
    /// 4×2 充电态独立两格；空表示沿用日常中号配置。
    public var mediumChargingStats: [WidgetStatField]
    /// 自定义模式的左右指标；场景模式保留用户的选择。
    public var compactLeading: WidgetStatField
    public var compactTrailing: WidgetStatField
    public var design: SystemWidgetDesign

    private enum CodingKeys: String, CodingKey { case accountHash, vehicleID, showName, showTime, darkMode, stats, mediumStats, statsHidden, chargingStats, mediumChargingStats, compactLeading, compactTrailing, design }

    public init(accountHash: String, vehicleID: String? = nil, showName: Bool = true, showTime: Bool = true,
                darkMode: Int = -1, stats: [WidgetStatField] = [], mediumStats: [WidgetStatField] = [],
                statsHidden: Bool = false,
                chargingStats: [WidgetStatField] = [], mediumChargingStats: [WidgetStatField] = [],
                compactLeading: WidgetStatField = .soc, compactTrailing: WidgetStatField = .range,
                design: SystemWidgetDesign = SystemWidgetDesign()) {
        self.design = design
        self.accountHash = accountHash; self.vehicleID = vehicleID
        self.showName = showName; self.showTime = showTime
        self.darkMode = darkMode; self.stats = stats; self.mediumStats = mediumStats
        self.statsHidden = statsHidden
        self.chargingStats = chargingStats; self.mediumChargingStats = mediumChargingStats
        self.compactLeading = compactLeading; self.compactTrailing = compactTrailing
    }

    /// 老 Widget 设置没有 darkMode/stats：按系统主题和空统计槽兼容读取，不能整份丢弃。
    public init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        accountHash = try box.decode(String.self, forKey: .accountHash)
        vehicleID = try box.decodeIfPresent(String.self, forKey: .vehicleID)
        showName = (try? box.decodeIfPresent(Bool.self, forKey: .showName)) ?? true
        showTime = (try? box.decodeIfPresent(Bool.self, forKey: .showTime)) ?? true
        darkMode = (try? box.decodeIfPresent(Int.self, forKey: .darkMode)) ?? -1
        let legacyLarge = (try? box.decodeIfPresent([WidgetStatField].self, forKey: .stats)) ?? []
        stats = legacyLarge
        // 旧配置只有一份共用列表，中号按当年的展示口径取前两格，不整份丢弃。
        mediumStats = (try? box.decodeIfPresent([WidgetStatField].self, forKey: .mediumStats))
            ?? Array(legacyLarge.prefix(2))
        statsHidden = (try? box.decodeIfPresent(Bool.self, forKey: .statsHidden)) ?? false
        let legacyCharging = (try? box.decodeIfPresent([WidgetStatField].self, forKey: .chargingStats)) ?? []
        chargingStats = legacyCharging
        mediumChargingStats = (try? box.decodeIfPresent([WidgetStatField].self, forKey: .mediumChargingStats))
            ?? Array(legacyCharging.prefix(2))
        compactLeading = (try? box.decodeIfPresent(WidgetStatField.self, forKey: .compactLeading)) ?? .soc
        compactTrailing = (try? box.decodeIfPresent(WidgetStatField.self, forKey: .compactTrailing)) ?? .range
        if let saved = try box.decodeIfPresent(SystemWidgetDesign.self, forKey: .design) {
            design = saved
        } else {
            design = SystemWidgetDesign()
            design.autoCompact = compactLeading == .soc && compactTrailing == .range
        }
    }
    public func validated() throws -> SystemWidgetSettings {
        guard accountHash.count == 64, accountHash.unicodeScalars.allSatisfy({
            (48...57).contains($0.value) || (97...102).contains($0.value)
        }), vehicleID.map({ SystemSnapshotStore.ownerIdentifier($0) != nil }) ?? true,
              [-1, 0, 1].contains(darkMode), design.isValid,
              stats.count <= 6,
              stats.allSatisfy({ WidgetStatField.selectable.contains($0) }),
              Set(stats).count == stats.count,
              mediumStats.count <= 2,
              mediumStats.allSatisfy({ WidgetStatField.selectable.contains($0) }),
              Set(mediumStats).count == mediumStats.count,
              WidgetStatField.selectable.contains(compactLeading),
              WidgetStatField.selectable.contains(compactTrailing),
              chargingStats.count <= 6,
              chargingStats.allSatisfy({ WidgetStatField.selectable.contains($0) }),
              Set(chargingStats).count == chargingStats.count,
              mediumChargingStats.count <= 2,
              mediumChargingStats.allSatisfy({ WidgetStatField.selectable.contains($0) }),
              Set(mediumChargingStats).count == mediumChargingStats.count else {
            throw SystemSnapshotError("invalid_widget_settings")
        }
        return self
    }
}
