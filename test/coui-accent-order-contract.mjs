import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const shared = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/', import.meta.url);
const [preferences, appearance] = await Promise.all([
  readFile(new URL('theme/CouiThemePreferences.kt', shared), 'utf8'),
  readFile(new URL('ui/AppearancePage.kt', shared), 'utf8'),
]);

test('shared appearance menu keeps system color first and existing preset keys stable', () => {
  const accentEnum = preferences.match(/public enum class CouiAccent[\s\S]*?\n}/)?.[0] ?? '';
  const keys = [...accentEnum.matchAll(/\w+\("([a-z]+)"\)/g)].map(([, key]) => key);
  assert.deepEqual(keys, ['monet', 'blue', 'cyan', 'teal', 'green', 'lime', 'yellow', 'orange', 'red', 'pink', 'purple']);
  assert.match(appearance, /DropdownItem\([\s\S]*?selected = value == accent[\s\S]*?onClick = \{ onSelect\(value\) \}/);
});

test('appearance callbacks copy the captured enum and preserve mode and Monet', () => {
  const selected = appearance.match(/onChange\(preferences\.copy\(accent = it\)\)/)?.[0];
  assert.ok(selected, 'accent selection updates only the selected preference');
  const contract = [
    'package io.github.lswlc33.zeehocoui.theme',
    'fun main() {',
    ' var checks = 0',
    ' for (mode in CouiThemeMode.entries) for (monet in listOf(false, true)) for (accent in CouiAccent.entries) {',
    '  val preferences = CouiThemePreferences(mode, accent, monet)',
    '  val changes = mutableListOf<CouiThemePreferences>()',
    '  val onChange: (CouiThemePreferences) -> Unit = { changes += it }',
    '  val onSelect: (CouiAccent) -> Unit = { value -> onChange(preferences.copy(accent = value)) }',
    '  val rows = CouiAccent.entries.map { value -> Triple(value, value == accent, { onSelect(value) }) }',
    '  check(rows.filter { it.second }.map { it.first } == listOf(accent))',
    '  for ((value, _, action) in rows.reversed()) {',
    '   action()',
    '   check(changes.last().accent == value)',
    '   check(changes.last().mode == mode && changes.last().monetEnabled == monet)',
    '   checks++',
    '  }',
    ' }',
    ' println("PASS shared Compose accent callbacks: " + checks + " selections; enum identity and other preferences preserved")',
    '}',
  ].join('\n');
  const compiled = compileKotlinOffline({
    sources: [fileURLToPath(new URL('theme/CouiThemePreferences.kt', shared))],
    generated: { 'SharedAccentSelectionContract.kt': contract },
    mainClass: 'io.github.lswlc33.zeehocoui.theme.SharedAccentSelectionContractKt',
    prefix: 'coui-accent-selection-',
  });
  try { process.stdout.write(compiled.run()); } finally { compiled.dispose(); }
});

test('theme mode and Monet controls update only their own shared preference field', () => {
  assert.match(appearance, /CouiThemeMode\.entries\.getOrNull\(index\)\?\.let \{ onChange\(preferences\.copy\(mode = it\)\) \}/);
  assert.match(appearance, /checked = preferences\.monetEnabled,[\s\S]*?preferences\.copy\(monetEnabled = it\)/);
});
