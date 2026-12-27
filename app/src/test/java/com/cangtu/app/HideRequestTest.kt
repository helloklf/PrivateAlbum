package com.cangtu.app

import com.cangtu.app.ui.parseInvalidMediaId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HideRequestTest {

    @Test
    fun parseInvalidMediaId_fromSystemMessage() {
        assertEquals(
            1000050180L,
            parseInvalidMediaId("Invalid Uri: content://media/external/images/media/1000050180"),
        )
        // 带后缀的路径也能取到
        assertEquals(
            42L,
            parseInvalidMediaId("java.lang.IllegalArgumentException: Invalid Uri: content://media/external/images/media/42/"),
        )
    }

    @Test
    fun parseInvalidMediaId_returnsNullWhenCannotParse() {
        assertNull(parseInvalidMediaId(null))
        assertNull(parseInvalidMediaId("something else"))
        assertNull(parseInvalidMediaId("Invalid Uri: content://media/external/images/media/abc"))
    }
}
