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
const settingsPreview = read('vehicle/settings/CouiVehicleSettingPreview.kt');
const previewStrings = locale => readFileSync(join('app-shell/webnext/src/main/res', locale, 'strings_coui_preview.xml'), 'utf8');
assert.match(repo, /accountsLoaded = true/);
assert.doesNotMatch(repo, /CouiFirstRunPreview/);
assert.doesNotMatch(model, /NativeStore|CouiRepository|CouiAccount\(/);
assert.match(model, /basicMarquee\(iterations = Int.MAX_VALUE\)/);
assert.match(model, /put\("chargeState", 1\)/);
assert.match(read('CouiHomePage.kt'), /val preview = rememberCouiFirstRunPreview\(state\)/);
// Loaded sample modes or a confirmed empty vehicle list return before live settings initialize.
assert.match(vehiclePage, /val state by repository\.state\.collectAsState\(\)\s*if\s*\(CouiVehicleSettingPreview\.required\(\s*state\.previewMode != CouiPreviewMode\.None,\s*state\.accountsLoaded,\s*state\.noVehicleConfirmed,?\s*\)\)\s*\{\s*CouiReadOnlyVehicleSettings[^\n]*\s*return\s*\}/);
assert.match(settings, /CouiVehicleSettingPreview\.resolve\s*(?:\(|\{)/);
assert.match(settings, /pageModel\.groups\.forEach/);
assert.match(settings, /pageModel\.independent\.forEach/);
assert.match(settings, /BasicComponent\(title = stringResource\(definition\.title\), enabled = row\.enabled/);
assert.doesNotMatch(settings.slice(settings.indexOf('private fun PreviewSettingRow')), /onClick|onOpen|onValueChange/);
assert.doesNotMatch(settings, /onValueChange|CouiRepository|NativeStore|service\.execute|repository\.call/);
assert.doesNotMatch(settings, /state\.responses|VehicleSettingsSnapshot|CouiVehicleSettingResolver\.valueOf|sampleSettingValue/);
assert.match(settingsPreview, /CouiVehicleSettingCatalog\.visibleEntries/);
assert.doesNotMatch(settingsPreview, /android\.|androidx\.|org\.json|CouiState|responses|CouiRepository|NativeStore|VehicleSettingsSnapshot\(\s*[^)\s]/);
assert.match(settings, /spec\.key == "mediaBluetoothMusicChannel" -> stringResource\(R\.string\.coui_preview_setting_channel,\s*setting\.raw\)/);
assert.match(previewStrings('values'), /<string name="coui_preview_setting_channel">通道 %1\$s<\/string>/);
assert.match(previewStrings('values-en'), /<string name="coui_preview_setting_channel">Channel %1\$s<\/string>/);
console.log('Preview wiring: 19 contracts passed');
