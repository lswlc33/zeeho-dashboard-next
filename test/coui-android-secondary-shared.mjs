import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { test } from 'node:test';

const shared = new URL('../app-shell/composeApp/src/commonMain/', import.meta.url);
const android = new URL('../app-shell/webnext/src/main/', import.meta.url);
const ui = new URL('kotlin/io/github/lswlc33/zeehocoui/ui/', shared);
const names = ['AndroidSecondaryAccountPage.kt', 'AndroidSecondaryAppSettingsPage.kt', 'AndroidSecondaryCatalogPage.kt', 'AppearancePage.kt', 'SharedCommonTopBar.kt'];
const pages = Object.fromEntries(await Promise.all(names.map(async name => [name, await readFile(new URL(name, ui), 'utf8')])));
const strings = xml => new Map([...xml.matchAll(/<string\s+name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)].map(([, key, value]) => [key, value]));
const resource = async folder => {
  const xml = await readFile(new URL('composeResources/' + folder + '/strings_secondary_shared.xml', shared), 'utf8');
  const entries = [...xml.matchAll(/<string\s+name="([^"]+)"/g)].map(([, key]) => key);
  assert.equal(new Set(entries).size, entries.length, 'Duplicate secondary resource');
  return strings(xml);
};
const [en, zh] = await Promise.all(['values', 'values-zh'].map(resource));

test('all transplanted controls resolve through equal bilingual key sets', () => {
  assert.deepEqual([...en.keys()].sort(), [...zh.keys()].sort());
  const refs = new Set(Object.values(pages).flatMap(source => [...source.matchAll(/Res\.string\.(secondary_\w+)/g)].map(([, key]) => key)));
  for (const key of refs) for (const locale of [en, zh]) assert.ok(locale.has(key), 'Missing resource ' + key);
  assert.ok(refs.size >= 100, 'Secondary pages must keep their actual control text');
});

test('Android texts are copied verbatim rather than replaced by generic capability language', async () => {
  for (const [folder, transplanted] of [['values', zh], ['values-en', en]]) {
    const directory = new URL('res/' + folder + '/', android);
    const originals = new Map((await Promise.all((await readdir(directory)).filter(name => name.endsWith('.xml')).map(async name =>
      [...strings(await readFile(new URL(name, directory), 'utf8'))]))).flat());
    for (const [key, text] of transplanted) {
      if (['secondary_unavailable', 'secondary_token_masked'].includes(key)) continue;
      assert.equal(text, originals.get(key.slice('secondary_'.length)), key + ' must retain Android resource text');
    }
  }
});

test('feature catalogue retains Android groups, display order and display summaries', async () => {
  const original = await readFile(new URL('java/io/github/lswlc33/zeehowebnext/CouiFeatureCatalog.kt', android), 'utf8');
  const policy = await readFile(new URL('java/io/github/lswlc33/zeehowebnext/CouiSettingDisplayPolicy.kt', android), 'utf8');
  const source = pages['AndroidSecondaryCatalogPage.kt'];
  const originalEntries = [...original.matchAll(/CouiFeatureEntry\("([^"]+)", R.string.(\w+), R.string.(\w+), R.string.(\w+)\)/g)].map(([, id, title, summary, group]) => ({ id, title, summary, group }));
  const sharedEntries = [...source.matchAll(/AndroidSecondaryFeatureEntry\("([^"]+)", Res.string.secondary_(\w+), Res.string.secondary_(\w+), Res.string.secondary_(\w+)\)/g)].map(([, id, title, summary, group]) => ({ id, title, summary, group }));
  assert.equal(sharedEntries.length, originalEntries.length);
  for (const entry of sharedEntries) {
    const expected = originalEntries.find(value => value.id === entry.id);
    assert.ok(expected, entry.id);
    assert.equal(entry.title, expected.title, entry.id);
    assert.equal(entry.group, expected.group, entry.id);
  }
  const displayOrder = [...policy.matchAll(/"([a-z_]+)"/g)].map(([, id]) => id).filter(id => originalEntries.some(entry => entry.id === id));
  const expectedOrder = [...new Set(displayOrder)];
  assert.deepEqual(sharedEntries.map(entry => entry.id), expectedOrder);
  assert.match(source, /takeUnless \{ it.trim\(\) == title.trim\(\) \}/);
});

test('login and account actions keep real empty state and explicit mutations', async () => {
  const phoneForm = await readFile(new URL('PhoneLoginForm.kt', ui), 'utf8');
  const phoneSession = await readFile(new URL('PhoneLoginSession.kt', ui), 'utf8');
  assert.match(phoneForm, /KeyboardType.Phone/);
  assert.match(phoneForm, /onClick = session::fetchCaptcha/);
  assert.match(phoneForm, /PhoneLoginCaptchaWidget\(picture, session.port, !session.busy, session::sendSms\)/);
  assert.match(phoneForm, /onClick = session::login/);
  assert.match(phoneSession, /pageActive && !disposed && run == generation && phone == capturedPhone/);
  assert.match(phoneSession, /localCurrent\(\) && identityCurrent\(identity\)/);
  assert.match(phoneSession, /request\?\.cancel\(\)/);
  const login = pages['AndroidSecondaryAccountPage.kt'];
  const settings = pages['SharedCommonTopBar.kt'];
  assert.match(login, /TabRowWithContour\(/);
  assert.match(login, /rememberPhoneLoginSession\(repository\)/);
  assert.match(login, /PhoneLoginForm\(phoneLogin\)/);
  assert.match(login, /task.cancel\(\); phoneLogin.setActive\(it == 1\); tab = it/);
  assert.doesNotMatch(login, /unsupported\("phone_login"\)/, 'Phone login is backed by the cancellable platform port');
  assert.match(login, /withTimeout\(20_000\)/);
  assert.match(settings, /state.accounts.isEmpty\(\)/);
  assert.match(settings, /MarkWithDividerPreference\(/);
  assert.match(settings, /state\.accounts\.forEach \{ account ->/);
  assert.match(settings, /secondary_home_settings_add_account/);
  assert.match(settings, /VehicleDisplayModePreference\(state\)/);
  assert.match(settings, /ParkingMapProviderPreference/);
  assert.match(settings, /pendingRoute = "recovery"; onDismiss\(\)/);
  assert.doesNotMatch(settings, /pendingRoute = "(?:account_management|catalog)"|asp_cu_export|exportLogs|logs\.export/);
  assert.match(settings, /show = pendingDelete != null/);
  assert.match(settings, /secondary_token_masked/);
  assert.match(settings, /onCopyToken\(shown.token\)/);
  assert.doesNotMatch(settings, /summary\s*=\s*shown.token/);
  for (const source of Object.values(pages)) {
    assert.doesNotMatch(source, /CapabilitiesPage\(/);
    assert.doesNotMatch(source, /LaunchedEffect[^\n]*\{[^\n]*repository\.(addToken|removeAccount|selectAccount)\(/);
    assert.doesNotMatch(source, /import android\./);
  }
});

test('appearance uses Android mode segments, independent Monet switch and real accent swatches', () => {
  const source = pages['AppearancePage.kt'];
  for (const component of ['SegmentButton', 'SwitchPreference', 'WindowDropdownPreference', 'DropdownEntry']) assert.match(source, new RegExp(component + '\\('));
  assert.match(source, /preferences.copy\(mode = it\)/);
  assert.match(source, /preferences.copy\(monetEnabled = it\)/);
  assert.match(source, /preferences.copy\(accent = it\)/);
  assert.match(source, /open\("vehicle_model"\)/);
  assert.match(source, /open\("home_wallpaper"\)/);
  assert.match(source, /platformDynamicColors\(dark = COUITheme.colorScheme.isDark\).primary/);
});

test('shared common toolbar retains Android action order, badges and sheet hierarchy', async () => {
  const source = pages['SharedCommonTopBar.kt'];
  const original = await readFile(new URL('java/io/github/lswlc33/zeehowebnext/CouiCommonTopBar.kt', android), 'utf8');
  const actionIcons = text => [...text.matchAll(/Icon\(COUIIcons\.(Email|Theme|Settings),/g)].slice(0, 3).map(([, icon]) => icon);
  assert.deepEqual(actionIcons(source), actionIcons(original));
  for (const route of ['messages', 'appearance', 'app_settings']) assert.ok(source.includes('onOpen("' + route + '")'));
  assert.match(source, /if \(unread != null && unread > 0\)/);
  assert.match(source, /if \(unread > 99\) "99\+"/);
  assert.match(source, /defaultMinSize\(minWidth = 15.dp, minHeight = 15.dp\)/);
  assert.match(source, /internal fun SharedCommonTopBarSheets\(/);
  assert.match(source, /pendingThemeRoute = "vehicle_model"; bar.theme = false/);
  assert.match(source, /pendingThemeRoute = "home_wallpaper"; bar.theme = false/);
  assert.match(source, /onDismissFinished = \{/);
  assert.match(source, /pendingRoute = "accounts"; onDismiss\(\)/);
  assert.match(source, /pendingRoute = "recovery"; onDismiss\(\)/);
  assert.match(source, /AndroidSecondaryAccentDropdown\(preferences.accent\)/);
  assert.match(source, /MarkWithDividerPreference\(/);
  assert.match(source, /summary = stringResource\(Res.string.secondary_token_masked\)/);
  assert.doesNotMatch(source, /import android\.|CapabilitiesPage\(/);
  assert.doesNotMatch(source, /LaunchedEffect[^\n]*\{[^\n]*repository\.(addToken|removeAccount|selectAccount)\(/);
});

test('native host entries dismiss the app-settings sheet before navigation', async () => {
  const page = pages['AndroidSecondaryAppSettingsPage.kt'];
  const sheets = pages['SharedCommonTopBar.kt'];
  const dashboard = await readFile(new URL('DashboardPages.kt', ui), 'utf8');
  assert.match(page, /nativeEntries: @Composable \(onOpen: \(String\) -> Unit\) -> Unit = \{\}/);
  assert.match(sheets, /nativeEntries: @Composable \(onOpen: \(String\) -> Unit\) -> Unit = \{\}/);
  assert.match(page, /SharedCommonTopBarAppSettingsSheet\(/);
  assert.doesNotMatch(page, /CouiPage\(|RowsCard\(/);
  assert.match(page, /onDismiss = \{ show = false \}/);
  assert.match(page, /onDismissFinished = \{ onBack\?\.invoke\(\) \}/);
  assert.match(sheets, /nativeEntries = nativeEntries,/);
  assert.match(sheets, /onDismiss = \{ bar.settings = false \}/);
  const settings = sheets.slice(sheets.indexOf('internal fun SharedCommonTopBarAppSettingsSheet('));
  const nativeAction = 'nativeEntries { route -> pendingRoute = route; onDismiss() }';
  assert.ok(settings.includes(nativeAction), 'Native entries must queue the route and dismiss, without opening it immediately');
  assert.ok(settings.indexOf(nativeAction) > settings.indexOf('pendingRoute = "recovery"'));
  assert.ok(settings.indexOf(nativeAction) < settings.indexOf('show = shown != null'));
  assert.match(settings, /onDismissFinished = \{\s*val route = pendingRoute\s*pendingRoute = null\s*onDismissFinished\?\.invoke\(\)\s*if \(route != null\) onOpen\(route\)/);
  assert.match(dashboard, /nativeEntries = \{ openAfterDismiss -> SharedNativeSettingsEntries\(widgetsAvailable, openCarPlay != null, openAfterDismiss\) \}/);
  assert.doesNotMatch(dashboard, /nativeEntries = \{[^\n]*::open/);
  assert.match(dashboard, /onAppSettings = \{ bar.settings = true \}/);
  assert.match(dashboard, /FloatingNavigationBarItem\(tab == 0, \{ tab = 0 \}, CouiMaterialSymbols\.VehicleScooter,/);
  assert.match(dashboard, /selectedColor = COUITheme\.colorScheme\.primary/);
  const entries = await readFile(new URL('SharedNativeSettingsEntries.kt', ui), 'utf8');
  assert.doesNotMatch(entries, /RowsCard\(/);
  assert.match(entries, /padding\(horizontal = 12.dp\)/);
  const root = await readFile(new URL('ZeehoCouiApp.kt', ui), 'utf8');
  const modalOpen = root.slice(root.indexOf('if (route.path.substringBefore'), root.indexOf('val current = stack.map'));
  assert.match(modalOpen, /appSettingsVisible = true/);
  assert.match(modalOpen, /appSettingsModal = true/);
  assert.doesNotMatch(modalOpen, /stack\.(clear|add|remove)/);
  assert.match(root, /if \(appSettingsVisible\) \{ appSettingsModal = false; return \}/);
  assert.match(root, /onDismissFinished = \{ appSettingsVisible = false \}/);
});

test('catalogue search retains Android capsule transitions and displayed-text results', async () => {
  const source = pages['AndroidSecondaryCatalogPage.kt'];
  const original = await readFile(new URL('java/io/github/lswlc33/zeehowebnext/CouiDashboard.kt', android), 'utf8');
  const originalSettings = await readFile(new URL('java/io/github/lswlc33/zeehowebnext/CouiSettings.kt', android), 'utf8');
  for (const expression of ['rememberTopAppBarSearchState(active = searching)', 'topBarSearchState = searchState', 'TopAppBarSearchBar(',
    'onExpandedChange = { searching = it; if (!it) query = "" }', 'searchState.isContentVisible', 'searchState.isResultsVisible',
    'topAppBarSearchContent(searchState)', 'topAppBarSearchResults(searchState)']) {
    assert.ok(original.includes(expression), 'Original search contract ' + expression);
    assert.ok(source.includes(expression), 'Shared search contract ' + expression);
  }
  assert.ok(source.indexOf('if (searchState.isContentVisible)') < source.indexOf('if (searchState.isResultsVisible)'));
  for (const expression of ['val keyword = query.trim()', 'keyword.isEmpty()', 'stringResource(feature.title).contains(keyword, ignoreCase = true)',
    '.orEmpty().contains(keyword, ignoreCase = true)', 'if (hits.isEmpty())', '.padding(top = 32.dp)']) {
    assert.ok(originalSettings.includes(expression), 'Original results contract ' + expression);
    assert.ok(source.includes(expression), 'Shared results contract ' + expression);
  }
  const results = source.slice(source.indexOf('private fun AndroidSecondaryCatalogResults('));
  assert.doesNotMatch(results, /groupBy|PreferenceCategory/);
  assert.match(source, /scrollState = catalogScrollState/);
  assert.match(source, /secondary_cf_search_hint/);
  assert.match(source, /secondary_coui_search_empty/);
});

