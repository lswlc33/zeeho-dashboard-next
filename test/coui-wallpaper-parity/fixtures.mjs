// 本测试替换 Android UI/存储边界，编译执行生产 WallpaperActivity/LocalPackage/Wire/Receipt。
export const javaFixtures = {
'io/github/lswlc33/zeehowebnext/NativeStore.java': `package io.github.lswlc33.zeehowebnext;
import android.content.Context;
import java.util.Objects;
public final class NativeStore {
 public static final Object LOCK = new Object();
 public static Session current; public static boolean changing;
 public static final class Session {
  public final String accountId,token,uid,vin,name,vehicleAccountId,vehicleToken,vehicleUid;
  public final long epoch,vehicleEpoch;
  public Session(String a,String t,String u,String v,String n,String o,String ot,String ou,long e,long ve) {
   accountId=a;token=t;uid=u;vin=v;name=n;vehicleAccountId=o;vehicleToken=ot;vehicleUid=ou;epoch=e;vehicleEpoch=ve;
  }
  boolean vehicleReady() { return !vin.isEmpty() && !vehicleToken.isEmpty() && !vehicleAccountId.isEmpty(); }
 }
 public static Session receiptSnapshot() { return changing?null:current; }
 public static int receiptState(Session s) { return changing?0:same(s,current)?1:-1; }
 public static boolean sameAccount(Context c,Session s) { return s!=null&&current!=null&&s.epoch==current.epoch&&s.accountId.equals(current.accountId)&&s.token.equals(current.token)&&s.uid.equals(current.uid); }
 public static boolean sameVehicle(Context c,Session s) { return !changing&&same(s,current); }
 public static String vin(Context c) { return current==null?"":current.vin; }
 private static boolean same(Session a,Session b) { return a!=null&&b!=null&&a.epoch==b.epoch&&a.vehicleEpoch==b.vehicleEpoch&&a.accountId.equals(b.accountId)&&a.token.equals(b.token)&&a.uid.equals(b.uid)&&a.vin.equals(b.vin)&&a.vehicleAccountId.equals(b.vehicleAccountId)&&a.vehicleToken.equals(b.vehicleToken)&&a.vehicleUid.equals(b.vehicleUid); }
}`,
'io/github/lswlc33/zeehowebnext/InductiveUi.java': `package io.github.lswlc33.zeehowebnext;
import android.app.Activity; import android.content.Context; import android.widget.*;
final class InductiveUi {
 int page; InductiveUi(Activity a) {} static void applyTheme(Activity a) {} void window() {} int dp(int n){return n;}
 LinearLayout column(){return null;} void title(LinearLayout p,String s,int n,boolean b){}
 TextView text(LinearLayout p,String s,int n,boolean b){return null;} Button button(LinearLayout p,int id,boolean b){return null;}
}`,
'io/github/lswlc33/zeehowebnext/VehicleP2pConnection.java': `package io.github.lswlc33.zeehowebnext;
import android.content.Context; import android.os.Handler; import java.net.Socket; import java.io.IOException;
import io.github.lswlc33.zeehowebnext.vehiclelink.CastProfile;
final class VehicleP2pConnection {
 interface Listener { void onConnected(long job,Connection c); void onError(long job,String code); }
 static final class Connection { String carIp; Socket newSocket() throws IOException {throw new IOException("fixture");} }
 VehicleP2pConnection(Context c,Handler h,Listener l){} static boolean hasPermission(Context c){return false;}
 static String permission(Context c){return "fixture";} void close(){} void begin(CastProfile p,String ip,long job,java.util.function.BooleanSupplier fresh){}
}`,
};
export const runtimeFixtures = {
'android/content/Context.java': `package android.content; public class Context {}`,
'android/content/Intent.java': `package android.content; import java.util.*; public class Intent {
 private final Map<String,String> extra=new HashMap<>(); public Intent(){} public Intent(Context c,Class<?> type){}
 public Intent putExtra(String key,String value){extra.put(key,value);return this;} public String getStringExtra(String key){return extra.get(key);}
}`,
};
export const repositoryFixture = `package io.github.lswlc33.zeehowebnext
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
class CouiRepository(initial: CouiState) {
 val state = MutableStateFlow(initial)
 val replies = java.util.ArrayDeque<CouiReply>()
 val writes = mutableListOf<Pair<String, JSONObject>>()
 var beforeCapture: ((String) -> Unit)? = null
 fun reset(next: CouiState) { state.value=next; replies.clear(); writes.clear(); beforeCapture=null }
 suspend fun call(id:String, values:Map<String,String> = emptyMap(), body:JSONObject? = null, isCurrent:(() -> Boolean)? = null):CouiReply {
  check(isCurrent!=null) { "cloud mutation must supply mutex guard" }
  beforeCapture?.invoke(id)
  if (!isCurrent()) return CouiReply(ok=false, code="STALE")
  writes += id to (body ?: JSONObject())
  return if(replies.isEmpty()) CouiReply(ok=true) else replies.removeFirst()
 }
}
`;
