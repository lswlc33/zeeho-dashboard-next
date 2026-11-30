#!/usr/bin/env node
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const output = path.resolve(process.env.COPY_REVIEW_OUTPUT || path.join(root, 'artifacts/vehicle-copy-review'));
const data = JSON.parse(readFileSync(path.join(output, 'inventory.json'), 'utf8'));
const html = readFileSync(path.join(output, 'index.html'), 'utf8');
assert.equal(data.schemaVersion, 1);
assert.ok(data.duplicateTextGroups.every(group => group.text.trim()), 'An absent description is not a duplicate sentence');
assert.equal(data.entries.length, 69);
assert.equal(data.summary.settings, 60);
assert.equal(data.summary.visibleEntries, 67);
assert.equal(data.summary.hiddenEntries, 2);
assert.equal(data.summary.groups, 10);
assert.equal(new Set(data.entries.map(e => e.id)).size, data.entries.length);
const row = id => { const result = data.entries.find(e => e.id === id); assert.ok(result, id); return result; };
const keys = id => new Set(row(id).variants.map(v => v.key));
const has = (id, key) => assert.ok(keys(id).has(key), id + ' missing ' + key);
const no = (id, key) => assert.ok(!keys(id).has(key), id + ' impossible ' + key);
const removedChinese = new Set(['cvs_list_inductive_hint', 'cvs_list_share_hint', 'cvs_list_nfc_hint', 'cvs_list_easy_hint', 'cvs_list_easy_two_hint', 'cvs_list_cast_hint', 'cvs_list_wallpaper_hint', 'cvs_list_firmware_hint']);
assert.deepEqual(data.entries.filter(entry => !entry.visibleInLayout).map(entry => entry.id), ['buttonTest', 'drivingRecorderSetting.privacyMode']);
assert.deepEqual(data.entries.filter(entry => entry.visibleInLayout && entry.group === 'Shortcut').map(entry => entry.id), ['ckMode', 'customButtonSingle', 'customButtonLeft', 'customButtonRight', 'customButtonCombination']);
assert.equal(data.entries.find(entry => entry.visibleInLayout && entry.group === 'Battery').id, 'precisionEndurance');
assert.match(row('buttonTest').notes.join(' '), /当前页面不会实际显示/);
assert.ok(!data.entries.some(entry => entry.notes.some(note => /试验按钮始终保留|demo 保留所有定义/.test(note))), 'Hidden shortcut definitions must not be described as visible');
has('batteryInfo', 'cbt_live_summary');
has('batteryInfo', '@raw:W');
has('current', '@raw:A');
has('mediaBluetoothMusicChannel', 'csd_channel_unrecognized');
no('mediaBluetoothMusicChannel', 'csd_unknown_value');
for (const id of ['ecoMaxSpeed', 'streetMaxSpeed', 'sportMaxSpeed']) {
  assert.deepEqual(keys(id), new Set(['cvs_speed_not_applicable', 'cv_unlimited', 'cv_speed']));
  const unsupported = row(id).variants.find(v => v.key === 'cvs_speed_not_applicable').condition;
  assert.match(unsupported, /AE5i Pro/, 'The reviewer must identify an unsupported i-model');
  assert.match(unsupported, /含字母 i/, 'The non-i rule must be reflected in every mode');
  assert.match(row(id).notes.join(' '), /非空且不含 i/, 'The reviewer must preserve the nonempty model guard');
}
for (const id of ['customButtonLeft', 'customButtonRight', 'customButtonCombination']) {
  no(id, 'cvs_speed_ae7_only'); no(id, 'csd_model_unavailable'); has(id, 'csd_unknown_option');
}
has('chargePower', 'csd_invalid_value'); has('chargePower', 'csd_unknown_option');
no('chargePower', 'csd_missing_value');
assert.deepEqual(keys('tireBand'), new Set(['cv_tire_band_front', 'cv_tire_band_rear', 'ctsp_tire_range_value', 'ctsp_tire_read_failed', 'csd_not_loaded', 'csd_unsupported', 'csd_read_only']));
assert.ok(!data.resources.csd_tire_band_summary, 'Old local four-parameter tire summary is no longer a row description');
assert.deepEqual(data.resources.ctsp_tire_range_value.placeholders.zh, ['%1$.1f', '%2$.1f']);
assert.match(row('tireBand').notes.join(' '), /不读取或回退本地偏好/);
assert.match(row('tireBand').variants.find(v => v.key === 'ctsp_tire_read_failed').condition, /不会回退旧本地区间/);
assert.match(row('tireBand').variants.find(v => v.key === 'csd_read_only').condition, /共享车辆/);
assert.match(row('tireBand').variants.find(v => v.key === 'csd_unsupported').condition, /防御性组合/);
assert.deepEqual(keys('ckMode'), new Set(['cv_ck_mode_hint']));
assert.equal(row('local-seat-visibility').variants.length, 4);
assert.equal(row('local-controller').variants.length, 2);
for (const id of ['originNfc', 'vehicleShare']) has(id, 'cv_shared_readonly');
for (const entry of data.entries) {
  assert.ok(entry.variants.length, 'No descriptions: ' + entry.id);
  if (!['originNfc', 'vehicleShare'].includes(entry.id)) no(entry.id, 'cv_shared_readonly');
  if (entry.metadata.control && !entry.metadata.noWrite && !entry.metadata.bodyKind.startsWith('speed:')) {
    assert.ok(!entry.variants.some(v => v.role.startsWith('current') && !['tireBand'].includes(entry.id)), 'Editable control value incorrectly included in summary: ' + entry.id);
  }
  for (const variant of entry.variants) {
    assert.ok(variant.condition && variant.placement && variant.source.path && variant.source.line > 0);
    const resource = data.resources[variant.key];
    assert.ok(resource, variant.key);
    assert.equal(typeof resource.zh, 'string'); assert.equal(typeof resource.en, 'string');
    assert.ok(resource.en && (resource.zh || removedChinese.has(variant.key)), 'Unexpected empty translation ' + variant.key);
    for (const locale of ['zh', 'en']) {
      const source = resource.source[locale];
      const lines = readFileSync(path.join(root, source.path), 'utf8').split('\n');
      assert.ok(lines[source.line - 1], 'Invalid source line ' + source.path + ':' + source.line);
      if (!resource.generatedTemplate) assert.ok(lines[source.line - 1].includes('name="' + variant.key + '"'), 'Resource key not at recorded line ' + variant.key);
    }
  }
}
const embedded = /<script type=application\/json id=review-data>([\s\S]*?)<\/script>/.exec(html);
assert.ok(embedded, 'Missing embedded inventory');
assert.ok(!embedded[1].includes('<'), 'Unescaped inline JSON');
assert.deepEqual(JSON.parse(embedded[1]), data);
assert.ok(!html.includes('__REVIEW_DATA__') && !html.includes('__REVIEW_STATE_CODE__'));
assert.ok(!/<script[^>]+src=|<link[^>]+href=["']?https?:/i.test(html), 'Page must work offline');
console.log('PASS: complete 69-entry catalog, bilingual resources, source lines, special summaries, reachable conditions, inline inventory and offline assets.');
