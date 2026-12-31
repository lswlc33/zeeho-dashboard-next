package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/** Exercises actual touch input, without credentials or a real location. */
public final class CouiMapZoomInstrumentation extends Instrumentation {
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            String target = getTargetContext().getPackageName();
            require(target.endsWith(".featureprobe"), "Not an isolated feature probe");
            SharedPreferences prefs = getTargetContext().getSharedPreferences("coui_ui", 0);
            String previous = prefs.getString("map_provider", null);
            try {
                for (boolean dark : new boolean[] { false, true }) {
                    for (String provider : new String[] { "amap", "amap2" }) {
                        require(prefs.edit().putString("map_provider", provider).commit(), "Provider setup failed");
                        exercise(target, dark);
                        Bundle progress = new Bundle();
                        progress.putString("stream", "PASS map repeated double taps and drag: " + provider + " dark=" + dark + "\n");
                        sendStatus(0, progress);
                    }
                }
            } finally {
                SharedPreferences.Editor editor = prefs.edit();
                require((previous == null ? editor.remove("map_provider") : editor.putString("map_provider", previous)).commit(),
                        "Provider restoration failed");
            }
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void exercise(String target, boolean dark) {
        Activity map = startActivitySync(new Intent()
                .setClassName(target, "io.github.lswlc33.zeehowebnext.CouiFeatureCompletionActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("page", "map").putExtra("dark", dark));
        try {
            waitForIdleSync();
            SystemClock.sleep(350);
            int[] bounds = new int[4];
            runOnMainSync(() -> {
                View root = map.getWindow().getDecorView();
                root.getLocationOnScreen(bounds);
                bounds[2] = root.getWidth();
                bounds[3] = root.getHeight();
            });
            require(bounds[2] > 0 && bounds[3] > 0, "Map did not lay out");
            float x = bounds[0] + bounds[2] * 0.37f;
            float y = bounds[1] + bounds[3] * 0.38f;
            for (int i = 0; i < 3; i++) {
                doubleTap(x, y);
                SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout() + 25L);
            }
            // Exercise a fast drag followed by tap input while the map can still be flinging.
            // Preserve sample spacing even if dispatch blocks while the emulator redraws.
            long down = SystemClock.uptimeMillis() - 72;
            pointer(down, down, MotionEvent.ACTION_DOWN, x, y);
            for (int i = 1; i <= 5; i++) {
                pointer(down, down + 12L * i, MotionEvent.ACTION_MOVE, x + bounds[2] * 0.048f * i, y);
            }
            pointer(down, down + 72, MotionEvent.ACTION_UP, x + bounds[2] * 0.24f, y);
            SystemClock.sleep(90); // Allow an inertia frame before the first tap cancels it.
            doubleTap(x, y);
            waitForIdleSync();
            runOnMainSync(() -> require(map.hasWindowFocus() && !map.isFinishing(), "Map no longer interactive"));
        } finally {
            runOnMainSync(map::finish);
        }
    }

    private void doubleTap(float x, float y) {
        tap(x, y);
        SystemClock.sleep(55);
        tap(x, y);
    }

    private void tap(float x, float y) {
        long down = SystemClock.uptimeMillis();
        pointer(down, MotionEvent.ACTION_DOWN, x, y);
        SystemClock.sleep(25);
        pointer(down, MotionEvent.ACTION_UP, x, y);
    }

    private void pointer(long down, int action, float x, float y) {
        pointer(down, SystemClock.uptimeMillis(), action, x, y);
    }

    private void pointer(long down, long time, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(down, time, action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try { sendPointerSync(event); } finally { event.recycle(); }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
