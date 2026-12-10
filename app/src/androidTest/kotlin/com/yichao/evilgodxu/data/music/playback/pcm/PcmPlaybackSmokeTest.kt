package com.yichao.evilgodxu.data.music.playback.pcm

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.data.music.playback.AudioExtractorsFactory
import com.yichao.evilgodxu.data.music.playback.AudioMediaSourceFactory
import com.yichao.evilgodxu.data.music.playback.AudioOnlyRenderersFactory
import com.yichao.evilgodxu.data.music.playback.PcmAudioSink
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * WAV / AIFF 真机冒烟：装配与线上同一条，夹具是 2.5 秒的 16 位立体声正弦。
 *
 * 判定三件事：进入 READY、解析结果确为线性 PCM（不被系统解码器接管）、观察窗内进度推进。
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PcmPlaybackSmokeTest {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Test
    fun `WAV 直通播放并推进进度`() {
        playAndVerify(
            asset = "audio/conformance-tone.wav",
            expectedPcmEncoding = C.ENCODING_PCM_16BIT,
        )
    }

    @Test
    fun `AIFF 直通播放并推进进度`() {
        playAndVerify(
            asset = "audio/conformance-tone.aiff",
            expectedPcmEncoding = C.ENCODING_PCM_16BIT_BIG_ENDIAN,
        )
    }

    private fun playAndVerify(asset: String, expectedPcmEncoding: Int) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.cacheDir, asset.substringAfterLast('/')).apply {
            writeBytes(instrumentation.context.assets.open(asset).use { it.readBytes() })
        }
        val sink = PcmAudioSink(C.ENCODING_PCM_FLOAT, preferLowLatency = { false })
        val player = onMain {
            ExoPlayer.Builder(
                context,
                AudioOnlyRenderersFactory(context, sink),
                AudioMediaSourceFactory(DefaultDataSource.Factory(context), AudioExtractorsFactory()),
            )
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    // 冒烟只验解析与输出链路，音频焦点交给测试环境
                    false,
                )
                .build()
        }
        try {
            onMain {
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                player.prepare()
                player.play()
            }

            awaitPlaybackState(player, Player.STATE_READY)

            val outputFormat = onMain {
                player.currentTracks.groups
                    .firstOrNull { it.type == C.TRACK_TYPE_AUDIO }
                    ?.getTrackFormat(0)
            }
            assertNotNull("没有音频轨道", outputFormat)
            assertEquals("audio/raw", outputFormat!!.sampleMimeType)
            assertEquals(expectedPcmEncoding, outputFormat.pcmEncoding)

            val startPositionMs = onMain { player.currentPosition }
            Thread.sleep(OBSERVE_WINDOW_MS)
            val endPositionMs = onMain { player.currentPosition }
            assertTrue(
                "进度没有推进：$startPositionMs ms → $endPositionMs ms",
                endPositionMs - startPositionMs >= OBSERVE_WINDOW_MS / 2,
            )
            assertTrue("播放窗口内就结束了", !onMain { player.playbackState == Player.STATE_ENDED })
        } finally {
            onMain { player.release() }
            file.delete()
        }
    }

    private fun awaitPlaybackState(player: ExoPlayer, state: Int) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (true) {
            val snapshot = onMain { player.playbackState to player.playerError }
            snapshot.second?.let { throw AssertionError("播放失败：$it", it) }
            if (snapshot.first == state) return
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("$TIMEOUT_MS ms 内没有进入状态 $state，当前为 ${snapshot.first}")
            }
            Thread.sleep(POLL_INTERVAL_MS)
        }
    }

    /** 播放器只允许在创建它的线程上访问 */
    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<T>()
        val failure = AtomicReference<Throwable>()
        val latch = CountDownLatch(1)
        check(
            mainHandler.post {
                try {
                    result.set(block())
                } catch (error: Throwable) {
                    failure.set(error)
                } finally {
                    latch.countDown()
                }
            },
        ) { "主线程任务提交失败" }
        check(latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) { "主线程操作超时" }
        failure.get()?.let { throw it }
        return result.get()
    }

    private companion object {
        const val OBSERVE_WINDOW_MS = 2_000L
        const val TIMEOUT_MS = 10_000L
        const val POLL_INTERVAL_MS = 20L
    }
}
