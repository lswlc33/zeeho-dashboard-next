# 外设 UI 隔离验收探针

仅显式加载 ../coui-external-ui.init.gradle 时编入；标准 Debug/Release 不含此目录的新类。源码完全独立，不复用或修改现有 dirty debug/androidTest probe。没有新增依赖，runner 仅使用 android.app.Instrumentation。

## 隔离与禁止动作

- applicationId = io.github.lswlc33.zeehocoui.externalprobe，测试包为同名加 .test；Activity 校验 BuildConfig.DEBUG 和 .externalprobe 后缀。
- debug 清单仅为隔离 APK 移除 BLE/定位权限声明，并将 Application 换成平台空 Application，避免 CouiApp 的正式后台初始化。没有 pm grant/revoke、appops、系统设置写入、root、账号导入、数据清理或真实连接。
- 启动时拒绝已有外设偏好或已满足 BLE 权限的环境，失败即停止；不会删除已有数据。只读自己隔离包的偏好。真实应用包及其数据不受影响。
- devices fixture 直接创建真实 controller，始终不设 foreground，仅在页面 DisposableEffect 后反射私有 mutableState；使用非法蓝牙地址 synthetic://external-ui/...，UNKNOWN 默认家族使确认按钮不可用。runner 只点击合成行、发送系统 BACK，绝不点击连接、授权、蓝牙/定位或设置入口。
- 合成预览的六项为 76.80 V、4.20 A、323 W、18 mV、29.5 °C、放电中。这些是 UI 样例，不是实车/真实协议数据。

## 路由与取证

| 参数 route | 实际屏幕 | 数据来源 |
| --- | --- | --- |
| empty | CouiExternalDevicesPage + 显式 null VIN controller | 当前未选择车辆的正式空态；owner guard 为 false 且权限未声明，因此不会扫描 |
| preview | CouiExternalTelemetryCard | 正式共享卡函数 + 六项合成值；没有 controller |
| devices | CouiExternalDevicesPage | 非 foreground 真实 controller 的私有状态注入合成列表；系统 BACK 验证真实家族弹层 |

默认矩阵为 light:1.0 与 dark:1.3（LocalDensity 字体倍率，不改系统字体/深浅色设置）。每组预期截图：empty 顶部与空列表，preview 六项，devices 列表/家族确认/BACK 后，共 12 张。preview 六项 label、合成数值、无 VIN 的真实空态、家族 dialog 系统返回不退出页面、外设偏好始终为空均有运行断言。

controllerChecks 在主线程额外覆盖：初始空态；过期电压/电流/功率/charge 清空但保留新鲜压差和温度并 stale=true；disconnect 清掉六项、计时与 stale；断连后再次 expire 不产生 stale；手动断连后环境刷新/前台切换不重连；close 两次幂等。这些只操作内存，不调用 connect、connectGatt 或扫描。

## 构建与运行

探针独占 app-shell/build/external-device-ui/webnext/ 构建输出，避免与标准构建及其他探针相互覆盖。模拟器也应使用本任务独占实例，避免 UiAutomation 注册冲突。

从 app-shell/，设置项目约定的 JAVA_HOME 后，仅使用本 init：

~~~powershell
.\gradlew.bat -I ../test/coui-external-ui.init.gradle :webnext:assembleDebug :webnext:assembleDebugAndroidTest --console=plain
~~~

root 检查最终 APK applicationId/manifest（无 BLE/定位权限、只有新的隔离 probe；不复用其他 init）后安装 debug APK 与 androidTest APK。只安装独立包，不执行 pm clear，不授予权限：

~~~powershell
& 'E:\Android\Sdk\platform-tools\adb.exe' -s <serial> install -r build/external-device-ui/webnext/outputs/apk/debug/webnext-debug.apk
& 'E:\Android\Sdk\platform-tools\adb.exe' -s <serial> install -r build/external-device-ui/webnext/outputs/apk/androidTest/debug/webnext-debug-androidTest.apk
& 'E:\Android\Sdk\platform-tools\adb.exe' -s <serial> shell am instrument -w -e runName external-20261127-a -e routes empty,preview,devices -e styles light:1.0,dark:1.3 io.github.lswlc33.zeehocoui.externalprobe.test/io.github.lswlc33.zeehowebnext.ExternalDeviceUiInstrumentation
~~~

若当前 AGP APK 命名与上例不同，以实际输出为准。每轮 runName 必须唯一；目录存在会停止而不覆盖。可指定 -e routes empty,preview 或 -e styles dark:1.5 缩小/扩展矩阵。

输出位于 targetContext.getExternalFilesDir(null)/external-ui/<runName>/，通常为：

~~~text
/sdcard/Android/data/io.github.lswlc33.zeehocoui.externalprobe/files/external-ui/<runName>/
~~~

runner 会在 instrumentation 输出打印绝对路径。每张 PNG 配套 .nodes.json；routes.jsonl 记录请求路由、Activity 实际渲染路由、包名、主题、字体倍率、截图文件与 SHA-256；result.json 写通过项和失败堆栈。截图前核验前台 accessibility window 包名，避免把系统界面误记为应用页面。失败时尽量先截图再销毁 Activity。

~~~powershell
& 'E:\Android\Sdk\platform-tools\adb.exe' -s <serial> pull /sdcard/Android/data/io.github.lswlc33.zeehocoui.externalprobe/files/external-ui/external-20261127-a <evidence-dir>
~~~

Git Bash 下调用 adb 先设置 MSYS_NO_PATHCONV=1，避免改写设备路径。设备保持解锁且前台可见；探针不改锁屏或显示设置。

## 静态检查与边界

仓库根执行：

~~~text
node test/external-device-ui/check-static.mjs
~~~

静态检查覆盖源集隔离、双语 fixture 文案、禁止连接/权限自动化、主题/无 VIN 的真实 controller、六项 label、矩阵/路由记录，并确认正式页面的匹配码仅 remember、不含 rememberSaveable/SavedStateHandle，dismiss 时清空。匹配码不落 savedstate 仅作源码静态确认；未输入/保存真实凭据，未测试 Keystore 持久化，不把这一点描述为动态进程恢复验证。

本探针不覆盖硬件 BLE、真实设备家族识别、GATT、通知订阅、协议读写、加密保存成功或真实账号。本轮编译、安装和运行结果见[验证记录](<../../docs/external-devices-verification.md>)；静态通过不等于 Android 验收通过。
