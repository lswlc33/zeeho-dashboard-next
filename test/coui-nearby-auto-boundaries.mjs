// 专属替身：执行生产 Kotlin 的 effect、权限、前后台与状态流；所有身份和信号均为合成值。
import base from './coui-widget-nearby-boundaries.mjs';
export default {
  'android/content/Context.java': `package android.content;
import java.util.*;
public class Context {
 private final Context app;
 public static final int MODE_PRIVATE=0;
 public static final Map<String,Boolean> preferences=new HashMap<>();
 public static final Set<String> granted=new HashSet<>();
 static {granted.add("android.permission.BLUETOOTH_SCAN");granted.add("android.permission.BLUETOOTH_CONNECT");}
 public Context(){app=this;} public Context(Context app){this.app=app;}
 public Context getApplicationContext(){return app;}
 public int checkSelfPermission(String permission){return granted.contains(permission)?0:-1;}
 public SharedPreferences getSharedPreferences(String name,int mode){return new SharedPreferences();}
 public static class SharedPreferences {
  public boolean getBoolean(String key,boolean fallback){return preferences.getOrDefault(key,fallback);}
  public Editor edit(){return new Editor();}
 }
 public static class Editor {
  String key;boolean value;
  public Editor putBoolean(String key,boolean value){this.key=key;this.value=value;return this;}
  public boolean commit(){preferences.put(key,value);return true;}
 }
}`,
  'android/content/pm/PackageManager.java': 'package android.content.pm; public class PackageManager {public static final int PERMISSION_GRANTED=0;}',
  'AndroidOsBoundary.kt': `package android.os
class Handler(looper:Looper)
class Looper {companion object {fun getMainLooper()=Looper()}}
object Build {object VERSION {var SDK_INT=31}}
`,
  'ComposeBoundary.kt': `package androidx.compose.runtime
import kotlin.reflect.KProperty
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
@Target(AnnotationTarget.FUNCTION,AnnotationTarget.TYPE) annotation class Composable
class MutableState<T>(var value:T)
operator fun <T> MutableState<T>.getValue(owner:Any?,p:KProperty<*>)=value
operator fun <T> MutableState<T>.setValue(owner:Any?,p:KProperty<*>,v:T){value=v}
fun <T> mutableStateOf(v:T)=MutableState(v)
fun mutableIntStateOf(v:Int)=MutableState(v)
fun mutableLongStateOf(v:Long)=MutableState(v)
@OptIn(InternalCoroutinesApi::class)
object ComposeProbe : CoroutineDispatcher(), Delay {
 var cursor=0
 var now=0L
 val remembered=mutableMapOf<Int,Pair<List<Any?>,Any?>>()
 val launches=mutableListOf<List<Any?>>()
 private val effects=mutableMapOf<Int,Pair<List<Any?>,()->Unit>>()
 private val jobs=mutableMapOf<Int,Pair<List<Any?>,Job>>()
 private val timed=mutableListOf<Pair<Long,CancellableContinuation<Unit>>>()
 private val scope=CoroutineScope(SupervisorJob()+this)
 override fun dispatch(context:CoroutineContext,block:Runnable){block.run()}
 override fun scheduleResumeAfterDelay(timeMillis:Long,continuation:CancellableContinuation<Unit>){timed+=now+timeMillis to continuation}
 override fun invokeOnTimeout(timeMillis:Long,block:Runnable,context:CoroutineContext):DisposableHandle=error("No timeout expected")
 fun advance(ms:Long){now+=ms;val due=timed.filter{it.first<=now};timed.removeAll(due.toSet());due.forEach{if(it.second.isActive)it.second.resume(Unit){_,_,_->}}}
 fun begin(){cursor=0}
 fun reset(){effects.values.toList().forEach{it.second()};effects.clear();jobs.values.toList().forEach{it.second.cancel()};jobs.clear();remembered.clear();launches.clear();timed.clear();cursor=0;now=0}
 fun effect(index:Int,keys:List<Any?>,effect:DisposableEffectScope.()->Unit){
  if(effects[index]?.first==keys)return
  effects.remove(index)?.second?.invoke()
  val scope=DisposableEffectScope();scope.effect();effects[index]=keys to scope.dispose
 }
 fun launch(index:Int,keys:List<Any?>,block:suspend ()->Unit){
  launches+=keys
  if(jobs[index]?.first==keys)return
  jobs.remove(index)?.second?.cancel()
  jobs[index]=keys to scope.launch{block()}
 }
}
@Suppress("UNCHECKED_CAST") fun <T> remember(vararg keys:Any?,calculation:()->T):T {
 val index=ComposeProbe.cursor++;val k=keys.toList();val old=ComposeProbe.remembered[index]
 if(old!=null&&old.first==k)return old.second as T
 return calculation().also{ComposeProbe.remembered[index]=k to it}
}
fun <T> rememberUpdatedState(value:T)=remember{mutableStateOf(value)}.also{it.value=value}
class DisposableEffectScope {var dispose:()->Unit={};fun onDispose(block:()->Unit){dispose=block}}
fun DisposableEffect(vararg keys:Any?,effect:DisposableEffectScope.()->Unit){ComposeProbe.effect(ComposeProbe.cursor++,keys.toList(),effect)}
fun LaunchedEffect(vararg keys:Any?,block:suspend ()->Unit){ComposeProbe.launch(ComposeProbe.cursor++,keys.toList(),block)}
`,
  'ActivityContractBoundary.kt': `package androidx.activity.result.contract
object ActivityResultContracts {class RequestMultiplePermissions}
`,
  'ActivityComposeBoundary.kt': `package androidx.activity.compose
import android.content.Context
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.remember
object PermissionProbe {
 val requests=mutableListOf<List<String>>()
 var result:((Map<String,Boolean>)->Unit)?=null
 fun answer(granted:List<String>){Context.granted.addAll(granted);result?.invoke(granted.associateWith{true})}
}
class Launcher(var callback:(Map<String,Boolean>)->Unit) {
 fun launch(permissions:Array<String>){PermissionProbe.requests+=permissions.toList();PermissionProbe.result=callback}
}
fun rememberLauncherForActivityResult(contract:ActivityResultContracts.RequestMultiplePermissions,callback:(Map<String,Boolean>)->Unit)=remember{Launcher(callback)}.also{it.callback=callback}
`,
  'LifecycleBoundary.kt': `package androidx.lifecycle
class Lifecycle {
 enum class State {INITIALIZED,STARTED,RESUMED;fun isAtLeast(s:State)=ordinal>=s.ordinal}
 enum class Event {ON_PAUSE,ON_STOP,ON_RESUME}
 var currentState=State.RESUMED
 private val observers=mutableListOf<LifecycleEventObserver>()
 fun addObserver(observer:LifecycleEventObserver){observers+=observer}
 fun removeObserver(observer:LifecycleEventObserver){observers-=observer}
 fun emit(event:Event){currentState=if(event==Event.ON_RESUME)State.RESUMED else State.STARTED;observers.toList().forEach{it.onStateChanged(this,event)}}
}
fun interface LifecycleEventObserver {fun onStateChanged(owner:Any?,event:Lifecycle.Event)}
class LifecycleOwner {val lifecycle=Lifecycle()}
`,
  'WidgetNearbyBoundary.kt': base['WidgetNearbyBoundary.kt'].slice(0, base['WidgetNearbyBoundary.kt'].indexOf('internal class CouiRepository')) + `
internal class CouiRepository(initial:CouiState) {val state=kotlinx.coroutines.flow.MutableStateFlow(initial)}
internal class NearbyVehicle(c:Context,h:Handler) {
 companion object {
  var latest:NearbyVehicle?=null;var beginCount=0;var stopCount=0
  fun address(raw:String?):String {
   val v=raw.orEmpty().trim().replace('-',':').uppercase()
   return if(Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}").matches(v)&&v!="00:00:00:00:00:00"&&v!="FF:FF:FF:FF:FF:FF")v else ""
  }
  fun broadcastName(raw:String?)=raw.orEmpty().trim().takeIf{Regex("ZEEHO-[A-Za-z0-9]{4,32}",RegexOption.IGNORE_CASE).matches(it)}.orEmpty()
 }
 var callback:((Int)->Unit)?=null
 var currentGuard:(()->Boolean)?=null
 var active=false
 init {latest=this}
 fun resume(){}
 fun stop(){if(active)stopCount++;active=false}
 fun recheck(){if(active&&currentGuard?.invoke()!=true)stop()}
 fun begin(nav:String,request:Int,frame:Long,mac:String,name:String,current:()->Boolean,result:(Int)->Unit){beginCount++;currentGuard=current;if(current()){callback=result;active=true}}
 // 强制保留并投递已取消的回调，验证 Kotlin 自身的租约闸门。
 fun emit(rssi:Int){if(currentGuard?.invoke()==true)callback?.invoke(rssi)}
 fun late(rssi:Int){callback?.invoke(rssi)}
}
`,
};
