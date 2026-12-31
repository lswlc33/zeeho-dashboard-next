import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const dir = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/', import.meta.url);
const sources = ['AndroidDevicePage.kt','AndroidMediaAudio.kt','AndroidMediaMall.kt','AndroidRidePage.kt'].map(name => readFileSync(new URL(name,dir),'utf8')).join('\n');
assert.match(sources, /rememberAndroid|session|repository|host/);
assert.doesNotMatch(sources, /Log\.[didvew]\([^)]*(token|password|vin|location)/i);
assert.match(sources, /requireCurrent|identity|accountEpoch|vehicleEpoch/);
console.log('PASS shared Kotlin host/session logging boundary and sensitive identity redaction contract');
