package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Bundle;
import android.os.LocaleList;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/**
 * Isolation-only resource regression check. Optional extras: runId and targetPackage.
 * The target defaults to this .legacyprobe package; the only other allowed target is
 * the production package, opened with createPackageContext(name, 0) for resources only.
 * No app/system locale, account, preference, Activity, or service is changed or started.
 */
public final class LocaleResourceCheckActivity extends Activity {
    private static final String TAG = "LocaleResourceCheck";
    private static final String PROBE_PACKAGE = "io.github.lswlc33.zeehocoui.legacyprobe";
    private static final String PRODUCTION_PACKAGE = "io.github.lswlc33.zeehocoui";
    private static final String REPORT_FILE = "locale-resource-report.txt";

    // Fixed expectations, not strings read from another localized Context: the unfixed
    // resources must be able to fail when Android selects English after a Chinese locale.
    // The first supported zh/en language wins; no supported language defaults to Chinese.
    private static final LocaleCase[] CASES = {
        new LocaleCase("zh-CN", false),
        new LocaleCase("zh-CN,en-US", false),
        new LocaleCase("zh-Hans-CN,en-US", false),
        new LocaleCase("zh-TW,en-US", false),
        new LocaleCase("zh-HK,en-GB", false),
        new LocaleCase("en-US", true),
        new LocaleCase("en-US,zh-CN", true),
        new LocaleCase("en-GB,zh-CN", true),
        new LocaleCase("fr-FR,zh-CN,en-US", false),
        new LocaleCase("fr-FR,en-US,zh-CN", true),
        new LocaleCase("ja-JP", false),
    };

    // Snapshots of current real, non-format bilingual resources in values/strings_coui.xml,
    // values-en/strings_coui_core.xml and values-en/strings_coui_features.xml.
    // Dynamic lookup deliberately avoids a probe-only R reference retaining a ship resource.
    private static final Sample[] SAMPLES = {
        new Sample("coui_home", "爱车", "My vehicle"),
        new Sample("coui_settings", "车辆设置", "Vehicle settings"),
        new Sample("coui_me", "我的", "Me"),
        new Sample("me_open_settings", "APP 设置", "App settings"),
        new Sample("me_bg_title", "后台任务", "Background"),
        new Sample("coui_widgets", "桌面小组件", "Home screen widgets"),
        new Sample("me_login_title", "登录与账号", "Login and accounts"),
        new Sample("coui_add_account", "添加账号", "Add account"),
        new Sample("coui_login_token", "token 登录", "Token"),
        new Sample("coui_login_phone", "手机号登录", "Phone"),
        new Sample("coui_verify_save", "验证并保存", "Verify and save"),
        new Sample("coui_cancel", "取消", "Cancel"),
        new Sample("coui_no_data", "暂无数据", "No data yet"),
        new Sample("coui_location", "车辆位置", "Vehicle location"),
        new Sample("coui_open_map", "在地图中查看", "View on map"),
        new Sample("coui_request_failed", "请求未完成，请检查网络与登录信息",
                "Request not completed. Check your connection and sign-in."),
        new Sample("coui_search_empty", "没有匹配的功能", "No matching features"),
        new Sample("coui_back", "返回", "Back"),
        new Sample("coui_confirm", "确认", "Confirm"),
        new Sample("coui_remove_account", "删除此账号？", "Remove this account?"),
    };

    private final StringBuilder report = new StringBuilder();
    private int cases;
    private int failedCases;
    private int assertions;
    private int sampleAssertions;
    private int failures;
    private String runId;
    private String targetPackage;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        runId = UUID.randomUUID().toString();
        targetPackage = getPackageName();
        try {
            String suppliedRunId = getIntent().getStringExtra("runId");
            if (suppliedRunId != null && !suppliedRunId.trim().isEmpty()) runId = suppliedRunId;
            String suppliedTarget = getIntent().getStringExtra("targetPackage");
            if (suppliedTarget != null && !suppliedTarget.isEmpty()) targetPackage = suppliedTarget;
            line("RUN runId=" + quoted(runId) + " hostPackage=" + quoted(getPackageName())
                    + " targetPackage=" + quoted(targetPackage));
            if (!PROBE_PACKAGE.equals(getPackageName())) {
                throw new IllegalStateException("Probe must run only in " + PROBE_PACKAGE);
            }
            if (!getPackageName().equals(targetPackage) && !PRODUCTION_PACKAGE.equals(targetPackage)) {
                throw new IllegalArgumentException("targetPackage must be the probe itself or "
                        + PRODUCTION_PACKAGE);
            }
            Context target = getPackageName().equals(targetPackage)
                    ? this : createPackageContext(targetPackage, 0);
            runMatrix(target);
        } catch (Exception error) {
            recordException("setup-or-matrix runId=" + quoted(runId)
                    + " targetPackage=" + quoted(targetPackage), error);
        }
        saveReport();
        setResult(failures == 0 ? RESULT_OK : RESULT_CANCELED, new Intent()
                .putExtra("runId", runId).putExtra("targetPackage", targetPackage)
                .putExtra("cases", cases).putExtra("assertions", assertions)
                .putExtra("failures", failures).putExtra("reportFile", REPORT_FILE));
        TextView text = new TextView(this);
        text.setText(report.toString());
        text.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        setContentView(scroll);
    }

    private void runMatrix(Context target) {
        Resources base = target.getResources();
        LocaleList originalDefault = LocaleList.getDefault();
        LocaleList originalHost = getResources().getConfiguration().getLocales();
        LocaleList originalTarget = base.getConfiguration().getLocales();
        line("ENV targetApk=" + quoted(target.getApplicationInfo().sourceDir)
                + " targetLocales=" + quoted(originalTarget.toLanguageTags())
                + " hostLocales=" + quoted(originalHost.toLanguageTags())
                + " defaultLocales=" + quoted(originalDefault.toLanguageTags())
                + " assetLocales=" + quoted(Arrays.toString(base.getAssets().getLocales())));
        line("EXPECT cases=" + CASES.length + " samplesPerCase=" + SAMPLES.length
                + " sampleAssertions=" + (CASES.length * SAMPLES.length)
                + " policy=first-supported-zh-or-en,otherwise-default-Chinese");
        for (LocaleCase localeCase : CASES) {
            cases++;
            int failuresBefore = failures;
            int assertionsBefore = assertions;
            line("CASE index=" + cases + " requested=" + quoted(localeCase.tags)
                    + " expectedLanguage=" + (localeCase.english ? "en" : "zh"));
            try {
                LocaleList requested = LocaleList.forLanguageTags(localeCase.tags);
                Configuration configuration = new Configuration(base.getConfiguration());
                configuration.setLocales(requested);
                Context localized = target.createConfigurationContext(configuration);
                // Android may reorder the effective list after matching supported resources;
                // record it without replacing the requested list or deriving expected text from it.
                line("LOCALES requested=" + quoted(requested.toLanguageTags())
                        + " override=" + quoted(configuration.getLocales().toLanguageTags())
                        + " effective=" + quoted(localized.getResources()
                                .getConfiguration().getLocales().toLanguageTags()));
                for (Sample sample : SAMPLES) checkSample(localized, sample, localeCase);
            } catch (Exception error) {
                recordException("case=" + quoted(localeCase.tags), error);
            }
            int caseFailures = failures - failuresBefore;
            if (caseFailures != 0) failedCases++;
            line("CASE_RESULT requested=" + quoted(localeCase.tags)
                    + " assertions=" + (assertions - assertionsBefore)
                    + " failures=" + caseFailures + " result=" + (caseFailures == 0 ? "PASS" : "FAIL"));
        }
        check(cases == CASES.length, "all-cases-attempted expected=" + CASES.length + " actual=" + cases);
        check(originalDefault.equals(LocaleList.getDefault()), "default-locales-unchanged before="
                + quoted(originalDefault.toLanguageTags()) + " after="
                + quoted(LocaleList.getDefault().toLanguageTags()));
        check(originalHost.equals(getResources().getConfiguration().getLocales()),
                "host-locales-unchanged before=" + quoted(originalHost.toLanguageTags())
                        + " after=" + quoted(getResources().getConfiguration().getLocales().toLanguageTags()));
        check(originalTarget.equals(base.getConfiguration().getLocales()),
                "target-locales-unchanged before=" + quoted(originalTarget.toLanguageTags())
                        + " after=" + quoted(base.getConfiguration().getLocales().toLanguageTags()));
    }

    private void checkSample(Context localized, Sample sample, LocaleCase localeCase) {
        sampleAssertions++;
        String expected = localeCase.english ? sample.english : sample.chinese;
        String detail = "case=" + quoted(localeCase.tags) + " key=" + sample.key
                + " expected=" + quoted(expected);
        try {
            Resources resources = localized.getResources();
            int id = resources.getIdentifier(sample.key, "string", targetPackage);
            if (id == 0) {
                check(false, detail + " actual=<missing> missingID=true");
                return;
            }
            String actual = localized.getString(id);
            check(expected.equals(actual), detail + " id=0x" + Integer.toHexString(id)
                    + " actual=" + quoted(actual));
        } catch (Exception error) {
            recordException(detail, error);
        }
    }

    private void check(boolean passed, String detail) {
        assertions++;
        if (!passed) failures++;
        line((passed ? "PASS " : "FAIL ") + detail);
    }

    private void recordException(String detail, Exception error) {
        check(false, detail + " exception=" + quoted(error.toString()));
        line(Log.getStackTraceString(error));
    }

    private String summary() {
        return "SUMMARY runId=" + quoted(runId) + " targetPackage=" + quoted(targetPackage)
                + " cases=" + cases + " plannedCases=" + CASES.length
                + " failedCases=" + failedCases + " assertions=" + assertions
                + " sampleAssertions=" + sampleAssertions + " failures=" + failures
                + " result=" + (failures == 0 ? "PASS" : "FAIL");
    }

    private void saveReport() {
        String summary = summary();
        report.append(summary).append('\n');
        try (Writer writer = new OutputStreamWriter(
                openFileOutput(REPORT_FILE, MODE_PRIVATE), StandardCharsets.UTF_8)) {
            writer.write(report.toString());
        } catch (IOException error) {
            recordException("save-report file=" + REPORT_FILE, error);
            line(summary());
            throw new IllegalStateException("Cannot save " + REPORT_FILE, error);
        }
        // Announce the final result only after the private report has been saved.
        Log.i(TAG, summary);
    }

    private void line(String value) {
        report.append(value).append('\n');
        Log.i(TAG, value);
    }

    private static String quoted(String value) {
        if (value == null) return "<null>";
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t") + "\"";
    }

    private static final class LocaleCase {
        final String tags;
        final boolean english;

        LocaleCase(String tags, boolean english) {
            this.tags = tags;
            this.english = english;
        }
    }

    private static final class Sample {
        final String key;
        final String chinese;
        final String english;

        Sample(String key, String chinese, String english) {
            this.key = key;
            this.chinese = chinese;
            this.english = english;
        }
    }
}
