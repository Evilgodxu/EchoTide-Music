plugins {
    id("echotide.android.library")
}

// 仅用于 Debug 仪器测试临时编入有损核；Release 两个发布变体的开关固定，不读此属性
val debugLossyCodecs = providers.gradleProperty("echotide.lossyCodecs")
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
            }
        }
    }

    buildTypes {
        // 先建 fullRelease 再向 release 追加 OFF，避免 initWith 复制出同时含 ON/OFF 的 CMake 参数
        create("fullRelease") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            externalNativeBuild {
                cmake {
                    arguments += "-DECHOTIDE_LOSSY_CODECS=ON"
                }
            }
        }
        getByName("release") {
            externalNativeBuild {
                cmake {
                    arguments += "-DECHOTIDE_LOSSY_CODECS=OFF"
                }
            }
        }
        getByName("debug") {
            externalNativeBuild {
                cmake {
                    arguments += "-DECHOTIDE_LOSSY_CODECS=${if (debugLossyCodecs.get()) "ON" else "OFF"}"
                }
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
