import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = new URL('../', import.meta.url);
const shared = new URL('app-shell/composeApp/src/commonMain/', root);
const read = path => readFileSync(new URL(path, shared), 'utf8');
const src = path => read('kotlin/io/github/lswlc33/zeehocoui/' + path);
const endpoints = src('data/AppFeatureEndpoints.kt');
const requests = src('data/AppFeatureRequests.kt');
const model = src('ui/ThemeShopModel.kt');
const page = src('ui/AndroidMediaThemeShop.kt');
const mediaPages = src('ui/AndroidMediaPages.kt');
const routes = src('navigation/CouiRoute.kt');
const sharedRoutes = src('ui/SharedAndroidRoutes.kt');
const catalog = src('ui/AndroidSecondaryCatalogPage.kt');
const log = readFileSync(new URL('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AppLog.java', root), 'utf8');
const strings = xml => new Map([...xml.matchAll(/<string\s+name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)].map(([, key, value]) => [key, value]));
const en = strings(read('composeResources/values/strings_theme_shop.xml'));
const zh = strings(read('composeResources/values-zh/strings_theme_shop.xml'));
let checks = 0;
const verify = (haystack, pattern, message) => { assert.match(haystack, pattern, message); checks++; };
const themeFiles = model + page;

test('主题商城接口按官方 ThemeShopService 注册，并绑定账号/车辆', () => {
  verify(endpoints, /e\("theme_shop_page", "\/v1\.0\/app\/cfmotoserverapp\/app\/theme\/product\/page",[\s\S]*?"vinNo" to "\{vin\}", "sortType" to "0", "purchaseFlag" to "", "pageNum" to "\{pageNum\}", "pageSize" to "\{pageSize\}"/, '列表：vinNo/sortType/purchaseFlag/pageNum/pageSize');
  verify(endpoints, /e\("theme_shop_banners", "\/v1\.0\/app\/cfmotoserverapp\/app\/theme\/product\/banners"\)/, 'Banner 路径');
  verify(endpoints, /e\("theme_shop_detail", "\/v1\.0\/app\/cfmotoserverapp\/app\/theme\/product\/detail\/\{themeId\}",[\s\S]*?"source" to "\{source\}"/, '详情：themeId + vinNo/source');
  verify(endpoints, /e\("theme_use", "\/v1\.0\/app\/cfmotoserverapp\/app\/theme\/product\/useTheme", "POST"\)/, 'useTheme 是 POST 写请求');
  verify(endpoints, /e\("theme_use_progress", "\/v1\.0\/app\/cfmotoserverapp\/app\/theme\/product\/useThemeProgress\/\{id\}"\)/, '进度轮询路径');
  for (const id of ['theme_shop_page', 'theme_shop_banners', 'theme_shop_detail', 'theme_use', 'theme_use_progress']) {
    assert.ok(endpoints.includes('"' + id + '"'), '端点缺失：' + id);
    const bound = endpoints.slice(endpoints.indexOf('private val vehicleIds'), endpoints.indexOf('private val getWrites'));
    assert.ok(bound.includes('"' + id + '"'), '车辆绑定集合必须登记 ' + id);
    checks += 2;
  }
  assert.ok(!endpoints.includes('"theme/one"') && !endpoints.includes('"vehicleTheme/one"'), '不使用旧 theme/one 接口'); checks++;
});

test('useTheme 请求体只允许 themeId/useScope=1/vinNo', () => {
  verify(requests, /"theme_use" -> \{[\s\S]*?row\.keys != setOf\("themeId", "useScope", "vinNo"\)[\s\S]*?string\(row, "vinNo"\) != vin[\s\S]*?scope != 1/, '写校验锁定三字段、VIN 与 useScope=1');
  verify(model, /THEME_USE_SCOPE_DASH = 1/, '仪表作用域常量为 1');
  verify(page, /ticket\("theme_use", body = mediaJson\([\s\S]*?"themeId" to themeId,[\s\S]*?"useScope" to THEME_USE_SCOPE_DASH,[\s\S]*?"vinNo" to captured\.vin,/, '请求体按 {themeId, useScope=1, vinNo} 构造');
  assert.equal((page.match(/ticket\("theme_use"/g) ?? []).length, 1, '只允许一处构造 useTheme 票据'); checks++;
  assert.doesNotMatch(page, /"useScope" to 3|useScope = 3/, '双主题不允许改用 useScope=3 重试'); checks++;
  verify(page, /internal suspend fun AndroidMediaSession\.applyDashboardTheme\(/, '应用流程只有单一入口');
});

test('进度轮询：1.5s 节拍、有上限、可取消、未知不算完成', () => {
  verify(model, /THEME_APPLY_TICK_MS = 1_500L/, '官方 APPLY_THEME_DURATION_UNIT=1500 作节拍');
  verify(model, /THEME_APPLY_MAX_TICKS = 60/, '轮询上限 90s');
  verify(page, /for \(attempt in 0 until THEME_APPLY_MAX_TICKS\)[\s\S]*?read\("theme_use_progress", mapOf\("id" to record\)\)[\s\S]*?delay\(THEME_APPLY_TICK_MS\)/, '按节拍轮询 useThemeProgress');
  verify(page, /requireCurrent\(\)\s*\n\s*val reply = read\("theme_use_progress"/, '每轮都校验身份/车辆未切换');
  verify(page, /androidThemeProgress\(reply\.data\)/, '进度从 {message, progress} 解析');
  verify(model, /val progress = androidThemeInt\(root\["progress"\]\) \?: return null/, 'progress 缺失返回 null');
  verify(page, /if \(progress\.first >= 100\) \{ completed = true; break \}/, '只有 progress>=100 才算完成');
});

test('只显示仪表主题：scope=2 过滤、scope=3 只取仪表侧', () => {
  verify(model, /THEME_SCOPE_APP = 2/, '纯 App 主题作用域常量');
  verify(model, /internal fun androidThemeDashboardVisible\(row: JsonObject\): Boolean =\s*androidThemeScope\(row\) in setOf\(THEME_SCOPE_DASH, THEME_SCOPE_DUAL\)/, '只接受明确的仪表或双主题作用域');
  verify(model, /internal fun androidThemeRows[\s\S]*?filter \{ androidThemeId\(it\) != null && androidThemeDashboardVisible\(it\) \}/, '列表行必须过仪表侧过滤');
  verify(model, /internal fun androidThemeImages[\s\S]*?modelText\("listImageUrl"\)[\s\S]*?androidThemeStringList\(deepField\(detail, "detailImages"\)\)/, '素材只取 listImageUrl + detailImages');
  // 注释里会提到这些字段名（说明“不渲染”），所以只检查去掉注释后的真实代码。
  const codeOnly = themeFiles.replace(/\/\*[\s\S]*?\*\//g, '').split('\n')
    .filter(line => !line.trimStart().startsWith('//')).join('\n');
  for (const field of ['appThemeImage', 'appChargeImage', 'appThemeResource', 'appDetailImages']) {
    assert.ok(!codeOnly.includes(field), 'App 侧字段不得参与渲染：' + field); checks++;
  }
  verify(routes, /"theme_detail\/" \+ themeId \+ "\/" \+ source/, '详情路由携带 source(1 商城/2 我的)');
});

test('未购买且价格>0 只能预览；不做订单/支付', () => {
  verify(model, /internal fun androidThemeApplicable\(row: JsonObject\): Boolean =\s*androidThemePurchased\(row\) \|\| androidThemeFree\(row\)/, '可应用 = 已购 或 免费');
  verify(page, /enabled = !session\.busy && applicable/, '应用按钮受 applicable 约束');
  verify(page, /if \(!applicable\) AndroidMediaNote\(stringResource\(Res\.string\.tshop_unpurchased\)\)/, '未购主题给出官方 App 购买提示');
  for (const key of ['tshop_unpurchased', 'tshop_price', 'tshop_original_price', 'tshop_activity_price', 'tshop_discount', 'tshop_activity_name']) {
    assert.ok(en.has(key) && zh.has(key), '价格/未购文案双语齐备：' + key); checks++;
  }
  assert.doesNotMatch(themeFiles, /theme\/order|order\/create|order\/pay|order\/refund|below-limit-pay/, '不实现订单/支付/退款链路'); checks++;
});

test('新仪表(gen3)才显示，旧仪表隐藏入口且不发请求', () => {
  verify(model, /internal fun androidThemeShopGate\(generation: Int, shopFlag: String, hasVehicle: Boolean\): Boolean \{[\s\S]*?if \(generation != 3\) return false[\s\S]*?shopFlag\.trim\(\) != "0"/, '主判据 gen3，themeShopFlag 只作辅助');
  verify(page, /androidThemeShopGate\(meterInductiveGeneration\(home, state\.vehicle\?\.raw\), home\.text\("themeShopFlag"\), state\.vehicle != null\)/, '门控复用 meterInductiveGeneration');
  verify(catalog, /androidSecondaryFeatureEntries\.filter \{[\s\S]*?androidThemeCatalogEntryVisible\(it\.id, state\)/, '功能目录按 gen3 过滤入口');
  verify(page, /if \(id == "themes"\) androidThemeEntryVisible\(state\) else true/, '只有主题入口受门控');
  verify(page, /if \(!enabled\) \{[\s\S]*?tshop_unsupported_title/, '非 gen3 页面给出说明');
  verify(page, /if \(!androidThemeShopEnabled\(state, session\.obj\("vehicle_home"\)\.ifEmpty \{ home \}\)\) return@launch/, '门控不通过时不发主题请求');
});

test('应用后回读 vehicle_home 与我的主题列表，未确认不算成功', () => {
  verify(page, /val home = read\("vehicle_home"\)\.obj\(\)[\s\S]*?val mine = read\("theme_shop_page", mapOf\("pageNum" to "1", "pageSize" to "50", "purchaseFlag" to "1"\)\)/, '回读当前车辆与我的主题');
  verify(page, /val verified = completed && androidThemeApplied\(home, androidThemeRows\(mine\.data\), themeId\)/, '回读结论决定成功与否');
  verify(model, /internal fun androidThemeApplied\(home: JsonObject, rows: List<JsonObject>, themeId: Long\): Boolean \{[\s\S]*?if \(themeId == THEME_DEFAULT_ID\) flag == 0 && used\.isEmpty\(\)[\s\S]*?else themeId in used/, '恢复默认要 flag=0；应用必须匹配目标主题 ID');
  verify(page, /when \{\s*verified -> ThemeApplyStage\.Done\s*completed -> ThemeApplyStage\.Unconfirmed\s*else -> ThemeApplyStage\.Failed/, '未确认不显示为成功');
  verify(page, /refresh = \{ loadMine\(\) \}/, '应用后刷新我的主题列表');
  verify(page, /refresh = \{[\s\S]*?theme_shop_detail[\s\S]*?theme_shop_page/, '详情页应用后刷新详情与列表');
  verify(page, /if \(!mediaMutationAccepted\(sent\) \|\| !record\.matches\(Regex\("\[A-Za-z0-9_-\]\{1,128\}"\)\)\) \{/, '受理判定失败即返回 false，不当作成功');
});

test('路由、入口与日志别名注册', () => {
  verify(routes, /public data object Themes : CouiRoute \{ override val path: String = "themes" \}/, '主题路由');
  verify(routes, /public data class ThemeDetail\(public val themeId: String, public val source: Int = 1\)/, '详情路由类型');
  verify(mediaPages, /"themes" -> AndroidMediaThemePage\(state, onBack, onOpen, modifier\)/, '页面分发');
  verify(mediaPages, /"theme_detail" -> AndroidMediaThemeDetailPage\(/, '详情分发');
  verify(sharedRoutes, /AppRoute\.Themes,/, '共享路由表登记主题页');
  verify(catalog, /AndroidSecondaryFeatureEntry\("themes", Res\.string\.tshop_title, Res\.string\.tshop_entry_summary/, '功能目录登记主题入口');
  verify(log, /"theme_shop_page", "theme_shop_banners", "theme_shop_detail", "theme_use", "theme_use_progress"/, '网络日志别名登记');
});

test('中英文资源键一一对应且全部被引用', () => {
  assert.deepEqual([...en.keys()].sort(), [...zh.keys()].sort(), '主题商城双语键必须一致'); checks++;
  const refs = new Set([...page.matchAll(/Res\.string\.(tshop_\w+)/g)].map(([, key]) => key));
  assert.ok(refs.size >= 25, '实际使用的主题文案数量');
  for (const key of refs) for (const locale of [en, zh]) assert.ok(locale.has(key), '缺少资源 ' + key);
  checks++;
  assert.doesNotMatch([...en.values()].join('\n'), /&(?!amp;|lt;|gt;|quot;|apos;|#\d+;)/, '英文资源实体转义'); checks++;
});

test('纯策略层真值表（离线编译生产模型 ThemeShopModel.kt）', () => {
  const json = cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm');
  const core = cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm');
  const truth = readFileSync(fileURLToPath(new URL('ThemeShopTruthTable.kt', import.meta.url)), 'utf8');
  const compiled = compileKotlinOffline({
    sources: [fileURLToPath(new URL('kotlin/io/github/lswlc33/zeehocoui/ui/ThemeShopModel.kt', shared))],
    generated: { 'ThemeShopTruthTable.kt': truth },
    extraClasspath: [json, core],
    mainClass: 'io.github.lswlc33.zeehocoui.ui.ThemeShopTruthTableKt',
    prefix: 'coui-theme-shop-',
  });
  try {
    assert.match(compiled.run(), /theme-shop truth table: OK/, '真值表必须全部通过');
  } finally { compiled.dispose(); }
  checks++;
});
