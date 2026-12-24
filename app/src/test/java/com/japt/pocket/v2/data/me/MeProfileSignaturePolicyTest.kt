package com.japt.pocket.v2.data.me

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeProfileSignaturePolicyTest {

    @Test
    fun `blank signature restores the default copy`() {
        assertEquals(ME_DEFAULT_SIGNATURE, normalizeMeSignature(""))
        assertEquals(ME_DEFAULT_SIGNATURE, normalizeMeSignature("   \n\t  "))
    }

    @Test
    fun `signature trims and compacts line breaks without touching inner punctuation`() {
        assertEquals(
            "今天也要认真生活， 慢慢变好。",
            normalizeMeSignature("  今天也要认真生活，\n慢慢变好。  "),
        )
    }

    @Test
    fun `signature truncates by code point and never splits emoji`() {
        val raw = "😀".repeat(ME_SIGNATURE_MAX_LENGTH + 5)
        val normalized = normalizeMeSignature(raw)
        assertEquals(ME_SIGNATURE_MAX_LENGTH, normalized.codePointCount(0, normalized.length))
        assertTrue(normalized.codePoints().allMatch { it == 0x1F600 })
    }

    @Test
    fun `typing limit keeps spaces and removes pasted line breaks`() {
        val pasted = "第一行\r\n第二行" + "字".repeat(ME_SIGNATURE_MAX_LENGTH)
        val limited = limitMeSignatureInput(pasted)
        assertEquals(ME_SIGNATURE_MAX_LENGTH, limited.codePointCount(0, limited.length))
        assertTrue(limited.startsWith("第一行 第二行"))
        assertEquals(limited.codePointCount(0, limited.length), meSignatureLength(limited))
    }
}
