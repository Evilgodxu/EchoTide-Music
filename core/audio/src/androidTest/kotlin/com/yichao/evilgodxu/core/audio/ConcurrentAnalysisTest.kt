package com.yichao.evilgodxu.core.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.ReplayGainAnalyzer
import com.yichao.evilgodxu.core.audio.analysis.SpectrogramDecoder
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** 批量增益与并发出图下的原生库线程安全：并发结果须与串行基线一致 */
@RunWith(AndroidJUnit4::class)
class ConcurrentAnalysisTest {

    @Test
    fun `并发响度分析与并发出图结果与串行一致`() {
        val bench = File(
            InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "bench",
        )
        val names = listOf(
            "41-AIFF-16bit.aiff",
            "44-AIFC-sowt16.aifc",
            "49-AIFC-ima4.aifc",
            "50-APE-16bit-normal.ape",
            "51-APE-24bit-normal.ape",
        )
        val tracks = names.map { name ->
            val file = File(bench, name)
            assertNotNull("缺少夹具 ${file.absolutePath}", file.takeIf { it.isFile })
            MusicTrack(
                id = name.hashCode().toLong(),
                path = file.path,
                audioUri = "file:${file.path}",
                title = name,
                artist = "并发",
                duration = 255_000L,
                albumId = 0L,
            )
        }
        val baseline = runBlocking {
            tracks.map { track -> ReplayGainAnalyzer.analyze(track) }
        }
        baseline.forEach { assertNotNull("串行基线算不出响度", it) }

        runBlocking {
            repeat(2) {
                coroutineScope {
                    tracks.map { track ->
                        async(Dispatchers.Default) { ReplayGainAnalyzer.analyze(track) }
                    }.awaitAll().forEachIndexed { index, result ->
                        assertNotNull("并发分析结果为 null：${tracks[index].title}", result)
                        assertEquals(
                            "并发响度不一致：${tracks[index].title}",
                            baseline[index]!!.loudnessLufs,
                            result!!.loudnessLufs,
                            1e-9,
                        )
                        assertEquals(
                            "并发增益不一致：${tracks[index].title}",
                            baseline[index]!!.gainDb,
                            result.gainDb,
                            1e-9,
                        )
                        assertEquals(
                            "并发峰值不一致：${tracks[index].title}",
                            baseline[index]!!.peak,
                            result.peak,
                            1e-9,
                        )
                    }
                }
            }
        }

        // 频谱并发：同一份素材同时解码，矩阵与串行逐字节相同
        val spectrumTracks = tracks.take(4)
        val baselineSpectra = runBlocking {
            withContext(Dispatchers.Default) {
                spectrumTracks.map { track -> SpectrogramDecoder.decode(track) }
            }
        }
        baselineSpectra.forEach { assertNotNull("串行频谱为空", it) }
        runBlocking {
            coroutineScope {
                spectrumTracks.map { track ->
                    async(Dispatchers.Default) { SpectrogramDecoder.decode(track) }
                }.awaitAll().forEachIndexed { index, spectrum ->
                    val expected = baselineSpectra[index]!!
                    assertNotNull("并发频谱为空：${spectrumTracks[index].title}", spectrum)
                    assertEquals(expected.columns, spectrum!!.columns)
                    assertEquals(expected.rows, spectrum.rows)
                    assertEquals(expected.sampleRate, spectrum.sampleRate)
                    assertArrayEquals(
                        "并发出图矩阵不一致：${spectrumTracks[index].title}",
                        expected.values,
                        spectrum.values,
                    )
                }
            }
        }
    }
}