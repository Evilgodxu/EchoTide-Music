plugins {
    id("echotide.android.library")
}

android {
    namespace = "com.yichao.evilgodxu.core.common"
}

dependencies {
    // 模块只放 Android 平台基础之上、不依赖任何业务数据的公共工具（崩溃日志、失败忽略、包信息）
}