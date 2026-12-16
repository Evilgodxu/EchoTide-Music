package com.yichao.evilgodxu.data.music.analysis

/**
 * 按 BS.1770-5 分配声道权重。
 *
 * 声道掩码优先：Android 侧 KEY_CHANNEL_MASK 有 AudioFormat 口径（低位补 2 位）
 * 与 WAVE 口径（FL 从 bit0 起）两种来源，统一折成 WAVE 顺序的声道位。
 * 掩码缺失或声道数不符时按常见文件布局的声道顺序回退。
 */
internal object LoudnessChannels {

    private const val SURROUND_WEIGHT = 1.41
    private const val LFE_WEIGHT = 0.0

    private const val ROLE_LEFT = 0
    private const val ROLE_RIGHT = 1
    private const val ROLE_LFE = 3
    private const val ROLE_BACK_LEFT = 4
    private const val ROLE_BACK_RIGHT = 5
    private const val ROLE_SIDE_LEFT = 9
    private const val ROLE_SIDE_RIGHT = 10

    fun weights(channels: Int, channelMask: Int): DoubleArray {
        if (channels <= 0) return DoubleArray(0)
        val mask = normalizeMask(channelMask)
        if (mask != 0 && Integer.bitCount(mask) == channels) {
            return weightsFromMask(mask, channels)
        }
        return weightsByChannelCount(channels)
    }

    // AudioFormat 口径的声道位比 WAVE 口径右移两位，最低两位为 0 时按前者处理
    private fun normalizeMask(mask: Int): Int {
        if (mask == 0) return 0
        return if (mask and 0x3 != 0) mask else mask ushr 2
    }

    private fun weightsFromMask(mask: Int, channels: Int): DoubleArray {
        // 7.1 同时存在后置与侧置时，后置声道按 120° 以外的方位取 1.0
        val hasSideSurround = mask and bit(ROLE_SIDE_LEFT) != 0 &&
            mask and bit(ROLE_SIDE_RIGHT) != 0
        val result = DoubleArray(channels)
        var index = 0
        for (role in 0 until 32) {
            if (mask and (1 shl role) == 0) continue
            if (index >= channels) break
            result[index] = when (role) {
                ROLE_LFE -> LFE_WEIGHT
                ROLE_LEFT, ROLE_RIGHT -> 1.0
                ROLE_SIDE_LEFT, ROLE_SIDE_RIGHT -> SURROUND_WEIGHT
                ROLE_BACK_LEFT, ROLE_BACK_RIGHT ->
                    if (hasSideSurround) 1.0 else SURROUND_WEIGHT
                else -> 1.0
            }
            index++
        }
        return result
    }

    // 声道顺序取 FLAC 等常见无损布局；单声道与双声道权重相同
    private fun weightsByChannelCount(channels: Int): DoubleArray = when (channels) {
        1 -> doubleArrayOf(1.0)
        2 -> doubleArrayOf(1.0, 1.0)
        3 -> doubleArrayOf(1.0, 1.0, 1.0)
        4 -> doubleArrayOf(1.0, 1.0, SURROUND_WEIGHT, SURROUND_WEIGHT)
        5 -> doubleArrayOf(1.0, 1.0, 1.0, SURROUND_WEIGHT, SURROUND_WEIGHT)
        6 -> doubleArrayOf(1.0, 1.0, 1.0, LFE_WEIGHT, SURROUND_WEIGHT, SURROUND_WEIGHT)
        7 -> doubleArrayOf(1.0, 1.0, 1.0, LFE_WEIGHT, 1.0, SURROUND_WEIGHT, SURROUND_WEIGHT)
        8 -> doubleArrayOf(
            1.0, 1.0, 1.0, LFE_WEIGHT, 1.0, 1.0, SURROUND_WEIGHT, SURROUND_WEIGHT,
        )
        // 超出常见文件布局时没有位置信息，只能等权求和
        else -> DoubleArray(channels) { 1.0 }
    }

    private fun bit(role: Int): Int = 1 shl role
}
