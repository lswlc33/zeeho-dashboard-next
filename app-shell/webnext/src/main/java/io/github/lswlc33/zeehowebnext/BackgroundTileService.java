package io.github.lswlc33.zeehowebnext;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** 磁贴只由用户点击恢复同步；监听回调只展示状态，不重新开启用户已关闭的功能。 */
public final class BackgroundTileService extends TileService {
    static final String OPEN_SETTINGS = "io.github.lswlc33.zeehocoui.BACKGROUND_SETTINGS";
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean listening;
    private final Runnable update = new Runnable() {
        @Override public void run() {
            if (!listening) return;
            updateTile();
            main.postDelayed(this, 2000);
        }
    };

    static void refresh(Context context) {
        try { TileService.requestListeningState(context, new ComponentName(context, BackgroundTileService.class)); }
        catch (RuntimeException ignored) { }
    }
    @Override public void onStartListening() {
        super.onStartListening();
        listening = true;
        main.removeCallbacks(update);
        update.run();
    }
    @Override public void onStopListening() {
        listening = false;
        main.removeCallbacks(update);
        super.onStopListening();
    }
    @Override public void onDestroy() {
        listening = false;
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
    @Override public void onClick() {
        super.onClick();
        // 锁屏时先解锁，避免在未解锁状态启动账号相关业务。
        if (isLocked()) unlockAndRun(this::restore); else restore();
    }
    private void restore() {
        if (!NativeStore.backgroundEnabled(this) || !BackgroundProtection.configured() || !MonitorService.startFromUser(this)) openSettings();
        BackgroundProtection.refresh(this);
        updateTile();
    }
    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean enabled = NativeStore.backgroundEnabled(this), running = MonitorService.isRunning();
        tile.setLabel(getString(R.string.cbg_tile_title));
        tile.setState(enabled && running ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        int stateText = !enabled ? R.string.cbg_disabled : MonitorService.isForeground() ? R.string.cbg_foreground
            : running ? R.string.cbg_running : R.string.cbg_tile_restore;
        if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle(getString(stateText));
        tile.setContentDescription(getString(R.string.cbg_tile_title) + ", " + getString(stateText));
        tile.updateTile();
    }
    @SuppressWarnings("deprecation")
    private void openSettings() {
        Intent intent = new Intent(this, CouiMainActivity.class).setAction(OPEN_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 2184, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        } else startActivityAndCollapse(intent);
    }
}
