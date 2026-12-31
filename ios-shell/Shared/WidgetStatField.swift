import Foundation

// 统计槽位指标：与 Android WidgetStats 同一套稳定 id（持久化契约，改名会让老配置失效）。
// 放在 Shared 而不是 Widgets：SystemWidgetSettings 要按它做校验，而 Shared 模块
// 不包含 Widgets 目录；同时 Host 与扩展都必须能读到同一份顺序定义。
// MARK: - 统计槽位
//
// 与 Android WidgetStats 同一套稳定 id（持久化契约，改名会让老配置失效）。
// 这里只列小组件展示需要的子集；retired 的 lock/seat/online/updated 不进槽位
// （它们在布局里是固定位置的状态元素，与 Android 一致）。
public enum WidgetStatField: String, CaseIterable, Codable, Sendable {
    case today, last, duration, total
    case soc, range, voltage, current, power
    case chargeState, fullAt, charged
    case tireFront, tireRear, tirePair, tireTempFront, tireTempRear
    case integral, unread

    private var usesChinese: Bool { Locale.preferredLanguages.first?.hasPrefix("zh") ?? false }

    public var title: String {
        switch self {
        case .today: return usesChinese ? "今日骑行" : "Today"
        case .last: return usesChinese ? "上一次骑行" : "Last ride"
        case .duration: return usesChinese ? "骑行时长" : "Ride duration"
        case .total: return usesChinese ? "总里程" : "Odometer"
        case .soc: return usesChinese ? "电量" : "Battery"
        case .range: return usesChinese ? "仪表续航" : "Range"
        case .voltage: return usesChinese ? "电压" : "Voltage"
        case .current: return usesChinese ? "电流" : "Current"
        case .power: return usesChinese ? "功率" : "Power"
        case .chargeState: return usesChinese ? "充电状态" : "Charging"
        case .fullAt: return usesChinese ? "充满时间" : "Full at"
        case .charged: return usesChinese ? "已充时长" : "Charge duration"
        case .tireFront: return usesChinese ? "前轮胎压" : "Front pressure"
        case .tireRear: return usesChinese ? "后轮胎压" : "Rear pressure"
        case .tirePair: return usesChinese ? "胎压" : "Tire pressure"
        case .tireTempFront: return usesChinese ? "前胎温度" : "Front temperature"
        case .tireTempRear: return usesChinese ? "后胎温度" : "Rear temperature"
        case .integral: return usesChinese ? "积分" : "Points"
        case .unread: return usesChinese ? "未读消息" : "Unread"
        }
    }

    /// 该指标所属分组（用于编辑界面分组展示，与 Android STAT_GROUPS 一致）。
    public var group: String {
        switch self {
        case .today, .last, .duration, .total: return usesChinese ? "骑行" : "Riding"
        case .soc, .range, .voltage, .current, .power, .chargeState, .fullAt, .charged: return usesChinese ? "电池与充电" : "Battery & charging"
        case .tireFront, .tireRear, .tirePair, .tireTempFront, .tireTempRear: return usesChinese ? "胎压与温度" : "Tires"
        case .integral, .unread: return usesChinese ? "账号" : "Account"
        }
    }

    /// Stable six-slot defaults inherited from the original native widget.
    /// Availability still depends on current sanitized samples; missing values remain unknown.
    public static let defaultLarge: [WidgetStatField] = [.total, .tireFront, .tireRear, .voltage, .integral, .range]
    /// 4×2 两格默认：总里程 + 胎压（同样避开长期缺测的骑行项）。
    public static let defaultMedium: [WidgetStatField] = [.total, .tirePair]

    public static var selectable: [WidgetStatField] {
        [.today, .last, .duration, .total, .soc, .range, .voltage, .current, .power, .chargeState,
         .fullAt, .charged, .tireFront, .tireRear, .tirePair, .tireTempFront, .tireTempRear, .integral, .unread]
    }
}
