#!/usr/bin/env node
// Offline checks only: standard-library Node; no Gradle, browser, network or account data.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { createRequire } from 'node:module';
import vm from 'node:vm';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const assets = path.join(root, 'app-shell/webnext/src/main/assets');
const manifestPath = path.join(assets, 'third-party-notices/vehicle-viewer-assets.json');
const sha = bytes => createHash('sha256').update(bytes).digest('hex');
const manifest = JSON.parse(readFileSync(manifestPath, 'utf8'));
assert.equal(manifest.schema, 1);
assert.equal(manifest.runtimeVersion, '4.0.0');
const expected = [
  'vehicle-viewer/model-viewer-umd.min.js',
  'vehicle-viewer/draco/1.5.6/draco_decoder.js',
  'vehicle-viewer/draco/1.5.6/draco_wasm_wrapper.js',
  'vehicle-viewer/draco/1.5.6/draco_decoder.wasm',
  'vehicle-viewer/basis/2021-04-15-ba1c3e4/basis_transcoder.js',
  'vehicle-viewer/basis/2021-04-15-ba1c3e4/basis_transcoder.wasm',
  'vehicle-viewer/meshopt/0.18.1/meshopt_decoder.js',
].sort();
assert.deepEqual(manifest.resources.map(r => r.path).sort(), expected);
function filesAt(folder, prefix = '') {
  return readdirSync(folder, { withFileTypes: true }).flatMap(e => e.isDirectory()
    ? filesAt(path.join(folder, e.name), prefix + e.name + '/') : [prefix + e.name]);
}
assert.deepEqual(filesAt(path.join(assets, 'vehicle-viewer')).map(p => 'vehicle-viewer/' + p).sort(), expected);
const retained = new Map();
for (const record of [...manifest.resources, ...manifest.documents]) {
  assert.ok(record.path.startsWith('vehicle-viewer/') || record.path.startsWith('third-party-notices/vehicle-viewer/'));
  assert.ok([...record.path].every(c => 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_./-'.includes(c)));
  assert.ok(!record.path.split('/').includes('..'));
  const bytes = readFileSync(path.join(assets, record.path));
  assert.equal(bytes.length, record.bytes, record.path + ' bytes');
  assert.equal(sha(bytes), record.sha256, record.path + ' SHA-256');
  retained.set(record.path, bytes);
  if (record.path.endsWith('.wasm')) assert.ok(WebAssembly.validate(bytes), record.path + ' WebAssembly.validate');
  if (record.path.endsWith('.js')) new vm.Script(bytes.toString('utf8'), { filename: record.path });
}
for (const component of manifest.components) {
  assert.ok(component.licenseExpression && component.upstream && component.version);
  assert.ok(component.documentPaths.length > 0, component.id + ' missing license');
  for (const p of component.documentPaths) assert.ok(retained.has(p), component.id + ' missing ' + p);
}
const umd = retained.get('vehicle-viewer/model-viewer-umd.min.js').toString('utf8');
assert.equal(sha(Buffer.from(umd)), 'b976392eabff7e3a3e57601cb5eefdfde9ba568ce480e485506d7aba84e93e2f');
assert.ok(umd.slice(0, 300).includes('define(["exports"]'));
for (const property of ['dracoDecoderLocation', 'ktx2TranscoderLocation', 'meshoptDecoderLocation']) assert.ok(umd.includes(property));
for (const location of ['draco/versioned/decoders/1.5.6/', 'basis-universal/versioned/2021-04-15-ba1c3e4/']) assert.ok(umd.includes(location));
assert.ok(umd.includes('customElements.define("model-viewer"'));
function commonJs(relative, options = {}) {
  const filename = path.join(assets, relative);
  const module = { exports: {} };
  const context = vm.createContext({
    module, exports: module.exports, require: createRequire(filename), __filename: filename, __dirname: path.dirname(filename),
    process, Buffer, console, WebAssembly, TextEncoder, TextDecoder, performance, setTimeout, clearTimeout, fetch: noNetwork, ...options,
  });
  new vm.Script(readFileSync(filename, 'utf8'), { filename: relative }).runInContext(context, { timeout: 10000 });
  return (typeof context.module.exports === 'function' || Object.keys(context.module.exports).length) ? context.module.exports : context.DracoDecoderModule;
}
function noNetwork() { throw Error('Decoder attempted unexpected network IO'); }
function localName(name) { return name; }
async function decoderSmoke() {
  const dracoBase = 'vehicle-viewer/draco/1.5.6/';
  const draco = await commonJs(dracoBase + 'draco_wasm_wrapper.js')({
    wasmBinary: retained.get(dracoBase + 'draco_decoder.wasm'), locateFile: localName,
  });
  const decoder = new draco.Decoder(); const buffer = new draco.DecoderBuffer();
  assert.equal(typeof decoder.DecodeBufferToMesh, 'function'); draco.destroy(decoder); draco.destroy(buffer);
  console.log('PASS Draco 1.5.6 WASM initialized with local bytes');
  const fallback = await commonJs(dracoBase + 'draco_decoder.js', { WebAssembly: undefined })({ locateFile: localName });
  const fallbackDecoder = new fallback.Decoder(); assert.equal(typeof fallbackDecoder.DecodeBufferToMesh, 'function');
  fallback.destroy(fallbackDecoder);
  console.log('PASS Draco 1.5.6 JavaScript fallback initialized');
  const basisBase = 'vehicle-viewer/basis/2021-04-15-ba1c3e4/';
  const basis = await commonJs(basisBase + 'basis_transcoder.js')({
    wasmBinary: retained.get(basisBase + 'basis_transcoder.wasm'), locateFile: localName,
  });
  basis.initializeBasis(); assert.equal(typeof basis.KTX2File, 'function');
  const ktx2 = new basis.KTX2File(new Uint8Array(0)); assert.equal(typeof ktx2.startTranscoding, 'function'); ktx2.close(); ktx2.delete();
  console.log('PASS Basis 2021-04-15-ba1c3e4 local WASM initialized and KTX2 API constructed');
  // Synthetic index vector from official meshoptimizer 0.18.1 meshopt_decoder.test.js (MIT).
  const meshopt = commonJs('vehicle-viewer/meshopt/0.18.1/meshopt_decoder.js');
  await meshopt.ready; assert.equal(meshopt.supported, true);
  const encoded = new Uint8Array([0xe0, 0xf0, 0x10, 0xfe, 0xff, 0xf0, 0x0c, 0xff, 0x02, 0x02, 0x02, 0x00, 0x76, 0x87, 0x56, 0x67, 0x78, 0xa9, 0x86, 0x65, 0x89, 0x68, 0x98, 0x01, 0x69, 0x00, 0x00]);
  const decoded = new Uint16Array(12); meshopt.decodeGltfBuffer(new Uint8Array(decoded.buffer), 12, 2, encoded, 'TRIANGLES');
  assert.deepEqual(decoded, new Uint16Array([0, 1, 2, 2, 1, 3, 4, 6, 5, 7, 8, 9]));
  console.log('PASS Meshopt 0.18.1 local embedded WASM decoded official synthetic index vector');
}
console.log(`PASS ${manifest.resources.length} runtime files and ${manifest.documents.length} original license/notice documents: size, SHA-256, classic-JS syntax, WASM validation`);
if (!process.argv.includes('--static-only')) await decoderSmoke();
console.log('Vehicle viewer assets verified offline; no WebView/WebGL/device/vehicle acceptance claimed.');
