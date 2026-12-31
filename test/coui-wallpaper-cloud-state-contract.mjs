// Offline static contract: official cloud wallpaper state must use the typed body, report fields,
// fresh list reads and the official in-use markers. No Gradle, network or device.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = (file) => readFileSync(path.join(root, file), 'utf8');
const flow = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaWallpaperFlow.kt');
const policy = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaWallpaperPolicy.kt');
const visual = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaVisual.kt');
const endpoints = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppFeatureEndpoints.kt');
const upload = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppFeatureUpload.kt');
const requests = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppFeatureRequests.kt');
let checks = 0;
const verify = (condition, message) => { assert.ok(condition, message); checks++; };

verify(/androidMediaWallpaperUseBody\(captured\.vin,wallpaperId\)/.test(flow) &&
  !/mediaJson\("wallpaperId" to wallpaperId/.test(flow), 'useWallpaper sends the official numeric body');
verify(/androidMediaWallpaperUseBody\(captured\.vin, wallpaperId\)/.test(flow), 'cloud apply also uses the typed body');
verify(flow.indexOf('read("wallpaper_page"') > flow.indexOf('wallpaper_bt_report'), 'local apply refreshes the cloud list after report');
verify(flow.indexOf('read("wallpaper_detail"') > flow.indexOf('useWallpaperProgress'), 'cloud apply refreshes detail after progress completes');
verify(/delay\(1_000\)/.test(flow), 'cloud progress polls at the official 1s interval');
verify(/androidMediaWallpaperReportBody\(record,true\)/.test(flow), 'bluetooth report uses the official job body');
verify(/wallpaperId" to wallpaperId, "vinNo" to vin/.test(policy), 'policy builds wallpaperId as a JSON number');
verify(/\"reason\" to reason/.test(policy), 'report carries the optional official reason field');
verify(/androidMediaWallpaperListUsing\(session\.records\["wallpaper_page"\]/.test(visual), 'list reads the top-level isUsingWallpaper flag');
verify(/androidMediaWallpaperRowInUse\(row\)/.test(visual), 'list rows use the official useState marker');
verify(/androidMediaWallpaperThemeConflict\(home\)/.test(visual) && /media_host_wallpaper_theme_conflict/.test(visual), 'apply flow shows the official theme conflict confirmation');
verify(/wallpaper_save".*query = mapOf\("vinNo" to "\{vin\}", "wallpaperName" to "\{wallpaperName\}"\)/.test(endpoints), 'save sends vinNo and wallpaperName in the query');
verify(/fun typeField[\s\S]*Content-Type: text\/plain/.test(upload) &&
  upload.indexOf('for (type in multipart.fields.getValue("types")') > upload.indexOf('for (file in multipart.files)'), 'types are ordered text/plain parts after files');
verify(/Content-Type: "\+file\.mime/.test(upload), 'files use the extension-derived MIME type');
verify(/it\.length in 1\.\.15/.test(upload), 'wallpaperName is limited to 15 characters');
verify(/\"wallpaper_use\" ->/.test(requests) && /id\.isString/.test(requests), 'wallpaper_use rejects string ids in validation');
verify(/androidMediaWallpaperSlotTypes = listOf\("2", "1"\)/.test(policy), 'the panel exposes exactly the official two slots');
verify(!/"3" ->/.test(policy) && !/"4" ->/.test(policy), '3/4 slot crops are not supported by the panel');
verify(/listOf\("2", "1"\)\.take\(files\.size\)/.test(upload), 'upload parts stay ordered 2 then 1 and reject 3/4');
verify(/androidMediaWallpaperListInUse\(list\.data\) != false/.test(flow), 'apply success is gated on a fresh cloud list read');
console.log('Wallpaper cloud state contract: ' + checks + ' checks passed (static; runtime covered by commonTest)');
