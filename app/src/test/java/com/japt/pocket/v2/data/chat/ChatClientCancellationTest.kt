package com.japt.pocket.v2.data.chat

import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatClientCancellationTest {
    private val request = Request.Builder().url("https://chat.invalid/logout").build()

    @Test
    fun awaitResponse_cancelsInFlightCallWhenDeadlineFires() = runTest {
        val client = mockk<OkHttpClient>()
        val call = mockk<Call>()
        val callback = slot<Callback>()
        every { client.newCall(any()) } returns call
        every { call.enqueue(capture(callback)) } just Runs
        every { call.cancel() } just Runs

        val result = withTimeoutOrNull(2_500L) {
            awaitResponse(client, request) { error("超时前不应有响应") }
        }

        assertNull(result)
        verify(exactly = 1) { call.cancel() }
    }

    @Test
    fun awaitResponse_resumesWithIOExceptionWhenCallFails() = runTest {
        val client = mockk<OkHttpClient>()
        val call = mockk<Call>()
        val callback = slot<Callback>()
        val failure = IOException("network unavailable")
        every { client.newCall(any()) } returns call
        every { call.enqueue(capture(callback)) } just Runs

        val deferred = async { runCatching { awaitResponse(client, request) { error("不应解析") } } }
        testScheduler.runCurrent()
        callback.captured.onFailure(call, failure)

        val thrown = deferred.await().exceptionOrNull()
        assertTrue(thrown is IOException)
        assertEquals("network unavailable", thrown?.message)
        verify(exactly = 0) { call.cancel() }
    }

}
