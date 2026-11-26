import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const moduleRoot = new URL('../app-shell/webnext/src/main/', import.meta.url);
const source = (name) => readFileSync(new URL('java/io/github/lswlc33/zeehowebnext/' + name, moduleRoot), 'utf8');
const page = source('CouiWallpaperPage.kt');
const experimental = source('CouiWallpaperExperimental.kt');
const market = source('CouiWallpaperMarket.kt');
const preview = source('CouiWallpaperPreview.kt');
const flow = source('CouiWallpaperTransfer.kt');
const jobs = source('WallpaperTransferJobs.java');
let checks = 0;
function verify(source, pattern, message) {
  assert.match(source, pattern, message);
  checks++;
}

verify(page, /onOpenExperimental: \(\(\) -> Unit\)\? = null/, 'Dashboard may inject a stacked destination');
verify(page, /onOpenExperimental = openExperimental[\s\S]*IconButton\(onClick = openExperimental\)/, 'Both tabs enter through the same callback');
verify(page, /rememberSaveable\(frameKey\) \{ mutableIntStateOf\(0\) \}/, 'Save the tab index across stacked navigation');
verify(page, /if \(editorOpen\) \{\s*CouiPage\(title = stringResource\(R.string.cw_new\)/, 'Create uses an independent COUI page');
verify(page, /onDismissFinished = \{[\s\S]*transferRow = target/, 'Close the detail overlay before navigating');
verify(page, /indicatorPadding = page.contentPadding[\s\S]*contentPadding = page.contentPadding/, 'Only the refresh indicator and inner list receive insets');
verify(page, /wallpaperTransferSteps\(transfer, local = false/, 'Owned wallpaper uses the staged native flow');
verify(experimental, /wallpaperTransferSteps\(transfer, local = true/, 'Experimental wallpaper uses the same staged native flow');
verify(experimental, /BackHandler \{[\s\S]*else -> close\(\)/, 'System Back follows the supplied parent callback');
verify(market, /MarketInstrumentPreview\(preview,[\s\S]*MarketInstrumentPreview\(item,/, 'Both market previews use the same instrument composition');
verify(preview, /clip\(RoundedCornerShape[\s\S]*main\(Modifier.fillMaxSize\(\)\)[\s\S]*absoluteOffset\(x = maxWidth \*/, 'Speed is placed within the clipped instrument canvas');
verify(flow, /item\("package"\)[\s\S]*item\("vehicle_connection"\)[\s\S]*item\("send"\)[\s\S]*item\("transfer_log"\)/, 'Package, connection, send and logs are displayed in order');
verify(flow, /if \(manual\) \{\s*item \{ WallpaperCredential\(transfer, true\) \}\s*item \{ WallpaperCredential\(transfer, false\)/, 'Credentials appear only in manual mode');
verify(flow, /putBoolean\("android.content.extra.IS_SENSITIVE", true\)/, 'Clipboard suppresses sensitive preview where supported');
verify(flow, /positive = DialogButtonBarAction[\s\S]*transfer\?\.run\("apply"\)/, 'The final positive confirmation sends the command');
assert.equal((flow.match(/\.run\("apply"\)/g) ?? []).length, 1);
checks++;
verify(jobs, /nativeHost != null && !j.packageReady && !"download".equals\(action\)/, 'Native actions require a prepared package');
verify(jobs, /nativeHost != null && j.manualRequested \? null : verifiedGroup/, 'Manual mode cannot use a stale P2P route');
verify(jobs, /if \("result_unknown".equals\(error\)\) j.transferTerminal = true/, 'Unknown result blocks another send on this ticket');
verify(jobs, /WallpaperWire\(socket.getInputStream\(\), guarded\).transfer[\s\S]*guard\(j, op\); finish\(j, op, "done"\)/, 'Only a completed wire transfer can publish done');

const localeKeys = (dir) => [...readFileSync(new URL('res/' + dir + '/strings_coui_wallpaper_transfer.xml', moduleRoot), 'utf8')
  .matchAll(/<string name="(cwt_[a-z0-9_]+)">/g)].map((match) => match[1]).sort();
assert.deepEqual(localeKeys('values'), localeKeys('values-en'));
assert.deepEqual([...new Set([...flow.matchAll(/R\.string\.(cwt_[a-z0-9_]+)/g)].map((m) => m[1]))].filter((key) => !localeKeys('values').includes(key)), []);
checks += 2;
console.log('Wallpaper flow static wiring: ' + checks + ' checks passed (no Gradle, device or network)');
