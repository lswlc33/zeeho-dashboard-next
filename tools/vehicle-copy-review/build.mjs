#!/usr/bin/env node
// Build an offline editorial workspace. Never write Android resources or contact a vehicle.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync, writeFileSync, mkdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { loadVehicleSettingCatalog } from '../vehicle-settings-index.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '../..');
const pkg = 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/';
const pagePath = pkg + 'vehicle/settings/ui/CouiVehicleSettingsPage.kt';
const resolverPath = pkg + 'vehicle/settings/CouiVehicleSettingResolver.kt';
const catalogPath = pkg + 'vehicle/settings/CouiVehicleSettingCatalog.kt';
const policyPath = pkg + 'CouiSettingDisplayPolicy.kt';
const resRoot = 'app-shell/webnext/src/main/res';
const slash = value => value.split(path.sep).join('/');
const read = file => readFileSync(path.join(root, file), 'utf8');
const source = (file, needle) => {
  const text = read(file);
  const at = text.indexOf(needle);
  assert.ok(at >= 0, `Description source contract changed: ${file}: ${needle}`);
  return { path: file, line: text.slice(0, at).split('\n').length };
};

function decodeXml(value) {
  return value.replace(/&(#x[0-9a-fA-F]+|#\d+|amp|lt|gt|quot|apos);/g, (_, entity) => {
    const named = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };
    if (Object.hasOwn(named, entity)) return named[entity];
    return String.fromCodePoint(Number.parseInt(entity.slice(entity.startsWith('#x') ? 2 : 1), entity.startsWith('#x') ? 16 : 10));
  });
}
function androidText(body) {
  const decoded = [...body.matchAll(/<!\[CDATA\[([\s\S]*?)\]\]>|([^<]+)|<[^>]*>/g)]
    .map(part => part[1] !== undefined ? part[1] : decodeXml(part[2] ?? '')).join('');
  const unquoted = decoded.startsWith('"') && decoded.endsWith('"') ? decoded.slice(1, -1) : decoded;
  return unquoted.replace(/\\u([0-9a-fA-F]{4})|\\([ntr"'@?\\])/g, (_, unicode, escape) => unicode
    ? String.fromCharCode(Number.parseInt(unicode, 16)) : ({ n: '\n', t: '\t', r: '\r' }[escape] ?? escape)).trim();
}
function readResources(locale) {
  const dir = `${resRoot}/${locale === 'zh' ? 'values' : 'values-en'}`;
  const map = new Map();
  for (const file of readdirSync(path.join(root, dir)).filter(name => /^strings.*\.xml$/.test(name)).sort()) {
    const relative = `${dir}/${file}`;
    const xml = read(relative).replace(/<!--[\s\S]*?-->/g, comment => comment.replace(/[^\r\n]/g, ' '));
    for (const match of xml.matchAll(/<string\b([^>]*)>([\s\S]*?)<\/string\s*>/g)) {
      const attribute = /\bname\s*=\s*(?:"([^"]+)"|'([^']+)')/.exec(match[1]);
      assert.ok(attribute, `String without name: ${relative}`);
      const key = decodeXml(attribute[1] ?? attribute[2]);
      assert.ok(!map.has(key), `Duplicate ${locale} resource ${key}`);
      map.set(key, { text: androidText(match[2]), source: { path: relative, line: xml.slice(0, match.index).split('\n').length } });
    }
  }
  return map;
}
const locales = { zh: readResources('zh'), en: readResources('en') };
const resources = {};
function lookup(key, locale, seen = []) {
  assert.ok(!seen.includes(key), `Cyclic resource alias ${key}`);
  const record = locales[locale].get(key);
  assert.ok(record, `Missing ${locale} resource ${key}`);
  return record.text.startsWith('@string/') ? lookup(record.text.slice(8), locale, [...seen, key]) : record;
}
const placeholders = text => [...text.matchAll(/%(?:\d+\$)?[-#+ 0,(<]*\d*(?:\.\d+)?[a-zA-Z%]/g)].map(m => m[0]);
function localized(key) { return Object.fromEntries(['zh', 'en'].map(locale => [locale, lookup(key, locale).text])); }
function addResource(key) {
  if (!resources[key]) {
    const zh = lookup(key, 'zh'), en = lookup(key, 'en');
    resources[key] = { key, zh: zh.text, en: en.text, source: { zh: zh.source, en: en.source },
      placeholders: { zh: placeholders(zh.text), en: placeholders(en.text) } };
  }
}
function addTemplate(key, zh, en, codeSource) {
  resources[key] = { key, zh, en, source: { zh: codeSource, en: codeSource }, placeholders: { zh: placeholders(zh), en: placeholders(en) },
    generatedTemplate: true };
}

const catalog = loadVehicleSettingCatalog(); // Compiled production catalog: no duplicate row whitelist.
const groups = [];
for (const entry of catalog) {
  const id = entry.group ?? 'Independent';
  if (!groups.some(group => group.id === id)) groups.push({ id, title: entry.groupTitleResource
    ? localized(entry.groupTitleResource) : { zh: '独立入口', en: 'Independent' } });
}
const priority = '同一时刻最多选中一个状态片段，依次为：共享车管理限制 → 未加载 → 车型限制 → 不支持 → 缺少值 → 值无效 → 未知选项 → 只读。前项命中后，后项不显示。';
const entries = catalog.map(definition => {
  const spec = definition.setting;
  const entry = { id: definition.id, title: localized(definition.titleResource), group: definition.group ?? 'Independent',
    kind: definition.kind, visibleInLayout: definition.visibleInLayout, visibility: definition.visibilityRule,
    notes: [], variants: [], metadata: { eligibility: definition.eligibilityRule, options: definition.optionsRule, naming: definition.naming } };
  const add = (key, role, condition, placement, file = pagePath, needle = `R.string.${key}`) => {
    addResource(key);
    const variant = { id: `${entry.id}::${role}::${key}`, key, role, condition, placement, source: source(file, needle) };
    assert.ok(!entry.variants.some(item => item.id === variant.id), `Duplicate usage ${variant.id}`);
    entry.variants.push(variant);
  };
  const codeValue = (key, text, condition) => {
    const codeSource = source(pagePath, 'spec.unit.isNotBlank() && raw.toDoubleOrNull()?.isFinite()');
    addTemplate(key, text, text, codeSource);
    entry.variants.push({ id: `${entry.id}::current::${key}`, key, role: 'current', condition, placement: '当前值片段（代码拼接模板）', source: codeSource });
    entry.notes.push('以 @ 开头的条目来自代码拼接而非 strings 资源；%1$s 表示实际回读值，草稿不会更改车辆数值。');
  };
  if (!entry.visibleInLayout) entry.notes.push('目录保留但当前布局隐藏；以下是现有描述逻辑在渲染该项时的分支，当前页面不会实际显示。');
  if (definition.visibilityRule === 'CustomKey') entry.notes.push('先应用布局资格：buttonTest 仅保留定义，在全部车型、模式及 demo 中均不显示。其余快捷键按车型和模式筛选：非 Joystick 显示单键；Joystick 独立模式显示左右键，组合模式显示组合键；demo 保留全部布局可见定义。');
  if (definition.visibilityRule === 'ExternalDeviceFallback') entry.notes.push('无车布局仍保留此外设入口。');
  if (!spec) {
    if (entry.id === 'local-seat-visibility') {
      for (const [key, mode] of [['cvs_seat_show_all', '完整显示'], ['cvs_seat_hide_status', '隐藏状态'], ['cvs_seat_hide_action', '隐藏操作'], ['cvs_seat_hide_all', '全部隐藏']]) {
        add(key, 'current', `本机座桶显示模式为「${mode}」时。`, '整段描述', pagePath, `R.string.${key}`);
      }
      entry.notes.push('显示模式尚未加载时描述为空。');
    } else if (entry.id === 'local-controller') {
      const file = pkg + 'CouiControllerPage.kt';
      add('cc_entry_supported', 'explanation', 'controllerSupported(model) 为真（当前策略覆盖 AE4 支持分支、AE6 / 昔涟系列）。', '整段描述', file);
      add('cc_entry_test', 'explanation', '上述车型检查为假，入口仍可进入试验页面。', '整段描述', file);
    } else {
      const hints = { 'inductive-unlock': 'cvs_list_inductive_hint', 'action-cast': 'cvs_list_cast_hint', 'action-wallpaper': 'cvs_list_wallpaper_hint',
        'action-firmware': 'cvs_list_firmware_hint', 'action-audio': 'cv_tool_audio_hint', 'local-external-device': 'cvs_list_external_hint', widget_entry: 'cf_widgets_hint' };
      assert.ok(hints[entry.id], `New navigation entry needs description audit: ${entry.id}`);
      add(hints[entry.id], 'explanation', '此入口可见时固定显示。', '整段描述');
    }
    if (entry.variants.some(variant => resources[variant.key].zh === '')) entry.notes.push('中文固定说明已按审校移除；空说明不占位，英文仍保留原文。');
    return entry;
  }
  const body = spec.bodyKind;
  entry.metadata = { ...entry.metadata, control: spec.control, noWrite: spec.noWrite, noState: spec.noState, bodyKind: body };
  if (body.startsWith('speed:')) {
    add('cvs_speed_not_applicable', 'override', '本档速度不可用：含共享车、demo、型号为空或含字母 i（大小写不区分，例如 AE5i Pro）、未明确支持、未成功读取本档或回读无效。覆盖通用状态描述。', '整段描述');
    add('cv_unlimited', 'current', '本档可用且有效值等于 999。', '整段描述');
    add('cv_speed', 'current', '本档可用且有效整数值不等于 999；%1$d 是当前速度。', '整段描述');
    entry.notes.push('ECO / Street / Sport 的车型条件为型号非空且不含 i（大小写不区分）；仍要求明确支持和本档有效回读。速度分支整段替换通用描述，不再追加通用状态句。');
    return entry;
  }
  if (body === 'ck_mode') {
    add('cv_ck_mode_hint', 'explanation', '快捷键模式行可见时固定显示；通用状态片段不渲染。', '整段描述');
    return entry;
  }
  if (body === 'tire_band') {
    const loaded = '已取得身份匹配的完整云端前后轮配置';
    const labels = 'context.getString(if (it.sensor.position == 1) R.string.cv_tire_band_front';
    add('cv_tire_band_front', 'current-front', `${loaded}；前轮数值前的轮位名称。`, '当前值标签（前轮）', pagePath, labels);
    add('cv_tire_band_rear', 'current-rear', `${loaded}；后轮数值前的轮位名称。`, '当前值标签（后轮）', pagePath, labels);
    add('ctsp_tire_range_value', 'current-range', `${loaded}；每轮分别使用此双参数模板：%1$.1f 为下限、%2$.1f 为上限。`, '轮内数值模板（前后轮各一次）', pagePath, '" " + context.getString(R.string.ctsp_tire_range_value');
    add('ctsp_tire_read_failed', 'fallback', '没有身份匹配的完整云端快照，包括未加载、读取失败、缺少轮位或身份已切换；不会回退旧本地区间。', '当前值回退片段');
    add('csd_not_loaded', 'issue', 'tireSettingsLoaded 为假；与云端读取失败回退片段拼接，优先于不支持与只读。', '互斥状态片段');
    add('csd_unsupported', 'issue', '防御性组合：tireSettingsLoaded 为真且 demo 为真；正常演示路径不主动加载云端配置。', '互斥状态片段（防御分支）');
    add('csd_read_only', 'issue', '非 demo、完整云端快照已加载、共享车辆；显示真实区间后追加只读提示。', '互斥状态片段');
    entry.notes.push('区间从云端逐轮获取，不读取或回退本地偏好；前轮与后轮按顺序分别拼接「轮位名称 + 空格 + 区间模板」，两轮间以「 · 」连接，然后追加一个互斥状态。');
    entry.notes.push('胎压行以云端快照决定 loaded/supported；共享车允许查看但不保存。demo 不主动加载；不支持文案仅保留策略的防御性已加载 demo 组合。');
    return entry;
  }
  const lithium = entry.id === 'batteryInfo';
  if (lithium) {
    add('cbt_live_summary', 'override', '温度或 SOH 满足现有锂电识别条件时，覆盖当前值/状态/说明；%1$s 电压、%2$s 温度、%3$s 健康度，缺项为 —，%% 是字面百分号。', '整段描述');
    entry.notes.push('锂电摘要优先于所有通用状态；下列片段仅用于未识别为锂电时。识别依赖有效非零温度或 0 < SOH ≤ 100。');
  }
  const only = spec.noState || ['nfc', 'share', 'button_test'].includes(body);
  const suffix = lithium ? '（且未识别为锂电）' : '';
  const hasModel = spec.modelAe7 || (spec.modelJoystick && definition.visibilityRule !== 'CustomKey');
  if (spec.modelJoystick && definition.visibilityRule === 'CustomKey') entry.notes.push('非 Joystick 车型在布局筛选时已隐藏本项；demo 则放行车型检查，因此不出现通用车型不符描述。');
  if (hasModel) {
    add('cvs_speed_ae7_only', 'override', `非 demo、车型不满足${spec.modelAe7 ? ' AE7 ' : ' Joystick '}要求，且车型字符串非空${suffix}；整段替换，优先于未加载等状态。`, '整段描述');
    add('csd_model_unavailable', 'issue', `车型字符串为空、非 demo 且模型检查失败；车辆设置已加载${suffix}。`, '互斥状态片段', pagePath);
  }
  if (['share', 'nfc'].includes(body)) add('cv_shared_readonly', 'issue', '非 demo 的共享车辆管理入口；此状态优先于未加载。', '互斥状态片段');
  add('csd_not_loaded', 'issue', `设置 values 尚未加载（包括 fromBattery 行）${suffix}；无更高优先级覆盖。`, '互斥状态片段');
  if (spec.capabilities.length || body === 'chargePower') add('csd_unsupported', 'issue', `已加载、车型允许；supported 为假且未被「值缺失但无明确拒绝」兜底${suffix}。能力明确拒绝或特定支持判定失败时出现。`, '互斥状态片段');
  if (!only && body !== 'chargePower') add('csd_missing_value', 'issue', `已加载、车型允许、能力未明确拒绝，但当前值为空${suffix}；优先级高于无效值和只读。`, '互斥状态片段');
  if (!only && (['Switch', 'Slider', 'Palette'].includes(spec.control)) && body !== 'chargePower') {
    const invalid = { Switch: '非空回读不严格等于 0 或 1', Slider: '非空回读不能转成有限浮点数或不在当前 range 内', Palette: '非空回读不能转成整数 1…24' }[spec.control];
    add('csd_invalid_value', 'issue', `所有更高优先级状态均未命中，${invalid}${suffix}。`, '互斥状态片段');
  }
  if (body === 'chargePower') add('csd_invalid_value', 'issue', '运行时进入锂电 Slider，正整数回读含前导零或加号（如 0700 / +700），规范化候选值与原始字符串不匹配；其他更高优先级状态均未命中。', '互斥状态片段');
  if (!only && ['Choice', 'Palette'].includes(spec.control)) add('csd_unknown_option', 'issue', `运行时控件为 Choice 或 Palette，非空回读未与 options 的值字符串精确匹配${suffix}；且更高优先级（包括 InvalidValue）未命中。Palette 的 01 / +1 等非规范字符串也可能落此分支。`, '互斥状态片段');
  if (!only && spec.noWrite) add('csd_read_only', 'issue', `noWrite，且所有更高优先级状态均未命中${suffix}。`, '互斥状态片段');
  entry.notes.push(priority);
  const controlsValue = !spec.noWrite && !only && ['Switch', 'Choice', 'Slider', 'Palette'].includes(spec.control);
  if (only) entry.notes.push('仅执行动作/导航的行不在描述中添加当前值。');
  else if (controlsValue) entry.notes.push('当前值由开关、下拉或滑杆等控件承载，描述不重复显示；成功且没有额外说明时描述为空。');
  else {
    add('cv_not_available', 'current', `回读为空时的当前值片段${suffix}；可与「未加载」或「缺少值」拼接。`, '当前值片段');
    if (spec.control === 'Switch') {
      add('cv_switch_on', 'current', '当前值严格等于 1。', '当前值片段');
      add('cv_switch_off', 'current', '当前值严格等于 0。', '当前值片段');
    } else if (spec.control === 'Value' && spec.unit) codeValue(`@raw:${spec.unit}`, `%1$s ${spec.unit}`, `非空数值可解析为有限数字${suffix}；%1$s 为原始读数。`);
    else if (spec.control === 'Slider') codeValue('@percentage', '%1$s%', '当前值能解析成数字；%1$s 为当前值。');
    else for (const option of spec.options) add(option.titleResource, `current-${option.value}`, `当前值与候选 ${option.value} 完全匹配。`, '当前值片段', catalogPath, `R.string.${option.titleResource}`);
    const unknown = spec.control === 'Value' && spec.key === 'mediaBluetoothMusicChannel' ? 'csd_channel_unrecognized' : 'csd_unknown_value';
    add(unknown, 'current', `非空读数不满足当前控件的值展示规则${suffix}。`, '当前值片段');
  }
  if (body === 'nfc') add('cvs_list_nfc_hint', 'explanation', '该管理行的固定附加说明，可与状态句拼接。', '附加说明片段', resolverPath);
  else if (body === 'share') add('cvs_list_share_hint', 'explanation', '该管理行的固定附加说明，可与状态句拼接。', '附加说明片段', resolverPath);
  else if (spec.noState) {
    add('csd_phone_hours_missing', 'explanation', 'withdrawalStartTime 或 withdrawalEndTime 任一为空。', '附加说明片段', resolverPath);
    add('cvp_phone_state', 'explanation', '开始和结束时段均非空；%1$s / %2$s 分别为这两个回读时段。', '附加说明片段', resolverPath);
  } else {
    const hint = body === 'button_test' ? 'cvp_button_test_hint' : body === 'easy' ? 'cvs_list_easy_hint' : spec.rowKey === 'easyReadyGoV2' ? 'cvs_list_easy_two_hint' : body === 'chargePower' ? 'csd_charge_power_hint' : null;
    if (hint) add(hint, 'explanation', '固定附加说明，可与状态句拼接。', '附加说明片段', resolverPath);
  }
  if (entry.variants.some(variant => resources[variant.key].zh === '')) entry.notes.push('中文固定说明已按审校移除；状态提示按原优先级保留，英文仍保留原文。');
  return entry;
});

// Include reference counts outside this row surface so a shared edit is not misleading.
const references = new Map(Object.keys(resources).map(key => [key, new Set()]));
function scan(directory) {
  for (const item of readdirSync(path.join(root, directory), { withFileTypes: true })) {
    const relative = `${directory}/${item.name}`;
    if (item.isDirectory()) scan(relative);
    else if (/\.(kt|java)$/.test(item.name)) {
      for (const match of read(relative).matchAll(/R\.string\.(\w+)/g)) {
        if (references.has(match[1])) references.get(match[1]).add(relative);
      }
    }
  }
}
scan('app-shell/webnext/src/main/java');
for (const [key, record] of Object.entries(resources)) {
  record.references = [...references.get(key) ?? []].sort();
  record.externalReferences = record.references.filter(file => ![pagePath, resolverPath, catalogPath, pkg + 'CouiControllerPage.kt'].includes(file));
  record.usageCount = entries.flatMap(entry => entry.variants).filter(v => v.key === key).length;
  record.entryCount = entries.filter(entry => entry.variants.some(v => v.key === key)).length;
}
const duplicateTextGroups = [];
for (const locale of ['zh', 'en']) {
  const byText = new Map();
  for (const [key, record] of Object.entries(resources)) {
    if (!record[locale].trim()) continue; // An absent summary is not a shared sentence.
    const keys = byText.get(record[locale]) ?? []; keys.push(key); byText.set(record[locale], keys);
  }
  for (const [text, keys] of byText) if (keys.length > 1) duplicateTextGroups.push({ locale, text, keys });
}
const sourceFiles = [pagePath, resolverPath, catalogPath, policyPath, pkg + 'vehicle/settings/CouiVehicleSettingPolicy.kt', pkg + 'CouiControllerPage.kt',
  ...new Set(Object.values(resources).flatMap(record => Object.values(record.source).map(s => s.path)))].sort();
const data = { schemaVersion: 1, generatedFrom: '当前工作树生产 Catalog、Resolver、页面 summary 分支及中英资源；不含账号、车辆或云端数据。',
  fingerprint: createHash('sha256').update(JSON.stringify({ catalog, entries, resources, groups })).update(sourceFiles.map(file => `${file}\n${read(file)}`).join('\n')).digest('hex'),
  summary: { entries: entries.length, settings: catalog.filter(e => e.setting).length, visibleEntries: entries.filter(e => e.visibleInLayout).length,
    hiddenEntries: entries.filter(e => !e.visibleInLayout).length, groups: groups.filter(g => entries.some(e => e.group === g.id && e.visibleInLayout && g.id !== 'Independent')).length,
    resources: Object.keys(resources).length, usages: entries.reduce((sum, e) => sum + e.variants.length, 0) },
  groups, entries, resources, duplicateTextGroups, sourceFiles,
  scopeNotes: [
    '范围是车辆设置主列表每一行的描述（summary），含全部目录定义和当前隐藏项。二级页面、弹窗正文、控件候选列表、按钮与整页错误提示不属于这些行的描述。',
    '按真实分支整理可出现的片段和参数模板；动态数字与时段无限多，保留格式占位符而不伪造实车样本。',
    '设置页默认隐藏灰显不可用行；打开显示不可用项后可查看对应描述。目录清单仍完整保留这些分支。',
    '通用描述按「当前值 → 一个问题状态 → 附加说明」拼接；每个片段 trim、去空、去重，以「 · 」连接，最终无文本则不显示。特殊整段覆盖见各条条件。',
    '同一个 key 在多个设置中引用的是共享资源；仅文字相同但 key 不同的条目独立维护。修改共享资源还可能影响页面以外的引用，需在回填代码时审查。',
    '所有修改和删除仅保存在本浏览器草稿；删除表示不显示此片段的编辑意图，不会删除 XML 节点，不会写入源码或发送车辆操作。导出 JSON 用于备份、导入和后续回填。',
    '导出 JSON 与当前指纹匹配后才能导入；本地存储不可用时仍可编辑并导出，请在关闭前备份。'
  ] };
assert.equal(new Set(entries.map(e => e.id)).size, entries.length);
assert.ok(entries.every(entry => entry.variants.length > 0), 'Every catalog entry must have an audited description branch');
assert.ok(read(policyPath).includes('.filter(String::isNotEmpty).distinct().joinToString(" · ")'), 'Re-audit summary composition');
const args = process.argv.slice(2);
const outIndex = args.indexOf('--output');
const output = outIndex < 0 ? path.join(root, 'artifacts/vehicle-copy-review') : path.resolve(args[outIndex + 1]);
mkdirSync(output, { recursive: true });
const json = JSON.stringify(data);
const template = readFileSync(path.join(here, 'template.html'), 'utf8');
const state = readFileSync(path.join(here, 'review-state.mjs'), 'utf8').replace(/^export\s+/gm, '');
assert.ok(template.includes('__REVIEW_DATA__') && template.includes('__REVIEW_STATE_CODE__'), 'Review template placeholders missing');
const safeJson = json.replaceAll('<', String.raw`\u003c`).replaceAll('\u2028', String.raw`\u2028`).replaceAll('\u2029', String.raw`\u2029`);
const html = template.replace('__REVIEW_DATA__', () => safeJson).replace('__REVIEW_STATE_CODE__', () => state);
writeFileSync(path.join(output, 'index.html'), html);
writeFileSync(path.join(output, 'inventory.json'), JSON.stringify(data, null, 2) + '\n');
console.log(JSON.stringify({ output: slash(output), ...data.summary, fingerprint: data.fingerprint, duplicateTextGroups: duplicateTextGroups.length }));
