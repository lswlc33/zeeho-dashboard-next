import org.gradle.api.tasks.compile.JavaCompile
import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

// 版本单源；仅正式发布时递增。签名配置只从本机显式文件读取，不写进源码仓库。
val appVersionCode = providers.gradleProperty("webnext.versionCode").get().toInt()
val appVersionName = providers.gradleProperty("webnext.versionName").get()
val signingFile = providers.environmentVariable("RELEASE_KEYSTORE_PROPERTIES").orNull?.let { file(it) }
    ?: rootProject.file("keystore.properties")
val signingValues = if (signingFile.isFile) signingFile.readLines().mapNotNull { line ->
    val text = line.trim()
    val split = text.indexOf('=')
    if (split <= 0 || text.startsWith("#") || text.startsWith("!")) null
    else text.substring(0, split).trim() to text.substring(split + 1).trim()
}.toMap() else emptyMap()
val hasSigning = listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all { !signingValues[it].isNullOrBlank() }

android {
    namespace = "io.github.lswlc33.zeehowebnext"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "io.github.lswlc33.zeehocoui"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
    }
    buildFeatures { compose = true; buildConfig = true }
    signingConfigs {
        create("release") {
            if (hasSigning) {
                val keyFile = File(signingValues.getValue("storeFile"))
                storeFile = if (keyFile.isAbsolute) keyFile else signingFile.parentFile.resolve(keyFile.path)
                storePassword = signingValues["storePassword"]
                keyAlias = signingValues["keyAlias"]
                keyPassword = signingValues["keyPassword"]
            }
        }
    }
    buildTypes {
        // debug 保持可调试：隔离验证包（.uiprobe/.materialprobe）和 CouiDemo 都依赖 BuildConfig.DEBUG。
        debug { }
        // 交付包：AGP 对 debuggable=true 的包禁用 R8 优化与混淆，只剩一半收益（20 MB → 10 MB）。
        // 因此单独用不可调试、debug 签名的 ship 变体拿完整 R8（→ 4 MB），包名/签名与已装版本一致，
        // 可直接覆盖升级；不含 debug 源集的探针与演示资产。
        // （恢复 2792478 的 ship 变体：该提交在 d8429c8 合并 origin/main 时此块被丢弃，其余内容均在。）
        create("ship") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        release {
            if (hasSigning) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources { localeFilters += listOf("zh", "en") }
    packaging.resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
}

// 普通 debug 包与交付包一样保持空账号且不带探针；显式 init 脚本须先设置隔离包名后缀。
androidComponents.finalizeDsl { dsl ->
    if (dsl.buildTypes.getByName("debug").applicationIdSuffix.isNullOrBlank()) {
        dsl.sourceSets.getByName("debug").setRoot("src/isolated-debug-disabled")
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation("io.github.lswlc33:zeeho-native-shared:1.0.0")
    implementation("io.github.suqi8.coui.kmp:coui-ui-android:2.1.0")
    implementation("io.github.suqi8.coui.kmp:coui-preference-android:2.1.0")
    implementation("io.github.suqi8.coui.kmp:coui-icons-android:2.1.0")
    implementation("io.github.suqi8.coui.kmp:coui-blur-android:2.1.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    // 页面转场：上游 COUI 示例用的就是 navigation3 的 NavDisplay（页面滑入/淡入，
    // 不是硬切），这里跟同一套版本，避免自己手搓转场与返回手势对不齐。
    // 只引 runtime：路由 key 用最简单的字符串形式包装，不需要 @Serializable 与 savedstate 配置。
    implementation("androidx.navigation3:navigation3-runtime:1.1.4")
    implementation("androidx.navigation3:navigation3-ui:1.1.4")
    implementation("org.jetbrains.compose.components:components-resources:1.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}

tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
