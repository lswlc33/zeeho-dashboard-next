// 可选维护脚本：从用户指定的只读旧树重新生成固定对照；默认测试不运行本脚本。
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdirSync} from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import vm from 'node:vm';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const oldRoot = process.env.COUI_RANGE_LEGACY || process.argv[2];
assert.ok(oldRoot, '请设置 COUI_RANGE_LEGACY 或以第一个参数指定 legacy@eb693559 只读目录');
const revision = spawnSync('git', ['-C', oldRoot, 'rev-parse', 'HEAD'], {encoding:'utf8'});
assert.equal(revision.status, 0, revision.stderr);
assert.equal(revision.stdout.trim(), 'eb693559f521dd4966bbc27f030d5385638e6584', '仅允许固定旧版生成对照数据');
const old = readFileSync(path.join(oldRoot, 'public/js/app/battery-range.js'), 'utf8');
const app = {state:{}};
vm.runInNewContext(old, {window:{APP:app,Store:{}},console});
const now = 1800000000000;
const older = {s:now-20000000,e:now-18000000,odo1:1000000,odo1Soc:95};
const last = {s:now-10000000,e:now-7200000,odo0:1040000,odo0Soc:45,odo0At:now-10000000,odo1:1040000,odo1Soc:95};
const base = {sessions:[last,older],home:{soc:90,totalMile:1042,sampleAt:now,charge:{known:true,charging:false}},battery:{soc:90,sampleAt:now},now};
const fixtures=[];
function add(change={}) {
 const item = {...structuredClone(base),...change};
 item.expected=app.batteryRange.estimate(item.sessions,item.home,item.battery,item.now,item.current||null);
 fixtures.push(item);
}
for (let soc=0;soc<=100;soc++) for(const charging of [false,true]) {
 add({home:{...base.home,charge:{known:true,charging}},battery:{soc,sampleAt:now},
  ...(charging?{current:{s:now-3600000,e:now,odo0:1042000,odo0Soc:80,odo0At:now-3600000}}:{})});
}
for (const delta of [-100000,0,90000,90001,100000]) add({battery:{soc:90,sampleAt:now-delta}});
for (const bad of [null,-1,101]) add({home:{...base.home,soc:bad},battery:{soc:bad,sampleAt:now}});
for (const odo of [null,-1,1039,1040,1040.001,1042,1100,2000]) add({home:{...base.home,totalMile:odo},battery:{soc:80,sampleAt:now}});
add({sessions:[]}); add({sessions:[last]}); add({sessions:[older,last]});
add({home:{...base.home,charge:{known:false,charging:false}}});
add({home:{...base.home,charge:{known:true}}});
add({home:{...base.home,sampleAt:now-20000000},battery:{soc:90,sampleAt:now-20000000}});
add({home:{...base.home,sampleAt:now+1},battery:{soc:90,sampleAt:now+1}});
add({home:{...base.home,sampleAt:0}});
add({home:{...base.home,sampleAt:undefined},battery:{soc:90}});
for (const key of ['odo0','odo0Soc','odo1','odo1Soc']) {
 add({sessions:[{...last,[key]:null},older]});
 add({sessions:[last,{...older,[key]:null}]});
}
add({sessions:[{...last,odo0:999999},older]});
add({sessions:[{...last,odo0:4000000},older]});
add({sessions:[{...last,s:older.e-1},older]});
add({sessions:[{...last,odo0At:older.e},older]});
assert.equal(fixtures[180].expected.remainingKm,68,'固定旧版90%示例');

const metadata={sourceSnapshot:'eb693559f521dd4966bbc27f030d5385638e6584',sourceFile:'public/js/app/battery-range.js',sourceCommits:['0390dea7f4717d6772a430eb97043f502def3f17','dd887b29354ac03ac1c0785b5f324cde2572771e'],note:'合成数据，由固定旧版函数生成；不含账号、token、VIN或实车读数。'};
const output=path.join(root,'test/fixtures/coui-range-parity-legacy.json');
mkdirSync(path.dirname(output),{recursive:true});
writeFileSync(output,JSON.stringify(metadata,null,2).slice(0,-2)+',\n  "cases": [\n'+fixtures.map(x=>'    '+JSON.stringify(x)).join(',\n')+'\n  ]\n}\n');
console.log('Generated',fixtures.length,'legacy range fixtures:',output);
