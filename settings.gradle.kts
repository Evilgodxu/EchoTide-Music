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
// 公共基础设施：崩溃日志与通用小工具
include(":core:common")
// 模型层：跨模块共享的纯数据定义
include(":core:model")
// 数据层：数据源、元数据、存储与仓库实现
include(":core:data")
// 通用界面层：主题、图标与无业务依赖的公共组件
include(":core:ui")
// 业务组件层：跨功能复用的封面组件、候选对话框与权限辅助
include(":core:components")
// 频谱分析页
include(":feature:spectrum")
// 设置页
include(":feature:settings")
// 元数据编辑页
include(":feature:metadata")
// 播放页
include(":feature:player")
// 音频内核：容器/解码/格式解析/PCM/重采样/USB 独占输出
include(":core:audio")
// 基准与启动配置生成模块，不参与打包
include(":baselineprofile")
