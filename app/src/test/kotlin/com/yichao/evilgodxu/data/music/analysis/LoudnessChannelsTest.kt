package com.yichao.evilgodxu.data.music.analysis

import org.junit.Assert.assertArrayEquals
import org.junit.Test

// 声道布局到 BS.1770-5 权重的映射
class LoudnessChannelsTest {

    @Test
    fun `五声道半的 WAVE 与 AudioFormat 掩码权重一致`() {
        val expected = doubleArrayOf(1.0, 1.0, 1.0, 0.0, 1.41, 1.41)

        assertArrayEquals(expected, LoudnessChannels.weights(6, 0x3F), 1e-9)
        assertArrayEquals(expected, LoudnessChannels.weights(6, 0xFC), 1e-9)
    }

    @Test
    fun `七点一时后置声道不计环绕加权`() {
        // 掩码按 FL FR FC LFE BL BR SL SR 排列，仅侧置声道取 1.41
        val expected = doubleArrayOf(1.0, 1.0, 1.0, 0.0, 1.0, 1.0, 1.41, 1.41)

        assertArrayEquals(expected, LoudnessChannels.weights(8, 0x63F), 1e-9)
    }

    @Test
    fun `立体声与单声道掩码不影响权重`() {
        assertArrayEquals(doubleArrayOf(1.0, 1.0), LoudnessChannels.weights(2, 0x3), 1e-9)
        assertArrayEquals(doubleArrayOf(1.0, 1.0), LoudnessChannels.weights(2, 0xC), 1e-9)
        assertArrayEquals(doubleArrayOf(1.0), LoudnessChannels.weights(1, 0x4), 1e-9)
    }

    @Test
    fun `缺少掩码时按声道数回退到常见布局`() {
        assertArrayEquals(
            doubleArrayOf(1.0, 1.0, 1.0, 0.0, 1.41, 1.41),
            LoudnessChannels.weights(6, 0),
            1e-9,
        )
    }
}
