import Foundation
import UIKit
import WidgetKit
import ActivityKit
import ZeehoSystemShared
import ZeehoCoui

/// The sole COUI/native boundary. No web bridge, account store, or vehicle-control client.
/// Responses distinguish a committed snapshot from an asynchronously queued ActivityKit update.
final class IosSystemSurfaces: NSObject, IosSystemSurfacesDelegate {
    static let shared = IosSystemSurfaces()
    private let lock = NSRecursiveLock()
    private var generation: UInt64 = 0
    private var enabled = false
    private let configurationKey = "zeehocoui.system-surfaces.configuration.v1"
    private var configurationObject: [String: Any] {
        guard let data = UserDefaults.standard.data(forKey: configurationKey),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return ["enabled": false, "dualDisplay": false, "independentRefreshEnabled": false,
                    "settings": ["showName": true, "showTime": true, "darkMode": -1, "stats": [], "statsHidden": false],
                    "liveVehicle": false, "liveCharging": false, "liveActivityKind": NSNull()]
        }
        return object
    }
    private struct Configuration: Codable {
        let enabled: Bool
        let dualDisplay: Bool?
        let settings: Appearance?
        let liveVehicle: Bool?
        let liveCharging: Bool?
        let liveActivityKind: ZeehoActivityKind?
        let independentRefreshEnabled: Bool?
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
    }

    func synchronize(payload: String) -> String {
        lock.lock(); defer { lock.unlock() }
        guard let data = payload.data(using: .utf8), data.count <= 40 * 1024 else {
            return response(false, "payload_too_large")
        }
        do {
            let envelope = try JSONDecoder().decode(Envelope.self, from: data)
            if envelope.revokeCredential == true {
                guard WidgetCredentialStore.clear() else {
                    throw SystemSnapshotError("credential_revocation_failed")
                }
                var configuration = configurationObject
                configuration["independentRefreshEnabled"] = false
                UserDefaults.standard.set(try JSONSerialization.data(withJSONObject: configuration), forKey: configurationKey)
                enabled = configuration["enabled"] as? Bool ?? false
                return response(true, "credential_revoked")
            }
            if envelope.readOnly == true || (envelope.clear != true && envelope.configuration == nil && envelope.snapshot == nil) {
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
            WidgetCredentialStore.clear()
            queueActivity(nil, kind: nil, ticket: generation)
            return response(false, error.code)
        } catch {
            enabled = false
            WidgetCredentialStore.clear()
            queueActivity(nil, kind: nil, ticket: generation)
            // Do not return exception text: decoder/storage errors can contain sensitive values.
            return response(false, "system_surface_sync_failed")
        }
    }

    /// One-shot mailbox consumption never executes a vehicle command. The COUI caller
    /// must revalidate its live session/owner, then show a fresh explicit confirmation.
    func pollAction() -> String? {
        lock.lock(); defer { lock.unlock() }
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
        var object: [String: Any] = ["ok": ok, "code": code, "configuration": configurationObject]
        if let owner = try? SystemSnapshotStore.currentOwner() {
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

private enum CouiLiveActivityOutcome: String, Sendable {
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
        // Never fabricate a live activity from unknown inputs; source timestamps retain their age.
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
