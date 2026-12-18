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

## 单元测试

- 位置 `app/src/test/kotlin/`，包名与主源码一致；只测纯逻辑与状态持有者，不测像素级布局。
- 仓库接口用内存 fake，不引入 Mockito / MockK；测试方法名用反引号中文描述行为。
- 时间与调度用 `kotlinx-coroutines-test`：`Dispatchers.setMain(StandardTestDispatcher())` + `advanceUntilIdle()`。

## 构建验证

- 按改动范围选择验证，不做无关构建：纯逻辑或状态持有者改动跑 `:app:testDebugUnitTest`；UI、资源或清单改动跑 `:app:assembleDebug`；依赖、lint 配置或发布前跑 `:app:lintDebug`；仅改文档或不影响构建的注释无需构建。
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
- 改动落地并验证后跑 `tools/build-release.ps1`：它用 `-Pechotide.lossyCodecs` 连跑两遍 release，标准版落 `app/build/outputs/apk/release/EchoTideMusic-<versionName>-arm64-v8a.apk`（不含自研有损核），full 版落 `app/build/outputs/apk/release-full/EchoTideMusic-<versionName>-full-arm64-v8a.apk`（含 MP3 / Opus / AAC 自研核；变体输出目录会被下一趟构建清理，故另放一处）。两者签名与版本码相同，可互相覆盖安装；交付前确认两个包的修改时间晚于最后一次代码改动，并确认两包的解码库大小确实不同。
- 用户要求推送时，先推代码，再问一句是否顺带发 GitHub Release。tag 用版本号：先 `git tag -a` 并推 tag 再建 Release（短 SHA 传给 `target_commitish` 会被判为无效 tag），标题 `EchoTideMusic-<versionName>`，附件就是同一份 arm64 APK。
- Release 正文面向使用者写，不堆提交信息：开头一句概述本次主题，再分「新增 / 改进 / 修复」列要点（没内容的分节就不写），条目讲清改了什么、为什么值得注意；结尾给安装说明（架构、覆盖安装）与 `compare` 完整变更链接。

## 历史笔记

- 排查与设计笔记归档在 `docs/archive/`，只作背景参考，不作为约定。
