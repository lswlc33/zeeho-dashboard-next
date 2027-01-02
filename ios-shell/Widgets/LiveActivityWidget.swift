import ActivityKit
import Foundation
import SwiftUI
import WidgetKit
import ZeehoSystemShared

@available(iOS 16.1, *)
private struct LiveActivityPresentation {
    let state: ZeehoActivityAttributes.ContentState
    let design: SystemWidgetDesign
    let compactLeading: WidgetStatField
    let compactTrailing: WidgetStatField
    let kind: ZeehoActivityKind
    let date: Date
    let snapshot: SystemSnapshot?
    let systemIsStale: Bool

    init(_ context: ActivityViewContext<ZeehoActivityAttributes>, date: Date = Date()) {
        state = context.state
        // 旧活动可能还携带可见读数。只有活动和当前车辆的共享投影同时明示允许才展示。
        if let saved = context.state.design, !saved.lockPrivacy,
           saved.projectedOwner == context.attributes.owner.ownerIdentifierString,
           let current = try? SystemSnapshotStore.widgetSettings(expectedOwner: context.attributes.owner, waitForLock: false),
           current.design.projectedOwner == saved.projectedOwner, !current.design.lockPrivacy,
           let valid = try? context.state.snapshot.validated(expectedOwner: context.attributes.owner, now: date) {
            design = current.design
            compactLeading = current.compactLeading
            compactTrailing = current.compactTrailing
            snapshot = valid
        } else {
            design = SystemWidgetDesign()
            compactLeading = .soc
            compactTrailing = .range
            snapshot = nil
        }
        kind = SystemActivityPolicy.effectiveKind(initial: context.attributes.kind, displayKind: context.state.displayKind)
        self.date = date
        if #available(iOS 16.2, *) {
            systemIsStale = context.isStale
            return
        }
        systemIsStale = false
    }

    var vehicle: SystemVehicleSnapshot? { snapshot?.vehicle }
    var ride: SystemRideSnapshot? { kind == .ride ? snapshot?.ride : nil }
    var receipt: SystemChargeReceipt? {
        guard kind == .vehicle || kind == .charging, vehicle != nil, design.showReceipt, !design.lockPrivacy,
              let receipt = state.chargeReceipt, date < receipt.expiresAt else { return nil }
        return receipt
    }
    var recordsURL: URL? {
        guard canShowReadings, let snapshot, receipt != nil || charging else { return nil }
        return URL(string: "zeehocoui://charge-history/\(snapshot.owner.scopeID)")
    }
    var updatedAt: Int64? {
        receipt?.endedAt ?? snapshot.flatMap { SystemActivityPolicy.latestSourceAt($0, kind: kind, at: date) }
    }
    var isStale: Bool {
        // 回执是已经结束的观测区间，不是仍在充电的实时读数。
        guard receipt == nil, let snapshot = snapshot else { return false }
        return systemIsStale || date >= SystemActivityPolicy.staleDate(snapshot, kind: kind)
    }
    var offline: Bool {
        (kind == .vehicle || kind == .charging) && vehicle?.visibleOnlineState(at: date) == 0
    }
    var canShowReadings: Bool {
        !design.lockPrivacy && updatedAt != nil && !isStale && (!offline || receipt != nil)
    }
    var charging: Bool {
        !design.lockPrivacy && kind == .charging && receipt == nil && vehicle?.visibleCharging(at: date) == true
    }
    var rangeKm: Double? {
        guard (kind == .vehicle || kind == .charging), receipt == nil, canShowReadings,
              SystemSnapshotFreshness.isFresh(vehicle?.statsUpdatedAt, at: date,
                  maxAgeSeconds: SystemSnapshotFreshness.vehicleMaxAgeSeconds) else { return nil }
        return vehicle?.rangeKm
    }
    var difference: Int? { design.difference(rangeKm: rangeKm) }
    var chargeElapsed: String? {
        guard charging, let snapshot = snapshot,
              let seconds = SystemActivityPolicy.confirmedChargeElapsed(snapshot: snapshot,
                  startedAt: state.chargeStartedAt) else { return nil }
        return WidgetValueText.elapsed(seconds)
    }
    var gaugeSeconds: Double? {
        guard let gauge = snapshot?.gauge, let start = gauge.startedAt else { return nil }
        return Double(gauge.updatedAt - start) / 1000
    }
    var speed: Double? {
        guard canShowReadings else { return nil }
        if kind == .gauge { return snapshot?.gauge?.visibleSpeedKph(at: date) }
        return ride?.visibleSpeedKph(at: date)
    }

    var status: String {
        if design.lockPrivacy { return WidgetStrings.title }
        if updatedAt == nil { return WidgetStrings.activityUnavailable }
        if receipt != nil { return WidgetStrings.localized("已停止充电", "Charging stopped") }
        if isStale { return WidgetStrings.localized("等待更新", "Awaiting update") }
        if offline { return WidgetStrings.localized("车辆离线", "Vehicle offline") }
        if kind == .gauge { return WidgetStrings.nativeGauge }
        if let ride = ride {
            switch ride.state {
            case .waiting: return WidgetStrings.rideWaiting
            case .recording: return WidgetStrings.rideRecording
            case .paused: return WidgetStrings.ridePaused
            case .interrupted: return WidgetStrings.rideInterrupted
            case .ended: return WidgetStrings.rideEnded
            }
        }
        if charging, let difference = difference, difference >= 0 {
            return WidgetStrings.localized("已达线 · 仍在充电", "Target met · Charging")
        }
        if vehicle?.visibleCharging(at: date) == true { return WidgetStrings.charging }
        switch vehicle?.visibleLockState(at: date) {
        case 1?: return WidgetStrings.localized("已上锁", "Locked")
        case 0?: return WidgetStrings.localized("未上锁", "Unlocked")
        default: return WidgetValueText.charging(vehicle?.visibleCharging(at: date))
        }
    }
    var icon: String {
        if design.lockPrivacy { return "lock.fill" }
        if !canShowReadings { return offline ? "wifi.slash" : "clock" }
        if receipt != nil { return "checkmark.circle.fill" }
        if kind == .gauge { return "speedometer" }
        if let ride = ride {
            switch ride.state {
            case .waiting: return "clock"
            case .recording: return "bicycle"
            case .paused: return "pause.fill"
            case .interrupted: return "exclamationmark.circle"
            case .ended: return "checkmark.circle"
            }
        }
        if vehicle?.visibleCharging(at: date) == true { return "bolt.fill" }
        switch vehicle?.visibleLockState(at: date) {
        case 1?: return "lock.fill"
        case 0?: return "lock.open.fill"
        default: return WidgetValueText.batterySymbol(soc: vehicle?.visibleSOCPercent(at: date), charging: nil)
        }
    }
    func colors(dark: Bool) -> WidgetPalette.Colors {
        WidgetPalette.colors(dark: dark, accent: design.accent, charging: charging || receipt != nil, systemInk: false)
    }
    func tint(_ colors: WidgetPalette.Colors) -> Color {
        if design.lockPrivacy { return colors.muted }
        return !canShowReadings || ride?.state == .interrupted ? colors.warn : colors.accent
    }

    func metric(_ field: WidgetStatField) -> WidgetStatValue {
        // 以同一整数里程比较和显示，避免向上取整后读数达线、差额却为负。
        if field == .range {
            return WidgetStatValue(label: field.title, value: rangeKm.map { String(Int($0)) } ?? WidgetStrings.missing, unit: "km")
        }
        return WidgetStatValue.resolve(field, vehicle: vehicle, date: date,
            maxAgeSeconds: SystemSnapshotFreshness.vehicleMaxAgeSeconds)
    }
    var primary: WidgetStatValue {
        if let receipt = receipt {
            return WidgetStatValue(label: WidgetStrings.localized("结束电量", "Final battery"),
                value: WidgetValueText.percent(receipt.finalSOC), unit: "")
        }
        if let ride = ride, ride.state != .recording {
            return WidgetStatValue(label: WidgetStrings.elapsed, value: WidgetValueText.elapsed(ride.elapsedSeconds), unit: "")
        }
        if kind == .gauge || kind == .ride {
            return WidgetStatValue(label: WidgetStrings.speed, value: WidgetValueText.speed(speed), unit: WidgetStrings.speedUnit)
        }
        return metric(!charging && rangeKm != nil ? .range : .soc)
    }
    var details: [WidgetStatValue] {
        if let receipt = receipt {
            let start = WidgetStatValue(label: WidgetStrings.localized("起始电量", "Initial battery"),
                value: WidgetValueText.percent(receipt.initialSOC), unit: "")
            guard let first = receipt.initialRangeKm, let last = receipt.finalRangeKm else { return [start] }
            return [start, WidgetStatValue(label: WidgetStrings.localized("表显变化", "Range change"),
                value: String(format: "%+.1f", last - first), unit: "km")]
        }
        if let ride = ride {
            let gaps = WidgetStatValue(label: WidgetStrings.localized("采样间断", "Gaps"),
                value: ride.gapCount.map { String($0) } ?? WidgetStrings.missing, unit: WidgetStrings.localized("次", ""))
            guard ride.state == .recording else { return [gaps] }
            return [WidgetStatValue(label: WidgetStrings.elapsed, value: WidgetValueText.elapsed(ride.elapsedSeconds), unit: ""), gaps]
        }
        if kind == .gauge, let gauge = snapshot?.gauge {
            return [WidgetStatValue(label: WidgetStrings.localized("观测时长", "Observed"),
                        value: WidgetValueText.elapsed(gaugeSeconds), unit: ""),
                    WidgetStatValue(label: WidgetStrings.localized("信号源", "Source"),
                        value: gauge.source == .ble ? "BLE" : "GPS", unit: "")]
        }
        let main: WidgetStatField = !charging && rangeKm != nil ? .range : .soc
        let first: WidgetStatField = main == .range ? .soc : .range
        let fields: [WidgetStatField] = charging ? [.power, .current, .voltage] : [.tirePair, .voltage]
        let next = fields.lazy
            .map { self.metric($0) }.first { $0.value != WidgetStrings.missing }
        return [metric(first)] + (next.map { [$0] } ?? [])
    }

    func compact(leading: Bool) -> WidgetStatValue {
        if !canShowReadings {
            let label = design.lockPrivacy ? WidgetStrings.localized("已隐藏", "Hidden") : status
            return WidgetStatValue(label: label, value: leading ? "" : label, unit: "")
        }
        if receipt != nil {
            return leading ? primary : WidgetStatValue(label: status, value: WidgetStrings.localized("已停充", "Done"), unit: "")
        }
        if let ride = ride {
            if leading {
                return ride.state == .recording ? primary : WidgetStatValue(label: status, value: "", unit: "")
            }
            guard let elapsed = ride.elapsedSeconds else {
                return WidgetStatValue(label: WidgetStrings.elapsed, value: WidgetStrings.missing, unit: "")
            }
            return WidgetStatValue(label: WidgetStrings.elapsed, value: String(Int(elapsed / 60)),
                unit: WidgetStrings.localized("分", "min"))
        }
        if kind == .gauge {
            if leading { return primary }
            return WidgetStatValue(label: WidgetStrings.localized("观测时长", "Observed"),
                value: gaugeSeconds.map { String(Int($0 / 60)) } ?? WidgetStrings.missing,
                unit: WidgetStrings.localized("分", "min"))
        }
        if !design.autoCompact {
            return metric(leading ? compactLeading : compactTrailing)
        }
        if leading { return metric(.soc) }
        guard charging, let difference = difference else { return metric(.range) }
        let gap = WidgetStrings.localized("差", "−")
        return WidgetStatValue(label: WidgetStrings.localized("出发线", "Range goal"),
            value: difference < 0 ? "\(gap)\(-difference)" : WidgetStrings.localized("已达线", "Met"),
            unit: difference < 0 ? "km" : "")
    }
}

private struct LiveMetricText: View {
    let metric: WidgetStatValue
    let size: CGFloat

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: metric.unit == "%" ? 0 : 2) {
            Text(metric.value)
                .font(.system(size: size, weight: .semibold, design: .rounded).monospacedDigit())
            if !metric.unit.isEmpty && metric.value != WidgetStrings.missing {
                Text(metric.unit).font(.system(size: max(10, size * 0.5), weight: .medium))
            }
        }
        .lineLimit(1)
        .minimumScaleFactor(0.78)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text(metric.label))
        .accessibilityValue(Text(metric.value == WidgetStrings.missing ? WidgetStrings.unknown : "\(metric.value) \(metric.unit)"))
    }
}

@available(iOS 16.1, *)
private struct LiveActivityDetails: View {
    let presentation: LiveActivityPresentation
    let tint: Color

    var body: some View {
        if presentation.canShowReadings {
            VStack(alignment: .leading, spacing: 9) {
                HStack(alignment: .center, spacing: 10) {
                    let primary = presentation.primary
                    VStack(alignment: .leading, spacing: 0) {
                        LiveMetricText(metric: primary, size: primary.value.count > 5 ? 24 : 32)
                        if let elapsed = presentation.chargeElapsed {
                            Text(WidgetStrings.localized("观测 \(elapsed)", "Observed \(elapsed)"))
                                .font(.caption.monospacedDigit()).foregroundColor(.secondary)
                                .accessibilityLabel(Text("\(WidgetStrings.chargeElapsed) \(elapsed)"))
                        } else {
                            Text(primary.label).font(.caption).foregroundColor(.secondary).accessibilityHidden(true)
                        }
                    }
                    .layoutPriority(1)
                    ForEach(Array(presentation.details.enumerated()), id: \.offset) { _, item in
                        Spacer(minLength: 0)
                        VStack(alignment: .trailing, spacing: 3) {
                            Text(item.label).font(.caption).foregroundColor(.secondary).accessibilityHidden(true)
                            LiveMetricText(metric: item, size: 17)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                footer
            }
            .lineLimit(1)
            .minimumScaleFactor(0.78)
            .privacySensitive()
        } else {
            Text(presentation.design.lockPrivacy
                ? WidgetStrings.localized("读数已隐藏 · 解锁后在应用中查看", "Readings hidden · Unlock to view in app")
                : WidgetStrings.unavailableShort)
                .font(.subheadline).foregroundColor(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .lineLimit(2)
        }
    }

    @ViewBuilder private var footer: some View {
        if let receipt = presentation.receipt {
            let start = Date(timeIntervalSince1970: Double(receipt.startedAt) / 1000)
            let end = Date(timeIntervalSince1970: Double(receipt.endedAt) / 1000)
            let dateStyle: Date.FormatStyle.DateStyle = Calendar.current.isDate(start, inSameDayAs: end) ? .omitted : .numeric
            HStack {
                Label(WidgetStrings.localized("查看记录", "Records"), systemImage: "list.bullet.rectangle")
                Spacer(minLength: 4)
                Text("\(start.formatted(date: dateStyle, time: .shortened)) → \(end.formatted(date: dateStyle, time: .shortened))")
            }
            .font(.caption.monospacedDigit()).foregroundColor(tint)
        } else if let ride = presentation.ride {
            if ride.state == .recording, let signal = ride.lastSignalAt {
                HStack(spacing: 5) {
                    Label(WidgetStrings.localized("最近信号", "Last signal"), systemImage: "antenna.radiowaves.left.and.right")
                    WidgetSyncAge.text(signal, showsLabel: false)
                }
                .font(.caption.monospacedDigit()).foregroundColor(.secondary)
            }
        } else if presentation.kind != .gauge {
            if let goal = presentation.design.targetKm {
                if let range = presentation.rangeKm, let delta = presentation.difference {
                    DepartureRail(rangeKm: range, targetKm: goal, difference: delta, tint: tint, compact: false)
                } else {
                    Label(WidgetStrings.localized("暂无有效续航，暂停比较", "Range unavailable · Comparison paused"),
                          systemImage: "flag").font(.caption).foregroundColor(.secondary)
                }
            } else if presentation.charging, let progress = presentation.vehicle?.visibleChargeProgress(at: presentation.date) {
                HStack(spacing: 8) {
                    Text(WidgetStrings.chargeProgress)
                    ProgressView(value: progress, total: 100).tint(tint)
                    Text(WidgetValueText.percent(progress))
                }
                .font(.caption.monospacedDigit()).foregroundColor(.secondary)
            }
        }
    }
}

@available(iOS 16.1, *)
private struct LiveActivityStatus: View {
    let presentation: LiveActivityPresentation
    let tint: Color

    var body: some View {
        HStack(spacing: 5) {
            Image(systemName: presentation.icon).foregroundColor(tint).accessibilityHidden(true)
            Text(presentation.status).font(.subheadline.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.78)
        }
        .privacySensitive(!presentation.design.lockPrivacy)
    }
}

@available(iOS 16.1, *)
private struct LiveActivityStamp: View {
    let presentation: LiveActivityPresentation

    var body: some View {
        if !presentation.design.lockPrivacy, let timestamp = presentation.updatedAt {
            WidgetSyncAge.text(timestamp)
                .font(.caption.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.78)
                .foregroundColor(.secondary).privacySensitive()
        }
    }
}

@available(iOS 16.1, *)
private struct LiveActivityBanner: View {
    let presentation: LiveActivityPresentation
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        let colors = presentation.colors(dark: colorScheme == .dark)
        let tint = presentation.tint(colors)
        VStack(alignment: .leading, spacing: 9) {
            HStack(spacing: 8) {
                LiveActivityStatus(presentation: presentation, tint: tint).layoutPriority(1)
                Spacer(minLength: 0)
                LiveActivityStamp(presentation: presentation)
            }
            LiveActivityDetails(presentation: presentation, tint: tint)
        }
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
        .foregroundColor(colors.text)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .activityBackgroundTint(colors.bg)
        .activitySystemActionForegroundColor(colors.text)
        .widgetURL(presentation.recordsURL)
    }
}

@available(iOS 16.1, *)
private struct LiveActivityCompact: View {
    let presentation: LiveActivityPresentation
    let leading: Bool
    let tint: Color

    var body: some View {
        let metric = presentation.compact(leading: leading)
        let text = LiveMetricText(metric: metric, size: 14)
        let icon = Image(systemName: presentation.icon).font(.caption.weight(.semibold))
        Group {
            if metric.value.isEmpty {
                icon.accessibilityLabel(Text(metric.label))
            } else if leading {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 3) {
                        icon.accessibilityHidden(true)
                        text
                    }
                    .fixedSize()
                    text
                }
            } else {
                text
            }
        }
        .foregroundColor(leading ? tint : .white)
        .privacySensitive(!presentation.design.lockPrivacy)
    }
}

@available(iOS 16.1, *)
private struct LiveActivityMinimal: View {
    let presentation: LiveActivityPresentation
    let tint: Color

    var body: some View {
        if presentation.canShowReadings, presentation.kind == .vehicle || presentation.kind == .charging,
           let soc = presentation.receipt?.finalSOC ?? presentation.vehicle?.visibleSOCPercent(at: presentation.date) {
            ZStack {
                Circle().stroke(tint.opacity(0.25), lineWidth: 2.5)
                Circle().trim(from: 0, to: CGFloat(soc / 100))
                    .stroke(tint, style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                Text(String(format: "%.0f", soc))
                    .font(.system(size: 11, weight: .bold, design: .rounded).monospacedDigit())
                    .foregroundColor(.white)
            }
            .frame(width: 25, height: 25)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("\(presentation.status) · \(WidgetStrings.soc) \(WidgetValueText.percent(soc))"))
            .privacySensitive()
        } else {
            Image(systemName: presentation.icon).foregroundColor(tint)
                .accessibilityLabel(Text(presentation.status))
                .privacySensitive(!presentation.design.lockPrivacy)
        }
    }
}

@available(iOS 16.1, *)
struct ZeehoLiveActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: ZeehoActivityAttributes.self) { context in
            LiveActivityBanner(presentation: LiveActivityPresentation(context))
        } dynamicIsland: { context in
            let presentation = LiveActivityPresentation(context)
            let tint = presentation.tint(presentation.colors(dark: true))
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    LiveActivityStatus(presentation: presentation, tint: tint)
                        .dynamicIsland(verticalPlacement: .belowIfTooWide)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    LiveActivityStamp(presentation: presentation)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    LiveActivityDetails(presentation: presentation, tint: tint)
                        .dynamicTypeSize(...DynamicTypeSize.xLarge)
                        .padding(.top, 4)
                }
            } compactLeading: {
                LiveActivityCompact(presentation: presentation, leading: true, tint: tint)
            } compactTrailing: {
                LiveActivityCompact(presentation: presentation, leading: false, tint: tint)
            } minimal: {
                LiveActivityMinimal(presentation: presentation, tint: tint)
            }
            .keylineTint(tint)
            .widgetURL(presentation.recordsURL)
        }
    }
}
