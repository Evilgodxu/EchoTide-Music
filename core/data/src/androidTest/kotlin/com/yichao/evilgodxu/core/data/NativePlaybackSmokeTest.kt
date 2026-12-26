package com.yichao.evilgodxu.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.engine.TimelineRepeatMode
import com.yichao.evilgodxu.core.audio.pipeline.DecoderPriority
import com.yichao.evilgodxu.core.audio.pipeline.InProcessDecoderFactory
import com.yichao.evilgodxu.core.audio.stream.AudioStreamSpec
import com.yichao.evilgodxu.core.data.playback.engine.EngineListener
import com.yichao.evilgodxu.core.data.playback.engine.EnginePlaybackState
import com.yichao.evilgodxu.core.data.playback.engine.NativePlaybackEngine
import com.yichao.evilgodxu.core.data.playback.queue.PlaybackMetadata
import com.yichao.evilgodxu.core.data.playback.queue.PlaybackQueueItem
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 自研播放引擎真机冒烟：直接驱动生产装配（NativePlaybackEngine）播放夹具文件，
 * 观察状态、解码器、进度与错误，不依赖界面。
 */
@RunWith(AndroidJUnit4::class)
class NativePlaybackSmokeTest {

    @Test
    fun smokeAllFormats() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val dir = File("/sdcard/emutest")
        val files = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
        org.junit.Assume.assumeTrue("夹具目录 $dir 为空，跳过真机冒烟", files.isNotEmpty())

        val failures = mutableListOf<String>()
        for (priority in DecoderPriority.entries) {
            for (file in files) {
                val result = playOne(context, file, priority)
                instrumentation.sendStatus(1, android.os.Bundle().apply { putString("result", result) })
                if (!result.startsWith("OK")) failures += result
            }
        }
        if (failures.isNotEmpty()) {
            throw AssertionError(failures.joinToString("\n"))
        }
    }

    private fun playOne(context: android.content.Context, file: File, priority: DecoderPriority): String {
        val errors = mutableListOf<String>()
        val decoders = mutableListOf<String>()
        val states = mutableListOf<String>()
        var outputSpec: AudioStreamSpec? = null
        val engine = NativePlaybackEngine(
            context = context,
            gainEnabled = { false },
            trackOf = { null },
            exclusiveSession = { null },
            appVolume = { 1f },
            onOutputStreamChanged = { spec -> outputSpec = spec },
            onExclusiveUnsupported = {},
            onExclusiveFailed = {},
            onRouteChanged = {},
            onSessionChanged = {},
            decoderFactory = { format -> InProcessDecoderFactory.create(format, priority) },
        )
        engine.addListener(object : EngineListener {
            override fun onPlaybackStateChanged(state: EnginePlaybackState) {
                synchronized(states) { states += state.name }
            }

            override fun onAudioDecoderInitialized(decoderName: String) {
                synchronized(decoders) { decoders += decoderName }
            }

            override fun onError(errorCodeName: String, message: String?, cause: Throwable?) {
                synchronized(errors) { errors += "$errorCodeName: $message (${cause?.stackTraceToString()})" }
            }
        })
        var position0 = 0L
        var position1 = 0L
        try {
            val item = PlaybackQueueItem(
                mediaId = file.absolutePath,
                uri = android.net.Uri.fromFile(file).toString(),
                metadata = PlaybackMetadata(title = file.name, artist = ""),
            )
            val loaded = runBlocking { engine.load(listOf(item), 0, 0L, TimelineRepeatMode.ONE) }
            if (!loaded) return "FAIL ${file.name}: load=false states=$states"
            engine.setPlayWhenReady(true)
            Thread.sleep(500)
            position0 = engine.currentPositionMs()
            Thread.sleep(1500)
            position1 = engine.currentPositionMs()
            val state = engine.playbackState
            val playing = engine.isPlaying
            val dec = synchronized(decoders) { decoders.toList() }
            val err = synchronized(errors) { errors.toList() }
            val st = synchronized(states) { states.toList() }
            val out = outputSpec
            val sharedFloat = out != null && out.isFloat && out.bitWidth == 32
            return if (err.isEmpty() && position1 > position0 + 500 && sharedFloat) {
                "OK [$priority] ${file.name}: decoders=$dec output=$out pos=$position0->$position1"
            } else {
                "FAIL [$priority] ${file.name}: decoders=$dec output=$out state=$state playing=$playing pos=$position0->$position1 states=$st errors=$err"
            }
        } finally {
            engine.release()
            Thread.sleep(300)
        }
    }
}