import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const source = 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext';
const read = file => readFileSync(join(source, file), 'utf8');
const compiled = compileKotlinOffline({
  sources: [join(source, 'CouiPreviewPolicy.kt')],
  generated: { 'PreviewContract.kt': `
    package io.github.lswlc33.zeehowebnext
    fun main() {
        val none = CouiPreviewMode.None
        val first = CouiPreviewMode.FirstRun
        val official = CouiPreviewMode.OfficialVehicle
        val cases = listOf(
            Triple(false, 0, "") to none, // restoring or failed to load accounts
            Triple(true, 0, "") to first,
            Triple(true, 0, "MNC00000") to first, // stale VIN never creates an official session
            Triple(true, 1, "") to none, // saved account, even if auth/vehicle discovery fails
            Triple(true, 2, "") to none, // account selection is not required to suppress samples
            Triple(true, 1, "SYNTHETIC-CAR") to none,
            Triple(true, 1, "MNC00000") to official,
            Triple(true, 1, " mnc00000 ") to official,
            Triple(true, 1, "MNC000001") to none,
            Triple(false, 1, "MNC00000") to none,
        )
        cases.forEach { (args, expected) ->
            check(couiPreviewMode(args.first, args.second, args.third) == expected) { args }
        }
        println("First-run preview mode: \\u0024{cases.size} cases passed")
    }
  `.replace('\\u0024', '$') },
  mainClass: 'io.github.lswlc33.zeehowebnext.PreviewContractKt',
});
try { process.stdout.write(compiled.run()); } finally { compiled.dispose(); }

const repo = read('CouiRepository.kt');
const model = read('CouiFirstRunPreview.kt');
const settings = read('vehicle/settings/ui/CouiReadOnlyVehicleSettings.kt');
const vehiclePage = read('vehicle/settings/ui/CouiVehicleSettingsPage.kt');
assert.match(repo, /accountsLoaded = true/);
assert.doesNotMatch(repo, /CouiFirstRunPreview/);
assert.doesNotMatch(model, /NativeStore|CouiRepository|CouiAccount\(/);
assert.match(model, /basicMarquee\(iterations = Int.MAX_VALUE\)/);
assert.match(model, /put\("chargeState", 1\)/);
assert.match(read('CouiHomePage.kt'), /val preview = rememberCouiFirstRunPreview\(state\)/);
assert.match(read('vehicle/settings/ui/CouiVehicleSettingsPage.kt'), /state\.previewMode != CouiPreviewMode\.None/);
assert.match(settings, /CouiVehicleSettingCatalog\.visibleEntries/);
assert.doesNotMatch(settings, /onValueChange|CouiRepository|NativeStore|service\.execute|repository\.call/);
assert.match(vehiclePage, /if \(state.previewMode != CouiPreviewMode.None\) \{\s*CouiReadOnlyVehicleSettings[^\n]*\s*return/);
console.log('Preview wiring: 8 contracts passed');
