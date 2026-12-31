// Appended to the complete production wallPublishImages function. No real network/graphics.
private var hook:(String,FixtureConnection)->Unit={_,_->}
private val opened=mutableListOf<FixtureConnection>()
private var checks=0
private val failures=mutableListOf<String>()
private fun verify(value:Boolean,label:String){checks++;if(!value)failures+=label}
private class FixtureConnection(url:URL):HttpURLConnection(url){
 var closed=false
 var closes=0
 override fun connect()=Unit
 override fun usingProxy()=false
 override fun disconnect(){closed=true;closes++}
 override fun getResponseCode():Int {hook("headers",this);return 200}
 override fun getContentLengthLong()=3L
 override fun getInputStream():InputStream=object:ByteArrayInputStream(byteArrayOf(1,2,3)){
  override fun read(bytes:ByteArray,offset:Int,length:Int):Int{hook("read",this@FixtureConnection);return super.read(bytes,offset,length)}
 }
}
private fun reset(){hook={_,_->};android.graphics.GraphicsFixture.encoded={};opened.clear()}
fun main(){
 URL.setURLStreamHandlerFactory{protocol->check(protocol=="https"){"Real network blocked"};object:URLStreamHandler(){
  override fun openConnection(url:URL):URLConnection{check(url.host=="original-fixture.invalid"){"Real host blocked"};return FixtureConnection(url).also{opened+=it}}
 }}
 reset();val active=CouiFeatureRequestScope();val result=images(active)
 verify(result!=null&&result.second!=null,"active page prepares both original images")
 verify(opened.map{it.url.path}==listOf("/main","/speed"),"normal two-image order")
 verify(opened.all{it.closed&&it.closes==1&&!it.instanceFollowRedirects},"normal originals disconnect exactly once and reject redirects")
 reset();val closed=CouiFeatureRequestScope().also{it.close()};runCatching{images(closed)}
 verify(opened.isEmpty(),"closed page must not open original connection")
 for(stage in listOf("headers","read")){
  reset();val lease=CouiFeatureRequestScope();var disconnectedInside=false
  hook={event,connection->if(event==stage){lease.close();disconnectedInside=connection.closed}}
  val aborted=runCatching{images(lease)}
  verify(disconnectedInside,"close immediately disconnects in-flight original at $stage")
  verify(opened.map{it.url.path}==listOf("/main"),"close at $stage cannot start second original")
  verify(aborted.getOrNull()==null,"close at $stage cannot produce publish images")
  verify(opened.all{it.closed&&it.closes==1},"close/release disconnect exactly once at $stage")
 }
 reset();val between=CouiFeatureRequestScope();android.graphics.GraphicsFixture.encoded={between.close()}
 runCatching{images(between)}
 verify(opened.map{it.url.path}==listOf("/main"),"page closes after first encode: second original never opens")
 check(failures.isEmpty()){failures.joinToString("; ")}
 println("PASS wallpaper originals lease: $checks checks, full production function with synthetic HTTPS/graphics only")
}
