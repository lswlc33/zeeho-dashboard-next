import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const moduleRoot = new URL('../app-shell/webnext/src/main/', import.meta.url);
const source = (name) => readFileSync(new URL('java/io/github/lswlc33/zeehowebnext/' + name, moduleRoot), 'utf8');
const page = source('CouiWallpaperPage.kt');
const experimental = source('CouiWallpaperExperimental.kt');
const editor = source('CouiWallpaperEditor.kt');
const framing = source('CouiWallpaperFramingPage.kt');
const cloud = source('CouiWallpaperCloudEditor.kt');
const upload = source('CouiWallpaperUpload.kt');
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
verify(page, /if \(editorOpen && editorFrame != null && canvas != null\)[\s\S]*key\(editorFrame, canvas\)[\s\S]*CouiWallpaperCloudEditor\(/, 'A dedicated create page is scoped to its owner session and canvas');
verify(cloud, /WallpaperCloudEditorLayout\([\s\S]*CouiPageScaffold\(title = stringResource\(R.string.cw_new\)/, 'The cloud editor delegates its complete layout to an independent COUI scaffold');
verify(page, /onDismissFinished = \{[\s\S]*transferRow = target/, 'Close the detail overlay before navigating');
verify(page, /indicatorPadding = page.contentPadding[\s\S]*contentPadding = page.contentPadding/, 'Only the refresh indicator and inner list receive insets');
verify(page, /wallpaperTransferSteps\(transfer, local = false/, 'Owned wallpaper uses the staged native flow');
verify(experimental, /wallpaperTransferSteps\(transfer, local = true/, 'Experimental wallpaper uses the same staged native flow');
verify(experimental, /val canvas = couiExperimentalWallpaperCanvas\(state\)[\s\S]*couiExperimentalWallpaperCanvas\(repository.state.value\) == canvas/, 'Experimental editor uses the model canvas for rendering and draft validation');
const alignBody = editor.match(/    fun alignFrom\([^)]*\) \{([\s\S]*?)\n    \}/)?.[1] ?? '';
verify(alignBody, /select\(sourceUri, mainFrame\.alignSpeed\(size\)\)/, 'Align takes a new speed framing from the original full-screen source');
assert.doesNotMatch(editor, /transfer\?*\.|\.upload\(|\.send\(|repository\.call\(/, 'The shared editor only edits and renders locally'); checks++;
for (const [screen, encoding] of [[experimental, 'LOCAL_PNG'], [cloud, 'CLOUD_JPEG']]) {
  for (const layer of ['main','speed']) verify(screen, new RegExp(`RenderWallpaperLayer\\(${layer}, ${layer}Frame, WallpaperEditorOutput\\.${encoding}`), 'Both layers use the correct output for this destination');
  verify(screen, /WallpaperFramingPage\(canvas, main, speed, layer,/, 'Both entry points use the same framing page');
}
verify(framing, /if \(isSpeed\) item \{\s*ArrowPreference\(title = stringResource\(R\.string\.cwp_align_speed\)[\s\S]*card\.alignFrom\(front, mainFrame, mainPreview\.sourceSize\)/, 'Only the speed card tab aligns from the full-screen draft');
verify(editor, /LOCAL_PNG -> CouiWallpaperUpload\.renderEditorPng[\s\S]*CLOUD_JPEG -> CouiWallpaperUpload\.renderEditorJpeg/, 'Select format before local preview, not at HTTP submission');
verify(upload, /fun renderEditorPng[\s\S]*readCrop\(context, uri, framing, png = true[\s\S]*fun renderEditorJpeg[\s\S]*readCrop\(context, uri, framing, png = false/, 'Both encodings share the same renderer');
verify(upload, /framing\.fit\(sourceSize\)[\s\S]*canvas\.drawBitmap\([\s\S]*cropped\.compress\(if \(png\) Bitmap\.CompressFormat\.PNG else Bitmap\.CompressFormat\.JPEG/, 'Only encoding differs after transforming the source');
verify(cloud, /pending !== review \|\| busy[\s\S]*current\(\) && review\.matches\(key\(\), name\)[\s\S]*store\.edit\(\)\.putBoolean\(ticket, true\)\.commit\(\)[\s\S]*if \(!recorded\)[\s\S]*CouiWallpaperUpload\.upload\(frame\.vin, frame\.owner\.token, review\.name, review\.main, review\.speed, canvas, ::valid\)/, 'Only the confirmed JPEGs may be uploaded after the owner/VIN/content ticket is recorded');
verify(cloud, /alive\.get\(\) && wallpaperCloudWritable\(state, frame\) && couiWallpaperCanvas\(state\) == canvas/, 'Closing, ownership changes and canvas changes invalidate the operation');
verify(cloud, /if \(result\.unknown\) \{ message = R\.string\.cw_upload_unknown; return@launch \}/, 'Unknown is not a successful upload or an automatic retry');
verify(cloud, /onDismissRequest = \{ pending = null \}[\s\S]*negative = DialogButtonBarAction[^\n]*\{ pending = null \}[\s\S]*positive = DialogButtonBarAction[\s\S]*if \(review != null\) confirm\(review\)/, 'Dismiss and Cancel only clear the review; only the positive action confirms');
verify(upload, /Content-Type: image\/jpeg[\s\S]*file\(main, MAIN_TYPE\)[\s\S]*if \(speed != null\) file\(speed, SPEED_TYPE\)/, 'Official multipart uses JPEG and preserves the original layer ordering');
verify(cloud, /!result\.accepted[\s\S]*repository\.call\("wallpaper_detail"[\s\S]*isCurrent = ::valid\)[\s\S]*if \(!valid\(\)\) return@launch[\s\S]*wallpaperUploadAudit\(data, result\.wallpaperId\)/, 'Only an accepted upload can start review; an unverified read never becomes approval');
assert.equal((cloud.match(/CouiWallpaperUpload\.upload\(/g) ?? []).length, 1); checks++;
verify(experimental, /main\.uri == null \|\| main\.image != null[\s\S]*speed\.uri == null \|\| speed\.image != null/, 'Never prepare a partial package while a selected layer is pending or failed');
verify(editor, /if \(fresh\(\)\) crop\.image = image/, 'A stale image cannot replace newer framing');
for (const locale of ['values', 'values-en']) {
  const cloudTexts = readFileSync(new URL(`res/${locale}/strings_coui_wallpaper.xml`, moduleRoot), 'utf8');
  verify(cloudTexts, /name="cw_upload_confirm_body">[^<]*%1\$s[^<]*%2\$d[^<]*%3\$d[^<]*%4\$s/, 'Confirm dialog uses real main dimensions in each language');
  verify(cloudTexts, /name="cw_confirm_speed_size">[^<]*%1\$d[^<]*%2\$d/, 'Optional speed-card dimensions are localized');
  const texts = readFileSync(new URL(`res/${locale}/strings_coui_wallpaper_parity.xml`, moduleRoot), 'utf8');
  for (const key of ['cwp_align_speed', 'cwp_align_speed_hint', 'cwp_framing_reset']) {
    verify(texts, new RegExp(`<string name="${key}">[^<]+</string>`), `Framing action must be labelled in ${locale}`);
  }
}
verify(experimental, /BackHandler \{[\s\S]*else -> close\(\)/, 'System Back follows the supplied parent callback');
verify(market, /MarketInstrumentPreview\(preview,[\s\S]*MarketInstrumentPreview\(item,/, 'Both market previews use the same instrument composition');
verify(preview, /clip\(RoundedCornerShape[\s\S]*main\(Modifier.fillMaxSize\(\)\)[\s\S]*absoluteOffset\(x = maxWidth \*/, 'Speed is placed within the clipped instrument canvas');
verify(flow, /item\("package"\)[\s\S]*item\("vehicle_connection"\)[\s\S]*item\("send"\)[\s\S]*item\("transfer_log"\)/, 'Package, connection, send and logs are displayed in order');
verify(flow, /SegmentButton\(items = listOf\(stringResource\(R.string.cwt_auto\), stringResource\(R.string.cwt_manual\)\)/, 'Connection modes use COUI segmented buttons');
verify(flow, /if \(manual\) \{\s*item \{ WallpaperCredential\(transfer, true\) \}\s*item \{ WallpaperCredential\(transfer, false\) \}[\s\S]*WallpaperAction\(R.string.cwt_wifi_settings,[\s\S]*else item \{[\s\S]*R.string.cwt_connect_now/, 'Manual credentials and Wi-Fi settings are separate from the auto button');
verify(flow, /BasicComponent\(title = label, summary = value\.ifBlank[\s\S]*endActions = \{\s*IconButton\([\s\S]*Icon\(COUIIcons.Copy, contentDescription = copyLabel/, 'Credentials have accessible trailing copy icons');
verify(flow, /putBoolean\("android.content.extra.IS_SENSITIVE", true\)/, 'Clipboard suppresses sensitive preview where supported');
verify(flow, /private fun WallpaperAction[\s\S]*Button\(onClick = onClick,[\s\S]*ButtonDefaults.buttonColorsPrimary\(\)/, 'Stage commands use theme-colored COUI buttons');
verify(flow, /WallpaperAction\(R.string.cwt_send, enabled = transfer != null && !transfer.busy && !transfer.terminal,[\s\S]*transfer\?\.requestSend\(\)/, 'Send remains actionable before package/route readiness');
verify(flow, /sendHint = if \(!canConfirm\) R.string.cwt_prepare_first else 0/, 'Missing package gets immediate feedback');
verify(flow, /positive = DialogButtonBarAction[\s\S]*transfer\?\.send\(\)/, 'Only final positive confirmation sends');
assert.equal((flow.match(/run\("apply", manual\)/g) ?? []).length, 1);
checks++;
verify(flow, /LaunchedEffect\(transfer\) \{ transfer\?\.loadTarget\(\) \}/, 'Wi-Fi details are loaded without a manual read step');
verify(flow, /suspend fun prepare\(read: suspend \(JSONObject\) -> WallpaperTransferInput\)[\s\S]*jobs.prepareNative\(ticket, input.spec[\s\S]*fun connect\(\) \{ scope.launch \{ startOperation\("connection_failed"\)/, 'Both stages share the identity-bound connection ticket');
verify(jobs, /String prepareNative[\s\S]*!j.spec.wifiAddress.equals\(spec.wifiAddress\) \|\| !j.spec.carIp.equals\(spec.carIp\)[\s\S]*"target_changed"/, 'Package preparation cannot change the selected vehicle route');
verify(jobs, /if \("apply".equals\(action\) && !j.packageReady\)/, 'Package gate applies to sending, not to connecting');
assert.doesNotMatch(jobs, /nativeHost != null && !j.packageReady/, 'Never reinstate a package gate on all native network actions');
checks++;
verify(jobs, /if \("apply".equals\(action\) && !nativeApply && !freshRoute\(j\)\)/, 'Native app does not need a previously verified route to attempt transfer');
verify(jobs, /WallpaperActivity.validate\(file, j.spec, \(\) -> guard\(j, op\)\);\s*inspect\(j, op\);\s*if \(!j.connected\) \{ fail\(j, op, "not_connected"\); return; \}[\s\S]*socket.connect/, 'Package, identity and live route are checked before connecting the transfer socket');
verify(jobs, /verifyManual = nativeApply && \(manualApply \|\| !autoAvailable\(j\)\)[\s\S]*j.manualRequested = verifyManual;[\s\S]*nativeHost.requestPermission\(true, granted ->/, 'A manual send verifies only the hotspot and checks the relevant permission');
verify(jobs, /nativeHost != null && j.manualRequested \? null : verifiedGroup/, 'Manual mode cannot use a stale P2P route');
verify(jobs, /if \("result_unknown".equals\(error\)\) j.transferTerminal = true/, 'Unknown result blocks another send on this ticket');
verify(jobs, /WallpaperWire\(socket.getInputStream\(\), guarded\).transfer[\s\S]*guard\(j, op\); finish\(j, op, "done"\)/, 'Only a completed wire transfer can publish done');

const localeKeys = (dir) => [...readFileSync(new URL('res/' + dir + '/strings_coui_wallpaper_transfer.xml', moduleRoot), 'utf8')
  .matchAll(/<string name="(cwt_[a-z0-9_]+)">/g)].map((match) => match[1]).sort();
assert.deepEqual(localeKeys('values'), localeKeys('values-en'));
assert.deepEqual([...new Set([...flow.matchAll(/R\.string\.(cwt_[a-z0-9_]+)/g)].map((m) => m[1]))].filter((key) => !localeKeys('values').includes(key)), []);
checks += 2;
// Grid cards must be reachable through semantics and stay lazy after pagination.
const marketCard = market.slice(market.indexOf('private fun MarketCard('), market.indexOf('private fun MarketStat('));
verify(marketCard, /\.combinedClickable\([\s\S]*role = Role.Button/, 'Wallpaper tiles expose a focusable button action');
verify(marketCard, /onClickLabel = stringResource\(R.string.mk_open_details\)[\s\S]*onLongClickLabel = stringResource\(R.string.mk_open_menu\)/, 'Both accessibility actions use localized labels');
verify(marketCard, /onClick = onClick,[\s\S]*onLongClick = onLongPress,/, 'Accessibility and touch invoke the same detail and menu callbacks');
assert.doesNotMatch(marketCard, /pointerInput|detectTapGestures/, 'Raw pointer-only input must not replace the semantic actions'); checks++;
verify(market, /items\(\s*count = \(visible.size \+ 2\) \/ 3,[\s\S]*key = \{ rowIndex -> "grid:\$\{visible\[rowIndex \* 3\].id\}" \}/, 'Each three-card row is its own stable-keyed lazy item');
verify(market, /visible.subList\(rowIndex \* 3, minOf\(rowIndex \* 3 \+ 3, visible.size\)\)/, 'Each composed row reads only its bounded three-card slice');
assert.doesNotMatch(market, /item\("grid"\)|visible.chunked\(3\).forEach/, 'Pagination must not keep all thumbnail rows in one eager item'); checks++;
verify(market, /repeat\(3 - trio.size\) \{ Spacer\(Modifier.weight\(1f\)\) \}/, 'A partial final row retains three equal-width columns');
for (const locale of ['values', 'values-en']) {
  const labels = readFileSync(new URL('res/' + locale + '/strings_coui_market.xml', moduleRoot), 'utf8');
  for (const key of ['mk_open_details', 'mk_open_menu']) {
    verify(labels, new RegExp('<string name="' + key + '">[^<]+</string>'), 'Wallpaper tile action is localized in ' + locale);
  }
}
console.log('Wallpaper flow static wiring: ' + checks + ' checks passed (no Gradle, device or network)');
