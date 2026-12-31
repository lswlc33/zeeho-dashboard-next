package io.github.lswlc33.zeehowebnext;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.content.Context;
import android.os.Handler;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** All identities and credentials in this fixture are synthetic; no transport exists. */
public final class CouiAccountPoolSelectionContract {
    private static final Context C = new Context();
    private static final int AUTO_JOB = 2102;
    private static final JobScheduler JOBS = (JobScheduler) C.getSystemService(Context.JOB_SCHEDULER_SERVICE);
    private static final String CURRENT = "synthetic_current";
    private static final String LEGACY = "legacy:" + CURRENT;
    private static int passed, failed;
    private static Method controls;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static void eq(Object actual, Object expected, String message) {
        check(java.util.Objects.equals(actual, expected), message + " expected=" + expected + " actual=" + actual);
    }
    private static void test(String name, Runnable body) {
        try { reset(); body.run(); passed++; System.out.println("PASS " + name); }
        catch (Throwable failure) { failed++; System.out.println("FAIL " + name + ": " + failure); }
    }
    private static void reset() {
        Thread.interrupted();
        AutoTaskRunner.cancelAll();
        PanelStore.reset();
        NativeStore.session = new NativeStore.Session(CURRENT, "synthetic-session-token", "synthetic-session-uid");
        NativeStore.scopes.clear();
        NativeStore.enabled = true;
        NativeStore.scheduleTime = "00:00";
        NativeStore.randomEnabled = false;
        NativeStore.randomRange = 15;
        NativeStore.completedDay = "";
        JOBS.cancel(AUTO_JOB);
        AlarmScheduler.at = 0L;
        Handler.pending = null;
        ApiClient.reset();
    }
    private static JSONObject row(String id, String token, Object uid, boolean noSign) {
        return new JSONObject().put("id", id).put("token", token).put("uid", uid).put("noSign", noSign);
    }
    private static JSONObject current(boolean noSign) {
        return row(CURRENT, "synthetic-pool-current-token", "synthetic-pool-current-uid", noSign);
    }
    private static JSONObject other(String id) {
        return row(id, "synthetic-token-" + id, "synthetic-uid-" + id, false);
    }
    private static String pool(JSONObject... rows) {
        JSONArray accounts = new JSONArray();
        for (JSONObject row : rows) accounts.put(row);
        return new JSONObject().put("v", 1).put("accounts", accounts).toString();
    }
    @SuppressWarnings("unchecked")
    private static List<AutoTaskRunner.Control> selected() {
        try { return (List<AutoTaskRunner.Control>) controls.invoke(new AutoTaskJobService()); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    private static String id(AutoTaskRunner.Control control) {
        return control.account == null ? "legacy:" + control.session.accountId : control.account.id;
    }
    private static List<String> ids(List<AutoTaskRunner.Control> selected) {
        List<String> ids = new ArrayList<>();
        for (AutoTaskRunner.Control control : selected) ids.add(id(control));
        return ids;
    }
    private static String write(String token, String uid) { return token + "/" + uid + "/synthetic-post"; }
    private static String legacyWrite() { return write("synthetic-session-token", "synthetic-session-uid"); }
    private static String poolWrite(String account) { return write("synthetic-token-" + account, "synthetic-uid-" + account); }
    private static void exercise(String raw, List<String> expectedIds, List<String> expectedWrites) {
        PanelStore.raw = raw;
        List<AutoTaskRunner.Control> selected = selected();
        int reads = PanelStore.reads;
        List<String> active = new ArrayList<>();
        for (AutoTaskRunner.Control control : selected) {
            if (!control.active(C)) continue;
            active.add(id(control));
            AutoTaskRunner.Result result = AutoTaskRunner.run(C, control);
            check(result.ok, "production Runner failed for " + id(control) + ": " + result.message);
        }
        System.out.println("OBSERVE selected=" + ids(selected) + " active=" + active + " syntheticLikeWrites=" + ApiClient.writes.size() + " selectionReads=" + reads);
        // Assert after running: a red baseline must still demonstrate the synthetic write reachability.
        eq(ids(selected), expectedIds, "production Job controls");
        eq(active, expectedIds, "production Control.active");
        eq(ApiClient.writes, expectedWrites, "synthetic API recorder credential ownership/order");
        eq(ApiClient.taskReads, expectedWrites.size() * 2, "initial and final task verification reads");
        eq(ApiClient.squares, expectedWrites.size(), "like source lookup count");
        eq(reads, 1, "selection must use exactly one pool read");
    }
    private static void blocked(String raw) { exercise(raw, List.of(), List.of()); }
    private static void noSession() { NativeStore.session = new NativeStore.Session("", "", ""); }

    private static AutoTaskRunner.Control capturedLegacy() {
        PanelStore.raw = pool();
        List<AutoTaskRunner.Control> selected = selected();
        eq(ids(selected), List.of(LEGACY), "one initially selected legacy control");
        AutoTaskRunner.Control control = selected.get(0);
        check(control.active(C), "legacy starts active");
        return control;
    }
    private static void mutateLegacy(String mutation) {
        switch (mutation) {
            case "noSign": PanelStore.raw = pool(current(true)); break;
            case "noSignMissingToken": PanelStore.raw = pool(current(true).put("token", "")); break;
            case "noSignBeyondCap": {
                List<JSONObject> rows = new ArrayList<>();
                for (int i = 0; i < 21; i++) rows.add(other("synthetic_late_" + i));
                rows.add(current(true)); PanelStore.raw = pool(rows.toArray(new JSONObject[0])); break;
            }
            case "corrupt": PanelStore.raw = "{"; break;
            case "unknown": PanelStore.raw = new JSONObject(pool()).put("v", 2).toString(); break;
            case "unavailable": PanelStore.available = false; break;
            case "readException": PanelStore.throwRead = true; break;
            default: throw new AssertionError("unknown synthetic mutation");
        }
    }

    public static void main(String[] args) throws Exception {
        controls = AutoTaskJobService.class.getDeclaredMethod("controls");
        controls.setAccessible(true);
        test("explicit current noSign cannot create an active legacy write control", () -> blocked(pool(current(true))));
        test("all noSign stays empty", () -> blocked(pool(current(true), other("synthetic_b").put("noSign", true))));
        test("partial noSign keeps other participant and excludes current fallback", () -> exercise(
            pool(current(true), other("synthetic_b")), List.of("synthetic_b"), List.of(poolWrite("synthetic_b"))));
        test("noSign with missing token still forbids stale current fallback", () -> exercise(
            pool(current(true).put("token", ""), other("synthetic_b")), List.of("synthetic_b"), List.of(poolWrite("synthetic_b"))));
        test("noSign with invalidAt still forbids current fallback", () -> blocked(pool(current(true).put("invalidAt", 5))));
        test("missing pool preserves legacy fallback", () -> exercise(null, List.of(LEGACY), List.of(legacyWrite())));
        test("valid v1 empty pool preserves legacy fallback", () -> exercise(pool(), List.of(LEGACY), List.of(legacyWrite())));
        test("unlisted old session remains appended after participants", () -> exercise(
            pool(other("synthetic_b")), List.of("synthetic_b", LEGACY), List.of(poolWrite("synthetic_b"), legacyWrite())));
        test("current participant uses its own pool credentials exactly once", () -> exercise(pool(current(false)), List.of(CURRENT),
            List.of(write("synthetic-pool-current-token", "synthetic-pool-current-uid"))));
        test("normal participation keeps order and first-id credentials", () -> {
            noSession();
            exercise(pool(other("synthetic_b"), other("synthetic_a"), row("synthetic_b", "synthetic-wrong-token", "synthetic-wrong-uid", false)),
                List.of("synthetic_b", "synthetic_a"), List.of(poolWrite("synthetic_b"), poolWrite("synthetic_a")));
        });
        test("duplicate later noSign does not override first participating id", () -> exercise(
            pool(current(false), current(true)), List.of(CURRENT), List.of(write("synthetic-pool-current-token", "synthetic-pool-current-uid"))));
        test("duplicate later participant cannot override first noSign id", () -> blocked(pool(current(true), current(false))));
        test("invalid identifiers are ignored and Bearer/numeric uid normalization survives", () -> {
            noSession();
            exercise(pool(other("bad id"), row("synthetic_numeric", " bEaReR synthetic-normalized-token ", 12345, false)),
                List.of("synthetic_numeric"), List.of(write("synthetic-normalized-token", "12345")));
        });
        test("empty token first duplicate cannot borrow another credential", () -> {
            noSession(); blocked(pool(other("synthetic_a").put("token", ""), other("synthetic_a")));
        });
        test("invalidAt-only current retains previous fallback semantics", () -> exercise(
            pool(current(false).put("invalidAt", 2)), List.of(LEGACY), List.of(legacyWrite())));
        test("disabled participant scope keeps prior empty-controls legacy behavior", () -> {
            NativeStore.scopes.put(CURRENT, new NativeStore.AutoTaskSettings(false, false));
            exercise(pool(current(false)), List.of(LEGACY), List.of());
        });
        test("scope filtering does not override current explicit noSign", () -> {
            NativeStore.scopes.put("synthetic_b", new NativeStore.AutoTaskSettings(false, false));
            blocked(pool(current(true), other("synthetic_b")));
        });
        test("missing without ready session stays empty", () -> { noSession(); blocked(null); });
        test("valid empty without ready session stays empty", () -> { noSession(); blocked(pool()); });
        test("token-only participant never gets a borrowed session uid", () -> {
            noSession(); exercise(pool(row("synthetic_token_only", "synthetic-only-token", "", false)), List.of("synthetic_token_only"), List.of());
        });
        test("corrupt JSON cannot become current fallback", () -> blocked("{"));
        test("unknown version cannot become current fallback", () -> blocked(new JSONObject(pool(current(false))).put("v", 2).toString()));
        test("fractional version is not v1", () -> blocked(new JSONObject(pool()).put("v", 1.5).toString()));
        test("legacy string v1 keeps valid-empty fallback", () -> exercise(
            new JSONObject(pool()).put("v", "1").toString(), List.of(LEGACY), List.of(legacyWrite())));
        test("missing version cannot become current fallback", () -> blocked("{\"accounts\":[]}"));
        test("blank stored value is corrupt rather than missing", () -> blocked("   "));
        test("missing accounts is not a valid empty pool", () -> blocked("{\"v\":1}"));
        test("wrong accounts type is not a valid empty pool", () -> blocked("{\"v\":1,\"accounts\":{}}"));
        test("scalar document cannot become current fallback", () -> blocked("7"));
        test("unavailable missing read cannot become current fallback", () -> { PanelStore.available = false; blocked(null); });
        test("unavailable cached value is not trusted", () -> { PanelStore.available = false; blocked(pool(current(false))); });
        test("read exception cannot become current fallback", () -> { PanelStore.throwRead = true; blocked(null); });
        test("noSign beyond participant cap still blocks current completion", () -> {
            List<JSONObject> rows = new ArrayList<>(); List<String> expectedIds = new ArrayList<>(), expectedWrites = new ArrayList<>();
            for (int i = 0; i < 21; i++) { String id = "synthetic_cap_" + i; rows.add(other(id)); if (i < 20) {expectedIds.add(id); expectedWrites.add(poolWrite(id));} }
            rows.add(current(true)); exercise(pool(rows.toArray(new JSONObject[0])), expectedIds, expectedWrites);
        });
        test("one selection snapshot cannot mix noSign and later empty document", () -> {
            PanelStore.raw = pool(current(true)); PanelStore.afterRead = () -> PanelStore.raw = pool();
            List<AutoTaskRunner.Control> selected = selected();
            eq(ids(selected), List.of(), "snapshot exclusion"); eq(PanelStore.reads, 1, "single read");
        });
        test("one selection snapshot keeps participants and exclusion together", () -> {
            PanelStore.raw = pool(current(true), other("synthetic_b")); PanelStore.afterRead = () -> PanelStore.raw = pool(current(false));
            List<AutoTaskRunner.Control> selected = selected();
            eq(ids(selected), List.of("synthetic_b"), "snapshot participant/exclusion"); eq(PanelStore.reads, 1, "single read");
        });
        test("participants adapter retains filtering order first credentials and read failure", () -> {
            PanelStore.raw = pool(current(true), other("synthetic_b"), other("synthetic_b").put("token", "synthetic-duplicate"), other("synthetic_a"));
            List<AccountPool.Entry> entries = AccountPool.participants(C);
            eq(entries.stream().map(entry -> entry.id).toList(), List.of("synthetic_b", "synthetic_a"), "participants order");
            eq(entries.get(0).token, "synthetic-token-synthetic_b", "first credential");
            PanelStore.available = false; eq(AccountPool.participants(C).size(), 0, "unavailable adapter remains empty");
        });
        test("real Job entry refuses blocked pools without creating a worker", () -> {
            for (String raw : List.of(pool(current(true)), "{", "{\"v\":2,\"accounts\":[]}")) {
                PanelStore.raw = raw;
                check(!new AutoTaskJobService().onStartJob(new JobParameters()), "blocked Job must return false");
                check(!AutoTaskJobService.isRunning(), "blocked Job must not own a run");
            }
            PanelStore.available = false; PanelStore.raw = null;
            check(!new AutoTaskJobService().onStartJob(new JobParameters()), "unavailable Job must return false");
            check(!AutoTaskJobService.isRunning(), "unavailable Job must not own a run");
            eq(ApiClient.writes.size(), 0, "blocked Job synthetic writes");
        });
        test("fixed and random schedules use the selected daily window", () -> {
            ZoneId zone = ZoneId.of("Asia/Shanghai");
            LocalDate firstDay = LocalDate.of(2026, 1, 1);
            for (int range : List.of(15, 30)) {
                boolean before = false, after = false;
                for (int index = 0; index < 90; index++) {
                    LocalDate day = firstDay.plusDays(index);
                    long fixed = AutoTaskScheduler.dailyAt("9:5", 0, 42, day, zone);
                    eq(fixed, day.atTime(9, 5).atZone(zone).toInstant().toEpochMilli(), "legacy HH:mm input");
                    long random = AutoTaskScheduler.dailyAt("09:05", range, 42, day, zone);
                    eq(random, AutoTaskScheduler.dailyAt("09:05", range, 42, day, zone), "repeat scheduling retains the draw");
                    check(Math.abs(random - fixed) <= range * 60_000L, "draw outside range " + range);
                    before |= random < fixed;
                    after |= random > fixed;
                    for (String time : List.of("00:00", "00:10", "23:55", "23:59")) {
                        long edge = AutoTaskScheduler.dailyAt(time, range, 42, day, zone);
                        long center = AutoTaskScheduler.dailyAt(time, 0, 42, day, zone);
                        eq(Instant.ofEpochMilli(edge).atZone(zone).toLocalDate(), day, "midnight rollover");
                        check(Math.abs(edge - center) <= range * 60_000L, "midnight draw outside range " + range);
                    }
                }
                check(before && after, "draws occur before and after the configured time");
            }
        });
        test("catch-up starts at the sampled time and respects completed day", () -> {
            NativeStore.scheduleTime = "09:00";
            NativeStore.randomEnabled = true;
            ZoneId zone = ZoneId.systemDefault();
            LocalDate firstDay = LocalDate.of(2026, 1, 1);
            LocalDate day = firstDay.datesUntil(firstDay.plusDays(90))
                .filter(date -> AutoTaskScheduler.dailyAt("09:00", 15, 42, date, zone)
                    > AutoTaskScheduler.dailyAt("09:00", 0, 42, date, zone))
                .findFirst().orElseThrow();
            long selected = AutoTaskScheduler.dailyAt("09:00", 15, 42, day, zone);
            check(!AutoTaskScheduler.missedToday(C, selected - 1), "base time cannot trigger an early catch-up");
            check(AutoTaskScheduler.missedToday(C, selected), "selected minute is due");
            NativeStore.completedDay = day.toString();
            check(!AutoTaskScheduler.missedToday(C, selected), "completed day cannot run again");
        });
        test("alarm and Job share a target and a repeated wake keeps it", () -> {
            NativeStore.scheduleTime = "09:00";
            NativeStore.randomEnabled = true;
            NativeStore.randomRange = 30;
            NativeStore.completedDay = AutoTaskScheduler.localDay(System.currentTimeMillis());
            AutoTaskScheduler.scheduleTomorrow(C);
            long alarmAt = AlarmScheduler.at;
            eq(AutoTaskScheduler.localDay(alarmAt), LocalDate.parse(NativeStore.completedDay).plusDays(1).toString(),
                "completed day schedules the next day");
            JobInfo pending = JOBS.getPendingJob(AUTO_JOB);
            check(pending != null, "waiting Job was scheduled");
            long jobAt = JOBS.enqueuedAt + pending.delay;
            check(Math.abs(jobAt - alarmAt) < 1000L, "alarm and Job share one calculated instant");
            AutoTaskScheduler.ensure(C);
            eq(AlarmScheduler.at, alarmAt, "wake retains the alarm minute");
            eq(JOBS.getPendingJob(AUTO_JOB), pending, "wake retains the pending Job");
            check(!new AutoTaskJobService().onStartJob(new JobParameters()), "completed day skips stale Job");
            check(Handler.pending != null && ApiClient.writes.isEmpty(), "skipped Job rearms without running tasks");
        });
        for (String mutation : List.of("token", "uid", "noSign", "invalidAt", "removed", "corrupt", "unavailable")) {
            test("production pool control stops after " + mutation + " changes", () -> {
                noSession(); PanelStore.raw = pool(other("synthetic_a"));
                List<AutoTaskRunner.Control> selected = selected(); eq(selected.size(), 1, "one initial pool control");
                AutoTaskRunner.Control control = selected.get(0); check(control.active(C), "initially active");
                JSONObject changed = other("synthetic_a");
                switch (mutation) {
                    case "token": changed.put("token", "synthetic-replaced-token"); break;
                    case "uid": changed.put("uid", "synthetic-replaced-uid"); break;
                    case "noSign": changed.put("noSign", true); break;
                    case "invalidAt": changed.put("invalidAt", 1); break;
                    case "unavailable": PanelStore.available = false; break;
                    default: break;
                }
                PanelStore.raw = mutation.equals("removed") ? pool() : mutation.equals("corrupt") ? "{" : pool(changed);
                check(!control.active(C), "stale/excluded/unavailable pool control must stop");
                check(!AutoTaskRunner.run(C, control).ok, "production Runner reports halted control");
                eq(ApiClient.writes.size(), 0, "halt occurs before synthetic write");
            });
        }
        for (String mutation : List.of("noSign", "noSignMissingToken", "noSignBeyondCap", "corrupt", "unknown", "unavailable", "readException")) {
            test("selected legacy stops before run after " + mutation, () -> {
                AutoTaskRunner.Control control = capturedLegacy(); mutateLegacy(mutation);
                boolean active = control.active(C);
                AutoTaskRunner.Result result = AutoTaskRunner.run(C, control);
                System.out.println("OBSERVE legacy mutation=" + mutation + " activeAfter=" + active + " syntheticLikeWrites=" + ApiClient.writes.size() + " taskReads=" + ApiClient.taskReads);
                check(!active, "selected legacy must revalidate captured accountId");
                check(!result.ok, "stopped legacy run must not report success");
                eq(ApiClient.writes.size(), 0, "no synthetic write after exclusion");
                eq(ApiClient.taskReads, 0, "stopped before any API request");
            });
        }
        for (String compatibility : List.of("missing", "validEmpty", "unlisted", "invalidAt")) {
            test("selected legacy preserves " + compatibility + " fallback", () -> {
                AutoTaskRunner.Control control = capturedLegacy();
                PanelStore.raw = compatibility.equals("missing") ? null : compatibility.equals("unlisted") ? pool(other("synthetic_b"))
                    : compatibility.equals("invalidAt") ? pool(current(false).put("invalidAt", 2)) : pool();
                check(control.active(C), "compatible legacy remains active");
                check(AutoTaskRunner.run(C, control).ok, "compatible full Runner completes");
                eq(ApiClient.writes, List.of(legacyWrite()), "captured session owns compatible write");
            });
        }
        test("selected legacy survives vehicle-only identity change", () -> {
            AutoTaskRunner.Control control = capturedLegacy(); NativeStore.Session old = NativeStore.session;
            NativeStore.session = new NativeStore.Session(old.accountId, old.token, old.uid, old.epoch, old.vehicleEpoch + 1, "synthetic-vehicle-b");
            check(control.active(C), "vehicle-only change is not an account change");
            check(AutoTaskRunner.run(C, control).ok, "vehicle-only change keeps task run valid");
            eq(ApiClient.writes, List.of(legacyWrite()), "vehicle-only keeps session credential ownership");
        });
        for (String stage : List.of("taskRead", "squareRead")) for (String mutation : List.of("noSign", "corrupt")) {
            test("legacy stops when " + mutation + " occurs on " + stage + " return", () -> {
                AutoTaskRunner.Control control = capturedLegacy(); Runnable change = () -> mutateLegacy(mutation);
                if (stage.equals("taskRead")) ApiClient.afterTaskRead = change; else ApiClient.afterSquareRead = change;
                AutoTaskRunner.Result result = AutoTaskRunner.run(C, control);
                System.out.println("OBSERVE legacy after=" + stage + " mutation=" + mutation + " syntheticLikeWrites=" + ApiClient.writes.size() + " discardedResults=" + ApiClient.discarded);
                check(!result.ok, "post-read exclusion halts full Runner");
                check(!control.active(C), "legacy remains excluded");
                eq(ApiClient.writes.size(), 0, "no later synthetic write");
                eq(ApiClient.taskReads, 1, "one initial read actually completed");
                eq(ApiClient.squares, stage.equals("squareRead") ? 1 : 0, "read reached selected boundary");
                eq(ApiClient.discarded, 1, "late read result discarded");
            });
        }
        for (String mutation : List.of("noSign", "corrupt")) {
            test("legacy cannot retract like already sent before " + mutation, () -> {
                AutoTaskRunner.Control control = capturedLegacy(); ApiClient.afterLikeWrite = () -> mutateLegacy(mutation);
                AutoTaskRunner.Result result = AutoTaskRunner.run(C, control);
                System.out.println("OBSERVE legacy after=sentLike mutation=" + mutation + " syntheticLikeWrites=" + ApiClient.writes.size() + " discardedResults=" + ApiClient.discarded);
                check(!result.ok, "late exclusion is not success");
                eq(ApiClient.writes, List.of(legacyWrite()), "already sent synthetic write remains recorded");
                eq(ApiClient.taskReads, 1, "no later final task query after exclusion");
                eq(ApiClient.discarded, 1, "sent write response is discarded, not retracted");
            });
        }
        System.out.println("DYNAMIC production AccountPool + Job.controls + full Runner/Control: passed=" + passed + " failed=" + failed);
        if (failed > 0) throw new AssertionError("account-pool selection contract failures=" + failed);
    }
}

// Persistence boundary mirrors PanelStore.get's swallowed errors and readState's explicit availability.
final class PanelStore {
    static String raw; static boolean available, throwRead; static int reads; static Runnable afterRead;
    static final class ReadState {
        final boolean available; final String value; final long revision;
        ReadState(boolean available, String value, long revision) { this.available = available; this.value = value; this.revision = revision; }
    }
    static void reset() { raw = null; available = true; throwRead = false; reads = 0; afterRead = null; }
    static ReadState readState(Context c, String key) {
        if (!AccountPool.KEY.equals(key)) throw new AssertionError("unexpected storage key");
        reads++;
        if (throwRead) throw new IllegalStateException("synthetic storage failure");
        ReadState state = new ReadState(available, raw, reads);
        Runnable change = afterRead; afterRead = null; if (change != null) change.run();
        return state;
    }
    static String get(Context c, String key) { try { ReadState state = readState(c, key); return state.available ? state.value : null; } catch (RuntimeException ignored) { return null; } }
}

final class NativeStore {
    static final Object LOCK = new Object();
    static Session session; static boolean enabled;
    static String scheduleTime, completedDay;
    static boolean randomEnabled;
    static int randomRange;
    static final Map<String, AutoTaskSettings> scopes = new HashMap<>();
    static final class Session {
        final String accountId, token, uid, vin; final long epoch, vehicleEpoch;
        Session(String accountId, String token, String uid) { this(accountId, token, uid, 0, 0, "synthetic-vehicle-a"); }
        Session(String accountId, String token, String uid, long epoch, long vehicleEpoch, String vin) {
            this.accountId = accountId; this.token = token; this.uid = uid; this.epoch = epoch; this.vehicleEpoch = vehicleEpoch; this.vin = vin;
        }
        boolean signinReady() { return !token.isEmpty(); }
    }
    static final class AutoTaskSettings {
        final boolean sign, tasks, delete = false; final int gap = 0; final String content = "synthetic task content";
        AutoTaskSettings(boolean sign, boolean tasks) { this.sign = sign; this.tasks = tasks; }
        boolean active() { return sign || tasks; }
    }
    static Session snapshot(Context c) { return session; }
    static String currentAccountId(Context c) { return session.accountId; }
    static boolean sameAccount(Context c, Session old) { return session.epoch == old.epoch && session.accountId.equals(old.accountId) && session.token.equals(old.token) && session.uid.equals(old.uid); }
    static boolean autoEnabled(Context c) { return enabled; }
    static String autoTime(Context c) { return scheduleTime; }
    static boolean autoRandomEnabled(Context c) { return randomEnabled; }
    static int autoRandomRangeMinutes(Context c) { return randomRange; }
    static long autoRandomSeed(Context c) { return 42L; }
    static boolean autoRanOn(Context c, String day) { return day.equals(completedDay); }
    static List<AccountPool.Entry> autoTaskPool(Context c) { return AccountPool.participants(c); }
    static AccountPool.Entry autoTaskPoolEntry(Context c, String id) { return AccountPool.find(c, id); }
    static AutoTaskSettings autoTaskSettings(Context c, String id) { return scopes.getOrDefault(id, new AutoTaskSettings(false, true)); }
    static AutoTaskSettings autoTaskSettings(Context c, Session captured) { return sameAccount(c, captured) ? autoTaskSettings(c, captured.accountId) : null; }
    static boolean autoTaskRunnable(Context c) { return snapshot(c).signinReady() || !autoTaskPool(c).isEmpty(); }
    static String normalizeAutoContent(String value) { return value == null ? "" : value.trim(); }
    static boolean autoPostedOn(Context c, String day) { return false; }
    static boolean autoPostedOn(Context c, String id, String day) { return false; }
    static boolean prizeOn(Context c, String day) { return true; }
    static boolean prizeOn(Context c, String id, String day) { return true; }
    static void setAuthFailed(Context c, boolean failed) { checkUnexpected(failed, "auth failure"); }
    static void setAutoPostDate(Context c, String day) { throw unexpected("post date"); }
    static void setAutoPostDate(Context c, String id, String day) { throw unexpected("account post date"); }
    static void setPrize(Context c, String name, int integral, String type, String day) { throw unexpected("prize"); }
    static void setPrize(Context c, String id, String name, int integral, String type, String day) { throw unexpected("account prize"); }
    static void setPrizeClaimed(Context c, String id, String day) { throw unexpected("prize claimed"); }
    static void setAutoResult(Context c, long at, String message) { throw unexpected("job finish"); }
    static void setAutoRunDay(Context c, String day) { throw unexpected("job finish"); }
    static int autoTry(Context c) { return 0; }
    static void setAutoTry(Context c, int count) { throw unexpected("job retry"); }
    private static AssertionError unexpected(String operation) { return new AssertionError("Unexpected synthetic boundary: " + operation); }
    private static void checkUnexpected(boolean condition, String operation) { if (condition) throw unexpected(operation); }
}

final class ApiClient {
    static final List<String> writes = new ArrayList<>(); static int taskReads, squares, discarded;
    static Runnable afterTaskRead, afterSquareRead, afterLikeWrite;
    final String token; private String uid; private boolean liked;
    ApiClient(String token, AppLog.Scope scope) { this.token = token; }
    static void reset() { writes.clear(); taskReads = squares = discarded = 0; afterTaskRead = afterSquareRead = afterLikeWrite = null; }
    static final class Result {
        boolean ok, auth, already; String message = "", code = ""; int http; Object data;
        void discard(String why) { ok = false; discarded++; }
    }
    private static Result ok(Object data) { Result r = new Result(); r.ok = true; r.code = "10000"; r.http = 200; r.data = data; return r; }
    Result integralTasks(String uid) {
        checkUnlocked();
        if (uid.isEmpty()) throw new AssertionError("empty synthetic uid reached task API");
        this.uid = uid; taskReads++;
        Result result = ok(new JSONObject().put("ps0003_01_002_VOList", new JSONArray().put(new JSONObject().put("code", "1026").put("completeFlag", liked ? "0" : "1"))));
        Runnable change = afterTaskRead; afterTaskRead = null; if (change != null) change.run();
        return result;
    }
    private static void checkUnlocked() { if (Thread.holdsLock(NativeStore.LOCK)) throw new AssertionError("API invoked under NativeStore.LOCK"); }
    Result postSquare() {
        checkUnlocked(); squares++; Result result = ok(new JSONObject().put("post", "synthetic-post"));
        Runnable change = afterSquareRead; afterSquareRead = null; if (change != null) change.run();
        return result;
    }
    Result like(String id) {
        checkUnlocked(); writes.add(token + "/" + uid + "/" + id); liked = true;
        Runnable change = afterLikeWrite; afterLikeWrite = null; if (change != null) change.run();
        return ok(new JSONObject());
    }
    static String squarePostId(Result r) { return text(obj(r), "post"); }
    static JSONObject obj(Result r) { return r != null && r.data instanceof JSONObject ? (JSONObject) r.data : null; }
    static String text(JSONObject row, String key) { return row == null ? "" : row.optString(key, ""); }
    static String actionFor(String code) { return "1026".equals(code) ? "like" : ""; }
    static String message(Result r) { return r.message; }
    static int nonNegativeInt(JSONObject j, String key) { return j == null ? -1 : j.optInt(key, -1); }
    static boolean isWafReject(Result r) { throw unexpected("waf"); }
    static int prizeIntegral(Result r) { throw unexpected("prize integral"); }
    static String prizeName(Result r) { throw unexpected("prize name"); }
    static String prizeType(Result r) { throw unexpected("prize type"); }
    static List<SocialPosts.Post> socialPosts(Result r) { throw unexpected("social posts"); }
    Result signinCount() { throw unexpected("signinCount"); }
    Result signin() { throw unexpected("signin"); }
    Result signinInfo(String month) { throw unexpected("signinInfo"); }
    Result supplementPrize(String day) { throw unexpected("supplementPrize"); }
    Result share(String id) { throw unexpected("share"); }
    Result adjustShare() { throw unexpected("adjustShare"); }
    Result postMine(String uid) { throw unexpected("postMine"); }
    Result publish(String content) { throw unexpected("publish"); }
    Result deletePost(String id) { throw unexpected("deletePost"); }
    private static AssertionError unexpected(String name) { return new AssertionError("Unexpected synthetic API boundary: " + name); }
}

final class AppLog {
    static final class Scope { Scope withRun(String id) { return this; } }
    static Scope account(Context c, String id, String label, String source) { return new Scope(); }
    static Scope application(Context c, String source) { return new Scope(); }
    static void event(Scope scope, String category, String action, String phase, String level, String detail) { }
}
final class Notify {
    static void cancelTasksExcept(Context c, Set<String> ids) { }
    static void auth(Context c, NativeStore.Session session, boolean manual) { throw new AssertionError("unexpected auth"); }
    static void authRecovered(Context c, NativeStore.Session session, boolean manual) { }
    static void autoTask(Context c, AppLog.Scope scope, boolean ok, String message, String id, String label) { throw new AssertionError("unexpected notification"); }
    static void blindbox(Context c, AutoTaskRunner.Control control, boolean ok, boolean already, String name, int integral) { throw new AssertionError("unexpected blindbox"); }
}
final class AlarmScheduler {
    static long at;
    static String scheduleAuto(Context c, long trigger) { at = trigger; return "synthetic alarm"; }
    static void cancelAuto(Context c) { at = 0L; }
}
