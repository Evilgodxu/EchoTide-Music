# media3 退出与 ALAC 解码器演进计划

面向"自建播放栈 + 更快解码核"的落地路线。每个阶段单独一次对话、单独交付，前一段未通过验收不进入下一段。

## 一、现状结论（2026-12-10 实测）

- ALAC 已经是进程内解码：`alac/AlacDecoder` 是纯 Kotlin 的 `SimpleDecoder`，跑在 ExoPlayer 播放线程，不经 MediaCodec、不经 `mediaswcodec`。
- Android 17 的进程内解码只有 Opus / AAC（API 37）、FLAC / MP3（API 37.2），平台从未提供 ALAC 解码器。ALAC 不存在"换成系统进程内解码器"这条路，A17 上也没有；且这些组件在 A14–A16 上根本不存在，无法回移。
- 播放侧不是瓶颈：96k/24bit 立体声等效 124× 实时，单核占用约 0.8%。
- Kotlin 侧微优化已实测证伪：位读取器改为单字节直取 + 按字节扫一元前缀，吞吐无变化（344 → 347 µs/帧，属噪声），已回退。热点是预测器（每样本两个 `numActive` 长度的循环），属算法固有成本。
- 因此提速只剩 native 一条路，预期 2–3×，收益主要落在整轨批量分析，而非播放。

## 二、基准数据

测试夹具：`app/src/test/resources/audio/alac-frames-prefix.bin`（14 帧真实样本，24bit/96k 双声道，`FRAME_SIZES` 见 `AlacDecoderCoreTest`），40 轮预热 + 200 轮测量，复用单个 `AlacFrameDecoder` 实例。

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

### S1 ALAC 原生解码核（需真机）

范围：新增 `app/src/main/cpp/echotide_alac/`（`AlacDecoder.cpp/h`、`jni_bridge.cpp`，接现有 `CMakeLists.txt`），Kotlin 侧加 `alac/AlacNativeDecoder`，`AlacFrameDecoder` 保留为实现对照；播放与分析两条 ALAC 链路切换到 native。

完成标准：

- 与现有 golden 逐字节一致：`AlacDecoderCoreTest` 的 14 帧 SHA-256 摘要 + 尾部不完整帧摘要，全部在真机 instrumented 测试中复现。
- 每帧耗时 ≤ Kotlin 实现的 50%（同夹具、同预热参数）。
- 分析链路（`SpectrogramDecoder.drainAlac`、`ReplayGainAnalyzer.drainAlac`）输出不变。

前置：连接真机（`adb devices` 当前为空；native 无法在 JVM 上验证）。

### S2 输出层脱钩

范围：`PcmAudioSink`（680 行）与 `UsbExclusiveAudioSink` 当前实现 media3 的 `AudioSink` 接口，抽出自有 `PcmOutput` 接口；过渡期同时实现两套，ExoPlayer 仍走 media3 接口。

完成标准：音量、USB 独占、暂停恢复、欠载策略行为不变；`assembleRelease` + 真机播放冒烟通过。

### S3 自建播放引擎

范围：`MediaExtractor` + `MediaCodec` + native ALAC + 自有缓冲与时钟，实现 `PlaybackEngine`（`engine/PlaybackEngine.kt` 已是现成接缝），与 `ExoPlayerEngine` 并存，用开关切换。

完成标准：与 ExoPlayer 引擎 A/B 听感一致；seek 精度、连续切歌 50 次无泄漏、缓冲策略（`PlaybackBufferPolicy`）行为等价。

### S4 会话层替换

范围：`MusicPlaybackService`（438 行，MediaSessionService）换成前台服务 + 平台 `android.media.session.MediaSession` + `MediaStyle` 通知；`MusicPlayerHelper`（374 行，MediaController）换成自研 Binder 客户端，UI 侧按自研接口取状态。

完成标准：通知栏、锁屏、蓝牙/耳机按键、系统音量面板、车机控制均可用；`HighlightFadeController`、`SleepTimerController`、`PlaybackProgressTracker` 行为不变。

### S5 删除依赖

范围：移除 `media3-exoplayer`、`media3-session`，清空 23 个引用 `androidx.media3` 的文件。

完成标准：`grep -r androidx.media3 app/src` 为 0；全量单测与真机回归通过；Release 产物交付。

## 四、风险登记

- 无缝衔接：MP3 的 LAME 延迟与 padding、MP4 的 iTunSMPB、Opus 的 pre-skip。media3 的 extractor 已处理这些，换 `MediaExtractor` 后须逐格式验证。
- 精确 seek 与时长：`MediaExtractor` 在个别容器上的时间戳精度不如专用 extractor。
- USB 独占链路（`usb/` 下整套 + `echotide_usb_iso` native 层）对 sink 接口变更敏感。
- 音频焦点、ducking、becoming noisy 的现有行为由 media3 兜底，自建后需重建。
- 通知与系统控制的兼容面（Android 14–17 各版本通知样式、前台服务类型限制）。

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
- [ ] S1 ALAC 原生解码核（待真机）
- [ ] S2 输出层脱钩
- [ ] S3 自建播放引擎
- [ ] S4 会话层替换
- [ ] S5 删除依赖
