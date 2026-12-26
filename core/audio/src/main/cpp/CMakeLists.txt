# 版本区间写法：下界是这套脚本用到的最低能力，上界跟 AGP 固定的工具链一致。
# CMake 4 起不再兼容 cmake_minimum_required(<3.5) 的工程，别把下界往回退。
cmake_minimum_required(VERSION 3.22.1...4.4)
project(echotide_native LANGUAGES CXX)

# 共用配置：C++23、隐藏符号、只导出 JNI 入口。
# 新增库只要调一次，不会漏掉符号可见性或导出范围——这两项漏一项，静态 libc++ 的
# 未调用实现就会被当作 --gc-sections 的根留在包里（实测能占七成体积）。
function(echotide_configure_shared_library target export_map)
    # C++23 是当前已发布的稳定标准：C++26 的 ISO 草案投票 2026-10 被否，
    # 且没有编译器完整实现，不跟。关掉扩展只写标准写法，不写任何兼容层。
    # -Qn：不写编译器版本横幅（.comment），进包体积里纯属元数据。
    # Clang 对 armv8-a（非 LSE）基线默认开 outline atomics（LLVM D93585），
    # 会把 compiler-rt 的 outline_atomic_* 与 LSE 探测（含一个载入期构造函数）
    # 链进每个用到原子操作的 so；这两层只有环形缓冲的几个索引，内联 LL/SC 足够。
    target_compile_options(${target} PRIVATE -Qn -mno-outline-atomics)
    target_compile_features(${target} PRIVATE cxx_std_23)
    set_target_properties(${target} PROPERTIES
            CXX_EXTENSIONS OFF
            CXX_VISIBILITY_PRESET hidden
            VISIBILITY_INLINES_HIDDEN ON)
    # LINKER: 前缀把参数原样交给链接器，不再手工拼 -Wl,
    # 非 Debug 链接即去调试段与多余符号：库模块 AAR 里的 jniLibs 对消费方是预编译库，app 不会再代为 strip
    target_link_options(${target} PRIVATE
            LINKER:--as-needed
            "$<$<NOT:$<CONFIG:Debug>>:LINKER:-s>"
            LINKER:--version-script=${CMAKE_CURRENT_SOURCE_DIR}/${export_map}
            ${ARGN})
endfunction()

# 只用 NDK 自带的 platform 头（linux/usbdevice_fs.h 给出 usbfs 的 URB 结构体与 ioctl 编号），
# 不引入任何第三方库：等时传输所需的全部 ABI 都在平台 sysroot 里
add_library(echotide_usb_iso SHARED
        echotide_usb_iso/UsbIsoStream.cpp
        echotide_usb_iso/jni_bridge.cpp)

# 异常关闭：本层所有失败路径都返回错误码，线程与等待设施直接用 pthread，不再引入 std 容器与
# std::thread——保留异常就得连带 libunwind 与 libc++abi 两整套栈展开逻辑（实测占最终产物三成）。
# 与解码库同一套精简策略：不开异常与 RTTI、不生成栈回溯表（这一层没有异常，
# 也就不需要 .eh_frame）；实测这两项占本库进包体积的一成。
target_compile_options(echotide_usb_iso PRIVATE
        -Wall -Wextra
        -fno-exceptions -fno-rtti
        -fno-unwind-tables -fno-asynchronous-unwind-tables)
echotide_configure_shared_library(echotide_usb_iso echotide_usb_iso/export.map
        LINKER:--gc-sections
        LINKER:--exclude-libs,ALL)

# —— 解码库 ——
#
# 全部解码器共用一个 so：libc++ 的 new/delete、异常表、符号表这些固定开销只付一次，
# 新增格式只需往源码列表里加文件，不新增库、不重复这些开销。
# 新增解码器约定：
#   1. 解码实现放 echotide_codec/<format>/，只依赖 codec_common 里的位流、PCM 写出与状态码；
#   2. 不用 new/delete、异常、RTTI、std 容器与 iostream，内存走 malloc/free；
#   3. JNI 入口加在 echotide_codec/jni_bridge.cpp，导出范围由 export.map 限定。
#
# 有损解码核默认不入库：MP3 / Opus / AAC 在 Android 上都有平台 MediaCodec 可用，
# 自研核只是可选的音质与位深路径。默认包只带无损核（FLAC / ALAC / APE / PCM / AIFF-C），
# 想拿到有损自研核，用 -Pechotide.lossyCodecs=true（或把 gradle.properties 里同名项改 true）重编。
# 关掉时对应 JNI 入口整块不编，Kotlin 侧经 NativeCodec.lossyCodecsBuilt() 询问后改走平台。
option(ECHOTIDE_LOSSY_CODECS "编入 MP3 / Opus / AAC 三个有损解码核" OFF)

add_library(echotide_codec SHARED
        echotide_codec/jni_bridge.cpp
        echotide_codec/codec_common/PcmWriter.cpp
        echotide_codec/alac/AlacDecoderCore.cpp
        echotide_codec/ape/ApeDecoderCore.cpp
        echotide_codec/flac/FlacDecoderCore.cpp
        echotide_codec/pcm/PcmDecoderCore.cpp
        echotide_codec/resample/ResamplerCore.cpp)

if(ECHOTIDE_LOSSY_CODECS)
    target_sources(echotide_codec PRIVATE
            echotide_codec/mp3/Mp3DecoderCore.cpp
            echotide_codec/mp3/Mp3Tables.cpp
            echotide_codec/opus/OpusCelt.cpp
            echotide_codec/opus/OpusDecoderCore.cpp
            echotide_codec/opus/OpusMdct.cpp
            echotide_codec/opus/OpusPacket.cpp
            echotide_codec/opus/OpusPlc.cpp
            echotide_codec/opus/OpusRangeDecoder.cpp
            echotide_codec/opus/OpusSilk.cpp
            echotide_codec/opus/OpusTables.cpp
            echotide_codec/opus/SilkTables.cpp
            echotide_codec/aac/AacDecoderCore.cpp)
    # JNI 桥与 Kotlin 侧按这一位判断入口是否存在，两边口径必须是同一个开关
    target_compile_definitions(echotide_codec PRIVATE ECHOTIDE_LOSSY_CODECS=1)
endif()

# 体积优先：-Os 而不是 -O2；不开异常与 RTTI 即不生成 .eh_frame 与类型信息；
# JVM 的 Int 溢出即回绕，解码算术要逐位对齐，故显式打开回绕。
# 调试配置默认 -O0，解码慢到影响试听与基准对照，这一库在调试包里也按 -O2 编译。
target_compile_options(echotide_codec PRIVATE
        -Wall -Wextra -Os
        -fno-exceptions -fno-rtti
        -fno-unwind-tables -fno-asynchronous-unwind-tables
        -fwrapv
        $<$<CONFIG:Debug>:-O2>)
echotide_configure_shared_library(echotide_codec echotide_codec/export.map
        LINKER:--gc-sections
        LINKER:--exclude-libs,ALL)
set_property(TARGET echotide_codec PROPERTY INTERPROCEDURAL_OPTIMIZATION TRUE)

# —— AAC：vendored FDK 解码子集 ——
#
# 属有损核，随 ECHOTIDE_LOSSY_CODECS 开关进出。
# 只解不编：库里放的是 libAACdec 与其解码链路依赖（SBR、传输、PCM、工具、SYS、
# 算术编码、DRC、MPEG Surround），编码器与 xHE 编码器整块不入库。
# 上游文件保持原样（含 NOTICE），改动能不进上游；本库自己的形状全在 aac/AacDecoderCore。
# 源码量一百多个文件且随上游版本整块替换，这里按目录整取，不逐个手写列表。
if(ECHOTIDE_LOSSY_CODECS)
    set(FDK_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/echotide_codec/aac/fdk)
    # 只取各模块 src 目录本层的实现：arm/、mips/、x86/ 等子目录是按目标架构按需 include 的，
    # 单独编译会直接报错（"Do not compile this file separately"）。
    file(GLOB FDK_SOURCES CONFIGURE_DEPENDS
            ${FDK_ROOT}/libAACdec/src/*.cpp
            ${FDK_ROOT}/libSBRdec/src/*.cpp
            ${FDK_ROOT}/libMpegTPDec/src/*.cpp
            ${FDK_ROOT}/libPCMutils/src/*.cpp
            ${FDK_ROOT}/libFDK/src/*.cpp
            ${FDK_ROOT}/libSYS/src/*.cpp
            ${FDK_ROOT}/libArithCoding/src/*.cpp
            ${FDK_ROOT}/libDRCdec/src/*.cpp
            ${FDK_ROOT}/libSACdec/src/*.cpp)
    target_sources(echotide_codec PRIVATE ${FDK_SOURCES})
    target_include_directories(echotide_codec PRIVATE
            ${FDK_ROOT}
            ${FDK_ROOT}/libAACdec/include
            ${FDK_ROOT}/libSBRdec/include
            ${FDK_ROOT}/libMpegTPDec/include
            ${FDK_ROOT}/libPCMutils/include
            ${FDK_ROOT}/libFDK/include
            ${FDK_ROOT}/libSYS/include
            ${FDK_ROOT}/libArithCoding/include
            ${FDK_ROOT}/libDRCdec/include
            ${FDK_ROOT}/libSACdec/include)
    # 上游代码不按本库的口径写，警示一律关掉；构建日期串是上游的差异检测用，进包即元数据，去掉。
    # 不给 FDK 单独升 -O2：真机（SD778G）实测整曲分析 1087 ms(-Os) 对 1117 ms(-O2)，
    # 差异在抖动范围内，热循环已在 -Os 下被充分展开，不值得为此多背约 100 KB。
    set_source_files_properties(${FDK_SOURCES} PROPERTIES
            COMPILE_OPTIONS "-w;-DSUPPRESS_BUILD_DATE_INFO")
endif()

# —— 频谱库 ——
#
# 时频变换与解码器分库：频谱页才用得到，不随播放链路一起常驻；
# 这颗核是纯浮点热循环，按 -O3 编，体积远小于解码库，无需按文件细分优化档位。
add_library(echotide_spectrum SHARED
        echotide_spectrum/SpectrumFft.cpp
        echotide_spectrum/SpectrumPcm.cpp
        echotide_spectrum/LoudnessCore.cpp
        echotide_spectrum/jni_bridge.cpp)

# 与解码库同一套精简策略：没有异常路径，也不保留栈回溯表
target_compile_options(echotide_spectrum PRIVATE
        -Wall -Wextra -O3
        -fno-exceptions -fno-rtti
        -fno-unwind-tables -fno-asynchronous-unwind-tables)
echotide_configure_shared_library(echotide_spectrum echotide_spectrum/export.map
        LINKER:--gc-sections
        LINKER:--exclude-libs,ALL)

# 重采样的卷积是热循环，逐样本数十次双精度乘加：体积导向的 -Os 会把速率压掉一半以上。
# 只这一份源码按 -O3 编，其余解码路径继续 -Os。
set_source_files_properties(echotide_codec/resample/ResamplerCore.cpp
        PROPERTIES COMPILE_OPTIONS "-O3")

# 帧解码主循环对 -Os 的保守优化高度敏感：真机（SD778G）实测 FLAC 464x→678x、
# MP3 281x→330x、Opus 的 CELT 路径 262x→295x，代价是三个 TU 的 text 段共增约 28KB。
# 只放确实吃满热循环的文件；PcmWriter 同样开 -O2 实测零收益、反增 2.5KB，保持 -Os。
# Opus 的增益几乎全在 OpusMdct.cpp：只给它开就能拿到 CELT 的全部提升，其余文件开 -O2
# 只多 3% 却多 26KB。ALAC 改走 64 位窗口取码后 -O2 只再多 0.6%，故不含在内。
# APE 的逐符号范围解码含整数除法，高阶 NN 滤波是密集点积，同样按 -O2 编。
# 有损文件只在开关打开时存在，按同一份口径跟着进列表。
set(ECHOTIDE_HOT_LOOPS
        echotide_codec/flac/FlacDecoderCore.cpp
        echotide_codec/ape/ApeDecoderCore.cpp)
if(ECHOTIDE_LOSSY_CODECS)
    list(APPEND ECHOTIDE_HOT_LOOPS
            echotide_codec/mp3/Mp3DecoderCore.cpp
            echotide_codec/opus/OpusMdct.cpp)
endif()
set_source_files_properties(${ECHOTIDE_HOT_LOOPS} PROPERTIES COMPILE_OPTIONS "-O2")
# 全量 LTO 对 Opus 热路径约有 1µs 收益，但会让 OpusCelt 的浮点收缩方式变化，
# 24,504,336 个 16bit 样本里有 8,465 个差 1 LSB；OpusCelt 排除后输出保持逐字节一致。
if(ECHOTIDE_LOSSY_CODECS)
    set_source_files_properties(echotide_codec/opus/OpusCelt.cpp PROPERTIES COMPILE_OPTIONS "-fno-lto")
endif()
