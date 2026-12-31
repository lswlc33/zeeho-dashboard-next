package io.github.lswlc33.zeehowebnext;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import java.util.Locale;
import org.json.JSONObject;

/** Read-only Android 12+ Material You tonal palettes; no wallpaper access or permission. */
final class DynamicColors {
    private DynamicColors() { }

    @SuppressLint("DiscouragedApi")
    static String read(Context context) {
        JSONObject result = new JSONObject();
        try {
            result.put("available", false);
            if (Build.VERSION.SDK_INT < 31) return result.toString();
            String[] names = { "primary", "secondary", "tertiary", "neutral", "neutralVariant" };
            String[] resources = { "accent1", "accent2", "accent3", "neutral1", "neutral2" };
            int[] suffixes = { 1000, 900, 800, 700, 600, 500, 400, 300, 200, 100, 50, 10, 0 };
            int[] tones = { 0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 99, 100 };
            JSONObject palettes = new JSONObject();
            for (int i = 0; i < names.length; i++) {
                JSONObject palette = new JSONObject();
                for (int j = 0; j < suffixes.length; j++) {
                    int id = context.getResources().getIdentifier("system_" + resources[i] + "_" + suffixes[j], "color", "android");
                    if (id == 0) return result.toString();
                    palette.put(String.valueOf(tones[j]), String.format(Locale.ROOT, "#%06x", context.getColor(id) & 0xffffff));
                }
                palettes.put(names[i], palette);
            }
            result.put("palettes", palettes);
            result.put("available", true);
        } catch (Exception ignored) { /* An incomplete OEM palette remains unavailable. */ }
        return result.toString();
    }
}
