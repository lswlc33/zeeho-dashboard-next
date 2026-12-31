// Checks the packaged locale variants that Android actually selects, not source XML only.
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
const apk=process.argv[2];
assert.ok(apk,'Usage: AAPT2=/path/to/aapt2 node test/coui-parking-apk-contract.mjs /path/to/app.apk');
const r=spawnSync(process.env.AAPT2||'aapt2',['dump','resources',apk],{encoding:'utf8',maxBuffer:24*1024*1024});
if(r.error)throw r.error;
assert.equal(r.status,0,r.stderr||'Cannot inspect APK resources');
function variants(key) {
 const marker=' string/'+key;
 const lines=r.stdout.split("\n");
 const start=lines.findIndex(line=>line.endsWith(marker));
 assert.ok(start>=0,'Missing packaged resource '+key);
 let end=lines.findIndex((line,i)=>i>start&&/^\s+resource /.test(line));
 if(end<0)end=lines.length;
 const block=lines.slice(start+1,end).join("\n");
 return new Map([...block.matchAll(/^\s+\(([^)]*)\) "([\s\S]*?)"(?=\s*(?:\n|$))/gm)].map(m=>[m[1],m[2]]));
}
for(const key of ['cui_home_nearby_present','cg_gps_option','cg_gps_option_note']) {
 const localized=variants(key);
 for(const locale of ['', 'zh','b+zh+Hant','en']) {
  assert.ok(localized.has(locale),'Missing '+(locale||'default')+' for '+key);
  if(key==='cui_home_nearby_present') {
   assert.ok(localized.get(locale).includes('%1$d dBm'),'Packaged '+(locale||'default')+' parking text lost RSSI');
  } else assert.equal(localized.get(locale),localized.get(locale==='en'?'en':''),'Generated Chinese differs from current default for '+key);
 }
}
console.log('Parking/GPS APK locale contract PASS: default, zh, Hant fallback, en include current strings; parking RSSI retained in all locales');
