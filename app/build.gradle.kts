import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.commutetraffic"
    compileSdk = 34

    // 从 local.properties 读取高德 Web 服务 Key（不会进版本库）
    val localProps = Properties().apply {
        val f = rootProject.file("local.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    val amapKey = localProps.getProperty("AMAP_WEB_KEY", "")

    defaultConfig {
        applicationId = "com.example.commutetraffic"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "AMAP_WEB_KEY", "\"$amapKey\"")
    }

    // 固定签名：CI 从 GitHub Secrets 还原 keystore 后通过环境变量传入。
    // 本地没有这套环境变量时自动退回默认 debug 签名，不影响本机/无 Secrets 的构建。
    //
    // 为什么要固定：高德的 Android 平台 Key 必须绑定 SHA1，而默认 debug 签名在 CI 上
    // 每次都是新生成的、SHA1 每次都变，Key 绑不上、地图会黑屏。固定后 SHA1 恒定，
    // 而且 APK 可覆盖升级，用户不用每次卸载重装（数据也不丢）。
    val fixedKsPath = System.getenv("KEYSTORE_PATH")
    val hasFixedSigning = !fixedKsPath.isNullOrBlank() && file(fixedKsPath).exists()

    signingConfigs {
        if (hasFixedSigning) {
            create("fixed") {
                storeFile = file(fixedKsPath!!)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (hasFixedSigning) signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasFixedSigning) signingConfig = signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
        // AGP 8.x 默认关闭 BuildConfig 生成；本项目用 buildConfigField 注入 AMAP_WEB_KEY，必须开启
        buildConfig = true
    }
    testOptions {
        // 单元测试跑在 JVM 上；让未 mock 的 android 方法返回默认值而非抛错，
        // 使我们能在无真机/模拟器的情况下测 MockClient / parseAmapV5 / TrafficUtils 等纯逻辑。
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")

    // 单元测试（JVM，无需真机/模拟器）：JUnit4 + 真实 org.json
    // （org.json:json 覆盖 android.jar 里的 org.json stub，否则 parseAmapV5 会因 "not mocked" 失效）
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
