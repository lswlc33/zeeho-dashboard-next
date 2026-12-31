package io.github.lswlc33.zeehowebnext;

import android.Manifest;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Synthetic identities and MACs only. No account, hardware, or vehicle validation. */
public final class CouiControllerContract {
    private static final String MAC = "02:00:00:00:00:01";
    private static final UUID OTHER_SERVICE = UUID.fromString("00001111-0000-1000-8000-00805f9b34fb");
    private static final UUID OTHER_WRITE = UUID.fromString("00002222-0000-1000-8000-00805f9b34fb");
    private static int checks;
    private static void check(boolean yes, String message) { checks++; if (!yes) throw new AssertionError(message); }
    private static void eq(Object expected, Object actual, String message) { check(Objects.equals(expected, actual), message + " expected=" + expected + " actual=" + actual); }
    private static String hex(byte[] bytes) { StringBuilder out = new StringBuilder(); for (byte value : bytes) out.append(String.format(Locale.ROOT,"%02X",value & 255)); return out.toString(); }

    private static final class Fixture implements AutoCloseable {
        final Context app = new Context();
        final NativeStore.Session frame = new NativeStore.Session();
        final AtomicBoolean eligible = new AtomicBoolean(true);
        final List<JSONObject> values = new ArrayList<>();
        final CouiControllerSession session;
        Fixture() {
            Handler.reset(); NativeStore.reset(); InductiveKeyManager.reset(); BluetoothDevice.reset();
            BluetoothGattCharacteristic.duringSetValue = null; Build.VERSION.SDK_INT = 33;
            BluetoothManager.instance = new BluetoothManager(); NativeStore.active = frame;
            session = new CouiControllerSession(app, frame, eligible::get, values::add); Handler.drain();
        }
        JSONObject value() { return values.get(values.size()-1); }
        BluetoothAdapter adapter() { return BluetoothManager.instance.adapter; }
        BluetoothGatt connect() {
            session.connect(" 02:00:00:00:00:01 "); Handler.drain();
            BluetoothGatt result = BluetoothDevice.latest; check(result != null, "manual connection created");
            result.connected(); Handler.drain(); return result;
        }
        BluetoothGatt automatic() {
            adapter().devices.put(MAC,new BluetoothDevice("K1-synthetic-auto",MAC));
            session.connectAutomatically(); Handler.drain();
            adapter().scanner.result("K1-synthetic-auto",MAC,-40); Handler.drain(); Handler.advance(12000);
            BluetoothGatt result = BluetoothDevice.latest; check(result != null,"automatic connection created after complete scan");
            return result;
        }
        BluetoothGattCharacteristic discover(BluetoothGatt gatt, UUID service, UUID uuid, int properties) {
            BluetoothGattService found = new BluetoothGattService(service);
            BluetoothGattCharacteristic characteristic = new BluetoothGattCharacteristic(uuid, properties);
            found.chars.add(characteristic); gatt.services.add(found); gatt.discovered(); Handler.drain(); return characteristic;
        }
        BluetoothGattCharacteristic ready(BluetoothGatt gatt, int properties) {
            return discover(gatt, CouiControllerProtocol.SERVICE, CouiControllerProtocol.WRITE, properties);
        }
        @Override public void close() { session.close(); Handler.drain(); }
    }

    private static void protocol() {
        for (int v=0;v<3;v++) for (int c=0;c<9;c++) {
            byte[] value = CouiControllerProtocol.command(v,c);
            eq(13,value.length,"fixed frame size");
            eq("6AA5007057457776656E",hex(Arrays.copyOf(value,10)),"fixed frame prefix");
            eq(v+1,value[10]&255,"voltage preset"); eq(c<8?c+1:15,value[11]&255,"current preset");
            eq(0x39,value[12]&255,"fixed frame suffix");
            value[0]=0; eq(0x6a,CouiControllerProtocol.command(v,c)[0]&255,"defensive command allocation");
        }
        eq("6AA5007057457776656E030839",hex(CouiControllerProtocol.command(2,7)),"pictured command is existing 72V/120A preset");
        for (int bad : new int[]{-1,3,9,Integer.MIN_VALUE,Integer.MAX_VALUE}) check(CouiControllerProtocol.command(bad,0)==null,"reject invalid voltage");
        for (int bad : new int[]{-1,9,Integer.MIN_VALUE,Integer.MAX_VALUE}) check(CouiControllerProtocol.command(0,bad)==null,"reject invalid current");
        eq("AA:BB:CC:DD:EE:FF",CouiControllerProtocol.address(" aa:bb:cc:dd:ee:ff "),"manual MAC normalization");
        for (String bad : new String[]{null,"","AABBCCDDEEFF","a:b:c:d:e:f","02:00:00:00:00:01;","02:00:00:00:00:GG"}) eq("",CouiControllerProtocol.address(bad),"reject malformed MAC");
        for (String name : new String[]{"cfmoto-synthetic"," C f Mo To - synthetic ","cfmoto","CFMOTO_synthetic","ZEEHOK1-synthetic","zeehok1","K1","K1-synthetic","K1_test"}) check(CouiControllerProtocol.candidateName(name),"allowed controller name "+name);
        for (String name : new String[]{null,"","Headphones","K123","my-K1","ZEEHOK10-synthetic","ZEEHOK2-synthetic","zeehok2","K2","K2-test","K2_test"}) check(!CouiControllerProtocol.candidateName(name),"unsupported controller name "+name);
        eq(CouiControllerProtocol.DeviceKind.CFMOTO,CouiControllerProtocol.nameKind(" C\tf M O T O\u00a0-synthetic "),"legacy name ignores case and Unicode whitespace");
        for (String k2 : new String[]{"ZEEHOK2-synthetic","K2","k2_synthetic"}) for (String allowed : new String[]{"K1","CFMoto-synthetic",null}) {
            eq(CouiControllerProtocol.DeviceKind.K2,CouiControllerProtocol.deviceKind(k2,allowed),"broadcast K2 vetoes cached name");
            eq(CouiControllerProtocol.DeviceKind.K2,CouiControllerProtocol.deviceKind(allowed,k2),"cached K2 vetoes broadcast name");
        }
        eq(CouiControllerProtocol.DeviceKind.K1,CouiControllerProtocol.deviceKind("CFMoto","K1"),"K1 wins allowed source disagreement");
        eq(CouiControllerProtocol.DeviceKind.K1,CouiControllerProtocol.deviceKind("K1","CFMoto"),"K1 wins reversed allowed disagreement");
        check(CouiControllerProtocol.uuid("1-1-1-1-1")==null,"reject UUID abbreviation");
    }

    private static String mac(int value) { return String.format(Locale.ROOT,"02:00:00:00:%02X:%02X",value >>> 8,value & 255); }
    private static void emit(Fixture f, String cached, String broadcast, String address, int rssi) {
        f.adapter().scanner.callback.onScanResult(1,new ScanResult(new BluetoothDevice(cached,address),rssi,
            broadcast == null ? null : new ScanRecord(broadcast))); Handler.drain();
    }
    private static void preference(Fixture f, String address, String name, String message) {
        eq(address,f.value().optString("preferredAddress","missing"),message+" address");
        eq(name,f.value().optString("preferredName","missing"),message+" name");
    }
    private static JSONObject found(Fixture f, String address) {
        JSONArray devices=f.value().optJSONArray("devices");
        for(int i=0;i<devices.length();i++)if(devices.getJSONObject(i).optString("address").equals(address))return devices.getJSONObject(i);
        throw new AssertionError("synthetic device missing: "+address);
    }

    private static void scan() {
        try (Fixture f = new Fixture()) {
            eq("idle",f.value().optString("state"),"construction stays idle"); eq(0,BluetoothDevice.connections,"no automatic connection");
            preference(f,"","","no initial preferred target");
            f.session.scan(); Handler.drain(); BluetoothLeScanner scanner=f.adapter().scanner;
            eq(1,scanner.starts,"explicit scan started"); ScanCallback old=scanner.callback;
            scanner.result("cfmoto-synthetic",MAC,-64);
            scanner.result("ZEEHOK1-synthetic",mac(2),-70);
            scanner.result("ZEEHOK2-synthetic",mac(3),-1);
            scanner.result("Headphones",mac(4),-20);
            scanner.result("cfmoto-synthetic",MAC,-51); Handler.drain();
            eq(2,f.value().optJSONArray("devices").length(),"only K1 and legacy candidates with dedupe");
            eq(-51,found(f,MAC).optInt("rssi"),"RSSI refreshed");
            preference(f,"","","provisional devices never select a target");
            Handler.advance(11999);
            eq("scanning",f.value().optString("state"),"scan lasts full twelve seconds");eq(0,scanner.stops,"no early scanner stop");
            scanner.result("K1-late-higher-address",mac(6),-40);
            scanner.result("K1-late-lower-address",mac(5),-40);Handler.drain();
            preference(f,"","","late K1 is still provisional before deadline");
            Handler.advance(1);eq(1,scanner.stops,"full scan timeout stops radio");
            eq("idle",f.value().optString("state"),"scan deadline returns to idle");
            eq("scan_complete",f.value().optString("reason"),"scan completion reason");
            preference(f,mac(5),"K1-late-lower-address","K1 strongest RSSI then stable address");
            check(!InductiveKeyManager.reserved,"scan deadline releases own lease");
            eq(0,BluetoothDevice.connections,"completed preference never connects");check(!f.value().optBoolean("sent"),"scan never writes");
            int events=f.values.size();old.onScanResult(1,new ScanResult(new BluetoothDevice("K1",MAC),-1,null));Handler.drain();
            old.onScanFailed(2);Handler.drain();eq(events,f.values.size(),"late scanner result and failure ignored");
        }
        try (Fixture f = new Fixture()) {
            f.session.scan();Handler.drain();f.session.connect(MAC);Handler.drain();
            eq("scanning",f.value().optString("state"),"manual MAC cannot interrupt scan window");
            eq("operation_busy",f.value().optString("reason"),"connection during scan is actionable busy");
            eq(0,BluetoothDevice.connections,"no connection before deadline");eq(0,f.adapter().scanner.stops,"busy connect keeps scan running");
            preference(f,"","","busy connection cannot select target");
            Handler.advance(12000);f.session.connect(MAC);Handler.drain();
            eq(Arrays.asList("scan","stop","connect"),BluetoothDevice.events,"explicit connect follows completed scanner stop");
            BluetoothDevice.latest.connected();Handler.drain();eq("discovering",f.value().optString("state"),"explicit connection discovers only");
            eq(0,BluetoothDevice.latest.writes,"connection never writes");
        }
        try (Fixture f = new Fixture()) {
            f.session.scan();Handler.drain();ScanCallback first=f.adapter().scanner.callback;
            emit(f,"K1-first",null,MAC,-20);Handler.advance(12000);preference(f,MAC,"K1-first","first scan preference");
            f.session.scan();Handler.drain();preference(f,"","","new scan clears previous preferred fields");
            eq(0,f.value().optJSONArray("devices").length(),"new scan clears prior candidates");
            int events=f.values.size();first.onScanFailed(2);Handler.drain();eq(events,f.values.size(),"retired scanner errors ignored");
            emit(f,"unknown-system-name","K1-synthetic",MAC,-30);
            eq(1,f.value().optJSONArray("devices").length(),"broadcast name checked despite nonempty unknown cache");
            Handler.advance(12000);preference(f,MAC,"K1-synthetic","advertised K1 is selected at completion");
        }
        for (boolean reverse : new boolean[]{false,true}) try (Fixture f = new Fixture()) {
            f.session.scan();Handler.drain();int[] order=reverse?new int[]{4,3,2}:new int[]{2,3,4};
            for(int n:order)emit(f,n==2?" C f Mo To - best ":"cfmoto-other",null,mac(n),n==4?-80:-50);
            emit(f,"ZEEHOK2-loud",null,mac(1),-1);
            preference(f,"","","legacy-only preference waits until completion");Handler.advance(12000);
            preference(f,mac(2)," C f Mo To - best ","legacy fallback sorted independently of arrival");
            eq(0,BluetoothDevice.connections,"legacy fallback never connects automatically");
        }
        try (Fixture f = new Fixture()) {
            f.session.scan();Handler.drain();emit(f,"K2",null,MAC,-1);emit(f,"Headphones",null,mac(2),-1);
            Handler.advance(12000);eq(0,f.value().optJSONArray("devices").length(),"unsupported scan results are not candidates");
            preference(f,"","","no eligible device means no preferred target");eq("scan_complete",f.value().optString("reason"),"empty scan still completes");
        }
        String[][] names={{"K1-cache","K2-advertised"},{"K2-cache","K1-advertised"},{"CFMoto-cache","ZEEHOK2-advertised"},
            {"ZEEHOK2-cache","CFMoto-advertised"},{"unknown-cache","K1-advertised"},{"K1-cache","unknown-advertised"},
            {"CFMoto-cache","K1-advertised"},{"K1-cache","CFMoto-advertised"},{null,"CFMoto-advertised"}};
        for(int i=0;i<names.length;i++)try(Fixture f=new Fixture()){
            f.session.scan();Handler.drain();emit(f,names[i][0],names[i][1],MAC,-20);Handler.advance(12000);
            eq(i<4?0:1,f.value().optJSONArray("devices").length(),"both name sources classify result "+i);
            preference(f,i<4?"":MAC,i<4?"":i==5||i==7?names[i][0]:names[i][1],"both name sources preferred result "+i);
        }
        try (Fixture f = new Fixture()) {
            f.session.scan();Handler.drain();emit(f,"K1-cache",null,MAC,-40);
            emit(f,"K1-cache","K2-broadcast",MAC,-20);eq(0,f.value().optJSONArray("devices").length(),"later K2 removes allowed-looking candidate");
            emit(f,"K1-cache",null,MAC,-1);eq(0,f.value().optJSONArray("devices").length(),"allowed update cannot erase K2 sighting");
            emit(f,"CFMoto-fallback",null,mac(2),-10);Handler.advance(12000);preference(f,"","","K1 sighting never silently downgrades after conflicting K2");
            f.session.connect(MAC);Handler.drain();eq("unsupported_device",f.value().optString("reason"),"manual MAC cannot bypass prior advertised K2");
            eq(0,BluetoothDevice.connections,"K2 sighting blocks GATT connection");
        }
        for (boolean stopFailure : new boolean[]{false,true}) try (Fixture f = new Fixture()) {
            f.session.scan();Handler.drain();emit(f,"K1",null,MAC,-40);
            if(stopFailure){f.adapter().scanner.rejectStop=true;Handler.advance(12000);}else{f.adapter().scanner.callback.onScanFailed(2);Handler.drain();}
            eq(stopFailure?"scan_stop_failed":"scan_failed",f.value().optString("reason"),"failed scan does not claim completion");
            preference(f,"","","failed scan has no preferred target");eq(0,BluetoothDevice.connections,"failed scan never connects");
            check(!InductiveKeyManager.reserved,"failed scan releases its lease");
        }
        try (Fixture f = new Fixture()) {
            f.session.scan();Handler.drain();for(int i=1;i<=80;i++)emit(f,"CFMoto-synthetic",null,mac(i),-i);
            emit(f,"K1-late-weak",null,mac(100),-127);Handler.advance(12000);
            eq(64,f.value().optJSONArray("devices").length(),"candidate list remains bounded");
            preference(f,mac(100),"K1-late-weak","legacy candidate flood cannot hide K1");
        }
    }

    private static void automaticScan() {
        for(boolean reverse:new boolean[]{false,true})try(Fixture f=new Fixture()){
            f.session.connectAutomatically();Handler.drain();BluetoothLeScanner scanner=f.adapter().scanner;
            ScanCallback callback=scanner.callback;emit(f,"CFMoto-loud",null,MAC,-1);
            f.session.send(2,7);Handler.drain();Handler.advance(6000);
            f.session.connectAutomatically();Handler.drain();
            eq(1,scanner.starts,"duplicate automatic request keeps original full scan");
            Handler.advance(5999);eq("scanning",f.value().optString("state"),"auto waits entire twelve seconds");
            eq(0,scanner.stops,"auto never stops scan early");eq(0,BluetoothDevice.connections,"no auto connection before deadline");
            int[] order=reverse?new int[]{3,2}:new int[]{2,3};
            for(int n:order)emit(f,"CFMoto-cache","K1-late-"+n,mac(n),-90);
            emit(f,"K2-louder",null,mac(4),0);preference(f,"","","auto preference remains provisional");
            Handler.advance(1);
            eq(Arrays.asList("scan","stop","connect"),BluetoothDevice.events,"auto connects only after successful full scan stop");
            eq("connecting",f.value().optString("state"),"automatic scan enters connecting");
            eq(mac(2),f.value().optString("address"),"late weak K1 beats loud legacy with stable address tie");
            preference(f,mac(2),"K1-late-2","auto publishes completed K1 preference");
            check(InductiveKeyManager.reserved,"scan-to-connect retains own lease");eq(0,InductiveKeyManager.releases,"no lease gap at auto handoff");
            BluetoothGatt g=BluetoothDevice.latest;eq(0,g.writes,"scan and auto connection never write queued settings");
            int events=f.values.size();callback.onScanResult(1,new ScanResult(new BluetoothDevice("K1-late",mac(5)),-1,null));
            callback.onScanFailed(3);Handler.drain();eq(events,f.values.size(),"late scan callbacks cannot affect automatic connection");
            f.session.connectAutomatically();Handler.drain();eq(1,BluetoothDevice.connections,"busy automatic request does not reconnect");
        }
        for(boolean reverse:new boolean[]{false,true})try(Fixture f=new Fixture()){
            f.session.connectAutomatically();Handler.drain();
            for(int n:reverse?new int[]{3,2}:new int[]{2,3})emit(f," C f Mo To - legacy ",null,mac(n),-40);
            f.adapter().devices.put(mac(2),new BluetoothDevice(null,mac(2)));
            Handler.advance(11999);eq(0,BluetoothDevice.connections,"legacy fallback also waits full window");Handler.advance(1);
            eq(mac(2),f.value().optString("address"),"automatic legacy fallback has stable ranking");
            eq(" C f Mo To - legacy ",f.value().optString("name"),"scanned legacy identity works with unknown current cache");
            eq(0,BluetoothDevice.latest.writes,"legacy auto connection does not write");
        }
        String[][] conflicts={{"K1-cache","K2-advertised"},{"K2-cache","K1-advertised"},
            {"CFMoto-cache","ZEEHOK2-advertised"},{"ZEEHOK2-cache","CFMoto-advertised"}};
        for(String[] names:conflicts)try(Fixture f=new Fixture()){
            f.session.connectAutomatically();Handler.drain();emit(f,names[0],names[1],MAC,0);
            emit(f,"K1-renamed",null,MAC,0);emit(f,"CFMoto-fallback",null,mac(2),-70);
            f.adapter().devices.put(mac(2),new BluetoothDevice("CFMoto-fallback",mac(2)));Handler.advance(12000);
            eq(mac(2),f.value().optString("address"),"K2 conflict and later rename cannot beat eligible fallback");
            eq(1,f.value().optJSONArray("devices").length(),"automatic candidates exclude conflicted K2");
            eq(1,BluetoothDevice.connections,"only non-K2 fallback connects");eq(0,BluetoothDevice.latest.writes,"K2 exclusion never writes");
        }
        for(int variant=0;variant<4;variant++)try(Fixture f=new Fixture()){
            f.session.connectAutomatically();Handler.drain();
            if(variant==1)emit(f,"Headphones",null,MAC,-1);
            if(variant==2)emit(f,"K2",null,MAC,-1);
            if(variant==3){emit(f,"K1",null,MAC,-30);emit(f,"K1","K2",MAC,-20);emit(f,"CFMoto",null,mac(2),-1);}
            Handler.advance(12000);eq("error",f.value().optString("state"),"automatic no target reports error");
            eq("no_devices",f.value().optString("reason"),"automatic no eligible target has no_devices reason");
            preference(f,"","","no automatic preference for unsupported targets or disqualified K1");
            eq(0,BluetoothDevice.connections,"automatic empty or excluded scan cannot connect");
            eq(1,InductiveKeyManager.releases,"empty auto scan releases own lease");
            Handler.advance(60000);eq(1,f.adapter().scanner.starts,"no target does not enter retry loop");
            f.session.connectAutomatically();Handler.drain();emit(f,"K1-retry",null,mac(3),-70);Handler.advance(12000);
            eq(1,BluetoothDevice.connections,"explicit automatic retry can connect a newly discovered eligible target");
            eq(0,BluetoothDevice.latest.writes,"automatic retry never writes");
        }
        try(Fixture f=new Fixture()){
            f.session.connectAutomatically();Handler.drain();emit(f,"K1",null,MAC,-40);
            f.session.scan();Handler.drain();emit(f,"K1",null,MAC,-40);Handler.advance(12000);
            eq(0,BluetoothDevice.connections,"ordinary scan replaces auto intent without connecting");
            eq("scan_complete",f.value().optString("reason"),"replacement ordinary scan retains legacy result");
        }
        for(boolean stopFailure:new boolean[]{false,true})try(Fixture f=new Fixture()){
            f.session.connectAutomatically();Handler.drain();emit(f,"K1",null,MAC,-40);
            if(stopFailure){f.adapter().scanner.rejectStop=true;Handler.advance(12000);}
            else{f.adapter().scanner.callback.onScanFailed(2);Handler.drain();}
            eq(stopFailure?"scan_stop_failed":"scan_failed",f.value().optString("reason"),"automatic scan failure retains ordinary evidence");
            eq(0,BluetoothDevice.connections,"failed automatic scan never connects");check(!InductiveKeyManager.reserved,"failed auto scan releases lease");
            Handler.advance(60000);eq(1,f.adapter().scanner.starts,"failed automatic scan never retries implicitly");
        }
        try(Fixture f=new Fixture()){
            f.session.connectAutomatically();Handler.drain();emit(f,"K1-scanned",null,MAC,-40);
            f.adapter().scanner.duringStop=()->f.adapter().devices.put(MAC,new BluetoothDevice("K2-current-cache",MAC));
            Handler.advance(12000);eq("unsupported_device",f.value().optString("reason"),"auto rechecks current cached K2 at handoff");
            eq(0,BluetoothDevice.connections,"changed cache prevents automatic GATT admission");
            preference(f,"","","current cached K2 clears obsolete auto preference");
        }
    }

    private static void automaticDiscovery() {
        for(int properties:new int[]{4,8,12})try(Fixture f=new Fixture()){
            BluetoothGatt g=f.automatic();g.connected();Handler.drain();
            BluetoothGattService unknown=new BluetoothGattService(OTHER_SERVICE);
            unknown.chars.add(new BluetoothGattCharacteristic(OTHER_WRITE,12));g.services.add(unknown);
            BluetoothGattCharacteristic c=f.ready(g,properties);
            eq("ready",f.value().optString("state"),"automatic verified endpoint is ready");
            eq(CouiControllerProtocol.SERVICE.toString(),f.value().optString("service"),"automatic discovery only selects verified service");
            eq(CouiControllerProtocol.WRITE.toString(),f.value().optString("characteristic"),"automatic discovery only selects verified write UUID");
            eq(properties==8?"default":"no_response",f.value().optString("writeMode"),"automatic endpoint honors advertised write mode");
            g.discovered();g.connected();Handler.advance(60000);
            eq(0,g.writes,"ready, repeated discovery and elapsed time never automatically send");
            check(!f.value().optBoolean("sent"),"ready is not a sent handoff");check(!f.value().optBoolean("vehicleActionConfirmed"),"ready does not confirm a vehicle action");
            f.session.send(2,7);Handler.drain();eq(1,g.writes,"fresh explicit send remains available after automatic connection");
            g.written(c,7);Handler.drain();eq("write_failed",f.value().optString("reason"),"automatic session preserves ordinary write failure");
            check(f.value().optBoolean("sent"),"automatic session retains accepted handoff evidence on GATT error");
            Handler.advance(60000);eq(1,g.writes,"failed send never retries");eq(1,f.adapter().scanner.starts,"failed send never restarts automatic connection");
            BluetoothGatt replacement=f.automatic();replacement.connected();Handler.drain();f.ready(replacement,properties);
            eq(0,replacement.writes,"explicit connection retry does not replay prior confirmed settings");
        }
        for(int variant=0;variant<6;variant++)try(Fixture f=new Fixture()){
            BluetoothGatt g=f.automatic();g.connected();Handler.drain();
            if(variant<5){
                UUID service=variant==0||variant==2?OTHER_SERVICE:CouiControllerProtocol.SERVICE;
                UUID characteristic=variant==1||variant==2?OTHER_WRITE:CouiControllerProtocol.WRITE;
                BluetoothGattService s=new BluetoothGattService(service);
                s.chars.add(new BluetoothGattCharacteristic(characteristic,variant==4?2:12));
                if(variant==3)s.chars.add(new BluetoothGattCharacteristic(characteristic,4));g.services.add(s);
            }
            g.discovered();Handler.drain();eq("error",f.value().optString("state"),"unsupported automatic endpoint is not ready "+variant);
            eq("unsupported_characteristic",f.value().optString("reason"),"unknown, ambiguous, read-only or absent endpoint is unsupported "+variant);
            eq("",f.value().optString("characteristic"),"unsupported auto discovery never selects a guessed endpoint");
            eq(1,g.closes,"unsupported automatic GATT closes");check(!InductiveKeyManager.reserved,"unsupported auto endpoint releases lease");
            f.session.select(OTHER_SERVICE.toString(),OTHER_WRITE.toString());f.session.send(0,0);Handler.drain();
            g.discovered();Handler.advance(60000);eq(0,g.writes,"unsupported auto endpoint cannot write through selection, send or late callback");
            eq(1,BluetoothDevice.connections,"unsupported auto endpoint never reconnects implicitly");
        }
        for(boolean discovery:new boolean[]{false,true})try(Fixture f=new Fixture()){
            BluetoothGatt g=f.automatic();if(discovery){g.connected();Handler.drain();}
            Handler.advance(discovery?10000:15000);
            eq(discovery?"discovering_timeout":"connecting_timeout",f.value().optString("reason"),"automatic transport deadline remains bounded");
            check(!InductiveKeyManager.reserved,"automatic timeout releases lease");g.connected();g.discovered();Handler.advance(60000);
            eq(0,g.writes,"automatic timeout and late callbacks never write");eq(1,BluetoothDevice.connections,"automatic timeout never reconnects implicitly");
        }
    }

    private static void connectionEligibility() {
        for(String name:new String[]{null,"","Headphones","ZEEHOK2-synthetic","K2","K2-test","K2_test"})try(Fixture f=new Fixture()){
            f.adapter().devices.put(MAC,new BluetoothDevice(name,MAC));f.session.connect(MAC);Handler.drain();
            eq("unsupported_device",f.value().optString("reason"),"unknown or K2 manual name rejected: "+name);
            eq(0,BluetoothDevice.connections,"unsupported manual MAC never reaches GATT");
            check(!InductiveKeyManager.reserved,"unsupported manual MAC releases own lease");
        }
        for(String name:new String[]{"K1","K1-test","ZEEHOK1-synthetic","K1_test"," C F M o T o - synthetic "})try(Fixture f=new Fixture()){
            f.adapter().devices.put(MAC,new BluetoothDevice(name,MAC));f.session.connect(MAC);Handler.drain();
            eq(1,BluetoothDevice.connections,"known allowed cached name permits explicit manual connection");
            eq(name,f.value().optString("name"),"manual cached name is projected");eq(0,BluetoothDevice.latest.writes,"manual connection never writes");
        }
        for(String name:new String[]{"K1-broadcast","CFMoto-broadcast"})try(Fixture f=new Fixture()){
            f.adapter().devices.put(MAC,new BluetoothDevice(null,MAC));f.session.scan();Handler.drain();emit(f,"unknown-cache",name,MAC,-40);
            Handler.advance(12000);f.session.connect(MAC);Handler.drain();eq(1,BluetoothDevice.connections,"scan name proves eligibility when system cache unknown");
            eq(name,f.value().optString("name"),"scanned allowed name is projected on connection");
        }
        try(Fixture f=new Fixture()){
            f.session.scan();Handler.drain();emit(f,"K1-scan",null,MAC,-40);Handler.advance(12000);
            f.adapter().devices.put(MAC,new BluetoothDevice("K2-current-cache",MAC));f.session.connect(MAC);Handler.drain();
            eq("unsupported_device",f.value().optString("reason"),"current cached K2 vetoes scanned K1");eq(0,BluetoothDevice.connections,"changed cache cannot bypass K2 veto");
            preference(f,"","","new K2 evidence clears the obsolete preferred target");
            f.adapter().devices.put(MAC,new BluetoothDevice("K1-renamed-cache",MAC));f.session.connect(MAC);Handler.drain();
            eq("unsupported_device",f.value().optString("reason"),"manual cache rename cannot erase K2 evidence");eq(0,BluetoothDevice.connections,"renamed cache never connects");
            f.session.scan();Handler.drain();emit(f,"K1-renamed-cache",null,MAC,-10);Handler.advance(12000);
            preference(f,"","","rescan does not erase session K2 evidence");
            f.session.connect(MAC);Handler.drain();eq("unsupported_device",f.value().optString("reason"),"manual MAC cannot reset exclusion by rescanning");
        }
        try(Fixture f=new Fixture()){
            f.session.scan();Handler.drain();emit(f,"K1-preferred",null,mac(2),-90);emit(f,"CFMoto-legacy",null,MAC,-1);Handler.advance(12000);
            f.adapter().devices.put(MAC,new BluetoothDevice("CFMoto-legacy",MAC));f.session.connect(MAC);Handler.drain();
            eq("prefer_k1",f.value().optString("reason"),"scanned K1 blocks legacy manual connection");eq(0,BluetoothDevice.connections,"legacy preference refusal never connects");
            preference(f,mac(2),"K1-preferred","refusal preserves completed preferred target");
            f.session.connect(mac(2));Handler.drain();eq(1,BluetoothDevice.connections,"user can explicitly connect preferred K1 after refusal");
        }
        try(Fixture f=new Fixture()){
            f.session.scan();Handler.drain();emit(f,"K1-prior-scan",null,mac(2),-40);Handler.advance(12000);
            f.session.scan();Handler.drain();emit(f,"CFMoto-current",null,MAC,-30);Handler.advance(12000);
            f.adapter().devices.put(MAC,new BluetoothDevice("CFMoto-current",MAC));f.session.connect(MAC);Handler.drain();
            eq(1,BluetoothDevice.connections,"fresh complete scan without K1 permits legacy fallback");
        }
    }

    private static void choicesAndWrites() {
        for (int sdk : new int[]{26,30,31,33,37}) for (int properties : new int[]{4,8,12}) {
            try (Fixture f = new Fixture()) {
                Build.VERSION.SDK_INT=sdk;
                BluetoothGatt g=f.connect(); BluetoothGattCharacteristic c=f.ready(g,properties);
                eq("ready",f.value().optString("state"),"known writable pair ready");
                eq(properties==8?"default":"no_response",f.value().optString("writeMode"),"no-response preferred");
                eq(0,g.writes,"discovery does not write");
                JSONObject descriptor=f.value().optJSONArray("characteristics").getJSONObject(0);
                eq((properties&8)!=0,descriptor.optBoolean("write"),"write property listed");
                eq((properties&4)!=0,descriptor.optBoolean("noResponse"),"no-response property listed");
                f.session.send(2,7); f.session.send(0,0); Handler.drain();
                eq(1,g.writes,"duplicate queued send cannot resend"); eq(properties==8?2:1,g.lastMode,"platform write mode");
                eq("6AA5007057457776656E030839",hex(g.lastCommand),"fixed pictured command");
                eq("writing",f.value().optString("state"),"API acceptance waits for GATT receipt");
                check(f.value().optBoolean("sent"),"accepted handoff reported");
                g.written(new BluetoothGattCharacteristic(CouiControllerProtocol.WRITE,properties),0); Handler.drain();
                eq("writing",f.value().optString("state"),"wrong characteristic instance cannot complete write");
                g.written(c,0); Handler.drain(); eq("done",f.value().optString("state"),"GATT receipt completes one write");
                eq("gatt_only",f.value().optString("reason"),"limited receipt semantics");
                check(!f.value().optBoolean("vehicleActionConfirmed"),"never confirms vehicle effect");
                g.written(c,0); Handler.advance(1000); eq(1,g.writes,"done and duplicate receipt never auto-resend");
                f.session.send(0,8); Handler.drain(); eq(2,g.writes,"a later explicit send is permitted");
                eq("6AA5007057457776656E010F39",hex(g.lastCommand),"factory-current preset preserved");
                g.written(c,0); Handler.drain();
            }
        }
        try (Fixture f = new Fixture()) {
            BluetoothGatt g=f.connect(); BluetoothGattCharacteristic c=f.discover(g,OTHER_SERVICE,OTHER_WRITE,12);
            eq("selection_required",f.value().optString("reason"),"unknown writable pair is never automatically selected");
            f.session.send(0,0); Handler.drain(); eq(0,g.writes,"unknown pair blocked until explicit selection");
            f.session.select(OTHER_SERVICE.toString(),OTHER_WRITE.toString()); Handler.drain();
            eq("no_response",f.value().optString("writeMode"),"explicit unknown pair uses advertised properties");
            f.session.send(-1,0); Handler.drain(); eq(0,g.writes,"invalid preset blocked");
            f.session.select("1-1-1-1-1",OTHER_WRITE.toString()); Handler.drain();
            f.session.send(0,0); Handler.drain(); eq(0,g.writes,"invalid selection clears prior target");
            f.session.select(OTHER_SERVICE.toString(),OTHER_WRITE.toString()); Handler.drain();
            f.session.send(1,3); Handler.drain(); eq(1,g.writes,"explicitly selected arbitrary pair receives fixed presets only");
            g.written(c,0); Handler.drain();
        }
        try (Fixture f = new Fixture()) {
            BluetoothGatt g=f.connect(); BluetoothGattService s=new BluetoothGattService(CouiControllerProtocol.SERVICE);
            s.chars.add(new BluetoothGattCharacteristic(CouiControllerProtocol.WRITE,4));
            s.chars.add(new BluetoothGattCharacteristic(CouiControllerProtocol.WRITE,4));g.services.add(s);g.discovered();Handler.drain();
            eq("selection_required",f.value().optString("reason"),"duplicate known UUIDs are ambiguous");
            f.session.select(CouiControllerProtocol.SERVICE.toString(),CouiControllerProtocol.WRITE.toString());Handler.drain();
            eq("selection_unavailable",f.value().optString("reason"),"API cannot disambiguate duplicate UUID instances");
            f.session.send(0,0);Handler.drain();eq(0,g.writes,"ambiguous pair cannot write");
        }
        try (Fixture f = new Fixture()) {
            BluetoothGatt g=f.connect(); f.ready(g,2);
            eq("write_unavailable",f.value().optString("reason"),"read-only characteristic rejected");eq(1,g.closes,"unusable GATT closed");
        }
    }

    private static void permissionsAndLease() {
        for (int sdk : new int[]{26,30,31,33}) for (String permission : new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT,Manifest.permission.ACCESS_FINE_LOCATION}) {
            try (Fixture f = new Fixture()) {
                Build.VERSION.SDK_INT=sdk; f.app.denied.add(permission); f.session.scan();Handler.drain();
                boolean denied=sdk>=31?!permission.equals(Manifest.permission.ACCESS_FINE_LOCATION):permission.equals(Manifest.permission.ACCESS_FINE_LOCATION);
                eq(denied?0:1,f.adapter().scanner.starts,"scan permission matrix "+sdk+" "+permission);
                if(denied)eq("permission_required",f.value().optString("reason"),"permission failure actionable");
            }
        }
        try (Fixture f = new Fixture()) {
            Build.VERSION.SDK_INT=30;f.app.denied.add(Manifest.permission.ACCESS_FINE_LOCATION);f.connect();
            eq(1,BluetoothDevice.connections,"pre-31 manual MAC does not require location");
        }
        try (Fixture f = new Fixture()) {
            f.app.denied.add(Manifest.permission.BLUETOOTH_CONNECT);f.session.connect(MAC);Handler.drain();eq(0,BluetoothDevice.connections,"connect permission denied");
        }
        try (Fixture f = new Fixture()) {
            f.adapter().enabled=false;f.session.connect(MAC);Handler.drain();eq("bluetooth_disabled",f.value().optString("reason"),"Bluetooth remains user controlled");
            eq(0,BluetoothDevice.connections,"disabled adapter not connected");
        }
        try (Fixture f = new Fixture()) {
            InductiveKeyManager.reserved=true;f.session.scan();Handler.drain();eq("transport_busy",f.value().optString("reason"),"existing user lease respected");
            f.close();eq(0,InductiveKeyManager.releases,"never releases another session lease");check(InductiveKeyManager.reserved,"other lease retained");
        }
        try (Fixture f = new Fixture()) {
            InductiveKeyManager.busy=true;f.session.connect(MAC);Handler.drain();eq(0,BluetoothDevice.connections,"inductive transport conflict blocked");eq(1,InductiveKeyManager.releases,"only own reservation released on conflict");
        }
        try (Fixture f = new Fixture()) {
            BluetoothGatt g=f.connect();f.ready(g,4);InductiveKeyManager.busy=true;f.session.send(0,0);Handler.drain();eq(0,g.writes,"late transport contention blocks write");
        }
        try (Fixture f = new Fixture()) {
            BluetoothGatt g=f.connect();f.ready(g,4);f.app.denied.add(Manifest.permission.BLUETOOTH_CONNECT);f.session.send(0,0);Handler.drain();eq(0,g.writes,"permission revocation blocks write");eq(1,g.closes,"permission loss closes GATT");
        }
    }

    private static void deadlinesAndFailures() {
        try (Fixture f = new Fixture()) {
            f.session.connect(MAC);Handler.drain();BluetoothGatt g=BluetoothDevice.latest;
            Handler.advance(15000);eq("connecting_timeout",f.value().optString("reason"),"connection deadline");
            g.connected();Handler.drain();eq(0,g.discovers,"late connection callback cannot discover");eq(1,g.closes,"timeout closes once");
        }
        try (Fixture f = new Fixture()) {
            BluetoothGatt g=f.connect();Handler.advance(10000);f.ready(g,4);eq("discovering_timeout",f.value().optString("reason"),"discovery deadline");eq(0,g.writes,"late discovery cannot write");
        }
        try (Fixture f = new Fixture()) {
            BluetoothGatt g=f.connect();BluetoothGattCharacteristic c=f.ready(g,4);f.session.send(0,0);Handler.drain();
            Handler.advance(6000);eq("writing_timeout",f.value().optString("reason"),"write deadline");check(f.value().optBoolean("sent"),"timeout preserves prior accepted handoff");
            int count=f.values.size();g.written(c,0);Handler.advance(6000);eq(count,f.values.size(),"late write receipt ignored after timeout");eq(1,g.writes,"timeout never retries");eq(1,InductiveKeyManager.releases,"timeout releases once");
            BluetoothGatt old=g;g=f.connect();f.ready(g,4);old.written(c,0);Handler.drain();eq("ready",f.value().optString("state"),"retired GATT cannot affect replacement");
        }
        try (Fixture f = new Fixture()) {
            BluetoothGatt g=f.connect();BluetoothGattCharacteristic c=f.ready(g,4);f.session.send(0,0);Handler.drain();
            SystemClock.now+=6000;g.written(c,0);Handler.drain();eq("writing_timeout",f.value().optString("reason"),"callback itself enforces deadline before watcher");
        }
        try (Fixture f = new Fixture()) {
            BluetoothGatt g=f.connect();f.ready(g,4);g.accepted=5;f.session.send(0,0);Handler.drain();eq("write_failed",f.value().optString("reason"),"stack rejection is failure");check(!f.value().optBoolean("sent"),"rejected write not marked accepted");
        }
        try (Fixture f = new Fixture()) {
            BluetoothGatt g=f.connect();BluetoothGattCharacteristic c=f.ready(g,4);f.session.send(0,0);Handler.drain();g.written(c,7);Handler.drain();eq("error",f.value().optString("state"),"GATT failure not success");check(f.value().optBoolean("sent"),"GATT failure retains attempted handoff");
        }
    }

    private static NativeStore.Session changed(NativeStore.Session f,int field) {
        return new NativeStore.Session(field==0?"changed":f.accountId,field==1?"changed":f.token,field==2?"changed":f.uid,
            field==3?"changed":f.vin,field==4?"changed":f.vehicleAccountId,field==5?"changed":f.vehicleToken,field==6?"changed":f.vehicleUid,
            f.epoch+(field==7?1:0),f.vehicleEpoch+(field==8?1:0));
    }
    private static void identityAndRevocation() {
        for(int field=0;field<9;field++)try(Fixture f=new Fixture()){
            BluetoothGatt g=f.connect();f.ready(g,4);NativeStore.active=changed(f.frame,field);f.session.send(0,0);Handler.drain();
            eq(0,g.writes,"identity component "+field+" blocks queued write");eq("stale_session",f.value().optString("reason"),"stale identity projection");eq(1,g.closes,"stale session closes GATT");
            NativeStore.active=f.frame;f.session.send(0,0);Handler.drain();eq(0,g.writes,"revoked session cannot resurrect");
        }
        for(boolean vehicle : new boolean[]{false,true})try(Fixture f=new Fixture()){
            BluetoothGatt g=f.connect();f.ready(g,4);if(vehicle)NativeStore.vehicleExpired=true;else NativeStore.accountExpired=true;
            f.session.send(0,0);Handler.drain();eq(0,g.writes,"expired credentials block side effects");eq("auth_expired",f.value().optString("reason"),"auth expiry reason");
        }
        for(String denied : new String[]{"demo","shared","background","repository epoch"})try(Fixture f=new Fixture()){
            BluetoothGatt g=f.connect();f.ready(g,4);f.eligible.set(false);f.session.send(0,0);Handler.drain();eq(0,g.writes,denied+" eligibility supplier blocks side effects");
        }
        try(Fixture f=new Fixture()){
            f.eligible.set(false);f.session.scan();f.session.connect(MAC);Handler.drain();eq(0,f.adapter().scanner.starts,"ineligible identity cannot scan");eq(0,BluetoothDevice.connections,"ineligible identity cannot connect");
        }
        try(Fixture f=new Fixture()){
            BluetoothGatt g=f.connect();f.ready(g,4);NativeStore.duringStrong=f.session::close;f.session.send(0,0);Handler.drain();eq(0,g.writes,"close during blocking strong check blocks write");
        }
        try(Fixture f=new Fixture()){
            BluetoothGatt g=f.connect();f.ready(g,4);NativeStore.beforeWith=f.session::close;f.session.send(0,0);Handler.drain();eq(0,g.writes,"close at final store admission blocks write");
        }
        try(Fixture f=new Fixture()){
            Build.VERSION.SDK_INT=30;BluetoothGatt g=f.connect();f.ready(g,4);BluetoothGattCharacteristic.duringSetValue=f.session::close;f.session.send(0,0);Handler.drain();eq(0,g.writes,"legacy setValue cannot bypass later revocation");
        }
        try(Fixture f=new Fixture()){
            BluetoothGatt g=f.connect();f.ready(g,4);NativeStore.beforeWith=()->SystemClock.now+=6000;f.session.send(0,0);Handler.drain();eq(0,g.writes,"deadline at final store admission blocks write");eq("writing_timeout",f.value().optString("reason"),"final handoff deadline reason");
        }
        try(Fixture f=new Fixture()){
            BluetoothGatt g=f.connect();BluetoothGattCharacteristic c=f.ready(g,4);f.session.send(0,0);f.session.close();Handler.drain();eq(0,g.writes,"atomic close rejects already queued send");
            int events=f.values.size();g.connected();g.discovered();g.written(c,0);f.session.scan();f.session.connect(MAC);f.session.send(1,1);Handler.drain();
            eq(events,f.values.size(),"closed session emits no late data");eq(1,g.closes,"close idempotently cleans GATT");eq(1,InductiveKeyManager.releases,"close releases lease once");
        }
        try(Fixture f=new Fixture()){
            f.session.scan();Handler.drain();ScanCallback callback=f.adapter().scanner.callback;f.session.close();Handler.drain();
            callback.onScanResult(1,new ScanResult(new BluetoothDevice("K1",MAC),-20,null));Handler.drain();eq(1,f.adapter().scanner.stops,"close stops scan");eq(1,InductiveKeyManager.releases,"close releases scanning lease");
        }
    }

    private static void automaticRevocation() {
        for(int stage=-1;stage<4;stage++)try(Fixture f=new Fixture()){
            BluetoothGatt g=null;
            if(stage<1){f.session.connectAutomatically();if(stage==0){Handler.drain();emit(f,"K1",null,MAC,-30);}}
            else{g=f.automatic();if(stage>=2){g.connected();Handler.drain();}if(stage==3)f.ready(g,4);}
            f.session.close();Handler.drain();int events=f.values.size();
            f.session.connectAutomatically();f.session.scan();f.session.connect(MAC);f.session.send(2,7);
            if(g!=null){g.connected();g.discovered();}Handler.advance(60000);
            eq(events,f.values.size(),"closed automatic session emits no late data at stage "+stage);
            eq(stage<0?0:1,f.adapter().scanner.stops,"close stops automatic scanner once at stage "+stage);
            eq(stage<0?0:1,InductiveKeyManager.releases,"close releases only own auto lease at stage "+stage);
            eq(stage<1?0:1,BluetoothDevice.connections,"close cancels remaining automatic connection work at stage "+stage);
            if(g!=null){eq(0,g.writes,"close cannot cause an automatic write");eq(1,g.closes,"close cleans automatic GATT once");}
        }
        for(int field=0;field<9;field++)for(int stage=0;stage<3;stage++)try(Fixture f=new Fixture()){
            BluetoothGatt g=null;
            if(stage==0){f.session.connectAutomatically();Handler.drain();emit(f,"K1",null,MAC,-30);}
            else{g=f.automatic();if(stage==2){g.connected();Handler.drain();}}
            NativeStore.active=changed(f.frame,field);
            if(stage==1)g.connected();if(stage==2)g.discovered();Handler.advance(12000);
            eq("stale_session",f.value().optString("reason"),"auto identity component "+field+" revokes phase "+stage);
            eq(stage==0?0:1,BluetoothDevice.connections,"identity revocation stops further auto admission");
            check(!InductiveKeyManager.reserved,"identity revocation releases automatic lease");
            if(g!=null){eq(0,g.writes,"stale auto identity never writes");eq(1,g.closes,"stale auto GATT closes");}
            NativeStore.active=f.frame;f.session.connectAutomatically();Handler.drain();
            eq(1,f.adapter().scanner.starts,"restored identity cannot resurrect revoked auto session");
        }
        for(int revoked=0;revoked<3;revoked++)for(int stage=0;stage<4;stage++)try(Fixture f=new Fixture()){
            BluetoothGatt g=null;
            if(stage==0){f.session.connectAutomatically();Handler.drain();emit(f,"K1",null,MAC,-30);}
            else{g=f.automatic();if(stage>=2){g.connected();Handler.drain();}if(stage==3)f.ready(g,4);}
            if(revoked==0)f.eligible.set(false);else if(revoked==1)NativeStore.accountExpired=true;else NativeStore.vehicleExpired=true;
            Handler.advance(250);eq(revoked==0?"stale_session":"auth_expired",f.value().optString("reason"),"foreground/expiry guard revokes auto phase "+stage);
            check(!InductiveKeyManager.reserved,"foreground/expiry revocation releases automatic lease");
            if(g!=null){g.connected();g.discovered();Handler.drain();eq(0,g.writes,"foreground/expiry revocation prevents late automatic writes");}
        }
        for(int revoked=0;revoked<3;revoked++)try(Fixture f=new Fixture()){
            f.session.connectAutomatically();Handler.drain();emit(f,"K1",null,MAC,-30);
            int kind=revoked;
            f.adapter().scanner.duringStop=()->{if(kind==0)f.session.close();else if(kind==1)f.eligible.set(false);else NativeStore.active=changed(f.frame,8);};
            Handler.advance(12000);eq(0,BluetoothDevice.connections,"revocation inside scan stop blocks automatic handoff "+kind);
            eq(1,InductiveKeyManager.releases,"handoff revocation releases automatic lease once");
        }
        try(Fixture f=new Fixture()){
            NativeStore.duringStrong=f.session::close;f.session.connectAutomatically();Handler.drain();
            eq(0,f.adapter().scanner.starts,"close during strong identity getter blocks automatic scan");
            eq(0,BluetoothDevice.connections,"strong identity revocation cannot auto connect");
        }
        for(String permission:new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT})try(Fixture f=new Fixture()){
            f.app.denied.add(permission);f.session.connectAutomatically();Handler.drain();
            eq("permission_required",f.value().optString("reason"),"automatic API requires existing permissions");
            eq(0,f.adapter().scanner.starts,"automatic API never opens scan without permission");eq(0,BluetoothDevice.connections,"automatic API never connects without permission");
        }
        for(int revoked=0;revoked<3;revoked++)try(Fixture f=new Fixture()){
            f.session.connectAutomatically();Handler.drain();emit(f,"K1",null,MAC,-30);
            if(revoked==0)f.app.denied.add(Manifest.permission.BLUETOOTH_SCAN);else if(revoked==1)f.adapter().enabled=false;else InductiveKeyManager.busy=true;
            Handler.advance(12000);eq(revoked==0?"permission_required":revoked==1?"bluetooth_disabled":"transport_busy",f.value().optString("reason"),"automatic scan rechecks environment");
            eq(0,BluetoothDevice.connections,"revoked automatic environment blocks GATT");check(!InductiveKeyManager.reserved,"environment failure releases automatic lease");
        }
        try(Fixture f=new Fixture()){
            InductiveKeyManager.reserved=true;f.session.connectAutomatically();Handler.drain();
            eq("transport_busy",f.value().optString("reason"),"automatic API respects foreign lease");
            f.close();eq(0,InductiveKeyManager.releases,"automatic API never releases foreign lease");
        }
    }

    public static void main(String[] args) {
        protocol();scan();automaticScan();automaticDiscovery();connectionEligibility();choicesAndWrites();permissionsAndLease();deadlinesAndFailures();identityAndRevocation();automaticRevocation();
        System.out.println("COUI controller protocol/actor contracts PASS ("+checks+" assertions; synthetic Android/GATT only)");
    }
}
