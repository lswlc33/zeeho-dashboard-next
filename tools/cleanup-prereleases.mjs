#!/usr/bin/env node

const fs = await import('node:fs');
const repository = process.env.GITHUB_REPOSITORY || 'lswlc33/zeeho-dashboard-next';
const token = process.env.GH_TOKEN || process.env.GITHUB_TOKEN;
const apiBase = process.env.GITHUB_API_URL || 'https://api.github.com';
const apply = process.argv.includes('--apply');
if (!token) throw new Error('GH_TOKEN or GITHUB_TOKEN is required');

const rules = [
  { platform: 'android', label: 'Android', workflow: '.github/workflows/build-android.yml', tag: /^android-prerelease-v[^/]+-build[0-9]+-[0-9a-f]{7}-[0-9]+-[0-9]+$/, prefix: 'android-prerelease-', assetPrefix: 'ZeehoDashboard-Android-', assetSuffix: '.apk' },
  { platform: 'ios', label: 'iOS', workflow: '.github/workflows/build-ios.yml', tag: /^ios-prerelease-v[^/]+-build[0-9]+-[0-9a-f]{7}-[0-9]+-[0-9]+$/, prefix: 'ios-prerelease-', assetPrefix: 'ZeehoDashboard-iOS-', assetSuffix: '.ipa' },
];

const runCache = new Map();
const wait = ms => new Promise(resolve => setTimeout(resolve, ms));

async function request(path, init = {}, retry = true) {
  const method = init.method || 'GET';
  for (let attempt = 0; attempt < (retry ? 4 : 1); attempt += 1) {
    let response;
    try {
      response = await fetch(`${apiBase}${path}`, { ...init, headers: { Accept: 'application/vnd.github+json', Authorization: `Bearer ${token}`, 'X-GitHub-Api-Version': '2022-11-28', 'User-Agent': 'zeeho-prerelease-retention', ...(init.headers || {}) } });
    } catch (error) {
      if (!retry || attempt === 3) throw new Error(`${method} ${path}: network error: ${error.message}`);
      await wait(1000 * 2 ** attempt);
      continue;
    }
    const text = await response.text();
    let data = null;
    if (text) {
      try { data = JSON.parse(text); } catch { throw new Error(`${method} ${path}: invalid JSON response`); }
    }
    if (response.ok) return { status: response.status, data, headers: response.headers };
    if (response.status === 404) return { status: 404, data, headers: response.headers };
    const limited = response.status === 429 || (response.status === 403 && response.headers.get('x-ratelimit-remaining') === '0');
    const transient = limited || response.status >= 500;
    if (retry && transient && attempt < 3) {
      const retryAfter = Number(response.headers.get('retry-after'));
      await wait(Number.isFinite(retryAfter) && retryAfter > 0 ? retryAfter * 1000 : 1000 * 2 ** attempt);
      continue;
    }
    throw new Error(`${method} ${path}: HTTP ${response.status} ${data?.message || text || 'unknown error'}`);
  }
  throw new Error(`${method} ${path}: request exhausted`);
}

async function listReleases() {
  const releases = [];
  for (let page = 1; ; page += 1) {
    const result = await request(`/repos/${repository}/releases?per_page=100&page=${page}`);
    if (!Array.isArray(result.data)) throw new Error(`Release page ${page} is not an array`);
    releases.push(...result.data);
    if (result.data.length < 100) return releases;
  }
}

async function workflowRun(runId) {
  if (!runCache.has(runId)) runCache.set(runId, request(`/repos/${repository}/actions/runs/${runId}`).then(result => result.status === 404 ? null : result.data));
  return runCache.get(runId);
}

function assetFor(release, rule) {
  return release.assets?.find(asset => asset.name.startsWith(rule.assetPrefix) && asset.name.endsWith(rule.assetSuffix) && asset.state === 'uploaded' && Number(asset.size) > 0);
}

async function classify(release, rule) {
  if (!release.tag_name.startsWith(rule.prefix)) return { valid: false, reason: 'other-platform' };
  if (!rule.tag.test(release.tag_name)) return { valid: false, reason: 'malformed-tag' };
  if (release.draft) return { valid: false, reason: 'draft' };
  if (!release.prerelease) return { valid: false, reason: 'formal-release' };
  if (release.immutable === true) return { valid: false, reason: 'immutable' };
  if (!release.body?.includes(`- Platform: ${rule.label}`) || !release.body.includes('- Channel: prerelease')) return { valid: false, reason: 'missing-ci-metadata' };
  const runMatch = /\/actions\/runs\/(\d+)/.exec(release.body);
  if (!runMatch) return { valid: false, reason: 'missing-run-link' };
  const run = await workflowRun(runMatch[1]);
  if (!run || run.path !== rule.workflow || run.event !== 'push' || run.head_branch !== 'main' || run.conclusion !== 'success' || run.head_repository?.full_name !== repository) return { valid: false, reason: 'unverified-source-run' };
  if (/^[0-9a-f]{40}$/.test(release.target_commitish || '') && run.head_sha !== release.target_commitish) return { valid: false, reason: 'commit-mismatch' };
  const asset = assetFor(release, rule);
  if (!asset) return { valid: false, reason: 'missing-asset' };
  return { valid: true, release, rule, run, asset, runId: runMatch[1] };
}

function newer(a, b) {
  return Number(a.run.run_number) - Number(b.run.run_number) || Number(a.run.run_attempt) - Number(b.run.run_attempt) || String(a.run.created_at).localeCompare(String(b.run.created_at)) || String(a.release.published_at || '').localeCompare(String(b.release.published_at || '')) || Number(a.release.id) - Number(b.release.id);
}

async function makePlans(releases) {
  const plans = [];
  for (const rule of rules) {
    const scoped = releases.filter(release => release.tag_name.startsWith(rule.prefix));
    const checked = [];
    for (const release of scoped) checked.push({ release, result: await classify(release, rule) });
    const valid = checked.filter(item => item.result.valid).map(item => item.result).sort((a, b) => newer(b, a));
    plans.push({ rule, scoped, checked, valid, keep: valid[0] || null, delete: valid.slice(1) });
  }
  return plans;
}

function summaryFor(plans, mode) {
  const lines = [`# Pre-release retention (${mode})`, ''];
  for (const plan of plans) {
    lines.push(`## ${plan.rule.label}`);
    lines.push(`Scanned: ${plan.scoped.length}; valid CI releases: ${plan.valid.length}`);
    lines.push(`Retained: ${plan.keep ? `\`${plan.keep.release.tag_name}\`` : 'none'}`);
    lines.push(`Planned deletion: ${plan.delete.length}`);
    for (const item of plan.delete) lines.push(`- ${apply ? 'deleted/attempted' : 'would delete'} \`${item.release.tag_name}\` (run ${item.runId})`);
    const skipped = plan.checked.filter(item => !item.result.valid && item.result.reason !== 'other-platform');
    if (skipped.length) { lines.push('Skipped:'); for (const item of skipped) lines.push(`- \`${item.release.tag_name}\`: ${item.result.reason}`); }
    lines.push('');
  }
  return lines.join('\n');
}

const initial = await listReleases();
const initialPlans = await makePlans(initial);
const plannedCount = initialPlans.reduce((total, plan) => total + plan.delete.length, 0);
if (apply && plannedCount > 100) throw new Error(`Refusing to delete ${plannedCount} releases in one run; inspect the dry-run first`);
let plans = initialPlans;
if (apply && plannedCount) plans = await makePlans(await listReleases());
const report = summaryFor(plans, apply ? 'apply' : 'dry-run');
console.log(report);
if (process.env.GITHUB_STEP_SUMMARY) fs.appendFileSync(process.env.GITHUB_STEP_SUMMARY, `${report}\n`);

if (apply) {
  for (const plan of plans) {
    for (const item of plan.delete) {
      try {
        const fresh = await request(`/repos/${repository}/releases/${item.release.id}`);
        if (fresh.status === 404) continue;
        const checked = await classify(fresh.data, plan.rule);
        if (!checked.valid || checked.release.tag_name !== item.release.tag_name) continue;
        const deleted = await request(`/repos/${repository}/releases/${item.release.id}`, { method: 'DELETE' }, false);
        if (deleted.status !== 204) throw new Error(`unexpected DELETE status ${deleted.status}`);
      } catch (error) {
        console.error(`Could not delete ${item.release.tag_name}: ${error.message}`);
        process.exitCode = 1;
      }
    }
  }
}
