# libopus 官方参考基准

`libopus_bench.c` 用官方 `opus_decode_float` 解码 `.bit` 包序列，作为自研 Opus 核的真机/主机对照基准。

## 文件与依赖

- `libopus_bench.c`：基准源码（项目自研，AGPL-3.0），链接官方 `libopus`（BSD-3-Clause）。
- `ogg_to_bit.py`：把 Ogg Opus 文件拆成官方 `.bit` 包格式（大端长度 + 4 字节序号 + 包体，剔除 OpusHead / OpusTags），仅依赖 Python 标准库。
- `build.ps1`：用仓库内的 `official-opus-1.6.1/` 与本机 NDK `30.0.16248370` / SDK CMake `4.4.5` 交叉编译 `arm64-v8a` 静态库、`opus_demo` 与 `opus_compare`，产物输出到已忽略的 `tools/opus-build-arm64/`。

## 构建与使用

```powershell
# 1. 交叉编译官方 arm64 工具（含 libopus.a、opus_demo、opus_compare）
pwsh tools/opus-bench/build.ps1

# 2. 把 Ogg Opus 转成基准输入 .bit
python tools/opus-bench/ogg_to_bit.py input.opus output.bit

# 3. 把 opus_compare 推到真机后，可对 OpusRfc8251Test 导出的 PCM 做官方符合性比较
adb push tools/opus-build-arm64/opus_compare /data/local/tmp/
```

`libopus_bench.c` 也可在主机编译以直接跑官方解码吞吐：先用 CMake 在主机编出 `libopus.a`（`-DOPUS_BUILD_SHARED_LIBRARY=OFF`），再用系统 C 编译器以 `-O3 -I<include 目录> libopus_bench.c <libopus.a 路径> -lm` 链接即可。
