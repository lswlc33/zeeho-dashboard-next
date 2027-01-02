// Static wiring checks for the iOS widget editor. Model tests exercise the values.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = path => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');
const common = 'app-shell/composeApp/src/commonMain';
const page = read(common + '/kotlin/io/github/lswlc33/zeehocoui/ui/SystemSurfacesPage.kt');
const policy = read(common + '/kotlin/io/github/lswlc33/zeehocoui/surfaces/WidgetStudioPolicy.kt');
const layout = read('ios-shell/Widgets/ZeehoWidgets.swift');
const style = read('ios-shell/Widgets/WidgetStyle.swift');
const live = read('ios-shell/Widgets/LiveActivityWidget.swift');
const nativeFields = read('ios-shell/Shared/WidgetStatField.swift').split('static var selectable:')[1];
const options = [...page.matchAll(/"(\w+)" to Res\.string\.(widget_stat_\w+)/g)];
assert.deepEqual(options.map(([, field]) => field), [...nativeFields.matchAll(/\.(\w+)/g)].map(([, field]) => field));
for (const locale of ['values-zh', 'values']) {
    const resources = read(common + '/composeResources/' + locale + '/strings_widgets.xml');
    for (const [, , key] of options) assert.ok(resources.includes(`name="${key}"`), `${locale} missing ${key}`);
    for (const [size, label] of [['2×2','small'],['4×2','medium'],['4×4','large']]) {
        const key = `widget_stats_${label}_title`;
        const title = resources.split(`name="${key}">`)[1]?.split("</string>")[0];
        assert.ok(title?.includes(size) && !['2×2','4×2','4×4'].some(other => other !== size && title.includes(other)));
        assert.ok(page.includes(`Res.string.${key}`), `${locale} missing editor label for ${size}`);
    }
}

// A row that only writes editingSlot is not an editor. It must reach a selectable sheet and save one group.
assert.match(page, /overlays = \{.*?val slot = editingSlot.*?CouiBottomSheet\(\s*show = slot != null/s);
assert.match(page, /widgetStatOptions\.forEach.*?RadioButtonPreference\(.*?selectStat\(slot, field\)/s);
assert.match(page, /widgetStatOptions[.]forEach.*?if [(]!WidgetStudioPolicy[.]selectable[(]field, state[.]androidWidget[)][)] return@forEach\s+item[(]key = field[)]/s);
assert.match(policy, /fun selectable[(]field: String, android: Boolean[)].*?android -> nativeField[(]field[)] in androidIds\s+field == "fullAt" [|][|] field == "charged" -> false\s+else -> field in appleIds/s,
    'Preserve legacy IDs in stored lists without offering permanently empty slots');
for (const group of ['stats', 'mediumStats', 'chargingStats', 'mediumChargingStats']) {
    assert.ok(page.includes(`current.copy(${group} = next)`), `no save path for ${group}`);
    assert.ok(layout.includes(`${group}: settings?.${group} ?? []`), `widget ignores ${group}`);
    assert.ok(layout.includes(`${group}: entry.${group}`), `timeline drops ${group}`);
}
const settings = read('ios-shell/Shared/SystemWidgetSettings.swift');
const catalog = JSON.parse(settings.match(/layoutCatalogJSON = #"(.+)"#/)?.[1]);
assert.deepEqual(catalog, {
    small: { slots: 1, columns: 1, art: false, controls: true, header: true },
    medium: { slots: 2, columns: 2, art: true, controls: true, header: true },
    large: { slots: 6, columns: 3, art: true, controls: true, header: true },
});
for (const family of Object.keys(catalog)) {
    assert.ok(layout.includes(`design.statFields(for: "${family}", charging: charging`));
}
assert.ok(settings.includes('[String: SystemWidgetLayout].self, from: Data(layoutCatalogJSON.utf8)'));
assert.ok(settings.includes('Self.layoutCatalog[family]'));
assert.doesNotMatch(layout, /showName|showTime|statsHidden/);
assert.doesNotMatch(settings.split('public struct SystemWidgetSettings:')[0], /statsHidden|layout[.]slots =/);
for (const [key, value] of Object.entries({ showName: true, showTime: true, statsHidden: false })) {
    assert.ok(settings.includes(`public let ${key} = ${value}`), `legacy ${key} must not override widget content`);
}
assert.doesNotMatch(settings, /tripKm|reserveKm|targetKm|difference\(rangeKm/);
const bridge = read('ios-shell/ZeehoCouiApp/SystemSurfacesBridge.swift');
for (const key of ['mediumArt', 'largeArt', 'smallControls', 'mediumControls', 'largeControls']) {
    assert.ok(settings.includes(`var ${key}: Bool?`));
    assert.ok(settings.includes(`${key} = try box.decodeIfPresent(Bool.self, forKey: .${key})`));
    assert.ok(settings.includes(`${key} ??`));
    assert.ok(bridge.includes(`legacy.design.${key} = nil`));
}
assert.ok(bridge.includes('design.layout(for: "medium").art || design.layout(for: "large").art'));
assert.doesNotMatch(bridge, /design[.]showArt/);
assert.ok(bridge.includes('if artWasOff { self.requestWidgetArt(owner: owner, design: latest.design) }'));
assert.match(bridge, /guard let source = widgetArtSource, source[.]owner == owner else .*?VehicleArtDownloader[.]downloadIfNeeded/s);
assert.match(bridge, /private func revoke[(][)] throws [{]\s*widgetArtSource = nil/);
assert.match(settings, /let slots = layout[(]for: family[)][.]slots.*?guard slots > 0.*?charging && !smallChargingStat[.]isEmpty.*?charging && !plugged[.]isEmpty.*?result[.]count == slots/s);
assert.ok(layout.includes('daily: stats, plugged: chargingStats'));
assert.ok(layout.includes('daily: mediumStats, plugged: mediumChargingStats'));

assert.ok(page.includes('controller.editPresentation(app.accountEpoch, app.vehicleEpoch, change)'));
for (const key of ['smallStat','smallChargingStat']) {
    assert.ok(page.includes(`current.design.copy(${key} = field)`));
    assert.ok(settings.includes('var ' + key + ' ='));
}
// Desktop has one display window. Activity stats must not inherit it.
assert.ok(style.includes('displayMaxAgeSeconds = WidgetDataSource.cacheMaxAgeSeconds'));
assert.ok(style.includes('freshSnapshotSeconds = WidgetDataSource.fetchCacheSeconds'));
assert.ok(style.includes('staleSnapshotGraceSeconds: Double = 8'));
assert.ok(layout.includes('age < WidgetRefreshPolicy.freshSnapshotSeconds'));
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
assert.ok(commit.includes('guard !Task.isCancelled, vehicle.coreOnly || WidgetFetchCache.write(snapshot, vehicle: vehicle)'));
assert.ok(commit.includes('if !vehicle.coreOnly { _ = WidgetFetchCache.clear() }'));
assert.ok(commit.includes('WidgetHistoryStore.append(vehicle, ownerID: credential.ownerID)'));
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

// One family template owns the common affordances. Switches never consume statistics slots.
const widgetView = layout.split('struct ZeehoVehicleWidgetView: View {')[1].split('// MARK: - 小组件定义')[0];
const template = size => widgetView.split(`private func ${size}(_ size: CGSize, layout: SystemWidgetLayout)`)[1].split("\n    }")[0];
for (const size of ['small', 'medium', 'large']) {
    const body = template(size);
    assert.equal(body.match(/^[ ]+refreshButton$/gm)?.length, 1, `${size} needs exactly one refresh button`);
    assert.ok(widgetView.includes(`${size}(size, layout: entry.design.layout(for: "${size}"))`));
    const family = size[0].toUpperCase() + size.slice(1);
    assert.ok(body.includes(`entry.statFields(for: .system${family})`));
    for (const token of ['refreshButton','battery(size:', 'chargingState(size:', 'locks(compact:', 'styleUpdated','styleName(font:', 'controlRow(actions,', 'SOCProgress(percent: entry.visibleSOC,', 'if layout.header', 'layout.controls ? commands : []']) {
        assert.ok(body.includes(token), `${size} ignores ${token}`);
    }
}
const small = template('small'), medium = template('medium'), large = template('large');
assert.match(small, /if let first = fields[.]first.*?statCell[(]first.*?if !actions[.]isEmpty.*?controlRow[(]actions,/s);
assert.doesNotMatch(small, /vehicleArt|WidgetVehicleArt/);
assert.doesNotMatch(widgetView, /layout[.](style|goal)/);
assert.match(small, /styleName.*?styleUpdated.*?battery[(]size:.*?SOCProgress.*?chargingState.*?range[(]size:.*?statCell.*?locks[(]compact:/s);
for (const body of [medium, large]) {
    assert.doesNotMatch(body, /range[(]|[.]range\b|rangeLabel|rangeKm/, 'only a chosen slot can show range');
    assert.match(body, /SOCProgress.*?if layout[.]art [{]\s*vehicleArt[.]frame.*?controlRow/s);
}
assert.match(medium, /VStack[(]alignment: [.]leading.*?styleName.*?if tight [{] locks[(]compact: true[)].*?if !tight [{].*?WidgetStatusText[.]lockPill.*?WidgetStatusText[.]seatPill.*?joined[(]separator: " · "[)].*?if !subtitle[.]isEmpty.*?Text[(]subtitle[)].*?colors[.]muted.*?styleUpdated.*?refreshButton/s);
assert.match(medium, /WidgetStatValue[.]resolve[(][.]voltage, vehicle: presentation[.]vehicle, date: entry[.]date,\s*maxAgeSeconds: WidgetRefreshPolicy[.]displayMaxAgeSeconds[)]/);
assert.match(medium, /VStack[(]alignment: [.]leading, spacing: 0[)].*?battery[(]size: tight [?] 24 : 32[)].*?chargingState[(]size: 10[)].*?if voltage[.]value != WidgetStrings[.]missing.*?voltage[.]unit.*?statRow[(]fields\[\.\.\.\], size: tight [?] 16 : 18[)].*?SOCProgress/s);
assert.doesNotMatch(medium.split('statRow(fields')[1].split('SOCProgress')[0], /Spacer|maxHeight/);
assert.match(widgetView, /let title = Text[(]reading[.]label[)].*?colors[.]muted.*?family == [.]systemMedium.*?reading[.]mediumParts[(]for: field[)].*?Text[(]part[.]number[)] [\+] Text[(]part[.]suffix[)].*?size [*] 0[.]62.*?VStack[(]spacing: 2[)] [{] title; value [}]/s);
const buttons = read('ios-shell/Widgets/WidgetCommands.swift').split('struct ZeehoWidgetCommandButton: View')[1].split('@available')[0];
assert.match(buttons, /foregroundColor[(]colors[.]text[)].*?frame[(]maxWidth: [.]infinity.*?fill[(]colors[.]btnSoftBg[)].*?padding[(][.]vertical, medium [?] 7 : 0[)].*?contentShape[(]Rectangle/s);
assert.match(widgetView, /medium: family == [.]systemMedium[)].*?frame[(]height: 44[)]/s);
assert.match(large, /styleName.*?styleUpdated.*?refreshButton.*?locks[(]compact:.*?onlineState.*?HStack[(]alignment: [.]firstTextBaseline.*?battery[(]size:.*?chargingState.*?SOCProgress.*?stride[(]from: 0, to: fields.count, by: layout.columns[)].*?statRow[(]fields[.]dropFirst[(]start[)][.]prefix[(]layout.columns[)]/s);
assert.match(style, /case [.]range: return WidgetStatValue.*?statsFresh [?] km[(]vehicle[.]rangeKm[)]/);
for (const source of [layout, style, live, presentation]) {
    assert.doesNotMatch(source, /DepartureRail|goalDelta|goalRail|inlineGoal|targetKm|comparisonPaused|出发线|已达线|departure goal|range goal/i);
}
assert.ok(live.includes('return metric(leading ? compactLeading : compactTrailing)'));
assert.ok(live.includes('return metric(leading ? .soc : .range)'));
assert.ok(live.includes('vehicle?.visibleRange(at: date, maxAgeSeconds: SystemSnapshotFreshness.vehicleMaxAgeSeconds)'));
assert.match(live, /if presentation[.]charging, let progress = .*?visibleChargeProgress.*?ProgressView[(]value: progress,/s);
assert.doesNotMatch(widgetView, /entry[.]design[.](showArt|smallStyle|mediumStyle|largeStyle)/);
assert.match(widgetView, /private var vehicleArt:.*?ZeehoWidgetArt[.]vehicleImage[(]ownerID: presentation[.]ownerID[)].*?WidgetVehicleArt[(]image: image[)]/s);
assert.ok(widgetView.includes('desktop: true'));
assert.ok(style.includes('0x101318 : 0xF7F9FD'));
assert.ok(style.includes('0xF5F6F8 : 0x131720'));
assert.ok(style.includes('0x9AA0A6 : 0x5F6B7A'));
assert.match(widgetView, /command[.]rawValue == entry[.]design[.]smallAction/);
assert.match(widgetView, /!snapshot[.]isStale[(]at: entry[.]date[)].*?controlActions[.]contains[(]command[.]rawValue[)]/s);
assert.match(widgetView, /if #available[(]iOS 17.0, [*][)], !actions[.]isEmpty.*?ZeehoWidgetCommandButton[(]command:/s);
assert.match(widgetView, /private var refreshButton:.*?if #available[(]iOS 17.0, [*][)].*?Button[(]intent: ZeehoWidgetRefreshIntent[(][)][)].*?frame[(]width: 44, height: 44[)].*?accessibilityLabel[(]Text[(]WidgetStrings.refreshAction/s);
assert.doesNotMatch(widgetView.split('private var refreshButton:')[1].split('var body:')[0], /\belse\b/);
assert.match(widgetView, /private func battery.*?Text[(]presentation[.]socLabel[)]/s);
assert.match(widgetView, /private var styleUpdated:.*?WidgetSyncAge[(]timestamp: presentation[.]updatedAt, compact: true[)]/s);
assert.ok(widgetView.includes('systemInk: ![WidgetFamily.systemSmall, .systemMedium, .systemLarge].contains(family)'));
assert.match(widgetView, /accessibilityLabel[(]Text[(]reading[.]label[)][)].*?accessibilityValue/s);
for (const family of ['.accessoryCircular','.accessoryInline','.accessoryRectangular']) {
    assert.ok(layout.includes(family), `missing ${family} accessory`);
}
const refresh = widgetView.split('private var refreshButton:')[1].split('var body:')[0];
assert.doesNotMatch(refresh, /entry[.]show(Name|Time)/);
assert.ok(refresh.includes('accent(Image(systemName: "arrow.clockwise"))'));
assert.match(widgetView, /family == [.]systemMedium && entry[.]visibleSOC != nil.*?Text[(]"%"[)][.]font[(][.]system[(]size: size [*] 0[.]62.*?: Text[(]presentation[.]socLabel[)].*?return accent[(]label[)]/s);
assert.doesNotMatch(layout, /RefreshPill/);
assert.match(widgetView, /private func range[(]size:.*?Text[(]presentation[.]rangeKm == nil [?] WidgetStrings[.]missing : presentation[.]rangeLabel[)]/s);
assert.ok(presentation.includes('localized("剩余续航", "Remaining range")'));
assert.ok(widgetView.includes('WidgetVehicleArt(image: image)'));
const desktop = widgetView.split('var body: some View {')[1].split('private var accessoryContent:')[0];
assert.match(desktop, /case \.systemSmall, \.systemMedium, \.systemLarge:\s*desktopContent/);
assert.doesNotMatch(desktop, /lockPrivacy/);
assert.match(desktop, /if presentation\.vehicle == nil \{\s*unavailable/);
assert.match(widgetView.split('private var unavailable: some View {')[1].split('\n    }')[0], /refreshButton/);
const accessory = widgetView.split('private var accessoryContent: some View {')[1].split('private var unavailable:')[0];
assert.match(accessory, /if entry\.design\.lockPrivacy \|\| presentation\.vehicle == nil \{.*?WidgetStrings\.privacy.*?switch family/s);
assert.doesNotMatch(accessory, /refreshButton|ZeehoWidgetRefreshIntent|default: small/);
const inlineAccessory = layout.split('private var accessoryInline: some View {')[1].split('@available(iOS 16.0, *)')[0];
const rectangularAccessory = layout.split('private var accessoryRectangular: some View {')[1].split('private var unavailable: some View {')[0];
for (const [family, body] of [['inline accessory', inlineAccessory], ['rectangular accessory', rectangularAccessory]]) {
    assert.ok(body.includes('presentation.rangeLabel'), `${family} ignores missing range`);
    assert.match(body, /Text[(]presentation[.]name[)]/, `${family} ignores name`);
    assert.match(body, /accessoryUpdated/, `${family} ignores time`);
}
assert.match(layout, /if #available\(iOS 16\.0, \*\).*accessoryContent/s);
assert.ok(layout.includes('.widgetAccentable()'));
assert.ok(layout.includes('.privacySensitive()'));
assert.ok(layout.includes('WidgetVehicleFallback'));
assert.ok(presentation.includes('var rangeKm: Double?'));
assert.match(vehicleView, /var rangeLabel:.*?[?][?] WidgetStrings[.]rangeMissing/);
