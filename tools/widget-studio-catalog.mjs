// WidgetKit must be able to render without starting the app or loading the Kotlin framework.
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';

const policy = readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/WidgetStudioPolicy.kt', import.meta.url), 'utf8');
const swift = new URL('../ios-shell/Shared/SystemWidgetSettings.swift', import.meta.url);
const source = readFileSync(swift, 'utf8');
const catalog = {};
const rows = /private val (small|medium|large) = WidgetStudioLayout\((\d+), (\d+), (true|false), (true|false)\)/g;
for (const [, family, slots, columns, art, controls] of policy.matchAll(rows)) {
    catalog[family] = { slots: Number(slots), columns: Number(columns),
        art: art === 'true', controls: controls === 'true', header: true };
}
assert.deepEqual(Object.keys(catalog), ['small', 'medium', 'large']);
const marker = /\/\/ GENERATED WIDGET LAYOUTS\r?\n    public static let layoutCatalogJSON = #".*"#/;
assert.match(source, marker);
const generated = source.replace(marker, `// GENERATED WIDGET LAYOUTS
    public static let layoutCatalogJSON = #"${JSON.stringify(catalog)}"#`);
if (process.argv.includes('--write')) {
    if (source !== generated) writeFileSync(swift, generated);
} else {
    assert.ok(source.replaceAll('\r\n', '\n') === generated.replaceAll('\r\n', '\n'), 'WidgetKit catalog stale: node tools/widget-studio-catalog.mjs --write');
}
console.log('Widget studio: 3 Kotlin / Swift sizes in sync');
