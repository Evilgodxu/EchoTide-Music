# 项目约定

适用于本仓库。与用户级或全局指令冲突时，以本文件为准。

## 技术栈与依赖

- 单 Activity + Jetpack Compose（Material 3），MVVM + 单向数据流。
- 依赖版本只在 `gradle/libs.versions.toml` 维护，用 `./gradlew refreshVersions` 巡检，不手写版本号。巡检插件从 `~/.m2` 消费，`settings.gradle.kts` 的版本须与 `../refreshVersions/plugins/version.txt` 一致；改动插件源码后先在其 `plugins/` 执行 `publishToMavenLocal`。只接受正式版，不要绕过 `rejectVersionIf` 的连字符过滤。
- Release 优化走 AGP 9.3+ 的 `optimization { enable = true }`；额外保留规则放 `app/src/main/keepRules/*.keep`，只保留仍被依赖的库所需条目。
- 原生层：NDK 30.0.16248370、CMake 4.4.5（Gradle 里 `version` 须与 SDK 已装版本一致）、C++23（`cxx_std_23` + `CXX_EXTENSIONS OFF`）。解码器共用一个 `libechotide_codec`，USB 等时层单独一个 so，频谱与响度为 `libechotide_spectrum`；原生源码与 CMake 位于 `core/audio/src/main/cpp`，由 `:core:audio` 的 `externalNativeBuild` 自包含构建，新增库一律调 `echotide_configure_shared_library()`。JNI 通过 `Java_` 符号名绑定 `core.audio.*` 下的 `NativeCodec` / `NativeResampler` / `UsbIsoNative` / `NativeSpectrum` / `NativeLoudness`，移动这些类时同步改 C++ 符号名与 `export.map`。
- 有损解码核（MP3 / Opus / AAC）默认不入库，播放与分析改走平台 MediaCodec；要自研核时用 `-Pechotide.lossyCodecs=true` 或改 `gradle.properties` 同名项重编。开关落到 `:core:audio` 传给 CMake 的 `ECHOTIDE_LOSSY_CODECS` 与 JNI 入口的编入范围，Kotlin 侧只认 `NativeCodec.lossyCodecsBuilt` 这**一**位；`:app` 保留同一属性读取仅用于选择原生库体积预算与执行 `checkNativeSize` 门禁。
- 整条技术栈只取当前最新稳定版；有更新时可在当前任务完成之后主动同步升级，升级前先核查语法与接口是否存在变更，避免新旧写法混用产生历史技术债务。不为旧工具链或旧语言级别写兼容层：不支持就让构建失败。

## 多模块与包名

按官方模块化与应用架构指南分层：`data`（`core:data`）与 `ui`/`feature` 各司其职，纯模型与纯工具优先无界面框架依赖的模块；不引入 `api/impl` 拆分或导航库，不空造只做转发的 domain 层。

| Gradle 模块 | `namespace` 与根包 | 职责边界 |
| --- | --- | --- |
| `:app` | `com.yichao.evilgodxu` | 应用壳：`App` / `di.AppContainer` 组合根、`navigation/AppRoot.kt` 分层覆盖导航、`AppContent`、`MainActivity`、播放服务/通知、悬浮窗、应用内更新；不承载业务页面，不直接编译原生库 |
| `:core:model` | `com.yichao.evilgodxu.core.model` | **纯 JVM** 模块（`echotide.kotlin.library`，无 `android {}`）：跨层共享模型、枚举与纯策略；禁止依赖 Android SDK 与 Compose |
| `:core:common` | `com.yichao.evilgodxu.core.common` | 崩溃日志 `CrashLogManager`、`ignoreFailure`、剪贴板/文件名/格式等基础平台工具 |
| `:core:permission` | `com.yichao.evilgodxu.core.permission` | 音频/文件/悬浮窗权限判断、`PermissionMonitor` 与授权页往返监听；只依赖 `core:common`，不反向依赖 `core:data` |
| `:core:audio` | `com.yichao.evilgodxu.core.audio` | 音频内核：容器解复用、各格式解码与 `codec` JNI 封装、频谱/响度 DSP（`analysis`）、PCM、重采样、USB 独占与 automix；含 `src/main/cpp`、CMake 与原生仪器测试；只依赖 `core:model` / `core:common` |
| `:core:data` | `com.yichao.evilgodxu.core.data` | 数据层：数据源与仓库、DataStore 与 `PersistedData`、歌单与曲序、元数据/封面流水线、播放状态与队列、在线 API/代理/下载/面板逻辑，以及依赖标签写回的批任务（`data.analysis`）；依赖 `core:model` / `core:common` / `core:permission` / `core:audio`，不依赖 `core:ui` 或任何 feature |
| `:core:ui` | `com.yichao.evilgodxu.core.ui`（主题在 `core.ui.theme`） | 纯界面层：主题、图标、`PageTopBar`/`DialogCard` 等骨架组件、`CoverVisuals` 窄接口与封面过渡/预取；通过 `CoverVisuals` 闭包或参数反转取数，**不得 import `core:data`**；只依赖 `core:model` / `core:common` |
| `:feature:home` | `com.yichao.evilgodxu.feature.home` | 首页与常驻播放舞台（`HomeScreen` 内含搜索/播放/歌单三页 Pager，高内聚保留同一模块） |
| `:feature:settings` | `com.yichao.evilgodxu.feature.settings` | 设置及页内层级 |
| `:feature:metadata` | `com.yichao.evilgodxu.feature.metadata` | 元数据编辑页 |
| `:feature:spectrum` | `com.yichao.evilgodxu.feature.spectrum` | 频谱分析页 |
| `:baselineprofile` | `com.yichao.evilgodxu.baselineprofile` | 基准生成模块（`echotide.android.test` 约定插件），不参与打包 |

- **包名与可见性硬规则**：模块 `namespace` 等于该模块 Kotlin 根包，目录与包一致；严禁同一包跨模块分裂。`feature:*` 之间零横向依赖、不依赖 `:app`，只允许依赖 `core:*`；feature 对外**只公开 `XxxScreen`**，其余顶层声明一律 `internal`。SDK / Compose / Java 21 / `allWarningsAsErrors` 统一在 `build-logic` 约定插件配置，模块脚本不手写 SDK/Java 版本。

## 架构与状态

```text
DataStore → Repository → ViewModel → UiState → UI      状态自上而下
UI → ViewModel → Repository → DataStore                事件自下而上
```

- 应用级状态（主题 / 语言 / 版本）由 Activity 作用域的 `MainViewModel` 聚成 `AppUiState`，经 `LocalAppUiState` 下发。
- 页面级状态由 `{Screen}ViewModel` 持有 `MutableStateFlow<{Screen}UiState>`，对外只暴露不可变 `StateFlow`。
- 导航是分层覆盖层（`navigation/AppRoot.kt`）：播放页常驻底层，设置 / 频谱 / 元数据作为 `AppDestination` 覆盖层从右侧滑入；每层独立 `ViewModelStore`，关闭即清空。没有路由栈，不引入导航库。
- 状态变化只用框架机制：`StateFlow`、`collectAsStateWithLifecycle()`、`CompositionLocal`。
- 手动 DI：`App` 构造 `AppContainer`，系统组件经 `(application as App).container` 取单例；不引入 Hilt / Koin / Dagger。启动编排属于 `App.onCreate`。
- 组合根传递：`MainActivity` 把 `app.container` 经 `AppContent(container)` 显式传入 `AppRoot(container)`，再由 `AppRoot` 的各 Host 把依赖作为**显式参数**传给各 `XxxScreen`。`ProvideAppDependencies` 只提供封面视觉 `LocalCoverVisuals`、悬浮窗控制器与更新 ViewModel 等应用壳自身状态。
- feature 内部跨多层共享的依赖使用**模块内部** `internal` CompositionLocal（如 `HomeDependencies.kt` / `MetadataDependencies.kt`），只在模块自己的 `XxxScreen` 根从显式入参装配并提供；禁止跨模块共享业务依赖 `Local*` 或恢复 `core:components` 式依赖杂物模块。
- ViewModel 只依赖仓库接口、`Environment`/`Source` 接口与纯模型；不继承 `AndroidViewModel`，不以字段持有 `Application`/`Context`，不直接触碰 DataStore、文件或网络（平台操作封装进 `XxxEnvironment` 接口，Context 由 Android 实现类持有）。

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
- **原生解码核**：JVM 只测纯 Kotlin 逻辑与容器头解析；so 行为由 `core/audio/src/androidTest`（及归属 `core/data/src/androidTest` 的播放链路）的等价或对照测试在真机验证，改动 C++ 同时验证标准与 `-Pechotide.lossyCodecs=true` 变体。
- **持久化**：JSON / 序列化往返与损坏兜底用纯编解码测试；依赖 DataStore / Context 的读写只通过 fake 或真机验证，不引入 Robolectric / Mockito / MockK。

### 编写约定

- 单元测试放所属模块 `src/test/kotlin/`（仪器测试放 `src/androidTest/`），包名与所测主类一致；只测纯逻辑与状态持有者，不测像素级布局。纯 JVM 模块（`:core:model`）测试用 `test` 任务，不是 `testDebugUnitTest`。
- 测试方法名用反引号中文描述行为；一条测试只验证一个行为，断言优先对外状态。
- 时间与调度用 `kotlinx-coroutines-test`：`Dispatchers.setMain(StandardTestDispatcher())` + `runTest(dispatcher)`；倒计时 / 重试用 `advanceTimeBy` + `runCurrent`，不 `Thread.sleep`、不依赖真实墙钟。
- 测试之间隔离全局缓存与单例状态，结束后复位（如 `ProxySourceEngine.clearResponseCache`）；夹具复用已有 `MemorySource` / `*Fixtures` / `FakeSettings*`，不放 `Tmp/` 或 `build/`。
- `androidTest` 显式声明 `androidTestImplementation(libs.androidx.test.runner)`：`androidx.test.ext:junit` 对 `runner` 是 optional 依赖，只写 `androidx-junit` 会让测试 APK 没有 `AndroidJUnitRunner` 导致 instrument 启动即崩溃。
- 需要测试入口时用 `internal` 最小暴露（同模块测试可见，不要为了测试放开跨模块 public）；不留长期 `@Ignore`，缺外部本地样本须用 `org.junit.Assume.assumeTrue` 写明原因显式跳过（XML 记 `skipped`，禁止 `println` 后直接 `return` 假 PASS）。
- 测试夹具禁止用模块工作目录拼 `../tools` 或 `../audio` 等跨模块相对路径并静默 `filter { it.isFile }`：入入库测试资源随所属模块 `src/test/resources/` 走 classpath 读取；跨模块只读测试资源用约定插件注入的系统属性 `echotide.rootDir`（仓库根绝对路径）定位，目录为空或文件缺失必须断言失败。

## 构建验证

- 按改动范围选择验证，不做无关构建：改动模块的逻辑测试跑该模块 `:模块:testDebugUnitTest`；**跨模块或全量验证必须跑无模块前缀的 `./gradlew testDebugUnitTest :core:model:test`**（`:app:testDebugUnitTest` 只测 `:app` 自己的几十条单测，漏掉其余约 1,500 条，严禁拿它当全量结果）。容器、解码或原生改动另跑 `:app:assembleDebug`，涉及有损核时用 `-Pechotide.lossyCodecs=true` 再验一次，必要时在真机跑 `:core:audio:connectedDebugAndroidTest` / `:core:data:connectedDebugAndroidTest`；UI、资源或清单改动跑 `:app:assembleDebug`；依赖、lint 配置或发布前跑无模块前缀的 `./gradlew lintDebug`（所有模块 0 error 0 warning，汇总各模块 `lint-results-debug.xml` 核对）；仅改文档或不影响构建的注释无需构建。
- 涉及解码、频谱或响度实现（含容器解复用、原生核、PCM 管线）的改动必须做性能验证：在真机上用现有基准与官方参考库（FLAC 用 `xiph/flac` 同版本 libFLAC，放 `tools/` 不入库）对比解码耗时、频谱与响度耗时，确认正确性一致且无明显回退；不得只凭单测或编译通过判断无性能影响。需要执行这类测试时必须先主动向用户说明测试项与设备，并按用户指定的手机（无线调试）执行，不自行用模拟器结果替代真机。验证结果归档在 `docs/` 下的独立验证报告；每次涉及 Opus 解码核的验证必须同时给出**解码、频谱、响度**三项的**改动前 / 改动后 / 参考对象**对比，不得只写解码或用合成夹具替代真实曲目。参考对象口径：解码用官方 libopus 1.6.1，频谱用纯 Kotlin 参考实现，响度用纯 Kotlin `LoudnessMeter` 并用 FFmpeg `ebur128` 做外部数值校验。
- Lint 须 0 error 0 warning；`allWarningsAsErrors` 已开，弃用 API 必须迁移到等价接口。
- `checkReleaseBuilds = false`：发布前执行 `./gradlew :app:lintRelease` 或 `./gradlew check`。
- 删 `UnusedResources` 前先查依赖库是否按名解析（解开 AAR 看 `values.xml`）。确认误报后在 `app/lint.xml` 定向 `ignore path` 并写明理由，不 `disable` 整个检查。

## 真机测试

- 测试应优先采用不依赖界面操作、甚至无需启动应用的方式，例如单元测试、测试夹具、命令行、adb 命令、读取日志或导出数据来进行验证；避免通过截图定位控件来驱动界面。界面采用直觉式交互，控件位置和手势不固定，基于截图的操作方式无法可靠执行。
- 正常测试用测试变体（debug），`:app:installDebug` 直接装，不用为了保住 release 的数据反复构建覆盖安装 release 包。
- 仪器测试必须核对 `build/outputs/androidTest-results/` 下的 XML：`tests` 非零且 `failures`/`errors` 为零，或用 `adb shell am instrument` 直接看 `OK (N tests)`；仅靠 Gradle `connectedAndroidTest` 任务退出码在 runner 启动崩溃时可能误报 SUCCESS。
- 测试时应直接通过 ADB 授予应用所有权限，不依赖界面弹窗逐项确认。
- 签名冲突时允许先卸载已装的发布变体，测试结束后再按需装回 release。

## 测试夹具

- 合成与开源夹具统一放 `tools/testdata/`（`/tools/` 不随仓库发布）；`generated/` 放可由脚本重建的素材，`upstream/<项目>-<版本>/` 是开源素材的唯一固定存放处。
- 不要从 `Tmp/` 或 `app/build/` 引用夹具，也不要往里写：前者会被清理重写，后者会被 `clean` 删除。
- 新增开源素材时按上游项目 + 版本建目录，并在 `tools/testdata/README.md` 的来源表补上仓库地址、版本与许可证。
- 真机夹具用 `tools/testdata/push.ps1` 推到 `/sdcard/Android/data/com.yichao.evilgodxu/files/bench/`；安装 app 会清空该目录，装完必须重推。

## 页面模块

页面根包只放骨架：`XxxScreen.kt`、`XxxUiState.kt`、`XxxViewModel.kt`、`XxxEnvironment.kt`；其余文件进 `assembly/`、`component/` 或按业务语义新建的子目录。

- **优先复用现有形态**：能留在当前页内的，依次用页内层级（只换标题与内容、接管返回，如 `SettingsPage`）→ 页内面板 / 弹窗 / 分层覆盖层；只有从别的页面进入的目的地才新增 `AppDestination` 与页面骨架。
- `assembly/` 必需：布局由 `component/` 组件组装，组装器不承载业务逻辑。仅当两种形态的区块结构确实不同才拆 `compact/` 与 `expanded/`（当前只有首页），二者共用同一份 `UiState` 与事件回调。
- `{Screen}Screen` 只做 ViewModel 连接、尺寸类计算与跨形态副作用；至少一个无状态 Composable 可脱离 ViewModel 预览。
- 跨页面纯 UI 组件放 `:core:ui`（`core.ui` 包），页面内组件放该 feature 模块内的 `component/` 或业务子包；各 feature 模块文件只落在本模块根包 `com.yichao.evilgodxu.feature.<name>` 下。

## 布局与自适应

- 窄窗与宽窗都要成立。窗口尺寸类只在 `{Screen}Screen` 计算并作为参数下传，组件不自行读取尺寸。
- 形态差异优先用「布局标志位 + 宽度上限」（`ContentPane`）表达，同一份内容不维护两套组装器。
- 页面的下一级以页内层级留在本页，共用标题栏与转场；层级可自带状态持有者（如 `CacheViewModel`）。

## 界面

- 遵循项目现有风格，照着首页与设置页的既有实现做，不另立规范。
- 颜色只取 `MaterialTheme.colorScheme`（`core/ui/theme/Color.kt` 与图表分类色除外）；形状、间距、透明度、动效取 `core/ui/theme/Style.kt` 的 `AppShape` / `AppSpacing` / `AppAlpha` / `AppMotion`，不写字面量。
- 深浅两套主题都要成立；共享组件能覆盖就不得自造（`PageTopBar`、`ContentPane`、`GroupCard`、`AppDialog` / `DialogCard` / `DialogOption`、`AppSwitch`、`ExpandPicker`、`AppIcons`）。
- 首页是唯一沉浸舞台；其余页面跟随主题，自行 `navigationBarsPadding()`（带键盘的页面取 `ime.union(navigationBars)`）。

## 依赖库资源覆盖

- 覆盖库的通知图标等资源：同名同类型放对应 `res/`，位图放 `drawable-nodpi/`。
- 覆盖意图写在资源旁的代码注释或 `lint.xml` 理由里，避免被当成无用资源删除。

## 注释

- 注释只写为什么这么做（意图与取舍），不复述代码，不写来源考证与变更过程；发现旧的不合规注释主动修正。临时埋点用完即删。

## 提交与交付

- 不主动提交改动：未经用户明确要求，不得执行 `git commit` 或任何会写入提交历史的操作；仅在用户明确要求提交时才提交。
- 提交信息用 `type(scope): 中文描述`，type 取 `feat` / `fix` / `refactor` / `build` / `docs` / `perf`；正文说明为什么改。
- 提交信息只署名仓库配置的作者，不加 `Co-Authored-By` 等副署行。
- 版本号提升单独一笔 `build: 升级版本号至 x.y.z`。
- 多行消息用 Bash heredoc（`git commit -F - <<'MSG'`）；本机是 Git Bash，不要用 PowerShell here-string。未推送时用 `git commit --amend -F -` 改正，已推送不改写历史。
- 改动落地并验证后直接用两条 Gradle 指令构建发布包：先跑 `./gradlew :app:assembleRelease -Pechotide.lossyCodecs=true`，把产物 `app/build/outputs/apk/release/EchoTideMusic-<versionName>-arm64-v8a.apk` 复制为 `app/build/outputs/apk/release-full/EchoTideMusic-<versionName>-full-arm64-v8a.apk`（含 MP3 / Opus / AAC 自研核；变体输出目录会被下一趟构建清理，故另放一处）；再跑 `./gradlew :app:assembleRelease`，标准版留在 `app/build/outputs/apk/release/EchoTideMusic-<versionName>-arm64-v8a.apk`（不含自研有损核）。两者签名与版本码相同，可互相覆盖安装；交付前确认两个包的修改时间晚于最后一次代码改动，并确认两包的解码库大小确实不同。
- 用户要求推送时，先推代码，再问一句是否顺带发 GitHub Release。tag 用版本号：先 `git tag -a` 并推 tag 再建 Release（短 SHA 传给 `target_commitish` 会被判为无效 tag），标题 `EchoTideMusic-<versionName>`，附件就是同一份 arm64 APK。
- Release 正文面向使用者写，不堆提交信息：开头一句概述本次主题，再分「新增 / 改进 / 修复」列要点（没内容的分节就不写），条目讲清改了什么、为什么值得注意；结尾给安装说明（架构、覆盖安装）与 `compare` 完整变更链接。

## 历史笔记

- 排查与设计笔记归档在 `docs/archive/`，只作背景参考，不作为约定。
