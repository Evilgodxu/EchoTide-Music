# 项目约定

适用于本仓库。与用户级或全局指令冲突时，以本文件为准。

## 技术栈与依赖

- 单 Activity + Jetpack Compose（Material 3），MVVM + 单向数据流。
- 依赖版本只在 `gradle/libs.versions.toml` 维护，用 `./gradlew refreshVersions` 巡检，不手写版本号。巡检插件从 `~/.m2` 消费，`settings.gradle.kts` 的版本须与 `../refreshVersions/plugins/version.txt` 一致；改动插件源码后先在其 `plugins/` 执行 `publishToMavenLocal`。只接受正式版，不要绕过 `rejectVersionIf` 的连字符过滤。
- Release 优化走 AGP 9.3+ 的 `optimization { enable = true }`，不再写 `isMinifyEnabled` / `isShrinkResources` / `getDefaultProguardFile`。额外保留规则放 `app/src/main/keepRules/*.keep`，只保留仍被依赖的库所需条目。
- 原生层：NDK 30.0.16248370、CMake 4.1.2（Gradle 里 `version` 须与 SDK 已装版本一致）、C++23（`cxx_std_23` + `CXX_EXTENSIONS OFF`）。解码器共用一个 `libechotide_codec`，USB 等时层单独一个 so；新增库一律调 `echotide_configure_shared_library()`。
- 有损解码核（MP3 / Opus / AAC）默认不入库，播放与分析改走平台 MediaCodec；要自研核时用 `-Pechotide.lossyCodecs=true` 或改 `gradle.properties` 同名项重编。开关落到 CMake 的 `ECHOTIDE_LOSSY_CODECS` 与 JNI 入口的编入范围，Kotlin 侧只认 `NativeCodec.lossyCodecsBuilt` 这**一**位。
- 整条技术栈只取当前最新稳定版，不为旧工具链或旧语言级别写兼容层：不支持就让构建失败。C++ 停在 26 之前——C++26 草案投票被否且无编译器完整实现，见 README 的版本基准一节。

## 架构与状态

```text
DataStore → Repository → ViewModel → UiState → UI      状态自上而下
UI → ViewModel → Repository → DataStore                事件自下而上
```

- 应用级状态（主题 / 语言 / 版本）由 Activity 作用域的 `MainViewModel` 聚成 `AppUiState`，经 `LocalMainViewModel` 下发。
- 页面级状态由 `{Screen}ViewModel` 持有 `MutableStateFlow<{Screen}UiState>`，对外只暴露不可变 `StateFlow`。
- 导航是分层覆盖层（`navigation/AppRoot.kt`）：播放页常驻底层，设置 / 频谱 / 元数据作为 `AppDestination` 覆盖层从右侧滑入；每层独立 `ViewModelStore`，关闭即清空。没有路由栈，不引入导航库。
- 状态变化只用框架机制：`StateFlow`、`collectAsStateWithLifecycle()`、`CompositionLocal`。
- 手动 DI：`App` 构造 `AppContainer`，系统组件经 `(application as App).container` 取单例；不引入 Hilt / Koin / Dagger。启动编排属于 `App.onCreate`。
- ViewModel 只依赖仓库接口，不直接触碰 DataStore、文件或网络。

## 数据持久化

- 统一 DataStore，不用 SharedPreferences。键值用 Preferences DataStore（键放 `SettingsKeys`），结构化数据用类型化 DataStore + kotlinx.serialization。
- 每份数据在存储模块旁以 `PersistedData(..., DATA_STORE_JSON)` 声明；读写与存储页统计共用这一处名字。
- 写入一律 `suspend` + `DataStore.updateData {}`，整份原子提交，不做「内存先改、异步补写」；读取经 `catchPersistenceIo` 兜底 IO 异常。
- `BootMirrorStore` 只是首帧缓存，语义仍以 DataStore 为准。
- 应用语言同时写入系统 `LocaleManager`。
- 旧键值直接废弃：改语义或换单位时删掉旧键与旧读写路径，不写兼容分支、不为既有用户做迁移，读不到就用默认值。

## 测试策略

测试按层覆盖行为，不用截图操作或私有实现断言替代逻辑验证。新增或修改逻辑必须同步补测试；修复缺陷先落一条能复现的回归测试。

### 分层

- **纯逻辑 / 解析 / 容器**：JVM 单测，覆盖正常路径、边界值、畸形或截断输入与往返一致性；容器与编解码保留 Kotlin 参考实现或 Oracle 对照。参考实现即使被 release 的 R8 裁剪，只要仍被单测或仪器化对照引用就不得删除。
- **状态持有者与 ViewModel**：用内存 fake 注入仓库 / 环境 / 时钟，覆盖状态转移、回滚、错误与取消；断言对外暴露的状态和可观察副作用。
- **播放核心与管线**：用 fake source / decoder / sink 驱动装配层，覆盖路由切换与回退、淡入淡出、暂停恢复、曲末与错误回退；不依赖真实设备或 MediaCodec。
- **原生解码核**：JVM 只测纯 Kotlin 逻辑与容器头解析；so 行为由 `app/src/androidTest` 的等价或对照测试在真机验证，改动 C++ 同时验证标准与 `-Pechotide.lossyCodecs=true` 变体。
- **持久化**：JSON / 序列化往返与损坏兜底用纯编解码测试；依赖 DataStore / Context 的读写只通过 fake 或真机验证，不引入 Robolectric / Mockito / MockK。

### 编写约定

- 位置 `app/src/test/kotlin/`，包名与主源码一致；只测纯逻辑与状态持有者，不测像素级布局。
- 测试方法名用反引号中文描述行为；一条测试只验证一个行为，断言优先对外状态。
- 时间与调度用 `kotlinx-coroutines-test`：`Dispatchers.setMain(StandardTestDispatcher())` + `runTest(dispatcher)`；倒计时 / 重试用 `advanceTimeBy` + `runCurrent`，不 `Thread.sleep`、不依赖真实墙钟。
- 测试之间隔离全局缓存与单例状态，结束后复位（如 `ProxySourceEngine.clearResponseCache`）；夹具复用已有 `MemorySource` / `*Fixtures` / `FakeSettings*`，不放 `Tmp/` 或 `build/`。
- 需要测试入口时用 `internal` 最小暴露；不留长期 `@Ignore`，跳过测试须在测试处写明原因。

## 构建验证

- 按改动范围选择验证，不做无关构建：纯逻辑或状态持有者改动跑 `:app:testDebugUnitTest`；容器、解码或原生改动另跑 `:app:assembleDebug`，涉及有损核时用 `-Pechotide.lossyCodecs=true` 再验一次，必要时在真机跑 `:app:connectedDebugAndroidTest`；UI、资源或清单改动跑 `:app:assembleDebug`；依赖、lint 配置或发布前跑 `:app:lintDebug`；仅改文档或不影响构建的注释无需构建。
- 涉及解码、频谱或响度实现（含容器解复用、原生核、PCM 管线）的改动必须做性能验证：在真机上用现有基准与官方参考库（FLAC 用 `xiph/flac` 同版本 libFLAC，放 `tools/` 不入库）对比解码耗时、频谱与响度耗时，确认正确性一致且无明显回退；不得只凭单测或编译通过判断无性能影响。需要执行这类测试时必须先主动向用户说明测试项与设备，并按用户指定的手机（无线调试）执行，不自行用模拟器结果替代真机。验证结果归档在 `docs/` 下的独立验证报告，并在本文件「真曲目验证记录」保留摘要对照表；每次涉及 Opus 解码核的验证必须同时给出**解码、频谱、响度**三项的**改动前 / 改动后 / 参考对象**对比，不得只写解码或用合成夹具替代真实曲目。参考对象口径：解码用官方 libopus 1.6.1，频谱用纯 Kotlin 参考实现，响度用纯 Kotlin `LoudnessMeter` 并用 FFmpeg `ebur128` 做外部数值校验。
- Lint 须 0 error 0 warning；`allWarningsAsErrors` 已开，弃用 API 必须迁移到等价接口。
- `checkReleaseBuilds = false`：发布前执行 `./gradlew :app:lintRelease` 或 `./gradlew check`。
- 删 `UnusedResources` 前先查依赖库是否按名解析（解开 AAR 看 `values.xml`）。确认误报后在 `app/lint.xml` 定向 `ignore path` 并写明理由，不 `disable` 整个检查。

## 真机测试

- 测试应优先采用不依赖界面操作、甚至无需启动应用的方式，例如单元测试、测试夹具、命令行、adb 命令、读取日志或导出数据来进行验证；避免通过截图定位控件来驱动界面。界面采用直觉式交互，控件位置和手势不固定，基于截图的操作方式无法可靠执行。
- 正常测试用测试变体（debug），`:app:installDebug` 直接装，不用为了保住 release 的数据反复构建覆盖安装 release 包。
- 测试时应直接通过 ADB 授予应用所有权限，不依赖界面弹窗逐项确认。
- 签名冲突时允许先卸载已装的发布变体，测试结束后再按需装回 release。

## 测试夹具

- 合成与开源夹具统一放 `tools/testdata/`（`/tools/` 不随仓库发布）；`generated/` 放可由脚本重建的素材，`upstream/<项目>-<版本>/` 是开源素材的唯一固定存放处。
- 不要从 `Tmp/` 或 `app/build/` 引用夹具，也不要往里写：前者会被清理重写，后者会被 `clean` 删除。
- 新增开源素材时按上游项目 + 版本建目录，并在 `tools/testdata/README.md` 的来源表补上仓库地址、版本与许可证。
- 真机夹具用 `tools/testdata/push.ps1` 推到 `/sdcard/Android/data/com.yichao.evilgodxu/files/bench/`；安装 app 会清空该目录，装完必须重推。

## 真曲目验证记录

### Opus 高清曲目三方对比（2026-12-22）

夹具：`Tmp/DEMON'S_SHOT.wav`（48 kHz / 24 bit / 立体声，255.238 s）经
`ffmpeg -c:a libopus -b:a 256k -vbr on -application audio` 编码为
`tools/testdata/generated/loudness/18-Opus-256k.opus`（48 kHz 立体声，
258.6 kbps，8,249,741 字节，255.2446 s，12,763 包）。真机 2107119DC（YUEFAN，
Android 14），改动前基线为 `5842600f` 之前 C++ 重编，改动后为当前 HEAD；两侧
使用同一测试 APK 与同一夹具。

**解码（`OpusTrackBenchmarkTest`，12,763 包 / 255.254 s，重复 3 组取最好）**

| 指标 | 改动前 | 改动后 | 参考对象：官方 libopus 1.6.1 |
| --- | --- | --- | --- |
| 只解包 | 94.01 µs/包（212.7× 实时） | 93.81 µs/包（213.2× 实时） | 68.38 µs/包（292.5× 实时，`opus_decode_float` 纯 C，无 JNI/writePcm） |
| 解包+FLOAT | 95.21 µs/包（210.1× 实时） | 94.86 µs/包（210.8× 实时） | — |
| 解包+INT16 | 96.24 µs/包（207.8× 实时） | 96.02 µs/包（208.3× 实时） | — |
| 解码输出 | 与改动后逐字节一致，SHA-256 `25B4F288…93A4C` | 同左 | 对齐 pre-skip 312 帧后：24,504,336 样本中 100,900 个差 1 LSB，最大误差 1 LSB，SNR 106.90 dB |

**频谱（`SpectrumAnalysisBenchmarkTest` / `OpusTrackBenchmarkTest`，整曲端到端）**

| 指标 | 改动前 | 改动后 | 参考对象：纯 Kotlin 参考实现 |
| --- | --- | --- | --- |
| 耗时 | 1413 ms（181× 实时） | 1427 ms（179× 实时） | 1518 ms（168× 实时） |
| 矩阵 | 1496 × 512 | 1496 × 512 | 1496 × 512 |
| CRC32 | `0x23F18003` | `0x23F18003` | `0x6715E5FB` |
| 与参考逐字节 | — | 63 / 765,952 字节不一致（0.0082%），最大档差 1 | 基准 |

**响度（`ReplayGainBenchmarkTest` / `OpusTrackBenchmarkTest`，整曲端到端）**

| 指标 | 改动前 | 改动后 | 参考对象：纯 Kotlin `LoudnessMeter` | 外部校验：FFmpeg 9.1 `ebur128=peak=true` |
| --- | --- | --- | --- | --- |
| 耗时 | 2024 ms（126× 实时） | 2028 ms（126× 实时） | 12,278 ms（21× 实时） | 主机 FFmpeg 1.94 s（132×，仅作独立数值校验） |
| 响度 | -5.65 LUFS | -5.65 LUFS | -5.65 LUFS | -5.6 LUFS（0.1 精度） |
| 增益（目标 -18 LUFS） | -12.35 dB | -12.35 dB | -12.35 dB | -12.4 dB |
| 真峰值 | 1.1445 | 1.1445 | 1.1445 | 1.1 dBFS（约 1.135） |

结论：解码耗时小幅改善；频谱与响度耗时在抖动范围内，无回退；改动前后频谱
逐字节一致、响度逐位一致；解码 PCM 与官方 libopus 最大仅差 1 LSB。完整报告见
`docs/Opus-RFC8251-对齐与验证报告.md` 第 4.3 节，真机结果文件在
`tools/bench-results/{before,after}/`（`tools/` 不入库）。

复现入口：夹具由 `tools/testdata/generate-loudness.ps1` 生成并推真机
`files/bench/`；真机运行 `OpusTrackBenchmarkTest`、`ReplayGainBenchmarkTest`、
`SpectrumAnalysisBenchmarkTest`；官方参考用 `tools/opus-bench/libopus_bench.c`
与 `libopus_bench 2 18.bit`，`opus_demo -d 48000 2 demo.bit ref.pcm`（`.bit`
第二字段写 0 跳过 final-range 校验），外部响度用 FFmpeg `ebur128`。

### 自研 Opus 核优化实测（2026-12-22）

改动：Opus 包跳过 `MsbBitReader` 的尾部补零（区间解码器自带边界判断）；
`OpusRangeDecoder` 热方法移到头文件内联；`NormaliseResidual` 用 NEON 做
int32→float + 乘增益；`echotide_codec` 开启 LTO，但 `OpusCelt.cpp` 单独
`-fno-lto` 保持浮点收缩方式不变。真机 YUEFAN 上基线与优化 APK 交替各跑两次
（`OpusTrackBenchmarkTest`，同一测试 APK/夹具）：

| 指标 | 基线（`tools/bench-apk/after.apk`） | 优化后 | 变化 |
| --- | --- | --- | --- |
| 只解包 | 94.39 / 94.57 µs/包 | 93.17 / 93.17 µs/包 | -1.4% |
| 解包+FLOAT | 95.92 / 95.69 µs/包 | 94.61 / 94.23 µs/包 | -1.4% |
| 解包+INT16 | 96.84 / 96.97 µs/包 | 95.39 / 95.57 µs/包 | -1.4% |

正确性：16bit 整曲 PCM SHA-256 仍为
`25B4F288EB8C42DC450AF031C0C52FED9DE4625493575521932B6D4F03793A4C`，
与优化前逐字节一致；`OpusRfc8251Test`（3）、`OpusNativeDecoderTest`（3）、
`OpusTrackBenchmarkTest`（4）全通过。`OpusSpectrumEndToEndTest#长曲时间轴保持等距`
在基线与优化后均失败（历史夹具问题，与本次改动无关）。

未采用：JNI `GetPrimitiveArrayCritical` 零拷贝 95.5 µs/包、direct ByteBuffer
零拷贝 95.1 µs/包，均慢于原 `GetByteArrayRegion` 拷贝（临界区/直取地址的 JNI
开销大于 ~646 字节拷贝）；NEON MDCT 合并与迭代 FFT 未提速（93.3 → 95.2 µs/包）
且后旋转浮点舍入使 PCM 漂移；全量 LTO 可达 92.0–92.1 µs/包，但 24,504,336 个
样本中 8,465 个差 1 LSB，因此保留排除 `OpusCelt.cpp` 的位精确版本；`Opus` 热文件
单开 `-O3` 无收益略慢。

## 页面模块

页面根包只放骨架：`XxxScreen.kt`、`XxxUiState.kt`、`XxxViewModel.kt`、`XxxEnvironment.kt`；其余文件进 `assembly/`、`component/` 或按业务语义新建的子目录。

- **优先复用现有形态**：能留在当前页内的，依次用页内层级（只换标题与内容、接管返回，如 `SettingsPage`）→ 页内面板 / 弹窗 / 分层覆盖层；只有从别的页面进入的目的地才新增 `AppDestination` 与页面骨架。
- `assembly/` 必需：布局由 `component/` 组件组装，组装器不承载业务逻辑。仅当两种形态的区块结构确实不同才拆 `compact/` 与 `expanded/`（当前只有首页），二者共用同一份 `UiState` 与事件回调。
- `{Screen}Screen` 只做 ViewModel 连接、尺寸类计算与跨形态副作用；至少一个无状态 Composable 可脱离 ViewModel 预览。
- 跨页面组件放 `ui/component/`，页面内组件放该页 `component/`。

## 布局与自适应

- 窄窗与宽窗都要成立。窗口尺寸类只在 `{Screen}Screen` 计算并作为参数下传，组件不自行读取尺寸。
- 形态差异优先用「布局标志位 + 宽度上限」（`ContentPane`）表达，同一份内容不维护两套组装器。
- 页面的下一级以页内层级留在本页，共用标题栏与转场；层级可自带状态持有者（如 `CacheViewModel`）。

## 界面

- 遵循项目现有风格，照着首页与设置页的既有实现做，不另立规范。
- 颜色只取 `MaterialTheme.colorScheme`（`theme/Color.kt` 与图表分类色除外）；形状、间距、透明度、动效取 `theme/Style.kt` 的 `AppShape` / `AppSpacing` / `AppAlpha` / `AppMotion`，不写字面量。
- 深浅两套主题都要成立；共享组件能覆盖就不得自造（`PageTopBar`、`ContentPane`、`GroupCard`、`AppDialog` / `DialogCard` / `DialogOption`、`AppSwitch`、`ExpandPicker`、`AppIcons`）。
- 首页是唯一沉浸舞台；其余页面跟随主题，自行 `navigationBarsPadding()`（带键盘的页面取 `ime.union(navigationBars)`）。

## 依赖库资源覆盖

- 覆盖库的通知图标等资源：同名同类型放对应 `res/`，位图放 `drawable-nodpi/`。
- 覆盖意图写在资源旁的代码注释或 `lint.xml` 理由里，避免被当成无用资源删除。

## 注释

- 注释讲意图与取舍，不复述代码，不写来源考证与变更过程。临时埋点用完即删。

## 提交与交付

- 提交信息用 `type(scope): 中文描述`，type 取 `feat` / `fix` / `refactor` / `build` / `docs` / `perf`；正文说明为什么改。
- 提交信息只署名仓库配置的作者，不加 `Co-Authored-By` 等副署行——不署豆包、DeepSeek 或任何 AI / 工具名。
- 版本号提升单独一笔 `build: 升级版本号至 x.y.z`。
- 多行消息用 Bash heredoc（`git commit -F - <<'MSG'`）；本机是 Git Bash，不要用 PowerShell here-string。未推送时用 `git commit --amend -F -` 改正，已推送不改写历史。
- 改动落地并验证后直接用两条 Gradle 指令构建发布包：先跑 `./gradlew :app:assembleRelease -Pechotide.lossyCodecs=true`，把产物 `app/build/outputs/apk/release/EchoTideMusic-<versionName>-arm64-v8a.apk` 复制为 `app/build/outputs/apk/release-full/EchoTideMusic-<versionName>-full-arm64-v8a.apk`（含 MP3 / Opus / AAC 自研核；变体输出目录会被下一趟构建清理，故另放一处）；再跑 `./gradlew :app:assembleRelease`，标准版留在 `app/build/outputs/apk/release/EchoTideMusic-<versionName>-arm64-v8a.apk`（不含自研有损核）。两者签名与版本码相同，可互相覆盖安装；交付前确认两个包的修改时间晚于最后一次代码改动，并确认两包的解码库大小确实不同。
- 用户要求推送时，先推代码，再问一句是否顺带发 GitHub Release。tag 用版本号：先 `git tag -a` 并推 tag 再建 Release（短 SHA 传给 `target_commitish` 会被判为无效 tag），标题 `EchoTideMusic-<versionName>`，附件就是同一份 arm64 APK。
- Release 正文面向使用者写，不堆提交信息：开头一句概述本次主题，再分「新增 / 改进 / 修复」列要点（没内容的分节就不写），条目讲清改了什么、为什么值得注意；结尾给安装说明（架构、覆盖安装）与 `compare` 完整变更链接。

## 历史笔记

- 排查与设计笔记归档在 `docs/archive/`，只作背景参考，不作为约定。
