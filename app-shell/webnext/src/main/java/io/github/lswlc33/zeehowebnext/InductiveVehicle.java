package io.github.lswlc33.zeehowebnext;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;

/** 原生车辆快照；网页只能拿 safeJson，物料只在原生加密存储之间传递。 */
final class InductiveVehicle {
    final String vin, ownerId, ownerUid, name, ble1, ble2;
    final int generation;
    final boolean ownerVerified, vehicleEnabled, materialAvailable;
    final long fetchedAt;
    private final JSONObject material;

    private static final int MAX_VIN = 128;
    private static final int MAX_ID = 256;
    private static final int MAX_NAME = 256;
    private static final int MAX_MATERIAL_BYTES = 4096;
    private static final String[] MATERIAL_KEYS = {"key", "iv", "encryptValue"};
    private static final String[] STORAGE_KEYS = {"version", "vin", "ownerId", "ownerUid", "name",
        "ble1", "ble2", "generation", "ownerVerified", "vehicleEnabled", "materialAvailable",
        "fetchedAt", "material"};

    private InductiveVehicle(String vin, String ownerId, String ownerUid, String name,
            String ble1, String ble2, int generation, boolean ownerVerified, long fetchedAt,
            JSONObject material) {
        this.vin = vin;
        this.ownerId = ownerId;
        this.ownerUid = ownerUid;
        this.name = name;
        this.ble1 = ble1;
        this.ble2 = ble2;
        this.generation = generation;
        this.ownerVerified = ownerVerified;
        this.vehicleEnabled = generation > 0;
        this.fetchedAt = fetchedAt;
        this.material = copyMaterial(material);
        this.materialAvailable = hasCompleteMaterial(this.material);
    }

    static InductiveVehicle parse(JSONObject home, JSONObject settings, String expectedVin,
            String ownerId, String ownerUid, long now) throws IllegalArgumentException {
        String vin = checkedIdentity(expectedVin, "vin", MAX_VIN, false);
        String id = checkedIdentity(ownerId, "owner_id", MAX_ID, true);
        String uid = checkedIdentity(ownerUid, "owner_uid", MAX_ID, true);
        if (home == null || now < 0) throw invalid("home");
        // 请求里的 VIN 不能替响应补 VIN；两个别名同时存在时，也不能忽略其中的错车值。
        requireVin(home, vin, true);
        if (settings != null) requireVin(settings, vin, false);
        if (flag(home.opt("sharedFlag")) == 1
                || (settings != null && flag(settings.opt("sharedFlag")) == 1)) {
            throw invalid("shared_vehicle");
        }
        String binding = bindingUid(home.opt("bindingUserId"));
        boolean owner = !id.isEmpty() && !uid.isEmpty() && uid.equals(binding)
            && safeSharedFlag(home) && safeSharedFlag(settings);
        if (settings != null && settings.has("bindingUserId")) {
            owner &= uid.equals(bindingUid(settings.opt("bindingUserId"))) && !uid.isEmpty();
        }
        int gen = resolveGeneration(home, settings);
        String name = displayString(home.has("vehicleName") ? home.opt("vehicleName") : home.opt("name"));
        return new InductiveVehicle(vin, id, uid, name,
            mac(selected(home, settings, "bluetoothAddress")),
            mac(selected(home, settings, "hmiBluetoothAddress")), gen, owner, now,
            importedMaterial(selected(home, settings, "encryptInfo")));
    }

    /** 只读车辆快照的代际字段，也供设置页选择本地按键码表。 */
    static int resolveGeneration(JSONObject home, JSONObject settings) {
        int v3 = mergedFlag(home, settings, "inductiveUnlocking3Flag");
        int v2 = mergedFlag(home, settings, "inductiveUnlocking2");
        int v1 = mergedFlag(home, settings, "inductiveUnlocking");
        int hmi = mergedFlag(home == null ? null : home.optJSONObject("bleStatusVO"),
            settings == null ? null : settings.optJSONObject("bleStatusVO"), "hmiBleMacEnable");
        return v3 == 1 && hmi == 1 ? 3 : v2 == 1 ? 2 : v1 == 1 ? 1
            : v3 == 0 && v2 == 0 && v1 == 0 ? 0 : -1;
    }

    /** 能力表的 isSupport 与开关值分开；3.0/未知绝不按“有蓝牙”猜成2.0。 */
    static boolean supports2(JSONObject home, JSONObject settings, JSONArray functions) {
        int v3 = mergedFlag(home, settings, "inductiveUnlocking3Flag");
        if (v3 == 1) return false;
        boolean home2 = home != null && flag(home.opt("inductiveUnlocking2")) == 1;
        if (functions == null || functions.length() > 256) return home2;
        boolean yes = false;
        for (int i = 0; i < functions.length(); i++) {
            JSONObject item = functions.optJSONObject(i);
            if (item == null) continue;
            String code = item.optString("functionCode", "");
            if ("INDUCTIVE_UNLOCKING_3".equals(code) && flag(item.opt("isSupport")) == 1) return false;
            if ("INDUCTIVE_UNLOCKING_2".equals(code)) {
                if (flag(item.opt("isSupport")) != 1) return false;
                yes = true;
            }
        }
        return yes || home2;
    }

    /** 这里只允许用户发起系统配对，不代表有车辆钥匙或已验证的车机协议。 */
    boolean mayPair(int role) {
        return (generation == 2 || generation == 3) && vehicleEnabled && ownerVerified
            && materialAvailable && (role == 1 ? !ble1.isEmpty() : role == 2 && generation == 3 && !ble2.isEmpty());
    }

    JSONObject safeJson() {
        try {
            JSONArray roles = new JSONArray()
                .put(new JSONObject().put("role", 1).put("label", "BLE1").put("available", !ble1.isEmpty()))
                .put(new JSONObject().put("role", 2).put("label", "BLE2").put("available", !ble2.isEmpty()));
            return new JSONObject().put("vin", vin).put("name", name).put("generation", generation)
                .put("ownerVerified", ownerVerified).put("materialAvailable", materialAvailable)
                .put("fetchedAt", fetchedAt).put("roles", roles);
        } catch (Exception impossible) {
            throw new IllegalStateException("inductive_json_error");
        }
    }

    /** 含 MAC/物料的防御性副本，限原生 Vault 使用；不得交给 WebView、UI 或日志。 */
    JSONObject storageJson() {
        try {
            return new JSONObject().put("version", 1).put("vin", vin).put("ownerId", ownerId)
                .put("ownerUid", ownerUid).put("name", name).put("ble1", ble1).put("ble2", ble2)
                .put("generation", generation).put("ownerVerified", ownerVerified)
                .put("vehicleEnabled", vehicleEnabled).put("materialAvailable", materialAvailable)
                .put("fetchedAt", fetchedAt).put("material", copyMaterial(material));
        } catch (Exception impossible) {
            throw new IllegalStateException("inductive_json_error");
        }
    }

    /** 仅恢复已由 Vault 验证完整性的原生记录；不从页面 JSON 恢复车主证明。 */
    static InductiveVehicle restore(JSONObject stored, String expectedVin, String ownerId, String ownerUid) {
        String vin = checkedIdentity(expectedVin, "vin", MAX_VIN, false);
        String id = checkedIdentity(ownerId, "owner_id", MAX_ID, true);
        String uid = checkedIdentity(ownerUid, "owner_uid", MAX_ID, true);
        requireKeys(stored, STORAGE_KEYS, true);
        if (integer(stored.opt("version")) != 1
                || !vin.equals(stored.opt("vin")) || !id.equals(stored.opt("ownerId"))
                || !uid.equals(stored.opt("ownerUid"))) throw invalid("stored_scope");
        long gen = integer(stored.opt("generation"));
        long fetchedAt = integer(stored.opt("fetchedAt"));
        if (gen < -1 || gen > 3 || fetchedAt < 0) throw invalid("stored_vehicle");
        Object rawName = stored.opt("name");
        if (!(rawName instanceof String) || !validText((String) rawName, MAX_NAME, MAX_NAME * 4, false)) {
            throw invalid("stored_name");
        }
        String ble1 = storedMac(stored.opt("ble1")), ble2 = storedMac(stored.opt("ble2"));
        JSONObject material = stored.optJSONObject("material");
        requireKeys(material, MATERIAL_KEYS, false);
        for (String key : MATERIAL_KEYS) {
            if (material.has(key) && !materialString(material.opt(key))) throw invalid("stored_material");
        }
        boolean owner = bool(stored.opt("ownerVerified"));
        boolean enabled = bool(stored.opt("vehicleEnabled"));
        boolean available = bool(stored.opt("materialAvailable"));
        if ((owner && (id.isEmpty() || uid.isEmpty())) || enabled != (gen > 0)
                || available != hasCompleteMaterial(material)) throw invalid("stored_vehicle");
        return new InductiveVehicle(vin, id, uid, (String) rawName, ble1, ble2,
            (int) gen, owner, fetchedAt, material);
    }

    static String checkedIdentity(String value, String field, int max, boolean allowEmpty) {
        if (value == null && allowEmpty) return "";
        if (value == null || value.length() > max || (!allowEmpty && value.isEmpty())
                || (!value.isEmpty() && !value.matches("[A-Za-z0-9][A-Za-z0-9_.:@-]*"))) {
            throw invalid(field);
        }
        // VIN 不允许 URL 分隔符；完整值作比较和作用域输入，不截断、不大小写折叠。
        if ("vin".equals(field) && !value.matches("[A-Za-z0-9][A-Za-z0-9_-]*")) throw invalid(field);
        return value;
    }

    private static void requireVin(JSONObject value, String expected, boolean required) {
        boolean found = false;
        for (String key : new String[]{"vinNo", "vin"}) {
            if (!value.has(key) || value.isNull(key)) continue;
            Object raw = value.opt(key);
            if (!(raw instanceof String) || !expected.equals(raw)) throw invalid("vin_mismatch");
            found = true;
        }
        if (required && !found) throw invalid("vin_missing");
    }

    private static Object selected(JSONObject home, JSONObject settings, String key) {
        if (home.has(key) && !home.isNull(key)) return home.opt(key);
        return settings == null ? null : settings.opt(key);
    }

    private static String bindingUid(Object value) {
        String text;
        if (value instanceof String) text = (String) value;
        else if (value instanceof Number) {
            // 大 UID 不经过 double/int，也不把小数或指数表示猜成用户 ID。
            text = value.toString();
            if (text.length() > MAX_ID || !text.matches("[0-9]+")) return "";
        } else return "";
        try { return checkedIdentity(text, "owner_uid", MAX_ID, true); }
        catch (IllegalArgumentException bad) { return ""; }
    }

    private static int flag(Object value) {
        if (Boolean.TRUE.equals(value)) return 1;
        if (Boolean.FALSE.equals(value)) return 0;
        if (value instanceof Number) {
            double number = ((Number) value).doubleValue();
            return number == 1d ? 1 : number == 0d ? 0 : -1;
        }
        if (value instanceof String) {
            String text = (String) value;
            if ("1".equals(text) || "true".equalsIgnoreCase(text)) return 1;
            if ("0".equals(text) || "false".equalsIgnoreCase(text)) return 0;
        }
        return -1;
    }

    private static int mergedFlag(JSONObject a, JSONObject b, String key) {
        int left = a == null ? -1 : flag(a.opt(key));
        int right = b == null ? -1 : flag(b.opt(key));
        if (left == 1 || right == 1) return 1;
        if ((a != null && a.has(key) && left == -1) || (b != null && b.has(key) && right == -1)) return -1;
        return left == 0 || right == 0 ? 0 : -1;
    }

    private static boolean safeSharedFlag(JSONObject value) {
        return value == null || !value.has("sharedFlag") || flag(value.opt("sharedFlag")) == 0;
    }

    private static String mac(Object value) {
        if (!(value instanceof String)) return "";
        String text = (String) value;
        return text.length() == 17 && text.matches("[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}")
            ? text.toUpperCase(Locale.ROOT) : "";
    }

    private static String storedMac(Object value) {
        if (!(value instanceof String)) throw invalid("stored_mac");
        String text = (String) value;
        if (!text.isEmpty() && !text.equals(mac(text))) throw invalid("stored_mac");
        return text;
    }

    private static String displayString(Object value) {
        return value instanceof String && validText((String) value, MAX_NAME, MAX_NAME * 4, false)
            ? (String) value : "";
    }

    private static boolean materialString(Object value) {
        return value instanceof String && !((String) value).isEmpty()
            && validText((String) value, MAX_MATERIAL_BYTES, MAX_MATERIAL_BYTES, true);
    }

    private static boolean validText(String text, int maxChars, int maxBytes, boolean opaque) {
        if (text.length() > maxChars) return false;
        if (!opaque) for (int i = 0; i < text.length(); i++) {
            if (Character.isISOControl(text.charAt(i))) return false;
        }
        try {
            ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(text));
            return bytes.remaining() <= maxBytes;
        } catch (Exception bad) { return false; }
    }

    private static JSONObject importedMaterial(Object raw) {
        JSONObject result = new JSONObject();
        if (!(raw instanceof JSONObject)) return result;
        try {
            for (String key : MATERIAL_KEYS) {
                Object value = ((JSONObject) raw).opt(key);
                // 只保存服务端原字符串，不猜 hex/Base64、AES 模式或认证输入。
                if (materialString(value)) result.put(key, value);
            }
            return result;
        } catch (Exception impossible) { throw new IllegalStateException("inductive_json_error"); }
    }

    private static JSONObject copyMaterial(JSONObject source) {
        return importedMaterial(source);
    }

    private static boolean hasCompleteMaterial(JSONObject value) {
        for (String key : MATERIAL_KEYS) if (!materialString(value.opt(key))) return false;
        return true;
    }

    static void requireKeys(JSONObject value, String[] allowed, boolean allRequired) {
        if (value == null) throw invalid("stored_json");
        Iterator<String> keys = value.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            boolean known = false;
            for (String candidate : allowed) known |= candidate.equals(key);
            if (!known) throw invalid("stored_json");
        }
        if (allRequired) for (String key : allowed) if (!value.has(key)) throw invalid("stored_json");
    }

    static long integer(Object value) {
        if (!(value instanceof Number)) throw invalid("stored_number");
        String text = value.toString();
        if (text.length() > 20 || !text.matches("-?(0|[1-9][0-9]*)")) throw invalid("stored_number");
        try { return Long.parseLong(text); }
        catch (NumberFormatException bad) { throw invalid("stored_number"); }
    }

    private static boolean bool(Object value) {
        if (!(value instanceof Boolean)) throw invalid("stored_boolean");
        return (Boolean) value;
    }

    private static IllegalArgumentException invalid(String field) {
        return new IllegalArgumentException("inductive_invalid_" + field);
    }
}
