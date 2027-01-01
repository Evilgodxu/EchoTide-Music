plugins {
    id("echotide.android.library")
}

android {
    namespace = "com.yichao.evilgodxu.core.common"
}

dependencies {
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
