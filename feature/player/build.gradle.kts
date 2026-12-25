plugins {
    id("echotide.android.compose")
}

android {
    namespace = "com.yichao.evilgodxu.feature.player"
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:data"))
    implementation(project(":core:audio"))
    implementation(project(":core:common"))
    implementation(project(":core:ui"))
    implementation(project(":core:components"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:metadata"))
    implementation(libs.androidx.activity.compose)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}