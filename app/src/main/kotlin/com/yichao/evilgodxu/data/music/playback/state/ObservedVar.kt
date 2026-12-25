package com.yichao.evilgodxu.data.music.playback.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.reflect.KProperty

/** 可观察变量：写入变化时回调通知方，读出始终取当前值；不依赖 Compose 快照态 */
internal class ObservedVar<T>(initial: T, private val onChanged: () -> Unit) {

    private val mutable = MutableStateFlow(initial)

    /** 当前值的数据流，供只需要单一字段的界面收集 */
    val state: StateFlow<T> get() = mutable

    var value: T
        get() = mutable.value
        set(newValue) {
            if (mutable.value != newValue) {
                mutable.value = newValue
                onChanged()
            }
        }

    operator fun getValue(thisRef: Any?, property: KProperty<*>): T = mutable.value

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        this.value = value
    }
}