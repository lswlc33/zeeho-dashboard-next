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
// Minimal memory cache shape only; it does not emulate Android LruCache eviction or threading.
javaFiles.push(put('android/util/LruCache.java','package android.util; public class LruCache<K,V> { private final java.util.Map<K,V> map=new java.util.LinkedHashMap<K,V>(); public LruCache(int maxSize){} protected int sizeOf(K key,V value){return 1;} public final V get(K key){return map.get(key);} public final V put(K key,V value){return map.put(key,value);} public final V remove(K key){return map.remove(key);} }'));
const images = put('MapBoundary.kt',String.raw`package android.graphics
// Synthetic decoder: records pixel-decode calls, never allocates a width*height pixel buffer.
// Options emulates only the bounds/size contract; this does not validate Android codecs.
class Bitmap(val width:Int=256,val height:Int=256) {
    val byteCount:Int get()=width*height*4
    var isRecycled=false; private set
    var recycleCalls=0; private set
    init { created.add(this); onCreated?.invoke(this) }
    fun recycle() { recycleCalls++; check(!isRecycled); isRecycled=true }
    companion object { val created=mutableListOf<Bitmap>(); var onCreated:((Bitmap)->Unit)?=null }
}
object BitmapFactory {
    class Options { var inJustDecodeBounds=false; var inScaled=true; var outWidth=-1; var outHeight=-1 }
    var boundsDecodes=0
    var pixelDecodes=0
    fun reset() { boundsDecodes=0; pixelDecodes=0; Bitmap.onCreated=null; Bitmap.created.clear() }
    private fun decode(data:ByteArray,offset:Int,length:Int,options:Options?):Bitmap? {
        val header=String(data,offset,minOf(length,96),Charsets.UTF_8).substringBefore('|').trim()
        val parts=header.split(',').mapNotNull { it.toIntOrNull() }
        val dims=when(parts.size) { 1 -> listOf(parts[0],parts[0],parts[0],parts[0]); 4 -> parts; else -> emptyList() }
        if(options?.inJustDecodeBounds == true) {
            boundsDecodes++
            options.outWidth=dims.getOrElse(0){-1}; options.outHeight=dims.getOrElse(1){-1}
            return null
        }
        pixelDecodes++
        return if(dims.size==4) Bitmap(dims[2],dims[3]) else null
    }
    @JvmStatic fun decodeStream(input:java.io.InputStream):Bitmap? = input.readBytes().let { decode(it,0,it.size,null) }
    @JvmStatic fun decodeByteArray(data:ByteArray,offset:Int,length:Int,options:Options?=null):Bitmap? = decode(data,offset,length,options)
}
`);
const identity = put('IdentityBoundary.kt',String.raw`package io.github.lswlc33.zeehowebnext
fun mapDarkenedCopy(src:android.graphics.Bitmap)=android.graphics.Bitmap(src.width,src.height)
object AmapIdentity { var available=true; @JvmStatic fun read()=if(available) """{"ok":true,"key":"fixture-key","identity":"fixture-identity"}""" else """{"ok":false,"key":"","identity":"","error":"unavailable"}""" }
`);
const sourceDir = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const source = process.env.COUI_MAP_SOURCE || path.join(sourceDir,'CouiAmapRegeo.kt');
const contextBoundary = put('ContextBoundary.kt', 'package android.content\nopen class Context { val applicationContext:Context get()=this }');
const buildBoundary = put('BuildBoundary.kt', 'package android.os\nobject Build { object VERSION { var SDK_INT:Int=33 } }');
const geocoderBoundary = put('GeocoderBoundary.kt',String.raw`package android.location
import android.content.Context
import java.util.Locale
open class Address(val locale:Locale) {
    private val lines=mutableMapOf<Int,String>()
    val maxAddressLineIndex:Int get()=lines.keys.maxOrNull()?:-1
    fun getAddressLine(index:Int):String?=lines[index]
    fun setAddressLine(index:Int,line:String) { lines[index]=line }
}
class Geocoder(context:Context, locale:Locale) {
    interface GeocodeListener { fun onGeocode(addresses:MutableList<Address>); fun onError(errorMessage:String?) {} }
    fun getFromLocation(lat:Double,lon:Double,maxResults:Int,callback:GeocodeListener) {
        calls++; latitude=lat; longitude=lon; listener=callback
        if (completeImmediately) callback.onGeocode(reply.toMutableList())
    }
    fun getFromLocation(lat:Double,lon:Double,maxResults:Int):MutableList<Address> {
        calls++; latitude=lat; longitude=lon; return reply.toMutableList()
    }
    companion object {
        var present=true; var calls=0; var latitude=0.0; var longitude=0.0
        var completeImmediately=true; var listener:GeocodeListener?=null; var reply:List<Address> = emptyList()
        @JvmStatic fun isPresent()=present
    }
}
`);
const locationSource=readFileSync(path.join(sourceDir,'AndroidHistoryMapLocation.kt'),'utf8').replace(/\r\n/g, '\n');
const parkingCoordinates=put('ParkingCoordinates.kt','package io.github.lswlc33.zeehowebnext\nimport kotlin.math.*\ndata class HistoryMapPoint(val latitude:Double,val longitude:Double)\n'+locationSource.slice(locationSource.indexOf('internal fun historyMapOutsideChina')));

const map = readFileSync(path.join(sourceDir, 'CouiBigMapPage.kt'), 'utf8').replace(/\r\n/g, '\n');
const canvas = map.slice(map.indexOf('private fun MapCanvas('), map.indexOf('private fun MapMarker('));
// 「高德地图 2」= 栅格瓦片打底 + 视野稳定后的官方静态整图覆盖；不得再按瓦片逐块请求静态图。
assert.doesNotMatch(canvas, /couiMapSourceTile\([^)]*AMAP2/);
assert.match(canvas, /AmapStaticMap\.request\(/);
assert.match(canvas, /delay\(300\)/);
assert.match(canvas, /mapStaticCovers\(/);
assert.match(canvas, /shotCovers && shotImage != null/);
assert.ok(canvas.includes('CouiMapTileGeometry.zoom(provider, zoom)'));
assert.ok(canvas.includes('CouiMapTileRequest(provider, tile.z, tile.x, tile.y, dark)'));
assert.match(canvas, /couiMapGestures/);
const providerSource=readFileSync(path.join(sourceDir,'CouiMapTiles.kt'),'utf8').replace(/\r\n/g, '\n');
const provider=put('MapProvider.kt', 'package io.github.lswlc33.zeehowebnext\n'+providerSource.slice(providerSource.indexOf('object CouiMapProvider {'),providerSource.indexOf('/**\n * 读取并订阅地图源')));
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
    // 静态整图换算：s 级覆盖 360/2^(s+1)；画布宽度 = 请求宽 × 2^(相机层级-s-1)，必须盖住视野。
    val tall = AmapStaticMap.request(18f, 1080, 1800)
    check(tall.zoom == 16 && tall.widthPx == 540 && tall.heightPx == 900)
    check(abs(tall.widthPx * 2.0.pow(18.0 - tall.zoom - 1) - 1080.0) < 1.0)
    check(abs(tall.heightPx * 2.0.pow(18.0 - tall.zoom - 1) - 1800.0) < 1.0)
    val preview = AmapStaticMap.request(15f, 128, 128)
    check(preview.zoom == 15 && preview.widthPx == 256 && preview.heightPx == 256)
    check(abs(preview.widthPx * 2.0.pow(15.0 - preview.zoom - 1) - 128.0) < 1.0)
    check(!mapStaticCovers(1, 0, 1090, 1810, 1080f, 1800f))
    check(!mapStaticCovers(0, 1, 1090, 1810, 1080f, 1800f))
    check(!mapStaticCovers(-8, 0, 1080, 1800, 1080f, 1800f))
    check(!mapStaticCovers(0, -8, 1080, 1800, 1080f, 1800f))
    for (source in listOf("amap", "amap2")) {
        check(CouiMapTileGeometry.zoom(source, 20f) == 18)
        check(CouiMapTileGeometry.zoom(source, 1f) == if(source == "amap2") 4 else 3)
        val z=CouiMapTileGeometry.zoom(source,17f)
        val n=1 shl z; val x=n/2+170; val y=n/2-93
        val tileCenter=CouiMapTileGeometry.center(z,x,y)
        val tiles=CouiMapTileGeometry.viewport(source,tileCenter.lat,tileCenter.lon,z,256,256,false)
        check(tiles.size==1 && tiles.single().request.x==x && tiles.single().request.y==y)
        check(tiles.single().left==0 && tiles.single().top==0)
        // Fractional camera is anchored exactly; moving half a tile shifts the tile edge by 128px.
        val shifted=CouiMapTileGeometry.viewport(source,tileCenter.lat,tileCenter.lon+180.0/n,z,256,256,false)
        check(shifted.any { it.request.x==x && it.left == -128 })
    }
    val one=CouiMapTileRequest("amap",16,1,2,false)
    check(one != one.copy(provider="amap2") && one != one.copy(dark=true))
    val queue=CouiMapTileQueue<CouiMapTileRequest>(1)
    val owner=Any(); check(queue.replace(owner,listOf(one))==listOf(one))
    check(queue.replace(owner,listOf(one.copy(provider="amap2"))).isEmpty())
    check(queue.complete(one)==listOf(one.copy(provider="amap2")))
    println("PASS map viewport: pinch anchor, cumulative drag, latitude bound, provider keys and double-density tile geometry")
}
`);
function run(executable,args) {
  const result=spawnSync(executable,args,{encoding:'utf8',timeout:60000,maxBuffer:3*1024*1024,windowsHide:true});
  if(result.error)throw result.error;
  if(result.stdout)process.stdout.write(result.stdout);
  assert.equal(result.status,0,result.stderr||'Map cache regression failed');
}
try {
  run(javac,['-J-Duser.language=en','-J-Duser.country=US','-encoding','UTF-8','-cp',gson,'-d',classes,...javaFiles,
    path.join(root,'test/CouiKotlinHttpLogStub.java'),path.join(sourceDir,'NetworkHttp.java')]);
  const runtime=[classes,std,annotations,coroutines,gson].join(path.delimiter);
  run(java,['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',runtime,'-d',classes,
    source,images,identity,geometry,provider,contextBoundary,buildBoundary,geocoderBoundary,parkingCoordinates,
    path.join(sourceDir,'CouiParkingAddressResolver.kt'),path.join(sourceDir,'AndroidParkingGeocoder.kt'),
    path.join(root,'test/CouiParkingAddressContract.kt'),path.join(sourceDir,'CouiMapTileGeometry.kt'),path.join(sourceDir,'CouiMapInertia.kt'),path.join(sourceDir,'CouiMapTileSource.kt'),path.join(sourceDir,'CouiMapTileQueue.kt'),path.join(sourceDir,'CouiMapStaticMap.kt'),
    ...(existsSync(path.join(sourceDir,'CouiMapImage.kt')) ? [path.join(sourceDir,'CouiMapImage.kt')] : []),
    path.join(root,'test/CouiMapCacheContract.kt'),path.join(root,'test/CouiMapImageContract.kt')]);
  run(java,['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiMapCacheContractKt']);
  run(java,['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiMapImageContractKt']);
} finally {
  const resolved=path.resolve(temp);
  assert.equal(path.dirname(resolved),path.resolve(tmpdir()));
  assert.ok(path.basename(resolved).startsWith('coui-map-cache-'));
  rmSync(resolved,{recursive:true,force:true});
}