import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';

const source = new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/', import.meta.url);
const [home, dropdown, dashboard, theme] = await Promise.all(
  ['CouiHomePage.kt', 'CouiAccentDropdown.kt', 'CouiDashboard.kt', 'CouiTheme.kt'].map(
    (file) => readFile(new URL(file, source), 'utf8'),
  ),
);

test('theme menu shows system color first without changing the existing preset keys', () => {
  const presets = home.match(/val accentPresets = listOf\(([\s\S]*?)\r?\n\)/)?.[1] ?? '';
  const keys = [...presets.matchAll(/"([a-z]+)" to R\.string\.home_accent_\1\b/g)].map(([, key]) => key);
  assert.deepEqual(keys, ['monet', 'blue', 'cyan', 'teal', 'green', 'lime', 'yellow', 'orange', 'red', 'pink', 'purple']);
  assert.match(dropdown, /DropdownEntry\(accentPresets\.map/);
});

test('no saved value still uses blue, including an empty or unrecognized menu key', () => {
  assert.match(dashboard, /var accentKey by remember \{ mutableStateOf\(preferences\.getString\("accent", "blue"\)/);
  assert.match(dropdown, /val selectedKey = accentPresets\.firstOrNull \{ it\.first == accentKey \}\?\.first\s*\?: "blue"/);
  assert.match(theme, /else -> Color\(0xFF3B82F6\)/);
});

test('saved accents are selected and written by key, not by their new position', () => {
  assert.match(dropdown, /selected = key == selectedKey/);
  assert.match(dropdown, /onClick = \{ onSelect\(key\) \}/);
  assert.match(home, /CouiAccentDropdown\(accentKey\) \{ picked ->\s*preferences\.edit\(\)\.putString\("accent", picked\)\.apply\(\)/);
  assert.match(dashboard, /onAccentChanged = \{ accentKey = it; preferences\.edit\(\)\.putString\("accent", it\)\.apply\(\) \}/);
  assert.match(theme, /val monet = accentKey == "monet"/);
});
