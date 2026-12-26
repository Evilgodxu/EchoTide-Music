plugins {
    id("echotide.android.library")
}

// 有损解码核开关与 app 共用同一属性：此处控制 CMake 是否编入自研 MP3/Opus/AAC 核，app 据此选体积预算
val lossyCodecs = providers.gradleProperty("echotide.lossyCodecs")
    .map { it.trim().toBoolean() }
    .orElse(false)

android {
    namespace = "com.yichao.evilgodxu.core.audio"
    lint {
        disable += "ChromeOsAbiSupport"
    }
    ndkVersion = "30.0.16248370"

    defaultConfig {
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_static"
                arguments += "-DECHOTIDE_LOSSY_CODECS=${if (lossyCodecs.get()) "ON" else "OFF"}"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.4.5"
        }
    }

    sourceSets {
        getByName("androidTest") {
            assets.directories.add("src/test/resources")
        }
    }
}

dependencies {
    androidTestImplementation(libs.androidx.test.runner)
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
}
