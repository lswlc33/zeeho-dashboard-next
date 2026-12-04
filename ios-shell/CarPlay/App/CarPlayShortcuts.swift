import AppIntents
import Foundation

@available(iOS 16.0, *)
struct StartCarPlayIntent: AppIntent {
    static var title: LocalizedStringResource = "启动极核 CarPlay"
    static var description = IntentDescription("请求启动已绑定车辆的 CarPlay 仪表会话。")
    static var openAppWhenRun: Bool = true

    @MainActor
    func perform() async throws -> some IntentResult {
        AppAutoStartCoordinator.shared.requestStart(reason: "快捷指令自动化", bypassCooldown: true)
        return .result()
    }
}

@available(iOS 16.0, *)
struct StopCarPlayIntent: AppIntent {
    static var title: LocalizedStringResource = "停止极核 CarPlay"
    static var description = IntentDescription("请求停止当前 CarPlay 仪表会话。")
    static var openAppWhenRun: Bool = false

    @MainActor
    func perform() async throws -> some IntentResult {
        AppAutoStartCoordinator.shared.requestStop(reason: "快捷指令自动化")
        return .result()
    }
}

@available(iOS 17.0, *)
struct CouiCarPlayShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: StartCarPlayIntent(), phrases: ["用 \(.applicationName) 启动 CarPlay"])
        AppShortcut(intent: StopCarPlayIntent(), phrases: ["用 \(.applicationName) 停止 CarPlay"])
    }
}
