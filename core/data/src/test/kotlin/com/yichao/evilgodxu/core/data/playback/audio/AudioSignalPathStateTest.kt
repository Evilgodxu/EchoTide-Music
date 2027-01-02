package com.yichao.evilgodxu.core.data.playback.audio

import com.yichao.evilgodxu.core.audio.stream.AudioStreamSpec
import com.yichao.evilgodxu.core.model.AudioSignalPathFormat
import com.yichao.evilgodxu.core.model.MusicTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 音源替换后链路读数归属：旧源占用时清空，待新源重新落定 */
class AudioSignalPathStateTest {

    private fun track(id: Long, uri: String) = MusicTrack(
        id = id,
        path = "",
        audioUri = uri,
        title = "t",
        artist = "a",
        duration = 1_000L,
        albumId = 0L,
    )

    private fun newState(currentTrack: () -> MusicTrack?) = AudioSignalPathState(
        scope = { CoroutineScope(Dispatchers.Unconfined) },
        context = { null },
        currentTrack = currentTrack,
    )

    private fun AudioSignalPathState.seedOwned(track: MusicTrack, decoder: String) {
        audioSignalPathFormat = AudioSignalPathFormat(
            format = "MP3",
            sampleRate = 44_100,
            outputRate = 44_100,
            bitDepth = 16,
            channels = 2,
            bitrate = 320,
        )
        audioSignalPathTrackId = track.id
        audioSignalPathSourceUri = track.audioUri
        audioDecoderName = decoder
        audioDecodedSpec = AudioStreamSpec(codec = "PCM", sampleRate = 44_100, bitWidth = 16, isFloat = false, channels = 2)
        recordOutputSpec(AudioStreamSpec(codec = "PCM", sampleRate = 48_000, bitWidth = 16, isFloat = true, channels = 2))
    }

    @Test
    fun `当前曲换源后清空旧源归属与链路读数`() {
        val old = track(1L, "content://old.mp3")
        val upgraded = old.copy(audioUri = "content://new.flac")
        var current: MusicTrack? = upgraded
        val state = newState { current }
        current = old
        state.seedOwned(old, decoder = "MP3")
        current = upgraded

        state.onTrackSourceReplaced(upgraded)

        assertNull(state.audioSignalPathFormat)
        assertNull(state.audioSignalPathTrackId)
        assertNull(state.audioSignalPathSourceUri)
        assertNull(state.audioDecoderName)
        assertNull(state.audioDecodedSpec)
        assertNull(state.outputStreamSpec)
        assertFalse(state.isCurrentForCurrentTrack)
    }

    @Test
    fun `链路已归属新源时重复通知不打断新读数`() {
        val old = track(1L, "content://old.mp3")
        val upgraded = old.copy(audioUri = "content://new.flac")
        val state = newState { upgraded }
        state.seedOwned(upgraded, decoder = "FLAC")
        state.audioSignalPathFormat = state.audioSignalPathFormat?.copy(format = "FLAC")

        state.onTrackSourceReplaced(upgraded)

        assertEquals("FLAC", state.audioSignalPathFormat?.format)
        assertEquals(upgraded.audioUri, state.audioSignalPathSourceUri)
        assertEquals("FLAC", state.audioDecoderName)
    }

    @Test
    fun `响度均衡生效读数随上报更新且拆流清空`() {
        val state = newState { null }

        state.recordVolumeGainApplied(true)
        assertEquals(true, state.volumeGainApplied)

        state.clearChainReadings()
        assertFalse(state.volumeGainApplied)
    }

    @Test
    fun `独占音量变化推进序号供界面重读`() {
        val state = newState { null }
        val before = state.state.value.exclusiveVolumeRevision

        state.recordExclusiveVolumeChanged()

        assertEquals(before + 1, state.state.value.exclusiveVolumeRevision)
    }

    @Test
    fun `非当前曲换源不影响当前链路读数`() {
        val current = track(2L, "content://current.flac")
        val queuedOld = track(1L, "content://queued.mp3")
        val queuedNew = queuedOld.copy(audioUri = "content://queued.flac")
        val state = newState { current }
        state.seedOwned(current, decoder = "FLAC")

        state.onTrackSourceReplaced(queuedNew)

        assertEquals(current.id, state.audioSignalPathTrackId)
        assertEquals(current.audioUri, state.audioSignalPathSourceUri)
        assertEquals("FLAC", state.audioDecoderName)
    }
}
