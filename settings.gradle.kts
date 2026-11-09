pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        id("com.android.application") version "8.2.2"
        id("org.jetbrains.kotlin.android") version "1.9.22"
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // ------------------------------------------------------------------
        // 高德 SDK（com.amap.api:3dmap）的兜底仓库。
        //
        // 实测（2026-11，curl repo1.maven.org）这个构件**就在 Maven Central 上**：
        //   com/amap/api/3dmap/10.0.600/3dmap-10.0.600.jar      （约 18.9 MB，jar 内已含定位 SDK）
        // 所以正常情况下走上面的 mavenCentral() 就够了。
        //
        // 阿里云镜像放在**最后**：Gradle 按声明顺序找仓库，前两个命中就不会走到这里，
        // 不会出现「镜像里有一份版本不同/不完整的包被优先采用」的问题；
        // 只有 CI 访问 repo1.maven.org 失败（常见于国内 runner）时才由它兜底。
        // ------------------------------------------------------------------
        maven { url = uri("https://maven.aliyun.com/repository/public") }
    }
}

rootProject.name = "CommuteTraffic"
include(":app")
