import Foundation
import SwiftUI
import ZeehoSystemShared

// 刷新申请由 WidgetKit 调度。过期帧在首次交付时就排好，不依赖下次联网。
enum WidgetRefreshPolicy {
    /// Fallback only when the host has not yet persisted an owner-bound policy.
    static let timelineIntervalSeconds: TimeInterval = TimeInterval(SystemWidgetRefreshConfiguration.defaultIntervalSeconds)
    /// 展示窗口必须比刷新间隔略长：正好等于间隔时，刚刷到就会卡在「可能已过期」。
    static let displayMaxAgeSeconds = WidgetDataSource.cacheMaxAgeSeconds
    /// 宿主快照还算新鲜时直接渲染，省掉一次网络等待；
    /// 超过这个年龄就说明它已经不代表当前车况，应让扩展自取先试。
    /// 5 分钟只用于决定是否先等网络，不是桌面字段的过期时间。
    static let freshSnapshotSeconds = WidgetDataSource.fetchCacheSeconds
    /// 快照不新鲜时的自取宽限：到点仍没取到就回落到旧快照，不能变成空提示。
    static let staleSnapshotGraceSeconds: Double = 8
}

enum WidgetPalette {
    struct Colors {
        let bg: Color
        let text: Color
        let muted: Color
        let accent: Color
        let warn: Color
        let dot: Color
        var line: Color { text.opacity(0.14) }
        var btnSoftBg: Color { text.opacity(0.09) }
        var btnPrimaryBg: Color { accent }
        var btnPrimaryText: Color { bg }
    }

    static func colors(dark: Bool, accent: String, charging: Bool, systemInk: Bool) -> Colors {
        if systemInk {
            return Colors(bg: .clear, text: .primary, muted: .primary.opacity(0.80),
                          accent: .primary, warn: .primary, dot: .primary)
        }
        let warn = hex(dark ? 0xFFCF89 : 0x875307)
        let tint: Color
        switch accent {
        case "amber": tint = warn
        case "blue": tint = hex(dark ? 0x8AB9FF : 0x174F9A)
        case "auto" where charging: tint = hex(dark ? 0xC2FC74 : 0x336B08)
        default: tint = hex(dark ? 0x8DFFFB : 0x006F64)
        }
        return Colors(bg: hex(dark ? 0x0C1C20 : 0xF6FCFA), text: hex(dark ? 0xF5FAF9 : 0x0A2425),
                      muted: hex(dark ? 0xB3C6C6 : 0x485F5D), accent: tint, warn: warn,
                      dot: hex(dark ? 0x88E8B3 : 0x087043))
    }

    /// 0xRRGGBB → Color（sRGB，不透明）。
    static func hex(_ value: UInt32) -> Color {
        Color(.sRGB,
              red: Double((value >> 16) & 0xFF) / 255,
              green: Double((value >> 8) & 0xFF) / 255,
              blue: Double(value & 0xFF) / 255,
              opacity: 1)
    }
}

enum WidgetMetrics {
    static let buttonCorner: CGFloat = 22
    static let pillPadH: CGFloat = 6
    static let refreshCorner: CGFloat = 14
    static let progressHeightSmall: CGFloat = 6
    static let refreshWidthMedium: CGFloat = 40
    static let buttonHeightMedium: CGFloat = 38
    static let refreshWidthLarge: CGFloat = 38
    static let progressHeightLarge: CGFloat = 4
    static let buttonHeightLarge: CGFloat = 48
    static let buttonGap: CGFloat = 4
}

enum WidgetFont {
    static let s2Title: CGFloat = 9
    static let s2Updated: CGFloat = 8
    static let s2Soc: CGFloat = 34
    static let s2Unit: CGFloat = 12
    static let s2Voltage: CGFloat = 10
    static let s2Charge: CGFloat = 11
    static let s2Pill: CGFloat = 10
    static let mTitle: CGFloat = 10
    static let mPill: CGFloat = 9
    static let mUpdated: CGFloat = 8
    static let mRefresh: CGFloat = 8
    static let mSoc: CGFloat = 30
    static let mUnit: CGFloat = 10
    static let mCharge: CGFloat = 9
    static let mMidValue: CGFloat = 13
    static let mMidLabel: CGFloat = 9
    static let mButton: CGFloat = 10
    static let lTitle: CGFloat = 11
    static let lUpdated: CGFloat = 9
    static let lRefresh: CGFloat = 10
    static let lPill: CGFloat = 10
    static let lSoc: CGFloat = 40
    static let lUnit: CGFloat = 12
    static let lCharge: CGFloat = 10
    static let lVoltage: CGFloat = 10
    static let lStatValue: CGFloat = 15
    static let lStatLabel: CGFloat = 10
    static let lStatUnit: CGFloat = 10
    static let lButton: CGFloat = 11
}

/// 圆点是表显续航，竖线是用户设定的往返 + 预留里程。两者共用一把刻度尺。
struct DepartureRail: View {
    let rangeKm: Double
    let targetKm: Int
    let difference: Int
    let tint: Color
    var compact = false

    private var delta: String {
        if difference == 0 { return WidgetStrings.localized("已达线", "At goal") }
        let km = "\(abs(difference)) km"
        if compact { return (difference > 0 ? "+" : "−") + km }
        return difference > 0
            ? WidgetStrings.localized("超出 \(km)", "\(km) over")
            : WidgetStrings.localized("还差 \(km)", "\(km) short")
    }

    var body: some View {
        VStack(spacing: 3) {
            HStack(spacing: 4) {
                Image(systemName: "flag.fill").imageScale(.small)
                if !compact { Text(WidgetStrings.localized("出发线", "Goal")) }
                Text("\(targetKm) km")
                Spacer(minLength: 2)
                Text(delta).bold().foregroundColor(tint)
            }
            .lineLimit(1)
            .font(.system(size: compact ? 11 : 12, weight: .medium, design: .rounded))
            .monospacedDigit()
            .minimumScaleFactor(0.87)
            .frame(height: 15)
            GeometryReader { proxy in
                let width = max(0, proxy.size.width - 10)
                let limit = ceil((max(rangeKm, Double(targetKm), 70) + 5) / 20) * 20
                let position = width * CGFloat(rangeKm / limit)
                let goal = width * CGFloat(Double(targetKm) / limit)
                let stroke = StrokeStyle(lineWidth: 5, dash: [max(1, width / 20 - 1.5), 1.5])
                ZStack(alignment: .leading) {
                    Path { path in
                        path.move(to: CGPoint(x: 5, y: 6))
                        path.addLine(to: CGPoint(x: 5 + width, y: 6))
                    }.stroke(style: stroke).opacity(0.22)
                    Path { path in
                        path.move(to: CGPoint(x: 5, y: 6))
                        path.addLine(to: CGPoint(x: 5 + position, y: 6))
                    }.stroke(tint, style: stroke)
                    Capsule().frame(width: 3, height: 12).position(x: goal + 5, y: 6)
                    Circle().fill(tint).frame(width: 9, height: 9)
                        .overlay(Circle().stroke(lineWidth: 1)).position(x: position + 5, y: 6)
                }
            }
            .frame(height: 12)
            .environment(\.layoutDirection, .leftToRight)
            .accessibilityHidden(true)
        }
        .accessibilityElement(children: .combine)
    }
}

// MARK: - 单个统计格的取值
//
// 数值口径与 Android 完全一致：里程 km（1 位小数）、胎压 bar（1 位）、时长分钟。
// 缺测返回 nil，展示层显示「—」而不是 0。
struct WidgetStatValue {
    let label: String
    let value: String
    let unit: String

    /// 桌面统一传入展示窗口；实时活动保留共享层的车况和慢统计各自的默认时效。
    static func resolve(_ field: WidgetStatField, vehicle: SystemVehicleSnapshot?,
                        date: Date = Date(), maxAgeSeconds: Double? = nil) -> WidgetStatValue {
        guard let vehicle = vehicle else { return WidgetStatValue(label: field.title, value: "—", unit: "") }
        func km(_ value: Double?) -> String { value.map { String(format: "%.1f", $0) } ?? "—" }
        func bar(_ value: Double?) -> String { value.map { String(format: "%.1f", $0) } ?? "—" }
        func num(_ value: Double?, _ decimals: Int = 0) -> String {
            value.map { String(format: "%.\(decimals)f", $0) } ?? "—"
        }
        let vehicleWindow = maxAgeSeconds ?? SystemSnapshotFreshness.vehicleMaxAgeSeconds
        let statsWindow = maxAgeSeconds ?? SystemSnapshotFreshness.widgetStatsMaxAgeSeconds
        let statsFresh = SystemSnapshotFreshness.isFresh(vehicle.statsUpdatedAt, at: date, maxAgeSeconds: statsWindow)
        switch field {
        case .today:
            return WidgetStatValue(label: field.title, value: km(vehicle.visibleTodayMile(at: date, maxAgeSeconds: statsWindow)), unit: "km")
        case .last: return WidgetStatValue(label: field.title, value: statsFresh ? km(vehicle.lastMileKm) : "—", unit: "km")
        case .duration: return WidgetStatValue(label: field.title, value: statsFresh ? num(vehicle.lastRideMinutes) : "—", unit: WidgetStrings.localized("分", "min"))
        case .total: return WidgetStatValue(label: field.title, value: statsFresh ? km(vehicle.totalMileKm) : "—", unit: "km")
        case .soc: return WidgetStatValue(label: field.title, value: num(vehicle.visibleSOCPercent(at: date, maxAgeSeconds: vehicleWindow)), unit: "%")
        case .range: return WidgetStatValue(label: field.title, value: statsFresh ? km(vehicle.rangeKm) : "—", unit: "km")
        case .voltage: return WidgetStatValue(label: field.title, value: num(statsFresh ? vehicle.voltage : nil, 1), unit: "V")
        case .current:
            let rate = vehicle.dualDisplay == true ? 2.0 : 1.0
            return WidgetStatValue(label: field.title,
                value: num((statsFresh ? vehicle.current : nil).map { $0 * rate }, 1), unit: "A")
        case .power:
            let rate = vehicle.dualDisplay == true ? 2.0 : 1.0
            let watts = (statsFresh ? vehicle.power : nil).map { $0 * rate }
            if let watts = watts, abs(watts) >= 1000 {
                return WidgetStatValue(label: field.title, value: String(format: "%.1f", watts / 1000), unit: "kW")
            }
            return WidgetStatValue(label: field.title, value: num(watts), unit: "W")
        case .chargeState:
            let text: String
            switch vehicle.visibleCharging(at: date, maxAgeSeconds: vehicleWindow) {
            case .some(true): text = WidgetStrings.charging
            case .some(false): text = WidgetStrings.notCharging
            case .none: text = "—"
            }
            return WidgetStatValue(label: field.title, value: text, unit: "")
        case .fullAt:
            // 充满时间是服务端 ETA，快照里没有独立字段；用充电进度估算会造数据，所以留空。
            return WidgetStatValue(label: field.title, value: "—", unit: "")
        case .charged: return WidgetStatValue(label: field.title, value: "—", unit: WidgetStrings.localized("分", "min"))
        case .tireFront:
            return WidgetStatValue(label: field.title, value: statsFresh ? bar(vehicle.tireFrontBar) : "—", unit: "bar")
        case .tireRear:
            return WidgetStatValue(label: field.title, value: statsFresh ? bar(vehicle.tireRearBar) : "—", unit: "bar")
        case .tirePair:
            guard statsFresh, vehicle.hasTirePressure else {
                return WidgetStatValue(label: field.title, value: WidgetStrings.missing, unit: "")
            }
            let front = bar(vehicle.tireFrontBar)
            let rear = bar(vehicle.tireRearBar)
            return WidgetStatValue(label: field.title, value: "\(front) / \(rear)", unit: "bar")
        case .tireTempFront:
            return WidgetStatValue(label: field.title, value: statsFresh ? num(vehicle.tireFrontTemp) : "—", unit: "°C")
        case .tireTempRear:
            return WidgetStatValue(label: field.title, value: statsFresh ? num(vehicle.tireRearTemp) : "—", unit: "°C")
        case .integral: return WidgetStatValue(label: field.title, value: statsFresh ? num(vehicle.integral) : "—", unit: WidgetStrings.localized("分", "pts"))
        case .unread: return WidgetStatValue(label: field.title, value: statsFresh ? num(vehicle.unread.map(Double.init)) : "—", unit: WidgetStrings.localized("条", "msgs"))
        }
    }
}

// MARK: - 桌面 / 锁屏状态

enum WidgetStatusText {
    private static let freshWindow = WidgetRefreshPolicy.displayMaxAgeSeconds

    static func lockPill(vehicle: SystemVehicleSnapshot?, date: Date) -> String? {
        switch vehicle?.visibleLockState(at: date, maxAgeSeconds: freshWindow) {
        case .some(1): return WidgetStrings.localized("已上锁", "Locked")
        case .some(0): return WidgetStrings.localized("未上锁", "Unlocked")
        default: return nil
        }
    }

    static func seatPill(vehicle: SystemVehicleSnapshot?, date: Date) -> String? {
        switch vehicle?.visibleSeatState(at: date, maxAgeSeconds: freshWindow) {
        case .some(1): return WidgetStrings.localized("坐垫已锁", "Seat locked")
        case .some(0): return WidgetStrings.localized("坐垫未锁", "Seat unlocked")
        default: return nil
        }
    }

    static func onlineStatus(vehicle: SystemVehicleSnapshot?, date: Date) -> (text: String, isOnline: Bool) {
        switch vehicle?.visibleOnlineState(at: date, maxAgeSeconds: freshWindow) {
        case .some(1): return (WidgetStrings.localized("在线", "Online"), true)
        case .some(0): return (WidgetStrings.localized("离线", "Offline"), false)
        default: return (WidgetStrings.unknown, false)
        }
    }

    static func soc(_ percent: Double?) -> String {
        percent.map { String(format: "%.0f", $0) } ?? WidgetStrings.missing
    }

    static func voltageTail(_ vehicle: SystemVehicleSnapshot?, date: Date) -> String? {
        guard SystemSnapshotFreshness.isFresh(vehicle?.statsUpdatedAt, at: date, maxAgeSeconds: freshWindow),
              let voltage = vehicle?.voltage, voltage > 0 else { return nil }
        return String(format: "%.1f V", voltage)
    }

    enum LineTone { case normal, warn, accent }

    static func chargeLine(vehicle: SystemVehicleSnapshot?, date: Date) -> (text: String, tone: LineTone) {
        guard let vehicle = vehicle else { return (WidgetStrings.unavailableShort, .normal) }
        if vehicle.visibleOnlineState(at: date, maxAgeSeconds: freshWindow) == 0 {
            return (WidgetStrings.localized("离线", "Offline"), .warn)
        }
        if let charging = vehicle.visibleCharging(at: date, maxAgeSeconds: freshWindow) {
            return (WidgetValueText.charging(charging), charging ? .accent : .normal)
        }
        return (lockPill(vehicle: vehicle, date: date) ?? WidgetStrings.unknown, .normal)
    }

    static func updated(_ timestamp: Int64?, stale: Bool, now: Date) -> String {
        guard let timestamp = timestamp else { return WidgetStrings.missing }
        let date = Date(timeIntervalSince1970: Double(timestamp) / 1000)
        let formatter = DateFormatter()
        formatter.dateFormat = Calendar.current.isDate(date, inSameDayAs: now) ? "HH:mm" : "MM-dd HH:mm"
        let stamp = formatter.string(from: date)
        return stale ? "\(stamp) · \(WidgetStrings.mayBeStale)" : stamp
    }
}
