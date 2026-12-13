package com.yichao.evilgodxu.data.music.analysis

// 缓存乱序帧，待缺口补齐再按序交出
// 缓存规模受在途帧数上限约束
internal class FrameOrderer(
    // 持锁期间同步调用，须不挂起
    private val onFrame: (FloatArray) -> Unit,
) {

    // 用普通同步块而不是 Mutex：这里每窗一次、临界区极短，
    // 协程 Mutex 在 7 个线程高频争抢时挂起与恢复的调度开销反而占了大头
    private val lock = Any()
    private val pending = HashMap<Long, FloatArray>()
    private var next = 0L

    // 补齐缺口后连同后续帧一并交出
    fun submit(index: Long, frame: FloatArray) {
        synchronized(lock) {
            pending[index] = frame
            while (true) {
                val ready = pending.remove(next) ?: return
                onFrame(ready)
                next++
            }
        }
    }
}
