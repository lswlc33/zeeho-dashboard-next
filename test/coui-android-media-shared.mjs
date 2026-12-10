import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const shared = new URL('../app-shell/composeApp/src/commonMain/', import.meta.url);
const android = new URL('../app-shell/webnext/src/main/', import.meta.url);
const ui = new URL('kotlin/io/github/lswlc33/zeehocoui/ui/', shared);
const names = ['AndroidMediaPages.kt', 'AndroidMediaData.kt', 'AndroidMediaWallpaperCanvas.kt', 'AndroidMediaAudio.kt', 'AndroidMediaProjection.kt', 'AndroidMediaVisual.kt', 'AndroidMediaMall.kt'];
const pages = Object.fromEntries(await Promise.all(names.map(async name => [name, await readFile(new URL(name, ui), 'utf8')])));
const strings = xml => new Map([...xml.matchAll(/<string\s+name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)].map(([, key, value]) => [key, value]));
const resources = async folder => {
  const files = ['strings_media_parity.xml', 'strings_media_host.xml', 'strings_media_acceptance.xml', 'strings_mall.xml'];
  const xml = (await Promise.all(files.map(name => readFile(new URL('composeResources/' + folder + '/' + name, shared), 'utf8')))).join('\n');
  const keys = [...xml.matchAll(/<string\s+name="([^"]+)"/g)].map(([, key]) => key);
  assert.equal(new Set(keys).size, keys.length, 'Duplicate media resource in ' + folder);
  assert.doesNotMatch(xml, /&(?!amp;|lt;|gt;|quot;|apos;|#\d+;|#x[0-9a-fA-F]+;)/, 'Unescaped XML entity');
  return strings(xml);
};
const [en, zh] = await Promise.all(['values', 'values-zh'].map(resources));
const custom = new Set(['action_unavailable', 'file_unavailable', 'audio_unavailable', 'transport_unavailable',
  'cast_unavailable', 'cloud_unavailable', 'store_unavailable', 'market_unavailable', 'mall_unavailable',
  'draft_note', 'no_verified_records', 'connection_unknown', 'model_preview', 'model_platform', 'clip_no_source', 'cwp_crop_zoom', 'cwp_crop_horizontal', 'cwp_crop_vertical']);

test('media pages resolve all controls through equal bilingual resource keys', () => {
  assert.deepEqual([...en.keys()].sort(), [...zh.keys()].sort());
  const refs = new Set(Object.values(pages).flatMap(source => [...source.matchAll(/Res\.string\.(media_\w+)/g)].map(([, key]) => key)));
  for (const key of refs) for (const locale of [en, zh]) assert.ok(locale.has(key), 'Missing resource ' + key);
  assert.ok(refs.size >= 125, 'Actual Android media control text must remain present');
  assert.ok(en.size >= 780, 'Original media family resources must include wallpaper transfer');
});

test('media resource content is copied verbatim from original Android locales', async () => {
  for (const [folder, transplanted] of [['values', zh], ['values-en', en]]) {
    const directory = new URL('res/' + folder + '/', android);
    const originals = new Map((await Promise.all((await readdir(directory)).filter(name => name.endsWith('.xml')).map(async name =>
      [...strings(await readFile(new URL(name, directory), 'utf8'))]))).flat());
    // Verbatim parity applies to transplanted Android keys; added host/mall copy is covered by bilingual key resolution.
    const parity = strings(await readFile(new URL('composeResources/' + (folder === 'values' ? 'values-zh' : 'values') + '/strings_media_parity.xml', shared), 'utf8'));
    for (const [key, text] of parity) {
      const original = key.slice('media_'.length);
      if (custom.has(original)) continue;
      assert.equal(text, originals.get(original), key + ' must retain Android resource content');
    }
  }
});

test('every media family route renders its original content rather than a capability page', () => {
  const source = pages['AndroidMediaPages.kt'];
  for (const route of ['audio', 'audio_market', 'sound_apply', 'cast', 'carlife', 'wallpapers', 'wallpaper_experimental', 'home_wallpaper', 'vehicle_model', 'mall']) {
    assert.ok(source.includes('"' + route + '" -> AndroidMedia'), 'Missing route ' + route);
  }
  assert.match(source, /key\(route, state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin, state.accountEpoch, state.vehicleEpoch\)/);
  for (const source of Object.values(pages)) {
    assert.ok(!source.includes(String.fromCharCode(0)), 'Production Kotlin source must not contain NUL');
    assert.doesNotMatch(source, /CapabilitiesPage\(/);
    assert.doesNotMatch(source, /import android\./);
    assert.doesNotMatch(source, /LaunchedEffect[^{]*\{[^}]*repository\.(call|send|write)\(/);
  }
  assert.match(source, /show = reason != null/);
});

test('audio, cast, artwork and mall keep their original form and entry structures', () => {
  const audio = pages['AndroidMediaAudio.kt'];
  for (const label of ['media_am_entry_hint', 'media_cm_choose_audio', 'media_cm_audio_name_hint', 'media_cm_upload_once_hint',
    'media_cm_vehicle_actions', 'media_sa_local_prepare', 'media_sa_download_prepare', 'media_cs_connection', 'media_cs_slots', 'media_cs_write_note']) assert.ok(audio.includes(label), label);
  assert.match(audio, /"sound_apply\/" \+ audio.text\("id", "audioId"\) \+ "\/" \+ code/);
  const projection = pages['AndroidMediaProjection.kt'];
  for (const label of ['media_cmc_step_wifi', 'media_cmc_step_cast', 'media_cmc_log_title', 'media_cl_start_source',
    'media_cl_send_output', 'media_cl_test_pattern', 'media_cl_left', 'media_cl_right', 'media_cl_top', 'media_cl_bottom']) assert.ok(projection.includes(label), label);
  const visual = pages['AndroidMediaVisual.kt'];
  for (const label of ['media_cw_tab_mine', 'media_cw_tab_market', 'media_cw_main_area', 'media_cw_speed_area', 'media_home_wallpaper_enabled',
    'media_home_wallpaper_alpha', 'media_home_wallpaper_blur', 'media_vm_style_title', 'media_vm_source_title', 'media_vm_custom_pick']) assert.ok(visual.includes(label), label);
  const mall = pages['AndroidMediaMall.kt'];
  for (const label of ['media_cmall_cart', 'media_cmall_addresses', 'media_cmall_my_orders', 'media_cmall_ledger',
    'media_cmall_receiver', 'media_cmall_phone', 'media_cmall_province', 'media_cmall_city', 'media_cmall_region', 'media_cmall_street']) assert.ok(mall.includes(label), label);
});

test('wallpaper and mall retain original floating capsules and transfer hierarchy', () => {
  const visual = pages['AndroidMediaVisual.kt'];
  const mall = pages['AndroidMediaMall.kt'];
  for (const source of [visual, mall]) {
    assert.match(source, /(?:AndroidMediaFloatingPage|CouiPageScaffold)\(/);
    assert.match(source, /FloatingEditToolbar\(visible\s*=\s*true,\s*materialEffect\s*=\s*true\)/);
    assert.doesNotMatch(source, /bottomBar\s*=/);
    assert.doesNotMatch(source, /FloatingEditToolbar\([^)]*\)\s*\{\s*Row\(/);
  }
  const transfer = visual.slice(visual.indexOf('internal fun AndroidMediaWallpaperExperimentalPage'), visual.indexOf('internal fun AndroidMediaHomeWallpaperPage'));
  const ordered = ['media_cwp_canvas', 'item("main")', 'item("speed")', 'item("align_speed")', 'media_cwt_step_prepare', 'media_cwt_step_connect', 'media_cwt_step_send', 'media_cwt_log_empty'];
  let previous = -1;
  for (const token of ordered) { const next = transfer.indexOf(token); assert.ok(next > previous, token + ' must keep original Android order'); previous = next; }
  const connection = visual.slice(visual.indexOf('internal fun AndroidMediaWallpaperConnection'), visual.indexOf('internal fun AndroidMediaWallpaperExperimentalPage'));
  assert.match(transfer, /AndroidMediaWallpaperConnection\(/);
  for (const token of ['media_cwt_auto', 'media_cwt_manual', 'media_cwt_ssid', 'media_cwt_password', 'media_cwt_wifi_settings', 'media_cwt_connect_now']) assert.ok(connection.includes(token), token);
  assert.match(transfer, /preparation.complete\(preparedRevision,spec\)/);
  assert.match(transfer, /stillPrepared=\{ preparation.current\(held\) \}/);
  assert.match(visual, /androidMediaVehicleHome\(state\)/);
  assert.ok(!visual.includes('state.obj("home")'));
  assert.match(visual, /session\.host\.VehicleArtworkPreview\(session\.identity,/,  'The model screen invokes the real platform artwork renderer');
  assert.match(mall, /DisposableEffect\(session\) \{ onDispose \{ session.close\(\) \} \}/);
  assert.match(visual, /officialModel.isNotBlank\(\)\s*->\s*Res.string.media_vm_support/);
  assert.match(visual, /modelRaw.isNotBlank\(\)\s*->\s*Res.string.media_vm_missing_bad_url/);
  assert.ok(pages['AndroidMediaPages.kt'].includes('negative = DialogButtonBarAction(stringResource(Res.string.media_cm_cancel))'));
});

test('production media projections reject missing identities, invalid replies and unrelated vehicle metadata', () => {
  const contract = compileKotlinOffline({
    sources: [fileURLToPath(new URL('kotlin/io/github/lswlc33/zeehocoui/data/AppModels.kt', shared)),
      fileURLToPath(new URL('AndroidMediaData.kt', ui)), fileURLToPath(new URL('AndroidMediaWallpaperCanvas.kt', ui)),
      fileURLToPath(new URL('./CouiAndroidMediaSharedContract.kt', import.meta.url))],
    extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'), cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
    mainClass: 'io.github.lswlc33.zeehocoui.ui.CouiAndroidMediaSharedContractKt', prefix: 'coui-android-media-shared-',
  });
  try { assert.match(contract.run(), /PASS production shared media projections/); } finally { contract.dispose(); }
});
