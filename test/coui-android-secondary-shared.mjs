import assert from "node:assert/strict";
import { readFile, readdir } from "node:fs/promises";
import { test } from "node:test";

const shared = new URL("../app-shell/composeApp/src/commonMain/", import.meta.url);
const ui = new URL("kotlin/io/github/lswlc33/zeehocoui/ui/", shared);
const navigation = new URL("kotlin/io/github/lswlc33/zeehocoui/navigation/CouiRouteMetadata.kt", shared);
const pages = Object.fromEntries(await Promise.all(["AndroidSecondaryAccountPage.kt", "AndroidSecondaryAppSettingsPage.kt", "AndroidSecondaryCatalogPage.kt", "AppearancePage.kt", "SharedCommonTopBar.kt", "PhoneLoginForm.kt", "PhoneLoginSession.kt", "DashboardPages.kt", "SharedNativeSettingsEntries.kt"].map(async name => [name, await readFile(new URL(name, ui), "utf8")])));
const strings = xml => new Map([...xml.matchAll(/<string\s+name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)].map(([, key, value]) => [key, value]));
const [en, zh] = await Promise.all(["values", "values-zh"].map(async folder => strings(await readFile(new URL("composeResources/" + folder + "/strings_secondary_shared.xml", shared), "utf8"))));
const routeMetadata = await readFile(navigation, "utf8");

test("shared secondary controls keep equal bilingual resources and real text", () => {
  assert.deepEqual([...en.keys()].sort(), [...zh.keys()].sort());
  const refs = new Set(Object.values(pages).flatMap(source => [...source.matchAll(/Res\.string\.(secondary_\w+)/g)].map(([, key]) => key)));
  assert.ok(refs.size >= 100, "Secondary pages retain their actual control text");
  for (const key of refs) { assert.ok(en.has(key), "Missing English resource " + key); assert.ok(zh.has(key), "Missing Chinese resource " + key); assert.ok(en.get(key)); assert.ok(zh.get(key)); }
});

test("feature catalogue retains groups, order, capability gates and summaries", () => {
  const source = pages["AndroidSecondaryCatalogPage.kt"];
  const entries = [...source.matchAll(/AndroidSecondaryFeatureEntry\("([^"]+)", Res\.string\.(\w+), Res\.string\.(\w+), Res\.string\.(\w+)\)/g)];
  assert.equal(entries.length, 24);
  assert.equal(new Set(entries.map(([, id]) => id)).size, entries.length);
  assert.match(source, /!couiRouteMetadata\(it.id\).isLegacyAlias && LocalAppHostCapabilities.current.allowsRoute\(it.id\)/);
  assert.match(source, /summary = androidSecondaryFeatureSummary\(feature\)/);
  assert.match(source, /takeUnless \{ it.trim\(\) == title.trim\(\) \}/);
  assert.match(routeMetadata, /CouiRouteMetadata\("carlife", isAndroidOnly = true, isLegacyAlias = true\)/);
  assert.match(routeMetadata, /CouiRouteMetadata\("carplay", isIosOnly = true, isLegacyAlias = true\)/);
  assert.match(routeMetadata, /CouiRouteMetadata\("vehicle_link"\)/);
});

test("login and account actions retain cancellable real mutations", () => {
  const login = pages["AndroidSecondaryAccountPage.kt"]; const form = pages["PhoneLoginForm.kt"]; const session = pages["PhoneLoginSession.kt"]; const settings = pages["SharedCommonTopBar.kt"];
  assert.match(login, /SegmentButton\(/); assert.match(login, /rememberPhoneLoginSession\(repository\)/); assert.match(login, /PhoneLoginForm\(phoneLogin\)/);
  assert.match(login, /task.cancel\(\); phoneLogin.setActive\(it == 1\); tab = it/); assert.match(login, /withTimeout\(20_000\)/);
  assert.match(form, /KeyboardType.Phone/); assert.match(form, /onClick = session::fetchCaptcha/); assert.match(form, /PhoneLoginCaptchaWidget\(picture, session.port, !session.busy, session::sendSms\)/); assert.match(form, /onClick = session::login/);
  assert.match(session, /pageActive && !disposed && run == generation && phone == capturedPhone/); assert.match(session, /localCurrent\(\) && identityCurrent\(identity\)/); assert.match(session, /request\?.cancel\(\)/);
  assert.match(settings, /state.accounts.isEmpty\(\)/); assert.match(settings, /MarkWithDividerPreference\(/); assert.match(settings, /state\.accounts.forEach \{ account ->/);
  assert.match(settings, /pendingRoute = "accounts"; onDismiss\(\)/); assert.match(settings, /show = pendingDelete != null/); assert.match(settings, /onCopyToken\(shown.token\)/); assert.doesNotMatch(settings, /summary\s*=\s*shown.token/);
});

test("appearance and toolbar preserve Android action behavior", () => {
  const appearance = pages["AppearancePage.kt"]; const toolbar = pages["SharedCommonTopBar.kt"];
  for (const component of ["SegmentButton", "SwitchPreference", "WindowDropdownPreference", "DropdownEntry"]) assert.match(appearance, new RegExp(component + "\\("));
  assert.match(appearance, /preferences.copy\(mode = it\)/); assert.match(appearance, /preferences.copy\(monetEnabled = it\)/); assert.match(appearance, /preferences.copy\(accent = it\)/);
  assert.match(toolbar, /Icon\(COUIIcons.Email/); assert.match(toolbar, /Icon\(COUIIcons.Theme/); assert.match(toolbar, /Icon\(COUIIcons.Settings/);
  for (const route of ["messages", "appearance", "app_settings"]) assert.ok(toolbar.includes("onOpen(\"" + route + "\")"));
  assert.match(toolbar, /if \(unread != null && unread > 0\)/); assert.match(toolbar, /if \(unread > 99\) "99\+"/);
  assert.match(toolbar, /defaultMinSize\(minWidth = 15.dp, minHeight = 15.dp\)/); assert.match(toolbar, /pendingThemeRoute = "vehicle_model"; bar.theme = false/);
});

test("settings sheets dismiss before native route navigation", () => {
  const toolbar = pages["SharedCommonTopBar.kt"]; const dashboard = pages["DashboardPages.kt"]; const entries = pages["SharedNativeSettingsEntries.kt"];
  assert.match(toolbar, /nativeEntries \{ route -> pendingRoute = route; onDismiss\(\) \}/);
  assert.match(toolbar, /val route = pendingRoute[\s\S]*?if \(route != null\) onOpen\(route\)/);
  assert.match(dashboard, /nativeEntries = \{ openAfterDismiss -> SharedNativeSettingsEntries\(widgetsAvailable, openAfterDismiss\) \}/);
  assert.match(dashboard, /onAppSettings = \{ bar.settings = true \}/);
  assert.match(entries, /ArrowPreference\(title = stringResource\(Res.string.widget_title\)/);
});

test("catalogue search keeps capsule transitions, independent scroll and displayed-text filtering", () => {
  const source = pages["AndroidSecondaryCatalogPage.kt"];
  for (const expression of ["rememberTopAppBarSearchState(active = searching)", "topBarSearchState = searchState", "TopAppBarSearchBar(", "onExpandedChange = { searching = it; if (!it) query = \"\" }", "searchState.isContentVisible", "searchState.isResultsVisible", "topAppBarSearchContent(searchState)", "topAppBarSearchResults(searchState)"]) assert.ok(source.includes(expression), expression);
  for (const expression of ["val keyword = query.trim()", "keyword.isEmpty()", "stringResource(feature.title).contains(keyword, ignoreCase = true)", ".orEmpty().contains(keyword, ignoreCase = true)", "if (hits.isEmpty())"]) assert.ok(source.includes(expression), expression);
  assert.match(source, /scrollState = catalogScrollState/); assert.match(source, /verticalScroll\(scrollState\)/); assert.match(source, /verticalScroll\(rememberScrollState\(\)\)/); assert.match(source, /secondary_cf_search_hint/); assert.match(source, /secondary_coui_search_empty/);
});
