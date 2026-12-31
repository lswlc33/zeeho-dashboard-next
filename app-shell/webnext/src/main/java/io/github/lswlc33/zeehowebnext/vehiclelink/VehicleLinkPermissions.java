package io.github.lswlc33.zeehowebnext.vehiclelink;

import android.Manifest;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/** Runtime permissions and system intents shared by every vehicle-link feature. */
public final class VehicleLinkPermissions {
    private VehicleLinkPermissions() {
    }

    /**
     * The system screen-capture consent intent. API 34+ must name the default display so the
     * consent dialog matches what the projection engine will mirror.
     */
    public static android.content.Intent screenCaptureIntent(MediaProjectionManager manager) {
        if (Build.VERSION.SDK_INT >= 34) {
            return manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay());
        }
        return manager.createScreenCaptureIntent();
    }

    /** Reading the saved vehicle SSID needs precise location; Android 12+ also needs coarse. */
    public static String[] locationPermissions() {
        List<String> permissions = new ArrayList<>();
        permissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT >= 31) permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        return permissions.toArray(new String[0]);
    }

    /** Nearby-device permission for Wi-Fi Direct group negotiation (API 33+). */
    public static String[] nearbyDevicesPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[] { Manifest.permission.NEARBY_WIFI_DEVICES };
        }
        return locationPermissions().clone();
    }

    /** Everything a projection session may need before the user is asked for screen capture. */
    public static String[] projectionPermissions() {
        List<String> permissions = new ArrayList<>();
        for (String permission : locationPermissions()) permissions.add(permission);
        if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.NEARBY_WIFI_DEVICES);
        return permissions.toArray(new String[0]);
    }

    public static boolean granted(android.content.Context context, String[] permissions) {
        for (String permission : permissions) {
            if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }
}
