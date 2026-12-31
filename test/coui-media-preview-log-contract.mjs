// Runs the actual MediaPreviewPlayer against a deterministic platform boundary.
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const temp=mkdtempSync(path.join(tmpdir(),'coui-media-preview-log-'));let prepared;
function run(command,args){const r=spawnSync(command,args,{cwd:root,encoding:'utf8',timeout:120000,maxBuffer:4*1024*1024});if(r.error)throw r.error;assert.equal(r.status,0,r.stdout+r.stderr);if(r.stdout)process.stdout.write(r.stdout);}
try{
 const production=readFileSync(path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMediaPages.kt'),'utf8');
 const start=production.indexOf('private class MediaPreviewPlayer {');assert.ok(start>=0);
 const contract=String.raw`package io.github.lswlc33.zeehowebnext
import java.net.URI
import kotlin.reflect.KProperty
class State<T>(var value:T){operator fun getValue(ref:Any?,p:KProperty<*>)=value;operator fun setValue(ref:Any?,p:KProperty<*>,v:T){value=v}}
fun<T> mutableStateOf(v:T)=State(v)
private data class MediaAudio(val id:String,val name:String,val url:String)
object AppLog{val events=mutableListOf<String>();fun networkPlatform(scope:Any?,alias:String,stage:String){check(scope==null);check(alias=="audio_preview");events+=stage}}
class MediaPlayer{
 companion object{val all=mutableListOf<MediaPlayer>();var failSource=false;var failStart=false}
 init{all+=this}
 var prepared:((MediaPlayer)->Unit)?=null;var completion:((MediaPlayer)->Unit)?=null;var error:((MediaPlayer,Int,Int)->Boolean)?=null
 var releases=0;var stops=0;var starts=0
 fun setOnPreparedListener(v:(MediaPlayer)->Unit){prepared=v};fun setOnCompletionListener(v:(MediaPlayer)->Unit){completion=v};fun setOnErrorListener(v:(MediaPlayer,Int,Int)->Boolean){error=v}
 fun setDataSource(url:String){if(failSource)throw IllegalStateException("synthetic private URL")};fun prepareAsync(){};fun start(){if(failStart)throw IllegalStateException("synthetic failure");starts++};fun stop(){stops++};fun release(){releases++}
}
`+production.slice(start)+String.raw`
fun main(){
 var assertions=0;var errors=0
 fun expect(value:Boolean){assertions++;check(value)}
 val audio=MediaAudio("synthetic","合成音频","https://example.invalid/synthetic-audio")
 val player=MediaPreviewPlayer()
 player.play(audio){errors++};val first=MediaPlayer.all.last()
 expect(AppLog.events==listOf("start"));first.prepared!!(first)
 expect(AppLog.events==listOf("start","ready"));expect(first.starts==1)
 first.completion!!(first);player.stop()
 expect(AppLog.events==listOf("start","ready","stop"));expect(first.releases==1)
 first.prepared!!(first);first.error!!(first,0,0)
 expect(AppLog.events==listOf("start","ready","stop"));expect(errors==0)
 AppLog.events.clear();player.play(audio){errors++};val old=MediaPlayer.all.last()
 player.play(audio.copy(id="second")){errors++};val next=MediaPlayer.all.last()
 old.prepared!!(old);old.error!!(old,0,0);old.completion!!(old)
 expect(AppLog.events==listOf("start","stop","start"));expect(old.releases==1)
 next.error!!(next,0,0);next.error!!(next,0,0)
 expect(AppLog.events==listOf("start","stop","start","error","stop"));expect(next.releases==1);expect(errors==1)
 AppLog.events.clear();MediaPlayer.failSource=true;player.play(audio){errors++};MediaPlayer.failSource=false
 expect(AppLog.events==listOf("start","error","stop"));expect(errors==2)
 AppLog.events.clear();MediaPlayer.failStart=true;player.play(audio){errors++};val failed=MediaPlayer.all.last();failed.prepared!!(failed);MediaPlayer.failStart=false
 expect(AppLog.events==listOf("start","error","stop"));expect(errors==3)
 AppLog.events.clear();val count=MediaPlayer.all.size
 player.play(audio.copy(url="http://example.invalid/unsafe")){errors++}
 expect(AppLog.events.isEmpty());expect(MediaPlayer.all.size==count);expect(errors==4)
 println("PASS actual media preview stages: "+assertions+" assertions; no live network")
}
`;
 const source=path.join(temp,'PreviewContract.kt');writeFileSync(source,contract);
 const manifest=path.join(temp,'commands.json');run(process.execPath,[path.join(root,'test/coui-auth-performance-contract.mjs'),'--prepare',manifest]);prepared=JSON.parse(readFileSync(manifest,'utf8'));
 const compile=prepared.commands[1];compile.args=compile.args.slice(0,compile.args.indexOf('-d')+2).concat(source);run(compile.command,compile.args);
 const runtime=prepared.commands[2];const entry=runtime.args.indexOf('io.github.lswlc33.zeehowebnext.CouiAuthPerformanceContractKt');assert.ok(entry>=0);runtime.args=runtime.args.slice(0,entry).concat('io.github.lswlc33.zeehowebnext.PreviewContractKt');run(runtime.command,runtime.args);
}finally{if(prepared?.temp)rmSync(prepared.temp,{recursive:true,force:true});rmSync(temp,{recursive:true,force:true});}
