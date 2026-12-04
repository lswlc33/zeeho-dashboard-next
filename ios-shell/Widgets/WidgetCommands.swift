import Foundation
import SwiftUI
import WidgetKit
import AppIntents
import ZeehoSystemShared

// Commands only enqueue an owner-bound confirmation request and open the COUI host.
// Read-only refresh may run in the extension after explicit credential approval.
// Xcode handles AppIntent metadata extraction for the extension target.

/// Stable WidgetKit kind; keep StaticConfiguration and host reload calls aligned.
enum ZeehoWidgetKind {
    /// 三种桌面尺寸共用的 StaticConfiguration kind。
    static let vehicle = "ZeehoVehicleWidget"

    /// 需要 `WidgetCenter.reloadTimelines` 的全部 kind。
    /// 撤掉可编辑版后只剩一个；保留数组形式方便以后再加。
    static var all: [String] { [vehicle] }
}

/// 车控动作必须与 common SystemSurfacesController 的 allowlist 保持一致。
/// Widget commands only enqueue owner-bound confirmation requests; the host performs them.
enum ZeehoWidgetCommand: String, CaseIterable, Hashable, Sendable {
    case horn, seat, loud

    var title: String {
        switch self {
        case .horn: return WidgetStrings.controlHorn
        case .seat: return WidgetStrings.controlSeat
        case .loud:
            return Locale.preferredLanguages.first?.hasPrefix("zh") == true ? "大声鸣笛" : "Loud horn"
        }
    }

    /// All currently exposed actions use the soft button style.
    var isPrimary: Bool { false }
}

/// 小组件车控 intent。`ownerID` 让扩展知道该把命令投给哪个匿名 owner。
///
/// iOS 17 起才有交互式小组件按钮（`Button(intent:)`），所以整条链路
/// 都标 17.0；deployment target 仍是 15.4，低系统由调用点降级成无按钮布局。
@available(iOS 17.0, *)
struct ZeehoWidgetCommandIntent: AppIntent {
    static var title: LocalizedStringResource = "车辆控制"
    static var description = IntentDescription("打开面板确认车辆控制")
    // 打开宿主呈现确认；intent 本身绝不发送车控副作用。
    static var openAppWhenRun: Bool = true

    @Parameter(title: "动作")
    var action: String

    @Parameter(title: "车辆")
    var ownerID: String

    init() {
        action = ZeehoWidgetCommand.horn.rawValue
        ownerID = ""
    }

    init(command: ZeehoWidgetCommand, ownerID: String) {
        action = command.rawValue
        self.ownerID = ownerID
    }

    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let command = ZeehoWidgetCommand(rawValue: action),
              let owner = try? SystemSnapshotStore.currentOwner(),
              ownerID == owner.accountVINHash + "." + owner.scopeID else {
            return .result(dialog: IntentDialog("车辆状态已变化，请刷新小组件后重试。"))
        }
        guard ZeehoWidgetCommandMailbox.post(command.rawValue, ownerID: ownerID) else {
            return .result(dialog: IntentDialog("命令未能安全排队，请返回面板后重试。"))
        }
        // 仅刷新展示；邮箱排队不是已确认，也不是车辆已执行。
        for kind in ZeehoWidgetKind.all {
            WidgetCenter.shared.reloadTimelines(ofKind: kind)
        }
        // 明确提示尚未执行，后续必须由宿主确认 UI 处理。
        return .result(dialog: IntentDialog("请在面板中确认车辆控制；尚未执行。"))
    }
}

/// 小组件刷新 intent：点「刷新」时扩展自己拉一次车况（不再只是重读旧快照）。
///
/// 旧版这里只调 `WidgetCenter.reloadTimelines`，等于「把同一份旧数据再渲染一遍」，
/// 用户点了没有任何变化——而且 `RefreshPill` 当时是个纯 `Text`，连点都点不动。
/// 现在按官方 `ZHWidgetExtension` 的做法：intent 里真的发请求（`WidgetDataSource.load(force:)`），
/// 落缓存后再让系统重读时间线。失败时保留最后已知值，只把原因记进诊断。
@available(iOS 17.0, *)
struct ZeehoWidgetRefreshIntent: AppIntent {
    static var title: LocalizedStringResource = "刷新车况"
    static var description = IntentDescription("立刻重新查询一次车辆状态并更新小组件。")
    static var openAppWhenRun: Bool = false

    init() {}

    func perform() async throws -> some IntentResult {
        // 必须在 perform 返回之前 await 完：返回后系统就会重建时间线，
        // 没写完缓存等于这次刷新白点。
        _ = await WidgetDataSource.load(at: Date(), force: true)
        for kind in ZeehoWidgetKind.all {
            WidgetCenter.shared.reloadTimelines(ofKind: kind)
        }
        return .result()
    }
}

// MARK: - 按钮视图

/// 车控按钮：用 `Button(intent:)` 触发上面的 intent。
/// 深浅色跟随卡片；当前动作统一使用 soft 按钮配色。
/// `Button(intent:)` 是 iOS 17.0+，低系统由调用点降级。
@available(iOS 17.0, *)
struct ZeehoWidgetCommandButton: View {
    let command: ZeehoWidgetCommand
    let fontSize: CGFloat
    let colors: WidgetPalette.Colors
    /// 当前快照对应的匿名 owner id；扩展按它核对，避免跨车投递。
    var ownerID: String = ""

    var body: some View {
        Button(intent: ZeehoWidgetCommandIntent(command: command, ownerID: ownerID)) {
            Text(command.title)
                .font(.system(size: fontSize))
                .foregroundColor(command.isPrimary ? colors.btnPrimaryText : colors.text)
                .lineLimit(1)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(RoundedRectangle(cornerRadius: WidgetMetrics.buttonCorner, style: .continuous)
                    .fill(command.isPrimary ? colors.btnPrimaryBg : colors.btnSoftBg))
        }
        .buttonStyle(.plain)
    }
}
