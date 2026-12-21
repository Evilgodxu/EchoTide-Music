package com.yichao.evilgodxu.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 待更新落盘读取：缺版本或下载地址即视为无效 */
class UpdateStoreTest {

    @Test
    fun `缺少版本或下载地址时视为无待更新`() {
        assertNull(pendingUpdateOf(version = null, url = "https://example.com/app.apk", changelog = "", sha256 = ""))
        assertNull(pendingUpdateOf(version = "9.9.9", url = null, changelog = "", sha256 = ""))
        assertNull(pendingUpdateOf(version = "  ", url = "https://example.com/app.apk", changelog = "", sha256 = ""))
        assertNull(pendingUpdateOf(version = "9.9.9", url = " ", changelog = "", sha256 = ""))
    }

    @Test
    fun `有效待更新去除首尾空白并保留说明与哈希`() {
        val pending = pendingUpdateOf(
            version = " 9.9.9 ",
            url = " https://example.com/app.apk ",
            changelog = "说明",
            sha256 = "abcdef",
        )

        assertEquals(
            PendingUpdate(
                version = "9.9.9",
                url = "https://example.com/app.apk",
                changelog = "说明",
                sha256 = "abcdef",
            ),
            pending,
        )
    }
}
