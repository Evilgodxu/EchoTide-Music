# JSON 声明式第三方 UI 插件方案

> 调研对象：`Tmp/MonariaUI`（`https://github.com/AconHol/MonariaUI`）
> 拉取版本：`v0.28.8`，提交 `63749acbd2199106279906d359654f6db43539b5`（2026-12-27）
> 本版按已确认边界重写：插件**完全不内置进 APK**；采用专用包格式（内嵌 JSON、字体、图片与许可文件）；第三方 UI **只重新定义界面，不改变忆潮既有功能**，并与官方页面实现解耦。

## 1. 需求边界：什么是“高度自定义但完全切割”

### 1.1 一句话定义

第三方 UI 插件是**独立的界面描述与界面状态机**，通过一份版本化的“宿主能力契约”读取忆潮已有的状态、调用忆潮已有的动作；它决定界面长什么样、分几个页、怎么跳转、什么放在首页什么收进弹层，但**不能创造忆潮原本没有的业务功能**。

### 1.2 插件可以自由决定的（UI 层）

- 主舞台整体外观：色板、字体与字体回退链、字号字重、间距、边框、圆角、纸纹/材质、动效曲线。
- 根导航结构：标签数量与文案、标签顺序、默认落地页、用底栏/顶栏/侧栏/抽屉/迷你播放条还是纯手势切换页面。不受官方 `HomePage` 三页顺序约束，也不受 Monaria 的“发现 / 搜索 / 我的”约束。
- 页面组合方式：例如把播放器做成默认主页、把歌单列表放在侧滑页、把当前队列做成底部弹层、把歌单详情和搜索做成栈式页面；页面内把现有状态（当前曲、列表、歌词、播放状态）任意排版。
- 局部 UI 状态：当前展开哪块面板、文本框草稿、模板参数、页内局部选中标签、弹层显隐、插件内部路由栈与滚动位置。这些只属于界面交互态。
- 路由切换、元素替换、按压反馈、封面切换的视觉效果参数。

### 1.3 插件绝对不能做的（业务与平台边界）

- 不能自带或执行 Kotlin/DEX/JS/Lua/Shell/AGSL 代码，不能加载类、反射调用宿主内部方法。
- 不能自己发网络请求、读写任意文件、读取账号 Cookie/凭证、跳转任意 URI、打开 WebView。外部包里的位图和字体只能作为包内静态资源被引用。
- 不能新增账号登录、同步歌单、在线推荐歌单广场、远程歌单详情拉取、评论、FM、听歌识曲、网盘等忆潮当前没有的能力。
- 不能改变既有功能语义：例如 `player.seekFraction` 最终仍调宿主的进度跳转逻辑；`playlist.create` 仍调 `PlaylistStore` 的原子写入与同名拒绝规则；`search.submit` 仍走现有在线搜索流程和音质选择/本地命中逻辑。JSON 不能把“删除歌单”映射成清空本地文件，也不能绕过播放来源切换的队列规则。
- 不能替换官方设置页的持久化规则。是否允许插件跳转到官方独立功能页（设置、频谱分析、元数据编辑）由宿主白名单动作开放；这些页面仍是官方独立页，不嵌进插件布局树。

### 1.4 “切割”的准确技术含义：UI 完全独立，运行同进程、数据走窄桥接

**完全不复用官方 UI 页面/面板 Composable**：

插件分支激活时，**不挂载** `CompactAssembly`、`ExpandedAssembly`、`HomeShell`、`HomePanels`、`PortraitPlayerHost`、`LandscapePlayerHost`、`PlaylistPanelHost`、`OnlineSearchPanelHost`、`PlaylistSheet` 等官方可见 UI。屏幕上的每个像素都由插件的 JSON 渲染树（及渲染器的基础节点/原生材质组件）画出来。官方 UI 改布局、改颜色、改 Pager，不会牵连第三方插件。

**只共享底层业务状态与动作，不走跨进程 IPC**：

- 播放引擎、播放服务、媒体会话、通知栏、后台播放、`MusicPlaybackState`、数据仓库与 DataStore 仍然只有宿主这一份。插件和官方 UI 切换时播放现场不中断。
- 不把宿主做成跨进程插件 IPC：跨进程会带来 AIDL 接口膨胀、封面/歌词大数据传输、双向状态延迟与进程生命周期问题，对“换一套界面”没有收益。
- 真正的隔离边界是**代码依赖边界与能力接口**：
  - 插件侧只依赖纯模型 + `UiHostBridge` 接口（状态切片 `Flow` + 白名单命令方法 + 能力版本）。
  - 宿主桥接实现放在 `feature:home`（和少量 `app` 回调），是唯一把 `MusicPlaybackState`、`PlaylistStore`、`OnlineSearchSource` 等翻译成契约的地方。
  - 宿主内部重构时只要 `UiHostBridge` v1 的行为契约不变，外部插件包无需修改。
- **始终留在宿主外层、不归插件改写的系统级逻辑**：启动权限链与权限复检、播放服务与解码引擎、播放通知/媒体会话、应用退出控制、全局应用内更新弹窗、外部音频分享导入进度弹窗。它们要么无形，要么属于全局宿主层，插件无法通过 JSON 关掉或篡改。

## 2. 仓库能力核实：忆潮到底有没有“歌单”？

结论：**支持“本地歌单管理”，不支持“在线歌单广场/网络歌单详情/账号歌单”**。官方第三个页面就叫歌单页，但不是网易云式的在线歌单页。

### 2.1 官方三个并列主页面的准确身份

`feature/home/.../component/panel/HomePage.kt`：

```text
HomePage.SEARCH    右滑呼出的在线搜索页
HomePage.PLAYER    播放器页（首页默认落点）
HomePage.PLAYLIST  左滑呼出的歌单页：智能歌单与自定义歌单
```

代码里没有任何登录/账号页（`feature:home` 未检索到 Login/Auth 流程）。在线音乐搜索通过现有搜索源与自定义代理音源完成，不等于拥有平台账号体系。

### 2.2 本地歌单能力清单（代码里已经存在）

| 类别 | 具体能力 | 代码依据 |
| --- | --- | --- |
| 自定义歌单模型 | `Playlist(id, name, trackIds, createdAt)` | `core/model/.../Playlist.kt` |
| 自定义歌单增删改 | 新建 `create`、重命名 `rename`、删除 `delete`（同名/空名拒绝） | `PlaylistStore.kt`、`PlaybackPlaylistPanelSource.kt`、`PlaylistPanelViewModel.kt` |
| 歌单内曲目管理 | 从本地曲库弹窗选歌加入 `addTracks`（带 `libraryTracks` / `existingTrackIds` 选择器状态）、移除单首 `removeTrack`、拖动排序 `reorder`/`setTrackOrder` | `PlaylistTracksViewModel.kt`（`onAddSongsClick` / `onPickerConfirm` / `onRemoveConfirm` / `onReorder`）、`PlaybackPlaylistTracksSource.kt` |
| 智能歌单 | `SmartPlaylistType { RECENT, FAVORITE, ALBUM, ARTIST }`：常听（近 3 天播放 ≥2 次）、收藏、专辑、歌手 | `core/model/Playlist.kt`、`RecentPlayedStore.kt`、`PlaybackPlaylistPanelSource.kt` |
| 专辑/歌手分组下钻 | `PlaylistGroup(key, name, trackIds)`，如 `album:<id>`、`artist:<name>` | `PlaylistGrouping.kt`（`albumGroups` / `artistGroups`） |
| 统一来源标识与解析 | `PlaylistSource(key, name)`；来源 key 有 `smart:RECENT`、`smart:FAVORITE`、`custom:<id>`、`album:<id>`、`artist:<name>` | `PlaylistSource.kt`、`resolveSourceTracks()` / `resolveTracks()` |
| 队列与来源联动 | 从指定来源和起始曲播放 `switchToPlaylistQueue` / `switchPlaylistSource`、查看/关注来源 `viewPlaylist` / `followPlaybackQueue` | `PlaybackPlaylistTracksSource.play`、`PlaybackPlaylistSheetSource` |
| 单曲加入歌单 / 插队 / 收藏 | “添加到歌单”对话框状态与增删切换、下一首播放 `playNext`、收藏 `toggleFavorite` | `PlaybackTrackPlaylistSource.kt`、`TrackPlaylistDialogHost.kt` |

**因此**：第三方插件完全可以把第 3 页重画成 Monaria 纸面风格的“歌单/曲库”页面，包含智能歌单、自建歌单、下钻曲目列表、加歌选择器、重命名/删除确认、歌曲菜单“加入歌单”，而且底层行为与官方歌单页完全一致。

### 2.3 不支持的歌单能力（插件也不能伪造）

- 在线推荐歌单、歌单广场、按网易云/QQ 歌单 ID 拉取在线歌单详情、收藏网络歌单。
- 用户登录后同步远端歌单、扫码登录页、平台 VIP 账号状态页。
- 所以 Monaria 原版的“发现”里“每日推荐 / 私人 FM / 推荐歌单 / 雷达歌单”和“我的”里依赖登录态的入口，**不能按原内容复刻**。

## 3. 插件复刻范围：明确取舍

### 3.1 能“全做”的部分：视觉体系与交互形式

默认主题 A 的**皮肤与交互外观**可以完整实现，不把它降级成换个背景色：

- 色板：`bg #ECEBE6`、`fg #191919`、`mu #6E6D68`、`mu2 #A5A39D`、`ln #C4C2BB`、`fa #DCDAD3`。
- 宋体排版（插件包内嵌字体，支持多字重回退链）、报纸页眉双线、`01 / 02` 编号栏目头、细虚线行分隔、方角实心播放键、文字底栏 + 选中下划线。
- 封面细边框与纸色材质、小书签/心形标记、歌词锚点定位与逐字墨色渗入、翻译行。
- 手机竖屏骨架、宽屏/平板左导航 + 中内容 + 右常驻播放面板骨架、墨线扫屏换页、按压淡墨反馈。

像素级极端物理仿真（3D 沙盘、多趟 Newton 引力柔边、整屏 TrueScreen 抖动、GLES 离屏重定向）不做首版目标：首版由独立编写的轻量纸纹/显影/扫屏预设达到同一视觉语言，且不复制 Monaria 的 Kotlin/AGSL 源码。这样宿主 APK 里**不含 Monaria 的代码、字体、图片或许可证文件**。

### 3.2 不做 Monaria 原版“发现 / 我的”内容，改为忆潮能力的 A 风格重排

“发现 / 我的”这两个名字本身谁都能画，但里面的内容只能来自忆潮已有数据。强行照抄原版栏目只会得到空壳或点不动的假入口，违背“只重定义界面、不改变既有功能”。

首个 `monaria.paper` 插件包建议采用如下**外部插件自定义路由图**（这是插件作者用 JSON 声明的，不是引擎写死的限制）：

| 插件内部路由 | 视觉来源 | 绑定的忆潮真实能力 |
| --- | --- | --- |
| `player`（默认落地根页） | 参考主题 `PlayerPage`：自绘报纸状态栏、顶部“正在播放/来源”、大封面、23sp 宋体歌名 + 歌手·专辑 + 心形、细线进度条与音质标签、五键控制、两行当前歌词、底部快捷动作 | 当前播放状态、封面、进度/seek、播放模式、上下首、收藏、当前歌词、定时、音频信息入口、频谱入口、队列 sheet |
| `search`（根页或侧滑页，由 JSON 决定） | 报纸双线大页眉 + 方形搜索框 + 编号历史/结果列表 + `TrackRow` | 现有在线搜索（`OnlineSearchSource` / `OnlineSearchViewModel`）：关键词、平台选择、历史、结果、分页、本地命中或音质选择 |
| `library`（歌单/曲库根页） | 参考主题报纸 masthead + 编号栏目（如 `01 智能歌单`、`02 我的歌单`） | 四个智能歌单（常听/收藏/专辑/歌手计数）、自建歌单列表与首曲封面、新建歌单入口、本地曲库总数/扫描状态 |
| `sourceTracks(sourceKey, title)`（栈内下钻页） | 参考主题 `PageHeader` + 播放全部行 + `TrackRow` 列表 | 按 `PlaylistSource.key` 解析的来源曲目（智能/自建/专辑/歌手）；播放全部/点曲起播、收藏、加入歌曲选择器（自建歌单时）、移除、排序、删除/重命名入口 |
| `lyrics`（叠在播放页上的栈内页） | 参考主题 `LyricsA`：左对齐大字、26% 锚点、逐字渗入、远句淡墨分级、翻译 | 现有歌词行/逐字时间、歌词偏移位置读取、点行 seek、拖动浏览后回跟（纯浏览行为属于 UI 状态） |
| 命名 sheet（弹层，不是根路由） | Monaria 纸面底部抽屉：圆角 0、顶部纸线、无拉伸 | 播放队列（切来源/点曲/移除/插队）、歌曲菜单（收藏/下一首播放/加入自建歌单/元数据编辑）、定时选项、音质选择 |

这样呈现出来的气质与参考主题保持一致，但用户用到的每一步都是忆潮本来就有的功能。JSON 作者以后想做 2 个标签、4 个标签，或者完全不要标签栏改用报纸栏目导航，协议都支持。

## 4. 专用插件包格式：`.etui`（EchoTide UI Package）

### 4.1 为什么不用裸 JSON，也不用普通 `.zip` 后缀

- 单 JSON 装不下多页面文件、字体文件、图片和许可文本。
- 普通 `.zip` 后缀容易与系统压缩包混淆；标准 ZIP 的目录/重名/Zip Slip/symlink 边界需要额外小心。
- 自定义二进制容器 `.etui` 用 JDK 自带 `DataInputStream` / `DataOutputStream` 和 `InflaterInputStream` / `DeflaterOutputStream` 就能读写，**零第三方压缩库**，格式紧凑、流式校验直接、扩展名唯一。

### 4.2 物理格式（全部大端字节序）

```text
+-------------------- 固定头（24 字节） --------------------+
| magic[4]        = "ETUI"                                  |
| formatVersion   : uint16  = 1                             |
| flags           : uint16  = 0（保留，非 0 拒绝）          |
| manifestLength  : uint32  = manifest.json UTF-8 字节数    |
| entryCount      : uint32  （≤ 128）                       |
| totalPlainBytes : uint64  = 所有记录解压后字节总和（预算）|
+-------------------- manifest JSON ------------------------+
| UTF-8 JSON（长度恰为 manifestLength）                     |
| 含元信息、schemaVersion、minEngineVersion、tokens、fonts、|
| routes、pageFiles、assetRefs、licenses 等                 |
+-------------------- N 个顺序记录（N = entryCount） -------+
| pathLen        : uint16 + UTF-8 相对路径字节              |
| kind           : uint8 （1=JSON, 2=字体, 3=图片, 4=文本文档|
|                          仅限许可证/说明）                |
| compression    : uint8 （0=原样, 1=DEFLATE/zlib）         |
| plainLength    : uint64                                   |
| storedLength   : uint64                                   |
| plainSha256    : 32 字节（解压后内容的 SHA-256）          |
| storedBytes    : 恰为 storedLength 字节                   |
+-------------------- 包尾（32 字节） ----------------------+
| fileSha256     : 32 字节（从第 0 字节到包尾前全部字节哈希）|
+-----------------------------------------------------------+
```

采用“固定头 + manifest + 顺序记录流”而不是目录偏移表，有两个好处：
- 没有偏移量回填循环依赖，生成器写一遍流即可；读取器顺序流式读取，遇到超大 `storedLength` / `plainLength` 声明立即拒绝，不先分配大数组。
- 解压时同时统计真实输出字节数与 SHA-256：必须等于声明的 `plainLength` 与 `plainSha256`，且流结束时不能提前截断或多出字节。

包内逻辑示例：

```text
manifest JSON 内 pageFiles = { "player": "pages/player.json", ... }
  -> pages/player.json
  -> pages/search.json
  -> pages/library.json
  -> pages/source_tracks.json
  -> pages/lyrics.json
  -> pages/sheets.json（或拆 sheets/queue.json 等多个文件）
  -> fonts/noto_serif_sc_regular.ttf
  -> fonts/noto_serif_sc_semibold.ttf
  -> fonts/fallback_symbols.ttf（可选）
  -> assets/paper_cover_placeholder.webp（可选）
  -> licenses/GPL-3.0.txt、licenses/OFL-NotoSerifSC.txt（若包内用对应代码衍生或字体）
  -> NOTICE.md
```

manifest 中集中声明资源清单与每个文件的用途，`entry` 记录里的路径必须与 manifest 引用完全一致（不允许出现未被引用或扩展名不明的多余条目）。加载器合并 `pageFiles`（和可选 `componentFiles`）后得到单一内存 `UiPluginDocument`。

### 4.3 包预算与静态安全规则

默认值在代码常量里集中管理：

- `.etui` 文件 ≤ **64 MiB**；所有记录 `plainLength` 声明总和与实测解压总和 ≤ **128 MiB**（足以容纳完整 Noto Serif SC 及回退字体）。
- `manifestLength` ≤ 2 MiB；单页 JSON ≤ 2 MiB；全部 JSON 合计 ≤ 16 MiB；`entryCount` ≤ 128。
- 单个字体文件 ≤ 48 MiB，字体文件数 ≤ 16，字体解压后总字节 ≤ 96 MiB。字体格式只允许 TrueType/OpenType（`.ttf` / `.otf`），导入时用 `Typeface.Builder(File)` 试解析验证，拒绝损坏或伪装成字体的文件。
- 位图资产单张 ≤ 4 MiB、尺寸 ≤ 2048×2048，解码后像素数也有硬上限（防图片炸弹），格式只限 PNG/WebP（用 `BitmapFactory` 边界解码 `inJustDecodeBounds` 先验尺寸再读像素）。
- 路径校验：仅允许 `[A-Za-z0-9._/-]`，拒绝以 `/` 开头、盘符、反斜杠、`..` 段、空段、重复路径或大小写折叠后冲突。
- **可执行内容零容忍**：只允许 `kind` 对应的扩展名（`.json`、`.ttf`/`.otf`、`.png`/`.webp`、`.txt`/`.md` 许可证说明）；若包中出现 `.dex`、`.apk`、`.so`、`.jar`、`.js`、`.lua`、`.sh` 等任何可执行/脚本文件，直接整包拒收。`.etui` 下载链接也只走受限 HTTPS 下载器。
- 解包与文件发布：先写 `filesDir/ui_plugins/staging/<uuid>/`，全部记录哈希、字体可解析性、JSON schema 与静态校验通过后计算整包 SHA-256，原子发布到 `filesDir/ui_plugins/packages/<packageSha256>/`。同内容重复导入直接复用目录；元数据一次 DataStore 提交完成更新。
- 打包工具：纯 Python 标准库脚本（`struct` / `zlib` / `hashlib`），不需要任何 pip 包。放在插件源码目录旁用于制作外置包；**打包脚本和 `monaria.paper` 产物都不放进 `app` 的 sourceSet / assets / res**。

### 4.4 许可文件的归属（回应“内置会不会引入第三方许可”）

是的，如果把第三方主题、字体或图片直接塞进 APK，就要随 APK 履行对应许可证义务。因此按现在的决定：

- **宿主 APK 只包含我们独立编写的 JSON 协议、渲染器、原生材质预设与能力桥接代码**，不含 Monaria 插件包、字体、截图、图标资源或 GPL 许可文件。
- 字体、`Monaria` 主题布局 JSON、来源声明与字体 OFL/GPL 许可文本**全部装在 `.etui` 包里**，由用户在设置页主动从外部导入（或链接下载 `.etui`）。
- `.etui` manifest 声明 `licenses` 与 `notice` 字段，安装时校验声明的许可文件在包内真实存在，官方设置页的插件详情弹窗直接读取包内文本展示。第三方包作者对自己分发包的字体/素材许可负责，宿主只负责不篡改、随包保存和展示。
- 宿主的原生材质预设**从设计规范独立实现**，不复制粘贴 Monaria 的 Kotlin/AGSL 代码；这样宿主代码与 Monaria 的 GPL 源码保持干净边界。Monaria 插件包本身的 JSON/字体许可和版权标注随包保留。

### 4.5 字体声明与多字体回退链（补足 JSON 字体协议）

之前字体只映射单一文件，确实不够完善。字体在协议中升级为“字体族 token”：

```json
"fonts": {
  "serif": {
    "fallbackSystem": "serif",
    "faces": [
      { "weight": 400, "style": "normal", "asset": "fonts/noto_serif_sc_regular.ttf" },
      { "weight": 600, "style": "normal", "asset": "fonts/noto_serif_sc_semibold.ttf" },
      { "weight": 700, "style": "normal", "asset": "fonts/noto_serif_sc_bold.ttf" },
      { "fallbackToken": "symbols" }
    ]
  },
  "symbols": {
    "fallbackSystem": "sansSerif",
    "faces": [
      { "weight": 400, "style": "normal", "asset": "fonts/fallback_symbols.ttf" }
    ]
  }
}
```

- `faces` 是**有序的字体回退列表**：每个元素可以是包内字体 asset（指定 `weight`/`style`），也可以是另一个字体 token 引用（`fallbackToken`），构建 Compose `FontFamily` 多 `Font` 列表回退；最后接 `fallbackSystem`（`serif`/`sansSerif`/`monospace`）处理生僻字。韩文/ emoji 若作者需要完全统一墨色，也可再附加 Noto Emoji/Symbol 字体进包，不强制塞进基础包。
- 制作高还原包时建议离线把可变 Noto Serif SC **实例化并子集化成静态字重（如 400 / 600 / 700）**，比塞一个超大可变 TTF 更小、权重映射更稳，避免部分 Android 12 设备对可变字体 axis 支持不一致。打包工序在外部构建 `.etui` 时完成，运行时直接读取已落盘的 `.ttf`，不做解压字体包或 XZ 解压。
- 字体文件在导入阶段已写入不可变包目录；激活插件前在 IO/Default 线程预热 `Typeface`/`FontFamily` 并按 `packageSha256 + fontToken` 放入 LRU 缓存（最多缓存当前包及上一个包的字体族，淘汰即释放引用）。渲染组合期间**零文件 IO、零字体解析**。
- 若包内字体缺失/损坏但声明了 `fallbackSystem`，可在导入时报错（严格默认）；只有显式声明 `"allowSystemFallbackOnError": true` 时才允许降级并记录警告。

## 5. 版本化宿主能力契约（UI 与功能之间的唯一通道）

契约接口放在 `core:ui` 的 `core.ui.plugin` 包中（纯 Kotlin 接口 + `Flow`/挂起函数，不含 Android `Context`），状态与条目模型是 `core:model.uiplugin` 里的纯数据类。`feature:home` 的桥接类实现该接口。

### 5.1 契约组成

```kotlin
interface UiHostBridge {
    val contractVersion: Int              // 首版 = 1
    val capabilities: Set<UiCapability>   // 宿主当前真实开放的能力集合

    // 细粒度状态切片（均按各自业务粒度 distinctUntilChanged）
    val playerMeta: StateFlow<PlayerMetaSnapshot>
    val playerFlags: StateFlow<PlayerFlagsSnapshot>
    val lyricsMeta: StateFlow<LyricsMetaSnapshot>
    val library: StateFlow<LibrarySnapshot>
    val playlists: StateFlow<PlaylistsOverviewSnapshot>
    val queue: StateFlow<QueueSnapshot>
    val search: StateFlow<SearchSnapshot>
    val timer: StateFlow<TimerSnapshot>
    val device: StateFlow<DeviceSnapshot>

    // 按当前路由或动作上下文选择的曲目列表（对应一个 PlaylistSource.key / queue）
    fun observeSourceTracks(sourceKey: String): Flow<SourceTracksSnapshot>
    fun observeTrackPicker(sourcePlaylistId: Long?): Flow<TrackPickerSnapshot>

    // 播放位置/歌词位置只在叶子绘制阶段普通函数采样，不放进整页 StateFlow
    fun livePositionMs(): Long
    fun lyricPositionMs(): Long

    // 白名单命令：全部映射到既有业务方法，无通用“执行任意操作”入口
    suspend fun execute(command: UiHostCommand): UiCommandResult

    // 跨边界打开宿主独立页面（官方实现外观，不嵌入插件）
    val navigationEvents: SharedFlow<UiHostNavigationEvent>
}
```

> 实现注记：为遵循 `core:ui` 的纯 UI 职责，接口里也可把 `StateFlow` 抽象成简单的只读 `UiObservableValue`/`Flow`；`core:ui` 已有 Kotlin 协程与 lifecycle compose 依赖，使用 `Flow` 无新增依赖。`PlaylistSource` key 在桥接内部做白名单解析与有效性验证（`smart:RECENT`、`smart:FAVORITE`、`custom:<存在的id>`、`album:<id>`、`artist:<name>`），并支持官方队列来源 key，非法 key 返回空快照而非抛错。

### 5.2 开放的能力域（只列忆潮已有的）

| 能力 ID | 读取内容（契约纯快照） | 允许命令（宿主既有实现） |
| --- | --- | --- |
| `playback.basic` | 当前曲 id/标题/歌手/专辑/时长、isPlaying、isBuffering、playMode、formatLabel、可 seek 时长、错误信息 | toggle / play / pause / next / previous / seekFraction / seekToMs（内部自动换算播放器坐标）/ cyclePlayMode / setPlayMode |
| `playback.queue` | 当前播放队列、展示来源、来源标题、是否跟随队列、当前索引、下一首插队列表 | `playFromSource(sourceKey, trackId/index)`、切到队列/来源、移除队列项、加入/取消插队、清空插队 |
| `playback.favorite` | 收藏 id 集合或按曲目投影 `isFavorite` | `toggleFavorite(trackId)`（宿主既有方法） |
| `library.local` | `libraryTracks` 的轻量行投影（id/title/artist/album/duration/isFavorite）、曲库扫描中标识、专辑/歌手分组列表与计数 | 从本地列表起播、点歌手/专辑进对应已有来源曲目；`refreshLibrary`（触发宿主既有 `PlaylistRefresher` 流程） |
| `playlist.smart` | 4 类智能歌单计数、专辑/歌手分组列表 | 打开来源（下钻只是插件 UI 路由，读取 `resolveSourceTracks` 结果）、按来源起播 |
| `playlist.custom` | 自建歌单列表、trackCount、首曲封面 trackId | 新建、重命名、删除、从曲库添加（picker 状态读写）、移除单首、重排曲目、切到该来源播放 |
| `search.online` | query、sourceKey、可用搜索源列表、results、history、isSearching、hasMore、qualityDialog 状态 | setQuery / submit / setSource / historyClick / historyRemove / historyClear / loadMore / resultClick（沿用本地命中与音质选择判断）/ qualitySelect / qualityDismiss |
| `lyrics.sync` | 歌词加载/失败标识、行数据（`LyricLine` 含 `words`/`translation`）、歌词偏移设置可用性 | 点行按歌词绝对时间 seek、微调偏移（若绑定微调按钮，复用 `adjustLyricsOffset`） |
| `timer.sleep` | 是否有定时、剩余时间文本/秒数 | 设置指定分钟（复用宿主 5–999 分钟边界规则）、停止定时 |
| `audio.settings` | 音频信息面板开关状态及播放设置快照 | 打开/关闭宿主音频信息面板（或直接开放现有几个开关命令：USB 独占、音量增益、扫描视频、滑动手势切歌、定时对话框） |
| `host.overlays` | 是否有当前曲目等标量 | 打开官方设置、按 trackId 打开官方频谱分析、打开官方元数据编辑（三者都是 `AppRoot` 已有的独立覆盖页） |

**刻意不开放的能力**：
- 登录/登出/扫码/账号 Cookie；在线推荐歌单列表、在线歌单详情、FM、评论、下载、网盘。
- 任意 URL 下载/请求、任意本地路径读取、任意 `Intent` 或浏览器 URL。
- 直接读写 `PlaylistStore` 原始文件或绕过 `MusicPlaybackState` 的队列/过滤规则改私有字段。

### 5.3 能力条件与插件降级

- 插件 manifest 声明 `requires: ["playback.basic", "library.local"]` 和可选 `optionalCapabilities`。
- 当宿主 `contractVersion` 过低，或缺少 `requires` 里的能力时，导入阶段给出明确提示并拒绝启用（或只允许预览静态骨架）。
- 表达式提供只读 `capabilities.has('playlist.custom')` 布尔判断（编译期语法糖或函数），插件可写：

```json
{ "type": "If", "condition": "${capabilities.has('playlist.custom')}", "then": { "...": "..." } }
```

这样即便未来某精简宿主环境关闭了自定义歌单写入，插件也只隐藏“新建歌单”入口，而不是露出一个报错按钮。

## 6. 完全解耦的插件路由与 JSON 协议

### 6.1 插件路由不受官方页面数量限制

插件协议里**没有 `HomePage` 枚举**。路由是 JSON 的字符串键，参数是有限标量 map（只准 String/Number/Boolean/null，如 `sourceKey`、`title`、`trackId`）。

```json
{
  "startRoute": "player",
  "rootRoutes": ["player", "search", "library"],
  "routes": {
    "player": { "layout": "pages/player.json" },
    "search": { "layout": "pages/search.json" },
    "library": { "layout": "pages/library.json" },
    "sourceTracks": { "layout": "pages/source_tracks.json" },
    "lyrics": { "layout": "pages/lyrics.json" }
  }
}
```

> 在外置合并后的 `UiPluginDocument` 中，`layout` 已由包加载器解析为内联 AST；这里只是文件组织示意，落盘的 JSON 结构不嵌字符串文件名当组件。

宿主只维护一个通用栈模型 `PluginNavState(roots, stack, activeSheet, sheetParams)`：
- `nav.tab(route, params)`：切根标签——清空下钻栈并跳到指定根路由（任何根路由名都可以，不硬编码 3 个）。
- `nav.open(route, params)`：压入下钻页；若目标已存在于栈中，按协议策略移到最后（与 Monaria `Nav.go` 类似，防无限叠同页）。
- `nav.replace(route, params)`：替换栈顶（如从歌词页切回播放页可配置行为）。
- `nav.back`：先关 `activeSheet`，再弹栈；如果栈已空但当前根路由不是配置的 `startRoute` 且策略 `backToStartRoute = true`，切回 `startRoute`；其余情况 `BackHandler(enabled = false)`，交还 `AppRoot` 的双击返回退出逻辑。
- 路由栈深度上限（如 32），达到上限时 `nav.open` 替换栈顶，防止死循环点按撑爆内存。

页面状态保留：宿主用 `SaveableStateHolder` / 按 route key 的滚动状态表保留仍在栈内页面的滚动位置与输入草稿，路由弹栈出栈时清理，与 Monaria 的 `LocalPageStates` 思想一致，但实现完全由我们自研。

### 6.2 节点与组件体系（MVP）

所有节点公共字段：`id`（可选稳定标识）、`key`（列表项 key 表达式）、`visible`（布尔表达式）、`layout`（宽高、weight、padding、margin、aspectRatio、align、clip）、`style`（背景、边框、圆角、alpha）、`events`（`onClick`、`onLongClick`、四个方向 `onSwipe*`）。

节点类型控制在约 30 个：

- 布局：`Box`、`Row`、`Column`、`Spacer`、`FlowRow`（可选，或首版用 Column/Row 模板替代）
- 基础视觉：`Text`、`Icon`、`Rule`（solid/dotted/double）、`Badge`
- 媒体专用：`Cover`（走 `CoverVisuals`，不直连外部图片 URL）、`ProgressBar`（原生绘制）、`BatteryIndicator`
- 歌词专用：`Lyrics`（原生纸墨逐字组件，参数化锚点/字号/行距/翻译/拖动浏览）
- 输入交互：`Button`、`IconButton`、`TextField`（`BasicTextField` 受控同步、最大长度、IME 搜索动作）、`Switch`、`Checkbox`（用于加歌选择器多选）
- 列表：`LazyColumn`、`LazyRow`、`LazyVerticalGrid`（数据绑定 + `item` 模板 + 稳定 `key` + `onEndReached`；关闭 Android 拉伸回弹）
- 逻辑复用：`ForEach`（固定小集合）、`If`、`When`、`Match`、`Component`（引用 `components` 模板，参数作用域为 `args`，检测循环引用并限嵌套深度 ≤ 8）
- 页面与弹层容器：`RouteView`（宿主按 `route` 作用域在节点树内选当前页 AST，带切换动效）、`SheetHost`（根据 `sheet` 作用域渲染插件声明的命名 sheet 子树，关闭走 `nav.closeSheet`，背景遮罩/下拉关闭参数由 JSON 控制）
- 纯展示特殊容器：`AspectBox`（用 `layout.aspectRatio` 覆盖即可，不单列）

**不开放**：任意 Canvas 指令流、原始 SVG 文件外部引用（允许受限 24×24 pathData 字符串且长度 ≤ 4096）、WebView、RuntimeShader 源码、AGSL、AndroidView 类名。

### 6.3 数据作用域与表达式

- 只读宿主状态作用域：`player`、`lyrics`、`library`、`playlists`、`queue`、`search`、`timer`、`device`、`window`、`capabilities`。
- 插件内部 UI 作用域：`route`、`sheet`、`local`（局部状态只允许 String/Number/Boolean，由 `local.set` 写）、组件模板参数 `args`、列表项 `item`/`index`、手势/输入事件参数 `event`。
- 作用域完全隔离：`player.title` 永远指宿主快照，即使插件 `local` 里建了同名键也不会覆盖，除非显式写 `local.title`。命名空间固定。
- 语法：
  - 纯绑定 `"$player.title"`；字面 `$` 写作 `$$`。
  - Token 引用 `"$token:colors.bg"`、`"$font:serif"`、`"$asset:coverPlaceholder"`、`"$icon:play"`。
  - 模板/表达式 `"${player.artist} · ${player.album}"` 或 `"${player.isFavorite}"`。
- 预编译表达式 AST：支持字面量、路径、算术、比较、短路 `&&`/`||`、三元、括号，以及 `min`/`max`/`clamp`/`abs`/`round`/`coalesce`/`fmtTime`/`str`/`len`/`contains`/`join` 白名单函数；无循环、无递归、无反射。类型错误或除零按表达式默认 fallback（可在属性级声明 `"fallback": "..."`）处理并限频记诊断日志。
- 编译预算：AST 总深度 ≤ 32，节点总数 ≤ 5000，单表达式节点 ≤ 128；路径段在编译期转成枚举/键 token，运行期不 `split(".")`。

### 6.4 动作列表与交互约束

动作对象是 `{ "action": "<白名单ID>", ...参数 }` 或数组（数组长度 ≤ 8，支持可选 `when` 条件跳过某一项）。

- 导航：`nav.tab`、`nav.open`、`nav.replace`、`nav.back`、`nav.openSheet`、`nav.closeSheet`。
- 宿主命令映射：直接对应第 5.2 节白名单命令（如 `player.toggle`、`player.next`、`player.seekFraction`、`track.toggleFavorite`、`playlist.create`/`rename`/`delete`（带当前输入值或确认态）、`playlist.pickerConfirm`、`search.submit`、`search.qualitySelect`、`timer.setMinutes`、`audio.openPanel`、`host.openSettings`、`host.openSpectrum`、`host.openMetadata`、`host.refreshLibrary`、`host.switchToOfficial`）。
- 局部状态：`local.set`（只能写 `local.` 下标量键）。
- 防抖与安全：切歌类命令默认最小间隔 250ms；seek 拖动松手或 ≤10Hz 节流；动作产生的协程全部在插件 ViewModel `viewModelScope` 内，插件切换/离开组合即取消。

### 6.5 原生效果与主题材质预设（宿主独立编写）

为平衡自定义自由度与像素特效性能，复杂材质提供参数化的宿主原生组件，JSON 只传值：

1. `paperText` 文本样式：低频噪点平铺 brush（96×96 tile 缓存，画进 `TextStyle.brush`），大字可选纸墨感，小字实心清晰；不给每行字开离屏 layer。
2. `paperCover` 封面组件：边框、正片叠底纸色材质开关、换封面时保留旧 Bitmap 等新图就绪 + 纸灰/墨点遮罩显出（遮罩缓存 + draw 层裁剪，不整屏截图）。封面图取自 `CoverVisuals` / `AlbumArt` 既有缓存管线。
3. `paperProgress` 进度条：Canvas 画轨道、进度墨线、圆点、拖动游标和缓冲扫光（位置 draw 阶段读取，不触发重组）；预留固定高度的格式标签槽，避免切歌时进度条上下跳动（借鉴 Monaria 设计规范第 19 条经验）。
4. `paperLyrics` 歌词组件：用 `TextLayoutResult` 对唱过部分按字符 bounding box 裁切重画（单份 `Text` 布局，不拆逐字 span，避免字符像素跳动）；当前句滑动 600ms；逐字进度复用 `lyricWordEnds` 和 `lyricWordFillFraction`（注意本项目 `LyricWord.startMs` 已是绝对毫秒）；远句用透明墨色 + 可选轻模糊/网点 mask（API 31 可用路径，不依赖 API 33 RuntimeShader）。拖动浏览时进入纯 UI 浏览态、显示定位线与播放按钮、松手 3 秒回跟，全在组件内部 UI 状态完成，除最后点播放外不触碰播放器。
5. `paperScan` 切换容器：内容区向下扫过纸色噪点带（`ScanEase = CubicBezierEasing(.65f,0,.35f,1)`，默认 520ms），不动外层状态栏/迷你条/底栏；被打断时从新位置起扫不倒放；系统减少动画或 token 开启 `instant` 时直接切换。用 Compose `GraphicsLayer` 或裁切覆盖实现，禁止每次切页 `View.drawToBitmap()`。
6. `paperMorph` / `inkRipple`：文本/图标值变化做轻量双份交叉与微沉降（默认不跑每帧高斯模糊）；按压在 `MutableInteractionSource` 下画淡墨扩散圆并裁在组件形状内。

## 7. 渲染性能与 Compose 隔离纪律

1. **导入即编译，运行时零字符串解析**：导入阶段完成 JSON 解码 → token/路由/组件/动作静态校验 → 表达式 AST 编译 → 模板环检测 → 不可变 `CompiledUiDocument`。激活时直接换内存引用。
2. **切片订阅 + 编译期依赖分析**：渲染器在编译期统计每个节点子树引用的根状态切片，节点只订阅用到的切片。`PlaybackProgressTracker` 每 200ms 推进位置也不会让标题、按钮、整张列表重组。
3. **当前曲判断行级局部化**：列表行内用 `derivedStateOf { activeTrackId.value == item.id }` 只观察当前曲 id，切歌仅旧行与新行重组。
4. **逐帧量只读普通函数**：`bridge.livePositionMs()` / `bridge.lyricPositionMs()` 通过稳定 lambda 传给进度条/歌词叶子组件，在 Canvas 绘制阶段读取。`LyricsSource` 现有注释已明确这一点。
5. **懒加载与 key 稳定**：长列表映射到 `LazyColumn`/`LazyVerticalGrid`，key 用来源前缀 + trackId（重复曲目由编译器/模板处理重复序号）；禁止 index 当 key；列表行不放无限循环动画容器。
6. **字体预热缓存**：切换插件前在后台线程按 `packageSha256 + fontToken` 创建并缓存 `FontFamily`（含多字重与回退链），组合中只查内存 Map；插件卸载且非活跃时清理缓存。
7. **主题与系统栏独立**：插件根节点包局部 `MaterialTheme`（由插件 token 派生 ColorScheme），不影响外层 `MyApplicationTheme`。插件激活且 `LocalIsTopLayer.current` 时，由插件自己的 SystemBarsEffect 设置深色图标/浅色纸底导航栏，不执行官方 `HomeSystemBarsEffect` 的白图标逻辑；隐藏系统状态栏时通过忽略可见性的 windowInsets 取得挖孔/状态栏高度避让自绘状态栏。
8. **活跃态跟随 `LocalScreenActive`**：打开官方设置/频谱/元数据覆盖层或退后台时，插件纸纹/扫屏等装饰帧循环暂停，音乐继续播放。

## 8. 模块划分与 `HomeScreen` 挂载点

不新增 Gradle 模块，不新增第三方 Maven 依赖：

| 模块 / 包 | 职责 | 边界约束 |
| --- | --- | --- |
| `:core:model` `.core.model.uiplugin` | JSON AST、`@Serializable` 模型、解析器、静态校验、表达式编译与求值、契约纯快照模型、命令模型 | 纯 JVM；只用项目已有 `kotlinx-serialization-json`；无 Android/Compose |
| `:core:data` `.core.data.uiplugin` | `UiPluginRepository` 接口与 `UiPluginStore` 实现、`.etui` 流式解包与哈希校验、字体 Typeface 验证、staging 原子发布、包元数据与选中态 DataStore、OkHttp HTTPS 受限下载 | 不 import `core:ui`；包正文按内容哈希存文件，选中切换只写小元数据 |
| `:core:ui` `.core.ui.plugin` | `UiHostBridge` 契约接口（纯 Flow/挂起函数）、JSON → Compose 渲染器、节点渲染、模板展开缓存、纸墨原生预设、局部 MaterialTheme、插件内部路由容器 UI | 只依赖 `core:model` / Compose / `core:common`，**禁止 import `core:data`** |
| `:feature:home` `.feature.home.uplugin`（全 `internal`） | `PluginHomeHost`、`PluginHomeViewModel`（插件路由栈/sheet/`local` 状态/动作节流分发）、`UiHostBridge` 生产实现（桥接 `MusicPlaybackState` 与内部 Source/Store）、字体加载缓存 | 只通过 `HomeScreen` 公开入口暴露，不新增跨模块公开业务组件 |
| `:feature:settings` `.feature.settings.level.uiplugin` 等 | 官方原生“第三方界面”管理页：`.etui` 文件导入、链接下载、列表/详情（含许可文本查看）、启用/切回官方、删除、安全模式恢复 | 只依赖 `UiPluginRepository` 接口与 SettingsEnvironment |
| `:app` | `AppContainer` 装配 `UiPluginStore`；`AppRoot` 给 `HomeScreen` / `SettingsScreen` 显式多传 `uiPluginRepository` | 两者当前只有 `AppRoot` 一个调用点；`AppDestination` 枚举不改 |

### 8.1 `HomeScreen` 分叉方式

- `HomeScreen` 保留现有外层 `LocalHomeDependencies` 和 `HomeViewModel`，并继续执行 `StartupPermissionChain` 与 `LifecycleResumeEffect` 权限复检（这些是非视觉的平台服务，不能因换 UI 失效）。
- 在其后分叉：
  - `activePlugin == null`：原样执行抽出的 `OfficialHomeBranch`（现有 `HomeSystemBarsEffect`、搜索页同步、`HomeBackHandlers`、`CompactAssembly`/`ExpandedAssembly`、`HomeDialogs` 等一行逻辑不改）。
  - `activePlugin != null`：只挂载 `PluginHomeHost`（及它自己的弹层宿主），**不挂载官方 `HomeShell`/`HomePanels`/播放器/歌单/搜索面板**。若插件复用宿主复杂功能弹层（如音频信息），那是显式挂到宿主外层的独立功能弹层，不是嵌入官方主舞台；也可在后续提供纯快照给 JSON 自绘。
- 不销毁重建 `MusicPlaybackState`、不暂停播放、不重启 Activity；切换皮肤只是 `Box` 里顶层分支切换。

### 8.2 存储与清理台账

- 元数据 `UI_PLUGIN_STORE = PersistedData("ui_plugin_store", PersistedFileKind.DATA_STORE_JSON)`：`activePluginId: String?`（null 即官方）、`installed: List<UiPluginMeta>`（id、包 SHA-256、名称、版本、作者、声明许可证路径、大小、安装时间、`disabledForSafety`）、`safeMode: Boolean`。
- 删除当前插件时与 `activePluginId = null` 在同一 `DataStore.updateData` 事务提交；包文件在无引用后异步清理。
- `StorageRegistry.entries` 同时登记该 DataStore 和 `filesDir/ui_plugins/` 目录（新增 `StorageCategory.UI_PLUGIN`）；**不加入 `CacheInventory` 的 `QUICK_CLEAR_CATEGORIES`**，快速清理不动已安装第三方 UI。
- staging 临时目录注册到临时文件清理规则，启动时 IO 线程清理上次中断遗留的 staging 和无引用孤儿包目录（引用以 DataStore 元数据为准）。

### 8.3 防砖与恢复

- 元数据损坏、包目录缺失、SHA-256 不匹配、schema 不兼容：一律把 `activePackage` 视为 null，走官方 UI；设置页显示具体原因和“移除损坏记录”按钮。
- **不在 Composable 函数调用外裸包 `runCatching` 吞异常**：组合中途失败会破坏 SlotTable。靠导入期强校验消除结构错误；表达式/颜色/token 求值在纯函数内返回安全 fallback；原生 `Canvas` 绘制块内部可捕获绘制异常并跳过当帧装饰层。
- 看门狗（minSdk 31 ≥ API 30）：插件会话期间若上一次进程以 `REASON_CRASH` / `REASON_NATIVE` / `REASON_ANR` 退出且该插件为当前激活项，累计连续异常次数；达到阈值（默认 2 次）自动置 `safeMode = true`，本次及后续启动走官方 UI 但保留用户选中记录，在官方设置页提供“重新尝试该插件”。正常稳定运行 15 秒后清除异常计数。写 DataStore 走异步 Flow，不用主线程 `runBlocking`。
- 永远可回官方：官方 `SettingsScreen` 不被替换；JSON 可调用 `host.switchToOfficial` 和 `host.openSettings`；插件包会在自身顶部“更多”菜单固定放“切换回官方界面 / 打开设置”入口（它属于通用导航动作，不增加业务功能）。

## 9. 导入入口与外部打包工作流

- 官方设置新增“第三方界面”页，列表顶部是“官方界面（默认）”，下面是已导入插件。
- 安装方式：
  1. **本地 `.etui` 文件**：SAF `OpenDocument`（MIME 提示 `application/vnd.echotide.ui` / `application/octet-stream` / `*/*` 兼容），按 64 MiB 上限流式读入临时 staging 文件（不一次性读进内存 ByteArray）。
  2. **HTTPS 链接**：下载 `.etui` 包，复用项目已有 OkHttp，连接/读取超时、重定向 ≤ 3 次且每次重新校验 HTTPS 与目标 IP（拒绝内网/回环地址，防 SSRF）、流式字节上限 64 MiB。首版不做静默自动更新，用户手动导入更新。
  3. 不提供“粘贴整包 JSON”作为主入口（字体和多文件装不下）；开发调试可选提供 adb/CLI 推 `.etui` 导入或本地开发辅助命令，但正式链路只认 `.etui`。
- `monaria.paper` 外部插件源码仓库/目录（与 APK 构建完全隔离）：
  - 放在独立仓库，或主仓 `external-plugins/monaria-paper/` 普通源码目录但**绝不配入任何 Gradle 模块的 sourceSet/assets**，推荐放独立仓库/独立 Release 资产，切割最彻底。
  - 打包脚本（Python 标准库）生成 `MonariaPaper-<version>.etui`，内嵌 JSON、静态宋体字重子集 TTF、许可文件与 NOTICE。发布在 GitHub Release 资产中，用户在忆潮设置里导入。
  - 仓库可另放一个**纯测试夹具生成器**（不含第三方字体/素材，用纯色块和系统字体），用于 JVM/仪器测试验证 `.etui` 安装与渲染，不进发布 APK assets。

## 10. 实施阶段与验证

### 阶段 0：协议与 `.etui` 容器纯逻辑（不动现有 UI）

- `core:model`：文档模型、自定义 `"type"` 分发的反序列化器、静态校验器、模板环检测、表达式编译与求值。
- `.etui` 编解码纯 JVM 核心（放 `core:model` 或纯 IO 无 Android 依赖的包，便于 JVM 单测）：打包/解包对称测试、SHA-256 校验、坏尾哈希、截断流、超大声明长度、Zip/路径等价攻击字符、拒绝 `.dex`/`.js` 条目、超字节预算立即中断。
- `:core:model:test` 全绿：正常、边界、损坏、往返、向前版本拒绝（`schemaVersion`、`minEngineVersion`、`contractVersion`）。

### 阶段 1：纯渲染器与契约 fake

- `core:ui` 基础节点、组件 `args` 作用域、自由路由容器、`SheetHost`、字体多字重回退加载器、token/MaterialTheme 隔离。
- 用内存 fake `UiHostBridge` 验证编译期切片订阅、列表行重组隔离、自由标签数与路由栈行为、BackHandler 交还条件、减少动画降级。

### 阶段 2：`.etui` 仓库安装、设置管理页与存储登记

- `core:data` 的 `UiPluginStore`：staging 原子发布、元数据 DataStore、孤儿 GC、字体 Typeface 预热、OkHttp HTTPS 下载限制。
- `StorageRegistry` 登记、快速清理排除验证；`feature:settings` 管理页（VM 内存 fake 测试：导入坏包不覆盖已安装同 id 版本、删除当前插件原子回官方、许可文本读取展示、安全模式恢复）。
- `AppContainer` / `AppRoot` 显式传参接线。

### 阶段 3：`UiHostBridge` 生产桥接与 `HomeScreen` 分叉

- `PluginHomeViewModel` 与桥接器：路由/弹层/`local` 状态与动作映射，内存 fake 单测（`StandardTestDispatcher` + `runTest`，禁 `Thread.sleep`）。
- 复用现有 Source 而非官方 UI：`PlaybackLyricsSource`、`PlaybackPlayerControlsSource`、`PlaybackProgressSource`、在线搜索 Source/ViewModel 逻辑、歌单 `PlaylistPanelSource`/`PlaylistTracksSource` 数据与命令逻辑（但不挂它们的官方 Composable；picker 的多选状态可在桥接里用同样的 `PlaylistTracksSource` 或直接 `PlaylistStore` 接口实现等价状态机）。
- `HomeScreen` 官方分支原样保留，插件分支只挂渲染器；共享外层权限链与全局弹窗不动。

### 阶段 4：6 个纸墨原生预设 + 外置 `MonariaPaper.etui`

- 独立编写纸纹 brush、纸材质封面、`paperProgress`、`paperLyrics`、`paperScan`、`paperMorph`/`inkRipple`。
- 在外部打包目录编写插件视觉语言下的 `player` / `search` / `library` / `sourceTracks` / `lyrics` 与 sheet JSON，打包内嵌宋体子集与许可文本为 `.etui`。
- 用真机对照参考主题截图核对视觉气质，同时逐项确认所有可点入口背后都是忆潮真实功能。

### 阶段 5：构建、Lint 与真机门禁（按 AGENTS）

- 单测：模块单测及跨模块 `./gradlew testDebugUnitTest :core:model:test`。
- 构建与 lint：`:app:assembleDebug`；构建脚本/依赖变更跑无模块前缀 `./gradlew lintDebug` 并核对 XML 0 error / 0 warning；交付前 `./gradlew :app:assembleReleaseAll` 双包与原生体积门禁。
- 确证 **APK 内容检查**：用 `ZipFile` 检查发布 APK 内 `assets/`、`res/`、许可证资源里**没有** `Monaria`、`noto_serif_sc`、`OFL` 字体文件、Monaria 主题 JSON 或第三方包文件（只允许自研代码与原有应用资源）；原生 `.so` 体积不变。
- 真机（用户指定无线调试手机，必要时向用户说明测试项）：
  - 外部导入 `.etui` 后启用/热切换/切回官方：全程音乐不中断、不重建播放引擎；官方三页 Pager 切换回来行为不变。
  - 播放控制、音质格式标签、逐字歌词与 seek、拖动歌词回跟、本地歌单/智能歌单/自建歌单 CRUD 与选歌加歌、队列切换来源、在线搜索与音质选择、跳官方设置/频谱/元数据再返回。
  - 返回键全链路、挖孔与隐藏系统栏 inset、深色模式切换、横竖屏与平板布局、减少动画、进程重建。
  - 损坏包/超大包/执行类条目/断网链接导入全部干净失败且不破坏当前插件；连续崩溃看门狗回官方 safe mode；存储页统计正确且快速清理不清除插件。

## 11. 风险与应对

| 风险 | 应对 |
| --- | --- |
| 把“高度自定义”做成 JSON 里塞逻辑代码，最后失控成脚本语言 | 表达式只读无副作用；业务副作用只能走枚举命令；模板不能递归；UI 状态与业务状态命名空间隔离 |
| 插件桥接直接复用官方 ViewModel/Composable 导致仍被官方页面耦合 | 只复用数据 Source/存储接口（不挂官方 Composable），且桥接输出收窄成契约纯快照；官方 UI 可独立演进 |
| 误以为第 3 页是在线歌单而做出拉不到数据的页面 | 桥接只暴露 `playlist.custom` / `playlist.smart` / `library.local`，没有在线歌单广场作用域；插件页面围绕真实来源 key 构建 |
| 进度 200ms tick 导致整棵 JSON 树重组 | 状态切片 + 编译期依赖分析 + 位置普通函数在绘制阶段读取 |
| 内嵌字体让包过大或首帧卡顿 | `.etui` 支持 DEFLATE，导入时一次性解压落盘；建议静态字重子集；激活前后台线程预热 FontFamily 并 LRU 缓存 |
| 第三方许可或资源意外混进宿主 APK | APK 零内置第三方插件包与字体；宿主预设独立编写；打包发布检查脚本扫描 APK 内禁止出现 `Monaria` / 字体文件等资源 |
| 插件界面坏掉用户回不去官方 | 官方设置永不被替换、白名单 `host.switchToOfficial`、加载失败自动回官方、崩溃/ANR 看门狗 safe mode |
