package com.japt.pocket.v2.data.message

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.portal.PortalClient
import com.japt.pocket.v2.domain.auth.AuthKind
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageCenterRepositoryTest {

    private fun repo(
        portal: PortalClient,
        cache: EncryptedCacheStore,
        auth: AuthSessionController,
    ) = MessageCenterRepository(portal, cache, auth)

    @Test
    fun markAllReadFailureDoesNotTouchLocalUnreadState() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery { portal.post("api/uppmessage/message/quickMarkRead", MessageCenterRepository.MARK_ALL_READ_BODY) } returns PortalClient.Envelope(
            success = false,
            message = "业务失败",
            statusCode = 500,
            data = null,
            httpCode = 200,
        )
        val repo = repo(portal, cache, auth)
        var caught: Throwable? = null
        try {
            repo.markAllMessagesRead()
        } catch (e: Throwable) {
            caught = e
        }
        assertTrue(caught is AppError.Server)
        assertTrue(caught!!.message!!.contains("业务失败"))
        coVerify(exactly = 0) {
            cache.put(any<String>(), any(), any<MessageCenterSnapshot>(), any(), any<Long>())
        }
    }

    @Test
    fun markAllReadOnlyUpdatesCacheAfterServerSuccessAndSameAccount() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        val snapshot = MessageCenterSnapshot(
            messages = listOf(
                PortalMessageItem(id = "m1", title = "未读一", isRead = false),
                PortalMessageItem(id = "m2", title = "未读二", isRead = false),
            ),
            todos = listOf(UnifiedTodoItem(id = "t1", title = "待办", isRead = false)),
        )
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery { portal.post("api/uppmessage/message/quickMarkRead", MessageCenterRepository.MARK_ALL_READ_BODY) } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = null,
        )
        coEvery { cache.get(MessageCenterRepository.CACHE_KEY, MessageCenterSnapshot.serializer()) } returns
            CachedSnapshot(snapshot, 1L)
        val written = slot<MessageCenterSnapshot>()
        coEvery {
            cache.put(MessageCenterRepository.CACHE_KEY, AuthKind.CAS, capture(written), any(), any())
        } just Runs

        repo(portal, cache, auth).markAllMessagesRead()

        assertTrue(written.isCaptured)
        assertTrue(written.captured.messages.all { it.isRead })
        // 统一待办由各自接口标记，不能被“消息全部已读”顺手清空/改写。
        assertFalse(written.captured.todos.single().isRead)
        assertEquals(0, written.captured.unreadCount)
    }

    @Test
    fun staleAccountMarkAllReadResponseDoesNotPolluteNewAccountCache() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        // 请求发起时账号代次=1；服务端返回前切换为代次=2。
        every { auth.currentCasAccountEpoch() } returnsMany listOf(1L, 2L)
        coEvery { portal.post("api/uppmessage/message/quickMarkRead", MessageCenterRepository.MARK_ALL_READ_BODY) } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = null,
        )
        repo(portal, cache, auth).markAllMessagesRead()
        coVerify(exactly = 0) {
            cache.put(any<String>(), any(), any<MessageCenterSnapshot>(), any(), any<Long>())
        }
    }

    @Test
    fun markAllReadReloginCodeIsExplicitAndLocalStateKept() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery { portal.post(any(), any()) } returns PortalClient.Envelope(
            success = true,
            message = "",
            statusCode = PortalClient.RELOGIN_CODE,
            data = null,
        )
        var caught: Throwable? = null
        try {
            repo(portal, cache, auth).markAllMessagesRead()
        } catch (e: Throwable) {
            caught = e
        }
        assertTrue(caught is AppError.ReLoginRequired)
        coVerify(exactly = 0) {
            cache.put(any<String>(), any(), any<MessageCenterSnapshot>(), any(), any<Long>())
        }
    }

    @Test
    fun messagePageParamsCarryPortalSortAndReadFilters() {
        val params = MessageCenterRepository.messagePageParams(pageNum = 2, pageSize = 30)
        assertEquals("", params["sorter"])
        assertEquals("false", params["unreadOnly"])
        assertEquals("false", params["readStoreOnly"])
        assertEquals("false", params["readTodayOnly"])
        assertEquals("2", params["pageNum"])
        assertEquals("30", params["pageSize"])
        assertEquals("", params["messageTypeId"])
        assertFalse(params.containsKey("keyword"))

        val filtered = MessageCenterRepository.messagePageParams(
            pageNum = 1,
            pageSize = 20,
            messageTypeId = "notice",
            keyword = "考试",
            sorter = "publishTime_descend",
            unreadOnly = true,
            readStoreOnly = true,
            readTodayOnly = true,
        )
        assertEquals("考试", filtered["keyword"])
        assertEquals("notice", filtered["messageTypeId"])
        assertEquals("publishTime_descend", filtered["sorter"])
        assertEquals("true", filtered["unreadOnly"])
        assertEquals("true", filtered["readStoreOnly"])
        assertEquals("true", filtered["readTodayOnly"])
        assertEquals("20", filtered["pageSize"])
    }

    @Test
    fun refreshLoadsMessagesWithPortalQueryAndPostsUnifiedTodoQuery() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        every { auth.currentCasAccountEpoch() } returns 1L
        val capturedParams = slot<Map<String, String>>()
        coEvery {
            portal.get("api/uppmessage/message/queryUserMessagePage", capture(capturedParams))
        } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = buildJsonObject {
                put("total", 1)
                put("list", kotlinx.serialization.json.buildJsonArray {
                    add(buildJsonObject {
                        put("messageId", "m1")
                        put("messageTitle", "校内通知")
                        put("messageContent", "内容")
                        put("readStatus", "0")
                    })
                })
            },
        )
        val todoBody = slot<String>()
        coEvery {
            portal.postQuery("api/uppcard/unifiedtodo/queryItemDataPage", capture(todoBody))
        } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = buildJsonObject {
                put("list", kotlinx.serialization.json.buildJsonArray {
                    add(buildJsonObject {
                        put("itemId", "t1")
                        put("itemTitle", "待办")
                        put("isRead", "0")
                    })
                })
            },
        )
        coEvery {
            cache.put(
                MessageCenterRepository.CACHE_KEY,
                AuthKind.CAS,
                any<MessageCenterSnapshot>(),
                any(),
                any<Long>(),
            )
        } just Runs

        val snapshot = repo(portal, cache, auth).refresh()

        assertEquals("校内通知", snapshot.messages.single().title)
        assertEquals("待办", snapshot.todos.single().title)
        assertEquals("false", capturedParams.captured["unreadOnly"])
        assertEquals("false", capturedParams.captured["readTodayOnly"])
        assertEquals("", capturedParams.captured["messageTypeId"])
        assertEquals("30", capturedParams.captured["pageSize"])
        assertTrue(todoBody.captured.contains("\"pageNum\":1"))
        assertTrue(todoBody.captured.contains("\"status\":\"0\""))
    }
}
