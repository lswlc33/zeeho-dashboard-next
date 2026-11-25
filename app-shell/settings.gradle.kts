pluginManagement {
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
    }
}
rootProject.name = "ZeehoCoui"
include(":webnext")
// 路径只相对 Android 工程根解析，不随调用 Gradle 的工作目录变化。
includeBuild(rootDir.resolve("../native-shared").canonicalFile)
