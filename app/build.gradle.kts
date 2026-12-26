import com.android.build.api.variant.HasUnitTestBuilder
import java.io.FileInputStream
import java.util.Collections
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

plugins {
    id("echotide.android.application")
    alias(libs.plugins.androidx.baselineprofile)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}
val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localProperties.load(FileInputStream(localPropertiesFile))
}
// 有损解码核开关：CMake 在 :core:audio 中编译，这里按同一属性选择原生库体积预算
val lossyCodecs = providers.gradleProperty("echotide.lossyCodecs")
    .map { it.trim().toBoolean() }
    .orElse(false)
android {
    namespace = "com.yichao.evilgodxu"
    defaultConfig {
        applicationId = "com.yichao.evilgodxu"
        versionCode = 191
        versionName = "10.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // 仅打包 arm64
            abiFilters += listOf("arm64-v8a")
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
                enable = true
            }
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            isDebuggable = true
        }
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        dex {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "META-INF/*.kotlin_module",
                "META-INF/DebugProbesKt.bin",
                "DebugProbesKt.bin",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                "META-INF/INDEX.LIST",
                "META-INF/*.SF",
                "META-INF/*.DSA",
                "META-INF/*.RSA",
                "META-INF/*.version",
                "META-INF/androidx/**",
            )
        }
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }
    buildFeatures {
        compose = true
    }
    lint {
        disable += "ChromeOsAbiSupport"
        lintConfig = file("lint.xml")
    }
}
baselineProfile {
    dexLayoutOptimization = true
}
val apkVersionName = android.defaultConfig.versionName ?: "0.0.0"
val nativeSizeBudget = mapOf(
    "libechotide_codec.so" to 784 * 1024,
    "libechotide_usb_iso.so" to 21 * 1024,
    "libechotide_spectrum.so" to 60 * 1024,
)
val nativeSizeBudgetLean = nativeSizeBudget + ("libechotide_codec.so" to 64 * 1024)
val nativeSizeBudgetInUse = if (lossyCodecs.get()) nativeSizeBudget else nativeSizeBudgetLean
val checkNativeSize = tasks.register("checkNativeSize") {
    description = "校验发布 APK 内 strip 后的原生库体积未超出预算"
    dependsOn("packageRelease")
    val releaseApk = layout.buildDirectory.file(
        "outputs/apk/release/EchoTideMusic-${android.defaultConfig.versionName}-arm64-v8a.apk",
    )
    val budget = nativeSizeBudgetInUse
    doLast {
        val apk = releaseApk.get().asFile
        if (!apk.isFile) throw GradleException("未找到待校验发布包 ${apk.absolutePath}")
        val sizes = ZipFile(apk).use { zip ->
            Collections.list(zip.entries()).asSequence()
                .filter { e: ZipEntry -> e.name.startsWith("lib/arm64-v8a/") && e.name.endsWith(".so") }
                .associate { e: ZipEntry -> e.name.substringAfterLast('/') to e.size }
        }
        val missing = budget.keys.filter { it !in sizes }
        if (missing.isNotEmpty()) {
            throw GradleException("发布包 ${apk.name} 缺少原生库：${missing.joinToString()}")
        }
        val exceeded = budget.mapNotNull { (name, limit) ->
            val size = sizes.getValue(name)
            if (size <= limit) null else "$name 为 $size 字节，超出预算 $limit（${size - limit} 字节）"
        }
        if (exceeded.isNotEmpty()) {
            throw GradleException("原生库体积超出预算：\n" + exceeded.joinToString("\n"))
        }
    }
}
androidComponents {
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
    finalizedBy(checkNativeSize)
}
dependencies {
    androidTestImplementation(libs.androidx.test.runner)
    implementation(project(":core:audio"))
    implementation(project(":core:common"))
    implementation(project(":core:data"))
    implementation(project(":core:model"))
    implementation(project(":core:permission"))
    implementation(project(":core:ui"))
    implementation(project(":feature:home"))
    implementation(project(":feature:metadata"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:spectrum"))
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
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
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
