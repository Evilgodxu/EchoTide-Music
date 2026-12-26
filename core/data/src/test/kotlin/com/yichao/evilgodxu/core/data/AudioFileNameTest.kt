package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.download.audioFileName
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** 本地缓存音频只按歌曲标题与艺术家命名，除扩展名外不附加其他内容 */
class AudioFileNameTest {

    @Test
    fun `按标题与艺术家命名且不附加来源与ID`() {
        val result = NeteaseSongSearchResult(
            id = 186016L,
            title = "晴天",
            artist = "周杰伦",
            coverUrl = null,
        )
        assertEquals("晴天 - 周杰伦.mp3", audioFileName(result, "mp3"))
        assertEquals("晴天 - 周杰伦.flac", audioFileName(result, "flac"))
    }

    @Test
    fun `外部打开音频沿用同一命名规则`() {
        assertEquals("晴天 - 周杰伦.flac", audioFileName("晴天", "周杰伦", "flac"))
        assertEquals("晴天 - 周杰伦.mp3", audioFileName("晴天", "周杰伦", "mp3"))
    }
}