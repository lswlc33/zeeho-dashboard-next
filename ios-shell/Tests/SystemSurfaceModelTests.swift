import Foundation
import XCTest
import ZeehoSystemShared

/// Synthetic inputs only: no App Group IO, Keychain access, networking or real identity.
final class SystemSurfaceModelTests: XCTestCase {
    private let timestamp: Int64 = 1_800_000_000_000
    private var now: Date { Date(timeIntervalSince1970: Double(timestamp) / 1000) }
    private var owner: SystemSnapshotOwner {
        SystemSnapshotOwner(scopeID: "synthetic_epoch_1", accountVINHash: String(repeating: "a", count: 64),
                            accountHash: String(repeating: "b", count: 64))
    }
    private func decode(vehicle: [String: Any], lifetime: Int64 = 180_000) throws -> SystemSnapshot {
        let object: [String: Any] = ["version": 1, "owner": ["scopeID": owner.scopeID,
            "accountVINHash": owner.accountVINHash, "accountHash": owner.accountHash!],
            "capturedAt": timestamp, "expiresAt": timestamp + lifetime, "vehicle": vehicle]
        return try JSONDecoder().decode(SystemSnapshot.self, from: JSONSerialization.data(withJSONObject: object))
    }
    func testUnknownIsNotZeroOrFalse() throws {
        let value = try decode(vehicle: ["updatedAt": timestamp])
        _ = try value.validated(expectedOwner: owner, now: now)
        XCTAssertNil(value.vehicle?.visibleSOCPercent(at: now))
        XCTAssertNil(value.vehicle?.visibleCharging(at: now))
    }
    func testWidgetReloadDetectsLateFieldsWithoutClockOnlyChanges() {
        func vehicle(_ at: Int64, tire: Double? = nil, ride: Double? = nil, unread: Int? = nil) -> SystemVehicleSnapshot {
            SystemVehicleSnapshot(socPercent: 64, socUpdatedAt: at, charging: false, chargingUpdatedAt: at,
                updatedAt: at, lastMileKm: ride, rangeKm: 31, unread: unread, tireFrontBar: tire, statsUpdatedAt: at)
        }
        let first = vehicle(timestamp - 2_000)
        let tires = vehicle(timestamp, tire: 2.1)
        XCTAssertTrue(vehicle(timestamp).hasSameWidgetContent(as: first, at: now))
        XCTAssertFalse(tires.hasSameWidgetContent(as: first, at: now))
        XCTAssertFalse(vehicle(timestamp).hasSameWidgetContent(as: tires, at: now))
        XCTAssertFalse(vehicle(timestamp, tire: 2.2).hasSameWidgetContent(as: tires, at: now))
        XCTAssertFalse(vehicle(timestamp, ride: 0).hasSameWidgetContent(as: first, at: now))
        XCTAssertFalse(vehicle(timestamp, unread: 0).hasSameWidgetContent(as: first, at: now))
        XCTAssertFalse(vehicle(timestamp).hasSameWidgetContent(as: vehicle(timestamp - 2_700_000), at: now))
    }
    func testOwnerEpochAndAccountIsolation() throws {
        let value = try decode(vehicle: ["updatedAt": timestamp])
        let anotherEpoch = SystemSnapshotOwner(scopeID: "synthetic_epoch_2", accountVINHash: owner.accountVINHash,
                                               accountHash: owner.accountHash)
        XCTAssertThrowsError(try value.validated(expectedOwner: anotherEpoch, now: now)) {
            XCTAssertEqual(($0 as? SystemSnapshotError)?.code, "snapshot_owner_mismatch")
        }
        let anotherAccount = SystemSnapshotOwner(scopeID: owner.scopeID, accountVINHash: owner.accountVINHash,
                                                 accountHash: String(repeating: "c", count: 64))
        XCTAssertFalse(owner.sharesAccount(with: anotherAccount))
    }
    func testTTLAndFutureSourcesRejected() throws {
        let overlong = try decode(vehicle: ["updatedAt": timestamp], lifetime: SystemSnapshot.maxLifetimeMs + 1)
        XCTAssertThrowsError(try overlong.validated(expectedOwner: owner, now: now))
        let futureSource = try decode(vehicle: ["updatedAt": timestamp, "socPercent": 50,
                                               "socUpdatedAt": timestamp + 1])
        XCTAssertThrowsError(try futureSource.validated(expectedOwner: owner, now: now))
    }
    func testWrapperTimestampCannotRefreshCoreMeasurement() throws {
        let value = try decode(vehicle: ["updatedAt": timestamp, "socPercent": 50,
            "socUpdatedAt": timestamp - 181_000, "statsUpdatedAt": timestamp])
        _ = try value.validated(expectedOwner: owner, now: now)
        XCTAssertNil(value.vehicle?.visibleSOCPercent(at: now))
        XCTAssertEqual(SystemActivityPolicy.widgetSourceAt(value, at: now), timestamp - 181_000)
    }
    func testWidgetTodayMileageEndsAtBeijingMidnightBeforeSampleExpiry() {
        // 2026-12-31 23:59 +08:00 → 2027-01-01 00:00 +08:00。
        let midnightMs: Int64 = 1_798_732_800_000
        let midnight = Date(timeIntervalSince1970: Double(midnightMs) / 1000)
        let before = midnightMs - 60_000
        let vehicle = SystemVehicleSnapshot(updatedAt: before, todayMileKm: 18, totalMileKm: 300, statsUpdatedAt: before)
        XCTAssertEqual(vehicle.todayMileDay?.end, midnight)
        XCTAssertEqual(vehicle.visibleTodayMile(at: midnight.addingTimeInterval(-1), maxAgeSeconds: 2700), 18)
        XCTAssertNil(vehicle.visibleTodayMile(at: midnight, maxAgeSeconds: 2700))
        XCTAssertNil(vehicle.visibleTodayMile(at: midnight.addingTimeInterval(60), maxAgeSeconds: 2700))
        XCTAssertEqual(vehicle.visibleTotalMile(at: midnight), 300)
        let next = SystemVehicleSnapshot(updatedAt: midnightMs, todayMileKm: 0, statsUpdatedAt: midnightMs)
        XCTAssertEqual(next.visibleTodayMile(at: midnight, maxAgeSeconds: 2700), 0)
        XCTAssertNil(next.visibleTodayMile(at: midnight.addingTimeInterval(2700), maxAgeSeconds: 2700))
    }
    func testWidgetCoreReadingsExpireIndependentlyAtDisplayDeadline() {
        let window: Double = 45 * 60
        let vehicle = SystemVehicleSnapshot(socPercent: 70, socUpdatedAt: timestamp - 2_700_000,
            charging: true, chargingUpdatedAt: timestamp - 2_699_000, updatedAt: timestamp,
            rangeKm: 40, statsUpdatedAt: timestamp - 2_699_000)
        XCTAssertNil(vehicle.visibleSOCPercent(at: now, maxAgeSeconds: window))
        XCTAssertEqual(vehicle.visibleCharging(at: now, maxAgeSeconds: window), true)
        XCTAssertEqual(vehicle.visibleRange(at: now, maxAgeSeconds: window), 40)
        let deadline = now.addingTimeInterval(1)
        XCTAssertNil(vehicle.visibleCharging(at: deadline, maxAgeSeconds: window))
        XCTAssertNil(vehicle.visibleRange(at: deadline, maxAgeSeconds: window))
    }
    func testSettingsRejectDuplicatesAndRestoreLegacyHiddenSlots() throws {
        let hash = try XCTUnwrap(owner.accountHash)
        let data = Data(#"{"accountHash":"\#(hash)","showName":false,"showTime":false,"statsHidden":true,"stats":["voltage","range"]}"#.utf8)
        let good = try JSONDecoder().decode(SystemWidgetSettings.self, from: data).validated()
        XCTAssertTrue(good.showName)
        XCTAssertTrue(good.showTime)
        XCTAssertFalse(good.statsHidden)
        XCTAssertEqual(good.design.statFields(for: "medium", charging: false, daily: good.mediumStats), [.voltage, .range])
        XCTAssertEqual(good.design.statFields(for: "large", charging: false, daily: good.stats).count, 6)
        let duplicate = SystemWidgetSettings(accountHash: owner.accountHash!, stats: [.soc, .soc])
        XCTAssertThrowsError(try duplicate.validated())
    }
    func testSettingsCodableRoundTripPreservesEveryField() throws {
        let value = SystemWidgetSettings(accountHash: owner.accountHash!, vehicleID: owner.ownerIdentifierString,
            darkMode: 1, stats: [.voltage, .range], mediumStats: [.integral, .unread],
            chargingStats: [.current, .power], mediumChargingStats: [.soc, .range])
        let data = try JSONEncoder().encode(value.validated())
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        XCTAssertEqual(Set(object.keys), Set(["accountHash", "vehicleID", "showName", "showTime",
                                             "darkMode", "stats", "mediumStats", "statsHidden",
                                             "chargingStats", "mediumChargingStats",
                                             "compactLeading", "compactTrailing", "design"]))
        let restored = try JSONDecoder().decode(SystemWidgetSettings.self, from: data).validated()
        XCTAssertEqual(restored, value)
        XCTAssertEqual(object["showName"] as? Bool, true)
        XCTAssertEqual(object["showTime"] as? Bool, true)
        XCTAssertEqual(object["statsHidden"] as? Bool, false)
        var legacy = object
        legacy.removeValue(forKey: "statsHidden")
        legacy.removeValue(forKey: "design")
        legacy["compactTrailing"] = "power"
        let legacyData = try JSONSerialization.data(withJSONObject: legacy)
        let compatible = try JSONDecoder().decode(SystemWidgetSettings.self, from: legacyData).validated()
        XCTAssertFalse(compatible.statsHidden)
        XCTAssertEqual(compatible.stats, value.stats)
        XCTAssertEqual(compatible.chargingStats, [.current, .power])
        XCTAssertFalse(compatible.design.autoCompact)
        XCTAssertEqual(restored.chargingStats, [.current, .power])
        XCTAssertEqual(restored.mediumStats, [.integral, .unread])
        XCTAssertEqual(restored.mediumChargingStats, [.soc, .range])
    }
    func testLegacySharedStatsListFillsTheMediumSlots() throws {
        // 旧版本只有一份共用列表：大号原样保留，中号按当年的展示口径取前两格。
        let legacy: [String: Any] = ["accountHash": owner.accountHash!,
                                     "stats": ["soc", "range", "voltage"],
                                     "chargingStats": ["current", "power", "soc"]]
        let data = try JSONSerialization.data(withJSONObject: legacy)
        let decoded = try JSONDecoder().decode(SystemWidgetSettings.self, from: data).validated()
        XCTAssertEqual(decoded.stats, [.soc, .range, .voltage])
        XCTAssertEqual(decoded.mediumStats, [.soc, .range])
        XCTAssertEqual(decoded.mediumChargingStats, [.current, .power])
    }
    func testLegacyDesignPreservesSettingsWithoutRetiredDistances() throws {
        let hash = try XCTUnwrap(owner.accountHash)
        let legacy = Data(#"""
        {"accountHash":"\#(hash)","design":{"smallStyle":"line","mediumStyle":"controls",
        "tripKm":40,"reserveKm":10,"largeArt":false,"smallStat":"voltage"}}
        """#.utf8)
        let settings = try JSONDecoder().decode(SystemWidgetSettings.self, from: legacy).validated()
        XCTAssertEqual(settings.design.smallStyle, "line")
        XCTAssertEqual(settings.design.mediumStyle, "controls")
        XCTAssertEqual(settings.design.largeArt, false)
        XCTAssertEqual(settings.design.smallStat, "voltage")
        XCTAssertTrue(settings.design.lockPrivacy)
        let encoded = try JSONEncoder().encode(settings)
        let json = String(decoding: encoded, as: UTF8.self)
        XCTAssertFalse(json.contains("tripKm"))
        XCTAssertFalse(json.contains("reserveKm"))
        XCTAssertEqual(try JSONDecoder().decode(SystemWidgetSettings.self, from: encoded).validated(), settings)
    }
    func testOldStatisticsCannotExpireFreshSOCOrReviveOldSOC() throws {
        let old = timestamp - 240_000
        let fresh = try decode(vehicle: ["updatedAt": timestamp, "socPercent": 50, "socUpdatedAt": timestamp,
            "rangeKm": 40, "statsUpdatedAt": old, "charging": true, "chargingUpdatedAt": old], lifetime: 900_000)
        XCTAssertEqual(SystemActivityPolicy.staleDate(fresh, kind: .vehicle), now.addingTimeInterval(180))
        XCTAssertNil(fresh.vehicle?.visibleCharging(at: now))
        let stale = try decode(vehicle: ["updatedAt": timestamp, "socPercent": 50, "socUpdatedAt": old,
            "rangeKm": 40, "statsUpdatedAt": timestamp])
        XCTAssertLessThan(SystemActivityPolicy.staleDate(stale, kind: .vehicle), now)
    }
    func testVehicleActivityChangesDisplayWithoutSwitchingFamilies() {
        XCTAssertTrue(SystemActivityPolicy.canReuse(.vehicle, for: .charging))
        XCTAssertTrue(SystemActivityPolicy.canReuse(.charging, for: .vehicle))
        XCTAssertFalse(SystemActivityPolicy.canReuse(.charging, for: .gauge))
        XCTAssertFalse(SystemActivityPolicy.canReuse(.ride, for: .vehicle))
        XCTAssertEqual(SystemActivityPolicy.effectiveKind(initial: .vehicle, displayKind: .charging), .charging)
        XCTAssertEqual(SystemActivityPolicy.effectiveKind(initial: .charging, displayKind: .vehicle), .vehicle)
        XCTAssertEqual(SystemActivityPolicy.effectiveKind(initial: .charging, displayKind: nil), .charging)
        XCTAssertEqual(SystemActivityPolicy.effectiveKind(initial: .gauge, displayKind: .vehicle), .gauge)
    }
    #if os(iOS)
    @available(iOS 16.1, *)
    func testLegacyActivityDecodesWithoutDisplayKind() throws {
        let snapshot = try decode(vehicle: ["updatedAt": timestamp])
        let legacy = try JSONEncoder().encode(["snapshot": snapshot])
        let decoded = try JSONDecoder().decode(ZeehoActivityAttributes.ContentState.self, from: legacy)
        XCTAssertNil(decoded.displayKind)
        let current = ZeehoActivityAttributes.ContentState(snapshot: snapshot, displayKind: .charging)
        let data = try JSONEncoder().encode(current)
        XCTAssertEqual(try JSONDecoder().decode(ZeehoActivityAttributes.ContentState.self, from: data), current)
    }
    #endif
    func testChargeReceiptRequiresFreshContinuousStop() throws {
        func sample(_ time: Int64, _ soc: Int, _ charging: Bool, online: Int = 1) throws -> SystemSnapshot {
            try decode(vehicle: ["updatedAt": time, "socPercent": soc, "socUpdatedAt": time,
                "charging": charging, "chargingUpdatedAt": time, "online": online, "statsUpdatedAt": time])
        }
        let first = try sample(timestamp - 60_000, 55, true)
        let baseline = try XCTUnwrap(SystemChargeObservation(first, charging: true, at: now))
        let stopped = try sample(timestamp, 58, false)
        let receipt = try XCTUnwrap(SystemChargeReceipt(first: baseline, previous: first, stopped: stopped, at: now))
        XCTAssertEqual(receipt.finalSOC, 58)
        XCTAssertNil(receipt.finalRangeKm)
        for invalid in [try sample(timestamp, 58, true), try sample(timestamp, 58, false, online: 0),
                        try sample(timestamp, 54, false), try sample(timestamp - 60_000, 58, false)] {
            XCTAssertNil(SystemChargeReceipt(first: baseline, previous: first, stopped: invalid, at: now))
        }
        let gap = try sample(timestamp - 180_000, 55, true)
        XCTAssertFalse(SystemActivityPolicy.continuesCharge(previous: gap, next: stopped))
    }
    func testInPlaceReceiptDoesNotRestartOrCrossOwners() throws {
        let start = timestamp - 60_000
        let first = try decode(vehicle: ["updatedAt": start, "socPercent": 55, "socUpdatedAt": start,
            "charging": true, "chargingUpdatedAt": start])
        let baseline = try XCTUnwrap(SystemChargeObservation(first, charging: true, at: now))
        let stopped = try decode(vehicle: ["updatedAt": timestamp, "socPercent": 58, "socUpdatedAt": timestamp,
            "charging": false, "chargingUpdatedAt": timestamp])
        let unknown = try decode(vehicle: ["updatedAt": timestamp, "socPercent": 58, "socUpdatedAt": timestamp])
        XCTAssertNil(SystemActivityPolicy.chargeReceipt(previousKind: .charging, previous: first,
            baseline: baseline, retained: nil, next: unknown, at: now))
        let receipt = try XCTUnwrap(SystemActivityPolicy.chargeReceipt(previousKind: .charging, previous: first,
            baseline: baseline, retained: nil, next: stopped, at: now))
        XCTAssertEqual(receipt.expiresAt, now.addingTimeInterval(120))
        func retained(_ next: SystemSnapshot, after seconds: TimeInterval) -> SystemChargeReceipt? {
            SystemActivityPolicy.chargeReceipt(previousKind: .vehicle, previous: stopped, baseline: nil,
                retained: receipt, next: next, at: now.addingTimeInterval(seconds))
        }
        XCTAssertEqual(retained(stopped, after: 119), receipt)
        XCTAssertNil(retained(stopped, after: 120))
        let resumed = try decode(vehicle: ["updatedAt": timestamp, "charging": true, "chargingUpdatedAt": timestamp])
        XCTAssertNil(retained(resumed, after: 1))
        let other = SystemSnapshotOwner(scopeID: "synthetic_epoch_2", accountVINHash: owner.accountVINHash,
                                        accountHash: owner.accountHash)
        XCTAssertNil(retained(SystemSnapshot(owner: other, capturedAt: timestamp, expiresAt: stopped.expiresAt,
            vehicle: stopped.vehicle), after: 1))
    }
    func testGaugeDeadlineAndSegmentBounds() throws {
        func gauge(_ start: Int64) -> SystemSnapshot {
            SystemSnapshot(owner: owner, capturedAt: timestamp, expiresAt: timestamp + 10_000,
                gauge: SystemGaugeSnapshot(source: .ble, speedKph: 12, updatedAt: timestamp, startedAt: start))
        }
        let current = try gauge(timestamp - 8_000).validated(expectedOwner: owner, now: now)
        XCTAssertEqual(current.gauge?.visibleSpeedKph(at: now), 12)
        XCTAssertNil(current.gauge?.visibleSpeedKph(at: now.addingTimeInterval(10)))
        XCTAssertThrowsError(try gauge(timestamp + 1).validated(expectedOwner: owner, now: now))
    }
    func testCredentialTimeAndMaterialIsolation() {
        let value = WidgetCredential(ownerID: owner.ownerIdentifierString, vin: "SYNTHETIC_ONLY",
            token: "synthetic-token", appID: "synthetic-app", appSecret: "synthetic-secret", updatedAt: timestamp)
        XCTAssertTrue(value.isUsable(at: now))
        XCTAssertFalse(value.isUsable(at: now.addingTimeInterval(30 * 24 * 3600)))
        var rotated = value; rotated.token = "synthetic-rotated-token"
        XCTAssertFalse(value.matchesMaterial(rotated))
    }
    func testIsolatedGroupNeverProbesLegacyContainer() {
        var probed: [String] = []
        let identifier = AppGroup.current(containerProbe: { candidate in
            probed.append(candidate)
            XCTAssertFalse(candidate.hasPrefix("group.io.github.lswlc33.dashboard"), "must never probe legacy dashboard group")
            return nil
        })
        XCTAssertEqual(identifier, "group.io.github.lswlc33.zeehocoui.ios")
        XCTAssertTrue(probed.contains("group.io.github.lswlc33.zeehocoui.ios"))
    }
}
