package io.github.lswlc33.zeehowebnext;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Daily task runner，逻辑对齐 public/js/tasks.js 的「一键完成」：
 * 签到（h5）→ 未完成的 1023 发帖（立即按证据清理）/ 1026 点赞 / 1024 分享，各项独立。
 *
 * 只做有真实完成接口的三项；被动任务不假装完成。每一步之间按用户设置的 gap 停一下，避免风控。
 */
final class AutoTaskRunner {

    static final class Result {
        final boolean ok;
        final String message;

        Result(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    static final class Control {
        final NativeStore.Session session;
        /** 非空 = 本次跑的是**账号池里的这个账号**（后台每日任务逐个账号跑）；空 = 老的单账号（当前会话）。 */
        final AccountPool.Entry account;
        final long generation;
        final String runId = java.util.UUID.randomUUID().toString();
        final AppLog.Scope logScope;
        volatile boolean cancelled;
        volatile Thread worker;
        Control(Context c) {
            this(c, null);
        }
        Control(Context c, AccountPool.Entry account) {
            session = NativeStore.snapshot(c);
            this.account = account;
            generation = GENERATION.get();
            AppLog.Scope scope = null;
            try {
                scope = AppLog.account(c, account == null ? session.accountId : account.id,
                    account == null ? "" : account.label, "auto-task").withRun(runId);
            } catch (RuntimeException ignored) { }
            logScope = scope;
        }
        boolean active(Context c) {
            if (cancelled || Thread.currentThread().isInterrupted()
                || generation != GENERATION.get() || !NativeStore.autoEnabled(c)) return false;
            if (account == null) return session.signinReady() && NativeStore.sameAccount(c, session)
                && AccountPool.selection(c).allowsCurrent(session.accountId);
            // 账号池跑批：账号必须还在池里、还参与、凭据没被换掉（换 token = 换了身份）。
            AccountPool.Entry now = NativeStore.autoTaskPoolEntry(c, account.id);
            return now != null && now.participating && account.sameCredential(now);
        }
        /** 用哪个 token 发请求：账号池跑批用**那个账号**的，不是当前会话的。 */
        String token() {
            return account == null ? session.token : account.token;
        }
        String uid() {
            return account == null ? session.uid : account.uid;
        }
        /** 记账槽归属的账号 id；老路径返回空串（表示"当前账号"，与原先的存法完全一致）。 */
        String accountId() {
            return account == null ? "" : account.id;
        }
        /** 是不是当前登录的账号：只有它会动全局登录失效标记与那条「登录失效」通知。 */
        boolean isCurrent(Context c) {
            return account == null || account.id.equals(NativeStore.currentAccountId(c));
        }
        void cancel() {
            cancelled = true;
            Thread t = worker;
            if (t != null) t.interrupt();
        }
    }

    private static final java.util.concurrent.atomic.AtomicLong GENERATION = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.Set<Control> ACTIVE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static void cancelAll() {
        GENERATION.incrementAndGet();
        for (Control control : ACTIVE) control.cancel();
    }

    private static final class Halt extends RuntimeException {
        Halt(String message) { super(message); }
    }

    private static void check(Context c, Control control) {
        if (!control.active(c)) throw new Halt(c.getString(R.string.native_task_cancelled));
    }

    private static ApiClient.Result request(Context c, Control control, String step,
                                           java.util.function.Supplier<ApiClient.Result> call) {
        check(c, control);
        stepEvent(control, step, "start", "info", "request");
        String phase = "interrupted";
        ApiClient.Result r;
        try {
            try { r = call.get(); }
            catch (Halt stopped) { throw stopped; }
            catch (RuntimeException failure) {
                // 单项普通异常降成失败结果；发帖异常仍可能已创建，后续只读证据清理，不能重发。
                r = new ApiClient.Result();
                r.message = c.getString(R.string.native_task_exception, failure.getClass().getSimpleName());
            }
            if (!control.active(c)) r.discard("cancelled_or_stale_account");
            check(c, control);
            if (r.auth) {
                phase = "failed";
                // 只有当前登录账号的 401 才能算当前会话失效，其他账号仅记自己的结果。
                if (control.isCurrent(c)) {
                    synchronized (NativeStore.LOCK) {
                        if (control.active(c)) {
                            NativeStore.setAuthFailed(c, true);
                            Notify.auth(c, control.session, false);
                        }
                    }
                }
                throw new Halt(c.getString(R.string.native_task_auth));
            }
            if (r.ok && control.isCurrent(c)) {
                synchronized (NativeStore.LOCK) {
                    if (control.active(c)) {
                        NativeStore.setAuthFailed(c, false);
                        Notify.authRecovered(c, control.session, false);
                    }
                }
            }
            phase = r.ok || r.already ? "end" : "failed";
            return r;
        } finally {
            stepEvent(control, step, "end", "failed".equals(phase) ? "err" : "info", "outcome=" + phase);
        }
    }

    private static void stepEvent(Control control, String step, String phase, String level, String detail) {
        try { AppLog.event(control.logScope, "task", step, phase, level, detail); }
        catch (RuntimeException ignored) { }
    }

    private AutoTaskRunner() {
    }

    // ---- 每日记账的槽位：老单账号沿用活动键（存法一字未改），账号池按稳定 id 分开 ----

    private static boolean posted(Context c, Control control, String day) {
        return control.account == null
            ? NativeStore.autoPostedOn(c, day) : NativeStore.autoPostedOn(c, control.account.id, day);
    }

    private static void setAutoPostDate(Context c, Control control, String day) {
        if (control.account == null) NativeStore.setAutoPostDate(c, day);
        else NativeStore.setAutoPostDate(c, control.account.id, day);
    }

    private static boolean prizeOn(Context c, Control control, String day) {
        return control.account == null
            ? NativeStore.prizeOn(c, day) : NativeStore.prizeOn(c, control.account.id, day);
    }

    private static void setPrize(Context c, Control control, String name, int integral, String type, String day) {
        if (control.account == null) NativeStore.setPrize(c, name, integral, type, day);
        else NativeStore.setPrize(c, control.account.id, name, integral, type, day);
    }

    static Result run(Context context) {
        return run(context, new Control(context));
    }

    static Result run(Context context, Control control) {
        String phase = "interrupted";
        stepEvent(control, "account tasks", "start", "info", "runner");
        try {
            Result result = runAccount(context, control);
            phase = result.ok ? "end" : "failed";
            try { if (!control.active(context)) phase = "interrupted"; }
            catch (RuntimeException ignored) { phase = "interrupted"; }
            return result;
        } finally {
            stepEvent(control, "account tasks", "end", "failed".equals(phase) ? "err" : "info", "outcome=" + phase);
        }
    }

    private static Result runAccount(Context context, Control control) {
        final long runAt = System.currentTimeMillis();
        Context c = context.getApplicationContext();
        control.worker = Thread.currentThread();
        ACTIVE.add(control);
        ApiClient api = new ApiClient(control.token(), control.logScope);
        String uid = control.uid();
        StringBuilder notes = new StringBuilder();
        PublishEvidence evidence = new PublishEvidence();
        int failed = 0;
        // 完成数不在这里单调累加：签到也算一项，服务端已完成的任务在重跑时必须仍然算数。
        // 只累加「本轮新做的」，同一天被系统掐断后重试就会越跑越少（2026-11-09 用户实证：
        // 两个账号分别显示 2/3 项，实际 4 项全完成）。收尾时按确认完成的项统一结算。
        final java.util.Set<String> doneActions = new java.util.LinkedHashSet<>();
        boolean fatal = false;
        // 捕获会话后一次读三键；分别调用 getter 会在并发 patch/切号时拼出从未存在的配置。
        // 账号池跑批读的是**那个账号**的参数与每日记账（槽位按稳定 id 分开）。
        NativeStore.AutoTaskSettings settings = control.account == null
            ? NativeStore.autoTaskSettings(c, control.session)
            : NativeStore.autoTaskSettings(c, control.account.id);
        boolean delete = settings != null && settings.delete;
        int gap = settings == null ? 0 : settings.gap;
        // 一轮只展开一次默认；发布与后续删除证据共用正文快照，跨北京午夜也不换内容。
        final String content = postContentForRun(settings == null ? "" : settings.content, runAt);
        // 发帖保留既有本地日闸门；盲盒在结尾另外捕获当前北京时间，避免跨日扫历史日期。
        final String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(new java.util.Date(runAt));
        boolean signedNow = false;
        String signedDay = "";
        int signedDays = -1;
        // 今天签到这件事本身也占一项任务；重跑时「已签」同样算完成，不是没做。
        boolean signinDone = false;
        try {
            check(c, control);
            if (settings == null) throw new Halt(c.getString(R.string.native_task_cancelled));
            // 账号级范围：关掉签到就整段跳过，关掉积分任务就不碰发帖/点赞/分享；
            // 两个都关的账号在 JobService 侧已被过滤，这里只兜底不让它空跑。
            if (settings.sign) {
                final String countDay = beijingDay(System.currentTimeMillis());
                ApiClient.Result count = request(c, control, "signin count", api::signinCount);
                boolean already = count.ok && countDay.equals(beijingDay(System.currentTimeMillis()))
                    && SignStatus.isSigned(ApiClient.obj(count));
                if (already) {
                    stepEvent(control, "signin", "skipped", "info", "already_signed");
                    notes.append(c.getString(R.string.native_task_signed));
                    signinDone = true;
                }
                else {
                    signedDay = beijingDay(System.currentTimeMillis());
                    ApiClient.Result sign = request(c, control, "signin", api::signin);
                    if (sign.ok && "10000".equals(sign.code)) {
                        // POST 跨北京零点的成功没有确切日期；不可再用旧日 continueDays 兜底领奖。
                        signedNow = signedDay.equals(beijingDay(System.currentTimeMillis()));
                        notes.append(c.getString(R.string.native_task_sign_ok));
                        // 只有服务端回的连签天数能作失败读取时的证据；不把旧 count +1 当事实。
                        signedDays = ApiClient.nonNegativeInt(ApiClient.obj(sign), "continueDays");
                        if (signedDays < 0) signedDays = ApiClient.nonNegativeInt(ApiClient.obj(sign), "signCount");
                        // 跨了北京零点才算到「昨天」签上，不能算今天的任务完成。
                        signinDone = signedNow;
                    } else if (sign.already) {
                        // 「已签」说明服务端认为今天签过了（count 却读到未签），按已完成结算：
                        // 备注已经写「签到已签」，数字却不算它，就是用户看到的那个自相矛盾。
                        notes.append(c.getString(R.string.native_task_signed));
                        signinDone = true;
                    }
                    else { failed++; notes.append(c.getString(R.string.native_task_sign_failed, ApiClient.message(sign))); }
                }
            } else stepEvent(control, "signin", "skipped", "info", "scope_disabled");
            // token-only 能走 h5 签到/盲盒，UID 缺失不能把空身份喂给积分/发帖接口。
            if (!uid.isEmpty() && settings.tasks) {
            ApiClient.Result tasks = request(c, control, "task list", () -> api.integralTasks(uid));
            if (!tasks.ok) {
                failed++;
                notes.append("; ").append(c.getString(R.string.native_task_list_failed, ApiClient.message(tasks)));
            }
            JSONObject td = ApiClient.obj(tasks);
            JSONArray list = td == null ? null : td.optJSONArray("ps0003_01_002_VOList");
            if (list == null) {
                list = new JSONArray();
                if (tasks.ok) {
                    failed++;
                    notes.append("; ").append(c.getString(R.string.native_task_verify_failed));
                }
            }
            java.util.Set<String> attemptedActions = new java.util.LinkedHashSet<>();
            // 任务列表里出现过的社交项：无论本轮做没做，收尾按服务端 completeFlag 结算，
            // 已做过的项在重跑时必须还算「今天的完成」，否则同一天越重跑数字越小。
            java.util.Set<String> listedActions = new java.util.LinkedHashSet<>();
            // 本轮接口调用真的成功的项：收尾复核读不到列表时的兜底，不能因为一次读失败
            // 就把已经做成的任务从完成数里抹掉。
            java.util.Set<String> stepDone = new java.util.LinkedHashSet<>();
            for (int i = 0; i < list.length(); i++) {
                check(c, control);
                JSONObject task = list.optJSONObject(i);
                if (task == null) continue;
                // 先把「服务端列出的社交项」记下来，再判断是否已完成。
                String listed = ApiClient.actionFor(ApiClient.text(task, "code"));
                if (!listed.isEmpty()) listedActions.add(listed);
                if ("0".equals(ApiClient.text(task, "completeFlag"))) continue;
                String action = listed;
                if (action.isEmpty() || !attemptedActions.add(action)) continue;
                // 闸门只约束发帖，点赞和分享每次各自读取广场；不共用本轮发布 ID。
                try {
                    if ("post".equals(action)) {
                        if (posted(c, control, today)) {
                            stepEvent(control, "post", "skipped", "info", "daily_gate");
                            notes.append("; ").append(c.getString(R.string.native_task_post_only_skipped));
                            continue;
                        }
                        // 发帖成败由收尾的 completeFlag 复核统一结算，这里只记本轮做过。
                        int errors = publish(c, control, api, uid, content, today, delete, notes, evidence);
                        if (errors > 0) failed += errors;
                    } else {
                        ApiClient.Result square = request(c, control, action + " square", api::postSquare);
                        String id = ApiClient.squarePostId(square);
                        if (id.isEmpty()) {
                            failed++;
                            notes.append("; ").append(c.getString(R.string.native_task_square_failed));
                        } else {
                            ApiClient.Result r = "like".equals(action)
                                ? request(c, control, "like", () -> api.like(id))
                                : request(c, control, "share", () -> api.share(id));
                            if (!r.ok) {
                                failed++;
                                notes.append("; ").append(c.getString(R.string.native_task_step_failed, ApiClient.message(r)));
                            } else {
                                stepDone.add(action);
                                if ("share".equals(action)) {
                                    ApiClient.Result adjust = request(c, control, "share adjustment", api::adjustShare);
                                    if (!adjust.ok) {
                                        failed++;
                                        notes.append("; ").append(c.getString(R.string.native_task_adjust_failed));
                                    }
                                }
                            }
                        }
                    }
                } catch (Halt stopped) { throw stopped; }
                catch (Exception stepFailure) {
                    failed++;
                    notes.append("; ").append(c.getString(R.string.native_task_exception, stepFailure.getClass().getSimpleName()));
                }
                sleep(gap);
            }
            // 写接口成功不等于积分任务已完成；再次读真实 completeFlag，缺字段也不能报全成功。
            // 完成数在这里结算：列表里出现过的每个社交项，只要最终 completeFlag 为完成就算一项，
            // 与「本轮是否新做的」无关——这才是用户理解的「今天完成了几个任务」。
            if (tasks.ok) {
                ApiClient.Result latest = request(c, control, "task list", () -> api.integralTasks(uid));
                JSONObject finalData = ApiClient.obj(latest);
                JSONArray finalList = finalData == null ? null : finalData.optJSONArray("ps0003_01_002_VOList");
                if (!latest.ok || finalList == null) {
                    failed++;
                    notes.append("; ").append(c.getString(R.string.native_task_verify_failed));
                    // 复核读不到列表：退回本轮确认成功的项，不让一次只读失败抹掉已做成的任务。
                    doneActions.addAll(stepDone);
                } else {
                    java.util.Set<String> finalDone = new java.util.LinkedHashSet<>();
                    for (int i = 0; i < finalList.length(); i++) {
                        JSONObject row = finalList.optJSONObject(i);
                        if (row != null && "0".equals(ApiClient.text(row, "completeFlag"))) {
                            String done = ApiClient.actionFor(ApiClient.text(row, "code"));
                            if (!done.isEmpty()) finalDone.add(done);
                        }
                    }
                    java.util.Set<String> allActions = new java.util.LinkedHashSet<>(listedActions);
                    allActions.addAll(attemptedActions);
                    for (String action : allActions) {
                        boolean complete = finalDone.contains(action);
                        if (complete) doneActions.add(action);
                        // 只有本轮真去做的项才谈「失败」；已完成的旧项和日闸门跳过的项不算失败。
                        if (!complete && attemptedActions.contains(action)) {
                            stepEvent(control, action, "verified", "err", "task_incomplete");
                            failed++;
                            notes.append("; ").append(c.getString(R.string.native_task_incomplete, action));
                        } else if (complete) stepEvent(control, action, "verified", "ok", "task_complete");
                    }
                }
            }
            } else stepEvent(control, "task list", "skipped", "info", uid.isEmpty() ? "missing_uid" : "scope_disabled");
            // 社交流水线（包括清理及 completeFlag 最终核验）结束后再查盲盒，普通单项失败不跳过。
            failed += blindbox(c, control, api,
                signedNow && signedDay.equals(beijingDay(System.currentTimeMillis())), signedDays, notes);
        } catch (Halt stopped) {
            fatal = true;
            notes.append("；").append(stopped.getMessage());
        } catch (Exception e) {
            fatal = true;
            notes.append("; ").append(c.getString(R.string.native_task_exception, e.getClass().getSimpleName()));
        } finally {
            ACTIVE.remove(control);
            control.worker = null;
        }
        // 完成数 = 今天确认完成的签到 + 服务端复核完成的社交项，是「今天完成了几项」，
        // 不是「本轮新做了几项」。这样同一天重跑、被系统掐断后重试都不会让数字变小。
        int done = doneActions.size() + (signinDone ? 1 : 0);
        String msg = c.getString(R.string.native_task_summary, notes.toString(), done);
        if (failed > 0) msg += c.getString(R.string.native_task_failed_count, failed);
        return new Result(!fatal && failed == 0, msg);
    }

    /** 动态默认与前端 todayKey 同用北京时间；仅返回本轮正文，不写回配置。 */
    static String postContentForRun(String configured, long at) {
        String raw = NativeStore.normalizeAutoContent(configured);
        if (!raw.isEmpty()) return raw;
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
            "M'\u6708'd'\u53f7\u6253\u5361\uff01'", java.util.Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        return f.format(new java.util.Date(at));
    }

    /** 盲盒按北京时间记账，与设备时区及日历 signPrizeDate 无关。 */
    static String beijingDay(long at) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        return f.format(new java.util.Date(at));
    }

    private static int blindbox(Context c, Control control, ApiClient api,
                               boolean signedNow, int signedDays, StringBuilder notes) {
        String day = beijingDay(System.currentTimeMillis());
        synchronized (NativeStore.LOCK) {
            check(c, control);
            if (prizeOn(c, control, day)) {
                stepEvent(control, "prize", "skipped", "info", "daily_gate"); return 0;
            }
        }
        ApiClient.Result fresh = request(c, control, "signin count", api::signinCount);
        if (!day.equals(beijingDay(System.currentTimeMillis()))) return blindboxFailure(c, control, notes);
        int count = fresh.ok ? ApiClient.nonNegativeInt(ApiClient.obj(fresh), "count") : -1;
        boolean signed = fresh.ok && SignStatus.isSigned(ApiClient.obj(fresh));
        boolean statusKnown = fresh.ok && SignStatus.isKnown(ApiClient.obj(fresh));
        boolean eligible = fresh.ok
            ? statusKnown && signed && count > 0 && count % 30 == 0
            : signedNow && signedDays > 0 && signedDays % 30 == 0;
        if (!eligible) {
            if (!fresh.ok || !statusKnown || count < 0) return blindboxFailure(c, control, notes);
            stepEvent(control, "prize", "skipped", "info", "not_eligible");
            return 0;
        }
        synchronized (NativeStore.LOCK) {
            check(c, control);
            if (prizeOn(c, control, day)) {
                stepEvent(control, "prize", "skipped", "info", "daily_gate"); return 0;
            }
        }
        // 到了 30 天节点 + 今天已签，再确认「服务端到底有没有今天的待领盲盒」。
        // 判据是 signin/info 的 signPrizeDate **等于今天**（2026-11-01 真机抓包）：
        // 没有证据表明有盲盒可领时它一定有值，它可能停在上一次（30 天前）的日期没被清掉，
        // 所以不能只看"非空"，必须核对是不是今天。
        // 跨过北京午夜就留到新一轮重新读取，不把旧月份/日期的证据用作领取依据。
        if (!day.equals(beijingDay(System.currentTimeMillis()))) return blindboxFailure(c, control, notes);
        ApiClient.Result info = request(c, control, "signin info",
            () -> api.signinInfo(day.substring(0, 7)));
        if (!day.equals(beijingDay(System.currentTimeMillis()))) return blindboxFailure(c, control, notes);
        if (!info.ok) {
            stepEvent(control, "prize", "skipped", "info", "info_unavailable");
            return blindboxFailure(c, control, notes);
        }
        String prizeDate = ApiClient.text(ApiClient.obj(info), "signPrizeDate").trim();
        if (!prizeDate.equals(day)) {
            stepEvent(control, "prize", "skipped", "info", "no_prize_today");
            return 0;
        }
        synchronized (NativeStore.LOCK) {
            check(c, control);
            if (prizeOn(c, control, day)) {
                stepEvent(control, "prize", "skipped", "info", "daily_gate"); return 0;
            }
        }
        // 领取走 supplementPrize?supplementDate=<今天>：抓包里当天领到奖品的那次就是这个形状，
        // 同期没有发出过 lottery。别再盲发 lottery —— 没资格的日子那就是白打一次写请求。
        if (!day.equals(beijingDay(System.currentTimeMillis()))) return blindboxFailure(c, control, notes);
        ApiClient.Result lot = request(c, control, "prize supplement", () -> api.supplementPrize(day));
        synchronized (NativeStore.LOCK) {
            check(c, control);
            // 抽奖/补领回包跨零点也缺日期证据，不能把旧资格记成新日已领或制造庆祝。
            if (!day.equals(beijingDay(System.currentTimeMillis()))) return blindboxFailure(c, control, notes);
            if (prizeSuccess(lot)) {
                int integral = ApiClient.prizeIntegral(lot);
                String name = ApiClient.prizeName(lot);
                if (name.isEmpty()) name = c.getString(integral >= 0
                    ? R.string.native_blindbox_points_name : R.string.native_blindbox_prize_name);
                setPrize(c, control, name, integral, ApiClient.prizeType(lot), day);
                notes.append("; ").append(c.getString(R.string.native_task_prize, name));
                Notify.blindbox(c, control, true, false, name, integral);
                return 0;
            }
            if (lot.already && !lot.auth && !ApiClient.isWafReject(lot)) {
                // 已领取只记去重，不制造奖品/积分庆祝，也不宣称本次获得积分。
                NativeStore.setPrizeClaimed(c, control.accountId(), day);
                notes.append("; ").append(c.getString(R.string.native_blindbox_already));
                Notify.blindbox(c, control, false, true, "", -1);
                return 0;
            }
        }
        return blindboxFailure(c, control, notes);
    }

    private static boolean prizeSuccess(ApiClient.Result r) {
        return r.ok && !r.auth && !ApiClient.isWafReject(r) && "10000".equals(r.code);
    }

    private static int blindboxFailure(Context c, Control control, StringBuilder notes) {
        synchronized (NativeStore.LOCK) {
            check(c, control);
            notes.append("; ").append(c.getString(R.string.native_blindbox_failed));
            Notify.blindbox(c, control, false, false, "", -1);
        }
        return 1;
    }

    private static final class PublishEvidence {
        boolean attempted;
    }

    private static int publish(Context c, Control control, ApiClient api, String uid, String content,
                               String today, boolean delete, StringBuilder notes, PublishEvidence evidence) {
        if (evidence.attempted) return 1;
        ApiClient.Result before = request(c, control, "post evidence", () -> api.postMine(uid));
        java.util.Set<String> baseline = before.ok ? SocialPosts.baseline(ApiClient.socialPosts(before)) : null;
        if (baseline == null) {
            notes.append("; ").append(c.getString(R.string.native_task_baseline_failed));
            return 1;
        }
        synchronized (NativeStore.LOCK) {
            check(c, control);
            if (posted(c, control, today)) {
                notes.append("; ").append(c.getString(R.string.native_task_post_only_skipped));
                return 1;
            }
            // 先按捕获账号记 attempt，再发 POST；超时/进程退出不能让重试再创建一次。
            evidence.attempted = true;
            setAutoPostDate(c, control, today);
        }
        long startedAt = System.currentTimeMillis();
        ApiClient.Result result = request(c, control, "post", () -> api.publish(content));
        long endedAt = System.currentTimeMillis();
        int errors = result.ok ? 0 : 1;
        if (!result.ok) notes.append("; ").append(c.getString(R.string.native_task_post_failed, ApiClient.message(result)));
        if (!delete || (!result.ok && result.http >= 200 && result.http < 300
            && !result.code.isEmpty())) return errors;
        // 发布响应可能是 {} 或根本没有 ID；即使请求失败，也仅通过前后 mine 证据确认清理。
        for (int attempt = 0; attempt < SocialPosts.LOOKUP_ATTEMPTS; attempt++) {
            if (attempt > 0) sleep(SocialPosts.LOOKUP_GAP_MS);
            ApiClient.Result after = request(c, control, "post evidence", () -> api.postMine(uid));
            if (!after.ok) continue;
            SocialPosts.Match match = SocialPosts.match(baseline, ApiClient.socialPosts(after), uid,
                content, startedAt, endedAt);
            if (match.unsafe) {
                stepEvent(control, "post cleanup", "skipped", "warn", "unsafe_evidence");
                notes.append("; ").append(c.getString(R.string.native_task_evidence_unsafe));
                return errors + 1;
            }
            if (match.id.isEmpty()) continue;
            ApiClient.Result removed = request(c, control, "post cleanup", () -> api.deletePost(match.id));
            if (!removed.ok) {
                notes.append("; ").append(c.getString(R.string.native_task_delete_failed));
                errors++;
            }
            // 删除只发一次；失败也立即结束清理，后面的点赞/分享照常独立执行。
            return errors;
        }
        stepEvent(control, "post cleanup", "failed", "warn", "lookup_exhausted");
        notes.append("; ").append(c.getString(R.string.native_task_lookup_exhausted));
        return errors + 1;
    }

    /** 只接受成功响应的明确对象字段；标量/数组/布尔/说明文案都不是本次动态身份证明。 */
    static String publishedId(ApiClient.Result result) {
        if (result == null || !result.ok || !(result.data instanceof JSONObject)) return "";
        JSONObject object = (JSONObject) result.data;
        for (String field : new String[] { "tuuid", "id", "articleId" }) {
            Object value = object.opt(field);
            if (!(value instanceof String) && !(value instanceof Number)) continue;
            String id = String.valueOf(value).trim();
            if (id.length() <= 128 && id.matches("[A-Za-z0-9_-]+")
                && !"true".equalsIgnoreCase(id) && !"false".equalsIgnoreCase(id)
                && !"null".equalsIgnoreCase(id)) return id;
        }
        return "";
    }

    private static void sleep(int ms) {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class SignStatus {
        /**
         * 与 MODEL.signStatus 同口径：`signin/count` 的 `signStatus` **1 = 今日已签**。
         *
         * <p>它和逐日明细的 `signStatue` **不是同一套枚举**：2026-10-31 真机同一天对照，
         * count 回 1、明细回 3，两者都是「已签」。那天凌晨曾把两者混成一套（只认 0/3），
         * 结果后台每日任务把已签当未签、每天多发一次签到 POST，盲盒资格也拿不到。
         *
         * <p>必须在原始 JSON 类型上校验：布尔 true、对象、浮点都不是已签。
         */
        static int value(JSONObject data) {
            Object raw = data == null ? null : data.opt("signStatus");
            if (raw instanceof Number) {
                double value = ((Number) raw).doubleValue();
                return Double.isFinite(value) && value >= 0 && value <= 9 && value == Math.rint(value)
                    ? (int) value : -1;
            }
            if (!(raw instanceof String)) return -1;
            String text = ((String) raw).trim();
            if (!text.matches("[0-9]+")) return -1;
            // 不把超长数字串交给 parseInt；允许 00/01 这类十进制整数，但不认浮点/指数/十六进制。
            String significant = text.replaceFirst("^0+", "");
            if (significant.isEmpty()) return 0;
            return significant.length() == 1 && significant.charAt(0) <= '9'
                ? significant.charAt(0) - '0' : -1;
        }

        /** 只有 1 是已签证据；其余值（含未观测到的）一律不当事实。 */
        static boolean isSigned(JSONObject data) {
            return value(data) == 1;
        }

        /** 「读到了合法的状态值」≠「已签」：用于区分「接口/格式坏了」与「今天确实没签」。 */
        static boolean isKnown(JSONObject data) {
            return value(data) >= 0;
        }
    }
}
