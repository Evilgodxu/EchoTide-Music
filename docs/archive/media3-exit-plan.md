# media3 退出与 ALAC 解码器演进计划

面向"自建播放栈 + 更快解码核"的落地路线。每个阶段单独一次对话、单独交付，前一段未通过验收不进入下一段。

## 一、现状结论（2026-12-10 实测）

- ALAC 已经是进程内解码：`alac/AlacDecoder` 是纯 Kotlin 的 `SimpleDecoder`，跑在 ExoPlayer 播放线程，不经 MediaCodec、不经 `mediaswcodec`。
- Android 17 的进程内解码只有 Opus / AAC（API 37）、FLAC / MP3（API 37.2），平台从未提供 ALAC 解码器。ALAC 不存在"换成系统进程内解码器"这条路，A17 上也没有；且这些组件在 A14–A16 上根本不存在，无法回移。
- 播放侧不是瓶颈：96k/24bit 立体声等效 124× 实时，单核占用约 0.8%。
- Kotlin 侧微优化已实测证伪：位读取器改为单字节直取 + 按字节扫一元前缀，吞吐无变化（344 → 347 µs/帧，属噪声），已回退。热点是预测器（每样本两个 `numActive` 长度的循环），属算法固有成本。
- 因此提速只剩 native 一条路。S1 已落地并实测 5.7×，收益主要落在整轨批量分析，而非播放。

## 二、基准数据

测试夹具：`app/src/test/resources/audio/alac-frames-prefix.bin`（14 帧真实样本，24bit/96k 双声道，`FRAME_SIZES` 见 `AlacNativeDecoderTest`），40 轮预热 + 200 轮测量。下表是当初 Kotlin 实现（已删除）在桌面 JVM 上的基线值，只作历史对照；真机的现役数据见 S1 一节。

| 指标 | 数值 |
|---|---|
| 每帧解码 | 344–410 µs（本机波动） |
| PCM 编码（FLOAT） | 37 µs/帧，约占 9% |
| 预测器 order 8 | 179 µs/帧，44% |
| 预测器 order 16 | 221 µs/帧，54% |
| 预测器 order 30 | 293 µs/帧，71% |
| 整段 0.597 s 音频 | 4.8 ms，124× 实时 |
| 一首 4 分钟 96k 曲目 | 串行解码约 1.9 s CPU |

基准脚本按上述参数临时构造、用完即删，不留在测试目录（性能断言在 CI 上必然抖动，且不属于纯逻辑测试）。需要复现时照上表重建夹具即可。

## 三、阶段划分

### S0 基线与计划（已完成）

范围：确认可行性、量化现状、定路线，不改生产代码。

验收：`:app:assembleDebug`、`:app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleRelease` 全绿，lint 0 error 0 warning。

### S1 ALAC 原生解码核（已完成）

范围：`app/src/main/cpp/echotide_codec/`（`alac/AlacDecoderCore.cpp/h`、`codec_common/`、`jni_bridge.cpp`、`export.map`），接现有 `CMakeLists.txt`；Kotlin 侧 `alac/AlacNativeDecoder` 与 `playback/codec/NativeCodec`；播放（`AlacDecoder`）与分析（`SpectrogramDecoder.drainAlac`、`ReplayGainAnalyzer.drainAlac`）两条 ALAC 链路都用它。

收尾时一并做了三件事：

- **Kotlin 实现已删除**：`AlacFrameDecoder`、`AlacBitReader`、`AlacEntropyDecoder`、`AlacPredictor`、`AlacPcmEncoder`、`AlacCoreDecoder` 全部移除。golden 摘要改由真机 instrumented 测试守（`AlacNativeDecoderTest`，4 项：14 帧摘要、尾部帧摘要、输出编码换算、非法帧头被拒），JVM 单测只剩 magic cookie 解析（`AlacSpecificConfigTest`）。
- **PCM 写出进了 native**：`codec_common/PcmWriter` 承担 FLOAT/INT16/INT24/INT32 四种编码，Kotlin 侧不再持有样本数组，也没有编码循环。解码与写出拆成 `decodeAlac` / `writePcmAlac` 两个入口，是为了先拿到本帧样本数、再按精确长度准备输出缓冲。
- **单 so + 体积门禁**：全部解码器共用一个 `libechotide_codec.so`；`app/build.gradle.kts` 的 `checkNativeSize` 挂在 `assembleRelease` 之后，按 strip 后的进包大小卡预算，超限直接让构建失败。

实测（Xiaomi 2107119DC / Snapdragon 888 / Android 14；同夹具 200 轮，中核 2.4 GHz）：

| 口径 | 旧链路（Kotlin 解码 + Kotlin 写 PCM） | 新链路（全 native） | 倍数 |
|---|---|---|---|
| 解码 | 1138.7 µs/帧 | 194.9 µs/帧 | 5.8× |
| 解码 + 写 PCM | 1712.5 µs/帧 | 205.8 µs/帧 | 8.3× |
| 满载吞吐 | 889 帧/秒 | 4908 帧/秒 | 5.5× |

- 写 PCM 只加约 11 µs/帧（此前 Kotlin 侧要 574 µs/帧），瓶颈回到解码本身。
- 一份 4 分钟 96k/24bit 整轨分析约 5625 帧：新链路约 1.2 s CPU。
- 播放场景仍不构成瓶颈：96k 下单帧间隔 42.7 ms，占单核 0.5%。
- 整机功耗采样只在拔掉充电时可信：充电到 100% 后 `current_now` 接近 0，本轮功耗数字不可用，S1 初测的 3.15 → 0.59 mJ/帧 仍有效（同一台机器、同一口径）。

体积（strip 后进包）：

| 库 | 收尾前 | 收尾后 | 说明 |
|---|---|---|---|
| `libechotide_codec.so` | 56 144 B | **10 528 B** | 去掉 `new/delete` 后 libc++/libc++abi 不再被拖入 |
| release APK | 3 001 350 B | 2 952 199 B | |

冗余来源与对策（后续新增解码器同样适用）：

- `.text` 从 31 KB 降到 5.9 KB：`jni_bridge` 里的 `new`/`delete` 会把 libc++ 的 `operator new`、`std::terminate`、异常表整套链进来。改用 `malloc` + placement new + 显式析构后，`.gcc_except_table` 与 `__lcxx_override` 消失，`.eh_frame` 从 4836 B 降到 84 B。
- 编译选项 `-Os -fno-exceptions -fno-rtti -fno-unwind-tables -fno-asynchronous-unwind-tables -fwrapv`，链接选项 `--gc-sections --exclude-libs,ALL` + 版本脚本只导出 JNI 入口。
- 内存一律 `malloc`/`calloc`/`free`，不用 std 容器、iostream、异常、RTTI。

### S2 输出层脱钩

范围：`PcmAudioSink`（680 行）与 `UsbExclusiveAudioSink` 当前实现 media3 的 `AudioSink` 接口，抽出自有 `PcmOutput` 接口；过渡期同时实现两套，ExoPlayer 仍走 media3 接口。

完成标准：音量、USB 独占、暂停恢复、欠载策略行为不变；`assembleRelease` + 真机播放冒烟通过。

### S2 其余格式的进程内解码（进行中：FLAC 已完成）

为什么必须自建：Android 17 才把 Opus/AAC（API 37）、FLAC/MP3（API 37.2）做成进程内解码器，A14–16 上这些格式只能走 `MediaCodec`（`mediaswcodec` 进程 + IPC + 独立进程功耗），而本项目 minSdk 34。也就是说 A14–16 想"进程内解码"，除 ALAC 外每个格式都得自己写。

目标格式（用户已定，其余格式不做）：**FLAC、MP3、Opus、AAC、WAV、Vorbis**。一次对话落一个，全部完成后才进入 S3。

接管策略（用户已定）：**进程内优先**，自建核失败（缺 csd、参数不支持、接收器不收该输出格式）再回退系统解码器。故 `FlacAudioRenderer` 排在 `MediaCodecAudioRenderer` 之前。

| 格式 | 状态 | 规模 | 难点 | 验收方式 |
|---|---|---|---|---|
| FLAC | **解码与播放适配均已完成**（真机冒烟通过，见第八节） | 约 900 行 | 帧头 CRC-8、FIXED/LPC 预测、Rice 分区、立体声三种分配 | 官方一致性测试集 MD5 + 平台解码器双向比对 |
| WAV | **已完成**（真机冒烟通过） | 约 350 行 | 只是容器与 PCM 直通，无熵解码 | 与源文件 PCM 逐字节比对 + 真机播放冒烟 |
| MP3（Layer III） | **解码与播放适配均已完成**（真机冒烟通过，见第八节） | 约 1.2 千行 + 约 1.1 千行常量表 | Huffman 表、IMDCT、混合滤波器组、位储池、短块重排 | 与平台 `c2.android.mp3.decoder` 逐样本比对（16 位量化地板）；开发期另与 ffmpeg 对拍到 96–123 dB |
| AAC-LC | 解码与播放适配已接通（未发布）：稳态与安卓平台解码器逐样本一致，起播首帧仍有残差 | 约 3.4 千行 + 约 4.2 万字节码表 | 窗切换、TNS、PNS、M/S、强度立体声；IMDCT 用 4N 点 FFT | 与平台解码器逐样本比对（1e-4 满幅）；HE-AAC 遇到即回退 |
| Opus | 全链路已接通（未发布）：12/12 官方向量 PCM 正确，11 份区间全对、tv08 仅 1 处校验量；丢包隐藏已做，真机解码与播放冒烟通过 | 约 4.6 千行 + 约 62 张规范表 | SILK + CELT 双引擎、预跳过、输出增益、8/12/16→48 kHz 重采样、PLC/CNG | 官方向量最终区间 + 与 libopus/ffmpeg 对拍；SILK 不以平台解码器为裁判 |
| Vorbis | 待做 | 约 2–3 千行 | codebook 解析、floor/residue | 与平台解码器比对 |

FLAC 落地记录（2026-12-10）：

- 实现：`echotide_codec/flac/FlacDecoderCore.{h,cpp}`（帧头 → 子帧 → 残差 → 解相关）、`playback/flac/`（`FlacSpecificConfig`、`FlacNativeDecoder`、media3 的 `FlacDecoder` 与 `FlacAudioRenderer`）；分析链路 `SpectrogramDecoder` / `ReplayGainAnalyzer` 的 `drainInProcess` 与 ALAC 共用。
- 验收：`FlacNativeDecoderTest` 4 项全过——自造五份夹具（CONSTANT / VERBATIM / FIXED(2) / LPC(1) / 左·侧立体声）、**官方一致性测试集四份文件的 STREAMINFO MD5 全部吻合**（分区、LPC、escaped 分区、wasted bits）、平台解码器对同一批夹具逐字节一致、STREAMINFO 解析。
- 踩过的坑（后续格式直接照做）：
  1. **LPC 子帧的字段顺序是「精度 → 移位量 → 系数」**，把移位量写在系数之后会让整帧样本全错且 CRC-16 仍能通过（位数没错、值错了）。定位方法：拿官方一致性文件的 STREAMINFO MD5 当裁判，在本地用 Python 快速试错。
  2. Rice 商是「先若干个 0 再一个 1」，取前导零；ALAC 的 Golomb 前缀相反，取前导一。
  3. 立体声侧声道比主声道多一位（`bps+1`），三种分配（左/侧、右/侧、中/侧）的还原公式各不相同。
  4. 手写夹具必须有第三方裁判，否则"自己写给自己看"能一直自洽。
  5. 常量夹具只有几十字节，平台的容器嗅探认不出轨道，这类夹具只由本核验证。
- 体积：`libechotide_codec.so` 10 528 → 16 136 字节，预算抬到 24 KB。

FLAC 坏帧容错（2026-12-10 真机反馈）：

- 现象：真机播 FLAC 中途 `ERROR_CODE_DECODING_FAILED`，栈里是 `FLAC 帧解码失败 / 位流在解出预期内容之前结束`；点进度条换个位置又能续播。日志里 19 首、多种采样率都出现过。
- 根因一（误判合法流）：`readResidual` 把 Rice 一元商超过 32 当坏流。FLAC 的一元码长度没有上限，"整块静音夹一个满幅脉冲"这类真实瞬态会把商推到数百，旧实现直接返回 `kStreamTruncated`。用 ffmpeg 生成同构信号在桌面逐帧复现（旧代码第 121 帧 status -2，新代码与 ffmpeg PCM 逐字节一致）。修复：`MsbBitReader::readUnaryZeros` 按位流边界读一元码，只有剩余位里确实没有结尾的 1 才报截断。
- 根因二（坏流越界）：帧头 CRC-8 只有 8 位，坏数据里可能碰巧通过；若同时 `partitionSize < order`，首分区长度为负，后续分区继续写会越过通道缓冲（MSVC ASan 在容错扫描时复现 heap-buffer-overflow）。修复：`readResidual` 增加 `partitionSize < order` 与分区长度总和的守卫。
- 容错策略：坏帧先逐字节找 CRC-8 校验通过的帧头续解；整段找不到可解帧时，用上一帧块长补等长静音，时间轴不塌。播放适配层与分析链路（频谱、响度）都走 `decodeSkippingCorrupt`；播放侧每个解码器实例只记一条跳过日志，避免损坏区间刷屏。
- 验收：桌面 ASan + ffmpeg 对拍 16/24bit、44.1–96k、噪声/脉冲/静音/官方一致性夹具；真机 `FlacNativeDecoderTest` 8 项 + `FlacPlaybackSmokeTest` 全过。新增手写回归夹具 `flac-fixed1-impulse-mono16`（脉冲块的商远超 32，旧代码必失败，平台解码器认可）。
- 经验：一元码别设固定上限，边界只由位流决定。

WAV 落地记录（2026-12-10，AIFF 已于 2026-12-11 移除）：

- 实现：`playback/wav/WavExtractor`（RIFF/WAVE，含 `WAVE_FORMAT_EXTENSIBLE` 子格式）、共用 `playback/pcm/`（`PeekCursor` 只 peek 不消费、`PcmAudioStream` 切块与定长帧 seek）。字节序交给 media3 的 PCM 编码表达，样本一个字节不改，输出层照旧走 `PcmAudioSink`。
- 接管范围收窄：提取器嗅探阶段就校验编码，A-law / µ-law / ADPCM 一律不认领；WAV 的压缩变体仍由列表里的 media3 `WavExtractor` 保底（G.711 直通）。
- 踩过的坑：`ExtractorInput.peekFully` 自身推进 peek 位置，不能再补 `advancePeekPosition`；`PcmAudioStream` 建完轨道必须调 `ExtractorOutput.endTracks()`，否则 `ProgressiveMediaPeriod` 会以「Loading finished before preparation is complete」判源错误——单测的假输出不校验这一步，只有真机会暴露。
- 验收：JVM 单测覆盖直通、块对齐、EXTENSIBLE、data 长度虚高、seek 与不支持类型不接管；真机 `PcmPlaybackSmokeTest` 播 2.5 秒夹具，断言 READY、输出格式为 `audio/raw` 且 PCM 编码正确、进度推进。
- 夹具：`conformance-tone.wav`（立体声 22050Hz 16 位 2.5 秒）。

AIFF 移除记录（2026-12-11）：`AiffExtractor`、`AiffExtractorTest`（9 项）与三份 AIFF 夹具一并删除，扫描白名单去掉 `aiff`/`aif`/`aifc`，`PcmPlaybackSmokeTest` 只留 WAV 用例；`ContainerBytes` 的大端读取随 AIFF 一起删。理由：AIFF 在曲库里几乎不出现，维护一套大端容器解析与对应夹具不划算。

MP3 落地记录（2026-12-10）：

- 实现：`echotide_codec/mp3/Mp3DecoderCore.{h,cpp}`（帧头 → 侧信息 → 位储池 → Huffman → 反量化 → 立体声 → 短块重排 → 混叠消除 → 混合滤波器组 → 多相合成）、`mp3/Mp3Tables.{h,cpp}`（由 `tools/mp3_fixture/gen_tables.py` 从 ISO 表生成，不手抄）、`playback/mp3/`（`Mp3NativeDecoder`、media3 的 `Mp3Decoder` 与 `Mp3AudioRenderer`，排在 FLAC/ALAC 之后、`MediaCodecAudioRenderer` 之前）；分析链路 `SpectrogramDecoder` / `ReplayGainAnalyzer` 走 `inProcessDecoder`。解码核只出样本，**延迟与填充一概不裁**，由接收器侧的 `playback/PcmTrimmer`（`PcmAudioSink` 与 `UsbExclusiveAudioSink` 共用）按 `Format` 的 encoder delay / padding 处理。
- 验收：开发期在真机上把 11 份夹具（MPEG-1/2/2.5 三版本、单/双声道、32–320 kbps、CBR/VBR、瞬态、联合立体声、gapless）逐样本对拍 ffmpeg，信噪比 96–123 dB、峰值误差 3×10⁻⁵；`Mp3NativeDecoderTest` 3 项（与平台 `c2.android.mp3.decoder` 对齐后跳前 3 帧，阈值 60 dB / 5×10⁻³；逐帧推进消费整份文件且每帧样本数为版本定值；media3 适配层逐帧喂入与内核直出逐字节一致）+ `Mp3PlaybackSmokeTest`（进程内渲染器接管、进度推进）。分析链路沿用 FLAC 的 `drainInProcess`，MP3 的 LAME 延迟在 `MediaExtractor` 侧拿不到，故分析不做裁剪（只有几毫秒的填充，对频谱与 ReplayGain 无影响）。
- 踩过的坑：
  1. **scfsi 的语义是「同一帧第二个粒度复用第一个粒度的比例因子」**，不是跨帧复用。写反会让所有含第二个粒度的帧全错，且错误呈"音量忽大忽小"状（最大的一处，修好前噪声类夹具只有 -14 dB）。
  2. count1 四元组的符号位按 bit3→bit0 读，顺序就是四元组内四个样本的先后。
  3. `pretab` 只在 `preflag=1` 时叠加；表本身是 0–7 的无符号量。
  4. **短块重排必须借临时区**：位流里是「窗优先」连续三段，滤波器组要「逐行三窗交错」；原地交错会在第二行读到自己刚写下的值，频域线整体错乱——表现为只有瞬态帧（start/short/stop）炸掉，平滑内容完好，很容易误判成滤波器组的归一化问题。
  5. 窗切换块的 Huffman 区间边界随块型变：短块 18 对；起始/终止块在 44.1/48/32 kHz 为 18 对，其余为 27 对，8 kHz 为 54 对。
  6. 混合块只有**前两条子带**走长窗（长块带区间到第 8 带 = 36 条线），短块带从第 3 带起算、位置从第 36 条线开始。
  7. 起播 Info/Xing 帧的重叠窗历史与参照侧本就不同，比对一律跳过前 3 帧。
- 体积：`libechotide_codec.so` 15 968 → 36 992 字节（增量 21 024 字节），预算抬到 38 KB。

共同约定：

- 解码实现放 `app/src/main/cpp/echotide_codec/<format>/`，只依赖 `codec_common` 的位流、PCM 写出与状态码；JNI 入口加在 `jni_bridge.cpp`；单 so 不拆库。
- 一律 `malloc/free` + placement new，不用 std 容器、异常、RTTI；新增格式后 `checkNativeSize` 的预算在同一笔提交里抬高，并在提交信息里写明增量字节。
- 每个格式都要有真机 instrumented 比对测试（golden 摘要或逐字节）。
- 夹具优先取官方一致性测试集（自带 MD5 即可当裁判），自造夹具必须有独立参照。

完成标准：目标格式在 A14–16 真机上能进程内解码且 PCM 与参考一致；`libechotide_codec.so` 仍在预算内。

### S3 输出层脱钩

范围：`PcmAudioSink`（680 行）与 `UsbExclusiveAudioSink` 当前实现 media3 的 `AudioSink` 接口，抽出自有 `PcmOutput` 接口；过渡期同时实现两套，ExoPlayer 仍走 media3 接口。

完成标准：音量、USB 独占、暂停恢复、欠载策略行为不变；`assembleRelease` + 真机播放冒烟通过。

### S4 自建播放引擎

范围：`MediaExtractor` + `MediaCodec` + native 解码核 + 自有缓冲与时钟，实现 `PlaybackEngine`（`engine/PlaybackEngine.kt` 已是现成接缝），与 `ExoPlayerEngine` 并存，用开关切换。

完成标准：与 ExoPlayer 引擎 A/B 听感一致；seek 精度、连续切歌 50 次无泄漏、缓冲策略（`PlaybackBufferPolicy`）行为等价。

### S5 会话层替换

范围：`MusicPlaybackService`（438 行，MediaSessionService）换成前台服务 + 平台 `android.media.session.MediaSession` + `MediaStyle` 通知；`MusicPlayerHelper`（374 行，MediaController）换成自研 Binder 客户端，UI 侧按自研接口取状态。

完成标准：通知栏、锁屏、蓝牙/耳机按键、系统音量面板、车机控制均可用；`HighlightFadeController`、`SleepTimerController`、`PlaybackProgressTracker` 行为不变。

### S6 删除依赖

范围：移除 `media3-exoplayer`、`media3-session`，清空 23 个引用 `androidx.media3` 的文件。

完成标准：`grep -r androidx.media3 app/src` 为 0；全量单测与真机回归通过；Release 产物交付。

## 四、风险登记

- 无缝衔接：MP3 的 LAME 延迟与 padding、MP4 的 iTunSMPB、Opus 的 pre-skip。media3 的 extractor 已处理这些，换 `MediaExtractor` 后须逐格式验证。
- 精确 seek 与时长：`MediaExtractor` 在个别容器上的时间戳精度不如专用 extractor。
- USB 独占链路（`usb/` 下整套 + `echotide_usb_iso` native 层）对 sink 接口变更敏感。
- 音频焦点、ducking、becoming noisy 的现有行为由 media3 兜底，自建后需重建。
- 通知与系统控制的兼容面（Android 14–17 各版本通知样式、前台服务类型限制）。
- 自建 MP3/AAC 的无缝衔接：LAME 延迟与 padding 需由容器层补，解码器只管出样本；AAC 的 HE-AAC/SBR 不做，遇到即退回 `MediaCodec`。
- 自建解码的位精确性：MP3/AAC 是浮点感知编码，各家实现允许极小误差；验收用逐字节比对只在整数路径（FLAC/ALAC）成立，感知编码按最大样本误差设阈值。

## 五、已否掉的方案

- 期待 `c2.android.inproc.alac.decoder`：平台不存在，A18 路线图也未包含 ALAC。
- 转抄 media3 的 extractor 实现：用平台 `MediaExtractor` + `MediaCodec` 更省，且符合"平台原生 API 优先"。
- Kotlin 侧继续微优化：实测无收益，预测器成本属算法固有。
- 一次性重写播放栈：风险不可控，改为双引擎并存的渐进切换。

## 六、交接规则

- 一次对话只做一个阶段，完成即提交，并在本文件"七、进度"打勾。
- 每个阶段收尾必须给出：四件套结果、lint 计数、改动文件清单、交付产物、下一阶段前置条件。
- 阶段中发现的新前置条件或阻塞，写入本文件，不靠对话记忆传递。

## 七、进度

- [x] S0 基线与计划
- [x] S1 ALAC 原生解码核（含删 Kotlin 核、PCM 进 native、单 so 与体积门禁）
- [ ] S2 其余格式的进程内解码（FLAC ✅；WAV ✅；MP3 ✅；Opus 🟢 全链路已接、PLC 已完成、tv08 仅剩校验量；AAC-LC 已放弃并移除；Vorbis）
- [ ] S3 输出层脱钩
- [ ] S4 自建播放引擎
- [ ] S5 会话层替换
- [ ] S6 删除依赖

## 八、S2 收尾：接通 FLAC 的进程内播放（已完成 2026-12-10）

结论：`dequeueOutputBuffer()` 返回 null 不是适配层的毛病。media3 的 `SimpleDecoder` 自带解码线程（`ExoPlayer:SimpleDecoder`），`dequeueOutputBuffer()` 只交出已完成的结果，`queueInputBuffer()` 之后立刻取必然是 null——调用方要等，不能把队列为空当成解不出来。适配层本身与 ALAC 同一形状，未改动。

落地：`FlacNativeDecoderTest` 补回 `media3 适配层逐帧喂入与参考 PCM 一致`（按真实帧长喂入，轮询等输出，超时 5 s 才判失败，输出与参考 PCM 逐字节一致）；`AudioOnlyRenderersFactory` 把 `FlacAudioRenderer` 提到 `MediaCodecAudioRenderer` 之前；新增 `FlacPlaybackSmokeTest` 真机驱动 ExoPlayer 播 `conformance-lpc.flac`，断言进入 READY、首个渲染器是 `FlacAudioRenderer` 且处于启用态、2 s 观察窗内进度推进过半。

以下为当时的任务说明，保留备查。

**一句话任务：修通 `FlacDecoder` 的 media3 适配层冒烟测试（`dequeueOutputBuffer()` 现在返回 null），把 `FlacAudioRenderer` 移到 `MediaCodecAudioRenderer` 之前，再真机播一首 FLAC 验证。**

以下是同一件事的细节，冷启动也能直接开工，不需要读历史对话。

### 现状

- **解码核已完成并验证**：`app/src/main/cpp/echotide_codec/flac/FlacDecoderCore.{h,cpp}`；官方一致性测试集四份文件（分区 / LPC / escaped 分区 / wasted bits）的 STREAMINFO MD5 全部吻合；真机 `FlacNativeDecoderTest` 4 项通过。
- **播放链路已接好但排在后面**：`AudioOnlyRenderersFactory` 里 `FlacAudioRenderer` 位于 `MediaCodecAudioRenderer` **之后**，等于只当兜底。原因唯一：它的 media3 适配层 `playback/flac/FlacDecoder` 没跑通冒烟。

### 要解决的问题

曾经有一个临时 instrumented 测试（已删除），按真实帧边界逐帧喂 `FlacDecoder`：

- 用 `FlacNativeDecoderTest.frameSizes()` 同源的切分拿到每帧字节数，`dequeueInputBuffer()` → `ensureSpaceForWrite(size)` → 写入 → `flip()` → `timeUs = 0` → `queueInputBuffer()`；
- 紧接着 `dequeueOutputBuffer()` 返回 **null**，报"第 0 帧没有解出输出"；
- 之前修过一处：`DecoderInputBuffer.data` 在 `ensureSpaceForWrite(size)` 之前是 null，已补。

参照物：`playback/alac/AlacDecoder` 是**同一形状**的适配层，且在真机上工作正常（ALAC 播放已上线），可逐行对比。

### 排查路径（建议顺序）

1. 读 media3 1.11.1 里 `SimpleDecoder.queueInputBuffer` / `dequeueOutputBuffer` 的契约：输出是在 dequeue 时才解出来的，注意 `queuedInputBufferCount`、`inputBuffer.timeUs`、`flags`（别误设 END_OF_STREAM）。
2. 在 `FlacDecoder.decode()` 开头临时 `throw RuntimeException("hit")`，确认它到底有没有被调用：若没被调用，问题在排队契约；若被调用，问题在输出缓冲。
3. 检查 `frameByteCount(outputEncoding)` 是否为 0——`sampleCount` 为 0 时 `outputBuffer.init(timeUs, 0)` 等于什么都不写。
4. 若还不通，绕开适配层直接验：测试里手工调 `NativeCodec.decodeFlac` + `writePcmFlac`，确认内核没问题再回头查 media3 层。

### 验收标准（全部满足才算完成）

1. 恢复 `FlacNativeDecoderTest` 里被删掉的 `media3 适配层逐帧喂入与参考 PCM 一致` 测试并让它通过（按真实帧长喂入，输出与 `flac-lpc1-mono16.pcm` 逐字节一致）。
2. 把 `FlacAudioRenderer` 移到 `MediaCodecAudioRenderer` **之前**（进程内优先），保留注释说明"解不了时由 `supportsFormatInternal` 返回不支持来自动回退"。
3. 真机播放冒烟：用 `app/src/test/resources/audio/conformance-lpc.flac` 等真实文件实际播放；无法做 UI 冒烟时，至少用 instrumented 测试驱动播放器跑 2 秒并断言状态进入 READY、`currentPosition` 在推进。
4. 四件套（`assembleDebug` / `testDebugUnitTest` / `lintDebug` / `assembleRelease`）全绿、lint 0 issue、`FlacNativeDecoderTest` 与 `AlacNativeDecoderTest` 各 4 项仍全过。

### 不要做

- 不要为了通过测试把断言放宽（比如只比长度不比内容）。
- 不要在冒烟通过之前把渲染器提到最前：`supportsFormatInternal` 返回 HANDLED 后没有回退，等于拿 FLAC 播放赌一条未验证的路径。
- 不要改解码核的算术：MD5 已对齐，任何改动都要重跑一致性测试集。

### 之后（不在本轮）

WAV → MP3 → AAC-LC → Opus → Vorbis，一个格式一个对话。WAV 是纯 PCM 直通，最适合用来把"播放冒烟"这套流程固化下来。

## 九、AAC-LC 当前状态（2026-12-10，未发布）

**2026-12-11 决定：放弃 AAC-LC 自建核并已整体移除**（native 核与码表、JNI、播放与分析两处适配、测试与夹具、`tools/aac_fixture`）。取舍：AAC 在任何设备上都由平台解码器提供，自建核的收益只是免去 `mediaswcodec` 的跨进程开销，而代价是约 3.4 千行加 4.2 万字节码表，以及下面第 3 条那种接口级改动才能修完的首帧残差。播放与分析均回到 `MediaCodec` 路径。

以下为移除前的状态，保留备查。

结论：AAC-LC 的 native 核、JNI、media3 适配、渲染器与两条分析链都已接通，但**首帧窗切换过渡区还有残差**，所以不算完成，版本号也没升。

已完成：

- `echotide_codec/aac/`：ADTS/raw_data_block、Huffman/比例因子、TNS、PNS、M/S、强度立体声、长短窗重叠、4N 点 FFT 的 IMDCT；`AacTables` 由 ISO 常量生成。
- 只接管 AOT=2、1–2 声道、能解析 ASC/esds 的流；HE-AAC、DRM、缺 csd 回退 `MediaCodecAudioRenderer`。
- 播放链 `AacAudioRenderer` 已排在系统解码器前；分析链 `SpectrogramDecoder` / `ReplayGainAnalyzer` 已接 AAC。
- 测试：`AacNativeDecoderTest`、`AacPlaybackSmokeTest`（ADTS + MP4）、`AacAnalysisSmokeTest`、`AacSpecificConfigTest` 全过；`assembleDebug` / `testDebugUnitTest` / `lintDebug` / `assembleRelease` 全绿。

未完成：

1. **只有起播第 1 帧的 448..575 段对不齐**（不是交接旧稿写的「前 448 个样本」）。2026-12-11 真机实测：`AacPlatformCompareTest` 把本核与安卓平台解码器（`c2.android.aac.decoder`）按 4 字节浮点逐样本比，稳态最大差 **0.000000**（满幅 1.0），`aac-lc-mono48` 24 帧、`aac-lc-stereo44` 45 帧全部一致；只有起播第 0、1 帧因为窗口历史起点不同而不计。ffmpeg 参考 PCM 的比对结果一致（稳态 134 dB）。
2. `AacNativeDecoderTest` 现在**只跳过第 0、1 帧**（原先是跳前 4 帧，多跳了两帧，把问题范围说大了）。
3. 残余根因已查清（对照 `Tmp/fdk-aac`）：短窗帧（EIGHT_SHORT）只盖 1024 个样本里的 576 个，fdk-aac 的 `imlt_block()` 有一段**待输出缓冲**把样本攒着、下一帧补齐再交；我们的核是定长一进一出，短窗帧盖不住的 448 段没处放。要彻底修完得把 `AacDecoderCore` 的接口从定长改成可变长（`decode()` 返回本次交出的样本数、短窗帧返回 0），`AacDecoder` / JNI / 渲染器 / 分析链四处跟着放开。这是接口级改动，单独一轮做。
4. 修完之前不升版本号、不出包。

之后：Opus（新对话）→ Vorbis。Opus 只做解码，SILK + CELT、pre-skip 交给容器层。

## 十、Opus 当前状态（2026-12-11，未接入播放）

结论：CELT、SILK、Hybrid 三种模式的**解码到 PCM 全链路**已打通，并接进了 JNI、media3 渲染器与分析链；真机 instrumented 测试通过（解码对拍、播放冒烟）。版本号未动。

已完成（`app/src/main/cpp/echotide_codec/opus/`）：

- `OpusRangeDecoder`：区间解码器，含 raw bits、`ec_dec_uint`、1/8 位 `tell`；所有算术按规范逐位复现。
- `OpusPacket`：TOC、四种帧打包（code 0–3）、长度与时长校验、OpusHead 解析。
- `OpusMdct`：3/5/2 混合基 FFT + CELT 反向 MDCT（预旋转/后旋转/镜像加窗），旋转因子按 `cos(2π(i+0.125)/N)` 生成。
- `OpusCelt`：能量包络（Laplace 粗能量 + fine + finalise）、动态提升、分配 trim、静态分配表插值、PVQ（U(n,k) 递推 + cwrs 索引）、spread、时频重排（Haar/Hadamard）、anti-collapse、反归一化、后置滤波、去加重。
- `OpusTables`：RFC 规范常量表（窗、频带边界、静态分配、脉冲缓存、能量概率模型、trim/spread/tapset icdf、eMeans），由开发机脚本从规范表抽取生成，不进脚本。
- `OpusSilk`：SILK LP 层的参数解码——VAD/LBRR 头、立体声预测与 mid-only、帧类型、子帧增益、两级 NLSF VQ（含 EXT）、NLSF 反量化/稳定化、NLSF→LPC（定点多项式构造）、音高滞后与 LTP 系数、壳编码激励（脉冲/LSB/符号）；以及合成——激励、LTP 再白化/缩放、LPC 重建、立体声 MS→LR、自带的多相重采样到 48 kHz。
- `SilkTables`：SILK 规范常量表 62 张（NLSF 码本、增益/音高/LTP 的 iCDF、壳编码表、余弦表等），同样由脚本生成。
- `OpusDecoderCore`：TOC 分派、SILK/CELT/Hybrid、模式切换时的 5 ms 冗余帧解析与最终区间异或（`主解码器 rng ^ 冗余帧 rng`）。
- **接入**：JNI `createOpus/decodeOpus/writePcmOpus/destroyOpus`（解析 OpusHead、扣 pre-skip、应用 output gain）；`OpusNativeDecoder`、media3 `OpusDecoder`、`OpusAudioRenderer`（排在 `MediaCodecAudioRenderer` 之前）；频谱与响度两条分析链也接上同一解码核。
- 解码顺序与参考实现一致：`celt_decode_with_ec` 与 `silk_Decode` 的符号序列逐条对齐。

验收（开发机，Xiaomi 之外）：

- 官方 12 份测试向量全部解完，ASan 下无越界；其中 **11 份每包最终区间与 .bit 记录值完全一致**，tv08 仅 1/1247 包不符（纯 CELT 多帧包的第二帧，待查）。
- 分模式看：纯 CELT（01/07/11）、纯 SILK（02/03/04）、纯 Hybrid（05/06）均 0 处不符；混合模式（08/09/10/12）除 tv08 外均 0 处不符。
- SILK 内部 16 kHz PCM 与 libopus 逐样本比对：抽查第 0–16 帧、300–305 帧（含 voiced 与状态切换）**误差为 0**。
- 与 ffmpeg 解码同一文件对拍：CELT 131.8 dB、单声道 SILK 31.8 dB、立体声 SILK 11.7 dB、Hybrid 13.0 dB；SILK/Hybrid 的差距主要来自参考解码器自身的浮点 SILK 与不同重采样器，不是位流或合成错误。
- 与 libopus 的 48 kHz 输出对拍：CELT 134–135 dB；SILK/Hybrid 7–12 dB——差异集中在重采样器（我们的是线性相位多相 FIR，libopus 是它的多级重采样），内部 16 kHz 信号本身一致。
- 真机 instrumented：`OpusNativeDecoderTest` 覆盖纯 CELT 与纯 SILK 夹具——CELT 与平台解码器逐样本一致，SILK 的 10 ms 能量包络平均相对误差 < 1%，包数与预跳过扣减正确；`OpusPlaybackSmokeTest` 确认 `OpusAudioRenderer` 接管播放且进度推进。
- 开发期用 libopus 逐包 trace 对拍中间状态（tell、半径、各符号值），CELT 与 SILK 的解码路径都能对上。

踩过的坑（下一层直接照做）：

1. 带宽枚举别混用：CELT-only 的 config 只映射 NB/WB/SWB/FB（没有 MB），Harness 曾把 FB 当成 SWB，解码上限少两带，整帧错位。
2. `tf_change` 在 `quant_band` 里是**局部副本**，改写它不能影响同一频带的 side/后续调用；直接改上下文会让块数翻倍错位。
3. `interp_bits2pulses` 里 `ebits` 的计算必须先 `IMAX(0, …)` 再做除法，负数直接除再右移会得到负 ebits。
4. 多帧包的最终区间只在**整包最后一帧**后核对；逐帧核对会把正常的多帧包误报成不一致。
5. `setStreamChannels` 每包都要设，不能只在“与输出声道不同”时设——单声道包之后切回立体声会漏设。
6. SILK 壳解码的符号顺序是固定的深度优先顺序（3→2[0]→1[0]→0[0..1]→1[1]→…），不是先解完 2 层再解第 1 层；顺序错了只会让含脉冲的帧整段错位，静音帧照常。
7. 立体声 side 声道的条件编码下标等于**当前区间号**（mid 先处理并把计数自增了），写成 i−1 会让 side 从第二个区间起用错 cond。
8. 过渡冗余帧的 CELT end band 用**本包带宽**（NB/MB/WB 对应 13/17），不是 21；CELT reset 还会把 stream channels 清回输出声道数，reset 后必须重设。
9. CELT PVQ 的脉冲暂存要按最大频带宽度开（LM=3 时 176），按 128 开会越过栈（ASan 抓到）。
10. 多帧包的最终区间只取最后一帧；过渡包是 `主解码器 rng ^ 冗余帧 rng`，两者不能混。
11. WB 的 NLSF 量化步长是 0.15（9830），NB/MB 是 0.18（11796）；共用一个常量会让 16 阶码本的第一个 NLSF 偏掉，早期只在窄带下看不出来。
12. NLSF→LPC 里已经做了稳定性带宽扩展，**别再在外面补一次** StabiliseLpc：会把本来合法的系数再扩一遍，第 2 个子帧起就开始偏。
13. 立体声 MS→LR 的缓冲比输出多两个样本（历史 2 样本、解码帧从下标 2 起、输出从下标 1 起），照搬时漏掉这个偏移会整体错一位。
14. 平台的 Opus 解码器（MediaCodec）在 SILK 上与 ffmpeg/libopus 参考并不一致（NCC 约 0.96）；真机对拍 SILK 别拿平台当裁判，用 10 ms 能量包络或回开发机对拍，CELT 才适合逐样本比。

未完成：

1. tv08 那一个纯 CELT 多帧包的最终区间残留差（1/1247）。2026-12-11 复查：该包的 **PCM 输出与 libopus 完全一致（0.000000）**，只有 `finalRange` 这个校验量对不上，不影响播放。根因是包里第二帧只有 1 字节，libopus 对 `len<=1` 走丢包隐藏路径，我们原来走静音——现在也改成了丢包隐藏（见第 3 条），但区间值仍未对齐，不值得为它单独追。
2. 多流映射（>2 声道）的 Opus 回退到系统解码器；当前自研核只接单流 1–2 声道。
3. 体积：release 的 `libechotide_codec.so` strip 后由 114,920 B 增至 **120,752 B**（PLC 增量 5,832 B），现有预算 128 KiB 够用，不调。
4. 开发期对拍工具只留在本机 `Tmp/opus/`（libopus 参考实现、官方向量、`.bit`/Ogg 解析脚本、逐包 trace），不进仓库。

## 十一、Opus 丢包隐藏（PLC，2026-12-11 已完成）

范围：`opus/OpusPlc.{h,cpp}`（基音搜索、自相关、Levinson-Durbin、FIR/IIR）、`OpusCeltDecoder::conceal()`、`OpusSilkDecoder::conceal()`、`OpusDecoderCore::concealPacket()` 与 JNI `concealOpus`。

实现要点（对照 libopus）：

- **CELT**：连续丢包 <40 ms 且从全带起点开始时按基音周期外推（4 倍抽取粗搜 + 2 倍细搜 + 伪插值，S1/S2 能量比判断是否衰减）；否则用噪声填充（能量包络逐帧衰减 + 伪随机谱形 + 后置滤波沿用上一帧参数）。
- **SILK**：保持上一帧的 LPC 与增益做外推，连续丢包逐帧衰减；缺失的 LBRR（FEC）重建留作后续。
- **补多长由调用方定**：与 libopus 的 `opus_decode(NULL, frame_size)` 一致，`setConcealSamples()` 指定，缺省按上一包帧长。
- **空帧语义**：CELT 收到 `len<=1` 的空帧不再吐静音，改走丢包隐藏。
- 顺手删掉 `OpusSilk.cpp` 里未引用的 `residualQ14`（编译告警）。

验收：

- 官方 12 份测试向量重跑，**零回归**（与改造前完全一致，tv08 仍是那 1 处区间差）。
- 构造 tv01 丢 3 包的流，与 libopus 同场景对拍：输出样本数完全一致（2859840 = 2859840），前 250 帧逐样本 `0.000000`，差异集中在丢包段及其后的 11 帧（PLC 外推实现与 libopus 的定点/浮点细节不同，属预期）。
- 真机 `OpusNativeDecoderTest` 新增「丢包时按请求长度外推而不是吐静音」，断言外推样本数正确、能量非零且不放大；连同原有的 3 项 + `OpusPlaybackSmokeTest` 全部通过。

踩过的坑：

1. **直接缓冲默认是大端**，PCM 数据是小端；读浮点样本必须 `order(ByteOrder.nativeOrder())`，否则读出来是 NaN 或 1e26 量级的乱码。这个坑在 `PcmConversion` 里已有注释，写测试时还是栽了一次。
2. `decodeMem_` 是二维数组，不能 `reinterpret_cast` 成指针数组传给按 `const float* const*` 取值的函数，要显式建一个临时指针数组。
3. PLC 里的历史缓冲按解码历史长度（2048+120）开，不能按 `kPlcMaxPeriod`（1024）开——后者会把 `halfLength` 算成 1024 并越界写。
4. 丢包补齐长度要跟调用方的 `frame_size` 走，不能想当然用上一包的帧数；libopus 在连续丢包时会一直补到调用方要求的长度。


