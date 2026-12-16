package com.yichao.evilgodxu.data.music.playback.pcm

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.ByteArrayOutputStream
import java.io.EOFException

/** 内存字节当输入，peek 与 read 各记一份位置，跨平台语义与默认实现一致 */
internal class FakeExtractorInput(private val data: ByteArray) : ExtractorInput {

    private var readPosition = 0
    private var peekPosition = 0

    /** 模拟加载器按提取器要求重新定位 */
    fun seekTo(position: Long) {
        readPosition = position.toInt()
        peekPosition = readPosition
    }

    override fun getPosition(): Long = readPosition.toLong()

    override fun getPeekPosition(): Long = peekPosition.toLong()

    override fun getLength(): Long = data.size.toLong()

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (readPosition >= data.size) return C.RESULT_END_OF_INPUT
        val count = minOf(length, data.size - readPosition)
        System.arraycopy(data, readPosition, target, offset, count)
        readPosition += count
        peekPosition = readPosition
        return count
    }

    override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
        if (data.size - readPosition < length) {
            if (allowEndOfInput) return false
            throw EOFException("读取越界：需要 $length 字节，剩余 ${data.size - readPosition}")
        }
        System.arraycopy(data, readPosition, target, offset, length)
        readPosition += length
        peekPosition = readPosition
        return true
    }

    override fun readFully(target: ByteArray, offset: Int, length: Int) {
        readFully(target, offset, length, false)
    }

    override fun skip(length: Int): Int {
        val count = minOf(length, data.size - readPosition)
        readPosition += count
        // 真实输入消费 peek 缓冲后读/peek 位置重新对齐，嗅探后再读依赖同一基线
        peekPosition = readPosition
        return if (count == 0) C.RESULT_END_OF_INPUT else count
    }

    override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean {
        if (data.size - readPosition < length) {
            if (allowEndOfInput) {
                readPosition = data.size
                peekPosition = readPosition
                return false
            }
            throw EOFException("跳过越界：需要 $length 字节")
        }
        readPosition += length
        peekPosition = readPosition
        return true
    }

    override fun skipFully(length: Int) {
        skipFully(length, false)
    }

    override fun peek(target: ByteArray, offset: Int, length: Int): Int {
        if (peekPosition >= data.size) return C.RESULT_END_OF_INPUT
        val count = minOf(length, data.size - peekPosition)
        System.arraycopy(data, peekPosition, target, offset, count)
        return count
    }

    override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
        if (data.size - peekPosition < length) {
            if (allowEndOfInput) return false
            throw EOFException("peek 越界：需要 $length 字节")
        }
        System.arraycopy(data, peekPosition, target, offset, length)
        peekPosition += length
        return true
    }

    override fun peekFully(target: ByteArray, offset: Int, length: Int) {
        peekFully(target, offset, length, false)
    }

    override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean {
        if (data.size - peekPosition < length) {
            if (allowEndOfInput) {
                peekPosition = data.size
                return false
            }
            throw EOFException("peek 推进越界：需要 $length 字节")
        }
        peekPosition += length
        return true
    }

    override fun advancePeekPosition(length: Int) {
        advancePeekPosition(length, false)
    }

    override fun resetPeekPosition() {
        peekPosition = readPosition
    }

    override fun <E : Throwable> setRetryPosition(position: Long, e: E) {
        readPosition = position.toInt()
        throw e
    }
}

/** 收集输出轨道收到的格式、时间戳与样本字节 */
internal class FakeExtractorOutput : ExtractorOutput {

    var seekMap: SeekMap? = null
        private set

    lateinit var trackOutput: FakeTrackOutput
        private set

    override fun track(id: Int, type: Int): TrackOutput = FakeTrackOutput().also { track ->
        if (type == C.TRACK_TYPE_AUDIO || !::trackOutput.isInitialized) trackOutput = track
    }

    override fun endTracks() = Unit

    override fun seekMap(seekMap: SeekMap) {
        this.seekMap = seekMap
    }
}

internal class FakeTrackOutput : TrackOutput {

    private val sampleBytes = ByteArrayOutputStream()

    var format: Format? = null
        private set

    var durationUs: Long = C.TIME_UNSET
        private set

    val sampleTimes = mutableListOf<Long>()
    val sampleSizes = mutableListOf<Int>()

    val samples: ByteArray
        get() = sampleBytes.toByteArray()

    override fun format(format: Format) {
        this.format = format
    }

    override fun durationUs(durationUs: Long) {
        this.durationUs = durationUs
    }

    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int,
    ): Int {
        val buffer = ByteArray(length)
        val read = input.read(buffer, 0, length)
        if (read == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return C.RESULT_END_OF_INPUT
            throw EOFException("样本读取越界")
        }
        sampleBytes.write(buffer, 0, read)
        return read
    }

    override fun sampleData(buffer: ParsableByteArray, length: Int, sampleDataPart: Int) {
        sampleBytes.write(buffer.getData(), buffer.getPosition(), length)
        buffer.setPosition(buffer.getPosition() + length)
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        sampleTimes += timeUs
        sampleSizes += size
    }
}

internal class ExtractedAudio(
    val format: Format,
    val durationUs: Long,
    val samples: ByteArray,
    val sampleTimes: List<Long>,
    val seekMap: SeekMap,
)

/** 按加载器的驱动方式跑完一遍：嗅探、初始化、读到底，遇到跳转就重新定位 */
internal fun Extractor.extractAll(bytes: ByteArray): ExtractedAudio {
    val input = FakeExtractorInput(bytes)
    check(sniff(input)) { "嗅探未通过" }
    // 加载器嗅探后会复位 peek 位置，再交给提取器正式读取
    input.resetPeekPosition()
    val output = FakeExtractorOutput()
    init(output)
    val positionHolder = PositionHolder()
    var calls = 0
    while (true) {
        check(calls++ < MAX_READ_CALLS) { "读取次数超限，可能原地空转" }
        when (read(input, positionHolder)) {
            Extractor.RESULT_END_OF_INPUT -> break
            Extractor.RESULT_SEEK -> input.seekTo(positionHolder.position)
        }
    }
    return ExtractedAudio(
        format = checkNotNull(output.trackOutput.format),
        durationUs = output.trackOutput.durationUs,
        samples = output.trackOutput.samples,
        sampleTimes = output.trackOutput.sampleTimes,
        seekMap = checkNotNull(output.seekMap),
    )
}

private const val MAX_READ_CALLS = 100_000
