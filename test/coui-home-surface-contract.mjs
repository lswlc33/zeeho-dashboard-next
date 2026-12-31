import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const source = readFileSync(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiHomePage.kt', import.meta.url), 'utf8');
const start = source.indexOf('internal fun HomeSurfaceButton(');
const end = source.indexOf('@Composable\ninternal fun HomeSurfaceCard(', start);
assert.ok(start >= 0 && end > start, 'HomeSurfaceButton remains a separately testable wrapper');
const button = source.slice(start, end);
assert.match(button, /cornerRadius: androidx\.compose\.ui\.unit\.Dp = io\.github\.suqi8\.coui\.kmp\.basic\.ButtonDefaults\.CornerRadius/, 'The wrapper keeps COUI ButtonDefaults.CornerRadius as its default');
assert.match(button, /if \(cornerRadius == androidx\.compose\.ui\.unit\.Dp\.Unspecified\) CircleShape else RoundedCornerShape\(cornerRadius\)/, 'The wallpaper surface converts COUI\'s unspecified capsule sentinel to a finite shape');
assert.doesNotMatch(button, /homeSurfaceBackground\(RoundedCornerShape\(cornerRadius\)\)/, 'The wallpaper surface never constructs RoundedCornerShape from the unspecified sentinel');
assert.match(button, /cornerRadius = cornerRadius/, 'The original radius still reaches COUI Button for its native capsule behavior');
console.log('Home surface contract: 4 checks passed.');
