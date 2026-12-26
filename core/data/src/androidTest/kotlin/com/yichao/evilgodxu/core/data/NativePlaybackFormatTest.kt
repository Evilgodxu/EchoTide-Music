package com.yichao.evilgodxu.core.data

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.codec.NativeCodec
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 不依赖平台解码器的格式在模拟器上的端到端播放验收。
 *
 * 默认夹具由 tools/testdata/generate-playback.py 生成（默认合成源，无外部歌曲依赖）并推到
 * external files 的 playback/ 目录；APE 需额外提供 MAC.exe 才会生成。
 * 每个文件都要求走自研解码核起播、中途定位后继续推进、定位到曲末后自然播完。
 * 有损核只在编入有损核的构建里存在（Debug 带 -Pechotide.lossyCodecs=true），未编入时跳过这三组。
 */
@RunWith(AndroidJUnit4::class)
class NativePlaybackFormatTest {

    @Test
    fun `所有不依赖平台的格式都能起播定位并播完`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.getExternalFilesDir(null), "playback")
        val filter = InstrumentationRegistry.getArguments().getString("fixtures").orEmpty()
            .split(',').map(String::trim).filter(String::isNotEmpty)
        val selected = CASES
            .filter { !it.lossy || NativeCodec.lossyCodecsBuilt }
            .filter { filter.isEmpty() || it.name in filter }
        val missing = selected.map { it.name }.filterNot { File(dir, it).isFile }
        // 显式点名某组夹具时缺失必须报错；全量验收允许只跑本地已生成的格式（如无 MAC.exe 时无 APE）
        assertTrue("指定播放夹具缺失：$missing", filter.isEmpty() || missing.isEmpty())
        val cases = selected.filter { File(dir, it.name).isFile }
        assumeTrue("缺少播放夹具 $missing，先推到 ${dir.absolutePath}", cases.isNotEmpty())

        val failures = ArrayList<String>()
        for (case in cases) {
            val outcome = runCatching { playThrough(File(dir, case.name), case) }
            val detail = outcome.fold(
                onSuccess = { it },
                onFailure = { "FAIL ${it.javaClass.simpleName}: ${it.message}" },
            )
            println("PLAYBACK ${case.name} -> $detail")
            InstrumentationRegistry.getInstrumentation().sendStatus(1, android.os.Bundle().apply {
                putString("playback", "${case.name}: $detail")
            })
            if (outcome.isFailure) failures += "${case.name}: $detail"
        }
        assertTrue("失败 ${failures.size} 项：\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    private fun playThrough(file: File, case: Case): String {
        val errors = CopyOnWriteArrayList<String>()
        val decoders = CopyOnWriteArrayList<String>()
        val states = CopyOnWriteArrayList<EnginePlaybackState>()
        val outputSpec = AtomicReference<AudioStreamSpec?>(null)
        val engine = NativePlaybackEngine(
            context = InstrumentationRegistry.getInstrumentation().targetContext,
            gainEnabled = { false },
            trackOf = { null },
            exclusiveSession = { null },
            appVolume = { 1f },
            onOutputStreamChanged = { spec -> outputSpec.set(spec) },
            onExclusiveUnsupported = {},
            onExclusiveFailed = {},
            onRouteChanged = {},
            onSessionChanged = {},
            decoderFactory = { format ->
                InProcessDecoderFactory.create(format, DecoderPriority.NATIVE_FIRST)
            },
        )
        engine.addListener(object : EngineListener {
            override fun onPlaybackStateChanged(state: EnginePlaybackState) {
                states += state
            }

            override fun onAudioDecoderInitialized(decoderName: String) {
                decoders += decoderName
            }

            override fun onError(errorCodeName: String, message: String?, cause: Throwable?) {
                errors += "$errorCodeName: $message"
            }
        })
        try {
            return playSteps(file, case, engine, decoders, errors, outputSpec, states)
        } catch (failure: AssertionError) {
            throw AssertionError(
                "${failure.message} [${diagnostics(engine, errors, states, decoders)}]",
                failure,
            )
        } catch (failure: IllegalStateException) {
            throw AssertionError(
                "${failure.message} [${diagnostics(engine, errors, states, decoders)}]",
                failure,
            )
        } finally {
            engine.release()
            Thread.sleep(RELEASE_SETTLE_MS)
        }
    }

    private fun playSteps(
        file: File,
        case: Case,
        engine: NativePlaybackEngine,
        decoders: List<String>,
        errors: List<String>,
        outputSpec: AtomicReference<AudioStreamSpec?>,
        states: List<EnginePlaybackState>,
    ): String {
        val item = PlaybackQueueItem(
            mediaId = file.absolutePath,
            uri = Uri.fromFile(file).toString(),
            metadata = PlaybackMetadata(title = file.name, artist = ""),
        )
        val loaded = runBlocking { engine.load(listOf(item), 0, 0L, TimelineRepeatMode.OFF) }
        check(loaded) { "load 返回 false" }
        engine.setPlayWhenReady(true)

        await("起播推进") { engine.currentPositionMs() >= START_POSITION_MS }
        check(errors.isEmpty()) { "播放出错：$errors" }
        val decoder = decoders.firstOrNull() ?: error("未报告解码器")
        check(decoder == case.decoder) { "解码器为 $decoder，期望 ${case.decoder}" }
        val spec = outputSpec.get() ?: error("未上报输出规格")
        check(spec.isFloat && spec.bitWidth == 32) { "共享输出非 float32：$spec" }
        val duration = engine.currentDurationMs() ?: error("拿不到总时长")
        check(abs(duration - case.durationMs) <= DURATION_TOLERANCE_MS) {
            "总时长 $duration ms，期望 ${case.durationMs}±$DURATION_TOLERANCE_MS ms"
        }

        val middle = duration / 2
        check(runBlocking { engine.seekToMs(middle) }) { "定位到中点失败" }
        await("定位到中点") {
            engine.currentPositionMs() in (middle - SEEK_LAND_TOLERANCE_MS)..(middle + SEEK_LAND_TOLERANCE_MS)
        }
        val afterSeek = engine.currentPositionMs()
        await("定位后继续推进") { engine.currentPositionMs() >= afterSeek + POST_SEEK_ADVANCE_MS }

        val tail = (duration - TAIL_LEAD_MS).coerceAtLeast(0L)
        check(runBlocking { engine.seekToMs(tail) }) { "定位到曲末失败" }
        await("播到曲末进入 ENDED", END_TIMEOUT_MS) {
            engine.playbackState == EnginePlaybackState.ENDED
        }
        check(errors.isEmpty()) { "播放出错：$errors" }
        return "OK decoder=$decoder duration=$duration final=${engine.playbackState} states=$states"
    }

    private fun diagnostics(
        engine: NativePlaybackEngine,
        errors: List<String>,
        states: List<EnginePlaybackState>,
        decoders: List<String>,
    ): String = "pos=${engine.currentPositionMs()} dur=${engine.currentDurationMs()} " +
        "state=${engine.playbackState} playing=${engine.isPlaying} " +
        "states=$states decoders=$decoders errors=$errors"

    private fun await(what: String, timeoutMs: Long = STEP_TIMEOUT_MS, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(POLL_MS)
        }
        throw AssertionError("超时等待：$what")
    }

    private data class Case(
        val name: String,
        val decoder: String,
        val durationMs: Long,
        val lossy: Boolean = false,
    )

    private companion object {
        const val PCM = "echotide.pcm.decoder"
        const val AIFF = "echotide.aiff.decoder"
        const val FLAC = "echotide.flac.decoder"
        const val ALAC = "echotide.alac.decoder"
        const val APE = "echotide.ape.decoder"
        const val MP3 = "echotide.mp3.decoder"
        const val OPUS = "echotide.opus.decoder"
        const val AAC = "echotide.aac.decoder"

        const val CLIP_MS = 15_000L
        const val FULL_APE_MS = 255_240L
        const val DURATION_TOLERANCE_MS = 1_500L
        const val START_POSITION_MS = 500L
        const val SEEK_LAND_TOLERANCE_MS = 1_000L
        const val POST_SEEK_ADVANCE_MS = 250L
        const val TAIL_LEAD_MS = 900L
        const val STEP_TIMEOUT_MS = 8_000L
        // APE 等粗粒度帧格式定位会回退到帧首再播到尾，排空按已写帧数模拟，需留足两段帧长
        const val END_TIMEOUT_MS = 15_000L
        const val POLL_MS = 25L
        const val RELEASE_SETTLE_MS = 300L

        val CASES = listOf(
            Case("01-wav-pcm16.wav", PCM, CLIP_MS),
            Case("02-wav-pcm24.wav", PCM, CLIP_MS),
            Case("03-wav-pcm32.wav", PCM, CLIP_MS),
            Case("04-wav-float32.wav", PCM, CLIP_MS),
            Case("05-wav-pcm8.wav", PCM, CLIP_MS),
            Case("06-wav-pcm24-mono.wav", PCM, CLIP_MS),
            Case("07-aiff-pcm8.aiff", PCM, CLIP_MS),
            Case("08-aiff-pcm16.aiff", PCM, CLIP_MS),
            Case("09-aiff-pcm24.aiff", PCM, CLIP_MS),
            Case("10-aiff-pcm32.aiff", PCM, CLIP_MS),
            Case("11-aifc-sowt16.aifc", PCM, CLIP_MS),
            Case("12-aifc-fl32.aifc", PCM, CLIP_MS),
            Case("13-aifc-fl64.aifc", PCM, CLIP_MS),
            Case("14-aifc-ulaw.aifc", AIFF, CLIP_MS),
            Case("15-aifc-alaw.aifc", AIFF, CLIP_MS),
            Case("16-aifc-ima4.aifc", AIFF, CLIP_MS),
            Case("17-flac-16.flac", FLAC, CLIP_MS),
            Case("18-flac-24.flac", FLAC, CLIP_MS),
            Case("19-flac-ogg.oga", FLAC, CLIP_MS),
            Case("20-alac-16.m4a", ALAC, CLIP_MS),
            Case("21-alac-24.m4a", ALAC, CLIP_MS),
            Case("22-ape-16-normal.ape", APE, FULL_APE_MS),
            Case("23-ape-24-normal.ape", APE, FULL_APE_MS),
            Case("24-ape-24-high.ape", APE, FULL_APE_MS),
            Case("25-ape-8-mono.ape", APE, FULL_APE_MS),
            Case("26-mp3-320.mp3", MP3, CLIP_MS, lossy = true),
            Case("27-mp3-128-44k.mp3", MP3, CLIP_MS, lossy = true),
            Case("28-opus-128.opus", OPUS, CLIP_MS, lossy = true),
            Case("29-opus-128.mka", OPUS, CLIP_MS, lossy = true),
            Case("30-aac-256.m4a", AAC, CLIP_MS, lossy = true),
            Case("31-aac-128.aac", AAC, CLIP_MS, lossy = true),
            Case("32-aac-128-3gp.3gp", AAC, CLIP_MS, lossy = true),
            Case("33-flac-24.mka", FLAC, CLIP_MS),
            Case("34-alac-24.mka", ALAC, CLIP_MS),
        )
    }
}