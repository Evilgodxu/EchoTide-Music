package com.yichao.evilgodxu.core.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.Spectrogram
import com.yichao.evilgodxu.core.audio.analysis.SpectrogramDecoder
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ALAC 并行解码的字节流等价性。
 *
 * 同一段音频分别编成 FLAC 与 ALAC（两者都无损），解出的 PCM 应逐位相同，
 * 于是两份频谱矩阵也必须完全一致——并行重排只要错一帧，这里就会炸。
 *
 * 三组夹具对应三种帧规格：常规 16bit/44.1k 立体声、24bit/96k 立体声（单帧
 * PCM 超过 64 KB，走缓冲扩容）、5.1 六声道（单帧更大且声道数不为 2）。
 */
@RunWith(AndroidJUnit4::class)
class AlacDecodeEquivalenceTest {

    @Test
    fun `并行 ALAC 与 FLAC 解出同一张矩阵`() {
        val pairs = listOf(
            "bench/tone-120s.flac" to "bench/tone-120s-alac.m4a",
            "bench/hires-60s.flac" to "bench/hires-60s-alac.m4a",
            "bench/multi-60s.flac" to "bench/multi-60s-alac.m4a",
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var checked = 0
        for ((flacName, alacName) in pairs) {
            val flac = File(context.getExternalFilesDir(null), flacName)
            val alac = File(context.getExternalFilesDir(null), alacName)
            if (!flac.isFile || !alac.isFile) continue
            val expected = decode(flac)
            val actual = decode(alac)
            assertEquals("$alacName 列数", expected.columns, actual.columns)
            assertEquals("$alacName 行数", expected.rows, actual.rows)
            assertEquals("$alacName 采样率", expected.sampleRate, actual.sampleRate)
            assertArrayEquals("$alacName 矩阵", expected.values, actual.values)
            checked++
        }
        // 一条夹具都没有时不能假装通过
        check(checked > 0) { "缺少夹具，未做任何比对" }
    }

    private fun decode(file: File): Spectrogram = runBlocking {
        withContext(Dispatchers.Default) {
            val track = MusicTrack(
                id = 3L,
                path = file.absolutePath,
                audioUri = "file:${file.absolutePath}",
                title = file.name,
                artist = "等价性",
                duration = 120_000L,
                albumId = 0L,
            )
            SpectrogramDecoder.decode(track) ?: error("未出图: ${file.name}")
        }
    }
}