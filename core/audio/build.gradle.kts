plugins {
    id("echotide.android.library")
}

android {
    namespace = "com.yichao.evilgodxu.core.audio"
}

dependencies {
    // 曲目模型（MusicTrack 等）与输出设备/信号链路模型
    // 崩溃日志与失败忽略工具
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    // Uri / ContextCompat / IntentCompat
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}