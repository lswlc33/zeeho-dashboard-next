// Static wiring checks for the iOS widget editor. Model tests exercise the values.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = path => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');
const common = 'app-shell/composeApp/src/commonMain';
const page = read(common + '/kotlin/io/github/lswlc33/zeehocoui/ui/SystemSurfacesPage.kt');
const layout = read('ios-shell/Widgets/ZeehoWidgets.swift');
const style = read('ios-shell/Widgets/WidgetStyle.swift');
const live = read('ios-shell/Widgets/LiveActivityWidget.swift');
const nativeFields = read('ios-shell/Shared/WidgetStatField.swift').split('static var selectable:')[1];
const options = [...page.matchAll(/"(\w+)" to Res\.string\.(widget_stat_\w+)/g)];
assert.deepEqual(options.map(([, field]) => field), [...nativeFields.matchAll(/\.(\w+)/g)].map(([, field]) => field));
for (const locale of ['values-zh', 'values']) {
    const resources = read(common + '/composeResources/' + locale + '/strings_widgets.xml');
    for (const [, , key] of options) assert.ok(resources.includes(`name="${key}"`), `${locale} missing ${key}`);
    for (const size of ['4×2', '4×4']) {
        // matchAll yields [full, key, text]; filtering on the key would never find a size label.
        const labels = [...resources.matchAll(/<string name="(widget_\w+)">([^<]+)<\/string>/g)]
            .filter(([, , text]) => text.includes(size) && !text.includes(size === '4×2' ? '4×4' : '4×2'));
        assert.ok(labels.some(([, key]) => page.includes('Res.string.' + key)),
            locale + ' has no separate ' + size + ' editor label on the widget settings page');
    }
}

// A row that only writes editingSlot is not an editor. It must reach a selectable sheet and save one group.
assert.match(page, /overlays = \{.*?val slot = editingSlot.*?CouiBottomSheet\(\s*show = slot != null/s);
assert.match(page, /widgetStatOptions\.forEach.*?RadioButtonPreference\(.*?selectStat\(slot, field\)/s);
assert.match(page, /widgetStatOptions\.forEach.*?if \(field == "fullAt" \|\| field == "charged"\) return@forEach\s+item\(key = field\)/s,
    'Preserve legacy IDs in stored lists without offering permanently empty slots');
for (const group of ['stats', 'mediumStats', 'chargingStats', 'mediumChargingStats']) {
    assert.ok(page.includes(`presentation(key, ${group} = next)`), `no save path for ${group}`);
    assert.ok(layout.includes(`${group}: settings?.${group} ?? []`), `widget ignores ${group}`);
    assert.ok(layout.includes(`${group}: entry.${group}`), `timeline drops ${group}`);
}
assert.ok(layout.includes('charging && !chargingStats.isEmpty ? chargingStats : stats'));
assert.ok(layout.includes('charging && !mediumChargingStats.isEmpty ? mediumChargingStats : mediumStats'));

// Desktop has one display window. Activity stats must not inherit it.
assert.ok(style.includes('displayMaxAgeSeconds: Double = 45 * 60'));
const presentation = read('ios-shell/Widgets/WidgetPresentation.swift');
const vehicleView = presentation.split('struct WidgetVehiclePresentation {')[1].split('struct WidgetSyncAge')[0];
assert.ok(vehicleView.includes('private static let freshWindow = WidgetRefreshPolicy.displayMaxAgeSeconds'));
for (const field of ['visibleSOCPercent', 'visibleCharging', 'visibleChargeProgress', 'visibleRange']) {
    assert.ok(vehicleView.includes(`${field}(at: date, maxAgeSeconds: Self.freshWindow)`));
}
assert.doesNotMatch(vehicleView, /keepsLastKnown|vehicle\?\.(socPercent|charging|chargeProgressPercent)\b/);
assert.ok(layout.includes('var visibleSOC: Double? { presentation.soc }'));
assert.ok(layout.includes('let charging = presentation.charging == true'));
assert.ok(layout.includes('WidgetValueText.charging(presentation.charging)'));
assert.ok(layout.includes('presentation.socLabel'));
assert.ok(style.includes('vehicle.visibleTodayMile(at: date, maxAgeSeconds: statsWindow)'));
assert.match(layout, /vehicle\.todayMileDay\?\.end.*?deadlines\.insert\(midnight\).*?for deadline in deadlines\.sorted\(\) where deadline > entry\.date/s);

// A background charge probe must never replace (or clear) the richer display cache,
// regardless of whether the probe commits before or after a normal WidgetKit refresh.
const client = read('ios-shell/Shared/WidgetVehicleClient.swift');
const commit = read('ios-shell/Shared/WidgetCredential.swift').split('public static func commitRefresh(')[1]
    .split('public static func permitsDelivery(')[0];
assert.ok(client.includes('WidgetFetchedVehicle(sampledAt: homeAt, coreOnly: coreOnly)'));
assert.ok(commit.includes('guard !Task.isCancelled, vehicle.coreOnly || WidgetFetchCache.write(snapshot)'));
assert.ok(commit.includes('if !vehicle.coreOnly { _ = WidgetFetchCache.clear() }'));
assert.ok(commit.includes('WidgetHistoryStore.append(vehicle, ownerID: credential.ownerID)'));
for (const fragment of ['WidgetStatusText.soc(entry.visibleSOC)', 'SOCProgress(percent: entry.visibleSOC,',
    'WidgetStatusText.updated(presentation.updatedAt,']) {
    assert.ok(layout.split(fragment).length - 1 >= 3, `missing in one of the widget sizes: ${fragment}`);
}
assert.match(layout, /WidgetStatValue\.resolve\([^)]*maxAgeSeconds: WidgetRefreshPolicy\.displayMaxAgeSeconds\)/);
assert.ok(layout.includes('vehicle.socUpdatedAt, vehicle.chargingUpdatedAt, vehicle.statsUpdatedAt'));
assert.ok(style.includes('maxAgeSeconds ?? SystemSnapshotFreshness.vehicleMaxAgeSeconds'));
assert.ok(style.includes('maxAgeSeconds ?? SystemSnapshotFreshness.widgetStatsMaxAgeSeconds'));
assert.doesNotMatch(style, /\.visible\w+\(at: date\)/);
assert.ok(!live.includes('WidgetRefreshPolicy.displayMaxAgeSeconds'));

// Missing or stale online state must not be green.
assert.ok(style.includes('case .some(1): return (WidgetStrings.localized("在线", "Online"), true)'));
assert.ok(style.includes('case .some(0): return (WidgetStrings.localized("离线", "Offline"), false)'));
assert.ok(style.includes('default: return (WidgetStrings.unknown, false)'));
assert.match(layout, /if online\.isOnline \{\s*Circle\(\)/);

// Departure Line native designs are selected independently per home size.
for (const size of ['small', 'medium', 'large']) {
    assert.ok(layout.includes(`entry.design.${size}Style`), `missing ${size} style selection`);
    assert.ok(layout.includes(`garage${size[0].toUpperCase()}${size.slice(1)}`), `missing ${size} garage fallback`);
    for (const styleName of ['line', 'digital', 'controls']) {
        assert.ok(layout.includes(`${styleName}${size[0].toUpperCase()}${size.slice(1)}`), `missing ${styleName} ${size} layout`);
    }
}
for (const family of ['.accessoryCircular', '.accessoryInline', '.accessoryRectangular']) {
    assert.ok(layout.includes(family), `missing ${family} accessory`);
}
for (const size of ['Small', 'Medium', 'Large']) {
    for (const styleName of ['line', 'digital', 'controls']) {
        const view = `${styleName}${size}`;
        const start = layout.indexOf(`private var ${view}: some View {`);
        const end = layout.indexOf('\n    private var ', start + 1);
        const body = layout.slice(start, end < 0 ? undefined : end);
        assert.ok(body.includes('styleName(font:'), `${view} ignores showName`);
        assert.ok(body.includes('styleUpdated'), `${view} ignores showTime`);
    }
}
assert.match(layout, /private func styleName\(font: Font\).*?if entry\.showName/s);
assert.match(layout, /private var styleUpdated: some View \{.*?if entry\.showTime/s);
const inlineAccessory = layout.split('private var accessoryInline: some View {')[1].split('@available(iOS 16.0, *)')[0];
const rectangularAccessory = layout.split('private var accessoryRectangular: some View {')[1].split('private var unavailable: some View {')[0];
for (const [family, body] of [['inline accessory', inlineAccessory], ['rectangular accessory', rectangularAccessory]]) {
    assert.match(body, /entry\.showName/, `${family} ignores showName`);
    assert.match(body, /entry\.showTime/, `${family} ignores showTime`);
}
assert.match(layout, /if #available\(iOS 16\.0, \*\).*accessoryContent/s);
assert.ok(layout.includes('.widgetAccentable()'));
assert.ok(layout.includes('.privacySensitive()'));
assert.ok(layout.includes('WidgetVehicleFallback'));
assert.ok(presentation.includes('var rangeKm: Double?'));
assert.ok(presentation.includes('WidgetStrings.rangeMissing'));
