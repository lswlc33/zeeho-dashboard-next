import Foundation

public enum ZeehoActivityKind: String, Codable, Hashable, Sendable {
    case vehicle, charging, ride, gauge
}

/// Only observations paired with their own charge-state sample may form a receipt.
public struct SystemChargeObservation: Codable, Hashable, Sendable {
    public let observedAt: Int64
    public let soc: Double
    public let rangeKm: Double?

    public init?(_ snapshot: SystemSnapshot, charging: Bool, at date: Date = Date()) {
        guard let vehicle = snapshot.vehicle, vehicle.visibleCharging(at: date) == charging,
              let time = vehicle.chargingUpdatedAt, let socAt = vehicle.socUpdatedAt,
              abs(socAt - time) <= 30_000, let value = vehicle.visibleSOCPercent(at: date),
              vehicle.online != 0, !snapshot.isStale(at: date) else { return nil }
        observedAt = time
        soc = value
        rangeKm = vehicle.statsUpdatedAt.flatMap { abs($0 - time) <= 30_000 ? vehicle.visibleRange(at: date) : nil }
    }
}

public struct SystemChargeReceipt: Codable, Hashable, Sendable {
    public let startedAt: Int64
    public let endedAt: Int64
    public let initialSOC: Double
    public let finalSOC: Double
    public let initialRangeKm: Double?
    public let finalRangeKm: Double?

    /// 后续同步或进程重启不能延长同一份回执的展示时间。
    public var expiresAt: Date { Date(timeIntervalSince1970: Double(endedAt) / 1000 + 120) }

    public init?(first: SystemChargeObservation?, previous: SystemSnapshot, stopped: SystemSnapshot,
                 at date: Date = Date()) {
        guard let first, let prior = previous.vehicle?.chargingUpdatedAt, first.observedAt <= prior,
              SystemActivityPolicy.continuesCharge(previous: previous, next: stopped),
              let end = SystemChargeObservation(stopped, charging: false, at: date),
              end.observedAt > prior, let socAt = stopped.vehicle?.socUpdatedAt, socAt > prior,
              end.soc >= first.soc else { return nil }
        startedAt = first.observedAt
        endedAt = end.observedAt
        initialSOC = first.soc
        finalSOC = end.soc
        initialRangeKm = first.rangeKm
        finalRangeKm = (stopped.vehicle?.statsUpdatedAt ?? 0) > prior ? end.rangeKm : nil
    }
}

#if os(iOS)
import ActivityKit

// 类型只由主 App/Widget 的 Apple target 编译；基础快照和存储不链接 KMP，也不要求 UIKit/SwiftUI。
@available(iOS 16.1, *)
public struct ZeehoActivityAttributes: ActivityAttributes, Sendable {
    public struct ContentState: Codable, Hashable, Sendable {
        public let snapshot: SystemSnapshot
        /// ActivityKit 的静态 kind 只记录创建场景；旧活动缺此字段时仍按创建场景展示。
        public let displayKind: ZeehoActivityKind?
        /// 首次连续确认充电的时间；时长截止于最后一次观测，不自动走表。
        /// optional 保证旧版本写入的活动内容 decode 时缺字段落 nil，向后兼容。
        public let chargeStartedAt: Double?
        /// 灵动岛紧凑态左右两个数值指标；nil 时视图回退电量/续航。
        /// 放在 ContentState 而不是 attributes，才能在活动运行中热更新。
        public let compactLeading: WidgetStatField?
        public let compactTrailing: WidgetStatField?
        /// 展开态与锁屏横幅的统计格（日常或充电两套之一，最多 6 项）。
        public let stats: [WidgetStatField]?
        public let design: SystemWidgetDesign?
        public let chargeBaseline: SystemChargeObservation?
        public let chargeReceipt: SystemChargeReceipt?
        public init(snapshot: SystemSnapshot, displayKind: ZeehoActivityKind? = nil, chargeStartedAt: Double? = nil,
                    compactLeading: WidgetStatField? = nil, compactTrailing: WidgetStatField? = nil,
                    stats: [WidgetStatField]? = nil, design: SystemWidgetDesign? = nil,
                    chargeBaseline: SystemChargeObservation? = nil, chargeReceipt: SystemChargeReceipt? = nil) {
            self.displayKind = displayKind
            self.design = design
            self.chargeBaseline = chargeBaseline
            self.chargeReceipt = chargeReceipt
            self.snapshot = snapshot
            self.chargeStartedAt = chargeStartedAt
            self.compactLeading = compactLeading
            self.compactTrailing = compactTrailing
            self.stats = stats
        }
    }
    public let owner: SystemSnapshotOwner
    public let kind: ZeehoActivityKind
    public init(owner: SystemSnapshotOwner, kind: ZeehoActivityKind) {
        self.owner = owner; self.kind = kind
    }
}
#endif
