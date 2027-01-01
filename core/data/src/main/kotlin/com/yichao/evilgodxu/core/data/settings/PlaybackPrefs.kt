package com.yichao.evilgodxu.core.data.settings

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

// 播放设置的唯一事实源；界面与引擎共用这组键

// 整个设置存在同一个 DataStore 里，任一键写入（含每三秒一次的位置落盘）
// 都会让 data 重发同一份取值；各条写的都是副作用，去重后才只响应真变化
private fun <T> Flow<T>.distinctSetting(): Flow<T> = distinctUntilChanged()

fun Context.miniPlayerEnabledFlow(): Flow<Boolean> =
    settingsPreferences.map { it[SettingsKeys.MINI_PLAYER_ENABLED] ?: false }.distinctSetting()

// 默认开启，关闭后退化为整行高亮
fun Context.wordByWordRenderingFlow(): Flow<Boolean> =
    settingsPreferences.map { it[SettingsKeys.WORD_BY_WORD_RENDERING] ?: true }.distinctSetting()

// 默认开启，关闭后滑动不切歌
fun Context.swipeToChangeTrackFlow(): Flow<Boolean> =
    settingsPreferences.map { it[SettingsKeys.SWIPE_TO_CHANGE_TRACK] ?: true }.distinctSetting()

// 默认关闭，开启后背景缓慢流动
fun Context.backgroundFlowEnabledFlow(): Flow<Boolean> =
    settingsPreferences.map { it[SettingsKeys.BACKGROUND_FLOW_ENABLED] ?: false }.distinctSetting()

// 默认关闭，开启后接管 USB 接口写出
fun Context.usbExclusiveOutputModeFlow(): Flow<Boolean> =
    settingsPreferences.map { it[SettingsKeys.USB_EXCLUSIVE_OUTPUT_MODE] ?: false }.distinctSetting()

fun Context.volumeGainEnabledFlow(): Flow<Boolean> =
    settingsPreferences.map { it[SettingsKeys.VOLUME_GAIN_ENABLED] ?: false }.distinctSetting()

// 数字独占音量，单位 1/256 dB，空即默认 -30dB
fun Context.exclusiveDigitalVolumeUnitsFlow(): Flow<Int?> =
    settingsPreferences.map { it[SettingsKeys.EXCLUSIVE_DIGITAL_VOLUME_UNITS] }.distinctSetting()

// 用户硬件音量设置，单位 1/256 dB，空即按设备区间 25% 取默认
fun Context.exclusiveHardwareVolumeUnitsFlow(): Flow<Int?> =
    settingsPreferences.map { it[SettingsKeys.EXCLUSIVE_HARDWARE_VOLUME_UNITS] }.distinctSetting()

// 独占曾改写硬件音量但进程未正常归还：下次启动兜底恢复
fun Context.usbExclusiveHardwareVolumeTouchedFlow(): Flow<Boolean> =
    settingsPreferences.map { it[SettingsKeys.USB_EXCLUSIVE_HARDWARE_VOLUME_TOUCHED] ?: false }.distinctSetting()

suspend fun Context.isScanVideosEnabled(): Boolean =
    settingsPreferences.first().toPlaybackSettings().scanVideos

suspend fun Context.saveExclusiveDigitalVolumeUnits(units: Int) = withContext<Unit>(Dispatchers.IO) {
    settingsDataStore.edit { it[SettingsKeys.EXCLUSIVE_DIGITAL_VOLUME_UNITS] = units }
}

suspend fun Context.saveExclusiveHardwareVolumeUnits(units: Int) = withContext<Unit>(Dispatchers.IO) {
    settingsDataStore.edit { it[SettingsKeys.EXCLUSIVE_HARDWARE_VOLUME_UNITS] = units }
}

suspend fun Context.saveUsbExclusiveHardwareVolumeTouched(touched: Boolean) = withContext<Unit>(Dispatchers.IO) {
    settingsDataStore.edit { it[SettingsKeys.USB_EXCLUSIVE_HARDWARE_VOLUME_TOUCHED] = touched }
}

suspend fun Context.saveUsbExclusiveOutputMode(enabled: Boolean) = withContext<Unit>(Dispatchers.IO) {
    settingsDataStore.edit { it[SettingsKeys.USB_EXCLUSIVE_OUTPUT_MODE] = enabled }
}

/** 播放设置快照；默认值为键缺失时的取值 */
data class PlaybackSettings(
    val miniPlayerEnabled: Boolean = false,
    val wordByWordRendering: Boolean = true,
    val swipeToChangeTrack: Boolean = true,
    val backgroundFlow: Boolean = false,
    val scanVideos: Boolean = false,
    val usbExclusiveOutput: Boolean = false,
    val volumeGain: Boolean = false,
)

// 默认值规则集中在此，界面与仓库共用
fun playbackSettingsOf(
    miniPlayerEnabled: Boolean?,
    wordByWordRendering: Boolean?,
    swipeToChangeTrack: Boolean?,
    backgroundFlow: Boolean?,
    scanVideos: Boolean?,
    usbExclusiveOutput: Boolean?,
    volumeGain: Boolean?,
): PlaybackSettings = PlaybackSettings(
    miniPlayerEnabled = miniPlayerEnabled ?: false,
    wordByWordRendering = wordByWordRendering ?: true,
    swipeToChangeTrack = swipeToChangeTrack ?: true,
    backgroundFlow = backgroundFlow ?: false,
    scanVideos = scanVideos ?: false,
    usbExclusiveOutput = usbExclusiveOutput ?: false,
    volumeGain = volumeGain ?: false,
)

fun Preferences.toPlaybackSettings(): PlaybackSettings = playbackSettingsOf(
    miniPlayerEnabled = this[SettingsKeys.MINI_PLAYER_ENABLED],
    wordByWordRendering = this[SettingsKeys.WORD_BY_WORD_RENDERING],
    swipeToChangeTrack = this[SettingsKeys.SWIPE_TO_CHANGE_TRACK],
    backgroundFlow = this[SettingsKeys.BACKGROUND_FLOW_ENABLED],
    scanVideos = this[SettingsKeys.SCAN_VIDEOS],
    usbExclusiveOutput = this[SettingsKeys.USB_EXCLUSIVE_OUTPUT_MODE],
    volumeGain = this[SettingsKeys.VOLUME_GAIN_ENABLED],
)

// 整组同次落盘，未改项写回原值
fun MutablePreferences.applyPlaybackSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
    val next = transform(toPlaybackSettings())
    this[SettingsKeys.MINI_PLAYER_ENABLED] = next.miniPlayerEnabled
    this[SettingsKeys.WORD_BY_WORD_RENDERING] = next.wordByWordRendering
    this[SettingsKeys.SWIPE_TO_CHANGE_TRACK] = next.swipeToChangeTrack
    this[SettingsKeys.BACKGROUND_FLOW_ENABLED] = next.backgroundFlow
    this[SettingsKeys.SCAN_VIDEOS] = next.scanVideos
    this[SettingsKeys.USB_EXCLUSIVE_OUTPUT_MODE] = next.usbExclusiveOutput
    this[SettingsKeys.VOLUME_GAIN_ENABLED] = next.volumeGain
}
