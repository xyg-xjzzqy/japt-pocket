package com.japt.pocket.v2.data.message

import com.japt.pocket.v2.core.error.AppError
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageCenterPolicyTest {

    private val msg = PortalMessageItem(id = "m1", title = "系统消息", isRead = false)
    private val todo = UnifiedTodoItem(id = "t1", title = "待办", isRead = false)

    @Test
    fun refreshFailsWholeSnapshotWhenEitherSourceFails() {
        val msgErr = AppError.Server(500, "消息接口失败")
        val first = MessageCenterRefreshPolicy.merge(
            Result.failure(msgErr),
            Result.success(listOf(todo)),
        )
        assertTrue(first is MessageRefreshMerge.Failure)
        assertSame(msgErr, (first as MessageRefreshMerge.Failure).error)

        val todoErr = AppError.Network("offline")
        val second = MessageCenterRefreshPolicy.merge(
            Result.success(listOf(msg)),
            Result.failure(todoErr),
        )
        assertTrue(second is MessageRefreshMerge.Failure)
        assertSame(todoErr, (second as MessageRefreshMerge.Failure).error)
    }

    @Test
    fun refreshPrioritizesReloginAndPropagatesCancellation() {
        val relogin = AppError.ReLoginRequired()
        val prioritized = MessageCenterRefreshPolicy.merge(
            Result.failure(AppError.Server(500, "boom")),
            Result.failure(relogin),
        )
        assertTrue(prioritized is MessageRefreshMerge.Failure)
        assertSame(relogin, (prioritized as MessageRefreshMerge.Failure).error)

        var caught: Throwable? = null
        try {
            MessageCenterRefreshPolicy.merge(
                Result.failure(CancellationException("cancelled")),
                Result.success(emptyList()),
            )
        } catch (e: Throwable) {
            caught = e
        }
        assertTrue(caught is CancellationException)
    }

    @Test
    fun refreshSuccessOnlyWhenBothSucceedEvenIfEmpty() {
        val merged = MessageCenterRefreshPolicy.merge(
            Result.success(listOf(msg)),
            Result.success(listOf(todo)),
        )
        assertTrue(merged is MessageRefreshMerge.Success)
        merged as MessageRefreshMerge.Success
        assertEquals(listOf(msg), merged.snapshot.messages)
        assertEquals(listOf(todo), merged.snapshot.todos)
        assertEquals(1, merged.snapshot.unreadCount)

        val empty = MessageCenterRefreshPolicy.merge(Result.success(emptyList()), Result.success(emptyList()))
        assertTrue(empty is MessageRefreshMerge.Success)
        assertTrue((empty as MessageRefreshMerge.Success).snapshot.messages.isEmpty())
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
}
