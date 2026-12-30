import com.android.build.api.variant.ResValue
import org.gradle.api.tasks.compile.JavaCompile
import java.io.File
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

// 版本单源；构建配置优先读取环境变量，再读取仓库根的私有配置。
val appVersionCode = providers.gradleProperty("webnext.versionCode").get().toInt()
val appVersionName = providers.gradleProperty("webnext.versionName").get()
// Only Actions prereleases follow CI releases; local/manual regular builds retain the repository channel.
val ciUpdates = providers.environmentVariable("GITHUB_ACTIONS").orNull == "true" &&
    providers.environmentVariable("RELEASE_CHANNEL").orNull == "prerelease"
val ciRunId = providers.environmentVariable("GITHUB_RUN_ID").orNull?.toLongOrNull()?.takeIf { it > 0 } ?: 0L
val ciRunAttempt = providers.environmentVariable("GITHUB_RUN_ATTEMPT").orNull?.toIntOrNull()?.takeIf { it > 0 } ?: 0
val ciCommit = providers.environmentVariable("GITHUB_SHA").orNull.orEmpty()
val localBuildFile = rootProject.file("../.env.build.local")
// 机器级构建配置：新克隆、工作区（worktree）和 Android Studio 的临时检出都不会带上被忽略的
// .env.build.local，于是高德身份为空、地图整块空白。这里再读一份「本机」配置，一次写入、
// 所有检出共用；密钥值不打印、不进仓库（文件权限 600）。
val machineBuildFile = File(System.getProperty("user.home"), ".config/zeehocoui/build.env")
fun readBuildValues(file: File): Properties = Properties().apply {
    if (file.isFile) file.reader(Charsets.UTF_8).use { load(it) }
}
val localBuildValues = readBuildValues(localBuildFile)
val machineBuildValues = readBuildValues(machineBuildFile)
fun buildValue(name: String): String = providers.environmentVariable(name).orNull
    ?: localBuildValues.getProperty(name)?.takeIf { it.isNotBlank() }
    ?: machineBuildValues.getProperty(name).orEmpty()
fun javaString(value: String): String = "\"" + value
    .replace("\\", "\\\\").replace("\"", "\\\"")
    .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""

// 兼容既有正式发布工具的显式签名文件；新配置无需生成 keystore.properties。
val signingFile = providers.environmentVariable("RELEASE_KEYSTORE_PROPERTIES").orNull?.let { file(it) }
    ?: rootProject.file("keystore.properties")
val legacySigning = Properties().apply {
    if (signingFile.isFile) signingFile.reader(Charsets.UTF_8).use { load(it) }
}
val signingNames = mapOf(
    "storeFile" to "ANDROID_KEYSTORE_FILE", "storePassword" to "ANDROID_KEYSTORE_PASSWORD",
    "keyAlias" to "ANDROID_KEY_ALIAS", "keyPassword" to "ANDROID_KEY_PASSWORD"
)
val useBuildSigning = signingNames.values.any { buildValue(it).isNotBlank() }
val signingValues = signingNames.mapValues { (legacy, name) ->
    if (useBuildSigning) buildValue(name) else legacySigning.getProperty(legacy).orEmpty()
}
val hasSigning = signingValues.values.all { it.isNotBlank() }
require(!useBuildSigning || hasSigning) { "Incomplete ANDROID_KEYSTORE_* / ANDROID_KEY_* build configuration" }
val signingBase = if (useBuildSigning) localBuildFile.parentFile else signingFile.parentFile
val amapKey = buildValue("AMAP_API_KEY")
val amapIdentity = buildValue("AMAP_APP_IDENTITY")
val amapPackage = buildValue("AMAP_PACKAGE_NAME")
val ninebotAmapKey = buildValue("NINEBOT_AMAP_API_KEY")
val ninebotAmapIdentity = buildValue("NINEBOT_AMAP_APP_IDENTITY")
val ninebotAmapPackage = buildValue("NINEBOT_AMAP_PACKAGE_NAME")
require(listOf(amapKey, amapIdentity, amapPackage).all { it.isBlank() } ||
    listOf(amapKey, amapIdentity, amapPackage).all { it.isNotBlank() }) { "Incomplete AMAP_* build configuration" }
require(listOf(ninebotAmapKey, ninebotAmapIdentity, ninebotAmapPackage).all { it.isBlank() } ||
    listOf(ninebotAmapKey, ninebotAmapIdentity, ninebotAmapPackage).all { it.isNotBlank() }) { "Incomplete NINEBOT_AMAP_* build configuration" }
if (amapKey.isBlank() && amapIdentity.isBlank() && amapPackage.isBlank()) {
    logger.warn(
        "AMAP_* 未配置：本次打包不含高德静态地图身份，「几何源」会显示不可用。" +
            " 把 AMAP_API_KEY / AMAP_APP_IDENTITY / AMAP_PACKAGE_NAME 写进 " + machineBuildFile.path +
            " 或仓库根的 .env.build.local 即可。",
    )
}
if (ninebotAmapKey.isBlank() && ninebotAmapIdentity.isBlank() && ninebotAmapPackage.isBlank()) {
    logger.warn(
        "NINEBOT_AMAP_* 未配置：本次打包不含「韭菜源」的构建身份。" +
            " 把 NINEBOT_AMAP_API_KEY / NINEBOT_AMAP_APP_IDENTITY / NINEBOT_AMAP_PACKAGE_NAME 写进 " + machineBuildFile.path +
            " 或仓库根的 .env.build.local 即可。",
    )
}

android {
    namespace = "io.github.lswlc33.zeehowebnext"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "io.github.lswlc33.zeehocoui"
        resValue("string", "app_name_variant", "几何面板")
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        buildConfigField("String", "UPDATE_CHANNEL", javaString(if (ciUpdates) "ci" else "repository"))
        buildConfigField("long", "CI_RUN_ID", "${if (ciUpdates) ciRunId else 0L}L")
        buildConfigField("int", "CI_RUN_ATTEMPT", "${if (ciUpdates) ciRunAttempt else 0}")
        buildConfigField("String", "CI_COMMIT", javaString(if (ciUpdates) ciCommit else ""))
        buildConfigField("String", "AMAP_API_KEY", javaString(amapKey))
        buildConfigField("String", "AMAP_APP_IDENTITY", javaString(amapIdentity))
        buildConfigField("String", "AMAP_PACKAGE_NAME", javaString(amapPackage))
        buildConfigField("String", "NINEBOT_AMAP_API_KEY", javaString(ninebotAmapKey))
        buildConfigField("String", "NINEBOT_AMAP_APP_IDENTITY", javaString(ninebotAmapIdentity))
        buildConfigField("String", "NINEBOT_AMAP_PACKAGE_NAME", javaString(ninebotAmapPackage))
    }
    buildFeatures { compose = true; buildConfig = true; resValues = true }
    signingConfigs {
        create("release") {
            if (hasSigning) {
                val keyFile = File(signingValues.getValue("storeFile"))
                storeFile = if (keyFile.isAbsolute) keyFile else signingBase.resolve(keyFile.path)
                storePassword = signingValues["storePassword"]
                keyAlias = signingValues["keyAlias"]
                keyPassword = signingValues["keyPassword"]
            }
        }
    }
    buildTypes {
        // KMP 真实账号测试包与标准发布包并存；仍使用生产代码，不接入演示或探针源集。
        debug {
            applicationIdSuffix = ".test"
            resValue("string", "app_name_variant", "几何面板 KMP Test")
        }
        // 交付包：AGP 对 debuggable=true 的包禁用 R8 优化与混淆，只剩一半收益（20 MB → 10 MB）。
        // 因此单独用不可调试、debug 签名的 ship 变体拿完整 R8（→ 4 MB），包名/签名与已装版本一致，
        // 可直接覆盖升级；不接入验证源集。
        // （恢复 2792478 的 ship 变体：该提交在 d8429c8 合并 origin/main 时此块被丢弃，其余内容均在。）
        create("ship") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Release-like startup diagnostics under the isolated test id and debug signature.
        // R8 + non-debuggable matches real rendering speed; the official package is untouched.
        create("profile") {
            initWith(getByName("ship"))
            applicationIdSuffix = ".test"
            isDebuggable = false
            resValue("string", "app_name_variant", "几何面板 KMP Profile")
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
    androidResources {
        localeFilters += listOf("zh", "b+zh+Hant", "en")
        // 仅在 APK 打包阶段排除审计原始附件与冗余 3D 解码器，仓库内源文件保持完整供离线审计复核：
        // - third-party-notices/{poms,texts,inventory.json}：APK 保留 THIRD-PARTY-NOTICES.txt、maibms-MIT.txt、vehicle-viewer-assets.json 与 vehicle-viewer/*
        // - draco_decoder.js：minSdk=26 全系 WebView 支持 WebAssembly，无需纯 JS fallback
        // - basis_transcoder.{js,wasm}：全部仓库车模及官方 OSS 车模均未使用 KHR_texture_basisu
        ignoreAssetsPattern =
            "!.svn:!.git:!.ds_store:!*.scc:.*:!CVS:!thumbs.db:!picasa.ini:!*~" +
            ":!<dir>poms:!<dir>texts:!inventory.json" +
            ":!draco_decoder.js:!basis_transcoder.js:!basis_transcoder.wasm"
    }
    packaging.resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
    packaging {
        // 原生库改为压缩存放（安装时解压），下载体积再降一半左右，运行行为不变。
        jniLibs.useLegacyPackaging = true
    }
}

// 标准 Debug 始终禁用本地调试源集；测试包名后缀不构成启用探针或演示数据的条件。
androidComponents.finalizeDsl { dsl ->
    dsl.sourceSets.getByName("debug").setRoot("src/isolated-debug-disabled")
}

/** Keep default Chinese as the single source, but also declare it to Android's locale matcher. */
@CacheableTask
abstract class GenerateChineseLocaleResources : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val builder = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }.newDocumentBuilder()
        val document = builder.newDocument()
        val resources = document.createElement("resources")
        document.appendChild(resources)
        var entries = 0
        sourceDirectory.get().asFile.listFiles { file -> file.extension == "xml" }
            .orEmpty().sortedBy { it.name }.forEach { file ->
                val source = builder.parse(file).documentElement
                for (i in 0 until source.attributes.length) {
                    val attribute = source.attributes.item(i)
                    if (attribute.namespaceURI == XMLConstants.XMLNS_ATTRIBUTE_NS_URI) {
                        resources.setAttributeNS(attribute.namespaceURI, attribute.nodeName, attribute.nodeValue)
                    }
                }
                for (i in 0 until source.childNodes.length) {
                    val element = source.childNodes.item(i) as? Element ?: continue
                    val type = if (element.tagName == "item") element.getAttribute("type") else element.tagName
                    if (type !in setOf("string", "plurals", "string-array")) continue
                    if (element.getAttribute("translatable") == "false") continue
                    resources.appendChild(document.importNode(element, true))
                    entries++
                }
            }
        check(entries > 0) { "No Chinese text resources found" }
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "utf-8")
        }
        // Hant users also fall back to the existing Chinese copy, rather than a secondary English locale.
        // This is a Chinese fallback, not a new Traditional Chinese translation.
        listOf("values-zh", "values-b+zh+Hant").forEach { qualifier ->
            val file = File(outputDirectory.get().asFile, "$qualifier/strings.xml")
            file.parentFile.mkdirs()
            transformer.transform(DOMSource(document), StreamResult(file))
        }
        logger.lifecycle("Generated {} Chinese text resources for Hans and Hant fallback", entries)
    }
}

val chineseResources = tasks.register<GenerateChineseLocaleResources>("generateChineseLocaleResources") {
    sourceDirectory.set(layout.projectDirectory.dir("src/main/res/values"))
    outputDirectory.set(layout.buildDirectory.dir("generated/res/chinese"))
}

androidComponents.onVariants { variant ->
    // XML 资源不会展开 manifest placeholder；快捷方式按最终 applicationId 指向本变体。
    variant.resValues.put(
        variant.makeResValueKey("string", "app_package_name"),
        variant.applicationId.map { ResValue(it, "Application ID for launcher shortcuts") }
    )
    variant.sources.res?.addGeneratedSourceDirectory(
        chineseResources, GenerateChineseLocaleResources::outputDirectory
    )
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":composeApp"))
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.github.topjohnwu.libsu:service:6.0.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("io.github.lswlc33:zeeho-native-shared:1.0.0")
    implementation("io.github.suqi8.coui.kmp:coui-ui-android:2.3.0")
    implementation("io.github.suqi8.coui.kmp:coui-preference-android:2.3.0")
    implementation("io.github.suqi8.coui.kmp:coui-icons-android:2.3.0")
    implementation("io.github.suqi8.coui.kmp:coui-blur-android:2.3.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    // 页面转场：上游 COUI 示例用的就是 navigation3 的 NavDisplay（页面滑入/淡入，
    // 不是硬切），这里跟同一套版本，避免自己手搓转场与返回手势对不齐。
    // 只引 runtime：路由 key 用最简单的字符串形式包装，不需要 @Serializable 与 savedstate 配置。
    implementation("androidx.navigation3:navigation3-runtime:1.1.4")
    implementation("androidx.navigation3:navigation3-ui:1.1.4")
    implementation("org.jetbrains.compose.components:components-resources:1.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("io.ktor:ktor-client-okhttp:3.6.1")
    testImplementation(kotlin("test-junit"))
}

tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
