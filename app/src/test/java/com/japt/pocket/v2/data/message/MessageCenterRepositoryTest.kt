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
    fun markAllReadGatewayBusinessFailureDoesNotTouchLocalUnreadState() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery { portal.post("api/uppmessage/message/quickMarkRead", MessageCenterRepository.MARK_ALL_READ_BODY) } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = buildJsonObject {
                put("success", false)
                put("code", 500)
                put("message", "内部业务失败")
            },
            httpCode = 200,
        )

        val error = expectFailure<AppError.Server> {
            repo(portal, cache, auth).markAllMessagesRead()
        }

        assertTrue(error.message!!.contains("全部标记已读失败"))
        coVerify(exactly = 0) {
            cache.put(any<String>(), any(), any<MessageCenterSnapshot>(), any(), any<Long>())
        }
    }

    @Test
    fun markAllReadExplicitSuccessObjectStillMarksMessagesRead() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        val snapshot = MessageCenterSnapshot(
            messages = listOf(PortalMessageItem(id = "m1", title = "未读", isRead = false)),
            todos = listOf(UnifiedTodoItem(id = "t1", title = "待办", isRead = false)),
        )
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery { portal.post("api/uppmessage/message/quickMarkRead", MessageCenterRepository.MARK_ALL_READ_BODY) } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = buildJsonObject {
                put("success", true)
                put("code", 200)
            },
        )
        coEvery { cache.get(MessageCenterRepository.CACHE_KEY, MessageCenterSnapshot.serializer()) } returns
            CachedSnapshot(snapshot, 1L)
        val written = slot<MessageCenterSnapshot>()
        coEvery {
            cache.put(MessageCenterRepository.CACHE_KEY, AuthKind.CAS, capture(written), any(), any())
        } just Runs

        val message = repo(portal, cache, auth).markAllMessagesRead()

        assertEquals("ok", message)
        assertTrue(written.isCaptured)
        assertTrue(written.captured.messages.all { it.isRead })
        assertFalse(written.captured.todos.single().isRead)
    }

    @Test
    fun markTodoReadGatewayBusinessFailureDoesNotTouchCache() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery {
            portal.get(
                "api/uppcard/unifiedtodo/readItem",
                mapOf("itemId" to "t1", "id" to "t1"),
            )
        } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = buildJsonObject {
                put("success", false)
                put("code", 500)
                put("message", "待办服务异常")
            },
            httpCode = 200,
        )

        val error = expectFailure<AppError.Server> {
            repo(portal, cache, auth).markTodoRead("t1")
        }

        assertTrue(error.message!!.contains("待办标记已读失败"))
        coVerify(exactly = 0) {
            cache.put(any<String>(), any(), any<MessageCenterSnapshot>(), any(), any<Long>())
        }
    }

    @Test
    fun markTodoReadNullDataSuccessStillUpdatesOnlyMatchingTodo() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        val snapshot = MessageCenterSnapshot(
            messages = listOf(PortalMessageItem(id = "m1", title = "消息", isRead = false)),
            todos = listOf(
                UnifiedTodoItem(id = "t1", title = "待办一", isRead = false),
                UnifiedTodoItem(id = "t2", title = "待办二", isRead = false),
            ),
        )
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery {
            portal.get(
                "api/uppcard/unifiedtodo/readItem",
                mapOf("itemId" to "t1", "id" to "t1"),
            )
        } returns PortalClient.Envelope(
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

        repo(portal, cache, auth).markTodoRead("t1")

        assertTrue(written.isCaptured)
        assertTrue(written.captured.todos.first { it.id == "t1" }.isRead)
        assertFalse(written.captured.todos.first { it.id == "t2" }.isRead)
        assertFalse(written.captured.messages.single().isRead)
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
        assertEquals("", params["keyword"])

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
            portal.get("api/uppcard/affairCenter/queryTabItems", mapOf("isCount" to "1"))
        } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject { put("tabId", "todo"); put("count", 4) })
                add(buildJsonObject { put("tabId", "done"); put("count", 2) })
            },
        )
        coEvery {
            cache.get(MessageCenterRepository.CACHE_KEY, MessageCenterSnapshot.serializer())
        } returns null
        coEvery {
            cache.put(
                MessageCenterRepository.CACHE_KEY,
                AuthKind.CAS,
                any<MessageCenterSnapshot>(),
                any(),
                any<Long>(),
            )
        } just Runs

        val result = repo(portal, cache, auth).refresh()
        val snapshot = result.snapshot!!

        assertEquals("校内通知", snapshot.messages.single().title)
        assertEquals("待办", snapshot.todos.single().title)
        assertEquals(AffairCounts(todo = 4, apply = null, done = 2), snapshot.affairCounts)
        assertEquals(null, result.messagesError)
        assertEquals(null, result.todosError)
        assertEquals(null, result.countsError)
        assertEquals("false", capturedParams.captured["unreadOnly"])
        assertEquals("false", capturedParams.captured["readTodayOnly"])
        assertEquals("", capturedParams.captured["messageTypeId"])
        assertEquals("20", capturedParams.captured["pageSize"])
        assertTrue(todoBody.captured.contains("\"pageNum\":1"))
        assertTrue(todoBody.captured.contains("\"status\":\"0\""))
    }

    @Test
    fun refreshDegradesMessageFailureWithoutDiscardingTodoOrCounts() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery {
            portal.get("api/uppmessage/message/queryUserMessagePage", any())
        } returns PortalClient.Envelope(
            success = false,
            message = "请求异常,请联系管理员",
            statusCode = 500,
            data = null,
            httpCode = 200,
        )
        coEvery {
            portal.postQuery("api/uppcard/unifiedtodo/queryItemDataPage", any())
        } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = buildJsonObject {
                put("list", kotlinx.serialization.json.buildJsonArray {
                    add(buildJsonObject {
                        put("itemId", "t1")
                        put("itemTitle", "待办")
                    })
                })
            },
        )
        coEvery {
            portal.get("api/uppcard/affairCenter/queryTabItems", mapOf("isCount" to "1"))
        } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject { put("tabId", "todo"); put("count", 4) })
            },
        )
        val old = MessageCenterSnapshot(
            messages = listOf(PortalMessageItem(id = "old-msg", title = "旧消息")),
        )
        coEvery {
            cache.get(MessageCenterRepository.CACHE_KEY, MessageCenterSnapshot.serializer())
        } returns CachedSnapshot(old, 10L)
        val written = slot<MessageCenterSnapshot>()
        coEvery {
            cache.put(
                MessageCenterRepository.CACHE_KEY,
                AuthKind.CAS,
                capture(written),
                any(),
                any<Long>(),
            )
        } just Runs

        val result = repo(portal, cache, auth).refresh()

        assertTrue(result.messagesError is AppError.Server)
        assertTrue(result.messagesError!!.message!!.contains("校内消息服务暂时不可用"))
        assertFalse(result.messagesError!!.message!!.contains("请求异常"))
        assertEquals(null, result.todosError)
        assertEquals(null, result.countsError)
        val snapshot = result.snapshot!!
        assertEquals(listOf("old-msg"), snapshot.messages.map { it.id })
        assertEquals(listOf("t1"), snapshot.todos.map { it.id })
        assertEquals(4, snapshot.affairCounts.todo)
        assertEquals(snapshot, written.captured)
    }

    @Test
    fun refreshAllFailuresDoesNotOverwriteCachedSnapshot() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery { portal.get("api/uppmessage/message/queryUserMessagePage", any()) } returns PortalClient.Envelope(
            success = false, message = "消息失败", statusCode = 500, data = null, httpCode = 200,
        )
        coEvery { portal.postQuery("api/uppcard/unifiedtodo/queryItemDataPage", any()) } returns PortalClient.Envelope(
            success = false, message = "待办失败", statusCode = 500, data = null, httpCode = 200,
        )
        coEvery { portal.get("api/uppcard/affairCenter/queryTabItems", mapOf("isCount" to "1")) } returns PortalClient.Envelope(
            success = false, message = "计数失败", statusCode = 500, data = null, httpCode = 200,
        )
        val old = MessageCenterSnapshot(messages = listOf(PortalMessageItem(id = "old", title = "旧缓存")))
        coEvery {
            cache.get(MessageCenterRepository.CACHE_KEY, MessageCenterSnapshot.serializer())
        } returns CachedSnapshot(old, 10L)

        val result = repo(portal, cache, auth).refresh()

        assertEquals(null, result.snapshot)
        assertTrue(result.messagesError is AppError.Server)
        assertTrue(result.todosError is AppError.Server)
        assertTrue(result.countsError is AppError.Server)
        coVerify(exactly = 0) {
            cache.put(any<String>(), any(), any<MessageCenterSnapshot>(), any(), any<Long>())
        }
    }

    @Test
    fun upstreamMessageAuthAndTodoBusinessFailuresDegradeWithoutClaimingPortalLogout() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery {
            portal.get("api/uppmessage/message/queryUserMessagePage", any())
        } returns PortalClient.Envelope(
            success = false,
            message = "您正在尝试访问未授权的功能!",
            statusCode = 401,
            data = null,
            httpCode = 401,
        )
        coEvery {
            portal.postQuery("api/uppcard/unifiedtodo/queryItemDataPage", any())
        } returns PortalClient.Envelope(
            success = false,
            message = "false",
            statusCode = 500,
            data = null,
            httpCode = 200,
        )
        coEvery {
            portal.get("api/uppcard/affairCenter/queryTabItems", mapOf("isCount" to "1"))
        } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject { put("tabId", "todo"); put("count", 0) })
                add(buildJsonObject { put("tabId", "apply"); put("count", 5) })
                add(buildJsonObject { put("tabId", "done"); put("count", 0) })
            },
        )
        coEvery {
            cache.get(MessageCenterRepository.CACHE_KEY, MessageCenterSnapshot.serializer())
        } returns null
        val written = slot<MessageCenterSnapshot>()
        coEvery {
            cache.put(
                MessageCenterRepository.CACHE_KEY,
                AuthKind.CAS,
                capture(written),
                any(),
                any<Long>(),
            )
        } just Runs

        val result = repo(portal, cache, auth).refresh()

        assertTrue(result.messagesError is AppError.Server)
        assertFalse(result.messagesError is AppError.ReLoginRequired)
        assertTrue(result.messagesError!!.message!!.contains("校内消息服务暂时不可用"))
        assertFalse(result.messagesError!!.message!!.contains("未授权"))
        assertTrue(result.todosError is AppError.Server)
        assertEquals("服务暂时不可用，请稍后重试", result.todosError!!.message)
        assertEquals(null, result.countsError)
        val snapshot = result.snapshot!!
        assertTrue(snapshot.messages.isEmpty())
        assertTrue(snapshot.todos.isEmpty())
        assertEquals(AffairCounts(todo = 0, apply = 5, done = 0), snapshot.affairCounts)
        assertEquals(snapshot, written.captured)
        coVerify(exactly = MessageCenterRepository.MESSAGE_QUERY_VARIANTS.size) {
            portal.get("api/uppmessage/message/queryUserMessagePage", any())
        }
    }

    @Test
    fun refreshFallsBackToDefaultTodoConditionWhenSimpleTodoBodyFails() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        val auth = mockk<AuthSessionController>()
        every { auth.currentCasAccountEpoch() } returns 1L
        coEvery {
            portal.get("api/uppmessage/message/queryUserMessagePage", any())
        } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = buildJsonObject { put("list", kotlinx.serialization.json.buildJsonArray {}) },
        )
        coEvery {
            portal.postQuery("api/uppcard/unifiedtodo/queryItemDataPage", MessageCenterRepository.TODO_PAGE_BODY)
        } returns PortalClient.Envelope(
            success = false,
            message = "false",
            statusCode = 500,
            data = null,
            httpCode = 200,
        )
        coEvery {
            portal.postQuery("api/uppcard/unifiedtodo/queryItemDataPage", MessageCenterRepository.TODO_CONDITION_PAGE_BODY)
        } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = buildJsonObject {
                put("list", kotlinx.serialization.json.buildJsonArray {
                    add(buildJsonObject {
                        put("itemId", "t-cond")
                        put("itemTitle", "请假审批待办")
                        put("isRead", "0")
                    })
                })
            },
        )
        coEvery {
            portal.get("api/uppcard/affairCenter/queryTabItems", mapOf("isCount" to "1"))
        } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject { put("tabId", "todo"); put("count", 1) })
            },
        )
        coEvery {
            cache.get(MessageCenterRepository.CACHE_KEY, MessageCenterSnapshot.serializer())
        } returns null
        coEvery {
            cache.put(
                MessageCenterRepository.CACHE_KEY,
                AuthKind.CAS,
                any<MessageCenterSnapshot>(),
                any(),
                any<Long>(),
            )
        } just Runs

        val result = repo(portal, cache, auth).refresh()

        assertEquals(null, result.todosError)
        assertEquals(listOf("请假审批待办"), result.snapshot!!.todos.map { it.title })
        coVerify(exactly = 1) {
            portal.postQuery("api/uppcard/unifiedtodo/queryItemDataPage", MessageCenterRepository.TODO_CONDITION_PAGE_BODY)
        }
    }

    private suspend inline fun <reified T : Throwable> expectFailure(
        crossinline block: suspend () -> Unit,
    ): T {
        try {
            block()
        } catch (error: Throwable) {
            if (error is T) return error
            throw error
        }
        throw AssertionError("Expected ${T::class.java.simpleName} but the call succeeded")
    }
}
