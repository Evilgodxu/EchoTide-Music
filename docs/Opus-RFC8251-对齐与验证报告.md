# Opus RFC 8251 对齐与验证报告

日期：2026-12-22  
范围：Opus（SILK / CELT）自研解码核按 RFC 8251 对齐后的正确性与性能验证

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

## 5. 说明与限制

- 官方 libopus 基准为纯 C 静态库在真机上的原生实现，自研核为 App 内 JNI 每包调用口径，两者存在固定调用开销差异。
- RFC 8251 测试向量与参考 PCM 体积较大，按项目约定不随仓库发布；本机放在真机 external files 的 `bench/opus/` 下，测试在缺失时自动跳过。
- 官方 `opus_demo` 与 `opus_compare` 为 arm64 本地验证工具，放在 `tools/opus-build-arm64/` 与真机 `/data/local/tmp/`，不随仓库发布。
- 频谱与响度 120 秒夹具（`tone-120s.flac`、`tone-120s.m4a`、`tone-120s.opus`）只放在真机 external files 的 `bench/` 下，按项目约定不随仓库发布；其中 `tone-120s.opus` 由 `tone-120s.flac` 经 libopus 128 kbps VBR 编码生成。
- 本报告只记录本次实际执行过的验证。

## 6. 复现入口

- 主机：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin :app:lintDebug`，以及 `./gradlew :app:assembleDebug -Pechotide.lossyCodecs=true`。
- 真机测试（安装 debug 与 androidTest 包，并将 RFC 8251 向量放到 `/sdcard/Android/data/com.yichao.evilgodxu/files/bench/opus/`）：

```text
adb shell am instrument -w -e class com.yichao.evilgodxu.data.music.playback.opus.OpusNativeDecoderTest,com.yichao.evilgodxu.data.music.playback.opus.OpusRfc8251Test com.yichao.evilgodxu.test/androidx.test.runner.AndroidJUnitRunner
```

- 官方判定：带 `-e opusDump true` 运行 `OpusRfc8251Test` 后，把 `tools/opus-build-arm64/opus_compare` 推到真机，对 `bench/opus-out/` 下的 PCM 按 `run_vectors.sh` 参数（单声道 `-r 48000`、立体声 `-s -r 48000`）分别比对 `testvectorXX.dec` 与 `testvectorXXm.dec`。
- 真机基准：

```text
adb shell am instrument -w -e class com.yichao.evilgodxu.data.music.playback.opus.OpusDecodeBenchmarkTest com.yichao.evilgodxu.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class com.yichao.evilgodxu.data.music.analysis.ReplayGainBenchmarkTest,com.yichao.evilgodxu.data.music.analysis.SpectrumAnalysisBenchmarkTest com.yichao.evilgodxu.test/androidx.test.runner.AndroidJUnitRunner
```

- 官方库基准：`tools/official-opus-1.6.1` 与 `tools/opus-build-arm64` 为本地克隆与交叉编译产物，源码在 `tools/opus-bench/libopus_bench.c`，夹具转换脚本在 `tools/opus-bench/ogg_to_bit.py`；三者位于被忽略的 `tools/` 目录，不随仓库发布。