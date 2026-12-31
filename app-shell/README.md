# Android 工程与共享界面

本工程提供原生 COUI Android 应用与 Compose Multiplatform 共享界面。功能介绍见 [项目 README](../README.md)，环境、私有配置与 CI 见 [构建配置与验证](../docs/构建配置与验证/README.md)。

## 模块

| 路径 | 职责 |
| --- | --- |
| [webnext](webnext/build.gradle.kts) | Android 应用；原生 Kotlin/Compose 页面复用边界明确的 Java 业务能力 |
| [composeApp](composeApp/build.gradle.kts) | 共享 COUI UI、平台接口与 iOS 静态框架 |
| [native-shared](../native-shared/build.gradle.kts) | 协议、领域模型与算法，通过 composite build 引入 |
| [iOS 宿主](../ios-shell/README.md) | SwiftUI、WidgetKit、ActivityKit 与 Xcode 工程 |

Android applicationId 为 `io.github.lswlc33.zeehocoui`；类命名空间保留 `io.github.lswlc33.zeehowebnext`。SDK、依赖和版本以 Gradle 配置为准，不从旧 WebView 壳文档推断。

## 构建

在仓库根执行：

```bash
bash app-shell/gradlew -p app-shell :webnext:assembleDebug
bash app-shell/gradlew -p app-shell :webnext:assembleRelease
```

本机配置使用根目录被忽略的 `.env.build.local`，字段见 [.env.build.example](../.env.build.example)。环境变量可覆盖文件；Release 是否可用于覆盖安装取决于实际签名证书，不能只看任务名。默认构建不接入隔离测试 Activity、演示账号或测试数据。

## 修改入口

- 车辆设置从 [车辆设置](../docs/架构与维护/05-车辆设置.md) 和生产 Catalog 开始。
- 地图与地址使用同一个默认隐藏开关；账号和车辆身份应分别捕获，丢弃迟到结果。
- 原生投屏实现见 [cast](webnext/src/main/java/io/github/lswlc33/zeehowebnext/cast/README.md)。
- 验证命令和平台边界见 [验证](../docs/构建配置与验证/04-验证.md)。

本项目没有独立网页客户端。保留的浏览器资源用于特定内嵌场景，不代表继续维护旧网页壳分发流程。
