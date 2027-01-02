import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';

const ui = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/', import.meta.url);
const sourceNames = [
  'CouiInfoTooltip.kt',
  'MissingValueTooltip.kt',
  'BatteryHistoryPage.kt',
  'BackgroundProtectionPage.kt',
  'AndroidSystemWidgetPage.kt',
];
const sourceEntries = await Promise.all(sourceNames.map(async name => [
  name,
  await readFile(new URL(name, ui), 'utf8'),
]));
const source = Object.fromEntries(sourceEntries);

function maskKotlinNonCode(text) {
  const chars = text.split('');
  let state = 'code';
  let blockDepth = 0;
  let escaped = false;
  const blank = index => {
    if (chars[index] !== '\n' && chars[index] !== '\r') chars[index] = ' ';
  };

  for (let index = 0; index < text.length; index += 1) {
    const char = text[index];
    if (state === 'line-comment') {
      if (char === '\n') state = 'code';
      else blank(index);
      continue;
    }
    if (state === 'block-comment') {
      if (text.startsWith('/*', index)) {
        blank(index);
        blank(index + 1);
        blockDepth += 1;
        index += 1;
      } else if (text.startsWith('*/', index)) {
        blank(index);
        blank(index + 1);
        blockDepth -= 1;
        index += 1;
        if (blockDepth === 0) state = 'code';
      } else blank(index);
      continue;
    }
    if (state === 'raw-string') {
      if (text.startsWith('"""', index)) {
        blank(index);
        blank(index + 1);
        blank(index + 2);
        index += 2;
        state = 'code';
      } else blank(index);
      continue;
    }
    if (state === 'string' || state === 'char') {
      blank(index);
      if (escaped) escaped = false;
      else if (char === '\\') escaped = true;
      else if ((state === 'string' && char === '"') || (state === 'char' && char === "'")) state = 'code';
      continue;
    }
    if (text.startsWith('//', index)) {
      blank(index);
      blank(index + 1);
      index += 1;
      state = 'line-comment';
    } else if (text.startsWith('/*', index)) {
      blank(index);
      blank(index + 1);
      index += 1;
      blockDepth = 1;
      state = 'block-comment';
    } else if (text.startsWith('"""', index)) {
      blank(index);
      blank(index + 1);
      blank(index + 2);
      index += 2;
      state = 'raw-string';
    } else if (char === '"') {
      blank(index);
      state = 'string';
    } else if (char === "'") {
      blank(index);
      state = 'char';
    }
  }
  return chars.join('');
}

function callsNamed(text, name) {
  const masked = maskKotlinNonCode(text);
  const matcher = new RegExp('\\b' + name + '\\s*\\(', 'g');
  const calls = [];
  let match;
  while ((match = matcher.exec(masked)) !== null) {
    const open = masked.indexOf('(', match.index);
    let depth = 0;
    let close = -1;
    for (let index = open; index < masked.length; index += 1) {
      if (masked[index] === '(') depth += 1;
      else if (masked[index] === ')') {
        depth -= 1;
        if (depth === 0) {
          close = index;
          break;
        }
      }
    }
    assert.notEqual(close, -1, name + ' call must have balanced parentheses');
    calls.push({ args: text.slice(open + 1, close), offset: match.index });
    matcher.lastIndex = close + 1;
  }
  return calls;
}

function lineAt(text, offset) {
  return text.slice(0, offset).split('\n').length;
}

const tooltipOwners = [
  ['CouiInfoTooltip.kt', 'CouiInfoTooltip'],
  ['MissingValueTooltip.kt', 'MissingValueTooltip'],
  ['BatteryHistoryPage.kt', 'BatteryStat'],
  ['BackgroundProtectionPage.kt', 'BackgroundInfoTooltip'],
  ['AndroidSystemWidgetPage.kt', 'WidgetInfoTooltip'],
];
const tooltipCalls = tooltipOwners.map(([file, owner]) => ({
  file,
  owner,
  calls: callsNamed(source[file], 'TooltipBox'),
}));
const widgetHelpUses = [...source['AndroidSystemWidgetPage.kt'].matchAll(/\bWidgetInfoTooltip\(\s*(Res\.string\.[A-Za-z0-9_]+)\s*\)/g)]
  .map(([text]) => ({ text, line: lineAt(source['AndroidSystemWidgetPage.kt'], source['AndroidSystemWidgetPage.kt'].indexOf(text)) }));
const backgroundHelpRows = [...source['BackgroundProtectionPage.kt'].matchAll(/\bBackgroundInfoTooltip\(purpose\)/g)]
  .map(([,], index, rows) => ({ line: lineAt(source['BackgroundProtectionPage.kt'], rows[index].index) }));
console.log('TooltipBox call sites: ' + tooltipCalls.flatMap(({ file, calls }) => calls.map(call => file + ':' + lineAt(source[file], call.offset))).join(', '));
console.log('Tooltip entry rows: BackgroundProtectionPage.kt:' + backgroundHelpRows.map(row => row.line).join(', ') + '; AndroidSystemWidgetPage.kt:' + widgetHelpUses.map(row => row.line).join(', '));

test('every audited TooltipBox explicitly dismisses on outside touch', () => {
  assert.deepEqual(tooltipCalls.map(({ file, calls }) => [file, calls.length]), [
    ['CouiInfoTooltip.kt', 1],
    ['MissingValueTooltip.kt', 1],
    ['BatteryHistoryPage.kt', 1],
    ['BackgroundProtectionPage.kt', 1],
    ['AndroidSystemWidgetPage.kt', 1],
  ]);
  for (const { file, calls } of tooltipCalls) {
    assert.match(calls[0].args, /\bdismissOnTouchOutside\s*=\s*true\b/, file + ' TooltipBox must opt into outside-touch dismissal');
  }
});

test('information remains available through COUI gestures or an accessible click target', () => {
  assert.match(source['CouiInfoTooltip.kt'], /enableUserInput\s*=\s*true/);
  assert.match(source['CouiInfoTooltip.kt'], /IconButton\(onClick = \{\s*scope\.launch\s*\{\s*state\.show\(\)\s*}\s*}/);
  assert.match(source['BackgroundProtectionPage.kt'], /enableUserInput\s*=\s*true/);
  assert.match(source['BackgroundProtectionPage.kt'], /IconButton\(onClick = \{\s*scope\.launch\s*\{\s*state\.show\(\)\s*}\s*}/);
  assert.match(source['AndroidSystemWidgetPage.kt'], /enableUserInput\s*=\s*true/);
  assert.match(source['AndroidSystemWidgetPage.kt'], /IconButton\(onClick = \{\s*scope\.launch\s*\{\s*state\.show\(\)\s*}\s*}/);

  assert.match(source['MissingValueTooltip.kt'], /Modifier\.clickable\(role = Role\.Button, onClickLabel = reason\)\s*\{\s*scope\.launch\s*\{\s*state\.show\(\)\s*}\s*}/);
  assert.match(source['MissingValueTooltip.kt'], /Text\("—", style = textStyle/);
  assert.match(source['BatteryHistoryPage.kt'], /Modifier\.size\(16\.dp\)\.clickable\s*\{\s*scope\.launch\s*\{\s*info\.show\(\)\s*}\s*}/);
});

test('tooltip help stays explanatory while live values, errors, and authorization outcomes remain visible', () => {
  const info = source['CouiInfoTooltip.kt'];
  assert.match(info, /Static help only\. Current values, errors and action confirmations remain in the page\./);
  assert.match(info, /Tooltip\(text = help, mode = TooltipMode\.Info\)/);
  assert.doesNotMatch(tooltipCalls[0].calls[0].args, /\btitle\b|\bvalue\b|\berror\b/);

  const missing = source['MissingValueTooltip.kt'];
  assert.match(missing, /Tooltip\(text = reason, mode = TooltipMode\.Info\)/);
  assert.doesNotMatch(tooltipCalls[1].calls[0].args, /\bvalue\b/);

  const battery = source['BatteryHistoryPage.kt'];
  assert.match(battery, /BatteryStat\(stringResource\(Res\.string\.bsh_health\),[\s\S]*?tooltip = explanation\)/);
  assert.match(battery, /BatteryStat\(stringResource\(Res\.string\.bsh_capacity\),[\s\S]*?tooltip = capacityHint\)/);
  assert.match(battery, /Text\(label,[\s\S]*?if \(tooltip != null && value\.isNotBlank\(\) && value != "—"\)/);
  assert.match(battery, /else Row\(verticalAlignment = Alignment\.Bottom\) \{\s*RollingMetric\(value,/);
  assert.match(battery, /if \(value\.isBlank\(\) \|\| value == "—"\) \{\s*io\.github\.lswlc33\.zeehocoui\.ui\.MissingValueTooltip\(/);
  assert.match(battery, /if \(state\.error\) BatteryNotice\(stringResource\(Res\.string\.bsh_read_error\)\)/);

  const background = source['BackgroundProtectionPage.kt'];
  assert.match(background, /private fun BackgroundInfoTooltip\(help: StringResource\)/);
  assert.match(background, /Tooltip\(text = stringResource\(help\), mode = TooltipMode\.Info\)/);
  assert.match(background, /BasicComponent\(title = backgroundTitle\(title, status\), enabled = enabled, onClick = onClick,\s*summary = stringResource\(action\)/);
  assert.match(background, /title = backgroundTitle\(Res\.string\.bg_feedback_root, backgroundRootSummary\(facts\.rootSummary\)\)/);
  assert.match(background, /facts\.rootReadError\) item \{\s*BasicComponent\(title = stringResource\(Res\.string\.feedback_system_status_root_read_error\)/);
  assert.match(background, /"root\.request" -> Res\.string\.asp_crp_confirm_body/);

});

test('Android widget studio keeps help dismissible and status visible', () => {
  const widgets = source['AndroidSystemWidgetPage.kt'];
  const calls = callsNamed(widgets, 'TooltipBox');
  assert.equal(calls.length, 1);
  assert.match(calls[0].args, /\bdismissOnTouchOutside\s*=\s*true\b/);
  assert.match(calls[0].args, /\benableUserInput\s*=\s*true\b/);
  assert.match(widgets, /private fun WidgetInfoTooltip\(help: StringResource\)/);
  assert.match(widgets, /Tooltip\(text = stringResource\(help\), mode = TooltipMode\.Info\)/);
  assert.equal(widgetHelpUses.length, 4, 'all widget help rows must use explicit static string resources');
  assert.ok(widgetHelpUses.every(({ text }) => /WidgetInfoTooltip\(Res\.string\.[A-Za-z0-9_]+\)/.test(text)));
  assert.match(widgets, /Text\(stringResource\(Res\.string\.feedback_widget_tips_preview_summary\)/);
  assert.match(widgets, /Text\(stringResource\(Res\.string\.asp_widget_preview_unavailable\)/);
  assert.match(widgets, /stringResource\(if \(id == 0\) Res\.string\.feedback_widget_tips_global_summary else Res\.string\.asp_cws_instance_hint\)/);
  assert.match(widgets, /if \(failed\) Text\(stringResource\(Res\.string\.asp_cws_preview_stale\)/);
  assert.doesNotMatch(widgets, /widget\.pin|feedback_widget_tips_wallpaper/);
});
