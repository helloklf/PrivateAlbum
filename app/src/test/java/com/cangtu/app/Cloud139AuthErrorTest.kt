package com.cangtu.app

import com.cangtu.app.data.looksLikeAuthError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Cloud139AuthErrorTest {

    @Test
    fun contentDigestMismatchIsNotAuthError() {
        // 04010327 里含 "401"，但它是内容摘要不匹配的业务错误，不能当成授权过期
        assertFalse(looksLikeAuthError("04010327", "文件内容摘要值不匹配(00010326)"))
    }

    @Test
    fun realAuthErrorsAreDetected() {
        assertTrue(looksLikeAuthError("", "用户未登录"))
        assertTrue(looksLikeAuthError("", "登录已失效"))
        assertTrue(looksLikeAuthError("", "授权已过期"))
        assertTrue(looksLikeAuthError("", "token invalid"))
        assertTrue(looksLikeAuthError("401", "Unauthorized"))
        assertTrue(looksLikeAuthError("403", "Forbidden"))
        // 普通业务码里的数字片段不算
        assertFalse(looksLikeAuthError("04014032", "系统繁忙"))
    }
}
