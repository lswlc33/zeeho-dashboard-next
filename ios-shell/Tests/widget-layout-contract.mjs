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
for (const field of ['visibleSOCPercent', 'visibleCharging']) {
    assert.ok(layout.includes(`${field}(at: date, maxAgeSeconds: WidgetRefreshPolicy.displayMaxAgeSeconds)`));
}
for (const fragment of ['WidgetStatusText.soc(entry.visibleSOC)', 'SOCProgress(percent: entry.visibleSOC,',
    'WidgetStatusText.updated(presentation.updatedAt,']) {
    assert.equal(layout.split(fragment).length - 1, 3, `missing in one of the widget sizes: ${fragment}`);
}
assert.match(layout, /WidgetStatValue\.resolve\([^)]*maxAgeSeconds: WidgetRefreshPolicy\.displayMaxAgeSeconds\)/);
assert.ok(layout.includes('vehicle.socUpdatedAt, vehicle.chargingUpdatedAt, vehicle.statsUpdatedAt'));
assert.ok(style.includes('maxAgeSeconds ?? SystemSnapshotFreshness.vehicleMaxAgeSeconds'));
assert.ok(style.includes('maxAgeSeconds ?? SystemSnapshotFreshness.widgetStatsMaxAgeSeconds'));
assert.doesNotMatch(style, /\.visible\w+\(at: date\)/);
assert.ok(!live.includes('WidgetRefreshPolicy.displayMaxAgeSeconds'));

// Missing or stale online state must not be green.
assert.ok(style.includes('case .some(1): return ("在线", true)'));
assert.ok(style.includes('case .some(0): return ("离线", false)'));
assert.ok(style.includes('default: return (WidgetStrings.unknown, false)'));
assert.match(layout, /if online\.isOnline \{\s*Circle\(\)/);
