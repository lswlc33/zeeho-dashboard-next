// Static source contract only; no Compose measurement, animation, device, or account validation.
// Run from the repository root: node test/coui-bottom-sheet-scroll-contract.mjs
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const file = new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiDialogs.kt', import.meta.url);
const source = readFileSync(file, 'utf8').replaceAll('\r\n', '\n');
const start = source.indexOf('fun CouiBottomSheet(');
const end = source.indexOf('\n}', start);
assert.ok(start >= 0 && end > start, 'CouiBottomSheet must remain inspectable');
const sheet = source.slice(start, end + 2);

assert.match(sheet, /scrollContent:\s*Boolean\s*=\s*true,\s*content:\s*@Composable\s*\(\)\s*->\s*Unit,/,
  'scrollContent must default to true immediately before content');
assert.match(sheet, /scrollState:\s*ScrollState\s*=\s*rememberScrollState\(\)/,
  'Existing callers must retain the optional scroll state');
assert.match(sheet, /Modifier\.fillMaxWidth\(\)\s*\.then\(if \(scrollContent\) Modifier\.verticalScroll\(scrollState\) else Modifier\.fillMaxHeight\(\)\)/,
  'Choose the body modifier before rendering content; the non-scrolling branch must fill bounded height');
assert.equal((sheet.match(/\.verticalScroll\(/g) || []).length, 1,
  'Only the enabled body branch may install verticalScroll');
assert.equal((sheet.match(/androidx\.compose\.foundation\.layout\.Column\(/g) || []).length, 1,
  'Both body modes must share one Column');
assert.equal((sheet.match(/\bcontent\s*\(\s*\)/g) || []).length, 1,
  'The content slot must be invoked exactly once');
assert.match(sheet, /\.padding\(bottom = 36\.dp\)/, 'Preserve the shared bottom padding');
const subtitle = sheet.indexOf('if (!subtitle.isNullOrBlank())');
const subtitleText = sheet.indexOf('text = subtitle,', subtitle);
const content = sheet.indexOf('content()');
assert.ok(subtitle >= 0 && subtitleText > subtitle && content > subtitleText,
  'Keep the subtitle before the single content slot');

for (const wiring of [
  'CouiOverlayLifetime {',
  'io.github.suqi8.coui.kmp.overlay.OverlayBottomSheet(',
  'show = show,',
  'modifier = if (heightFraction == null) Modifier else Modifier.fillMaxHeight(heightFraction),',
  'onDismissRequest = onDismiss,',
  'onDismissFinished = onDismissFinished,',
  'showDragHandle = true,',
  'showInMaxHeight = heightFraction != null,',
  'enablePullUp = heightFraction == null,',
  'enableNestedScroll = true,',
  'backgroundModifier = blur?.backgroundModifier ?: Modifier,',
  'materialStroke = blur != null,',
]) assert.ok(sheet.includes(wiring), 'Preserve bottom-sheet wiring: ' + wiring);
assert.doesNotMatch(sheet, /\bif\s*\(\s*show\s*\)/,
  'Do not remove the overlay before its exit animation completes');
console.log('PASS: bottom-sheet body scroll static contract (Compose runtime behavior not exercised).');
