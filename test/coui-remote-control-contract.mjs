// Execute the real remote-control policy and Repository using offline boundaries; no Gradle, network, or real accounts.
import assert from 'node:assert/strict';
import {readFileSync, mkdtempSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const scratch = mkdtempSync(path.join(tmpdir(), 'coui-remote-control-'));
let prepared;
function run(command, args) {
    const result = spawnSync(command, args, {cwd: root, encoding: 'utf8', timeout: 120000, maxBuffer: 4 * 1024 * 1024});
    if (result.error) throw result.error;
    assert.equal(result.status, 0, result.stdout + result.stderr);
    if (result.stdout) process.stdout.write(result.stdout);
}
try {
    const manifest = path.join(scratch, 'commands.json');
    run(process.execPath, [path.join(root, 'test/coui-auth-performance-contract.mjs'), '--prepare', manifest]);
    prepared = JSON.parse(readFileSync(manifest, 'utf8'));
    const {commands, temp} = prepared;
    commands[1].args = commands[1].args.filter(arg => !arg.endsWith('CouiAuthPerformanceContract.kt') && !arg.endsWith('CouiRequestStabilityContract.kt'));
    commands[1].args.push(path.join(root, 'test/CouiRemoteControlContract.kt'));
    // The real policy is compiled in the shared harness. Confirm basic controls use only pending requests,
    // while explicit confirmation retains the frozen identity, receipt, and current-session checks.
    const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
    const home = readFileSync(path.join(source, 'CouiHomePage.kt'), 'utf8');
    assert.ok(home.includes('CouiRemoteControlPolicy.evaluate(vehicle?.vin.orEmpty(), controlRequests)'));
    assert.ok(home.includes('repository.controlRequests.collectAsState()'));
    assert.ok(home.includes('NativeStore.sameVehicle(context, pending.session) && homeNativeMatches(now, currentState)'));
    assert.ok(home.includes('NativeStore.receiptState(pending.session) == 1'));
    const runtime = commands[2];
    runtime.args[runtime.args.length - 2] = 'io.github.lswlc33.zeehowebnext.CouiRemoteControlContractKt';
    runtime.args[runtime.args.length - 1] = path.join(temp, 'remote-fixtures');
    run(commands[0].command, commands[0].args);
    run(commands[1].command, commands[1].args);
    run(runtime.command, runtime.args);
} finally {
    if (prepared?.temp) rmSync(prepared.temp, {recursive: true, force: true});
    rmSync(scratch, {recursive: true, force: true});
}
