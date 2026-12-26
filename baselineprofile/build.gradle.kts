plugins {
    // 仅承载配置生成器，不参与打包；SDK 与 Java 版本由测试约定插件统一配置
    id("echotide.android.test")
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "com.yichao.evilgodxu.baselineprofile"

    // 以 app 的 release 变体为被测对象
    targetProjectPath = ":app"

    buildTypes {
        // 行为对齐 release，仅换调试签名
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
}

// 用已连接设备（API 34+）生成，故省略托管设备配置
dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.androidx.junit)
}
