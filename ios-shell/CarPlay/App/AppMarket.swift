import OSLog
import UIKit

/// 应用市场里的一张卡片。仪表端与 iPhone 端共用同一份目录。
struct MarketEntry: Identifiable {
    enum Action: Equatable {
        case workbuddy
        case games
        case weather
        case keyGuide
    }

    let id: String
    let title: String
    let subtitle: String
    let tint: UIColor
    let symbolName: String
    let action: Action

    var icon: UIImage? {
        UIImage(systemName: symbolName, withConfiguration: UIImage.SymbolConfiguration(pointSize: 28, weight: .semibold))
    }
}

// MARK: - 应用市场调试日志

/// 应用市场里每个应用一个日志分类。仪表投屏本身看不到 iPhone 日志，
/// 所以除了写进系统 os_log（可用 syslog 抓），也在设置页留一份可复制的文本。
enum AppLogCategory: String, CaseIterable {
    case market = "市场"
    case workbuddy = "WorkBuddy"
    case games = "小游戏"
    case weather = "天气"
    case keys = "按键"
}

struct AppLogEntry {
    let date: Date
    let category: AppLogCategory
    let message: String
}

final class AppDebugLog {
    static let shared = AppDebugLog()

    private let lock = NSLock()
    private var entries: [AppLogEntry] = []
    private let maxEntries = 600
    private let loggers: [AppLogCategory: OSLog] = Dictionary(
        uniqueKeysWithValues: AppLogCategory.allCases.map {
            ($0, OSLog(subsystem: "local.zynpg.jh.appmarket", category: $0.rawValue))
        }
    )

    /// 日志变化（主线程），设置页据此刷新。
    var onChange: (() -> Void)?

    private init() {}

    func log(_ category: AppLogCategory, _ message: String) {
        let entry = AppLogEntry(date: Date(), category: category, message: message)
        lock.lock()
        entries.append(entry)
        if entries.count > maxEntries { entries.removeFirst(entries.count - maxEntries) }
        lock.unlock()

        let line = "[\(category.rawValue)] \(message)"
        os_log("%{public}@", log: loggers[category]!, type: .info, line as NSString)
        DispatchQueue.main.async { [weak self] in self?.onChange?() }
    }

    /// 老代码都走各自 `onLog`，这里按文案前缀自动归类，避免到处改调用点。
    func logAuto(_ message: String) {
        let category: AppLogCategory
        if message.localizedCaseInsensitiveContains("workbuddy") {
            category = .workbuddy
        } else if message.localizedCaseInsensitiveContains("天气") || message.contains("aqi") {
            category = .weather
        } else if message.contains("小游戏") || message.contains("贪吃蛇") ||
                    message.contains("俄罗斯") || message.contains("2048") {
            category = .games
        } else if message.contains("按键") || message.contains("把件") {
            category = .keys
        } else {
            category = .market
        }
        log(category, message)
    }

    func recent(filter: Set<AppLogCategory>? = nil) -> [AppLogEntry] {
        lock.lock()
        defer { lock.unlock() }
        guard let filter else { return entries }
        return entries.filter { filter.contains($0.category) }
    }

    func text(filter: Set<AppLogCategory>? = nil) -> String {
        let formatter = DateFormatter()
        formatter.dateFormat = "HH:mm:ss.SSS"
        return recent(filter: filter).map {
            "\(formatter.string(from: $0.date))  [\($0.category.rawValue)]  \($0.message)"
        }.joined(separator: "\n")
    }

    func clear() {
        lock.lock()
        entries.removeAll()
        lock.unlock()
        DispatchQueue.main.async { [weak self] in self?.onChange?() }
    }
}

enum AppMarketCatalog {
    static let entries: [MarketEntry] = [
        MarketEntry(id: "workbuddy", title: "WorkBuddy", subtitle: "网页版 · 语音 / 键盘输入",
                    tint: UIColor(red: 0.45, green: 0.42, blue: 0.95, alpha: 1),
                    symbolName: "sparkles", action: .workbuddy),
        MarketEntry(id: "games", title: "小游戏合集", subtitle: "贪吃蛇 · 2048 · 俄罗斯方块",
                    tint: UIColor(red: 0.55, green: 0.45, blue: 0.92, alpha: 1),
                    symbolName: "gamecontroller.fill", action: .games),
        MarketEntry(id: "weather", title: "天气空气", subtitle: "实时天气 · AQI · 三天预报",
                    tint: UIColor(red: 0.28, green: 0.68, blue: 0.92, alpha: 1),
                    symbolName: "cloud.sun.fill", action: .weather),
        MarketEntry(id: "keys", title: "按键操作", subtitle: "把件键位一览",
                    tint: UIColor(red: 0.42, green: 0.76, blue: 0.58, alpha: 1),
                    symbolName: "keyboard.fill", action: .keyGuide),
    ]

    /// 把件在应用前台时的键位说明，顺序与仪表上展示的保持一致。
    ///
    /// 极核把件只有 上 / 下 / SET / BACK 四个键，没有左右。所有页面都按
    /// 列表顺序用上下键线性移动，这里不能再写“左右移动”这类做不到的操作。
    /// `*` 键的三个手势是用户可改的，文案必须按当前映射实时生成。
    static func keyGuide(for map: ZeehoKeyMapConfig = .load()) -> [(String, String)] {
        [
            ("↑ / ↓", "按列表顺序上下选择"),
            ("SET", "确认 / 打开；在 WorkBuddy 页点选网页上高亮的按钮或链接"),
            ("BACK", "逐级返回：WorkBuddy 网页先退回上一层，到首页再回市场；市场首页返回仪表"),
            ("播/停键", "WorkBuddy 默认已开语音输入；按一下重听 / 停止，识别结果直接进网页输入框"),
            ("小游戏", "↑↓ 选游戏，SET 开始；贪吃蛇 ↑↓ 相对转向、2048 ↑↓ 选方向 SET 滑动、俄罗斯方块 ↑↓ 左右移 SET 旋转"),
            ("天气空气", "↑↓ 切换预设城市，SET 重新取数；已授权定位时自动显示当前位置，30 分钟内用缓存"),
            ("* 短按", map.customShort == .openAppMarket
                ? "打开 / 关闭应用市场"
                : "\(map.customShort.title)（设置里可改为应用市场）"),
            ("* 长按", map.customLong == .openAppMarket ? "打开 / 关闭应用市场" : map.customLong.title),
            ("↑↓ 长按", "连续移动焦点"),
        ]
    }
}
