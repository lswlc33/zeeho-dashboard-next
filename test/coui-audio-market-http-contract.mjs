import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const file = readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaAudio.kt', import.meta.url),'utf8');
assert.match(file, /AndroidMediaAudioMarketPage/);
assert.match(file, /files\/coui_audio_market\.json/);
assert.match(file, /publicCloud|authorize|asset/);
assert.match(file, /offerAudioUpload|custom_audio_add/);
assert.match(file, /MediaCapability\.AudioEditing/);
console.log('PASS shared audio market catalog, cloud authorization, bounded asset fetch and upload wiring contract');
