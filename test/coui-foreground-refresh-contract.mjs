// 执行生产 Repository 的前台刷新、身份边界及原生写入顺序；所有输入为合成数据。
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const scratch=mkdtempSync(path.join(tmpdir(),'coui-foreground-refresh-'));
let prepared;
function execute(command,args) {
 const result=spawnSync(command,args,{cwd:root,encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
 if(result.error)throw result.error;
 if(result.stdout)process.stdout.write(result.stdout);
 if(result.stderr)process.stderr.write(result.stderr);
 assert.equal(result.status,0,'前台刷新契约失败');
}
try {
 const manifest=path.join(scratch,'commands.json');
 execute(process.execPath,[path.join(root,'test/coui-account-name-contract.mjs'),'--prepare',manifest]);
 prepared=JSON.parse(readFileSync(manifest,'utf8'));
 const boundaryPath=path.join(prepared.temp,'AccountNameBoundaries.kt');
 let boundary=readFileSync(boundaryPath,'utf8');
 const before='internal object CouiNativeFeed {fun apply(c:Context,s:CouiState,captured:NativeStore.Session){}}';
 assert.ok(boundary.includes(before),'复用既有原生采样边界');
 boundary=boundary.replace(before,'internal object CouiNativeFeed {var intercept:(suspend (CouiState)->Unit)?=null; suspend fun apply(c:Context,s:CouiState,captured:NativeStore.Session){intercept?.invoke(s)}}');
 writeFileSync(boundaryPath,boundary);
 const commands=prepared.commands;
 commands[1].args=commands[1].args.filter(file=>!file.endsWith('CouiAccountNameContract.kt'));
 commands[1].args.push(path.join(root,'test/CouiForegroundRefreshContract.kt'));
 commands[2].args[commands[2].args.length-2]='io.github.lswlc33.zeehowebnext.CouiForegroundRefreshContractKt';
 for(const {command,args} of commands)execute(command,args);
} finally {
 for(const directory of [prepared?.temp,scratch].filter(Boolean)) {
  assert.equal(path.dirname(path.resolve(directory)),path.resolve(tmpdir()));
  assert.match(path.basename(directory),/^coui-(?:account-name-contract|foreground-refresh)-/);
  rmSync(directory,{recursive:true,force:true});
 }
}
