package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.net.WasherPhotoCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WasherPhotoCodesTest {
    @Test
    fun emptyOrBlankPayloadsReturnNoneWithGuidance() {
        val empty = WasherPhotoCodes.fromPayloads(emptyList())
        assertEquals(WasherPhotoCodes.None, empty)
        assertEquals("照片里没找到二维码，换一张拍清楚的。", empty.message)

        val blanks = WasherPhotoCodes.fromPayloads(listOf(null, "", "   "))
        assertEquals(WasherPhotoCodes.None, blanks)
    }

    @Test
    fun singleDistinctCodeReturnsOneEvenWhenDuplicated() {
        val code = "https://ujing.example/qr?device=12345"
        val result = WasherPhotoCodes.fromPayloads(listOf(null, " $code ", code))
        assertEquals(WasherPhotoCodes.One(code), result)
        assertNull(result.message)
    }

    @Test
    fun multipleDistinctCodesReturnSeveralWithGuidance() {
        val result = WasherPhotoCodes.fromPayloads(
            listOf("https://ujing.example/a", "https://ujing.example/b")
        )
        assertEquals(WasherPhotoCodes.Several, result)
        assertEquals("照片里有好几个码，选一张只拍了一台的。", result.message)
    }
}
