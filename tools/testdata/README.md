# 测试夹具工具

频谱、响度与解码测试的大体积素材由脚本在本地生成，放在已忽略目录中，不随仓库分发。默认源音频全部由确定性公式合成（项目自有内容），不需要商业歌曲。

```text
tools/testdata/
├── tool_env.py                外部工具查找（ffmpeg / adb / ANDROID_HOME / local.properties）
├── synth_source.py            确定性合成源与分段纯音 / BS.1770 校准正弦 WAV 生成器（纯公式）
├── generate.py                标准频谱与三组无损 FLAC/ALAC 对照夹具（generated/ 根目录 → 真机 bench/）
├── generate_loudness.py       全格式响度与解码回归夹具 + R128 校准正弦（generated/loudness/ → 真机 bench/）
├── generate-loudness.ps1      上一项的 PowerShell 入口
├── generate-playback.py       15 秒全容器/位深/编码播放夹具（generated/playback/）
├── push.ps1                   推送本地夹具到真机 external files 目录
└── generated/                 [Git 忽略] 本机生成的标准测试夹具（100% 数学合成信号）
```

## 标准夹具规格（合规且无版权争议）

默认生成的夹具全部由整数频率正弦或固定种子公式在本地合成，不含任何商业录音或其派生片段：

- **频谱与无损对照（`generate.py` → `bench/`）**：5 频顺序正弦 `tone-36s.opus`、`spectrum-tone-120s.opus`、`tone-120s.m4a`、`tone-120s.opus`，以及三组无损 FLAC/ALAC 同 PCM 对照对——`tone-120s`（16 bit / 44.1 kHz 立体声，120 s，常规帧）、`hires-60s`（24 bit / 96 kHz 立体声，60 s，单帧 PCM > 64 KB）、`multi-60s`（24 bit / 48 kHz 5.1 六声道，60 s）。三组无损对已经 ffmpeg 解码验证 PCM 逐字节一致。
- **全格式响度回归（`generate_loudness.py` → `bench/`）**：默认 **120 秒**合成源编码为 WAV/AIFF/FLAC/MP3/Opus/Vorbis/ALAC/AAC 等格式（文件名编号即格式编号），同组 LUFS 经 ffmpeg 实测极差约 0.1 dB（测试阈值 1 dB）。另附两份 ITU-R BS.1770 标准 1 kHz 立体声校准正弦 `r128-1k-stereo-m23lufs.wav` 与 `r128-1k-stereo-m10lufs.wav`（经 `ebur128` 实测恰为 -23.0 / -10.0 LUFS）。
- **播放链路（`generate-playback.py` → `playback/`）**：15 秒全容器/位深/编码片段，文件名与 `NativePlaybackFormatTest` 用例一一对应。

## 依赖与许可

- Python 3.11+。
- FFmpeg（带 `libopus`、`libmp3lame`、`libvorbis`、`flac`、`alac` 编码器）：通过 `--ffmpeg`、环境变量 `FFMPEG` 或 `PATH` 指定，仓库不捆绑 FFmpeg 二进制。本目录脚本（AGPL-3.0）生成的合成夹具不含第三方录音版权。
- APE 夹具：Monkey's Audio `MAC.exe` 为非开源许可软件，不随仓库分发。仅在传入 `--mac` 或设置 `MAC_EXE` 环境变量时生成 APE；缺省时跳过 APE 作业，其余格式照常生成（HE-AAC 与 APE 属于测试中的可选项，缺失不计异常）。
- 如需额外用本地真实音乐做基准对照，可给 `generate_loudness.py` / `generate-playback.py` 传 `--source <自有音频>`（例如 `Tmp/` 下的本地曲目）；真实曲目派生物只留在本地忽略的 `generated/` 目录，切勿提交。

## 生成与推送

```bash
# 1. 标准频谱与无损对照夹具（10 个文件，输出 generated/ 根目录）
python tools/testdata/generate.py --force

# 2. 全格式响度/解码夹具与 R128 校准 WAV（默认 120 秒合成源，输出 generated/loudness/）
python tools/testdata/generate_loudness.py --force
# 或 PowerShell 入口：pwsh tools/testdata/generate-loudness.ps1 -Force

# 3. 播放链路 15 秒全格式夹具（输出 generated/playback/）
python tools/testdata/generate-playback.py --force
```

夹具目标目录由各模块仪器测试的 `targetContext.getExternalFilesDir(null)` 决定：

| 使用方 | `-Package` 参数值 | 默认子目录 | 说明 |
| --- | --- | --- | --- |
| `:core:audio` 仪器测试（默认） | `com.yichao.evilgodxu.core.audio.test` | `bench` | 18 个解码/频谱/响度测试读取 `external files/bench/` |
| `:core:data` 播放回归测试 | `com.yichao.evilgodxu.core.data.test` | `playback` | `NativePlaybackFormatTest` 读取 `external files/playback/` |

推送命令（adb 从 `-Adb`、PATH 或 `ANDROID_HOME` 查找；默认单台已连接设备，可用 `-Serial` 指定；先安装对应模块的测试包再推送）：

```powershell
# 1) 频谱小夹具（generated/ 顶层）→ core:audio 测试包的 bench/
pwsh tools/testdata/push.ps1

# 2) 响度/解码夹具（generated/loudness/）→ core:audio 测试包的 bench/
pwsh tools/testdata/push.ps1 -SourceDir tools/testdata/generated/loudness -TargetSubdir bench -Include '*'

# 3) 播放链路 15 秒夹具（generated/playback/）→ core:data 测试包的 playback/
pwsh tools/testdata/push.ps1 -Package com.yichao.evilgodxu.core.data.test -SourceDir tools/testdata/generated/playback -TargetSubdir playback -Include '*'
```

注意：`:core:audio` 的仪器测试是自包含测试 APK（manifest 的 `targetPackage` 即测试 APK 自身包名），用 `./gradlew :core:audio:installDebugAndroidTest` 安装（或运行 `:core:audio:connectedDebugAndroidTest`）后即可调起测试。卸载测试包或清除其数据会清空 `/sdcard/Android/data/<测试包名>/files/`，装完测试包后必须重推夹具。夹具在真机侧缺失时测试按约定通过 `Assume.assumeTrue` 显式跳过（部分基准测试会直接报缺夹具，属预期提示）。

## 官方上游对照与素材来源

官方 FLAC 源码及其 `test/` 测试素材已经随仓库开源在 `tools/official-flac-1.5.0/`（BSD-3-Clause，见 `COPYING.Xiph` 与 `COPYING.*`），无需在 `testdata/` 再复制一份。

需要跑 `OpusRfc8251Test` 或外部向量比对时，可从 Xiph 官方地址下载 RFC 测试向量到本地目录（下载的原始归档不入库）：

- RFC 6716 原始向量：`https://opus-codec.org/static/testvectors/opus_testvectors.tar.gz`
- RFC 8251 补充向量：`https://opus-codec.org/static/testvectors/opus_testvectors-rfc8251.tar.gz`

把所需的 `testvectorXX.bit`、`testvectorXX.dec`、`testvectorXXm.dec` 放到 `core:audio` 测试包的 `external files/bench/opus/`（即 `/sdcard/Android/data/com.yichao.evilgodxu.core.audio.test/files/bench/opus/`；`OpusRfc8251Test` 在缺失时会用 `Assume.assumeTrue` 显式跳过）。参考二进制 `opus_compare` / `opus_demo` 由 `pwsh tools/opus-bench/build.ps1` 从本地 `tools/official-opus-1.6.1/` 交叉编译生成。

## 随仓库打包的小夹具

单元/仪器测试随模块打包的小夹具位于 `core/audio/src/test/resources/audio/`：

- `tools/flac_fixture/generate.py`：纯 Python 手写 FLAC 位流与期望 PCM，默认直接输出到上述目录。
- `tools/mp3_fixture/generate.py`：确定性合成 MP3 夹具，默认输出到上述目录（需 PATH 中带 `libmp3lame` 的 ffmpeg）。
- `tools/mp3_fixture/gen_tables.py`：从使用者自备的 FFmpeg 源码中按 ISO/IEC 11172-3 常量表抽取并生成 `Mp3Tables.h/.cpp`。
