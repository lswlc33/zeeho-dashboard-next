import Foundation
import SwiftUI
import UIKit
import WidgetKit
import AppIntents
import ZeehoSystemShared

// 小组件三档布局：systemSmall ← Android 2×2、systemMedium ← 4×2、systemLarge ← 4×4。
// 各尺寸使用与工作室一致的内容槽，按 WidgetKit 实际可用区域布局。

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
        WidgetVehiclePresentation(snapshot: snapshot, date: date, requiresRefresh: requiresRefresh)
    }

    /// 数字与进度条始终使用同一个可见值。
    var visibleSOC: Double? { presentation.soc }

    /// 解析实际生效的深浅色。
    func isDark(_ environment: ColorScheme) -> Bool {
        switch darkMode {
        case 0: return false
        case 1: return true
        default: return environment == .dark
        }
    }

    /// 按这一帧的时间选择，避免充电状态过期后仍沿用充电布局。
    func statFields(for family: WidgetFamily) -> [WidgetStatField] {
        let charging = presentation.charging == true
        switch family {
        case .systemSmall:
            return design.statFields(for: "small", statsHidden: statsHidden, charging: charging)
        case .systemMedium:
            return design.statFields(for: "medium", statsHidden: statsHidden, charging: charging,
                                     daily: mediumStats, plugged: mediumChargingStats)
        case .systemLarge:
            return design.statFields(for: "large", statsHidden: statsHidden, charging: charging,
                                     daily: stats, plugged: chargingStats)
        default: return []
        }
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
    private var timers: [DispatchWorkItem] = []

    init(completion: @escaping (Value) -> Void) {
        self.completion = completion
    }

    @discardableResult
    func finish(_ value: Value) -> Bool {
        lock.lock()
        let callback = completion
        completion = nil
        let pending = timers
        timers.removeAll()
        lock.unlock()
        pending.forEach { $0.cancel() }
        callback?(value)
        return callback != nil
    }

    // 旧快照复核与纯内存硬期限各自计时；读盘或钥匙串卡住也不能撤掉硬期限。
    func scheduleFallback(seconds: Double, makeValue: @escaping () -> Value) {
        let item = DispatchWorkItem { _ = self.finish(makeValue()) }
        lock.lock()
        guard completion != nil else { lock.unlock(); return }
        timers.append(item)
        lock.unlock()
        DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + seconds, execute: item)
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
        let gate = WidgetCompletionGate<ZeehoVehicleEntry> { entry in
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
        gate.scheduleFallback(seconds: 1) { [empty] in empty }
        WidgetDiagnostics.record(.snapshotStarted, reason: context.isPreview ? "gallery" : "system",
                                 requestID: requestID, family: family)
        DispatchQueue.global(qos: .userInitiated).async {
            WidgetDiagnostics.record(.localReadStarted, requestID: requestID, family: family)
            var entry = ZeehoWidgetReader.read(at: Date())
            entry.requestID = requestID
            WidgetDiagnostics.record(.localReadFinished, snapshot: entry.snapshot, origin: entry.origin.rawValue,
                reason: entry.diagnosticReason, requestID: requestID, family: family, elapsedMs: Self.elapsed(start))
            gate.finish(ZeehoWidgetReader.validatedForDelivery(entry))
        }
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<ZeehoVehicleEntry>) -> Void) {
        let now = Date()
        let start = ProcessInfo.processInfo.systemUptime
        let requestID = UUID().uuidString
        let family: String
        switch context.family {
        case .systemSmall: family = "systemSmall"
        case .systemMedium: family = "systemMedium"
        case .systemLarge: family = "systemLarge"
        default: family = String(describing: context.family)
        }
        var empty = ZeehoVehicleEntry(date: now, snapshot: nil, requiresRefresh: false)
        empty.requestID = requestID
        empty.diagnosticReason = "timeline_deadline"
        let gate = WidgetCompletionGate<Timeline<ZeehoVehicleEntry>> { timeline in
            completion(timeline)
            if let entry = timeline.entries.first {
                if entry.diagnosticReason == "timeline_deadline" || entry.diagnosticReason == "stale_fallback" {
                    WidgetDiagnostics.record(.fallback, reason: entry.diagnosticReason, requestID: requestID,
                                             family: family, elapsedMs: Self.elapsed(start))
                }
                WidgetDiagnostics.record(.timelineReady, snapshot: entry.snapshot, origin: entry.origin.rawValue,
                    reason: entry.diagnosticReason, requestID: requestID, family: family, elapsedMs: Self.elapsed(start),
                    design: entry.design)
            }
        }
        // 先武装不依赖共享容器或授权的硬期限。即使配置读取失败也能交付，并申请重试。
        gate.scheduleFallback(seconds: 12) { [empty] in
            Timeline(entries: [empty], policy: .after(Date().addingTimeInterval(60)))
        }
        WidgetDiagnostics.record(.timelineStarted, requestID: requestID, family: family)
        DispatchQueue.global(qos: .userInitiated).async {
            WidgetDiagnostics.record(.localReadStarted, requestID: requestID, family: family)
            var local = ZeehoWidgetReader.read(at: Date())
            local.requestID = requestID
            WidgetDiagnostics.record(.localReadFinished, snapshot: local.snapshot, origin: local.origin.rawValue,
                reason: local.diagnosticReason, requestID: requestID, family: family, elapsedMs: Self.elapsed(start))
            // 先读本地，再决定是否联网。手动刷新与后台探测直接走 force，不经过这个分支。
            let refresh = ZeehoWidgetReader.refreshConfiguration()
            let fresh = local.snapshot.map { Self.isFreshLocalSnapshot($0, at: Date()) } == true
            let supplement = fresh && refresh.enabled && local.snapshot.map { WidgetDataSource.needsSupplement($0, at: Date()) } == true
            if !refresh.enabled || fresh {
                gate.finish(Self.timeline(entry: local, now: Date(), refresh: refresh))
                // A missing optional field must not delay showing a new layout.
                if !supplement { return }
            }
            if !fresh, local.snapshot?.vehicle != nil {
                local.diagnosticReason = "stale_fallback"
                gate.scheduleFallback(seconds: WidgetRefreshPolicy.staleSnapshotGraceSeconds) { [local] in
                    Self.timeline(entry: local, now: Date(), refresh: refresh)
                }
            }
            Task {
                WidgetDiagnostics.record(.fetchStarted, requestID: requestID, family: family)
                let result = await WidgetDataSource.load(at: Date())
                WidgetDiagnostics.record(.fetchFinished, snapshot: result.snapshot, origin: result.origin.rawValue,
                    reason: result.reason, requestID: requestID, family: family, elapsedMs: Self.elapsed(start))
                var entry = ZeehoWidgetReader.entry(result, at: Date())
                entry.requestID = requestID
                let delivered = gate.finish(Self.timeline(entry: entry, now: Date(), refresh: refresh))
                // 只有兜底已经交付、随后拿到新数据时，才需再读一次刚写入的缓存。
                if !delivered && result.origin == .live { Self.requestPostFetchReload() }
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
        return age < WidgetRefreshPolicy.freshSnapshotSeconds
    }

    private static func timeline(entry candidate: ZeehoVehicleEntry, now: Date,
                                 refresh: SystemWidgetRefreshConfiguration) -> Timeline<ZeehoVehicleEntry> {
        // 后续帧只改变时间和过期提示，整条时间线共用一次最终身份与授权复核。
        let entry = ZeehoWidgetReader.validatedForDelivery(candidate)
        if entry.diagnosticReason == "stale_authorization" {
            return Timeline(entries: [entry], policy: .after(now.addingTimeInterval(60)))
        }
        let interval = refresh.isValid ? TimeInterval(refresh.intervalSeconds) : refreshInterval
        let refreshAfter = now.addingTimeInterval(interval + Self.jitter(entry.snapshot?.owner.accountVINHash))
        var entries = [entry]
        if let snapshot = entry.snapshot, let vehicle = snapshot.vehicle {
            // 系统可能推迟或停用刷新。预排各来源的过期帧，无需再联网才能撤掉过期值。
            let source = entry.presentation.updatedAt
            let times = [source, vehicle.socUpdatedAt, vehicle.chargingUpdatedAt, vehicle.statsUpdatedAt,
                         vehicle.chargeProgressUpdatedAt]
            var deadlines = Set(times.compactMap { $0 }.map {
                Date(timeIntervalSince1970: Double($0) / 1000 + WidgetRefreshPolicy.displayMaxAgeSeconds)
            })
            deadlines.insert(Date(timeIntervalSince1970: Double(snapshot.expiresAt) / 1000))
            // 即使关掉自动刷新，跨午夜也要撤下仍在 45 分钟窗口内的昨日里程。
            if let midnight = vehicle.todayMileDay?.end,
               SystemSnapshotFreshness.isFresh(vehicle.statsUpdatedAt, at: midnight,
                   maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds) {
                deadlines.insert(midnight)
            }
            for deadline in deadlines.sorted() where deadline > entry.date {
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
        // 这是刷新请求，不是系统保证；扩展自取比兜底交付更晚时会另外请求一次 reload
        // （见 getTimeline 的 requestPostFetchReload），这里不做周期性催更。
        return refresh.enabled ? Timeline(entries: entries, policy: .after(refreshAfter))
            : Timeline(entries: entries, policy: .never)
    }
}

/// 共享层的读取入口：StaticConfiguration 与 AppIntentConfiguration 共用。
enum ZeehoWidgetReader {
    /// Every data-bearing candidate, including the grace fallback, must pass before claiming the gate.
    static func validatedForDelivery(_ candidate: ZeehoVehicleEntry) -> ZeehoVehicleEntry {
        guard let initial = candidate.snapshot else { return candidate }
        let now = Date()
        let local = WidgetDataSource.loadLocal(at: now)
        var entry = candidate
        if let newer = local.snapshot, newer.owner == initial.owner, newer != initial,
           let source = SystemActivityPolicy.widgetSourceAt(newer, at: now),
           source >= (SystemActivityPolicy.widgetSourceAt(initial, at: now) ?? 0) {
            entry = self.entry(local, at: now)
            entry.requestID = candidate.requestID
        }
        guard let snapshot = entry.snapshot else { return entry }
        let owner = try? SystemSnapshotStore.currentOwner()
        let independent = entry.origin == .live || entry.origin == .cache
        let credential = independent ? WidgetCredentialStore.read() : nil
        if let owner = owner, owner == snapshot.owner,
           (try? snapshot.validated(expectedOwner: owner)) != nil,
           !independent || (entry.authorizationProof != nil
               && credential?.deliveryProof == entry.authorizationProof
               && credential?.ownerID == owner.ownerIdentifierString),
           (try? SystemSnapshotStore.currentOwner()) == owner {
            // Read presentation again after the network or grace period, not from the captured frame.
            let settings = try? SystemSnapshotStore.widgetSettings(expectedOwner: owner)
            var design = settings?.design ?? SystemWidgetDesign()
            if settings == nil && (try? SystemSnapshotStore.currentOwner()) != owner {
                var empty = ZeehoVehicleEntry(date: now, snapshot: nil, requiresRefresh: false)
                empty.requestID = entry.requestID
                empty.diagnosticReason = "stale_authorization"
                return empty
            }
            if design.projectedOwner != owner.ownerIdentifierString { design.lockPrivacy = true }
            if snapshot.isStale(at: now) || design.projectedOwner != owner.ownerIdentifierString {
                design.controlActions = []
            }
            let hideAccount = independent && (!design.accountStatsAllowed ||
                design.projectedOwner != owner.ownerIdentifierString || settings?.accountHash != owner.accountHash)
            return ZeehoVehicleEntry(date: now,
                snapshot: hideAccount ? WidgetDataSource.removingAccountStats(snapshot) : snapshot,
                requiresRefresh: entry.requiresRefresh, showName: settings?.showName ?? true,
                showTime: settings?.showTime ?? true, darkMode: settings?.darkMode ?? -1,
                stats: settings?.stats ?? [], mediumStats: settings?.mediumStats ?? [],
                chargingStats: settings?.chargingStats ?? [], mediumChargingStats: settings?.mediumChargingStats ?? [],
                statsHidden: settings?.statsHidden ?? false, design: design, origin: entry.origin,
                requestID: entry.requestID, diagnosticReason: entry.diagnosticReason, authorizationProof: entry.authorizationProof)
        }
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

// MARK: - 主视图

struct ZeehoVehicleWidgetView: View {
    @Environment(\.widgetFamily) private var systemFamily
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dynamicTypeSize) private var dynamicType
    let entry: ZeehoVehicleEntry
    private let previewFamily: WidgetFamily?
    private let previewArt: UIImage?
    private var family: WidgetFamily { previewFamily ?? systemFamily }

    init(entry: ZeehoVehicleEntry, family: WidgetFamily? = nil, art: UIImage? = nil) {
        self.entry = entry
        previewFamily = family
        previewArt = art
        if family == nil {
            WidgetDiagnostics.record(.viewBuilt, snapshot: entry.snapshot, origin: entry.origin.rawValue,
                                     reason: entry.diagnosticReason, requestID: entry.requestID)
        }
    }

    private var presentation: WidgetVehiclePresentation { entry.presentation }
    private var colors: WidgetPalette.Colors {
        WidgetPalette.colors(dark: entry.isDark(colorScheme), accent: entry.design.accent,
            charging: presentation.charging == true, systemInk: ![WidgetFamily.systemSmall, .systemMedium, .systemLarge].contains(family))
    }

    @ViewBuilder
    private func styleName(font: Font) -> some View {
        if entry.showName {
            Text(presentation.name).font(font).foregroundColor(colors.text)
                .lineLimit(1).minimumScaleFactor(0.82).truncationMode(.tail)
        }
    }

    @ViewBuilder
    private var styleUpdated: some View {
        if entry.showTime {
            let stamp = WidgetStatusText.updated(presentation.updatedAt, stale: presentation.isStale, now: entry.date)
            Text(stamp)
                .font(.caption2.monospacedDigit()).foregroundColor(presentation.isStale ? colors.warn : colors.muted)
                .lineLimit(1).minimumScaleFactor(0.72)
                .accessibilityLabel(Text("\(WidgetStrings.lastUpdated) \(stamp)"))
        }
    }

    @ViewBuilder
    private var refreshButton: some View {
        if #available(iOS 17.0, *) {
            Button(intent: ZeehoWidgetRefreshIntent()) {
                accent(Image(systemName: "arrow.clockwise"))
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundColor(colors.accent)
                    .frame(width: 30, height: 30)
                    .background(Circle().fill(colors.btnSoftBg))
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .layoutPriority(2)
            .accessibilityLabel(Text(WidgetStrings.refreshAction))
        }
    }

    var body: some View {
        Group {
            switch family {
            case .systemSmall, .systemMedium, .systemLarge:
                desktopContent
                    .foregroundColor(colors.text)
                    .dynamicTypeSize(...DynamicTypeSize.xxLarge)
                    .modifier(WidgetSurface(colors: colors))
            default:
                if #available(iOS 17.0, *) {
                    accessoryContent.containerBackground(for: .widget) { Color.clear }
                } else if #available(iOS 16.0, *) {
                    accessoryContent
                }
            }
        }
        .privacySensitive()
    }

    @ViewBuilder
    private var desktopContent: some View {
        if presentation.vehicle == nil {
            unavailable
        } else {
            GeometryReader { bounds in
                let size = bounds.size
                switch family {
                case .systemMedium: medium(size, layout: entry.design.layout(for: "medium", statsHidden: entry.statsHidden))
                case .systemLarge: large(size, layout: entry.design.layout(for: "large", statsHidden: entry.statsHidden))
                default: small(size, layout: entry.design.layout(for: "small", statsHidden: entry.statsHidden))
                }
            }
        }
    }

    @available(iOS 16.0, *)
    @ViewBuilder
    private var accessoryContent: some View {
        if entry.design.lockPrivacy || presentation.vehicle == nil {
            let symbol = entry.design.lockPrivacy ? "lock.shield.fill" : "car.fill"
            let message = entry.design.lockPrivacy ? WidgetStrings.privacy : WidgetStrings.unavailableShort
            if family == .accessoryCircular {
                Image(systemName: symbol).accessibilityLabel(Text(message))
            } else {
                Label(message, systemImage: symbol).lineLimit(1).minimumScaleFactor(0.7)
            }
        } else {
            switch family {
            case .accessoryCircular: accessoryCircular
            case .accessoryInline: accessoryInline
            case .accessoryRectangular: accessoryRectangular
            default: EmptyView()
            }
        }
    }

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
                Text(presentation.socLabel)
                    .font(.system(size: 20, weight: .bold, design: .rounded).monospacedDigit())
                if let range = presentation.rangeKm {
                    Text(String(format: "%.0f km", range)).font(.caption.monospacedDigit())
                } else {
                    Text(WidgetStrings.rangeMissing).font(.caption)
                }
                Spacer(minLength: 0)
            }
            if let goal = entry.design.targetKm, let range = presentation.rangeKm,
               let difference = entry.design.difference(rangeKm: range) {
                DepartureRail(rangeKm: range, targetKm: goal, difference: difference, tint: colors.accent, compact: true)
            }
        }
        .lineLimit(1).minimumScaleFactor(0.72)
        .privacySensitive()
        .accessibilityElement(children: .combine)
    }

    private var unavailable: some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack(spacing: 3) {
                Label(WidgetStrings.title, systemImage: "car.fill")
                    .font(.caption).foregroundColor(colors.muted).lineLimit(1)
                Spacer(minLength: 0)
                refreshButton
            }
            Text(WidgetStrings.unavailable)
                .font(.headline).foregroundColor(colors.text)
                .lineLimit(2).minimumScaleFactor(0.75)
            Text(family == .systemSmall ? WidgetStrings.unavailableShort : WidgetStrings.unavailableHint)
                .font(.caption).foregroundColor(colors.muted)
                .lineLimit(3).minimumScaleFactor(0.8)
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    // Shared content for all desktop sizes. Field order comes from the family and current charge state.
    private func battery(size: CGFloat) -> some View {
        accent(Text(presentation.socLabel))
            .font(.system(size: size, weight: .bold, design: .rounded).monospacedDigit())
            .foregroundColor(colors.accent)
            .lineLimit(1).minimumScaleFactor(0.6)
            .accessibilityLabel(Text(WidgetStrings.soc))
            .accessibilityValue(Text(presentation.soc == nil ? WidgetStrings.unknown : presentation.socLabel))
    }

    private func range(size: CGFloat) -> some View {
        Text(presentation.rangeLabel)
            .font(.system(size: size, weight: .semibold, design: .rounded).monospacedDigit())
            .foregroundColor(colors.text).lineLimit(1).minimumScaleFactor(0.63)
            .accessibilityLabel(Text(WidgetStrings.range))
            .accessibilityValue(Text(presentation.rangeLabel))
    }

    private var chargingState: some View {
        let offline = presentation.vehicle?.visibleOnlineState(at: entry.date, maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds) == 0
        let value = offline && family != .systemLarge ? WidgetStrings.localized("离线", "Offline") : WidgetValueText.charging(presentation.charging)
        return Text(value)
            .font(.caption.weight(.medium)).lineLimit(1).minimumScaleFactor(0.68)
            .foregroundColor(presentation.charging == true ? colors.accent : colors.muted)
            .accessibilityLabel(Text(value))
    }

    private var onlineState: some View {
        let online = WidgetStatusText.onlineStatus(vehicle: presentation.vehicle, date: entry.date)
        return HStack(spacing: 4) {
            if online.isOnline { Circle().fill(colors.dot).frame(width: 6, height: 6).accessibilityHidden(true) }
            Text(online.text).font(.caption2.weight(.medium)).foregroundColor(colors.muted).lineLimit(1)
        }
    }

    @ViewBuilder
    private func locks(compact: Bool) -> some View {
        if let lock = WidgetStatusText.lockPill(vehicle: presentation.vehicle, date: entry.date) {
            let locked = presentation.vehicle?.lockState == 1
            if compact {
                Image(systemName: locked ? "lock.fill" : "lock.open.fill").accessibilityLabel(Text(lock))
            } else {
                StatePill(text: lock, colors: colors, fontSize: 11)
            }
        }
        if let seat = WidgetStatusText.seatPill(vehicle: presentation.vehicle, date: entry.date) {
            if compact {
                let closed = presentation.vehicle?.seatState == 1
                Image(systemName: closed ? "checkmark.square.fill" : "exclamationmark.square.fill")
                    .accessibilityLabel(Text(seat))
            } else {
                StatePill(text: seat, colors: colors, fontSize: 11)
            }
        }
    }

    @ViewBuilder
    private func goalRail(compact: Bool) -> some View {
        if let target = entry.design.targetKm, let km = presentation.rangeKm,
           let delta = entry.design.difference(rangeKm: km) {
            DepartureRail(rangeKm: km, targetKm: target, difference: delta, tint: colors.accent, compact: compact)
        } else if entry.design.targetKm != nil {
            Text(WidgetStrings.localized("暂无续航数据", "Range unavailable"))
                .font(.caption).foregroundColor(colors.muted)
        }
    }

    @ViewBuilder
    private var goalDelta: some View {
        if let delta = entry.design.difference(rangeKm: presentation.rangeKm) {
            let amount = "\(abs(delta)) km"
            let label = delta == 0 ? WidgetStrings.localized("已达线", "At goal")
                : (delta > 0 ? "+" : "−") + amount
            Text(label).font(.caption2.bold().monospacedDigit()).foregroundColor(colors.accent)
                .lineLimit(1).minimumScaleFactor(0.7)
                .accessibilityLabel(Text(WidgetStrings.localized("目标差额", "Range margin")))
                .accessibilityValue(Text(label))
        } else if entry.design.targetKm != nil {
            Text(WidgetStrings.missing).font(.caption2).foregroundColor(colors.muted)
                .accessibilityLabel(Text(WidgetStrings.rangeMissing))
        }
    }

    private func statCell(_ field: WidgetStatField, size: CGFloat, inline: Bool) -> some View {
        let reading = WidgetStatValue.resolve(field, vehicle: presentation.vehicle, date: entry.date,
            maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds)
        let missing = reading.value == WidgetStrings.missing
        let unit = missing || reading.unit.isEmpty ? "" : (reading.unit == "%" ? "%" : " " + reading.unit)
        let title = Text(reading.label).font(.system(size: inline ? 10 : 11, weight: .medium))
            .foregroundColor(colors.muted).lineLimit(1).minimumScaleFactor(0.68)
        let value = Text(reading.value + unit)
            .font(.system(size: size, weight: .semibold, design: .rounded).monospacedDigit())
            .foregroundColor(colors.text).lineLimit(1).minimumScaleFactor(0.62).layoutPriority(1)
        return Group {
            if inline {
                HStack(spacing: 3) { title; Spacer(minLength: 0); value }
            } else {
                VStack(spacing: 2) { title; value }
            }
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(reading.label))
        .accessibilityValue(Text(missing ? WidgetStrings.unknown : reading.value + unit))
    }

    private func statRow(_ fields: ArraySlice<WidgetStatField>, size: CGFloat, inline: Bool = false) -> some View {
        HStack(spacing: 6) {
            ForEach(fields.indices, id: \.self) { index in
                if index != fields.startIndex {
                    Rectangle().fill(colors.line).frame(width: 1, height: inline ? 12 : 24).accessibilityHidden(true)
                }
                statCell(fields[index], size: size, inline: inline)
            }
        }
    }

    private var artwork: UIImage? {
        if previewFamily != nil { return previewArt }
        return ZeehoWidgetArt.vehicleImage(ownerID: presentation.ownerID)
    }

    private var commands: [ZeehoWidgetCommand] {
        guard #available(iOS 17.0, *), let snapshot = entry.snapshot, !snapshot.isStale(at: entry.date) else { return [] }
        return ZeehoWidgetCommand.allCases.filter { command in
            entry.design.controlActions.contains(command.rawValue)
                && (family != .systemSmall || command.rawValue == entry.design.smallAction)
        }
    }

    @ViewBuilder
    private func controlRow(_ actions: [ZeehoWidgetCommand], compact: Bool) -> some View {
        if #available(iOS 17.0, *), !actions.isEmpty {
            HStack(spacing: 6) {
                ForEach(actions, id: \.self) { command in
                    ZeehoWidgetCommandButton(command: command, fontSize: compact ? 12 : 13, colors: colors,
                                             ownerID: presentation.ownerID, compact: compact)
                }
            }
            .frame(height: 44)
        }
    }

    private func small(_ size: CGSize, layout: SystemWidgetLayout) -> some View {
        let actions = layout.controls ? commands : []
        let fields = entry.statFields(for: .systemSmall)
        let crowded = size.height < 132 || dynamicType.isAccessibilitySize
        return VStack(alignment: .leading, spacing: crowded ? 0 : 3) {
            if layout.header {
                HStack(spacing: 1) {
                    VStack(alignment: .leading, spacing: 0) {
                        styleName(font: .caption.weight(.semibold))
                        styleUpdated
                        if !actions.isEmpty { goalDelta }
                    }
                    Spacer(minLength: 0)
                    refreshButton
                }
            }
            HStack(spacing: 3) {
                battery(size: actions.isEmpty ? 30 : (crowded ? 19 : 24))
                Spacer(minLength: 0)
                VStack(alignment: .trailing, spacing: 0) {
                    range(size: 14)
                    if actions.isEmpty { goalDelta }
                }
                if !actions.isEmpty {
                    let offline = presentation.vehicle?.visibleOnlineState(at: entry.date, maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds) == 0
                    Image(systemName: offline ? "wifi.slash" : WidgetValueText.chargingSymbol(presentation.charging))
                        .font(.caption2).foregroundColor(colors.muted)
                        .accessibilityLabel(Text(offline ? WidgetStrings.localized("离线", "Offline") : WidgetValueText.charging(presentation.charging)))
                }
            }
            .frame(maxHeight: .infinity)
            if actions.isEmpty {
                SOCProgress(percent: entry.visibleSOC, height: 4, colors: colors).accessibilityHidden(true)
                HStack(spacing: 3) {
                    chargingState
                    Spacer(minLength: 0)
                    locks(compact: true)
                }
                .font(.system(size: 10)).foregroundColor(colors.muted)
            }
            HStack(spacing: 4) {
                if let first = fields.first {
                    statCell(first, size: 12, inline: actions.isEmpty)
                }
                if !actions.isEmpty {
                    controlRow(actions, compact: true)
                        .frame(width: fields.isEmpty ? nil : 48)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func medium(_ size: CGSize, layout: SystemWidgetLayout) -> some View {
        let fields = entry.statFields(for: .systemMedium)
        let actions = layout.controls ? commands : []
        let compact = size.height < 136 || dynamicType.isAccessibilitySize
        let compactStats = !actions.isEmpty && (size.height < 126 || dynamicType.isAccessibilitySize)
        let inlineGoal = !actions.isEmpty || size.height < 120
        let image = layout.art ? artwork : nil
        let centered = fields.isEmpty && image == nil && actions.isEmpty
        return VStack(spacing: compact ? 1 : 4) {
            if layout.header {
                HStack(spacing: 5) {
                    VStack(alignment: .leading, spacing: 1) {
                        styleName(font: .subheadline.weight(.semibold))
                        if !centered {
                            HStack(spacing: 4) {
                                chargingState
                                locks(compact: true)
                            }.font(.caption2).foregroundColor(colors.muted)
                        }
                    }
                    Spacer(minLength: 0)
                    VStack(alignment: .trailing, spacing: 1) {
                        if !centered {
                            HStack(alignment: .firstTextBaseline, spacing: 7) {
                                battery(size: 22)
                                range(size: 17)
                            }
                        }
                        HStack(spacing: 5) {
                            if inlineGoal { goalDelta }
                            styleUpdated
                        }
                    }.layoutPriority(1)
                    refreshButton
                }
            }
            if centered {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    battery(size: 34)
                    Spacer(minLength: 0)
                    chargingState
                    range(size: 23)
                }.frame(maxHeight: .infinity)
            }
            if !inlineGoal && entry.design.targetKm != nil {
                goalRail(compact: true)
            } else if actions.isEmpty || (fields.isEmpty && image == nil) {
                SOCProgress(percent: entry.visibleSOC, height: 5, colors: colors).accessibilityHidden(true)
            }
            if !fields.isEmpty || image != nil {
                HStack(spacing: 8) {
                    if !fields.isEmpty {
                        statRow(fields[...], size: compactStats ? 13 : 15, inline: compactStats)
                    }
                    if let image {
                        WidgetVehicleArt(image: image)
                            .frame(maxWidth: fields.isEmpty ? .infinity : size.width * 0.23, maxHeight: .infinity)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            controlRow(actions, compact: size.width < 306 || dynamicType.isAccessibilitySize)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func large(_ size: CGSize, layout: SystemWidgetLayout) -> some View {
        let fields = entry.statFields(for: .systemLarge)
        let actions = layout.controls ? commands : []
        let image = layout.art ? artwork : nil
        let hasBothRows = !actions.isEmpty && !fields.isEmpty
        let compact = size.height < (hasBothRows ? 380 : 330) || dynamicType.isAccessibilitySize
        let inlineGoal = hasBothRows && (size.height < 320 || dynamicType.isAccessibilitySize)
        return VStack(alignment: .leading, spacing: compact ? 4 : 9) {
            if layout.header {
                HStack(spacing: 6) {
                    if layout.art && image == nil {
                        WidgetVehicleFallback(soc: entry.visibleSOC, tint: colors.accent, track: colors.line)
                            .frame(width: 28, height: 28)
                    }
                    styleName(font: .headline.weight(.semibold))
                    Spacer(minLength: 0)
                    if inlineGoal { goalDelta }
                    styleUpdated
                    refreshButton
                }
            }
            VStack(spacing: compact ? 4 : 10) {
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(WidgetStrings.soc).foregroundColor(colors.muted).accessibilityHidden(true)
                        battery(size: compact ? 32 : 40)
                    }
                    Spacer(minLength: 0)
                    if let image {
                        WidgetVehicleArt(image: image)
                            .frame(width: size.width * 0.28, height: compact ? 48 : 62)
                        Spacer(minLength: 0)
                    }
                    VStack(alignment: .trailing, spacing: 1) {
                        Text(WidgetStrings.range).foregroundColor(colors.muted).accessibilityHidden(true)
                        range(size: compact ? 25 : 30)
                    }
                }
                .font(.caption.weight(.medium))
                .lineLimit(1).minimumScaleFactor(0.7)
                SOCProgress(percent: entry.visibleSOC, height: 5, colors: colors).accessibilityHidden(true)
                HStack(spacing: 6) {
                    chargingState
                    Spacer(minLength: 0)
                    locks(compact: dynamicType.isAccessibilitySize)
                    onlineState
                }
                .frame(height: 22)
                if !inlineGoal { goalRail(compact: false) }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            if !fields.isEmpty {
                VStack(spacing: compact ? 6 : 10) {
                    ForEach(Array(stride(from: 0, to: fields.count, by: layout.columns)), id: \.self) { start in
                        if start > 0 {
                            Rectangle().fill(colors.line).frame(height: 1).accessibilityHidden(true)
                        }
                        statRow(fields.dropFirst(start).prefix(layout.columns), size: compact ? 15 : 17)
                    }
                }
                .padding(.horizontal, 6).padding(.vertical, compact ? 4 : 11)
                .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(colors.btnSoftBg))
            }
            controlRow(actions, compact: size.width < 306 || dynamicType.isAccessibilitySize)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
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
#if !WIDGET_VERIFICATION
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
#endif
