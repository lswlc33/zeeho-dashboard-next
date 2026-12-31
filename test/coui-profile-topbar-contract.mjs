// Static source contract for the profile top-bar game deep link; no iOS runtime or device validation.
// Run from the repository root: node --test test/coui-profile-topbar-contract.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const common = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileTopBarIcon.kt';
const ios = 'app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/ui/IosProfileTopBarIconAction.kt';

test('the iOS avatar action uses the configured Star Rail iOS scheme before the web fallback', async () => {
  const [commonSource, iosSource] = await Promise.all([read(common), read(ios)]);
  assert.match(commonSource, /PROFILE_TOP_BAR_ICON_IOS_SCHEME: String = "starrailmihoyo:\/\/"/);
  assert.ok(iosSource.includes('NSURL(string = PROFILE_TOP_BAR_ICON_IOS_SCHEME)'),
    'iOS must construct the game URL from the dedicated scheme constant');
  assert.ok(!iosSource.includes('PROFILE_TOP_BAR_ICON_PACKAGE + \"://\"'),
    'The Android bundle id must not be used as an iOS URL scheme');
  const open = iosSource.indexOf('UIApplication.sharedApplication.openURL');
  const fallback = iosSource.indexOf('if (!opened) uriHandler.openUri(PROFILE_TOP_BAR_ICON_URL)');
  assert.ok(open >= 0 && fallback > open,
    'The web fallback remains after the game URL open completion');
});
