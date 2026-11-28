package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Synthetic provider/activity only. This does not exercise an Android picker or real filesystem. */
public final class CouiLogExportContract {
    private static int checks;
    private interface Attempt { void run() throws Exception; }
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    private static void failure(String code, Attempt work) throws Exception {
        try { work.run(); throw new AssertionError("Expected " + code); }
        catch (IOException actual) { check(code.equals(actual.getMessage()), code + ": " + actual.getMessage()); }
    }
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 29;
        Context modern = new Context();
        String receipt = AppLogExport.export(modern);
        check(receipt.contains("\"destination\":\"mediaStore\"") && receipt.contains("\"published\":true"), "Modern published receipt");
        check(modern.resolver.events.equals(Arrays.asList("insert", "open", "close", "publish")), "Close precedes publication");
        check(AppLog.TEXT.equals(new String(modern.resolver.bytes.toByteArray(), StandardCharsets.UTF_8)), "Only supplied sanitized snapshot is written");
        Context closeFailure = new Context(); closeFailure.resolver.failClose = true;
        failure("export_write_failed", () -> AppLogExport.export(closeFailure));
        check(closeFailure.resolver.events.contains("delete") && !closeFailure.resolver.events.contains("publish"), "Close failure rolls back without publication");
        Context publishFailure = new Context(); publishFailure.resolver.failPublish = true;
        failure("export_publish_failed", () -> AppLogExport.export(publishFailure));
        check(publishFailure.resolver.events.get(publishFailure.resolver.events.size() - 1).equals("delete"), "Publish failure removes pending item");
        Build.VERSION.SDK_INT = 28;
        failure("export_activity_required", () -> AppLogExport.export(new Context()));
        Activity cancelled = new Activity();
        cancelled.result = request -> AppLogExport.onActivityResult(request, Activity.RESULT_CANCELED, null);
        failure("export_cancelled", () -> AppLogExport.export(cancelled));
        check(cancelled.resolver.events.isEmpty(), "Cancellation never opens a destination");
        Activity legacy = new Activity();
        legacy.result = request -> {
            check(!AppLogExport.onActivityResult(123, Activity.RESULT_OK, new Intent()), "Unrelated result is ignored");
            try { failure("export_busy", () -> AppLogExport.export(legacy)); }
            catch (Exception actual) { throw new AssertionError(actual); }
            check(AppLogExport.onActivityResult(request, Activity.RESULT_OK, new Intent().setData(Uri.parse("content://synthetic/document"))), "Own result is consumed");
        };
        receipt = AppLogExport.export(legacy);
        check(receipt.contains("\"destination\":\"saf\"") && receipt.contains("\"userSelected\":true") && receipt.contains("\"path\":\"\""), "SAF never invents a fixed output path");
        check(legacy.resolver.events.equals(Arrays.asList("open", "close")), "SAF callback unblocks write after a prior cancellation");
        Activity invalid = new Activity();
        invalid.result = request -> AppLogExport.onActivityResult(request, Activity.RESULT_OK, new Intent().setData(Uri.parse("file:///synthetic/not-allowed")));
        failure("export_invalid_destination", () -> AppLogExport.export(invalid));
        check(invalid.resolver.events.isEmpty(), "Non-content URI never receives output");
        Activity failedWrite = new Activity(); failedWrite.resolver.failClose = true;
        failedWrite.result = request -> AppLogExport.onActivityResult(request, Activity.RESULT_OK, new Intent().setData(Uri.parse("content://synthetic/failed")));
        failure("export_write_failed", () -> AppLogExport.export(failedWrite));
        check(failedWrite.resolver.events.contains("delete"), "SAF write failure deletes only the returned destination");
        Activity pickerFailure = new Activity();
        failure("export_picker_failed", () -> AppLogExport.export(pickerFailure));
        Build.VERSION.SDK_INT = 29;
        check(AppLogExport.export(new Context()).contains("\"published\":true"), "Busy flag releases after failure");
        System.out.println("COUI production log exporter synthetic contract PASS (" + checks + " checks)");
    }
}
