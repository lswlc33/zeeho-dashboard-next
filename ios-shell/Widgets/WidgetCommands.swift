import Foundation
import SwiftUI
import WidgetKit
import AppIntents
import ZeehoSystemShared

// 宿主和扩展共同编译 intent；界面、调色板与控件只属于扩展。
enum ZeehoWidgetKind {
    static let vehicle = "ZeehoVehicleWidget"
    static var all: [String] { [vehicle] }
}

/// 与共享车控确认页的动作白名单一致。
enum ZeehoWidgetCommand: String, CaseIterable, Hashable, Sendable {
    case horn, seat, loud

    #if WIDGET_EXTENSION
    var title: String {
        switch self {
        case .horn: return WidgetStrings.controlHorn
        case .seat: return WidgetStrings.controlSeat
        case .loud: return WidgetStrings.controlLoud
        }
    }

    var symbol: String {
        switch self {
        case .horn: return "speaker.wave.2.fill"
        case .seat: return "carseat.right.fill"
        case .loud: return "speaker.wave.3.fill"
        }
    }
    #endif
}

/// 小组件车控 intent。保留现有按钮的参数，匿名 owner 不作为用户可编辑的快捷指令参数。
@available(iOS 17.0, *)
struct ZeehoWidgetCommandIntent: AppIntent {
    static let title: LocalizedStringResource = "确认车控 · Confirm vehicle action"
    static let openAppWhenRun: Bool = true
    static let isDiscoverable = false
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    @Parameter(title: "动作 · Action") var action: String
    @Parameter(title: "车辆 · Vehicle") var ownerID: String

    init() {}

    init(command: ZeehoWidgetCommand, ownerID: String) {
        action = command.rawValue
        self.ownerID = ownerID
    }

    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let command = ZeehoWidgetCommand(rawValue: action) else {
            return .result(dialog: ZeehoWidgetCommand.unavailable)
        }
        return .result(dialog: command.requestConfirmation(ownerID: ownerID))
    }
}

@available(iOS 16.0, *)
extension ZeehoWidgetCommand {
    static var unavailable: IntentDialog {
        Locale.preferredLanguages.first?.hasPrefix("zh") == true
            ? "无法请求确认，请打开面板检查当前车辆。"
            : "Could not request confirmation. Open the app and check the selected vehicle."
    }

    // 邮箱核对原始 owner；失效的按钮绝不能改投到新车。排队不等于执行。
    func requestConfirmation(ownerID: String) -> IntentDialog {
        switch ZeehoWidgetCommandMailbox.post(rawValue, ownerID: ownerID) {
        case .unavailable: return Self.unavailable
        case .busy:
            return Locale.preferredLanguages.first?.hasPrefix("zh") == true
                ? "已有待确认车控，请先在面板中处理。本次未排队。"
                : "A vehicle action is pending. Review it in the app. This request was not queued."
        case .posted: break
        }
        for kind in ZeehoWidgetKind.all {
            WidgetCenter.shared.reloadTimelines(ofKind: kind)
        }
        return Locale.preferredLanguages.first?.hasPrefix("zh") == true
            ? "请在面板中确认车控，尚未执行。"
            : "Confirm in the app. No vehicle command has been sent."
    }
}

@available(iOS 17.0, *)
struct ZeehoWidgetRefreshIntent: AppIntent {
    static let title: LocalizedStringResource = "刷新车况 · Refresh vehicle"
    static let openAppWhenRun = false
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let result = await WidgetDataSource.load(at: Date(), force: true)
        for kind in ZeehoWidgetKind.all {
            WidgetCenter.shared.reloadTimelines(ofKind: kind)
        }
        let zh = Locale.preferredLanguages.first?.hasPrefix("zh") == true
        guard result.origin == .live else {
            return .result(dialog: zh ? "未获取到新车况，请打开面板同步。" : "No new data. Open the app to sync.")
        }
        return .result(dialog: zh ? "已获取新车况。" : "Vehicle data refreshed.")
    }
}

@available(iOS 18.0, *)
extension ZeehoWidgetCommand: AppEnum {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "车控 · Vehicle action"
    static let caseDisplayRepresentations: [Self: DisplayRepresentation] = [
        .horn: "寻车 · Horn", .seat: "坐垫 · Seat", .loud: "大声鸣笛 · Loud horn"
    ]
}

/// 控制中心用 OpenIntent 将确认页交给宿主；两个 target 均需能解析此类型。
@available(iOS 18.0, *)
struct ZeehoOpenControlIntent: OpenIntent {
    static let title: LocalizedStringResource = "打开车控确认 · Open confirmation"
    static let isDiscoverable = false
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    @Parameter(title: "动作 · Action") var target: ZeehoWidgetCommand
    @Parameter(title: "车辆 · Vehicle") var ownerID: String?

    init() {}

    init(_ command: ZeehoWidgetCommand, ownerID: String) {
        target = command
        self.ownerID = ownerID
    }

    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let ownerID else { return .result(dialog: ZeehoWidgetCommand.unavailable) }
        return .result(dialog: target.requestConfirmation(ownerID: ownerID))
    }
}

#if WIDGET_EXTENSION
@available(iOS 17.0, *)
struct ZeehoWidgetCommandButton: View {
    let command: ZeehoWidgetCommand
    let fontSize: CGFloat
    let colors: WidgetPalette.Colors
    let ownerID: String
    var compact: Bool = false
    var medium = false

    var body: some View {
        Button(intent: ZeehoWidgetCommandIntent(command: command, ownerID: ownerID)) {
            HStack(spacing: 4) {
                if !compact { Image(systemName: command.symbol).accessibilityHidden(true) }
                Text(command.title)
            }
            .font(.system(size: fontSize, weight: .medium))
            .foregroundColor(colors.text)
            .lineLimit(1)
            .minimumScaleFactor(0.65)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(RoundedRectangle(cornerRadius: WidgetMetrics.buttonCorner, style: .continuous)
                .fill(colors.btnSoftBg))
            .padding(.vertical, medium ? 7 : 0)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(command.title))
    }
}

@available(iOS 18.0, *)
struct ZeehoRefreshControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        let title = WidgetStrings.localized("刷新车况", "Refresh vehicle")
        return StaticControlConfiguration(kind: "ZeehoRefreshControl") {
            ControlWidgetButton(action: ZeehoWidgetRefreshIntent()) {
                Label(title, systemImage: "arrow.clockwise")
            }
        }
        .displayName("\(title)")
        .description("\(WidgetStrings.localized("请求更新当前车辆的小组件数据。", "Request new widget data for the current vehicle."))")
    }
}

@available(iOS 18.0, *)
private struct ControlOwnerProvider: ControlValueProvider {
    let command: ZeehoWidgetCommand
    var previewValue: String { "" }

    func currentValue() async -> String {
        ZeehoWidgetCommandMailbox.authorizedOwner(for: command.rawValue) ?? ""
    }
}

@available(iOS 18.0, *)
@MainActor
private func confirmationControl(kind: String, command: ZeehoWidgetCommand, title: String) -> some ControlWidgetConfiguration {
    StaticControlConfiguration(kind: kind, provider: ControlOwnerProvider(command: command)) { ownerID in
        ControlWidgetButton(action: ZeehoOpenControlIntent(command, ownerID: ownerID)) {
            Label(title, systemImage: command.symbol)
        }
        .disabled(ownerID.isEmpty)
    }
    .displayName("\(title)")
    .description("\(WidgetStrings.localized("打开面板，确认后才发送车控。", "Open the app to review and confirm before sending."))")
}

@available(iOS 18.0, *)
struct ZeehoHornControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        confirmationControl(kind: "ZeehoHornControl", command: .horn,
                            title: WidgetStrings.localized("鸣笛寻车", "Find vehicle"))
    }
}

@available(iOS 18.0, *)
struct ZeehoSeatControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        confirmationControl(kind: "ZeehoSeatControl", command: .seat,
                            title: WidgetStrings.localized("打开坐垫", "Open seat"))
    }
}
#endif
