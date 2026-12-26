import com.android.build.api.dsl.TestExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Android 测试模块（如 baselineprofile）的公共约定：SDK 与 Java 版本同样取自版本目录，
 * 不在模块脚本里手写数字。
 */
class EchoTideAndroidTestConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.test")

            val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
            val compileSdkVersion = libs.findVersion("compileSdk").get().requiredVersion.toInt()
            val compileSdkMinorVersion = libs.findVersion("compileSdkMinor").get().requiredVersion.toInt()
            val minSdkVersion = libs.findVersion("minSdk").get().requiredVersion.toInt()
            val targetSdkVersion = libs.findVersion("targetSdk").get().requiredVersion.toInt()

            extensions.configure<TestExtension> {
                compileSdk = compileSdkVersion
                compileSdkMinor = compileSdkMinorVersion
                defaultConfig {
                    minSdk = minSdkVersion
                    targetSdk = targetSdkVersion
                    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_21
                    targetCompatibility = JavaVersion.VERSION_21
                }
                lint {
                    abortOnError = true
                    checkReleaseBuilds = false
                }
            }

            extensions.configure<KotlinAndroidProjectExtension> {
                compilerOptions {
                    allWarningsAsErrors.set(true)
                }
            }

            val rootDirPath = target.rootDir.absolutePath
            tasks.withType(Test::class.java).configureEach {
                systemProperty("echotide.rootDir", rootDirPath)
            }
        }
    }
}
