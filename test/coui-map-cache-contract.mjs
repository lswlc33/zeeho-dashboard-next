// 离线执行完整地图地址缓存；HTTPS/图片/身份为合成边界，不连接真实网络。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const folder = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(folder).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(folder,candidate))) {
      const file = path.join(folder,candidate,hash,artifact+'-'+candidate+'.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: '+artifact);
}
const jdk = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const java = path.join(jdk,'bin',process.platform === 'win32'?'java.exe':'java');
const javac = path.join(jdk,'bin',process.platform === 'win32'?'javac.exe':'javac');
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const gson = jar('com.google.code.gson','gson');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-map-cache-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const put = (file,text) => { const target=path.join(temp,file);mkdirSync(path.dirname(target),{recursive:true});writeFileSync(target,text);return target; };
const javaFiles = Object.entries(jsonStubs).map(([file,text])=>put(file,text));
javaFiles.push(put('androidx/annotation/WorkerThread.java','package androidx.annotation; public @interface WorkerThread {}'));
const images = put('MapBoundary.kt',String.raw`package android.graphics
class Bitmap
object BitmapFactory { @JvmStatic fun decodeStream(input:java.io.InputStream):Bitmap?=null }
`);
const identity = put('IdentityBoundary.kt',String.raw`package io.github.lswlc33.zeehowebnext
object AmapIdentity { @JvmStatic fun read()="""{"ok":true,"key":"fixture-key","identity":"fixture-identity"}""" }
`);
const sourceDir = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const source = process.env.COUI_MAP_SOURCE || path.join(sourceDir,'CouiAmapRegeo.kt');
const map = readFileSync(path.join(sourceDir, 'CouiBigMapPage.kt'), 'utf8').replace(/\r\n/g, '\n');
const canvas = map.slice(map.indexOf('private fun MapCanvas('), map.indexOf('private fun MapMarker('));
assert.match(canvas, /staticShot by remember\(provider, center, zoom, viewport, dark, retry\)/);
assert.match(canvas, /LaunchedEffect\(provider, center, zoom, viewport, dark, retry\)\s*\{[\s\S]*?delay\(STATIC_DEBOUNCE_MS\)[\s\S]*?staticShot = withContext/);
assert.match(canvas, /val shotCovers =[^\n]*\{\s+mapStaticCovers\(/);
assert.match(canvas, /if \(shotCovers && shotBounds != null && shotImage != null\)/);
assert.doesNotMatch(canvas, /staticFailed|rememberUpdatedState\(center\)/);
const coordinates = map.match(/private fun mapNormX\([\s\S]*?(?=\n\/\*\*\n \* 两点都装进视野)/)?.[0];
assert.ok(coordinates, 'Missing production Mercator helpers');
const geometry = put('MapViewportContract.kt', `package io.github.lswlc33.zeehowebnext
import kotlin.math.*
${map.match(/private data class MapLatLng[^\n]+/)[0]}
${map.match(/private const val TILE_PX[^\n]+/)[0]}
${coordinates}

internal fun testMapViewport() {
    val center = MapLatLng(31.2, 121.4)
    val zoom = 16.25f
    val nextZoom = 17.75f
    val dx = 180.0
    val dy = -94.0
    val panX = 27.0
    val panY = 39.0
    val oldScale = TILE_PX * 2.0.pow(zoom.toDouble())
    val newScale = TILE_PX * 2.0.pow(nextZoom.toDouble())
    val moved = mapZoomAround(center, zoom, nextZoom, dx, dy, panX, panY)
    val anchorX = mapNormX(center.lon) + dx / oldScale
    val anchorY = mapNormY(center.lat) + dy / oldScale
    check(abs((anchorX - mapNormX(moved.lon)) * newScale - (dx + panX)) < 1e-6)
    check(abs((anchorY - mapNormY(moved.lat)) * newScale - (dy + panY)) < 1e-6)
    var accumulated = center
    repeat(10) { accumulated = mapZoomAround(accumulated, zoom, zoom, 0.0, 0.0, panX, panY) }
    check(abs((mapNormX(center.lon) - mapNormX(accumulated.lon)) * oldScale - panX * 10) < 1e-6)
    check(abs((mapNormY(center.lat) - mapNormY(accumulated.lat)) * oldScale - panY * 10) < 1e-6)
    val north = mapZoomAround(MapLatLng(85.0, 0.0), 3f, 3f, 0.0, 0.0, 0.0, 500.0)
    check(north.lat in 85.0..85.051129)
    check(mapStaticCovers(-7, -8, 1090, 1810, 1080f, 1800f))
    check(!mapStaticCovers(1, 0, 1090, 1810, 1080f, 1800f))
    check(!mapStaticCovers(0, 1, 1090, 1810, 1080f, 1800f))
    check(!mapStaticCovers(-8, 0, 1080, 1800, 1080f, 1800f))
    check(!mapStaticCovers(0, -8, 1080, 1800, 1080f, 1800f))
    println("PASS map viewport: pinch anchor, cumulative drag, latitude bound, full static coverage")
}
`);
function run(executable,args) {
  const result=spawnSync(executable,args,{encoding:'utf8',timeout:60000,maxBuffer:3*1024*1024,windowsHide:true});
  if(result.error)throw result.error;
  if(result.stdout)process.stdout.write(result.stdout);
  assert.equal(result.status,0,result.stderr||'Map cache regression failed');
}
try {
  run(javac,['-J-Duser.language=en','-J-Duser.country=US','-encoding','UTF-8','-cp',gson,'-d',classes,...javaFiles]);
  const runtime=[classes,std,annotations,coroutines,gson].join(path.delimiter);
  run(java,['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',runtime,'-d',classes,
    source,images,identity,geometry,path.join(sourceDir,'CouiMapTileQueue.kt'),path.join(root,'test/CouiMapCacheContract.kt')]);
  run(java,['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiMapCacheContractKt']);
} finally {
  const resolved=path.resolve(temp);
  assert.equal(path.dirname(resolved),path.resolve(tmpdir()));
  assert.ok(path.basename(resolved).startsWith('coui-map-cache-'));
  rmSync(resolved,{recursive:true,force:true});
}
