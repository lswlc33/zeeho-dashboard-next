package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.DateTimeException;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 后台轮询：车况 + 电池 + 消息未读。前台页面每 30 秒自己会推一份，这里在前台且刚推过时跳过，
 * 避免同一份数据打两遍接口；退出后台后由服务/定时任务接手。
 */
final class Poller {

    private static final String TAG = "ZeehoWebNext";
    /** 只记业务线程运行时刻，网络失败也刷新；不能拿成功车况时钟冒充保活心跳。 */
    static final String NO_SECRET_HEARTBEAT = "no_secret_heartbeat_at";
    private static final long PAGE_FRESH_MS = 90_000L;
    /** 同一时刻只允许一轮在跑：前台服务和 15 分钟 Job 可能同时触发，重复打接口只会浪费。 */
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    /** 两轮之间的最小间隔：服务 tick 是 60 秒，Job 兜底是 15 分钟，30 秒足够挡住并发重复。 */
    private static final long MIN_INTERVAL_MS = 30_000L;
    /** 鉴权失败后的冷却：到点仍会重试一次，成功就自动恢复（以前一旦置位就永久停摆）。 */
    private static final long AUTH_RETRY_MS = 30 * 60_000L;
    /** 4x4 微件扩展数据的拉取间隔：最近骑行/积分 10 分钟、胎压 20 分钟（都是慢变量）。 */
    static final long RIDE_INTERVAL_MS = 10 * 60_000L;
    static final long TIRE_INTERVAL_MS = 20 * 60_000L;
    private static volatile long lastAttemptAt;

    private Poller() {
    }

    static boolean active(Context c, NativeStore.Session session, java.util.function.BooleanSupplier guard) {
        return !Thread.currentThread().isInterrupted() && guard.getAsBoolean()
            && NativeStore.sameVehicle(c, session) && session.vehicleReady();
    }

    private static boolean accountActive(Context c, NativeStore.Session session,
                                         java.util.function.BooleanSupplier guard) {
        return !Thread.currentThread().isInterrupted() && guard.getAsBoolean()
            && NativeStore.sameAccount(c, session)
            && session.vehicleEpoch == NativeStore.snapshot(c).vehicleEpoch;
    }

    private static final class Cancelled extends RuntimeException { }

    /** 响应时钟在每次请求边界捕获；不能等慢变量都拉完再给旧响应一个新的 now。 */
    static final class TimedResult {
        final ApiClient.Result result;
        final long requestAt, receivedAt;
        TimedResult(ApiClient.Result result, long requestAt, long receivedAt) {
            this.result = result; this.requestAt = requestAt; this.receivedAt = receivedAt;
        }
        boolean auth() { return result != null && result.auth; }
        boolean ok() { return result != null && result.ok; }
        JSONObject object(long oldAt) {
            if (!ok()) return null;
            if (requestAt < oldAt || receivedAt <= oldAt) {
                result.discard("stale_sample_clock");
                return null;
            }
            JSONObject data = ApiClient.obj(result);
            return data != null && data.length() > 0 ? data : null;
        }
    }

    private static final TimedResult NONE = new TimedResult(null, 0, 0);

    private static TimedResult request(Context c, NativeStore.Session session,
                                       java.util.function.BooleanSupplier guard, boolean vehicle,
                                       java.util.function.Supplier<ApiClient.Result> call) {
        if (!(vehicle ? active(c, session, guard) : accountActive(c, session, guard))) throw new Cancelled();
        long requestAt = System.currentTimeMillis();
        ApiClient.Result result = call.get();
        long receivedAt = System.currentTimeMillis();
        if (!(vehicle ? active(c, session, guard) : accountActive(c, session, guard))) {
            if (result != null) result.discard("cancelled_or_stale_session");
            throw new Cancelled();
        }
        return new TimedResult(result, requestAt, receivedAt);
    }

    private static void write(Context c, NativeStore.Session session,
                              java.util.function.BooleanSupplier guard, Runnable action) {
        synchronized (NativeStore.LOCK) {
            if (accountActive(c, session, guard)) action.run();
        }
    }

    static void poll(Context context) {
        poll(context, () -> true);
    }

    static void poll(Context context, java.util.function.BooleanSupplier callerGuard) {
        poll(context, callerGuard, "poller");
    }

    static void poll(Context context, java.util.function.BooleanSupplier callerGuard, String source) {
        heartbeat(context);
        try { MonitorPolling.run(context, false, callerGuard, source); }
        finally { heartbeat(context); }
    }

    static void unsubscribe(java.util.function.BooleanSupplier consumer) {
        MonitorPolling.unsubscribe(consumer);
    }

    /** User refresh joins the same per-object in-flight work and concurrency budget. */
    static void pollNow(Context context) {
        MonitorPolling.run(context, true, () -> true, "widget-refresh");
    }


    /** 每轮额外轮询的「非当前车」预算；超过预算的车辆留给下一轮，不是永久上限。 */
    static final int MAX_EXTRA_VINS = 5;
    /** 只在 RUNNING 保护的一轮内推进；取消或换页后也不总从第一辆车重新开始。 */
    private static volatile int nextExtraVin;

    private static void log(AppLog.Scope scope, String phase, String level, String detail) {
        try { AppLog.event(scope, "background", "poll", phase, level, detail); }
        catch (RuntimeException ignored) { }
    }

    private static void heartbeat(Context context) {
        try {
            // 独立无凭据文件，不读身份、不占 NativeStore.LOCK；落盘失败不改变业务结果。
            context.getApplicationContext().getSharedPreferences("webnext_keepalive", Context.MODE_PRIVATE)
                .edit().putLong(NO_SECRET_HEARTBEAT, System.currentTimeMillis()).apply();
        } catch (RuntimeException ignored) { }
    }

    private static void pollOnce(Context context, boolean force, java.util.function.BooleanSupplier guard, String source) {
        heartbeat(context);
        try {
            final String runId = java.util.UUID.randomUUID().toString();
            final NativeStore.Session session = NativeStore.snapshot(context);
            final AppLog.Scope scope = ApiClient.accountScope(context, session, source, runId, false);
            String outcome = "end";
            log(scope, "start", "info", force ? "manual" : "scheduled");
            try {
                pollGuarded(context, force, guard, session, source, runId);
            } catch (Cancelled ignored) {
                outcome = "interrupted";
                // 取消不是接口故障，不写鉴权/时间/通知，也不再执行剩余请求。
            } catch (RuntimeException failure) {
                outcome = "failed";
                throw failure;
            } finally {
                log(scope, "end", "failed".equals(outcome) ? "err" : "info", "outcome=" + outcome);
            }
        } finally {
            heartbeat(context);
        }
    }

    private static void pollGuarded(Context context, boolean force, java.util.function.BooleanSupplier guard,
                                    NativeStore.Session session, String source, String runId) {
        Context c = context.getApplicationContext();
        if (!accountActive(c, session, guard) || (!session.vehicleReady() && !session.accountReady()
            && !NativeStore.monitorConfigured(c))) {
            log(ApiClient.accountScope(c, session, source, runId, false), "skipped", "info", "no_active_session");
            return;
        }
        long pageNow = System.currentTimeMillis();
        NativeStore.Status pageStatus = NativeStore.status(c);
        boolean pageVehicleFresh = !session.vehicleReady() || (pageStatus.updatedAt > 0 && pageStatus.batteryAt > 0
            && pageNow - pageStatus.updatedAt < PAGE_FRESH_MS && pageNow - pageStatus.batteryAt < PAGE_FRESH_MS);
        boolean pageAccountFresh = !session.accountReady() || (pageStatus.msgAt > 0 && pageNow - pageStatus.msgAt < PAGE_FRESH_MS);
        if (!force && AppState.foreground && pageVehicleFresh && pageAccountFresh
            && pageNow - NativeStore.lastPageSync(c) < PAGE_FRESH_MS) {
            log(ApiClient.accountScope(c, session, source, runId, false), "skipped", "info", "page_fresh");
            // 页面只保活当前车；其它实例绑定的车辆仍须按各自快照决定是否刷新。
            pollExtraWidgetVins(c, session, guard, false, session.vin, source, runId);
            return;
        }

        long now = System.currentTimeMillis();
        boolean vehicleCooling = !force && NativeStore.vehicleAuthFailed(c, session)
            && now - NativeStore.vehicleAuthFailedAt(c, session) < AUTH_RETRY_MS;
        boolean accountCooling = !force && NativeStore.authFailed(c)
            && now - NativeStore.authFailedAt(c) < AUTH_RETRY_MS;
        if (vehicleCooling) write(c, session, guard, () -> Notify.auth(c, session, true));
        if (accountCooling) write(c, session, guard, () -> Notify.auth(c, session, false));
        final AppLog.Scope vehicleScope = ApiClient.accountScope(c, session, source, runId, true);
        final AppLog.Scope accountScope = ApiClient.accountScope(c, session, source, runId, false);
        if (vehicleCooling) log(vehicleScope, "skipped", "warn", "vehicle_auth_cooldown");
        if (accountCooling) log(accountScope, "skipped", "warn", "account_auth_cooldown");
        ApiClient vehicleApi = new ApiClient(session.vehicleToken, vehicleScope);
        ApiClient accountApi = new ApiClient(session.token, accountScope);
        TimedResult home = NONE, battery = NONE, msg = NONE;
        boolean vehicleFailed = vehicleCooling, accountFailed = accountCooling;
        if (session.vehicleReady() && !vehicleCooling) {
            home = request(c, session, guard, true, () -> vehicleApi.vehicleHome(session.vin));
            if (home.auth()) {
                failedAuth(c, session, guard, true);
                vehicleFailed = true;
            } else {
                battery = request(c, session, guard, true, () -> vehicleApi.batteryInfo(session.vin));
                if (battery.auth()) {
                    failedAuth(c, session, guard, true);
                    vehicleFailed = true;
                }
            }
            if (!vehicleFailed && (home.ok() || battery.ok())) recoveredAuth(c, session, guard, true);
        }
        // 消息/积分只属于当前账号，车主 token 失效不能掐掉这一域。
        if (session.accountReady() && !accountCooling) {
            msg = request(c, session, guard, false, () -> accountApi.msgList(session.uid, 1));
            if (msg.auth()) {
                failedAuth(c, session, guard, false);
                accountFailed = true;
            } else if (msg.ok()) recoveredAuth(c, session, guard, false);
        }

        JSONObject ride = null, rideMonth = null, score = null, tire = null;
        String month = LocalDate.now().toString().substring(0, 7);
        try {
            if (session.vehicleReady() && !vehicleFailed
                && (force || now - NativeStore.rideFetchedAt(c) > RIDE_INTERVAL_MS)) {
                TimedResult rh = request(c, session, guard, true, () -> vehicleApi.rideHome(session.vin));
                if (rh.auth()) { failedAuth(c, session, guard, true); vehicleFailed = true; }
                else if (rh.ok()) {
                    recoveredAuth(c, session, guard, true);
                    ride = rh.object(NativeStore.rideFetchedAt(c));
                    if (ride != null) write(c, session, guard, () -> {
                        if (active(c, session, guard)) NativeStore.setRideFetchedAt(c, rh.receivedAt);
                    });
                }
            }
        } catch (Cancelled e) { throw e; } catch (Exception ignored) { }
        try {
            android.content.SharedPreferences vehiclePrefs = NativeStore.scopeSp(c, CouiAccountRetention.INSTANCE.scopeKey(session.vehicleAccountId, session.vehicleUid, session.vin));
            if (session.vehicleReady() && !vehicleFailed && home.ok()
                && (force || now - vehiclePrefs.getLong("rideMonthFetchedAt", 0L) > RIDE_INTERVAL_MS)) {
                TimedResult rm = request(c, session, guard, true, () -> vehicleApi.rideMonth(session.vin, month));
                if (rm.auth()) { failedAuth(c, session, guard, true); vehicleFailed = true; }
                else if (rm.ok()) {
                    rideMonth = rm.object(0);
                    if (rideMonth != null) write(c, session, guard, () ->
                        NativeStore.scopeSp(c, CouiAccountRetention.INSTANCE.scopeKey(session.vehicleAccountId, session.vehicleUid, session.vin)).edit()
                            .putLong("rideMonthFetchedAt", rm.receivedAt).apply());
                }
            }
        } catch (Cancelled e) { throw e; } catch (Exception ignored) { }
        try {
            if (session.accountReady() && !accountFailed
                && (force || now - NativeStore.scoreFetchedAt(c) > RIDE_INTERVAL_MS)) {
                TimedResult it = request(c, session, guard, false, () -> accountApi.integralTotal(session.uid));
                if (it.auth()) { failedAuth(c, session, guard, false); accountFailed = true; }
                else if (it.ok()) {
                    score = it.object(NativeStore.scoreFetchedAt(c));
                    if (score != null) write(c, session, guard, () -> NativeStore.setScoreFetchedAt(c, it.receivedAt));
                    recoveredAuth(c, session, guard, false);
                }
            }
        } catch (Cancelled e) { throw e; } catch (Exception ignored) { }
        try {
            if (session.vehicleReady() && !vehicleFailed
                && (force || now - NativeStore.tireFetchedAt(c) > TIRE_INTERVAL_MS)) {
                // 只在胎压到期时读能力；复用同轮首页，每段请求仍过完整身份/取消守卫。
                final ApiClient.Result tireHome = home.result;
                TimedResult items = request(c, session, guard, true, () -> vehicleApi.vehicleSetItems(session.vin));
                if (items.auth()) failedAuth(c, session, guard, true);
                else if (ApiClient.tireSensorType(tireHome, items.result, session.vin) != null) {
                    TimedResult tm = request(c, session, guard, true,
                        () -> vehicleApi.tireMonitor(session.vin, tireHome, items.result));
                    if (tm.auth()) failedAuth(c, session, guard, true);
                    else if (tm.ok()) {
                        recoveredAuth(c, session, guard, true);
                        tire = tm.object(NativeStore.tireFetchedAt(c));
                        if (tire != null) write(c, session, guard, () -> {
                            if (active(c, session, guard)) NativeStore.setTireFetchedAt(c, tm.receivedAt);
                        });
                    }
                }
                // 未知/失败不消费 tireFetchedAt，下一轮可以重新读取能力。
            }
        } catch (Cancelled e) { throw e; } catch (Exception ignored) { }

        final TimedResult homeResult = home, batteryResult = battery, messageResult = msg;
        final JSONObject rideData = ride, rideMonthData = rideMonth, scoreData = score, tireData = tire;
        // 锁内只解析出图片 URL，下载放到 write 之后（与下方 extra 车路径同一纪律：
        // WidgetCar.ensure 同步网络+解码+落盘最长约 16 秒，不能持有 NativeStore.LOCK）。
        final String[] picHolder = {""};
        write(c, session, guard, () -> {
            try {
                NativeStore.Status old = NativeStore.status(c);
                // 再在身份/状态锁内核一次时钟：网络期间页面可能已经写入较新采样。
                JSONObject j = packet(homeResult, batteryResult, messageResult, session.vin,
                    old.updatedAt, old.batteryAt, old.msgAt);
                putExtras(j, rideData, scoreData, tireData);
                putRideMonthDays(j, rideMonthData, month);
                if (j.optLong("vehicleAt", 0) == 0 && j.optLong("batteryAt", 0) == 0
                    && j.optLong("msgAt", 0) == 0 && rideData == null && rideMonthData == null
                    && scoreData == null && tireData == null) return;
                if (active(c, session, guard)) {
                    JSONObject h = homeResult.object(old.updatedAt);
                    picHolder[0] = widgetCarPicUrl(h);
                }
                NativeStore.setLastPoll(c);
                StatusFeed.apply(c, j, session, false, force, vehicleScope, accountScope);
            } catch (Exception e) {
                Log.w(TAG, "poll parse failed", e);
            }
        });
        if (active(c, session, guard) && !picHolder[0].isEmpty())
            WidgetCar.ensure(c, session, session.vin, picHolder[0], guard);
        pollExtraWidgetVins(c, session, guard, force, session.vin, source, runId);
    }

    /**
     * 官方 2D 车图地址：与 App 内展示（含 3D 立绘的静态回退图）使用同一取值顺序。
     * 只读 vehiclePicUrl 会让「云端只给缩放图」的车在页面有图、桌面小组件永远空白。
     */
    private static String widgetCarPicUrl(JSONObject home) {
        for (String key : new String[]{"vehicleScalePicUrl", "scalePic", "vehiclePicUrl"}) {
            String value = ApiClient.text(home, key).trim();
            if (value.startsWith("https://") || value.startsWith("http://")) return value;
        }
        return "";
    }

    /** 只组装已核实本次来源的字段，供最终落盘与离线回归共用。 */
    static JSONObject packet(TimedResult home, TimedResult battery, TimedResult msg, String vin,
                             long oldVehicleAt, long oldBatteryAt, long oldMsgAt) throws Exception {
        JSONObject h = home.object(oldVehicleAt), b = battery.object(oldBatteryAt), md = msg.object(oldMsgAt);
        if (!homeSample(h)) h = null;
        if (!batterySample(b)) b = null;
        long vehicleAt = h == null ? 0 : home.receivedAt;
        long batteryAt = b == null ? 0 : battery.receivedAt;
        long msgAt = md == null || !md.has("noRead") ? 0 : msg.receivedAt;
        JSONObject j = new JSONObject();
        j.put("vin", vin);
        j.put("at", vehicleAt);
        j.put("vehicleAt", vehicleAt);
        j.put("batteryAt", batteryAt);
        j.put("msgAt", msgAt);
        j.put("vehicleRequestAt", home.requestAt);
        j.put("batteryRequestAt", battery.requestAt);
        j.put("msgRequestAt", msg.requestAt);

        double homeSoc = numeric(h, "bmssoc");
        double batterySoc = numeric(b, "bmssoc");
        double soc = validSoc(batterySoc) ? batterySoc : homeSoc;
        if (validSoc(soc)) j.put("soc", (int) Math.round(soc));
        String batteryCode = chargeCode(b), homeCode = chargeCode(h);
        String batteryText = ApiClient.text(b, "chargeStateStr");
        boolean batteryCodeMissing = batteryCode.isEmpty() || "-1".equals(batteryCode);
        boolean batteryTextKnown = BatteryReading.chargeState(null, null, batteryText) >= 0;
        String chargeSource = !batteryCodeMissing || batteryTextKnown ? "battery"
            : batteryCodeMissing && batteryAt > 0 && vehicleAt > 0 && !homeCode.isEmpty()
                && Math.abs(vehicleAt - batteryAt) <= 90_000L ? "vehicle" : "unknown";
        String sampleCode = "battery".equals(chargeSource) ? batteryCodeMissing ? "" : batteryCode
            : "vehicle".equals(chargeSource) ? homeCode : "";
        int charge = BatteryReading.chargeState(batteryCodeMissing && batteryTextKnown ? null
            : batteryCodeMissing ? homeCode.isEmpty() ? null : homeCode : batteryCode, null, batteryText);
        if (charge >= 0) j.put("charging", charge);

        if (h != null) {
            if (value(h, "headLockState") != null) j.put("lock", ApiClient.on(h.opt("headLockState")) ? 1 : 0);
            if (value(h, "seatLockState") != null) j.put("seat", ApiClient.on(h.opt("seatLockState")) ? 1 : 0);
            if (value(h, "onlineStatus") != null) {
                String os = ApiClient.text(h, "onlineStatus");
                j.put("online", ("ONLINE".equalsIgnoreCase(os) || ApiClient.on(os)) ? 1 : 0);
            }
            // 累计总里程只在 vehicleHomePageV2 里（homeRideInfo 没有这个键，
            // 一直从 ride 读等于永远拿不到 -1，用户看到的就是"—"）。
            double total = parseKm(ApiClient.text(h, "totalRideMile"));
            if (total >= 0) j.put("totalMile", (int) Math.round(total * 1000));
            double homeMonth = parseKm(ApiClient.text(h, "rideMileageMonth"));
            if (homeMonth < 0) homeMonth = parseKm(ApiClient.text(h, "monthMile"));
            if (homeMonth < 0) homeMonth = parseKm(ApiClient.text(h, "monthKm"));
            if (homeMonth >= 0) j.put("monthMile", (int) Math.round(homeMonth * 1000));
            int homeMonthMin = ApiClient.intOr(h, "ridingTimeMonthUnitMinute",
                ApiClient.intOr(h, "monthMinutes", ApiClient.intOr(h, "rideMinutes", -1)));
            if (homeMonthMin >= 0) j.put("monthMin", homeMonthMin);
            int homeMonthDays = ApiClient.intOr(h, "ridingDaysMonth", ApiClient.intOr(h, "rideDaysMonth", -1));
            if (homeMonthDays >= 0) j.put("monthDays", homeMonthDays);
            double homeMaxSpd = numeric(h, "maxVelocityMonth");
            if (!Double.isFinite(homeMaxSpd)) homeMaxSpd = numeric(h, "maxSpeed");
            if (Double.isFinite(homeMaxSpd) && homeMaxSpd >= 0) j.put("maxSpeed", homeMaxSpd);
            double homeAvgSpd = numeric(h, "avgVelocityMonth");
            if (!Double.isFinite(homeAvgSpd)) homeAvgSpd = numeric(h, "avgSpeed");
            if (Double.isFinite(homeAvgSpd) && homeAvgSpd >= 0) j.put("avgSpeed", homeAvgSpd);
            double carbon = numeric(h, "greenContribution");
            if (!Double.isFinite(carbon)) carbon = numeric(h, "green");
            if (Double.isFinite(carbon) && carbon >= 0) j.put("carbon", carbon);
            String eta = ApiClient.text(h, "expectFullTimeDescribe"), charged = ApiClient.text(h, "chargeTimeString");
            j.put("eta", eta).put("charged", charged);
            int chargedMin = ApiClient.chargedMinutes(charged);
            j.put("chargedMin", chargedMin >= 0 ? chargedMin : JSONObject.NULL);
        }
        CouiRangeStore.attachStatusInputs(j, h, b);
        int fullMin = ApiClient.fullMinutes(h);
        String fullMinSource = "vehicle";
        long fullMinAt = vehicleAt;
        if (fullMin <= 0) {
            fullMin = ApiClient.fullMinutes(b);
            fullMinSource = b != null ? "battery" : "vehicle";
            fullMinAt = b != null ? batteryAt : vehicleAt;
        }
        if (h != null || b != null) {
            j.put("fullMin", fullMin > 0 ? fullMin : JSONObject.NULL)
                .put("fullMinAt", fullMinAt).put("fullMinSource", fullMinSource);
        }

        double v = voltageOf(b), rawA = numeric(b, "current"), declared = numeric(b, "power");
        double amp = BatteryReading.currentAmp(v, rawA, declared);
        double watt = BatteryReading.powerWatt(v, rawA, declared);
        JSONObject sample = new JSONObject();
        sample.put("vehicleAt", vehicleAt);
        sample.put("batteryAt", batteryAt);
        putNumber(sample, "soc", validSoc(batterySoc) ? batterySoc : Double.NaN);
        putNumber(sample, "voltage", v);
        putNumber(sample, "current", amp);
        putNumber(sample, "power", watt);
        // 本轮电池码优先；home 兜底必须来自同轮且相近时钟，来源标签供落盘闸门再次核实。
        sample.put("chargeSource", chargeSource).put("chargeCode", sampleCode).put("chargeText", batteryText);
        if ("battery".equals(chargeSource)) sample.put("vehicleAt", 0);
        sample.put("charging", !"unknown".equals(chargeSource) && charge >= 0 ? charge : JSONObject.NULL);
        j.put("sample", sample);
        if (b != null) {
            // 真实 battery partial 里的缺值明确清 unknown；不让旧 255W/旧电流沿用为新读数。
            putNumber(j, "voltage", v);
            putNumber(j, "current", amp);
            putNumber(j, "power", Double.isFinite(watt) ? Math.abs(watt) : Double.NaN);
            j.put("voltageText", Double.isFinite(v) ? String.valueOf(v) : JSONObject.NULL);
            // 仪表续航（hmiRidableMile）：官方未校准、数值仅供参考，小组件里只作可选展示项。
            // battery partial 缺了要明确清 unknown，不能沿用上一轮的旧续航。
            double range = parseKm(ApiClient.text(b, "hmiRidableMile"));
            if (range < 0 && h != null) range = parseKm(ApiClient.text(h, "hmiRidableMile"));
            if (range >= 0) j.put("rangeMile", (int) Math.round(range * 1000));
            else j.put("rangeMile", JSONObject.NULL);
            // 0/空温度表示未上报，SOH 仅接收 0..100 内的正数；次数的 0 是有效值。
            double temp = batteryInfoValue(b, "batteryTemp");
            double soh = batteryInfoValue(b, "soh");
            if (Double.isFinite(temp) && temp != 0 && temp >= -50 && temp <= 150) j.put("batteryTemp", temp);
            else j.put("batteryTemp", JSONObject.NULL);
            if (Double.isFinite(soh) && soh > 0 && soh <= 100) j.put("soh", soh);
            else j.put("soh", JSONObject.NULL);
            int chargeCount = ApiClient.intOr(b, "chargeCount", -1);
            j.put("chargeCount", chargeCount >= 0 ? chargeCount : JSONObject.NULL);
        } else if (h != null && (value(h, "voltage") != null || value(h, "bmsVoltage") != null)) {
            double hv = voltageOf(h), ha = numeric(h, "current"), hp = numeric(h, "batteryPower");
            putNumber(j, "voltage", hv);
            putNumber(j, "current", BatteryReading.currentAmp(hv, ha, hp));
            double hw = BatteryReading.powerWatt(hv, ha, hp);
            putNumber(j, "power", Double.isFinite(hw) ? Math.abs(hw) : Double.NaN);
            if (Double.isFinite(hv)) j.put("voltageText", String.valueOf(hv));
            double hRange = parseKm(ApiClient.text(h, "hmiRidableMile"));
            if (hRange >= 0) j.put("rangeMile", (int) Math.round(hRange * 1000));
        } else if (h != null) {
            double hRange = parseKm(ApiClient.text(h, "hmiRidableMile"));
            if (hRange >= 0) j.put("rangeMile", (int) Math.round(hRange * 1000));
        }
        if (msgAt > 0) {
            int noRead = ApiClient.intOr(md, "noRead", -1);
            if (noRead >= 0) j.put("noRead", noRead);
            JSONArray list = md.optJSONArray("messageVOList");
            JSONObject first = list == null || list.length() == 0 ? null : list.optJSONObject(0);
            // 空列表也清掉上次的消息 id/正文，不能把旧消息当成这一轮的新首条。
            j.put("msgTitle", ApiClient.text(first, "content"));
            j.put("msgId", ApiClient.text(first, "messageId"));
            j.put("msgTime", ApiClient.text(first, "messageTime"));
        }
        return j;
    }

    static void putExtras(JSONObject j, JSONObject ride, JSONObject score, JSONObject tire) throws Exception {
        if (ride != null) {
            double today = parseKm(ApiClient.text(ride, "rideMileageDay"));
            if (today >= 0) j.put("todayMile", (int) Math.round(today * 1000));
            // 总里程的主来源是 vehicleHomePageV2（见 packet）；某些版本 homeRideInfo 也带这个键，
            // 只在 home 没给时兜底，避免旧格式变成"永远空"。
            if (!j.has("totalMile")) {
                double total = parseKm(ApiClient.text(ride, "totalRideMile"));
                if (total >= 0) j.put("totalMile", (int) Math.round(total * 1000));
            }
            double last = parseKm(ApiClient.text(ride, "lastRideMileage"));
            if (last >= 0) j.put("lastRideMile", (int) Math.round(last * 1000));
            int minutes = ApiClient.intOr(ride, "lastRidingTimeUnitMinute", -1);
            if (minutes >= 0) j.put("lastRideMin", minutes);
            double month = parseKm(ApiClient.text(ride, "rideMileageMonth"));
            if (month >= 0) j.put("monthMile", (int) Math.round(month * 1000));
            int monthDays = ApiClient.intOr(ride, "ridingDaysMonth", ApiClient.intOr(ride, "rideDaysMonth", -1));
            if (monthDays >= 0) j.put("monthDays", monthDays);
            int monthMin = ApiClient.intOr(ride, "ridingTimeMonthUnitMinute", -1);
            if (monthMin >= 0) j.put("monthMin", monthMin);
            double maxSpd = numeric(ride, "maxVelocityMonth");
            if (!Double.isFinite(maxSpd)) maxSpd = numeric(ride, "maxSpeed");
            if (Double.isFinite(maxSpd) && maxSpd >= 0) j.put("maxSpeed", maxSpd);
            double avgSpd = numeric(ride, "avgVelocityMonth");
            if (!Double.isFinite(avgSpd)) avgSpd = numeric(ride, "avgSpeed");
            if (Double.isFinite(avgSpd) && avgSpd >= 0) j.put("avgSpeed", avgSpd);
        }
        if (score != null) {
            int total = ApiClient.intOr(score, "integralTotal", -1);
            if (total >= 0) j.put("integral", total);
        }
        putTireFields(j, tire);
    }

    static void putUserFields(JSONObject j, JSONObject user) throws Exception {
        if (user == null) return;
        java.util.List<JSONObject> layers = new java.util.ArrayList<>();
        collectUserLayers(user, 0, layers);
        for (int i = layers.size() - 1; i >= 0; i--) {
            JSONObject layer = layers.get(i);
            int fans = ApiClient.intOr(layer, "fansCount", ApiClient.intOr(layer, "fansNum", ApiClient.intOr(layer, "fans", -1)));
            if (fans >= 0) j.put("fans", fans);
            int follows = ApiClient.intOr(layer, "followCount", ApiClient.intOr(layer, "followersNum", ApiClient.intOr(layer, "attentionNum", -1)));
            if (follows >= 0) j.put("follows", follows);
            int posts = ApiClient.intOr(layer, "postsNum", ApiClient.intOr(layer, "postCount", -1));
            if (posts >= 0) j.put("posts", posts);
            if (!j.has("integral")) {
                int score = ApiClient.intOr(layer, "score", -1);
                if (score >= 0) j.put("integral", score);
            }
        }
    }

    private static void collectUserLayers(JSONObject node, int depth, java.util.List<JSONObject> out) {
        if (node == null) return;
        if (depth < 4) {
            collectUserLayers(node.optJSONObject("userInfo"), depth + 1, out);
            collectUserLayers(node.optJSONObject("data"), depth + 1, out);
        }
        out.add(node);
    }

    static void putRideMonthDays(JSONObject j, JSONObject monthData, String month) throws Exception {
        if (j.has("monthDays") || monthData == null) return;
        JSONArray records = monthData.optJSONArray("rideRecordList");
        if (records == null) return;
        Set<String> dates = new LinkedHashSet<>();
        for (int i = 0; i < records.length(); i++) {
            JSONObject record = records.optJSONObject(i);
            if (record == null) continue;
            double mileage = numeric(record, "rideMileage");
            if (!Double.isFinite(mileage) || mileage <= 0) continue;
            String rawDate = ApiClient.text(record, "date").trim();
            int sp = rawDate.indexOf(' ');
            if (sp > 0) rawDate = rawDate.substring(0, sp);
            int t = rawDate.indexOf('T');
            if (t > 0) rawDate = rawDate.substring(0, t);
            String date = rawDate.replace('.', '-').replace('/', '-');
            String[] parts = date.split("-", -1);
            if (parts.length != 3) continue;
            try {
                LocalDate rideDate = LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                if (rideDate.toString().startsWith(month + "-")) dates.add(rideDate.toString());
            } catch (DateTimeException | NumberFormatException ignored) {
                // Malformed API dates are not ride days.
            }
        }
        j.put("monthDays", dates.size());
    }

    static void putAnalyseFields(JSONObject j, JSONObject analyse) throws Exception {
        if (analyse == null) return;
        if (!j.has("monthMile")) {
            double mile = parseKm(ApiClient.text(analyse, "rideMileage"));
            if (mile >= 0) j.put("monthMile", (int) Math.round(mile * 1000));
        }
        if (!j.has("monthMin")) {
            int mins = ApiClient.intOr(analyse, "ridingTimeUnitMinute", ApiClient.intOr(analyse, "ridingTime", -1));
            if (mins >= 0) j.put("monthMin", mins);
        }
        if (!j.has("monthDays")) {
            int days = ApiClient.intOr(analyse, "rideDays", ApiClient.intOr(analyse, "ridingDays", -1));
            if (days >= 0) j.put("monthDays", days);
        }
        double maxSpd = numeric(analyse, "maxSpeed");
        if (Double.isFinite(maxSpd) && maxSpd >= 0) j.put("maxSpeed", maxSpd);
    }

    static void putTireFields(JSONObject j, JSONObject tire) throws Exception {
        JSONArray sensors = tire == null ? null : tire.optJSONArray("realTimeData");
        for (int i = 0; sensors != null && i < sensors.length(); i++) {
            JSONObject st = sensors.optJSONObject(i);
            if (st == null) continue;
            int position = st.optInt("sensorPosition", 0);
            if (position != 1 && position != 2) continue;
            String side = position == 1 ? "Front" : "Rear";
            double bar = st.optDouble("tirePressure", -1);
            int temperature = st.optInt("tireTemp", -1);
            int warning = st.optInt("warningType", -1);
            if (Double.isFinite(bar) && bar >= 0) j.put("tire" + side, bar);
            if (temperature >= 0) j.put("tireTemp" + side, temperature);
            if (warning >= 0) j.put("tireWarning" + side, warning);
        }
    }

    private static Object value(JSONObject j, String key) {
        return j == null || j.isNull(key) ? null : j.opt(key);
    }

    private static String chargeCode(JSONObject j) {
        Object raw = value(j, "chargeState");
        return raw instanceof String || raw instanceof Number ? String.valueOf(raw).trim() : "";
    }

    private static double numeric(JSONObject j, String key) {
        return BatteryReading.number(value(j, key));
    }

    private static double batteryInfoValue(JSONObject battery, String key) {
        double value = numeric(battery, key);
        if (validBatteryInfoValue(key, value)) return value;
        JSONArray list = battery == null ? null : battery.optJSONArray("batteryInfoList");
        for (int i = 0; list != null && i < list.length(); i++) {
            value = numeric(list.optJSONObject(i), key);
            if (validBatteryInfoValue(key, value)) return value;
        }
        return Double.NaN;
    }

    private static boolean validBatteryInfoValue(String key, double value) {
        return "batteryTemp".equals(key)
            ? Double.isFinite(value) && value != 0 && value >= -50 && value <= 150
            : Double.isFinite(value) && value > 0 && value <= 100;
    }

    private static double voltageOf(JSONObject j) {
        Object v = value(j, "voltage");
        return BatteryReading.voltage(v == null ? value(j, "bmsVoltage") : v);
    }

    private static boolean validSoc(double soc) { return Double.isFinite(soc) && soc >= 0 && soc <= 100; }

    private static boolean batterySample(JSONObject b) {
        if (b == null) return false;
        double temp = batteryInfoValue(b, "batteryTemp"), soh = batteryInfoValue(b, "soh");
        double range = parseKm(ApiClient.text(b, "hmiRidableMile"));
        return validSoc(numeric(b, "bmssoc")) || Double.isFinite(voltageOf(b))
            || Double.isFinite(numeric(b, "current")) || Double.isFinite(numeric(b, "power"))
            || Double.isFinite(temp) && temp != 0 && temp >= -50 && temp <= 150
            || Double.isFinite(soh) && soh > 0 && soh <= 100 || range >= 0
            || ApiClient.intOr(b, "chargeCount", -1) >= 0;
    }

    private static boolean homeSample(JSONObject h) {
        if (h == null) return false;
        if (validSoc(numeric(h, "bmssoc")) || Double.isFinite(voltageOf(h))) return true;
        for (String key : new String[] { "chargeState", "headLockState", "seatLockState", "onlineStatus" }) {
            Object v = value(h, key);
            if (v != null && !String.valueOf(v).trim().isEmpty()) return true;
        }
        return false;
    }

    private static void putNumber(JSONObject j, String key, double value) throws Exception {
        j.put(key, Double.isFinite(value) ? value : JSONObject.NULL);
    }

    /** 其它 VIN 只用已验证的车主路由，不能复用主车的 ApiClient。 */
    private static void pollExtraWidgetVins(Context c, NativeStore.Session session,
                                            java.util.function.BooleanSupplier guard, boolean force, String mainVin,
                                            String source, String runId) {
        try {
            java.util.List<String> vins = NativeStore.widgetVins(c);
            if (vins.isEmpty()) return;
            int start = nextExtraVin % vins.size(), extra = 0;
            for (int checked = 0; checked < vins.size(); checked++) {
                if (!accountActive(c, session, guard)) return;
                int index = (start + checked) % vins.size();
                String vin = vins.get(index);
                if (vin.equals(mainVin)) continue;
                NativeStore.Session route = NativeStore.vehicleSession(c, vin);
                if (route == null || !route.vehicleReady() || !active(c, route, guard)) continue;
                long now = System.currentTimeMillis();
                if (!force && NativeStore.vehicleAuthFailed(c, route)
                    && now - NativeStore.vehicleAuthFailedAt(c, route) < AUTH_RETRY_MS) {
                    write(c, route, guard, () -> Notify.auth(c, route, true));
                    continue;
                }
                NativeStore.Status cached = NativeStore.statusFor(c, vin);
                if (!force && cached != null && cached.updatedAt > 0 && cached.batteryAt > 0
                    && now - cached.updatedAt < PAGE_FRESH_MS && now - cached.batteryAt < PAGE_FRESH_MS) continue;
                // 无效/冷却/新鲜车辆不占预算；发请求前先推进，单车失败也不能饿死后面的车。
                nextExtraVin = (index + 1) % vins.size();
                extra++;
                final AppLog.Scope extraScope = ApiClient.accountScope(c, route, source + "-extra-vehicle", runId, true);
                ApiClient api = new ApiClient(route.vehicleToken, extraScope);
                TimedResult home = request(c, route, guard, true, () -> api.vehicleHome(vin));
                TimedResult battery = NONE;
                boolean vehicleFailed = home.auth();
                if (vehicleFailed) failedAuth(c, route, guard, true);
                else {
                    // 普通网络失败只影响自己的域；只有鉴权失败才停止继续使用这个车主凭据。
                    battery = request(c, route, guard, true, () -> api.batteryInfo(vin));
                    if (battery.auth()) { failedAuth(c, route, guard, true); vehicleFailed = true; }
                }
                if (!vehicleFailed && (home.ok() || battery.ok())) recoveredAuth(c, route, guard, true);
                // 用本轮首页的真实车图 URL；下载不能持 NativeStore.LOCK，避免阻塞桥和其它快照。
                JSONObject h = home.object(cached == null ? 0 : cached.updatedAt);
                String pic = widgetCarPicUrl(h);
                if (!pic.isEmpty()) WidgetCar.ensure(c, route, vin, pic, guard);
                final TimedResult batteryResult = battery;
                write(c, route, guard, () -> {
                    if (!active(c, route, guard)) return;
                    try {
                        NativeStore.Status old = NativeStore.statusFor(c, vin);
                        JSONObject j = packet(home, batteryResult, NONE, vin,
                            old == null ? 0 : old.updatedAt, old == null ? 0 : old.batteryAt, 0);
                        if (j.optLong("vehicleAt", 0) == 0 && j.optLong("batteryAt", 0) == 0) return;
                        String name = ApiClient.text(home.object(old == null ? 0 : old.updatedAt), "vehicleName");
                        if (!name.isEmpty()) j.put("vehicleName", name);
                        StatusFeed.applyFor(c, j, route, vin, extraScope);
                    } catch (Exception e) {
                        Log.w(TAG, "poll extra widget parse failed", e);
                    }
                });
                if (extra >= MAX_EXTRA_VINS) {
                    log(ApiClient.accountScope(c, session, source, runId, false), "skipped", "info", "extra_vehicle_limit");
                    break;
                }
            }
        } catch (Cancelled e) { throw e; } catch (Exception e) {
            Log.w(TAG, "poll extra widget vins failed", e);
        }
    }

    private static void failedAuth(Context c, NativeStore.Session session,
                                   java.util.function.BooleanSupplier guard, boolean vehicle) {
        write(c, session, guard, () -> {
            if (vehicle) {
                if (!active(c, session, guard)) return;
                NativeStore.setVehicleAuthFailed(c, session, true);
            } else NativeStore.setAuthFailed(c, true);
            Notify.auth(c, session, vehicle);
        });
    }

    private static void recoveredAuth(Context c, NativeStore.Session session,
                                      java.util.function.BooleanSupplier guard, boolean vehicle) {
        write(c, session, guard, () -> {
            if (vehicle) {
                if (!active(c, session, guard)) return;
                NativeStore.setVehicleAuthFailed(c, session, false);
            } else NativeStore.setAuthFailed(c, false);
            Notify.authRecovered(c, session, vehicle);
        });
    }

    /** "0.328" / "" / null → km；解析不出返回 -1（调用方按"没数据"收）。 */
    private static double parseKm(String s) {
        if (s == null) return -1;
        String t = s.trim();
        if (t.isEmpty() || "-".equals(t) || "--".equals(t)) return -1;
        try {
            double v = Double.parseDouble(t.replaceAll("[^0-9.]", ""));
            return v >= 0 ? v : -1;
        } catch (Exception e) {
            return -1;
        }
    }
}
