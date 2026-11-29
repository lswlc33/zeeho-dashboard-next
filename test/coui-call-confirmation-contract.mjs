// Offline actual Repository regression with synthetic transport and mutex barriers; no Gradle/network/accounts.
import assert from 'node:assert/strict';
import {readFileSync, mkdtempSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const scratch = mkdtempSync(path.join(tmpdir(), 'coui-call-confirmation-'));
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
    const compile = commands[1];
    compile.args = compile.args.filter(arg => !arg.endsWith('CouiAuthPerformanceContract.kt') && !arg.endsWith('CouiRequestStabilityContract.kt'));
    compile.args.push(path.join(root, 'test/CouiCallConfirmationContract.kt'));
    const runtime = commands[2];
    const entry = runtime.args.indexOf('io.github.lswlc33.zeehowebnext.CouiAuthPerformanceContractKt');
    assert.ok(entry >= 0, 'Existing production harness JVM entry must be explicit');
    runtime.args[entry] = 'io.github.lswlc33.zeehowebnext.CouiCallConfirmationContractKt';
    runtime.args[entry + 1] = path.join(temp, 'confirmation-fixtures');
    run(commands[0].command, commands[0].args);
    run(compile.command, compile.args);
    run(runtime.command, runtime.args);
} finally {
    if (prepared?.temp) rmSync(prepared.temp, {recursive: true, force: true});
    rmSync(scratch, {recursive: true, force: true});
}
