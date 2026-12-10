cmake_minimum_required(VERSION 3.22.1)
project(echotide_native CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 只用 NDK 自带的 platform 头（linux/usbdevice_fs.h 给出 usbfs 的 URB 结构体与 ioctl 编号），
# 不引入任何第三方库：等时传输所需的全部 ABI 都在平台 sysroot 里
add_library(echotide_usb_iso SHARED
        echotide_usb_iso/UsbIsoStream.cpp
        echotide_usb_iso/jni_bridge.cpp)

# 异常关闭：本层所有失败路径都返回错误码，线程与等待设施直接用 pthread，不再引入 std 容器与
# std::thread——保留异常就得连带 libunwind 与 libc++abi 两整套栈展开逻辑（实测占最终产物三成）。
target_compile_options(echotide_usb_iso PRIVATE -Wall -Wextra -fno-exceptions)

# 静态 libc++ 的符号默认随本库一起导出，而导出符号是 --gc-sections 的根：不隐藏就等于
# 把 to_string、promise、timed_mutex 这些从未被调用的实现全部留进包里（实测占七成体积）。
# 故只导出 JNI 入口，其余本地化交给段回收；libm 实际一个符号都不引用，一并从依赖里去掉。
set_target_properties(echotide_usb_iso PROPERTIES
        CXX_VISIBILITY_PRESET hidden
        VISIBILITY_INLINES_HIDDEN ON)
target_link_options(echotide_usb_iso PRIVATE
        -Wl,--as-needed
        -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/echotide_usb_iso/export.map)

# ALAC 解码核：纯整数运算，帧间无状态，供播放与整轨分析两路复用
add_library(echotide_alac SHARED
        echotide_alac/AlacDecoderCore.cpp
        echotide_alac/jni_bridge.cpp)

# JVM 的 Int 溢出即回绕、shr 即算术右移，解码核与 Kotlin 实现逐位比对，故显式打开回绕；
# 调试配置默认 -O0，解码慢到影响试听与基准对照，这一核在调试包里也按 -O2 编译
target_compile_options(echotide_alac PRIVATE -Wall -Wextra -fno-exceptions -fwrapv
        $<$<CONFIG:Debug>:-O2>)

set_target_properties(echotide_alac PROPERTIES
        CXX_VISIBILITY_PRESET hidden
        VISIBILITY_INLINES_HIDDEN ON)
target_link_options(echotide_alac PRIVATE
        -Wl,--as-needed
        -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/echotide_alac/export.map)
