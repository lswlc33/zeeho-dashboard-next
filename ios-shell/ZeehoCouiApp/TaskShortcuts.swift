import AppIntents
import Foundation
import ZeehoCoui
import ZeehoSystemShared

private var prefersChinese: Bool { Locale.preferredLanguages.first?.hasPrefix("zh") == true }

/// 签到与可领取的盲盒仍由应用原有的账号任务处理。
@available(iOS 16.0, *)
struct RunDailyTasksIntent: AppIntent {
    static var title: LocalizedStringResource = "运行今日任务 · Run daily tasks"
    static var description = IntentDescription("签到并领取可用的 30 天盲盒。Check in and claim an eligible 30-day reward.")
    static var openAppWhenRun: Bool = false

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let code = (try? await IosTaskShortcut.shared.runDaily()) ?? "SHORTCUT_FAILED"
        return .result(dialog: "\(Self.message(for: code))")
    }

    static func message(for code: String) -> String {
        let zh = prefersChinese
        switch code {
        case "SIGNED+PRIZE": return zh ? "已签到，并领取了本期盲盒。" : "Checked in and claimed this period’s reward."
        case "ALREADY+PRIZE": return zh ? "今天已签过到，本次已领取盲盒。" : "Already checked in today. Reward claimed."
        case "SIGNED": return zh ? "今日已签到。" : "Checked in for today."
        case "ALREADY": return zh ? "今天已签过到。" : "Already checked in today."
        case "NO_ACCOUNT": return zh ? "请先打开应用登录。" : "Open the app and sign in first."
        case "AUTH": return zh ? "登录已过期，请打开应用重新登录。" : "Session expired. Open the app to sign in again."
        default: return zh ? "任务未完成，请打开应用查看。" : "Tasks did not finish. Open the app for details."
        }
    }
}

/// 失败时不向自动化返回 0、false 或过期数据。
@available(iOS 16.0, *)
private enum VehicleQueryError: Error, CustomLocalizedStringResourceConvertible {
    case unavailable, hidden

    var localizedStringResource: LocalizedStringResource {
        switch self {
        case .unavailable:
            return prefersChinese ? "暂无有效车况，请打开面板同步。" : "No recent vehicle data. Open the app to sync."
        case .hidden:
            return prefersChinese ? "隐私模式已开启，请在面板内查看车况。" : "Privacy mode is on. Check the vehicle in the app."
        }
    }
}

@available(iOS 16.0, *)
private func currentVehicleValue<Value>(_ read: (SystemVehicleSnapshot, Date) -> Value?) throws -> Value {
    let now = Date()
    guard let snapshot = try? SystemSnapshotStore.readCurrent(now: now),
          !snapshot.isStale(at: now), let vehicle = snapshot.vehicle,
          let settings = try? SystemSnapshotStore.widgetSettings(expectedOwner: snapshot.owner) else {
        throw VehicleQueryError.unavailable
    }
    guard !settings.design.lockPrivacy, settings.design.projectedOwner == snapshot.owner.ownerIdentifierString,
          IosSystemSurfaces.shared.permitsPrivateDisplay(owner: snapshot.owner) else {
        throw VehicleQueryError.hidden
    }
    let deliveredAt = Date()
    guard !snapshot.isStale(at: deliveredAt), let value = read(vehicle, deliveredAt) else { throw VehicleQueryError.unavailable }
    return value
}

@available(iOS 16.0, *)
struct VehicleBatteryIntent: AppIntent {
    static let title: LocalizedStringResource = "车辆电量 · Battery (%)"
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    func perform() async throws -> some IntentResult & ReturnsValue<Double> & ProvidesDialog {
        let percent = try currentVehicleValue { $0.visibleSOCPercent(at: $1) }
        let text = percent.formatted(.number.precision(.fractionLength(0...1)))
        return .result(value: percent, dialog: prefersChinese ? "剩余电量 \(text)%。" : "Battery: \(text)%.")
    }
}

@available(iOS 16.0, *)
struct VehicleRangeIntent: AppIntent {
    static let title: LocalizedStringResource = "表显续航 · Range (km)"
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    func perform() async throws -> some IntentResult & ReturnsValue<Double> & ProvidesDialog {
        let km = try currentVehicleValue { $0.visibleRange(at: $1) }
        let text = km.formatted(.number.precision(.fractionLength(0...1)))
        return .result(value: km, dialog: prefersChinese ? "表显续航 \(text) 公里。" : "Reported range: \(text) kilometers.")
    }
}

@available(iOS 16.0, *)
struct VehicleChargingIntent: AppIntent {
    static let title: LocalizedStringResource = "充电状态 · Charging status"
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    func perform() async throws -> some IntentResult & ReturnsValue<Bool> & ProvidesDialog {
        let charging = try currentVehicleValue { $0.visibleCharging(at: $1) }
        let dialog: IntentDialog = charging
            ? (prefersChinese ? "车辆正在充电。" : "The vehicle is charging.")
            : (prefersChinese ? "车辆当前未充电。" : "The vehicle is not charging.")
        return .result(value: charging, dialog: dialog)
    }
}

/// 操作按钮绑定快捷指令；执行时捕获当前车辆，交由与小组件相同的确认入口。
@available(iOS 16.0, *)
private func requestCurrentVehicleAction(_ command: ZeehoWidgetCommand) -> IntentDialog {
    guard let ownerID = ZeehoWidgetCommandMailbox.authorizedOwner(for: command.rawValue) else {
        return ZeehoWidgetCommand.unavailable
    }
    return command.requestConfirmation(ownerID: ownerID)
}

@available(iOS 16.0, *)
struct ConfirmHornIntent: AppIntent {
    static let title: LocalizedStringResource = "确认鸣笛寻车 · Confirm horn"
    static let openAppWhenRun = true
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: requestCurrentVehicleAction(.horn))
    }
}

@available(iOS 16.0, *)
struct ConfirmSeatIntent: AppIntent {
    static let title: LocalizedStringResource = "确认打开坐垫 · Confirm seat opening"
    static let openAppWhenRun = true
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: requestCurrentVehicleAction(.seat))
    }
}

/// 应用只注册一个快捷指令提供者。
@available(iOS 16.0, *)
struct CouiAppShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: RunDailyTasksIntent(),
            phrases: ["用 \(.applicationName) 跑今日任务", "用 \(.applicationName) 签到", "Run daily tasks in \(.applicationName)"],
            shortTitle: "今日任务 · Check in",
            systemImageName: "checkmark.circle"
        )
        AppShortcut(
            intent: VehicleBatteryIntent(),
            phrases: ["用 \(.applicationName) 查电量", "\(.applicationName) 还剩多少电", "Check battery in \(.applicationName)"],
            shortTitle: "电量 · Battery",
            systemImageName: "battery.75"
        )
        AppShortcut(
            intent: VehicleRangeIntent(),
            phrases: ["用 \(.applicationName) 查续航", "\(.applicationName) 还能跑多远", "Check range in \(.applicationName)"],
            shortTitle: "续航 · Range",
            systemImageName: "road.lanes"
        )
        AppShortcut(
            intent: VehicleChargingIntent(),
            phrases: ["用 \(.applicationName) 查充电状态", "\(.applicationName) 在充电吗", "Check charging status in \(.applicationName)"],
            shortTitle: "充电 · Charging",
            systemImageName: "bolt.fill"
        )
        AppShortcut(
            intent: ConfirmHornIntent(),
            phrases: ["用 \(.applicationName) 寻车", "Find my vehicle with \(.applicationName)"],
            shortTitle: "寻车确认 · Horn",
            systemImageName: "speaker.wave.2.fill"
        )
        AppShortcut(
            intent: ConfirmSeatIntent(),
            phrases: ["用 \(.applicationName) 打开坐垫", "Open the seat with \(.applicationName)"],
            shortTitle: "坐垫确认 · Seat",
            systemImageName: "lock.open.fill"
        )
    }
}
