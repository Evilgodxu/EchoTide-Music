package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.metadata.TagField
import com.yichao.evilgodxu.core.data.metadata.TrackTagFields
import com.yichao.evilgodxu.core.data.metadata.parseReplayGainDb
import com.yichao.evilgodxu.core.data.metadata.parseReplayGainPeak
import com.yichao.evilgodxu.core.data.metadata.replayGainLinear
import com.yichao.evilgodxu.core.data.metadata.replayGainTrackLinear
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 单位剥离、缺项判定与峰值限幅 */
class ReplayGainTagsTest {

    @Test
    fun `解析带负号与单位的增益`() {
        assertEquals(-7.6, parseReplayGainDb("-7.60 dB")!!, 0.0001)
    }

    @Test
    fun `解析带正号的增益`() {
        assertEquals(2.0, parseReplayGainDb("+2.00 dB")!!, 0.0001)
    }

    @Test
    fun `无标签或无法解析时返回空`() {
        assertNull(parseReplayGainDb(null))
        assertNull(parseReplayGainDb(""))
        assertNull(parseReplayGainDb("dB"))
    }

    @Test
    fun `峰值缺失或非正数视为空`() {
        assertNull(parseReplayGainPeak(null))
        assertNull(parseReplayGainPeak("0"))
        assertEquals(0.98, parseReplayGainPeak("0.98")!!, 0.0001)
    }

    @Test
    fun `正增益超过峰值余量时按峰值限幅`() {
        val result = replayGainLinear(gainDb = 6.0, peak = 0.9)
        assertTrue(result.limited)
        assertEquals(1.0 / 0.9, result.linear.toDouble(), 0.0001)
    }

    @Test
    fun `负增益不会触发限幅`() {
        val result = replayGainLinear(gainDb = -6.0, peak = 0.99)
        assertFalse(result.limited)
        assertEquals(0.501187, result.linear.toDouble(), 0.0001)
    }

    @Test
    fun `峰值缺失时按标签原值施加`() {
        val result = replayGainLinear(gainDb = 6.0, peak = null)
        assertFalse(result.limited)
        assertEquals(1.995262, result.linear.toDouble(), 0.0001)
    }

    @Test
    fun `曲目字段无增益标签时为原样`() {
        assertEquals(1f, replayGainTrackLinear(null), 0f)
        assertEquals(1f, replayGainTrackLinear(TrackTagFields.EMPTY), 0f)
        val peakOnly = TrackTagFields.build { put(TagField.REPLAY_GAIN_TRACK_PEAK, "0.8") }
        assertEquals(1f, replayGainTrackLinear(peakOnly), 0f)
    }

    @Test
    fun `曲目字段带峰值按峰值封顶，无峰值只衰减`() {
        val boostedWithPeak = TrackTagFields.build {
            put(TagField.REPLAY_GAIN_TRACK_GAIN, "+6.00 dB")
            put(TagField.REPLAY_GAIN_TRACK_PEAK, "0.8")
        }
        assertEquals(1f / 0.8f, replayGainTrackLinear(boostedWithPeak), 0.0001f)
        val boostedNoPeak = TrackTagFields.build {
            put(TagField.REPLAY_GAIN_TRACK_GAIN, "+6.00 dB")
        }
        assertEquals(1f, replayGainTrackLinear(boostedNoPeak), 0f)
        val attenuated = TrackTagFields.build {
            put(TagField.REPLAY_GAIN_TRACK_GAIN, "-6.00 dB")
        }
        assertEquals(0.501187f, replayGainTrackLinear(attenuated), 0.0001f)
    }
}