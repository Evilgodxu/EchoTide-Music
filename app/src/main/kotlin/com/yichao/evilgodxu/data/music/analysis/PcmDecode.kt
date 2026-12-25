package com.yichao.evilgodxu.data.music.analysis

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.yichao.evilgodxu.data.music.playback.audio.InProcessAudioDecoders
import com.yichao.evilgodxu.data.music.playback.aac.AacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.aac.AacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.alac.AlacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.alac.AlacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.ape.ApeNativeDecoder
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.NativeCodec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AiffCompressedStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.ApeStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.aiff.AiffContainer
import com.yichao.evilgodxu.data.music.playback.container.ape.ApeContainer
import com.yichao.evilgodxu.data.music.playback.container.packetCapacityOf
import com.yichao.evilgodxu.data.music.playback.flac.FlacNativeDecoder
import com.yichao.evilgodxu.data.music.playback.flac.FlacSpecificConfig
import com.yichao.evilgodxu.data.music.playback.mp3.Mp3NativeDecoder
import com.yichao.evilgodxu.data.music.playback.opus.OpusNativeDecoder
import com.yichao.evilgodxu.data.music.playback.opus.OpusSpecificConfig
import com.yichao.evilgodxu.data.music.playback.pcm.PcmNativeDecoder
import com.yichao.evilgodxu.data.music.playback.pipeline.FileRandomAccessSource
import com.yichao.evilgodxu.utils.ignoreFailure
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * 解码输出交给谁，只此一个口子。
 *
 * 频谱与响度两条分析共用同一套解码循环，差别全在这里：
 * 频谱把 PCM 切成整窗后做 FFT，响度把 PCM 喂给 K 加权计量。
 */
internal interface PcmTarget {

    /** 解码器声明的采样率；SBR 或容器声明不符时会中途改 */
    fun onSampleRate(rate: Int)

    suspend fun accept(buffer: ByteBuffer, offset: Int, size: Int, channels: Int, encoding: Int)

    /** 收尾清仓，默认无事可做 */
    suspend fun flush() = Unit
}

/**
 * 整曲解码：选解码核、推进到 PCM、按块交出，不关心下游拿它做什么。
 *
 * 三条路径都只是「PCM 从哪来」：
 * - 平台解码器（Vorbis 等自建核接不下的格式）
 * - 容器逐帧 + 自建核（MP3 / Opus / ALAC）
 * - 裸 FLAC 直接喂核（不需要容器的逐帧前进）
 */
internal object PcmDecode {

    // ALAC MIME，系统无组件时自研接管
    private const val MIME_ALAC = "audio/alac"

    private const val CODEC_TIMEOUT_US = 10_000L
    // 输入非阻塞轮询，喂满内部队列即取输出
    private const val INPUT_POLL_TIMEOUT_US = 0L
    // 已有输入在途时只取就绪输出，不占满超时
    private const val OUTPUT_POLL_TIMEOUT_US = 0L
    // 进程内解码的帧缓冲起始容量，超出即扩容
    private const val INITIAL_FRAME_BYTES = 64 * 1024
    // Ogg Opus 单包上限 1275 字节，给足余量
    private const val INITIAL_PACKET_BYTES = 8 * 1024
    // 裸 PCM 的读缓冲起始容量，按容器单次给出的块自动扩容
    private const val INITIAL_PCM_BYTES = 256 * 1024
    // 并行解码的线程上限，ALAC 与 APE 同档
    private const val DECODE_PARALLEL_PARTS = 8
    // 待解帧队列深度，兼作取帧协程最多领先多少帧
    private const val DECODE_JOB_QUEUE = 8
    // 单帧 PCM 输出起始容量，高采样率或多声道按实际长度就地扩
    private const val DECODE_OUTPUT_BYTES = 64 * 1024
    // 核报「位流在解出预期内容之前结束」：帧跨在窗口外，该续读而不是跳帧
    private const val STREAM_TRUNCATED = -2
    // 探测 Ogg FLAC 映射头要看的字节数，足够跨过首页页头与段表
    private const val OGG_FLAC_PROBE_BYTES = 1024
    // AIFF 容器标识：FORM + 尺寸 + AIFF/AIFC
    private const val AIFF_HEADER_BYTES = 12
    // APE 描述符通常就在文件头，先读一小窗；仅 ID3v2 顶头时才放大到扫描上限
    private const val APE_PROBE_BYTES = 4 * 1024
    // APE 头前可能带 ID3v2/垃圾，扫描上限 1 MiB
    private const val SCAN_LIMIT_BYTES = 1024 * 1024

    /**
     * 解整条音轨并交给 [target]。
     * 没有可用解码器返回 false——只有 ALAC 允许这种收场，其余格式会抛异常给上层。
     */
    suspend fun drain(
        extractor: MediaExtractor,
        format: MediaFormat,
        mime: String,
        path: String,
        target: PcmTarget,
        mono: Boolean = false,
    ): Boolean {
        // 进程内优先，与播放侧的渲染器顺序一致
        // 自建核不接管（无 csd 或参数不支持）才回退平台解码器
        val selfDecoder = inProcessDecoder(format, mime, path, mono)
        if (selfDecoder != null) {
            if (selfDecoder is FlacNativeDecoder && isRawFlac(path)) {
                drainFlacStream(path, selfDecoder, target)
            } else if (selfDecoder is AlacNativeDecoder) {
                drainAlacParallel(extractor, selfDecoder, target)
            } else if (selfDecoder is OpusNativeDecoder && isOggOpus(path)) {
                drainOggOpus(path, selfDecoder, target)
            } else {
                drainInProcess(extractor, selfDecoder, target)
            }
            return true
        }
        // 裸 PCM 不经解码器：平台那边的 audio/raw 只是把字节从一双手搬到另一双手
        if (isRawPcm(format, mime)) {
            drainRawPcm(extractor, format, target)
            return true
        }
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 1)
        val platformDecoder = openPlatformDecoder(format, mime) ?: return false
        try {
            drainCodec(platformDecoder, extractor, channels, target)
        } finally {
            ignoreFailure { platformDecoder.stop() }
            ignoreFailure { platformDecoder.release() }
        }
        return true
    }

    // 回退路径：只有 alac 允许"解不了"收场，其余创建失败即算错误
    private fun openPlatformDecoder(format: MediaFormat, mime: String): MediaCodec? {
        // 先按浮点要一次：有损核内部就是浮点，平台肯给就少一次 16 位量化
        tryOpenPlatformDecoder(format, mime, PcmFormat.ENCODING_FLOAT, fatal = false)?.let { return it }
        // 浮点被拒（部分核不认这个键）退回 16 位；这一次的失败才算真的缺解码器
        return tryOpenPlatformDecoder(format, mime, PcmFormat.ENCODING_16BIT, fatal = true)
    }

    private fun tryOpenPlatformDecoder(
        format: MediaFormat,
        mime: String,
        pcmEncoding: Int,
        fatal: Boolean,
    ): MediaCodec? {
        val codec = try {
            InProcessAudioDecoders.create(mime)
        } catch (e: Exception) {
            if (mime == MIME_ALAC) return null else throw e
        }
        return try {
            // 输出编码只是请求，实际以 INFO_OUTPUT_FORMAT_CHANGED 回报的为准（见 drainCodec）
            val requested = MediaFormat(format)
            requested.setInteger(MediaFormat.KEY_PCM_ENCODING, pcmEncoding)
            codec.configure(requested, null, null, 0)
            codec.start()
            codec
        } catch (e: Exception) {
            // 配置或启动失败，先释放；浮点那一轮失败只当不支持，最后一轮才向上抛
            ignoreFailure { codec.release() }
            if (fatal && mime != MIME_ALAC) throw e else null
        }
    }

    /**
     * 裸 PCM（WAV 等）：容器交出的就是解码结果，直接读给下游。
     * 平台 audio/raw 解码器是直通，120 秒立体声要多搬 21 MB，实测 0.67 s 全是白费。
     */
    private suspend fun drainRawPcm(
        extractor: MediaExtractor,
        format: MediaFormat,
        target: PcmTarget,
    ) {
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 1)
        val encoding = PcmFormat.encodingOf(format)
        format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0).takeIf { it > 0 }?.let(target::onSampleRate)
        var buffer = ByteBuffer.allocateDirect(INITIAL_PCM_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        while (true) {
            coroutineContext.ensureActive()
            val sampleSize = extractor.sampleSize.toInt()
            if (sampleSize < 0) break
            if (sampleSize > buffer.capacity()) {
                buffer = ByteBuffer.allocateDirect(sampleSize).order(ByteOrder.LITTLE_ENDIAN)
            }
            val size = extractor.readSampleData(buffer, 0)
            if (size > 0) target.accept(buffer, 0, size, channels, encoding)
            extractor.advance()
        }
        target.flush()
    }

    // 只有容器明确给出样本格式时才敢绕过解码器：24bit/浮点 WAV 的解释全靠这个键
    private fun isRawPcm(format: MediaFormat, mime: String): Boolean =
        MediaFormat.MIMETYPE_AUDIO_RAW.equals(mime, ignoreCase = true) &&
            format.containsKey(MediaFormat.KEY_PCM_ENCODING)

    /**
     * 按容器参数选解码核；不认识的格式返回 null，由上层放弃接管。
     * MP3 没有 csd，参数就在 Format 里；其余格式从 csd-0 解析。
     * 有损核默认不编进包，MP3 / AAC / Opus 在那种构建里一律返回 null，分析改走平台解码器。
     */
    private fun inProcessDecoder(
        format: MediaFormat,
        mime: String,
        path: String,
        mono: Boolean,
    ): InProcessDecoder? {
        if (isLossyMime(mime) && !NativeCodec.lossyCodecsBuilt) return null
        if (MediaFormat.MIMETYPE_AUDIO_MPEG.equals(mime, ignoreCase = true)) {
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
            return if (Mp3NativeDecoder.isSupported(sampleRate, channels)) {
                Mp3NativeDecoder(sampleRate, channels)
            } else {
                null
            }
        }
        if (MediaFormat.MIMETYPE_AUDIO_AAC.equals(mime, ignoreCase = true)) {
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
            if (sampleRate <= 0 || channels <= 0) return null
            // mp4 的 csd 是 esds 里的 ASC；裸 .aac 不保证给 csd，帧本身又是带头的 ADTS
            val csd = format.getByteBuffer("csd-0")
                ?.let { buffer -> ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) } }
            val adts = csd == null || isAdtsAac(path)
            if (!adts && !AacSpecificConfig.isSupported(csd)) return null
            return AacNativeDecoder(
                csd = csd,
                sampleRate = sampleRate,
                declaredChannels = channels,
                outputChannels = if (mono) 1 else 0,
                adtsHeaders = adts,
            )
        }
        val buffer = format.getByteBuffer("csd-0") ?: return null
        val csd = ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) }
        if (MediaFormat.MIMETYPE_AUDIO_OPUS.equals(mime, ignoreCase = true)) {
            return OpusSpecificConfig.parse(csd)?.let {
                // 分析只要单声道：让解码核降混，省一次 IMDCT 与一半 JNI 传输
                OpusNativeDecoder(it.channelCount, csd = csd, outputChannels = if (mono) 1 else 0)
            }
        }
        AlacSpecificConfig.parse(csd)?.let { return AlacNativeDecoder(it) }
        FlacSpecificConfig.parse(csd)?.let { return FlacNativeDecoder(it) }
        return null
    }

    /** 有自研核的三种有损格式 */
    private fun isLossyMime(mime: String): Boolean =
        MediaFormat.MIMETYPE_AUDIO_MPEG.equals(mime, ignoreCase = true) ||
            MediaFormat.MIMETYPE_AUDIO_AAC.equals(mime, ignoreCase = true) ||
            MediaFormat.MIMETYPE_AUDIO_OPUS.equals(mime, ignoreCase = true)

    // 主循环独占推进解码器并交出 PCM，不承担下游处理，两者可并行
    private suspend fun drainCodec(
        decoder: MediaCodec,
        extractor: MediaExtractor,
        containerChannels: Int,
        target: PcmTarget,
    ) {
        val info = MediaCodec.BufferInfo()
        var pcmEncoding = PcmFormat.ENCODING_16BIT
        var channels = containerChannels
        var inputEos = false
        var outputEos = false
        while (!outputEos) {
            // 保持可取消，离开页面即中止
            coroutineContext.ensureActive()
            // 喂入：能喂多少喂多少；喂不进说明输入队列已满
            var starved = inputEos
            if (!inputEos) {
                while (true) {
                    val inIndex = decoder.dequeueInputBuffer(INPUT_POLL_TIMEOUT_US)
                    if (inIndex < 0) {
                        starved = true
                        break
                    }
                    val sampleSize = extractor.sampleSize
                    if (sampleSize < 0) {
                        decoder.queueInputBuffer(
                            inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                        )
                        inputEos = true
                        starved = true
                        break
                    }
                    val inputBuffer = decoder.getInputBuffer(inIndex)!!
                    val size = extractor.readSampleData(inputBuffer, 0)
                    decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
            // 连续取到取空，背压挂起时缓冲仍归本线程
            while (true) {
                // 无输入可喂时才真正等一个输出，其余时候只取已就绪的，
                // 否则每轮都白等一个完整超时
                val timeout = if (starved) CODEC_TIMEOUT_US else OUTPUT_POLL_TIMEOUT_US
                val outIndex = decoder.dequeueOutputBuffer(info, timeout)
                // 取到一帧后转入非阻塞，把已就绪的输出一次取空
                starved = false
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // 规格以解码器为准，24bit 与 SBR 会改声明值
                    val outputFormat = decoder.outputFormat
                    pcmEncoding = PcmFormat.encodingOf(outputFormat)
                    outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
                        .takeIf { it > 0 }?.let(target::onSampleRate)
                    outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
                        .takeIf { it > 0 }?.let { channels = it }
                    continue
                }
                // 取空即本轮结束，回到外层补喂输入
                if (outIndex < 0) break
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val outputBuffer =
                    if (isConfig || info.size <= 0) null
                    else decoder.getOutputBuffer(outIndex)
                if (outputBuffer != null) {
                    target.accept(outputBuffer, info.offset, info.size, channels, pcmEncoding)
                }
                decoder.releaseOutputBuffer(outIndex, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    outputEos = true
                    break
                }
            }
        }
        target.flush()
    }

    // 进程内解码循环：容器每帧交一个样本，跨帧状态（MP3 的位储池与重叠窗）留在解码核里
    private suspend fun drainInProcess(
        extractor: MediaExtractor,
        decoder: InProcessDecoder,
        target: PcmTarget,
    ) {
        decoder.use { frameDecoder ->
            val pcm = FramePcm()
            var frame = ByteArray(INITIAL_FRAME_BYTES)
            // 采样率等首帧解出来再报：AAC 的 SBR 会把 24 kHz 翻成 48 kHz，
            // 容器声明的核心采样率与实际输出不一定一致
            var announcedRate = 0
            while (true) {
                coroutineContext.ensureActive()
                // -1 表示样本表已读完
                val sampleSize = extractor.sampleSize.toInt()
                if (sampleSize < 0) break
                if (sampleSize > frame.size) frame = ByteArray(sampleSize)
                if (extractor.readSampleData(ByteBuffer.wrap(frame), 0) < 0) break
                // 坏帧跳过而不是整首分析失败：单帧静音对统计影响可忽略
                frameDecoder.decodeSkippingCorrupt(frame, sampleSize)
                val rate = frameDecoder.outputSampleRate
                if (rate != announcedRate) {
                    announcedRate = rate
                    target.onSampleRate(rate)
                }
                val decoded = pcm.encode(frameDecoder)
                target.accept(
                    buffer = decoded,
                    offset = 0,
                    size = decoded.limit(),
                    channels = frameDecoder.channelCount,
                    encoding = PcmFormat.ENCODING_FLOAT,
                )
                extractor.advance()
            }
        }
        target.flush()
    }

    /**
     * Ogg Opus 直读：容器逐包前进在真机上要 40 µs/包，120 秒音频光解复用就 220 ms，
     * 而 Opus 包本身就是 Ogg 页里的独立净荷，跳过容器直接读页更快。
     * 前两个包（OpusHead / OpusTags）由读取器跳过，这里只喂音频包。
     */
    private suspend fun drainOggOpus(
        path: String,
        template: OpusNativeDecoder,
        target: PcmTarget,
    ) {
        template.use { decoder ->
            OggOpusStream(path).use { stream ->
                val pcm = FramePcm()
                val packet = ByteArray(INITIAL_PACKET_BYTES)
                target.onSampleRate(decoder.sampleRate)
                while (true) {
                    coroutineContext.ensureActive()
                    val size = stream.next(packet)
                    if (size < 0) break
                    decoder.decodeSkippingCorrupt(packet, size)
                    if (decoder.sampleCount <= 0) continue
                    val decoded = pcm.encode(decoder)
                    target.accept(
                        buffer = decoded,
                        offset = 0,
                        size = decoded.limit(),
                        channels = decoder.channelCount,
                        encoding = PcmFormat.ENCODING_FLOAT,
                    )
                }
            }
        }
        target.flush()
    }

    // 文件是否裸 ADTS 流：帧同步字 0xFFF + 层固定 00
    // 这一档容器交出的样本带 7/9 字节帧头，必须让核按 ADTS 同步，不能按裸访问单元喂。
    // 不少 .aac 前面还挂着 ID3v2 标签（大小是 syncsafe 整数），得先跳过去再看同步字。
    private fun isAdtsAac(path: String): Boolean = runCatching {
        FileInputStream(path).use { input ->
            val head = ByteArray(10)
            if (input.read(head) != head.size) return@use false
            var offset = 0
            if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() &&
                head[2] == '3'.code.toByte()
            ) {
                // 标签大小只取低 7 位的四位，footer 是否算在内看 flag，跟随不超过 1 MB
                val size = ((head[6].toInt() and 0x7F) shl 21) or
                    ((head[7].toInt() and 0x7F) shl 14) or
                    ((head[8].toInt() and 0x7F) shl 7) or
                    (head[9].toInt() and 0x7F)
                if (size <= 0 || size > 1 shl 20) return@use false
                if (input.skip(size.toLong()) != size.toLong()) return@use false
                if (input.read(head, 0, 2) != 2) return@use false
                offset = 0
            }
            head[offset] == 0xFF.toByte() && (head[offset + 1].toInt() and 0xF6) == 0xF0
        }
    }.getOrDefault(false)

    // 文件是否 Ogg 封装的 FLAC：页头之后紧跟 FLAC 映射头
    private fun isOggFlac(path: String): Boolean = runCatching {
        FileInputStream(path).use { input ->
            val head = ByteArray(OGG_FLAC_PROBE_BYTES)
            var filled = 0
            while (filled < head.size) {
                val read = input.read(head, filled, head.size - filled)
                if (read < 0) break
                filled += read
            }
            if (filled < 5) return@use false
            val ogg = head[0] == 'O'.code.toByte() && head[1] == 'g'.code.toByte() &&
                head[2] == 'g'.code.toByte() && head[3] == 'S'.code.toByte()
            if (!ogg) return@use false
            // 映射头两种写法都认：新版 0x7F "FLAC"，旧版 "OggFLAC"
            (0 until filled - 5).any { index ->
                (head[index] == 0x7F.toByte() &&
                    head[index + 1] == 'F'.code.toByte() && head[index + 2] == 'L'.code.toByte() &&
                    head[index + 3] == 'A'.code.toByte() && head[index + 4] == 'C'.code.toByte()) ||
                    (head[index] == 'O'.code.toByte() && head[index + 1] == 'g'.code.toByte() &&
                        head[index + 2] == 'g'.code.toByte() && head[index + 3] == 'F'.code.toByte())
            }
        }
    }.getOrDefault(false)

    // 文件是否 Ogg 封装：只有页流才能绕开容器，其它封装继续走提取器
    private fun isOggOpus(path: String): Boolean = runCatching {
        FileInputStream(path).use { input ->
            val magic = ByteArray(4)
            input.read(magic) == 4 &&
                magic[0] == 'O'.code.toByte() && magic[1] == 'g'.code.toByte() &&
                magic[2] == 'g'.code.toByte() && magic[3] == 'S'.code.toByte()
        }
    }.getOrDefault(false)

    /**
     * ALAC 并行解码：帧间不共享预测状态，每线程一份解码核各解一帧。
     *
     * 单线程解 120 秒 ALAC 要 0.58 s；帧与帧互相独立，拆到多核只受「交付顺序必须
     * 与串行一致」这一层约束。取帧仍由单个协程串行推进提取器，解出的 PCM 按帧序
     * 交回，下游看到的字节流与串行完全相同。
     *
     * 输出缓冲**每个 worker 独占一块**，解完交出去后等消费端接受完再拿回继续用。
     * 早先版本让所有 worker 共享一个缓冲池并靠乱序重排消费，池被乱序帧占满时
     * 前序帧拿不到缓冲，结构上必然死锁；独占缓冲没有这个环——任何一帧的缓冲都在
     * 自己的 worker 手上，前序帧永远有人能解出来。
     */
    private suspend fun drainAlacParallel(
        extractor: MediaExtractor,
        template: AlacNativeDecoder,
        target: PcmTarget,
    ) {
        val parts = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, DECODE_PARALLEL_PARTS)
        if (parts <= 1) {
            drainInProcess(extractor, template, target)
            return
        }
        template.use {
            coroutineScope {
                val channels = template.channelCount
                target.onSampleRate(template.sampleRate)
                val jobs = Channel<AlacJob>(DECODE_JOB_QUEUE)
                val decodedFrames = Channel<AlacFrame>(parts)

                val workers = List(parts) {
                    launch(Dispatchers.Default) {
                        val decoder = AlacNativeDecoder(template.config)
                        // 本 worker 独占的输出缓冲，只在交出与收回之间周转
                        var output = ByteBuffer.allocateDirect(DECODE_OUTPUT_BYTES)
                            .order(ByteOrder.LITTLE_ENDIAN)
                        try {
                            for (job in jobs) {
                                decoder.decode(job.data, job.size)
                                val bytes = decoder.frameByteCount(PcmEncoding.FLOAT)
                                if (output.capacity() < bytes) {
                                    output = ByteBuffer.allocateDirect(bytes)
                                        .order(ByteOrder.LITTLE_ENDIAN)
                                }
                                output.clear()
                                val written = decoder.writePcm(output, PcmEncoding.FLOAT)
                                val handed = CompletableDeferred<Unit>()
                                decodedFrames.send(AlacFrame(job.index, output, written, handed))
                                handed.await()
                            }
                        } finally {
                            decoder.close()
                        }
                    }
                }
                launch(Dispatchers.Default) {
                    try {
                        var index = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val sampleSize = extractor.sampleSize.toInt()
                            if (sampleSize < 0) break
                            val data = ByteArray(sampleSize)
                            if (extractor.readSampleData(ByteBuffer.wrap(data), 0) < 0) break
                            jobs.send(AlacJob(index++, data, sampleSize))
                            extractor.advance()
                        }
                    } finally {
                        jobs.close()
                    }
                }
                launch {
                    workers.joinAll()
                    decodedFrames.close()
                }

                // 按帧序交下游：谁先解完不重要，交付顺序必须与串行一致
                val awaiting = HashMap<Long, AlacFrame>()
                var next = 0L
                for (frame in decodedFrames) {
                    awaiting[frame.index] = frame
                    while (true) {
                        val ready = awaiting.remove(next) ?: break
                        target.accept(
                            buffer = ready.buffer,
                            offset = 0,
                            size = ready.bytes,
                            channels = channels,
                            encoding = PcmFormat.ENCODING_FLOAT,
                        )
                        ready.handed.complete(Unit)
                        next++
                    }
                }
            }
        }
        target.flush()
    }

    // 待解的一帧：容器样本序号、字节与长度
    private class AlacJob(val index: Long, val data: ByteArray, val size: Int)

    // 已解的一帧：缓冲归解码它的 worker 所有，接受完凭 handed 还回去
    private class AlacFrame(
        val index: Long,
        val buffer: ByteBuffer,
        val bytes: Int,
        val handed: CompletableDeferred<Unit>,
    )

    /**
     * 容器取不到音轨时的兜底入口：AIFF 与 Ogg 封装的 FLAC 需要自己解容器或解页。
     * 认不出这种封装返回 false，调用方按「无有效音频」处理。
     */
    suspend fun drainStandalone(
        path: String,
        target: PcmTarget,
        knownKind: StandaloneKind? = null,
    ): Boolean {
        when (knownKind ?: probeStandalone(path)) {
            StandaloneKind.AIFF -> {
                drainAiff(path, target)
                return true
            }
            StandaloneKind.APE -> {
                drainApe(path, target)
                return true
            }
            StandaloneKind.NONE -> {}
        }
        if (!isOggFlac(path)) return false
        OggFlacStream(path).use { stream ->
            val config = stream.config ?: return false
            target.onSampleRate(config.sampleRate)
            // 解码核由 decodeFlacFrames 负责关闭，这里不能再包一层 use
            decodeFlacFrames(stream, FlacNativeDecoder(config), target, resync = false)
        }
        target.flush()
        return true
    }

    /** 平台无提取器的自实现容器类型；调用方探测一次后传入解码，避免重复读文件头 */
    internal enum class StandaloneKind { NONE, AIFF, APE }

    internal fun probeStandalone(path: String): StandaloneKind = when {
        isAiffFile(path) -> StandaloneKind.AIFF
        isApeFile(path) -> StandaloneKind.APE
        else -> StandaloneKind.NONE
    }

    /** 文件头是否为 FORM/AIFF 或 FORM/AIFC；平台没有 AIFF 提取器，分析侧直接走自实现容器 */
    internal fun isAiffFile(path: String): Boolean = runCatching {
        FileInputStream(path).use { input ->
            val header = ByteArray(AIFF_HEADER_BYTES)
            var filled = 0
            while (filled < header.size) {
                val read = input.read(header, filled, header.size - filled)
                if (read < 0) break
                filled += read
            }
            filled == header.size && AiffContainer.matchesHeader(header)
        }
    }.getOrDefault(false)

    /** 文件头是否为 MAC/MACF；平台无 APE 提取器，分析侧直接走自实现容器 */
    internal fun isApeFile(path: String): Boolean = runCatching {
        FileInputStream(path).use { input ->
            // 先读一小窗，绝大多数 APE 的 MAC 头就在文件开头，不必扫满 1 MiB
            val probe = ByteArray(APE_PROBE_BYTES)
            var filled = 0
            while (filled < probe.size) {
                val read = input.read(probe, filled, probe.size - filled)
                if (read < 0) break
                filled += read
            }
            if (containsApeDescriptor(probe, filled)) return@use true
            // 只有 ID3v2 顶头的文件才可能把 MAC 头挤到后面，按需扩读到扫描上限
            val id3 = filled >= 3 && probe[0] == 'I'.code.toByte() && probe[1] == 'D'.code.toByte() &&
                probe[2] == '3'.code.toByte()
            if (!id3) return@use false
            val head = ByteArray(SCAN_LIMIT_BYTES)
            probe.copyInto(head, 0, 0, filled)
            while (filled < head.size) {
                val read = input.read(head, filled, head.size - filled)
                if (read < 0) break
                filled += read
            }
            containsApeDescriptor(head, filled)
        }
    }.getOrDefault(false)

    private fun containsApeDescriptor(bytes: ByteArray, length: Int): Boolean {
        var position = 0
        while (position + 76 <= length) {
            val magic = (bytes[position] == 'M'.code.toByte() && bytes[position + 1] == 'A'.code.toByte() &&
                bytes[position + 2] == 'C'.code.toByte() &&
                (bytes[position + 3] == ' '.code.toByte() || bytes[position + 3] == 'F'.code.toByte()))
            if (!magic) {
                position++
                continue
            }
            val version = (bytes[position + 4].toInt() and 0xFF) or ((bytes[position + 5].toInt() and 0xFF) shl 8)
            val descriptor = (bytes[position + 8].toInt() and 0xFF) or
                ((bytes[position + 9].toInt() and 0xFF) shl 8)
            val header = (bytes[position + 12].toInt() and 0xFF) or
                ((bytes[position + 13].toInt() and 0xFF) shl 8)
            if (version >= 3990 && descriptor >= 52 && header >= 24) return true
            position++
        }
        return false
    }

    // APE 待解的一帧：帧序号、压缩数据与长度
    private class ApeJob(val index: Long, val data: ByteArray, val size: Int)

    // APE 解完的一帧：缓冲归解码它的 worker 所有，接受完凭 handed 还回去
    private class ApeFrame(
        val index: Long,
        val buffer: ByteBuffer,
        val bytes: Int,
        val handed: CompletableDeferred<Unit>,
    )

    // APE：自实现容器逐帧交付，自研核直出 FLOAT，帧间无状态可并行解码
    private suspend fun drainApe(path: String, target: PcmTarget) {
        val source = FileRandomAccessSource(File(path))
        val demuxer = try {
            ApeContainer.open(source)
        } catch (failure: Throwable) {
            ignoreFailure { source.close() }
            throw failure
        }
        if (demuxer == null) {
            ignoreFailure { source.close() }
            return
        }
        demuxer.use { active ->
            val format = active.info.format as? ApeStreamFormat ?: return
            val parts = (Runtime.getRuntime().availableProcessors() - 1)
                .coerceIn(1, DECODE_PARALLEL_PARTS)
            if (parts <= 1) {
                drainApeSerial(active, format, target)
            } else {
                drainApeParallel(active, format, target, parts)
            }
        }
        target.flush()
    }

    private suspend fun drainApeSerial(active: AudioDemuxer, format: ApeStreamFormat, target: PcmTarget) {
        val capacity = packetCapacityOf(format)
        val packetBuffer = ByteBuffer.allocateDirect(capacity)
        val packet = PacketBuffer(packetBuffer)
        val input = ByteArray(capacity)
        val outCapacity = format.blocksPerFrame * format.channelCount * PcmEncoding.FLOAT.bytesPerSample
        val out = ByteBuffer.allocateDirect(outCapacity).order(ByteOrder.LITTLE_ENDIAN)
        ApeNativeDecoder(format).use { frameDecoder ->
            target.onSampleRate(format.sampleRate)
            while (true) {
                coroutineContext.ensureActive()
                if (active.read(packet) != DemuxRead.Packet) break
                val size = packetBuffer.remaining()
                if (size <= 0) continue
                packetBuffer.get(input, 0, size)
                frameDecoder.decode(input, size)
                if (frameDecoder.sampleCount <= 0) continue
                out.clear()
                val written = frameDecoder.writePcm(out, PcmEncoding.FLOAT)
                target.accept(out, 0, written, format.channelCount, PcmFormat.ENCODING_FLOAT)
            }
        }
    }

    private suspend fun drainApeParallel(
        active: AudioDemuxer,
        format: ApeStreamFormat,
        target: PcmTarget,
        parts: Int,
    ) {
        val channels = format.channelCount
        val capacity = packetCapacityOf(format)
        val packetBuffer = ByteBuffer.allocateDirect(capacity)
        val packet = PacketBuffer(packetBuffer)
        val outCapacity = format.blocksPerFrame * channels * PcmEncoding.FLOAT.bytesPerSample
        // 先在调用线程验证配置受支持，避免把构造失败丢进 worker
        ApeNativeDecoder(format).close()
        coroutineScope {
            target.onSampleRate(format.sampleRate)
            val jobs = Channel<ApeJob>(DECODE_JOB_QUEUE)
            val decodedFrames = Channel<ApeFrame>(parts)

            val workers = List(parts) {
                launch(Dispatchers.Default) {
                    val decoder = ApeNativeDecoder(format)
                    var output = ByteBuffer.allocateDirect(outCapacity).order(ByteOrder.LITTLE_ENDIAN)
                    try {
                        for (job in jobs) {
                            decoder.decode(job.data, job.size)
                            val bytes = if (decoder.sampleCount > 0) {
                                decoder.frameByteCount(PcmEncoding.FLOAT)
                            } else {
                                0
                            }
                            if (bytes > output.capacity()) {
                                output = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN)
                            }
                            output.clear()
                            val written = if (bytes > 0) decoder.writePcm(output, PcmEncoding.FLOAT) else 0
                            val handed = CompletableDeferred<Unit>()
                            decodedFrames.send(ApeFrame(job.index, output, written, handed))
                            handed.await()
                        }
                    } finally {
                        decoder.close()
                    }
                }
            }
            launch(Dispatchers.Default) {
                try {
                    var index = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        if (active.read(packet) != DemuxRead.Packet) break
                        val size = packetBuffer.remaining()
                        if (size <= 0) continue
                        val data = ByteArray(size)
                        packetBuffer.get(data, 0, size)
                        jobs.send(ApeJob(index++, data, size))
                    }
                } finally {
                    jobs.close()
                }
            }
            launch {
                workers.joinAll()
                decodedFrames.close()
            }

            val awaiting = HashMap<Long, ApeFrame>()
            var next = 0L
            for (frame in decodedFrames) {
                awaiting[frame.index] = frame
                while (true) {
                    val ready = awaiting.remove(next) ?: break
                    if (ready.bytes > 0) {
                        target.accept(ready.buffer, 0, ready.bytes, channels, PcmFormat.ENCODING_FLOAT)
                    }
                    ready.handed.complete(Unit)
                    next++
                }
            }
        }
    }
    // AIFF/AIFF-C：自实现容器逐包交付，原生核直接转成分析侧统一的小端 FLOAT
    private suspend fun drainAiff(path: String, target: PcmTarget) {
        val source = FileRandomAccessSource(File(path))
        val demuxer = try {
            AiffContainer.open(source)
        } catch (failure: Throwable) {
            ignoreFailure { source.close() }
            throw failure
        }
        if (demuxer == null) {
            ignoreFailure { source.close() }
            return
        }
        demuxer.use { active ->
            val format = active.info.format
            val capacity = packetCapacityOf(format)
            val decoder: PcmNativeDecoder
            val channels: Int
            val sampleRate: Int
            val maxSamplesPerPacket: Int
            when (format) {
                is PcmStreamFormat -> {
                    decoder = PcmNativeDecoder.forLinear(format)
                    channels = format.channelCount
                    sampleRate = format.sampleRate
                    maxSamplesPerPacket = capacity / format.frameSize
                }
                is AiffCompressedStreamFormat -> {
                    decoder = PcmNativeDecoder.forCompressed(format)
                    channels = format.channelCount
                    sampleRate = format.sampleRate
                    // 一包可合批多个编码单元，输出上限按整批帧数估
                    val unitBytes = format.compression.encodedBytesPerUnit(channels)
                    maxSamplesPerPacket = capacity / unitBytes * format.compression.framesPerUnit
                }
                else -> return
            }
            decoder.use {
                val packetBuffer = ByteBuffer.allocateDirect(capacity)
                val packet = PacketBuffer(packetBuffer)
                val input = ByteArray(capacity)
                val outCapacity = maxSamplesPerPacket * channels * PcmEncoding.FLOAT.bytesPerSample
                val out = ByteBuffer.allocateDirect(outCapacity).order(ByteOrder.LITTLE_ENDIAN)
                target.onSampleRate(sampleRate)
                while (true) {
                    coroutineContext.ensureActive()
                    if (active.read(packet) != DemuxRead.Packet) break
                    val size = packetBuffer.remaining()
                    if (size <= 0) continue
                    packetBuffer.get(input, 0, size)
                    decoder.decode(input, size)
                    if (decoder.sampleCount <= 0) continue
                    out.clear()
                    val written = decoder.writePcm(out, PcmEncoding.FLOAT)
                    target.accept(out, 0, written, channels, PcmFormat.ENCODING_FLOAT)
                }
            }
            target.flush()
        }
    }

    // 拆解复用：裸 FLAC 是自描述帧流，不需要容器逐帧前进
    //
    // 容器 advance() 在真机上 FLAC 要 170 µs/帧（同长度 AAC/MP3 只要 15 µs），
    // 120 秒音频因此在解复用上花掉 1.9 s，而解码核自己只要 0.11 s。
    // 这里按窗口把文件喂给核，由核报出每帧长度自己前进，解复用降到几十毫秒。
    private suspend fun drainFlacStream(
        path: String,
        decoder: FlacNativeDecoder,
        target: PcmTarget,
    ) {
        FileInputStream(path).use { input ->
            // 元数据块（内嵌封面常有数 MB）先按块头跳过，让窗口从第一帧开始
            val firstFrame = FlacStreamHeader.seekFirstFrame(input)
            if (firstFrame < 0) input.channel.position(0)
            // 头部解析不出帧位置时才退回逐字节找帧
            decodeFlacFrames(input, decoder, target, resync = firstFrame < 0)
        }
        target.flush()
    }

    // 逐帧解一段 FLAC 帧流；resync 为真表示流没有可用头部，靠核自己找帧头
    private suspend fun decodeFlacFrames(
        input: InputStream,
        decoder: FlacNativeDecoder,
        target: PcmTarget,
        resync: Boolean,
    ) {
        decoder.use { frameDecoder ->
            val pcm = FramePcm()
            target.onSampleRate(frameDecoder.sampleRate)
            val window = FlacFrameWindow(input)
            var resyncing = resync
            while (true) {
                coroutineContext.ensureActive()
                if (window.available == 0 && !window.refill()) break
                if (resyncing) {
                    // 一段里找不到可解帧只说明这段不是音频，跳过后继续读；
                    // 当成致命错误会让长过窗口的元数据块直接判掉整首
                    val status = frameDecoder.tryDecodeResynced(
                        window.buffer,
                        window.start,
                        window.available,
                    )
                    if (status > 0) {
                        window.consume(frameDecoder.skippedBytes + frameDecoder.consumedBytes)
                        resyncing = false
                    } else {
                        window.consume(window.available)
                        if (!window.refill()) break
                        continue
                    }
                } else {
                    val status = frameDecoder.tryDecode(
                        window.buffer,
                        window.start,
                        window.available,
                    )
                    if (status > 0) {
                        window.consume(frameDecoder.consumedBytes)
                    } else if (status == STREAM_TRUNCATED && !window.eof) {
                        // 帧尾还在窗口外：续读后重来，不能当坏帧跳过
                        if (window.available == window.buffer.size && !window.grow()) break
                        if (!window.refill()) break
                        continue
                    } else {
                        // 真坏帧：交给核重同步，找不到有效帧头就收工
                        resyncing = true
                        continue
                    }
                }
                val decoded = pcm.encode(frameDecoder)
                target.accept(
                    buffer = decoded,
                    offset = 0,
                    size = decoded.limit(),
                    channels = frameDecoder.channelCount,
                    encoding = PcmFormat.ENCODING_FLOAT,
                )
            }
        }
    }

    // 文件是否裸 FLAC 流：开头是 fLaC 标记，或 ID3v2 标签之后紧跟 fLaC
    // Ogg 封装的 FLAC 帧被页切开，必须继续走容器
    private fun isRawFlac(path: String): Boolean = runCatching {
        FileInputStream(path).use { FlacStreamHeader.seekFirstFrame(it) >= 0 }
    }.getOrDefault(false)
}
