package com.yichao.evilgodxu.data.music.playback.usb

/**
 * 独占直通何时不再逐位可靠；按优先级只报第一个阻断原因。
 *
 * 顺序固定：路由与流在不在，再到格式与处理是否动过样本，最后才是传输与负载核验。
 */
enum class BitPerfectReason {
    /** 全部条件成立 */
    NONE,

    /** 输出没有走 USB 独占 */
    SHARED_OUTPUT,

    /** 独占流未建起或已停止 */
    STREAM_INACTIVE,

    /** 采样率未获设备回读核验 */
    CLOCK_UNVERIFIED,

    /** 设备接不下源采样率，写出侧做了重采样 */
    RESAMPLED,

    /** 软件数字音量在衰减或静音 */
    SOFTWARE_VOLUME,

    /** 响度均衡或转场增益改写过样本 */
    GAIN_APPLIED,

    /** 本条流出现过等时传输丢失 */
    TRANSPORT_LOSS,

    /** 线上负载审计尚未通过或已失效 */
    PAYLOAD_AUDIT,
}

/** 采样率核验方式 */
enum class ClockVerificationMethod {
    /** 未做核验 */
    NONE,

    /** 设备只有固定档位，按描述符声明核对 */
    FIXED_RATE,

    /** 写采样率后由设备回读核对 */
    CONTROL_READBACK,
}

/**
 * 时钟核验快照：写请求是否被应答、设备回报的采样率是否与请求一致。
 * [reportedRate] 为 null 表示设备无应答。
 */
data class ClockVerification(
    val attempted: Boolean = false,
    val writeAcknowledged: Boolean = false,
    val verified: Boolean = false,
    val requestedRate: Int = 0,
    val reportedRate: Int? = null,
    val method: ClockVerificationMethod = ClockVerificationMethod.NONE,
) {
    companion object {
        val NONE = ClockVerification()
    }
}

/** 线上负载审计：真实音频应随时间变化，持续恒定为死链路或管线失效 */
data class PayloadAudit(
    val verified: Boolean = false,
    /** 连续审计失败的时长时间，秒 */
    val constantSeconds: Long = 0L,
)

/** 本条流累计的等时传输丢失 */
data class TransportLoss(
    val lostFrames: Long = 0L,
    val shortPackets: Long = 0L,
    val zeroPackets: Long = 0L,
    val failedUrbs: Long = 0L,
) {
    val lossless: Boolean
        get() = lostFrames == 0L && failedUrbs == 0L

    companion object {
        val NONE = TransportLoss()
    }
}

/** 位完美核验结果：结论、原因与三项证据 */
data class BitPerfectStatus(
    val verified: Boolean,
    val reason: BitPerfectReason,
    val clock: ClockVerification = ClockVerification.NONE,
    val payloadAudit: PayloadAudit = PayloadAudit(),
    val transportLoss: TransportLoss = TransportLoss.NONE,
) {
    companion object {
        val INACTIVE = BitPerfectStatus(false, BitPerfectReason.STREAM_INACTIVE)
    }
}

/**
 * 按当前独占链路的输入条件给出核验结果。
 *
 * 位深向上零填充不丢样本，不列为阻断；会改写样本或改变时基的环节（重采样、软件数字音量、
 * 增益与转场斜坡）以及失去核验的时钟、传输、负载，都会让结论落为未成立。
 */
internal fun evaluateBitPerfect(
    streamActive: Boolean,
    clock: ClockVerification,
    resampled: Boolean,
    softwareVolumeApplied: Boolean,
    gainApplied: Boolean,
    transportUnverified: Boolean,
    transportLoss: TransportLoss,
    payloadAudit: PayloadAudit,
): BitPerfectStatus {
    val reason = when {
        !streamActive -> BitPerfectReason.STREAM_INACTIVE
        !clock.verified -> BitPerfectReason.CLOCK_UNVERIFIED
        resampled -> BitPerfectReason.RESAMPLED
        softwareVolumeApplied -> BitPerfectReason.SOFTWARE_VOLUME
        gainApplied -> BitPerfectReason.GAIN_APPLIED
        transportUnverified || !transportLoss.lossless -> BitPerfectReason.TRANSPORT_LOSS
        !payloadAudit.verified -> BitPerfectReason.PAYLOAD_AUDIT
        else -> BitPerfectReason.NONE
    }
    return BitPerfectStatus(
        verified = reason == BitPerfectReason.NONE,
        reason = reason,
        clock = clock,
        payloadAudit = payloadAudit,
        transportLoss = transportLoss,
    )
}

/** 路由不在独占时，对外统一报共享输出；证据字段保留供面板展开查看 */
internal fun BitPerfectStatus.forRoute(exclusive: Boolean): BitPerfectStatus =
    if (exclusive) this else copy(verified = false, reason = BitPerfectReason.SHARED_OUTPUT)