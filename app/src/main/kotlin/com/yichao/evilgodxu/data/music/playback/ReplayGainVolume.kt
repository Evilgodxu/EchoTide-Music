package com.yichao.evilgodxu.data.music.playback

import android.content.Context
import com.yichao.evilgodxu.data.music.metadata.TagField
import com.yichao.evilgodxu.data.music.metadata.TrackMetadataEditor
import com.yichao.evilgodxu.data.music.metadata.parseReplayGainDb
import com.yichao.evilgodxu.data.music.metadata.parseReplayGainPeak
import com.yichao.evilgodxu.data.music.metadata.replayGainLinear
import com.yichao.evilgodxu.data.music.model.MusicTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 把 ReplayGain 标签折算成曲目增益系数，由写出侧按块取用。
 *
 * 不经过播放器音量：那个接口的契约是 0..1，只够衰减；
 * 增益要能抬高安静曲目，就得在打包处按峰值上限缩放。
 */
internal class ReplayGainVolume(
    private val scope: () -> CoroutineScope,
    private val context: () -> Context?,
    private val currentTrack: () -> MusicTrack?,
) {

    /** 设置项，关闭时系数为 1 */
    private var enabled = false

    /** 当前曲目增益系数，写出侧每块读一次，故 volatile */
    @Volatile
    var linear: Float = 1f
        private set

    private var loadedKey: String? = null
    private var loadJob: Job? = null
    // 标签值按曲目缓存，避免重复解析
    private val cache = HashMap<String, Pair<Double?, Double?>?>()
    private var tagLinear = 1f

    fun applyEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        applyLinear()
    }

    /** 曲目落定后调用，同一首不重复读盘 */
    fun onTrackChanged() {
        val track = currentTrack()
        val key = track?.let { "${it.id}|${it.audioUri}" }
        if (key == loadedKey) return
        loadJob?.cancel()
        load(track, key, unknownValue = 1f)
    }

    /**
     * 起播前落定系数：缓存命中立即返回，未命中当场读标签。
     *
     * 起播路径不能等 [onTrackChanged]：媒体3 的换曲回调晚于首个缓冲块，等它再取值，
     * 曲首那一段已经按上一首的系数响出去了。调用方应在装载队列之前、IO 线程上调用。
     */
    suspend fun prepare(track: MusicTrack?) {
        val key = track?.let { "${it.id}|${it.audioUri}" }
        if (key == loadedKey && key != null && cache.containsKey(key)) return
        loadJob?.cancel()
        loadedKey = key
        if (track == null || key == null || !track.isLocalAudioSource) {
            setTagLinear(1f)
            return
        }
        if (cache.containsKey(key)) {
            setTagLinear(linearOf(cache[key]))
            return
        }
        val appContext = context() ?: return
        val values = readTags(appContext, track)
        cache[key] = values
        setTagLinear(linearOf(values))
    }

    /** 文件标签被改写：丢掉按曲目缓存的值，当前曲目按新标签重算 */
    fun invalidate() {
        cache.clear()
        loadJob?.cancel()
        // 保留当前系数直到新标签读到，否则批量改写会把正在放的曲子顶回满幅
        val track = currentTrack()
        load(track, track?.let { "${it.id}|${it.audioUri}" }, unknownValue = tagLinear)
    }

    /**
     * 落到当前曲目的系数。
     * 缓存里有值就同步落定：等一次协程派发会让曲首先按满幅响出去。
     */
    private fun load(track: MusicTrack?, key: String?, unknownValue: Float) {
        loadedKey = key
        val known = key != null && cache.containsKey(key)
        tagLinear = if (known) linearOf(cache[key]) else unknownValue
        applyLinear()
        if (known || track == null || key == null || !track.isLocalAudioSource) return
        val appContext = context() ?: return
        loadJob = scope().launch {
            val values = readTags(appContext, track)
            cache[key] = values
            tagLinear = linearOf(values)
            applyLinear()
        }
    }

    private suspend fun readTags(context: Context, track: MusicTrack): Pair<Double?, Double?>? {
        val tags = TrackMetadataEditor.read(context, track) ?: return null
        val gain = parseReplayGainDb(tags.fields[TagField.REPLAY_GAIN_TRACK_GAIN]) ?: return null
        return gain to parseReplayGainPeak(tags.fields[TagField.REPLAY_GAIN_TRACK_PEAK])
    }

    /**
     * 标签增益折算成线性系数。
     * 有峰值标签就按 1/peak 封顶，抬增益也不会削波；
     * 没有峰值则无从保证余量，只按衰减处理。
     */
    private fun linearOf(values: Pair<Double?, Double?>?): Float {
        val gainDb = values?.first ?: return 1f
        val peak = values.second
        val linear = replayGainLinear(gainDb, peak).linear
        return if (peak == null) linear.coerceAtMost(1f) else linear
    }

    private fun applyLinear() {
        linear = if (enabled) tagLinear else 1f
    }

    private fun setTagLinear(value: Float) {
        tagLinear = value
        applyLinear()
    }
}