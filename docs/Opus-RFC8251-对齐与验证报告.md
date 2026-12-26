# Opus RFC 8251 对齐与自研核优化验证报告

日期：2026-12-22  
范围：Opus（SILK / CELT）自研解码核按 RFC 8251 对齐及其后续性能优化的正确性与性能验证

## 1. 对齐内容

- **立体声状态（RFC 8251 §3）**：解码器重置时清空立体声预测与 mid/side 历史；单声道与立体声切换只重置侧声道与预测状态，不再清空 `sMid` 历史样本，与参考实现 `silk_Decode` 的切换路径一致。
- **填充解析（§4）**：`code 3` 包的填充长度改为直接按剩余长度递减，逐字节检查下溢；超大填充包不再发生 32 位累加溢出与越界读，畸形包按非法包拒绝。
- **重采样缓冲（§5）**：分数插值缓冲按 `2 * batch + FIR 阶数` 以 `int16` 分配；批次间尾部搬移改用 `memmove`，短批次重叠时结果正确。
- **逆增益计算（§6）**：逆预测增益的系数迭代使用饱和减法与 64 位舍入右移，`RshiftRound64` 返回 `int64_t` 后再做 32 位范围判定，不再被截断；越界或不稳定滤波器按参考实现拒绝。
- **NLSF 解码（§7）**：安全化 20 轮未收敛时的回退分支补齐为插入排序 + 重新推开，相邻系数间距使用 16 位饱和加法，避免回绕导致越界访问。
- **频带能量上限（§8）**：对数域频带能量在取指数前钳制到 32，避免转线性后溢出为无穷或 NaN。
- **Hybrid 折叠（§9）**：首个 CELT 频带不足以折叠第二个频带时按参考实现复制首段归一化数据，折叠上界同时限制在当前频带之前。
- **单声道下混（§10）**：输出声道为单声道时禁用 CELT 强度立体声的 180° 相位反转；SILK 单声道输出沿用 `sMid` 的一样本延迟后再重采样，与参考实现的缓冲路径一致。
- **帧长切换**：SILK 仅在内部采样率变化时重置合成状态，10 / 20 ms 帧长切换保留历史。

## 2. 验证环境

| 项目 | 配置 |
| --- | --- |
| 真机 | 2107119DC（`lisa`），Android 14，无线 ADB |
| 应用 | 8.8.0 debug，arm64-v8a，`-Pechotide.lossyCodecs=true` |
| 官方参考库 | [xiph/opus](https://github.com/xiph/opus) 1.6.1，`libopus.a`、`opus_compare`、`opus_demo` 交叉编译为 arm64-v8a |
| 参考计算工具 | 纯 Kotlin `Fft` / `LoudnessMeter` 参考实现；FFmpeg 9.1 `ebur128` 外部响度校验 |
| 交叉编译 | NDK 30.0.16248370，CMake 4.1.2，`ANDROID_ABI=arm64-v8a`、`ANDROID_PLATFORM=android-34` |
| 主机验证 | JDK 21，Gradle Wrapper |

## 3. 正确性验证

### 3.1 主机

- `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin :app:lintDebug`：通过，Lint 0 error / 0 warning。
- `./gradlew :app:assembleDebug -Pechotide.lossyCodecs=true`：通过。

### 3.2 真机

`OpusNativeDecoderTest` 与新增的 `OpusRfc8251Test` 在 2107119DC 上 **6/6 通过**：

- `OpusNativeDecoderTest` 3/3：纯 CELT 立体声与纯 SILK 单声道夹具对照平台解码器通过，包数与预跳过计数通过。
- `OpusRfc8251Test` 3/3：
  - 12 组官方 RFC 8251 测试向量（`testvector01`–`testvector12`）分别按单声道与立体声解码，与 `.dec` / `m.dec` 参考输出比对，全部满足 SNR ≥ 40 dB 且最大样本误差 ≤ 1024；其中单声道最佳 SNR 最低 63.08 dB，立体声最佳 SNR 最低 42.89 dB。
  - 带两字节填充的单帧 `code 3` 包与无填充原包解码 PCM 完全一致。
  - 约 8.6 MB 的连续 `255` 填充计数包被拒绝为非法包，未越界读。

官方 `opus_compare` 对导出 PCM 的判定（`run_vectors.sh` 规则：`.dec` 与 `m.dec` 任一通过即算通过）**单声道 12/12、立体声 12/12 通过**，平均质量单声道 97.4%、立体声 88.6%：

| 向量 | 单声道最佳质量 | 立体声最佳质量 |
| --- | ---: | ---: |
| `testvector01` | 98.2%（m） | 99.9% |
| `testvector02` | 96.2% | 73.5% |
| `testvector03` | 96.7% | 86.8% |
| `testvector04` | 96.5% | 88.5% |
| `testvector05` | 96.3%（m） | 84.5% |
| `testvector06` | 96.3%（m） | 85.2% |
| `testvector07` | 98.1%（m） | 99.8% |
| `testvector08` | 96.5%（m） | 91.3% |
| `testvector09` | 98.1%（m） | 96.2% |
| `testvector10` | 97.7% | 58.2% |
| `testvector11` | 98.5%（m） | 99.8% |
| `testvector12` | 99.8% | 99.8% |

说明：单声道下混路径按 §10 禁用相位反转，因此 `01`、`05`–`09` 对齐 `m.dec` 参考集；其余向量两套参考均通过或质量相同。

## 4. 性能验证

### 4.1 自研核与官方 libopus 1.6.1 对比

方法：

- 自研核使用 App 内 `OpusDecodeBenchmarkTest`：3 轮 warmup，每组 8 轮、重复 3 组取最好；夹具为测试资源中的 `opus-celt-stereo-128k.opus`（2 ch / 151 包 / 3.01 秒）与 `opus-silk-mono-12k.opus`（1 ch / 151 包 / 3.01 秒）。
- 官方库基准源码在 `tools/opus-bench/libopus_bench.c`，用官方 `opus_decode_float` 解同一批包；夹具由 `tools/opus-bench/ogg_to_bit.py` 从同一对 Ogg Opus 资源拆成官方 `.bit` 包格式，保证输入完全一致。同样为 3 轮 warmup、每组 8 轮、重复 3 组取最好。
- 同机还测了改动前基线（暂存 C++ 改动后重编），用于确认本次对齐没有带来耗时回退。

| 夹具 | 规格 | 包数 | 自研只解包 | 自研解包+FLOAT | 自研解包+INT16 | 官方 libopus 1.6.1 |
| --- | --- | ---: | --- | --- | --- | --- |
| `opus-celt-stereo-128k.opus` | 2 ch / 48 kHz / 3.01 s | 151 | 62.49 µs/包（319× 实时） | 64.07 µs/包（312× 实时） | 65.13 µs/包（306× 实时） | 37.02 µs/包（540× 实时） |
| `opus-silk-mono-12k.opus` | 1 ch / 48 kHz / 3.01 s | 151 | 18.63 µs/包（1071× 实时） | 20.42 µs/包（978× 实时） | 20.76 µs/包（961× 实时） | 12.72 µs/包（1572× 实时） |

- 改动前后对比（只解包）：CELT 立体声 62.68 → 62.49 µs/包，SILK 单声道 18.69 → 18.63 µs/包；解包+FLOAT / +INT16 各项也均在测量抖动范围内，无性能回退。
- 与官方 libopus 1.6.1 相比，自研核 CELT 约慢 1.7 倍、SILK 约慢 1.5 倍；官方库为 arm64 `-O3` 原生 C 实现，自研核仍保持 CELT 300× 以上、SILK 950× 以上的实时倍率，且每包含一次 JNI 调用开销。

### 4.2 频谱与响度（真机）

在原有 `tone-120s.flac` / `tone-120s.m4a` 夹具基础上，从 `tone-120s.flac` 用 libopus 编码器（128 kbps VBR）生成 120 秒 `tone-120s.opus`，并把 Opus 夹具加入 `ReplayGainBenchmarkTest`。官方 libopus 只提供解码，不提供频谱与响度，因此这两项使用 App 自带基准，并同机对比改动前基线与改动后：

| 基准 | 夹具 | 改动前 | 改动后 | 结果说明 |
| --- | --- | --- | --- | --- |
| 响度分析 `ReplayGainBenchmarkTest` | `tone-120s.flac` | 682 ms（176× 实时） | 681 ms（176× 实时） | -5.72 LUFS / -12.28 dB / 峰值 0.9989 |
| 响度分析 `ReplayGainBenchmarkTest` | `tone-120s.m4a` | 1081 ms（111× 实时） | 1074 ms（112× 实时） | -3.89 LUFS / -14.11 dB / 峰值 0.6289 |
| 响度分析 `ReplayGainBenchmarkTest` | `tone-120s.opus` | 893 ms（134× 实时） | 877 ms（137× 实时） | -5.72 LUFS / -12.28 dB / 峰值 1.3051 |
| 频谱端到端（各编码核）`SpectrumAnalysisBenchmarkTest` | `tone-120s.m4a` | 993 ms（121× 实时） | 1015 ms（118× 实时） | 矩阵 1407 × 512 |
| 频谱端到端（各编码核）`SpectrumAnalysisBenchmarkTest` | `tone-120s.opus` | 600 ms（200× 实时） | 618 ms（194× 实时） | 矩阵 1406 × 512 |
| 整曲端到端 `SpectrumAnalysisBenchmarkTest` | `tone-120s.flac` | 648 ms（185× 实时） | 634 ms（189× 实时） | 解码速率 215× 实时，矩阵 1406 × 512 |
| 单窗原生 FFT | — | 40.6 ms（19.8 µs/窗） | 40.6 ms（19.8 µs/窗） | 单线程 40.6 ms（19.8 µs/窗），7 线程 24.1 ms（11.8 µs/窗） |
| 120 秒立体声 16 bit 切片与解交织 | — | — | 116 ms（1035× 实时） | 21.91 µs/千帧 |

- Opus 夹具的响度、增益结果与 FLAC 基准一致（-5.72 LUFS / -12.28 dB），三次重复分析逐位一致；峰值 1.3051 为有损重建的过冲（编码前 FLAC 峰值 0.9989）。
- 频谱与响度各项改动前后波动在测量抖动范围内，无性能回退。

### 4.3 真实曲目 `DEMON'S_SHOT.wav` 高品质 Opus 三方对比（改动前 / 改动后 / 参考对象）

为覆盖真实音乐而非合成 tone 夹具，取本地一首无损源 WAV（48 kHz / 24 bit / 立体声，255.238 s，源文件不入库）经 `ffmpeg -c:a libopus -b:a 256k -vbr on -application audio` 生成标准高品质 Opus：

- 夹具：`tools/testdata/generated/loudness/18-Opus-256k.opus`，48 kHz 立体声、258.6 kbps、8,249,741 字节、255.2446 s、12,763 包；生成脚本已加入 `tools/testdata/generate-loudness.ps1`。
- 真机：2107119DC（YUEFAN），Android 14；改动前为 `5842600f` 之前 4 个 Opus C++ 文件还原后同机重编，改动后为当前 HEAD，两侧使用同一测试 APK 与同一夹具。
- 参考对象：解码为官方 libopus 1.6.1（`tools/opus-bench/libopus_bench` 与 `opus_demo`）；频谱为纯 Kotlin 同口径参考实现（`OpusTrackBenchmarkTest`）；响度为纯 Kotlin `LoudnessMeter` 参考实现，并用主机 FFmpeg 9.1 `ebur128=peak=true` 做独立数值校验。

**解码（`OpusTrackBenchmarkTest`，12,763 包 / 255.254 s，2 轮 warmup、每组 2 轮、重复 3 组取最好）**

| 指标 | 改动前 | 改动后 | 参考对象：官方 libopus 1.6.1 |
| --- | --- | --- | --- |
| 只解包 | 94.01 µs/包（212.7× 实时） | 93.81 µs/包（213.2× 实时） | 68.38 µs/包（292.5× 实时，`opus_decode_float` 纯 C，无 JNI/writePcm） |
| 解包+FLOAT | 95.21 µs/包（210.1× 实时） | 94.86 µs/包（210.8× 实时） | — |
| 解包+INT16 | 96.24 µs/包（207.8× 实时） | 96.02 µs/包（208.3× 实时） | — |
| 解码输出 | 与改动后逐字节一致，SHA-256 `25B4F288EB8C42DC450AF031C0C52FED9DE4625493575521932B6D4F03793A4C` | 同左 | 对齐 `OpusHead` pre-skip 312 帧后：24,504,336 样本中 100,900 个差 1 LSB（0.41%），最大误差 1 LSB，SNR 106.90 dB |

说明：官方基准为纯 C 静态库在真机上的原生调用口径，自研核为 App 内 JNI 每包调用口径；改动后仅解包、FLOAT、INT16 三项耗时均较改动前小幅下降或持平。改动前后导出的 16bit PCM 逐字节一致；与官方 `opus_demo` 解码输出对齐 pre-skip 后仅差 1 LSB。

**频谱（整曲端到端；改动前/后来自 `SpectrumAnalysisBenchmarkTest`，参考实现来自 `OpusTrackBenchmarkTest`，重复取最好）**

| 指标 | 改动前 | 改动后 | 参考对象：纯 Kotlin 参考实现 |
| --- | --- | --- | --- |
| 耗时 | 1413 ms（181× 实时） | 1427 ms（179× 实时） | 1518 ms（168× 实时） |
| 矩阵 | 1496 × 512 | 1496 × 512 | 1496 × 512 |
| CRC32 | `0x23F18003` | `0x23F18003` | `0x6715E5FB` |
| 与参考逐字节 | — | 63 / 765,952 字节不一致（0.0082%），最大档差 1 | 基准 |

说明：改动前后生产链路输出同一矩阵 CRC，未发生频谱回归；与纯 Kotlin 参考实现仅 0.0082% 字节相差 1 档（浮点 FFT 舍入导致），矩阵规格与时间轴一致。`OpusTrackBenchmarkTest` 内同次复测生产链路为 1502 ms（170× 实时），与参考实现 1518 ms（168× 实时）同量级。

**响度（整曲端到端；改动前/后来自 `ReplayGainBenchmarkTest`，参考实现来自 `OpusTrackBenchmarkTest`）**

| 指标 | 改动前 | 改动后 | 参考对象：纯 Kotlin `LoudnessMeter` | 外部校验：FFmpeg 9.1 `ebur128=peak=true` |
| --- | --- | --- | --- | --- |
| 耗时 | 2024 ms（126× 实时） | 2028 ms（126× 实时） | 12,278 ms（21× 实时） | 主机 FFmpeg 1.94 s（132× 实时，仅作独立数值校验） |
| 响度 | -5.65 LUFS | -5.65 LUFS | -5.65 LUFS | -5.6 LUFS（0.1 精度） |
| 增益（目标 -18 LUFS） | -12.35 dB | -12.35 dB | -12.35 dB | -12.4 dB |
| 真峰值 | 1.1445 | 1.1445 | 1.1445 | 1.1 dBFS（约 1.135） |

说明：改动前后响度、增益、真峰值逐位一致，三次重复分析结果一致；纯 Kotlin 参考实现数值与原生实现完全一致，耗时 21× 实时用于同口径对照。FFmpeg `ebur128` 独立校验的积分响度 -5.6 LUFS（LRA 1.5 LU）、真峰值 1.1 dBFS 与 App 结果吻合（FFmpeg 显示精度 0.1）。另外，同轮 `tone-120s.opus` 的频谱矩阵 CRC 前后由 `0x91263391` 变为 `0x4AE70867`，为 RFC 8251 修正进入合成音频 SILK 路径导致的解码输出差异，矩阵规格仍为 1406 × 512；真实曲目 `18-Opus-256k.opus` 未触发该差异，CRC 前后一致。

**结论**：真实曲目上解码耗时较改动前改善、频谱与响度耗时在测量抖动范围内且无回退；解码 PCM、频谱矩阵、响度结果均与官方/参考对象一致，未缺项。

### 4.4 自研核后续优化实测

在 RFC 8251 对齐之后又做了一轮 Opus 核优化：Opus 包跳过 `MsbBitReader` 的尾部补零（区间解码器自带边界判断）；`OpusRangeDecoder` 热方法移到头文件内联；`NormaliseResidual` 用 NEON 做 int32→float 并乘增益；`echotide_codec` 开启 LTO，但 `OpusCelt.cpp` 单独 `-fno-lto` 保持浮点收缩方式不变（取舍原因见 `core/audio/src/main/cpp/CMakeLists.txt` 注释）。真机 YUEFAN 上基线与优化 APK 交替各跑两次（`OpusTrackBenchmarkTest`，同一测试 APK 与夹具）：

| 指标 | 基线（`tools/bench-apk/after.apk`） | 优化后 | 变化 |
| --- | --- | --- | --- |
| 只解包 | 94.39 / 94.57 µs/包 | 93.17 / 93.17 µs/包 | -1.4% |
| 解包+FLOAT | 95.92 / 95.69 µs/包 | 94.61 / 94.23 µs/包 | -1.4% |
| 解包+INT16 | 96.84 / 96.97 µs/包 | 95.39 / 95.57 µs/包 | -1.4% |

正确性：16 bit 整曲 PCM SHA-256 仍为 `25B4F288EB8C42DC450AF031C0C52FED9DE4625493575521932B6D4F03793A4C`，与优化前逐字节一致；`OpusRfc8251Test`（3）、`OpusNativeDecoderTest`（3）、`OpusTrackBenchmarkTest`（4）全通过。`OpusSpectrumEndToEndTest#长曲时间轴保持等距` 当时因 `bench/tone-120s.opus` 被 `tone-120s.flac` 的编码夹具覆盖而失败，见 §4.5 的夹具拆分复核。

未采用方案：JNI `GetPrimitiveArrayCritical` 零拷贝 95.5 µs/包、direct ByteBuffer 零拷贝 95.1 µs/包，均慢于 `GetByteArrayRegion` 拷贝（临界区 / 直取地址的 JNI 开销大于约 646 字节拷贝）；NEON MDCT 合并与迭代 FFT 未提速（93.3 → 95.2 µs/包），且后旋转浮点舍入使 PCM 漂移；全量 LTO 可达 92.0–92.1 µs/包，但 24,504,336 个样本中 8,465 个差 1 LSB，因此保留排除 `OpusCelt.cpp` 的位精确版本；Opus 热文件单开 `-O3` 无收益略慢。

### 4.5 未使用参数清理与夹具拆分复核（2026-12-22）

`OpusCeltDecoder::computeTheta` 的 `x`、`y` 两个形参未参与计算，删除后消除 NDK 30 Clang 的 `-Wunused-parameter` 警告；编译产物 `.text` 缩短 28 字节。真机 YUEFAN（2107119DC，Android 14）交替安装改动前/后 debug APK，测试 APK 与夹具相同（`OpusTrackBenchmarkTest` 解码多轮取同口径最好值）：

| 指标 | 改动前 | 改动后 | 参考对象 |
| --- | --- | --- | --- |
| 解码（只解包 / +FLOAT / +INT16） | 94.15 / 93.71 / 94.90 µs/包 | 92.50 / 93.84 / 94.62 µs/包 | 官方 libopus 1.6.1：68.38 µs/包（`opus_decode_float` 纯 C，§4.3 同机基线） |
| 解码输出 | SHA-256 `25B4F288…93A4C` | 同左，逐字节一致 | §4.3 官方对照：最大误差 1 LSB，SNR 106.90 dB |
| 频谱（整曲 18-Opus-256k.opus） | 1878 ms，CRC32 `0x23F18003` | 1489 ms，CRC32 `0x23F18003` | 纯 Kotlin：1925 / 1553 ms，CRC32 `0x6715E5FB`；逐字节不一致 63 / 765,952 |
| 响度（应用 ReplayGain，18-Opus-256k.opus） | 2016 ms，-5.65 LUFS，真峰值 1.1445 | 2016 ms，-5.65 LUFS，真峰值 1.1445 | 纯 Kotlin `LoudnessMeter`：11871 ms，-5.65 LUFS / -12.35 dB / 1.1445；FFmpeg 9.1 `ebur128`：-5.6 LUFS，真峰值 1.1 dBFS |

结论：解码输出逐字节一致，频谱与响度结果逐位一致；耗时差异在真机调频抖动范围内，无性能回退。同时把长曲频谱夹具改名为 `spectrum-tone-120s.opus`，与 `tone-120s.flac` 编码出的 `tone-120s.opus` 分开后，`OpusSpectrumEndToEndTest` 7 项全通过。

## 5. 说明与限制

- 官方 libopus 基准为纯 C 静态库在真机上的原生实现，自研核为 App 内 JNI 每包调用口径，两者存在固定调用开销差异。
- RFC 8251 测试向量与参考 PCM 体积较大，需从 Xiph 官方页 [opus-codec.org/testvectors](https://opus-codec.org/testvectors/) 下载并放在真机 external files 的 `bench/opus/` 下（测试目标包目录见下）；缺失时 `OpusRfc8251Test` 通过 JUnit `Assume.assumeTrue` 显式跳过（XML 记 `skipped`）。
- 官方 `opus_demo` 与 `opus_compare` 可由本地脚本 `tools/opus-bench/build.ps1` 交叉编译到 `tools/opus-build-arm64/`（本地产物目录由 Git 忽略）并推到真机 `/data/local/tmp/`。
- 频谱与响度 120 秒夹具（`tone-120s.flac`、`tone-120s.m4a`、`tone-120s.opus`）由 `tools/testdata/` 下脚本在本地生成并推送到真机 external files 的 `bench/`（生成产物不入库）；其中 `tone-120s.opus` 由 `tone-120s.flac` 经 libopus 128 kbps VBR 编码生成。
- 真实曲目夹具 `18-Opus-256k.opus` 在上述历史验证中由本地无损源 WAV 经 libopus 256 kbps VBR 编码生成（255.238 s，不入库）；历史原始报告与 PCM 为临时验证产物（已清理）。现 `generate_loudness.py` 默认用 120 s 标准合成源生成同名夹具，测试常量已同步为 120 s；如需复现真实音乐基准，可给生成脚本传 `--source <自备无损音频>` 生成（不入库）。基准源码与脚本位于本机 `tools/opus-bench/`（不入库）。
- 本报告只记录本次实际执行过的验证。

## 6. 复现入口

- 主机：`./gradlew :core:audio:testDebugUnitTest :core:audio:assembleDebug :core:audio:assembleDebugAndroidTest`，以及 `./gradlew :core:audio:assembleDebug :core:audio:assembleDebugAndroidTest "-Pechotide.lossyCodecs=true"`（在 PowerShell 中 `-P` 参数加引号）。
- 真机测试（安装 `:core:audio` debug 仪器测试包 `./gradlew :core:audio:installDebugAndroidTest`，并将 RFC 8251 向量放到测试目标包的 `/sdcard/Android/data/com.yichao.evilgodxu.core.audio.test/files/bench/opus/`；测试里 `targetContext` 包名为 `com.yichao.evilgodxu.core.audio.test`）：

```text
adb shell am instrument -w -e class com.yichao.evilgodxu.core.audio.opus.OpusNativeDecoderTest,com.yichao.evilgodxu.core.audio.OpusRfc8251Test com.yichao.evilgodxu.core.audio.test/androidx.test.runner.AndroidJUnitRunner
```

- 官方判定：带 `-e opusDump true` 运行 `OpusRfc8251Test` 后，把 `tools/opus-build-arm64/opus_compare` 推到真机，对 `bench/opus-out/` 下的 PCM 按 `run_vectors.sh` 参数（单声道 `-r 48000`、立体声 `-s -r 48000`）分别比对 `testvectorXX.dec` 与 `testvectorXXm.dec`。
- 真机基准：

```text
adb shell am instrument -w -e class com.yichao.evilgodxu.core.audio.OpusDecodeBenchmarkTest com.yichao.evilgodxu.core.audio.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class com.yichao.evilgodxu.core.audio.ReplayGainBenchmarkTest,com.yichao.evilgodxu.core.audio.SpectrumAnalysisBenchmarkTest com.yichao.evilgodxu.core.audio.test/androidx.test.runner.AndroidJUnitRunner
```

- 官方库基准：源码快照 `Tmp/official-opus-1.6.1`（本机目录，不入库）、基准源码 `tools/opus-bench/libopus_bench.c` 与转换脚本 `tools/opus-bench/ogg_to_bit.py` 为本地工具（不入库）；`tools/opus-build-arm64` 为本地交叉编译产物目录（Git 忽略），可由 `tools/opus-bench/build.ps1` 重建。
- 真实曲目三方对比（将 `<源音频路径>` 替换为自备无损 WAV，历史实测规格见 §4）：

```text
# 生成高品质 Opus
ffmpeg -y -i "<源音频路径>" -map_metadata -1 -map_chapters -1 \
  -c:a libopus -b:a 256k -vbr on -application audio \
  tools/testdata/generated/loudness/18-Opus-256k.opus

# 真机测试（夹具推到 files/bench/18-Opus-256k.opus 后）
adb shell am instrument -w -e class com.yichao.evilgodxu.core.audio.OpusTrackBenchmarkTest \
  com.yichao.evilgodxu.core.audio.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class com.yichao.evilgodxu.core.audio.ReplayGainBenchmarkTest \
  com.yichao.evilgodxu.core.audio.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class \
  'com.yichao.evilgodxu.core.audio.SpectrumAnalysisBenchmarkTest#自建核各编码端到端的耗时' \
  com.yichao.evilgodxu.core.audio.test/androidx.test.runner.AndroidJUnitRunner

# 官方 libopus 参考（真机 /data/local/tmp）
/data/local/tmp/libopus_bench 2 /data/local/tmp/18-Opus-256k.bit
/data/local/tmp/opus_demo -d 48000 2 /data/local/tmp/18-Opus-256k-demo.bit /data/local/tmp/18-Opus-256k-ref.pcm

# 外部响度参考（主机）
ffmpeg -hide_banner -nostats -i tools/testdata/generated/loudness/18-Opus-256k.opus \
  -filter_complex ebur128=peak=true -f null -
```

  说明：当前默认脚本生成的 `18-Opus-256k.opus` 为 120 s 标准合成源（255.238 s 为 §4 历史实测夹具时长）。`libopus_bench` 使用的 `.bit` 第二字段无范围校验，可由 `ogg_to_bit.py` 直接生成；`opus_demo` 会把第二字段当作编码器 final range 校验，因此给 `opus_demo` 的 `.bit` 第二字段须写 0。App 解码 PCM 由 `OpusTrackBenchmarkTest#导出官方对照 PCM` 配 `-e opusDump true` 导出，对照前按 `OpusHead` pre-skip 312 帧对齐。