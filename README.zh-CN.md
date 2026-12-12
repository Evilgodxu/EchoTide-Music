<div align="center">

<img src="docs/design/app-icon/mipmap-xxxhdpi/ic_launcher.webp" width="96" alt="忆潮音乐" />

# 忆潮音乐 · Echo Tide

**沉浸聆听，忠于原声**

[English](README.md) | **简体中文**

![License](https://img.shields.io/badge/license-AGPL--3.0-blue)
![Platform](https://img.shields.io/badge/platform-Android-brightgreen)
![Version](https://img.shields.io/badge/version-6.7.1-informational)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-purple)
![AGP](https://img.shields.io/badge/AGP-9.5.3-blue)
![Gradle](https://img.shields.io/badge/Gradle-9.9.4-blue)
![Compose BOM](https://img.shields.io/badge/Compose%20BOM-2026.12.00-blue)
![minSdk](https://img.shields.io/badge/minSdk-34-orange)
![targetSdk](https://img.shields.io/badge/targetSdk-37-orange)

<img src="docs/Screenshot/promo-hero.webp" width="100%" alt="忆潮音乐 界面预览：带壳截图的竖屏播放器、横屏播放器与横屏 3D 封面轮播" />

</div>

## 产品展示

无论横竖，只为沉浸。

| 竖屏播放器 | 横屏播放器 | 横屏 3D 封面轮播 |
| :---: | :---: | :---: |
| <img src="docs/Screenshot/device-portrait.webp" width="215" alt="竖屏播放器（带壳）" /> | <img src="docs/Screenshot/device-landscape.webp" width="380" alt="横屏播放器（带壳）" /> | <img src="docs/Screenshot/device-carousel.webp" width="380" alt="横屏 3D 封面轮播（带壳）" /> |

> 截图为真机运行画面，曲目封面与歌词版权归原作者所有，仅作界面演示。

## 技术栈

| 层次 | 技术 |
| --- | --- |
| 语言 | Kotlin 2.5.0 |
| UI | Jetpack Compose(BOM 2026.12.00)+ Material 3 |
| 播放 | Media3 ExoPlayer 1.11.1 + MediaSessionService（USB 独占另走原生等时层） |
| 音频解码 | FLAC / ALAC / MP3 / Opus 走 `libechotide_codec` 的进程内渲染器，未压缩 PCM（WAV）原样交给音频接收器——不依赖系统 `audio/raw` 解码器 |
| 导航 | 自建分层覆盖层（播放页常驻 + 覆盖层，无导航库） |
| 依赖注入 | 手动 DI（单例挂在 Application） |
| 持久化 | DataStore 1.3.0（Preferences + kotlinx.serialization 类型化存储） |
| 图片加载 | OkHttp + BitmapFactory，自研内存 LRU |
| 网络 | OkHttp 5.5.1 |
| 序列化 | kotlinx.serialization 1.13.0 |
| 异步 | kotlinx.coroutines 1.11.0（含 coroutines-guava 桥接 MediaController Future） |
| 图标 | 本地 Material Symbols 路径内联为 ImageVector，不引 material-icons-extended |
| 自适应布局 | 自研窗口尺寸类（`windowsize/`），不引第三方自适应库 |
| 生命周期 | androidx.lifecycle 2.11.1、activity-compose 1.13.0 |
| 原生层 | NDK 30.0.16248370、CMake 4.1.2、**C++23**（`-std=c++23`，关 GNU 扩展）：USB 独占的 usbfs 等时传输在 `libechotide_usb_iso`，进程内解码器在 `libechotide_codec`（ALAC、FLAC、MP3、Opus） |
| 构建 | AGP 9.5.3、Gradle 9.9.4、refreshVersions |

等时传输层约 15 KB：8 个 JNI 入口，线程与 URB 直接用 pthread 和裸内存，失败一律返回错误码，因此不带异常与 RTTI 运行时。

### 版本基准

上表每一项都是 2026-12 时的最新稳定版，预览版与 RC 由 `settings.gradle.kts` 的
`rejectVersionIf` 过滤掉。本项目刻意**不写兼容层**：代码一律按当前版本的写法写，工具链不支持
就让构建失败，而不是悄悄回落到更旧的语言级别或 API。

原生层取 **C++23**——它是当前实际可用的最新已发布标准：C++26 的国际标准草案投票在 2026-10
被否（赞成 60%，需 66.67%），且没有编译器完整实现它。`CXX_EXTENSIONS OFF` 让源码只用标准语法，
换编译器不改语义。

## 项目结构

```
.
├── .github/
│   └── workflows/                      # Release 清理工作流
├── app/
│   └── src/main/
│       ├── kotlin/com/yichao/evilgodxu/
│       │   ├── data/                    # 数据层
│       │   │   ├── cache/               #   缓存台账(分类登记表 / 逐类占用统计 / 冷启动回收)
│       │   │   ├── music/               #   音乐领域
│       │   │   │   ├── analysis/        #     无损容器、PCM 格式、FFT 与全曲频谱、容器头解析
│       │   │   │   ├── api/             #     歌曲 / 封面 / 歌词获取、歌词编解码(LRC / QRC / KRC / lrcx)、音质、翻译与网络客户端
│       │   │   │   ├── clip/            #     分享、默认铃声 / 闹钟设置、可读本地 URI、频谱图导出
│       │   │   │   ├── download/        #     曲目下载与缓存
│       │   │   │   ├── highlight/       #     副歌(高潮)定位(纯歌词分析)、全库片段表(后台扫描 + 落盘)
│       │   │   │   ├── metadata/        #     封面流水线与取色、元数据与歌词读写(区间流式标签读写)、内嵌标签补全、各级缓存
│       │   │   │   ├── model/           #     曲目与搜索数据模型(以平台键为身份)
│       │   │   │   ├── panel/           #     共享播放状态持有器、搜索逻辑与歌词翻译
│       │   │   │   ├── playback/        #     播放状态、队列切换、排序、常听、USB 独占、输出路由与播放链路读数(解码器 / 解码与写出规格 / 异常归属)
│       │   │   │   ├── proxy/           #     代理音源(导入 / 解析 / 引擎 / 存储)与自定义平台注册表
│       │   │   │   ├── recommend/       #     歌词文本特征(与副歌定位共用)
│       │   │   │   ├── remote/          #     远端封面加载与容量受限 LRU 缓存
│       │   │   │   ├── MusicScanner.kt  #     MediaStore 扫描与曲目补全
│       │   │   │   └── PlaylistRefresher.kt  # 播放列表刷新流程
│       │   │   ├── persistence/         #   持久化落点声明与共享路径(磁盘文件名的唯一事实来源)
│       │   │   ├── playlist/            #   歌单存储(智能 / 自定义)、分组与歌手页曲序
│       │   │   ├── repository/          #   设置仓库
│       │   │   └── settings/            #   设置 DataStore、播放与播放页排版偏好、系统应用语言镜像
│       │   ├── floatingwindow/          # 迷你播放器悬浮窗管理与控制器
│       │   │   └── miniplayer/          #   迷你播放器浮层 / 紧凑条 / 展开式播放列表
│       │   ├── localization/            # 应用内多语言管理
│       │   ├── log/                     # CrashLogManager
│       │   ├── navigation/              # 分层覆盖层根容器(AppRoot / AppDestination)
│       │   ├── permission/              # 权限检查、系统授权页往返与授权后回到前台
│       │   ├── report/                  # 设备音频报告(为分享生成的一次性文件)
│       │   ├── screens/                 # 页面(首页 / 设置 / 频谱 / 元数据)
│       │   │   ├── home/                #   首页播放器 + 启动期授权串行 + 歌单(含歌手页) + 在线搜索
│       │   │   │   ├── compact/         #     竖屏组装器(compact/player:竖屏播放器)
│       │   │   │   ├── expanded/        #     横屏组装器(expanded/player:横屏播放器)
│       │   │   │   └── component/       #     analysis / audioinfo / bar / dialog / panel / permission / player / playlist(含 playlist/expanded)/ queue / search / shell / swipe
│       │   │   ├── settings/            #   设置(页内层级: 外观语言 / 播放 / 歌词排版 / 代理音源 / 存储 / 关于)
│       │   │   │   ├── assembly/        #     组装器
│       │   │   │   ├── component/       #     appearance / cache / dialog / entry / info / playback / proxy
│       │   │   │   └── level/           #     页内层级(typography / storage)
│       │   │   ├── spectrum/            #   频谱分析页(assembly / component)
│       │   │   └── metadata/            #   元数据编辑页(assembly / component)
│       │   ├── service/                 # MediaSessionService 播放引擎
│       │   ├── theme/                   # Material 3 配色与字体
│       │   ├── ui/                      # 全局共享 UI:封面渐隐 / 过渡 / 预取 / 流动帧存储,对话框与选择器骨架,播放器与分区部件,图标
│       │   ├── update/                  # 检查更新、应用内更新与 APK 校验
│       │   ├── utils/                   # 通用工具
│       │   ├── windowsize/              # 窗口尺寸类与横屏形态判定
│       │   ├── App.kt                   # Application 入口(持有单例与组合局部)
│       │   ├── AppContainer.kt          # 手动装配的共享单例容器
│       │   ├── AppContent.kt            # 根可组合项(导航宿主与全局弹窗)
│       │   ├── MainActivity.kt          # 唯一 Activity(系统栏、外部意图、应用语言)
│       │   └── MainViewModel.kt         # Activity 专属 ViewModel(含 AppUiState)
│       ├── cpp/                         # 原生层:USB 独占的 usbfs 等时传输(JNI 桥 + 等时流)
│       └── res/                         # 资源(values / values-en)
├── baselineprofile/                     # 基准配置与启动配置源集
├── gradle/
│   ├── libs.versions.toml               # 版本目录(依赖管理)
│   └── wrapper/
├── docs/                                # 代理音源规范、界面截图与设计稿
├── LICENSE
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

自定义代理音源的接口规范见 [忆潮代理音源规范](docs/忆潮代理音源规范.md)。
APK 体积、对齐与签名的体检工具改用[模板仓库](https://github.com/Evilgodxu/android-template)发布的那一份，本仓库不再自带。

## 音频信息面板

上滑播放/暂停按钮即可呼出当前播放链路的只读面板。每一行都是链路自己上报的值，而不是文件头声称的值：现役解码器（平台编解码器为 `c2.android.flac.decoder`，进程内为 `echotide.flac.decoder`）、源流、交给音频接收器的 PCM 流、实际写出的流、共享或独占的输出模式、播放与就绪状态，以及断在文件、解码、输出还是设备。尚未上报的项显示 `—`。

## 权限

| 权限 | 用途 |
| --- | --- |
| 悬浮窗 | 后台播放时的迷你播放器，及其展开的播放列表 |
| 全部文件访问 | 写回音频文件标签、导出封面 |
| 音乐访问(`READ_MEDIA_AUDIO`) | 读取设备曲库并播放 |
| 图片(`READ_MEDIA_IMAGES`、`READ_MEDIA_VISUAL_USER_SELECTED`) | 内嵌封面与本地封面候选；Android 14「选中的照片」部分授权同样视为已授权 |
| 前台服务(`mediaPlayback`、`FOREGROUND_SERVICE_MEDIA_PLAYBACK`) | 后台播放 + 通知栏 / 锁屏控制，并让进程在熄屏与退到后台时仍处于可感知级别 |
| 通知(`POST_NOTIFICATIONS`) | 版本更新下载完成通知(Android 13+) |
| 网络(`INTERNET`、`ACCESS_NETWORK_STATE`) | 在线搜索、歌词与封面获取、检查更新 |
| 音频设置(`MODIFY_AUDIO_SETTINGS`) | 播放引擎的音频配置与设备路由 |
| 唤醒锁(`WAKE_LOCK`) | 熄屏后维持播放引擎运行 |
| 安装应用(`REQUEST_INSTALL_PACKAGES`) | 应用内更新时拉起系统安装器 |
| 修改系统设置(`WRITE_SETTINGS`) | 将曲目设为默认来电铃声 / 闹钟铃声 |

启动链按「音乐访问 → 通知 → 全部文件访问」推进，每项每轮最多询问一次，拒绝后同一轮不再追问，下次启动重新走一遍。全部文件访问排在末段——它只影响写回标签与封面，不该挡在能听歌之前；用户当场拒绝后，长按菜单里的重命名、改歌词、换封面、删除，以及打开元数据编辑页时，都会就地再申请一次。其余权限都在用得到它的那一刻申请：图片在元数据编辑页与选择本地封面时，修改系统设置在设为默认铃声时。系统授权页与应用在同一任务内打开，返回即回到应用；用户在授权页拨开开关后不会自己回返，应用监测到授权后把界面带回前台。Android 14 的「选中的照片」部分授权与完整图片权限同等看待——查询仍能返回用户已选中的图片，足以挑选封面。

## 后台播放与调度

播放只在界面上退到后台，播放线程不跟着退。三条线程有毫秒级截止期，一律提到音频档（nice -19）：media3 的播放线程、USB 独占的等时送流线程，以及音频轨的异步释放。Android 的调度组按线程记，进程一旦被判成后台，线程会被挪进只许小核的组，此时 nice 再低也只在小核里排队，因此提级在前后台一视同仁，不按界面可见性开关；界面那条线程是显示档，本来就比音频低，不会被挤掉。

前台服务是这一档的前提：进程失去可感知身份，系统会把所有线程一起降下去。故在两处会撤掉前台的时机上不执行 media3 的默认行为——会话暂时没有时间线时保留已有通知与前台状态，后台起播（媒体键、蓝牙键、车机、耳机插拔、外部 Intent）时若正在播放则不暂停。服务仍按「没有在播、也没在缓冲」停止。

熄屏与在线播放所需的唤醒锁由播放器自持（`WAKE_MODE_NETWORK`），网络流与本地文件同时受益。

## 快速开始

### 环境要求

- JDK 21
- Android Studio（建议最新稳定版）
- 包含 API 37(`compileSdk`)的 Android SDK

### 构建

```bash
git clone https://github.com/Evilgodxu/EchoTide-Music.git
cd EchoTide-Music

# 调试包
./gradlew assembleDebug

# 发布包（需先配置签名，见下文）
./gradlew assembleRelease
```

APK 输出为 `app/build/outputs/apk/` 下的 `EchoTideMusic-<版本号>-arm64-v8a.apk`，仅构建 `arm64-v8a` ABI。

### 发布签名

Release 构建从项目根目录的 `local.properties` 读取签名凭据：

```properties
KEYSTORE_PASSWORD=你的签名库密码
KEY_ALIAS=你的签名别名
KEY_PASSWORD=你的别名密码
```

签名库文件默认位于项目根目录 `jh.keystore`（如需调整请修改 `app/build.gradle.kts` 中的 `storeFile`）。两个文件均已被 git 忽略，请勿提交。

## 免责声明

忆潮音乐是一款面向本地曲库的播放器。内置的在线能力仅覆盖公开的歌曲搜索、封面获取、歌词获取与试听播放；
代理音源仅用于声明个人网络接口配置，不提供基于运行时的破解服务。

## 致谢

- Opus 解码（SILK / CELT）按 RFC 6716 移植，系数表与重采样取自 [libopus](https://opus-codec.org)（Xiph.Org / Skype，BSD-3-Clause）
- 网易云音乐搜索服务曾参考 [Qplayer](https://github.com/TIMER-err/qplayer)
- 列表拖拽排序参考 [Reorderable](https://github.com/Calvin-LL/Reorderable) 等价实现，未采用依赖方式
- 基于 [musicdl](https://github.com/CharlesPikachu/musicdl) 实现网易云音乐、酷狗、酷我、QQ 的 Kotlin 原生搜索服务
- 应用图标由小红书作者「新建文件夹001」（[小红书主页](https://xhslink.cn/o/1dZk6ujEe8N)，ID 5282478962）设计，已获授权使用

## License

[AGPL-3.0](LICENSE) © 2026 Evilgodxu
