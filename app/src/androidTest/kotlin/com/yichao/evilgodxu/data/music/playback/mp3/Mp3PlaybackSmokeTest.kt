package com.yichao.evilgodxu.data.music.playback.mp3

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
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机播放冒烟：装配与线上同一条（`AudioOnlyRenderersFactory` + `PcmAudioSink`），
 * 只把曲目换成一段 128 kbps 立体声 MP3。
 *
 * 判定看三件事：进入 READY、音频轨确实由进程内渲染器接管（首渲染器处于启用态）、
 * 进度在观察窗内推进。播放器只在主线程上访问，测试线程取快照一律回主线程。
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class Mp3PlaybackSmokeTest {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Test
    fun `进程内 MP3 渲染器接管播放并推进进度`() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.cacheDir, "mp3-playback-smoke.mp3").apply {
            writeBytes(
                instrumentation.context.assets.open("audio/mp3-m1-44100-bass-transient.mp3")
                    .use { it.readBytes() },
            )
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
                    // 冒烟只验解码与输出链路，音频焦点交给测试环境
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

            // 进程内解码器一律排在系统之前，具体第几个取决于格式：取启用中的那个
            val renderers = onMain { (0 until player.rendererCount).map { player.getRenderer(it) } }
            val enabled = renderers.filterIsInstance<BaseRenderer>().filter {
                it.state == Renderer.STATE_ENABLED || it.state == Renderer.STATE_STARTED
            }
            assertEquals("应只有一个渲染器接管音频轨", 1, enabled.size)
            val renderer = enabled.single()
            assertEquals("接管播放的应是进程内 MP3 实现", "Mp3AudioRenderer", renderer.name)
            assertEquals("该渲染器应是音频轨", C.TRACK_TYPE_AUDIO, renderer.trackType)

            val startPositionMs = onMain { player.currentPosition }
            Thread.sleep(OBSERVE_WINDOW_MS)
            val endPositionMs = onMain { player.currentPosition }
            assertTrue(
                "进度没有推进：$startPositionMs ms → $endPositionMs ms",
                endPositionMs - startPositionMs >= OBSERVE_WINDOW_MS / 2,
            )
        } finally {
            onMain { player.release() }
            file.delete()
        }
    }

    private fun awaitPlaybackState(player: ExoPlayer, state: Int) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (true) {
            val snapshot = onMain { player.playbackState to player.playerError }
            snapshot.second?.let { throw AssertionError("播放失败：$it") }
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
        const val OBSERVE_WINDOW_MS = 1_000L
        const val TIMEOUT_MS = 10_000L
        const val POLL_INTERVAL_MS = 20L
    }
}
