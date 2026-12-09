import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { ROOT, command, zipEntries } from '../tools/release-inspect.mjs';

const app = 'io.github.lswlc33.zeehocoui';
const impl = 'io.github.lswlc33.zeehowebnext';
const uiClasses = ['CouiUiProbeActivity', 'CouiDemo'];
const legacyClasses = ['NotifyProbeActivity', 'WidgetLayoutCheckActivity'];
const runner = 'CouiUiPolishInstrumentation';
const demoAsset = 'assets/coui_demo.json';
const zipAsset = 'assets/zeeho_dashboard_alive.zip';
const classes = [...uiClasses, ...legacyClasses, runner];
const main = 'app-shell/webnext/src/main';
const text = path => readFileSync(join(ROOT, path), 'utf8');

function files(path) {
  const absolute = join(ROOT, path);
  if (!existsSync(absolute)) return [];
  return readdirSync(absolute, { withFileTypes: true }).flatMap(entry => {
    const child = `${path}/${entry.name}`;
    return entry.isDirectory() ? files(child) : [child];
  });
}

function checkSources() {
  const published = [main, ...['debug', 'isolated-debug-disabled', 'ship', 'release'].map(v => `app-shell/webnext/src/${v}`)];
  const localProbes = new RegExp(`(?:${classes.join('|')})\\.(?:kt|java)$|/(?:${demoAsset}|${zipAsset})$`);
  for (const path of published.flatMap(files)) {
    assert.doesNotMatch(path, localProbes);
    if (path.endsWith('/AndroidManifest.xml')) {
      assert.doesNotMatch(text(path), new RegExp(classes.join('|')));
      assert.doesNotMatch(text(path), /android:usesCleartextTraffic="true"|android:networkSecurityConfig=/);
    }
  }
  assert.match(text(`${main}/AndroidManifest.xml`), /android:usesCleartextTraffic="false"/);
  const appBuild = text('app-shell/webnext/build.gradle.kts');
  const debugBlock = appBuild.match(/\bdebug\s*\{([^}]*)\}/);
  assert.ok(debugBlock, 'Standard Debug build type must exist');
  assert.match(debugBlock[1], /applicationIdSuffix\s*=\s*"\.test"/, 'KMP Debug must coexist with the standard package');
  assert.doesNotMatch(debugBlock[1], /isDebuggable\s*=\s*false/, 'Standard Debug must remain debuggable');
  assert.match(debugBlock[1], /resValue\("string",\s*"app_name_variant",\s*"几何面板 KMP Test"\)/);
  assert.match(appBuild, /applicationId\s*=\s*"io\.github\.lswlc33\.zeehocoui"/);
  assert.match(appBuild, /resValue\("string",\s*"app_name_variant",\s*"几何面板"\)/);
  const ordinaryDebugGuard = /androidComponents\.finalizeDsl\s*\{\s*dsl\s*->\s*dsl\.sourceSets\.getByName\("debug"\)\.setRoot\("src\/isolated-debug-disabled"\)\s*\}/;
  assert.match(appBuild, ordinaryDebugGuard, 'Debug source isolation must not depend on whether a package suffix exists');
  assert.doesNotMatch(appBuild.replace(debugBlock[0], ''), /applicationIdSuffix|coui-ui-polish|coui-legacy-probe/);
  assert.match(text(`${main}/res/values/strings.xml`), /<string name="app_name" translatable="false">@string\/app_name_variant<\/string>/);
  assert.match(text(`${main}/AndroidManifest.xml`), /android:authorities="\$\{applicationId\}\.update"/);
  assert.match(appBuild, /variant\.applicationId\.map\s*\{\s*ResValue\(/);
  const shortcuts = text(`${main}/res/xml/shortcuts.xml`);
  assert.equal((shortcuts.match(/android:targetPackage="@string\/app_package_name"/g) || []).length, 4);
  assert.doesNotMatch(shortcuts, /android:targetPackage="io\.github\.lswlc33\.zeehocoui"/);
  const source = `${main}/java/${impl.replaceAll('.', '/')}`;
  for (const file of ['CouiRepository.kt', 'CouiDashboard.kt', 'CouiHomePage.kt']) {
    assert.doesNotMatch(text(`${source}/${file}`), /CouiDemo\b|\bdemoMode\b|onDemoChange/);
  }
  const repository = text(`${source}/CouiRepository.kt`);
  assert.match(repository, /if \(!storageBroken && mutableState\.value\.accounts\.isNotEmpty\(\)\) refresh\(\)/);
  const ui = text('test/coui-ui-polish.init.gradle');
  assert.match(ui, /applicationIdSuffix = '\.uiprobe'/);
  assert.match(ui, /sourceSets\.debug\.assets\.setSrcDirs/);
  assert.match(ui, /sourceSets\.androidTest\.kotlin\.setSrcDirs/);
  assert.match(ui, /applicationId\.get\(\) != 'io\.github\.lswlc33\.zeehocoui\.uiprobe'/);
  const legacy = text('test/coui-legacy-probe.init.gradle');
  assert.match(legacy, /applicationIdSuffix = '\.legacyprobe'/);
  assert.match(legacy, /applicationId\.get\(\) != 'io\.github\.lswlc33\.zeehocoui\.legacyprobe'/);
  const generatedAssets = 'build/coui-legacy-probe-assets';
  assert.ok(legacy.includes(generatedAssets));
  assert.ok(text('tools/build-keepalive.mjs').includes(`app-shell/${generatedAssets}/${zipAsset.split('/')[1]}`));
  assert.deepEqual(files('test/coui-ui-polish/debug/assets'), [`test/coui-ui-polish/debug/${demoAsset}`]);
  assert.doesNotMatch(text('test/coui-ui-polish/debug/AndroidManifest.xml'), /usesCleartextTraffic|NotifyProbeActivity|WidgetLayoutCheckActivity/);
  assert.doesNotMatch(text('test/coui-legacy-probe/debug/AndroidManifest.xml'), /usesCleartextTraffic|CouiUiProbeActivity/);
  assert.equal(files('app-shell/webnext/src/androidTest').some(p => p.endsWith(`/${runner}.kt`)), false);
  console.log('PASS: KMP .test identity and label, unconditional source isolation, provider/shortcut routing, first-run guard and explicit fixture metadata');
}

const modes = {
  debug: { suffix: '.test', debug: true, label: '几何面板 KMP Test' },
  ship: { suffix: '' },
  release: { suffix: '' },
  ui: { suffix: '.uiprobe', debug: true, expected: uiClasses, assets: [demoAsset], activities: uiClasses.slice(0, 1) },
  'ui-test': { suffix: '.uiprobe.test', expected: [runner], runner: true },
  legacy: { suffix: '.legacyprobe', debug: true, expected: legacyClasses, assets: [zipAsset], activities: legacyClasses },
};

function checkApk(mode, apk) {
  const spec = modes[mode];
  assert.ok(spec, `Unknown mode: ${mode}`);
  const aapt = process.env.AAPT2 || (process.platform === 'win32' ? 'E:/Android/Sdk/build-tools/37.0.0/aapt2.exe' : 'aapt2');
  const manifest = command(aapt, ['dump', 'xmltree', apk, '--file', 'AndroidManifest.xml']);
  const entries = zipEntries(readFileSync(apk));
  const dex = [...entries].filter(([name]) => /^classes(?:\d+)?\.dex$/.test(name)).map(([, read]) => read());
  assert.ok(dex.length > 0, `${mode}: missing dex`);
  for (const name of classes) {
    // The test APK naturally references the two target-APK classes, without defining them.
    if (!spec.runner || !uiClasses.includes(name)) {
      assert.equal(dex.some(data => data.includes(`L${impl.replaceAll('.', '/')}/${name};`)),
        spec.expected?.includes(name) ?? false, `${mode}: DEX marker ${name}`);
    }
    assert.equal(manifest.includes(`${impl}.${name}`),
      (spec.activities?.includes(name) ?? false) || (spec.runner === true && name === runner), `${mode}: manifest class ${name}`);
  }
  for (const name of [demoAsset, zipAsset]) {
    assert.equal(entries.has(name), spec.assets?.includes(name) ?? false, `${mode}: ZIP entry ${name}`);
  }
  const badging = command(aapt, ['dump', 'badging', apk]);
  assert.equal(badging.match(/^package: name='([^']+)'/m)?.[1], app + spec.suffix, `${mode}: package`);
  if (spec.label) assert.equal(badging.match(/^application-label:'([^']+)'/m)?.[1], spec.label, `${mode}: label`);
  if (spec.runner) {
    assert.ok(manifest.split('\n').some(line => line.includes('android:targetPackage') && line.includes(`="${app}.uiprobe"`)),
      'Instrumentation must target the isolated app');
  } else {
    assert.doesNotMatch(manifest, /E: instrumentation|android:testOnly[^=\n]*=(?:true|\(type 0x12\)0xffffffff)|android:networkSecurityConfig/);
    assert.match(manifest, /android:usesCleartextTraffic[^=\n]*=(?:false|\(type 0x12\)0x0)\s*$/m);
    assert.equal(/^application-debuggable/m.test(badging), !!spec.debug, `${mode}: debuggable`);
  }
  console.log(`PASS: ${mode} APK manifest, DEX and assets (${dex.length} DEX files)`);
}

const args = process.argv.slice(2);
if (args.length === 0) checkSources();
else {
  assert.ok(args.length === 3 && args[0] === '--apk', 'Usage: node test/coui-debug-isolation-contract.mjs [--apk <debug|ship|release|ui|ui-test|legacy> <path>]');
  checkApk(args[1], args[2]);
}
