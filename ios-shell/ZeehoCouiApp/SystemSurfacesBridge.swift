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
    private var enabled = false
    private let configurationKey = "zeehocoui.system-surfaces.configuration.v1"

    private var configurationObject: [String: Any] {
        var base: [String: Any]
        if let data = UserDefaults.standard.data(forKey: configurationKey),
           let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            base = object
        } else {
            base = [
                "enabled": false, "dualDisplay": false, "independentRefreshEnabled": false,
                "settings": ["showName": true, "showTime": true, "darkMode": -1, "stats": [], "statsHidden": false],
                "liveVehicle": false, "liveCharging": false, "liveActivityKind": NSNull(),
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
        let statsHidden: Bool?
        func bind(to owner: SystemSnapshotOwner) throws -> SystemWidgetSettings {
            try SystemWidgetSettings(accountHash: owner.accountHash ?? owner.accountVINHash,
                showName: showName ?? true, showTime: showTime ?? true, darkMode: darkMode ?? -1,
                stats: stats ?? [], statsHidden: statsHidden ?? false).validated()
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
        let chargingHint: Bool?
    }

    func synchronize(payload: String) -> String {
        lock.lock(); defer { lock.unlock() }
        guard let data = payload.data(using: .utf8), data.count <= 40 * 1024 else {
            return response(false, "payload_too_large")
        }
        do {
            let envelope = try JSONDecoder().decode(Envelope.self, from: data)
            let snapshotCharging = envelope.snapshot?.vehicle?.visibleCharging()
            let effectiveCharging = envelope.chargingHint ?? snapshotCharging

            // Standalone keep-alive mode update (works even when widget sharing is disabled).
            if let requestedMode = envelope.keepAliveMode {
                let parsed = IosKeepAliveMode(rawValue: requestedMode) ?? .off
                IosLocationKeepAliveManager.shared.setMode(parsed, charging: effectiveCharging, requestPermission: parsed != .off)
                if envelope.configuration == nil && envelope.snapshot == nil && envelope.clear != true && envelope.revokeCredential != true {
                    return response(true, "keep_alive_updated")
                }
            } else if let modeRaw = envelope.configuration?.keepAliveMode {
                let parsed = IosKeepAliveMode(rawValue: modeRaw) ?? .off
                IosLocationKeepAliveManager.shared.setMode(parsed, charging: effectiveCharging, requestPermission: false)
            } else if let charging = effectiveCharging {
                IosLocationKeepAliveManager.shared.updateChargingState(charging)
            }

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

            if envelope.readOnly == true || (envelope.clear != true && envelope.configuration == nil && envelope.snapshot == nil) {
                enabled = configurationObject["enabled"] as? Bool ?? false
                return response(true, "configuration")
            }

            generation &+= 1
            let ticket = generation
            guard envelope.clear != true, let configuration = envelope.configuration,
                  configuration.enabled else {
                UserDefaults.standard.removeObject(forKey: configurationKey)
                enabled = false
                try revoke()
                queueActivity(nil, kind: nil, ticket: ticket)
                if envelope.clear == true {
                    IosLocationKeepAliveManager.shared.updateChargingState(false)
                }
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
                guard WidgetCredentialStore.clear() else { throw SystemSnapshotError("credential_revocation_failed") }
                WidgetFetchCache.clear()
                ZeehoWidgetCommandMailbox.clear()
            }
            try SystemSnapshotStore.activate(snapshot.owner)
            try SystemSnapshotStore.write(snapshot, expectedOwner: snapshot.owner)
            if let settings = boundSettings {
                try SystemSnapshotStore.writeWidgetSettings(settings, expectedOwner: snapshot.owner)
            }
            try SystemSnapshotStore.writeDualDisplay(configuration.dualDisplay ?? false, expectedOwner: snapshot.owner)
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
            WidgetCenter.shared.reloadTimelines(ofKind: "ZeehoVehicleWidget")

            let selectedKind: ZeehoActivityKind?
            if configuration.liveCharging == true && snapshot.vehicle?.visibleCharging() == true { selectedKind = .charging }
            else if configuration.liveVehicle == true { selectedKind = .vehicle }
            else if configuration.liveVehicle != nil || configuration.liveCharging != nil { selectedKind = nil }
            else { selectedKind = configuration.liveActivityKind }
            let activityCode = queueActivity(snapshot, kind: selectedKind, ticket: ticket)
            return response(true, activityCode)
        } catch let error as SystemSnapshotError {
            enabled = false
            if SystemSnapshotStore.isAvailable() { WidgetCredentialStore.clear() }
            queueActivity(nil, kind: nil, ticket: generation)
            return response(false, error.code)
        } catch {
            enabled = false
            if SystemSnapshotStore.isAvailable() { WidgetCredentialStore.clear() }
            queueActivity(nil, kind: nil, ticket: generation)
            // Do not return exception text: decoder/storage errors can contain sensitive values.
            return response(false, "system_surface_sync_failed")
        }
    }

    /// One-shot mailbox consumption never executes a vehicle command. The COUI caller
    /// must revalidate its live session/owner, then show a fresh explicit confirmation.
    /// Also delivers internal background keep-alive refresh ticks to keep charging records & Live Activities fresh.
    func pollAction() -> String? {
        lock.lock(); defer { lock.unlock() }
        if IosLocationKeepAliveManager.shared.consumePendingRefreshTick() {
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000.0)
            let tick: [String: Any] = [
                "id": "keepalive-\(nowMs)",
                "action": "background_refresh",
                "ownerID": "",
                "createdAt": nowMs,
                "expiresAt": nowMs + 60_000,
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
        guard url.scheme == "zeehocoui", url.host == "widget-confirm" else { return }
        NotificationCenter.default.post(name: Notification.Name("ZeehoCouiWidgetConfirmationAvailable"), object: nil)
    }

    private func revoke() throws {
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
        let runtime: [String: Any] = [
            "liveActivityAuthorized": liveAuthorized,
            "liveActivityOutcome": CouiLiveActivityStatusStore.shared.latestOutcome,
            "keepAliveMode": IosLocationKeepAliveManager.shared.mode.rawValue,
            "keepAliveActive": IosLocationKeepAliveManager.shared.isActive,
            "locationAuth": IosLocationKeepAliveManager.shared.locationAuthString,
            "appGroupAvailable": SystemSnapshotStore.isAvailable(),
        ]
        var object: [String: Any] = [
            "ok": ok,
            "code": code,
            "configuration": configurationObject,
            "runtime": runtime,
        ]
        if SystemSnapshotStore.isAvailable(), let owner = try? SystemSnapshotStore.currentOwner() {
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

    private func queueActivity(_ snapshot: SystemSnapshot?, kind: ZeehoActivityKind?, ticket: UInt64) -> String {
        guard #available(iOS 16.1, *) else {
            CouiLiveActivityStatusStore.shared.record(CouiLiveActivityStatus(
                outcome: .unavailable, ownerID: snapshot?.owner.ownerIdentifierString,
                kind: kind?.rawValue, generation: ticket, activityID: nil, errorType: nil))
            return "snapshot_written_activity_unavailable"
        }
        Task { await CouiLiveActivities.shared.synchronize(snapshot, kind: kind, generation: ticket) }
        guard let kind else {
            CouiLiveActivityStatusStore.shared.record(CouiLiveActivityStatus(
                outcome: .disabled, ownerID: snapshot?.owner.ownerIdentifierString,
                kind: nil, generation: ticket, activityID: nil, errorType: nil))
            return "snapshot_written_activity_disabled"
        }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            CouiLiveActivityStatusStore.shared.record(CouiLiveActivityStatus(
                outcome: .disabled, ownerID: snapshot?.owner.ownerIdentifierString,
                kind: kind.rawValue, generation: ticket, activityID: nil, errorType: nil))
            return "snapshot_written_activity_disabled"
        }
        CouiLiveActivityStatusStore.shared.record(CouiLiveActivityStatus(
            outcome: .queued, ownerID: snapshot?.owner.ownerIdentifierString,
            kind: kind.rawValue, generation: ticket, activityID: nil, errorType: nil))
        // This is only a scheduling receipt. ActivityKit acceptance is recorded by the actor.
        return "snapshot_written_activity_queued"
    }
}

// MARK: - Background Location Keep-Alive (Off / Charging-Only / Always)

private enum IosKeepAliveMode: String {
    case off
    case charging
    case always
}

/// Low-power CoreLocation background keep-alive for iOS.
/// Uses 3km coarse accuracy + CLLocationDistanceMax so GPS radio stays off while keeping
/// the process eligible to poll charging state, record battery ledger samples, and update
/// Live Activities & Widgets. Automatically stops when charging finishes in `.charging` mode.
private final class IosLocationKeepAliveManager: NSObject, CLLocationManagerDelegate {
    static let shared = IosLocationKeepAliveManager()

    private let modeKey = "zeehocoui.ios.keepalive.mode.v1"
    private let lock = NSRecursiveLock()
    private var manager: CLLocationManager?
    private var refreshTimer: DispatchSourceTimer?
    private var currentMode: IosKeepAliveMode
    private var lastCharging = false
    private var activeFlag = false
    private var pendingRefreshTick = false

    private override init() {
        let saved = UserDefaults.standard.string(forKey: modeKey) ?? IosKeepAliveMode.off.rawValue
        currentMode = IosKeepAliveMode(rawValue: saved) ?? .off
        super.init()
    }

    var mode: IosKeepAliveMode {
        lock.lock(); defer { lock.unlock() }
        return currentMode
    }

    var isActive: Bool {
        lock.lock(); defer { lock.unlock() }
        return activeFlag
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

    func setMode(_ newMode: IosKeepAliveMode, charging: Bool?, requestPermission: Bool) {
        lock.lock()
        currentMode = newMode
        if let charging { lastCharging = charging }
        UserDefaults.standard.set(newMode.rawValue, forKey: modeKey)
        lock.unlock()
        DispatchQueue.main.async { [weak self] in
            self?.reconcileOnMain(requestPermission: requestPermission)
        }
    }

    func updateChargingState(_ charging: Bool) {
        lock.lock()
        let changed = lastCharging != charging
        lastCharging = charging
        let mode = currentMode
        lock.unlock()
        guard changed || (mode == .charging && charging != isActive) else { return }
        DispatchQueue.main.async { [weak self] in
            self?.reconcileOnMain(requestPermission: false)
        }
    }

    func consumePendingRefreshTick() -> Bool {
        lock.lock(); defer { lock.unlock() }
        guard pendingRefreshTick else { return false }
        pendingRefreshTick = false
        return true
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

        if mode == .off {
            stopOnMain()
            return
        }

        let mgr = ensureManagerOnMain()
        let status = mgr.authorizationStatus
        if requestPermission {
            switch status {
            case .notDetermined:
                mgr.requestWhenInUseAuthorization()
            case .authorizedWhenInUse:
                mgr.requestAlwaysAuthorization()
            default:
                break
            }
        }

        guard shouldRun else {
            stopOnMain()
            return
        }

        guard status == .authorizedAlways || status == .authorizedWhenInUse else {
            stopOnMain()
            return
        }

        startOnMain(mgr: mgr, intervalSeconds: charging ? 60 : 90)
    }

    private func startOnMain(mgr: CLLocationManager, intervalSeconds: Int) {
        mgr.allowsBackgroundLocationUpdates = true
        mgr.pausesLocationUpdatesAutomatically = false
        mgr.startUpdatingLocation()
        lock.lock()
        activeFlag = true
        refreshTimer?.cancel()
        let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
        timer.schedule(deadline: .now() + .seconds(intervalSeconds), repeating: .seconds(intervalSeconds))
        timer.setEventHandler { [weak self] in
            guard let self else { return }
            self.lock.lock()
            let stillActive = self.activeFlag
            if stillActive { self.pendingRefreshTick = true }
            self.lock.unlock()
        }
        refreshTimer = timer
        lock.unlock()
        timer.resume()
    }

    private func stopOnMain() {
        manager?.stopUpdatingLocation()
        lock.lock()
        activeFlag = false
        pendingRefreshTick = false
        refreshTimer?.cancel()
        refreshTimer = nil
        lock.unlock()
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let mode = self.mode
        if mode != .off && manager.authorizationStatus == .authorizedWhenInUse {
            manager.requestAlwaysAuthorization()
        }
        reconcileOnMain(requestPermission: false)
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        // Location callback keeps the background runtime alive; we never store or transmit device coordinates.
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        // Ignore transient coarse location errors; keep-alive remains governed by authorization and mode.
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

    var latestOutcome: String {
        lock.lock(); defer { lock.unlock() }
        return latest?.outcome.rawValue ?? CouiLiveActivityOutcome.idle.rawValue
    }

    func record(_ status: CouiLiveActivityStatus) {
        lock.lock()
        latest = status
        lock.unlock()
    }
}

@available(iOS 16.1, *)
private actor CouiLiveActivities {
    static let shared = CouiLiveActivities()
    private var generation: UInt64 = 0
    private var currentOwner: SystemSnapshotOwner?
    private let gate = SystemActivityOperationGate.shared

    private func record(_ outcome: CouiLiveActivityOutcome, owner: SystemSnapshotOwner?,
                        kind: ZeehoActivityKind?, ticket: UInt64, activityID: String? = nil,
                        errorType: String? = nil) {
        CouiLiveActivityStatusStore.shared.record(CouiLiveActivityStatus(
            outcome: outcome, ownerID: owner?.ownerIdentifierString, kind: kind?.rawValue,
            generation: ticket, activityID: activityID, errorType: errorType))
    }

    func synchronize(_ snapshot: SystemSnapshot?, kind: ZeehoActivityKind?, generation ticket: UInt64) async {
        guard ticket >= generation else { return }
        generation = ticket
        currentOwner = snapshot?.owner
        for activity in Activity<ZeehoActivityAttributes>.activities {
            await gate.acquire(activity.id)
            guard generation == ticket else { await gate.release(activity.id); return }
            if snapshot == nil || kind == nil || activity.attributes.owner != snapshot?.owner || activity.attributes.kind != kind {
                if #available(iOS 16.2, *) { await activity.end(nil, dismissalPolicy: .immediate) }
                else { await activity.end(dismissalPolicy: .immediate) }
                record(.ended, owner: activity.attributes.owner, kind: activity.attributes.kind,
                       ticket: ticket, activityID: activity.id)
            } else if let snapshot = snapshot, let kind = kind {
                let previous: ZeehoActivityAttributes.ContentState
                if #available(iOS 16.2, *) { previous = activity.content.state }
                else { previous = activity.contentState }
                let next = SystemActivityPolicy.presentation(snapshot, previous: previous.snapshot, kind: kind)
                let state = ZeehoActivityAttributes.ContentState(snapshot: next,
                    chargeStartedAt: SystemActivityPolicy.chargeStartedAt(kind: kind, snapshot: next, previous: previous.chargeStartedAt))
                if #available(iOS 16.2, *) {
                    await activity.update(ActivityContent(state: state, staleDate: SystemActivityPolicy.staleDate(next, kind: kind)))
                } else { await activity.update(using: state) }
                record(.updated, owner: snapshot.owner, kind: kind, ticket: ticket, activityID: activity.id)
            }
            await gate.release(activity.id)
        }
        guard ticket == generation, let snapshot = snapshot, let kind = kind,
              currentOwner == snapshot.owner else { return }
        guard !snapshot.isStale() else {
            record(.sourceStale, owner: snapshot.owner, kind: kind, ticket: ticket)
            return
        }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            record(.disabled, owner: snapshot.owner, kind: kind, ticket: ticket)
            return
        }
        if Activity<ZeehoActivityAttributes>.activities.contains(where: {
            $0.attributes.owner == snapshot.owner && $0.attributes.kind == kind && $0.activityState == .active
        }) { return }
        // Never fabricate a live activity from unknown inputs; align freshness window with snapshot TTL (900s).
        guard let source = SystemActivityPolicy.latestSourceAt(snapshot, kind: kind),
              SystemSnapshotFreshness.isFresh(source, maxAgeSeconds: kind == .ride || kind == .gauge ? 10 : 900) else {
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
        let foreground = await MainActor.run { UIApplication.shared.applicationState == .active }
        guard foreground, generation == ticket else {
            record(.requiresForeground, owner: snapshot.owner, kind: kind, ticket: ticket)
            return
        }
        let state = ZeehoActivityAttributes.ContentState(snapshot: snapshot,
            chargeStartedAt: SystemActivityPolicy.chargeStartedAt(kind: kind, snapshot: snapshot, previous: nil))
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
