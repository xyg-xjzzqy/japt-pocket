package com.japt.pocket.v2.data.notice

import com.japt.pocket.v2.data.db.EncryptedCacheStore
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class NoticeRepositoryImageFetchTest {

    @Test
    fun whitelistAcceptsOnlySchoolHostsOverHttpAndHttps() {
        assertTrue(NoticeRepository.isAllowedNoticeImageUrl("https://www.japt.com.cn/__local/a.jpg".toHttpUrl()))
        assertTrue(NoticeRepository.isAllowedNoticeImageUrl("http://www.japt.com.cn/__local/a.jpg".toHttpUrl()))
        assertTrue(NoticeRepository.isAllowedNoticeImageUrl("https://japt.com.cn/a.png".toHttpUrl()))
        assertTrue(NoticeRepository.isAllowedNoticeImageUrl("https://news.japt.com.cn/a.png".toHttpUrl()))

        assertFalse(NoticeRepository.isAllowedNoticeImageUrl("https://evil.example/a.jpg".toHttpUrl()))
        assertFalse(NoticeRepository.isAllowedNoticeImageUrl("https://www.japt.com.cn.evil.example/a.jpg".toHttpUrl()))
        assertFalse(NoticeRepository.isAllowedNoticeImageUrl("https://eviljapt.com.cn/a.jpg".toHttpUrl()))
        assertFalse(NoticeRepository.isAllowedNoticeImageUrl("https://japt.com.cn@evil.example/a.jpg".toHttpUrl()))
        assertFalse(NoticeRepository.isAllowedNoticeImageUrl("http://127.0.0.1/a.jpg".toHttpUrl()))
        assertFalse(NoticeRepository.isAllowedNoticeImageUrl("http://[::1]/a.jpg".toHttpUrl()))
    }

    @Test
    fun smallChunkedImageWithoutContentLengthIsReturned() = runTest {
        val payload = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x01, 0x02, 0x03, 0x04, 0x05,
        )
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            val request = chain.request()
            assertEquals("https://www.japt.com.cn", request.header("Referer"))
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "image/png")
                .header("Transfer-Encoding", "chunked")
                .body(Buffer().write(payload).asResponseBody("image/png".toMediaType(), -1L))
                .build()
        }.build()
        val repository = NoticeRepository(client, mockk<EncryptedCacheStore>(relaxed = true))

        val bytes = repository.fetchImageBytes("https://www.japt.com.cn/__local/small.png")

        assertArrayEquals(payload, bytes)
        assertEquals(1, requests.get())
    }

    @Test
    fun chunkedImageOverLimitStopsReadingImmediately() = runTest {
        val source = CountingSource(totalBytes = Long.MAX_VALUE)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "image/jpeg")
                .header("Transfer-Encoding", "chunked")
                .body(source.buffer().asResponseBody("image/jpeg".toMediaType(), -1L))
                .build()
        }.build()
        val repository = NoticeRepository(client, mockk<EncryptedCacheStore>(relaxed = true))

        val bytes = repository.fetchImageBytes("https://www.japt.com.cn/__local/huge.jpg")

        assertNull(bytes)
        assertTrue(source.closed)
        assertTrue(
            "must read past the limit to detect it, got ${source.bytesRead}",
            source.bytesRead > NoticeRepository.MAX_NOTICE_IMAGE_BYTES,
        )
        assertTrue(
            "must stop immediately after crossing the limit, got ${source.bytesRead}",
            source.bytesRead <= NoticeRepository.MAX_NOTICE_IMAGE_BYTES + 8 * 1024L,
        )
    }

    @Test
    fun declaredContentLengthOverLimitIsRejectedWithoutReadingBody() = runTest {
        val source = CountingSource(totalBytes = Long.MAX_VALUE)
        val declared = NoticeRepository.MAX_NOTICE_IMAGE_BYTES + 1L
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "image/png")
                .header("Content-Length", declared.toString())
                .body(source.buffer().asResponseBody("image/png".toMediaType(), declared))
                .build()
        }.build()
        val repository = NoticeRepository(client, mockk<EncryptedCacheStore>(relaxed = true))

        assertNull(repository.fetchImageBytes("https://www.japt.com.cn/__local/declared.png"))

        assertEquals(0L, source.bytesRead)
        assertTrue(source.closed)
    }

    @Test
    fun nonImageContentTypeIsRejectedWithoutReadingBody() = runTest {
        val source = CountingSource(totalBytes = 1024)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "text/html; charset=utf-8")
                .header("Transfer-Encoding", "chunked")
                .body(source.buffer().asResponseBody("text/html".toMediaType(), -1L))
                .build()
        }.build()
        val repository = NoticeRepository(client, mockk<EncryptedCacheStore>(relaxed = true))

        assertNull(repository.fetchImageBytes("https://www.japt.com.cn/not-an-image"))

        assertEquals(0L, source.bytesRead)
        assertTrue(source.closed)
    }

    @Test
    fun disallowedImageSourcesNeverIssueARequest() = runTest {
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            throw AssertionError("unexpected request to ${chain.request().url}")
        }.build()
        val repository = NoticeRepository(client, mockk<EncryptedCacheStore>(relaxed = true))
        val disallowed = listOf(
            "https://evil.example/a.jpg",
            "http://www.japt.com.cn.evil.example/a.jpg",
            "https://japt.com.cn@evil.example/a.jpg",
            "https://127.0.0.1/a.jpg",
            "http://[::1]/a.jpg",
            "ftp://www.japt.com.cn/a.jpg",
            "file:///etc/passwd",
            "data:image/png;base64,AAAA",
            "//evil.example/a.jpg",
            "not a url",
        )

        disallowed.forEach { url ->
            assertNull("expected rejection for $url", repository.fetchImageBytes(url))
        }

        assertEquals(0, requests.get())
    }

    @Test
    fun redirectToNonSchoolHostIsRejectedBeforeFollowing() = runTest {
        val requested = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requested += request.url.toString()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(302)
                .message("Found")
                .header("Location", "https://evil.example/redirected.jpg")
                .body(ByteArray(0).toResponseBody(null))
                .build()
        }.build()
        val repository = NoticeRepository(client, mockk<EncryptedCacheStore>(relaxed = true))

        assertNull(repository.fetchImageBytes("https://www.japt.com.cn/redirect.jpg"))

        assertEquals(listOf("https://www.japt.com.cn/redirect.jpg"), requested)
    }

    @Test
    fun redirectWithinSchoolHostIsFollowedForLegitimateImage() = runTest {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val requested = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requested += request.url.encodedPath
            if (request.url.encodedPath == "/redirect.jpg") {
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "/__local/final.png")
                    .body(ByteArray(0).toResponseBody(null))
                    .build()
            } else {
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "image/png")
                    .header("Transfer-Encoding", "chunked")
                    .body(Buffer().write(payload).asResponseBody("image/png".toMediaType(), -1L))
                    .build()
            }
        }.build()
        val repository = NoticeRepository(client, mockk<EncryptedCacheStore>(relaxed = true))

        val bytes = repository.fetchImageBytes("https://www.japt.com.cn/redirect.jpg")

        assertArrayEquals(payload, bytes)
        assertEquals(listOf("/redirect.jpg", "/__local/final.png"), requested)
    }

    @Test
    fun cancellationDuringImageStreamingIsRethrown() = runTest {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "image/png")
                .header("Transfer-Encoding", "chunked")
                .body(CancellingSource().buffer().asResponseBody("image/png".toMediaType(), -1L))
                .build()
        }.build()
        val repository = NoticeRepository(client, mockk<EncryptedCacheStore>(relaxed = true))

        expectCancellation("image read cancelled") {
            repository.fetchImageBytes("https://www.japt.com.cn/__local/cancel.png")
        }
    }

    private suspend fun expectCancellation(message: String, block: suspend () -> Unit) {
        try {
            block()
            throw AssertionError("Expected CancellationException")
        } catch (expected: CancellationException) {
            assertEquals(message, expected.message)
        }
    }

    private class CountingSource(
        private val totalBytes: Long,
        private val chunkSize: Int = 8 * 1024,
    ) : Source {
        private val fill = ByteArray(chunkSize) { 0x5A }
        var bytesRead: Long = 0L
            private set
        var closed: Boolean = false
            private set

        override fun timeout(): Timeout = Timeout()

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (closed || bytesRead >= totalBytes) return -1L
            val count = minOf(byteCount, chunkSize.toLong(), totalBytes - bytesRead).toInt()
            if (count <= 0) return 0L
            sink.write(fill, 0, count)
            bytesRead += count
            return count.toLong()
        }

        override fun close() {
            closed = true
        }
    }

    private class CancellingSource : Source {
        private var sentPrefix = false

        override fun timeout(): Timeout = Timeout()

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (!sentPrefix) {
                sink.writeUtf8("PNG!")
                sentPrefix = true
                return 4L
            }
            throw CancellationException("image read cancelled")
        }

        override fun close() = Unit
    }
}
