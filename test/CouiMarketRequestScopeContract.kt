// Appended to the actual MarketApi class; every URL is intercepted locally.
private var requests=mutableListOf<String>()
private var onHeaders:(String)->Unit={}
private var responseStatus:(String)->Int={200}
private var responseBytes:((String)->ByteArray)?=null
private var disconnected=0
private fun cancelled(action:()->Unit):Boolean=try{action();false}catch(_:CancellationException){true}
fun main(){
 URL.setURLStreamHandlerFactory { protocol ->
  check(protocol=="https"){"Real network blocked"}
  object:java.net.URLStreamHandler(){override fun openConnection(url:URL):java.net.URLConnection {
   requests+=url.path
   return object:HttpURLConnection(url){
    override fun connect()=Unit
    override fun usingProxy()=false
    override fun disconnect(){disconnected++}
    override fun getResponseCode():Int{onHeaders(url.path);return responseStatus(url.path)}
    override fun getInputStream():java.io.InputStream=java.io.ByteArrayInputStream(responseBytes?.invoke(url.path) ?: (if(url.path=="/session")"{\"token\":\"synthetic-market-ticket-123456789\",\"expiresAt\":9999999999999}" else "{}").toByteArray())
   }
  }}
 }
 var current=false
 val lease=CouiFeatureRequestScope()
 val api=testApi({current},lease)
 check(cancelled{api.config("https://synthetic.invalid")}){"Leaving page must reject public config GET"}
 check(requests.isEmpty()){"Stale config opened a connection"}
 current=true
 api.replies("https://synthetic.invalid","synthetic-account-token")
 val before=requests.size
 api.replies("https://synthetic.invalid","synthetic-account-token")
 check(requests.size==before){"Repeated read should use the local response cache"}
 current=false
 check(cancelled{api.replies("https://synthetic.invalid","synthetic-account-token")}){"Cached session must still reject stale GET"}
 check(requests.size==before){"Cached session sent request after leaving page"}
 current=true
 val closedBefore=disconnected
 onHeaders={lease.close()}
 check(cancelled{api.config("https://synthetic.invalid")}){"In-flight close must cancel config"}
 check(disconnected>closedBefore){"Page close must disconnect in-flight connection"}
 val after=requests.size
 check(cancelled{api.config("https://synthetic.invalid")})
 check(requests.size==after){"Closed page lease opened a new request"}
 val root=CouiFeatureRequestScope()
 val tab=root.child()
 val thumbnail=tab.child()
 val inbox=root.child()
 val tabApi=testApi({true},tab)
 tabApi.replies("https://synthetic.invalid","synthetic-account-token-2")
 tabApi.followAuthor("https://synthetic.invalid","synthetic-account-token-2","0123456789abcdef0123456789abcdef",true)
 requests.clear()
 val retryBefore=requests.size
 responseStatus={path->if(path=="/me/replies")401 else 200}
 onHeaders={path->if(path=="/me/replies")tab.close()}
 check(cancelled{tabApi.replies("https://synthetic.invalid","synthetic-account-token-2")}){"401 after leaving the tab must cancel"}
 check(requests.drop(retryBefore)==listOf("/me/replies")){"401 launched session or retry after close"}
 check(!tab.isActive && !thumbnail.isActive && root.isActive && inbox.isActive){"Closing a tab must close descendants, not root or siblings"}
 val reentered=root.child()
 val thumbnailApi=testApi({true},reentered.child())
 val childCloseBefore=disconnected
 onHeaders={root.close()}
 check(cancelled{thumbnailApi.image("https://synthetic.invalid/fixture.png")}){"Root close must cancel descendant image connection"}
 check(disconnected==childCloseBefore+1 && !reentered.isActive && !inbox.isActive){"Root close must disconnect its descendants exactly once"}
 onHeaders={}
 responseBytes={ByteArray(3*1024*1024+1)}
 check(runCatching{testApi({true},CouiFeatureRequestScope()).image("https://synthetic.invalid/large.png")}.isFailure){"Thumbnail must preserve 3MiB cap"}
 println("PASS market GET/cached-session/401/no-retry, tab/root/thumbnail cancellation and image cap (synthetic HTTPS only)")
}
