import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Android 应用模块的公共约定：与库模块同源的 SDK 版本、Java 21 与 lint 基础项。
 * 签名、原生构建、打包裁剪等应用专属配置仍留在 app/build.gradle.kts。
 */
class EchoTideAndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.application")

            val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
            val compileSdkVersion = libs.findVersion("compileSdk").get().requiredVersion.toInt()
            val compileSdkMinorVersion = libs.findVersion("compileSdkMinor").get().requiredVersion.toInt()
            val minSdkVersion = libs.findVersion("minSdk").get().requiredVersion.toInt()
            val targetSdkVersion = libs.findVersion("targetSdk").get().requiredVersion.toInt()

            extensions.configure<ApplicationExtension> {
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
                    // Lint Error 阻断构建，由 check 执行；发布前单独跑 lintRelease
                    abortOnError = true
                    checkReleaseBuilds = false
                }
            }

            // 提供仓库根路径给跨模块共享夹具测试，避免依赖 ../ 相对当前模块工作目录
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