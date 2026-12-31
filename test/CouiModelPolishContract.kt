package io.github.lswlc33.zeehowebnext

import java.nio.file.Files

/** 合成账号与公开素材替身；执行真实缓存 IO、加载决策及选择退休策略。 */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, message: String) { check(ok) { message }; checks++ }
    val identity = CouiModelIdentity("synthetic-account", "synthetic-user", "synthetic-token",
        "synthetic-owner", "synthetic-owner-user", "synthetic-owner-token", "SYNTHETICVIN", "SYNTHETICVIN", 1, 2, false)
    val key = CouiVehicleModelRepoCache.key(identity, false)
    val old = listOf(CouiVehicleModelRepoCache.Entry("old", "旧素材", "old.png", 23, ""))
    val fresh = listOf(CouiVehicleModelRepoCache.Entry("new", "新素材", "new.png", 41, "https://example.invalid/new.png"))
    val directory = Files.createTempDirectory("coui-model-polish-").toFile()
    try {
        val cache = CouiVehicleModelRepoCache(directory)
        var calls = 0
        fun load(refresh: Boolean = false, answer: List<CouiVehicleModelRepoCache.Entry>? = fresh) =
            cache.load(key, refresh, { true }) { calls++; answer }
        verify(cache.read(key) == null, "首次没有缓存")
        verify(load(answer = old)?.items == old && calls == 1, "无缓存首次加载")
        verify(CouiVehicleModelRepoCache(directory).load(key, false, { true }) { error("缓存命中不应联网") }?.items == old,
            "新实例模拟离页/进程重启，缓存直接复用")
        repeat(3) { verify(load()?.items == old && calls == 1, "重复进入不更新清单") }
        verify(load(true)?.items == fresh && calls == 2 && cache.read(key) == fresh, "手动刷新并原子替换")
        val failed = load(true, null)
        verify(failed?.failed == true && failed.items == fresh && cache.read(key) == fresh, "刷新失败保留旧清单")
        verify(load()?.items == fresh && calls == 3, "刷新失败后再次进入仍命中缓存")
        val emptyKey = CouiVehicleModelRepoCache.key(identity, true)
        verify(cache.write(emptyKey, emptyList()), "空清单可以缓存")
        verify(cache.load(emptyKey, false, { true }) { error("空缓存不应重复联网") }?.items == emptyList<CouiVehicleModelRepoCache.Entry>(), "空与无缓存区分")
        val noCacheKey = CouiVehicleModelRepoCache.key(identity.copy(vin = "OTHER", selectedVin = "OTHER"), true)
        verify(cache.load(noCacheKey, false, { true }) { null }?.failed == true && cache.read(noCacheKey) == null,
            "首次失败不缓存成空成功")

        val changedIdentities = listOf(identity.copy(accountId = "other"), identity.copy(accountUser = "other"),
            identity.copy(accountToken = "changed"), identity.copy(ownerId = "other"), identity.copy(ownerUser = "other"),
            identity.copy(ownerToken = "changed"), identity.copy(vin = "OTHER", selectedVin = "OTHER"), identity.copy(demo = true))
        changedIdentities.forEach { other ->
            val otherKey = CouiVehicleModelRepoCache.key(other, false)
            verify(otherKey != key && cache.read(otherKey) == null, "账号/属主/车辆/凭据/演示缓存隔离")
        }
        verify(CouiVehicleModelRepoCache.key(identity.copy(accountEpoch = 11, vehicleEpoch = 12), false) == key,
            "持久缓存不依赖易失会话代次")
        val sourceKey = CouiVehicleModelRepoCache.key(identity, false, "other-repo@other-branch")
        verify(sourceKey != key && cache.read(sourceKey) == null, "源身份隔离")
        verify(emptyKey != key, "立绘与3D通道隔离")
        val file = directory.resolve(key.digest + ".list")
        val bytes = file.readBytes()
        verify(listOf(identity.accountId, identity.accountToken, identity.ownerToken, identity.vin).none {
            bytes.toString(Charsets.UTF_8).contains(it)
        }, "缓存中不保存账号/VIN/凭据明文")
        directory.resolve(sourceKey.digest + ".list").writeBytes(bytes)
        verify(cache.read(sourceKey) == null, "复制错缓存文件不能跨源命中")
        file.writeBytes(bytes.copyOf(bytes.size / 2))
        verify(cache.read(key) == null, "截断缓存被拒绝")
        verify(load(answer = old)?.items == old, "损坏缓存允许作为无缓存重新加载")
        file.appendBytes(byteArrayOf(1))
        verify(cache.read(key) == null, "尾随垃圾缓存被拒绝")
        cache.write(key, old)
        val duplicates = cache.load(key, true, { true }) { fresh + fresh }
        verify(duplicates?.failed == true && duplicates.items == old && cache.read(key) == old,
            "重复单选ID不能覆盖好缓存或进入列表")
        verify(!cache.write(key, listOf(old[0].copy(size = -1))) && cache.read(key) == old, "负尺寸拒绝且保留好缓存")
        verify(!cache.write(key, listOf(old[0].copy(id = ""))) && cache.read(key) == old, "空ID拒绝且保留好缓存")
        verify(!cache.write(key, listOf(old[0].copy(origin = "http://example.invalid/a"))), "非法来源拒绝")
        var current = true
        val stale = cache.load(key, true, { current }) { current = false; fresh }
        verify(stale == null && cache.read(key) == old, "换身份后迟到清单不落盘")
        verify(cache.load(key, true, { false }) { error("退休请求不应取网") } == null, "已取消请求不加载")
        val blockedDirectory = directory.resolve("not-a-directory").apply { writeText("block") }
        val unsaved = CouiVehicleModelRepoCache(blockedDirectory).load(key, false, { true }) { fresh }
        verify(unsaved?.items == fresh && unsaved.cacheFailed, "磁盘保存失败仍可用本轮真实清单并明确标错")

        val initial = CouiModelSelectionScope(identity, false, "preset")
        val policy = CouiVehicleModelSelectionPolicy(initial)
        val ticket = policy.capture()
        verify(policy.accepts(ticket, initial), "同身份选择可保存")
        (changedIdentities + identity.copy(accountEpoch = 3) + identity.copy(vehicleEpoch = 4)).forEach {
            verify(!policy.accepts(ticket, initial.copy(identity = it)), "未重组前也用实时身份拒绝迟到响应")
        }
        verify(!policy.accepts(ticket, initial.copy(channel3d = true)), "通道改变拒绝旧探测")
        verify(!policy.accepts(ticket, initial.copy(kind = "custom")), "来源改变拒绝旧探测")
        policy.update(initial.copy(kind = "custom")); policy.update(initial)
        verify(!policy.accepts(ticket, initial), "来源往返后旧探测不能复活")
        val currentTicket = policy.capture()
        policy.saved()
        verify(!policy.accepts(currentTicket, initial), "更新选中项后旧探测不能覆盖新选择")
        val exitTicket = policy.capture()
        policy.retire()
        verify(!policy.accepts(exitTicket, initial), "离页后拒绝迟到回写")
        val broken = initial.copy(identity = identity.copy(selectedVin = "OTHER"))
        val brokenPolicy = CouiVehicleModelSelectionPolicy(broken)
        verify(!brokenPolicy.accepts(brokenPolicy.capture(), broken), "车辆快照与所选VIN不一致时不写入")
        println("Model polish: " + checks + " behavioral checks passed (synthetic data; no network or device).")
    } finally {
        // 清理只限本轮明确创建的系统临时目录。
        check(directory.canonicalFile.parentFile == java.io.File(System.getProperty("java.io.tmpdir")).canonicalFile)
        check(directory.name.startsWith("coui-model-polish-"))
        directory.deleteRecursively()
    }
}
