package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;
import org.json.JSONObject;

/** Synthetic Android/storage/publisher edges only; no replacement MonitorIdentity or PendingEvents. */
class NativeStore {
    static final Object LOCK = new Object();
    static boolean enabled = true, notifyEnabled = true;
    static final String N_CHARGE_START = "start", N_CHARGE_STOP = "stop", N_CHARGE_FULL = "full",
        N_CHARGE_PROGRESS = "progress", N_LOW = "low", N_OFFLINE = "offline", N_AUTH = "auth", N_TIRE = "tire";
    static SharedPreferences scopeSp(Context c, String key) { return c.getSharedPreferences("scope_" + key, 0); }
    static boolean backgroundEnabled(Context c) { return enabled; }
    static boolean notifyOn(Context c, String group) { return notifyEnabled; }
    static int[] widgetIds(Context c) { return new int[0]; }
    static String widgetEffectiveVin(Context c, int id) { throw new AssertionError("unexpected widget"); }
    static Session vehicleSession(Context c, String vin) { throw new AssertionError("unexpected widget"); }
    static Session receiptSnapshot() { return null; }
    static Session snapshot(Context c) { throw new AssertionError("unexpected foreground route"); }
    static boolean sameAccount(Context c, Session s) { return false; }
    static boolean sameVehicle(Context c, Session s) { return false; }
    static AppLog.Scope ownerScope(Context c, Session s, String source) { throw new AssertionError("legacy event path"); }
    static AppLog.Scope journalScope(Context c, Session s, String source) { throw new AssertionError("legacy event path"); }
    static AppLog.Scope withRun(AppLog.Scope scope, String run) { return scope; }
    static final class Session {
        final String accountId, token, uid, vin, name, vehicleAccountId, vehicleToken, vehicleUid;
        Session(String accountId, String token, String uid, String vin, String name, String vehicleAccountId,
                String vehicleToken, String vehicleUid, long epoch, long vehicleEpoch) {
            this.accountId = accountId; this.token = token; this.uid = uid; this.vin = vin; this.name = name;
            this.vehicleAccountId = vehicleAccountId; this.vehicleToken = vehicleToken; this.vehicleUid = vehicleUid;
        }
        boolean signinReady() { return !token.isEmpty(); }
        boolean vehicleReady() { return !vin.isEmpty() && !vehicleToken.isEmpty(); }
    }
    static final class Status {
        int charge, soc = 70;
        boolean chargeKnown;
        long updatedAt, batteryAt;
    }
}
class AppState { static boolean foreground; }
class AppLog {
    static final class Scope { String accountId = "synthetic", account = "Synthetic"; }
    static Scope account(Context c, String id, String label, String source) { throw new AssertionError("legacy event path"); }
}
class NotifyLog {
    static void trace(AppLog.Scope scope, String kind, String title, String phase, String level, String detail) {
        throw new AssertionError("unexpected legacy event logging");
    }
}
class Alerts {
    // The production raiseMonitor method is inserted verbatim by the dedicated runner.
    /* PRODUCTION_RAISE_MONITOR */
    static void checkStatus(Context c, MonitorIdentity.VehicleTicket t, NativeStore.Status s,
                            NativeStore.Status old, JSONObject accepted) { }
}
class Notify {
    static final int ID_STOP = 1, ID_FULL = 2;
    static final Map<String, Integer> sends = new HashMap<>();
    static boolean channelOpen = true;
    /* PRODUCTION_DIGEST */
    // The exact production caller is included so assertions also detect accidental re-raising on restart.
    /* PRODUCTION_MONITOR_VEHICLE */
    static void observe(Context c, MonitorIdentity.VehicleTicket t, int charge, long at) {
        NativeStore.Status next = new NativeStore.Status();
        next.charge = charge; next.chargeKnown = true; next.updatedAt = at;
        // Account-local status is deliberately unknown after restart / handoff.
        NativeStore.Status old = new NativeStore.Status();
        MonitorIdentity.commitVehicle(c, t, () -> monitorVehicle(c, t, next, old,
            new JSONObject().put("charging", charge), new AppLog.Scope()));
    }
    static String monitorVehicleTag(String scope, String kind) { return scope + "|" + kind; }
    static void cancelMonitor(Context c, String tag, int id) { }
    static void monitorProgress(Context c, MonitorIdentity.VehicleTicket t, NativeStore.Status s, AppLog.Scope scope) { }
    static boolean postMonitorVehicle(Context c, MonitorIdentity.VehicleTicket t, AppLog.Scope scope,
                                      String kind, int soc, double pressure, NativeStore.Status status) {
        if (!channelOpen) return false;
        sends.merge(kind, 1, Integer::sum);
        return true;
    }
    static void withScope(AppLog.Scope scope, Runnable action) { action.run(); }
}
