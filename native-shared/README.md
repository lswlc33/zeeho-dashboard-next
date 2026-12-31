# 原生共享核心（KMP）

在 Windows 验证协议与算法；在 Mac 生成供 Swift 链接的 `ZeehoShared` framework。**本轮源码尚未发布，没有 Apple framework 或 IPA**；JVM 通过不等于 iOS 编译通过。

`native-shared/` 是独立 Kotlin Multiplatform 协议与算法工程，不依赖 Android Gradle Plugin 或 Android SDK，也不持有 UI。COUI Android 应用复用它的 JVM 变体；新增 `app-shell/composeApp` 使用 KMP 根坐标接入，并负责共享 COUI 界面、业务状态与请求签名。旧 WebView / WKWebView 的描述不再代表当前 COUI 客户端架构。

## 接入边界

| 接口 | 当前职责 | 不包含什么 |
|---|---|---|
| `SharedProtocol` | 小 BLE 控制帧、分片重组、校验、protobuf 字段与遥测解析、challenge 算法；Swift 使用 String / 数值接口 | 蓝牙连接、用户授权、云端登记或自动解锁 |
| `SharedBattery` | 电池数值归一化、真实采样受理、历史报告 / 快照恢复、24 字节 v4 记录编解码 | 平台磁盘、Keychain、后台采样；`accepted` 不表示已落盘 |
| `SharedChargeLog` | 充电段 reducer、清除水位、按真实样本还原曲线 | 自己保存第二份采样、GPS 推算电池容量或补缺测点 |
| `SharedTransport` | 原始请求字节、签名头透传、白名单、超时 / 取消 / 有界响应与回执；iOS 走 Ktor Darwin | 生成签名、自动重发、网页 `fetch` 回退 |
| `SharedByteProtocol` / `SharedBatteryReadingJvm` | Android Java 调用的 `byte[]` / 基础数值热路径 | 每次采样的 JSON 转换或迁移全部 Android 原生实现 |

Android 通过 `app-shell/settings.gradle.kts` 的 composite build 和固定坐标 `io.github.lswlc33:zeeho-native-shared:1.0.0` 接入本工作树 JVM jar，Java 目标仍为 17。
当前只委托已经接线的帧 / 校验 / hex / UTF-8 / challenge 与电池数值规则。Android 原 `WebRequestBridge` 仍用 `HttpURLConnection`，原磁盘账本、历史二进制读写和 BLE `Stream` 保留；**没有把 Android 官方请求迁成 Ktor，也没有统一所有账本 / streams**。共享库自身的 JVM Ktor 引擎供对应接口与离线测试使用，不代表 Android 正在用它发请求。

COUI 的 Swift 宿主直接 `import ZeehoCoui`，由 `MainViewControllerKt.MainViewController()` 进入共享 UI。`ZeehoShared` 仍可单独构建供需要协议 facade 的消费者使用，但不是本仓库 COUI 宿主直接导入的框架。iOS 当前只接入账号 JSON、车辆与只读云端数据、本地观察和需确认的部分云控；BLE、GPS、旧充电账本等没有因此自动迁移，详见 [iOS 构建与能力说明](../ios-shell/README.md)。

## 主机代码验证

需要 JDK 21 运行 Gradle；本模块 JVM 字节码仍为 Java 17。首次解析 wrapper 或依赖需要网络，缓存齐全后才可加 `--offline`。在本目录执行：

```bash
./gradlew jvmTest --no-daemon --console=plain
```

2026-11-30 的 JVM 验证为 **27 tests / 0 failures / 0 errors**：共享核心 6、JVM 传输 5、电池边界 6、挑战解密 10。挑战测试包含 AES-128/192/256、不同填充边界、坏填充、错误密钥、无效密文/UTF-8 与输入不变性。全部使用合成数据或 MockEngine，不访问真实账号或车辆。当前结果应以 `build/test-results/jvmTest/` 的 XML 为准，不能沿用早期 9 项计数。

iOS 的 `CCCrypt` 使用真实 `dataOutMoved` 截取输出，PKCS7 由系统解密 API 处理，不重复去填充。JVM 合成向量验证协议约定，不能证明 Apple API 已编译或运行。

## 调用约定

下面可在已接入共享 JVM jar 的 Kotlin 调用端运行，只做本地纯算法，参数和输出与已有测试相同：

```kotlin
import io.github.lswlc33.zeehoshared.SharedProtocol

fun main() {
    val protocol = SharedProtocol()
    println(protocol.encodeFrameHex(command = 93, payloadHex = "0800"))
    println(protocol.crc32Hex(bytesHex = "313233343536373839"))
}
```

```text
abcd5d0200080067cf
cbf43926
```

- 小帧 payload 上限 **240 字节**；未知 protobuf 字段和未标定单位不能当车辆协议全部验证。
- `SharedProtocol` / v4 编码的无效输入返回 `error:<原因>`；JSON facade 的参数失败返回 `{"ok":false,"error":"<原因>"}`。例如非 ASCII hex 返回 `error:hex_format`。Java byte facade 保留异常契约，不把错误当空字节。
- 电流未知用 `NaN`，`-1 A` 仍是有效放电值；未知充电态为 `-1`，不能当未充电。历史只使用真实、归属一致的采样；超过 **5 分钟**的间隔不积分，不插值。
- 历史保留 **31 天 / 最多 100000 点**，充电账本按 **31 天** 保留，每场曲线最多 **600 点**。共享 facade 返回 `persisted:false`；必须由平台实际写盘成功后确认持久化。
- `SharedTransport.execute(json, completion)` 异步回执；请求体上限 **8 MiB**、响应上限 **4 MiB**，截断用 `truncated:true` 标记。默认超时 **12000 ms**、最多 **60000 ms**；传输失败用 `http:0` / `bodyB64:null` / `err`，真实 HTTP 401 不改成网络错误。签名仍来自网页，不能重编码 multipart 或补发请求。

## Apple 构建

Mac 上才配置 `iosArm64` 与 `iosSimulatorArm64`，可单独输出静态 `ZeehoShared` framework。COUI 完整应用通过 [iOS Xcode 宿主](../ios-shell/README.md) 构建 `ZeehoCoui`，不使用旧项目的 `ios-shell/build.sh` 或公开镜像 CI。

Windows 的对应 Apple framework 任务会明确失败，不能用空 framework、跳过任务或 JVM 通过代替 Apple 编译。macOS 上仍需实际执行设备与模拟器 Debug / Release 编译链接；签名、安装、真实账号与实车验证是独立步骤，本次没有执行。
