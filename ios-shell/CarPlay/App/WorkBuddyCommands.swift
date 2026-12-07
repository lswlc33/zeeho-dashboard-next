import Foundation

/// 一条语音指令。能本机执行的一律本机执行（离线可用、延迟低），
/// 没命中任何关键词的自由长句才走 AI 网关。
enum WorkBuddyCommand: Equatable {
    case openMarket
    case closeMarket
    case back
    case logout
    case help
    case ask(String)

    var title: String {
        switch self {
        case .openMarket: return "打开应用市场"
        case .closeMarket: return "退出应用市场"
        case .back: return "返回上一层"
        case .logout: return "退出 WorkBuddy 账号"
        case .help: return "指令说明"
        case .ask(let text): return text
        }
    }
}

enum WorkBuddyCommandParser {
    private static let rules: [(keys: [String], command: WorkBuddyCommand)] = [
        (["退出市场", "关闭市场", "关掉市场", "收起市场", "回仪表", "退出应用"], .closeMarket),
        (["打开市场", "进入市场", "应用市场", "回到市场", "打开应用"], .openMarket),
        (["退出登录", "登出", "注销"], .logout),
        (["返回", "后退", "退回去", "返回上一层", "回去"], .back),
        (["帮助", "能做什么", "有什么指令", "指令说明", "你会什么"], .help),
    ]

    static func parse(_ raw: String) -> WorkBuddyCommand {
        let text = normalize(raw)
        guard !text.isEmpty else { return .ask(raw) }
        for rule in rules {
            if rule.keys.contains(where: { text.contains(normalize($0)) }) {
                return rule.command
            }
        }
        return .ask(raw.trimmingCharacters(in: .whitespacesAndNewlines))
    }

    /// 去掉识别结果里的空格与标点，避免「打开 应用市场。」匹配不上。
    private static func normalize(_ text: String) -> String {
        let dropped = CharacterSet.whitespacesAndNewlines
            .union(.punctuationCharacters)
            .union(.symbols)
        return String(text.unicodeScalars.filter { !dropped.contains($0) })
    }
}
