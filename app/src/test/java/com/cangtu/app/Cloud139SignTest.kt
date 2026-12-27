package com.cangtu.app

import com.cangtu.app.data.Cloud139Client
import org.junit.Assert.assertEquals
import org.junit.Test

/** 139 云盘请求签名：与 JS encodeURIComponent + md5 参考实现对比（测试向量由 Node 生成） */
class Cloud139SignTest {

    @Test
    fun encodeUriComponentMatchesJavaScript() {
        assertEquals("a%20b!*()~%2526%E8%97%8F%E5%9B%BE", Cloud139Client.encodeURIComponent("a b!*()~%26藏图"))
    }

    @Test
    fun calSignMatchesReference() {
        val body = "{\"parentFileId\":\"/\",\"name\":\"藏图备份\",\"pageInfo\":{\"pageCursor\":\"\",\"pageSize\":100},\"x\":\"a b!*()~%26\"}"
        assertEquals(
            "59510BA66CD101B0F20B78D4FFEBEE08",
            Cloud139Client.calSign(body, "2026-12-27 10:00:00", "abcdefghijklmnop"),
        )
    }
}
