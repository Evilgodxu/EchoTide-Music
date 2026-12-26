pluginManagement {
    // 约定插件（SDK / Compose / lint 统一配置）
    includeBuild("build-logic")
    // 巡检插件从 ~/.m2 消费，改动后重新发布
    repositories {
        mavenLocal()
        // 腾讯云镜像聚合 Google 与 Maven 仓库
        maven { url = uri("https://mirrors.cloud.tencent.com/nexus/repository/maven-public/") }
        // Gradle 插件门户
        maven { url = uri("https://mirrors.cloud.tencent.com/nexus/repository/gradle-plugins/") }
    }
}

plugins {
    // 版本巡检，版本号须与 version.txt 一致
    id("de.fayard.refreshVersions") version "1.0.1"
}

refreshVersions {
    // 只接受正式版：带连字符的后缀一律滤除
    rejectVersionIf {
        candidate.value.contains('-')
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("https://mirrors.cloud.tencent.com/nexus/repository/maven-public/") }
    }
}

rootProject.name = "EchoTideMusic"
include(":app")
// 纯 Kotlin 跨层共享模型与策略
include(":core:model")
// 平台基础工具与崩溃日志
include(":core:common")
// 平台权限判断与权限界面辅助
include(":core:permission")
// 音频内核：容器/解码/DSP 分析/PCM/重采样/USB 输出与原生库
include(":core:audio")
// 数据层：仓库、数据源、持久化与播放状态
include(":core:data")
// 通用界面层：主题、图标与无业务数据依赖的公共组件
include(":core:ui")
// 首页与播放常驻主舞台
include(":feature:home")
// 设置页
include(":feature:settings")
// 元数据编辑页
include(":feature:metadata")
// 频谱分析页
include(":feature:spectrum")
// 基准与启动配置生成模块，不参与打包
include(":baselineprofile")
