import Foundation
import SwiftUI
import WidgetKit
import AppIntents
import ZeehoSystemShared

// 小组件三档布局：systemSmall ← Android 2×2、systemMedium ← 4×2、systemLarge ← 4×4。
// 尺寸、字号、间距、色值全部按 Android 规格书 1:1 搬运（见 WidgetStyle.swift）。
// 所有状态分支严格对齐 BaseWidget：未知就整块收起，绝不补 0 或拿旧值顶替。

struct ZeehoVehicleEntry: TimelineEntry {
    let date: Date
    let snapshot: SystemSnapshot?
    let requiresRefresh: Bool
    var showName = true
    var showTime = true
    /// 深浅色：-1 跟随系统、0 浅色、1 深色（与 Android widget_dark 同语义）。
    var darkMode: Int = -1
    /// 4×4 六格统计；空数组表示用大号默认顺序。
    var stats: [WidgetStatField] = []
    /// 4×2 两格统计；与大号各存一份，空数组表示用中号默认顺序。
    var mediumStats: [WidgetStatField] = []
    var chargingStats: [WidgetStatField] = []
    var mediumChargingStats: [WidgetStatField] = []
    /// 原生编辑面板里「隐藏统计」开关；true 时 4×4/4×2 的统计块整块不占位。
    var statsHidden = false
    var design = SystemWidgetDesign()
    /// 这一帧的数据来源（诊断用，也决定「打开面板同步」那句提示要不要出现）。
    var origin: WidgetDataSourceResult.Origin = .snapshot
    var requestID = ""
    var diagnosticReason = ""
    /// Secret-free proof of the independent-refresh grant that produced this entry.
    var authorizationProof: String? = nil

    var presentation: WidgetVehiclePresentation {
        // 过期标记以真实来源时间为准，各展示字段按同一窗口独立判断。
        var value = WidgetVehiclePresentation(snapshot: snapshot, date: date, requiresRefresh: requiresRefresh)
        value.keepsLastKnown = true
        value.freshWindow = WidgetRefreshPolicy.displayMaxAgeSeconds
        return value
    }

    /// 数字与进度条始终使用同一个可见值。
    var visibleSOC: Double? {
        snapshot?.vehicle?.visibleSOCPercent(at: date, maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds)
    }

    /// 解析实际生效的深浅色。
    func isDark(_ environment: ColorScheme) -> Bool {
        switch darkMode {
        case 0: return false
        case 1: return true
        default: return environment == .dark
        }
    }

    /// 该档位实际使用的统计指标：4×2 只读中号列表、4×4 只读大号列表，空则用该档默认。
    func statFields(for family: WidgetFamily) -> [WidgetStatField] {
        // 按这一帧的时间选择，避免充电状态过期后仍沿用充电布局。
        let charging = snapshot?.vehicle?.visibleCharging(at: date, maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds) == true
        let configured: [WidgetStatField]
        let defaults: [WidgetStatField]
        switch family {
        case .systemLarge:
            configured = charging && !chargingStats.isEmpty ? chargingStats : stats
            defaults = WidgetStatField.defaultLarge
        case .systemMedium:
            configured = charging && !mediumChargingStats.isEmpty ? mediumChargingStats : mediumStats
            defaults = WidgetStatField.defaultMedium
        default: return []
        }
        let resolved = configured.filter { WidgetStatField.selectable.contains($0) }
        var result: [WidgetStatField] = []
        for field in resolved where !result.contains(field) { result.append(field) }
        for field in defaults where result.count < defaults.count && !result.contains(field) { result.append(field) }
        return Array(result.prefix(defaults.count))
    }
}

// MARK: - 车况读取
//
// 数据来源优先级见 Shared/WidgetDataSource：「扩展自己拉 → 自己的缓存 → 宿主快照」。
// 前两条对应官方 `ZHWidgetExtension` 的做法（扩展自带网络层，不依赖宿主存活），
// 第三条保留原有兜底，未授权后台凭据/弱网时行为不变。

/// 网络、读盘和兜底先到先交付；最终 completion 统一复核身份，不能交付撤权前捕获的快照。
private final class WidgetCompletionGate<Value> {
    private let lock = NSLock()
    private var completion: ((Value) -> Void)?
    private var fallback: DispatchWorkItem?
    private var fallbackDeadline: DispatchTime?

    init(completion: @escaping (Value) -> Void) {
        self.completion = completion
    }

    @discardableResult
    func finish(_ value: Value) -> Bool {
        lock.lock()
        let callback = completion
        completion = nil
        let fallback = self.fallback
        self.fallback = nil
        fallbackDeadline = nil
        lock.unlock()
        fallback?.cancel()
        callback?(value)
        return callback != nil
    }

    func scheduleFallback(seconds: Double, value: Value) {
        // item 强持有 gate，独立于可能卡住的网络/读盘任务，交付后取消并释放。
        let item = DispatchWorkItem { _ = self.finish(value) }
        let requestedDeadline = DispatchTime.now() + seconds
        lock.lock()
        let armed = completion != nil
        // 读盘结束后可更新兜底值、收紧期限，但不能把首次武装的绝对期限往后推。
        let deadline = min(fallbackDeadline ?? requestedDeadline, requestedDeadline)
        let previous = fallback
        if armed {
            fallback = item
            fallbackDeadline = deadline
        }
        lock.unlock()
        // 重新武装（例如旧快照宽限）时必须撤掉上一个计时器，避免它晚到后仍持有 gate。
        previous?.cancel()
        guard armed else { return }
        DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: deadline, execute: item)
    }
}

struct ZeehoVehicleProvider: TimelineProvider {
    private static let refreshInterval = WidgetRefreshPolicy.timelineIntervalSeconds

    func placeholder(in context: Context) -> ZeehoVehicleEntry {
        ZeehoVehicleEntry(date: Date(), snapshot: nil, requiresRefresh: false)
    }

    func getSnapshot(in context: Context, completion: @escaping (ZeehoVehicleEntry) -> Void) {
        let start = ProcessInfo.processInfo.systemUptime
        let requestID = UUID().uuidString
        let family = String(describing: context.family)
        let gate = WidgetCompletionGate<ZeehoVehicleEntry> { candidate in
            let entry = ZeehoWidgetReader.validatedForDelivery(candidate)
            completion(entry)
            if entry.diagnosticReason == "snapshot_deadline" {
                WidgetDiagnostics.record(.fallback, reason: entry.diagnosticReason, requestID: requestID,
                                         family: family, elapsedMs: Self.elapsed(start))
            }
            WidgetDiagnostics.record(.snapshot, snapshot: entry.snapshot, origin: entry.origin.rawValue,
                reason: entry.diagnosticReason, requestID: requestID, family: family, elapsedMs: Self.elapsed(start))
        }
        var empty = ZeehoVehicleEntry(date: Date(), snapshot: nil, requiresRefresh: false)
        empty.requestID = requestID
        empty.diagnosticReason = "snapshot_deadline"
        gate.scheduleFallback(seconds: 1, value: empty)
        WidgetDiagnostics.record(.snapshotStarted, reason: context.isPreview ? "gallery" : "system",
                                 requestID: requestID, family: family)
        DispatchQueue.global(qos: .userInitiated).async {
            WidgetDiagnostics.record(.localReadStarted, requestID: requestID, family: family)
            var entry = ZeehoWidgetReader.read(at: Date())
            entry.requestID = requestID
            WidgetDiagnostics.record(.localReadFinished, snapshot: entry.snapshot, origin: entry.origin.rawValue,
                reason: entry.diagnosticReason, requestID: requestID, family: family, elapsedMs: Self.elapsed(start))
            gate.finish(entry)
        }
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<ZeehoVehicleEntry>) -> Void) {
        let now = Date()
        let start = ProcessInfo.processInfo.systemUptime
        let requestID = UUID().uuidString
        let family = String(describing: context.family)
        let refreshConfiguration = ZeehoWidgetReader.refreshConfiguration()
        var empty = ZeehoVehicleEntry(date: now, snapshot: nil, requiresRefresh: false)
        empty.requestID = requestID
        empty.diagnosticReason = "timeline_deadline"
        let gate = WidgetCompletionGate<Timeline<ZeehoVehicleEntry>> { candidate in
            let checked = candidate.entries.map { ZeehoWidgetReader.validatedForDelivery($0) }
            let timeline: Timeline<ZeehoVehicleEntry>
            if checked.contains(where: { $0.diagnosticReason == "stale_authorization" }) {
                timeline = Timeline(entries: checked, policy: .after(Date().addingTimeInterval(60)))
            } else { timeline = candidate }
            completion(timeline)
            if let entry = timeline.entries.first {
                if entry.diagnosticReason == "timeline_deadline" {
                    WidgetDiagnostics.record(.fallback, reason: entry.diagnosticReason, requestID: requestID,
                                             family: family, elapsedMs: Self.elapsed(start))
                }
                WidgetDiagnostics.record(.timelineReady, snapshot: entry.snapshot, origin: entry.origin.rawValue,
                    reason: entry.diagnosticReason, requestID: requestID, family: family, elapsedMs: Self.elapsed(start))
            }
        }
        // 先武装纯内存兜底，再开始诊断、共享容器和网络操作；无数据也交付可读提示。
        // 兜底窗口对齐扩展自取的超时（WidgetVehicleClient 请求 10s）留 2s 余量：
        // 旧值 3.5s 会把还在路上的 live 结果整轮丢掉，等于没等网络。
        gate.scheduleFallback(seconds: 12, value: Self.timeline(entry: empty, now: now))
        WidgetDiagnostics.record(.timelineStarted, requestID: requestID, family: family)
        DispatchQueue.global(qos: .userInitiated).async {
            WidgetDiagnostics.record(.localReadStarted, requestID: requestID, family: family)
            var local = ZeehoWidgetReader.read(at: Date())
            local.requestID = requestID
            WidgetDiagnostics.record(.localReadFinished, snapshot: local.snapshot, origin: local.origin.rawValue,
                reason: local.diagnosticReason, requestID: requestID, family: family, elapsedMs: Self.elapsed(start))
            if let snapshot = local.snapshot, snapshot.vehicle != nil {
                // 快照够新：立即交付，省掉一次网络等待。
                // 快照偏旧：给自取留一个短窗口，取不到再回落这份旧值；
                // 否则「扩展自己拉」会被旧快照永远抢在前面，等于没有生效。
                if Self.isFreshLocalSnapshot(snapshot, at: Date()) {
                    gate.finish(Self.timeline(entry: local, now: Date()))
                } else {
                    gate.scheduleFallback(seconds: WidgetRefreshPolicy.staleSnapshotGraceSeconds,
                                          value: Self.timeline(entry: local, now: Date()))
                }
            }
        }
        if refreshConfiguration.enabled {
            Task {
                WidgetDiagnostics.record(.fetchStarted, requestID: requestID, family: family)
            let result = await WidgetDataSource.load(at: Date())
            WidgetDiagnostics.record(.fetchFinished, snapshot: result.snapshot, origin: result.origin.rawValue,
                reason: result.reason, requestID: requestID, family: family, elapsedMs: Self.elapsed(start))
            var entry = ZeehoWidgetReader.entry(result, at: Date())
            entry.requestID = requestID
            gate.finish(Self.timeline(entry: entry, now: Date()))
            // 参考实现（jihe-drive-ios）的「写回后催更」：扩展自取到新数据时，
            // 若本地快照路径已先交付，新值只能等下一轮 timeline 才能显示；
            // 主动请求一次 reload 让刚写盘的数据立刻被读出来。
            // 只有 live 需要催：cache 命中就是刚写过的同一份数据，snapshot/none
            // 没有新内容，都不催，避免 reload → getTimeline → load 的自我循环。
                if result.origin == .live { Self.requestPostFetchReload() }
            }
        }
    }

    /// 自取成功后的一次性催更；多个 family 并发 getTimeline 时按 5 秒节流只发一次。
    private static let reloadGate = NSLock()
    private static var lastLiveReload: TimeInterval = 0
    private static func requestPostFetchReload() {
        reloadGate.lock()
        let now = ProcessInfo.processInfo.systemUptime
        let allowed = now - lastLiveReload >= 5
        if allowed { lastLiveReload = now }
        reloadGate.unlock()
        guard allowed else { return }
        WidgetCenter.shared.reloadTimelines(ofKind: ZeehoWidgetKind.vehicle)
    }

    private static func elapsed(_ start: TimeInterval) -> Int64 {
        Int64(max(0, ProcessInfo.processInfo.systemUptime - start) * 1000)
    }

    /// 每台车固定 0–59 秒抖动：同一 owner 每次都算同一个值，
    /// 既不改变可预期性，也避免多台设备在同一秒一起请求接口。
    private static func jitter(_ seed: String?) -> TimeInterval {
        guard let seed = seed, !seed.isEmpty else { return 0 }
        let value = seed.unicodeScalars.reduce(0) { ($0 &* 31 &+ Int($1.value)) & 0xFFFF_FFFF }
        return TimeInterval(value % 60)
    }

    /// 包装、统计或其他展示更新不能让旧电量/充电状态抢先于本轮自取结果。
    static func isFreshLocalSnapshot(_ snapshot: SystemSnapshot, at date: Date) -> Bool {
        guard let source = WidgetVehiclePresentation(snapshot: snapshot, date: date).updatedAt else { return false }
        let age = date.timeIntervalSince1970 - Double(source) / 1000
        return age <= WidgetRefreshPolicy.freshSnapshotSeconds
    }

    static func timeline(entry: ZeehoVehicleEntry, now: Date) -> Timeline<ZeehoVehicleEntry> {
        let refresh = ZeehoWidgetReader.refreshConfiguration()
        let interval = refresh.isValid ? TimeInterval(refresh.intervalSeconds) : refreshInterval
        let refreshAfter = now.addingTimeInterval(interval + Self.jitter(entry.snapshot?.owner.accountVINHash))
        var entries = [entry]
        if let snapshot = entry.snapshot, let vehicle = snapshot.vehicle {
            // 系统可能推迟或停用刷新。预排各来源的过期帧，无需再联网才能撤掉过期值。
            let source = entry.presentation.updatedAt
            let times = [source, vehicle.socUpdatedAt, vehicle.chargingUpdatedAt, vehicle.statsUpdatedAt]
            for time in Set(times.compactMap { $0 }).sorted() {
                let deadline = Date(timeIntervalSince1970: Double(time) / 1000)
                    .addingTimeInterval(WidgetRefreshPolicy.displayMaxAgeSeconds)
                guard deadline > now else { continue }
                let stale = !SystemSnapshotFreshness.isFresh(source, at: deadline,
                    maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds)
                entries.append(ZeehoVehicleEntry(date: deadline, snapshot: snapshot, requiresRefresh: stale,
                    showName: entry.showName, showTime: entry.showTime, darkMode: entry.darkMode,
                    stats: entry.stats, mediumStats: entry.mediumStats,
                    chargingStats: entry.chargingStats, mediumChargingStats: entry.mediumChargingStats,
                    statsHidden: entry.statsHidden, design: entry.design,
                    origin: entry.origin, authorizationProof: entry.authorizationProof))
            }
        }
        // 这是刷新请求，不是系统保证；扩展自取到新数据时会另外请求一次 reload
        // （见 getTimeline 的 requestPostFetchReload），这里不做周期性催更。
        return refresh.enabled ? Timeline(entries: entries, policy: .after(refreshAfter))
            : Timeline(entries: entries, policy: .never)
    }
}

/// 共享层的读取入口：StaticConfiguration 与 AppIntentConfiguration 共用。
enum ZeehoWidgetReader {
    /// Every completion path, including an already captured fallback, passes this final guard.
    static func validatedForDelivery(_ entry: ZeehoVehicleEntry) -> ZeehoVehicleEntry {
        guard let snapshot = entry.snapshot else { return entry }
        let owner = try? SystemSnapshotStore.currentOwner()
        let independent = entry.origin == .live || entry.origin == .cache
        let credential = independent ? WidgetCredentialStore.read() : nil
        if let owner = owner, owner == snapshot.owner,
           (try? snapshot.validated(expectedOwner: owner)) != nil,
           !independent || (entry.authorizationProof != nil
               && credential?.deliveryProof == entry.authorizationProof
               && credential?.ownerID == owner.ownerIdentifierString),
           (try? SystemSnapshotStore.currentOwner()) == owner { return entry }
        var empty = ZeehoVehicleEntry(date: entry.date, snapshot: nil, requiresRefresh: false)
        empty.requestID = entry.requestID
        empty.diagnosticReason = "stale_authorization"
        return empty
    }
    /// Shared owner-bound timeline policy. The default enables scheduling only;
    /// independent network access still requires an explicitly approved WidgetCredential.
    static func refreshConfiguration() -> SystemWidgetRefreshConfiguration {
        do {
            guard let owner = try SystemSnapshotStore.currentOwner() else { return .defaultConfiguration }
            return try SystemSnapshotStore.widgetRefreshConfiguration(expectedOwner: owner)
        } catch {
            return .defaultConfiguration
        }
    }

    /// 同步读（只用于图库预览）：只走快照/缓存，不联网。
    static func read(at date: Date, vehicleID: String? = nil, showName: Bool? = nil,
                     showTime: Bool? = nil) -> ZeehoVehicleEntry {
        if vehicleID == nil || vehicleID?.isEmpty == true {
            return entry(WidgetDataSource.loadLocal(at: date), at: date,
                         showName: showName, showTime: showTime)
        }
        return makeEntry(snapshot: readSnapshot(at: date, vehicleID: vehicleID),
                         origin: .snapshot, at: date, showName: showName, showTime: showTime)
    }

    /// 把取数结果组装成 entry（Provider 用）。
    static func entry(_ result: WidgetDataSourceResult, at date: Date,
                      showName: Bool? = nil, showTime: Bool? = nil) -> ZeehoVehicleEntry {
        var value = makeEntry(snapshot: result.snapshot, origin: result.origin, at: date,
                              showName: showName, showTime: showTime)
        value.diagnosticReason = result.reason
        value.authorizationProof = result.authorizationProof
        return value
    }

    private static func makeEntry(snapshot: SystemSnapshot?, origin: WidgetDataSourceResult.Origin,
                                 at date: Date, showName: Bool?, showTime: Bool?) -> ZeehoVehicleEntry {
        // 显示开关只是装饰：配置文件坏了也必须照样显示车况，不能连带吞掉快照。
        let owner = try? SystemSnapshotStore.currentOwner()
        let settings = owner.flatMap { try? SystemSnapshotStore.widgetSettings(expectedOwner: $0) }
        let currentSnapshot: SystemSnapshot?
        if let owner = owner, let value = snapshot, value.owner == owner { currentSnapshot = value }
        else { currentSnapshot = nil }
        let projected = SystemSnapshotStore.applyingDualDisplay(currentSnapshot)
        return ZeehoVehicleEntry(date: date, snapshot: projected, requiresRefresh: false,
            showName: showName ?? settings?.showName ?? true,
            showTime: showTime ?? settings?.showTime ?? true,
            darkMode: settings?.darkMode ?? -1,
            stats: settings?.stats ?? [], mediumStats: settings?.mediumStats ?? [],
            chargingStats: settings?.chargingStats ?? [], mediumChargingStats: settings?.mediumChargingStats ?? [],
            statsHidden: settings?.statsHidden ?? false, design: settings?.design ?? SystemWidgetDesign(), origin: origin)
    }

    private static func readSnapshot(at date: Date, vehicleID: String?) -> SystemSnapshot? {
        guard SystemSnapshotStore.isAvailable() else { return nil }
        do {
            // 指定了具体车辆就按匿名 id 精确定位；缺快照如实为空，绝不回退当前车。
            if let vehicleID = vehicleID, !vehicleID.isEmpty {
                return try SystemSnapshotStore.readVehicle(identifier: vehicleID, now: date)
            }
            // iOS 端默认只显示「主页当前选中车辆」：不读 widget-settings 里的旧选车记录。
            // 主 App 切换车辆时会把 active-owner.json 一起换掉，这里自然跟着变。
            return try SystemSnapshotStore.readCurrent(now: date)
        } catch {
            // 未声明/未获准的组、缺文件、坏 JSON、版本和 owner 不符统一 fail closed。
            return nil
        }
    }
}

// MARK: - 共用小组件元件

/// 锁车/坐垫胶囊（Android widget_pill：全圆角、左右 padding 6dp）。
private struct StatePill: View {
    let text: String
    let colors: WidgetPalette.Colors
    let fontSize: CGFloat

    var body: some View {
        Text(text)
            .font(.system(size: fontSize))
            .foregroundColor(colors.text)
            .lineLimit(1)
            .padding(.horizontal, WidgetMetrics.pillPadH)
            .frame(maxHeight: .infinity)
            .background(Capsule().fill(colors.btnSoftBg))
    }
}

/// 电量进度条（Android ProgressBar：轨道 line、填充 accent、圆角 20dp）。
private struct SOCProgress: View {
    let percent: Double?
    let height: CGFloat
    let colors: WidgetPalette.Colors

    var body: some View {
        // 电量未知时整条消失（Android w_progress GONE），不是画一条 0% 的空轨。
        if let percent = percent {
            GeometryReader { proxy in
                ZStack(alignment: .leading) {
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .fill(colors.line)
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .fill(colors.accent)
                        .frame(width: max(0, min(1, percent / 100)) * proxy.size.width)
                }
            }
            .frame(height: height)
        }
    }
}

/// 刷新按钮（Android w_refresh：accent 文字、widget_btn 底、14dp 圆角）。
///
/// **iOS 17+ 才是真按钮**：`Button(intent:)` 让点击在扩展进程里真的发请求，
/// 系统随后重建时间线。之前这里只是个 `Text` —— 长得像按钮但点不动
/// （`ZeehoWidgetRefreshIntent` 全仓零引用，属于死控件）。
///
/// **iOS 15.4~16.x 降级为纯装饰**：那两代没有 `Button(intent:)`，壳也没有注册
/// 自定义 URL scheme（`Link` 无处可跳）。这里刻意不画假按钮、也不假装能点：
/// 低系统的刷新只能靠系统自己排时间线，用户长按进 App 同步。
private struct RefreshPill: View {
    let text: String
    let width: CGFloat
    let fontSize: CGFloat
    let colors: WidgetPalette.Colors

    var body: some View {
        if #available(iOS 17.0, *) {
            Button(intent: ZeehoWidgetRefreshIntent()) {
                label
            }
            .buttonStyle(.plain)
        } else {
            label
        }
    }

    private var label: some View {
        Text(text)
            .font(.system(size: fontSize))
            .foregroundColor(colors.accent)
            .lineLimit(1)
            .frame(width: width)
            .frame(maxHeight: .infinity)
            .background(RoundedRectangle(cornerRadius: WidgetMetrics.refreshCorner, style: .continuous)
                .fill(colors.btnSoftBg))
    }
}

// MARK: - 主视图

struct ZeehoVehicleWidgetView: View {
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var colorScheme
    let entry: ZeehoVehicleEntry

    init(entry: ZeehoVehicleEntry) {
        self.entry = entry
        WidgetDiagnostics.record(.viewBuilt, snapshot: entry.snapshot, origin: entry.origin.rawValue,
                                 reason: entry.diagnosticReason, requestID: entry.requestID)
    }

    private var presentation: WidgetVehiclePresentation { entry.presentation }
    private var colors: WidgetPalette.Colors {
        WidgetPalette.colors(dark: entry.isDark(colorScheme), accent: entry.design.accent,
            charging: entry.snapshot?.vehicle?.visibleCharging(at: entry.date,
                maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds) == true, systemInk: false)
    }

    @ViewBuilder
    private func styleName(font: Font) -> some View {
        if entry.showName { Text(presentation.name).font(font).lineLimit(1) }
    }

    @ViewBuilder
    private var styleUpdated: some View {
        if entry.showTime {
            Text(WidgetStatusText.updated(presentation.updatedAt, stale: presentation.isStale, now: entry.date))
                .font(.caption2).foregroundColor(colors.muted).lineLimit(1).minimumScaleFactor(0.65)
        }
    }

    var body: some View {
        Group {
            if entry.design.lockPrivacy {
                privacy
            } else if presentation.vehicle == nil {
                unavailable
            } else {
                familyContent
            }
        }
        .privacySensitive()
        .modifier(WidgetSurface(colors: colors))
    }

    @ViewBuilder
    private var familyContent: some View {
        switch family {
        case .systemMedium: medium
        case .systemLarge: large
        default:
            if #available(iOS 16.0, *) { accessoryContent } else { small }
        }
    }

    @ViewBuilder
    private var privacy: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label(WidgetStrings.title, systemImage: "lock.shield.fill")
                .font(.caption).foregroundColor(colors.muted)
            Text(WidgetStrings.privacy)
                .font(.headline).foregroundColor(colors.text)
            Text(WidgetStrings.localized("解锁后在应用中查看车况。", "Unlock in the app to view vehicle readings."))
                .font(.caption).foregroundColor(colors.muted)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    @available(iOS 16.0, *)
    @ViewBuilder
    private var accessoryContent: some View {
        switch family {
        case .accessoryCircular: accessoryCircular
        case .accessoryInline: accessoryInline
        case .accessoryRectangular: accessoryRectangular
        default: small
        }
    }

    @available(iOS 16.0, *)
    @ViewBuilder
    private func accent<V: View>(_ content: V) -> some View {
        if #available(iOS 17.0, *) {
            content.widgetAccentable()
        } else {
            content
        }
    }

    @available(iOS 16.0, *)
    private var accessoryCircular: some View {
        let soc = entry.visibleSOC
        let ring = ZStack {
            Circle().stroke(colors.line, lineWidth: 3)
            if let soc = soc {
                Circle().trim(from: 0, to: CGFloat(max(0, min(100, soc)) / 100))
                    .stroke(colors.accent, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                    .rotationEffect(.degrees(-90))
            }
            VStack(spacing: 0) {
                Text(WidgetStatusText.soc(soc)).font(.system(size: 17, weight: .bold, design: .rounded).monospacedDigit())
                Text("% \(WidgetStrings.soc)").font(.caption2).lineLimit(1).minimumScaleFactor(0.6)
            }
        }
        return accent(ring)
            .privacySensitive()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(WidgetStrings.soc))
        .accessibilityValue(Text(WidgetValueText.percent(soc)))
    }

    @available(iOS 16.0, *)
    private var accessoryInline: some View {
        return HStack(spacing: 3) {
            if entry.showName { Text(presentation.name) }
            Text("\(presentation.socLabel) · \(presentation.rangeLabel)")
            if entry.showTime { styleUpdated }
        }
        .lineLimit(1).minimumScaleFactor(0.65)
        .privacySensitive()
        .accessibilityElement(children: .combine)
    }

    @available(iOS 16.0, *)
    private var accessoryRectangular: some View {
        let vehicle = presentation.vehicle
        let online = WidgetStatusText.onlineStatus(vehicle: vehicle, date: entry.date)
        return VStack(alignment: .leading, spacing: 3) {
            HStack(spacing: 4) {
                accent(Image(systemName: WidgetValueText.batterySymbol(soc: entry.visibleSOC, charging: presentation.charging)))
                if entry.showName { Text(presentation.name).font(.caption.weight(.semibold)).lineLimit(1) }
                Spacer(minLength: 2)
                if entry.showTime { styleUpdated }
                Text(online.text).font(.caption2).lineLimit(1)
            }
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text("\(WidgetStatusText.soc(entry.visibleSOC))%")
                    .font(.system(size: 20, weight: .bold, design: .rounded).monospacedDigit())
                if let range = vehicle?.visibleRange(at: entry.date) {
                    Text(String(format: "%.0f km", range)).font(.caption.monospacedDigit())
                } else {
                    Text(WidgetStrings.rangeMissing).font(.caption)
                }
                Spacer(minLength: 0)
            }
            if let goal = entry.design.targetKm, let range = vehicle?.visibleRange(at: entry.date),
               let difference = entry.design.difference(rangeKm: range) {
                DepartureRail(rangeKm: range, targetKm: goal, difference: difference, tint: colors.accent, compact: true)
            }
        }
        .lineLimit(1).minimumScaleFactor(0.72)
        .privacySensitive()
        .accessibilityElement(children: .combine)
    }

    private var unavailable: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label(WidgetStrings.title, systemImage: "car.fill")
                .font(.caption)
                .foregroundColor(colors.muted)
            Text(WidgetStrings.unavailable)
                .font(.headline)
                .foregroundColor(colors.text)
            Text(family == .systemSmall ? WidgetStrings.unavailableShort : WidgetStrings.unavailableHint)
                .font(.caption)
                .foregroundColor(colors.muted)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    // MARK: systemSmall ← Android 2×2（140×140，pad 14）
    //
    // header 14 / hero 弹性 / charge 16 / controls 24 + marginTop 4

    @ViewBuilder
    private var small: some View {
        switch entry.design.smallStyle {
        case "line": lineSmall
        case "digital": digitalSmall
        case "controls": controlsSmall
        default: garageSmall
        }
    }

    @ViewBuilder
    private func departureLine(compact: Bool) -> some View {
        if let goal = entry.design.targetKm, let range = presentation.vehicle?.visibleRange(at: entry.date),
           let difference = entry.design.difference(rangeKm: range) {
            DepartureRail(rangeKm: range, targetKm: goal, difference: difference, tint: colors.accent, compact: compact)
        } else {
            Label(WidgetStrings.comparisonPaused, systemImage: "arrow.left.and.right")
                .font(compact ? .caption2 : .caption)
                .foregroundColor(colors.muted)
                .lineLimit(1)
        }
    }

    private var lineSmall: some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack {
                styleName(font: .caption.weight(.semibold))
                Spacer(minLength: 4)
                if entry.showTime { styleUpdated }
                else { Text(WidgetStrings.localized("出发线", "Departure")).font(.caption2).foregroundColor(colors.muted) }
            }
            HStack(alignment: .firstTextBaseline) {
                Text("\(WidgetStatusText.soc(entry.visibleSOC))%")
                    .font(.system(size: 32, weight: .bold, design: .rounded).monospacedDigit())
                    .foregroundColor(colors.text)
                Spacer(minLength: 4)
                Text(presentation.rangeLabel)
                    .font(.caption.monospacedDigit()).foregroundColor(colors.muted)
            }
            departureLine(compact: true)
            chargeLine(fontSize: 11)
            Spacer(minLength: 0)
        }
    }

    private var digitalSmall: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                styleName(font: .caption.weight(.semibold))
                Spacer(minLength: 4)
                if entry.showTime { styleUpdated }
                else { Label(WidgetStrings.localized("数字仪表", "DIGITAL"), systemImage: WidgetValueText.batterySymbol(soc: entry.visibleSOC, charging: presentation.charging)).font(.caption2).lineLimit(1) }
            }
            Text("\(WidgetStatusText.soc(entry.visibleSOC))%")
                .font(.system(size: 38, weight: .heavy, design: .monospaced)).foregroundColor(colors.accent)
                .minimumScaleFactor(0.65)
            HStack {
                Text(WidgetStrings.soc.uppercased()).font(.caption2).foregroundColor(colors.muted)
                Spacer(minLength: 3)
                Text(presentation.rangeLabel)
                    .font(.caption2.monospacedDigit()).foregroundColor(colors.text)
            }
            chargeLine(fontSize: 10)
            Spacer(minLength: 0)
        }
    }

    private var controlsSmall: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                styleName(font: .caption.weight(.semibold))
                Spacer(minLength: 3)
                styleUpdated
                Image(systemName: WidgetValueText.batterySymbol(soc: entry.visibleSOC, charging: presentation.charging)).foregroundColor(colors.accent)
            }
            HStack(alignment: .firstTextBaseline) {
                Text("\(WidgetStatusText.soc(entry.visibleSOC))%")
                    .font(.title2.weight(.bold).monospacedDigit())
                Spacer(minLength: 3)
                Text(WidgetValueText.charging(presentation.charging)).font(.caption2).foregroundColor(colors.muted)
            }
            controlRow(height: 30, fontSize: 10)
            Text(WidgetStrings.localized("控件需确认", "Controls ask for confirmation")).font(.caption2).foregroundColor(colors.muted).lineLimit(1)
        }
    }

    private var lineMedium: some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack {
                styleName(font: .headline.weight(.semibold))
                Spacer(minLength: 4)
                VStack(alignment: .trailing, spacing: 2) { chargeLine(fontSize: 11); styleUpdated }
            }
            HStack(alignment: .center, spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(WidgetStrings.soc).font(.caption).foregroundColor(colors.muted)
                    Text("\(WidgetStatusText.soc(entry.visibleSOC))%")
                        .font(.system(size: 30, weight: .bold, design: .rounded).monospacedDigit())
                }
                departureLine(compact: true).frame(maxWidth: .infinity, alignment: .leading)
                Text(presentation.vehicle?.visibleRange(at: entry.date).map { String(format: "%.0f km", $0) } ?? WidgetStrings.rangeMissing)
                    .font(.headline.monospacedDigit()).foregroundColor(colors.text)
            }
            SOCProgress(percent: entry.visibleSOC, height: 5, colors: colors)
            Spacer(minLength: 0)
        }
    }

    private var digitalMedium: some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack {
                styleName(font: .caption.weight(.semibold))
                Spacer(minLength: 4)
                VStack(alignment: .trailing, spacing: 2) {
                    Text(WidgetStrings.localized("数字仪表", "DIGITAL")).font(.caption2.monospaced()).foregroundColor(colors.muted)
                    styleUpdated
                }
            }
            HStack(alignment: .firstTextBaseline) {
                Text("\(WidgetStatusText.soc(entry.visibleSOC))%")
                    .font(.system(size: 38, weight: .heavy, design: .monospaced)).foregroundColor(colors.accent)
                Spacer(minLength: 8)
                VStack(alignment: .trailing, spacing: 1) {
                    Text(WidgetStrings.localized("剩余续航", "RANGE")).font(.caption2).foregroundColor(colors.muted)
                    Text(presentation.vehicle?.visibleRange(at: entry.date).map { String(format: "%.0f km", $0) } ?? WidgetStrings.rangeMissing)
                        .font(.headline.monospacedDigit())
                }
            }
            SOCProgress(percent: entry.visibleSOC, height: 6, colors: colors)
            chargeLine(fontSize: 11)
        }
    }

    private var controlsMedium: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                styleName(font: .headline.weight(.semibold))
                Spacer(minLength: 4)
                Text("\(WidgetStatusText.soc(entry.visibleSOC))% \(WidgetStrings.soc)").font(.headline.monospacedDigit())
            }
            HStack(spacing: 10) {
                Text(presentation.vehicle?.visibleRange(at: entry.date).map { String(format: "%.0f km", $0) } ?? WidgetStrings.rangeMissing)
                    .font(.subheadline.monospacedDigit()).foregroundColor(colors.muted)
                chargeLine(fontSize: 11)
                styleUpdated
                Spacer(minLength: 0)
            }
            controlRow(height: 34, fontSize: 11)
        }
    }

    private var lineLarge: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                styleName(font: .headline.weight(.semibold))
                Spacer(minLength: 4)
                VStack(alignment: .trailing, spacing: 2) { chargeLine(fontSize: 12); styleUpdated }
            }
            HStack(alignment: .top, spacing: 18) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(WidgetStrings.soc).font(.caption).foregroundColor(colors.muted)
                    Text("\(WidgetStatusText.soc(entry.visibleSOC))%")
                        .font(.system(size: 48, weight: .bold, design: .rounded).monospacedDigit())
                    Text(presentation.vehicle?.visibleRange(at: entry.date).map { String(format: "%.0f km", $0) } ?? WidgetStrings.rangeMissing)
                        .font(.headline.monospacedDigit()).foregroundColor(colors.muted)
                }.frame(minWidth: 95, alignment: .leading)
                departureLine(compact: false).frame(maxWidth: .infinity, alignment: .leading)
            }
            SOCProgress(percent: entry.visibleSOC, height: 7, colors: colors)
            if !presentation.ownerID.isEmpty { vehicleArt(ownerID: presentation.ownerID, leading: 0).frame(height: 50) }
            Spacer(minLength: 0)
        }
    }

    private var digitalLarge: some View {
        VStack(alignment: .leading, spacing: 9) {
            HStack {
                styleName(font: .headline.weight(.semibold))
                Spacer(minLength: 4)
                VStack(alignment: .trailing, spacing: 2) {
                    Text(WidgetStrings.localized("状态监视", "SYSTEM MONITOR")).font(.caption2.monospaced()).foregroundColor(colors.muted)
                    styleUpdated
                }
            }
            HStack(alignment: .firstTextBaseline) {
                Text("\(WidgetStatusText.soc(entry.visibleSOC))%")
                    .font(.system(size: 56, weight: .heavy, design: .monospaced)).foregroundColor(colors.accent)
                Spacer(minLength: 8)
                VStack(alignment: .trailing, spacing: 3) {
                    Text(WidgetStrings.soc.uppercased()).font(.caption2).foregroundColor(colors.muted)
                    Text(presentation.vehicle?.visibleRange(at: entry.date).map { String(format: "%.0f km", $0) } ?? WidgetStrings.rangeMissing)
                        .font(.title3.monospacedDigit())
                    Text(WidgetValueText.charging(presentation.charging)).font(.caption).foregroundColor(colors.muted)
                }
            }
            SOCProgress(percent: entry.visibleSOC, height: 8, colors: colors)
            departureLine(compact: false)
            Spacer(minLength: 0)
        }
    }

    private var controlsLarge: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                styleName(font: .headline.weight(.semibold))
                Spacer(minLength: 4)
                Text("\(WidgetStatusText.soc(entry.visibleSOC))%").font(.title3.monospacedDigit())
            }
            HStack {
                Text(presentation.vehicle?.visibleRange(at: entry.date).map { String(format: "%.0f km", $0) } ?? WidgetStrings.rangeMissing).font(.headline.monospacedDigit())
                Spacer(minLength: 4)
                chargeLine(fontSize: 12)
                styleUpdated
            }
            SOCProgress(percent: entry.visibleSOC, height: 7, colors: colors)
            Text(WidgetStrings.localized("快捷车控", "Quick controls")).font(.caption).foregroundColor(colors.muted)
            controlRow(height: WidgetMetrics.buttonHeightLarge, fontSize: WidgetFont.lButton)
            Text(WidgetStrings.localized("每次操作都会交给应用确认。", "Every action is handed to the app for confirmation.")).font(.caption2).foregroundColor(colors.muted)
            Spacer(minLength: 0)
        }
    }

    private var garageSmall: some View {
        let v = presentation.vehicle
        let now = entry.date
        return VStack(alignment: .leading, spacing: 0) {
            // header：车名（muted 9sp）+ 更新时间（8sp）
            HStack(spacing: 0) {
                if entry.showName, let name = v?.name, !name.isEmpty {
                    Text(name)
                        .font(.system(size: WidgetFont.s2Title))
                        .foregroundColor(colors.muted)
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
                Spacer(minLength: 4)
                if entry.showTime {
                    Text(WidgetStatusText.updated(presentation.updatedAt, stale: presentation.isStale, now: now))
                        .font(.system(size: WidgetFont.s2Updated))
                        .foregroundColor(colors.muted)
                        .lineLimit(1)
                }
            }
            .frame(height: 14)

            // hero：电量 34sp + %/电压尾巴 + 进度条
            VStack(alignment: .leading, spacing: 0) {
                Spacer(minLength: 0)
                HStack(alignment: .firstTextBaseline, spacing: 0) {
                    Text(WidgetStatusText.soc(entry.visibleSOC))
                        .font(.system(size: WidgetFont.s2Soc, weight: .medium))
                        .foregroundColor(colors.text)
                        .lineLimit(1)
                        .minimumScaleFactor(0.7)
                    Text("%")
                        .font(.system(size: WidgetFont.s2Unit))
                        .foregroundColor(colors.muted)
                        .padding(.leading, 2)
                        .padding(.bottom, 4)
                    if let tail = WidgetStatusText.voltageTail(v, date: now) {
                        Text(tail)
                            .font(.system(size: WidgetFont.s2Voltage))
                            .foregroundColor(colors.muted)
                            .padding(.leading, 0)
                            .padding(.bottom, 5)
                            .lineLimit(1)
                    }
                }
                SOCProgress(percent: entry.visibleSOC, height: WidgetMetrics.progressHeightSmall, colors: colors)
                    .padding(.top, 3)
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            // charge 行：状态文案 11sp bold
            chargeLine(fontSize: WidgetFont.s2Charge)
                .frame(height: 16)

            // controls：锁车 / 坐垫胶囊（10sp，高 24）
            HStack(spacing: 0) {
                if let lock = WidgetStatusText.lockPill(vehicle: v, date: now) {
                    StatePill(text: lock, colors: colors, fontSize: WidgetFont.s2Pill)
                }
                if let lock = WidgetStatusText.lockPill(vehicle: v, date: now),
                   let seat = WidgetStatusText.seatPill(vehicle: v, date: now) {
                    Spacer().frame(width: 4)
                    StatePill(text: seat, colors: colors, fontSize: WidgetFont.s2Pill)
                } else if let seat = WidgetStatusText.seatPill(vehicle: v, date: now) {
                    StatePill(text: seat, colors: colors, fontSize: WidgetFont.s2Pill)
                }
                Spacer(minLength: 0)
            }
            .frame(height: 24)
            .padding(.top, 4)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    // MARK: systemMedium ← Android 4×2（280×175，pad 12）
    //
    // header 18 / hero 弹性（三栏 1:1:1）/ controls 38 + marginTop 4

    @ViewBuilder
    private var medium: some View {
        switch entry.design.mediumStyle {
        case "line": lineMedium
        case "digital": digitalMedium
        case "controls": controlsMedium
        default: garageMedium
        }
    }

    private var garageMedium: some View {
        let v = presentation.vehicle
        let now = entry.date
        let fields = entry.statFields(for: .systemMedium)
        return VStack(alignment: .leading, spacing: 0) {
            // header 一行：标题 10sp bold / 胶囊 / 弹簧 / 时间 / 刷新
            HStack(spacing: 0) {
                if entry.showName {
                    Text(v?.name?.isEmpty == false ? v!.name! : WidgetStrings.title)
                        .font(.system(size: WidgetFont.mTitle, weight: .bold))
                        .foregroundColor(colors.text)
                        .lineLimit(1)
                        .truncationMode(.tail)
                        .layoutPriority(3)
                }
                if let lock = WidgetStatusText.lockPill(vehicle: v, date: now) {
                    StatePill(text: lock, colors: colors, fontSize: WidgetFont.mPill)
                        .padding(.leading, 6)
                }
                if let seat = WidgetStatusText.seatPill(vehicle: v, date: now) {
                    StatePill(text: seat, colors: colors, fontSize: WidgetFont.mPill)
                        .padding(.leading, 4)
                }
                Spacer(minLength: 4)
                if entry.showTime {
                    Text(WidgetStatusText.updated(presentation.updatedAt, stale: presentation.isStale, now: now))
                        .font(.system(size: WidgetFont.mUpdated))
                        .foregroundColor(colors.muted)
                        .lineLimit(1)
                        .padding(.leading, 4)
                }
                RefreshPill(text: WidgetStrings.refreshAction, width: WidgetMetrics.refreshWidthMedium,
                            fontSize: WidgetFont.mRefresh, colors: colors)
                    .padding(.leading, 6)
            }
            .frame(height: 18)

            // hero 三栏等分：能量 / 中间统计两格 / 车模
            HStack(spacing: 0) {
                // 栏 1：电量 30sp + % + 状态行（含电压）+ 进度条
                VStack(alignment: .leading, spacing: 0) {
                    Spacer(minLength: 0)
                    HStack(alignment: .firstTextBaseline, spacing: 0) {
                        Text(WidgetStatusText.soc(entry.visibleSOC))
                            .font(.system(size: WidgetFont.mSoc, weight: .medium))
                            .foregroundColor(colors.text)
                            .lineLimit(1)
                            .minimumScaleFactor(0.6)
                        Text("%")
                            .font(.system(size: WidgetFont.mUnit))
                            .foregroundColor(colors.muted)
                            .padding(.leading, 2)
                            .padding(.bottom, 4)
                    }
                    // 4×2 的电压并入状态行（Android：w_voltage GONE，拼进 w_charge）
                    chargeLine(fontSize: WidgetFont.mCharge, appendVoltage: WidgetStatusText.voltageTail(v, date: now))
                    SOCProgress(percent: entry.visibleSOC, height: WidgetMetrics.progressHeightSmall, colors: colors)
                        .padding(.top, 2)
                    Spacer(minLength: 0)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)

                // 栏 2：两格统计（上行/下行，居中）；隐藏时不占位，电量按 Android
                // w_stats GONE 的口径自动吃满剩余宽度。
                if !entry.statsHidden {
                    VStack(spacing: 0) {
                        Spacer(minLength: 0)
                        if let first = fields.first {
                            statCell(first, vehicle: v, valueFont: WidgetFont.mMidValue,
                                     labelFont: WidgetFont.mMidLabel, color: colors, now: now)
                        }
                        if fields.count > 1 {
                            statCell(fields[1], vehicle: v, valueFont: WidgetFont.mMidValue,
                                     labelFont: WidgetFont.mMidLabel, color: colors, now: now)
                                .padding(.top, 4)
                        }
                        Spacer(minLength: 0)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .padding(.leading, 8)
                }

                // 栏 3：车模（fitCenter，占满栏高）；缺图时整栏不占位，电量与统计按 Android
                // w_car_box GONE 的口径自动吃满剩余宽度。
                vehicleArt(ownerID: presentation.ownerID, leading: 6)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .padding(.top, 2)

            // controls：4 个车控按钮（38dp）
            controlRow(height: WidgetMetrics.buttonHeightMedium, fontSize: WidgetFont.mButton)
                .padding(.top, 4)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    // MARK: systemLarge ← Android 4×4（280×280，pad 14）
    //
    // header 18 / status 18 / hero 弹性（40:60）/ stats wrap(min72) / controls 48

    @ViewBuilder
    private var large: some View {
        switch entry.design.largeStyle {
        case "line": lineLarge
        case "digital": digitalLarge
        case "controls": controlsLarge
        default: garageLarge
        }
    }

    private var garageLarge: some View {
        let v = presentation.vehicle
        let now = entry.date
        let fields = entry.statFields(for: .systemLarge)
        return VStack(alignment: .leading, spacing: 0) {
            // header：标题 11sp bold + 时间 + 刷新
            HStack(spacing: 0) {
                if entry.showName {
                    Text(v?.name?.isEmpty == false ? v!.name! : WidgetStrings.title)
                        .font(.system(size: WidgetFont.lTitle, weight: .bold))
                        .foregroundColor(colors.text)
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
                Spacer(minLength: 4)
                if entry.showTime {
                    Text(WidgetStatusText.updated(presentation.updatedAt, stale: presentation.isStale, now: now))
                        .font(.system(size: WidgetFont.lUpdated))
                        .foregroundColor(colors.muted)
                        .lineLimit(1)
                        .padding(.leading, 6)
                }
                RefreshPill(text: WidgetStrings.refreshAction, width: WidgetMetrics.refreshWidthLarge,
                            fontSize: WidgetFont.lRefresh, colors: colors)
                    .padding(.leading, 6)
            }
            .frame(height: 18)

            // status 行：锁车 / 坐垫胶囊 + 弹簧 + 在线点 + 在线文案
            HStack(spacing: 0) {
                if let lock = WidgetStatusText.lockPill(vehicle: v, date: now) {
                    StatePill(text: lock, colors: colors, fontSize: WidgetFont.lPill)
                }
                if let seat = WidgetStatusText.seatPill(vehicle: v, date: now) {
                    StatePill(text: seat, colors: colors, fontSize: WidgetFont.lPill)
                        .padding(.leading, 4)
                }
                Spacer(minLength: 0)
                let online = WidgetStatusText.onlineStatus(vehicle: v, date: now)
                if online.isOnline {
                    Circle()
                        .fill(colors.dot)
                        .frame(width: 4, height: 4)
                        .padding(.trailing, 4)
                }
                Text(online.text)
                    .font(.system(size: WidgetFont.lPill))
                    .foregroundColor(colors.muted)
            }
            .frame(height: 18)
            .padding(.top, 2)

            // hero：电量左栏（固定占比）+ 车模（占剩余）
            //
            // **不能用两个 `.frame(maxWidth: .infinity)` + layoutPriority 抢宽度**：
            // 车模是横向长图（宽 ≫ 高），`scaledToFit` 在给定高度下会尽量舒展宽度，
            // 一旦它的布局优先级更高，就会把电量栏挤成一条几 pt 的竖线
            // （1.1.21 真机实测：4×4 只剩一个「╎」和「?」，电量完全看不见）。
            // 所以这里给电量栏一个基于宽度的固定占比，车模只吃剩下的空间。
            GeometryReader { proxy in
                HStack(spacing: 0) {
                    VStack(alignment: .leading, spacing: 0) {
                        Spacer(minLength: 0)
                        HStack(alignment: .firstTextBaseline, spacing: 0) {
                            Text(WidgetStatusText.soc(entry.visibleSOC))
                                .font(.system(size: WidgetFont.lSoc, weight: .medium))
                                .foregroundColor(colors.text)
                                .lineLimit(1)
                                .minimumScaleFactor(0.6)
                            Text("%")
                                .font(.system(size: WidgetFont.lUnit))
                                .foregroundColor(colors.muted)
                                .padding(.leading, 2)
                                .padding(.bottom, 5)
                        }
                        chargeLine(fontSize: WidgetFont.lCharge)
                            .padding(.top, 2)
                        SOCProgress(percent: entry.visibleSOC, height: WidgetMetrics.progressHeightLarge, colors: colors)
                            .padding(.top, 4)
                        // 4×4 电压独立一行
                        if let tail = WidgetStatusText.voltageTail(v, date: now) {
                            Text(tail)
                                .font(.system(size: WidgetFont.lVoltage))
                                .foregroundColor(colors.muted)
                                .lineLimit(1)
                                .padding(.top, 3)
                        }
                        Spacer(minLength: 0)
                    }
                    // 电量栏至少 92pt（能放下 40sp 的两位数 + 单位），
                    // 且不超过整宽的 44% —— 车模再长也不能把它挤没。
                    .frame(width: min(max(92, proxy.size.width * 0.40), proxy.size.width * 0.44),
                           alignment: .leading)

                    vehicleArt(ownerID: presentation.ownerID, leading: 8)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            .frame(minHeight: 88, maxHeight: .infinity)
            .padding(.top, 2)

            // stats：3 列 × 2 行（列优先：0/3、1/4、2/5）
            if !entry.statsHidden {
                HStack(alignment: .top, spacing: 0) {
                    ForEach(0..<3, id: \.self) { column in
                        VStack(alignment: .leading, spacing: 0) {
                            let top = column
                            let bottom = column + 3
                            if top < fields.count {
                                statCell(fields[top], vehicle: v, valueFont: WidgetFont.lStatValue,
                                         labelFont: WidgetFont.lStatLabel, unitFont: WidgetFont.lStatUnit,
                                         color: colors, now: now, alignedLeading: true)
                            }
                            if bottom < fields.count {
                                statCell(fields[bottom], vehicle: v, valueFont: WidgetFont.lStatValue,
                                         labelFont: WidgetFont.lStatLabel, unitFont: WidgetFont.lStatUnit,
                                         color: colors, now: now, alignedLeading: true)
                                    .padding(.top, 4)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.leading, column == 0 ? 0 : 6)
                    }
                }
                .frame(minHeight: 72, alignment: .top)
                .padding(.top, 2)
            }

            // controls：4 个车控按钮（48dp）
            controlRow(height: WidgetMetrics.buttonHeightLarge, fontSize: WidgetFont.lButton)
                .padding(.top, 2)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    // MARK: - 子元件

    /// 状态行：颜色按语义（离线 warn / 充电 accent / 其余 muted）。
    private func chargeLine(fontSize: CGFloat, appendVoltage: String? = nil) -> some View {
        let line = WidgetStatusText.chargeLine(vehicle: presentation.vehicle, date: entry.date)
        let text = appendVoltage.map { "\(line.text) · \($0)" } ?? line.text
        let color: Color = {
            switch line.tone {
            case .warn: return colors.warn
            case .accent: return colors.accent
            case .normal: return colors.muted
            }
        }()
        return Text(text)
            .font(.system(size: fontSize, weight: .bold))
            .foregroundColor(color)
            .lineLimit(1)
            .truncationMode(.tail)
    }

    /// 单个统计格：label（muted）+ value（text）+ unit（muted）。
    private func statCell(_ field: WidgetStatField, vehicle: SystemVehicleSnapshot?,
                          valueFont: CGFloat, labelFont: CGFloat,
                          unitFont: CGFloat? = nil, color: WidgetPalette.Colors,
                          now: Date, alignedLeading: Bool = false) -> some View {
        let value = WidgetStatValue.resolve(field, vehicle: vehicle, date: now,
            maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds)
        return VStack(alignment: alignedLeading ? .leading : .center, spacing: 0) {
            Text(value.label)
                .font(.system(size: labelFont))
                .foregroundColor(color.muted)
                .lineLimit(1)
                .frame(minHeight: 14, alignment: alignedLeading ? .leading : .center)
            HStack(alignment: .firstTextBaseline, spacing: 0) {
                Text(value.value)
                    .font(.system(size: valueFont, weight: .medium))
                    .foregroundColor(color.text)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                if let unitFont = unitFont, !value.unit.isEmpty {
                    Text(value.unit)
                        .font(.system(size: unitFont))
                        .foregroundColor(color.muted)
                        .padding(.leading, 2)
                        .padding(.bottom, 1)
                } else if !value.unit.isEmpty {
                    // 4×2 的中间列把单位拼进数值串（Android 同款）
                    Text(" \(value.unit)")
                        .font(.system(size: valueFont * 0.77, weight: .medium))
                        .foregroundColor(color.muted)
                        .lineLimit(1)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: alignedLeading ? .leading : .center)
    }

    /// 车模：读 App Group 里按匿名 owner 分文件的共享素材（由主 App 在快照落盘后按 artUrl 下载）。
    ///
    /// 缺图时返回 `EmptyView` 而不是 `Color.clear`：`Color.clear` 仍会占住
    /// `.frame(maxWidth:.infinity)` 分到的整栏宽度，用户看到的就是「车没显示、右边空了一大块」。
    /// Android 那边 w_car_box 缺图是 GONE（布局里直接不占位），这里对齐同一口径。
    @ViewBuilder private func vehicleArt(ownerID: String, leading: CGFloat) -> some View {
        if entry.design.showArt, let image = ZeehoWidgetArt.vehicleImage(ownerID: ownerID) {
            WidgetVehicleArt(image: image)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding(.leading, leading)
        } else {
            WidgetVehicleFallback(soc: entry.visibleSOC, tint: colors.accent, track: colors.line)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding(.leading, leading)
        }
    }

    /// 车控按钮行只展示可转交给应用确认的动作。
    @ViewBuilder
    private func controlRow(height: CGFloat, fontSize: CGFloat) -> some View {
        // iOS 17 之前不展示不可交互的按钮。
        if #available(iOS 17.0, *) {
            HStack(spacing: 0) {
                ForEach(Array(ZeehoWidgetCommand.allCases.enumerated()), id: \.element) { index, command in
                    ZeehoWidgetCommandButton(command: command, fontSize: fontSize, colors: colors,
                                             ownerID: presentation.ownerID)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .padding(.leading, index == 0 ? 0 : WidgetMetrics.buttonGap)
                }
            }
            .frame(height: height)
        }
    }
}

// MARK: - 小组件定义

/// 保留已发布的 kind 和 StaticConfiguration，避免破坏已有实例的配置兼容。
/// 配置变更与灰色占位曾同时出现，但不能据此断言永久失效或要求用户重加。
struct ZeehoVehicleWidget: Widget {
    let kind = ZeehoWidgetKind.vehicle

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: ZeehoVehicleProvider()) { entry in
            ZeehoVehicleWidgetView(entry: entry)
        }
        .configurationDisplayName(WidgetStrings.displayName)
        .description(WidgetStrings.description)
        .supportedFamilies({
            var families: [WidgetFamily] = [.systemSmall, .systemMedium, .systemLarge]
            if #available(iOS 16.0, *) {
                families += [.accessoryCircular, .accessoryInline, .accessoryRectangular]
            }
            return families
        }())
    }
}

// 可编辑版（`ZeehoConfigurableVehicleWidget` / `ZeehoVehicleWidgetConfiguration`）
// 已在 1.1.23 整体撤除：真机添加后整个是空白，且同一份视图在静态版上完全正常。
// 编辑能力改由 App 内提供（`widget.set` 支持 showName/showTime/dark/stats）。
// 相关类型与 provider 从 `Widgets/WidgetConfiguration.swift` 一并删除，
// 避免以后有人看到「有这个类型」就以为图库里应该有。

// 两条历史 bundle 的内容已完全相同；按 WidgetKit 标准入口直接注册，启动时不读写共享容器。
@main
struct ZeehoWidgets: WidgetBundle {
    init() {
        WidgetDiagnostics.record(.launch)
    }

    var body: some Widget {
        ZeehoVehicleWidget()
        if #available(iOS 16.1, *) {
            ZeehoLiveActivityWidget()
        }
        if #available(iOS 18.0, *) {
            ZeehoRefreshControl()
            ZeehoHornControl()
            ZeehoSeatControl()
        }
    }
}
