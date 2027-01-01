import Foundation
import UIKit
import CoreLocation
import BackgroundTasks
import WidgetKit
import ActivityKit
import ZeehoSystemShared
import ZeehoCoui

/// The sole COUI/native boundary for iOS Widgets, Live Activities, and Background Location Keep-Alive.
/// Responses distinguish a committed snapshot from an asynchronously queued ActivityKit update.
final class IosSystemSurfaces: NSObject, IosSystemSurfacesDelegate {
    static let shared = IosSystemSurfaces()
    private let lock = NSRecursiveLock()
    private var generation: UInt64 = 0
    private var activeGauge: (session: String, snapshot: SystemSnapshot)?
    private var gaugeEnabled = false
    private var pendingChargeHistory: (owner: SystemSnapshotOwner, createdAt: Int64)?
    private var lastSyncAt: Int64?
    private lazy var enabled = configurationObject["enabled"] as? Bool ?? false
    private let configurationKey = "zeehocoui.system-surfaces.configuration.v1"

    private let chargeTaskID = "io.github.lswlc33.zeehocoui.ios.charge-check"
    private var chargeCheckScheduled = false
    private var chargeCheck: Task<Void, Never>?
    private var backgroundSampleAt: Int64?
    private var lastWidgetReload: Date?
    private var widgetCharging: Bool?
    private var widgetSOC: Int?
    private var widgetRange: Int?
    private var widgetCredentialUnavailable = false
    private var timelineCache: (owner: String, checkedAt: TimeInterval, receipt: WidgetDiagnostics.Receipt?)?

    func registerChargeChecks() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: chargeTaskID, using: .main) { [weak self] task in
            guard let self else { task.setTaskCompleted(success: false); return }
            self.chargeCheckScheduled = false
            self.scheduleChargeCheck()
            let work = Task { @MainActor in
                let success = await self.detectCharge()
                task.setTaskCompleted(success: success && !Task.isCancelled)
            }
            self.chargeCheck = work
            task.expirationHandler = { work.cancel() }
        }
    }

    // A background refresh is opportunistic. Never postpone a pending request on every snapshot.
    private func scheduleChargeCheck() {
        guard enabled, !widgetCredentialUnavailable, IosLocationKeepAliveManager.shared.mode == .charging,
              configurationObject["independentRefreshEnabled"] as? Bool == true else {
            chargeCheck?.cancel()
            chargeCheck = nil
            if chargeCheckScheduled || IosLocationKeepAliveManager.shared.mode == .off {
                BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: chargeTaskID)
            }
            chargeCheckScheduled = false
            return
        }
        guard !chargeCheckScheduled else { return }
        let request = BGAppRefreshTaskRequest(identifier: chargeTaskID)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        do {
            try BGTaskScheduler.shared.submit(request)
            chargeCheckScheduled = true
        } catch {
            chargeCheckScheduled = false
        }
    }

    @MainActor private func detectCharge() async -> Bool {
        let location = IosLocationKeepAliveManager.shared
        guard enabled, location.mode == .charging, location.locationAuthString == "always",
              configurationObject["independentRefreshEnabled"] as? Bool == true,
              let owner = try? SystemSnapshotStore.currentOwner(),
              let grant = WidgetCredentialStore.read(), grant.ownerID == owner.ownerIdentifierString else { return false }
        guard !location.isActive, UIApplication.shared.applicationState == .background else { return true }
        let result = await WidgetDataSource.load(force: true, coreOnly: true)
        guard !Task.isCancelled, enabled, location.mode == .charging, location.locationAuthString == "always",
              configurationObject["independentRefreshEnabled"] as? Bool == true,
              result.origin == .live, let snapshot = result.snapshot, snapshot.owner == owner,
              result.authorizationProof == grant.deliveryProof,
              WidgetCredentialStore.permitsDelivery(owner: owner, matching: grant),
              let charging = snapshot.vehicle?.visibleCharging(), let sampledAt = snapshot.vehicle?.chargingUpdatedAt,
              let data = UserDefaults.standard.data(forKey: configurationKey),
              let configuration = try? JSONDecoder().decode(Configuration.self, from: data) else { return false }
        if let newer = try? SystemSnapshotStore.read(expectedOwner: owner),
           (newer.vehicle?.chargingUpdatedAt ?? 0) >= sampledAt { return true }
        backgroundSampleAt = sampledAt
        location.setMode(.charging, charging: charging, requestPermission: false, observedAt: sampledAt)
        reloadWidget(snapshot, force: false)
        if activeGauge?.snapshot.isStale() != false {
            queueActivity(snapshot, kind: vehicleKind(snapshot, configuration: configuration),
                allowReceipt: configuration.allowsReceipt)
        }
        return true
    }

    private func reloadWidget(_ snapshot: SystemSnapshot, force: Bool) {
        let charging = snapshot.vehicle?.visibleCharging()
        let soc = snapshot.vehicle?.visibleSOCPercent().map { Int($0.rounded()) }
        let range = snapshot.vehicle?.visibleRange().map { Int($0.rounded()) }
        let changed = (charging != nil && charging != widgetCharging)
            || (soc != nil && soc != widgetSOC) || (range != nil && range != widgetRange)
        guard force || changed || (lastWidgetReload?.timeIntervalSinceNow ?? -300) <= -300 else { return }
        lastWidgetReload = Date()
        if let charging { widgetCharging = charging }
        widgetSOC = soc
        widgetRange = range
        WidgetCenter.shared.reloadTimelines(ofKind: "ZeehoVehicleWidget")
    }

    private var configurationObject: [String: Any] {
        var base: [String: Any]
        if let data = UserDefaults.standard.data(forKey: configurationKey),
           let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            base = object
        } else {
            base = [
                "enabled": false, "dualDisplay": false, "independentRefreshEnabled": false,
                "settings": ["showName": true, "showTime": true, "darkMode": -1, "stats": [],
                             "mediumStats": [], "statsHidden": false,
                             "chargingStats": [], "mediumChargingStats": []],
                "liveVehicle": true, "liveCharging": true, "liveActivityKind": NSNull(),
            ]
        }
        base["keepAliveMode"] = IosLocationKeepAliveManager.shared.mode.rawValue
        return base
    }

    private struct Configuration: Codable {
        let enabled: Bool
        let dualDisplay: Bool?
        let settings: Appearance?
        let liveVehicle: Bool?
        let liveCharging: Bool?
        let liveActivityKind: ZeehoActivityKind?
        let independentRefreshEnabled: Bool?
        let keepAliveMode: String?
        var allowsReceipt: Bool {
            liveCharging == true && settings?.design?.showReceipt == true && settings?.design?.lockPrivacy == false
        }
    }

    private struct Appearance: Codable {
        let showName: Bool?
        let showTime: Bool?
        let darkMode: Int?
        let stats: [WidgetStatField]?
        let mediumStats: [WidgetStatField]?
        let statsHidden: Bool?
        let chargingStats: [WidgetStatField]?
        let mediumChargingStats: [WidgetStatField]?
        let compactLeading: WidgetStatField?
        let compactTrailing: WidgetStatField?
        let design: SystemWidgetDesign?
        func bind(to owner: SystemSnapshotOwner) throws -> SystemWidgetSettings {
            try SystemWidgetSettings(accountHash: owner.accountHash ?? owner.accountVINHash,
                showName: showName ?? true, showTime: showTime ?? true, darkMode: darkMode ?? -1,
                stats: stats ?? [], mediumStats: mediumStats ?? [], statsHidden: statsHidden ?? false,
                chargingStats: chargingStats ?? [],
                mediumChargingStats: mediumChargingStats ?? [],
                compactLeading: compactLeading ?? .soc, compactTrailing: compactTrailing ?? .range,
                design: design ?? SystemWidgetDesign()).validated()
        }
    }

    private struct Envelope: Decodable {
        let readOnly: Bool?
        let forceWidgetReload: Bool?
        let snapshot: SystemSnapshot?
        let configuration: Configuration?
        let credential: WidgetCredential?
        let credentialApproved: Bool?
        let revokeCredential: Bool?
        let clear: Bool?
        let keepAliveMode: String?
        let ownerID: String?
        let vehicleArtURL: String?
        let gaugeSession: String?
        let gauge: SystemGaugeSnapshot?
    }

    func appGroupIdentifier() -> String { AppGroup.current() }

    func synchronize(payload: String) -> String {
        lock.lock(); defer { lock.unlock() }
        guard let data = payload.data(using: .utf8), data.count <= 40 * 1024 else {
            return response(false, "payload_too_large")
        }
        do {
            let envelope = try JSONDecoder().decode(Envelope.self, from: data)
            if envelope.readOnly == true {
                let snapshot = enabled ? (try? SystemSnapshotStore.readCurrent()) : nil
                lastSyncAt = snapshot.flatMap { SystemActivityPolicy.widgetSourceAt($0) }
                return response(true, "configuration")
            }
            if let session = envelope.gaugeSession { return try gaugeEvent(envelope, session: session) }
            if envelope.revokeCredential == true {
                if SystemSnapshotStore.isAvailable() {
                    guard WidgetCredentialStore.clear() else {
                        throw SystemSnapshotError("credential_revocation_failed")
                    }
                }
                var configuration = configurationObject
                widgetCredentialUnavailable = false
                configuration["independentRefreshEnabled"] = false
                UserDefaults.standard.set(try JSONSerialization.data(withJSONObject: configuration), forKey: configurationKey)
                enabled = configuration["enabled"] as? Bool ?? false
                scheduleChargeCheck()
                return response(true, "credential_revoked")
            }

            if envelope.clear != true && envelope.configuration == nil &&
                envelope.snapshot == nil && envelope.keepAliveMode == nil {
                return response(true, "configuration")
            }
            if let requestedMode = envelope.keepAliveMode, envelope.clear != true {
                guard let mode = IosKeepAliveMode(rawValue: requestedMode) else { return response(false, "invalid_mode") }
                let vehicle: SystemVehicleSnapshot?
                if mode == .off {
                    vehicle = nil
                } else {
                    guard enabled, let owner = try? SystemSnapshotStore.currentOwner(),
                          owner.ownerIdentifierString == envelope.ownerID else { return response(false, "owner_mismatch") }
                    let snapshot = try? SystemSnapshotStore.read(expectedOwner: owner)
                    vehicle = snapshot?.vehicle
                }
                IosLocationKeepAliveManager.shared.setMode(mode, charging: vehicle?.visibleCharging(),
                    requestPermission: mode != .off, observedAt: vehicle?.chargingUpdatedAt)
                if mode == .off { backgroundSampleAt = nil }
                scheduleChargeCheck()
                return response(true, "keep_alive_updated")
            }

            guard envelope.clear != true, let configuration = envelope.configuration,
                  configuration.enabled else {
                UserDefaults.standard.removeObject(forKey: configurationKey)
                enabled = false
                // Stop even when revoking the former owner or its credential subsequently fails.
                IosLocationKeepAliveManager.shared.setMode(.off, charging: false, requestPermission: false)
                scheduleChargeCheck()
                try revoke()
                queueActivity(nil, kind: nil)
                return response(true, "cleared")
            }

            guard let value = envelope.snapshot else { return response(false, "snapshot_required") }
            let snapshot = try value.validated(expectedOwner: value.owner)
            let boundSettings = try configuration.settings?.bind(to: snapshot.owner)
            if let credential = envelope.credential {
                guard configuration.independentRefreshEnabled == true, envelope.credentialApproved == true,
                      credential.ownerID == snapshot.owner.ownerIdentifierString, credential.isUsable() else {
                    return response(false, "credential_confirmation_required")
                }
            }
            // A late result must never inherit another account's credential or pending action.
            let previous = try SystemSnapshotStore.currentOwner()
            if previous != snapshot.owner {
                lastSyncAt = nil
                backgroundSampleAt = nil
                widgetCharging = nil
                pendingChargeHistory = nil
                guard WidgetCredentialStore.clear() else { throw SystemSnapshotError("credential_revocation_failed") }
                WidgetFetchCache.clear()
                ZeehoWidgetCommandMailbox.clear()
            }
            try SystemSnapshotStore.activate(snapshot.owner)
            WidgetHistoryStore.setActiveOwner(snapshot.owner.ownerIdentifierString)
            UserDefaults.standard.set(AppGroup.current(), forKey: "zeehocoui.ios.app-group.identifier.v1")
            try SystemSnapshotStore.write(snapshot, expectedOwner: snapshot.owner)
            if let settings = boundSettings {
                try SystemSnapshotStore.writeWidgetSettings(settings, expectedOwner: snapshot.owner)
            }
            try SystemSnapshotStore.writeDualDisplay(configuration.dualDisplay ?? false, expectedOwner: snapshot.owner)
            try SystemSnapshotStore.writeWidgetRefreshConfiguration(SystemWidgetRefreshConfiguration(enabled: true), expectedOwner: snapshot.owner)
            let wasUnavailable = widgetCredentialUnavailable
            if configuration.independentRefreshEnabled != true {
                widgetCredentialUnavailable = false
                guard WidgetCredentialStore.clear() else { throw SystemSnapshotError("credential_revocation_failed") }
            } else if let credential = envelope.credential {
                widgetCredentialUnavailable = !WidgetCredentialStore.save(credential)
                // A failed grant must not leave a previous grant in use or hide the committed host snapshot.
                if widgetCredentialUnavailable && !WidgetCredentialStore.clear() {
                    reloadWidget(snapshot, force: true)
                    throw SystemSnapshotError("credential_revocation_failed")
                }
            }
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys]
            let encoded = try encoder.encode(configuration)
            let changed = UserDefaults.standard.data(forKey: configurationKey) != encoded
            if changed { UserDefaults.standard.set(encoded, forKey: configurationKey) }
            enabled = true
            lastSyncAt = SystemActivityPolicy.widgetSourceAt(snapshot)
            let mode = configuration.keepAliveMode.flatMap(IosKeepAliveMode.init(rawValue:)) ?? .off
            IosLocationKeepAliveManager.shared.setMode(mode, charging: snapshot.vehicle?.visibleCharging(),
                requestPermission: false, observedAt: snapshot.vehicle?.chargingUpdatedAt)
            if mode == .charging || changed || chargeCheckScheduled { scheduleChargeCheck() }
            reloadWidget(snapshot, force: envelope.forceWidgetReload == true || changed || previous != snapshot.owner
                || wasUnavailable != widgetCredentialUnavailable)
            if #available(iOS 18.0, *), previous != snapshot.owner { ControlCenter.shared.reloadAllControls() }
            if boundSettings?.design.showArt != false, let url = envelope.vehicleArtURL {
                VehicleArtDownloader.downloadIfNeeded(url, ownerID: snapshot.owner.ownerIdentifierString)
            }

            gaugeEnabled = boundSettings?.design.liveGauge == true
            if gaugeEnabled, let current = activeGauge?.snapshot, current.owner == snapshot.owner, !current.isStale() {
                return response(true, queueActivity(current, kind: .gauge))
            }
            activeGauge = nil
            let activityCode = queueActivity(snapshot, kind: vehicleKind(snapshot, configuration: configuration),
                allowReceipt: configuration.liveCharging == true && boundSettings?.design.showReceipt == true &&
                    boundSettings?.design.lockPrivacy == false)
            return response(true, activityCode)
        } catch let error as SystemSnapshotError {
            enabled = false
            if SystemSnapshotStore.isAvailable() { WidgetCredentialStore.clear() }
            queueActivity(nil, kind: nil)
            return response(false, error.code)
        } catch {
            enabled = false
            if SystemSnapshotStore.isAvailable() { WidgetCredentialStore.clear() }
            queueActivity(nil, kind: nil)
            // Do not return exception text: decoder/storage errors can contain sensitive values.
            return response(false, "system_surface_sync_failed")
        }
    }

    private func vehicleKind(_ snapshot: SystemSnapshot, configuration: Configuration) -> ZeehoActivityKind? {
        if configuration.liveCharging == true && snapshot.vehicle?.visibleCharging() == true { return .charging }
        if configuration.liveVehicle == true { return .vehicle }
        if configuration.liveCharging == true && snapshot.vehicle?.visibleCharging() == nil { return .charging }
        if configuration.liveVehicle != nil || configuration.liveCharging != nil { return nil }
        return configuration.liveActivityKind
    }

    // Gauge samples have a ten-second lifetime. Neither CoreLocation nor BLE is started here.
    private func gaugeEvent(_ envelope: Envelope, session: String) throws -> String {
        guard #available(iOS 16.2, *) else { return response(true, "gauge_unavailable") }
        guard enabled, let owner = try SystemSnapshotStore.currentOwner(),
              owner.ownerIdentifierString == envelope.ownerID else { return response(false, "owner_mismatch") }
        if let sample = envelope.gauge {
            guard gaugeEnabled, sample.visibleSpeedKph() != nil,
                  sample.updatedAt > (activeGauge?.snapshot.capturedAt ?? 0) else { return response(true, "gauge_ignored") }
            let previous = activeGauge.flatMap { current in
                current.session == session && current.snapshot.owner == owner && sample.updatedAt < current.snapshot.expiresAt
                    ? current.snapshot.gauge : nil
            }
            let gauge = SystemGaugeSnapshot(source: sample.source, speedKph: sample.speedKph,
                updatedAt: sample.updatedAt, startedAt: previous?.startedAt ?? sample.updatedAt)
            let snap = try SystemSnapshot(owner: owner, capturedAt: sample.updatedAt,
                expiresAt: sample.updatedAt + 10_000, gauge: gauge).validated(expectedOwner: owner)
            activeGauge = (session, snap)
            return response(true, queueActivity(snap, kind: .gauge))
        }
        guard activeGauge?.session == session else { return response(true, "gauge_ignored") }
        activeGauge = nil
        guard let snapshot = try SystemSnapshotStore.read(expectedOwner: owner), !snapshot.isStale(),
              let data = UserDefaults.standard.data(forKey: configurationKey) else {
            return response(true, queueActivity(nil, kind: nil))
        }
        let configuration = try JSONDecoder().decode(Configuration.self, from: data)
        return response(true, queueActivity(snapshot, kind: vehicleKind(snapshot, configuration: configuration),
            allowReceipt: configuration.allowsReceipt))
    }

    /// One-shot mailbox consumption never executes a vehicle command. The COUI caller
    /// must revalidate its live session/owner, then show a fresh explicit confirmation.
    /// Also delivers internal background keep-alive refresh ticks to keep charging records & Live Activities fresh.
    func pollAction() -> String? {
        lock.lock(); defer { lock.unlock() }
        if let pending = pendingChargeHistory {
            pendingChargeHistory = nil
            if enabled, (try? SystemSnapshotStore.currentOwner()) == pending.owner {
                let route: [String: Any] = [
                    "id": UUID().uuidString, "action": "charge_history",
                    "ownerID": pending.owner.ownerIdentifierString, "createdAt": pending.createdAt,
                    "expiresAt": pending.createdAt + 120_000, "requiresConfirmation": false
                ]
                let data = try? JSONSerialization.data(withJSONObject: route)
                return data.flatMap { String(data: $0, encoding: .utf8) }
            }
        }
        if let pending = IosLocationKeepAliveManager.shared.consumePendingRefreshTick(),
           let owner = try? SystemSnapshotStore.currentOwner(),
           pending.ownerID == owner.ownerIdentifierString {
            // Each queued timer tick receives UUID().uuidString before it reaches this poll boundary.
            let tick: [String: Any] = [
                "id": pending.id,
                "action": "background_refresh",
                "ownerID": pending.ownerID,
                "epoch": pending.epoch,
                "createdAt": pending.createdAt,
                "expiresAt": pending.expiresAt,
                "requiresConfirmation": false,
            ]
            if let data = try? JSONSerialization.data(withJSONObject: tick) {
                return String(data: data, encoding: .utf8)
            }
        }
        guard enabled, let owner = try? SystemSnapshotStore.currentOwner(),
              let action = ZeehoWidgetCommandMailbox.consume(ownerID: owner.ownerIdentifierString) else { return nil }
        let value: [String: Any] = ["id": action.id, "action": action.action,
            "ownerID": action.ownerID, "createdAt": action.createdAt,
            "expiresAt": action.createdAt + ZeehoWidgetCommandMailbox.maxAgeMs, "requiresConfirmation": true]
        guard let data = try? JSONSerialization.data(withJSONObject: value) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    func handleOpenURL(_ url: URL) {
        // URLs carry no executable command. Only the signed shared mailbox can request confirmation.
        guard url.scheme == "zeehocoui" else { return }
        if url.host == "charge-history" {
            lock.lock(); defer { lock.unlock() }
            guard enabled, let owner = try? SystemSnapshotStore.currentOwner(),
                  url.path == "/" + owner.scopeID, url.query == nil, url.fragment == nil else { return }
            pendingChargeHistory = (owner, Int64(Date().timeIntervalSince1970 * 1000))
            return
        }
        guard url.host == "widget-confirm" else { return }
        NotificationCenter.default.post(name: Notification.Name("ZeehoCouiWidgetConfirmationAvailable"), object: nil)
    }

    private func revoke() throws {
        pendingChargeHistory = nil
        lastSyncAt = nil
        backgroundSampleAt = nil
        widgetCharging = nil
        widgetSOC = nil
        widgetRange = nil
        widgetCredentialUnavailable = false
        activeGauge = nil
        gaugeEnabled = false
        defer { if #available(iOS 18.0, *) { ControlCenter.shared.reloadAllControls() } }
        guard SystemSnapshotStore.isAvailable() else {
            WidgetCenter.shared.reloadTimelines(ofKind: "ZeehoVehicleWidget")
            return
        }
        // Revoke the active owner first so in-flight extension requests cannot commit.
        // Cleanup must report IO/Keychain failures instead of claiming successful logout.
        if let owner = try SystemSnapshotStore.currentOwner() {
            try SystemSnapshotStore.clearAccount(expectedOwner: owner)
        }
        guard try SystemSnapshotStore.currentOwner() == nil else {
            throw SystemSnapshotError("shared_revocation_failed")
        }
        guard WidgetCredentialStore.clear() else { throw SystemSnapshotError("credential_revocation_failed") }
        SystemSnapshotStore.resetAll()
        WidgetFetchCache.clear()
        ZeehoWidgetCommandMailbox.clear()
        WidgetCenter.shared.reloadTimelines(ofKind: "ZeehoVehicleWidget")
    }

    private func response(_ ok: Bool, _ code: String) -> String {
        var liveAuthorized = false
        if #available(iOS 16.1, *) {
            liveAuthorized = ActivityAuthorizationInfo().areActivitiesEnabled
        }
        let owner = try? SystemSnapshotStore.currentOwner()
        var runtime: [String: Any] = [
            "liveActivityAuthorized": liveAuthorized,
            "liveActivityGeneration": generation,
            "liveActivityOutcome": CouiLiveActivityStatusStore.shared.outcome(for: owner?.ownerIdentifierString, generation: generation),
            "keepAliveMode": IosLocationKeepAliveManager.shared.mode.rawValue,
            "keepAliveActive": IosLocationKeepAliveManager.shared.isActive,
            "keepAliveStatus": IosLocationKeepAliveManager.shared.runtimeStatus,
            "keepAliveError": IosLocationKeepAliveManager.shared.runtimeError,
            "locationAuth": IosLocationKeepAliveManager.shared.locationAuthString,
            "appGroupAvailable": SystemSnapshotStore.isAvailable(),
            "widgetCredentialUnavailable": widgetCredentialUnavailable,
        ]
        if enabled {
            runtime["lastSyncAt"] = lastSyncAt
            runtime["backgroundSampleAt"] = backgroundSampleAt
        }
        // synchronize 持锁调用；仅在只读查询时读一条回执，避免仪表采样和活动轮询频繁读盘。
        if enabled, let owner {
            let id = owner.ownerIdentifierString
            let now = ProcessInfo.processInfo.systemUptime
            if code == "configuration", timelineCache?.owner != id || now - (timelineCache?.checkedAt ?? 0) >= 4 {
                timelineCache = (id, now, WidgetDiagnostics.read(.timelineReady))
            }
            if let latest = timelineCache, latest.owner == id, let receipt = latest.receipt,
               let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String, receipt.build == build,
               receipt.ownerID == id || (receipt.ownerID == nil && receipt.hasVehicle == false) {
                runtime["widgetTimelineAt"] = receipt.recordedAt
                runtime["widgetTimelineOrigin"] = receipt.hasVehicle == true
                    ? (WidgetDataSourceResult.Origin(rawValue: receipt.origin)?.rawValue ?? "none") : "none"
                let reason: String
                switch receipt.reason {
                case "", "local_fallback": reason = ""
                case "timeline_deadline", "stale_fallback": reason = "timeout"
                case "no_credential": reason = "credential"
                case "stale_authorization", "stale_credential": reason = "changed"
                case "network": reason = "network"
                case "http_401": reason = "login"
                case "http_429": reason = "throttled"
                case "no_data", "decode", "snapshot_invalid": reason = "invalid"
                case "refresh_commit_rejected", "snapshot_store_busy", "snapshot_read_failed", "app_group_unavailable": reason = "storage"
                default: reason = receipt.reason.hasPrefix("http_") ? "server" : "failed"
                }
                runtime["widgetTimelineReason"] = reason
            }
        } else {
            timelineCache = nil
        }
        var object: [String: Any] = [
            "ok": ok,
            "code": code,
            "configuration": configurationObject,
            "runtime": runtime,
        ]
        if let owner {
            var ownerObject: [String: Any] = ["accountVINHash": owner.accountVINHash, "scopeID": owner.scopeID]
            if let accountHash = owner.accountHash { ownerObject["accountHash"] = accountHash }
            object["owner"] = ownerObject
        }
        guard let data = try? JSONSerialization.data(withJSONObject: object),
              let text = String(data: data, encoding: .utf8) else {
            return "{\"ok\":false,\"code\":\"encoding_failed\"}"
        }
        return text
    }

    @discardableResult
    private func queueActivity(_ snapshot: SystemSnapshot?, kind: ZeehoActivityKind?, allowReceipt: Bool = false) -> String {
        generation &+= 1
        let ticket = generation
        let ownerID = snapshot?.owner.ownerIdentifierString
        guard #available(iOS 16.1, *) else {
            CouiLiveActivityStatusStore.shared.record(CouiLiveActivityStatus(
                outcome: .unavailable, ownerID: ownerID, kind: kind?.rawValue,
                generation: ticket, activityID: nil, errorType: nil))
            return "snapshot_written_activity_unavailable"
        }
        let queued = kind != nil && ActivityAuthorizationInfo().areActivitiesEnabled
        // Install the receipt before the actor can finish, including when ending a prior activity.
        CouiLiveActivityStatusStore.shared.record(CouiLiveActivityStatus(
            outcome: queued ? .queued : .disabled, ownerID: ownerID, kind: kind?.rawValue,
            generation: ticket, activityID: nil, errorType: nil))
        Task { await CouiLiveActivities.shared.synchronize(snapshot, kind: queued ? kind : nil, generation: ticket,
            allowReceipt: allowReceipt && ActivityAuthorizationInfo().areActivitiesEnabled) }
        return queued ? "snapshot_written_activity_queued" : "snapshot_written_activity_disabled"
    }
}

// MARK: - Background Location Keep-Alive (Off / Charging-Only / Always)

private enum IosKeepAliveMode: String {
    case off
    case charging
    case always
}

/// A timer tick is an opaque, owner-bound one-shot event. It never carries a location.
fileprivate struct IosKeepAliveTick {
    let id: String
    let ownerID: String
    let epoch: String
    let createdAt: Int64
    let expiresAt: Int64
}

/// Low-power CoreLocation background keep-alive for iOS.
/// Coarse updates are only a scheduling opportunity; iOS may still suspend the process.
fileprivate final class IosLocationKeepAliveManager: NSObject, CLLocationManagerDelegate {
    static let shared = IosLocationKeepAliveManager()

    private let modeKey = "zeehocoui.ios.keepalive.mode.v1"
    private let pendingKey = "zeehocoui.ios.keepalive.pending.v1"
    private let lock = NSRecursiveLock()
    private var manager: CLLocationManager?
    private var refreshTimer: DispatchSourceTimer?
    private var currentMode: IosKeepAliveMode
    private var lastCharging = false
    private var lastChargeObservation: Int64 = 0
    private var lastEnqueuedAt: Int64 = 0
    private var activeFlag = false
    private var pendingRefreshTicks: [IosKeepAliveTick] = []
    private let maxPendingRefreshTicks = 1
    private var refreshIntervalSeconds: Int?
    private var permissionUpgradeRequested = false
    private var runtimeStatusValue = "off"
    private var runtimeErrorValue = ""

    private override init() {
        let saved = UserDefaults.standard.string(forKey: modeKey) ?? IosKeepAliveMode.off.rawValue
        currentMode = IosKeepAliveMode(rawValue: saved) ?? .off
        super.init()
        lock.lock()
        restorePendingLocked()
        lock.unlock()
    }

    var mode: IosKeepAliveMode {
        lock.lock(); defer { lock.unlock() }
        return currentMode
    }

    var isActive: Bool {
        lock.lock(); defer { lock.unlock() }
        return activeFlag
    }

    var runtimeStatus: String {
        lock.lock(); defer { lock.unlock() }
        return runtimeStatusValue
    }

    var runtimeError: String {
        lock.lock(); defer { lock.unlock() }
        return runtimeErrorValue
    }

    var locationAuthString: String {
        let status: CLAuthorizationStatus
        if let mgr = manager {
            status = mgr.authorizationStatus
        } else {
            status = CLLocationManager().authorizationStatus
        }
        switch status {
        case .authorizedAlways: return "always"
        case .authorizedWhenInUse: return "whenInUse"
        case .denied, .restricted: return "denied"
        default: return "notDetermined"
        }
    }

    func setMode(_ newMode: IosKeepAliveMode, charging: Bool?, requestPermission: Bool, observedAt: Int64? = nil) {
        lock.lock()
        let changed = currentMode != newMode
        currentMode = newMode
        if newMode == .off {
            lastCharging = false
            lastChargeObservation = 0
            lastEnqueuedAt = 0
        } else if let charging {
            let sample = observedAt ?? Int64(Date().timeIntervalSince1970 * 1000)
            if sample >= lastChargeObservation {
                lastCharging = charging
                lastChargeObservation = sample
            }
        }
        if newMode == .off {
            permissionUpgradeRequested = false
            pendingRefreshTicks.removeAll(keepingCapacity: true)
            persistPendingLocked()
            runtimeStatusValue = "off"
            runtimeErrorValue = ""
        }
        if changed { UserDefaults.standard.set(newMode.rawValue, forKey: modeKey) }
        lock.unlock()
        if Thread.isMainThread {
            reconcileOnMain(requestPermission: requestPermission)
        } else {
            DispatchQueue.main.async { [weak self] in
                self?.reconcileOnMain(requestPermission: requestPermission)
            }
        }
    }

    private func persistPendingLocked() {
        let rows: [[String: Any]] = pendingRefreshTicks.map { tick in
            ["id": tick.id, "ownerID": tick.ownerID, "epoch": tick.epoch,
             "createdAt": tick.createdAt, "expiresAt": tick.expiresAt]
        }
        UserDefaults.standard.set(rows, forKey: pendingKey)
    }

    private func restorePendingLocked() {
        let rows = UserDefaults.standard.array(forKey: pendingKey) as? [[String: Any]] ?? []
        pendingRefreshTicks = rows.compactMap { row in
            guard let id = row["id"] as? String, let ownerID = row["ownerID"] as? String,
                  let epoch = row["epoch"] as? String,
                  let createdAt = (row["createdAt"] as? NSNumber)?.int64Value,
                  let expiresAt = (row["expiresAt"] as? NSNumber)?.int64Value else { return nil }
            return IosKeepAliveTick(id: id, ownerID: ownerID, epoch: epoch, createdAt: createdAt, expiresAt: expiresAt)
        }
        pendingRefreshTicks = Array(pendingRefreshTicks.suffix(maxPendingRefreshTicks))
    }

    private func enqueueRefreshTick() {
        lock.lock()
        defer { lock.unlock() }
        guard activeFlag, currentMode != .off, let interval = refreshIntervalSeconds else { return }
        let createdAt = Int64(Date().timeIntervalSince1970 * 1000.0)
        // Missing fields and failed requests do not mean “unplugged”. Bound the grace period
        // here as well as on publication: a complete outage produces no snapshot at all.
        if lastCharging && createdAt - lastChargeObservation >= 15 * 60_000 {
            lastCharging = false
            reconcileOnMain(requestPermission: false)
            if !activeFlag { return }
        }
        guard UIApplication.shared.applicationState == .background,
              createdAt - lastEnqueuedAt >= Int64(interval * 1000) - 500,
              let owner = try? SystemSnapshotStore.currentOwner() else { return }
        lastEnqueuedAt = createdAt
        let tick = IosKeepAliveTick(
            id: "keepalive-\(UUID().uuidString)",
            ownerID: owner.ownerIdentifierString,
            epoch: owner.scopeID,
            createdAt: createdAt,
            expiresAt: createdAt + 60_000
        )
        pendingRefreshTicks = [tick]
        persistPendingLocked()
    }

    fileprivate func consumePendingRefreshTick() -> IosKeepAliveTick? {
        lock.lock(); defer { lock.unlock() }
        let now = Int64(Date().timeIntervalSince1970 * 1000.0)
        guard !pendingRefreshTicks.isEmpty else { return nil }
        let tick = pendingRefreshTicks.removeFirst()
        persistPendingLocked()
        guard activeFlag, currentMode != .off, tick.expiresAt > now,
              UIApplication.shared.applicationState == .background else { return nil }
        return tick
    }

    private func ensureManagerOnMain() -> CLLocationManager {
        if let existing = manager { return existing }
        let mgr = CLLocationManager()
        mgr.delegate = self
        // Ask for coarse updates; the system chooses the actual provider and execution budget.
        mgr.desiredAccuracy = kCLLocationAccuracyThreeKilometers
        mgr.distanceFilter = CLLocationDistanceMax
        mgr.pausesLocationUpdatesAutomatically = false
        mgr.allowsBackgroundLocationUpdates = true
        if #available(iOS 11.0, *) {
            mgr.showsBackgroundLocationIndicator = false
        }
        manager = mgr
        return mgr
    }

    private func reconcileOnMain(requestPermission: Bool) {
        lock.lock()
        let mode = currentMode
        let charging = lastCharging
        lock.unlock()

        let shouldRun: Bool
        switch mode {
        case .off: shouldRun = false
        case .charging: shouldRun = charging
        case .always: shouldRun = true
        }

        guard mode != .off, (try? SystemSnapshotStore.currentOwner()) != nil else {
            stopOnMain(status: "off")
            return
        }

        let mgr = ensureManagerOnMain()
        let status = mgr.authorizationStatus
        if requestPermission && status == .notDetermined {
            permissionUpgradeRequested = true
            mgr.requestWhenInUseAuthorization()
        }
        if (requestPermission || permissionUpgradeRequested) && status == .authorizedWhenInUse {
            permissionUpgradeRequested = false
            mgr.requestAlwaysAuthorization()
        }

        // While-Using authorization cannot keep the app eligible in the background.
        guard status == .authorizedAlways else {
            stopOnMain(status: "permission_required")
            return
        }

        guard shouldRun else {
            stopOnMain(status: "waiting_for_charge")
            return
        }

        startOnMain(mgr: mgr, intervalSeconds: charging ? 60 : 90)
    }

    private func startOnMain(mgr: CLLocationManager, intervalSeconds: Int) {
        mgr.allowsBackgroundLocationUpdates = true
        mgr.pausesLocationUpdatesAutomatically = false
        lock.lock()
        let alreadyActive = activeFlag
        let timerNeedsRestart = !alreadyActive || refreshIntervalSeconds != intervalSeconds || refreshTimer == nil
        if !timerNeedsRestart {
            lock.unlock()
            return
        }
        activeFlag = true
        runtimeStatusValue = "running"
        runtimeErrorValue = ""
        refreshTimer?.cancel()
        let timer = DispatchSource.makeTimerSource(queue: .main)
        timer.schedule(deadline: .now() + .seconds(intervalSeconds), repeating: .seconds(intervalSeconds))
        timer.setEventHandler { [weak self] in
            guard let self else { return }
            self.enqueueRefreshTick()
        }
        refreshTimer = timer
        refreshIntervalSeconds = intervalSeconds
        lock.unlock()
        if !alreadyActive { mgr.startUpdatingLocation() }
        timer.resume()
    }

    private func stopOnMain(status: String? = nil) {
        manager?.stopUpdatingLocation()
        lock.lock()
        activeFlag = false
        pendingRefreshTicks.removeAll(keepingCapacity: true)
        persistPendingLocked()
        refreshTimer?.cancel()
        refreshTimer = nil
        refreshIntervalSeconds = nil
        if let status {
            runtimeStatusValue = status
            if status != "system_error" { runtimeErrorValue = "" }
        }
        lock.unlock()
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        lock.lock()
        if manager.authorizationStatus == .authorizedAlways || manager.authorizationStatus == .denied || manager.authorizationStatus == .restricted {
            permissionUpgradeRequested = false
        }
        lock.unlock()
        reconcileOnMain(requestPermission: false)
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        // Discard coordinates. A wake-up may catch up one missed tick, never a backlog.
        lock.lock()
        if activeFlag { runtimeStatusValue = "running"; runtimeErrorValue = "" }
        lock.unlock()
        enqueueRefreshTick()
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        guard mode != .off, isActive else { return }
        let code = (error as? CLError)?.code
        if code == .denied {
            stopOnMain(status: "permission_required")
            return
        }
        // CoreLocation retries transient errors itself. Do not cancel the sampling timer.
        lock.lock()
        runtimeStatusValue = "system_error"
        runtimeErrorValue = code.map { String($0.rawValue) } ?? "location_error"
        lock.unlock()
    }
}

// MARK: - Live Activities

@available(iOS 16.1, *)
private extension Activity where Attributes == ZeehoActivityAttributes {
    var liveState: ZeehoActivityAttributes.ContentState {
        if #available(iOS 16.2, *) { return content.state }
        return contentState
    }
}

private enum CouiLiveActivityOutcome: String, Sendable {
    case idle
    case queued
    case unavailable
    case disabled
    case requiresForeground = "requires_foreground"
    case sourceStale = "source_stale"
    case requestFailed = "request_failed"
    case started
    case updated
    case ended
}

private struct CouiLiveActivityStatus: Sendable {
    let outcome: CouiLiveActivityOutcome
    let ownerID: String?
    let kind: String?
    let generation: UInt64
    let activityID: String?
    let errorType: String?
}

private final class CouiLiveActivityStatusStore: @unchecked Sendable {
    static let shared = CouiLiveActivityStatusStore()
    private let lock = NSLock()
    private var latest: CouiLiveActivityStatus?

    func outcome(for ownerID: String?, generation: UInt64) -> String {
        lock.lock()
        let receipt = latest
        lock.unlock()
        guard let latest = receipt, latest.generation == generation, latest.ownerID == ownerID else {
            return CouiLiveActivityOutcome.idle.rawValue
        }
        guard latest.outcome == .started || latest.outcome == .updated else { return latest.outcome.rawValue }
        guard #available(iOS 16.1, *), let activity = Activity<ZeehoActivityAttributes>.activities.first(where: {
            $0.id == latest.activityID && $0.attributes.owner.ownerIdentifierString == ownerID &&
                SystemActivityPolicy.effectiveKind(initial: $0.attributes.kind, displayKind: $0.liveState.displayKind).rawValue == latest.kind
        }) else { return CouiLiveActivityOutcome.ended.rawValue }
        let state = activity.activityState
        if #available(iOS 16.2, *), state == .stale { return CouiLiveActivityOutcome.sourceStale.rawValue }
        return state == .active ? latest.outcome.rawValue : CouiLiveActivityOutcome.ended.rawValue
    }

    func isCurrent(_ ticket: UInt64) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return latest?.generation == ticket
    }

    func record(_ status: CouiLiveActivityStatus) {
        lock.lock(); defer { lock.unlock() }
        if let latest {
            guard status.generation >= latest.generation else { return }
            if status.generation == latest.generation {
                guard latest.ownerID == status.ownerID, latest.kind == status.kind,
                      status.outcome != .queued, latest.outcome == .queued ||
                      (latest.outcome == .disabled && status.outcome == .ended) else { return }
            }
        }
        latest = status
    }
}

@available(iOS 16.1, *)
private actor CouiLiveActivities {
    static let shared = CouiLiveActivities()
    private let status = CouiLiveActivityStatusStore.shared
    private let gate = SystemActivityOperationGate.shared

    private func record(_ outcome: CouiLiveActivityOutcome, owner: SystemSnapshotOwner?,
                        kind: ZeehoActivityKind?, ticket: UInt64, activityID: String? = nil,
                        errorType: String? = nil) {
        CouiLiveActivityStatusStore.shared.record(CouiLiveActivityStatus(
            outcome: outcome, ownerID: owner?.ownerIdentifierString, kind: kind?.rawValue,
            generation: ticket, activityID: activityID, errorType: errorType))
    }

    private func content(_ snapshot: SystemSnapshot, kind: ZeehoActivityKind,
                         previous: ZeehoActivityAttributes.ContentState? = nil, previousKind: ZeehoActivityKind? = nil,
                         allowReceipt: Bool) -> ZeehoActivityAttributes.ContentState {
        let settings = try? SystemSnapshotStore.widgetSettings(expectedOwner: snapshot.owner)
        let stats = kind == .charging && settings?.chargingStats.isEmpty == false ? settings?.chargingStats : settings?.stats
        var design = settings?.design ?? SystemWidgetDesign()
        if settings == nil { design.lockPrivacy = true }
        let permitsReceipt = allowReceipt && design.showReceipt && !design.lockPrivacy
        let continuous = previous.flatMap { SystemActivityPolicy.continuesCharge(previous: $0.snapshot, next: snapshot) ? $0 : nil }
        let previousPermitted = previous?.design?.showReceipt == true && previous?.design?.lockPrivacy == false
        let priorBaseline = previousPermitted ? continuous?.chargeBaseline : nil
        let baseline = kind == .charging && permitsReceipt
            ? priorBaseline ?? SystemChargeObservation(snapshot, charging: true) : nil
        var receipt: SystemChargeReceipt?
        if kind == .vehicle, permitsReceipt, previousPermitted, let previous, let previousKind {
            receipt = SystemActivityPolicy.chargeReceipt(previousKind: previousKind, previous: previous.snapshot,
                baseline: previous.chargeBaseline, retained: previous.chargeReceipt, next: snapshot)
        }
        return ZeehoActivityAttributes.ContentState(snapshot: snapshot, displayKind: kind,
            chargeStartedAt: SystemActivityPolicy.chargeStartedAt(kind: kind, snapshot: snapshot, previous: continuous?.chargeStartedAt),
            compactLeading: settings?.compactLeading, compactTrailing: settings?.compactTrailing,
            stats: stats?.isEmpty == false ? stats : nil, design: design, chargeBaseline: baseline, chargeReceipt: receipt)
    }

    private func finish(_ activity: Activity<ZeehoActivityAttributes>, previous: ZeehoActivityAttributes.ContentState,
                        previousKind: ZeehoActivityKind, snapshot: SystemSnapshot?, allowReceipt: Bool) async {
        // 仅启用充电活动时才需要结束并延迟移除；日常车况继续在原实例内更新。
        if allowReceipt, let snapshot, activity.attributes.owner == snapshot.owner,
           SystemActivityPolicy.canReuse(previousKind, for: .vehicle) {
            let final = content(snapshot, kind: .vehicle, previous: previous, previousKind: previousKind, allowReceipt: true)
            if let until = final.chargeReceipt?.expiresAt {
                if #available(iOS 16.2, *) {
                    await activity.end(ActivityContent(state: final, staleDate: nil), dismissalPolicy: .after(until))
                } else {
                    await activity.end(using: final, dismissalPolicy: .after(until))
                }
                return
            }
        }
        if #available(iOS 16.2, *) { await activity.end(nil, dismissalPolicy: .immediate) }
        else { await activity.end(dismissalPolicy: .immediate) }
    }

    func synchronize(_ snapshot: SystemSnapshot?, kind: ZeehoActivityKind?, generation ticket: UInt64, allowReceipt: Bool) async {
        guard status.isCurrent(ticket) else { return }
        var updatedID: String?
        for activity in Activity<ZeehoActivityAttributes>.activities {
            await gate.acquire(activity.id)
            guard status.isCurrent(ticket) else { await gate.release(activity.id); return }
            let previous = activity.liveState
            let previousKind = SystemActivityPolicy.effectiveKind(initial: activity.attributes.kind, displayKind: previous.displayKind)
            if let snapshot, let kind, activity.attributes.owner == snapshot.owner,
               SystemActivityPolicy.canReuse(previousKind, for: kind), updatedID == nil,
               activity.activityState != .dismissed, activity.activityState != .ended {
                let next = SystemActivityPolicy.presentation(snapshot, previous: previous.snapshot, kind: kind)
                let state = content(next, kind: kind, previous: previous, previousKind: previousKind, allowReceipt: allowReceipt)
                guard status.isCurrent(ticket) else { await gate.release(activity.id); return }
                if #available(iOS 16.2, *) {
                    let deadline = state.chargeReceipt?.expiresAt ?? SystemActivityPolicy.staleDate(next, kind: kind)
                    await activity.update(ActivityContent(state: state, staleDate: deadline))
                } else { await activity.update(using: state) }
                updatedID = activity.id
            } else {
                await finish(activity, previous: previous, previousKind: previousKind, snapshot: snapshot,
                             allowReceipt: kind == nil && allowReceipt)
                if kind == nil {
                    record(.ended, owner: snapshot?.owner, kind: nil, ticket: ticket, activityID: activity.id)
                }
            }
            await gate.release(activity.id)
        }
        guard status.isCurrent(ticket), let snapshot, let kind else { return }
        guard !snapshot.isStale() else {
            record(.sourceStale, owner: snapshot.owner, kind: kind, ticket: ticket)
            return
        }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            record(.disabled, owner: snapshot.owner, kind: kind, ticket: ticket)
            return
        }
        // Creation requires a current observation, not just an unexpired container.
        guard let source = SystemActivityPolicy.latestSourceAt(snapshot, kind: kind),
              SystemSnapshotFreshness.isFresh(source, maxAgeSeconds: kind == .ride || kind == .gauge ? 10 : 180) else {
            record(.sourceStale, owner: snapshot.owner, kind: kind, ticket: ticket)
            return
        }
        if kind == .charging && snapshot.vehicle?.visibleCharging() != true {
            record(.sourceStale, owner: snapshot.owner, kind: kind, ticket: ticket)
            return
        }
        if kind == .ride && snapshot.ride?.state == .ended {
            record(.sourceStale, owner: snapshot.owner, kind: kind, ticket: ticket)
            return
        }
        if let updatedID {
            record(.updated, owner: snapshot.owner, kind: kind, ticket: ticket, activityID: updatedID)
            return
        }
        let foreground = await MainActor.run { UIApplication.shared.applicationState == .active }
        guard status.isCurrent(ticket) else { return }
        guard foreground else {
            record(.requiresForeground, owner: snapshot.owner, kind: kind, ticket: ticket)
            return
        }
        let state = content(snapshot, kind: kind, allowReceipt: allowReceipt)
        guard status.isCurrent(ticket) else { return }
        let attributes = ZeehoActivityAttributes(owner: snapshot.owner, kind: kind)
        do {
            let activity: Activity<ZeehoActivityAttributes>
            if #available(iOS 16.2, *) {
                activity = try Activity.request(attributes: attributes,
                    content: ActivityContent(state: state, staleDate: SystemActivityPolicy.staleDate(snapshot, kind: kind)), pushType: nil)
            } else {
                activity = try Activity.request(attributes: attributes, contentState: state, pushType: nil)
            }
            record(.started, owner: snapshot.owner, kind: kind, ticket: ticket, activityID: activity.id)
        } catch {
            // Keep the real failure observable without exposing ActivityKit error payloads.
            record(.requestFailed, owner: snapshot.owner, kind: kind, ticket: ticket,
                   errorType: String(describing: type(of: error)))
        }
    }
}
