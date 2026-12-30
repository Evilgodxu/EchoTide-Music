plugins {
    id("echotide.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.yichao.evilgodxu.core.data"
    sourceSets {
        getByName("test") {
            resources.directories.add(rootProject.file("core/audio/src/test/resources").absolutePath)
        }
    }
}

dependencies {
    androidTestImplementation(libs.androidx.test.runner)
    implementation(project(":core:audio"))
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:permission"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.androidx.javascriptengine)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.org.json)
    androidTestImplementation(libs.androidx.junit)
}
