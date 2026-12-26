# libFLAC 官方参考基准

`libflac_bench.c` 用官方 libFLAC 流式解码器解码 FLAC 文件，作为自研 FLAC 核的真机对照基准。

## 构建与使用

仓库已包含 `official-flac-1.5.0/`（BSD-3-Clause，上游 `COPYING.Xiph` 及 `COPYING.*` 原样保留）与基准源码 `libflac_bench.c`（AGPL-3.0）。

```powershell
# 交叉编译 arm64-v8a 静态库 libFLAC.a 与可执行文件 libflac_bench
pwsh tools/flac-bench/build.ps1
```

输出落在已被 Git 忽略的 `tools/flac-build-arm64/`：

- `libFLAC.a`（在构建目录子目录内）：供其他 native 基准链接。
- `libflac_bench`：推到真机后接收本地 FLAC 文件路径参数运行（详见 `libflac_bench.c` 中 `main` 参数约定），用于对照自研 `FlacDecoderCore` 的解码耗时。

构建脚本默认 `WITH_OGG=OFF`、`BUILD_CXXLIBS=OFF`、静态库 Release 构建，与本仓库验证口径一致；可用 `-FlacDir`、`-BuildDir`、`-Ndk`、`-Abi` 覆盖默认值。
