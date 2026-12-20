package com.yichao.evilgodxu.data.settings

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.yichao.evilgodxu.data.settings.settingsDataStore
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

private val miniPlayerEnabledKey = booleanPreferencesKey("mini_player_enabled")
// 默认关闭，开启后悬浮播放器跟随其他音乐应用的媒体会话
private val syncPlaybackEnabledKey = booleanPreferencesKey("sync_playback_enabled")
private val wordByWordRenderingKey = booleanPreferencesKey("word_by_word_rendering")
private val swipeToChangeTrackKey = booleanPreferencesKey("swipe_to_change_track")
private val backgroundFlowEnabledKey = booleanPreferencesKey("background_flow_enabled")

fun Context.miniPlayerEnabledFlow(): Flow<Boolean> =
    settingsDataStore.data.map { it[miniPlayerEnabledKey] ?: false }.distinctSetting()

fun Context.syncPlaybackEnabledFlow(): Flow<Boolean> =
    settingsDataStore.data.map { it[syncPlaybackEnabledKey] ?: false }.distinctSetting()

// 默认开启，关闭后退化为整行高亮
fun Context.wordByWordRenderingFlow(): Flow<Boolean> =
    settingsDataStore.data.map { it[wordByWordRenderingKey] ?: true }.distinctSetting()

// 默认开启，关闭后滑动不切歌
fun Context.swipeToChangeTrackFlow(): Flow<Boolean> =
    settingsDataStore.data.map { it[swipeToChangeTrackKey] ?: true }.distinctSetting()

// 默认关闭，开启后背景缓慢流动
fun Context.backgroundFlowEnabledFlow(): Flow<Boolean> =
    settingsDataStore.data.map { it[backgroundFlowEnabledKey] ?: false }.distinctSetting()

// 默认关闭，开启后扫描时把视频作为音频纳入曲库
private val scanVideosKey = booleanPreferencesKey("scan_videos")

// 默认关闭，开启后接管 USB 接口写出
private val usbExclusiveOutputModeKey = booleanPreferencesKey("usb_raw_exclusive_mode")

fun Context.usbExclusiveOutputModeFlow(): Flow<Boolean> =
    settingsDataStore.data.map { it[usbExclusiveOutputModeKey] ?: false }.distinctSetting()

// 数字独占音量，单位 1/256 dB，空即默认 -30dB
private val exclusiveDigitalVolumeUnitsKey = intPreferencesKey("usb_exclusive_digital_volume_units")

// 用户硬件音量设置，单位 1/256 dB，空即按设备区间 25% 取默认
private val exclusiveHardwareVolumeUnitsKey = intPreferencesKey("usb_exclusive_hardware_volume_units")

// 独占曾改写硬件音量但进程未正常归还：下次启动兜底恢复
private val usbExclusiveHardwareVolumeTouchedKey =
    booleanPreferencesKey("usb_exclusive_hardware_volume_touched")

// 默认关闭，开启后按 ReplayGain 增益
private val volumeGainEnabledKey = booleanPreferencesKey("volume_gain_enabled")

fun Context.volumeGainEnabledFlow(): Flow<Boolean> =
    settingsDataStore.data.map { it[volumeGainEnabledKey] ?: false }.distinctSetting()

fun Context.exclusiveDigitalVolumeUnitsFlow(): Flow<Int?> =
    settingsDataStore.data.map { it[exclusiveDigitalVolumeUnitsKey] }.distinctSetting()

fun Context.exclusiveHardwareVolumeUnitsFlow(): Flow<Int?> =
    settingsDataStore.data.map { it[exclusiveHardwareVolumeUnitsKey] }.distinctSetting()

fun Context.usbExclusiveHardwareVolumeTouchedFlow(): Flow<Boolean> =
    settingsDataStore.data.map { it[usbExclusiveHardwareVolumeTouchedKey] ?: false }.distinctSetting()

suspend fun Context.isScanVideosEnabled(): Boolean =
    runCatching { settingsDataStore.data.first().toPlaybackSettings().scanVideos }.getOrDefault(false)

suspend fun Context.saveExclusiveDigitalVolumeUnits(units: Int) = withContext(Dispatchers.IO) {
    settingsDataStore.edit { it[exclusiveDigitalVolumeUnitsKey] = units }
}

suspend fun Context.saveExclusiveHardwareVolumeUnits(units: Int) = withContext(Dispatchers.IO) {
    settingsDataStore.edit { it[exclusiveHardwareVolumeUnitsKey] = units }
}

suspend fun Context.saveUsbExclusiveHardwareVolumeTouched(touched: Boolean) = withContext(Dispatchers.IO) {
    settingsDataStore.edit { it[usbExclusiveHardwareVolumeTouchedKey] = touched }
}

suspend fun Context.saveUsbExclusiveOutputMode(enabled: Boolean) = withContext(Dispatchers.IO) {
    settingsDataStore.edit { it[usbExclusiveOutputModeKey] = enabled }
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
    val syncPlaybackEnabled: Boolean = false,
)

// 默认值规则集中在此，界面与仓库共用
internal fun playbackSettingsOf(
    miniPlayerEnabled: Boolean?,
    wordByWordRendering: Boolean?,
    swipeToChangeTrack: Boolean?,
    backgroundFlow: Boolean?,
    scanVideos: Boolean?,
    usbExclusiveOutput: Boolean?,
    volumeGain: Boolean?,
    syncPlaybackEnabled: Boolean? = null,
): PlaybackSettings = PlaybackSettings(
    miniPlayerEnabled = miniPlayerEnabled ?: false,
    wordByWordRendering = wordByWordRendering ?: true,
    swipeToChangeTrack = swipeToChangeTrack ?: true,
    backgroundFlow = backgroundFlow ?: false,
    scanVideos = scanVideos ?: false,
    usbExclusiveOutput = usbExclusiveOutput ?: false,
    volumeGain = volumeGain ?: false,
    syncPlaybackEnabled = syncPlaybackEnabled ?: false,
)

internal fun Preferences.toPlaybackSettings(): PlaybackSettings = playbackSettingsOf(
    miniPlayerEnabled = this[miniPlayerEnabledKey],
    wordByWordRendering = this[wordByWordRenderingKey],
    swipeToChangeTrack = this[swipeToChangeTrackKey],
    backgroundFlow = this[backgroundFlowEnabledKey],
    scanVideos = this[scanVideosKey],
    usbExclusiveOutput = this[usbExclusiveOutputModeKey],
    volumeGain = this[volumeGainEnabledKey],
    syncPlaybackEnabled = this[syncPlaybackEnabledKey],
)

// 整组同次落盘，未改项写回原值
internal fun MutablePreferences.applyPlaybackSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
    val next = transform(toPlaybackSettings())
    this[miniPlayerEnabledKey] = next.miniPlayerEnabled
    this[wordByWordRenderingKey] = next.wordByWordRendering
    this[swipeToChangeTrackKey] = next.swipeToChangeTrack
    this[backgroundFlowEnabledKey] = next.backgroundFlow
    this[scanVideosKey] = next.scanVideos
    this[usbExclusiveOutputModeKey] = next.usbExclusiveOutput
    this[volumeGainEnabledKey] = next.volumeGain
    this[syncPlaybackEnabledKey] = next.syncPlaybackEnabled
}