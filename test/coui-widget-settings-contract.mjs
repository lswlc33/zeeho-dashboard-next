import assert from 'node:assert/strict';
import fs, { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const ui = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui');
const read = name => readFileSync(path.join(ui, name), 'utf8');
const page = read('AndroidSystemWidgetPage.kt');
const system = read('AndroidSystemPage.kt');
const native = name => readFileSync(path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext', name), 'utf8');
const preview = native('WidgetPreview.java');
assert.ok(system.includes('route == "widgets" -> AndroidSystemWidgetsPage(state, onBack, modifier)'));
assert.ok(page.includes('rememberAndroidSystemSession("widgets"'));
assert.doesNotMatch(page, /RootSupervisor|BackgroundProtection|requestPermissions|requestRoot/);
const studio = read('SystemSurfaceStudio.kt');
for (const source of [page, studio, native('AndroidSystemHostPort.kt'), native('BaseWidget.java'), preview]) {
  assert.doesNotMatch(source, /tripKm|reserveKm|targetKm|w_goal|widget_studio_(?:section_trip|trip|reserve|target|goal)/i);
}
for (const size of ['2x2', '4x2', '4x4']) {
  const layout = readFileSync(path.join(root, `app-shell/webnext/src/main/res/layout/widget_${size}.xml`), 'utf8');
  assert.doesNotMatch(layout, /w_goal/);
  for (const id of ['w_progress', 'w_controls']) assert.ok(layout.includes('@+id/' + id));
  assert.equal(layout.includes('@+id/w_range'), size === '2x2');
  if (size === '2x2') continue;
  assert.equal(layout.includes('@+id/w_charge_wide'), size === '4x4');
  const energy = layout.slice(layout.indexOf('@+id/w_energy'), layout.indexOf('@+id/w_car_box'));
  assert.match(energy, /w_soc.*?w_progress".*?style=.*?android:layout_width="match_parent"/s);
  if (size === '4x4') assert.match(energy, /w_soc.*?w_charge_wide.*?w_progress/s);
  if (size === '4x2') {
    assert.match(layout, /w_title.*?w_subtitle.*?w_updated.*?<ImageView[^>]+w_refresh"[^>]+contentDescription="@string\/widget_refresh"/s);
    assert.match(energy, /w_soc.*?w_charge".*?w_mid_today_label.*?w_mid_today".*?w_mid_tire_label.*?w_mid_tire".*?w_progress/s);
    assert.equal(layout.match(/android:background="@drawable\/widget_btn_soft"/g)?.length, 4);
  }
  assert.match(layout, /<FrameLayout[^>]+w_car_box"[^>]+layout_width="0dp"[^>]+layout_weight=/);
}
const draw = native('BaseWidget.java');
assert.ok(draw.includes('rv.setOnClickPendingIntent(R.id.w_refresh, refresh(c, id))'));
assert.ok(draw.includes('setImageViewIcon(R.id.w_refresh') && draw.includes('cell.mediumValue('));
assert.ok(draw.includes('rv.setViewVisibility(R.id.w_car_box, layout.getArt() ? View.VISIBLE : View.GONE)'));
assert.ok(draw.includes('boolean inline = wide && !layout.getArt()'));
assert.ok(draw.includes('rv.setViewVisibility(R.id.w_charge_wide, inline ? View.VISIBLE : View.GONE)'));
assert.ok(draw.includes('rv.setViewVisibility(R.id.w_charge, inline ? View.GONE : View.VISIBLE)'));
assert.doesNotMatch(studio, /StudioStyleRow|widget_studio_style_|[.](smallStyle|mediumStyle|largeStyle)/);
for (const key of ['widget_studio_show_art', 'widget_studio_show_controls']) {
  assert.equal(studio.split(`SwitchPreference(title = stringResource(Res.string.${key})`).length, 2);
}
for (const key of ['mediumArt', 'largeArt', 'smallControls', 'mediumControls', 'largeControls']) {
  assert.ok(studio.includes(`it.copy(${key} = value)`), `Independent switch: ${key}`);
}
const ordered = (source, fragments) => {
  let offset = 0;
  for (const fragment of fragments) {
    const next = source.indexOf(fragment, offset);
    assert.notEqual(next, -1, 'Missing or reordered widget contract: ' + fragment);
    offset = next + fragment.length;
  }
};
ordered(page, ['androidWidget = true', 'canEditPresentation = ready', 'SystemSurfaceStudio(',
  'studio.writeChange(change(studio), ::set)', 'androidSize = effectiveSize',
  'nativePreview = { AndroidWidgetPreview(', 'platformOptions = { AndroidWidgetOptions(']);
ordered(studio, ['listOf(Res.string.widget_theme_system, Res.string.widget_theme_light, Res.string.widget_theme_dark) +',
  'if (capabilities.android) listOf(Res.string.asp_cws_theme_white, Res.string.asp_cws_theme_black)',
  'themes.indices.map { (it - 1).toString() }', 'copy(darkMode = value.toInt())']);
for (const field of ['dark', 'mediumArt', 'largeArt',
                     'mediumControls', 'largeControls', 'accent', 'tap', 'vin']) {
  assert.ok(page.includes('set("' + field + '",') && page.includes('("' + field + '")'), 'Missing read/write mapping for ' + field);
}
ordered(page, ['asp_cws_tap_open', 'asp_cws_tap_refresh']);
for (const source of [page, studio, native('AndroidSystemHostPort.kt'), draw]) {
  assert.doesNotMatch(source, /showName|showTime|timeMode|statsHidden/);
}
assert.doesNotMatch(page, /widget\.pin|asp_cws_(?:wallpaper|add)|widget_wallpaper/);
assert.ok(page.includes('session.data.systemRows("widgets")'));
for (const action of ['widget.set', 'widget.reset']) assert.ok(page.includes('session.run("' + action + '"'));
ordered(page, ['val id = selectedId', 'widgets.firstOrNull { it.systemLong("id").toInt() == id }',
  'fun canWrite() = ready && !session.busy && selectedId == id', 'session.data.systemRows("widgets").any { it == widget }',
  'if (session.loaded && id != 0 && widget == null)', 'selectedId = 0', 'asp_cws_instance_removed',
  'if (reset && canWrite()) session.run("widget.reset", systemArgs("id" to JsonPrimitive(id)))',
  'WidgetTargetPicker(WidgetEditTarget(effectiveSize, id.takeIf { it > 0 }), instances, ready)',
  'selectedId = target.instanceId ?: 0', 'if (!target.added) defaultSize = target.dimension']);
assert.ok(page.includes('WidgetEditTarget(it.systemText("size"), instanceId = it.systemLong("id").toInt())'));
ordered(studio, ['WidgetEditTarget("1x1")', 'WidgetStatSize.entries', 'target.instanceId != null', 'widget_studio_shared_size',
  'selected = selected == target', 'onSelect(target)', 'asp_cws_global', 'widget_studio_added)']);
assert.ok(!page.includes('SegmentButton('));
const apple = read('SystemSurfacesPage.kt');
const notifications = apple.slice(apple.indexOf('if (notifications) {'), apple.indexOf('var editingSlot'));
const editor = apple.slice(apple.indexOf('var editingSlot'));
assert.ok(read('SharedNativeSettingsEntries.kt').includes('onOpen(CouiRoute.Notifications.path)'));
ordered(read('SharedAndroidRoutes.kt'), ['root == "notifications"', 'notifications = true', 'root in androidSystemRoutes -> AndroidSystemPage']);
assert.doesNotMatch(notifications, /SystemSurfaceStudio[(]|controller.setStudioVisible/);
assert.ok(editor.includes('SystemSurfaceStudio('));
for (const key of ['widget_vehicle_activity', 'widget_charging_activity', 'widget_studio_gauge_activity',
  'widget_studio_smart_compact', 'widget_compact_leading', 'widget_compact_trailing', 'widget_studio_receipt', 'widget_section_keepalive']) {
  assert.ok(notifications.includes(key), 'Missing from notification management: ' + key);
  assert.ok(!editor.includes(key) && !studio.includes(key), 'Unrelated widget preference: ' + key);
}
for (const size of ['2x2', '4x2', '4x4']) {
  for (const group of ['', 'Charging']) assert.ok(page.includes('metrics("stats' + size + group + '")'));
}
const catalog = native('WidgetStats.java');
const active = Array.from(catalog.matchAll(/= add\("(\w+)", R\.string\.\w+\);/g), ([, id]) => id === 'remaining' ? 'range' : id);
const choices = Array.from(page.matchAll(/"(\w+)" to Res\.string\.asp_widget_/g), ([, id]) => id);
assert.equal(active.length, 36, 'Audit the Android metric catalog when fields change');
assert.deepEqual(choices.sort(), active.sort(), 'Each selectable metric must be offered exactly once');
ordered(page, ['WidgetStudioPolicy.canonicalField(it.jsonPrimitive.content)', 'slot.replace(studio, metric).widgetStats(size, charging)',
  'session.run("widget.stats", systemArgs(', '"id" to JsonPrimitive(id)', '"size" to JsonPrimitive(effectiveSize)',
  '"charging" to JsonPrimitive(charging)', '"fields" to JsonArray(next.map { JsonPrimitive(WidgetStudioPolicy.nativeField(it)) })']);
ordered(page, ['"widget_preview", session.identity', '"id" to JsonPrimitive(id)', '"size" to JsonPrimitive(effectiveSize)',
  '"charging" to if (effectiveSize == "1x1") JsonNull else JsonPrimitive(charging)',
  'result.systemLong("widgetId") != id.toLong()', 'result.systemText("size") != effectiveSize) return@protect']);
assert.ok(page.includes('widget_preview') && page.includes('systemText("base64")'));
assert.ok(page.includes('if (missing) listOf(vin)') && page.includes('val choices = listOf("") + vehicles.map'));
assert.match(page, /id == 0[\s\S]*asp_cws_reset_global/);
assert.match(preview, /WidgetPreview\(Activity activity\)/);
assert.ok(preview.includes('requestedSize') && preview.includes('base64'));
assert.doesNotMatch(preview, /WidgetProviders.updateAll|requestPinAppWidget|WidgetCar.download/);
const resourceDir = name => fs.readdirSync(path.join(root, 'app-shell/composeApp/src/commonMain/composeResources', name)).filter(file => file.endsWith('.xml')).map(file => readFileSync(path.join(root, 'app-shell/composeApp/src/commonMain/composeResources', name, file), 'utf8')).join('\n');
const resource = resourceDir('values');
const resourceZh = resourceDir('values-zh');
assert.ok(resource.includes('name="asp_cs_widget_vehicle"') && resourceZh.includes('name="asp_cs_widget_vehicle"'));
for (const match of (page + studio + apple).matchAll(/Res\.string\.(\w+)/g)) assert.ok(resource.includes('name="' + match[1] + '"') && resourceZh.includes('name="' + match[1] + '"'), 'Missing shared widget string: ' + match[1]);
console.log('PASS shared widget route, instance/reset scope, preview payload, vehicle retention, and bilingual resources');
console.log('Boundary: commonMain static contract plus existing native preview host; no publishing or device validation.');
