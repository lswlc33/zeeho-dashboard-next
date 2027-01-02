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

extension SystemVehicleSnapshot {
    /// Compare the values that can reach the desktop, not packet clocks. A later batch may
    /// fill a missing slot (or clear it) without changing the battery or the range.
    public func hasSameWidgetContent(as previous: SystemVehicleSnapshot, at date: Date) -> Bool {
        let window = WidgetDataSource.cacheMaxAgeSeconds
        guard name == previous.name, dualDisplay == previous.dualDisplay,
              visibleSOCPercent(at: date, maxAgeSeconds: window) == previous.visibleSOCPercent(at: date, maxAgeSeconds: window),
              visibleCharging(at: date, maxAgeSeconds: window) == previous.visibleCharging(at: date, maxAgeSeconds: window),
              visibleChargeProgress(at: date, maxAgeSeconds: window) == previous.visibleChargeProgress(at: date, maxAgeSeconds: window)
        else { return false }
        let fresh = SystemSnapshotFreshness.isFresh(statsUpdatedAt, at: date, maxAgeSeconds: window)
        guard fresh == SystemSnapshotFreshness.isFresh(previous.statsUpdatedAt, at: date, maxAgeSeconds: window) else { return false }
        if !fresh { return true }
        return lockState == previous.lockState && seatState == previous.seatState && online == previous.online
            && rangeKm == previous.rangeKm && totalMileKm == previous.totalMileKm
            && visibleTodayMile(at: date, maxAgeSeconds: window) == previous.visibleTodayMile(at: date, maxAgeSeconds: window)
            && lastMileKm == previous.lastMileKm && lastRideMinutes == previous.lastRideMinutes
            && voltage == previous.voltage && current == previous.current && power == previous.power
            && tireFrontBar == previous.tireFrontBar && tireRearBar == previous.tireRearBar
            && tireFrontTemp == previous.tireFrontTemp && tireRearTemp == previous.tireRearTemp
            && integral == previous.integral && unread == previous.unread
    }
}

public struct SystemWidgetLayout: Decodable, Sendable {
    public fileprivate(set) var slots: Int
    public let columns: Int
    public fileprivate(set) var art: Bool
    public fileprivate(set) var controls: Bool
    public let header: Bool
}

/// A local odometer comparison, never an estimate of route feasibility. Zero disables the target.
public struct SystemWidgetDesign: Codable, Hashable, Sendable {
    public var smallStyle: String = "garage"
    public var mediumStyle: String = "garage"
    public var largeStyle: String = "digital"
    public var tripKm: Int = 0
    public var reserveKm: Int = 10
    public var showArt: Bool = true
    // Missing keys use the legacy style for that size only; explicit false always wins.
    public var mediumArt: Bool?
    public var largeArt: Bool?
    public var smallControls: Bool?
    public var mediumControls: Bool?
    public var largeControls: Bool?
    public var lockPrivacy: Bool = true
    public var autoCompact: Bool = true
    public var showReceipt: Bool = true
    public var liveGauge: Bool = false
    public var accent: String = "auto"

    public var smallStat = "total"
    public var smallChargingStat = ""
    public var smallAction = ""
    // Projection metadata belongs to the host, never to the interactive editor.
    public var schemaVersion = 1
    public var editRevision: Int64 = 0
    public var operationID = ""
    public var projectedOwner = ""
    public var accountStatsAllowed = false
    public var controlActions: [String] = []

    public init() {}

    // GENERATED WIDGET LAYOUTS
    public static let layoutCatalogJSON = #"{"small":{"slots":1,"columns":1,"art":false,"controls":true,"header":true},"medium":{"slots":2,"columns":2,"art":true,"controls":true,"header":true},"large":{"slots":6,"columns":3,"art":true,"controls":true,"header":true}}"#
    private static let layoutCatalog = (try? JSONDecoder().decode(
        [String: SystemWidgetLayout].self, from: Data(layoutCatalogJSON.utf8))) ?? [:]

    public func layout(for family: String, statsHidden: Bool = false) -> SystemWidgetLayout {
        guard var layout = Self.layoutCatalog[family] else {
            // Keep the core reading and refresh affordance if a layout is unavailable.
            return SystemWidgetLayout(slots: 0, columns: 1, art: false, controls: false, header: true)
        }
        if statsHidden { layout.slots = 0 }
        switch family {
        case "small":
            layout.controls = layout.controls && (smallControls ?? (smallStyle == "controls"))
        case "medium":
            layout.art = layout.art && (mediumArt ?? (showArt && mediumStyle == "garage"))
            layout.controls = layout.controls && (mediumControls ?? (mediumStyle == "garage" || mediumStyle == "controls"))
        case "large":
            layout.art = layout.art && (largeArt ?? (showArt && (largeStyle == "garage" || largeStyle == "line")))
            layout.controls = layout.controls && (largeControls ?? (largeStyle == "garage" || largeStyle == "controls"))
        default: break
        }
        return layout
    }

    /// WidgetKit and supplemental requests must consume the same ordered projection.
    public func statFields(for family: String, statsHidden: Bool, charging: Bool,
                           daily: [WidgetStatField] = [], plugged: [WidgetStatField] = []) -> [WidgetStatField] {
        let slots = layout(for: family, statsHidden: statsHidden).slots
        guard slots > 0 else { return [] }
        if family == "small" {
            let field = charging && !smallChargingStat.isEmpty ? smallChargingStat : smallStat
            return [WidgetStatField(rawValue: field) ?? .total]
        }
        let selected = charging && !plugged.isEmpty ? plugged : daily
        let defaults = family == "medium" ? WidgetStatField.defaultMedium : WidgetStatField.defaultLarge
        var result: [WidgetStatField] = []
        for field in selected + defaults where !result.contains(field) {
            result.append(field)
            if result.count == slots { break }
        }
        return result
    }

    private enum CodingKeys: String, CodingKey {
        case smallStyle, mediumStyle, largeStyle, tripKm, reserveKm, showArt, lockPrivacy
        case mediumArt, largeArt, smallControls, mediumControls, largeControls
        case autoCompact, showReceipt, liveGauge, accent, smallStat, smallChargingStat, smallAction
        case schemaVersion, editRevision, operationID, projectedOwner, accountStatsAllowed, controlActions
    }

    public init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        smallStyle = (try? box.decode(String.self, forKey: .smallStyle)) ?? smallStyle
        mediumStyle = (try? box.decode(String.self, forKey: .mediumStyle)) ?? mediumStyle
        largeStyle = (try? box.decode(String.self, forKey: .largeStyle)) ?? largeStyle
        tripKm = (try? box.decode(Int.self, forKey: .tripKm)) ?? tripKm
        reserveKm = (try? box.decode(Int.self, forKey: .reserveKm)) ?? reserveKm
        showArt = (try? box.decode(Bool.self, forKey: .showArt)) ?? showArt
        mediumArt = try box.decodeIfPresent(Bool.self, forKey: .mediumArt)
        largeArt = try box.decodeIfPresent(Bool.self, forKey: .largeArt)
        smallControls = try box.decodeIfPresent(Bool.self, forKey: .smallControls)
        mediumControls = try box.decodeIfPresent(Bool.self, forKey: .mediumControls)
        largeControls = try box.decodeIfPresent(Bool.self, forKey: .largeControls)
        lockPrivacy = (try? box.decode(Bool.self, forKey: .lockPrivacy)) ?? lockPrivacy
        autoCompact = (try? box.decode(Bool.self, forKey: .autoCompact)) ?? autoCompact
        showReceipt = (try? box.decode(Bool.self, forKey: .showReceipt)) ?? showReceipt
        liveGauge = (try? box.decode(Bool.self, forKey: .liveGauge)) ?? liveGauge
        accent = (try? box.decode(String.self, forKey: .accent)) ?? accent
        smallStat = (try? box.decode(String.self, forKey: .smallStat)) ?? smallStat
        smallChargingStat = (try? box.decode(String.self, forKey: .smallChargingStat)) ?? smallChargingStat
        smallAction = (try? box.decode(String.self, forKey: .smallAction)) ?? smallAction
        editRevision = (try? box.decode(Int64.self, forKey: .editRevision)) ?? editRevision
        operationID = (try? box.decode(String.self, forKey: .operationID)) ?? operationID
        projectedOwner = (try? box.decode(String.self, forKey: .projectedOwner)) ?? projectedOwner
        accountStatsAllowed = (try? box.decode(Bool.self, forKey: .accountStatsAllowed)) ?? accountStatsAllowed
        controlActions = (try? box.decode([String].self, forKey: .controlActions)) ?? controlActions
        if box.contains(.schemaVersion) { schemaVersion = try box.decode(Int.self, forKey: .schemaVersion) }
        if !["garage", "digital", "line", "controls"].contains(smallStyle) { smallStyle = "garage" }
        if !["garage", "digital", "line", "controls"].contains(mediumStyle) { mediumStyle = "garage" }
        if !["garage", "digital", "line", "controls"].contains(largeStyle) { largeStyle = "digital" }
        if !["auto", "mint", "blue", "amber"].contains(accent) { accent = "auto" }
        if WidgetStatField(rawValue: smallStat) == nil { smallStat = "total" }
        if WidgetStatField(rawValue: smallChargingStat) == nil { smallChargingStat = "" }
        if !["horn", "seat", "loud"].contains(smallAction) { smallAction = "" }
    }
    public var targetKm: Int? { tripKm > 0 ? tripKm + reserveKm : nil }

    public func difference(rangeKm: Double?) -> Int? {
        guard let targetKm, let rangeKm else { return nil }
        return Int(rangeKm.rounded(.down)) - targetKm
    }

    var isValid: Bool {
        let layouts = ["garage", "line", "digital", "controls"]
        return [smallStyle, mediumStyle, largeStyle].allSatisfy(layouts.contains)
            && WidgetStatField(rawValue: smallStat) != nil
            && (smallChargingStat.isEmpty || WidgetStatField(rawValue: smallChargingStat) != nil)
            && ["", "horn", "seat", "loud"].contains(smallAction)
            && controlActions.count <= 3 && controlActions.allSatisfy(["horn", "seat", "loud"].contains)
            && editRevision >= 0 && operationID.utf8.count <= 64 && projectedOwner.utf8.count <= 161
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
    /// 4×4 充电态独立六格；iOS 空配置沿用日常，Android 则保留自己的充电默认值。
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
        // Old versions may contain a retired metric. Preserve every remaining valid selection in order.
        func slots(_ key: CodingKeys, fallback: [WidgetStatField] = []) -> [WidgetStatField] {
            guard let names = try? box.decode([String].self, forKey: key) else { return fallback }
            let fields = names.map(WidgetStatField.init(rawValue:))
            let defaults = key == .mediumStats || key == .mediumChargingStats
                ? WidgetStatField.defaultMedium : WidgetStatField.defaultLarge
            var remaining = defaults.filter { !fields.contains($0) }.makeIterator()
            return fields.compactMap { $0 ?? remaining.next() }
        }
        stats = slots(.stats)
        mediumStats = slots(.mediumStats, fallback: Array(stats.prefix(2)))
        statsHidden = (try? box.decode(Bool.self, forKey: .statsHidden)) ?? false
        chargingStats = slots(.chargingStats)
        mediumChargingStats = slots(.mediumChargingStats, fallback: Array(chargingStats.prefix(2)))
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
