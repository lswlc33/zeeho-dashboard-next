import AppIntents
import ZeehoCoui

/// 快捷指令：一键跑今日任务（签到 + 可领取的 30 天盲盒）。
/// 复用应用内同一套「准备写入 → 确认」票据，不绕过身份/车辆校验。
@available(iOS 16.0, *)
struct RunDailyTasksIntent: AppIntent {
    static var title: LocalizedStringResource = "运行今日任务"
    static var description: IntentDescription = IntentDescription("签到，并在服务端判定可领取时领取 30 天盲盒。")
    static var openAppWhenRun: Bool = false

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let code: String
        do {
            // Kotlin/Native exports the suspend function as an Objective-C completion-handler
            // method, which Swift imports as `async throws`.
            code = try await IosTaskShortcut.shared.runDaily()
        } catch {
            code = "SHORTCUT_FAILED"
        }
        return .result(dialog: IntentDialog(stringLiteral: Self.message(for: code)))
    }

    static func message(for code: String) -> String {
        let zh = Locale.preferredLanguages.first?.hasPrefix("zh") == true
        if code.hasPrefix("SIGNED") {
            if code.contains("PRIZE") {
                return zh ? "已签到，并领取了本期盲盒。" : "Checked in and claimed this period's reward."
            }
            return zh ? "今日已签到。" : "Checked in for today."
        }
        switch code {
        case "ALREADY": return zh ? "今日已经签过到了。" : "Already checked in today."
        case "NO_ACCOUNT": return zh ? "还没有可用账号，请先打开应用登录。" : "No account available. Open the app and sign in first."
        case "AUTH": return zh ? "登录已过期，请打开应用重新登录。" : "Session expired. Open the app to sign in again."
        default: return zh ? "任务未完成（\(code)），请打开应用查看。" : "Tasks did not finish (\(code)). Open the app for details."
        }
    }
}

/// 应用内唯一的 `AppShortcutsProvider`。
/// iOS 每个 App 只允许一个 provider（多个会报
/// "Only 1 'AppIntents.AppShortcutsProvider' conformance is allowed per app"），
/// 车机互联只能由应用内三阶段页面发起；快捷指令只保留今日任务。
@available(iOS 16.0, *)
struct CouiAppShortcuts: AppShortcutsProvider {
    // appShortcuts 使用 AppShortcutsBuilder 结果构建器：每行一个 AppShortcut 表达式，
    // 不能写成数组字面量（否则报 cannot convert '[AppShortcut]' to 'AppShortcut'）。
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: RunDailyTasksIntent(),
            phrases: [
                "用 \(.applicationName) 跑今日任务",
                "用 \(.applicationName) 签到",
                "Run daily tasks in \(.applicationName)",
            ],
            shortTitle: "今日任务",
            systemImageName: "checkmark.circle"
        )
    }
}
