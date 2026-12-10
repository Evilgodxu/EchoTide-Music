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

### S2 其余格式的进程内解码（待做）

为什么必须自建：Android 17 才把 Opus/AAC（API 37）、FLAC/MP3（API 37.2）做成进程内解码器，A14–16 上这些格式只能走 `MediaCodec`（`mediaswcodec` 进程 + IPC + 独立进程功耗），而本项目 minSdk 34。也就是说 A14–16 想"进程内解码"，除 ALAC 外每个格式都得自己写。

范围（按优先级，一个格式一笔提交，各自独立验收）：

| 格式 | 规模估计 | 难点 | 验收方式 |
|---|---|---|---|
| FLAC | 帧头 + 子帧 + 残差 + 立体声解相关，约 1.2 千行 | 预测阶数自适应、CRC、24bit 打包 | 与 `flac -d` 输出逐字节比对；真机播 `sample.flac` |
| MP3（Layer III） | 约 2–2.5 千行 | Huffman 表、IMDCT、混合滤波器组、位储池 | 与 `ffmpeg -f s16le` 比对；LAME 延迟/padding 由容器层补 |
| AAC-LC | 约 3–4 千行 | 窗切换、TNS、PNS、耦合、SBR 不做 | 与平台 `c2.android.aac.decoder` 比对；只做 LC，不支持 HE-AAC |
| Opus | 约 6 千行 | SILK + CELT 双引擎、预跳过、重采样 | 与 `opusdec` 比对；只做播放（解码）不做编码 |
| Vorbis | 约 2–3 千行 | codebook 解析、floor/residue | 与 `oggdec` 比对 |

共同约定：

- 解码实现放 `app/src/main/cpp/echotide_codec/<format>/`，只依赖 `codec_common` 的位流、PCM 写出与状态码；JNI 入口加在 `jni_bridge.cpp`；单 so 不拆库。
- 一律 `malloc/free` + placement new，不用 std 容器、异常、RTTI；新增格式后 `checkNativeSize` 的预算在同一笔提交里抬高，并在提交信息里写明增量字节。
- 每个格式都要有真机 instrumented 比对测试（golden 摘要或逐字节），并真机播放冒烟。
- 播放链路切换方式与 ALAC 相同：`MediaCodec` 首选，自建核只在该格式没有硬件/系统解码器或系统解码失败时接管；也可用开关强制进程内解码做 A/B。

完成标准：目标格式在 A14–16 真机上能进程内解码并通过播放冒烟；同一格式的 PCM 与参考解码器逐字节一致；`libechotide_codec.so` 仍在预算内。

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
- [ ] S2 其余格式的进程内解码（FLAC → MP3 → AAC-LC → Opus → Vorbis）
- [ ] S3 输出层脱钩
- [ ] S4 自建播放引擎
- [ ] S5 会话层替换
- [ ] S6 删除依赖
