plugins {
    `kotlin-dsl`
}

group = "com.yichao.evilgodxu.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // 约定插件只编译期引用 AGP 与 KGP 的扩展类型，运行时由主构建提供
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "echotide.android.application"
            implementationClass = "EchoTideAndroidApplicationConventionPlugin"
        }
        register("androidCompose") {
            id = "echotide.android.compose"
            implementationClass = "EchoTideAndroidComposeConventionPlugin"
        }
        register("androidLibrary") {
            id = "echotide.android.library"
            implementationClass = "EchoTideAndroidLibraryConventionPlugin"
        }
    }
}