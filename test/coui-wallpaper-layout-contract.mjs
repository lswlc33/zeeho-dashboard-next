import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const root = new URL('../app-shell/webnext/src/main/', import.meta.url);
const cloud = readFileSync(new URL('java/io/github/lswlc33/zeehowebnext/CouiWallpaperCloudEditor.kt', root), 'utf8');
const strings = (locale) => readFileSync(new URL('res/' + locale + '/strings_coui_wallpaper.xml', root), 'utf8');
const zh = strings('values');
const en = strings('values-en');
const uiStart = cloud.indexOf('internal fun WallpaperCloudEditorLayout(');
const previewStart = cloud.indexOf('private fun WallpaperCloudEditorPreview(');
assert.ok(uiStart > 0 && previewStart > uiStart, 'Production exposes the complete editor layout for isolated verification');
const ui = cloud.slice(uiStart, previewStart);
const preview = cloud.slice(previewStart);
let checks = 1;
function verify(text, pattern, message) { assert.match(text, pattern, message); checks++; }
function reject(text, pattern, message) { assert.doesNotMatch(text, pattern, message); checks++; }
const value = (xml, name) => xml.split('<string name="' + name + '">')[1]?.split('</string>')[0];

verify(cloud.slice(0, uiStart), /WallpaperCloudEditorLayout\([\s\S]*onSubmit = \{ if \(editable\(\) && attempted != key\(\)\) pending = snapshot\(\) \}/,
    'Production passes its guarded confirmation snapshot to the complete layout');
verify(ui, /CouiPageScaffold\([\s\S]*bottomBar = \{[\s\S]*WallpaperCloudEditorPreview\(canvas, main.image, speed.image, shortWindow\)/,
    'The preview is a Scaffold bottom bar and uses the same edited image objects');
reject(ui, /item\("preview"\)/, 'The preview cannot scroll away as a lazy item');
verify(ui, /modifier = modifier.imePadding\(\)/, 'The editor is inset above an open keyboard');
verify(preview, /navigationBarsPadding\(\)/, 'The fixed preview clears the system navigation area');
verify(preview, /minOf\(maxWidth - 32.dp, maxHeight \* 0.32f/, 'The preview shrinks with the usable height on compact windows');
verify(ui, /BoxWithConstraints\(modifier = modifier.imePadding\(\)\)[\s\S]*val shortWindow = maxHeight < 220.dp/, 'Compact mode uses actual height after keyboard insets');
verify(ui, /topBarContainer = \{ bar -> if \(!shortWindow\) bar\(\) \}/, 'Extremely short windows reserve room for the focused form instead of the title');
verify(preview, /if \(compact\)[\s\S]*24.dp \* \(canvas.width/, 'Compact mode retains an aspect-correct fixed thumbnail');
verify(ui, /contentPadding = page.contentPadding/, 'Scrollable settings reserve the fixed bottom bar and top bar');
verify(ui, /rememberCOUIFlingBehavior\(\)/, 'The new scrolling container retains COUI scrolling');
const order = ['name', 'main', 'speed', 'align', 'submit'].map(key => ui.indexOf('item("' + key + '")'));
assert.ok(order.every((position, index) => position >= 0 && (!index || position > order[index - 1])), 'Settings and final submission retain their intended order'); checks++;
const submit = ui.slice(ui.indexOf('item("submit")'), ui.indexOf('VerticalScrollBar'));
reject(submit, /WallpaperEditorCard|CardListGroup/, 'Submission is visibly outside the settings cards');
verify(submit, /LoadingButton\([\s\S]*isLoading = busy, enabled = submitEnabled, onClick = onSubmit/, 'Submission retains controlled busy and authorization gates');
reject(ui + preview, /repository|\.upload\(|\.call\(|RenderWallpaperLayer\(/, 'The screenshotable complete layout has no account, network or file-rendering side effects');
verify(ui, /overlays\(\)/, 'Confirmation remains in the page overlay scope');
verify(preview, /\.border\(0.5.dp, colors.divider, outline\)/, 'The fixed card uses a thin theme-colored outline');
verify(preview, /SquircleShape\(CardDefaults.CornerRadius, COUIRoundCorner.Normal.Weight\)/, 'The outline follows the native COUI card shape');
verify(preview, /WallpaperInstrumentPreview\(canvas, speed != null/, 'Layer preview preserves actual canvas and optional speed-card geometry');
verify(preview, /cw_preview_empty/, 'An unselected draft still has a fixed preview placeholder');
for (const [locale, xml, label] of [['Chinese', zh, '提交审核'], ['English', en, 'Submit for review']]) {
    assert.equal(value(xml, 'cw_upload_send'), label, locale + ' action names the review step'); checks++;
    for (const name of ['cw_preview_title', 'cw_preview_empty', 'cw_upload_confirm_title', 'cw_upload_confirm_body', 'cw_uploading']) {
        assert.ok(value(xml, name), locale + ' includes ' + name);
    }
    checks++;
}
assert.deepEqual(value(zh, 'cw_upload_confirm_body').match(/%[1-4]\$[sd]/g), value(en, 'cw_upload_confirm_body').match(/%[1-4]\$[sd]/g), 'Bilingual confirmation preserves name, dimensions and optional speed detail placeholders'); checks++;
verify(zh, /仅提交一次；结果未知时请刷新列表核对/, 'Review wording retains the single-send and unknown-result direction');
verify(en, /Only one request will be sent. If the result is unknown, refresh the list to check/, 'English retains the same submission safety direction');
console.log('Wallpaper layout contract: ' + checks + ' checks passed (static; emulator screenshots are separate).');
