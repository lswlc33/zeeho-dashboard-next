// Static source wiring only: no real account, Compose runtime, device, or network is exercised.
// --baseline reads the original Git HEAD blob without changing any production file.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const relative = 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSocialSheet.kt';
assert.ok(process.argv.slice(2).every(arg => arg === '--baseline'), 'Only --baseline is supported');
const baseline = process.argv.includes('--baseline');
const source = (baseline
    ? execFileSync('git', ['show', 'HEAD:' + relative], { cwd: root, encoding: 'utf8', maxBuffer: 1024 * 1024 })
    : readFileSync(join(root, relative), 'utf8')).replace(/\r\n?/g, '\n');
const checks = [];
const check = (name, run) => checks.push({ name, run });
// Mask comments and strings while preserving offsets, so braces in UI labels do not delimit code.
const codeOnly = text => text.replace(/"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\/\/[^\n]*|\/\*[\s\S]*?\*\//g,
    match => match.replace(/[^\n]/g, ' '));
const escape = text => text.replace(/[.*+?^$()|[\]{}\\]/g, '\\$&');
function closing(code, start, open, close) {
    assert.equal(code[start], open, 'Opening delimiter must exist');
    let depth = 0;
    for (let index = start; index < code.length; index++) {
        if (code[index] === open) depth++;
        if (code[index] === close && --depth === 0) return index;
    }
    assert.fail('Unclosed ' + open + ' at ' + start);
}
function calls(text, name) {
    const code = codeOnly(text);
    const pattern = new RegExp('\\b' + escape(name) + '\\s*(?=[({])', 'g');
    return [...code.matchAll(pattern)].filter(match => !/\bfun\s+$/.test(code.slice(0, match.index))).map(match => {
        const start = match.index;
        let at = start + match[0].length;
        let args = '';
        if (code[at] === '(') {
            const end = closing(code, at, '(', ')');
            args = text.slice(at + 1, end);
            at = end + 1;
        }
        while (/\s/.test(code[at] ?? '') && at < code.length) at++;
        let body = '';
        if (code[at] === '{') {
            const end = closing(code, at, '{', '}');
            body = text.slice(at + 1, end);
            at = end + 1;
        }
        return { start, end: at, args, body, text: text.slice(start, at) };
    });
}
function fn(name) {
    const code = codeOnly(source);
    const match = new RegExp('\\bfun\\s+' + escape(name) + '\\s*\\(').exec(code);
    assert.ok(match, 'Missing function ' + name);
    const open = code.indexOf('(', match.index);
    const afterArgs = closing(code, open, '(', ')') + 1;
    const boundary = /[={]/.exec(code.slice(afterArgs));
    assert.ok(boundary, 'Missing body for ' + name);
    const start = afterArgs + boundary.index;
    const nextDeclaration = /\n(?=\s*(?:@Composable|(?:private|internal|suspend|fun|data|class|object)\b))/.exec(code.slice(start + 1));
    const end = code[start] === '{' ? closing(code, start, '{', '}')
        : nextDeclaration ? start + 1 + nextDeclaration.index : source.length;
    return { signature: source.slice(match.index, start), body: source.slice(start + 1, end), start: match.index };
}
function argsOf(text) {
    const code = codeOnly(text);
    const parts = [];
    let depth = 0;
    let start = 0;
    for (let index = 0; index < code.length; index++) {
        if ('([{'.includes(code[index])) depth++;
        if (')]}'.includes(code[index])) depth--;
        if (code[index] === ',' && depth === 0) { parts.push(text.slice(start, index).trim()); start = index + 1; }
    }
    return [...parts, text.slice(start).trim()].filter(Boolean);
}
const main = fn('CouiSocialSheet');
const identityKeys = text => /\b(?:accountId|currentAccountId)\b/.test(text) && /\baccountEpoch\b/.test(text) && /\bkind\b/.test(text);
const currentCall = text => /\b(?:\w*(?:[Cc]urrent|[Gg]uard)\w*)\s*\(/.test(text);

check('mutable social state is keyed by account ID, epoch, and kind', () => {
    const states = calls(main.body, 'remember').filter(call => /\bmutable(?:Int)?StateOf\b/.test(codeOnly(call.body)));
    // Sheet visibility is an animation lifetime, not account-owned data.
    const owned = states.filter(call => !/\bsheetShown\s+by\s*$/.test(main.body.slice(0, call.start)));
    assert.ok(owned.length >= 10, 'Expected existing feed, pagination, confirmation, and preview state');
    for (const call of owned) assert.ok(identityKeys(codeOnly(call.args)), 'Account-owned remember lacks ID/epoch/kind: ' + call.args.trim());
});
check('initial effect has immutable session keys and the live identity predicate', () => {
    const effects = calls(main.body, 'LaunchedEffect').filter(call => calls(call.body, 'socialLoad').length);
    assert.ok(effects.length, 'Initial social load must be effect-owned');
    for (const effect of effects) {
        assert.ok(identityKeys(codeOnly(effect.args)), 'Initial effect lacks ID/epoch/kind keys');
        assert.match(codeOnly(effect.args), /\brefresh\b/, 'Refreshing must replace the initial effect');
    }
    const code = codeOnly(main.body);
    assert.match(code, /socialSessionMatches\s*\(\s*repository\.state\.value\s*,\s*accountId\s*,\s*accountEpoch\s*\)/);
    const matches = codeOnly(fn('socialSessionMatches').body);
    assert.match(matches, /state\.(?:currentAccountId|account\??\.id)\s*==\s*accountId|accountId\s*==\s*state\.(?:currentAccountId|account\??\.id)/);
    assert.match(matches, /state\.accountEpoch\s*==\s*accountEpoch|accountEpoch\s*==\s*state\.accountEpoch/);
    assert.match(matches, /&&/, 'ID and epoch checks must both hold');
    const predicate = /\bval\s+isCurrent(?:\s*:\s*\(\)\s*->\s*Boolean)?\s*=\s*\{/.exec(code);
    assert.ok(predicate, 'The live predicate must have an explicit lambda boundary');
    const begin = code.indexOf('{', predicate.index);
    const body = code.slice(begin + 1, closing(code, begin, '{', '}'));
    assert.match(body, /\bsheetShown\b/, 'Dismissed sheets must reject stale work');
    assert.match(body, /\brefresh\b/, 'Superseded refreshes must reject stale work');
    assert.match(body, /socialSessionMatches\s*\(/);
});
check('both initial load and pagination pass an explicit identity predicate', () => {
    const loads = calls(main.body, 'socialLoad');
    assert.ok(loads.length >= 2, 'Both initial and subsequent pages must use socialLoad');
    for (const call of loads) assert.ok(argsOf(call.args).length >= 5, 'socialLoad call omitted its identity guard');
});
check('every repository call in socialLoad forwards the supplied guard', () => {
    const load = fn('socialLoad');
    const guard = /\b(\w+)\s*:\s*\(\s*\)\s*->\s*Boolean/.exec(load.signature)?.[1];
    assert.ok(guard, 'socialLoad must accept a required identity predicate');
    assert.doesNotMatch(load.signature, /\(\s*\)\s*->\s*Boolean\s*=\s*\{/);
    const requests = calls(load.body, 'repository.call');
    assert.ok(requests.length >= 6, 'Expected all existing social endpoints to remain covered');
    for (const request of requests) {
        assert.match(codeOnly(request.args), /\bisCurrent\s*=/, 'Missing repository identity guard: ' + request.args);
        assert.match(codeOnly(request.args), new RegExp('\\b' + escape(guard) + '\\b'), 'Repository must forward the load guard');
    }
});
check('each load/delete coroutine rethrows cancellation', () => {
    const scopes = [...calls(main.body, 'LaunchedEffect'), ...calls(main.body, 'launch')]
        .filter(call => calls(call.body, 'socialLoad').length || calls(call.body, 'repository.call').some(request => /"post_delete"/.test(request.args)));
    assert.ok(scopes.length >= 3, 'Expected initial load, pagination, and delete scopes');
    for (const scope of scopes) {
        const code = codeOnly(scope.body);
        const catches = [...code.matchAll(/catch\s*\(\s*(\w+)\s*:\s*(?:kotlinx\.coroutines\.)?CancellationException\s*\)\s*\{\s*throw\s+(\w+)\b/g)];
        assert.ok(catches.some(match => match[1] === match[2]), 'A social request scope swallows cancellation');
    }
});
check('pagination is disabled while busy or outside the captured identity', () => {
    const buttons = calls(main.body, 'SmallSecondaryButton').filter(call => /cp_load_more/.test(call.args));
    assert.equal(buttons.length, 1, 'Expected a single pagination button');
    const enabled = argsOf(buttons[0].args).find(arg => /^enabled\s*=/.test(arg));
    assert.ok(enabled, 'Pagination needs native disabled semantics');
    assert.match(enabled, /!\s*loadingMore/);
    assert.ok(currentCall(enabled), 'Disabled state must include the live identity predicate');
    assert.match(buttons[0].args, /if\s*\(/, 'Callback must also check its preconditions');
});
check('confirmed post_delete uses the repository guard and stale-result check', () => {
    const requests = calls(main.body, 'repository.call').filter(call => /"post_delete"/.test(call.args));
    assert.equal(requests.length, 1, 'Deletion must use its existing post_delete endpoint');
    assert.match(codeOnly(requests[0].args), /\bisCurrent\s*=/);
    const confirmation = calls(main.body, 'DialogButtonBarAction').find(call => call.text.includes('cp_post_delete_confirm'));
    assert.ok(confirmation?.body.includes('post_delete'), 'Delete request must remain inside the confirmation action');
    assert.ok(currentCall(main.body.slice(requests[0].end, requests[0].end + 500)), 'Delete reply needs a live identity check before updating UI');
});
check('feed is one flat LazyColumn with keyed row items and COUI row positions', () => {
    const lists = calls(source, 'LazyColumn');
    assert.equal(lists.length, 1, 'Feed must have exactly one vertical lazy list');
    const rows = [...calls(lists[0].body, 'items'), ...calls(lists[0].body, 'itemsIndexed')];
    assert.ok(rows.some(call => /\bkey\s*=/.test(codeOnly(call.args))), 'Rows need native lazy-item keys');
    assert.doesNotMatch(lists[0].text, /\.hashCode\s*\(/, 'JSON hashes are not stable unique row identities');
    assert.doesNotMatch(codeOnly(lists[0].text), /\b(?:verticalScroll|rememberScrollState|CardListGroup)\s*\(/);
    const code = codeOnly(source);
    assert.match(code, /LocalCardListPosition\s+provides/);
    assert.match(code, /cardListPositionOf\s*\(/);
    for (const column of calls(source, 'Column').filter(call => call.start < lists[0].start && call.end > lists[0].end)) {
        assert.doesNotMatch(codeOnly(column.args), /\bverticalScroll\s*\(/, 'A scrollable Column cannot contain the feed');
    }
});
check('delayed feed provider uses one immutable row snapshot for keys, items and count', () => {
    const list = calls(main.body, 'LazyColumn')[0];
    const before = codeOnly(main.body.slice(0, list.start));
    assert.match(before, /val\s+feedRows\s*=\s*rows\b/, 'Capture state before the delayed LazyListScope builder');
    assert.match(before, /remember\s*\(\s*feedRows\s*,\s*rowKeys\s*\)\s*\{\s*rowKeys\.keysFor\(feedRows\)/);
    const items = calls(list.body, 'itemsIndexed');
    assert.ok(items.some(call => /^\s*feedRows\s*,/.test(call.args)), 'Items and keys must come from the same snapshot');
    assert.match(codeOnly(list.body), /feedRows\.isEmpty\(\)/);
    assert.match(codeOnly(list.body), /SocialFeedRow\(index,\s*feedRows\.size\)/);
    assert.doesNotMatch(codeOnly(list.body), /\brows\.(?:isEmpty|size)\b|itemsIndexed\(rows\b/);
});
check('feed notes and pagination are inside lazy item boundaries', () => {
    const list = calls(source, 'LazyColumn')[0];
    assert.ok(list, 'Missing feed lazy list');
    for (const marker of ['moreNote', 'deleteNote', 'cp_load_more', 'cp_end_of_list']) {
        assert.ok(list.body.includes(marker), 'Lazy feed omitted its ' + marker + ' footer');
    }
    const items = calls(list.body, 'item');
    for (const marker of ['moreNote', 'deleteNote', 'cp_load_more']) {
        assert.ok(items.some(item => item.body.includes(marker)), marker + ' must be rendered in a native lazy item');
    }
});
check('72dp thumbnails use independently keyed horizontal lazy items', () => {
    const post = fn('PostRow');
    const rows = calls(post.body, 'LazyRow');
    assert.equal(rows.length, 1, 'Pictures need a horizontal lazy list');
    assert.match(rows[0].args, /\.height\s*\(\s*72\.dp\s*\)/);
    const items = [...calls(rows[0].body, 'items'), ...calls(rows[0].body, 'itemsIndexed')];
    assert.ok(items.some(item => /\bkey\s*=/.test(item.args) && item.body.includes('PostThumb')));
    assert.doesNotMatch(codeOnly(post.body), /horizontalScroll\s*\(/);
    assert.match(fn('PostThumb').body, /\.size\s*\(\s*72\.dp\s*\)/);
});
check('thumbnail action exposes a button role, localized action label and description', () => {
    const thumb = fn('PostThumb');
    const actions = [...calls(thumb.body, 'combinedClickable'), ...calls(thumb.body, 'clickable')];
    assert.ok(actions.some(call => /role\s*=\s*Role\.Button/.test(call.args) && /onClickLabel\s*=/.test(call.args)), 'Thumbnail needs an accessible button action');
    assert.match(codeOnly(thumb.body), /contentDescription\s*=\s*(?!null\b)\w+/);
    const resources = [...(fn('PostRow').body + thumb.body).matchAll(/R\.string\.(\w*(?:image|preview)\w*)/g)].map(match => match[1]);
    assert.ok(resources.length, 'Image action must be backed by string resources');
    const locale = name => {
        const directory = join(root, 'app-shell/webnext/src/main/res', name);
        return readdirSync(directory).filter(file => file.endsWith('.xml')).flatMap(file =>
            [...readFileSync(join(directory, file), 'utf8').matchAll(/<string\b[^>]*\bname="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)]
                .map(match => [match[1], match[2]]));
    };
    const chinese = new Map(locale('values'));
    const english = new Map(locale('values-en'));
    for (const key of new Set(resources)) {
        assert.ok(chinese.get(key)?.trim(), 'Missing default image label: ' + key);
        assert.ok(english.get(key)?.trim(), 'Missing English image label: ' + key);
        const formats = value => [...value.matchAll(/%(?:\d+\$)?[dsf]/g)].map(match => match[0]).sort();
        assert.deepEqual(formats(chinese.get(key)), formats(english.get(key)), 'Bilingual placeholder mismatch: ' + key);
    }
});
check('social sheet gives feed kinds finite non-scroll content and keeps static sheets scrolling', () => {
    const sheet = fn('SocialBottomSheet');
    const native = calls(sheet.body, 'CouiBottomSheet');
    assert.equal(native.length, 1, 'Expected the shared lifecycle-preserving bottom-sheet wrapper');
    assert.match(native[0].args, /\bheightFraction\s*=/);
    const scroll = /\bscrollContent\s*=\s*!\s*(\w+)/.exec(native[0].args)?.[1];
    assert.ok(scroll, 'Scroll mode must be selected by a fixed feed-kind flag');
    const definition = new RegExp('\\bval\\s+' + escape(scroll) + '\\s*=[\\s\\S]*?(?=\\n\\s*(?:val|var|CouiBottomSheet)\\b|$)').exec(sheet.body)?.[0];
    assert.ok(definition, 'Feed-kind scroll flag must be derived in the wrapper');
    for (const kind of ['integral', 'posts', 'likes', 'fans', 'follows']) assert.ok(definition.includes('"' + kind + '"'), 'Missing lazy kind: ' + kind);
    assert.doesNotMatch(definition, /"(?:signin|green)"/);
    assert.doesNotMatch(definition, /\b(?:loading|rows|more)\b/, 'Scroll mode cannot change during loading or pagination');
    assert.match(native[0].args, /heightFraction\s*=\s*if\s*\(/);
    assert.match(native[0].args, /onDismissFinished\s*=\s*onDismissFinished/);
    assert.match(native[0].args, /content\s*=\s*content/);
    assert.match(main.body, /kind\s*==\s*"signin"\s*->\s*SigninSection/);
    assert.match(main.body, /kind\s*==\s*"green"\s*->\s*GreenSection/);
});

let failures = 0;
for (const { name, run } of checks) {
    try { run(); } catch (error) { failures++; console.error('FAIL: ' + name + '\n  ' + error.message.split('\n')[0]); }
}
if (failures) {
    console.error('FAIL: ' + failures + '/' + checks.length + ' social lazy/session static groups (' + (baseline ? 'Git HEAD baseline' : 'working tree') + ').');
    process.exitCode = 1;
} else {
    console.log('PASS: ' + checks.length + ' social lazy/session static groups (Compose runtime, account and device behavior not exercised).');
}
