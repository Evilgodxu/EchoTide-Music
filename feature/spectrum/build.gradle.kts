plugins {
    id("echotide.android.compose")
}

android {
    namespace = "com.yichao.evilgodxu.feature.spectrum"
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:data"))
    implementation(project(":core:ui"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}