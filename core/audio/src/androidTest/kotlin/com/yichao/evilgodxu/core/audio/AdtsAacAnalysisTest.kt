package com.yichao.evilgodxu.core.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.SpectrogramDecoder
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 裸 ADTS 流的分析冒烟：容器交出的样本带 7/9 字节帧头，
 * 必须按 ADTS 交给解码核，按裸访问单元喂会整片解不出来、出不了图。
 *
 * 夹具放 bench/，缺了就跳过——真机夹具不进仓库。
 */
@RunWith(AndroidJUnit4::class)
class AdtsAacAnalysisTest {

    @Test
    fun `裸 ADTS 能出频谱`() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
            .getExternalFilesDir(null)
        FIXTURES.forEach { name ->
            val file = File(base, "bench/$name")
            if (!file.isFile) return@forEach
            val track = MusicTrack(
                id = 7L,
                path = file.path,
                audioUri = "file:${file.path}",
                title = name,
                artist = "冒烟",
                duration = 255_000L,
                albumId = 0L,
            )
            val spectrogram = runBlocking {
                withContext(Dispatchers.Default) { SpectrogramDecoder.decode(track) }
            }
            check(spectrogram != null) { "$name 未出图" }
            check(spectrogram.columns > 0) { "$name 矩阵为空" }
        }
    }

    private companion object {
        /** LC 与 HE-AAC v2（SBR+PS）各一份，后者还会让采样率翻倍 */
        val FIXTURES = listOf("02-AAC-LC-128k-44k.aac", "03-HE-AACv2-64k.aac")
    }
}