package com.yichao.evilgodxu.data.music.playback.aac

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 分析链路（MediaExtractor → 进程内解码）的 csd 形态与首帧解码。 */
@RunWith(AndroidJUnit4::class)
class AacAnalysisSmokeTest {

    @Test
    fun `MediaExtractor 的 csd 能解析出 LC 配置`() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.cacheDir, "aac-analysis.m4a").apply {
            writeBytes(
                instrumentation.context.assets.open("audio/aac-lc-stereo44.m4a").use { it.readBytes() },
            )
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val index = (0 until extractor.trackCount).first { index ->
                extractor.getTrackFormat(index)
                    .getString(MediaFormat.KEY_MIME)
                    .orEmpty()
                    .startsWith("audio/")
            }
            val format = extractor.getTrackFormat(index)
            extractor.selectTrack(index)
            val csd = format.getByteBuffer("csd-0")
            assertNotNull("AAC 轨道应带 csd-0", csd)
            val config = AacSpecificConfig.parse(ByteArray(csd!!.remaining()).also { csd.get(it) })
            assertNotNull("csd 应能解析为 AAC-LC", config)
            assertTrue(config!!.sampleRate > 0)
            assertTrue(config.channelCount in 1..2)

            val frame = ByteArray(8192)
            val size = extractor.readSampleData(ByteBuffer.wrap(frame), 0)
            assertTrue("应能读到一帧", size > 0)
            AacNativeDecoder(config).use { decoder ->
                decoder.decode(frame, size)
                assertTrue(decoder.sampleCount > 0)
            }
        } finally {
            extractor.release()
            file.delete()
        }
    }
}
