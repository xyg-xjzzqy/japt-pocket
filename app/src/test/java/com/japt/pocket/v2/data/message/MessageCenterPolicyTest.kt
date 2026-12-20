package com.japt.pocket.v2.data.message

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.portal.PortalClient
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageCenterPolicyTest {

    private val oldMsg = PortalMessageItem(id = "old", title = "旧消息", isRead = false)
    private val msg = PortalMessageItem(id = "m1", title = "系统消息", isRead = false)
    private val oldTodo = UnifiedTodoItem(id = "old-todo", title = "旧待办")
    private val todo = UnifiedTodoItem(id = "t1", title = "待办", isRead = false)
    private val previous = MessageCenterSnapshot(
        messages = listOf(oldMsg),
        todos = listOf(oldTodo),
        affairCounts = AffairCounts(todo = 9, apply = 8, done = 7),
    )

    @Test
    fun messagesFailureKeepsOldMessagesWhileTodoAndCountsStillCommit() {
        val msgErr = AppError.Server(500, "消息接口失败")
        val merged = MessageCenterRefreshPolicy.merge(
            previous,
            Result.failure(msgErr),
            Result.success(listOf(todo)),
            Result.success(AffairCounts(todo = 3, apply = 2, done = 1)),
        )
        assertSame(msgErr, merged.messagesError)
        assertNull(merged.todosError)
        assertNull(merged.countsError)
        val snap = merged.snapshot!!
        assertEquals(listOf(oldMsg), snap.messages)
        assertEquals(listOf(todo), snap.todos)
        assertEquals(AffairCounts(todo = 3, apply = 2, done = 1), snap.affairCounts)
    }

    @Test
    fun successfulEmptyMessagesAreRealDataNotReplacedByOldCache() {
        val merged = MessageCenterRefreshPolicy.merge(
            previous,
            Result.success(emptyList()),
            Result.failure(AppError.Network("offline")),
            Result.failure(AppError.Server(500, "计数失败")),
        )
        assertTrue(merged.snapshot!!.messages.isEmpty())
        assertEquals(listOf(oldTodo), merged.snapshot!!.todos)
        assertEquals(previous.affairCounts, merged.snapshot!!.affairCounts)
        assertNull(merged.messagesError)
        assertEquals("offline", merged.todosError?.message)
        assertEquals("计数失败", merged.countsError?.message)
    }

    @Test
    fun allSourcesFailingDoesNotReturnSnapshotAndKeepsEachError() {
        val msgErr = AppError.Server(500, "消息失败")
        val todoErr = AppError.Server(500, "待办失败")
        val countErr = AppError.Parse("计数格式错")
        val merged = MessageCenterRefreshPolicy.merge(
            previous,
            Result.failure(msgErr),
            Result.failure(todoErr),
            Result.failure(countErr),
        )
        assertNull(merged.snapshot)
        assertSame(msgErr, merged.messagesError)
        assertSame(todoErr, merged.todosError)
        assertSame(countErr, merged.countsError)
        assertEquals(listOf(oldMsg), previous.messages)
    }

    @Test
    fun refreshPrioritizesReloginAndPropagatesCancellation() {
        val relogin = AppError.ReLoginRequired()
        var caught: Throwable? = null
        try {
            MessageCenterRefreshPolicy.merge(
                previous,
                Result.failure(AppError.Server(500, "boom")),
                Result.failure(relogin),
                Result.success(AffairCounts(todo = 1)),
            )
        } catch (e: Throwable) {
            caught = e
        }
        assertSame(relogin, caught)

        caught = null
        try {
            MessageCenterRefreshPolicy.merge(
                previous,
                Result.failure(CancellationException("cancelled")),
                Result.success(emptyList()),
                Result.success(AffairCounts()),
            )
        } catch (e: Throwable) {
            caught = e
        }
        assertTrue(caught is CancellationException)
    }

    @Test
    fun allSourcesSucceedingBuildsMergedSnapshotAndPreservesRealZeroCounts() {
        val merged = MessageCenterRefreshPolicy.merge(
            previous,
            Result.success(listOf(msg)),
            Result.success(listOf(todo)),
            Result.success(AffairCounts(todo = 0, apply = 0, done = 0)),
        )
        val snap = merged.snapshot!!
        assertEquals(listOf(msg), snap.messages)
        assertEquals(listOf(todo), snap.todos)
        assertEquals(1, snap.unreadCount)
        assertEquals(AffairCounts(todo = 0, apply = 0, done = 0), snap.affairCounts)
        assertNull(merged.messagesError)
        assertNull(merged.todosError)
        assertNull(merged.countsError)
        assertTrue(snap.affairCounts.hasAny)
        assertEquals(0, snap.affairCounts.forTab(com.japt.pocket.v2.data.portal.AffairTab.TODO))
    }

    @Test
    fun requestPolicyRejectsOldSeqEpochTabAndMessage() {
        assertTrue(MessageCenterRequestPolicy.isCurrent(3, 3, 7, 7))
        assertFalse(MessageCenterRequestPolicy.isCurrent(2, 3, 7, 7))
        assertFalse(MessageCenterRequestPolicy.isCurrent(3, 3, 6, 7))

        assertTrue(MessageCenterRequestPolicy.isCurrentTab(3, 3, 7, 7, "TODO", "TODO"))
        assertFalse(MessageCenterRequestPolicy.isCurrentTab(3, 3, 7, 7, "FLOW", "TODO"))
        assertFalse(MessageCenterRequestPolicy.isCurrentTab(3, 3, 6, 7, "TODO", "TODO"))

        assertTrue(MessageCenterRequestPolicy.acceptsDetail(4, 4, 7, 7, "m1", "m1"))
        assertFalse("旧请求晚到", MessageCenterRequestPolicy.acceptsDetail(3, 4, 7, 7, "m1", "m1"))
        assertFalse("切换了选中消息", MessageCenterRequestPolicy.acceptsDetail(4, 4, 7, 7, "m1", "m2"))
        assertFalse("详情已关闭", MessageCenterRequestPolicy.acceptsDetail(4, 4, 7, 7, "m1", null))
        assertFalse("跨账号旧响应", MessageCenterRequestPolicy.acceptsDetail(4, 4, 6, 7, "m1", "m1"))
    }

    @Test
    fun upstreamFailureMessagesAreFriendlyWithoutHidingRealBusinessErrors() {
        val unauthorized = PortalClient.Envelope(
            success = false,
            message = "您正在尝试访问未授权的功能!",
            statusCode = 401,
            data = null,
            httpCode = 401,
        )
        val fallback = "校内消息服务暂时不可用，请稍后重试；不影响待办与事务审批"
        assertEquals(fallback, MessageCenterErrorPolicy.serviceUnavailableMessage(fallback, unauthorized))

        val meaningless = PortalClient.Envelope(
            success = false,
            message = "false",
            statusCode = 500,
            data = null,
            httpCode = 200,
        )
        assertEquals(fallback, MessageCenterErrorPolicy.serviceUnavailableMessage(fallback, meaningless))

        val realBusinessError = PortalClient.Envelope(
            success = false,
            message = "页码不能小于 1",
            statusCode = 400,
            data = null,
            httpCode = 200,
        )
        assertEquals("页码不能小于 1", MessageCenterErrorPolicy.serviceUnavailableMessage(fallback, realBusinessError))
    }

    @Test
    fun panelErrorFormattingAddsContextOnlyOnce() {
        val server = AppError.Server(500, "校内消息服务暂时不可用，请稍后重试；不影响待办与事务审批")
        assertEquals(
            "校内消息服务暂时不可用，请稍后重试；不影响待办与事务审批",
            MessageCenterErrorPolicy.userMessage(server),
        )
        assertFalse(MessageCenterErrorPolicy.userMessage(server).contains("学校服务返回错误"))
        assertEquals("连接超时", MessageCenterErrorPolicy.userMessage(AppError.Network("连接超时")))
    }
}
