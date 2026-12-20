package com.japt.pocket.v2.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HyperRefreshStateTest {
    private fun state() = HyperRefreshState(triggerDistance = 64f)

    @Test
    fun lightPullBelowThreshold_neverTriggers_andRetractsSmoothly() {
        val s = state()
        assertEquals(30f, s.onPull(30f), 0f)
        assertEquals(HyperRefreshState.Phase.Dragging, s.phase)
        assertEquals(30f, s.pullDistance, 0f)
        assertEquals(30f * 0.85f, s.visualOffset, 0.0001f)

        assertEquals(HyperRefreshState.Release.Retract, s.onRelease())
        assertEquals(HyperRefreshState.Phase.Releasing, s.phase)
        assertEquals(0f, s.animationTarget())
        // 未越过阈值：没有分配请求编号，也没有进入等待/旋转态。
        assertEquals(0L, s.activeRequestId)
        assertFalse(s.onLoadingStarted())
        assertFalse(s.onLoadingFinished())

        // 模拟 spring 逐帧回到 0，最后才回 Idle。
        s.onAnimationFrame(18f)
        assertEquals(HyperRefreshState.Phase.Releasing, s.phase)
        s.onAnimationFrame(0f)
        assertTrue(s.onRetractFinished())
        assertEquals(HyperRefreshState.Phase.Idle, s.phase)
        assertEquals(0f, s.pullDistance, 0f)
    }

    @Test
    fun boundaryJustBelowThreshold_doesNotTrigger() {
        val s = state()
        s.onPull(63.9f)
        assertEquals(HyperRefreshState.Release.Retract, s.onRelease())
        assertFalse(s.onLoadingStarted())
    }

    @Test
    fun pullAcrossThreshold_triggersExactlyOnce_onRelease() {
        val s = state()
        s.onPull(40f)
        s.onPull(30f)
        assertEquals(70f, s.pullDistance, 0f)
        // 尚未松手：还不应发请求。
        assertEquals(HyperRefreshState.Phase.Dragging, s.phase)
        assertEquals(0L, s.activeRequestId)

        val release = s.onRelease()
        assertTrue(release is HyperRefreshState.Release.AwaitRefresh)
        val id = (release as HyperRefreshState.Release.AwaitRefresh).requestId
        assertEquals(1L, id)
        assertEquals(id, s.activeRequestId)
        assertEquals(HyperRefreshState.Phase.AwaitingRefresh, s.phase)
        // 重复松手/再次 onRelease 不会发第二次请求。
        assertEquals(HyperRefreshState.Release.None, s.onRelease())
        assertEquals(1L, s.activeRequestId)
    }

    @Test
    fun draggingBackBeforeRelease_retractsIndicator_thenReturnsRemainingDeltaToChild() {
        val s = state()
        s.onPull(50f)
        // 向上反推 15px：只消费 15px，不把余量吞掉。
        assertEquals(-15f, s.onReverseDrag(-15f), 0f)
        assertEquals(35f, s.pullDistance, 0f)
        assertEquals(HyperRefreshState.Release.Retract, s.onRelease())

        val s2 = state()
        s2.onPull(20f)
        // 向上反推 30px：只消费 20px 回到 0，返回 -20 让列表接管剩余 10px。
        assertEquals(-20f, s2.onReverseDrag(-30f), 0f)
        assertEquals(0f, s2.pullDistance, 0f)
        assertEquals(HyperRefreshState.Phase.Idle, s2.phase)
        assertEquals(HyperRefreshState.Release.None, s2.onRelease())
    }

    @Test
    fun visualOffset_isDampedNearOneToOne_andThenResistsLongPull() {
        val s = state()
        s.onPull(40f)
        assertEquals(34f, s.visualOffset, 0.0001f) // 0.85
        s.onPull(24f)
        assertEquals(54.4f, s.visualOffset, 0.0001f)
        s.onPull(40f)
        assertEquals(54.4f + 40f * 0.30f, s.visualOffset, 0.0001f)
        // 长拉有上限，继续向下不会无限增长，也不会超出消费上限。
        // 最大原始位移 = 64 * (1 + 1.5) = 160；此前已累计 104，因此只再消费 56。
        val acceptedBeforeCap = s.onPull(1_000f)
        assertEquals(56f, acceptedBeforeCap, 0.0001f)
        assertEquals(160f, s.pullDistance, 0.0001f)
        assertEquals(83.2f, s.visualOffset, 0.0001f)
        assertEquals(0f, s.onPull(50f), 0f)
        assertEquals(1f, s.dragProgress, 0f)
    }

    @Test
    fun refreshing_continuesUntilRealLoadingTurnsFalse() {
        val s = state()
        s.onPull(70f)
        assertTrue(s.onRelease() is HyperRefreshState.Release.AwaitRefresh)
        // onRefresh 已调用但 loading 还没置 true：只能等待，不能提前旋转。
        assertEquals(HyperRefreshState.Phase.AwaitingRefresh, s.phase)
        assertTrue(s.onLoadingStarted())
        assertEquals(HyperRefreshState.Phase.Refreshing, s.phase)

        // 真正的 loading 仍为 true：不断言任何固定 280ms 后消失，状态保持不变。
        assertEquals(HyperRefreshState.Phase.Refreshing, s.phase)
        assertEquals(64f, s.animationTarget())

        // 只有真实 loading 结束才允许收起，且此时仍在 Refreshing，尚未回 Idle。
        assertTrue(s.onLoadingFinished())
        assertEquals(HyperRefreshState.Phase.Releasing, s.phase)
        assertEquals(0f, s.animationTarget())
        assertFalse(s.onLoadingFinished()) // 幂等，不重复收尾
        s.onAnimationFrame(0f)
        assertTrue(s.onRetractFinished())
        assertEquals(HyperRefreshState.Phase.Idle, s.phase)
    }

    @Test
    fun legacyUnrelatedLoading_isIgnored_andUnconfirmedPullRetractsWithoutSpinning() {
        val s = state()
        // 后台自动刷新/首次加载在 Idle 时把 loading 置 true：不触发下拉刷新。
        assertFalse(s.onLoadingStarted())
        assertEquals(HyperRefreshState.Phase.Idle, s.phase)
        assertFalse(s.onLoadingFinished())

        s.onPull(80f)
        s.onRelease()
        assertEquals(HyperRefreshState.Phase.AwaitingRefresh, s.phase)
        // 松手后 loading 一直是 false（onRefresh 没启动任何请求）：超时只安排缩回，从未 Refreshing。
        assertFalse(s.onLoadingFinished())
        assertTrue(s.onConfirmationTimeout(s.activeRequestId))
        assertEquals(HyperRefreshState.Phase.Releasing, s.phase)
        assertFalse(s.onLoadingStarted())
        s.onAnimationFrame(0f)
        assertTrue(s.onRetractFinished())
        assertEquals(HyperRefreshState.Phase.Idle, s.phase)
    }

    @Test
    fun legacyLateLoadingFromAnOldAttempt_doesNotSpinOrCloseWhenIdleOrStale() {
        val s = state()
        s.onPull(80f)
        val first = (s.onRelease() as HyperRefreshState.Release.AwaitRefresh).requestId
        assertTrue(s.onConfirmationTimeout(first))
        s.onAnimationFrame(0f)
        assertTrue(s.onRetractFinished())

        // 旧请求此刻才出现 loading=true：已经回到 Idle，不应重新弹出/旋转。
        assertFalse(s.onLoadingStarted())
        assertEquals(HyperRefreshState.Phase.Idle, s.phase)

        s.onPull(80f)
        val second = (s.onRelease() as HyperRefreshState.Release.AwaitRefresh).requestId
        assertEquals(first + 1, second)
        assertFalse(s.onConfirmationTimeout(first))
        assertEquals(HyperRefreshState.Phase.AwaitingRefresh, s.phase)
        assertTrue(s.onLoadingStarted())
        assertEquals(HyperRefreshState.Phase.Refreshing, s.phase)
    }

    @Test
    fun jobOwnership_oldCompletionCannotCloseNewRefresh() {
        val s = state()
        s.onPull(80f)
        val first = (s.onRelease() as HyperRefreshState.Release.AwaitRefresh).requestId
        // 回调返回真实 Job：在接受之前绝不进入 Refreshing。
        assertEquals(HyperRefreshState.Phase.AwaitingRefresh, s.phase)
        assertTrue(s.onJobAccepted(first))
        assertEquals(HyperRefreshState.Phase.Refreshing, s.phase)

        // 第一次真实 Job 结束，立刻缩回（失败/取消/成功都走同一路径）。
        assertTrue(s.onJobFinished(first))
        assertEquals(HyperRefreshState.Phase.Releasing, s.phase)
        s.onAnimationFrame(0f)
        assertTrue(s.onRetractFinished())

        // 用户再次下拉，新请求开始。
        s.onPull(80f)
        val second = (s.onRelease() as HyperRefreshState.Release.AwaitRefresh).requestId
        assertTrue(second > first)
        assertTrue(s.onJobAccepted(second))
        assertEquals(HyperRefreshState.Phase.Refreshing, s.phase)

        // 旧 Job 迟到的重复完成/取消通知，不得收起新请求的指示器。
        assertFalse(s.onJobFinished(first))
        assertEquals(HyperRefreshState.Phase.Refreshing, s.phase)
        assertEquals(second, s.activeRequestId)
        // 旧编号的超时也不能影响新请求。
        assertFalse(s.onConfirmationTimeout(first))

        // 只有当前 Job 真正结束才缩回。
        assertTrue(s.onJobFinished(second))
        assertEquals(HyperRefreshState.Phase.Releasing, s.phase)
    }

    @Test
    fun jobMode_nullOrStaleJob_retractsWithoutEverSpinning() {
        val s = state()
        s.onPull(80f)
        val id = (s.onRelease() as HyperRefreshState.Release.AwaitRefresh).requestId
        // 未登录/无来源：onRefreshJob 返回 null。
        assertTrue(s.onJobUnavailable(id))
        assertEquals(HyperRefreshState.Phase.Releasing, s.phase)
        assertFalse(s.onJobAccepted(id))
        assertFalse(s.onJobFinished(id))
        assertFalse(s.onLoadingStarted())
        s.onAnimationFrame(0f)
        assertTrue(s.onRetractFinished())
        assertEquals(HyperRefreshState.Phase.Idle, s.phase)
    }

    @Test
    fun refreshing_ignoresNewPullUntilRetractCompleted() {
        val s = state()
        s.onPull(80f)
        val id = (s.onRelease() as HyperRefreshState.Release.AwaitRefresh).requestId
        assertTrue(s.onJobAccepted(id))
        // 进入刷新态后动画先吸附到阈值位置。
        s.onAnimationFrame(64f)
        // 指示器保持/旋转时新的下拉不会被再次触发，也不改变下拉位置或分配请求编号。
        assertEquals(0f, s.onPull(50f), 0f)
        assertEquals(64f, s.pullDistance, 0.0001f)
        assertEquals(id, s.activeRequestId)
        assertEquals(HyperRefreshState.Release.None, s.onRelease())

        // Releasing 阶段同样挡住新的下拉，直到动画归零回到 Idle。
        assertTrue(s.onJobFinished(id))
        assertEquals(0f, s.onPull(50f), 0f)
        s.onAnimationFrame(0f)
        assertTrue(s.onRetractFinished())
        assertEquals(80f, s.onPull(80f), 0f)
    }
}
