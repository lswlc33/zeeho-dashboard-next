package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 导出只走系统文件选择器；不提供网页、Provider 或自动上传接口。 */
public final class InductiveDiagnosticsActivity extends Activity {
    private static final int REQUEST_EXPORT = 2102;
    private static final String PENDING_SNAPSHOT = "pending_snapshot";
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout page;
    private TextView status;
    private TextView preview;
    private Button export;
    private Button retry;
    private InductiveUi ui;
    private boolean busy;
    private boolean freezing;
    private boolean pickerOpen;
    private String pendingSnapshot = "";
    private final Runnable exportWatch = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            boolean running = InductiveDiagnostics.exportBusy();
            export.setEnabled(!running && !pickerOpen);
            retry.setEnabled(!running && !pickerOpen);
            if (busy && !running) {
                busy = false;
                String state = InductiveDiagnostics.exportState();
                if ((freezing && "export_snapshot".equals(state)) || pendingSnapshot.isEmpty()) {
                    String id = InductiveDiagnostics.latestSnapshot(InductiveDiagnosticsActivity.this);
                    if (!id.isEmpty()) { pendingSnapshot = id; retry.setVisibility(View.VISIBLE); }
                }
                freezing = false;
                if ("export_written".equals(state)) status.setText(R.string.inductive_diag_export_success);
                else if ("export_failed".equals(state)) status.setText(R.string.inductive_diag_export_failed);
                else status.setText(R.string.inductive_diag_snapshot_ready);
            }
            main.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        InductiveUi.applyTheme(this);
        super.onCreate(saved);
        if (saved != null) {
            pendingSnapshot = saved.getString(PENDING_SNAPSHOT, "");
            freezing = saved.getBoolean("freezing", false);
            pickerOpen = saved.getBoolean("picker_open", false);
        }
        if (pendingSnapshot.isEmpty()) pendingSnapshot = InductiveDiagnostics.latestSnapshot(this);
        ui = new InductiveUi(this);
        ui.window();
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true); scroll.setFillViewport(true);
        scroll.setBackgroundColor(ui.page);
        page = ui.column();
        page.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(28));
        scroll.addView(page, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        TextView done = ui.action(page, R.string.inductive_back);
        done.setOnClickListener(v -> finish());
        ui.title(page, getString(R.string.inductive_diag_title), 20, false);

        LinearLayout result = ui.card(page);
        ui.title(result, getString(R.string.inductive_diag_results), 17, false);
        ui.text(result, getString(R.string.inductive_diag_export_hint), 13, true);
        export = ui.button(result, R.string.inductive_diag_export, true);
        export.setOnClickListener(v -> prepareExport());
        status = ui.text(result, getString(R.string.inductive_diag_loading), 14, true);
        retry = ui.button(result, R.string.inductive_diag_retry_export, false);
        retry.setOnClickListener(v -> chooseDestination());
        retry.setVisibility(pendingSnapshot.isEmpty() ? View.GONE : View.VISIBLE);
        TextView stop = ui.action(result, R.string.inductive_diag_cancel_export);
        stop.setOnClickListener(v -> InductiveDiagnostics.cancelExport());

        LinearLayout details = ui.card(page);
        TextView toggle = ui.action(details, R.string.inductive_diag_details);
        ui.text(details, getString(R.string.inductive_diag_details_notice), 12, true);
        // 只折叠展示，不延迟读取/冻结；完整预览仍由原来的 load() 在后台准备。
        preview = ui.text(details, "", 12, true);
        preview.setTextIsSelectable(true);
        preview.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        android.graphics.drawable.GradientDrawable previewBackground = new android.graphics.drawable.GradientDrawable();
        previewBackground.setColor(ui.inset);
        previewBackground.setCornerRadius(ui.dp(12));
        preview.setBackground(previewBackground);
        preview.setVisibility(View.GONE);
        toggle.setOnClickListener(v -> {
            boolean show = preview.getVisibility() != View.VISIBLE;
            preview.setVisibility(show ? View.VISIBLE : View.GONE);
            toggle.setText(show ? R.string.inductive_diag_details_hide : R.string.inductive_diag_details);
        });

        LinearLayout tools = ui.card(page);
        TextView refresh = ui.action(tools, R.string.inductive_diag_refresh);
        refresh.setOnClickListener(v -> load());
        TextView guide = ui.action(tools, R.string.inductive_diag_guide);
        guide.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle(R.string.inductive_diag_guide)
            .setMessage(R.string.inductive_diag_guide_text).setPositiveButton(android.R.string.ok, null).show());
        ui.text(tools, getString(R.string.inductive_diag_privacy), 12, true);
        load();
    }

    private void load() {
        InductiveDiagnostics.read(this, value -> {
            String text;
            try { text = value.toString(2); } catch (Exception ignored) { text = value.toString(); }
            if (text.length() > 24000) text = text.substring(0, 24000) + "\n\n" + getString(R.string.inductive_diag_preview_short);
            String prepared = text;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                JSONArray runs = value.optJSONArray("runs");
                int count = runs == null ? 0 : runs.length();
                boolean incomplete = value.optBoolean("reportUnavailable") || value.optBoolean("recordingIncomplete")
                    || value.optInt("unreadableRuns") > 0 || value.optInt("incompleteRuns") > 0 || value.optInt("queueRejectedOperations") > 0;
                for (int i = 0; runs != null && i < runs.length(); i++) {
                    JSONObject run = runs.optJSONObject(i);
                    if (run != null && run.optJSONObject("summary") != null) incomplete |= run.optJSONObject("summary").optBoolean("limited");
                }
                status.setText(getString(R.string.inductive_diag_summary, count)
                    + (incomplete ? "\n" + getString(R.string.inductive_diag_limited) : "")
                    + (value.optInt("retentionPrunedRuns") > 0 ? "\n" + getString(R.string.inductive_diag_pruned) : ""));
                preview.setText(prepared);
            });
        });
    }

    private void prepareExport() {
        if (busy || pickerOpen || InductiveDiagnostics.exportBusy()) return;
        busy = true; freezing = true; export.setEnabled(false); retry.setEnabled(false);
        status.setText(R.string.inductive_diag_loading);
        InductiveDiagnostics.freeze(this, id -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            busy = false; freezing = false; export.setEnabled(true); retry.setEnabled(true);
            if (id.isEmpty()) { showFailure(); return; }
            pendingSnapshot = id;
            retry.setVisibility(View.VISIBLE);
            chooseDestination();
        }));
    }

    private void chooseDestination() {
        if (busy || pickerOpen || InductiveDiagnostics.exportBusy() || pendingSnapshot.isEmpty()) return;
        new AlertDialog.Builder(this).setTitle(R.string.inductive_diag_export)
            .setMessage(R.string.inductive_diag_export_notice)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                try {
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/json").putExtra(Intent.EXTRA_TITLE, "inductive-diagnostics-"
                            + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".json");
                    pickerOpen = true;
                    startActivityForResult(intent, REQUEST_EXPORT);
                } catch (RuntimeException ignored) { pickerOpen = false; showFailure(); }
            }).show();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != REQUEST_EXPORT) return;
        pickerOpen = false;
        if (result != RESULT_OK || data == null || data.getData() == null) {
            status.setText(R.string.inductive_diag_export_cancelled);
            return;
        }
        busy = true; freezing = false; export.setEnabled(false); retry.setEnabled(false);
        InductiveDiagnostics.exportSnapshot(this, pendingSnapshot, data.getData(), ok -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            busy = false; export.setEnabled(true); retry.setEnabled(true);
            if (ok) {
                status.setText(R.string.inductive_diag_export_success);
                Toast.makeText(this, R.string.inductive_diag_export_success, Toast.LENGTH_LONG).show();
            } else showFailure();
        }));
    }

    private void showFailure() {
        status.setText(R.string.inductive_diag_export_failed);
        Toast.makeText(this, R.string.inductive_diag_export_failed, Toast.LENGTH_LONG).show();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString(PENDING_SNAPSHOT, pendingSnapshot);
        out.putBoolean("freezing", freezing);
        out.putBoolean("picker_open", pickerOpen);
        super.onSaveInstanceState(out);
    }

    @Override protected void onResume() {
        super.onResume(); AppState.foreground = true;
        busy = InductiveDiagnostics.exportBusy();
        if (!busy && freezing) {
            if ("export_snapshot".equals(InductiveDiagnostics.exportState())) {
                String id = InductiveDiagnostics.latestSnapshot(this);
                if (!id.isEmpty()) pendingSnapshot = id;
            }
            freezing = false;
        }
        if (pendingSnapshot.isEmpty()) pendingSnapshot = InductiveDiagnostics.latestSnapshot(this);
        retry.setVisibility(pendingSnapshot.isEmpty() ? View.GONE : View.VISIBLE);
        main.removeCallbacks(exportWatch); main.post(exportWatch);
    }

    @Override protected void onPause() {
        main.removeCallbacks(exportWatch);
        AppState.foreground = false; super.onPause();
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null); super.onDestroy();
    }

}
