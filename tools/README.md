# 仓库工具与开源许可

本目录存放构建发布、代码巡检、APK 体检、原生基准和测试夹具生成工具。

- **项目自研工具代码**（Python / PowerShell / C 基准脚本）采用仓库根目录的 [AGPL-3.0](../LICENSE) 许可。
- **第三方上游源码目录**保持上游原样并遵循其原许可证，不与项目许可证混同。
- **本机生成物与外部语料不入库**：`.gitignore` 排除生成夹具、外部测试语料缓存、CMake 构建目录、APK/PCM 基准产物和 Python 缓存，避免商业音频派生物与未审计二进制进入仓库。

## 目录与许可一览

| 路径 | 用途 | 许可证 / 来源 |
| --- | --- | --- |
| `build-release.ps1` | 一次构建标准版与 Full 版发布 APK（转发 `:app:assembleReleaseAll`） | AGPL-3.0 |
| `check_unused_imports.py` | Kotlin 未使用导入保守扫描（Android lint 不覆盖） | AGPL-3.0 |
| `make_promo_hero.py` | 把三张纯界面截图合成设备壳宣传图（可选依赖 Pillow） | AGPL-3.0 |
| `apk-optimizer/` | APK 体积归因、无损重压缩、16 KiB 对齐、重签名与构建期体检（纯标准库） | AGPL-3.0 |
| `flac_fixture/` | 按 FLAC 位流规范手写夹具与期望 PCM，无外部编码器依赖 | AGPL-3.0 |
| `mp3_fixture/` | MP3 测试夹具合成编码脚本与 ISO 常量表提取脚本 | AGPL-3.0（输入为使用者自备的 FFmpeg 源码） |
| `flac-bench/` | 官方 libFLAC 解码基准源码与交叉编译脚本 | 脚本 AGPL-3.0；链接的 libFLAC 为 BSD-3-Clause |
| `opus-bench/` | 官方 libopus 解码基准源码、`.bit` 提取脚本与交叉编译脚本 | 脚本 AGPL-3.0；链接的 libopus 为 BSD-3-Clause |
| `testdata/` | 测试夹具合成与推送脚本（默认全部使用合成信号） | 脚本 AGPL-3.0，默认合成夹具可自由使用 |
| `official-flac-1.5.0/` | [xiph/flac](https://github.com/xiph/flac) `1.5.0` 上游源码快照 | BSD-3-Clause 等上游声明，见 `COPYING.Xiph` / `COPYING.*` |
| `official-opus-1.6.1/` | [xiph/opus](https://gitlab.xiph.org/xiph/opus) `1.6.1` 上游源码快照 | BSD-3-Clause，见 `COPYING` |

## 外部依赖

- 基础脚本：Python 3.11+（Windows / macOS / Linux）。
- 音频编码夹具：带 `libopus`、`libmp3lame` 的 FFmpeg（脚本通过 `--ffmpeg`、`FFMPEG` 环境变量或 `PATH` 查找，不捆绑 FFmpeg 二进制）。
- APE 夹具：可选 Monkey's Audio `MAC.exe`（非开源许可，不随仓库分发；通过 `--mac` 或 `MAC_EXE` 指定，缺省时跳过 APE 作业）。
- 宣传图合成：Pillow（可选，`python -m pip install pillow`）。
- 交叉编译参考库：Android NDK `30.0.16248370` 与 SDK CMake `4.4.5`（自动读取 `ANDROID_HOME` 或 `local.properties`）。

## 自测与常用命令

```bash
# 工具自测（零第三方依赖）
python -m unittest discover -s tools/tests -v

# 检查 Kotlin 未使用导入（只报告）
python tools/check_unused_imports.py

# 发布构建（标准版 + Full 版一次产出）
./gradlew :app:assembleReleaseAll

# APK 体检（自动查找 release/ 与 fullRelease/ 产物）
python tools/apk-optimizer/apkopt.py audit
```

本地基准可能产生的 `opus-build-arm64/`、`flac-build-arm64/`、`bench-apk/`、`bench-results/`、`automix-preview/` 以及 `testdata/generated/` 均为本机工作目录，已被 Git 忽略；下游按各脚本或 README 现场生成即可，所有默认测试夹具都由数学合成信号生成，无商业音频版权依赖。