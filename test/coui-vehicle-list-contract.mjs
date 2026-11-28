// 只执行注入离线 Transport 的生产 Repository，无真实 token/车辆/网络或 Gradle。
import assert from 'node:assert/strict';
import {readFileSync, mkdtempSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const scratch = mkdtempSync(path.join(tmpdir(), 'coui-vehicle-list-'));
let prepared;
function run(command, args) {
    const result = spawnSync(command, args, {cwd: root, encoding: 'utf8', timeout: 120000, maxBuffer: 4 * 1024 * 1024});
    if (result.error) throw result.error;
    assert.equal(result.status, 0, result.stdout + result.stderr);
    if (result.stdout) process.stdout.write(result.stdout);
}
try {
    const manifest = path.join(scratch, 'commands.json');
    run(process.execPath, [path.join(root, 'test/coui-account-name-contract.mjs'), '--prepare', manifest]);
    prepared = JSON.parse(readFileSync(manifest, 'utf8'));
    const {commands, temp} = prepared;
    commands[1].args = commands[1].args.filter(arg => !arg.endsWith('CouiAccountNameContract.kt'));
    commands[1].args.push(path.join(root, 'test/CouiVehicleListContract.kt'));
    run(commands[0].command, commands[0].args);
    run(commands[1].command, commands[1].args);
    const runtime = commands[2];
    runtime.args[runtime.args.length - 2] = 'io.github.lswlc33.zeehowebnext.CouiVehicleListContractKt';
    runtime.args[runtime.args.length - 1] = path.join(temp, 'vehicle-list-fixtures');
    run(runtime.command, runtime.args);
} finally {
    if (prepared?.temp) rmSync(prepared.temp, {recursive: true, force: true});
    rmSync(scratch, {recursive: true, force: true});
}
