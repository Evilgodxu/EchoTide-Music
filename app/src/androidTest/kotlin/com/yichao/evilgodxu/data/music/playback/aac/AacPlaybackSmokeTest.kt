package com.yichao.evilgodxu.data.music.playback.aac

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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 真机播放冒烟：ADTS 与 MP4 两条容器路径都必须由进程内 AAC 渲染器接管。 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class AacPlaybackSmokeTest {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Test
    fun `ADTS 的 AAC-LC 由进程内渲染器接管并推进进度`() {
        assertRendererTakesOver("audio/aac-lc-mono48.aac", "aac-playback-smoke.aac")
    }

    @Test
    fun `MP4 的 AAC-LC 由进程内渲染器接管并推进进度`() {
        assertRendererTakesOver("audio/aac-lc-stereo44.m4a", "aac-playback-smoke.m4a")
    }

    private fun assertRendererTakesOver(assetPath: String, cacheName: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.cacheDir, cacheName).apply {
            writeBytes(instrumentation.context.assets.open(assetPath).use { it.readBytes() })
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

            val renderer = onMain {
                (0 until player.rendererCount)
                    .map { player.getRenderer(it) as BaseRenderer }
                    .first { it.name == "AacAudioRenderer" }
            }
            assertTrue(
                "AAC 轨道没有交给进程内渲染器，渲染器状态为 ${renderer.state}",
                renderer.state == Renderer.STATE_ENABLED || renderer.state == Renderer.STATE_STARTED,
            )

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
        const val OBSERVE_WINDOW_MS = 500L
        const val TIMEOUT_MS = 10_000L
        const val POLL_INTERVAL_MS = 20L
    }
}
