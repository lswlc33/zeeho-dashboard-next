// Reuses cached production repository compiler fixtures; no sockets, accounts or vehicle writes.
import assert from 'node:assert/strict';
import {readFileSync,mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {spawnSync} from 'node:child_process';
const scratch=mkdtempSync(path.join(tmpdir(),'coui-sound-repository-'));
let prepared;
function run(command,args){const r=spawnSync(command,args,{encoding:'utf8',timeout:120000,maxBuffer:4*1024*1024});if(r.error)throw r.error;assert.equal(r.status,0,r.stdout+r.stderr);if(r.stdout)process.stdout.write(r.stdout);}
try {
 const manifest=path.join(scratch,'commands.json');
 run(process.execPath,['test/coui-auth-performance-contract.mjs','--prepare',manifest]);
 prepared=JSON.parse(readFileSync(manifest,'utf8'));
 const {commands,temp}=prepared;
 commands[1].args=commands[1].args.filter(a=>!a.endsWith('CouiAuthPerformanceContract.kt')&&!a.endsWith('CouiRequestStabilityContract.kt'));
 commands[1].args.push(path.resolve('test/CouiSoundRepositoryGuardContract.kt'));
 const runtime=commands[2];const index=runtime.args.indexOf('io.github.lswlc33.zeehowebnext.CouiAuthPerformanceContractKt');
 assert.ok(index>=0);runtime.args[index]='io.github.lswlc33.zeehowebnext.CouiSoundRepositoryGuardContractKt';runtime.args[index+1]=path.join(temp,'sound-fixture');
 for(const c of [commands[0],commands[1],runtime])run(c.command,c.args);
} finally {if(prepared?.temp)rmSync(prepared.temp,{recursive:true,force:true});rmSync(scratch,{recursive:true,force:true});}
