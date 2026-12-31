package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.net.Uri;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 蓝牙调试台的<b>独立</b>帧日志：记完整 payload，导出可直接喂给 AI 读的 Markdown。
 *
 * <h3>为什么必须和 {@link InductiveKeyJournal} 分开</h3>
 * Journal 的隐私承诺是硬约束：payload/raw/frame/bytes/hex 这类键一律降级成
 * 「长度 + SHA256 前 6 字节」（{@code InductiveKeyJournal.java:293-299}、{@code 432-459}），
 * 连任意 message 正文都只留结构摘要（{@code 414-418}）。调试台要的恰好相反——它存在的意义就是
 * 把线上字节逐字节摊开给人/模型看。两条需求不可能塞进同一个文件：
 * 要么改 Journal 的降级规则（等于作废那条隐私承诺，历史上所有导出都变得不可信），
 * 要么让调试台拿不到 payload（调试台就白做了）。所以这里是独立目录、独立轮转、独立保留期，
 * 与 Journal 的 4MB/7 天账本互不覆盖。
 *
 * <h3>独立不等于不设防：本类自己有三道闸</h3>
 * <ol>
 *   <li><b>认证族永不落内容</b>：90(AUTH)/91(CHALLENGE)/92(RESPONSE) 只记长度。
 *       90 的 {@code AuthPackage.Info} 就是云端 {@code encryptValue} 的 64 字节原样，91 是同一轮挑战的
 *       密文、92 是解出来的明文应答（见 {@code docs/蓝牙协议总表.md} §4）——三者任一份泄露都等价于
 *       泄露一次开锁凭据。93 只是 {@code result} 整数，不属于密钥材料，照常记录。</li>
 *   <li><b>内容启发式</b>：别的 ctrl 里如果出现「16/24/32/64 字节的不可读二进制」或「32/64 个 ASCII
 *       hex 字符」这类密钥/挑战值形状的 length-delimited 字段，整帧降级成 {@code [redacted]}。
 *       宁可少记一帧调试信息，也不能把改名后的密钥字节当普通 payload 存下来。</li>
 *   <li><b>导出只走 SAF</b>：{@link #exportTo} 是唯一写出入口，只接受 {@code content://} 的层级 URI，
 *       {@code file://} 与带 query 的 URI 直接拒绝——所以"写公共目录"在这条链上根本做不到。</li>
 * </ol>
 *
 * <h3>写入模型</h3>
 * 单线程队列（容量 {@value #QUEUE}）+ 满则丢最旧并计数，与 Journal 的 writer 模型一致：
 * 蓝牙回调线程绝不做磁盘 IO，宁可丢日志也不能让一条写盘把 6 Hz 的 F3 推送拖到卡顿。
 *
 * <p>行格式（JSONL，每行一个对象）：{@code ts,dir,ctrl,name,payloadHex,crcOk,rttMs,sessionId}，
 * 另加 {@code len}/{@code redacted}——没有这两个键就无法表达"只记长度"，脱敏帧会退化成"空帧"。
 */
final class BtDebugLog {
    /** 私有目录下的子目录；权限跟随 app 私有目录（{@code filesDir} 默认 0700）。 */
    private static final String DIR = "bt-debug";
    private static final String PREFIX = "frames-", SUFFIX = ".jsonl";
    /** 单文件上限；超过就换当天下一个分片。8MB 约等于 1.2 万条 F3 帧，够一次现场复现。 */
    private static final long FILE_BYTES = 8L * 1024 * 1024;
    /** 一天最多 4 个分片（32MB）。再满就删当天最旧的：调试日志的价值随时间衰减，最新的一段最有用。 */
    private static final int PARTS_PER_DAY = 4;
    private static final int KEEP_DAYS = 7;
    /**
     * 目录总预算。没有这道闸时，"按天 8MB" 会在用户把调试台开着跑一整天后变成几百 MB，
     * 而 app 私有目录写满会让别的功能（壁纸缓存、日志、下载）一起失败——这是真实事故，不是理论风险。
     */
    private static final long TOTAL_BYTES = 64L * 1024 * 1024;
    private static final int QUEUE = 256;
    private static final int ROW_LIMIT = 4096;
    /** 导出上限：一次会话几万帧时不能让 StringBuilder 把进程撑爆（低端机 200MB 字符串必然 OOM）。 */
    private static final int MAX_ROWS = 20_000;
    private static final int MAX_SECTIONS = 400;
    /** 单帧 hex 展开上限；超过就只给前 512 字节 + 省略量。 */
    private static final int HEX_BLOCK_BYTES = 512;
    private static final int MAX_EXPORT_CHARS = 8 * 1024 * 1024;
    private static final long READ_BUDGET = 32L * 1024 * 1024;
    private static final String HIDDEN = "[redacted]";

    private static final Object INIT = new Object();
    private static final ArrayBlockingQueue<Object> PENDING = new ArrayBlockingQueue<>(QUEUE);
    /** 清空指令：Row 永远以 '{' 开头，不可能与这个对象混淆。 */
    private static final Object CLEAR = new Object();
    private static final AtomicLong DROPPED = new AtomicLong();
    private static volatile Context APP;
    private static volatile File ROOT;
    private static volatile String SESSION = "";
    /** 最近一轮已结束的会话号；页面退出后仍能按它导出，见 {@link #endSession()}。 */
    private static volatile String LAST_SESSION = "";
    private static volatile Env ENV;
    private static volatile String VERSION_NAME = "";
    private static volatile long VERSION_CODE = -1;

    private BtDebugLog() { }

    // ------------------------------------------------------------------ 生命周期

    /**
     * 绑定应用上下文。必须在 {@link #beginSession} 之前调用一次；重复调用幂等。
     * 只存 Context、只起线程，不碰磁盘（首帧不能等 IO）。
     */
    static void attach(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        if (APP != null) return;
        synchronized (INIT) {
            if (APP != null) return;
            APP = app;
            try {
                Thread writer = new Thread(new Writer(), "bt-debug-log");
                writer.setDaemon(true);
                writer.start();
            } catch (Throwable ignored) {
                // 线程起不来就退化成"只丢日志"，绝不能把调试台本身带崩。
            }
        }
    }

    /**
     * 开始一轮调试会话。会话号把不同次连接隔开：导出只渲染当前这一轮，不会把上周的帧混进来。
     * 传空则用时间戳兜底（调用方忘传也不会丢日志，只是不好认）。
     */
    static void beginSession(String sessionId) {
        String clean = clean(sessionId, 64);
        SESSION = clean.isEmpty() ? "s" + System.currentTimeMillis() : clean;
    }

    /**
     * 结束本轮调试会话。调试台离开页面时调用：{@link #tx}/{@link #rx} 以 {@code SESSION} 非空为唯一闸门，
     * 不清掉的话，页面退出后 BLE 回调仍会继续往磁盘写帧——那正是"后台偷偷记日志"。
     *
     * <p>会话号留在 {@link #LAST_SESSION} 里：清空之后用户再点"导出"，{@link #exportMarkdown} 仍按
     * 刚才那一轮渲染，而不是退化成"磁盘上最新一条所属会话"（那个可能已经是别的页面开的）。
     *
     * <p>不在这里删文件：刚退出就清盘会让用户点完"导出"回来发现内容没了。
     * 清理由 {@link #clear()} 或按天/按总量的 prune 负责。
     */
    static void endSession() {
        String current = SESSION;
        if (!current.isEmpty()) LAST_SESSION = current;
        SESSION = "";
    }

    /**
     * 会话环境快照，导出时写在 Markdown 头部。没有它，AI 只能看到一串 hex，读不出"当时连的是哪台车、
     * MTU 多大、认证花了多久"——而这些恰恰是判断"帧延迟是链路问题还是协议问题"的前提。
     *
     * <p>VIN 由本类自己截尾四位：调用方传原始 VIN 就行，绝不能依赖每个调用点都记得先脱敏。
     */
    static void environment(String vin, boolean connected, int mtu, int rssi, long authMs) {
        version(); // 先把包信息读进缓存，避免下面两次调用各查一次 PackageManager
        ENV = new Env(VERSION_NAME, VERSION_CODE, maskVin(vin), connected,
            mtu <= 0 ? 0 : mtu, rssi, authMs);
    }

    // ------------------------------------------------------------------ 记录入口

    /** 出站帧。{@code crc} 是调用方实际写上线的那一个，这里重算比对。 */
    static void tx(int ctrl, String name, byte[] payload, int crc) {
        if (SESSION.isEmpty()) return; // 没开会话就不落盘：调试台关闭时不允许有"背景帧日志"偷偷跑。
        offer(makeRow("tx", ctrl, name, payload, crc, true, -1, SESSION));
    }

    /** 入站帧。{@code crcOk=false} 只有接上原始通知层（分片/重同步）后才可能出现，字段先留着。 */
    static void rx(int ctrl, String name, byte[] payload, boolean crcOk, long rttMs) {
        if (SESSION.isEmpty()) return;
        offer(makeRow("rx", ctrl, name, payload, -1, crcOk, rttMs, SESSION));
    }

    /**
     * 上游已经判定敏感的帧：只记长度，连内容启发式都不再跑。
     *
     * <p>为什么需要这个入口：{@code InductiveKeyManager.debugRedacted} 把 119(BIND)/127(PAIR_QUERY)
     * 也算作手机标识（8 字节 device_id），但那两帧既不匹配 {@link #secretCtrl}，也不满足
     * {@code suspicious()} 的"16/24/32/64 字节"形状——直接走 {@link #tx} 会把 device_id 原文写进文件，
     * 而界面窗口里同一帧却是脱敏的。判定权必须在调用方手里，本类只负责照办。
     */
    static void redacted(String dir, int ctrl, String name, int length, long rttMs) {
        if (SESSION.isEmpty()) return;
        offer(new Row(System.currentTimeMillis(), "tx".equals(dir) ? "tx" : "rx", ctrl,
            clean(name, 40), "", true, rttMs, Math.max(0, length), true, clean(SESSION, 64)));
    }

    /**
     * 清空全部调试日志（当前队列 + 目录内本类命名的文件）。实际删除在 writer 线程做，调用方不阻塞。
     *
     * <p>刻意<b>不</b>清 {@code SESSION}：调试台在连接中途点"清空"是很常见的操作
     * （"刚才那堆重连噪音不要了"），如果把会话号也清了，之后的 {@link #tx}/{@link #rx}
     * 会因为 {@code SESSION.isEmpty()} 直接返回——用户会以为清空之后就不记日志了。
     */
    static void clear() {
        PENDING.clear();
        DROPPED.set(0);
        // 文件全删了，上一轮的会话号也随之失效：留着会让导出去找一份已经不存在的记录。
        LAST_SESSION = "";
        try { PENDING.offer(CLEAR); } catch (Throwable ignored) { /* 队列已满也不会更糟：下次写入前会 prune。 */ }
    }

    private static void offer(Row row) {
        if (row == null) return;
        if (PENDING.offer(row)) return;
        // 满队列丢最旧：留最新的一段比留最早的一段有用，丢了多少必须计数，导出里要写出来。
        if (PENDING.poll() != null) DROPPED.incrementAndGet();
        if (!PENDING.offer(row)) DROPPED.incrementAndGet();
    }

    /**
     * 组装一行。{@code crc} 只对 tx 有意义（rx 传 -1）。
     *
     * <p>CRC 比对放在这里而不是调用方：{@code tx()} 的 crc 参数是唯一事实来源，
     * 调用方即使误传 {@code crcOk=true} 也改不了结论——闸门必须写在唯一入口上，靠调用点自觉就是没有闸门。
     *
     * <p>包内可见是为了让纯逻辑（hex/脱敏/命名/CRC 比对）能在 PC 上 javac + java 直接跑，不用起模拟器。
     */
    static Row makeRow(String dir, int ctrl, String name, byte[] payload, int crc,
            boolean crcOk, long rttMs, String sessionId) {
        byte[] body = payload == null ? new byte[0] : payload;
        boolean secret = secretCtrl(ctrl) || suspicious(ctrl, body);
        String hex = secret || body.length == 0 ? "" : InductiveKeyCodec.hex(body);
        String label = name == null || name.isEmpty() ? frameName(ctrl) : clean(name, 40);
        if (label.isEmpty()) label = frameName(ctrl);
        boolean check = "tx".equals(dir) ? checksumOk(ctrl, body, crc) : crcOk;
        return new Row(System.currentTimeMillis(), dir, ctrl, label, hex, check, rttMs,
            body.length, secret, clean(sessionId, 64));
    }

    /** 帧本身写坏了（crc 对不上）与"车没回"是两种完全不同的故障，不能混成一个 false。 */
    private static boolean checksumOk(int ctrl, byte[] body, int crc) {
        try { return InductiveKeyCodec.checksum(ctrl, body) == (crc & 255); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    // ------------------------------------------------------------------ 导出

    /**
     * 渲染当前会话的 Markdown。永不抛异常：调试导出失败不能把界面带崩，失败原因写在正文里。
     * 调用方负责把返回值经 SAF（{@code ACTION_CREATE_DOCUMENT}）写出——本类不提供任何写公共目录的路径。
     */
    static String exportMarkdown() {
        Env env = ENV;
        if (env == null) env = Env.unknown();
        try {
            List<Row> rows = new ArrayList<>();
            // 页面刚退出（endSession 已清 SESSION）时按上一轮会话渲染；两者都空才交给 read() 自己取最新。
            String session = SESSION.isEmpty() ? LAST_SESSION : SESSION;
            // 会话为空时 read() 自己取"最新一条所属会话"，所以进程重启后也能导出上一轮。
            boolean capped = read(rows, session);
            String text = render(rows, env, DROPPED.get(), capped);
            if (text.length() > MAX_EXPORT_CHARS) {
                text = text.substring(0, MAX_EXPORT_CHARS)
                    + "\n\n> 导出已达 " + (MAX_EXPORT_CHARS / 1024 / 1024) + "MB 上限，后续内容被截断。\n";
            }
            return text;
        } catch (Throwable ignored) {
            return "# 蓝牙调试日志\n\n导出失败：日志读取异常（未记录异常原文，避免把内部路径带进导出文件）。\n";
        }
    }

    /**
     * 经 SAF 目标写出。返回 null 表示成功，否则是固定原因码（不回传异常原文/URI）。
     *
     * <p>为什么这里要再校验一次 URI，而不是"界面用 ACTION_CREATE_DOCUMENT 就一定安全"：
     * 这是本类唯一的写出入口，{@code content://} + 无 query/fragment 是能在这里强制的全部条件。
     * 没有它，任何人（含未来某个图省事的调用点）都能传一个 {@code file:///sdcard/...} 进来，
     * 把含完整 payload 的调试日志写进公共存储——那正是本类要避免的事故。校验口径与
     * {@code InductiveKeyJournal.validDestination}（{@code InductiveKeyJournal.java:825-831}）保持一致。
     */
    static String exportTo(Context context, Uri destination) {
        Context app = context == null ? null : context.getApplicationContext();
        if (app == null) return "no_context";
        if (!safeDestination(destination)) return "invalid_uri";
        String text = exportMarkdown();
        try {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = app.getContentResolver().openOutputStream(destination, "wt")) {
                if (out == null) return "no_descriptor";
                out.write(bytes);
                out.flush();
            }
            return null;
        } catch (Throwable failed) {
            // 异常原文可能带目标路径；只给固定码。
            return "write_failed";
        }
    }

    /** 只接受 {@code content://} 的层级 URI：{@code file://} 与带 query 的 URI 一律拒绝。 */
    private static boolean safeDestination(Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme()) || !uri.isHierarchical()) return false;
        String authority = uri.getAuthority(), path = uri.getPath();
        return authority != null && authority.length() <= 255 && authority.matches("[A-Za-z0-9_.-]+")
            && path != null && path.startsWith("/") && path.length() <= 2048
            && uri.toString().length() <= 4096 && uri.getQuery() == null && uri.getFragment() == null;
    }

    /**
     * 从新到旧读文件，只收目标会话的行。会话是顺序发生的，所以反向扫到"更早的别的会话"就可以停，
     * 没必要把 64MB 全解析一遍。行内也反向扫：同一个文件里越靠后越新。
     */
    private static boolean read(List<Row> out, String session) {
        File root = root();
        if (root == null || !root.isDirectory()) return false;
        List<File> files = files(root);
        if (files.isEmpty()) return false;
        String target = session == null ? "" : session;
        long budget = READ_BUDGET;
        boolean capped = false;
        int from = out.size();
        for (int i = files.size() - 1; i >= 0; i--) {
            if (budget <= 0 || out.size() - from >= MAX_ROWS) { capped = true; break; }
            byte[] data;
            try { data = read(files.get(i)); } catch (Throwable ignored) { continue; }
            budget -= data.length;
            boolean stop = false;
            int end = data.length;
            for (int at = data.length - 1; at >= -1; at--) {
                if (at >= 0 && data[at] != '\n') continue;
                if (end > at + 1) {
                    Row row = parse(new String(data, at + 1, end - at - 1, StandardCharsets.UTF_8));
                    if (row != null) {
                        // 未指定会话时，取遇到的第一条（也就是最新的一条）所属会话。
                        if (target.isEmpty()) target = row.sessionId;
                        if (target.equals(row.sessionId)) out.add(row);
                        else if (!out.isEmpty()) { stop = true; break; }
                    }
                }
                end = at;
                if (out.size() - from >= MAX_ROWS) { capped = true; stop = true; break; }
            }
            if (stop) break;
        }
        // 上面是"新→旧"收集的，反转成时间正序再交给渲染。
        for (int left = from, right = out.size() - 1; left < right; left++, right--) {
            Row swap = out.get(left);
            out.set(left, out.get(right));
            out.set(right, swap);
        }
        return capped;
    }

    /** 纯渲染。包内可见，便于 PC 侧直接构造行做回归（不碰 Context、不碰磁盘）。 */
    static String render(List<Row> rows, Env env, long dropped, boolean capped) {
        StringBuilder out = new StringBuilder(8192);
        long startedAt = rows.isEmpty() ? System.currentTimeMillis() : rows.get(0).ts;
        int txCount = 0, rxCount = 0, hidden = 0;
        for (Row row : rows) {
            if ("tx".equals(row.dir)) txCount++; else rxCount++;
            if (row.redacted) hidden++;
        }
        String session = rows.isEmpty() ? (SESSION.isEmpty() ? LAST_SESSION.isEmpty() ? "-" : LAST_SESSION : SESSION)
            : rows.get(0).sessionId;

        out.append("# 蓝牙调试日志 · ").append(stamp(startedAt, "yyyy-MM-dd HH:mm:ss")).append("\n\n");
        out.append("## 环境\n");
        out.append("- App ").append(env.appVersion).append(" (").append(env.versionCode)
            .append(") · 车辆 ").append(env.vinMasked).append('\n');
        out.append("- BLE1 ").append(env.connected ? "已连接" : "未连接")
            .append(" · MTU ").append(env.mtu > 0 ? String.valueOf(env.mtu) : "未知")
            .append(" · RSSI ").append(env.rssi == 0 ? "未知" : env.rssi + " dBm").append('\n');
        out.append("- 认证完成 ").append(env.authMs > 0 ? env.authMs + "ms" : "未知").append('\n');
        out.append("- 会话 ").append(session).append(" · 共 ").append(rows.size())
            .append(" 帧（→ ").append(txCount).append(" / ← ").append(rxCount).append("）");
        if (dropped > 0) out.append(" · 队列丢弃 ").append(dropped).append(" 条");
        if (hidden > 0) out.append(" · 脱敏 ").append(hidden).append(" 帧");
        out.append('\n');
        // 把脱敏口径写进正文：AI 读到 [redacted] 时不该猜"是不是帧坏了/是不是空载荷"。
        // 口径必须与 InductiveKeyManager.debugRedacted() 逐条对齐——那边比下面的 secretCtrl 更宽，
        // 还脱 93 认证结果、119 的 8 字节 device_id 与 127 的查询身份。2026-11-13 的导出只写了
        // 90/91/92，读的人会以为 119 的手机标识在正文里，实际整帧都是 [redacted]。
        out.append("- 脱敏口径：90/91/92 认证族与 93/119/127（认证结果、设备标识、查询身份）只记长度；")
            .append("其余帧里疑似密钥/挑战值的字段整帧记 ").append(HIDDEN).append('\n');
        out.append("- field9 是\"设备地址→读数\"的键值串，**不是合法 JSON**（数值裸插在键值对之间）；地址已打码到后 3 字节\n");
        if (capped) out.append("- 读取上限：本次只渲染最近 ").append(MAX_ROWS).append(" 行 / ")
            .append(READ_BUDGET / 1024 / 1024).append("MB，更早的帧未包含\n");
        out.append('\n');

        out.append("## 帧序列\n");
        out.append("| # | 时间 | 方向 | ctrl | 名称 | payload | CRC | RTT |\n");
        out.append("|---|------|------|------|------|---------|-----|-----|\n");
        long[] rtt = rttOf(rows);
        List<Run> runs = runs(rows);
        for (Run run : runs) {
            Row row = rows.get(run.start);
            int lastIndex = run.start + run.count; // 1-based 末条
            out.append("| ").append(run.count == 1 ? String.valueOf(run.start + 1)
                    : (run.start + 1) + "\u2013" + lastIndex)
                .append(" | ").append(run.count == 1 ? stamp(row.ts, "HH:mm:ss.SSS")
                    : stamp(row.ts, "HH:mm:ss.SSS") + "~" + stamp(rows.get(lastIndex - 1).ts, "HH:mm:ss.SSS"))
                // 方向列兼报条数（×N）：这是唯一不用加列就能表达"这行代表 N 帧"的位置。
                .append(" | ").append("tx".equals(row.dir) ? "\u2192" : "\u2190")
                .append(run.count > 1 ? "\u00d7" + run.count : "")
                .append(" | ").append(row.ctrl)
                .append(" | ").append(cell(row.name))
                .append(" | ").append(cell(payloadCell(row)))
                // CRC 不脱敏：认证帧的校验和只是 1 字节累加和，挡不住任何东西，但少了它就分不清
                // "帧本身写坏了" 和 "车没回" —— 调试台最常见的两种误判就卡在这一列。
                .append(" | ").append(row.crcOk ? "OK" : "BAD")
                .append(" | ").append(rtt[run.start] >= 0 ? rtt[run.start] + "ms" : "")
                .append(" |\n");
        }
        if (rows.isEmpty()) out.append("\n> 本次会话没有记录到任何帧。\n");
        else if (runs.size() < rows.size()) out.append("\n> 连续的相同载荷已合并：`×N` 是这一段实际条数，时间列给首末时刻；")
            .append("原始 ").append(rows.size()).append(" 帧压缩为 ").append(runs.size()).append(" 行。\n");

        out.append("\n## payload 解析\n");
        int sections = 0;
        for (Run run : runs) {
            Row row = rows.get(run.start);
            if (row.payloadHex.isEmpty() && !row.redacted) continue; // 空载荷没什么可解的
            if (sections >= MAX_SECTIONS) {
                out.append("\n> 解析段已达 ").append(MAX_SECTIONS).append(" 帧上限，其余 ")
                    .append(rows.size() - run.start).append(" 帧只看上面的帧序列表。\n");
                break;
            }
            sections++;
            int lastIndex = run.start + run.count;
            out.append("\n### #").append(run.count == 1 ? String.valueOf(run.start + 1)
                    : (run.start + 1) + "\u2013" + lastIndex).append(' ')
                .append("tx".equals(row.dir) ? "\u2192" : "\u2190").append(' ')
                .append(row.ctrl).append(' ').append(row.name);
            if (run.count > 1) out.append("（连续 ").append(run.count).append(" 条逐字节相同，只解一次）");
            out.append('\n');
            if (row.redacted) {
                out.append(HIDDEN).append(' ').append(row.len)
                    .append("B（认证族或疑似密钥/挑战值，按策略不落内容）\n");
                continue;
            }
            out.append(decode(row));
        }
        return out.toString();
    }

    /**
     * 一段连续相同帧：{@code rows[start .. start+count)} 的方向、ctrl、载荷与校验结果完全一致。
     *
     * <p>为什么合并：F3 是约 6 Hz 的纯推送，停车时每一条载荷逐字节相同。2026-11-13 的 220 帧导出里
     * 183 条 F3 完全一样，逐条展开占了导出的大半篇幅，人和模型都很难从中看出"哪里变了"。
     *
     * <p>只在**严格连续**且四元组完全相同时合并：中间插进任何一条别的帧立刻断开，
     * 所以"停车 183 条相同"会合并，而"骑行中载荷持续变化"一条都不会被吞。RTT 不参与比较
     * （推送帧本来就没有 RTT；要等应答的请求也不会连续重复多条）。
     */
    static final class Run {
        final int start;
        final int count;
        Run(int start, int count) { this.start = start; this.count = count; }
    }

    private static List<Run> runs(List<Row> rows) {
        List<Run> out = new ArrayList<>();
        int i = 0;
        while (i < rows.size()) {
            Row first = rows.get(i);
            int end = i + 1;
            while (end < rows.size() && sameFrame(first, rows.get(end))) end++;
            out.add(new Run(i, end - i));
            i = end;
        }
        return out;
    }

    private static boolean sameFrame(Row a, Row b) {
        return a.ctrl == b.ctrl && a.dir.equals(b.dir) && a.crcOk == b.crcOk
            && a.redacted == b.redacted && a.payloadHex.equals(b.payloadHex);
    }

    /**
     * 把 rx 行上的 rtt 归到它对应的那条 tx 上。
     * 原始数据里 rtt 只能跟着入站帧记（tx 的时候还不知道要等多久），但人/模型读表时
     * "这条请求等了 78ms"比"这条应答之前等了 78ms"直观得多，示例格式也是这么排的。
     *
     * <p>不能简单地"归给上一条 tx"：调试台允许连发不等应答的命令，{@code tx A → tx B → rx(A 的应答)}
     * 会把 A 的 rtt 记到 B 头上，读的人就会以为一条 fire-and-forget 命令有回执。
     * 所以这里按 ctrl 关系配对：{@code tx.ctrl | 0x80 == rx.ctrl} 是控制族，
     * 认证族另按 90→91、92→93 的独立 opcode 配对（协议总表 §4）。
     */
    private static long[] rttOf(List<Row> rows) {
        long[] result = new long[rows.size()];
        Arrays.fill(result, -1);
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if ("tx".equals(row.dir)) continue;
            if (row.rttMs < 0) continue;
            // 从最早的一条开始找还没配上、且 ctrl 关系成立的 tx，而不是只看"上一个 tx"。
            // 连发两条同 ctrl 的命令时（比如两次 101 theme），车端回的应答属于先发的那条；
            // 只记一个 pending 下标会让第一条永远拿不到 rtt、第二条被记上别人的往返。
            int matched = -1;
            for (int j = 0; j < i; j++) {
                if (!"tx".equals(rows.get(j).dir)) continue;
                if (result[j] >= 0) continue;
                if (!answers(rows.get(j).ctrl, row.ctrl)) continue;
                matched = j;
                break;
            }
            if (matched >= 0) result[matched] = row.rttMs;
            else result[i] = row.rttMs;
        }
        return result;
    }

    /** 入站 ctrl 是不是这条出站 ctrl 的应答。 */
    private static boolean answers(int tx, int rx) {
        if ((tx | 0x80) == rx) return true;
        return tx == InductiveKeyCodec.AUTH && rx == InductiveKeyCodec.CHALLENGE
            || tx == InductiveKeyCodec.RESPONSE && rx == InductiveKeyCodec.AUTH_RESULT;
    }

    // ------------------------------------------------------------------ payload 解析

    /** 已知 message 的字段表；字段名照抄 {@code docs/蓝牙协议总表.md} §6.1，不自己发明。 */
    private static final Map<Integer, Msg> MESSAGES = new HashMap<>();

    private static final class Msg {
        final String name;
        final String[] fields; // fields[i] = 字段 (i+1) 的 "名字:类型"；null = 该字段号未声明
        Msg(String name, String... fields) { this.name = name; this.fields = fields; }
        String field(int number) {
            return number >= 1 && number <= fields.length ? fields[number - 1] : null;
        }
    }

    private static void message(int ctrl, String name, String... fields) {
        MESSAGES.put(ctrl, new Msg(name, fields));
    }

    static {
        message(InductiveKeyCodec.VIRTUAL, "HandlerStatus", "control_on:bool", "deviceType:uint");
        // 收包侧 0xF2 是官方 Meter.DefaultResult{result:bool}（APK 日志文本才写 HandlerStatus）。
        message(InductiveKeyCodec.DEFAULT_RESULT, "DefaultResult", "result:bool");
        message(InductiveKeyCodec.CHANGE_MODE, "DrivingMode", "driving_mode:uint");
        // 118 的 RIDE_MODE 类目码 F6：2026-11-13 实机确认是 0.6 Hz 周期流，载荷与 DrivingMode 同形。
        // 不登记这一条，导出里 F6 会退化成"未知消息 { field1=1 }"，读的人就分不清它和真未知码。
        message(InductiveKeyCodec.RIDE_MODE, "DrivingMode", "driving_mode:uint");
        message(InductiveKeyCodec.LOCK, "Lock", "type:int", "state:int");
        message(InductiveKeyCodec.PREFERENCE, "Preference", "maximum_speed_limit:int");
        message(InductiveKeyCodec.DISPLAY_UNITS, "Display", "distance:int", "temperature:int", "time:int",
            "language_type:int");
        message(InductiveKeyCodec.FIND_CAR, "FindCar", "headlight:bool", "doubleflash:bool", "loudspeaker:bool");
        // LightControl 没有 field 1（协议总表 §6.3 偏差 3）：占位 null，别把 2 当成 1。
        message(InductiveKeyCodec.LIGHT, "LightControl", null, "lowBeamLamp:bool", "highBeamLamp:bool",
            "rightBlinker:bool", "leftBlinker:bool");
        message(InductiveKeyCodec.KEEP_AUTH, "Heartbeat", "ping:uint");
        message(InductiveKeyCodec.CHARGE_OPT, "ChargeSetting", "charge_power:uint");
        message(InductiveKeyCodec.BIND, "LTKBindDevice", "device_id:bytes");
        message(InductiveKeyCodec.BROADCAST, "ChangeBroadcastType", "broadcast_type:int");
        message(InductiveKeyCodec.PERIOD, "OpenBlePeriodReport", "prop_cyc_report:uint");
        message(InductiveKeyCodec.PAIR_QUERY, "QueryPairStatus", "ble_type:uint", "device_id:bytes");
        message(InductiveKeyCodec.PAIR_QUERY_ACK, "PairStatusResult", "ble_type:uint", "result:uint");
        message(InductiveKeyCodec.OPERATE_4G, "Operate4g", "command:uint", "body:uint", "msg_id:uint");
        message(InductiveKeyCodec.OPERATE_4G_COMPLEX, "Operate4gComplex", "command:uint", "msg_id:uint",
            "body:text");
        message(InductiveKeyCodec.SEND_SOUND_FILE, "SendSoundFile", "file_size:uint", "number:uint", "body:bytes");
        message(InductiveKeyCodec.AUTH_RESULT, "TboxAuthResult", "result:int");
        message(InductiveKeyCodec.THEME, "Theme", "themes:int");
    }

    private static String decode(Row row) {
        byte[] payload;
        try { payload = InductiveKeyCodec.hex(row.payloadHex, InductiveKeyCodec.MAX_PAYLOAD); }
        catch (IllegalArgumentException broken) {
            // 超过 codec 上限（240B）的帧解析不了，但仍要把字节原样给出来——大包正是最需要看的东西。
            return "超出 codec 解析上限（" + row.len + "B，hex " + row.payloadHex.length() / 2 + "B）：\n"
                + hexBlock(hexOrEmpty(row.payloadHex)) + '\n';
        }
        Map<Integer, InductiveKeyCodec.Value> values;
        try { values = InductiveKeyCodec.protobuf(payload); }
        catch (IllegalArgumentException invalid) {
            // 不打印异常原文（那是 codec 的内部原因码），只给长度和 hex，让人自己判断。
            return "非法 protobuf（" + payload.length + "B）：\n" + hexBlock(payload) + '\n';
        }
        String text;
        if (row.ctrl == InductiveKeyCodec.DASH_RESULT) text = dash(values, payload.length);
        else if (row.ctrl == InductiveKeyCodec.PERIOD_RESULT) text = period(values, payload.length);
        else text = generic(row.ctrl, values);
        StringBuilder out = new StringBuilder(text).append('\n');
        // 长载荷在表格里被截过，这里给全量：每行最多 32 字节，方便人眼对偏移。
        if (payload.length > 32) out.append("payload (").append(payload.length).append("B)：\n")
            .append(hexBlock(payload)).append('\n');
        return out.toString();
    }

    /** 已知 message 按字段名展开；未知 ctrl 只给 fieldN=值，绝不猜语义。 */
    private static String generic(int ctrl, Map<Integer, InductiveKeyCodec.Value> values) {
        Msg msg = MESSAGES.get(ctrl);
        StringBuilder out = new StringBuilder(msg == null ? "未知消息" : msg.name).append(" { ");
        if (values.isEmpty()) out.append('}');
        boolean first = true;
        for (Map.Entry<Integer, InductiveKeyCodec.Value> entry : values.entrySet()) {
            if (!first) out.append(", ");
            first = false;
            String spec = msg == null ? null : msg.field(entry.getKey());
            if (spec == null) { out.append("field").append(entry.getKey()).append('=').append(raw(entry.getValue())); continue; }
            int colon = spec.indexOf(':');
            String name = spec.substring(0, colon), type = spec.substring(colon + 1);
            out.append(name).append(": ").append(typed(type, entry.getValue()));
        }
        if (!first) out.append(" }");
        return out.toString();
    }

    /**
     * F3 DashResult。刻意<b>不</b>输出"约 4200W"这类换算：
     * actpower 原值 1486–1520 只确认了 1500 是零点，倍率和正负方向都没证（协议总表 §7 字段口径陷阱），
     * 把它标成 W 会让 AI 拿着一个编出来的功率继续推理。同理 soc 的 ÷2 只对 FD 成立，不能推广到 F3。
     */
    private static String dash(Map<Integer, InductiveKeyCodec.Value> values, int length) {
        StringBuilder out = new StringBuilder("DashResult { ");
        long speed = InductiveKeyCodec.number(values, 1, -1);
        out.append("speed=").append(speed < 0 ? "(缺省→0, proto3)" : speed + " km/h");
        long power = InductiveKeyCodec.number(values, 2, -1);
        out.append(" / actpower=").append(power < 0 ? "(缺省)" : power + " (Δ" + (power - 1500) + ")");
        long odom = InductiveKeyCodec.number(values, 3, -1);
        out.append(" / odom=").append(odom < 0 ? "(缺省)" : String.valueOf(odom));
        long soc = InductiveKeyCodec.number(values, 4, -1);
        out.append(" / soc=").append(soc < 0 ? "(缺省)" : String.valueOf(soc));
        long mode = InductiveKeyCodec.number(values, 5, -1);
        out.append(" / mode=").append(mode < 0 ? "(缺省)" : mode + " → " + gear(mode));
        long light = InductiveKeyCodec.number(values, 6, -1);
        out.append(" / light=").append(light < 0 ? "(缺省)" : String.valueOf(light));
        out.append(" }  [").append(length).append("B]\n");
        out.append("  注：字段按静态 schema 读，未经实车校准；actpower 不是 W（只给原值与相对 1500 的 Δ）；")
            .append("soc 的 ÷2 规则只适用于 FD，不能套到 F3。");
        return out.toString();
    }

    /** 保留完整原码，未知码不取位、不补成助力或沿用上一档。 */
    private static String gear(long mode) {
        switch (CouiGaugePolicy.gearCode(mode)) {
            case 0: return "助力";
            case 1: return "经济";
            case 2: return "街道";
            case 3: return "运动";
            case 4: return "P";
            case 5: return "驻车";
            default: return "未知模式(" + mode + ")";
        }
    }

    /** FD BlePeriodResult：soc 的 ÷2 是已确认规则（200→100%），其余字段只给原值并标未证。 */
    private static String period(Map<Integer, InductiveKeyCodec.Value> values, int length) {
        StringBuilder out = new StringBuilder("BlePeriodResult { ");
        long soc = InductiveKeyCodec.number(values, 2, -1);
        if (soc < 0) out.append("soc=(缺省)");
        else out.append("soc=").append(soc).append(" → ").append(soc / 2.0).append('%')
            .append((soc & 1) == 1 ? "(半格未证)" : "");
        long range = InductiveKeyCodec.number(values, 4, -1);
        out.append(" / range=").append(range < 0 ? "(缺省)" : range + "(单位未证)");
        double voltage = InductiveKeyCodec.float32(values, 5);
        out.append(" / voltage=").append(Double.isNaN(voltage) ? "(缺省)" : decimal(voltage) + "V");
        double temp = InductiveKeyCodec.float32(values, 6);
        out.append(" / temp=").append(Double.isNaN(temp) ? "(缺省)" : decimal(temp) + "C");
        long soh = InductiveKeyCodec.number(values, 7, -1);
        out.append(" / soh=").append(soh < 0 ? "(缺省)" : String.valueOf(soh));
        double fire = InductiveKeyCodec.float32(values, 8);
        // field8 实测 83.19 与 field5 同量级，proto 注释"剩余续航"是复制粘贴错误 → 疑似第二路电压。
        out.append(" / fireVoltage=").append(Double.isNaN(fire) ? "(缺省)" : decimal(fire) + "V(疑似第二路电压)");
        byte[] extra = InductiveKeyCodec.bytes(values, 9);
        if (extra != null) {
            // field 9 不在 proto 声明里（协议总表 §6.3 偏差 1）；内容是"设备地址 → 读数"的键值串，
            // 地址属于设备标识，按本仓库口径打码到后 3 字节，读数照留。
            //
            // 刻意不叫"JSON 文本"：它是 {"mac":207.24,14,"mac2":178.98,15} 这种把第二个数值
            // 裸插在键值对之间的形态，JSON.parse 会直接失败。叫成 JSON 会让下游以为是合法文档去解析，
            // 失败后又回头怀疑帧坏了——2026-11-13 的导出里就有这个误判风险。
            String text = text(extra);
            out.append(" / field9=").append(extra.length).append("B ")
                .append(text == null ? "二进制" : "键值串(非标准 JSON)");
            if (text != null) out.append(' ').append(maskMacs(text, 120));
        }
        out.append(" }  [").append(length).append("B]");
        return out.toString();
    }

    /**
     * float32 原样打印会出现 {@code 85.5999984741211} 这种伪精度——那不是协议给的精度，
     * 只是 IEEE754 二进制转十进制的尾巴，写进导出会让人误以为电压真的精确到小数点后十位。
     * 保留两位（协议里没有更细的声明），去掉末尾的 0。
     */
    private static String decimal(double value) {
        String text = String.format(Locale.ROOT, "%.2f", value);
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == '0') end--;
        if (end > 0 && text.charAt(end - 1) == '.') end--;
        return text.substring(0, end);
    }

    /** 字段值渲染：bytes 永不当文本解（可能正是密钥/JSON），只有显式声明 text 的字段才尝试 UTF-8。 */
    private static String typed(String type, InductiveKeyCodec.Value value) {
        if ("bool".equals(type)) {
            if (value.wire == 0 && value.value instanceof Long) {
                long n = (Long) value.value;
                return n == 0 ? "false" : n == 1 ? "true" : n + "(非布尔)";
            }
            return raw(value) + "(类型不符)";
        }
        if ("bytes".equals(type)) {
            return value.value instanceof byte[] ? ((byte[]) value.value).length + "B" : raw(value) + "(类型不符)";
        }
        if ("text".equals(type)) {
            if (!(value.value instanceof byte[])) return raw(value) + "(类型不符)";
            String text = text((byte[]) value.value);
            return text == null ? ((byte[]) value.value).length + "B(非 UTF-8)" : "\"" + clip(text, 120) + "\"";
        }
        return raw(value);
    }

    private static String raw(InductiveKeyCodec.Value value) {
        if (value.value instanceof byte[]) return ((byte[]) value.value).length + "B";
        return String.valueOf(value.value);
    }

    /** 严格 UTF-8 且必须全是可打印字符；解不出来就返回 null，绝不拿替换字符糊过去。 */
    private static String text(byte[] bytes) {
        try {
            String value = InductiveKeyCodec.utf8(bytes);
            for (int i = 0; i < value.length(); i++) if (Character.isISOControl(value.charAt(i))) return null;
            return value;
        } catch (IllegalArgumentException notText) { return null; }
    }

    // ------------------------------------------------------------------ 脱敏

    /**
     * 认证族：90 是云端 encryptValue 的 64 字节原样，91 是挑战密文，92 是解出来的明文应答。
     * 任何一份落盘都等价于泄露一次开锁凭据（协议总表 §4）。93 只是 result 整数，不在此列。
     */
    private static boolean secretCtrl(int ctrl) {
        return ctrl == InductiveKeyCodec.AUTH || ctrl == InductiveKeyCodec.CHALLENGE
            || ctrl == InductiveKeyCodec.RESPONSE;
    }

    /**
     * 内容启发式：找出"看起来就是密钥/挑战值"的 length-delimited 字段。
     *
     * <p>形状只取实捕确认过的两种：91 的 codec 是 32 个 ASCII hex 字符（=16 字节密文，协议总表 §4.3），
     * 90 的 Info 是 64 字节不可读二进制。刻意<b>不</b>把"任意 24 字符以上的可打印串"当密钥：
     * {@code operate_4g_complex} 的 body 就是一串命令字符串，按 Base64 规则会把正常调试数据全吃掉，
     * 那是把闸门做成噪声。已知的批量数据字段（19 的音效分片 body）显式豁免，否则 32 字节一片的音效
     * 会被误判成密钥。
     */
    private static boolean suspicious(int ctrl, byte[] payload) {
        if (payload.length == 0) return false;
        Map<Integer, InductiveKeyCodec.Value> values;
        try { values = InductiveKeyCodec.protobuf(payload); }
        catch (IllegalArgumentException invalid) { return false; } // 解不开的帧按普通字节记，hex 本身不含语义
        for (Map.Entry<Integer, InductiveKeyCodec.Value> entry : values.entrySet()) {
            if (!(entry.getValue().value instanceof byte[])) continue;
            if (ctrl == InductiveKeyCodec.SEND_SOUND_FILE && entry.getKey() == 3) continue; // 音效分片正文
            if (looksKey((byte[]) entry.getValue().value)) return true;
        }
        return false;
    }

    private static boolean looksKey(byte[] bytes) {
        boolean printable = true;
        for (byte b : bytes) {
            int c = b & 255;
            if (c < 0x20 || c > 0x7e) { printable = false; break; }
        }
        if (!printable) return bytes.length == 16 || bytes.length == 24 || bytes.length == 32 || bytes.length == 64;
        String text = new String(bytes, StandardCharsets.US_ASCII);
        if (text.startsWith("{") || text.startsWith("[")) return false; // JSON 正文不是密钥
        boolean hex = true;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F')) { hex = false; break; }
        }
        // 32/64 个 hex 字符 = 16/32 字节密文（91 的 codec 就是这个形状）。
        if (hex) return text.length() == 32 || text.length() == 64;
        // 可打印但不是 hex：协议里的 AES key 是 32 字符、iv 是 16 字符（都是纯 ASCII 可打印），
        // 原先这里直接返回 false 等于把这两种形状的密钥原样写进导出文件。
        // 不扩大成「任意长可打印串」——那会把 operate_4g_complex 的正常命令串全当密钥吃掉；
        // 只在 16/24/32/64 这四个密钥长度上收紧，与上面不可打印分支保持同一口径。
        return bytes.length == 16 || bytes.length == 24 || bytes.length == 32 || bytes.length == 64;
    }

    /**
     * 设备地址打码到后 3 字节。地址本身是标识不是密钥，但导出文件可能被转给别人看，
     * 保留后 3 字节足够把"同一条读数前后对得上"，又不暴露完整 MAC。
     */
    private static String maskMacs(String text, int limit) {
        StringBuilder out = new StringBuilder(Math.min(text.length(), limit));
        int i = 0;
        while (i < text.length() && out.length() < limit) {
            int end = macEnd(text, i);
            if (end > i) {
                // 前 3 字节打码、后 3 字节保留：够把"同一条读数前后对得上"，又不暴露完整 MAC。
                out.append("**:**:**:**:**:").append(text, end - 8, end);
                i = end;
            } else out.append(text.charAt(i++));
        }
        if (i < text.length()) out.append("…");
        return out.toString();
    }

    /** 从 at 开始如果是一个 17 字符的 MAC（xx:xx:xx:xx:xx:xx），返回结束位置；否则 -1。 */
    private static int macEnd(String text, int at) {
        if (at + 17 > text.length()) return -1;
        for (int n = 0; n < 17; n++) {
            char c = text.charAt(at + n);
            if (n % 3 == 2) { if (c != ':' && c != '-') return -1; }
            else if (Character.digit(c, 16) < 0) return -1;
        }
        // 前面不能紧贴十六进制字符，否则只是某个更长的十六进制串的一截。
        return at > 0 && Character.digit(text.charAt(at - 1), 16) >= 0 ? -1 : at + 17;
    }

    // ------------------------------------------------------------------ 文本工具

    /** 表格单元格：竖线会把表格拆散，换行同理。 */
    private static String cell(String value) {
        if (value == null) return "";
        return value.replace('|', '/').replace('\n', ' ').replace('\r', ' ');
    }

    private static String payloadCell(Row row) {
        if (row.redacted) return HIDDEN + " " + row.len + "B";
        if (row.payloadHex.isEmpty()) return "(空)";
        String text = spaced(row.payloadHex, 32);
        if (row.len > 32) return text + " … (+" + (row.len - 32) + "B)";
        return text;
    }

    /** 把连续 hex 串还原成字节，用于超出 codec 解析上限的大包；格式不合法就返回空数组。 */
    private static byte[] hexOrEmpty(String hex) {
        if (hex == null || (hex.length() & 1) != 0) return new byte[0];
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int high = Character.digit(hex.charAt(i * 2), 16), low = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) return new byte[0];
            out[i] = (byte) ((high << 4) | low);
        }
        return out;
    }

    /** 把连续 hex 串按空格拆开，最多 max 字节；超出部分由调用方决定怎么提示。 */
    private static String spaced(String hex, int max) {
        int bytes = Math.min(max, hex.length() / 2);
        StringBuilder out = new StringBuilder(bytes * 3);
        for (int i = 0; i < bytes; i++) {
            if (i > 0) out.append(' ');
            out.append(hex, i * 2, i * 2 + 2);
        }
        return out.toString();
    }

    /**
     * 每行最多 32 字节：与示例格式一致，也方便按偏移数。
     * 大包（>240B，codec 解析不了的那种）截到 {@value #HEX_BLOCK_BYTES} 字节并注明剩余量——
     * 一次音效/壁纸分片能把 8MB 的导出撑成几十 MB，那样反而没人（也没有模型）读得完。
     */
    private static String hexBlock(byte[] payload) {
        int shown = Math.min(payload.length, HEX_BLOCK_BYTES);
        String hex = InductiveKeyCodec.hex(Arrays.copyOf(payload, shown));
        StringBuilder out = new StringBuilder(shown * 3 + 32);
        for (int i = 0; i < shown; i += 32) {
            out.append("  ");
            int end = Math.min(shown, i + 32);
            for (int n = i; n < end; n++) {
                if (n > i) out.append(' ');
                out.append(hex, n * 2, n * 2 + 2);
            }
            out.append('\n');
        }
        if (shown < payload.length) out.append("  … 省略 ").append(payload.length - shown).append(" 字节\n");
        return out.toString();
    }

    /** 已知 ctrl 用命令表的名称；表里没有就写 unknown(0x..)，而不是自造一个像模像样的名字。 */
    private static String frameName(int ctrl) {
        String name = BtDebugCommands.name(ctrl);
        if (!name.startsWith("ctrl_0x")) return name;
        String hex = Integer.toHexString(ctrl & 255);
        return "unknown(0x" + (hex.length() < 2 ? "0" : "") + hex + ")";
    }

    /**
     * 截断并替换控制字符。UTF-16 截断可能劈开代理对，劈开后那个孤立代理
     * 在 JSON 里是合法转义但输出到文件会变问号，这里直接把它去掉，
     * 免得日志里出现半截 emoji 这种看着像损坏的痕迹。
     */
    private static String clean(String value, int max) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder(Math.min(value.length(), max));
        for (int i = 0; i < value.length() && out.length() < max; i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1))
                        && out.length() + 2 <= max) {
                    out.append(c).append(value.charAt(++i));
                }
                continue; // 孤立/放不下的代理对整对丢掉
            }
            if (Character.isLowSurrogate(c)) continue;
            out.append(Character.isISOControl(c) ? '_' : c);
        }
        return out.toString();
    }

    private static String clip(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    private static String stamp(long at, String pattern) {
        return new SimpleDateFormat(pattern, Locale.ROOT).format(new Date(at));
    }

    private static String maskVin(String vin) {
        String clean = clean(vin, 32).trim();
        if (clean.length() < 4) return "未知";
        return "****" + clean.substring(clean.length() - 4);
    }

    /** 包信息只查一次：{@code environment()} 一次要两样，不能各查一遍 PackageManager（Binder 调用）。 */
    private static void version() {
        if (VERSION_CODE >= 0) return;
        synchronized (INIT) {
            if (VERSION_CODE >= 0) return;
            String name = "unknown";
            long code = 0;
            Context app = APP;
            if (app != null) {
                try {
                    PackageInfo info = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
                    if (info.versionName != null) name = info.versionName;
                    code = android.os.Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
                } catch (Throwable ignored) { /* 取不到就写 unknown，导出仍要能生成。 */ }
            }
            VERSION_NAME = name;
            VERSION_CODE = code;
        }
    }

    // ------------------------------------------------------------------ 文件

    private static File root() {
        File cached = ROOT;
        if (cached != null) return cached;
        Context app = APP;
        if (app == null) return null;
        synchronized (INIT) {
            if (ROOT != null) return ROOT;
            try {
                File base = app.getFilesDir();
                File dir = new File(base, DIR);
                if (!dir.isDirectory() && !dir.mkdirs()) return null;
                // 目录必须是 filesDir 的直接子目录：防止私有目录里被放了同名符号链接，把日志写到别处。
                if (!dir.getCanonicalFile().getParentFile().equals(base.getCanonicalFile())) return null;
                ROOT = dir;
                return dir;
            } catch (Throwable ignored) { return null; }
        }
    }

    private static File file(File root, String day, int part) {
        return new File(root, PREFIX + day + (part <= 1 ? "" : "-" + part) + SUFFIX);
    }

    /** 文件名 → {day, part}；不合本类命名规则的一律返回 null，绝不碰别人的文件。 */
    private static int[] parseName(String name) {
        if (name == null || !name.startsWith(PREFIX) || !name.endsWith(SUFFIX)) return null;
        String body = name.substring(PREFIX.length(), name.length() - SUFFIX.length());
        String day = body;
        int part = 1;
        int dash = body.indexOf('-');
        if (dash > 0) {
            day = body.substring(0, dash);
            try { part = Integer.parseInt(body.substring(dash + 1)); }
            catch (NumberFormatException invalid) { return null; }
            if (part < 2) return null;
        }
        if (day.length() != 8) return null;
        for (int i = 0; i < 8; i++) if (!Character.isDigit(day.charAt(i))) return null;
        return new int[] {Integer.parseInt(day), part};
    }

    private static List<File> files(File root) {
        File[] list = root.listFiles();
        List<File> result = new ArrayList<>();
        if (list == null) return result;
        for (File candidate : list) {
            // parseName 已经要求 PREFIX/SUFFIX 与合法日期，别的文件一律不碰。
            if (!candidate.isFile() || parseName(candidate.getName()) == null) continue;
            result.add(candidate);
        }
        result.sort((a, b) -> key(a).compareTo(key(b)));
        return result;
    }

    private static String key(File file) {
        int[] parsed = parseName(file.getName());
        return parsed == null ? "" : String.format(Locale.ROOT, "%08d-%04d", parsed[0], parsed[1]);
    }

    private static byte[] read(File file) throws IOException {
        long length = file.length();
        if (length <= 0) return new byte[0];
        if (length > FILE_BYTES + 8192) throw new IOException("file_limit");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) length];
            int at = 0;
            while (at < data.length) {
                int count = in.read(data, at, data.length - at);
                if (count <= 0) break;
                at += count;
            }
            return at == data.length ? data : Arrays.copyOf(data, at);
        }
    }

    // ------------------------------------------------------------------ JSONL

    private static String line(Row row) {
        StringBuilder out = new StringBuilder(192);
        out.append("{\"ts\":").append(row.ts)
            .append(",\"dir\":\"").append(row.dir) // 只有 "tx"/"rx"，无需转义
            .append("\",\"ctrl\":").append(row.ctrl)
            .append(",\"name\":\"").append(escape(row.name))
            .append("\",\"payloadHex\":\"").append(row.payloadHex) // 只有 [0-9a-f]，无需转义
            .append("\",\"crcOk\":").append(row.crcOk)
            .append(",\"rttMs\":").append(row.rttMs)
            // len/redacted 不在最初约定的键里，但没有它们就无法表达"只记长度"：
            // 脱敏帧的 payloadHex 是空串，读的人会误以为那是一帧空载荷。
            .append(",\"len\":").append(row.len)
            .append(",\"redacted\":").append(row.redacted)
            .append(",\"sessionId\":\"").append(escape(row.sessionId))
            .append("\"}");
        return out.toString();
    }

    private static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 0x20 || c == 0x7f) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else out.append(c);
        }
        return out.toString();
    }

    /** 只解析本类写出的固定格式；任何异常都返回 null（跳过该行），绝不猜半行数据。 */
    private static Row parse(String text) {
        if (text == null || text.isEmpty() || text.charAt(0) != '{') return null;
        try {
            String dir = string(text, "dir");
            String name = string(text, "name");
            String hex = string(text, "payloadHex");
            String session = string(text, "sessionId");
            if (dir == null || name == null || hex == null || session == null) return null;
            return new Row(number(text, "ts", 0), dir, (int) number(text, "ctrl", 0), name, hex,
                bool(text, "crcOk"), number(text, "rttMs", -1), (int) number(text, "len", hex.length() / 2),
                bool(text, "redacted"), session);
        } catch (RuntimeException invalid) { return null; }
    }

    private static String string(String line, String key) {
        String needle = "\"" + key + "\":\"";
        int at = line.indexOf(needle);
        if (at < 0) return null;
        StringBuilder out = new StringBuilder();
        for (int i = at + needle.length(); i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') return out.toString();
            if (c != '\\') { out.append(c); continue; }
            if (++i >= line.length()) return null;
            char next = line.charAt(i);
            if (next == 'u') {
                if (i + 4 >= line.length()) return null;
                out.append((char) Integer.parseInt(line.substring(i + 1, i + 5), 16));
                i += 4;
            } else out.append(next == 'n' ? '\n' : next == 'r' ? '\r' : next == 't' ? '\t' : next);
        }
        return null;
    }

    private static long number(String line, String key, long missing) {
        String needle = "\"" + key + "\":";
        int at = line.indexOf(needle);
        if (at < 0) return missing;
        int from = at + needle.length(), end = from;
        while (end < line.length() && line.charAt(end) != ',' && line.charAt(end) != '}') end++;
        try { return Long.parseLong(line.substring(from, end)); }
        catch (NumberFormatException invalid) { return missing; }
    }

    private static boolean bool(String line, String key) {
        String needle = "\"" + key + "\":";
        int at = line.indexOf(needle);
        return at >= 0 && line.startsWith("true", at + needle.length());
    }

    // ------------------------------------------------------------------ 数据结构

    /** 一行日志。字段全部 final：跨线程交给 writer 后不再被改，也就不需要防御性拷贝。 */
    static final class Row {
        final long ts;
        final String dir;
        final int ctrl;
        final String name;
        final String payloadHex;
        final boolean crcOk;
        final long rttMs;
        final int len;
        final boolean redacted;
        final String sessionId;

        Row(long ts, String dir, int ctrl, String name, String payloadHex, boolean crcOk, long rttMs,
                int len, boolean redacted, String sessionId) {
            this.ts = ts; this.dir = dir; this.ctrl = ctrl; this.name = name;
            this.payloadHex = payloadHex; this.crcOk = crcOk; this.rttMs = rttMs;
            this.len = len; this.redacted = redacted; this.sessionId = sessionId;
        }
    }

    /** 导出头部的环境快照。没有它，Markdown 里的一串 hex 就脱离了"哪台车、什么链路"的上下文。 */
    static final class Env {
        final String appVersion;
        final long versionCode;
        final String vinMasked;
        final boolean connected;
        final int mtu;
        final int rssi;
        final long authMs;

        Env(String appVersion, long versionCode, String vinMasked, boolean connected, int mtu, int rssi,
                long authMs) {
            this.appVersion = appVersion == null || appVersion.isEmpty() ? "unknown" : appVersion;
            this.versionCode = versionCode;
            this.vinMasked = vinMasked == null || vinMasked.isEmpty() ? "未知" : vinMasked;
            this.connected = connected;
            this.mtu = mtu;
            this.rssi = rssi;
            this.authMs = authMs;
        }

        static Env unknown() { return new Env("unknown", 0, "未知", false, 0, 0, 0); }
    }

    // ------------------------------------------------------------------ writer

    /**
     * 唯一的磁盘线程。所有异常都吞掉并重试：日志写不进去最多是少一份证据，
     * 但让 IOException 冒到蓝牙回调线程会把整条调试链路拆掉。
     */
    private static final class Writer implements Runnable {
        private OutputStream out;
        private String day = "";
        private int part;
        private long size;
        private long pending;
        private long lastPrune;
        private long lastFlush;

        @Override public void run() {
            try { prune(true); } catch (Throwable ignored) { }
            while (true) {
                Object work;
                try { work = PENDING.poll(1, TimeUnit.SECONDS); }
                catch (InterruptedException stop) { close(); return; }
                try {
                    if (work == null) { flush(); prune(false); continue; }
                    if (work == CLEAR) { close(); deleteAll(); continue; }
                    if (work instanceof Row) {
                        write((Row) work);
                        if (pending >= 16) flush();
                    }
                } catch (Throwable ignored) { fail(); }
            }
        }

        private void write(Row row) throws IOException {
            String target = stamp(row.ts, "yyyyMMdd");
            if (!target.equals(day) || out == null) open(target, false);
            byte[] bytes = line(row).getBytes(StandardCharsets.UTF_8);
            if (bytes.length > ROW_LIMIT) { DROPPED.incrementAndGet(); return; }
            // 加不下这一行就换分片：这里必须显式告诉 open 是"满了"，否则它会因为最后一个分片
            // 还差几十字节没到 8MB 而把同一份文件重新打开，行数一多就变成每次写都重开流。
            if (size + bytes.length + 1 > FILE_BYTES) open(target, true);
            out.write(bytes);
            out.write('\n');
            size += bytes.length + 1L;
            pending++;
        }

        private void open(String target, boolean rotate) throws IOException {
            File root = root();
            if (root == null) throw new IOException("no_root");
            close();
            day = target;
            part = nextPart(root, target, rotate);
            File file = file(root, target, part);
            // 只允许写 bt-debug 的直接子文件：符号链接/目录同名都要拒绝，别让一次写日志落到私有目录外。
            if (!file.getCanonicalFile().getParentFile().equals(root.getCanonicalFile())) throw new IOException("unsafe");
            out = new BufferedOutputStream(new FileOutputStream(file, true), 8192);
            size = file.length();
            pending = 0;
        }

        /**
         * 选当天的分片号。分片数到上限时删掉当天最旧的一个再复用它的号——
         * 这样"一天最多 32MB"是硬上限，不会因为一直开着调试台把存储写满。
         */
        private int nextPart(File root, String target, boolean rotate) throws IOException {
            int highest = 0, lowest = Integer.MAX_VALUE, count = 0;
            long highestSize = 0;
            for (int i = 1; i <= PARTS_PER_DAY + 8; i++) {
                File candidate = file(root, target, i);
                if (!candidate.isFile()) continue;
                count++;
                lowest = Math.min(lowest, i);
                if (i > highest) { highest = i; highestSize = candidate.length(); }
            }
            if (highest == 0) return 1;
            // 当天最后一个分片没满、且不是"这一行塞不下"触发的换片 → 接着写同一个。
            if (!rotate && highestSize < FILE_BYTES) return highest;
            if (count < PARTS_PER_DAY) return highest + 1;
            delete(file(root, target, lowest));
            return lowest;
        }

        private void flush() {
            if (out == null || pending == 0) return;
            try { out.flush(); pending = 0; lastFlush = System.currentTimeMillis(); }
            catch (Throwable ignored) { fail(); }
        }

        private void close() {
            OutputStream previous = out;
            out = null;
            size = 0;
            pending = 0;
            if (previous == null) return;
            // flush 和 close 必须各自兜底：把两者写在一个 try 里时，flush 抛异常会跳过 close，
            // 于是 FD 泄漏、文件在 Windows 上再也删不掉、在 Android 上继续被写进已删除的 inode。
            try { previous.flush(); } catch (Throwable ignored) { }
            try { previous.close(); } catch (Throwable ignored) { }
        }

        private void fail() {
            // 出错就把流丢掉，下次写重建；不重试同一行（半行会让下一行拼成不可解析的大行）。
            try { if (out != null) out.close(); } catch (Throwable ignored) { }
            out = null;
            size = 0;
            pending = 0;
        }

        private void prune(boolean force) {
            long now = System.currentTimeMillis();
            if (!force && now - lastPrune < 60_000L) return;
            lastPrune = now;
            File root = root();
            if (root == null) return;
            String cutoff = stamp(now - KEEP_DAYS * 24L * 60 * 60 * 1000, "yyyyMMdd");
            List<File> all = files(root);
            long total = 0;
            for (File candidate : all) {
                int[] parsed = parseName(candidate.getName());
                if (parsed == null) continue;
                // yyyyMMdd 字符串比较等价于日期比较，不用做时区/闰年算术。
                if (String.format(Locale.ROOT, "%08d", parsed[0]).compareTo(cutoff) < 0) { delete(candidate); continue; }
                total += candidate.length();
            }
            for (File candidate : files(root)) { // 重新列一次：上面可能删过
                if (total <= TOTAL_BYTES) break;
                if (candidate.equals(currentFile())) continue; // 正在写的那个不删，否则会把刚写的行截掉
                total -= candidate.length();
                delete(candidate);
            }
        }

        private File currentFile() {
            File root = root();
            return root == null || day.isEmpty() ? null : file(root, day, part);
        }

        private void deleteAll() {
            // 必须自己先关流，不能指望调用方：Windows 上打开的文件删不掉（静默失败），
            // Linux/Android 上更糟——文件删了但流还在，后续写入全落进一个没有名字的 inode，
            // 表现为"点了清空，磁盘却一直涨，导出又永远是空的"。
            close();
            File root = root();
            if (root == null) return;
            for (File candidate : files(root)) delete(candidate);
            day = "";
            part = 0;
            size = 0;
            pending = 0;
        }

        private void delete(File file) {
            try {
                if (file.isFile() && !file.getCanonicalFile().getParentFile().equals(
                        root().getCanonicalFile())) return;
                file.delete();
            } catch (Throwable ignored) { /* 删不掉就留着，prune 下次还会试。 */ }
        }
    }
}
