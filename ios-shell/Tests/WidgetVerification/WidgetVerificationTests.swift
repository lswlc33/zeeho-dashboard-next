import Foundation
import SwiftUI
import UIKit
import WidgetKit
import XCTest
@testable import ZeehoSystemShared

#if WIDGET_PROBE
final class WidgetChannelProbeTests: XCTestCase {
    func testIntentionalFailure() { XCTFail("WidgetVerification negative control") }
}
#endif

/// The verification target alone compiles these synthetic samples. No provider, command or intent is run.
final class WidgetVerificationTests: XCTestCase {
    private let owner = SystemSnapshotOwner(scopeID: "synthetic_widget",
        accountVINHash: String(repeating: "a", count: 64), accountHash: String(repeating: "b", count: 64))
    private let daily: [WidgetStatField] = [.total, .tireFront, .tireRear, .voltage, .today, .last]
    private let plugged: [WidgetStatField] = [.voltage, .current, .power, .total, .tireFront, .tireRear]

    private func sample(art: Bool = false, controls: Bool = false, dark: Bool = false,
                        charging: Bool = false, missingRange: Bool = false,
                        voltage: Double? = 72, lastRideMinutes: Double? = nil) throws -> ZeehoVehicleEntry {
        let clock = Calendar(identifier: .gregorian)
        let now = try XCTUnwrap(clock.date(from: DateComponents(year: 2027, month: 1, day: 2, hour: 9, minute: 12)))
        let stamp = Int64(now.timeIntervalSince1970 * 1000)
        let vehicle = SystemVehicleSnapshot(name: "示例车辆", socPercent: charging ? 63 : 72,
            socUpdatedAt: stamp, charging: charging, chargingUpdatedAt: stamp, updatedAt: stamp,
            voltage: voltage, current: charging ? 2 : nil, power: charging ? 144 : nil,
            lockState: 1, seatState: 1, online: 1, todayMileKm: 8, lastMileKm: 3,
            lastRideMinutes: lastRideMinutes, totalMileKm: 1234,
            rangeKm: missingRange ? nil : (charging ? 39 : 48), tireFrontBar: 2.1, tireRearBar: 2.3, statsUpdatedAt: stamp)
        let snapshot = try SystemSnapshot(owner: owner, capturedAt: stamp, expiresAt: stamp + 180_000,
            vehicle: vehicle).validated(expectedOwner: owner, now: now)
        var entry = ZeehoVehicleEntry(date: now, snapshot: snapshot, requiresRefresh: false)
        entry.darkMode = dark ? 1 : 0
        entry.stats = daily
        entry.mediumStats = Array(daily.prefix(2))
        entry.chargingStats = plugged
        entry.mediumChargingStats = Array(plugged.prefix(2))
        entry.design.mediumArt = art
        entry.design.largeArt = art
        entry.design.smallControls = controls
        entry.design.mediumControls = controls
        entry.design.largeControls = controls
        entry.design.smallStat = "total"
        entry.design.smallChargingStat = "voltage"
        entry.design.smallAction = "horn"
        entry.design.controlActions = ["horn", "seat", "loud"]
        return entry
    }

    func testLegacySettingsDoNotOpenLockScreen() throws {
        let hash = try XCTUnwrap(owner.accountHash)
        let data = Data(#"{"accountHash":"\#(hash)","showTime":false,"statsHidden":true,"stats":["total","voltage"]}"#.utf8)
        let settings = try JSONDecoder().decode(SystemWidgetSettings.self, from: data).validated()
        XCTAssertTrue(settings.design.lockPrivacy)
        XCTAssertTrue(settings.showTime)
        XCTAssertFalse(settings.statsHidden)
        XCTAssertTrue(WidgetVehicleClient.requestedFields(settings, owner: owner, charging: false).contains(.voltage))
        XCTAssertEqual(settings.mediumStats, [.total, .voltage])
        let partial = Data(#"{"accountHash":"\#(hash)","stats":["voltage","retired","range"],"design":{"smallStyle":"line"}}"#.utf8)
        let migrated = try JSONDecoder().decode(SystemWidgetSettings.self, from: partial).validated()
        XCTAssertEqual(migrated.stats, [.voltage, .total, .range])
        XCTAssertEqual(migrated.design.smallStyle, "line")
        XCTAssertTrue(migrated.design.lockPrivacy)
    }

    func testLegacyLayoutsYieldToIndependentSwitches() throws {
        for style in ["garage", "line", "digital", "controls"] {
            for art in [false, true] {
                let data = Data(#"{"smallStyle":"\#(style)","mediumStyle":"\#(style)","largeStyle":"\#(style)","showArt":\#(art),"smallControls":null}"#.utf8)
                let design = try JSONDecoder().decode(SystemWidgetDesign.self, from: data)
                let small = design.layout(for: "small")
                XCTAssertEqual(small.slots, 1)
                XCTAssertFalse(small.art)
                XCTAssertEqual(small.controls, style == "controls")
                XCTAssertEqual(design.layout(for: "medium").art, art && style == "garage")
                XCTAssertEqual(design.layout(for: "large").art, art && (style == "garage" || style == "line"))
                for size in ["medium", "large"] {
                    XCTAssertEqual(design.layout(for: size).controls, style == "garage" || style == "controls")
                }
                let encoded = try JSONEncoder().encode(design)
                XCTAssertFalse(String(decoding: encoded, as: UTF8.self).contains("smallControls"))
            }
        }
        let mixed = Data(#"{"smallStyle":"controls","largeStyle":"line","largeArt":false,"smallControls":false,"mediumControls":false,"largeControls":true}"#.utf8)
        let restored = try JSONDecoder().decode(SystemWidgetDesign.self, from: mixed)
        XCTAssertFalse(restored.layout(for: "small").controls)
        XCTAssertTrue(restored.layout(for: "medium").art)
        XCTAssertFalse(restored.layout(for: "medium").controls)
        XCTAssertFalse(restored.layout(for: "large").art)
        XCTAssertTrue(restored.layout(for: "large").controls)
        XCTAssertTrue(restored.controlActions.isEmpty)
    }

    func testIndependentSmallSlotsSurviveEncoding() throws {
        let design = try sample(art: true, controls: true).design
        let before = try SystemWidgetSettings(accountHash: XCTUnwrap(owner.accountHash),
            vehicleID: owner.ownerIdentifierString, design: design).validated()
        let encoded = try JSONEncoder().encode(before)
        let after = try JSONDecoder().decode(SystemWidgetSettings.self, from: encoded).validated()
        XCTAssertEqual(after.design, design)
        XCTAssertEqual(after.design.smallStat, "total")
        XCTAssertEqual(after.design.smallChargingStat, "voltage")
        XCTAssertEqual(after.design.smallAction, "horn")
    }

    func testUnconfiguredChargingGroupInheritsEachDailyChoice() throws {
        var entry = try sample(controls: true, charging: true)
        entry.design.smallChargingStat = ""
        entry.chargingStats = []
        entry.mediumChargingStats = []
        XCTAssertEqual(entry.statFields(for: .systemSmall), [.total])
        XCTAssertEqual(entry.statFields(for: .systemMedium), Array(daily.prefix(2)))
        XCTAssertEqual(entry.statFields(for: .systemLarge), daily)
    }

    func testExpiredCoreDoesNotChooseChargingSlotsOrSupplyNumbers() throws {
        let source = try sample(charging: true, lastRideMinutes: 125)
        var expired = ZeehoVehicleEntry(date: source.date.addingTimeInterval(2700), snapshot: source.snapshot,
            requiresRefresh: true)
        expired.design = source.design
        XCTAssertNil(expired.presentation.charging)
        XCTAssertNil(expired.presentation.soc)
        XCTAssertNil(expired.presentation.rangeKm)
        for field in [WidgetStatField.voltage, .duration] {
            let reading = WidgetStatValue.resolve(field, vehicle: expired.presentation.vehicle, date: expired.date,
                maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds)
            XCTAssertEqual(reading.mediumParts(for: field).map { $0.number + $0.suffix }.joined(), WidgetStrings.missing)
        }
        XCTAssertEqual(expired.statFields(for: .systemSmall), [.total])
    }

    func testMissingSmallMetricOverridesFreshCoreAndRespectsCooldown() throws {
        let entry = try sample()
        let vehicle = try XCTUnwrap(entry.snapshot?.vehicle)
        var settings = SystemWidgetSettings(accountHash: try XCTUnwrap(owner.accountHash),
            stats: [.soc, .chargeState, .voltage, .total, .range, .tireFront],
            mediumStats: [.total, .voltage], design: entry.design)
        settings.design.smallStat = "tireTempFront"
        func missing(_ attempts: [WidgetFetchGroup: WidgetFetchAttempt]) -> Set<WidgetStatField> {
            WidgetVehicleClient.missingFields(settings, owner: owner, vehicle: vehicle, at: entry.date, attempts: attempts)
        }
        XCTAssertEqual(missing([:]), [.tireTempFront])
        let empty = WidgetFetchAttempt(error: nil, hasValue: false, at: entry.date)
        XCTAssertTrue(missing([.tires: empty]).isEmpty)
        XCTAssertFalse(empty.blocks(at: empty.until, force: false))
        settings.design.smallControls = true
        XCTAssertEqual(missing([:]), [.tireTempFront])
        settings.design.smallStat = "total"
        XCTAssertTrue(missing([:]).isEmpty)
    }

    func testFixedReadingsStayRequiredWithoutSettings() throws {
        let stamp: Int64 = 1_800_000_000_000
        let now = Date(timeIntervalSince1970: Double(stamp) / 1000)
        let settings: SystemWidgetSettings? = nil
        let charging = SystemVehicleSnapshot(charging: true, chargingUpdatedAt: stamp, updatedAt: stamp,
            rangeKm: 0, statsUpdatedAt: stamp)
        let stale = SystemVehicleSnapshot(socPercent: 0, socUpdatedAt: stamp, updatedAt: stamp,
            rangeKm: 50, statsUpdatedAt: stamp - 300_000)
        XCTAssertEqual(WidgetVehicleClient.requestedFields(settings, owner: owner, charging: true), [.soc, .range])
        XCTAssertEqual(WidgetVehicleClient.missingFields(settings, owner: owner, vehicle: charging,
            at: now, attempts: [:]), [.soc])
        XCTAssertEqual(WidgetVehicleClient.missingFields(settings, owner: owner, vehicle: stale,
            at: now, attempts: [:]), [.range])
        let empty = WidgetFetchAttempt(error: nil, hasValue: false, at: now)
        XCTAssertTrue(WidgetVehicleClient.missingFields(settings, owner: owner, vehicle: charging,
            at: now, attempts: [.core: empty]).isEmpty)
    }

    func testPartialGroupsWaitForFullFetchButDoNotLoseCoverage() {
        let stamp: Int64 = 1_800_000_000_000
        let now = Date(timeIntervalSince1970: Double(stamp) / 1000)
        var response = WidgetFetchedVehicle(sampledAt: stamp, coreOnly: false)
        response.tireFrontBar = 2.1
        response.todayMileKm = 0
        func attempt(_ group: WidgetFetchGroup, _ fields: Set<WidgetStatField>,
                     error: WidgetFetchError? = nil) -> WidgetFetchAttempt {
            WidgetVehicleClient.statisticAttempt(group, fields: fields, vehicle: response, error: error, at: now)
        }
        for partial in [attempt(.tires, [.tireFront, .tireRear]), attempt(.tires, [.tirePair]),
                        attempt(.ride, [.today, .duration])] {
            XCTAssertEqual(partial.outcome, .partial)
            XCTAssertTrue(partial.blocks(at: now, force: false))
            XCTAssertFalse(partial.blocks(at: now.addingTimeInterval(1), force: false, fullFetch: true))
            XCTAssertFalse(partial.blocks(at: now.addingTimeInterval(300), force: false, fullFetch: true))
        }
        XCTAssertEqual(attempt(.ride, [.today]).outcome, .value)
        response.tireFrontBar = nil
        let empty = attempt(.tires, [.tirePair])
        XCTAssertEqual(empty.outcome, .empty)
        XCTAssertTrue(empty.blocks(at: now.addingTimeInterval(300), force: false, fullFetch: true))
        response.seed = SystemVehicleSnapshot(updatedAt: stamp, tireFrontBar: 2.1, statsUpdatedAt: stamp)
        XCTAssertEqual(attempt(.tires, [.tireRear]).outcome, .partial)
        for error in [WidgetFetchError.throttled(600), .unauthorized] {
            XCTAssertTrue(attempt(.tires, [.tireRear], error: error)
                .blocks(at: now.addingTimeInterval(300), force: true, fullFetch: true))
        }
    }

    func testLocalSelectionUsesWidgetClockAndLateReadings() throws {
        let stamp: Int64 = 1_800_000_000_000
        let now = Date(timeIntervalSince1970: Double(stamp) / 1000)
        let settings = SystemWidgetSettings(accountHash: try XCTUnwrap(owner.accountHash))
        func snapshot(_ vehicle: SystemVehicleSnapshot) throws -> SystemSnapshot {
            try SystemSnapshot(owner: owner, capturedAt: stamp, expiresAt: stamp + 180_000, vehicle: vehicle)
                .validated(expectedOwner: owner, now: now)
        }
        let old = try snapshot(SystemVehicleSnapshot(socPercent: 72, socUpdatedAt: stamp - 2_700_000,
            updatedAt: stamp, totalMileKm: 1000, statsUpdatedAt: stamp))
        let stats = try snapshot(SystemVehicleSnapshot(updatedAt: stamp, totalMileKm: 1001,
            rangeKm: 40, statsUpdatedAt: stamp - 1000))
        XCTAssertFalse(WidgetDataSource.prefersHost(old, over: stats, at: now, settings: settings))
        let core = try snapshot(SystemVehicleSnapshot(socPercent: 60, socUpdatedAt: stamp,
            updatedAt: stamp, rangeKm: 40, statsUpdatedAt: stamp))
        XCTAssertTrue(WidgetDataSource.prefersHost(core, over: stats, at: now, settings: settings))
        let supplemented = try snapshot(SystemVehicleSnapshot(socPercent: 60, socUpdatedAt: stamp,
            updatedAt: stamp, rangeKm: 40, tireFrontBar: 2.1, statsUpdatedAt: stamp))
        XCTAssertTrue(WidgetDataSource.prefersHost(supplemented, over: core, at: now, settings: settings))
        XCTAssertFalse(WidgetDataSource.prefersHost(core, over: supplemented, at: now, settings: settings))
    }

    func testAccountDemandRequiresMatchingExplicitProjection() throws {
        var settings = SystemWidgetSettings(accountHash: try XCTUnwrap(owner.accountHash),
            stats: [.integral, .unread, .total, .voltage, .today, .last], mediumStats: [.total, .voltage])
        func accountDemand() -> Set<WidgetStatField> {
            WidgetVehicleClient.requestedFields(settings, owner: owner, charging: false).intersection([.integral, .unread])
        }
        XCTAssertTrue(accountDemand().isEmpty)
        settings.design.accountStatsAllowed = true
        XCTAssertTrue(accountDemand().isEmpty)
        settings.design.projectedOwner = owner.accountVINHash + ".synthetic_old_scope"
        XCTAssertTrue(accountDemand().isEmpty)
        settings.design.projectedOwner = owner.ownerIdentifierString
        XCTAssertEqual(accountDemand(), [.integral, .unread])
        let other = SystemSnapshotOwner(scopeID: owner.scopeID, accountVINHash: owner.accountVINHash,
            accountHash: String(repeating: "c", count: 64))
        XCTAssertFalse(WidgetVehicleClient.allowsAccount(settings, owner: other))
        settings.design.accountStatsAllowed = false
        XCTAssertTrue(accountDemand().isEmpty)
    }

    func testAccountRedactionDoesNotRenewCachedCore() throws {
        let stamp: Int64 = 1_800_000_000_000
        let now = Date(timeIntervalSince1970: Double(stamp) / 1000)
        let vehicle = SystemVehicleSnapshot(socPercent: 72, socUpdatedAt: stamp - 299_000, updatedAt: stamp,
            rangeKm: 48, integral: 42, unread: 3, statsUpdatedAt: stamp)
        let snapshot = SystemSnapshot(owner: owner, capturedAt: stamp, expiresAt: stamp + 180_000, vehicle: vehicle)
        let safe = WidgetDataSource.removingAccountStats(snapshot)
        XCTAssertNil(safe.vehicle?.integral)
        XCTAssertNil(safe.vehicle?.unread)
        XCTAssertEqual(safe.vehicle?.rangeKm, 48)
        XCTAssertEqual(safe.vehicle?.socUpdatedAt, stamp - 299_000)
        var record = WidgetFetchCache.Record(owner: owner, grantAt: stamp)
        record.snapshot = safe
        XCTAssertNotNil(record.cached(at: now, maxAgeSeconds: WidgetDataSource.fetchCacheSeconds))
        let deadline = now.addingTimeInterval(1)
        XCTAssertNil(record.cached(at: deadline, maxAgeSeconds: WidgetDataSource.fetchCacheSeconds))
        XCTAssertNotNil(record.cached(at: deadline, maxAgeSeconds: WidgetDataSource.cacheMaxAgeSeconds))
        XCTAssertNil(record.cached(at: now.addingTimeInterval(2401), maxAgeSeconds: WidgetDataSource.cacheMaxAgeSeconds))
    }

    func testManualRefreshCannotBypassRateOrAuthorizationLimits() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let limited = WidgetFetchAttempt(error: .throttled(90), hasValue: false, at: now)
        let denied = WidgetFetchAttempt(error: .unauthorized, hasValue: false, at: now)
        XCTAssertTrue(denied.blocks(at: now, force: true))
        XCTAssertTrue(limited.blocks(at: now.addingTimeInterval(89), force: true))
        XCTAssertFalse(limited.blocks(at: now.addingTimeInterval(90), force: true))
    }

    // ImageRenderer has no WidgetKit host. Supply the family, synthetic art, 16 pt margins and
    // the production backdrop. The actual desktop content, buttons and typography come from the extension.
    @MainActor
    private func render(_ entry: ZeehoVehicleEntry, family: WidgetFamily, compact: Bool = false) throws -> UIImage {
        let size = compact
            ? CGSize(width: family == .systemSmall ? 141 : 292, height: family == .systemLarge ? 311 : 141)
            : CGSize(width: family == .systemSmall ? 158 : 338, height: family == .systemLarge ? 354 : 158)
        let art = try XCTUnwrap(UIImage(systemName: "car.fill")?.withTintColor(.systemTeal, renderingMode: .alwaysOriginal))
        let dark = entry.isDark(.light)
        let palette = WidgetPalette.colors(dark: dark, accent: entry.design.accent,
            charging: entry.presentation.charging == true, systemInk: false, desktop: true)
        let view = ZeehoVehicleWidgetView(entry: entry, family: family, art: art)
            .padding(16)
            .frame(width: size.width, height: size.height)
            .background(palette.bg)
            .environment(\.colorScheme, dark ? .dark : .light)
            .environment(\.dynamicTypeSize, compact ? .accessibility2 : .large)
            .environment(\.displayScale, 2)
        let renderer = ImageRenderer(content: view)
        renderer.scale = 2
        let image = try XCTUnwrap(renderer.uiImage)
        XCTAssertEqual(image.size, size)
        return image
    }

    @MainActor
    func testDesktopRangeIsFixedOnlyOnSmallAndSelectableOnLargerFamilies() async throws {
        for family in [WidgetFamily.systemSmall, .systemMedium, .systemLarge] {
            let entry = try sample(art: true, controls: true)
            let image = try render(entry, family: family)
            let original = try XCTUnwrap(image.pngData())
            var changed = entry
            changed.design.smallStat = "last"
            changed.mediumStats[1] = .last
            changed.stats[5] = .range
            let otherSlot = try render(changed, family: family)
            XCTAssertNotEqual(original, try XCTUnwrap(otherSlot.pngData()), "\(family): slot")
            let narrow = try XCTUnwrap(render(entry, family: family, compact: true).pngData())
            XCTAssertNotEqual(narrow, try XCTUnwrap(render(changed, family: family, compact: true).pngData()),
                              "\(family): compact layout must still render the last statistic")
            let noRange = try sample(art: true, controls: true, missingRange: true)
            XCTAssertEqual(noRange.presentation.rangeLabel, WidgetStrings.rangeMissing)
            let missingRange = try XCTUnwrap(render(noRange, family: family).pngData())
            XCTAssertEqual(original == missingRange, family != .systemSmall, "\(family): fixed range with artwork")
            changed = entry
            changed.design.smallControls = false
            changed.design.mediumControls = false
            changed.design.largeControls = false
            XCTAssertNotEqual(original, try XCTUnwrap(render(changed, family: family).pngData()), "\(family): controls")
            changed = entry
            changed.design.mediumArt = false
            changed.design.largeArt = false
            let noArt = try XCTUnwrap(render(changed, family: family).pngData())
            XCTAssertEqual(original == noArt, family == .systemSmall, "\(family): art")
            if family != .systemSmall {
                var noArtNoRange = noRange
                noArtNoRange.design.mediumArt = false
                noArtNoRange.design.largeArt = false
                XCTAssertEqual(noArt, try XCTUnwrap(render(noArtNoRange, family: family).pngData()),
                               "\(family): disabling artwork must not add a range readout")
                for art in [false, true] {
                    var selected = entry
                    var missing = noRange
                    selected.mediumStats[1] = .range
                    selected.stats[5] = .range
                    missing.mediumStats = selected.mediumStats
                    missing.stats = selected.stats
                    selected.design.mediumArt = art
                    selected.design.largeArt = art
                    missing.design = selected.design
                    let selectedImage = try XCTUnwrap(render(selected, family: family).pngData())
                    XCTAssertNotEqual(selectedImage, art ? original : noArt, "\(family): editable range slot")
                    XCTAssertNotEqual(selectedImage, try XCTUnwrap(render(missing, family: family).pngData()),
                                      "\(family): selected range must reflect missing data")
                }
            }
        }
    }

    @MainActor
    func testMediumFixedVoltageAndDurationFormatting() async throws {
        let cases = [(59, WidgetStrings.localized("59分", "59min")), (60, WidgetStrings.localized("1时", "1h")),
                     (125, WidgetStrings.localized("2时5分", "2h 5min"))]
        for (minutes, expected) in cases {
            let entry = try sample(lastRideMinutes: Double(minutes))
            let reading = WidgetStatValue.resolve(.duration, vehicle: entry.presentation.vehicle, date: entry.date,
                maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds)
            XCTAssertEqual(reading.value, String(minutes))
            XCTAssertEqual(reading.mediumParts(for: .duration).map { $0.number + $0.suffix }.joined(), expected)
        }
        let points = WidgetStatValue(label: WidgetStatField.integral.title, value: "125", unit: "分")
        XCTAssertEqual(points.mediumParts(for: .integral).first?.number, "125")
        for art in [false, true] {
            var entry = try sample(art: art, controls: true, lastRideMinutes: 125)
            var missing = try sample(art: art, controls: true, voltage: nil, lastRideMinutes: 125)
            entry.mediumStats = [.duration, .total]
            missing.mediumStats = entry.mediumStats
            for compact in [false, true] {
                let shown = try XCTUnwrap(render(entry, family: .systemMedium, compact: compact).pngData())
                let hidden = try XCTUnwrap(render(missing, family: .systemMedium, compact: compact).pngData())
                XCTAssertNotEqual(shown, hidden, "Voltage must appear outside the two selected statistics")
            }
        }
    }

    @MainActor
    func testDesktopMatrix() async throws {
        var index = 0
        for family in [WidgetFamily.systemSmall, .systemMedium, .systemLarge] {
            let size = family == .systemSmall ? "small" : (family == .systemMedium ? "medium" : "large")
            let count = family == .systemSmall ? 1 : (family == .systemMedium ? 2 : 6)
            for art in family == .systemSmall ? [false] : [false, true] {
                for controls in [false, true] {
                    for dark in [false, true] {
                        for charging in [false, true] {
                            index += 1
                            try autoreleasepool {
                                let id = String(format: "V%02d", index)
                                let entry = try sample(art: art, controls: controls, dark: dark, charging: charging)
                                let layout = entry.design.layout(for: size)
                                XCTAssertEqual(layout.art, art, id)
                                XCTAssertEqual(layout.controls, controls, id)
                                XCTAssertEqual(layout.slots, count, id)
                                let fields = entry.statFields(for: family)
                                XCTAssertEqual(fields, Array((charging ? plugged : daily).prefix(count)), id)
                                let expected = charging
                                    ? ["72.0 V", "2.0 A", "144 W", "1234.0 km", "2.1 bar", "2.3 bar"]
                                    : ["1234.0 km", "2.1 bar", "2.3 bar", "72.0 V", "8.0 km", "3.0 km"]
                                let readings = fields.map { field in
                                    let reading = WidgetStatValue.resolve(field, vehicle: entry.presentation.vehicle,
                                        date: entry.date, maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds)
                                    return reading.value + " " + reading.unit
                                }
                                XCTAssertEqual(readings, Array(expected.prefix(count)), id)
                                XCTAssertEqual(entry.presentation.socLabel, charging ? "63%" : "72%", id)
                                XCTAssertEqual(entry.presentation.rangeLabel, charging ? "39 km" : "48 km", id)
                                XCTAssertEqual(entry.presentation.charging, charging, id)
                                let image = try render(entry, family: family)
                                let png = try XCTUnwrap(image.pngData())
                                let attachment = XCTAttachment(data: png, uniformTypeIdentifier: "public.png")
                                attachment.name = id
                                attachment.lifetime = .keepAlways
                                add(attachment)
                            }
                        }
                    }
                }
            }
        }
        XCTAssertEqual(index, 40)
    }
}
