import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const page = readFileSync(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMediaPages.kt', import.meta.url), 'utf8');
const transfer = readFileSync(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMediaTransfer.kt', import.meta.url), 'utf8');
const upload = readFileSync(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAudioUpload.kt', import.meta.url), 'utf8');

assert.match(page, /uploadStep = "source"/);
assert.match(page, /uploadStep = "record"/);
assert.match(page, /uploadStep = "editor"/);
assert.match(page, /"main" -> onBack\(\)/);
assert.match(page, /"source" -> \{ uploadStep = "main"; uploadOpen = false \}/);
assert.match(page, /"record" -> \{ recordRequestIdentity = null; recorder\?\.cancel\(\); recorder = null; recording = false; uploadStep = "source" \}/);
assert.match(page, /else -> uploadStep = "source"/);
assert.match(page, /if \(uploadStep == "main"\) item\(key = "audio_list"\)/);
assert.match(page, /if \(uploadStep == "main" && actions\.isNotEmpty\(\)\) item\(key = "actions"\)/);
assert.match(page, /audioRows\.forEach \{ audio ->\s*item\(key = audio\.id\)/);
assert.match(transfer, /private const val MAX_EDIT_BYTES = 10 \* 1024 \* 1024L/);
assert.match(upload, /fun pick\(context: Context, uri: Uri, maxBytes: Int = MAX_BYTES\)/);
assert.match(page, /audioPick\?\.bytes\?\.size \?: Int\.MAX_VALUE\) <= CouiAudioUpload\.MAX_BYTES/);
console.log('PASS custom audio routes: source, recording, editor, back navigation, grouped list and edit/upload size boundaries');
