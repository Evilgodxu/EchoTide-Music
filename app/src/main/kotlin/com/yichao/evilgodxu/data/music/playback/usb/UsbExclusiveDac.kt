package com.yichao.evilgodxu.data.music.playback.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import com.yichao.evilgodxu.data.music.playback.audio.HardwareVolumeRange
import com.yichao.evilgodxu.data.music.playback.audio.UsbExclusiveDeviceInfo
import com.yichao.evilgodxu.data.music.playback.audio.defaultHardwareVolume
import com.yichao.evilgodxu.log.CrashLogManager
import com.yichao.evilgodxu.utils.ignoreFailure
import java.io.Closeable
import java.util.concurrent.locks.ReentrantLock

// 日志类名：接管与归还仅出错时记录
private const val LOG_TAG = "UsbExclusiveDac"

// 对齐 Flick：alt0 后留 50ms，切到目标 alt 后再留 50ms，均不送流
private const val IDLE_SETTLE_MS = 50L
private const val ALT_ENABLE_SETTLE_MS = 50L

/**
 * 对一台 USB 解码器的独占接管。
 *
 * claimInterface 解绑驱动，设备消失。
 * 控制与流接口须一并接管，只接一半不成立。
 * 释放走 close，逐个归还接口，驱动随后重绑。
 */
internal class UsbExclusiveDac private constructor(
    val device: UsbDevice,
    val descriptors: UsbAudioDevice,
    private val connection: UsbDeviceConnection,
    private val claimed: List<UsbInterface>,
) : Closeable, UsbExclusiveSession {

    /** 设备名，取不到产品名时退回节点名 */
    val deviceName: String = deviceNameOf(device)

    /** 设备声明的可播放格式，供写出侧挑选 */
    override val formats: List<UsbAudioOutputFormat> get() = descriptors.outputs

    /**
     * 设备侧操作的互斥锁。
     * 关闭后再发请求即 use-after-free。
     */
    private val deviceLock = ReentrantLock()

    /** 已归还，此后设备调用一律按失败返回 */
    private var closed = false

    /** 采样率与音量控制，只在本类锁内取用 */
    private val control = UsbAudioControl(connection, descriptors)

    /** 读到区间后留用的播放链特征单元与区间，只在锁内读写 */
    private var volumeUnit: UsbAudioFeatureUnit? = null
    private var volumeRange: HardwareVolumeRange? = null
    /** 当前是否写过硬件音量；写过才在归还时恢复到中立位置 */
    private var hardwareVolumeWritten = false

    /** 最近一次流就绪时的采样率核验结果，供位完美核验读取 */
    @Volatile
    private var lastClockVerification = ClockVerification.NONE

    override val clockVerification: ClockVerification
        get() = lastClockVerification

    /**
     * 读一次硬件音量区间并记住承载单元。
     * 设备未声明可写声道或读不到区间时返回 null，音量全部留在软件侧。
     */
    fun hardwareVolumeRange(): HardwareVolumeRange? = withDevice(null) {
        val unit = descriptors.outputs
            .firstNotNullOfOrNull { descriptors.playbackFeatureUnit(it) }
            ?: return@withDevice null
        val range = control.readVolumeRange(unit) ?: return@withDevice null
        volumeUnit = unit
        volumeRange = range
        range
    }

    /** 写硬件音量，单位 1/256 dB；未读到区间即失败。只有真正写成才记归还标记，写失败不触发额外写入 */
    fun setHardwareVolume(value: Int): Boolean = withDevice(false) {
        val unit = volumeUnit ?: return@withDevice false
        val written = control.setVolume(unit, value)
        if (written) hardwareVolumeWritten = true
        written
    }

    /**
     * 锁内执行一次设备操作，已归还时返回 fallback。
     * 归还窗口期内仍会被调用，须容错。
     */
    private inline fun <T> withDevice(fallback: T, block: () -> T): T {
        deviceLock.lock()
        try {
            if (closed) return fallback
            return block()
        } finally {
            deviceLock.unlock()
        }
    }

    /**
     * 设备节点 fd，已归还时为 -1。
     * 原生等时层靠它提交 URB，Java USB 无此入口。
     */
    override val fileDescriptor: Int get() = withDevice(-1) { connection.fileDescriptor }

    /** 已就绪流接口号，0 表示未就绪，停止输出时据此退零带宽 */
    private var activeStreamInterface = 0

    /**
     * 已读过的时钟档位，同一时钟源共享。
     * 播放线程与主线程都会读，故用并发映射。
     */
    private val clockRates = java.util.concurrent.ConcurrentHashMap<Int, List<Int>>()

    /**
     * 设备声明的播放能力。
     * 独占期间平台查不到，只能问一次时钟并缓存。
     * 已归还时返回 null。
     */
    fun declaredCapabilities(): UsbExclusiveDeviceInfo? =
        withDevice(null) { usbAudioDeviceInfo(deviceName, descriptors, control, clockRates) }
            // 独占是唯一读得到声明的路，留一份给诊断报告引用
            ?.also { UsbAudioCapabilities.remember(it) }

    /**
     * 设备声明的采样率档位：描述符并上 UAC2 时钟。
     * 首次读取后缓存——流式播放期间再发控制请求，部分 DAC 会当场响一下。
     */
    @Volatile
    private var declaredRates: List<Int>? = null

    override fun declaredSampleRates(): List<Int> {
        declaredRates?.let { return it }
        return (declaredCapabilities()?.supportedSampleRates ?: emptyList()).also { declaredRates = it }
    }

    /**
     * 让设备按格式与采样率就绪，成功即可建流。
     *
     * 换档一律先退回零带宽：端点使能期间停在旧档时，要等切换流程走完。
     *
     * 时钟每次都要写，包括自适应端点。它名义上按包节奏取速率，实际不会跟随主机的包长变化：
     * 不写就停在上一次的采样率上，主机送去的包全被丢掉，表现是整段无声。
     *
     * 换档顺序对齐 Flick：退回 alt0 → 等 50ms → 写 UAC2 时钟并等 20ms 回读校验 →
     * 切目标 alt → 等 50ms → 做一次切档后时钟复核，异常才重写。UAC1 的速率挂在端点上，
     * 在切 alt 前后各写一次。所有失败路径都先退回零带宽再返回 false。
     */
    override fun prepareStream(format: UsbAudioOutputFormat, sampleRate: Int): Boolean =
        withDevice(false) { prepareStreamLocked(format, sampleRate) }

    private fun prepareStreamLocked(format: UsbAudioOutputFormat, sampleRate: Int): Boolean {
        if (descriptors.uacVersion == 2) {
            return prepareUac2StreamLocked(format, sampleRate)
        }
        return prepareUac1StreamLocked(format, sampleRate)
    }

    private fun prepareUac2StreamLocked(format: UsbAudioOutputFormat, sampleRate: Int): Boolean {
        val clockSource = descriptors.resolveClockSource(format.clockId) {
            control.selectedClockPin(it)
        }
        if (clockSource == 0) {
            lastClockVerification = ClockVerification(
                requestedRate = sampleRate,
                method = ClockVerificationMethod.CONTROL_READBACK,
            )
            return false
        }
        // UAC2 档位要问时钟，再据实核对
        val supported = clockRates.getOrPut(clockSource) { control.readClockRates(clockSource) }
        if (supported.isNotEmpty() && !supported.contains(sampleRate)) {
            lastClockVerification = ClockVerification(
                requestedRate = sampleRate,
                method = ClockVerificationMethod.CONTROL_READBACK,
            )
            return false
        }

        idleLocked()
        sleepIdleSettle()
        val deviceRate = control.setClockRate(clockSource, sampleRate)
        if (deviceRate != 0 && deviceRate != sampleRate) {
            lastClockVerification = readbackClock(sampleRate, deviceRate, verified = false)
            idleLocked()
            return false
        }
        // 回读 0 只是没应答，不足以否掉本次独占
        if (deviceRate == 0) {
            CrashLogManager.logException(
                LOG_TAG,
                "时钟源 #$clockSource 采样率读写均无应答（请求 $sampleRate），本次独占未经速率核验",
                null,
            )
        }
        if (!enableStream(format)) {
            lastClockVerification = readbackClock(sampleRate, deviceRate, verified = deviceRate == sampleRate)
            return false
        }
        sleepAltEnableSettle()
        // 切 alt 后复核时钟；部分设备会被复位，漂移时重写一次
        val postAltRate = control.readClockRate(clockSource)
        var reported = when {
            postAltRate != 0 -> postAltRate
            deviceRate != 0 -> deviceRate
            else -> 0
        }
        if (postAltRate != 0 && postAltRate != sampleRate) {
            val retry = control.setClockRate(clockSource, sampleRate)
            if (retry != 0 && retry != sampleRate) {
                lastClockVerification = readbackClock(sampleRate, retry, verified = false)
                idleLocked()
                return false
            }
            if (retry == sampleRate) reported = retry
        }
        val acknowledged = deviceRate != 0 || postAltRate != 0
        lastClockVerification = ClockVerification(
            attempted = true,
            writeAcknowledged = acknowledged,
            verified = reported == sampleRate,
            requestedRate = sampleRate,
            reportedRate = reported.takeIf { it != 0 },
            method = ClockVerificationMethod.CONTROL_READBACK,
        )
        return true
    }

    private fun prepareUac1StreamLocked(format: UsbAudioOutputFormat, sampleRate: Int): Boolean {
        if (!format.supportsRate(sampleRate)) {
            lastClockVerification = ClockVerification(requestedRate = sampleRate)
            return false
        }
        // 先清掉上一档的核验结论，后续按实际协商结果覆盖
        lastClockVerification = ClockVerification(requestedRate = sampleRate)
        idleLocked()
        sleepIdleSettle()
        val rateSettable = format.rateControlOnEndpoint || format.continuousRates ||
            format.rates.size > 1
        // 对齐 Flick：切 alt 前先试一次端点速率，失败不拦截，alt 使能后再写并校验
        if (rateSettable) control.setEndpointRate(format.endpointAddress, sampleRate)
        val fixedDeclaredRate = !rateSettable && format.rates.size == 1
        if (fixedDeclaredRate) {
            lastClockVerification = ClockVerification(
                verified = true,
                requestedRate = sampleRate,
                reportedRate = sampleRate,
                method = ClockVerificationMethod.FIXED_RATE,
            )
        }
        if (!enableStream(format)) {
            if (rateSettable || !fixedDeclaredRate) {
                lastClockVerification = ClockVerification(
                    requestedRate = sampleRate,
                    method = if (rateSettable) ClockVerificationMethod.CONTROL_READBACK else ClockVerificationMethod.NONE,
                )
            }
            return false
        }
        sleepAltEnableSettle()
        val deviceRate =
            if (rateSettable) control.setEndpointRate(format.endpointAddress, sampleRate) else 0
        if (deviceRate != 0 && deviceRate != sampleRate) {
            lastClockVerification = readbackClock(sampleRate, deviceRate, verified = false)
            idleLocked()
            return false
        }
        if (rateSettable) {
            lastClockVerification = ClockVerification(
                attempted = true,
                writeAcknowledged = deviceRate != 0,
                verified = deviceRate == sampleRate,
                requestedRate = sampleRate,
                reportedRate = deviceRate.takeIf { it != 0 },
                method = ClockVerificationMethod.CONTROL_READBACK,
            )
        }
        return true
    }

    private fun readbackClock(sampleRate: Int, deviceRate: Int, verified: Boolean): ClockVerification =
        ClockVerification(
            attempted = true,
            writeAcknowledged = deviceRate != 0,
            verified = verified,
            requestedRate = sampleRate,
            reportedRate = deviceRate.takeIf { it != 0 },
            method = ClockVerificationMethod.CONTROL_READBACK,
        )

    /** 按新档使能流接口，并记下它供 [idle] 退回 */
    private fun enableStream(format: UsbAudioOutputFormat): Boolean {
        val ok = selectAlternateSetting(format.interfaceNumber, format.altSetting)
        if (ok) activeStreamInterface = format.interfaceNumber
        return ok
    }

    /**
     * 把流接口退回零带宽，仍保持接管。
     * 零带宽免得白占，换曲不必重 claim。
     */
    override fun idle() = withDevice(Unit) { idleLocked() }

    private fun idleLocked() {
        val streamInterface = activeStreamInterface
        if (streamInterface == 0) return
        activeStreamInterface = 0
        selectAlternateSetting(streamInterface, 0)
    }

    private fun sleepIdleSettle() = sleepMs(IDLE_SETTLE_MS)

    private fun sleepAltEnableSettle() = sleepMs(ALT_ENABLE_SETTLE_MS)

    private fun sleepMs(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /** 选定备用设置：等时端点只在非零档存在 */
    private fun selectAlternateSetting(interfaceNumber: Int, altSetting: Int): Boolean {
        val target = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { it.id == interfaceNumber && it.alternateSetting == altSetting }
            ?: return false
        return connection.setInterface(target)
    }

    /**
     * 归还设备，逐个归还接口并关闭。
     * 全程持锁等控制请求结束，之后按失败返回。
     */
    override fun close() {
        deviceLock.lock()
        try {
            if (closed) return
            // 交还前先把流接口退回零带宽：接口被收走时设备仍停在使能态，是它无从收尾的状态
            idleLocked()
            restoreHardwareVolumeLocked()
            closed = true
            // 反序归还，与接管的嵌套顺序相反
            for (intf in claimed.asReversed()) {
                runCatching { connection.releaseInterface(intf) }
                    .onFailure { CrashLogManager.logException(LOG_TAG, "归还接口 ${intf.id} 失败", it) }
            }
            runCatching { connection.close() }
                .onFailure { CrashLogManager.logException(LOG_TAG, "关闭设备连接失败", it) }
        } finally {
            deviceLock.unlock()
        }
    }

    private fun restoreHardwareVolumeLocked() {
        if (!hardwareVolumeWritten) return
        val unit = volumeUnit ?: return
        val range = volumeRange ?: return
        val restored = runCatching {
            control.setVolume(unit, defaultHardwareVolume(range))
        }.onFailure {
            CrashLogManager.logException(LOG_TAG, "归还前恢复设备硬件音量失败", it)
        }.getOrDefault(false)
        if (restored) hardwareVolumeWritten = false
    }

    companion object {

        /** 当前接入的 USB 音频解码器；可能不止一台 */
        fun attachedDacs(manager: UsbManager): List<UsbDevice> =
            manager.deviceList.values.filter { UsbAudioInterfaces.isUsbAudioOutput(it) }

        /** 设备名，取不到产品名时退回节点名；归还后仍按它认回同一台 */
        fun deviceNameOf(device: UsbDevice): String =
            device.productName?.takeIf { it.isNotBlank() } ?: device.deviceName

        fun isAudioDac(device: UsbDevice): Boolean = UsbAudioInterfaces.isUsbAudioOutput(device)

        /**
         * 接管 device，调用方须已授权。
         * 失败返回 null，本次退回平台。
         */
        fun open(manager: UsbManager, device: UsbDevice): UsbExclusiveDac? {
            if (!manager.hasPermission(device)) return null
            val connection = manager.openDevice(device) ?: return null
            val claimed = mutableListOf<UsbInterface>()
            try {
                for (intf in UsbAudioInterfaces.playbackInterfaces(device)) {
                    // force 才解绑内核驱动，否则声明必然失败
                    if (!connection.claimInterface(intf, true)) {
                        throw IllegalStateException("接口 ${intf.id} 声明失败（内核驱动可能仍在持有）")
                    }
                    claimed += intf
                }
                if (claimed.isEmpty()) {
                    throw IllegalStateException("设备未暴露 USB 音频接口")
                }
                val raw = connection.rawDescriptors
                    ?: throw IllegalStateException("读取原始描述符失败")
                val parsed = UsbAudioDescriptorParser.parse(raw)
                if (parsed.uacVersion == 0 || parsed.outputs.isEmpty()) {
                    throw IllegalStateException(
                        "描述符未给出可播放的音频格式（UAC 版本 ${parsed.uacVersion}）",
                    )
                }
                return UsbExclusiveDac(device, parsed, connection, claimed)
            } catch (t: Throwable) {
                CrashLogManager.logException(LOG_TAG, "接管 ${device.deviceName} 失败，已回滚", t)
                for (intf in claimed.asReversed()) {
                    ignoreFailure { connection.releaseInterface(intf) }
                }
                ignoreFailure { connection.close() }
                return null
            }
        }
    }
}
