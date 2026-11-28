// Offline synthetic pointer policy and adapter wiring checks; no Gradle, device or network.
import assert from 'node:assert/strict';
import {mkdtempSync,readFileSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';

const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const home=readFileSync(path.join(source,'CouiHomePage.kt'),'utf8');
const stage=readFileSync(path.join(source,'CouiVehicleModelPageStage.kt'),'utf8');
assert.ok(home.includes('homeIdentity(current) == identity') && home.includes('latestActive && !latestBusy'),
    'Queued navigation rechecks the current account, vehicle and active home');
assert.ok(home.includes('!current.demo') && home.includes('current.vehicle != null'),
    'Demo and missing vehicles cannot activate the gauge');
assert.ok(home.includes('onOpen("gauge")') && home.includes('haptic(CouiHapticEffect.Switch)'),
    'Home navigation uses the existing route and COUI custom-interaction feedback');
assert.ok(home.includes('doubleTapIdentity = identity, onDoubleTap = openGaugeFromArt') &&
    home.includes('listOf(identity, fallbackImageUrl, bitmap), openGaugeFromArt'),
    'Style stage and bitmap fallback both support the illustration gesture');
assert.ok(stage.includes('PointerEventPass.Final') && stage.includes('change.isConsumed') &&
    stage.includes('if (!observePointers) return accessible'),
    'Static observer yields to scrolling and no Compose recognizer overlays 3D');
assert.ok(stage.includes('event.historySize') && stage.includes('change.historical'),
    'Both adapters inspect batched historical drag samples');
assert.ok(stage.includes('latestGesture === observer') && stage.includes('holder[0] === view'),
    'Queued native callbacks are invalidated by identity changes or view disposal');
const listener=stage.slice(stage.indexOf('setOnTouchListener { view, event ->'),stage.indexOf('holder[0] = this'));
assert.ok(listener.includes('view.post {') && /false\s*}\s*$/.test(listener.trim()),
    'Native observer posts navigation and always returns false');
assert.ok(!listener.includes('return true') && !listener.includes('performClick'),
    'Native observer does not consume or synthesize renderer interactions');
assert.ok(stage.includes('camera-controls') && stage.includes('touch-action="pan-y"') &&
    stage.includes('disable-tap disable-zoom disable-pan'),
    'Existing camera and touch configuration remains intact');
const temp=mkdtempSync(path.join(tmpdir(),'coui-vehicle-double-tap-'));
const executable=name=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')):name;
try {
    for(const [command,args] of [
        [executable('javac'),['-encoding','UTF-8','-d',temp,
            path.join(source,'CouiVehicleDoubleTapPolicy.java'),path.join(root,'test/CouiVehicleDoubleTapContract.java')]],
        [executable('java'),['-Dfile.encoding=UTF-8','-cp',temp,'io.github.lswlc33.zeehowebnext.CouiVehicleDoubleTapContract']],
    ]) {
        const result=spawnSync(command,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
        if(result.error)throw result.error;
        if(result.stdout)process.stdout.write(result.stdout);
        if(result.stderr)process.stderr.write(result.stderr);
        assert.equal(result.status,0,'Vehicle double-tap synthetic contract failed');
    }
    console.log('COUI vehicle double-tap adapter source checks PASS');
} finally {
    assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep));
    rmSync(temp,{recursive:true,force:true});
}
