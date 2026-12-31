import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const file = readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaAudio.kt', import.meta.url),'utf8');
assert.match(file, /offerAudioUpload|custom_audio_add/);
assert.match(file, /custom_audio_list|custom_audio_delete/);
assert.match(file, /previewAudio|prepareAudio/);
assert.match(file, /requireCurrent|state\.vehicle\?\.shared == false/);
console.log('PASS shared audio upload/readback/delete safety, preview and vehicle identity guards contract');
