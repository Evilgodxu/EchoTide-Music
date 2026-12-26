import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Android 库模块的公共约定：SDK 版本、Java 21、警告视为错误与 lint 基础项。
 * 各模块的 build.gradle.kts 只保留自己的 namespace 与依赖，不再重复这些版本号。
 */
class EchoTideAndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.library")

            val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
            val compileSdkVersion = libs.findVersion("compileSdk").get().requiredVersion.toInt()
            val compileSdkMinorVersion = libs.findVersion("compileSdkMinor").get().requiredVersion.toInt()
            val minSdkVersion = libs.findVersion("minSdk").get().requiredVersion.toInt()
            val targetSdkVersion = libs.findVersion("targetSdk").get().requiredVersion.toInt()

            extensions.configure<LibraryExtension> {
                compileSdk = compileSdkVersion
                compileSdkMinor = compileSdkMinorVersion
                defaultConfig {
                    minSdk = minSdkVersion
                    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_21
                    targetCompatibility = JavaVersion.VERSION_21
                }
                lint {
                    // Lint Error 阻断构建，由 check 执行；发布前单独跑 lintRelease
                    abortOnError = true
                    checkReleaseBuilds = false
                }
                testOptions {
                    unitTests {
                        isIncludeAndroidResources = true
                        isReturnDefaultValues = true
                    }
                }
            }

            val rootDirPath = target.rootDir.absolutePath
            tasks.withType(Test::class.java).configureEach {
                systemProperty("echotide.rootDir", rootDirPath)
            }

            extensions.configure<KotlinAndroidProjectExtension> {
                compilerOptions {
                    // 警告视为错误，弃用写法须当轮清理
                    allWarningsAsErrors.set(true)
                }
            }
        }
    }
}