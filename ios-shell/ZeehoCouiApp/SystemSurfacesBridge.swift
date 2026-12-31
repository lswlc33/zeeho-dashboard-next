import Foundation
import UIKit
import CoreLocation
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
                configuration["independentRefreshEnabled"] = false
                UserDefaults.standard.set(try JSONSerialization.data(withJSONObject: configuration), forKey: configurationKey)
                enabled = configuration["enabled"] as? Bool ?? false
                return response(true, "credential_revoked")
            }

            if envelope.clear != true && envelope.configuration == nil &&
                envelope.snapshot == nil && envelope.keepAliveMode == nil {
                return response(true, "configuration")
            }
            if let requestedMode = envelope.keepAliveMode, envelope.clear != true {
                guard let mode = IosKeepAliveMode(rawValue: requestedMode) else { return response(false, "invalid_mode") }
                let charging: Bool
                if mode == .off {
                    charging = false
                } else {
                    guard enabled, let owner = try? SystemSnapshotStore.currentOwner(),
                          owner.ownerIdentifierString == envelope.ownerID else { return response(false, "owner_mismatch") }
                    let snapshot = try? SystemSnapshotStore.read(expectedOwner: owner)
                    charging = snapshot?.vehicle?.visibleCharging() == true
                }
                IosLocationKeepAliveManager.shared.setMode(mode, charging: charging, requestPermission: mode != .off)
                return response(true, "keep_alive_updated")
            }

            guard envelope.clear != true, let configuration = envelope.configuration,
                  configuration.enabled else {
                UserDefaults.standard.removeObject(forKey: configurationKey)
                enabled = false
                // Stop even when revoking the former owner or its credential subsequently fails.
                IosLocationKeepAliveManager.shared.setMode(.off, charging: false, requestPermission: false)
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
            if configuration.independentRefreshEnabled != true {
                guard WidgetCredentialStore.clear() else { throw SystemSnapshotError("credential_revocation_failed") }
            } else if let credential = envelope.credential {
                guard envelope.credentialApproved == true,
                      credential.ownerID == snapshot.owner.ownerIdentifierString else {
                    return response(false, "credential_confirmation_required")
                }
                guard WidgetCredentialStore.save(credential) else {
                    return response(false, "credential_storage_unavailable")
                }
            }
            UserDefaults.standard.set(try JSONEncoder().encode(configuration), forKey: configurationKey)
            enabled = true
            lastSyncAt = SystemActivityPolicy.widgetSourceAt(snapshot)
            let mode = configuration.keepAliveMode.flatMap(IosKeepAliveMode.init(rawValue:)) ?? .off
            IosLocationKeepAliveManager.shared.setMode(mode, charging: snapshot.vehicle?.visibleCharging() == true, requestPermission: false)
            WidgetCenter.shared.reloadTimelines(ofKind: "ZeehoVehicleWidget")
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
        return response(true, queueActivity(snapshot, kind: vehicleKind(snapshot, configuration: configuration)))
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
        ]
        if enabled { runtime["lastSyncAt"] = lastSyncAt }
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
/// Uses 3km coarse accuracy + CLLocationDistanceMax so GPS radio stays off while keeping
/// the process eligible to poll charging state, record battery ledger samples, and update
/// Live Activities & Widgets. Automatically stops when charging finishes in `.charging` mode.
fileprivate final class IosLocationKeepAliveManager: NSObject, CLLocationManagerDelegate {
    static let shared = IosLocationKeepAliveManager()

    private let modeKey = "zeehocoui.ios.keepalive.mode.v1"
    private let pendingKey = "zeehocoui.ios.keepalive.pending.v1"
    private let lock = NSRecursiveLock()
    private var manager: CLLocationManager?
    private var refreshTimer: DispatchSourceTimer?
    private var currentMode: IosKeepAliveMode
    private var lastCharging = false
    private var activeFlag = false
    private var pendingRefreshTicks: [IosKeepAliveTick] = []
    private let maxPendingRefreshTicks = 8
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

    func setMode(_ newMode: IosKeepAliveMode, charging: Bool, requestPermission: Bool) {
        lock.lock()
        currentMode = newMode
        lastCharging = charging
        if newMode == .off {
            permissionUpgradeRequested = false
            pendingRefreshTicks.removeAll(keepingCapacity: true)
            persistPendingLocked()
            runtimeStatusValue = "off"
            runtimeErrorValue = ""
        }
        UserDefaults.standard.set(newMode.rawValue, forKey: modeKey)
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
        let eligible = activeFlag
        lock.unlock()
        guard eligible, let owner = try? SystemSnapshotStore.currentOwner() else { return }
        let createdAt = Int64(Date().timeIntervalSince1970 * 1000.0)
        let tick = IosKeepAliveTick(
            id: "keepalive-\(UUID().uuidString)",
            ownerID: owner.ownerIdentifierString,
            epoch: owner.scopeID,
            createdAt: createdAt,
            expiresAt: createdAt + 60_000
        )
        lock.lock()
        defer { lock.unlock() }
        guard activeFlag else { return }
        if pendingRefreshTicks.count >= maxPendingRefreshTicks {
            pendingRefreshTicks.removeFirst()
        }
        pendingRefreshTicks.append(tick)
        persistPendingLocked()
    }

    fileprivate func consumePendingRefreshTick() -> IosKeepAliveTick? {
        lock.lock(); defer { lock.unlock() }
        let now = Int64(Date().timeIntervalSince1970 * 1000.0)
        while let first = pendingRefreshTicks.first, first.expiresAt <= now {
            pendingRefreshTicks.removeFirst()
        }
        guard !pendingRefreshTicks.isEmpty else {
            persistPendingLocked()
            return nil
        }
        let tick = pendingRefreshTicks.removeFirst()
        persistPendingLocked()
        return tick
    }

    private func ensureManagerOnMain() -> CLLocationManager {
        if let existing = manager { return existing }
        let mgr = CLLocationManager()
        mgr.delegate = self
        // Lowest-power location configuration: prevents suspension without draining GPS.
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

        guard shouldRun else {
            stopOnMain(status: "waiting_for_charge")
            return
        }

        // While-Using authorization cannot keep the app eligible in the background.
        guard status == .authorizedAlways else {
            stopOnMain(status: "permission_required")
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
        let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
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
        // Location callback keeps the background runtime alive; coordinates are intentionally discarded.
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        guard mode != .off else { return }
        stopOnMain()
        lock.lock()
        runtimeStatusValue = "system_error"
        runtimeErrorValue = String(describing: type(of: error))
        lock.unlock()
    }
}

// MARK: - Live Activities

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
                $0.attributes.kind.rawValue == latest.kind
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
                         previous: ZeehoActivityAttributes.ContentState? = nil,
                         receipt: SystemChargeReceipt? = nil) -> ZeehoActivityAttributes.ContentState {
        let settings = try? SystemSnapshotStore.widgetSettings(expectedOwner: snapshot.owner)
        let stats = kind == .charging && settings?.chargingStats.isEmpty == false ? settings?.chargingStats : settings?.stats
        let continuous = previous.flatMap { SystemActivityPolicy.continuesCharge(previous: $0.snapshot, next: snapshot) ? $0 : nil }
        let baseline = kind == .charging && receipt == nil && settings?.design.showReceipt == true
            ? continuous?.chargeBaseline ?? SystemChargeObservation(snapshot, charging: true) : nil
        var design = settings?.design ?? SystemWidgetDesign()
        if settings == nil { design.lockPrivacy = true }
        return ZeehoActivityAttributes.ContentState(snapshot: snapshot,
            chargeStartedAt: SystemActivityPolicy.chargeStartedAt(kind: kind, snapshot: snapshot, previous: continuous?.chargeStartedAt),
            compactLeading: settings?.compactLeading, compactTrailing: settings?.compactTrailing,
            stats: stats?.isEmpty == false ? stats : nil, design: design, chargeBaseline: baseline, chargeReceipt: receipt)
    }

    private var recentReceipt: (owner: SystemSnapshotOwner, until: Date)?

    private func finish(_ activity: Activity<ZeehoActivityAttributes>, previous: ZeehoActivityAttributes.ContentState,
                        snapshot: SystemSnapshot?, allowReceipt: Bool) async {
        guard allowReceipt, activity.attributes.kind == .charging, let snapshot,
              activity.attributes.owner == snapshot.owner,
              let receipt = SystemChargeReceipt(first: previous.chargeBaseline, previous: previous.snapshot, stopped: snapshot) else {
            if #available(iOS 16.2, *) { await activity.end(nil, dismissalPolicy: .immediate) }
            else { await activity.end(dismissalPolicy: .immediate) }
            return
        }
        let final = content(snapshot, kind: .charging, receipt: receipt)
        let until = Date().addingTimeInterval(120)
        recentReceipt = (snapshot.owner, until)
        if #available(iOS 16.2, *) {
            await activity.end(ActivityContent(state: final, staleDate: nil), dismissalPolicy: .after(until))
        } else {
            await activity.end(using: final, dismissalPolicy: .after(until))
        }
    }

    func synchronize(_ snapshot: SystemSnapshot?, kind: ZeehoActivityKind?, generation ticket: UInt64, allowReceipt: Bool) async {
        guard status.isCurrent(ticket) else { return }
        if snapshot?.owner != recentReceipt?.owner || kind == .charging { recentReceipt = nil }
        var updatedID: String?
        for activity in Activity<ZeehoActivityAttributes>.activities {
            await gate.acquire(activity.id)
            guard status.isCurrent(ticket) else { await gate.release(activity.id); return }
            let previous: ZeehoActivityAttributes.ContentState
            if #available(iOS 16.2, *) { previous = activity.content.state }
            else { previous = activity.contentState }
            if let snapshot, let kind, activity.attributes.owner == snapshot.owner, activity.attributes.kind == kind,
               updatedID == nil, activity.activityState != .dismissed, activity.activityState != .ended {
                let next = SystemActivityPolicy.presentation(snapshot, previous: previous.snapshot, kind: kind)
                let state = content(next, kind: kind, previous: previous)
                if #available(iOS 16.2, *) {
                    await activity.update(ActivityContent(state: state, staleDate: SystemActivityPolicy.staleDate(next, kind: kind)))
                } else { await activity.update(using: state) }
                updatedID = activity.id
            } else {
                await finish(activity, previous: previous, snapshot: snapshot, allowReceipt: allowReceipt)
                if kind == nil {
                    record(.ended, owner: snapshot?.owner, kind: nil, ticket: ticket, activityID: activity.id)
                }
            }
            await gate.release(activity.id)
        }
        guard status.isCurrent(ticket), let snapshot, let kind else { return }
        if kind == .vehicle, let recentReceipt, recentReceipt.until > Date() {
            record(.ended, owner: snapshot.owner, kind: kind, ticket: ticket)
            return
        }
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
        let state = content(snapshot, kind: kind)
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
