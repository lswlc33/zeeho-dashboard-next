// Optional real HTTP probe, public synthetic tile only; never prints credentials or request URLs.
import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
const code=new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/',import.meta.url);
const identity=readFileSync(new URL('AmapIdentity.java',code),'utf8');
const decode=name=>Buffer.from(identity.match(new RegExp(name+' = \"([^\"]+)\"'))[1],'base64').toString();
const key=decode('KEY_BASE64'), who=decode('IDENTITY_BASE64');
const z=15, x=27446,y=13401; // Public synthetic map tile; unrelated to any vehicle/user.
const n=2**z, lon=(x+.5)/n*360-180, lat=Math.atan(Math.sinh(Math.PI*(1-2*(y+.5)/n)))*180/Math.PI;
const form=v=>encodeURIComponent(v).replace(/%20/g,'+').replace(/[!'()~]/g,c=>'%'+c.charCodeAt(0).toString(16).toUpperCase());
const query=[`location=${form(lon.toFixed(6)+','+lat.toFixed(6))}`,`zoom=${z}`,'size=256*256','scale=2',`key=${key}`].join('&');
const millis=String(Date.now()), ts=millis.slice(0,-2)+'1'+millis.slice(-1);
const canonical=query.split('&').sort().map(v=>decodeURIComponent(v.replace(/\+/g,' '))).join('&');
const scode=createHash('md5').update(who+':'+ts.slice(0,-3)+':'+canonical).digest('hex');
const urls={amap:`https://webrd01.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x=${x}&y=${y}&z=${z}`,amap2:'https://restapi.amap.com/v3/staticmap?'+query+'&ts='+ts+'&scode='+scode};
let failed=false;
for(const [provider,url] of Object.entries(urls)){try {const response=await fetch(url,{signal:AbortSignal.timeout(15000)}),bytes=Buffer.from(await response.arrayBuffer());let width=null,height=null;
if(bytes.subarray(1,4).toString()==='PNG'){width=bytes.readUInt32BE(16);height=bytes.readUInt32BE(20);}
let errorCode=null;if(!width){try{errorCode=JSON.parse(bytes).infocode||'non-image';}catch{errorCode='non-PNG';}}
console.log(JSON.stringify({provider,status:response.status,type:response.headers.get('content-type'),bytes:bytes.length,width,height,errorCode}));
if(!response.ok||!width)failed=true;
}catch{console.log(JSON.stringify({provider,error:'network-or-timeout'}));failed=true;}}
if(failed)process.exitCode=1;
