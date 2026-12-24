package com.japt.pocket.v2.feature.message

import com.japt.pocket.v2.data.auth.AuthSessionController
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.message.MessageCenterRefreshResult
import com.japt.pocket.v2.data.message.MessageCenterRepository
import com.japt.pocket.v2.data.message.MessageCenterSnapshot
import com.japt.pocket.v2.data.portal.AffairTab
import com.japt.pocket.v2.data.portal.PortalAffairItem
import com.japt.pocket.v2.data.portal.PortalAffairRepository
import com.japt.pocket.v2.data.portal.PortalAffairSnapshot
import com.japt.pocket.v2.domain.auth.AuthKind
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * MessageCenterViewModel 纯 JVM 回归测试：
 * refresh() 抢占 affairSeq 后旧 tab 请求的结果会被丢弃，必须同时复位 affairLoading，
 * 否则「切换事务 tab 后立刻下拉刷新」会让事务卡片一直转圈。静默刷新同样适用。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MessageCenterViewModelAffairLoadingTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var auth: AuthSessionController
    private lateinit var msgRepo: MessageCenterRepository
    private lateinit var affairRepo: PortalAffairRepository
    private lateinit var connectedKinds: MutableStateFlow<Set<AuthKind>>
    private lateinit var casVersion: MutableStateFlow<Long>
    private lateinit var accountEpoch: MutableStateFlow<Long>
    private lateinit var cachedMessages: MutableStateFlow<CachedSnapshot<MessageCenterSnapshot>?>
    private lateinit var cachedAffairs: MutableStateFlow<CachedSnapshot<PortalAffairSnapshot>?>
    private lateinit var pendingAffairs: ArrayDeque<PendingAffair>
    private var vm: MessageCenterViewModel? = null

    private data class PendingAffair(val gate: CompletableDeferred<Unit>, val result: PortalAffairItem)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        auth = mockk(relaxed = true)
        msgRepo = mockk(relaxed = true)
        affairRepo = mockk(relaxed = true)
        connectedKinds = MutableStateFlow(emptySet())
        casVersion = MutableStateFlow(1L)
        accountEpoch = MutableStateFlow(0L)
        cachedMessages = MutableStateFlow(null)
        cachedAffairs = MutableStateFlow(null)
        pendingAffairs = ArrayDeque()

        every { auth.connectedKinds } returns connectedKinds
        every { auth.casSessionVersion } returns casVersion
        every { auth.casAccountEpoch } returns accountEpoch
        every { auth.currentCasAccountEpoch() } answers { accountEpoch.value }
        every { auth.isConnected(any()) } answers { firstArg<AuthKind>() in connectedKinds.value }
        every { msgRepo.observeSnapshot() } returns cachedMessages
        every { affairRepo.observe(any()) } returns cachedAffairs
        coEvery { msgRepo.refresh() } returns MessageCenterRefreshResult(snapshot = MessageCenterSnapshot())
        coEvery { affairRepo.refresh(any()) } coAnswers {
            val pending = pendingAffairs.removeFirstOrNull()
            pending?.gate?.await()
            listOf(pending?.result ?: PortalAffairItem(id = "aff-initial", title = "初始列表", tab = AffairTab.TODO))
        }
    }

    @After
    fun tearDown() {
        vm?.viewModelScope?.cancel()
        vm = null
        Dispatchers.resetMain()
    }

    private fun newVm(): MessageCenterViewModel = MessageCenterViewModel(auth, msgRepo, affairRepo).also { vm = it }

    private fun connectAndSettle(viewModel: MessageCenterViewModel) {
        connectedKinds.value = setOf(AuthKind.CAS)
        // 走真实 init：未连接 → 连接后触发首次 refresh（非静默）。
    }

    @Test
    fun refresh_afterTabSwitch_resetsOrphanedAffairLoading_andAppliesRefreshResult() = runTest(dispatcher) {
        val viewModel = newVm()
        runCurrent()
        connectAndSettle(viewModel)
        runCurrent()
        advanceUntilIdle()
        val initial = viewModel.state.value
        assertTrue(initial.casConnected)
        assertFalse(initial.loading)
        assertFalse(initial.affairLoading)
        assertTrue(initial.updatedAtMillis > 0L)
        assertEquals("aff-initial", initial.affairs.single().id)

        // 用户切到「我的申请」，tab 请求被闸门挂起，此时事务区进入 loading。
        val tabGate = CompletableDeferred<Unit>()
        pendingAffairs.addLast(
            PendingAffair(tabGate, PortalAffairItem(id = "tab-stale-result", title = "旧 tab 结果", tab = AffairTab.APPLY)),
        )
        viewModel.selectAffairTab(AffairTab.APPLY)
        runCurrent()
        assertTrue(viewModel.state.value.affairLoading)
        assertEquals(AffairTab.APPLY, viewModel.state.value.affairTab)

        // 紧接着下拉刷新：refresh 抢占 affairSeq，旧 tab 结果必然被丢弃。
        val refreshGate = CompletableDeferred<Unit>()
        pendingAffairs.addLast(
            PendingAffair(refreshGate, PortalAffairItem(id = "refresh-result", title = "刷新结果", tab = AffairTab.APPLY)),
        )
        viewModel.refresh()
        runCurrent()
        val claimed = viewModel.state.value
        assertFalse("refresh 抢占 affairSeq 后必须立即复位 affairLoading", claimed.affairLoading)
        assertTrue(claimed.loading)

        tabGate.complete(Unit)
        refreshGate.complete(Unit)
        advanceUntilIdle()
        val done = viewModel.state.value
        assertFalse(done.affairLoading)
        assertFalse(done.loading)
        assertNull(done.affairsError)
        assertEquals("只能落入本次刷新的事务结果", "refresh-result", done.affairs.single().id)
    }

    @Test
    fun silentRefresh_afterTabSwitch_alsoResetsAffairLoading_withoutWholePageSpinner() = runTest(dispatcher) {
        val viewModel = newVm()
        runCurrent()
        connectAndSettle(viewModel)
        runCurrent()
        advanceUntilIdle()
        val initial = viewModel.state.value
        assertFalse(initial.loading)
        assertTrue(initial.updatedAtMillis > 0L)

        val tabGate = CompletableDeferred<Unit>()
        pendingAffairs.addLast(
            PendingAffair(tabGate, PortalAffairItem(id = "tab-stale-silent", title = "旧 tab 结果", tab = AffairTab.DONE)),
        )
        viewModel.selectAffairTab(AffairTab.DONE)
        runCurrent()
        assertTrue(viewModel.state.value.affairLoading)
        assertTrue(viewModel.state.value.affairs.isEmpty())

        val refreshGate = CompletableDeferred<Unit>()
        pendingAffairs.addLast(
            PendingAffair(refreshGate, PortalAffairItem(id = "refresh-silent-result", title = "静默刷新结果", tab = AffairTab.DONE)),
        )
        viewModel.refresh(silent = true)
        runCurrent()
        val claimed = viewModel.state.value
        assertFalse("静默刷新同样抢占了 affairSeq，必须复位 affairLoading", claimed.affairLoading)
        assertFalse("silent refresh 不应显示整页 loading", claimed.loading)

        tabGate.complete(Unit)
        refreshGate.complete(Unit)
        advanceUntilIdle()
        val done = viewModel.state.value
        assertFalse(done.affairLoading)
        assertFalse(done.loading)
        assertNull(done.affairsError)
        assertEquals("refresh-silent-result", done.affairs.single().id)
    }
}
