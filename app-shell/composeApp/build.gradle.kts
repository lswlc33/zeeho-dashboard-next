import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.compose")
}

// Read existing protocol identifiers at build time; never log them or commit a second copy.
abstract class GenerateProtocolCredentials : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val protocolSource: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val source = protocolSource.get().asFile.readText(Charsets.UTF_8)
        val names = listOf("APP_ID", "APP_SECRET", "H5_APP_ID", "H5_SECRET")
        val values = names.map { name ->
            val pattern = Regex("""(?m)^\s*static\s+final\s+String\s+${name}\s*=\s*"([A-Za-z0-9_-]+)"\s*;""")
            val matches = pattern.findAll(source).toList()
            check(matches.size == 1) { "Expected one literal protocol constant: $name" }
            matches.single().groupValues[1]
        }
        val output = outputDirectory.file("io/github/lswlc33/zeehocoui/data/GeneratedProtocolCredentials.kt").get().asFile
        output.parentFile.mkdirs()
        output.writeText(buildString {
            appendLine("// Generated from the existing Android protocol input. Do not edit or log.")
            appendLine("package io.github.lswlc33.zeehocoui.data")
            appendLine()
            appendLine("internal fun generatedProtocolCredentials(): AppProtocolCredentials = AppProtocolCredentials(")
            values.forEach { appendLine("""    "$it",""") }
            appendLine(")")
        }, Charsets.UTF_8)
    }
}

val generateProtocolCredentials = tasks.register<GenerateProtocolCredentials>("generateProtocolCredentials") {
    protocolSource.set(rootProject.layout.projectDirectory.file("webnext/src/main/java/io/github/lswlc33/zeehowebnext/ApiClient.java"))
    outputDirectory.set(layout.buildDirectory.dir("generated/protocolCredentials/commonMain/kotlin"))
}

val isMac = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)

kotlin {
    // AGP 9.3.1 exposes android; androidLibrary is its deprecated alias.
    android {
        namespace = "io.github.lswlc33.zeehocoui.shared"
        compileSdk = 37
        minSdk = 26
        androidResources.enable = true
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    // Host-only compilation and deterministic shared logic tests; navigation avoids JVM 21 inline helpers.
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    if (isMac) {
        listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
            target.binaries.framework {
                baseName = "ZeehoCoui"
                isStatic = true
                binaryOption("bundleId", "io.github.lswlc33.zeehocoui.shared")
            }
        }
    }
    sourceSets {
        commonMain {
            kotlin.srcDir(generateProtocolCredentials.flatMap { it.outputDirectory })
            dependencies {
                // settings.gradle.kts substitutes the KMP root, never a JVM publication.
                implementation("io.github.lswlc33:zeeho-native-shared-kmp:1.0.0")
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.ui)
                implementation(compose.components.resources)
                implementation("io.github.suqi8.coui.kmp:coui-ui:2.3.0")
                implementation("io.github.suqi8.coui.kmp:coui-preference:2.3.0")
                implementation("io.github.suqi8.coui.kmp:coui-icons:2.3.0")
                implementation("io.github.suqi8.coui.kmp:coui-blur:2.3.0")
                implementation("io.github.suqi8.coui.kmp:coui-squircle:2.3.0")
                api("io.github.suqi8.coui.kmp:coui-nav:2.3.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                // Public shared page/port models contain JsonObject and JsonElement.
                api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
                implementation("com.squareup.okio:okio:3.18.2")
                implementation("io.ktor:ktor-client-core:3.6.1")
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("io.ktor:ktor-client-mock:3.6.1")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.13.0")
            implementation("io.ktor:ktor-client-okhttp:3.6.1")
        }
        if (isMac) {
            iosMain.dependencies { implementation("io.ktor:ktor-client-darwin:3.6.1") }
        }
        jvmTest.dependencies {
            implementation(kotlin("test-junit"))
            implementation(compose.desktop.currentOs)
        }
    }
}

tasks.withType<KotlinCompilationTask<*>>().configureEach {
    dependsOn(generateProtocolCredentials)
}

compose.resources {
    packageOfResClass = "io.github.lswlc33.zeehocoui.resources"
    publicResClass = true
    generateResClass = always
}

if (!isMac) {
    listOf(
        "linkDebugFrameworkIosArm64", "linkReleaseFrameworkIosArm64",
        "linkDebugFrameworkIosSimulatorArm64", "linkReleaseFrameworkIosSimulatorArm64",
        "embedAndSignAppleFrameworkForXcode"
    ).forEach { taskName ->
        tasks.register(taskName) {
            group = "build"
            doLast {
                throw GradleException("ZeehoCoui iOS framework NOT built: macOS with Xcode is required. Run $taskName on a Mac.")
            }
        }
    }
}
