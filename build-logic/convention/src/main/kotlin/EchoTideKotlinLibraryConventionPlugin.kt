import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/**
 * 纯 Kotlin/JVM 库模块约定：不含 Android 资源与框架类型的模块优先用 JVM 库，
 * 避免引入 Android 模块与设备/模拟器变体开销。
 */
class EchoTideKotlinLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("java-library")
            pluginManager.apply("org.jetbrains.kotlin.jvm")

            extensions.configure<JavaPluginExtension> {
                sourceCompatibility = JavaVersion.VERSION_21
                targetCompatibility = JavaVersion.VERSION_21
            }

            extensions.configure<KotlinJvmProjectExtension> {
                jvmToolchain(21)
                compilerOptions {
                    jvmTarget.set(JvmTarget.JVM_21)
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
