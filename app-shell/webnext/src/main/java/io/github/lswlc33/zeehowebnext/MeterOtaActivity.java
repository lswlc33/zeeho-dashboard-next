package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.*;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.WindowManager;
import android.widget.*;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;

/** 本地仪表工具：文件和 Socket 不经过网页桥，也不使用账号凭据。 */
public final class MeterOtaActivity extends Activity {
    private static final int PICK = 0x5D01;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private volatile boolean destroyed;
    private volatile Socket socket;
    private volatile MeterOtaWire wire;
    private File firmware;
    private String fileName = "", md5 = "";
    private boolean busy, awaitingConfirmation;
    private TextView status, fileInfo;
    private Button pick, connect, wifi;
    private ProgressBar progress;
    private AlertDialog confirmation;

    /**
     * 静态入口：统一打开本页。
     *
     * <p>为什么要有：{@code MeterOtaActivity} 是 {@code exported=false} 的内部页，两个调用方
     * （网页壳的 {@code postOpenMeterOta} 和 COUI 的 {@code CouiDetails.startNative}）
     * 各自 {@code new Intent(...)} 时很容易忘 flag。这里集中一处，调用方只判 true/false。
     *
     * <p>刻意**不接任何 extras**：固件路径、仪表地址都不能从外部注入，否则一个被污染的
     * Intent 就能把任意本地文件推给 192.168.0.1:10086。返回 false 表示当前 Context 无法启动。
     */
    static boolean open(Context context) {
        if (context == null) return false;
        try {
            context.startActivity(new Intent(context, MeterOtaActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    @Override protected void onCreate(Bundle saved) {
        InductiveUi.applyTheme(this);
        super.onCreate(saved);
        InductiveUi ui = new InductiveUi(this); ui.window();
        LinearLayout page = ui.column();
        page.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20)); page.setBackgroundColor(ui.page);
        ScrollView scroll = new ScrollView(this); scroll.setFitsSystemWindows(true); scroll.setBackgroundColor(ui.page); scroll.setFillViewport(true); scroll.addView(page); setContentView(scroll);
        ui.title(page, "AE5I 仪表 Wi-Fi OTA", 22, false);
        ui.text(page, "仅适用于 AE5I · 5 寸 Sunplus Gemini 仪表，不能用于 AE3 或其他平台。请先核对仪表硬件及升级包来源。", 14, true);
        ui.text(page, "1. 选择匹配的本地 .bin 升级包。\n2. 在系统设置连接仪表热点 ZEEHO-xxxx（项目默认密码 00A0400022）。\n3. 返回本页，读取仪表版本并确认推送。\n升级期间请保持本页打开、车辆供电和 Wi-Fi 连接。", 14, false);
        fileInfo = ui.text(page, "尚未选择固件", 14, false);
        pick = ui.button(page, R.string.meter_ota_pick, false);
        wifi = ui.button(page, R.string.meter_ota_wifi, false);
        connect = ui.button(page, R.string.meter_ota_connect, true);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); progress.setMax(100); page.addView(progress);
        status = ui.text(page, "仅推送本地文件，不支持提取仪表固件。在线固件信息仍在上一页查看。", 14, true);
        ui.button(page, R.string.meter_ota_back, false).setOnClickListener(v -> onBackPressed());
        pick.setOnClickListener(v -> selectFile());
        wifi.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
            catch (RuntimeException error) { status.setText("无法打开 Wi-Fi 设置，请手动连接仪表热点"); }
        });
        connect.setOnClickListener(v -> queryVersion()); controls();
    }

    private void controls() {
        pick.setEnabled(!busy); wifi.setEnabled(!busy);
        connect.setEnabled(!busy && firmware != null);
        if (busy) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void selectFile() {
        if (busy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try { startActivityForResult(intent, PICK); }
        catch (RuntimeException error) { status.setText("无法打开文件选择器"); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK || result != RESULT_OK || data == null || data.getData() == null || busy) return;
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) { status.setText("请选择本地文件"); return; }
        busy = true; controls(); status.setText("正在读取文件并计算 MD5…");
        io.execute(() -> {
            File selected = null;
            try {
                String name = "";
                try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
                }
                if (name == null || name.length() > 200 || !name.toLowerCase(java.util.Locale.ROOT).endsWith(".bin")
                    || name.contains("/") || name.contains("\\") || name.codePoints().anyMatch(c -> c < 32))
                    throw new IOException("请选择文件名有效的 .bin 升级包");
                selected = File.createTempFile("meter-ota-", ".bin", getCacheDir());
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("无法读取固件");
                    MeterOtaWire.copyFirmware(input, selected);
                }
                String hash = MeterOtaWire.md5(selected), label = name; File ready = selected;
                if (destroyed) { ready.delete(); return; }
                runOnUiThread(() -> {
                    if (destroyed) { ready.delete(); return; }
                    if (firmware != null) firmware.delete();
                    firmware = ready; fileName = label; md5 = hash;
                    fileInfo.setText(fileName + "\n" + firmware.length() + " 字节\nMD5: " + md5);
                    status.setText("文件已就绪。请连接仪表热点，再读取版本。"); busy = false; controls();
                });
            } catch (Exception error) {
                if (selected != null) selected.delete(); fail("文件读取失败：" + error.getMessage());
            }
        });
    }

    private Socket wifiSocket() throws IOException {
        ConnectivityManager manager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        Network selected = null;
        int wifiCount = 0;
        if (manager != null) {
            for (Network network : manager.getAllNetworks()) {
                NetworkCapabilities caps = manager.getNetworkCapabilities(network);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    wifiCount++;
                    selected = network;
                }
            }
        }
        // 兼容提示要具体：报"多个 Wi-Fi"时把数字带上，报"没连"时指回热点连接步骤——
        // 否则用户只看到"失败"，不知道是没连还是连错了。
        if (wifiCount > 1) throw new IOException("检测到 " + wifiCount + " 个 Wi-Fi 网络，请断开其它 Wi-Fi 只保留仪表热点");
        if (selected == null) throw new IOException("请先在系统设置连接仪表热点 ZEEHO-xxxx（点下面的「打开 Wi-Fi 设置」）");
        Socket connected = selected.getSocketFactory().createSocket(); socket = connected;
        connected.connect(new InetSocketAddress("192.168.0.1", 10086), 5000);
        return connected;
    }

    private void queryVersion() {
        if (busy || firmware == null) return;
        busy = true; controls(); progress.setProgress(0); status.setText("正在连接仪表并查询版本…");
        io.execute(() -> {
            try {
                if (destroyed) return;
                MeterOtaWire client = new MeterOtaWire(wifiSocket()); wire = client;
                if (destroyed) { closeConnection(); return; }
                String version = client.version();
                runOnUiThread(() -> {
                    if (destroyed) return;
                    awaitingConfirmation = true;
                    confirmation = new AlertDialog.Builder(this).setTitle("确认向当前 Wi-Fi 仪表推送")
                        .setMessage("仪表返回版本：" + version + "\n\n固件：" + fileName + "\nMD5: " + md5
                            + "\n\n当前 Wi-Fi 仪表不一定是面板中选中的车辆。版本查询和 MD5 不能验证硬件适配或固件真实性。"
                            + "\n\n我已确认连接的是自己的 AE5I Gemini 仪表，升级包匹配，并理解断电或错误固件可能导致仪表变砖。")
                        .setNegativeButton("取消", (d, which) -> cancelBeforeStart())
                        .setPositiveButton("确认并推送", (d, which) -> {
                            awaitingConfirmation = false;
                            io.execute(() -> push(client));
                        }).setOnCancelListener(d -> cancelBeforeStart()).show();
                });
            } catch (Exception error) {
                closeConnection();
                // 连不上 192.168.0.1:10086 的常见原因是"Wi-Fi 连了但不是仪表热点"（家里路由器
                // 也算 Wi-Fi），把提示落到具体动作上，别只抛原始异常文本。
                String detail = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
                fail("连接或版本查询失败：" + detail
                    + "\n请确认当前 Wi-Fi 是仪表热点 ZEEHO-xxxx（不是家里路由器），仪表已通电并停在升级页。");
            }
        });
    }

    private void push(MeterOtaWire client) {
        try {
            if (destroyed) return;
            byte[] start = new JSONObject().put("size", firmware.length()).put("md5", md5)
                .put("name", fileName).put("type", "gemini").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            int[] last = {-1};
            String result = client.push(firmware, start, (sent, total) -> {
                int percent = (int) (sent * 100 / total);
                if (percent != last[0]) {
                    last[0] = percent;
                    runOnUiThread(() -> {
                        if (!destroyed) { progress.setProgress(percent); status.setText(percent == 100 ? "传输完成，等待仪表校验响应…" : "正在推送：" + percent + "%"); }
                    });
                }
            });
            fail("已收到仪表校验响应（不代表升级成功）：\n" + result + "\n\n请保持仪表供电，观察重启及版本变化。确认结果前不要重复刷写。");
        } catch (Exception error) {
            fail((client.started ? "升级请求已发出，结果未知。请保持仪表供电，检查仪表状态，勿直接重试。\n" : "推送未开始：") + error.getMessage());
        } finally { closeConnection(); }
    }

    private void fail(String message) {
        runOnUiThread(() -> { if (!destroyed) { status.setText(message); busy = false; controls(); } });
    }
    private void cancelBeforeStart() {
        awaitingConfirmation = false; closeConnection(); busy = false; controls(); status.setText("已取消，未发送升级请求");
    }
    private void closeConnection() {
        MeterOtaWire client = wire; wire = null; if (client != null) client.close();
        Socket old = socket; socket = null; if (old != null) try { old.close(); } catch (IOException ignored) { }
    }
    @Override protected void onStop() {
        super.onStop();
        if (awaitingConfirmation) { if (confirmation != null) confirmation.dismiss(); cancelBeforeStart(); }
    }
    @Override public void onBackPressed() {
        if (!busy) { super.onBackPressed(); return; }
        new AlertDialog.Builder(this).setTitle("离开升级页面？")
            .setMessage("离开会中断当前操作。若升级请求已发送，结果可能未知，请保持仪表供电并检查状态。")
            .setNegativeButton("继续等待", null).setPositiveButton("中断并离开", (d, w) -> finish()).show();
    }
    @Override protected void onDestroy() {
        destroyed = true; closeConnection(); io.shutdownNow();
        File old = firmware;
        if (old != null) old.delete();
        if (confirmation != null) confirmation.dismiss();
        super.onDestroy();
    }
}
