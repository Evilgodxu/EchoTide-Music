package com.yichao.evilgodxu.feature.home.component.audioinfo

import com.yichao.evilgodxu.core.audio.usb.BitPerfectReason
import com.yichao.evilgodxu.core.audio.usb.BitPerfectStatus
import com.yichao.evilgodxu.core.audio.usb.ClockVerification
import com.yichao.evilgodxu.core.audio.usb.PayloadAudit
import com.yichao.evilgodxu.core.audio.usb.TransportLoss
import com.yichao.evilgodxu.feature.home.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放面板顶部继续下拉收起的累计判定 */
class AudioInfoSheetTest {

    private val clockVerified = ClockVerification(verified = true)
    private val payloadVerified = PayloadAudit(verified = true)

    @Test
    fun `位完美已核验时三项证据都不成行`() {
        val rows = bitPerfectEvidenceRows(
            BitPerfectStatus(
                verified = true,
                reason = BitPerfectReason.NONE,
                clock = clockVerified,
                payloadAudit = payloadVerified,
                transportLoss = TransportLoss.NONE,
            )
        )
        assertEquals(BitPerfectEvidenceRows(clock = false, payloadAudit = false, transportLoss = false), rows)
    }

    @Test
    fun `时钟未核验时只露出时钟行`() {
        val rows = bitPerfectEvidenceRows(
            BitPerfectStatus(
                verified = false,
                reason = BitPerfectReason.CLOCK_UNVERIFIED,
                clock = ClockVerification(verified = false),
                payloadAudit = payloadVerified,
                transportLoss = TransportLoss.NONE,
            )
        )
        assertEquals(BitPerfectEvidenceRows(clock = true, payloadAudit = false, transportLoss = false), rows)
    }

    @Test
    fun `负载审计未通过时只露出负载审计行`() {
        val rows = bitPerfectEvidenceRows(
            BitPerfectStatus(
                verified = false,
                reason = BitPerfectReason.PAYLOAD_AUDIT,
                clock = clockVerified,
                payloadAudit = PayloadAudit(verified = false, constantSeconds = 3),
                transportLoss = TransportLoss.NONE,
            )
        )
        assertEquals(BitPerfectEvidenceRows(clock = false, payloadAudit = true, transportLoss = false), rows)
    }

    @Test
    fun `出现丢帧时只露出传输丢失行`() {
        val rows = bitPerfectEvidenceRows(
            BitPerfectStatus(
                verified = false,
                reason = BitPerfectReason.TRANSPORT_LOSS,
                clock = clockVerified,
                payloadAudit = payloadVerified,
                transportLoss = TransportLoss(lostFrames = 12),
            )
        )
        assertEquals(BitPerfectEvidenceRows(clock = false, payloadAudit = false, transportLoss = true), rows)
    }

    @Test
    fun `传输被阻断但计数为零时仍露出传输丢失行`() {
        val rows = bitPerfectEvidenceRows(
            BitPerfectStatus(
                verified = false,
                reason = BitPerfectReason.TRANSPORT_LOSS,
                clock = clockVerified,
                payloadAudit = payloadVerified,
                transportLoss = TransportLoss.NONE,
            )
        )
        assertEquals(BitPerfectEvidenceRows(clock = false, payloadAudit = false, transportLoss = true), rows)
    }

    @Test
    fun `共享输出与响度均衡分别成项且响度均衡列在末尾`() {
        val status = BitPerfectStatus(
            verified = false,
            reason = BitPerfectReason.SHARED_OUTPUT,
            clock = clockVerified,
            payloadAudit = payloadVerified,
            transportLoss = TransportLoss.NONE,
        )
        assertEquals(
            listOf(R.string.audio_info_reason_shared),
            bitPerfectFieldRes(status, volumeGainApplied = false),
        )
        assertEquals(
            listOf(R.string.audio_info_reason_shared, R.string.audio_info_reason_loudness),
            bitPerfectFieldRes(status, volumeGainApplied = true),
        )
    }

    @Test
    fun `响度均衡阻断时只列响度均衡且不重复追加`() {
        val status = BitPerfectStatus(
            verified = false,
            reason = BitPerfectReason.GAIN_APPLIED,
            clock = clockVerified,
            payloadAudit = payloadVerified,
            transportLoss = TransportLoss.NONE,
        )
        assertEquals(
            listOf(R.string.audio_info_reason_loudness),
            bitPerfectFieldRes(status, volumeGainApplied = true),
        )
    }

    @Test
    fun `其他阻断下响度均衡生效仍追加在末尾`() {
        val status = BitPerfectStatus(
            verified = false,
            reason = BitPerfectReason.CLOCK_UNVERIFIED,
            clock = ClockVerification(verified = false),
            payloadAudit = payloadVerified,
            transportLoss = TransportLoss.NONE,
        )
        assertEquals(
            listOf(R.string.audio_info_reason_clock, R.string.audio_info_reason_loudness),
            bitPerfectFieldRes(status, volumeGainApplied = true),
        )
    }

    @Test
    fun `横屏播放面板占满全屏高度`() {
        assertEquals(1f, audioInfoSheetHeightFraction(isLandscape = true))
    }

    @Test
    fun `竖屏播放面板保持半屏高度`() {
        assertEquals(0.5f, audioInfoSheetHeightFraction(isLandscape = false))
    }

    @Test
    fun `到顶后继续下拉越过阈值触发收起`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertFalse(dismiss.onDrag(60f, atTop = true))
        assertTrue(dismiss.onDrag(50f, atTop = true))
    }

    @Test
    fun `累计正好等于阈值不触发`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertFalse(dismiss.onDrag(50f, atTop = true))
        assertFalse(dismiss.onDrag(50f, atTop = true))
        assertTrue(dismiss.onDrag(1f, atTop = true))
    }

    @Test
    fun `未到顶部不累计下拉`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertFalse(dismiss.onDrag(80f, atTop = false))
        assertFalse(dismiss.onDrag(80f, atTop = true))
    }

    @Test
    fun `回拖向上清零已累计距离`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertFalse(dismiss.onDrag(80f, atTop = true))
        assertFalse(dismiss.onDrag(-10f, atTop = true))
        assertFalse(dismiss.onDrag(50f, atTop = true))
        assertTrue(dismiss.onDrag(60f, atTop = true))
    }

    @Test
    fun `触发收起后同一手势不再重复触发`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertTrue(dismiss.onDrag(120f, atTop = true))
        assertFalse(dismiss.onDrag(120f, atTop = true))
    }

    @Test
    fun `面板重新打开复位后可再次下拉收起`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertTrue(dismiss.onDrag(120f, atTop = true))
        dismiss.reset()
        assertTrue(dismiss.onDrag(120f, atTop = true))
    }
}