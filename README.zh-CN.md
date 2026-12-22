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
| 播放 | 唯一播放服务 `.service.MusicPlaybackService`；自研进程内播放核心（`NativePlaybackEngine` / `PlaybackCore` / `PlaybackCoreRuntime`）；输出经 `OutputSinkRouter` 在 `AudioTrack` 共享输出与 USB 独占等时输出间二选一；平台 `android.media.session.MediaSession` 对接系统媒体控件、蓝牙与媒体键；不依赖 Media3 / ExoPlayer |
| 音频解码 | `libechotide_codec` 进程内解码：标准版含 FLAC / ALAC / APE / 线性 PCM / AIFF-C 核，有损格式默认走平台 MediaCodec；Full 版追加 MP3 / Opus / AAC（FDK AAC 3.0.0 解码子集裁剪重编）自研核，自研核优先、失败回退平台；未压缩 PCM（WAV / AIFF）不经 MediaCodec，由 PCM 核完成字节序 / 位深转换后直出；不依赖系统 `audio/raw` 解码器 |
| 频谱与响度 | `libechotide_spectrum` 提供实数打包 FFT、NEON 蝶形、全曲频谱图与 BS.1770 响度计量 |
| USB 独占 | `libechotide_usb_iso` 自写 usbfs 等时传输（JNI 桥 + 等时流），仅在设备接管成功时走独占输出 |
| 导航 | 自建分层覆盖层（播放页常驻 + 覆盖层，无导航库） |
| 依赖注入 | 手动 DI（单例挂在 Application） |
| 持久化 | DataStore 1.3.0（Preferences + kotlinx.serialization 类型化存储） |
| 图片加载 | OkHttp + BitmapFactory，自研内存 LRU 与封面 / 缩略图落盘缓存 |
| 网络 | OkHttp 5.5.1 |
| 序列化 | kotlinx.serialization 1.13.0 |
| 异步 | kotlinx.coroutines 1.11.0 |
| 图标 | 本地 Material Symbols 路径内联为 ImageVector，不引 material-icons-extended |
| 自适应布局 | 自研窗口尺寸类（`windowsize/`），不引第三方自适应库 |
| 生命周期 | androidx.lifecycle 2.11.1、activity-compose 1.13.1 |
| 原生层 | NDK 30.0.16248370、CMake 4.4.5、C++23（`cxx_std_23`，关 GNU 扩展，`ANDROID_STL=c++_static`）；三个 so 职责见下文；仅构建 `arm64-v8a`，最低支持 Android 12（`minSdk 31`） |
| 构建 | AGP 9.5.3、Gradle 9.9.4、JDK 21、compileSdk 37.2、refreshVersions；Release 优化走 AGP `optimization`，Baseline Profiles 由 `baselineprofile/` 生成并经 ProfileInstaller 安装 |

## 构建变体与解码能力

| 变体 | 开关 | 解码能力 | APK（8.9.1） |
| --- | --- | --- | --- |
| 标准版（默认） | `echotide.lossyCodecs=false` | `libechotide_codec` 含 FLAC / ALAC / APE / 线性 PCM / AIFF-C 核；MP3 / AAC / Opus / Vorbis / AMR 等有损格式走平台 MediaCodec | 2.51 MB（2,635,898 字节） |
| Full 版 | `echotide.lossyCodecs=true` 或构建参数 `-Pechotide.lossyCodecs=true` | 在标准版基础上编入自研 MP3 / Opus / AAC 核；AAC 为 FDK AAC 3.0.0 解码子集裁剪重编（只解不编）；自研核优先，建核或解码失败回退平台 MediaCodec | 3.19 MB（3,340,410 字节），较标准版增量约 0.7 MB |

两个变体只有 `echotide.lossyCodecs` 这一个开关不同，签名、版本号、版本码一致，可互相覆盖安装，不清除应用数据。

两个变体均不依赖 Media3 / ExoPlayer：唯一业务播放服务是 `.service.MusicPlaybackService`，播放链路为 `NativePlaybackEngine` → `PlaybackCore` → 容器解复用 → 进程内解码 → `OutputSinkRouter`（`AudioTrack` 共享输出 / USB 独占等时输出二选一）。`PlaybackMediaSession` 直接使用平台 `android.media.session.MediaSession`，`PlaybackNotification` 自绘媒体通知；USB 独占的 usbfs 等时传输在 `libechotide_usb_iso`。

## 原生层与体积预算

- `libechotide_codec`：全部进程内解码核共用一个 so，标准版预算 64 KB（当前 strip 后 61,888 字节），Full 版预算 784 KB（当前 762,224 字节）。
- `libechotide_spectrum`：时频变换与响度计量，预算 60 KB（当前 60,520 字节）。
- `libechotide_usb_iso`：usbfs 等时传输，预算 21 KB（当前 21,168 字节）。
- 当前标准版三个原生库合计 143,576 字节（约 143.6 KB，以当前构建为准）。
- 体积门禁：`:app:assembleRelease` 通过 `finalizedBy(checkNativeSize)` 在 strip 后校验三个 so；超出预算直接构建失败。调整预算须与新增格式同一笔提交，并在提交信息中写明增量。
- 构建只打包 `arm64-v8a`；最低支持 Android 12（`minSdk 31`），Android 13–16 同样覆盖。原生代码使用 C++23（`cxx_std_23` + `CXX_EXTENSIONS OFF`），静态链接 C++ 运行时，新库统一调用 `echotide_configure_shared_library()`。

## 项目结构

```
.
├── app/
│   └── src/main/
│       ├── kotlin/com/yichao/evilgodxu/
│       │   ├── data/                    # 数据层
│       │   │   ├── cache/               #   缓存台账（分类登记表 / 逐类占用统计 / 分类回收 / 残留扫描）
│       │   │   ├── music/               #   音乐领域
│       │   │   │   ├── analysis/        #     无损容器、PCM 格式、FFT 与全曲频谱、响度计量、容器头解析
│       │   │   │   ├── api/             #     歌曲 / 封面 / 歌词获取、歌词编解码（LRC / QRC / KRC / lrcx）、音质、翻译与网络客户端
│       │   │   │   ├── clip/            #     分享、默认铃声 / 闹钟设置、可读本地 URI、频谱图导出
│       │   │   │   ├── download/        #     曲目下载与缓存
│       │   │   │   ├── metadata/        #     封面流水线与取色、元数据与歌词读写（区间流式标签读写）、内嵌标签补全、各级缓存
│       │   │   │   ├── model/           #     曲目与搜索数据模型（以平台键为身份）
│       │   │   │   ├── panel/           #     共享播放状态持有器、搜索逻辑与歌词翻译
│       │   │   │   ├── playback/        #     播放状态、队列切换、排序、常听、USB 独占、输出路由、进程内播放核心（core / pipeline / codec）与链路读数
│       │   │   │   ├── proxy/           #     代理音源（导入 / 解析 / 引擎 / 存储）与自定义平台注册表
│       │   │   │   ├── recommend/       #     歌词文本特征（与副歌定位共用）
│       │   │   │   ├── remote/          #     远端封面加载与容量受限 LRU 缓存
│       │   │   │   ├── MusicScanner.kt  #     MediaStore 扫描与曲目补全
│       │   │   │   └── PlaylistRefresher.kt  # 播放列表刷新流程
│       │   │   ├── persistence/         #   持久化落点声明与共享路径（磁盘文件名的唯一事实来源）
│       │   │   ├── playlist/            #   歌单存储（智能 / 自定义）、分组与歌手页曲序
│       │   │   ├── repository/          #   设置仓库
│       │   │   └── settings/            #   设置 DataStore、播放与播放页排版偏好
│       │   ├── floatingwindow/          # 迷你播放器悬浮窗管理与控制器
│       │   │   └── miniplayer/          #   迷你播放器浮层 / 紧凑条 / 展开式播放列表
│       │   ├── log/                     # CrashLogManager
│       │   ├── navigation/              # 分层覆盖层根容器（AppRoot / AppDestination）
│       │   ├── permission/              # 权限检查、系统授权页往返与授权后回到前台
│       │   ├── report/                  # 设备音频报告（为分享生成的一次性文件）
│       │   ├── screens/                 # 页面（首页 / 设置 / 频谱 / 元数据）
│       │   │   ├── home/                #   首页播放器 + 启动期授权串行 + 歌单（含歌手页）+ 在线搜索
│       │   │   │   ├── compact/         #     竖屏组装器（compact/player：竖屏播放器）
│       │   │   │   ├── expanded/        #     横屏组装器（expanded/player：横屏播放器）
│       │   │   │   └── component/       #     analysis / audioinfo / bar / dialog / panel / permission / player / playlist（含 playlist/expanded）/ queue / search / shell / swipe
│       │   │   ├── settings/            #   设置（页内层级：外观 / 播放 / 歌词排版 / 代理音源 / 存储 / 关于）
│       │   │   │   ├── assembly/        #     组装器
│       │   │   │   ├── component/       #     appearance / cache / dialog / entry / info / playback / proxy / typography
│       │   │   │   └── level/           #     页内层级（typography / storage）
│       │   │   ├── spectrum/            #   频谱分析页（assembly / component）
│       │   │   └── metadata/            #   元数据编辑页（assembly / component）
│       │   ├── service/                 # 唯一业务服务 MusicPlaybackService、平台 MediaSession 会话、通知与 USB 接入转发 UsbAttachActivity
│       │   ├── theme/                   # Material 3 配色与字体
│       │   ├── ui/                      # 全局共享 UI：封面渐隐 / 过渡 / 预取 / 流动帧存储，对话框与选择器骨架，播放器与分区部件，图标
│       │   ├── update/                  # 检查更新、应用内更新与 APK 校验
│       │   ├── utils/                   # 通用工具
│       │   ├── windowsize/              # 窗口尺寸类与横屏形态判定
│       │   ├── App.kt                   # Application 入口（持有单例与组合局部）
│       │   ├── AppContainer.kt          # 手动装配的共享单例容器
│       │   ├── AppContent.kt            # 根可组合项（导航宿主与全局弹窗）
│       │   ├── MainActivity.kt          # 主入口 Activity（系统栏与外部意图）
│       │   └── MainViewModel.kt         # Activity 专属 ViewModel（含 AppUiState）
│       ├── cpp/                         # 原生层：echotide_codec / echotide_spectrum / echotide_usb_iso
│       └── res/                         # 资源（values / drawable / xml / mipmap）
├── baselineprofile/                     # Baseline Profiles 生成模块（不参与打包）
├── gradle/
│   ├── libs.versions.toml               # 版本目录（依赖管理）
│   └── wrapper/
├── docs/                                # 代理音源规范、界面截图、设计稿与归档笔记
├── tools/                               # 发布构建脚本与测试夹具（不随 APK 发布）
├── LICENSE
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

自定义代理音源的接口规范见 [忆潮代理音源规范](docs/忆潮代理音源规范.md)。

应用只有 `MainActivity` 一个主入口 Activity；`UsbAttachActivity` 是仅响应 USB 音频设备接入的透明转发入口，不承载界面。唯一业务 Service 为 `.service.MusicPlaybackService`。代码库不包含 WebView 登录活动、WorkManager 调度链、Shizuku / 超级岛 / 车机 / MCP 等模块。

## 缓存与冷启动

`data/cache/` 是统一缓存台账：

- **分类登记表**：`StorageRegistry` 登记全部具名持久化数据与可写落点根，按 `StorageGroup` 分组、`StorageCategory` 逐类声明是否可清理；每个可写根内未被任何条目主张的产出归入对应的 `RESIDUE_*` 残留分类，不会被静默漏掉。
- **逐类占用统计**：`CacheInventory.sample()` 统计各类文件数与字节数；`detail()` 按体积倒序列出单类最大 30 项；存储页支持单类清理与一键清理，一键清理覆盖日志、更新包、搜索历史与全部未登记文件，不动音频、歌词与封面。
- **淘汰与复用**：不设统一的粗放容量上限；`ThumbnailDiskCache` 按文件数与字节双上限淘汰，`LargeCoverStore` 内存只驻留相邻三首并落盘 WebP，`RemoteCoverLoader` 使用按字节计量的内存 LRU。当前封面、列表缩略图与大封面均先查内存 / 落盘，命中后直接复用，不再从原图解码。
- **冷启动恢复**：`BootMirrorStore` 在首帧前同步预置曲目、进度、播放模式与背景取色；`PlaylistRefresher` 落盘扫描签名，冷启动按签名补扫而不是全量重扫；`CurrentCoverCache` 等落盘产物让冷启动不重复承担解码与取色开销。
- **冷启动与回收**：中转文件按 `StoragePaths.TEMP_FILE_PREFIXES` 统一前缀登记（`download` / `upgrade` / `metadata` / `spectrum`），超过 30 分钟的残留会在后续下载或更新写入前回收；存储页的手动清理复用同一张前缀表与分类登记表。

## 实测体积基线（示例）

以下为当前 8.6.2 构建与真机存储页的示例实测，随安装变体、曲库与缓存状态变化，仅作量级参考：

| 项目 | 示例实测 |
| --- | --- |
| APK（标准版 / Full 版） | 2.55 MB（2,669,782 字节） / 3.23 MB（3,390,678 字节） |
| 应用大小 | 约 17.93 MB |
| 用户数据 | 约 10.66 MB |
| 缓存 | 约 7.82 MB |
| 总计 | 约 28.59 MB |

## 权限

| 权限 | 用途 |
| --- | --- |
| `SYSTEM_ALERT_WINDOW`（悬浮窗） | 后台播放时的迷你播放器，及其展开的播放列表 |
| `MANAGE_EXTERNAL_STORAGE`（全部文件访问） | 写回音频文件标签、导出封面与公共目录缓存写入 |
| `READ_EXTERNAL_STORAGE`（外部存储读取，仅 Android 12/12L） | 读取设备曲库与图片；Android 13 起由下面两项按类型拆分 |
| `READ_MEDIA_AUDIO`（音乐访问） | 读取设备曲库并播放 |
| `READ_MEDIA_IMAGES`、`READ_MEDIA_VISUAL_USER_SELECTED`（图片） | 内嵌封面与本地封面候选；Android 14「选中的照片」部分授权同样视为已授权 |
| `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PLAYBACK`（前台服务） | 后台播放 + 通知栏 / 锁屏控制，并让进程在熄屏与退到后台时仍处于可感知级别 |
| `WAKE_LOCK`（唤醒锁） | 熄屏后维持播放核心运行 |
| `MODIFY_AUDIO_SETTINGS`（音频设置） | 音频配置与输出设备路由 |
| `INTERNET`、`ACCESS_NETWORK_STATE`（网络） | 在线搜索、歌词与封面获取、检查更新 |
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

### 构建

```bash
git clone https://github.com/Evilgodxu/EchoTide-Music.git
cd EchoTide-Music

# 调试包
./gradlew assembleDebug

# 标准版发布包（默认不含自研有损核，需先配置签名，见下文）
./gradlew assembleRelease

# Full 版发布包（含自研 MP3 / Opus / AAC 有损核）
./gradlew :app:assembleRelease -Pechotide.lossyCodecs=true
```

APK 输出：

- 标准版：`app/build/outputs/apk/release/EchoTideMusic-<版本号>-arm64-v8a.apk`
- Full 版：构建产物同样落在 `release/` 下，需另存为 `app/build/outputs/apk/release-full/EchoTideMusic-<版本号>-full-arm64-v8a.apk`（之后的标准版构建会清掉 `release/` 里的旧产物）

仅构建 `arm64-v8a` ABI。标准版与 Full 版签名一致，可直接互相覆盖安装，不清数据。`:app:assembleRelease` 会在 strip 后校验原生库体积，超出预算直接失败。

### 发布签名

Release 构建从项目根目录的 `local.properties` 读取签名凭据：

```properties
KEYSTORE_PASSWORD=你的签名库密码
KEY_ALIAS=你的签名别名
KEY_PASSWORD=你的别名密码
```

签名库文件默认位于项目根目录 `jh.keystore`（如需调整请修改 `app/build.gradle.kts` 中的 `storeFile`），当前仅启用 v2 签名。两个文件均已被 git 忽略，请勿提交。

## 免责声明

忆潮音乐是一款面向本地曲库的播放器。内置的在线能力仅覆盖公开的歌曲搜索、封面获取、歌词获取与试听播放；
代理音源仅用于声明个人网络接口配置，不提供基于运行时的破解服务。

## 致谢

- Opus 解码（SILK / CELT）按 RFC 6716 移植并对齐 [RFC 8251](https://www.rfc-editor.org/rfc/rfc8251.html) 更新，系数表与重采样取自 [libopus](https://opus-codec.org)（Xiph.Org / Skype，BSD-3-Clause）：覆盖填充解析、64 位逆增益判定、NLSF 安全化回退、重采样缓冲搬移、频带能量上限、Hybrid 折叠以及单声道下混相位处理；已通过官方 RFC 8251 测试向量，并在真机与 libopus 1.6.1 对比解码耗时，方法与结果见 [Opus RFC 8251 对齐与验证报告](docs/Opus-RFC8251-对齐与验证报告.md)
- FLAC 解码与容器/标签解析按 [RFC 9639](https://www.rfc-editor.org/rfc/rfc9639.html) 对齐，解码与错误处理行为对齐 [libFLAC](https://xiph.org/flac/) 1.5.0（Xiph.Org，BSD-3-Clause）：支持 4–32 位样本（含 33 位侧声道），校验 STREAMINFO 块长与采样率范围、元数据块类型与唯一性、SEEKTABLE 目标帧、帧编码编号位宽以及 Ogg FLAC 映射头/头部包/首页约束；真机解码耗时已与官方 libFLAC 1.5.0 对比，方法与结果见 [FLAC RFC 9639 对齐与验证报告](docs/FLAC-RFC9639-对齐与验证报告.md)
- MP3 解码的快速 IMDCT 与多相合成参考 [Symphonia](https://github.com/pdeljanov/Symphonia) 的 Lee 蝶形写法（MPL-2.0），DCT-IV 与 DCT-32 算法出自 Szu-Wei Lee、Byeong Gi Lee 的论文
- APE 解码参考 Monkey's Audio 开发者 Matt Ashland 的官方实现 [MACLib](https://www.monkeysaudio.com/)
- 网易云音乐搜索服务曾参考 [Qplayer](https://github.com/TIMER-err/qplayer)
- 列表拖拽排序参考 [Reorderable](https://github.com/Calvin-LL/Reorderable) 等价实现，未采用依赖方式
- 基于 [musicdl](https://github.com/CharlesPikachu/musicdl) 实现网易云音乐、酷狗、酷我、QQ 的 Kotlin 原生搜索服务
- AAC 解码（LC / HE-AAC / HE-AAC v2 / LD / ELD / USAC）取自 [Fraunhofer FDK AAC](https://github.com/mstorsjo/fdk-aac) 3.0.0 的解码子集，仅保留解码通路、按本项目策略裁剪与重编；上游许可见 [app/src/main/cpp/echotide_codec/aac/fdk/NOTICE](app/src/main/cpp/echotide_codec/aac/fdk/NOTICE)
- USB 独占输出的切换时序、采样率时钟读写与等时传输设计参考并致谢 [Flick](https://github.com/moss-apps/Flick)（MIT）及其贡献者；也推荐大家使用 Flick
- 应用图标由小红书作者「新建文件夹001」（[小红书主页](https://xhslink.cn/o/1dZk6ujEe8N)，ID 5282478962）设计，已获授权使用

## License

[AGPL-3.0](LICENSE) © 2026 Evilgodxu

本程序与 FDK AAC 的组合按 AGPL 第 7 条附加许可授权，见 [LICENSE-EXCEPTION](LICENSE-EXCEPTION)；FDK AAC 部分仍适用其自身许可，不因该附加许可而改变。
