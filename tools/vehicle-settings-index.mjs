#!/usr/bin/env node
// Generate documentation from compiled production catalog objects, never Compose/source-table extraction.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileVehicleSettingsContract } from '../test/coui-vehicle-settings-access.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const packageDir = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
// 共享 Compose 实现（composeApp/commonMain）用 shared: 前缀登记，避免只指向旧的 Android 页面。
const sharedPackageDir = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui');
const defaultSourceDir = path.join(packageDir, 'vehicle/settings');
const documentPath = path.join(root, 'docs/架构与维护/A-车辆设置条目索引.md');
const resourceDir = path.join(root, 'app-shell/webnext/src/main/res');

// These are implementation destinations, not a parallel inventory of settings or commands.
const navigationFiles = {
  inductive: ['shared:ui/AndroidDeviceConnectionPages.kt'],
  inductive3: ['shared:ui/AndroidDeviceConnectionPages.kt'],
  themes: ['shared:ui/AndroidMediaThemeShop.kt', 'shared:ui/ThemeShopModel.kt'],
  custom_drive_mode: ['shared:ui/CustomDriveModePage.kt'],
  controller: ['CouiControllerPage.kt'],
  cast: ['CouiMediaPages.kt', 'CouiCastStartFlow.kt'],
  carlife: ['CouiCarLifeActivity.kt'],
  vehicle_link: ['shared:ui/VehicleLinkPage.kt', 'shared:ui/VehicleLinkShell.kt'],
  wallpapers: ['CouiWallpaperPage.kt'],
  app_center: ['shared:ui/MeterAppCenterPage.kt', 'shared:platform/HaruKaze.kt'],
  ota: ['shared:ui/AndroidDevicePage.kt', 'shared:ui/AndroidDeviceOtaPages.kt'],
  audio: ['CouiMediaPages.kt'],
  external_devices: ['CouiExternalDevicesPage.kt'],
  widgets: ['shared:ui/AndroidSystemPage.kt', 'shared:ui/AndroidSystemWidgetPage.kt'],
  vehicle_nfc: ['shared:ui/AndroidDeviceConnectionPages.kt'],
  vehicle_share: ['shared:ui/AndroidDeviceConnectionPages.kt'],
};

// Human-readable rule legend only. Permission decisions remain in the production Resolver/Guard.
const legends = {
  visibility: {
    VehicleSelected: '真实车辆按眼睛按钮筛选：默认隐藏不可用的灰显行；展示全部时保留禁用原因，仍受布局与车型规则约束。已有有效回读的只读信息保留，临时加载/保存不触发行消失。账号加载完成后的 FirstRun/OfficialVehicle 或成功空车辆列表确认，改由纯样例模型展示全部布局行且禁用，不受眼睛影响；None 且未确认空列表或账号加载未完成不进入样例。',
  CustomKey: '其余布局可见条目沿用 customKeyRowVisible：demo 保留全部；非 demo 时 ckMode 仅 Joystick，customButtonSingle 仅非 Joystick，customButtonLeft/customButtonRight 仅 Joystick 独立模式，customButtonCombination 仅 Joystick 组合模式。Joystick 由现有 isJoystick 判断（AE7 / AE4 MY25）；不是新的车型授权。',
    Independent: '真实车辆按原规则显示独立卡片；账号加载完成后的已确认无真实车辆只读样例也显示该入口，但不可打开。不属于分组行数，两条路径均计入 PageModel.visibleCount。',
    WsFirmware: '自有和共享车辆（含租车）选择 WS 且宿主支持时均可打开应用中心。原厂固件和样例车辆不展示，眼睛开关不影响此条件。',
    MeterBattery: 'AE5i 属主车辆收到当前仪表 Wi-Fi 的有效 BATTERY 回执后显示。无回执时，眼睛按钮与无车样例均不展示。',
    ExternalDeviceFallback: '规则名保留既有元数据；真实车辆在目录指定分组内。账号加载完成后的 FirstRun/OfficialVehicle 或成功空车辆列表确认，使用统一离线样例，外设与其它布局行一样计数并禁用；None 且未确认空列表时仍保留原加载、无车或错误处理，不以样例替代。',
  },
  eligibility: {
    Speed: '速度分支先于 demo：拒绝 demo/shared；须通过现有 modeTopSpeedSupported（型号非空且不含 i/I、明确支持、每档有效回读），并有 speedReadValid 的成功读取证据。不能用其它档位成功放行本档。',
    Management: 'NFC/分享管理入口无可靠设置值：按 managementPanelSupported 检查 shared 与已报告 isSupport；能力缺项不等于拒绝，明确全部 false 禁用。demo 的 supported 早退仍保留，目标页继续执行自身门禁。',
    RearCollision: '沿用当前 Resolver：直报 RADAR_RCW 存在时要求 isSupport == true 且 isSupportSetting != false；不存在时才检查 RADAR_BLIND_MONITOR 父项支持且未拒绝设置，并要求名为 RADAR_RCW 的子项未明确拒绝支持/设置。仍受车型规则约束，未启用通用 supportParents 继承。',
    Local: '本机设置不产生设置行云端请求。ck_mode 只检查非 loading/非 writing；座桶附加行见附加入口规则。保存阶段仍验证本机身份与回执。',
    TirePressure: '逐轮取得本车云端胎压配置才支持；demo 不借用默认值，shared 仅查看。canOpen 使用 available，canEdit 还拒绝 shared/demo；传感器身份、范围及保存回读由独立胎压 Policy/Service 核验。',
    ReadOnly: 'noWrite 永不编辑/发送设置请求。有能力码时按现有非明确拒绝能力判断；无能力码时须有非空回读。demo 与车型门禁保留原先的早退顺序；界面只读展示不等于可编辑。',
    ChargePower: '沿用当前 Resolver：匹配能力非空且全部明确拒绝支持或设置时禁用；否则以当前功率值非空，或匹配能力中任一 isSupport == true 且 isSupportSetting != false 判定。canEditValue 允许从可信档位选择首个值，未知/加载中不会伪造当前值。',
    Nitro: '未报告 NITRO 能力时以当前值非空判断；已报告时沿用普通 Capability 分支。仍受原车型/控件与 busy 门禁约束。',
    Capability: '保留 supported 原分支顺序：demo 早退、modelAe7/modelJoystick、能力与值。无能力码可支持；有能力码但完全未报告是未知而非直接拒绝；匹配能力允许非明确拒绝项，并要求 noState 或非空值。supportParents 仅保留原元数据，不引入新权限。',
    Navigation: '附加导航的可打开性见附加入口规则；导航不代表写入权限，目标页负责自己的读取、连接和确认。',
  },
  options: {
    Declared: '候选值直接来自生产 spec.options 及资源；Slider 使用 spec.range/steps，Switch 使用既有开关状态；无候选列表的本机/试验/只读项由原页面与策略处理，不在此猜测当前值。',
    SpeedPresets: 'Resolver 从 CUSTOMIZE_MAX_SPEED.functionConfig 中按 driveMode 匹配 minSpeed/maxSpeed，交给 Policy.speedPresets；允许的自定义值仍由 Policy 校验。本索引不生成车型当前档位。',
    ChargePowers: 'Resolver 使用本车已读取 powers，空时调用现有 Policy.chargePowerOptions(emptyList())；名称按 Watts 口径，不复制另一份固定瓦数表。',
    CustomButtons: 'Resolver 读取 CUSTOM_BUTTON_LOW.customButtonCodeList：组合命令按 combination/single/longPress 原序合并，其它按 single/longPress；再由 validButtonCode 与 buttonActions 按代际过滤/补全。标签来源保留云端名称或原双语资源。',
  },
};

function inline(value) { return '`' + String(value).replaceAll('`', '\`') + '`'; }
function text(value) { return String(value).replaceAll('\\', '\\\\').replaceAll('[', '\\[').replaceAll(']', '\\]'); }
function cell(value) { return String(value).replaceAll('|', '\\|').replace(/\r?\n/g, '<br>'); }
function table(headers, rows) {
  return ['| ' + headers.join(' | ') + ' |', '| ' + headers.map(() => '---').join(' | ') + ' |',
    ...rows.map(row => '| ' + row.map(cell).join(' | ') + ' |')].join('\n');
}
function sourceLink(file, label = path.basename(file), line) {
  assert.ok(existsSync(file), 'Missing implementation link target: ' + file);
  const relative = path.relative(path.dirname(documentPath), file).split(path.sep).join('/');
  return '[' + text(label) + '](<' + relative + (line ? '#L' + line : '') + '>)';
}
function ruleLink(type, rule) {
  assert.ok(Object.hasOwn(legends[type], rule), 'Unknown production ' + type + ' rule: ' + rule);
  return '[' + inline(rule) + '](#' + type + '-' + rule.toLowerCase() + ')';
}

function decodeXml(value) {
  return value.replace(/&(#x[0-9a-fA-F]+|#\d+|amp|lt|gt|quot|apos);/g, (_, entity) => {
    const named = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };
    if (Object.hasOwn(named, entity)) return named[entity];
    const code = entity.startsWith('#x') ? Number.parseInt(entity.slice(2), 16) : Number.parseInt(entity.slice(1), 10);
    assert.ok(code >= 0 && code <= 0x10ffff && !(code >= 0xd800 && code <= 0xdfff), 'Invalid XML character entity: ' + entity);
    return String.fromCodePoint(code);
  });
}
function androidText(body) {
  const parts = [...body.matchAll(/<!\[CDATA\[([\s\S]*?)\]\]>|([^<]+)|<[^>]*>/g)];
  const decoded = parts.map(part => part[1] !== undefined ? part[1] : decodeXml(part[2] ?? '')).join('');
  const unquoted = decoded.startsWith('"') && decoded.endsWith('"') ? decoded.slice(1, -1) : decoded;
  return unquoted.replace(/\\u([0-9a-fA-F]{4})|\\([ntr"'@?\\])/g, (_, unicode, escape) => unicode
    ? String.fromCharCode(Number.parseInt(unicode, 16)) : ({ n: '\n', t: '\t', r: '\r' }[escape] ?? escape)).trim();
}
function readResources() {
  const qualifiers = new Map();
  const directories = readdirSync(resourceDir, { withFileTypes: true })
    .filter(entry => entry.isDirectory() && entry.name.startsWith('values')).map(entry => entry.name).sort();
  for (const qualifier of directories) {
    const strings = new Map();
    const directory = path.join(resourceDir, qualifier);
    for (const name of readdirSync(directory).filter(name => /^strings.*\.xml$/.test(name)).sort()) {
      const file = path.join(directory, name);
      const xml = readFileSync(file, 'utf8').replace(/<!--[\s\S]*?-->/g, comment => comment.replace(/[^\r\n]/g, ' '));
      for (const match of xml.matchAll(/<string\b([^>]*)>([\s\S]*?)<\/string\s*>/g)) {
        const attribute = /\bname\s*=\s*(?:"([^"]+)"|'([^']+)')/.exec(match[1]);
        assert.ok(attribute, 'String without name in ' + file);
        const key = decodeXml(attribute[1] ?? attribute[2]);
        assert.ok(!strings.has(key), 'Duplicate string ' + key + ' in ' + qualifier);
        strings.set(key, { value: androidText(match[2]), file, line: xml.slice(0, match.index).split('\n').length });
      }
    }
    qualifiers.set(qualifier, strings);
  }
  assert.ok(qualifiers.has('values') && qualifiers.has('values-en'), 'Missing Chinese/default or English string resources');
  return qualifiers;
}
function resource(resources, name, qualifier, seen = new Set()) {
  assert.ok(name, 'Missing production resource symbol');
  assert.ok(!seen.has(name), 'Cyclic string alias: ' + name);
  const entry = resources.get(qualifier)?.get(name);
  assert.ok(entry, 'Missing ' + qualifier + ' resource: ' + name);
  if (/^@string\//.test(entry.value)) return resource(resources, entry.value.slice(8), qualifier, new Set([...seen, name]));
  return entry;
}
function localized(resources, name, qualifier) {
  const entry = resource(resources, name, qualifier);
  return sourceLink(entry.file, entry.value, entry.line);
}

export function loadVehicleSettingCatalog(sourceDir = defaultSourceDir) {
  const compiled = compileVehicleSettingsContract({ sourceDir }); // One complete-domain compilation per invocation.
  try {
    const output = compiled.run(['--catalog-json']);
    const entries = output.trim().split(/\r?\n/).filter(Boolean).map((line, index) => {
      try { return JSON.parse(line); } catch (error) { throw Error('Invalid production catalog JSONL line ' + (index + 1), { cause: error }); }
    });
    assert.ok(entries.length, 'Production catalog export is empty');
    assert.equal(new Set(entries.map(entry => entry.id)).size, entries.length, 'Duplicate stable catalog IDs');
    for (const entry of entries) {
      assert.equal(entry.resourceIdScope, 'offline-symbols', 'Unexpected resource integer scope: ' + entry.id);
      for (const field of ['titleResource', 'visibilityRule', 'eligibilityRule', 'optionsRule', 'naming', 'actionRef'])
        assert.ok(entry[field], 'Missing production metadata ' + field + ': ' + entry.id);
      for (const [type, field] of [['visibility', 'visibilityRule'], ['eligibility', 'eligibilityRule'], ['options', 'optionsRule']])
        ruleLink(type, entry[field]);
      assert.equal(typeof entry.visibleInLayout, 'boolean', 'Missing production layout visibility: ' + entry.id);
      assert.ok(Object.hasOwn(entry, 'businessGroup'), 'Missing production business group: ' + entry.id);
      assert.equal(entry.businessGroup, entry.setting?.group ?? null, 'Business group must retain original setting group: ' + entry.id);
      if (entry.group) assert.ok(entry.groupTitleResource, 'Missing group title: ' + entry.id);
      if (entry.setting) assert.equal(entry.setting.rowKey, entry.id, 'Setting identity mismatch');
    }
    return entries;
  } finally { compiled.dispose(); }
}
export function summarizeCatalog(entries) {
  const visibleEntries = entries.filter(entry => entry.visibleInLayout);
  const groups = [...new Set(visibleEntries.map(entry => entry.group).filter(Boolean))];
  return {
    entries: entries.length,
    settings: entries.filter(entry => entry.setting !== null).length,
    visibleEntries: visibleEntries.length,
    visibleSettings: visibleEntries.filter(entry => entry.setting !== null).length,
    groupedEntries: visibleEntries.filter(entry => entry.group !== null).length,
    hiddenEntries: entries.length - visibleEntries.length,
    groups: groups.length,
    activeGroups: groups.length,
    additionalGrouped: visibleEntries.filter(entry => entry.setting === null && entry.group !== null).length,
    independent: visibleEntries.filter(entry => entry.slot === 'Independent').length,
    byGroup: groups.map(group => ({ group, entries: visibleEntries.filter(entry => entry.group === group).length,
      settings: visibleEntries.filter(entry => entry.group === group && entry.setting !== null).length })),
  };
}

function eligibility(entry) {
  const spec = entry.setting;
  const parts = [ruleLink('eligibility', entry.eligibilityRule)];
  if (!spec) return parts.concat('[附加入口门禁](#additional-entry-rules)').join('; ');
  parts.push('[控件门禁](#control-rules) ' + inline(spec.control));
  for (const flag of ['modelAe7', 'modelJoystick', 'noWrite', 'noState', 'fromBattery']) if (spec[flag]) parts.push(inline(flag));
  if (spec.capabilities.length) parts.push('能力 ' + spec.capabilities.map(inline).join(', '));
  if (spec.supportParents.length) parts.push('原元数据 supportParents=' + spec.supportParents.map(inline).join(', '));
  return parts.join('; ');
}
function optionDescription(entry, resources) {
  const spec = entry.setting;
  const parts = [ruleLink('options', entry.optionsRule), inline(entry.naming.value + '/' + entry.naming.options)];
  if (!spec) return parts.join('; ');
  if (entry.optionsRule === 'Declared' && spec.options.length) {
    parts.push(spec.options.map(option => inline(option.value) + (option.titleResource
      ? '=' + text(resource(resources, option.titleResource, 'values').value) + ' / ' + text(resource(resources, option.titleResource, 'values-en').value) : '')).join(', '));
  }
  if (spec.control === 'Slider') parts.push('range=' + inline(spec.range.start + '..' + spec.range.endInclusive) + '; steps=' + inline(spec.steps));
  return parts.join('; ');
}
function actionDescription(entry, sourceDir) {
  const action = entry.actionRef;
  const domain = name => path.join(sourceDir, name);
  const ui = path.join(sourceDir, 'ui/CouiVehicleSettingsPage.kt');
  const parts = [inline(action.kind)];
  if (action.kind === 'Navigation') {
    assert.ok(Object.hasOwn(navigationFiles, action.destination), 'Unmapped production navigation implementation: ' + action.destination);
    parts.push('→ ' + inline(action.destination));
    parts.push(...navigationFiles[action.destination].map(file => sourceLink(
      file.startsWith('shared:') ? path.join(sharedPackageDir, file.slice('shared:'.length))
        : file.startsWith('app-shell/') ? path.join(root, file) : path.join(packageDir, file))));
  } else if (entry.visibilityRule === 'MeterBattery') {
    parts.push(sourceLink(path.join(sourceDir, 'ui/CouiMeterBatteryEditor.kt'), '仪表参数编辑'),
      sourceLink(ui, '连接与写前回读'), sourceLink(path.join(packageDir, 'MeterDisplayWire.java'), '仪表协议'));
  } else if (action.kind === 'LocalSetting') {
    parts.push(inline(action.localKey), sourceLink(ui, '本机存储/编辑'), sourceLink(domain('CouiVehicleSettingPolicy.kt'), 'Policy'));
  } else if (action.kind === 'TirePressureWrite') {
    parts.push('settingKey=' + inline(action.settingKey), 'endpoint=' + inline(action.endpoint),
      sourceLink(domain('CouiTirePressurePolicy.kt'), '胎压 Policy'), sourceLink(domain('CouiTirePressureService.kt'), '逐轮读写/回读'));
  } else if (action.kind === 'ReadOnly') {
    parts.push(inline(action.settingKey), sourceLink(domain('CouiVehicleSettingResolver.kt'), 'Resolver'), sourceLink(ui, '只读展示'));
  } else {
    assert.ok(['SpeedWrite', 'SoundSizeWrite', 'PhoneReminderWrite', 'ChargePowerWrite', 'PropertyWrite'].includes(action.kind), 'Unknown production action kind: ' + action.kind);
    parts.push('settingKey=' + inline(action.settingKey), 'bodyKind=' + inline(action.bodyKind), 'endpoint=' + inline(action.endpoint));
    if (action.command) parts.push('command=' + inline(action.command));
    if (action.valueCommand) parts.push('valueCommand=' + inline(action.valueCommand));
    if (action.version !== null) parts.push('version=' + inline(JSON.stringify(action.version)));
    parts.push(sourceLink(domain('CouiVehicleSettingActions.kt'), 'Actions'), sourceLink(domain('CouiVehicleSettingPolicy.kt'), 'Policy'),
      sourceLink(domain('CouiVehicleSettingsService.kt'), 'Guard/Service'));
  }
  return parts.join('; ');
}

function layoutDescription(entry) {
  const parts = ['展示组 ' + inline(entry.group ?? 'Independent'), inline(entry.kind), inline(entry.slot) +
    (entry.afterId ? ' after ' + inline(entry.afterId) : ''), 'visibleInLayout=' + inline(entry.visibleInLayout)];
  if (entry.businessGroup !== null && (entry.businessGroup !== entry.group || !entry.visibleInLayout))
    parts.push('原业务组 businessGroup=' + inline(entry.businessGroup));
  return parts.join('; ');
}

export function renderIndex(entries, { sourceDir = defaultSourceDir, resources = readResources() } = {}) {
  const summary = summarizeCatalog(entries);
  const visibleEntries = entries.filter(entry => entry.visibleInLayout);
  const hiddenEntries = entries.filter(entry => !entry.visibleInLayout);
  const domain = name => path.join(sourceDir, name);
  const catalog = sourceLink(domain('CouiVehicleSettingCatalog.kt'), 'Catalog');
  const models = sourceLink(domain('CouiVehicleSettingModels.kt'), 'Models');
  const resolver = sourceLink(domain('CouiVehicleSettingResolver.kt'), 'Resolver');
  const policy = sourceLink(domain('CouiVehicleSettingPolicy.kt'), 'Policy');
  const actions = sourceLink(domain('CouiVehicleSettingActions.kt'), 'Actions');
  const service = sourceLink(domain('CouiVehicleSettingsService.kt'), 'Guard/Service');
  const page = sourceLink(path.join(sourceDir, 'ui/CouiVehicleSettingsPage.kt'), 'Page');
  const generator = sourceLink(path.join(root, 'tools/vehicle-settings-index.mjs'));
  const fixture = sourceLink(path.join(root, 'test/coui-vehicle-settings-access.mjs'), '离线完整生产类 fixture');
  const sections = [
    '# 车辆设置可再生索引',
    '> 此文件由 ' + generator + ' 生成，请勿手工维护逐项表。行目录来自离线编译后的生产 ' + catalog + '；名称来自真实中英资源。',
    '维护入口：' + sourceLink(path.join(root, 'docs/架构与维护/05-车辆设置.md'), '架构与扩展指南') + '，说明各层职责、写入约定和新增条目的回归流程；同一篇的「已确认无真实车辆的样例」一节说明离线样例与真实车辆的边界。',
    '## 再生成与输出契约',
    ['~~~bash', 'node tools/vehicle-settings-index.mjs', 'node tools/vehicle-settings-index.mjs --write',
      'node tools/vehicle-settings-index.mjs --check', 'node tools/vehicle-settings-index.mjs --json', '~~~'].join('\n'),
    '- 默认向 stdout 输出完整 Markdown；--write 更新本文件；--check 只读比较当前生成结果与本文件，缺失或不一致以非零状态退出。\n' +
      '- --json 输出一个 JSON 对象，含 schemaVersion、scope、summary、entries；entries 是生产 --catalog-json JSONL 逐行解析得到的完整对象，保持生产顺序和全部定义；当前无 visibleInLayout=false 的保留项；不把离线资源数字当 APK ID。\n' +
      '- group 是实际展示组，businessGroup 是原 setting.group（无 setting 时为 null），visibleInLayout 是布局资格布尔值。summary.entries/settings 为完整库存；visibleEntries/visibleSettings/groupedEntries/hiddenEntries 区分展示与保留项，当前 hiddenEntries=0；groups/activeGroups/byGroup 只统计活动展示组。schemaVersion 保持 1，以新增字段扩展。\n' +
      '- 可用 --source-dir <生产 domain 目录> 指定完整源目录。每次调用复用 ' + fixture + ' 的 compileVehicleSettingsContract({sourceDir})，仅编译一次，并 run([\'--catalog-json\']) 一次，finally 清理临时类。\n' +
      '- 不通过正则抽取 Compose 目录、不维护另一份逐行指令表、不运行 Gradle、不访问账号/真实车辆/网络；依赖既有本机 JDK 与缓存 Kotlin 编译器。资源读取覆盖 res/values*/strings*.xml，当前中文使用 values、英文使用 values-en，缺少被引用资源立即失败。',
    '## 静态全量与实际页面计数',
    '完整静态目录保留 **' + summary.entries + ' 项定义 / ' + summary.settings + ' 个协议构造**；其中 **' + summary.visibleEntries + ' 个展示项（' +
      summary.groupedEntries + ' 个分组行 + ' + summary.independent + ' 个独立入口 / ' + summary.activeGroups +
      ' 个活动展示分组**。展示项中有 ' + summary.visibleSettings + ' 个协议构造和 ' + summary.additionalGrouped + ' 个附加分组行。上述数字及以下分组数全部从本次生产 JSON 导出计算，不是生成器常量。',
    '当前所有目录条目均进入展示布局，visibleInLayout 全为 true；展示组调整不改变车型、能力、权限、确认、身份校验、请求字段/类型/顺序或回读语义。businessGroup 不同于 group 时逐项标出；原业务组枚举不计作活动展示组。',
    '这不是某辆车当前可用数量：真实车辆由 ' + resolver + ' 基于同一次 context/snapshot 解析 PageModel.visibleCount、openableCount、editableCount；分组徽标使用已解析分组列表大小，而不是可编辑数，loading 或 values 缺失时暂不显示计数。仅账号加载完成且已确认 FirstRun（无账号）、OfficialVehicle（既有指定官方模拟 VIN）或当前全部普通账号成功返回原始空 JSONArray 且当前无车时，由 ' + page +
      ' 提前进入 CouiReadOnlyVehicleSettings，消费纯 CouiVehicleSettingPreview 模型：共 ' + visibleEntries.filter(entry => !['MeterBattery', 'WsFirmware'].includes(entry.visibilityRule)).length + ' 个布局行（含独立小组件）/' + summary.activeGroups + ' 组，全部禁用、不可打开、不可编辑，不受眼睛影响。样例数量由目录计算，合成值不表示真实车辆读数，不写入 state.responses，不伪造账号/VIN。Repository 仅增加成功空车辆列表的非持久化 noVehicleConfirmed 证据，不改变真实车辆门禁；缓存空列表、账号未加载、车辆列表查询未完成或失败不能作为该证据；新车辆列表查询撤销旧确认，普通资料/积分补全的 busy 保留添加账号验证已取得的证据，凭据失效或身份切换仍撤销确认。仅保留既有 FirstRun/OfficialVehicle 提示，普通账号空列表不新增横幅，Home 行为不变。required(preview, accountsLoaded, noVehicleConfirmed) 为 accountsLoaded && (preview || noVehicleConfirmed)；None 且未确认空列表时即使没有匹配车辆也保留原加载、无车或错误处理。账号尚未加载完成（含私有存储读取失败）、账号恢复尚无车辆列表证据、车辆列表查询未完成或失败时，均不能仅因车辆为空而使用样例。',
    table(['活动展示组', '中文 / English', '展示行（静态）', '其中协议构造', '附加行'], summary.byGroup.map(group => {
      const entry = visibleEntries.find(entry => entry.group === group.group);
      return [inline(group.group), localized(resources, entry.groupTitleResource, 'values') + ' / ' + localized(resources, entry.groupTitleResource, 'values-en'),
        group.entries, group.settings, group.entries - group.settings];
    }).concat([[ '独立入口', '不计入活动分组数', summary.independent,
      visibleEntries.filter(entry => entry.slot === 'Independent' && entry.setting !== null).length,
      visibleEntries.filter(entry => entry.slot === 'Independent' && entry.setting === null).length ]])),
    '### Key 徽标漏计修复',
    '旧页面 Key 的手写 extraEntries 仅补座桶行，漏算实际已渲染的感应解锁入口。现在从同一生产分组列表计数：Key 静态共 ' +
      visibleEntries.filter(entry => entry.group === 'Key').length + ' 个展示行，包含其附加入口；徽标与页面共用解析后的行列表，布局调整后的数量仍由目录计算，不修改可用性。',
    '## 规则图例（说明，不是第二套权限实现）',
    '以下图例说明真实车辆的当前实现；仅上述已确认且账号加载完成的 FirstRun/OfficialVehicle 或成功空车辆列表采用全禁用样例，不套用这些可用性筛选。元数据枚举来自 ' + models + '，执行判断以 ' + resolver + '、' + policy + '、' + service + ' 为准。先检查 visibleInLayout，再应用现有 visibilityRule 与运行时显隐；保留项列出的原规则不会使其重新出现。表中 modelAe7/modelJoystick/noWrite/noState 等标志仅投影原 spec。不可用灰显行默认隐藏，眼睛按钮只恢复通过布局/车型规则的不可用行；临时 busy 不改变筛选结果，自定义按键显隐仍沿用既有规则。supported/控件可打开/可编辑/实际允许发送不是同一概念。',
    '### control-rules',
    '通用 available 为 supported 且非 loading/非 writing。Switch 还要求回读为 0/1；Choice/Palette 沿用 canEditValue；Slider 要求当前值可解析且在 spec.range 内。noState、button_test、speed 走原专用可编辑判断；noWrite 始终不编辑；管理入口 canEdit=false、canOpen=available。tire_band 见 TirePressure 图例，ck_mode 见 Local 图例。未知值不会补成零或成功。具体分支及 issue/explanation 见 ' + resolver + '，真实控件消费与本机保存见 ' + page + '。',
    '### additional-entry-rules',
    '自定义电池续航使用仪表近场连接，用户选择 48/60/72 V 和 1–999 Ah。保存前复核会话并回读当前配置，成功回执必须匹配写入值。',
    '真实车辆附加入口先按既有显隐与眼睛按钮筛选，不套用云端控件 busy 门禁：inductive-unlock 仅非 demo 可打开；local-seat-visibility 要求 seatLoaded && seatEditable && !seatSaving（seatEditable 取本机显示偏好谓词，共享车辆同样可改），并在点击/保存时继续核对本机身份与回执；local-controller 的 enabled 使用 controllerSupported，但仍可打开说明页。其它附加导航默认可打开，目标页自行检查权限/连接。细节见 ' + resolver + ' 的 resolvePage 与 ' + page + ' 的附加入口渲染；这些条件不授予目标页写入权限。上述已确认无真实车辆只读样例中的全部附加入口均禁用且没有导航/保存回调。',
    '### action-rules',
    'actionRef 仅引用操作，不执行网络。云端请求由 ' + actions + ' 复用 ' + policy + ' 逐步计划，再由 ' + service +
      ' 确认、身份校验及回读；胎压由独立 CouiTirePressureService 逐轮 GET/POST 并回读，noWrite、本机项和管理导航不生成设置行云端请求。电话提醒使用执行前 withdrawalStartTime/withdrawalEndTime，且不能从时段推断开关状态；无可靠状态时不冒称已回读验证。观察副作用字段不替代必须命中的核对目标。表中的 endpoint/command/version 是生产元数据引用，具体请求字段、类型、顺序与 commond 拼写以 Actions/Policy 为准。',
  ];
  for (const [type, field] of [['visibility', 'visibilityRule'], ['eligibility', 'eligibilityRule'], ['options', 'optionsRule']]) {
    for (const rule of [...new Set(entries.map(entry => entry[field]))]) {
      sections.push('### ' + type + '-' + rule.toLowerCase(), inline(rule) + ' — ' + legends[type][rule] + ' 来源：' +
        (type === 'visibility' ? catalog + '、' + policy + '、' + resolver : resolver + '、' + policy) + '。');
    }
  }
  sections.push('## 完整条目（生产顺序）', '完整库存共 ' + summary.entries + ' 行：先按活动展示组列出 ' + summary.groupedEntries +
    ' 行，再列 ' + summary.independent + ' 个独立入口。每项稳定 ID、名称、展示组/原业务组、布局资格、规则、选项和 action 均由生产导出投影。规则链接指向上方图例；中文/英文链接定位真实资源；action 链接定位实际实现，不代表已经实车验证。');
  const entryTable = rows => table(['稳定 ID', '中文', 'English', '展示组 / 原业务组 / 类型 / 位置', '原可见规则', '可用 / 禁用条件', '选项来源 / 命名', 'action / 实现'], rows.map(entry => [
    inline(entry.id), localized(resources, entry.titleResource, 'values'), localized(resources, entry.titleResource, 'values-en'),
    layoutDescription(entry), ruleLink('visibility', entry.visibilityRule), eligibility(entry), optionDescription(entry, resources), actionDescription(entry, sourceDir),
  ]));
  const groups = [...summary.byGroup.map(group => group.group), null];
  for (const group of groups) {
    const rows = visibleEntries.filter(entry => entry.group === group);
    if (!rows.length) continue;
    const title = group ? inline(group) + ' — ' + text(resource(resources, rows[0].groupTitleResource, 'values').value) + ' / ' +
      text(resource(resources, rows[0].groupTitleResource, 'values-en').value) : '独立入口';
    sections.push('### ' + title, entryTable(rows));
  }
  return sections.join('\n\n') + '\n';
}

function coverageDescription(summary) {
  return summary.entries + ' full entries / ' + summary.settings + ' settings / ' + summary.visibleEntries +
    ' visible entries / ' + summary.groupedEntries + ' grouped rows / ' + summary.independent + ' independent / ' +
    summary.hiddenEntries + ' hidden / ' + summary.activeGroups + ' active groups';
}

function parseArguments(args) {
  let mode = 'markdown'; let sourceDir = defaultSourceDir; let help = false;
  for (let index = 0; index < args.length; index++) {
    const arg = args[index];
    if (['--write', '--check', '--json'].includes(arg)) {
      assert.equal(mode, 'markdown', 'Choose only one output mode: --write, --check or --json'); mode = arg.slice(2);
    } else if (arg === '--source-dir') {
      assert.ok(args[index + 1] && !args[index + 1].startsWith('--'), 'Missing --source-dir value'); sourceDir = path.resolve(args[++index]);
    } else if (arg === '--help' || arg === '-h') help = true;
    else throw Error('Unknown argument: ' + arg);
  }
  return { mode, sourceDir, help };
}
function main(args) {
  const { mode, sourceDir, help } = parseArguments(args);
  if (help) { process.stdout.write('Usage: node tools/vehicle-settings-index.mjs [--write | --check | --json] [--source-dir DIRECTORY]\nDefault: Markdown on stdout. --json: JSON object with summary and complete production entries.\n'); return; }
  const entries = loadVehicleSettingCatalog(sourceDir);
  const summary = summarizeCatalog(entries);
  if (mode === 'json') {
    process.stdout.write(JSON.stringify({ schemaVersion: 1, scope: 'static-full-production-catalog', summary, entries }, null, 2) + '\n'); return;
  }
  const markdown = renderIndex(entries, { sourceDir });
  if (mode === 'write') {
    writeFileSync(documentPath, markdown, 'utf8');
    process.stdout.write('WROTE docs/架构与维护/A-车辆设置条目索引.md: ' + coverageDescription(summary) + '\n');
  } else if (mode === 'check') {
    assert.ok(existsSync(documentPath), 'Missing generated index; run node tools/vehicle-settings-index.mjs --write');
    assert.equal(readFileSync(documentPath, 'utf8').replace(/\r\n/g, '\n'), markdown,
      'Generated index is stale; run node tools/vehicle-settings-index.mjs --write');
    process.stdout.write('PASS vehicle settings index --check: ' + coverageDescription(summary) + '\n');
  } else process.stdout.write(markdown);
}
if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try { main(process.argv.slice(2)); } catch (error) { process.stderr.write('vehicle-settings-index: ' + error.message + '\n'); process.exitCode = 1; }
}
