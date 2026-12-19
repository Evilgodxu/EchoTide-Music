import java.io.FileInputStream
import java.util.Properties
import com.android.build.api.variant.HasUnitTestBuilder

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.androidx.baselineprofile)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localProperties.load(FileInputStream(localPropertiesFile))
}

// 有损解码核（MP3 / Opus / AAC）默认不入库，播放与分析改走平台 MediaCodec；
// 需要自研有损核时加 -Pechotide.lossyCodecs=true，或把 gradle.properties 里同名项改成 true。
val lossyCodecs = providers.gradleProperty("echotide.lossyCodecs")
    .map { it.trim().toBoolean() }
    .orElse(false)

android {
    namespace = "com.yichao.evilgodxu"
    // Compose 1.13 需 37.1+，取 37.2
    compileSdk = 37
    compileSdkMinor = 2
    // 自写的 usbfs 等时层经 NDK 构建
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.yichao.evilgodxu"
        minSdk = 34
        targetSdk = 37
        versionCode = 169
        versionName = "8.5.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // 仅打包 arm64
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                // 静态链接 C++ 运行时，不额外分发库
                arguments += "-DANDROID_STL=c++_static"
                // 有损核开关：显式给出取值，换开关时 CMake 配置必然重跑
                arguments += "-DECHOTIDE_LOSSY_CODECS=${if (lossyCodecs.get()) "ON" else "OFF"}"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file("../jh.keystore")
            storePassword = localProperties.getProperty("KEYSTORE_PASSWORD", "")
            keyAlias = localProperties.getProperty("KEY_ALIAS", "jh")
            keyPassword = localProperties.getProperty("KEY_PASSWORD", "")
            // 仅用 v2 签名：开 v3 会让签名器省略 v2
            enableV2Signing = true
            enableV3Signing = false
        }
    }

    androidResources {
        // 仅中文：滤掉依赖库的其他语种资源，避免全量翻译撑大资源表
        localeFilters += listOf("zh")
    }

    buildTypes {
        release {
            optimization {
                // 优化与资源缩减；额外保留规则在 keepRules
                enable = true
            }
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // 调试变体可调试；基线配置以 release 为被测对象
            isDebuggable = true
        }
    }

    packaging {
        jniLibs {
            // 原生库不压缩，可 mmap 加载
            useLegacyPackaging = false
        }
        dex {
            // 定向压缩 DEX，减小分发体积
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                // Kotlin 模块元数据，各库必重复
                "META-INF/*.kotlin_module",
                // Kotlin 协程调试探针
                "META-INF/DebugProbesKt.bin",
                "DebugProbesKt.bin",
                // 常见的重复许可证文件
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                // 版本控制索引文件
                "META-INF/INDEX.LIST",
                // 第三方库签名文件
                "META-INF/*.SF",
                "META-INF/*.DSA",
                "META-INF/*.RSA",
                // AndroidX 版本属性，无需打包
                "META-INF/*.version",
                "META-INF/androidx/**",
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    testOptions {
        unitTests {
            // Preview 需要编译后的资源与主题
            isIncludeAndroidResources = true
            // android.util 桩返回默认值，日志分支可测
            isReturnDefaultValues = true
        }
    }
    sourceSets {
        getByName("androidTest") {
            // 真机测试复用单测的音频夹具，同一份样本不存两处
            assets.directories.add("src/test/resources")
        }
    }
    buildFeatures {
        compose = true
    }

    lint {
        // 仅打包 arm64，ChromeOS 非目标设备，仅关闭此项
        disable += "ChromeOsAbiSupport"
        // 定向抑制写在 lint.xml，不整体关闭检查
        lintConfig = file("lint.xml")
        // Lint Error 阻断构建，由 check 执行
        abortOnError = true
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        // 警告视为错误，弃用写法须当轮清理
        allWarningsAsErrors.set(true)
    }
}

// 启动配置：R8 重排 DEX，显式声明防行为漂移
baselineProfile {
    dexLayoutOptimization = true
}

// 统一产物命名
val apkVersionName = android.defaultConfig.versionName ?: "0.0.0"

// 原生库体积上限（字节），以 strip 后进包的大小为准。
// 解码器共用一个 so，新增格式必然长个：抬预算要与新增格式同一笔提交，并在提交信息里写明增量，
// 这样体积只会因为确实增加了功能而变化，不会被悄悄带大。
// 例外是量过的性能交易：解码核按文件开 -O2 换来 FLAC +46%、MP3 +18%、Opus CELT +13%，
// 代价约 28 KB。这类改动同样要与预算调整同一笔提交，并在注释里留下实测数字与收益比。
val nativeSizeBudget = mapOf(
    // Opus 的 CELT/SILK 核与规范表约占 48 KB；删除 AAC 核后实占 92 680 字节。
    // FLAC 热路径优化（LPC 1~12 阶展开、Rice 批量解码、PCM 按位深特化）另占约 4 KB。
    // 独占链路的双精度多相重采样核（Kaiser sinc 卷积 + JNI 入口，按 -O3 编）另占约 2.5 KB。
    // 等时层的暂停/恢复淡化（斜坡尾巴缓冲 + 采样域缩放）另占约 3 KB。
    // 传输丢失统计与线上负载审计（URB 完成结算、样本解码审计与宽限锁存）另占约 1.7 KB，
    // strip 后实测 21 168 字节，预算由 19 KB 调至 21 KB。
    // MP3 的快速 DCT（IMDCT 的 Lee 蝶形与多相合成 32 点 DCT）另占约 1.5 KB。
    // 解码核 -O2：FLAC 8 KB + MP3 11 KB + Opus 的 OpusMdct 9 KB，另 ALAC 的窗口取码 0.4 KB。
    // 内置 FDK-AAC 解码子集（LC/HE/LD/ELD/USAC/DRC/SAC，不编编码器）另占 605 KB。
    // strip 后整库实测 774 816 字节（8.5.1，AAC 浮点输出与 ADTS 同步之后；748 368 是 FDK 刚接入时的数），
    // 同口径的独立 so 为 731 KB，并库只省下约 4 KB 的固定开销。预算按实测由 760 KB 调至 784 KB。
    // 这组数只在带有损核的 full 版里出现，标准版按剔核后的实测值另设预算（见下）。
    "libechotide_codec.so" to 784 * 1024,
    "libechotide_usb_iso.so" to 21 * 1024,
    // 时频变换核：实数打包 FFT + NEON 蝶形 + 位反转与旋转因子表；并入响度计量核（BS.1770 滤波、K 加权与门限统计）后
    // 实测 60 520 字节，预算由 52 KB 调至 60 KB（+8 192 字节，实测净增 7 272 字节）。
    "libechotide_spectrum.so" to 60 * 1024,
)

/**
 * 标准版（不含有损核）的解码库预算。
 * 只留 FLAC / ALAC / APE / PCM 与重采样，strip 后实测 60 832 字节；预算 64 KB 留约 4.7 KB 余量。
 */
val nativeSizeBudgetLean = nativeSizeBudget + ("libechotide_codec.so" to 64 * 1024)

val nativeSizeBudgetInUse = if (lossyCodecs.get()) nativeSizeBudget else nativeSizeBudgetLean

val checkNativeSize = tasks.register("checkNativeSize") {
    description = "校验 strip 后的原生库体积未超出预算"
    val strippedLibDir = layout.buildDirectory.dir(
        "intermediates/stripped_native_libs/release/stripReleaseDebugSymbols/out/lib",
    )
    val budget = nativeSizeBudgetInUse
    val outputDir = strippedLibDir
    inputs.dir(strippedLibDir)
    doLast {
        val root = outputDir.get().asFile
        val exceeded = budget.mapNotNull { (name, limit) ->
            val library = root.walkTopDown().firstOrNull { it.name == name } ?: return@mapNotNull null
            val size = library.length()
            if (size <= limit) {
                null
            } else {
                "$name 为 $size 字节，超出预算 $limit（${size - limit} 字节）"
            }
        }
        if (exceeded.isNotEmpty()) {
            throw GradleException("原生库体积超出预算：\n" + exceeded.joinToString("\n"))
        }
    }
}

androidComponents {
    // Preview 任务须启用单测，开关已隐藏
    beforeVariants(selector().all()) { variant ->
        (variant as HasUnitTestBuilder).enableUnitTest = true
    }
    onVariants(selector().all()) { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set("EchoTideMusic-$apkVersionName-arm64-v8a.apk")
        }
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    // 体积门禁挂在发布产物之后：超预算即让整个构建失败
    finalizedBy(checkNativeSize)
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // 键值存储 DataStore
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.datastore.preferences)

    // Kotlin Serialization
    implementation(libs.kotlinx.serialization.json)

    // 在线音乐搜索网络请求
    implementation(libs.okhttp)

    // 收集基准与启动配置
    baselineProfile(project(":baselineprofile"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.org.json)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
