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
import org.junit.Assume.assumeTrue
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
        // (FLAC, ALAC, 对应实际生成时长 ms)
        val pairs = listOf(
            Triple("bench/tone-120s.flac", "bench/tone-120s-alac.m4a", 120_000L),
            Triple("bench/hires-60s.flac", "bench/hires-60s-alac.m4a", 60_000L),
            Triple("bench/multi-60s.flac", "bench/multi-60s-alac.m4a", 60_000L),
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var checked = 0
        for ((flacName, alacName, durationMs) in pairs) {
            val flac = File(context.getExternalFilesDir(null), flacName)
            val alac = File(context.getExternalFilesDir(null), alacName)
            if (!flac.isFile || !alac.isFile) continue
            val expected = decode(flac, durationMs)
            val actual = decode(alac, durationMs)
            assertEquals("$alacName 列数", expected.columns, actual.columns)
            assertEquals("$alacName 行数", expected.rows, actual.rows)
            assertEquals("$alacName 采样率", expected.sampleRate, actual.sampleRate)
            assertArrayEquals("$alacName 矩阵", expected.values, actual.values)
            checked++
        }
        assumeTrue("缺少标准 ALAC/FLAC 对照夹具，请先运行 generate.py 并用 push.ps1 推送", checked > 0)
    }

    private fun decode(file: File, durationMs: Long): Spectrogram = runBlocking {
        withContext(Dispatchers.Default) {
            val track = MusicTrack(
                id = 3L,
                path = file.absolutePath,
                audioUri = "file:${file.absolutePath}",
                title = file.name,
                artist = "等价性",
                duration = durationMs,
                albumId = 0L,
            )
            SpectrogramDecoder.decode(track) ?: error("未出图: ${file.name}")
        }
    }
}