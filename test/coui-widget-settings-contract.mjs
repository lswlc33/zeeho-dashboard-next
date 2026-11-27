// Offline production-policy execution plus native UI/renderer boundary checks. No Gradle, Android host or old tree required.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, readFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const read = name => readFileSync(path.join(source, name), 'utf8');
const page = read('CouiWidgetSettingsPage.kt');
const preview = read('WidgetPreview.java');
const system = read('CouiSystemPage.kt');
assert.match(system, /if \(id == "widgets"\) \{\s*CouiWidgetSettingsPage\(repository, onBack, modifier\)\s*return/s, 'Widget route returns before system permission/root loading');
assert.doesNotMatch(page, /RootSupervisor|BackgroundProtection|ensureRoot|requestRoot|requestPermissions/, 'Widget settings has no root/background permission side effect');
assert.match(page, /listOf\(-1, 0, 1, 2, 3\)/, 'All supported appearance modes are available');
assert.match(page, /if \(verify\(expected\)\) return/, 'Selecting effective scalar values does not establish an override');
assert.match(page, /if \(next == expected.stats\(target.size\)\) return/, 'Selecting current metric preserves inherited layout');
assert.match(page, /CouiWidgetSettingsOwner\(now.currentAccountId, now.selectedVin, now.accountEpoch, now.vehicleEpoch\)/, 'Result guard covers account and vehicle epochs');
assert.match(page, /captured == generation.get\(\)/, 'Instance/size generation guards writes and preview results');
assert.match(page, /before.size == expected.size && before.sameOptions\(expected\)/, 'Queued writes require unchanged readback snapshot');
assert.match(page, /check\(verify\(readCouiWidget\(context, expected.id\)\)\)/, 'UI accepts only persisted readback values');
assert.match(page, /expected.id > 0\) readCouiWidget\(context, 0\)/, 'Instance reset inherits actual global defaults');
assert.match(page, /stats4x4 = WidgetStats.defaults[\s\S]*stats4x2 = WidgetStats.defaults/, 'Global reset checks both built-in layouts');
assert.match(page, /widgetId", -1\) == widget.id && reply.optString\("size"\) == size/, 'Preview response is matched to requested instance and size');
assert.match(page, /reply.getString\("base64"\)/, 'Native preview payload uses base64 contract');
assert.match(page, /preview.bitmap.width.toFloat\(\) \/ preview.bitmap.height/, 'Preview preserves actual render aspect');
assert.match(page, /if \(missing\) listOf\(widget.vin\)/, 'Unavailable saved vehicle stays selected rather than becoming follow-current');
assert.match(page, /renderer\?\.close\(\)/, 'Leaving page closes renderer lifecycle registration');
assert.match(preview, /WidgetPreview\(Activity activity\)/, 'Renderer works for native ComponentActivity and legacy bridge');
assert.match(preview, /!requestedSize.equals\(boundSize\(id\)\)/, 'Actual provider size cannot be forged by caller');
assert.match(preview, /r.stats.equals\(NativeStore.widgetStats/, 'Settings changed outside legacy bridge invalidate stats preview');
assert.match(preview, /put\("widgetId", r.id\).put\("size", sizeKey\(r.size\)\)/, 'Preview returns explicit scope identity');
assert.doesNotMatch(preview, /WidgetProviders.updateAll|requestPinAppWidget|WidgetCar.download/, 'Preview has no publishing/network side effects');
const resources = path.join(root, 'app-shell/webnext/src/main/res');
const xml = folder => readFileSync(path.join(resources, folder, 'strings_coui_widget_settings.xml'), 'utf8');
const strings = value => new Map([...value.matchAll(/<string name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)].map(x => [x[1], x[2]]));
const zh = strings(xml('values')), en = strings(xml('values-en'));
assert.equal(zh.size, 50, 'Feature has expected resource keys');
assert.deepEqual([...zh.keys()].sort(), [...en.keys()].sort(), 'Chinese and English keys match');
for (const [key, value] of zh) assert.deepEqual(value.match(/%\d+\$[ds]/g) || [], en.get(key).match(/%\d+\$[ds]/g) || [], key + ' format arguments match');
const available = new Set(readdirSync(path.join(resources, 'values')).filter(x => x.endsWith('.xml')).flatMap(x => [...readFileSync(path.join(resources, 'values', x), 'utf8').matchAll(/<(?:string|plurals|string-array)\s+name="([^"]+)"/g)].map(m => m[1])));
for (const match of page.matchAll(/R\.string\.(\w+)/g)) assert.ok(available.has(match[1]), 'Missing string: ' + match[1]);
console.log('Widget settings UI/preview scope and bilingual resource boundaries: passed');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
    const dir = path.join(cache, group, artifact);
    for (const candidate of version ? [version] : readdirSync(dir).sort((a,b) => b.localeCompare(a,'en',{numeric:true})))
        for (const hash of readdirSync(path.join(dir, candidate))) {
            const file = path.join(dir, candidate, hash, artifact + '-' + candidate + '.jar');
            if (existsSync(file)) return file;
        }
    throw Error('Missing cached dependency: ' + artifact);
}
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java') : 'java';
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std, annotations,
    jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'), jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-widget-settings-'));
const classes = path.join(temp, 'classes'); mkdirSync(classes);
function run(args) {
    const result = spawnSync(java, args, {encoding:'utf8', timeout:60000, maxBuffer:4*1024*1024});
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status, 0, 'Widget settings contract failed');
}
try {
    run(['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect',
        '-classpath',[std,annotations].join(path.delimiter),'-d',classes,path.join(source,'CouiWidgetSettingsModel.kt'),path.join(root,'test/CouiWidgetSettingsContract.kt')]);
    run(['-Dfile.encoding=UTF-8','-cp',[classes,std].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiWidgetSettingsContractKt']);
} finally {
    assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep));
    rmSync(temp, {recursive:true, force:true});
}
