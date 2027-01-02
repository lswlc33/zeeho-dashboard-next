import assert from 'node:assert/strict';
import fs, { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const ui = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui');
const read = name => readFileSync(path.join(ui, name), 'utf8');
const page = read('AndroidSystemWidgetPage.kt');
const system = read('AndroidSystemPage.kt');
const preview = readFileSync(path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/WidgetPreview.java'), 'utf8');
assert.ok(system.includes('route == "widgets" -> AndroidSystemWidgetsPage(state, onBack, modifier)'));
assert.ok(page.includes('rememberAndroidSystemSession("widgets"'));
assert.doesNotMatch(page, /RootSupervisor|BackgroundProtection|requestPermissions|requestRoot/);
const studio = read('SystemSurfaceStudio.kt');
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
for (const field of ['dark', 'showName', 'showTime', 'statsHidden', 'mediumArt', 'largeArt',
                     'mediumControls', 'largeControls', 'accent', 'tripKm', 'reserveKm', 'timeMode', 'tap', 'vin']) {
  assert.ok(page.includes('set("' + field + '",') && page.includes('("' + field + '")'), 'Missing read/write mapping for ' + field);
}
ordered(page, ['if (size != "1x1" && studio.showTime) item', 'asp_cws_time_relative', 'asp_cws_time_absolute',
  'asp_cws_tap_open', 'asp_cws_tap_refresh']);
assert.doesNotMatch(page, /widget\.pin|asp_cws_(?:wallpaper|add)|widget_wallpaper/);
assert.ok(page.includes('session.data.systemRows("widgets")'));
for (const action of ['widget.set', 'widget.reset']) assert.ok(page.includes('session.run("' + action + '"'));
ordered(page, ['val id = selectedId', 'widgets.firstOrNull { it.systemLong("id").toInt() == id }',
  'fun canWrite() = ready && !session.busy && selectedId == id', 'session.data.systemRows("widgets").any { it == widget }',
  'if (session.loaded && id != 0 && widget == null)', 'selectedId = 0', 'asp_cws_instance_removed',
  'if (reset && canWrite()) session.run("widget.reset", systemArgs("id" to JsonPrimitive(id)))',
  'selectedTabIndex = targetTabs.indexOf(WidgetTargetTab(id, effectiveSize))',
  'selectedId = tab.id', 'if (tab.id == 0) defaultSize = tab.size']);
for (const size of ['2x2', '4x2', '4x4']) {
  for (const group of ['', 'Charging']) assert.ok(page.includes('metrics("stats' + size + group + '")'));
}
const catalog = readFileSync(path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/WidgetStats.java'), 'utf8');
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
for (const match of page.matchAll(/Res\.string\.(\w+)/g)) assert.ok(resource.includes('name="' + match[1] + '"') && resourceZh.includes('name="' + match[1] + '"'), 'Missing shared widget string: ' + match[1]);
console.log('PASS shared widget route, instance/reset scope, preview payload, vehicle retention, and bilingual resources');
console.log('Boundary: commonMain static contract plus existing native preview host; no publishing or device validation.');
