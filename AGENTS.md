# 项目约定

适用于本仓库；与其他指令冲突时以本文件为准。历史排查笔记只放 `docs/archive/` 且仅作背景。

## 技术栈与依赖

- 单 Activity + Jetpack Compose（Material 3），MVVM + 单向数据流；整条技术栈取最新稳定版，升级前核对接口变更，不写旧工具链兼容层。
- 版本号只维护在 `gradle/libs.versions.toml`，用 `./gradlew refreshVersions` 巡检；巡检插件从 `~/.m2` 消费，`settings.gradle.kts` 版本须与 `../refreshVersions/plugins/version.txt` 一致，改插件源码后先在其 `plugins/` 跑 `publishToMavenLocal`。只接受正式版，保留 `rejectVersionIf` 连字符过滤。
- SDK、Java 21、`allWarningsAsErrors` 与 lint 基础项统一在 `build-logic` 约定插件配置，模块脚本不重复声明；Release 优化用 `optimization { enable = true }`，额外保留规则放 `app/src/main/keepRules/*.keep`。
- 原生层：NDK `30.0.16248370`、CMake `4.4.5`（Gradle `version` 与 SDK 已装版本一致）、C++23（`cxx_std_23` + `CXX_EXTENSIONS OFF`），代码在 `core/audio/src/main/cpp` 由 `:core:audio` 自包含构建。库划分为 `libechotide_codec`（共用解码核）、`libechotide_usb_iso`（USB 等时）、`libechotide_spectrum`（频谱与响度），新增库必须调 `echotide_configure_shared_library()`。JNI 用 `Java_` 符号绑定 `core.audio.*` 下的 `NativeCodec` / `NativeResampler` / `UsbIsoNative` / `NativeSpectrum` / `NativeLoudness`，移动类时同步改 C++ 符号与 `export.map`。

## 模块与包名

- 模块 `namespace` 等于 Kotlin 根包，目录与包一致，禁止跨模块同包分裂；只做实际分层职责，不加空转发层。
- `feature:*` 只依赖 `core:*`，彼此零横向依赖、不依赖 `:app`；对外只公开 `XxxScreen`，其余顶层声明一律 `internal`。
- 页面根包放页面级入口与契约：`XxxScreen.kt`、`XxxViewModel.kt`、`XxxUiState.kt`（含页面状态与提示/事件模型），以及触达平台能力所需的 `XxxEnvironment.kt`（其专用小型值类型就近同文件声明）。UI 组件、布局骨架、弹层、手势等就近放 `component/` 或语义业务子包，不单设 `assembly/` 层。布局骨架只有一份时直接命名 `XxxContent` 放 `component/`；存在多个结构分支时按真实分支维度命名（如首页宽屏双栏 `WidePlayerContent` 与竖向三页分页 `PlayerPagerContent`），不用脱离布局结构的 `compact`/`expanded` 空泛标签。

| Gradle 模块 | 根包（均在 `com.yichao.evilgodxu` 下） | 职责边界 |
| --- | --- | --- |
| `:app` | 根包本身 | 应用壳：`App`、`di.AppContainer` 组合根、`navigation/AppRoot.kt` 覆盖导航、`MainActivity`、播放服务/通知、悬浮窗、更新；不承载业务页面、不编原生库 |
| `:core:model` | `.core.model` | 纯 JVM（`echotide.kotlin.library`）：共享模型与纯策略；禁止 Android / Compose 依赖；测试跑 `:core:model:test` |
| `:core:common` | `.core.common` | 基础平台工具：`CrashLogManager`、`ignoreFailure`、文件名/剪贴板等 |
| `:core:permission` | `.core.permission` | 权限判断与 `PermissionMonitor`；只依赖 `core:common` |
| `:core:audio` | `.core.audio` | 音频内核：容器、解码核、JNI、DSP、重采样、USB 独占与 `src/main/cpp`；只依赖 `core:model` / `core:common` |
| `:core:data` | `.core.data` | 数据层：仓库/数据源、DataStore、歌单曲序、元数据/封面流水线、播放状态与队列、在线 API/下载/面板、存储台账 |
| `:core:ui` | `.core.ui`（主题在 `.core.ui.theme`） | 纯界面层：主题、`AppIcons`、骨架组件、`CoverVisuals` 窄接口；通过闭包或参数取数，不 import `core:data` |
| `:feature:home` | `.feature.home` | `HomeScreen` 与常驻播放舞台（含搜索/播放/歌单 Pager） |
| `:feature:settings` | `.feature.settings` | `SettingsScreen` 及页内层级 |
| `:feature:metadata` | `.feature.metadata` | `MetadataScreen` |
| `:feature:spectrum` | `.feature.spectrum` | `SpectrumScreen` |
| `:baselineprofile` | `.baselineprofile` | 基准生成模块（`echotide.android.test`），不打包进 APK |

## 架构与状态

- 数据流单向：`DataStore → Repository → ViewModel → StateFlow<UiState> → UI`，事件反向回传。变化通过 `StateFlow` 与 `collectAsStateWithLifecycle()` 观察，跨树共享的外观/环境事实经 `CompositionLocal` 下发。
- 手动 DI：`App` 创建 `AppContainer`，`MainActivity` 经 `AppContent(container)` 显式传给 `AppRoot(container)`，各入口 Host 把依赖作为显式参数传给 `XxxScreen`。`ProvideAppDependencies` 只放应用壳自身状态（封面视觉、悬浮窗、更新 VM 等）；feature 内部组件用窄参数与事件回调显式下传各自实际用到的依赖，禁止用 `CompositionLocal` 传业务 Store/仓库/VM 或依赖聚合大包；`CompositionLocal` 仅限跨树外观/环境事实（如 `LocalIsTopLayer`、`LocalScreenActive`、主题与沉浸背景态）且应有合理默认值，禁止跨模块业务 `Local*`。不建只转发参数、不持有状态或副作用的薄 `Host` 层。
- 导航用 `navigation/AppRoot.kt` 分层覆盖层：播放页常驻底层，其余页面为 `AppDestination` 覆盖层，各自持有独立 `ViewModelStore`，关闭即清空；页内下一级优先用页内层级（如 `SettingsPage`）或弹窗/面板，不另增路由栈；页内子层级随覆盖层销毁重置，需跨进程恢复的状态显式用 `rememberSaveable` 或持久化。
- ViewModel 继承 `ViewModel` 并暴露不可变 `StateFlow`；只依赖仓库接口、纯 JVM 数据源/控制器接口、`Environment` / `Source` 接口和纯模型。必须触达 Context/系统服务/文件/网络的平台能力封装为 `XxxEnvironment` 接口（Context 由 Android 实现类持有）；直接持有 `Context` 的平台控制器（如 `ProxySourceStore`、`ReplayGainBatchController`）也经 `Environment` 暴露为可 fake 的窄接口，不把 Context 持有者直接注入 VM，也不为纯 JVM 仓库接口再包一层空转发 `Environment`。ViewModel 不继承 `AndroidViewModel`、不持有 `Application` / `Context`、不直接读写 DataStore、文件或网络。面向用户的提示文案不在 VM 或 `Environment` 里用 `Context.getString` 提前烘焙进 `UiState`；`UiState` 存 `@StringRes`/`@PluralsRes` 模型，在 Composable 用 `stringResource`/`pluralStringResource` 解析，保证切语言即时刷新。
- `{Screen}Screen` 只负责连接 VM、计算尺寸参数下传和跨形态副作用，至少保留一个无状态可预览 Composable。窗口尺寸类断点对齐官方宽度 5 档（600/840/1200/1600dp）与高度 3 档（480/900dp），统一用 `core/ui/WindowMetrics.kt` 的 `AppWindowWidthClass` / `AppWindowHeightClass`（`rememberAppWindowMetrics()`），不自造同名 `WindowSizeClass` 与官方混淆；尺寸类只由 Screen 读取后下传，组件不自行读取窗口尺寸类；局部横竖比需求用实测宽高的 `rememberWindowLandscape()`，不以 `Configuration.orientation` 替代宽高比。
- 状态持久化统一 DataStore：Preferences 键放 `SettingsKeys`，结构化数据用 `PersistedData(..., DATA_STORE_JSON)` 声明并复用于存储页统计。写入用 `suspend` + `DataStore.updateData {}` 原子提交，读取用 `catchPersistenceIo` 兜底；`BootMirrorStore` 只是首帧缓存。应用语言同步写系统 `LocaleManager`。旧键改语义/单位时直接删除，不写迁移与兼容分支。

## 界面规范

- 颜色取 `MaterialTheme.colorScheme`（`core/ui/theme/Color.kt` 与图表分类色除外），形状/间距/透明度/动效取 `core/ui/theme/Style.kt` 的 `AppShape` / `AppSpacing` / `AppAlpha` / `AppMotion`。
- 优先复用 `PageTopBar`、`ContentPane`、`GroupCard`、`AppDialog` / `DialogCard` / `DialogOption`、`AppSwitch`、`ExpandPicker`、`AppIcons`；深浅色主题都要成立。首页为沉浸舞台，其余页面随主题并处理 `navigationBarsPadding()`（带键盘取 `ime.union(navigationBars)`）。
- 覆盖依赖库同名资源（通知图标等）放 `res/`、位图放 `drawable-nodpi/`，并在代码注释或 `lint.xml` 写明用途，防误删。

## 构建类型与原生变体

- 发布侧有两种独立构建类型（签名与版本码一致，可互相覆盖安装不清数据）：
  - `release`（标准版）：`:core:audio` CMake `ECHOTIDE_LOSSY_CODECS=OFF`，有损格式走平台 MediaCodec。
  - `fullRelease`（完整版）：`:core:audio` CMake `ECHOTIDE_LOSSY_CODECS=ON`，编入自研 MP3 / Opus / AAC 核（AAC 基于裁剪的 FDK 解码子集）。Kotlin 侧只判断 `NativeCodec.lossyCodecsBuilt`。
- `echotide.lossyCodecs`（默认 `false`）仅作用于 `debug` 变体，用于原生仪器测试临时开启有损核；Release 两包不读它。PowerShell 传 `-P` 参数须加引号：`"-Pechotide.lossyCodecs=true"`。
- `fullRelease` 的 `matchingFallbacks` 让无同名变体的库模块回退 `release`；Baseline Profile 派生的 `nonMinifiedFullRelease` / `benchmarkFullRelease` 回退顺序在 `app/build.gradle.kts` 显式修正，改动时勿破坏顺序。

## 构建、测试与 Lint 命令

构建性能相关配置（实测数据与定位过程见 [docs/构建性能验证报告.md](docs/构建性能验证报告.md)）：`org.gradle.workers.max=4` 用于避免多核下 R8/Lint 互相争抢（保留）；`kotlin.internal.collectFUSMetrics=false` 关闭 KGP 本地 FUS 统计以消除每次构建收尾约 10s 的扫描开销（控制台出现的内部属性提示属预期，升级 Kotlin 时复核一次）。

- 模块单测：`./gradlew :模块:testDebugUnitTest`；纯 JVM 模块用 `:模块:test`；单条测试加 `--tests "包名.类名.方法名"`。
- 跨模块/全量单测必须跑无模块前缀的 `./gradlew testDebugUnitTest :core:model:test`（不能拿 `:app:testDebugUnitTest` 当全量）。
- 容器/解码/原生改动：跑 `:app:assembleDebug`，再用 `"-Pechotide.lossyCodecs=true"` 验一次 Debug；UI/资源/清单改动跑 `:app:assembleDebug`。发布构建跑 `./gradlew :app:assembleReleaseAll`（单包为 `:app:assembleRelease` / `:app:assembleFullRelease`），构建脚本或依赖变更另跑无模块前缀 `./gradlew lintDebug`。
- Lint 要求所有模块 `lint-results-*.xml` 0 error / 0 warning（核对 XML，不只看任务退出码）。`checkReleaseBuilds = false`，发布前另跑 `./gradlew :app:lintRelease` 或 `./gradlew check`。
- `UnusedResources` 先解 AAR 查 `values.xml` 是否按名解析，确认误报后在 `app/lint.xml` 定向 `ignore path` 并写理由，不整体 disable。

## 测试编写与真机验证

- 按层覆盖行为，新增/修改逻辑同步补测试、修缺陷先写回归测试：
  - 纯逻辑/容器：JVM 单测覆盖正常、边界、截断与往返；保留参考实现或 Oracle 供单测/仪器对照（即使 release R8 会裁剪）。
  - ViewModel / 状态持有者：内存 fake 仓库/环境/时钟驱动状态转移、回滚与取消，断言对外状态与副作用。
  - 播放链路：fake source / decoder / sink 驱动装配层；原生 `.so` 行为由 `src/androidTest` 在真机对照验证；JSON 编解码测往返与损坏兜底，Context/DataStore 读写走 fake 或真机。测试用内存夹具复用 `MemorySource`、`*Fixtures`、`FakeSettings*`。
- 测试放所属模块 `src/test/kotlin/`（仪器测试放 `src/androidTest/`）且包名一致；方法名用反引号中文，一条测一个行为。断言对外可观察状态，仓库与环境依赖用自研内存 fake 驱动，不断言像素布局。
- 调度用 `Dispatchers.setMain(StandardTestDispatcher())` + `runTest(dispatcher)` 配合 `advanceTimeBy` / `runCurrent`，禁止 `Thread.sleep`；测试间复位单例缓存（如 `ProxySourceEngine.clearResponseCache`）。测试入口用同模块 `internal` 暴露，不留长期 `@Ignore`。
- 外部本地样本缺失必须用 `org.junit.Assume.assumeTrue` 显式跳过（XML 记 `skipped`），禁止 `println` 后直接 `return` 假 PASS。`androidTest` 显式声明 `androidTestImplementation(libs.androidx.test.runner)`。
- 资源走 `src/test/resources/` classpath；跨模块只读资源用约定插件注入的 `echotide.rootDir` 系统属性定位并断言非空存在，禁止 `../` 拼路径或静默 `filter { it.isFile }`；不从 `Tmp/` 或 `build/` 引用/写入夹具。
- 真机优先用单元测试、CLI、adb、日志与导出数据验证，不用截图驱动界面。正常测试装 debug 变体并用 adb 授予所需权限；签名冲突可先卸载 release，测完按需装回。仪器测试必须核对 `build/outputs/androidTest-results/` XML 的 `tests` 非零且 `failures`/`errors` 为零，或看 `am instrument` 的 `OK (N tests)`。
- 无线调试若因同一手机残留多条 mDNS 广播出现 `(2)`、`(3)` 等重复连接名：用 `adb mdns services` 查端口，`adb disconnect` 清掉全部 `*_adb-tls-connect._tcp` 名称，再用 `adb connect <IP>:<活跃端口>` 直连为单一 `IP:端口` 设备名（旧端口可能已拒绝连接，逐个试活跃端口）。本机有模拟器等多台设备时所有 adb 命令必须带 `-s <设备名>`；手机装正式版前先看已装包内 `libechotide_codec.so` 大小区分标准版与 Full 版，按同变体 `install -r` 覆盖。
- 解码/频谱/响度实现改动须做真机性能验证：先向用户说明测试项与设备，按用户指定的手机（无线调试）对比现有基准与官方参考库（FLAC 用 `Tmp/official-flac-1.5.0` 的 libFLAC），不用模拟器替代。结果归档为 `docs/` 独立报告；Opus 相关验证必须同时给出解码、频谱、响度的改动前/改动后/参考对象对比（解码对照 libopus 1.6.1，频谱对照纯 Kotlin 参考，响度用 `LoudnessMeter` 并经 FFmpeg `ebur128` 外部校验）。

## 测试夹具与 `tools/`

- `tools/` 为本地自用脚本目录（构建发布、巡检、基准构建、夹具生成），整体不入库；官方参考库源码快照同样只放本机 `Tmp/official-flac-1.5.0/`、`Tmp/official-opus-1.6.1/`（保留原许可与 `COPYING*`，不得带入内嵌 `.git`）。
- 构建/运行产物只留本地且已被 `.gitignore` 排除：`testdata/generated/`、`bench-apk/`、`bench-results/`、`opus-build-arm64/`、`flac-build-arm64/` 等目录及二进制/PCM/压缩包。商业曲目及其派生音频、歌词不入库。
- 标准测试夹具默认用 `synth_source.py` 的数学合成信号（含三组无损 FLAC/ALAC 对照对与 `AllFormatReplayGainTest` 同组响度一致性规格，并附经 FFmpeg `ebur128` 校验的 -23/-10 LUFS 校准正弦 WAV）。外部依赖从参数/环境变量/PATH 查找；FFmpeg 不捆绑二进制，APE 仅在用户显式提供非开源的 `MAC.exe` 时生成。上游源码工具可用 `tools/opus-bench/build.ps1` 与 `tools/flac-bench/build.ps1` 重建；工具改完跑 `python -m unittest discover -s tools/tests -v`。
- 推真机用 `tools/testdata/push.ps1`：默认推 `:core:audio` 测试目标包 `com.yichao.evilgodxu.core.audio.test` 的 `bench/`（测试读 `targetContext` 的 external files，不是主应用包目录）；`:core:data` 播放夹具用 `-Package com.yichao.evilgodxu.core.data.test -SourceDir tools/testdata/generated/playback -TargetSubdir playback`。重装或清除目标测试包数据会清空该目录，装完必须重推。

## 更新、发布与提交

- 应用内更新（`app/update/`）从 Release 资产中按名称精确匹配标准包 `EchoTideMusic-<versionName>-arm64-v8a.apk` 与完整版 `EchoTideMusic-<versionName>-full-arm64-v8a.apk`，同时缓存两者的 URL 与 SHA-256（缺失 `digest` 哈希时拒绝安装）。弹窗默认选中当前安装变体（按 `NativeCodec.lossyCodecsBuilt`），用户可切换；缺完整版附件时禁用完整版选项而不串包。改动附件命名规则必须同步改 `selectApkAsset`。
- 应用内更新不做安装后自动清理，也不注册 `MY_PACKAGE_REPLACED` 广播接收器；清理只由存储页手动触发 `CacheInventory.clearQuick`（范围 `QUICK_CLEAR_CATEGORIES`，不动音频/歌词/封面/歌单/播放现场）。禁止在拉起安装器前执行 `clearQuick`，否则删掉的安装包会导致安装失败。

### 提交与交付

- 未经用户明确要求不得执行 `git commit` 或任何写历史的操作。提交信息用 `type(scope): 中文描述`（type 取 `feat` / `fix` / `refactor` / `build` / `docs` / `perf`），正文写为什么改，只署名仓库配置作者，不加 `Co-Authored-By`。版本号提升单独一笔 `build: 升级版本号至 x.y.z`。
- 多行提交信息用 Git Bash heredoc（`git commit -F - <<'MSG'`，不要用 PowerShell here-string）；未推送可用 `git commit --amend -F -` 修正，已推送不改写历史。
- 注释只写为什么这么做（意图与取舍），不复述代码、不写考证或变更过程；发现旧的不合规注释主动修正，临时埋点用完即删。

### 交付前构建与 GitHub Release

- 交付双发布包跑一条指令 `./gradlew :app:assembleReleaseAll`（也可用本地 `tools/build-release.ps1`）。它同时构建两个变体、各自校验原生库体积预算（`libechotide_codec` 标准 64 KB / Full 784 KB，其余两库 21 KB / 60 KB，见 `app/build.gradle.kts`）并核对解码库大小差异。产物为：
  - 标准版：`app/build/outputs/apk/release/EchoTideMusic-<versionName>-arm64-v8a.apk`
  - Full 版：`app/build/outputs/apk/fullRelease/EchoTideMusic-<versionName>-full-arm64-v8a.apk`
- 交付前确认两包修改时间晚于最后一次代码改动。调整原生体积预算须与对应功能同一笔提交并在提交说明中写明增量。
- 用户要求推送时先推代码，再问是否顺带发 GitHub Release。tag 用版本号：先 `git tag -a` 并推 tag 再建 Release（短 SHA 不能作 `target_commitish`），标题 `EchoTideMusic-<versionName>`。
- Release 附件**同时上传标准版与 Full 版两个 APK**（保持上述精确文件名，供应用内更新按变体匹配；只传标准包时 Full 用户无法收到完整版更新），上传后确认两个资产的 SHA-256 `digest` 均非空。
- Release 正文面向使用者：一句主题概述 + 按「新增 / 改进 / 修复」列要点（空节省略，写清改了什么和为何重要）+ 安装说明（arm64 架构、可直接覆盖安装、标准/完整版选择）与 `compare` 链接。
