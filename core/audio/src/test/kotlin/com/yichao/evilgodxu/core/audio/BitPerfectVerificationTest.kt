package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.usb.BitPerfectReason
import com.yichao.evilgodxu.core.audio.usb.BitPerfectStatus
import com.yichao.evilgodxu.core.audio.usb.ClockVerification
import com.yichao.evilgodxu.core.audio.usb.ClockVerificationMethod
import com.yichao.evilgodxu.core.audio.usb.PayloadAudit
import com.yichao.evilgodxu.core.audio.usb.TransportLoss
import com.yichao.evilgodxu.core.audio.usb.evaluateBitPerfect
import com.yichao.evilgodxu.core.audio.usb.forRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 位完美核验：原因优先级、共享输出改写与各项证据透传 */
class BitPerfectVerificationTest {

    private val verifiedClock = ClockVerification(
        attempted = true,
        writeAcknowledged = true,
        verified = true,
        requestedRate = 48_000,
        reportedRate = 48_000,
        method = ClockVerificationMethod.CONTROL_READBACK,
    )
    private val verifiedPayload = PayloadAudit(verified = true)

    private fun evaluate(
        streamActive: Boolean = true,
        clock: ClockVerification = verifiedClock,
        resampled: Boolean = false,
        softwareVolumeApplied: Boolean = false,
        gainApplied: Boolean = false,
        transportUnverified: Boolean = false,
        transportLoss: TransportLoss = TransportLoss.NONE,
        payloadAudit: PayloadAudit = verifiedPayload,
    ): BitPerfectStatus = evaluateBitPerfect(
        streamActive = streamActive,
        clock = clock,
        resampled = resampled,
        softwareVolumeApplied = softwareVolumeApplied,
        gainApplied = gainApplied,
        transportUnverified = transportUnverified,
        transportLoss = transportLoss,
        payloadAudit = payloadAudit,
    )

    @Test
    fun `全部条件成立时核验通过`() {
        val status = evaluate()

        assertTrue(status.verified)
        assertEquals(BitPerfectReason.NONE, status.reason)
        assertEquals(verifiedClock, status.clock)
        assertEquals(verifiedPayload, status.payloadAudit)
        assertEquals(TransportLoss.NONE, status.transportLoss)
    }

    @Test
    fun `原因按固定优先级只报第一个阻断项`() {
        // 同时存在多个问题时，依次落向更靠前的原因
        assertEquals(
            BitPerfectReason.STREAM_INACTIVE,
            evaluate(streamActive = false, clock = ClockVerification.NONE, resampled = true).reason,
        )
        assertEquals(
            BitPerfectReason.CLOCK_UNVERIFIED,
            evaluate(clock = ClockVerification.NONE, resampled = true).reason,
        )
        assertEquals(
            BitPerfectReason.RESAMPLED,
            evaluate(resampled = true, softwareVolumeApplied = true).reason,
        )
        assertEquals(
            BitPerfectReason.SOFTWARE_VOLUME,
            evaluate(softwareVolumeApplied = true, gainApplied = true).reason,
        )
        assertEquals(
            BitPerfectReason.GAIN_APPLIED,
            evaluate(gainApplied = true, transportUnverified = true).reason,
        )
        assertEquals(
            BitPerfectReason.TRANSPORT_LOSS,
            evaluate(transportUnverified = true, payloadAudit = PayloadAudit(verified = false)).reason,
        )
        assertEquals(
            BitPerfectReason.PAYLOAD_AUDIT,
            evaluate(payloadAudit = PayloadAudit(verified = false)).reason,
        )
    }

    @Test
    fun `任意一项不成立都判未通过`() {
        val inactive = evaluate(streamActive = false)
        assertFalse(inactive.verified)
        assertEquals(BitPerfectReason.STREAM_INACTIVE, inactive.reason)

        val clockMissing = evaluate(clock = ClockVerification.NONE)
        assertFalse(clockMissing.verified)
        assertEquals(BitPerfectReason.CLOCK_UNVERIFIED, clockMissing.reason)

        val resampled = evaluate(resampled = true)
        assertFalse(resampled.verified)
        assertEquals(BitPerfectReason.RESAMPLED, resampled.reason)

        val software = evaluate(softwareVolumeApplied = true)
        assertFalse(software.verified)
        assertEquals(BitPerfectReason.SOFTWARE_VOLUME, software.reason)

        val gain = evaluate(gainApplied = true)
        assertFalse(gain.verified)
        assertEquals(BitPerfectReason.GAIN_APPLIED, gain.reason)

        val loss = evaluate(
            transportUnverified = true,
            transportLoss = TransportLoss(lostFrames = 12, shortPackets = 1),
        )
        assertFalse(loss.verified)
        assertEquals(BitPerfectReason.TRANSPORT_LOSS, loss.reason)
        assertEquals(12L, loss.transportLoss.lostFrames)
        assertEquals(1L, loss.transportLoss.shortPackets)

        val auditPending = evaluate(payloadAudit = PayloadAudit(verified = false, constantSeconds = 3))
        assertFalse(auditPending.verified)
        assertEquals(BitPerfectReason.PAYLOAD_AUDIT, auditPending.reason)
        assertEquals(3L, auditPending.payloadAudit.constantSeconds)
    }

    @Test
    fun `丢失统计非零但未置未核验标记时也判传输丢失`() {
        val status = evaluate(transportLoss = TransportLoss(failedUrbs = 1))

        assertFalse(status.verified)
        assertEquals(BitPerfectReason.TRANSPORT_LOSS, status.reason)
    }

    @Test
    fun `未走独占时统一改报共享输出并保留证据`() {
        val verified = evaluate()
        val shared = verified.forRoute(exclusive = false)

        assertFalse(shared.verified)
        assertEquals(BitPerfectReason.SHARED_OUTPUT, shared.reason)
        assertEquals(verified.clock, shared.clock)
        assertEquals(verified.payloadAudit, shared.payloadAudit)
        assertEquals(verified.transportLoss, shared.transportLoss)
        assertEquals(verified, verified.forRoute(exclusive = true))
    }
}