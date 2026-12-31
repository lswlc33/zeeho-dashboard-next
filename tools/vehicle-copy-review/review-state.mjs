/** Offline review state. No production files, storage or browser APIs are touched here. */
const rvOwn = (object, key) => Object.prototype.hasOwnProperty.call(object, key);
const rvLocales = ['zh', 'en'];
const rvPlain = value => value !== null && typeof value === 'object' && !Array.isArray(value) && (Object.getPrototypeOf(value) === Object.prototype || Object.getPrototypeOf(value) === null);

function rvIndex(data) {
  if (!rvPlain(data) || data.schemaVersion !== 1 || typeof data.fingerprint !== 'string' || !data.fingerprint || !Array.isArray(data.entries) || !rvPlain(data.resources)) throw new Error('审校数据契约无效。');
  const variants = new Map();
  const entries = new Set();
  const byKey = new Map();
  for (const entry of data.entries) {
    if (!rvPlain(entry) || typeof entry.id !== 'string' || !entry.id || entries.has(entry.id) || !Array.isArray(entry.variants)) throw new Error('条目 id 无效或重复。');
    entries.add(entry.id);
    for (const variant of entry.variants) {
      if (!rvPlain(variant) || typeof variant.id !== 'string' || !variant.id || variants.has(variant.id) || typeof variant.key !== 'string' || !rvOwn(data.resources, variant.key)) throw new Error('用途 id 或资源 key 无效、缺失或重复。');
      const resource = data.resources[variant.key];
      if (!rvPlain(resource) || resource.key !== variant.key || rvLocales.some(locale => typeof resource[locale] !== 'string')) throw new Error('双语资源无效：' + variant.key);
      const item = { entry, variant };
      variants.set(variant.id, item);
      if (!byKey.has(variant.key)) byKey.set(variant.key, []);
      byKey.get(variant.key).push(item);
    }
  }
  return { variants, byKey };
}

function rvVariant(data, variant) {
  const id = typeof variant === 'string' ? variant : variant?.id;
  const item = rvIndex(data).variants.get(id);
  if (!item || (typeof variant === 'object' && variant.key !== item.variant.key)) throw new Error('未知用途 id 或 key 不匹配。');
  return item.variant;
}

function rvCheckDraft(data, draft) {
  if (!rvPlain(draft) || draft.schemaVersion !== 1 || draft.fingerprint !== data.fingerprint || !Array.isArray(draft.changes)) throw new Error('草稿 schema 或数据指纹不匹配。');
}

function rvIdentity(change) {
  return JSON.stringify([change.scope, change.id, change.key, change.locale]);
}

/** Preserve Java/Android formatter tokens, including precision, indexes, %% and %n.
 * Indexed arguments may move; implicit arguments must retain their original order.
 * Ordinary percent signs and literal backslashes remain ordinary text.
 */
function rvSignature(text) {
  const expression = /%(?:(\d+)\$)?([-#+ 0,(<]*)(\d+)?(?:\.(\d+))?([tT][a-zA-Z]|[bBhHsScCdoxXeEfgGaAn%])/g;
  const tokens = [...text.matchAll(expression)].map(match => ({ raw: match[0], indexed: Boolean(match[1]), conversion: match[5], relative: match[2].includes('<') }));
  const consumesArgument = token => !['%', 'n'].includes(token.conversion);
  const explicit = tokens.filter(consumesArgument).every(token => token.indexed && !token.relative);
  const values = tokens.map(token => token.raw);
  return explicit ? values.sort() : values;
}

export function validateText(original, value) {
  const errors = [];
  if (typeof original !== 'string' || typeof value !== 'string') return { ok: false, errors: ['原文和草稿必须是字符串。'], originalSignature: [], valueSignature: [] };
  if (!value.trim()) errors.push('空文案请使用删除按钮，不能保存为空白。');
  const originalSignature = rvSignature(original);
  const valueSignature = rvSignature(value);
  if (JSON.stringify(originalSignature) !== JSON.stringify(valueSignature)) errors.push('动态占位符必须保留原模板签名：' + (originalSignature.join(' · ') || '无占位符') + '。');
  return { ok: errors.length === 0, errors, originalSignature, valueSignature };
}

export function createDraft(data) {
  rvIndex(data);
  return { schemaVersion: 1, fingerprint: data.fingerprint, changes: [] };
}

/** Return the winning override, or null for original text. Usage overrides win. */
export function effectiveChange(data, draft, variant, locale) {
  rvCheckDraft(data, draft);
  if (!rvLocales.includes(locale)) throw new Error('语言必须是 zh 或 en。');
  const usage = rvVariant(data, variant);
  return draft.changes.find(change => change.scope === 'usage' && change.id === usage.id && change.key === usage.key && change.locale === locale)
    ?? draft.changes.find(change => change.scope === 'resource' && change.key === usage.key && change.locale === locale)
    ?? null;
}

export function effectiveText(data, draft, variant, locale) {
  const usage = rvVariant(data, variant);
  const change = effectiveChange(data, draft, usage, locale);
  return change ? (change.deleted ? '' : change.value) : data.resources[usage.key][locale];
}

function rvOperation(data, input) {
  const index = rvIndex(data);
  if (!rvPlain(input)) throw new Error('改动必须是对象。');
  const { scope, key, locale, value, deleted } = input;
  if (!['resource', 'usage'].includes(scope) || typeof key !== 'string' || !rvOwn(data.resources, key) || !index.byKey.has(key)) throw new Error('改动范围或资源 key 无效。');
  if (!rvLocales.includes(locale) || typeof value !== 'string' || typeof deleted !== 'boolean') throw new Error('语言、文案或删除标记类型无效。');
  const id = input.id ?? (scope === 'resource' ? key : undefined);
  if (typeof id !== 'string' || (scope === 'resource' ? id !== key : index.variants.get(id)?.variant.key !== key)) throw new Error('用途 id 与资源 key 不匹配。');
  if (deleted && value !== '') throw new Error('删除改动的 value 必须为空字符串。');
  if (!deleted) {
    const validation = validateText(data.resources[key][locale], value);
    if (!validation.ok) throw new Error(validation.errors.join(' '));
  }
  return { scope, id, key, locale, value, deleted };
}

/** Immutable update. Saving original resource text restores that resource override.
 * Saving inherited usage text removes the redundant local override.
 */
export function applyChange(data, draft, operation) {
  rvCheckDraft(data, draft);
  const change = rvOperation(data, operation);
  const changes = draft.changes.filter(item => rvIdentity(item) !== rvIdentity(change)).map(item => ({ ...item }));
  const inherited = change.scope === 'resource'
    ? data.resources[change.key][change.locale]
    : effectiveText(data, { ...draft, changes }, change.id, change.locale);
  const inheritedDeletion = change.scope === 'usage' && Boolean(effectiveChange(data, { ...draft, changes }, change.id, change.locale)?.deleted);
  if (change.deleted || change.value !== inherited || inheritedDeletion) changes.push(change);
  return { schemaVersion: 1, fingerprint: data.fingerprint, changes };
}

/** Remove the selected override only. Local restores reveal any shared override. */
export function restoreChange(data, draft, target) {
  rvCheckDraft(data, draft);
  const index = rvIndex(data);
  const { scope, key, locale } = target;
  const id = target.id ?? (scope === 'resource' ? key : undefined);
  if (!['resource', 'usage'].includes(scope) || typeof key !== 'string' || !index.byKey.has(key) || (scope === 'resource' ? id !== key : index.variants.get(id)?.variant.key !== key) || (locale !== undefined && !rvLocales.includes(locale))) throw new Error('恢复目标无效。');
  return { ...draft, changes: draft.changes.filter(change => !(change.scope === scope && change.id === id && change.key === key && (locale === undefined || change.locale === locale))).map(change => ({ ...change })) };
}

/** Accept only explicit, versioned data for the current dataset. Never mutates input. */
export function validateImport(data, input) {
  const errors = [];
  try { rvIndex(data); } catch (error) { return { ok: false, errors: [error.message], draft: null }; }
  if (!rvPlain(input)) return { ok: false, errors: ['导入内容必须是 JSON 对象。'], draft: null };
  if (Object.keys(input).some(field => !['schemaVersion', 'fingerprint', 'changes', 'generatedFrom', 'exportedAt', 'review'].includes(field))) errors.push('导入对象包含未知字段。');
  if (input.review !== undefined && !Array.isArray(input.review)) errors.push('review 必须是审校记录数组。');
  if (input.schemaVersion !== 1) errors.push('不支持的 schemaVersion，要求数字 1。');
  if (typeof input.fingerprint !== 'string' || input.fingerprint !== data.fingerprint) errors.push('fingerprint 不匹配，不能导入其他来源版本的草稿。');
  if (!Array.isArray(input.changes)) errors.push('changes 必须是数组。');
  if (input.generatedFrom !== undefined && typeof input.generatedFrom !== 'string') errors.push('generatedFrom 必须是字符串。');
  if (input.exportedAt !== undefined && typeof input.exportedAt !== 'string') errors.push('exportedAt 必须是字符串。');
  if (errors.length) return { ok: false, errors, draft: null };
  const seen = new Set();
  const changes = [];
  for (const [position, raw] of input.changes.entries()) {
    try {
      if (!rvPlain(raw) || !['scope', 'id', 'key', 'locale', 'value', 'deleted'].every(field => rvOwn(raw, field))) throw new Error('每条改动必须包含 scope/id/key/locale/value/deleted。');
      if (Object.keys(raw).some(field => !['scope', 'id', 'key', 'locale', 'value', 'deleted'].includes(field))) throw new Error('改动包含未知字段。');
      if (typeof raw.id !== 'string') throw new Error('id 必须是字符串。');
      const change = rvOperation(data, raw);
      const identity = rvIdentity(change);
      if (seen.has(identity)) throw new Error('同一范围、用途和语言存在重复改动。');
      seen.add(identity);
      changes.push(change);
    } catch (error) { errors.push('第 ' + (position + 1) + ' 条：' + error.message); }
  }
  return errors.length ? { ok: false, errors, draft: null } : { ok: true, errors: [], draft: { schemaVersion: 1, fingerprint: data.fingerprint, changes } };
}

/** Audit rows include every reference, even local overrides that mask a shared edit. */
export function summarizeChanges(data, draft) {
  rvCheckDraft(data, draft);
  const index = rvIndex(data);
  return draft.changes.map(change => {
    const checked = rvOperation(data, change);
    const resource = data.resources[checked.key];
    const references = checked.scope === 'resource' ? index.byKey.get(checked.key) : [index.variants.get(checked.id)];
    return {
      ...checked,
      original: resource[checked.locale],
      source: { ...resource.source?.[checked.locale] },
      externalReferences: Array.isArray(resource.externalReferences) ? resource.externalReferences.map(reference => typeof reference === 'string' ? { path: reference, line: null } : { ...reference }) : [],
      scopeWarning: checked.scope === 'resource' ? '共享资源修改可能同时影响应用中其他引用；导出后统一评估回写。' : '局部用途草稿，需要人工评估后回填。',
      affected: references.map(({ entry, variant }) => {
        const winning = effectiveChange(data, draft, variant, checked.locale);
        return {
          entryId: entry.id, entryTitle: { ...entry.title }, variantId: variant.id,
          role: variant.role, condition: variant.condition, placement: variant.placement,
          visibleInLayout: entry.visibleInLayout, visibility: entry.visibility,
          source: { ...variant.source },
          overridden: winning !== null && rvIdentity(winning) !== rvIdentity(checked),
          effectiveText: effectiveText(data, draft, variant, checked.locale),
          deleted: Boolean(winning?.deleted)
        };
      })
    };
  });
}
