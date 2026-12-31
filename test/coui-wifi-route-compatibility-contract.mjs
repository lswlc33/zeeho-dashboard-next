// 离线编译生产 helper 和生产手动路由；低版本桩对高版本 API 直接抛出链接错误。
import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const binary = name => path.join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
for (const name of ['java', 'javac']) assert.ok(existsSync(binary(name)), '缺少本机 JDK：' + binary(name));
for (const name of ['CouiWallpaperManualRoute.java', 'VehicleP2pConnection.java', 'WallpaperTransferJobs.java']) {
  const text = readFileSync(path.join(source, name), 'utf8');
  assert.doesNotMatch(text, /new\s+IpPrefix\s*\(|\.hasGateway\s*\(/, name + ' 不得重新引入新 API');
  assert.match(text, /Build\.VERSION\.SDK_INT\s*>=\s*33\s*\?\s*\w+\.getType\(\)/, name + ' getType 必须受版本保护');
  for (const method of ['contains', 'localAddress', 'safeRoute', 'legacyUnicast'])
    assert.ok(text.includes('WifiRouteCompatibility.' + method + '('), name + ' 必须使用实际受测 helper：' + method);
}
const temp = mkdtempSync(path.join(tmpdir(), 'coui-wifi-route-'));
const files = [];
function put(name, text) {
  const file = path.join(temp, name); mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, text); files.push(file);
}
function run(name, args) {
  const result = spawnSync(binary(name), args, { encoding: 'utf8', timeout: 60000, windowsHide: true });
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.error) throw result.error;
  assert.equal(result.status, 0, result.stderr || name + ' 失败');
}
try {
  put('android/os/Build.java', `package android.os; public final class Build { public static final class VERSION { public static int SDK_INT; } }`);
  put('android/content/Context.java', `package android.content;
    import android.net.ConnectivityManager; import android.net.wifi.WifiManager;
    public final class Context {
      public static final String CONNECTIVITY_SERVICE="connectivity", WIFI_SERVICE="wifi";
      private final ConnectivityManager cm; private final WifiManager wm;
      public Context(ConnectivityManager cm, WifiManager wm){this.cm=cm;this.wm=wm;}
      public Context getApplicationContext(){return this;}
      public Object getSystemService(String key){return CONNECTIVITY_SERVICE.equals(key)?cm:wm;}
    }`);
  put('android/net/IpPrefix.java', `package android.net; import java.net.*;
    public final class IpPrefix {
      private final InetAddress address; private final int prefix;
      // 刻意不提供 API33 的 InetAddress 构造器和 contains 方法。
      public IpPrefix(String text){try {String[] parts=text.split("/");address=InetAddress.getByName(parts[0]);prefix=Integer.parseInt(parts[1]);}catch(Exception e){throw new AssertionError(e);}}
      public InetAddress getAddress(){return address;} public int getPrefixLength(){return prefix;}
    }`);
  put('android/net/LinkAddress.java', `package android.net; import java.net.*;
    public final class LinkAddress { private final InetAddress address; private final int prefix;
      public LinkAddress(String address,int prefix){try{this.address=InetAddress.getByName(address);}catch(Exception e){throw new AssertionError(e);}this.prefix=prefix;}
      public InetAddress getAddress(){return address;} public int getPrefixLength(){return prefix;}
    }`);
  put('android/net/RouteInfo.java', `package android.net; import java.net.*; import java.math.BigInteger; import android.os.Build;
    public final class RouteInfo {
      public static final int RTN_UNICAST=1; public static int modernTypeCalls;
      private final IpPrefix destination; private final InetAddress gateway; private final String iface; private final int type;
      public String description;
      public RouteInfo(String prefix,String gateway,String iface,int type){this.destination=new IpPrefix(prefix);try{this.gateway=InetAddress.getByName(gateway);}catch(Exception e){throw new AssertionError(e);}this.iface=iface;this.type=type;}
      public IpPrefix getDestination(){return destination;} public InetAddress getGateway(){return gateway;} public String getInterface(){return iface;}
      public int getType(){if(Build.VERSION.SDK_INT<33)throw new NoSuchMethodError("RouteInfo.getType API33");modernTypeCalls++;return type;}
      public boolean hasGateway(){throw new NoSuchMethodError("生产代码不应调用 hasGateway");}
      public boolean matches(InetAddress target){return destination.getAddress().getAddress().length==target.getAddress().length && new BigInteger(1,destination.getAddress().getAddress()).shiftRight(32-destination.getPrefixLength()).equals(new BigInteger(1,target.getAddress()).shiftRight(32-destination.getPrefixLength()));}
      // AOSP 8–10 无 mtu；11–12 附 mtu。与已读取的 RouteInfo.java 保持一致。
      public String toString(){if(description!=null)return description;String text=destination.getAddress().getHostAddress()+"/"+destination.getPrefixLength();
        if(type==7)text+=" unreachable";else if(type==9)text+=" throw";else{text+=" -> "+gateway.getHostAddress()+(iface==null?"":" "+iface);if(type!=1)text+=" unknown type "+type;}
        return text+(Build.VERSION.SDK_INT>=30?" mtu 0":"");}
    }`);
  put('android/net/LinkProperties.java', `package android.net; import java.util.*;
    public final class LinkProperties { private final List<LinkAddress> addresses; private final List<RouteInfo> routes;
      public LinkProperties(String source,int prefix,RouteInfo...routes){addresses=Collections.singletonList(new LinkAddress(source,prefix));this.routes=Arrays.asList(routes);}
      public List<LinkAddress> getLinkAddresses(){return addresses;} public List<RouteInfo> getRoutes(){return routes;}
    }`);
  put('android/net/NetworkCapabilities.java', `package android.net; import android.net.wifi.WifiInfo; import android.os.Build;
    public final class NetworkCapabilities { public static final int TRANSPORT_WIFI=1,TRANSPORT_VPN=4,NET_CAPABILITY_NOT_VPN=15;
      private final boolean wifi,vpn,notVpn;private final WifiInfo info;
      public NetworkCapabilities(boolean wifi,boolean vpn,boolean notVpn,WifiInfo info){this.wifi=wifi;this.vpn=vpn;this.notVpn=notVpn;this.info=info;}
      public boolean hasTransport(int transport){return transport==TRANSPORT_WIFI?wifi:transport==TRANSPORT_VPN&&vpn;}
      public boolean hasCapability(int capability){return capability==NET_CAPABILITY_NOT_VPN&&notVpn;}
      public Object getTransportInfo(){if(Build.VERSION.SDK_INT<29)throw new NoSuchMethodError("getTransportInfo API29");return info;}
    }`);
  put('android/net/Network.java', `package android.net; import java.net.*; import java.io.*; import javax.net.SocketFactory;
    public final class Network { public static int createdSockets; final NetworkCapabilities caps; final LinkProperties link;
      public Network(NetworkCapabilities caps,LinkProperties link){this.caps=caps;this.link=link;}
      public SocketFactory getSocketFactory(){return new SocketFactory(){public Socket createSocket(){createdSockets++;return new Socket();}
        public Socket createSocket(String h,int p)throws IOException{throw new AssertionError();}public Socket createSocket(String h,int p,InetAddress l,int q)throws IOException{throw new AssertionError();}
        public Socket createSocket(InetAddress h,int p)throws IOException{throw new AssertionError();}public Socket createSocket(InetAddress h,int p,InetAddress l,int q)throws IOException{throw new AssertionError();}};}
    }`);
  put('android/net/ConnectivityManager.java', `package android.net;
    public final class ConnectivityManager {private final Network[] networks;public ConnectivityManager(Network...networks){this.networks=networks;}
      public Network[] getAllNetworks(){return networks;}public NetworkCapabilities getNetworkCapabilities(Network n){return n.caps;}public LinkProperties getLinkProperties(Network n){return n.link;}}
  `);
  put('android/net/wifi/WifiInfo.java', `package android.net.wifi; import java.net.*;
    public final class WifiInfo {private final String ssid;private final int ip;public WifiInfo(String ssid,String address){this.ssid=ssid;try{byte[] b=InetAddress.getByName(address).getAddress();ip=(b[0]&255)|((b[1]&255)<<8)|((b[2]&255)<<16)|((b[3]&255)<<24);}catch(Exception e){throw new AssertionError(e);}}
      public String getSSID(){return ssid;}public int getIpAddress(){return ip;}}
  `);
  put('android/net/wifi/WifiManager.java', `package android.net.wifi;public final class WifiManager {private final WifiInfo info;public WifiManager(WifiInfo info){this.info=info;}public WifiInfo getConnectionInfo(){return info;}}`);
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  run('javac', ['-encoding', 'UTF-8', '--release', '8', '-d', classes, ...files,
    path.join(source, 'CouiWallpaperManualRoute.java'),
    path.join(root, 'test/WifiRouteCompatibilityContract.java')]);
  run('java', ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', classes, 'io.github.lswlc33.zeehowebnext.WifiRouteCompatibilityContract']);
} finally { rmSync(temp, { recursive: true, force: true }); }
