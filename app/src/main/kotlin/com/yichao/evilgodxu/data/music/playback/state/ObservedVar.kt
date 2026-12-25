package com.yichao.evilgodxu.data.music.playback.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.reflect.KProperty

/** 可观察变量：写入变化时回调通知方，读出始终取当前值；不依赖 Compose 快照态 */
internal class ObservedVar<T>(initial: T, private val onChanged: () -> Unit) {

    private val mutable = MutableStateFlow(initial)

    val value: T get() = mutable.value

    operator fun getValue(thisRef: Any?, property: KProperty<*>): T = mutable.value

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        if (mutable.value != value) {
            mutable.value = value
            onChanged()
        }
    }
}