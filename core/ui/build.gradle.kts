import org.gradle.api.tasks.testing.Test

plugins {
    id("echotide.android.compose")
}

android {
    namespace = "com.yichao.evilgodxu.core.ui"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(libs.androidx.activity.compose)
    testImplementation(libs.junit)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.serialization.json)
}

tasks.withType<Test>().configureEach {
    // 允许命令行通过 -Dui.snapshot.* 指定自定义主题路径、输出目录与用例列表
    val keys = listOf("ui.snapshot.theme", "ui.snapshot.outDir", "ui.snapshot.cases")
    val forwarded = keys.filter { System.getProperties().containsKey(it) }.associateWith { System.getProperty(it) }
    if (forwarded.isNotEmpty()) systemProperties(forwarded)
}
