// Static source contract only: no Compose runtime, device, account, or vehicle validation.
// Run from the repository root: node test/coui-catalog-scroll-contract.mjs
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const source = new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/', import.meta.url);
const dashboard = readFileSync(new URL('CouiDashboard.kt', source), 'utf8').replaceAll('\r\n', '\n');
const settings = readFileSync(new URL('CouiSettings.kt', source), 'utf8').replaceAll('\r\n', '\n');
const catalogStart = dashboard.indexOf('id == "catalog" -> {');
const catalogEnd = dashboard.indexOf('id == "settings" ->', catalogStart);
assert.ok(catalogStart >= 0 && catalogEnd > catalogStart, 'Catalog route must remain inspectable');
const catalog = dashboard.slice(catalogStart, catalogEnd);
const scaffold = catalog.indexOf('CouiPageScaffold(');
assert.ok(scaffold >= 0, 'Catalog route must retain its page scaffold');
assert.match(catalog.slice(0, scaffold), /val\s+catalogScrollState\s*=\s*rememberScrollState\(\)/,
  'Catalog scroll state must be remembered above the scaffold and search visibility conditions');
assert.match(catalog, /CouiSettingsContent\([\s\S]*?scrollState\s*=\s*catalogScrollState\)/,
  'Catalog content must receive the hoisted scroll state');

const contentStart = settings.indexOf('fun CouiSettingsContent(');
const resultsStart = settings.indexOf('fun CouiSettingsResults(');
assert.ok(contentStart >= 0 && resultsStart > contentStart, 'Settings composables must remain inspectable');
const contentBody = settings.slice(contentStart, resultsStart);
assert.match(contentBody, /contentPadding: PaddingValues = PaddingValues\(0\.dp\),\s*scrollState: ScrollState = rememberScrollState\(\),/,
  'Scroll state must be optional and follow existing parameters to preserve callers');
assert.match(contentBody, /verticalScroll\(scrollState\)/,
  'Settings content must use the supplied state');
assert.doesNotMatch(contentBody, /verticalScroll\(rememberScrollState\(\)\)/,
  'Settings content must not recreate a separate state inside the hidden subtree');

const resultsCondition = catalog.indexOf('if (searchState.isResultsVisible)');
assert.ok(resultsCondition >= 0, 'Search results must retain their separate visibility condition');
assert.doesNotMatch(catalog.slice(resultsCondition), /catalogScrollState/,
  'Search results must not share the catalog scroll state');
assert.match(settings.slice(resultsStart), /verticalScroll\(rememberScrollState\(\)\)/,
  'Search results must retain independent scroll state');
console.log('PASS: catalog scroll ownership static contract (Compose runtime behavior not exercised).');
