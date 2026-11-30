import assert from 'node:assert/strict';
import test from 'node:test';
import { createDraft, effectiveText, effectiveChange, applyChange, restoreChange, validateImport, validateText, summarizeChanges } from '../tools/vehicle-copy-review/review-state.mjs';

// Synthetic data only. No account, vehicle or production values are used.
const source = line => ({ path: 'synthetic/strings.xml', line });
const resource = (key, zh, en, line) => ({ key, zh, en, source: { zh: source(line), en: source(line + 10) }, placeholders: { zh: [], en: [] } });
const usage = (id, key, condition) => ({ id, key, role: 'description', condition, placement: 'row summary', source: { path: 'synthetic/Settings.kt', line: 42 } });
const data = {
  schemaVersion: 1, fingerprint: 'synthetic-review-v1', generatedFrom: 'synthetic fixture',
  summary: { entries: 3, visibleEntries: 2, hiddenEntries: 1, groups: 1, settings: 3 },
  groups: [{ id: 'general', title: { zh: '合成分组', en: 'Synthetic' } }],
  entries: [
    { id: 'one', title: { zh: '条目一', en: 'One' }, group: 'general', kind: 'Switch', visibleInLayout: true, visibility: 'visible', notes: [], variants: [usage('one-on', 'shared', '开启时'), usage('one-off', 'off', '关闭时')] },
    { id: 'two', title: { zh: '条目二', en: 'Two' }, group: 'general', kind: 'Switch', visibleInLayout: true, visibility: 'visible', notes: [], variants: [usage('two-on', 'shared', '开启且可用时')] },
    { id: 'hidden', title: { zh: '隐藏条目', en: 'Hidden' }, group: null, kind: 'ReadOnly', visibleInLayout: false, visibility: 'not in layout', notes: ['保留审校'], variants: [usage('hidden-template', 'dynamic', '有动态模板时'), usage('hidden-same-text', 'different-key', '同字不同key')] }
  ],
  resources: {
    shared: { ...resource('shared', '已开启', 'Enabled', 1), externalReferences: [{ path: 'synthetic/OtherScreen.kt', line: 18 }, 'synthetic/PathOnly.kt'] }, off: resource('off', '已关闭', 'Disabled', 2),
    dynamic: resource('dynamic', '剩余 %1$s，%2$d 次，精度 %.1f%%', 'Remaining %1$s, %2$d times, precision %.1f%%', 3),
    'different-key': resource('different-key', '已开启', 'Enabled', 4)
  },
  scopeNotes: ['每个 variant 为片段，不展开状态组合。']
};
function freeze(value) { if (value && typeof value === 'object') { Object.values(value).forEach(freeze); Object.freeze(value); } return value; }
freeze(data);
const edit = (scope, id, key, locale, value, deleted = false) => ({ scope, id, key, locale, value, deleted });
const original = () => createDraft(data);

test('resource edits affect all matching keys; identical words with other keys stay independent', () => {
  const before = freeze(original());
  const draft = applyChange(data, before, edit('resource', 'shared', 'shared', 'zh', '开启状态'));
  assert.equal(effectiveText(data, draft, 'one-on', 'zh'), '开启状态');
  assert.equal(effectiveText(data, draft, 'two-on', 'zh'), '开启状态');
  assert.equal(effectiveText(data, draft, 'hidden-same-text', 'zh'), '已开启');
  assert.equal(effectiveText(data, draft, 'one-on', 'en'), 'Enabled');
  assert.equal(before.changes.length, 0);
  assert.equal(data.entries.length, 3);
});

test('local overrides and soft deletions win over shared edits and restore correctly', () => {
  let draft = applyChange(data, original(), edit('resource', 'shared', 'shared', 'zh', '同源草稿'));
  draft = applyChange(data, draft, edit('usage', 'one-on', 'shared', 'zh', '仅条目一'));
  draft = applyChange(data, draft, edit('resource', 'shared', 'shared', 'zh', '', true));
  assert.equal(effectiveText(data, draft, 'one-on', 'zh'), '仅条目一');
  assert.equal(effectiveText(data, draft, 'two-on', 'zh'), '');
  assert.equal(effectiveChange(data, draft, 'two-on', 'zh').deleted, true);
  draft = restoreChange(data, draft, { scope: 'usage', id: 'one-on', key: 'shared', locale: 'zh' });
  assert.equal(effectiveText(data, draft, 'one-on', 'zh'), '');
  draft = applyChange(data, draft, edit('usage', 'one-on', 'shared', 'zh', '已开启'));
  assert.equal(effectiveText(data, draft, 'one-on', 'zh'), '已开启');
  assert.equal(effectiveText(data, draft, 'two-on', 'zh'), '');
  draft = restoreChange(data, draft, { scope: 'resource', id: 'shared', key: 'shared' });
  assert.equal(effectiveText(data, draft, 'two-on', 'zh'), '已开启');
  assert.equal(data.entries[0].variants.length, 2);
});

test('usage deletion never deletes another setting or a same-key sibling', () => {
  const draft = applyChange(data, original(), edit('usage', 'one-on', 'shared', 'en', '', true));
  assert.equal(effectiveText(data, draft, 'one-on', 'en'), '');
  assert.equal(effectiveText(data, draft, 'two-on', 'en'), 'Enabled');
  assert.equal(effectiveText(data, draft, 'one-off', 'en'), 'Disabled');
  assert.equal(summarizeChanges(data, draft)[0].affected.length, 1);
  assert.equal(createDraft(data).changes.length, 0);
});

test('immutable snapshots support an undo/redo/restore sequence without hidden mutation', () => {
  const snapshots = [original()];
  snapshots.push(applyChange(data, snapshots.at(-1), edit('resource', 'shared', 'shared', 'zh', '第一步')));
  snapshots.push(applyChange(data, snapshots.at(-1), edit('usage', 'one-on', 'shared', 'zh', '', true)));
  snapshots.push(applyChange(data, snapshots.at(-1), edit('usage', 'one-on', 'shared', 'en', 'Local copy')));
  snapshots.push(restoreChange(data, snapshots.at(-1), { scope: 'usage', id: 'one-on', key: 'shared' }));
  assert.equal(effectiveText(data, snapshots[4], 'one-on', 'zh'), '第一步');
  assert.equal(effectiveText(data, snapshots[3], 'one-on', 'zh'), '');
  assert.equal(effectiveText(data, snapshots[3], 'one-on', 'en'), 'Local copy');
  assert.equal(effectiveText(data, snapshots[2], 'one-on', 'en'), 'Enabled');
  assert.equal(effectiveText(data, snapshots[1], 'two-on', 'zh'), '第一步');
  assert.equal(effectiveText(data, snapshots[0], 'one-on', 'zh'), '已开启');
  snapshots.forEach(snapshot => assert.equal(validateImport(data, snapshot).ok, true));
});

test('restoring original shared text or inherited local text removes redundant overrides', () => {
  let draft = applyChange(data, original(), edit('resource', 'shared', 'shared', 'zh', '新文案'));
  draft = applyChange(data, draft, edit('usage', 'one-on', 'shared', 'zh', '新文案'));
  assert.equal(draft.changes.length, 1);
  draft = applyChange(data, draft, edit('resource', 'shared', 'shared', 'zh', '已开启'));
  assert.deepEqual(draft, original());
});

test('placeholder signatures preserve positional tokens, implicit order, precision and escaping', () => {
  assert.equal(validateText('值 %1$s / %2$d', '%2$d 次：%1$s').ok, true);
  assert.equal(validateText('值 %.1f%%', '当前 %.1f%%').ok, true);
  for (const [sourceText, changed] of [
    ['%1$s %2$d', '%1$s'], ['%1$s %2$d', '%1$d %2$s'], ['%.1f', '%f'],
    ['%s %d', '%d %s'], ['%1$s', '%1$s %1$s'], ['%.1f%%', '%.1f%'], ['%s', '文字'], ['文字', '%s'], ['%n', '\n']
  ]) assert.equal(validateText(sourceText, changed).ok, false, sourceText + ' -> ' + changed);
  assert.equal(validateText('原文', '   ').ok, false);
  assert.equal(validateText('原文', 1).ok, false);
  const literal = '<script>alert("x")</script> & "quotes" \\n 雪 🚲';
  const draft = applyChange(data, original(), edit('usage', 'one-on', 'shared', 'zh', literal));
  assert.equal(effectiveText(data, draft, 'one-on', 'zh'), literal);
  assert.deepEqual(validateImport(data, JSON.parse(JSON.stringify(draft))).draft, draft);
  assert.equal(validateText('电量 50%', '电量为 60%').ok, true);
});

test('import rejects wrong version, fingerprint, key, id, types, duplicate edits and lost templates', () => {
  const valid = edit('usage', 'one-on', 'shared', 'zh', '合法草稿');
  const payload = changes => ({ schemaVersion: 1, fingerprint: data.fingerprint, changes });
  const cases = [null, [], {}, { ...payload([]), schemaVersion: '1' }, { ...payload([]), fingerprint: 'other' }, { ...payload([]), changes: {} },
    payload([{ ...valid, scope: 'setting' }]), payload([{ ...valid, key: 'missing' }]), payload([{ ...valid, id: 'two-on', key: 'off' }]),
    payload([{ ...valid, id: 'missing' }]), payload([{ ...valid, locale: 'fr' }]), payload([{ ...valid, value: 1 }]), payload([{ ...valid, deleted: 'false' }]),
    payload([{ ...valid, value: '' }]), payload([{ ...valid, deleted: true }]), payload([valid, valid]), payload([{ ...valid, arbitrary: true }]),
    payload([{ ...valid, key: 'dynamic', id: 'hidden-template', value: '丢失模板' }]), payload([{ ...valid, scope: 'resource', id: 'one-on' }]),
    { ...payload([]), generatedFrom: 42 }, { ...payload([]), review: {} }, { ...payload([]), extra: true }, payload([{ ...valid, scope: 'resource', key: 'shared', id: null }]), payload([Object.fromEntries(Object.entries(valid).filter(([key]) => key !== 'id'))])
  ];
  cases.forEach((input, index) => { const result = validateImport(data, input); assert.equal(result.ok, false, 'case ' + index); assert.equal(result.draft, null); assert.ok(result.errors.length); });
  const result = validateImport(data, payload([valid]));
  assert.equal(result.ok, true);
  result.draft.changes[0].value = '修改返回值';
  assert.equal(valid.value, '合法草稿');
});

test('audit export preserves originals, both source types, all refs and masked local effects', () => {
  let draft = applyChange(data, original(), edit('resource', 'shared', 'shared', 'zh', '同源更新'));
  draft = applyChange(data, draft, edit('usage', 'one-on', 'shared', 'zh', '局部更新'));
  const audit = summarizeChanges(data, draft);
  assert.equal(audit[0].original, '已开启');
  assert.deepEqual(audit[0].source, source(1));
  assert.deepEqual(audit[0].externalReferences, [{ path: 'synthetic/OtherScreen.kt', line: 18 }, { path: 'synthetic/PathOnly.kt', line: null }]);
  assert.match(audit[0].scopeWarning, /其他引用/);
  assert.deepEqual(audit[0].affected.map(ref => ref.variantId), ['one-on', 'two-on']);
  assert.equal(audit[0].affected[0].overridden, true);
  assert.equal(audit[0].affected[0].effectiveText, '局部更新');
  assert.equal(audit[0].affected[1].overridden, false);
  assert.equal(audit[0].affected[1].condition, '开启且可用时');
  assert.equal(audit[0].affected[1].source.path, 'synthetic/Settings.kt');
  const exported = { ...draft, generatedFrom: data.generatedFrom, exportedAt: '2026-01-01T00:00:00.000Z', review: audit };
  assert.deepEqual(validateImport(data, JSON.parse(JSON.stringify(exported))).draft, draft);
});

test('invalid direct operations fail before changing drafts', () => {
  const draft = freeze(original());
  assert.throws(() => applyChange(data, draft, edit('usage', 'one-on', 'off', 'zh', '无效')), /id/);
  assert.throws(() => applyChange(data, draft, edit('resource', 'dynamic', 'dynamic', 'en', 'No template')), /占位符/);
  assert.throws(() => applyChange(data, draft, edit('usage', 'one-on', 'shared', 'zh', '')), /删除按钮/);
  assert.throws(() => restoreChange(data, draft, { scope: 'usage', id: 'missing', key: 'shared' }), /恢复目标/);
  assert.equal(draft.changes.length, 0);
});
