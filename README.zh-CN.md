<div align="center">

<img src="docs/design/app-icon/mipmap-xxxhdpi/ic_launcher.webp" width="96" alt="忆潮音乐" />

# 忆潮音乐 · Echo Tide

[English](README.md) | **简体中文**

<img src="docs/Screenshot/promo-hero.webp" width="100%" alt="忆潮音乐 界面预览：带壳截图的竖屏播放器、横屏播放器与横屏 3D 封面轮播" />

</div>

## 产品展示

| 竖屏播放器 | 横屏播放器 | 横屏 3D 封面轮播 |
| :---: | :---: | :---: |
| <img src="docs/Screenshot/device-portrait.webp" width="215" alt="竖屏播放器（带壳）" /> | <img src="docs/Screenshot/device-landscape.webp" width="380" alt="横屏播放器（带壳）" /> | <img src="docs/Screenshot/device-carousel.webp" width="380" alt="横屏 3D 封面轮播（带壳）" /> |

> 截图为真机运行画面，曲目封面与歌词版权归原作者所有，仅作界面演示。

## 技术栈

| 层次 | 技术 |
| --- | --- |
| 语言 | Kotlin 2.5.0 |
| UI | Jetpack Compose（BOM 2026.12.00）+ Material 3 |
| 播放 | 播放服务 `.service.MusicPlaybackService`；自研进程内播放核心（`NativePlaybackEngine` / `PlaybackCore` / `PlaybackCoreRuntime`）；`OutputSinkRouter` 在 `AudioTrack` 共享输出与 USB 独占等时输出间切换；`android.media.session.MediaSession` 对接系统媒体控件、蓝牙与媒体键 |
| 音频解码 | `libechotide_codec` 进程内解码：标准版含 FLAC / ALAC / APE / 线性 PCM / AIFF-C 核，有损格式走平台 MediaCodec；Full 版追加 MP3 / Opus / AAC（FDK AAC 3.0.0 解码子集裁剪重编）自研核，自研核优先、失败回退平台；WAV / AIFF 由 PCM 核直接完成字节序与位深转换后输出 |
| 频谱与响度 | `libechotide_spectrum` 提供实数打包 FFT、NEON 蝶形、全曲频谱图与 BS.1770 响度计量 |
| USB 独占 | `libechotide_usb_iso` 实现 usbfs 等时传输（JNI 桥 + 等时流），在设备接管成功时输出 |
| 导航 | 自建分层覆盖层（播放舞台常驻底层，设置/频谱/元数据等作为覆盖页滑入） |
| 依赖注入 | 手动 DI（`AppContainer` 组合根 + 各 `XxxScreen` 显式参数注入，模块内部以 `internal` CompositionLocal 共享） |
| 持久化 | DataStore 1.3.0（Preferences + kotlinx.serialization 类型化存储） |
| 图片加载 | OkHttp + BitmapFactory，自研内存 LRU 与封面 / 缩略图落盘缓存 |
| 网络 | OkHttp 5.5.1 |
| 序列化 | kotlinx.serialization 1.13.0 |
| 异步 | kotlinx.coroutines 1.11.0 |
| 图标 | Material Symbols 路径内联为本地 `ImageVector` |
| 自适应布局 | `core.ui` 内的窗口尺寸类计算并在 `XxxScreen` 统一下传 |
| 生命周期 | androidx.lifecycle 2.11.1、activity-compose 1.13.1 |
| 原生层 | NDK 30.0.16248370、CMake 4.4.5、C++23（`cxx_std_23`，关 GNU 扩展，`ANDROID_STL=c++_static`）；三个自研 so 职责见下文；仅构建 `arm64-v8a`，最低支持 Android 12（`minSdk 31`） |
| 构建 | AGP 9.5.3、Gradle 9.9.4、JDK 21、compileSdk 37.2、refreshVersions；Release 优化走 AGP `optimization`，Baseline Profiles 由 `baselineprofile/` 生成并经 ProfileInstaller 安装 |

## 构建变体与解码能力

| 版本 | 构建类型 | 解码能力 | APK（10.0.1） |
| --- | --- | --- | --- |
| 标准版（默认） | `release`（`:core:audio` CMake `ECHOTIDE_LOSSY_CODECS=OFF`） | `libechotide_codec` 含 FLAC / ALAC / APE / 线性 PCM / AIFF-C 核；MP3 / AAC / Opus / Vorbis / AMR 等有损格式经平台 MediaCodec 解码 | 2.69 MiB（2,820,234 字节） |
| Full（完整版） | `fullRelease`（`:core:audio` CMake `ECHOTIDE_LOSSY_CODECS=ON`） | 在标准版基础上编入自研 MP3 / Opus / AAC 核；AAC 为 FDK AAC 3.0.0 解码子集裁剪重编（仅解码）；自研核优先，建核或解码失败回退平台 MediaCodec | 3.35 MiB（3,508,304 字节），较标准版增加约 0.66 MiB |

两个变体只差 `:core:audio` 的 CMake `ECHOTIDE_LOSSY_CODECS` 开关，签名、版本名与版本码一致，可互相覆盖安装并保留应用数据。`echotide.lossyCodecs` 属性仅用于给 Debug 变体临时编入有损核做仪器测试，运行时 Kotlin 侧只判断 `NativeCodec.lossyCodecsBuilt`。

播放链路为 `NativePlaybackEngine` → `PlaybackCore` → 容器解复用 → 进程内解码 → `OutputSinkRouter`（`AudioTrack` 共享输出 / USB 独占等时输出二选一）；`PlaybackMediaSession` 直接使用平台 `android.media.session.MediaSession`，`PlaybackNotification` 绘制媒体通知。

### 应用内更新与更新后自动清理

- **自主选择标准版 / 完整版**：更新弹窗同时列出 Release 中的标准版（`EchoTideMusic-<版本名>-arm64-v8a.apk`）与 Full 版（`EchoTideMusic-<版本名>-full-arm64-v8a.apk`）附件，默认选中当前安装版本（按 `NativeCodec.lossyCodecsBuilt` 判定），用户可在下载前自由切换。若某次 Release 只上传了其中一个附件，对应选项明确提示不可用或回退到已提供的包，不会把标准包当 Full 包安装。
- **哈希校验后安装**：`UpdateManager` 一次解析并缓存两个附件的下载地址与 GitHub 资产 SHA-256（`digest`），下载后核对哈希再拉起系统安装器；服务端未给出有效 SHA-256 时拒绝安装，改用浏览器打开所选附件地址。
- **安装完成后自动清理**：系统完成包替换后，`UpdateCleanupReceiver` 响应 `android.intent.action.MY_PACKAGE_REPLACED` 调用存储页“一键清理”的同一入口 `CacheInventory.clearQuick(context)`，清理范围严格等于 `QUICK_CLEAR_CATEGORIES`（日志、更新安装包、搜索历史与各登记根下未登记的残留文件），保留音频、歌词、封面、歌单与播放状态。清理放在包替换完成后执行，确保系统安装器已读完 APK，不会误删正在安装的包。

## 原生层与体积预算

- `libechotide_codec`：全部进程内解码核共用一个 so，标准版预算 64 KB（当前 strip 后 61,664 字节），Full 版预算 784 KB（当前 761,848 字节）。
- `libechotide_spectrum`：时频变换与响度计量，预算 60 KB（当前 60,528 字节）。
- `libechotide_usb_iso`：usbfs 等时传输，预算 21 KB（当前 21,096 字节）。
- 当前标准版三个自研原生库合计 143,288 字节（约 143.3 KB）。
- 原生源码与 CMake 位于 `core/audio/src/main/cpp`，由 `:core:audio` 模块通过 `externalNativeBuild` 编译打包，JNI 绑定 `core.audio.*` 下的原生入口类。
- 体积门禁：非 Debug 构建由 `echotide_configure_shared_library()` 传链接器 `-s`（`--strip-all`）在 `core:audio` 链接期完成 strip；`assembleRelease` 与 `assembleFullRelease` 分别通过 `checkReleaseNativeSize` / `checkFullReleaseNativeSize` 校验最终 APK 中三个 `.so` 的未压缩尺寸，`assembleReleaseAll` 额外核对 Full 解码库确实大于标准版。超出预算直接构建失败；调整预算须与对应格式改动同一笔提交并注明增量。
- 仅打包 `arm64-v8a`（Android 12 / API 31 起，覆盖 Android 13–16），静态链接 C++ 运行时；新增原生库统一调用 `echotide_configure_shared_library()`。

## 项目结构

```text
.
├── app/                                  # 应用壳（:app，包根 com.yichao.evilgodxu）：组合根、导航、播放服务、悬浮窗、更新
│   └── src/main/
│       ├── kotlin/com/yichao/evilgodxu/
│       │   ├── App.kt / di/AppContainer.kt   # Application 入口与手动 DI 容器
│       │   ├── AppContent.kt / MainActivity.kt / MainViewModel.kt
│       │   ├── navigation/                   # AppRoot 分层覆盖层导航与 AppDestination
│       │   ├── floatingwindow/               # 迷你播放器悬浮窗
│       │   ├── service/                      # MusicPlaybackService、MediaSession、通知与 UsbAttachActivity
│       │   └── update/                       # 标准/完整版选择下载、SHA-256 校验与 UpdateCleanupReceiver 自动清理
│       └── res/                              # 应用壳资源与 Manifest 配置
├── core/
│   ├── model/                            # :core:model（纯 JVM）：共享模型与纯策略
│   ├── common/                           # :core:common：CrashLogManager、ignoreFailure、基础平台工具
│   ├── permission/                       # :core:permission：权限判断与 PermissionMonitor
│   ├── audio/                            # :core:audio：解复用、解码核、频谱/响度 DSP、重采样、USB 独占、automix
│   │   └── src/main/cpp/                 # CMake 原生层（echotide_codec / echotide_spectrum / echotide_usb_iso）
│   ├── data/                             # :core:data：仓库与数据源、DataStore、播放队列、元数据、下载、存储台账 cache
│   └── ui/                               # :core:ui：主题、AppIcons、骨架组件与 CoverVisuals 窄接口
├── feature/
│   ├── home/                             # :feature:home（公开 HomeScreen）：首页常驻播放舞台（搜索/播放/歌单 Pager）
│   ├── settings/                         # :feature:settings（公开 SettingsScreen）：设置与存储管理等页内层级
│   ├── metadata/                         # :feature:metadata（公开 MetadataScreen）：标签/封面/歌词编辑
│   └── spectrum/                         # :feature:spectrum（公开 SpectrumScreen）：频谱分析页
├── baselineprofile/                      # Baseline Profiles 生成模块（不打包进 APK）
├── build-logic/                          # 约定插件（SDK、Java 21、allWarningsAsErrors、Compose、测试等统一配置）
├── gradle/                               # libs.versions.toml 版本目录与 wrapper
├── docs/                                 # 代理音源规范、验证报告、构建性能报告、图标与截图素材
├── tools/                                # 已开源工具脚本、官方参考库源码与测试夹具生成器（见 tools/README.md）
├── AGENTS.md                             # 项目架构与协作约定
├── LICENSE / LICENSE-EXCEPTION
└── settings.gradle.kts / build.gradle.kts / gradle.properties
```

模块分层与职责边界：`:app` 作为组合根依赖各 feature 与 core 模块并显式传递依赖；四个 feature 模块各自只公开一个 `XxxScreen`（其余顶层声明为 `internal`）且相互独立；`core:ui` 依赖 `core:model` 与 `core:common`，通过 `CoverVisuals` 窄接口取封面数据；`:core:model` 是纯 JVM 模块。每个模块的 `namespace` 与 Kotlin 根包一一对应。

入口结构上，`MainActivity` 为主 Activity；`UsbAttachActivity` 是响应 USB 音频设备接入的透明转发入口；后台播放与媒体会话统一由 `.service.MusicPlaybackService` 承担。

自定义代理音源的接口规范见 [忆潮代理音源规范](docs/忆潮代理音源规范.md)。

## 缓存与冷启动

`core:data` 的 `cache` 包维护统一缓存台账：

- **分类登记**：`StorageRegistry` 登记具名持久化数据与可写落点根，按 `StorageGroup` 分组、`StorageCategory` 声明是否可清理；可写根内未被条目认领的文件归入对应的 `RESIDUE_*` 残留分类。
- **统计与清理**：`CacheInventory.sample()` 统计各类文件数与字节数，`detail()` 列出单类最大的 30 项。存储页支持单类清理与一键清理，一键清理范围即 `QUICK_CLEAR_CATEGORIES`（日志、更新包、搜索历史与未登记残留），也是更新完成后自动清理的范围。
- **淘汰与复用**：`ThumbnailDiskCache` 按文件数与字节双上限淘汰，`LargeCoverStore` 内存驻留相邻三首并落盘 WebP，`RemoteCoverLoader` 使用按字节计量的内存 LRU；封面与缩略图优先命中内存/落盘缓存。
- **冷启动恢复**：`BootMirrorStore` 在首帧前预置曲目、进度、播放模式与背景取色；`PlaylistRefresher` 按扫描签名增量补扫；`CurrentCoverCache` 复用落盘封面结果。
- **中转临时文件**：统一按 `StoragePaths.TEMP_FILE_PREFIXES`（`download` / `upgrade` / `metadata` / `spectrum`）登记，超过 30 分钟的残留会在后续下载或更新写入前回收，手动清理复用同一张登记表。

## 权限

| 权限 | 用途 |
| --- | --- |
| `SYSTEM_ALERT_WINDOW`（悬浮窗） | 后台播放时的迷你播放器，及其展开的播放列表 |
| `MANAGE_EXTERNAL_STORAGE`（全部文件访问） | 写回音频文件标签、导出封面与公共目录缓存写入 |
| `READ_EXTERNAL_STORAGE`（外部存储读取，仅 Android 12/12L） | 读取设备曲库与图片；Android 13 起由下面两项按类型拆分 |
| `READ_MEDIA_AUDIO`（音乐访问） | 读取设备曲库并播放 |
| `READ_MEDIA_IMAGES`、`READ_MEDIA_VISUAL_USER_SELECTED`（图片） | 内嵌封面与本地封面候选；Android 14「选中的照片」部分授权同样视为已授权 |
| `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PLAYBACK`（前台服务） | 后台播放 + 通知栏 / 锁屏控制 |
| `WAKE_LOCK`（唤醒锁） | 熄屏后维持播放核心运行 |
| `MODIFY_AUDIO_SETTINGS`（音频设置） | 音频配置与输出设备路由 |
| `INTERNET`、`ACCESS_NETWORK_STATE`（网络） | 在线搜索、歌词与封面获取、检查更新与下载更新包 |
| `POST_NOTIFICATIONS`（通知） | 版本更新下载完成通知（Android 13+） |
| `REQUEST_INSTALL_PACKAGES`（安装应用） | 应用内更新时拉起系统安装器 |
| `WRITE_SETTINGS`（修改系统设置） | 将曲目设为默认来电铃声 / 闹钟铃声 |

另声明 `android.hardware.usb.host` 为非必需特性，用于 USB 独占输出。

## 快速开始

### 环境要求

- JDK 21
- Android Studio（建议最新稳定版）
- Android SDK：API 37.2（`compileSdk 37`，`compileSdkMinor 2`）
- 最低系统版本：Android 12（API 31）
- Android NDK 30.0.16248370、CMake 4.4.5（原生层构建）
- Gradle Wrapper 9.9.4、AGP 9.5.3

### 构建与测试

```bash
git clone https://github.com/Evilgodxu/EchoTide-Music.git
cd EchoTide-Music

# 调试包
./gradlew assembleDebug

# 一条指令同时产出标准版 + Full 版发布包（需先配置签名，见下文）
./gradlew :app:assembleReleaseAll
# Windows 也可直接运行包装脚本（额外检查两包时间戳晚于源码改动）
pwsh tools/build-release.ps1

# 或单独构建其中一个发布包
./gradlew :app:assembleRelease
./gradlew :app:assembleFullRelease

# 全量单元测试与全模块 lint
./gradlew testDebugUnitTest :core:model:test
./gradlew lintDebug
```

APK 输出：

- 标准版：`app/build/outputs/apk/release/EchoTideMusic-<versionName>-arm64-v8a.apk`
- Full 版：`app/build/outputs/apk/fullRelease/EchoTideMusic-<versionName>-full-arm64-v8a.apk`

两个发布变体有各自独立的 CMake 与输出目录，在同一次 Gradle 构建内调度、互不清除，也无需手工切换全局属性或复制改名。每个变体在构建时自动执行原生库体积门禁，`assembleReleaseAll` 额外核对两包解码库大小差异。两包签名一致，可直接互相覆盖安装。

构建性能方面已启用配置缓存、构建缓存、增量编译与并行配置，并关闭了 KGP 2.5.0 在收尾阶段耗时约 10s 的本地 FUS 扫描（控制台出现 `kotlin.internal.collectFUSMetrics` 的 `ATTENTION` 提示属预期）。本机实测：配置缓存命中空跑约 **2.0s**、单 feature 改一行后增量构建约 **4.25s**、正常开构建缓存 `clean assembleDebug` 约 **24.64s**；方法与完整数据见 [构建性能验证报告](docs/构建性能验证报告.md)。

### 工具与测试夹具

`tools/` 下的工具源码随仓库开源（项目脚本为 AGPL-3.0；`official-flac-1.5.0` 与 `official-opus-1.6.1` 为 BSD-3-Clause 上游原样源码快照，各带 `COPYING*` 文件），详细对照表与命令见 [tools/README.md](tools/README.md)：

- **发布与巡检**：`tools/build-release.ps1`、`check_unused_imports.py`，以及纯标准库实现的 `apk-optimizer`（体积归因、无损重压缩、16 KiB 对齐与 `audit` 构建期体检）。
- **参考库基准**：`flac-bench/` 与 `opus-bench/` 提供基准 C 源码与交叉编译脚本（`build.ps1`），直接基于仓库内 `official-*` 源码构建 arm64 参考二进制。
- **夹具生成与推送**：`tools/testdata/` 默认用公式合成信号生成多格式夹具，无需商业音源；外部编码器 FFmpeg 从 `--ffmpeg`、环境变量或 PATH 查找。真机夹具默认推送到 `:core:audio` 测试包的 `external files/bench/`，具体子目录与 `-Package` 参数见 [tools/testdata/README.md](tools/testdata/README.md)。
- **工具自测**：`python -m unittest discover -s tools/tests -v`（仅用 Python 标准库）。

发布维护提示：GitHub Release 附件请保持上述两个精确文件名并同时上传标准版与 Full 版，应用内更新按文件名匹配双包；发布前确认两个资产的 SHA-256 `digest` 字段非空。

### 发布签名

Release 构建从项目根目录的 `local.properties` 读取签名凭据：

```properties
sdk.dir=你的 Android SDK 路径（可选，也可用 ANDROID_HOME 环境变量）
KEYSTORE_PASSWORD=你的签名库密码
KEY_ALIAS=你的签名别名
KEY_PASSWORD=你的别名密码
```

签名库文件默认位于项目根目录 `jh.keystore`（如需调整请修改 `app/build.gradle.kts` 中的 `storeFile`），当前仅启用 v2 签名。`local.properties` 与签名库文件均已由 `.gitignore` 排除，请勿提交。

## 免责声明

忆潮音乐是一款面向本地曲库的播放器。内置的在线能力覆盖公开的歌曲搜索、封面获取、歌词获取与试听播放；
代理音源仅用于声明个人网络接口配置，应用按声明的接口规则请求资源。

## 致谢

- Opus 解码（SILK / CELT）按 RFC 6716 移植并对齐 [RFC 8251](https://www.rfc-editor.org/rfc/rfc8251.html) 更新，系数表与重采样取自 [libopus](https://opus-codec.org)（Xiph.Org / Skype，BSD-3-Clause）：覆盖填充解析、64 位逆增益判定、NLSF 安全化回退、重采样缓冲搬移、频带能量上限、Hybrid 折叠以及单声道下混相位处理；已通过官方 RFC 8251 测试向量，并在真机与 libopus 1.6.1 对比解码耗时，方法与结果见 [Opus RFC 8251 对齐与验证报告](docs/Opus-RFC8251-对齐与验证报告.md)
- FLAC 解码与容器/标签解析按 [RFC 9639](https://www.rfc-editor.org/rfc/rfc9639.html) 对齐，解码与错误处理行为对齐 [libFLAC](https://xiph.org/flac/) 1.5.0（Xiph.Org，BSD-3-Clause）：支持 4–32 位样本（含 33 位侧声道），校验 STREAMINFO 块长与采样率范围、元数据块类型与唯一性、SEEKTABLE 目标帧、帧编码编号位宽以及 Ogg FLAC 映射头/头部包/首页约束；真机解码耗时已与官方 libFLAC 1.5.0 对比，方法与结果见 [FLAC RFC 9639 对齐与验证报告](docs/FLAC-RFC9639-对齐与验证报告.md)
- MP3 解码的快速 IMDCT 与多相合成参考 [Symphonia](https://github.com/pdeljanov/Symphonia) 的 Lee 蝶形写法（MPL-2.0），DCT-IV 与 DCT-32 算法出自 Szu-Wei Lee、Byeong Gi Lee 的论文
- APE 解码参考 Monkey's Audio 开发者 Matt Ashland 的官方实现 [MACLib](https://www.monkeysaudio.com/)
- 网易云音乐搜索服务曾参考 [Qplayer](https://github.com/TIMER-err/qplayer)
- 列表拖拽排序参考了 [Reorderable](https://github.com/Calvin-LL/Reorderable) 的实现思路，并按本项目需求自行实现
- 基于 [musicdl](https://github.com/CharlesPikachu/musicdl) 实现网易云音乐、酷狗、酷我、QQ 的 Kotlin 原生搜索服务
- AAC 解码（LC / HE-AAC / HE-AAC v2 / LD / ELD / USAC）取自 [Fraunhofer FDK AAC](https://github.com/mstorsjo/fdk-aac) 3.0.0 的解码子集，仅保留解码通路、按本项目策略裁剪与重编；上游许可见 [core/audio/src/main/cpp/echotide_codec/aac/fdk/NOTICE](core/audio/src/main/cpp/echotide_codec/aac/fdk/NOTICE)。本地新增了一个扩展参数 `AAC_PCM_OUTPUT_FLOAT`（`libAACdec/src/aacdecoder_lib.cpp`），在量化到 `INT_PCM` 前直接输出浮点时域信号，保留超出满刻度的峰值
- USB 独占输出的切换时序、采样率时钟读写与等时传输设计参考并致谢 [Flick](https://github.com/moss-apps/Flick)（MIT）及其贡献者；也推荐大家使用 Flick
- 应用图标由小红书作者「新建文件夹001」（[小红书主页](https://xhslink.cn/o/1dZk6ujEe8N)，ID 5282478962）设计，已获授权使用；素材与说明见 [docs/design/app-icon](docs/design/app-icon/来源说明.md)

## License

代码主体遵循 [AGPL-3.0](LICENSE) © 2026 Evilgodxu；`tools/` 中的自研脚本同为 AGPL-3.0，其中 `tools/official-flac-1.5.0/` 与 `tools/official-opus-1.6.1/` 上游源码沿用各自 BSD-3-Clause 许可（见目录内 `COPYING*` 文件）。

本程序与 FDK AAC 的组合按 AGPL 第 7 条附加许可授权，见 [LICENSE-EXCEPTION](LICENSE-EXCEPTION)；FDK AAC 部分仍适用其自身许可，不因该附加许可而改变。
