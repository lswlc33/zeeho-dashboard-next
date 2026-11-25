package io.github.lswlc33.zeehowebnext

import android.app.Instrumentation
import android.os.Bundle
import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import javax.net.ssl.*

/** 无账号的真实环境验收；测试宿主必须使用专用包，不导入凭据、不请求车辆。 */
class ReleaseReadinessInstrumentation : Instrumentation() {
    private var checks = 0
    private fun verify(ok: Boolean, reason: String) { checks++; check(ok) { reason } }
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            val context = targetContext
            check(context.packageName.endsWith(".releaseprobe"))
            val store = CouiAccountStorage(context)
            verify(store.load().accounts.isEmpty(), "首次安装不能有内置账号")
            val repository = CouiRepository(context)
            runBlocking { repository.initialize() }
            val state = repository.state.value
            verify(!state.demo && state.accounts.isEmpty() && state.vehicles.isEmpty(), "首次加载应为空账号真实模式")
            verify(state.responses.isEmpty(), "首次加载不得塞入演示车况")
            verify(!NativeStore.snapshot(context).signinReady(), "原生会话不得播种凭据")
            verify(!MonitorService.isRunning() && !BackgroundProtection.snapshot(context).attached, "空账号不得启动后台监控或窗口")
            verify(!RootSupervisor.enabled(), "默认不得启用 root 监督")
            verify(context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED, "首装不得在后台自行取得通知权限")
            verify(UpdateChecker.MANIFEST_REL == "app/version3.json" && UpdateChecker.APK_REL == "app/zhbnext.apk", "独立更新路径错误")
            val name = BuildConfig.APPLICATION_ID
            val valid = JSONObject().put("versionCode", 2).put("versionName", "0.1.1").put("notes", "line1\n\nline3")
                .put("packageName", name).put("sha256", "a".repeat(64)).put("size", 1024)
            val parsed = UpdateChecker.Metadata.parse(valid.toString(), "github", 0)
            verify(parsed.code == 2L && parsed.bytes == 1024L && parsed.notes == "line1\n\nline3", "元数据应保留日志和校验字段")
            fun rejects(json: JSONObject) = runCatching { UpdateChecker.Metadata.parse(json.toString(), "github", 0) }.isFailure
            verify(rejects(JSONObject(valid.toString()).put("versionCode", 0)), "拒绝零版本")
            verify(rejects(JSONObject(valid.toString()).put("versionCode", 2.5)), "拒绝小数版本")
            verify(rejects(JSONObject(valid.toString()).put("versionCode", 2147483647)), "拒绝越界版本")
            verify(rejects(JSONObject(valid.toString()).put("packageName", "io.github.lswlc33.zeehowebnext")), "拒绝旧包元数据")
            verify(rejects(JSONObject(valid.toString()).put("sha256", "wrong")), "拒绝坏哈希")
            verify(rejects(JSONObject(valid.toString()).put("size", 31 * 1024 * 1024)), "拒绝超限 APK")
            verify(RemoteSources.sourceUrl("github", 0, "https://lswlc33.github.io/zeeho-3d-models/", UpdateChecker.APK_REL).endsWith("/app/zhbnext.apk"), "下载地址不得指向旧包")
            verify(RemoteSources.sourceUrl("cf", 0, "https://zhb.xn--fiqz59cpva341l.top/", UpdateChecker.MANIFEST_REL).endsWith("/app/version3.json"), "CF 清单路径错误")
            // 本机 TLS 私钥只在用户启用抓包时生成；以下测试显式调用并用 loopback 完成握手。
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            verify(!keys.containsAlias("capture_local_ec_tls_v1"), "冷启动不得预生成抓包密钥")
            val serverContext = CaptureTlsKey.create()
            keys.load(null)
            verify(keys.containsAlias("capture_local_ec_tls_v1"), "抓包应生成本机密钥")
            val cert = keys.getCertificate("capture_local_ec_tls_v1").encoded
            CaptureTlsKey.create()
            verify(cert.contentEquals(keys.getCertificate("capture_local_ec_tls_v1").encoded), "重复进入不得换密钥")
            val server = serverContext.serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress()) as SSLServerSocket
            var serverFailure: Throwable? = null
            val worker = Thread {
                try { (server.accept() as SSLSocket).use { socket -> socket.soTimeout = 5000; socket.startHandshake(); socket.outputStream.write(7) } }
                catch (failure: Throwable) { serverFailure = failure }
            }.apply { start() }
            val trust = object : X509TrustManager {
                override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
                override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) = Unit
            }
            val clientContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            (clientContext.socketFactory.createSocket(InetAddress.getLoopbackAddress(), server.localPort) as SSLSocket).use {
                it.soTimeout = 5000
                try { it.startHandshake(); verify(it.inputStream.read() == 7, "Keystore 服务端应完成真实 TLS 握手") }
                catch (failure: Throwable) { worker.join(5500); throw IllegalStateException("client=$failure server=$serverFailure", failure) }
            }
            worker.join(6000); server.close()
            verify(!worker.isAlive && serverFailure == null, "TLS 线程应正常收尾")
            result.putString("stream", "PASS release readiness: $checks checks; empty account + update metadata + device-local TLS; no vehicle requests")
            finish(0, result)
        } catch (failure: Throwable) {
            result.putString("stream", "FAIL release readiness: $failure")
            finish(1, result)
        }
    }
}
