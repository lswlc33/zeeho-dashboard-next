// Source regression for the two errors reported by compileKotlinIosArm64.
// This does not replace an actual Xcode / Kotlin Native build.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const root = new URL('../', import.meta.url);
const track = readFileSync(new URL('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/RideTrackPolicy.kt', root), 'utf8');
const ios = readFileSync(new URL('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosAppPlatform.kt', root), 'utf8');
assert.doesNotMatch(track, /\bsortedSetOf\b/);
assert.match(track, /val indices = mutableSetOf\(0, samples.lastIndex\)/);
assert.match(track, /for \(index in indices.sorted\(\)\)/);
assert.match(ios, /^import kotlinx\.cinterop\.value$/m);
assert.match(ios, /val moved = alloc<size_tVar>\(\)/);
assert.match(ios, /moved\.value/);
console.log('PASS native compile regression: common ordered geometry and imported size_t value; source only');
