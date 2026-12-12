package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.Locale

/**
 * 车辆样式（立绘 / 3D 模型）的**选择持久化 + 展示解析**，对应原版
 * `dashboard/public/js/app/vehicle-style.js` 的 `selection` / `snapshot` / `presentation`。
 *
 * 为什么单独一层：原版全站只有一个同步入口 `presentation(vin, home)`，主页 hero 与设置面板都从它
 * 拿「现在该显示什么」，页面自己不猜通道、不猜地址。COUI 里没有网页那套 DOM 生命周期，所以把同一
 * 语义收敛成 [resolve]：输入（本机选择 + `vehicle_home`），输出（[Style]）。
 *
 * 与原版的取舍：
 * - 原版把字节存 IndexedDB、按 baseId 复用母本；这里本机文件仍由 [CouiVehicleArtStore] 按 VIN + 通道落盘，
 *   选择只记「指向哪份资源」，不再逐字节比对。
 * - 原版仓库资源是**用到时才下载**；这里在用户点选那一刻就探测一个可用地址并连同选择一起落盘。
 *   好处是 [resolve] 只做一次 prefs 读 + 最多两次文件存在性检查，主页 hero 不必等网络；
 *   代价是仓库换线后需要用户重新点一次（解析失败会显式回退官方并带原因，不假装还能用）。
 *
 * 字段来源（原版 `model.js` 的 `home()` 归一化，括号里是接口原始键）：
 * - `pic` ← `vehiclePicUrl`；`scalePic` ← `vehicleScalePicUrl`；`pic3d` ← `vehiclePic3dUrl`；
 * - `typeName` ← `vehicleTypeName`；`type` ← `vehicleType`。
 * 主页 hero 的接口图优先 `scalePic`，与 `app.js` 的 `apiPic = h.scalePic || h.pic` 一致。
 */
internal object CouiVehicleStyle {
    /** 选择存在这个 SharedPreferences 里：一个 VIN 一个 JSON 字符串，便于主页监听变更。 */
    const val PREFS = "coui_vehicle_style"

    /** 自定义素材没存名字时的展示名（历史存档只有文件、没有旁挂名字时的兜底）。 */
    const val FALLBACK_CUSTOM_NAME = "本机资源"

    /** 原版 `act === 'submit'` 打开的问卷（与网页版同一个表单）。 */
    const val QUESTION_URL = "https://docs.qq.com/form/page/DSWZQQU9XcmxjbWZD"

    /**
     * 样式类型（原版 `channel`）。
     *
     * [Auto] 是新增的「还没表态」状态，语义等价于原版的「跟随官方」：
     * 官方有 3D 就优先 3D，否则静态立绘。用户点过「静态立绘 / 3D 模型」之后就落到具体值，
     * 这样「官方优先 3D」与「用户明确要静态立绘」两种意图可以同时表达。
     */
    enum class Channel(val wire: String) {
        Auto("auto"),
        Pic("pic"),
        Model3d("pic3d"),
    }

    /** 资源来源（原版 `kind`）。 */
    enum class Kind(val wire: String) {
        /** 跟随官方：有 3D 用 3D，只有静态立绘就用静态立绘。 */
        Default("default"),

        /** 车模仓库清单里的预设。 */
        Preset("preset"),

        /** 本机文件（已复制进应用私有目录）。 */
        Custom("custom"),
    }

    /** 最终生效的资源出处，界面据此如实说明。 */
    enum class Source { Official, Repo, Custom, None }

    /** 用户首选没生效时的真实原因；null 表示首选就是生效的那个。 */
    enum class Fallback {
        /** 选了 3D 但官方没下发 / 地址不可用。 */
        NoOfficial3d,

        /** 仓库预设地址没解析出来或已失效。 */
        PresetUnresolved,

        /** 本机自定义素材文件不见了。 */
        CustomMissing,
    }

    /**
     * 一台车的一份选择。
     *
     * [presetUrl] 是点选预设时探测到的可用地址（仓库镜像优先），[presetFile] 保留原始文件名便于
     * 换线后重新探测；[customName] 只用于展示，真实文件名以它为准（不再读 `.name` 旁挂文件，
     * 让 [resolve] 保持轻量）。
     */
    data class Choice(
        val channel: Channel = Channel.Auto,
        val kind: Kind = Kind.Default,
        val presetId: String = "",
        val presetName: String = "",
        val presetFile: String = "",
        val presetUrl: String = "",
        val customName: String = "",
        val paintColor: String = "",
        val paintFinish: String = "gloss",
    )

    /**
     * 「现在该显示什么」——主页 hero 只读这个结构，不再自己拼字段。
     *
     * - [use3d] 为真时用 [modelUrl] 渲染 3D；[picUrl] 作为加载中的兜底立绘（原版 `.vs-model-fallback`）。
     * - [use3d] 为假时 [localPicFile]（本机自定义）优先，否则 [picUrl]。
     * - 两者都空表示这台车没有任何可用素材（[source] 为 [Source.None]）。
     */
    data class Style(
        val use3d: Boolean,
        val picUrl: String,
        val modelUrl: String,
        val localPicFile: File?,
        val source: Source,
        /** 实际生效的通道，只会是 [Channel.Pic] 或 [Channel.Model3d]。 */
        val channel: Channel,
        /** 非空即表示发生过自动回退，界面要写出来，不能静默换掉用户的选择。 */
        val fallback: Fallback? = null,
        /** 展示名：官方车型 / 预设名 / 自定义文件名。 */
        val name: String = "",
        /** 车身改色 HEX（空串表示原厂原色），仅对车辆 3D 模型生效。 */
        val paintColor: String = "",
        /** 漆面质感：gloss / matte / metallic。 */
        val paintFinish: String = "gloss",
    ) {
        val hasVisual: Boolean get() = use3d || picUrl.isNotBlank() || localPicFile != null
    }

    // ---------------- 选择读写 ----------------

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 读一台车的选择；没存过或存档损坏都退回「跟随官方」，不抛异常。 */
    fun read(context: Context, vin: String): Choice {
        if (vin.isBlank()) return Choice()
        val key = CouiAccountRetention.vehicleKey(context, vin) ?: return Choice()
        val raw = runCatching { prefs(context).getString(key, "") }.getOrNull().orEmpty()
        if (raw.isBlank()) return Choice()
        val row = runCatching { JSONObject(raw) }.getOrNull() ?: return Choice()
        return Choice(
            channel = channelOf(row.optString("channel")),
            kind = kindOf(row.optString("kind")),
            presetId = row.optString("presetId"),
            presetName = row.optString("presetName"),
            presetFile = row.optString("presetFile"),
            presetUrl = row.optString("presetUrl"),
            customName = row.optString("customName"),
            paintColor = row.optString("paintColor"),
            paintFinish = row.optString("paintFinish").ifBlank { "gloss" },
        )
    }

    /**
     * 写一台车的选择。用 `commit()` 拿同步回执：界面必须知道这次到底写没写成功，
     * 失败时要明确提示，不能假装已经生效（原版同样要求等到持久化回执）。
     */
    fun write(context: Context, vin: String, choice: Choice): Boolean {
        if (vin.isBlank()) return false
        val key = CouiAccountRetention.vehicleKey(context, vin) ?: return false
        val row = JSONObject().apply {
            put("channel", choice.channel.wire)
            put("kind", choice.kind.wire)
            put("presetId", choice.presetId)
            put("presetName", choice.presetName)
            put("presetFile", choice.presetFile)
            put("presetUrl", choice.presetUrl)
            put("customName", choice.customName)
            put("paintColor", choice.paintColor)
            put("paintFinish", choice.paintFinish.ifBlank { "gloss" })
        }
        return runCatching { prefs(context).edit().putString(key, row.toString()).commit() }
            .getOrDefault(false)
    }

    /** 清掉一台车的选择，回到「跟随官方」。 */
    fun clear(context: Context, vin: String): Boolean {
        if (vin.isBlank()) return false
        // 与 write 一致用 commit 拿同步回执：清空后如果立刻被杀进程，
        // apply 可能还没落盘 → 选择还在、素材已删，主页只能显示「素材已缺失」。
        val key = CouiAccountRetention.vehicleKey(context, vin) ?: return false
        return runCatching { prefs(context).edit().remove(key).commit() }.getOrDefault(false)
    }

    private fun channelOf(wire: String): Channel =
        Channel.entries.firstOrNull { it.wire == wire } ?: Channel.Auto

    private fun kindOf(wire: String): Kind =
        Kind.entries.firstOrNull { it.wire == wire } ?: Kind.Default

    // ---------------- 官方素材字段 ----------------

    /**
     * 官方静态立绘地址：`vehicleScalePicUrl` 优先，其次 `vehiclePicUrl`
     *（原版 `apiPic = h.scalePic || h.pic`）。只收图片缓存加载得动的 https 公网地址。
     */
    fun officialPicUrl(home: JSONObject, fallback: String = ""): String =
        sequenceOf(home.optString("vehicleScalePicUrl"), home.optString("scalePic"), home.optString("vehiclePicUrl"), fallback)
            .map(::usableImageAddress).firstOrNull { it.isNotEmpty() }
            .orEmpty()

    /** 官方 3D 地址的原始值（不做形态校验）；界面「是否支持 3D」也参照它判断「有值但不可用」。 */
    fun officialModelRaw(home: JSONObject): String = home.optString("vehiclePic3dUrl").trim()

    /** 官方 3D 地址，且已通过模型地址校验；空串表示官方 3D 不可用。 */
    fun officialModelUrl(home: JSONObject): String =
        officialModelRaw(home).takeIf { usableModelAddress(it) }.orEmpty()

    /** 官方车型展示名：`vehicleTypeName` → `typeName` → `vehicleType` → `vehicleName`。 */
    fun officialTypeName(home: JSONObject): String =
        listOf("vehicleTypeName", "typeName", "vehicleType", "type", "vehicleName")
            .firstNotNullOfOrNull { key -> home.optString(key).trim().takeIf { it.isNotBlank() } }
            .orEmpty()

    /**
     * 原版 `act === 'copy'` 的复制内容：`U.copy(JSON.stringify({...}, null, 2), ...)`。
     * 键名与顺序照抄，方便用户把同一段 JSON 贴进问卷。
     */
    fun copyPayload(home: JSONObject): String = buildString {
        append("{\n")
        append("  \"vehicleType\": \"").append(jsonEscape(home.optString("vehicleType"))).append("\",\n")
        append("  \"vehicleTypeName\": \"").append(jsonEscape(home.optString("vehicleTypeName"))).append("\",\n")
        append("  \"vehiclePicUrl\": \"").append(jsonEscape(home.optString("vehiclePicUrl"))).append("\",\n")
        append("  \"vehiclePic3dUrl\": \"").append(jsonEscape(home.optString("vehiclePic3dUrl"))).append("\"\n")
        append("}")
    }

    private fun jsonEscape(raw: String): String = buildString(raw.length + 8) {
        for (ch in raw) when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            // JSON 不允许裸控制字符；接口字段里真出现就换成空格，不让复制出来的串是坏 JSON。
            else -> if (ch < ' ') append(' ') else append(ch)
        }
    }

    // ---------------- 解析：现在该显示什么 ----------------

    /**
     * 同步解析一台车的展示状态。只读 SharedPreferences（进程内缓存）和私有目录里的**存在性**
     *（最多两次 stat），不做网络请求、不读文件内容，所以可以安全地从组合期 / hero 里调用。
     * 真正的解码与取流由 [CouiVehicleArtStage] 在自己那边放到 IO 线程。
     *
     * 语义（对应需求里的「官方」定义）：
     * 1. `kind = Custom`：先按通道取本机文件；文件没了回退官方并带 [Fallback.CustomMissing]。
     * 2. `kind = Preset`：用点选时落盘的 `presetUrl`；缺 URL / 形态不对回退官方并带
     *    [Fallback.PresetUnresolved]。
     * 3. `kind = Default`：官方有可用 3D 就 3D（除非用户明确选了静态立绘），否则静态立绘；
     *    用户明确选了 3D 但官方没有时回退静态立绘并带 [Fallback.NoOfficial3d]。
     */
    data class OfficialAssets(val image: String, val model: String, val typeName: String)

    fun officialAssets(home: JSONObject, fallbackImage: String = ""): OfficialAssets =
        OfficialAssets(officialPicUrl(home, fallbackImage), officialModelUrl(home), officialTypeName(home))

    fun resolve(context: Context, vin: String, home: JSONObject): Style = resolve(context, vin, officialAssets(home))

    fun resolve(context: Context, vin: String, assets: OfficialAssets): Style {
        val (officialPic, official3d, typeName) = assets
        if (vin.isBlank()) return official(official3d, officialPic, Channel.Auto, typeName, null)

        val choice = read(context, vin)
        val resolved = when (choice.kind) {
            Kind.Custom -> resolveCustom(context, vin, choice, official3d, officialPic, typeName)
            Kind.Preset -> resolvePreset(choice, official3d, officialPic, typeName)
            Kind.Default -> official(official3d, officialPic, choice.channel, typeName, null)
        }
        return if (resolved.use3d && resolved.source != Source.Custom) {
            resolved.copy(paintColor = choice.paintColor, paintFinish = choice.paintFinish.ifBlank { "gloss" })
        } else resolved
    }

    private fun resolveCustom(
        context: Context,
        vin: String,
        choice: Choice,
        official3d: String,
        officialPic: String,
        typeName: String,
    ): Style {
        // 通道没说死（Auto）时先看 3D：与本页「官方优先 3D」的口径一致，
        // 也让只上传过一种素材的用户不必两个通道各存一份。
        if (choice.channel != Channel.Pic) {
            val file3d = CouiVehicleArtStore.stream(context, vin, channel3d = true)
            if (file3d != null) {
                return Style(
                    use3d = true,
                    picUrl = officialPic,
                    modelUrl = CouiVehicleArtStore.localUrlFor(vin, channel3d = true),
                    localPicFile = CouiVehicleArtStore.stream(context, vin, channel3d = false),
                    source = Source.Custom,
                    channel = Channel.Model3d,
                    name = choice.customName.ifBlank { FALLBACK_CUSTOM_NAME },
                )
            }
        }
        val filePic = CouiVehicleArtStore.stream(context, vin, channel3d = false)
        if (filePic != null) {
            return Style(
                use3d = false,
                picUrl = "",
                modelUrl = "",
                localPicFile = filePic,
                source = Source.Custom,
                channel = Channel.Pic,
                name = choice.customName.ifBlank { FALLBACK_CUSTOM_NAME },
            )
        }
        return official(official3d, officialPic, choice.channel, typeName, Fallback.CustomMissing)
    }

    private fun resolvePreset(
        choice: Choice,
        official3d: String,
        officialPic: String,
        typeName: String,
    ): Style {
        val url = choice.presetUrl.trim()
        val want3d = choice.channel != Channel.Pic
        if (want3d && usableModelAddress(url)) {
            return Style(
                use3d = true,
                picUrl = officialPic,
                modelUrl = url,
                localPicFile = null,
                source = Source.Repo,
                channel = Channel.Model3d,
                name = choice.presetName,
            )
        }
        if (!want3d && usableImageAddress(url).isNotBlank()) {
            return Style(
                use3d = false,
                picUrl = url,
                modelUrl = "",
                localPicFile = null,
                source = Source.Repo,
                channel = Channel.Pic,
                name = choice.presetName,
            )
        }
        return official(official3d, officialPic, choice.channel, typeName, Fallback.PresetUnresolved)
    }

    /**
     * 官方解析。
     *
     * @param channel 用户表态：[Channel.Pic] 表示明确要静态立绘，此时即使官方有 3D 也照办；
     *   [Channel.Auto] / [Channel.Model3d] 都按「有 3D 用 3D」处理。
     */
    private fun official(
        official3d: String,
        officialPic: String,
        channel: Channel,
        typeName: String,
        fallback: Fallback?,
    ): Style {
        val wants3d = channel != Channel.Pic && official3d.isNotBlank()
        // 「选了 3D 但官方没有」是需求里点名要自动退回的那种情况，必须留下原因。
        val reason = fallback
            ?: if (channel == Channel.Model3d && official3d.isBlank()) Fallback.NoOfficial3d else null
        if (wants3d) {
            return Style(
                use3d = true,
                picUrl = officialPic,
                modelUrl = official3d,
                localPicFile = null,
                source = Source.Official,
                channel = Channel.Model3d,
                fallback = reason,
                name = typeName,
            )
        }
        val source = if (officialPic.isBlank() && official3d.isBlank()) Source.None else Source.Official
        return Style(
            use3d = false,
            picUrl = officialPic,
            modelUrl = "",
            localPicFile = null,
            source = source,
            channel = Channel.Pic,
            fallback = reason,
            name = typeName,
        )
    }

    // ---------------- 地址校验 ----------------

    /**
     * 是否是可交给 model-viewer 的模型地址：https、无 userinfo、非私网主机、
     * 路径（忽略 query）以 .glb/.gltf 结尾。
     *
     * 不能只判后缀：接口偶尔下发签名地址（带 query）或 `.gz` 之类，直接塞给 model-viewer
     * 只会静默失败；先在渲染前挡掉，界面才能给出准确原因。
     */
    fun usableModelAddress(raw: String): Boolean {
        if (raw.length > 8192) return false
        val parsed = runCatching { URL(raw) }.getOrNull() ?: return false
        if (parsed.protocol != "https" || parsed.userInfo != null || parsed.port !in listOf(-1, 443)) return false
        if (!parsed.host.contains('.') || parsed.host == "localhost") return false
        val path = parsed.path.orEmpty().lowercase(Locale.ROOT)
        return path.endsWith(".glb") || path.endsWith(".gltf")
    }

    /**
     * 图片缓存（[HomeVehicleImageCache]）只收 https 公网地址；这里用同一套判据，
     * 不合格就当没有，不把 http / 私有地址丢给缓存去失败。合格时返回原值，否则空串。
     */
    fun usableImageAddress(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 8192) return ""
        val parsed = runCatching { URL(value) }.getOrNull() ?: return ""
        if (parsed.protocol != "https" || parsed.userInfo != null || parsed.port !in listOf(-1, 443)) return ""
        if (!parsed.host.contains('.') || parsed.host == "localhost") return ""
        if (parsed.path.orEmpty().lowercase(Locale.ROOT).endsWith(".svg")) return ""
        return value
    }
}

/** 账号及车辆属主分别捕获；凭据和会话代次变化都会使旧回调失效。 */
internal fun CouiState.modelIdentity(): CouiModelIdentity {
    val owner = accounts.firstOrNull { it.id == vehicle?.ownerAccountId }
    return CouiModelIdentity(currentAccountId, account?.userid.orEmpty(), account?.token.orEmpty(),
        vehicle?.ownerAccountId.orEmpty(), owner?.userid.orEmpty(), owner?.token.orEmpty(),
        vehicle?.vin.orEmpty(), selectedVin, accountEpoch, vehicleEpoch, demo)
}

internal fun CouiVehicleRepo.Item.toModelCacheEntry() =
    CouiVehicleModelRepoCache.Entry(id, name, file, size, origin)

internal fun CouiVehicleModelRepoCache.Entry.toRepoItem() =
    CouiVehicleRepo.Item(id, name, file, size, origin)
