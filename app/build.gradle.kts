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

        // 只保留 arm64-v8a。
        // 高德地图 SDK 自带两份 so：arm64-v8a 19.9MB + armeabi-v7a 13.4MB，
        // 两份都打进去 APK 会到 24MB；只留 arm64 能降到约 14MB。
        // minSdk 26（Android 8.0）意味着目标是 2017 年后的设备，这一档 arm64 已全面普及，
        // 保留 32 位包的收益极小、体积代价却接近一半。
        // 如果哪天要支持老设备，把 "armeabi-v7a" 加回下面的列表即可。
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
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
    packaging {
        // 高德在 Maven 上发的是 **jar 而不是 aar**：.so 在 jar 里的 lib/<abi>/ 下，
        // 被 AGP 当作 java resource 打进 APK 的同一路径。AGP 8 默认 useLegacyPackaging=false
        // （即 android:extractNativeLibs="false"），安装时不解压、而 jar 里的 .so 又没做
        // 16KB 页对齐，dlopen 可能失败 —— 表现就是地图黑屏 / UnsatisfiedLinkError。
        // 打开后由安装器把这些 .so 解压到 lib 目录，走传统加载路径。
        // 注意：本机无 SDK 无法验证，CI 首次构建请留意 APK 里是否存在 lib/arm64-v8a/libAMapSDK_MAP_*.so。
        jniLibs.useLegacyPackaging = true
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

    // ----------------------------------------------------------------------
    // 高德地图（3D）+ 定位 SDK
    //
    // **只引 3dmap 一个，没有单独引 com.amap.api:location** —— 这不是漏写，是必须的：
    // 把 10.0.600 的 jar 下下来解开可以数出来，它内部已经带了完整的定位 SDK：
    //   com/amap/api/location/AMapLocationClient.class        （含 static setApiKey / updatePrivacyShow / updatePrivacyAgree）
    //   com/amap/api/location/AMapLocationClientOption.class  （含 setOnceLocation / setLocationMode / isOnceLocationLatest）
    //   com/amap/api/location/AMapLocationListener.class、APSService.class 等，共 22 个公开类
    // 而 com.amap.api:location:6.4.3 里有 336 个类，其中 32 个与 3dmap 同名（22 个上面的公开类
    // + 10 个 com/loc/* 内部类）。两个一起 implementation，AGP 会在 checkDebugDuplicateClasses
    // 阶段直接失败：`Duplicate class com.amap.api.location.AMapLocation found in modules ...`。
    // 高德官方工单对同类问题的答复也是「放心把 com.amap.api:location 删掉」（3dmap 9.3.0 起就有这个重叠）。
    // 若将来确实要单独升级定位 SDK，只能二选一，并保证 3dmap 内嵌的那份被替换（本项目不需要）。
    //
    // 为什么不用文档里的 latest.integration：
    //   1. 动态版本让 CI 构建不可复现，且多一次 maven-metadata 请求，国内网络更易超时；
    //   2. 本机没有 SDK / Gradle，无法「先跑通再锁版本」，只能一次到位锁死。
    // 为什么是 10.0.600：这是 Maven Central 上 com.amap.api:3dmap 的 latest（2024-03-18 发布，
    // 之后没有新版本），也是目前能取到的最新一版。
    //
    // 已用 class 解析脚本核对过下列签名，与代码里的调用逐一对齐（不是凭记忆写的）：
    //   MapsInitializer.setApiKey(String)
    //   MapsInitializer.updatePrivacyShow(Context, boolean, boolean)
    //   MapsInitializer.updatePrivacyAgree(Context, boolean)     // 没有 AMapPrivacyAgreeStatus 枚举重载
    //   MapView.onCreate(Bundle) / onResume / onPause / onDestroy / onSaveInstanceState(Bundle)
    //   AMap.setOnCameraChangeListener、CameraUpdateFactory.newLatLngZoom(LatLng, float)、CameraPosition.target
    // ----------------------------------------------------------------------
    implementation("com.amap.api:3dmap:10.0.600")

    // 单元测试（JVM，无需真机/模拟器）：JUnit4 + 真实 org.json
    // （org.json:json 覆盖 android.jar 里的 org.json stub，否则 parseAmapV5 会因 "not mocked" 失效）
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
