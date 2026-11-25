package io.github.lswlc33.zeehowebnext;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

/** One bounded, read-only scan. All instance state is owned by the main thread. */
final class NearbyVehicle {
    private static final long SCAN_MS = 8_000L;
    private static final Pattern MAC = Pattern.compile("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}");
    private static final Pattern NAME = Pattern.compile("ZEEHO-[A-Za-z0-9]{4,32}", Pattern.CASE_INSENSITIVE);
    private static final ScanSettings SETTINGS = new ScanSettings.Builder()
        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();

    private final Context context;
    private final Handler main;
    private Scan active;
    private String attemptedScope = "";

    NearbyVehicle(Context context, Handler main) {
        this.context = context;
        this.main = main;
    }

    static String address(String raw) {
        String value = raw == null ? "" : raw.trim().replace('-', ':').toUpperCase(Locale.ROOT);
        return MAC.matcher(value).matches() && !"00:00:00:00:00:00".equals(value)
            && !"FF:FF:FF:FF:FF:FF".equals(value) ? value : "";
    }

    static String broadcastName(String raw) {
        String value = raw == null ? "" : raw.trim();
        return NAME.matcher(value).matches() ? value : "";
    }

    static String permission() {
        if (Build.VERSION.SDK_INT >= 31) return Manifest.permission.BLUETOOTH_SCAN;
        return Build.VERSION.SDK_INT >= 29 ? Manifest.permission.ACCESS_FINE_LOCATION
            : Manifest.permission.ACCESS_COARSE_LOCATION;
    }

    static boolean hasPermission(Context context) {
        return context.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED
            || Build.VERSION.SDK_INT < 29 && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean locationEnabled() {
        if (Build.VERSION.SDK_INT >= 31) return true;
        if (Build.VERSION.SDK_INT >= 28) {
            LocationManager location = context.getSystemService(LocationManager.class);
            return location != null && location.isLocationEnabled();
        }
        return Settings.Secure.getInt(context.getContentResolver(), Settings.Secure.LOCATION_MODE,
            Settings.Secure.LOCATION_MODE_OFF) != Settings.Secure.LOCATION_MODE_OFF;
    }

    void resume() { attemptedScope = ""; }

    @SuppressLint("MissingPermission") // hasPermission checks Scan; no connection or device-name reads.
    void begin(String navId, int requestId, long frame, String mac, String name, BooleanSupplier current, IntConsumer result) {
        String scope = navId + '\n' + frame + '\n' + mac + '\n' + name;
        if (scope.equals(attemptedScope) || active != null || !current.getAsBoolean() || !hasPermission(context)) return;
        try {
            BluetoothManager manager = context.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null || !locationEnabled()) return;
            BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) return;
            ArrayList<ScanFilter> filters = new ArrayList<>(2);
            if (!mac.isEmpty()) filters.add(new ScanFilter.Builder().setDeviceAddress(mac).build());
            if (!name.isEmpty()) filters.add(new ScanFilter.Builder().setDeviceName(name).build());
            if (filters.isEmpty() || !current.getAsBoolean()) return;
            attemptedScope = scope;
            Scan scan = new Scan(navId, requestId, scanner, filters, current, result);
            active = scan;
            main.postDelayed(scan.timeout, SCAN_MS);
            scanner.startScan(filters, SETTINGS, scan);
        } catch (RuntimeException unavailable) {
            stop();
        }
    }

    void cancel(String navId, int requestId) {
        if (active != null && active.requestId == requestId && active.navId.equals(navId)) stop();
    }

    void recheck() {
        if (active != null && !active.current.getAsBoolean()) stop();
    }

    @SuppressLint("MissingPermission") // Permission may have been revoked while the scan was running.
    void stop() {
        Scan old = active;
        if (old == null) return;
        active = null;
        main.removeCallbacks(old.timeout);
        try { old.scanner.stopScan(old); }
        catch (RuntimeException unavailable) { }
    }

    private final class Scan extends ScanCallback {
        final String navId;
        final int requestId;
        final BluetoothLeScanner scanner;
        final ArrayList<ScanFilter> filters;
        final BooleanSupplier current;
        final IntConsumer report;
        final long deadline = SystemClock.elapsedRealtime() + SCAN_MS;
        final Runnable timeout = () -> { if (active == this) stop(); };

        Scan(String navId, int requestId, BluetoothLeScanner scanner, ArrayList<ScanFilter> filters,
                BooleanSupplier current, IntConsumer report) {
            this.navId = navId;
            this.requestId = requestId;
            this.scanner = scanner;
            this.filters = filters;
            this.current = current;
            this.report = report;
        }

        @Override public void onScanResult(int callbackType, ScanResult result) {
            if (result != null) main.post(() -> accept(result));
        }

        @Override public void onScanFailed(int errorCode) {
            main.post(timeout);
        }

        private void accept(ScanResult result) {
            if (active != this) return;
            if (SystemClock.elapsedRealtime() >= deadline || !current.getAsBoolean() || !hasPermission(context)) {
                stop();
                return;
            }
            int rssi = result.getRssi();
            if (rssi < -127 || rssi > 20) return;
            // Filter again in software, even if the controller claims it matched. No device name/GATT reads.
            for (ScanFilter filter : filters) {
                if (!filter.matches(result)) continue;
                stop();
                if (current.getAsBoolean()) report.accept(rssi);
                return;
            }
        }
    }
}
