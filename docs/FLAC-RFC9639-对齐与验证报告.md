# FLAC RFC 9639 对齐与验证报告

日期：2026-12-21  
范围：FLAC 解析/解码按 RFC 9639 对齐后的正确性与性能验证

## 1. 对齐内容

- 解析层校验 STREAMINFO 块长范围（16–65535、最小块长不大于最大块长）与采样率上限（1,048,575 Hz）。
- 校验元数据块类型 127 禁用、SEEKTABLE/VORBIS_COMMENT 唯一性；SEEKTABLE 长度、递增去重、占位点位置、样本号范围及目标帧头一致性。
- 校验帧编码编号最短形式与位宽上限（固定块帧号 6 字节/31 位，变长流样本号 7 字节/36 位）、首帧起始样本号为 0、帧尾样本不超过总样本数。
- Ogg FLAC 映射校验：51 字节映射头、版本 1.0、头部包计数与 STREAMINFO 末块位一致性、头部包单块与末块标记、首页独占 79 字节、头部页 granule 为 0、首音频包另起新页；分析入口跳过头部元数据包。
- 原生解码核校验：残差分区大小须严格大于预测阶数；残差折叠值不得达到或超过 `0xFFFFFFFF`；非常规采样率字段不得为 0；编码编号最短形式与位宽限制。
- 写入端拒绝超过 24 位块长上限的元数据块，不再截断写出损坏块。

## 2. 验证环境

| 项目 | 配置 |
| --- | --- |
| 真机 | 2107119DC，Android 14，无线 ADB |
| 应用 | 8.8.0 debug，arm64-v8a |
| 官方参考库 | [xiph/flac](https://github.com/xiph/flac) tag `1.5.0`，Release 静态库 `libFLAC.a` |
| 交叉编译 | NDK 30.0.16248370，CMake 4.1.2，`arm64-v8a`，`WITH_OGG=OFF`、`BUILD_CXXLIBS=OFF` |
| 主机验证 | JDK 21，Gradle Wrapper |

## 3. 正确性验证

### 3.1 主机

- `./gradlew :app:testDebugUnitTest`：全部通过，包含新增的 FLAC 解析、SEEKTABLE、编码编号、Ogg FLAC 映射与元数据块长度保护单测。
- `./gradlew :app:assembleDebug :app:compileDebugAndroidTestKotlin :app:lintDebug`：通过，Lint 0 error / 0 warning。

### 3.2 真机

`FlacNativeDecoderTest` 在 2107119DC 上 **9/9 通过**，覆盖：

- 官方一致性测试集 PCM 摘要与 STREAMINFO 校验；
- 自研夹具与参考 PCM 逐字节一致，平台 FLAC 解码器反向验证夹具合法；
- 32 位立体声中/侧子帧（33 位侧声道）；
- 损坏帧重同步与静音回填；
- 新增非法帧拒收：残差分区不大于预测阶数、残差折叠值越过 32 位有符号范围。

## 4. 性能验证

### 4.1 自研核与官方 libFLAC 1.5.0 对比

方法：

- 官方库使用流式解码 API，输入为内存回调，关闭 MD5 校验，不写文件；3 轮 warmup，每组 8 轮、重复 3 组取最好成绩。
- 自研核使用 App 内 `FlacDecodeBenchmarkTest`，同样为 3 轮 warmup、每组 8 轮、重复 3 组取最好；只解帧口径包含每帧一次 JNI 调用，另列解帧+PCM 口径。
- 四份夹具与 App 基准共用：`conformance-lpc.flac`、`conformance-partitions.flac`、`conformance-wasted.flac`、`flac-stereo32-midside.flac`。

| 夹具 | 规格 | 帧数 | 自研只解帧 | 自研解帧+PCM | 官方 libFLAC 流解码 |
| --- | --- | ---: | --- | --- | --- |
| `conformance-lpc.flac` | 16 bit / 44.1 kHz / 2 ch / 5.0 s | 48 | 101.96 µs/帧（1012× 实时） | 109.59 µs/帧 | 102.30 µs/帧（1009× 实时） |
| `conformance-partitions.flac` | 16 bit / 44.1 kHz / 2 ch / 5.5 s | 60 | 93.25 µs/帧（985× 实时） | 102.53 µs/帧 | 91.39 µs/帧（1005× 实时） |
| `conformance-wasted.flac` | 16 bit / 44.1 kHz / 2 ch / 4.9 s | 426 | 11.56 µs/帧（1005× 实时） | 12.89 µs/帧 | 9.47 µs/帧（1227× 实时） |
| `flac-stereo32-midside.flac` | 32 bit / 44.1 kHz / 2 ch / 0.2 s | 4 | 43.22 µs/帧（1075× 实时） | 47.90 µs/帧 | 46.96 µs/帧（989× 实时） |

结果：自研核与官方 libFLAC 1.5.0 处于同一水平；`wasted` 夹具的差距来自每帧一次 JNI 调用的固定开销，`stereo32-midside` 自研核略快。

### 4.2 频谱与响度（真机）

120 秒 FLAC（48 kHz / 立体声 16 bit）走 App 现有基准：

| 基准 | 结果 |
| --- | --- |
| 响度分析 `ReplayGainBenchmarkTest` | 651 ms（184× 实时） |
| 频谱端到端 `SpectrumAnalysisBenchmarkTest` | 609 ms（197× 实时），估算解码速率 222× 实时，矩阵 1406 × 512 |
| 单窗原生 FFT | 单线程 40.8 ms，7 线程 19.0 ms |
| 120 秒立体声 16 bit 切片与解交织 | 112 ms（1070× 实时） |

说明：官方 libFLAC 只提供 FLAC 解码，频谱与响度使用 App 自带基准测量，未与外部库对比。

## 5. 说明与限制

- 自研解码基准为 App 内 JNI 每帧调用口径，官方基准为纯 C 流式回调口径，两者存在固定调用开销差异。
- 官方基准关闭 MD5 校验且不落盘，与自研核“只解帧”口径一致。
- 频谱与响度 120 秒夹具：`06-FLAC-16bit.flac` 现由 `tools/testdata/generate_loudness.py` 默认标准合成源直接生成 120 秒版本，本地生成后用 `push.ps1` 推送，不入库。
- 本报告只记录本次实际执行过的验证；未覆盖超大 SEEKTABLE 的打开耗时专项测量。

## 6. 复现入口

- 主机：`./gradlew :core:audio:testDebugUnitTest :core:audio:assembleDebug :core:audio:assembleDebugAndroidTest`
- 真机基准（`:core:audio` 模块仪器测试包已安装，或用 `:core:audio:connectedDebugAndroidTest` 执行）：

```text
adb shell am instrument -w -e class com.yichao.evilgodxu.core.audio.FlacDecodeBenchmarkTest com.yichao.evilgodxu.core.audio.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class com.yichao.evilgodxu.core.audio.flac.FlacNativeDecoderTest com.yichao.evilgodxu.core.audio.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class com.yichao.evilgodxu.core.audio.ReplayGainBenchmarkTest,com.yichao.evilgodxu.core.audio.SpectrumAnalysisBenchmarkTest com.yichao.evilgodxu.core.audio.test/androidx.test.runner.AndroidJUnitRunner
```

- 官方库基准：官方源码快照放本机 `Tmp/official-flac-1.5.0/`（BSD-3-Clause，不入库），基准源码 `tools/flac-bench/libflac_bench.c` 与交叉编译脚本 `tools/flac-bench/build.ps1` 为本地工具（不入库）；编译产物写入 `tools/flac-build-arm64/`（本地忽略目录）。
