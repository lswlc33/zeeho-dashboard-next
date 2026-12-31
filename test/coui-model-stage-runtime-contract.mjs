// Executes the production inline viewer script with a synthetic DOM; no WebGL/device acceptance.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
const source = readFileSync(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiVehicleModelPageStage.kt', import.meta.url), 'utf8');
assert.match(source, /val ownedDragModifier = if \(use3d\)/,
  'Only a shown 3D model takes over drag gestures');
assert.match(source, /awaitPointerEvent\(PointerEventPass\.Main\)\.changes\.forEach \{ it\.consume\(\) \}/,
  'The stage consumes in the Main pass: the viewer rotated first, page scroll and pager see it consumed');
const script = source.split('<script>')[1].split('</script>')[0]
  .replaceAll('$BRIDGE_NAME', 'ZeehoModel').replaceAll('$BASE_URL', 'https://coui-vehicle-art.local/')
  .replaceAll('$src', 'https://models.example.org/synthetic.glb');
function run(options = {}) {
  const events = [], timers = [], elements = [];
  class Viewer {
    constructor() { if (options.constructThrows) throw Error('synthetic constructor'); this.style = {}; this.listeners = {}; elements.push(this); }
    setAttribute() {} addEventListener(name, callback) { this.listeners[name] = callback; }
    emit(name, detail = {}) { this.listeners[name]?.({ detail }); }
  }
  const document = { documentElement: { clientWidth: 360, clientHeight: 208 }, body: { appendChild() {} },
    createElement(name) { return name === 'canvas' ? { getContext() { return {}; } } : new Viewer(); } };
  const window = { WebGLRenderingContext: class {}, customElements: { get() { return Viewer; } },
    ZeehoModel: { state(value) { events.push(value); } }, addEventListener() {} };
  vm.runInNewContext(script, { window, document, setTimeout(callback, ms) { timers.push({ callback, ms }); }, clearTimeout() {} });
  if (!options.noBoot) window.__zeehoBoot();
  return { events, timers, elements, window };
}
const progressing = run();
progressing.elements[0].emit('progress', { totalProgress: .996 });
assert.equal(progressing.events.at(-1), 'progress:99', '99.6% download must never announce completion');
const silent = run({ noBoot: true });
assert.ok(silent.timers.some(timer => timer.ms === 180000), 'deadline must exist before script boot');
silent.timers.find(timer => timer.ms === 180000).callback();
assert.equal(silent.events.at(-1), 'error:timeout');
silent.window.__zeehoBoot();
assert.equal(silent.elements.length, 0, 'late script boot cannot create a viewer after timeout');
const timedOut = run();
timedOut.timers.find(timer => timer.ms === 180000).callback();
timedOut.elements[0].emit('load');
timedOut.elements[0].emit('error', { type: 'late' });
assert.deepEqual(timedOut.events.slice(-1), ['error:timeout'], 'late load/error cannot replace timeout');
const loaded = run();
loaded.elements[0].emit('load');
loaded.elements[0].emit('error', { type: 'late' });
loaded.elements[0].emit('progress', { totalProgress: 1 });
loaded.timers.find(timer => timer.ms === 180000).callback();
assert.deepEqual(loaded.events.slice(-1), ['ready'], 'ready remains the first terminal event');
const broken = run({ constructThrows: true });
assert.equal(broken.events.at(-1), 'renderer', 'constructor exception produces a terminal failure');
broken.timers.find(timer => timer.ms === 180000).callback();
assert.deepEqual(broken.events.slice(-1), ['renderer'], 'timeout cannot replace constructor failure');
console.log('PASS production viewer progress, early deadline, constructor failure and immutable terminal ordering');
