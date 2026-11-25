package io.github.lswlc33.zeehowebnext;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 蓝牙调试台命令清单：opcode 语义、payload schema、字段表单、风险分级与默认等待时间都收在这张静态表里，
 * 界面与 {@link InductiveKeyManager#debugSend} 只读它，不再各自写一套 if 分支。
 *
 * <p>口径来自 {@code dashboard/docs/蓝牙协议总表.md} §5，25 条 ctrl 与 {@link InductiveKeyCodec}
 * 的常量一一对应（含 0xFD 周期上报）。
 *
 * <p>风险分级只对 17 条有明确语义的命令做了业务分级：SAFE=106/107/104/105/108，
 * CAUTION=114/118/120/124/127/101，DANGER=103/113/10/12/19/119。
 * 剩下的 8 条不是漏填：90/91/92/93 是认证族，重发会把本轮握手拉进未知分支，按 CAUTION 处理
 * （会改变连接状态但不动车）；24/25/126/0xFD 是车→App 的推送，只能看不能发，按 SAFE 处理。
 *
 * <p>119(ltk_bind) 归 DANGER 而不是 CAUTION：它写的是车端持久配对记录（四层配对里的第③层），
 * 与 19(写车机音效) 同属"写车端持久状态"，而 {@link Risk} 的注释把 DANGER 定义成"会动车"。
 * 这里选择与 19 对齐——两者都不可靠"再发一条"撤销，且都需要人工恢复（重配对/删记录），
 * 所以 Risk 的定义按"不可撤销地改变车端状态"理解，而不是字面"车轮会动"。
 *
 * <p>控制族应答码按"请求 opcode | 0x80"推（实测 119→F7、127→FF、114→F2、124→FC 全部吻合）；
 * 认证族 90/92 例外，车端用独立的 91/93，不满足该位运算，所以显式传值。
 *
 * <p>expectAck=0 表示这条命令没有已验证的应答形态：104/105/108/101 在 DecoderData 里没有对应项，
 * 24/25/126/0xFD 本来就是车→App 的推送。给它们等应答只会白等到硬超时，进而拆掉已认证的链路。
 */
final class BtDebugCommands {
    private BtDebugCommands() { }

    /** 风险分级只描述"发出去会动到什么"，不是协议字段。 */
    enum Risk {
        /** 只影响显示/查询，车不会动。 */
        SAFE,
        /** 会改变车辆或本机连接状态，但不会直接动车。 */
        CAUTION,
        /** 会动车：锁车、充电电流、远程车控、刷车机文件。界面必须先把 warning 原样呈给用户确认。 */
        DANGER
    }

    /** 字段的 wire 形态；只覆盖 25 条命令实际用到的四种。 */
    enum FieldType {
        /** proto3 varint（uint32/int32，非负）：0 按 proto3 默认值省略。 */
        NUMBER,
        /** proto3 bool：不勾就是默认值 false，省略。 */
        BOOL,
        /** proto3 bytes：表单填十六进制。 */
        BYTES,
        /** proto3 string：表单填原文，按 UTF-8 编码。 */
        TEXT
    }

    /**
     * 一条命令的可填字段。**字段号与类型逐条取自 {@code Meter.proto}**（{@code _work/zeeho-rev/
     * jadx-res/resources/Meter.proto}），不是按名字猜的；{@code label} 是给用户看的取值域说明。
     *
     * <p>为什么要表单：调试台原来只给一个空白十六进制框，25 条命令里只有 3 条有预填字节，
     * 等于要求用户自己手算 protobuf 的 tag/varint。字段表单按同一份 proto 生成字节，
     * 用户只需要填业务值。
     */
    static final class PayloadField {
        final int number;
        final String name;
        final String label;
        final FieldType type;
        /** 表单初值：数字/布尔用工整的 "0"/"1"，BYTES/TEXT 为空串。 */
        final String initial;
        /** NUMBER 的取值域（表单侧校验，只收仓库里有依据的范围）。 */
        final long min, max;

        private PayloadField(int number, String name, String label, FieldType type, String initial,
                long min, long max) {
            this.number = number;
            this.name = name;
            this.label = label;
            this.type = type;
            this.initial = initial;
            this.min = min;
            this.max = max;
        }

        @Override public String toString() { return number + ":" + name; }
    }

    /** 一条调试命令。字段不可变，全局共享，界面可安全跨线程持有。 */
    static final class Command {
        final int opcode;
        final String name;
        final String label;
        final String payloadSchema;
        final Risk risk;
        /** 期望的应答 ctrl；0 表示不等应答（只等写完成）。 */
        final int expectAck;
        /** 默认等待毫秒；push/不等应答的项为 0。 */
        final int defaultTimeout;
        /** 车→App 的推送/应答码不能发，界面只展示、不发按钮。 */
        final boolean sendable;
        /** 只有 DANGER 非空，必须写清真实风险，不能改写成客气话。 */
        final String warning;
        /** 可填字段；空列表 = 没有已证 schema（推送帧），界面只显示原始十六进制框。 */
        final List<PayloadField> fields;
        /** 快捷预设：每行 {按钮文案, 字段赋值}，赋值形如 {@code 1=1;3=2}。 */
        final String[][] presets;
        /**
         * payload 的取值域闸门；null 表示没有已验证的取值域，不做内容级检查。
         *
         * <p>为什么需要这个：车速闸门只能证明"车没在动"，证明不了"payload 合理"。
         * 113 充电设置恰好在车必然静止（正在充电）的场景下最危险，速度闸门在那时恒放行，
         * 所以它必须有自己的内容检查，否则最危险的命令在最危险的场景里等于没有护栏。
         */
        final PayloadRule payloadRule;

        private Command(int opcode, String name, String label, String payloadSchema, Risk risk,
                int expectAck, int defaultTimeout, boolean sendable, String warning,
                List<PayloadField> fields, String[][] presets, PayloadRule payloadRule) {
            this.opcode = opcode;
            this.name = name;
            this.label = label;
            this.payloadSchema = payloadSchema;
            this.risk = risk;
            this.expectAck = expectAck;
            this.defaultTimeout = defaultTimeout;
            this.sendable = sendable;
            this.warning = warning;
            this.fields = fields;
            this.presets = presets;
            this.payloadRule = payloadRule;
        }

        /** 返回 null 表示通过，否则返回给用户/日志看的拒绝码。 */
        String checkPayload(byte[] payload) {
            return payloadRule == null ? null : payloadRule.check(payload);
        }

        @Override public String toString() { return name + "(" + opcode + ")"; }
    }

    /**
     * payload 内容级闸门。只用仓库里能拿出证据的约束，不凭直觉编数字：
     * 没有 schema 的命令一律返回 null（交给车速闸门与人工确认），不假装校验过。
     */
    interface PayloadRule {
        String check(byte[] payload);

        /** 空载荷：proto3 全默认消息。很多命令的"关/无"就是这个形态，不该被内容规则拒掉。 */
        static boolean empty(byte[] payload) { return payload == null || payload.length == 0; }

        /** 读单字节 varint（proto3 里 0-6 这类小枚举都编成 1 字节）；超范围返回 -1。 */
        static long singleVarint(byte[] payload, int field) {
            int tag = (field << 3); // wire type 0
            if (payload.length < 2 || (payload[0] & 255) != tag) return -1;
            int value = payload[1] & 255;
            // 只接受单字节 varint：0-127。更大值需要 continuation bit，而这里没有合法业务值超过 6。
            return value < 128 ? value : -1;
        }
    }

    // ------------------------------------------------------------------
    // 字段构造器：类型与取值范围都跟着 proto 走
    // ------------------------------------------------------------------

    private static PayloadField number(int number, String name, String label) {
        return number(number, name, label, 0);
    }

    private static PayloadField number(int number, String name, String label, int initial) {
        // 调试台只编码到 int 上限：真实业务码（0x10000036 等）都在 2^31 以内，
        // 更长的 uint32 需要 5 字节 varint，这里不提供、也不假装支持。
        return new PayloadField(number, name, label, FieldType.NUMBER, String.valueOf(initial), 0, Integer.MAX_VALUE);
    }

    private static PayloadField range(int number, String name, String label, int min, int max) {
        // 初值取 min 而不是固定 0：广播类型/ble_type 的合法域是 1..2，初值 0 一打开就报越界，
        // 用户还没动就被判"参数不合法"。若 min=0 则与 proto3 默认值重合、编码时省略。
        return range(number, name, label, min, max, min);
    }

    /** 显式初值：用来保住历史上那 3 条命令的预填字节（120=HID、124=开、114=开）。 */
    private static PayloadField range(int number, String name, String label, int min, int max, int initial) {
        if (initial < min || initial > max) throw new IllegalStateException("field initial out of range " + name);
        return new PayloadField(number, name, label, FieldType.NUMBER, String.valueOf(initial), min, max);
    }

    private static PayloadField flag(int number, String name, String label, boolean initial) {
        return new PayloadField(number, name, label, FieldType.BOOL, initial ? "1" : "0", 0, 1);
    }

    private static PayloadField bytes(int number, String name, String label) {
        return new PayloadField(number, name, label, FieldType.BYTES, "", 0, 0);
    }

    private static PayloadField text(int number, String name, String label) {
        return new PayloadField(number, name, label, FieldType.TEXT, "", 0, 0);
    }

    private static List<PayloadField> fields(PayloadField... values) {
        return Collections.unmodifiableList(Arrays.asList(values));
    }

    private static String[][] presets(String[]... values) {
        return values.length == 0 ? new String[0][] : values;
    }

    private static String[] preset(String label, String assignments) {
        return new String[]{label, assignments};
    }

    // ------------------------------------------------------------------
    // 编码：表单值 -> protobuf 字节
    // ------------------------------------------------------------------

    /**
     * 把表单值按 proto3 规则编码成 payload。与手写字节等价，但只对填了非默认值的字段编码：
     * number=0 / bool=false / 空 bytes·text 一律省略（proto3 默认值本来就不上线）。
     *
     * <p>失败抛 {@link IllegalArgumentException}，message 是 {@code 字段名:原因}，界面直接展示。
     * 这里不做业务取值域判断（那是 {@link Command#payloadRule} 的事），只保证字节形态合法。
     */
    static byte[] encode(List<PayloadField> fields, String[] values) {
        byte[] body = new byte[0];
        for (int index = 0; index < fields.size(); index++) {
            PayloadField field = fields.get(index);
            String text = values == null || index >= values.length || values[index] == null
                ? "" : values[index].trim();
            byte[] encoded = encode(field, text);
            if (encoded != null) body = InductiveKeyCodec.join(body, encoded);
        }
        return body;
    }

    /** 单个字段；返回 null = 该字段取默认值、不编码（不是失败）。 */
    private static byte[] encode(PayloadField field, String text) {
        switch (field.type) {
            case BOOL:
                if (text.isEmpty() || "0".equals(text)) return null;
                if (!"1".equals(text)) throw invalid(field, "bool_value");
                return InductiveKeyCodec.intField(field.number, 1);
            case NUMBER: {
                if (text.isEmpty()) return null;
                long value;
                try { value = Long.parseLong(text); }
                catch (NumberFormatException bad) { throw invalid(field, "number_format"); }
                if (value < field.min || value > field.max) throw invalid(field, "number_range");
                // 负数在 proto3 里要 10 字节符号扩展，25 条命令没有一个需要；直接拒绝而不是悄悄编错。
                if (value == 0) return null;
                return InductiveKeyCodec.intField(field.number, (int) value);
            }
            case BYTES: {
                String clean = text.replace(" ", "").replace("\n", "");
                if (clean.isEmpty()) return null;
                if ((clean.length() & 1) != 0) throw invalid(field, "bytes_odd");
                byte[] raw;
                try { raw = InductiveKeyCodec.hex(clean, InductiveKeyCodec.MAX_PAYLOAD); }
                catch (IllegalArgumentException bad) { throw invalid(field, "bytes_format"); }
                return InductiveKeyCodec.bytesField(field.number, raw);
            }
            case TEXT:
            default:
                if (text.isEmpty()) return null;
                return InductiveKeyCodec.bytesField(field.number, text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static IllegalArgumentException invalid(PayloadField field, String reason) {
        return new IllegalArgumentException(field.name + ":" + reason);
    }

    // ------------------------------------------------------------------
    // 命令表
    // ------------------------------------------------------------------

    private static Command send(int opcode, String name, String label, String schema, Risk risk,
            int expectAck, int defaultTimeout, String warning, List<PayloadField> fields,
            String[][] presets) {
        return send(opcode, name, label, schema, risk, expectAck, defaultTimeout, warning, fields, presets, null);
    }

    private static Command send(int opcode, String name, String label, String schema, Risk risk,
            int expectAck, int defaultTimeout, String warning, List<PayloadField> fields,
            String[][] presets, PayloadRule payloadRule) {
        return new Command(opcode, name, label, schema, risk, expectAck, defaultTimeout, true, warning,
            fields, presets, payloadRule);
    }

    /** 车→App 的推送/应答：RISK 一律 SAFE，只展示。 */
    private static Command receive(int opcode, String name, String label, String schema) {
        return new Command(opcode, name, label, schema, Risk.SAFE, 0, 0, false, null,
            Collections.<PayloadField>emptyList(), new String[0][], null);
    }

    /** 控制族应答码 = opcode | 0x80；认证族不适用，调用处显式传值。 */
    private static int ack(int opcode) { return opcode | 0x80; }

    /** 整车锁/开锁的常用组合（103 的 LockType=1 整车锁）。 */
    private static final String[][] LOCK_PRESETS = presets(
        preset("整车锁 · 锁车", "1=1;2=2"),
        preset("整车锁 · 开锁", "1=1;2=1"),
        preset("坐垫锁 · 开锁", "1=2;2=1"),
        preset("储物箱 · 开锁", "1=4;2=1"));

    /** 107 的转向灯组合：LightType 1=右开 2=右关 3=左开 4=左关。 */
    // LightType 只定义了转向灯（1右开/2右关/3左开/4左关），近光/远光是推断。
    // 所以"关"用 2（与转向灯的"关"同号猜测），**不用 0**：0 是 proto3 默认值、不编码，
    // 只点这一个字段就会得到空包，被 checkNotEmpty 拒掉——旧版这里写 `2=0` 正是"点了没反应"的来源之一。
    private static final String[][] LIGHT_PRESETS = presets(
        preset("右转向 · 开", "4=1"),
        preset("右转向 · 关", "4=2"),
        preset("左转向 · 开", "5=3"),
        preset("左转向 · 关", "5=4"),
        preset("近光 · 试探开(1)", "2=1"),
        preset("近光 · 试探关(2)", "2=2"),
        preset("远光 · 试探开(1)", "3=1"),
        preset("远光 · 试探关(2)", "3=2"));

    /** ChargeSetting.charge_power 的 0-6 档；0 是 proto3 默认值，表单里等同空载荷。 */
    private static final String[][] CHARGE_PRESETS = presets(
        preset("关闭（0）", "1=0"),
        preset("350（1）", "1=1"),
        preset("450（2）", "1=2"),
        preset("550（3）", "1=3"),
        preset("650（4）", "1=4"),
        preset("750（5）", "1=5"),
        preset("1900（6）", "1=6"));

    private static final String[][] FIND_CAR_PRESETS = presets(
        preset("只鸣笛", "3=1"),
        preset("只双闪", "2=1"),
        preset("全部打开", "1=1;2=1;3=1"),
        preset("全部关闭", ""));

    private static final String[][] VIRTUAL_PRESETS = presets(
        preset("开启（虚拟仪表）", "1=1"),
        preset("关闭", "1=0"));

    private static final String[][] BROADCAST_PRESETS = presets(
        preset("普通广播（1）", "1=1"),
        preset("HID 广播（2）", "1=2"));

    private static final String[][] PERIOD_PRESETS = presets(
        preset("开启（1）", "1=1"),
        preset("关闭（0）", "1=0"));

    /**
     * 113 ChargeSetting.charge_power 的取值域。
     *
     * <p>依据：{@code Meter.proto} 的 {@code ChargeSetting} 只有 {@code uint32 charge_power = 1}
     * 加一个 {@code ChargeingType} 枚举 {@code power_none=0 / power_350=1 / power_450=2 /
     * power_550=3 / power_650=4 / power_750=5 / power_1900=6}（{@code _work/zeeho-rev/jadx-res/
     * resources/Meter.proto:188-200}）。枚举的 0-6 就是这套协议里出现过的全部档位。
     *
     * <p>表单初值固定为 0（=power_none，空载荷），不替用户预选档位：档位对应真实电流，
     * 默认选一个等于替他决定充电功率。
     */
    private static String checkChargePower(byte[] payload) {
        if (PayloadRule.empty(payload)) return null;
        long power = PayloadRule.singleVarint(payload, 1);
        if (power < 0) return "charge_power_format";
        // 只放行枚举里声明过的 0-6。更大的值没有 schema 依据，不能拿"也许是别的固件档位"当理由放过去。
        if (power > 6) return "charge_power_range";
        return null;
    }

    /**
     * 119 LTKBindDevice.device_id 的形状约束：必须是 field1 的 8 字节 bytes。
     *
     * <p>依据：proto 注释「16 位 hex 转 byte，共 8 字节」（{@code Meter.proto:214-217}），
     * 且 Manager 自己的正式配对路径就是 {@code hex(identity, 8)}（InductiveKeyManager.java:579-581）。
     * 调试台允许手填任意 hex，所以这里必须把"恰好 8 字节"钉死——写错长度对车端是畸形消息，
     * 而写对长度但写错值会占掉一个配对槽位，两者都不该靠运气。
     */
    private static String checkBindDeviceId(byte[] payload) {
        if (PayloadRule.empty(payload)) return "bind_device_id_required";
        // tag = (1 << 3) | 2 = 0x0a，紧跟一个长度字节 8，然后 8 字节内容：总长必须恰好 10。
        if (payload.length != 10) return "bind_device_id_size";
        if ((payload[0] & 255) != 0x0a || (payload[1] & 255) != 8) return "bind_device_id_shape";
        return null;
    }

    /**
     * 118 DrivingMode.driving_mode 的取值约束。
     *
     * <p>为什么必须有这道：proto3 里**空载荷就是 driving_mode=0**，不是"不改"。
     * 2026-11-13 实机就是这样发出了一条 `driving_mode=0`（风险分 CAUTION，界面只做了常规确认）。
     * 0 在现有实现口径里是"助力推行"，等于用户什么都没填却切了一档。
     *
     * <p>取值域：proto 没有枚举，这里只拦"空载荷"与明显越界的值（{@code > 3}），
     * 1/2/3 具体对应哪档**未实测**，不替用户映射，也不假装校验过。
     */
    private static String checkDrivingMode(byte[] payload) {
        if (PayloadRule.empty(payload)) return "driving_mode_required";
        long mode = PayloadRule.singleVarint(payload, 1);
        if (mode < 0) return "driving_mode_format";
        if (mode > 3) return "driving_mode_range";
        return null;
    }

    /**
     * "这条命令的空载荷不是合法操作"这一类命令的统一闸门。
     *
     * <p>为什么需要它：{@code encode()} 对值为 0 的字段**不编码**（proto3 默认值省略），
     * 而 {@code range()} 的初值取的是 {@code min}。于是"只把某一个字段改成 0"就得到**空载荷**。
     * 对 106/107/103 这类命令，空包不是"全部关闭"，而是"什么都没说"：
     * <ul>
     *   <li>106 find_car：三个 bool 全 0 → 空包，车不知道该闪哪个；</li>
     *   <li>107 light_control：只想关近光就是 {@code 2=0} → 空包，整帧等于没发；</li>
     *   <li>103 lock_control：{@code state=0} 是 UNUSE2（未使用），空包同样是"不执行"。</li>
     * </ul>
     * 用户看到的是"点了没反应"，但真实原因是**根本没发出任何字段**。
     * 所以这里如实拒绝并告诉他"至少填一个非零字段"，而不是静默发一个空消息。
     *
     * <p>刻意**不**做成全局规则：114 的"关闭"（{@code 1=0}）和 124 的"关闭"（空消息）
     * 在协议里就是合法的空载荷（11-06/11-13 都有实捕），一刀切会打断那两条正常路径。
     */
    private static String checkNotEmpty(byte[] payload) {
        return PayloadRule.empty(payload) ? "payload_all_default" : null;
    }

    /**
     * 危险命令在发送前必须能证明车没在动，而车速只有 F3(DashResult) 会给（FD 的 speedKph 一直
     * 是 field_unverified）。所以这里不是"顺手加个提示"，而是调试台真正的前置条件：
     * 没开仪表数据就发不了 DANGER 命令。
     */
    private static final List<Command> ALL = Collections.unmodifiableList(Arrays.asList(
        send(InductiveKeyCodec.OPERATE_4G, "operate_4g", "4G 远程车控透传",
            "Operate4g{command,body,msg_id}", Risk.DANGER, ack(InductiveKeyCodec.OPERATE_4G), 10_000,
            "payload 里的 command 是云端 32 位业务码（如 UNLOCK_VCU=0x10000036），车会原样执行："
                + "发错一个码就是一次未预期的远程车控，而且发出去收不回。",
            fields(
                number(1, "command", "云端 32 位业务码，如 0x10000036 = 268435510"),
                number(2, "body", "指令内容（数值体）"),
                number(3, "msg_id", "指令唯一标识，一般填当前秒级时间戳")),
            // msg_id 用现在的 epoch 秒；command 留空=默认值不编码，body 同理。
            presets(preset("填入当前时间戳", "3=@now"))),
        send(InductiveKeyCodec.OPERATE_4G_COMPLEX, "operate_4g_complex", "4G 远程车控透传（字符串体）",
            "Operate4gComplex{command,msg_id,body}", Risk.DANGER,
            ack(InductiveKeyCodec.OPERATE_4G_COMPLEX), 10_000,
            "同 operate_4g，但 body 是直接进车端执行链的字符串；命令与 body 的配对关系没有实车验证，"
                + "误发的后果无法预判。",
            fields(
                number(1, "command", "云端 32 位业务码"),
                number(2, "msg_id", "指令唯一标识，一般填当前秒级时间戳"),
                text(3, "body", "指令内容（字符串原文）")),
            presets(preset("填入当前时间戳", "2=@now"))),
        send(InductiveKeyCodec.SEND_SOUND_FILE, "send_sound_file", "向车机下发音效文件",
            "SendSoundFile{file_size,number,body}", Risk.DANGER, ack(InductiveKeyCodec.SEND_SOUND_FILE), 15_000,
            "会写车机存储里的音效：写坏或写一半会让车机提示音/报警音异常，而大包的分片方式从未实捕验证。",
            fields(
                number(1, "file_size", "文件字节数（本调试台不分片，只发单帧）"),
                number(2, "number", "音效编号，对应车机音效矩阵"),
                bytes(3, "body", "文件内容，十六进制")),
            // file_size 必须等于 body 实际字节数，让用户数 hex 字符不现实。
            presets(preset("按 body 回填 file_size", "1=@bytes:3"))),
        receive(InductiveKeyCodec.RSSI_RESULT, "ble_rssi_result", "BLE RSSI 上报（车→App）",
            "BleRssiResult{ble1_rssi,ble2_rssi}"),
        receive(InductiveKeyCodec.MMI_RSSI_RESULT, "ble_mmi_rssi_result", "MMI RSSI 上报（车→App，无 schema）",
            "(no_schema)"),
        // 认证族：重发 90/92 会把车端握手拉到未知分支，虽然不动车，但会踢掉本轮认证。
        send(InductiveKeyCodec.AUTH, "auth_package", "应用层认证包", "AuthPackage{Info}", Risk.CAUTION,
            InductiveKeyCodec.CHALLENGE, 10_000, null,
            fields(bytes(1, "Info", "认证包字节；只能重放真实物料，不要手编")),
            presets()),
        receive(InductiveKeyCodec.CHALLENGE, "tbox_num", "车端随机数（车→App）", "TboxRandomNum{codec}"),
        send(InductiveKeyCodec.RESPONSE, "random_num", "随机数应答", "RandomNum{sn}", Risk.CAUTION,
            InductiveKeyCodec.AUTH_RESULT, 10_000, null,
            fields(text(1, "sn", "解密后的随机数字符串")),
            presets()),
        receive(InductiveKeyCodec.AUTH_RESULT, "tbox_auth_result", "认证结果（车→App）", "TboxAuthResult{result}"),
        // Theme 只有静态注释绑定 101，DecoderData 里没有对应项，发完没有回执可等。
        send(InductiveKeyCodec.THEME, "theme", "主题切换", "Theme{themes}", Risk.CAUTION, 0, 3_000, null,
            fields(number(1, "themes", "主题编号；proto 没有枚举，取值域未实测")),
            presets()),
        send(InductiveKeyCodec.LOCK, "lock_control", "锁车/开锁车控", "Lock{type,state}", Risk.DANGER,
            ack(InductiveKeyCodec.LOCK), 8_000,
            "这条会真的锁车或开锁（LockType 0-6），payload 组合从未实车验证：骑行中误发可能直接锁住车轮，"
                + "人不在车旁误发会让车处于非预期的锁止状态。"
                // 这套 state 编码与 BlePeriodResult.HeadLockState（0开/1锁/2pending）方向相反，
                // 用户凭直觉填 1 想锁车、实际发的是 UNLOCKED。图例必须写在这里，界面才好原文展示。
                + "\n\n注意：LockState 取值 1=UNLOCKED（开锁）、2=LOCKED（锁车）、0=未使用。"
                + "这里的 1 是「开」不是「锁」，和实时页 headLockState 的 1=已锁方向相反，不要按那边记。"
                + "\nLockType：1=整车锁 2=坐垫锁 3=双撑锁 4=储物箱 5=边箱 6=尾箱 0=未使用。",
            fields(
                range(1, "type", "1整车锁 2坐垫锁 3双撑锁 4储物箱 5边箱 6尾箱", 0, 6),
                range(2, "state", "1=开锁 2=锁车 0=未使用（方向与实时页相反）", 0, 2)),
            LOCK_PRESETS, BtDebugCommands::checkNotEmpty),
        // 104/105/108 在 DecoderData 里没有 decoder 项：不是"没有应答"，是应答形态完全未知。
        // 104 从 SAFE 升 CAUTION：它写的是持久化的「最高限速」（proto 注释 60-120），会改变车辆行为，
        // 不属于 SAFE 定义的「只影响显示/查询，车不会动」。不升 DANGER 是因为它可撤销（再发正确值即恢复）、
        // 不直接锁车或切断动力。发完没有回执，无法确认是否生效。
        send(InductiveKeyCodec.PREFERENCE, "preference", "偏好设置（限速上限）",
            "Preference{maximum_speed_limit}", Risk.CAUTION, 0, 3_000,
            "写的是车辆持久化的最高限速（proto 注释 60-120，代码不替你校验范围）。"
                + "非法值可能让车进入非预期的限速状态，且这条没有回执，发完无法确认是否生效。",
            fields(number(1, "maximum_speed_limit", "最高限速；proto 注释写 60-120，本表不代校验")),
            presets()),
        send(InductiveKeyCodec.DISPLAY_UNITS, "display_units", "显示单位与语言",
            "Display{distance,temperature,time,language_type}", Risk.SAFE, 0, 3_000, null,
            fields(
                range(1, "distance", "0不使用 1千米 2英里", 0, 2),
                range(2, "temperature", "0不使用 1摄氏度 2华氏度", 0, 2),
                range(3, "time", "0不使用 1十二小时制 2二十四小时制", 0, 2),
                range(4, "language_type", "0不使用 1中文 2英文", 0, 2)),
            presets(
                preset("公制 · 中文", "1=1;2=1;3=2;4=1"),
                preset("英制 · 英文", "1=2;2=2;3=1;4=2"))),
        send(InductiveKeyCodec.FIND_CAR, "find_car", "找车闪灯鸣笛",
            "FindCar{headlight,doubleflash,loudspeaker}", Risk.SAFE, ack(InductiveKeyCodec.FIND_CAR), 6_000, null,
            fields(
                flag(1, "headlight_status", "大灯", false),
                flag(2, "doubleflash_status", "双闪", false),
                flag(3, "loudspeaker_status", "鸣笛", false)),
            FIND_CAR_PRESETS, BtDebugCommands::checkNotEmpty),
        send(InductiveKeyCodec.LIGHT, "light_control", "灯光控制",
            "LightControl{lowBeamLamp,highBeamLamp,rightBlinkerStatus,leftBlinkerStatus}", Risk.SAFE,
            ack(InductiveKeyCodec.LIGHT), 6_000,
            // LightType 枚举（proto:158-164）只定义了**转向灯**的四个值：1右开 2右关 3左开 4左关。
            // 近光/远光用同一套数字纯属推断，没有 schema 或实车依据 —— 所以不给"1=开 2=关"的假图例，
            // 只写"取值语义未证"，并把预设改成用 1/2（与转向灯同一套猜测），不再用 0（0=不编码=什么都不做）。
            "近光/远光的取值语义**未验证**：proto 的 LightType 只定义了转向灯的 1右开/2右关/3左开/4左关，"
                + "套到近光/远光是推断。转向灯四条是安全的；近光/远光四条只能算探测，发完请自己看车。"
                + "\n\n注意：填 0 等于\"不编码\"，整帧可能变成空包 —— 那会被内容闸门拒绝。",
            fields(
                range(2, "lowBeamLamp", "近光灯；取值语义未证（试探用 1=开 2=关）", 0, 4),
                range(3, "highBeamLamp", "远光灯；取值语义未证（试探用 1=开 2=关）", 0, 4),
                range(4, "rightBlinkerStatus", "右转向；LightType 1开 2关", 0, 4),
                range(5, "leftBlinkerStatus", "左转向；LightType 3开 4关", 0, 4)),
            LIGHT_PRESETS, BtDebugCommands::checkNotEmpty),
        send(InductiveKeyCodec.KEEP_AUTH, "keep_auth", "保活心跳", "Heartbeat{ping}", Risk.SAFE, 0, 3_000, null,
            fields(number(1, "ping", "Heartbeat 与 108 的映射未证，取值域未知")),
            presets()),
        send(InductiveKeyCodec.CHARGE_OPT, "charge_opt", "充电电流设置", "ChargeSetting{charge_power}", Risk.DANGER,
            ack(InductiveKeyCodec.CHARGE_OPT), 8_000,
            "直接改充电电流/功率：与充电桩、电池的实际能力不匹配时会过流发热，损伤电池或充电器，"
                + "充电过程中误发尤其危险。",
            // 初值固定 power_none=0（空载荷），不替用户预选档位：档位对应真实电流。
            fields(range(1, "charge_power", "0关 1=350 2=450 3=550 4=650 5=750 6=1900", 0, 6)),
            CHARGE_PRESETS,
            BtDebugCommands::checkChargePower),
        send(InductiveKeyCodec.VIRTUAL, "open_virtual", "孪生仪表开关", "HandlerStatus{control_on,deviceType}",
            Risk.CAUTION, InductiveKeyCodec.HANDLER_STATUS, 6_000, null,
            fields(
                // 初值 1 与 Manager.startDash 实发字节 0801 一致（deviceType=0 是 proto3 默认值被省略）。
                flag(1, "control_on", "开启孪生仪表", true),
                range(2, "deviceType", "0手机虚拟仪表 1运动相机", 0, 1)),
            VIRTUAL_PRESETS),
        receive(InductiveKeyCodec.PERIOD_RESULT, "ble_period_info", "周期上报推送（车→App）",
            "BlePeriodResult{headLock,soc,soe,range,voltage,temp,soh,fireVoltage}"),
        // F6 是车→App 的 **0.6 Hz 周期流**，不是 118 的一次性应答（2026-11-13 实机更正）：
        // 118 之后 13 条 F6 跨 20.3 s、周期 1.666 s，与 FD 同频不同相。
        // 所以这里登记成 receive（sendable=false，发不出去），118 本身改成"发完不等应答"。
        // 若仍给 118 设 expectAck=246，首条 F6 会占住单飞应答槽、后 12 条被当 unexpected_frame，
        // 而 name() 按 expectAck 反查会把这 13 条**全部**叫 ack:change_mode —— 全是假信息。
        receive(InductiveKeyCodec.RIDE_MODE, "ride_mode", "骑行模式周期上报（车→App）",
            "DrivingMode{driving_mode}"),
        // 118 发完只等 GATT 写完成（expectAck=0）：车端确认走的是 F6 流本身，没有独立应答码。
        // 空载荷 = driving_mode 0，不是"不改"，所以必须过 checkDrivingMode 内容闸门。
        // 字段初值给 1 而不是 0：0 会被闸门拒掉，留着就等于"一打开弹框点发送必失败"。
        // 1/2/3 到具体档位的映射属实现口径（不是协议恢复），label 里已写明，不另加预设。
        send(InductiveKeyCodec.CHANGE_MODE, "change_mode", "骑行模式切换", "DrivingMode{driving_mode}",
            Risk.CAUTION, 0, 6_000, null,
            fields(number(1, "driving_mode",
                "骑行模式编号；proto 没有枚举，取值域未实测。空载荷=0 会被拒（0 不是\"不改\"）", 1)),
            presets(), BtDebugCommands::checkDrivingMode),
        // 119 与 19(send_sound_file) 同类：写的是车端持久状态（第③层配对记录），不是"改改显示"。
        // 之所以升到 DANGER：车端配对记录有数量上限，写进去一条错的会占掉一个槽位，
        // 而云端 airLock/save 的 uniqueIdentify 与这里发的 8 字节必须一致（蓝牙协议总表.md:472），
        // 不一致就要重走配对或去车机删除记录才能恢复——需要人工介入，不能算 CAUTION。
        send(InductiveKeyCodec.BIND, "ltk_bind", "设备绑定（写 8 字节 device_id）", "LTKBindDevice{device_id}",
            Risk.DANGER, InductiveKeyCodec.BIND_ACK, 8_000,
            "会把 payload 里的 8 字节当成这台手机的绑定标识写进车端配对记录，且必须与云端 uniqueIdentify 一致；"
                + "写成别的值会让本机对不上已有登记，要重走完整配对或去车机「配对设备管理」删记录才能恢复，"
                + "而车端配对槽位有数量上限。F7 只代表车收到了，不代表持久登记成功。",
            // 不预填本机标识：调试台与导出日志都刻意不展示它（见 Manager.debugRedacted）。
            fields(bytes(1, "device_id", "恰好 8 字节；必须与云端 uniqueIdentify 一致")),
            presets(),
            BtDebugCommands::checkBindDeviceId),
        send(InductiveKeyCodec.BROADCAST, "change_broadcast_type", "广播类型切换（普通/HID）",
            "ChangeBroadcastType{broadcast_type}", Risk.CAUTION, InductiveKeyCodec.BROADCAST_ACK, 6_000, null,
            // 初值 2 = HID，与旧版预填 "0802" 及 Manager.afterBind 的 intField(1, 2) 一致。
            fields(range(1, "broadcast_type", "1普通广播 2HID广播", 1, 2, 2)),
            BROADCAST_PRESETS),
        send(InductiveKeyCodec.PERIOD, "open_period_report", "周期上报开关", "OpenBlePeriodReport{prop_cyc_report}",
            Risk.CAUTION, InductiveKeyCodec.PERIOD_ACK, 6_000, null,
            // 初值 1 = 开，与旧版预填 "0801" 及 Manager.startTelemetry 一致；关就填 0。
            fields(range(1, "prop_cyc_report", "0关 1开", 0, 1, 1)),
            PERIOD_PRESETS),
        receive(InductiveKeyCodec.NFC_WRITE, "nfc_write_result", "NFC 写入结果（车→App）", "(no_schema)"),
        send(InductiveKeyCodec.PAIR_QUERY, "query_pair_status", "配对状态查询", "QueryPairStatus{ble_type,device_id}",
            Risk.CAUTION, InductiveKeyCodec.PAIR_QUERY_ACK, 6_000, null,
            fields(
                range(1, "ble_type", "1=BLE1 2=BLE2", 1, 2),
                bytes(2, "device_id", "8 字节手机标识；调试台不展示本机值")),
            presets())
    ));

    static List<Command> all() { return ALL; }

    /** 按风险取子集，给界面分组用；每次返回新的只读列表，调用方改不动清单表。 */
    static List<Command> byRisk(Risk risk) {
        List<Command> out = new ArrayList<>();
        if (risk == null) return Collections.unmodifiableList(out);
        for (Command command : ALL) if (command.risk == risk) out.add(command);
        return Collections.unmodifiableList(out);
    }

    /** 精确查 opcode；未收录的自定义探测码返回 null，由调用方按"未知风险"处理。 */
    static Command find(int opcode) {
        for (Command command : ALL) if (command.opcode == opcode) return command;
        return null;
    }

    /** 帧名：先按请求侧 opcode 查，再按应答码反查（"ack:find_car"），最后退化到 ctrl_0x..。 */
    static String name(int ctrl) {
        Command direct = find(ctrl);
        if (direct != null) return direct.name;
        if (ctrl != 0) for (Command command : ALL) {
            if (command.expectAck == ctrl) return "ack:" + command.name;
        }
        // F3 DashResult 是最常见的入站帧（约 6 Hz），但它是纯推送、不属于 25 条命令表；
        // 不单独给它名字的话，调试窗口里一屏都会是 ctrl_0xf3。
        if (ctrl == InductiveKeyCodec.DASH_RESULT) return "dash_result";
        String hex = Integer.toHexString(ctrl & 255);
        return "ctrl_0x" + (hex.length() < 2 ? "0" : "") + hex;
    }

    /**
     * 整张命令表给网页调试台用：与 {@link #all()} 同一份数据，序列化成 JSON。
     *
     * <p>为什么给网页：安卓原来的调试台是手搭的原生 View，iOS 走的是网页（ios-vehicle-tools.js）。
     * 两端各维护一套 UI 必然漂移，现在改成两端共用同一个网页调试台，这份投影就是唯一数据源。
     * 字段名与 iOS 端 {@code COMMANDS} 对齐（risk 用小写、expected 代 expectAck、timeoutMs 代
     * defaultTimeout、schema 代 payloadSchema），让网页只写一套渲染逻辑。
     *
     * <p>不含 warning 之外的敏感内容：这里全是静态协议常量，没有车辆标识或物料。
     */
    static String json() {
        org.json.JSONArray commands = new org.json.JSONArray();
        for (Command command : ALL) {
            org.json.JSONObject item = new org.json.JSONObject();
            try {
                item.put("opcode", command.opcode).put("name", command.name).put("label", command.label)
                    .put("schema", command.payloadSchema).put("risk", command.risk.name().toLowerCase(Locale.ROOT))
                    .put("expected", command.expectAck).put("timeoutMs", command.defaultTimeout)
                    .put("sendable", command.sendable)
                    .put("warning", command.warning == null ? "" : command.warning);
                org.json.JSONArray fields = new org.json.JSONArray();
                for (PayloadField field : command.fields) {
                    fields.put(new org.json.JSONObject().put("number", field.number).put("name", field.name)
                        .put("label", field.label).put("type", field.type.name().toLowerCase(Locale.ROOT))
                        .put("initial", field.initial).put("min", field.min).put("max", field.max));
                }
                item.put("fields", fields);
                org.json.JSONArray presets = new org.json.JSONArray();
                for (String[] preset : command.presets) presets.put(new org.json.JSONArray().put(preset[0]).put(preset[1]));
                item.put("presets", presets);
                commands.put(item);
            } catch (Exception impossible) {
                // 只放进静态常量，唯一可能抛的是 key 为 null 这类编程错误；跳过这一条而不是整张表崩。
                continue;
            }
        }
        try { return new org.json.JSONObject().put("ok", true).put("commands", commands).toString(); }
        catch (Exception impossible) { return "{\"ok\":false,\"reason\":\"commands_unavailable\",\"commands\":[]}"; }
    }
}