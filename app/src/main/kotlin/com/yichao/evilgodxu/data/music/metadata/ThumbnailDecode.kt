package com.yichao.evilgodxu.data.music.metadata

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * 略缩图解码共用闸门：系统略缩图、内嵌封面回退、大封面全走这一处。
 *
 * 真机标尺（Xiaomi 2107119DC / API 34 / 8 核，96px 列表档，144 张/档）：
 * 1→4 路吞吐 52→198 张/秒（3.8 倍），CPU 3.9 核；再往上 8 路只有 228 张/秒，
 * CPU 却涨到 5.9 核、单张 p99 从 60ms 涨到 110ms，12 路 p99 到 164ms。
 * 512px 档 4 路 157 张/秒、8 路 196 张/秒，大图路径略吃亏但换回交互延迟。
 * 取 4 路：吃到列表档的吞吐拐点，又不把可见项排在预取后面。
 *
 * 不设闸门时调用方的限流形同虚设：取图作业在各自的无界 IO 作用域里排队，
 * 150 首会同时怼给文件和 CPU，内嵌冷路径实测整库要 6 秒、单张 p50 5 秒。
 */
internal val THUMBNAIL_DECODE_DISPATCHER: CoroutineDispatcher =
    Dispatchers.IO.limitedParallelism(THUMBNAIL_DECODE_PARALLELISM)

/** 解码并行度，取值依据见 [THUMBNAIL_DECODE_DISPATCHER] */
internal const val THUMBNAIL_DECODE_PARALLELISM = 4
