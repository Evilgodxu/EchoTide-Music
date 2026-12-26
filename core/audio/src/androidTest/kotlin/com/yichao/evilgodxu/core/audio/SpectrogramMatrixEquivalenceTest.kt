package com.yichao.evilgodxu.core.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.Spectrogram
import com.yichao.evilgodxu.core.audio.analysis.SpectrogramDecoder
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 无损容器端到端频谱矩阵对照：同一段源音频编成不同无损封装，解出的频谱矩阵应一致。
 * 逐列内容比对能抓出解码丢帧、乱序或声道错位这类只看列数和统计量发现不了的问题。
 */
@RunWith(AndroidJUnit4::class)
class SpectrogramMatrixEquivalenceTest {

    @Test
    fun `同源无损容器频谱矩阵一致`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val names = listOf(
            "41-AIFF-16bit.aiff",
            "44-AIFC-sowt16.aifc",
            "42-AIFF-24bit.aiff",
            "43-AIFF-32bit.aiff",
            "50-APE-16bit-normal.ape",
            "51-APE-24bit-normal.ape",
            "54-APE-24bit-high.ape",
        )
        val matrices = names.associateWith { name ->
            val file = File(context.getExternalFilesDir(null), "bench/$name")
            assertTrue("缺少夹具 ${file.absolutePath}", file.isFile)
            decode(file)
        }

        // 同一 16bit 采样分别装在大端 AIFF 与小端 AIFC：整数解码路径应逐字节相同
        assertSameMatrix("AIFF16 与 AIFC sowt16", matrices.getValue("41-AIFF-16bit.aiff"), matrices.getValue("44-AIFC-sowt16.aifc"))
        // 24bit 与左移 8 位后的 32bit：内部左对齐表示相同，频谱矩阵也应逐字节相同
        assertSameMatrix("AIFF24 与 AIFF32", matrices.getValue("42-AIFF-24bit.aiff"), matrices.getValue("43-AIFF-32bit.aiff"))
        // APE 走并行解码直出 FLOAT，与线性 AIFF 的浮点换算在极低位可能有舍入差，
        // 允许极少数边界样本差一档；若并行乱序或丢帧，差异会是整片甚至整列
        assertCloseMatrix("APE16 与 AIFF16", matrices.getValue("50-APE-16bit-normal.ape"), matrices.getValue("41-AIFF-16bit.aiff"))
        assertCloseMatrix("APE24 与 AIFF24", matrices.getValue("51-APE-24bit-normal.ape"), matrices.getValue("42-AIFF-24bit.aiff"))
        // 同一 APE 编码内容的普通与高压缩等级：解码核必须逐字节还原同一份 PCM
        assertSameMatrix(
            "APE24 普通与高压缩",
            matrices.getValue("51-APE-24bit-normal.ape"),
            matrices.getValue("54-APE-24bit-high.ape"),
        )
    }

    private fun decode(file: File): Spectrogram = runBlocking {
        withContext(Dispatchers.Default) {
            val track = MusicTrack(
                id = 1L,
                path = file.absolutePath,
                audioUri = "file:${file.absolutePath}",
                title = file.name,
                artist = "矩阵等价",
                duration = 255_000L,
                albumId = 0L,
            )
            SpectrogramDecoder.decode(track) ?: error("未出图：${file.name}")
        }
    }

    private fun assertSameMatrix(label: String, expected: Spectrogram, actual: Spectrogram) {
        assertEquals("$label 列数", expected.columns, actual.columns)
        assertEquals("$label 行数", expected.rows, actual.rows)
        assertEquals("$label 采样率", expected.sampleRate, actual.sampleRate)
        assertArrayEquals("$label 矩阵", expected.values, actual.values)
    }

    private fun assertCloseMatrix(label: String, expected: Spectrogram, actual: Spectrogram) {
        assertEquals("$label 列数", expected.columns, actual.columns)
        assertEquals("$label 行数", expected.rows, actual.rows)
        assertEquals("$label 采样率", expected.sampleRate, actual.sampleRate)
        var differing = 0
        var worst = 0
        for (index in expected.values.indices) {
            val diff = abs(expected.values[index].toInt() - actual.values[index].toInt())
            if (diff != 0) {
                differing++
                if (diff > worst) worst = diff
            }
        }
        val total = expected.values.size.toLong()
        val fraction = differing.toDouble() / total
        assertTrue("$label 最大差 $worst 超过一档", worst <= 1)
        assertTrue("$label 差异点占比 $fraction 过高（$differing/$total）", fraction < 0.005)
    }
}