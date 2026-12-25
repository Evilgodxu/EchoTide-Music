package com.yichao.evilgodxu.data.music.playback.automix

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry
import com.yichao.evilgodxu.data.music.playback.core.TrackOpener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * 在独立 IO 调度器上取得 A 尾段与 B 头段的声学画像并预解析 B 增益，绝不占用播放泵线程。
 * 画像优先读持久化缓存，命中时不解码；本次临时算出的头/尾段写回缓存，供后续再次播放或曲库批量预分析复用。
 * 解码器单独 open/close，与正在播放的主解码器互不共享缓冲或 demuxer。
 */
internal class BackgroundAutoMixAnalyzer(
    private val opener: TrackOpener,
    private val previewGain: suspend (TimelineEntry) -> Float,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    /** 曲目混音画像缓存；为 null 时每次都临时解码分析 */
    private val profileStore: MixProfileStore? = null,
    /** 把时间线条目映射回曲目以定位画像缓存，在线与本地条目共用同一映射 */
    private val trackOf: (TimelineEntry) -> MusicTrack? = { null },
) : AutoMixAnalyzer {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val lock = Any()
    private val cache = LinkedHashMap<Pair<String, String>, AutoMixPairAnalysis>(4, 0.75f, true)
    private var job: Job? = null
    private var requestedKey: Pair<String, String>? = null
    private var closed = false

    override fun request(a: TimelineEntry, b: TimelineEntry, durationAUs: Long, enabled: Boolean) {
        if (durationAUs <= 0L && enabled) return
        synchronized(lock) {
            if (closed) return
            if (!enabled) {
                job?.cancel()
                job = null
                requestedKey = null
                return
            }
            val key = a.entryKey to b.entryKey
            if (cache.containsKey(key)) return
            if (requestedKey == key && job?.isActive == true) return
            job?.cancel()
            requestedKey = key
            job = scope.launch { analyzePair(key, a, b, durationAUs) }
        }
    }

    override fun peek(a: TimelineEntry, b: TimelineEntry): AutoMixPairAnalysis? =
        synchronized(lock) { cache[a.entryKey to b.entryKey] }

    override fun close() {
        synchronized(lock) {
            closed = true
            job?.cancel()
            job = null
            cache.clear()
        }
        scope.cancel()
    }

    private suspend fun analyzePair(
        key: Pair<String, String>,
        a: TimelineEntry,
        b: TimelineEntry,
        durationAUs: Long,
    ) {
        try {
            val store = profileStore
            val aTrack = trackOf(a)
            val bTrack = trackOf(b)
            currentCoroutineContext().ensureActive()

            val cachedA = store?.let { s -> aTrack?.let(s::read) }
            var aRate = cachedA?.sampleRate ?: 0
            var aChannels = cachedA?.channelCount ?: 0
            val cachedTail = cachedA?.tail
            val tailFeatures = cachedTail ?: run {
                val aSeekUs = (durationAUs - MixSegmentDecoder.TAIL_WINDOW_US).coerceAtLeast(0L)
                val tail = MixSegmentDecoder.decode(opener, a, aSeekUs, MixSegmentDecoder.TAIL_WINDOW_US) ?: return
                currentCoroutineContext().ensureActive()
                aRate = tail.sampleRate
                aChannels = tail.channelCount
                AutoMixSegmentAnalyzer.analyze(tail.mono, tail.sampleRate, tail.startUs, tail.side).also { features ->
                    if (store != null && aTrack != null) {
                        store.saveFragment(
                            aTrack,
                            tail.trackDurationUs,
                            sampleRate = tail.sampleRate,
                            channelCount = tail.channelCount,
                            tail = features,
                        )
                    }
                }
            }

            val cachedB = store?.let { s -> bTrack?.let(s::read) }
            var bRate = cachedB?.sampleRate ?: 0
            var bChannels = cachedB?.channelCount ?: 0
            val cachedHead = cachedB?.takeIf { it.head != null && it.durationUs > 0L }
            val durationBUs: Long
            val headFeatures: AutoMixSegmentFeatures
            if (cachedHead != null) {
                durationBUs = cachedHead.durationUs
                headFeatures = cachedHead.head!!
            } else {
                val head = MixSegmentDecoder.decode(opener, b, 0L, MixSegmentDecoder.HEAD_WINDOW_US) ?: return
                currentCoroutineContext().ensureActive()
                durationBUs = head.trackDurationUs.takeIf { it > 0L } ?: return
                bRate = head.sampleRate
                bChannels = head.channelCount
                headFeatures = AutoMixSegmentAnalyzer.analyze(head.mono, head.sampleRate, head.startUs, head.side)
                if (store != null && bTrack != null) {
                    store.saveFragment(
                        bTrack,
                        durationBUs,
                        sampleRate = head.sampleRate,
                        channelCount = head.channelCount,
                        head = headFeatures,
                    )
                }
            }

            val gainB = try {
                previewGain(b)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                1f
            }.takeIf { it.isFinite() && it > 0f } ?: 1f
            // 两曲输出规格必须一致才能共用输出流；不一致的配对提前标记，界面不再提示混音并改走尾部淡出
            val specMismatch = mixOutputMismatch(aRate, aChannels, bRate, bChannels)
            val analysis = AutoMixPairAnalysis(
                outgoingTail = tailFeatures,
                incomingHead = headFeatures,
                incomingDurationUs = durationBUs,
                incomingGain = gainB,
                overlapSupported = specMismatch == null,
                overlapUnsupportedReason = specMismatch.orEmpty(),
            )
            synchronized(lock) {
                if (closed) return
                cache[key] = analysis
                while (cache.size > MAX_CACHE_ENTRIES) {
                    val eldest = cache.keys.first()
                    cache.remove(eldest)
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            // 预分析失败只意味着这一对不做自动过渡，自然接续照常可用
        }
    }

    private companion object {
        const val MAX_CACHE_ENTRIES = 4
    }
}