plugins {
    id("echotide.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.yichao.evilgodxu.core.data"
}

dependencies {
    implementation(project(":core:model"))
    // 数据层经 CrashLogManager 记录容错日志，失败忽略工具来自公共模块
    implementation(project(":core:common"))
    // 播放状态与解码装配依赖音频内核
    implementation(project(":core:audio"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.org.json)
}