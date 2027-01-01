plugins {
    id("echotide.android.library")
}

android {
    namespace = "com.yichao.evilgodxu.core.permission"
}

dependencies {
    implementation(project(":core:common"))
    implementation(libs.kotlinx.coroutines.android)
}
