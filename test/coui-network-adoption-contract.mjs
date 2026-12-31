// Actual Repository + adapter with synthetic transport; no live account/device or network.
import assert from 'node:assert/strict';
import {readFileSync, writeFileSync, mkdtempSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const scratch = mkdtempSync(path.join(tmpdir(), 'coui-network-adoption-'));
let prepared;
function run(command, args) {
 const result = spawnSync(command, args, {cwd:root,encoding:'utf8',timeout:120000,maxBuffer:4*1024*1024});
 if(result.error)throw result.error;
 assert.equal(result.status,0,result.stdout+result.stderr);
 if(result.stdout)process.stdout.write(result.stdout);
}
try {
 const manifest = path.join(scratch,'commands.json');
 run(process.execPath,[path.join(root,'test/coui-auth-performance-contract.mjs'),'--prepare',manifest]);
 prepared = JSON.parse(readFileSync(manifest,'utf8'));
 const {commands,temp} = prepared;
 // Add a deterministic cancellation hook only to the temporary recording journal boundary.
 // Repository, storage, transaction helper, and adapter remain the actual production sources.
 const boundary = commands[1].args.find(arg=>arg.endsWith('AccountNameBoundaries.kt'));
 assert.ok(boundary,'Missing recording journal fixture');
 let recording = readFileSync(boundary,'utf8');
 const adopted = 'fun adopted(){disposition="adopted";events+="adopted"}';
 const records = ' val network=java.util.concurrent.CopyOnWriteArrayList<NetworkRequest>()';
 assert.ok(recording.includes(adopted)&&recording.includes(records),'Recording journal fixture changed');
 recording = recording.replace(adopted, 'fun adopted(){disposition="adopted";events+="adopted";onAdopted?.invoke(this)}')
  .replace(records, ' var onAdopted:((NetworkRequest)->Unit)?=null\n'+records);
 writeFileSync(boundary,recording);
 commands[1].args = commands[1].args.filter(arg=>!arg.endsWith('CouiAuthPerformanceContract.kt')&&!arg.endsWith('CouiRequestStabilityContract.kt'));
 commands[1].args.push(path.join(root,'test/CouiNetworkAdoptionContract.kt'));
 const runtime = commands[2];
 const entry = runtime.args.indexOf('io.github.lswlc33.zeehowebnext.CouiAuthPerformanceContractKt');
 assert.ok(entry>=0);
 runtime.args[entry]='io.github.lswlc33.zeehowebnext.CouiNetworkAdoptionContractKt';
 runtime.args[entry+1]=path.join(temp,'network-adoption-fixtures');
 for(const command of [commands[0],commands[1],runtime])run(command.command,command.args);
} finally {
 if(prepared?.temp)rmSync(prepared.temp,{recursive:true,force:true});
 rmSync(scratch,{recursive:true,force:true});
}
