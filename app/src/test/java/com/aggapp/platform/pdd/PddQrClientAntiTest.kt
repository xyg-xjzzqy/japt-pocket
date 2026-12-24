package com.aggapp.platform.pdd

import com.aggapp.core.model.PlatformError
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class PddQrClientAntiTest {

    @Test
    fun challengeVerify_rethrowsCancellationInsteadOfWrappingAsParseFailure() {
        val anti = mockk<PddAntiContent>()
        coEvery { anti.generate() } throws CancellationException("caller cancelled")
        val error = assertThrows(CancellationException::class.java) {
            runBlocking {
                PddQrClient(anti).challengeVerify(
                    vat = "verify-token",
                    salt = "salt",
                    questionId = 1,
                    optionKeys = listOf("A"),
                    questionOrderNumber = 1,
                )
            }
        }
        assertEquals("caller cancelled", error.message)
    }

    @Test
    fun challengeVerify_mapsOrdinaryAntiFailureToStableMessageWithoutRawException() {
        val anti = mockk<PddAntiContent>()
        coEvery { anti.generate() } throws IllegalStateException("raw-page-or-script-detail-SECRET")
        val error = assertThrows(PlatformError.ParseFailed::class.java) {
            runBlocking {
                PddQrClient(anti).challengeVerify(
                    vat = "verify-token",
                    salt = "salt",
                    questionId = 1,
                    optionKeys = listOf("A"),
                    questionOrderNumber = 1,
                )
            }
        }
        assertEquals("anti-content 生成失败，请稍后重试", error.detail)
        assertFalse(error.message.orEmpty().contains("SECRET"))
        assertFalse(error.message.orEmpty().contains("raw-page"))
    }
}
