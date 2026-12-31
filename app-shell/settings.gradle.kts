pluginManagement {
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.android.kotlin.multiplatform.library") {
                useModule("com.android.tools.build:gradle:${requested.version}")
            }
        }
    }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") {
            content { includeGroup("com.github.topjohnwu.libsu") }
        }
    }
}
rootProject.name = "ZeehoCoui"
include(":webnext", ":composeApp")
// 路径只相对 Android 工程根解析，不随调用 Gradle 的工作目录变化。
includeBuild(rootDir.resolve("../native-shared").canonicalFile) {
    dependencySubstitution {
        // Resolve common and Apple variants from local KMP source, never the JVM jar.
        substitute(module("io.github.lswlc33:zeeho-native-shared-kmp")).using(project(":"))
        // Keep the original Android JVM coordinate mapped to the same project variants.
        substitute(module("io.github.lswlc33:zeeho-native-shared")).using(project(":"))
    }
}
