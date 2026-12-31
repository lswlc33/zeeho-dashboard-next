import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const source = name => readFileSync(new URL(`../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/${name}.kt`, import.meta.url), 'utf8');
const page = source('CouiMediaPages');
const transfer = source('CouiMediaTransfer');
const upload = source('CouiAudioUpload');
const audioUi = readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaAudio.kt', import.meta.url), 'utf8');

// The latest product requirements replace recording subpages with a local upload panel.
assert.doesNotMatch(page, /RECORD_AUDIO|recordRequestIdentity|CouiAudioClip\.Recorder/);
assert.match(page, /onOpenSoundApplyLocal/);
assert.match(page, /onOpenSoundApply\(audio.id, code\)/);
assert.match(page, /myAudioRows = audioRows.filter \{ it.id != "0" \}/);
assert.match(transfer, /private const val MAX_EDIT_BYTES = 10 \* 1024 \* 1024L/);
assert.match(upload, /fun pick\(context: Context, uri: Uri, maxBytes: Int = MAX_BYTES\)/);
assert.match(page, /CouiAudioUpload.pick\(context, uri, 10 \* 1024 \* 1024\)/);
assert.match(page, /audioPick\?\.bytes\?\.size \?: Int.MAX_VALUE\) <= CouiAudioUpload.MAX_BYTES/);
assert.match(upload, /require\(picked.bytes.size in 1\.\.MAX_BYTES\)/);
assert.match(audioUi, /selected=options\[slot\.toString\(\)\]\?\.firstOrNull[\s\S]*?options\.values\.asSequence\(\)\.flatten\(\)\.firstOrNull[\s\S]*?rows\(\"custom_audio_list\"\)\.firstOrNull/, 'Apply page resolves selected audio from slot, other slots, then owned sounds');
console.log('PASS custom audio: local panel, slot navigation, no recording/default in owned sounds, edit/upload size boundaries');
