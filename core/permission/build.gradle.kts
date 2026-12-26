plugins {
    id("echotide.android.compose")
}

android {
    namespace = "com.yichao.evilgodxu.core.permission"
}

dependencies {
    implementation(project(":core:common"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
}
