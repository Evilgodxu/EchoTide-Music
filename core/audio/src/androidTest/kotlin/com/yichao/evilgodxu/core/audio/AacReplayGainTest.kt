package com.yichao.evilgodxu.core.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.ReplayGainAnalyzer
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AAC 各档的响度冒烟：HE-AAC v2 的核心是单声道、靠 PS 还原双声道，
 * 声道数必须跟解码核报的实际输出走，否则响度计按错声道数读交织数据。
 *
 * 夹具放 bench/，缺了就跳过——真机夹具不进仓库。
 */
@RunWith(AndroidJUnit4::class)
class AacReplayGainTest {

    @Test
    fun `各档都能算出响度`() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
            .getExternalFilesDir(null)
        val report = StringBuilder()
        val failures = mutableListOf<String>()
        FIXTURES.forEach { name ->
            val file = File(base, "bench/$name")
            if (!file.isFile) {
                report.line("$name 缺少夹具，跳过")
            } else {
                val track = MusicTrack(
                    id = 8L,
                    path = file.path,
                    audioUri = "file:${file.path}",
                    title = name,
                    artist = "冒烟",
                    duration = 255_000L,
                    albumId = 0L,
                )
                val measured = runBlocking { ReplayGainAnalyzer.analyze(track) }
                if (measured == null) {
                    failures += "$name 算不出响度"
                } else if (measured.loudnessLufs !in -60.0..0.0 || measured.peak !in 0.0..2.0) {
                    // 音乐素材不该落在数字静音之外；峰值可过满刻度（解码核给浮点，过冲不裁），
                    // 越界说明声道或位深读错了
                    failures += "$name 数值越界：${measured.loudnessLufs} LUFS / ${measured.peak}"
                } else {
                    report.line(
                        String.format(
                            Locale.ROOT,
                            "%s  %.1f LUFS  增益 %+.1f dB  峰值 %.3f",
                            name,
                            measured.loudnessLufs,
                            measured.gainDb,
                            measured.peak,
                        ),
                    )
                }
            }
        }
        val text = report.toString()
        File(base, "aac-replaygain.txt").writeText(text)
        text.lineSequence().forEach { println("AAC-RG $it") }
        check(failures.isEmpty()) { failures.joinToString("；") }
    }

    private fun StringBuilder.line(text: String) {
        append(text).append('\n')
    }

    private companion object {
        /** LC、HE-AAC v1（SBR）、HE-AAC v2（SBR+PS）三档都要能算 */
        val FIXTURES = listOf(
            "02-AAC-LC-128k-44k.aac",
            "03-HE-AACv2-64k.aac",
            "04-HE-AACv1-96k.aac",
            "05-AAC-LC-128k-48k.aac",
        )
    }
}