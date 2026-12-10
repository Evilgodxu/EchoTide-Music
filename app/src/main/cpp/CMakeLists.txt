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

# —— 解码库 ——
#
# 全部解码器共用一个 so：libc++ 的 new/delete、异常表、符号表这些固定开销只付一次，
# 新增格式只需往源码列表里加文件，不新增库、不重复这些开销。
# 新增解码器约定：
#   1. 解码实现放 echotide_codec/<format>/，只依赖 codec_common 里的位流、PCM 写出与状态码；
#   2. 不用 new/delete、异常、RTTI、std 容器与 iostream，内存走 malloc/free；
#   3. JNI 入口加在 echotide_codec/jni_bridge.cpp，导出范围由 export.map 限定。
add_library(echotide_codec SHARED
        echotide_codec/jni_bridge.cpp
        echotide_codec/codec_common/PcmWriter.cpp
        echotide_codec/alac/AlacDecoderCore.cpp
        echotide_codec/flac/FlacDecoderCore.cpp)

# 体积优先：-Os 而不是 -O2；不开异常与 RTTI 即不生成 .eh_frame 与类型信息；
# JVM 的 Int 溢出即回绕，解码算术要逐位对齐，故显式打开回绕。
# 调试配置默认 -O0，解码慢到影响试听与基准对照，这一库在调试包里也按 -O2 编译。
target_compile_options(echotide_codec PRIVATE
        -Wall -Wextra -Os
        -fno-exceptions -fno-rtti
        -fno-unwind-tables -fno-asynchronous-unwind-tables
        -fwrapv
        $<$<CONFIG:Debug>:-O2>)

set_target_properties(echotide_codec PROPERTIES
        CXX_VISIBILITY_PRESET hidden
        VISIBILITY_INLINES_HIDDEN ON)
target_link_options(echotide_codec PRIVATE
        -Wl,--as-needed
        -Wl,--gc-sections
        -Wl,--exclude-libs,ALL
        -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/echotide_codec/export.map)
