package com.japt.pocket.v2.feature.parcel

import com.aggapp.core.model.CodeType
import com.aggapp.core.model.ExpressDetail
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.IdentityCode
import com.aggapp.core.model.PickupCode
import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformError
import com.aggapp.platform.api.PlatformAdapter
import com.japt.pocket.v2.data.widget.ParcelWidgetPublisher
import com.japt.pocket.v2.data.widget.ParcelWidgetSnapshot
import com.japt.pocket.v2.feature.parcel.data.ParcelRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * ViewModel 纯 JVM 测试：真实 ParcelRepository + 真实 ParcelMergePolicy / ParcelErrorPolicy，
 * 仅替换平台适配器与会话存储；viewModelScope 跑在测试 Main 调度器上，虚拟时间由 testScheduler 推进。
 * 不访问 Android 主线程、不访问网络、不会触发短信或登录。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ParcelViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val adapters: Map<Platform, PlatformAdapter> =
        Platform.entries.associateWith { FakeAdapter(it) }
    private var viewModel: ParcelViewModel? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        viewModel?.dismissIdentityCode()
        viewModel?.dismissDetail()
        viewModel?.dismissPickupCode()
        viewModel = null
        Dispatchers.resetMain()
    }

    private fun createVm(
        initial: Map<Platform, com.aggapp.core.model.Credential> = emptyMap(),
        publisher: ParcelWidgetPublisher? = null,
    ): Pair<ParcelViewModel, TestStore> {
        val store = TestStore(initial)
        val vm = ParcelViewModel(store, ParcelRepository(adapters), widgetPublisher = publisher)
        vm.clock = { dispatcher.scheduler.currentTime }
        viewModel = vm
        return vm to store
    }

    private fun fake(platform: Platform): FakeAdapter = adapters.getValue(platform) as FakeAdapter

    // ---------- 自动恢复：只读本地凭据，只刷新有列表能力的已登录平台 ----------

    @Test
    fun init_autoRefreshOnlyListCapableLoggedInPlatforms_neverSmsLoginOrAliveProbe() = runTest(dispatcher) {
        fake(Platform.PDD).onList = { _, _ -> listOf(testItem(Platform.PDD, "p1"), testItem(Platform.PDD, "p2")) }
        fake(Platform.TAOBAO).onList = { _, _ -> listOf(testItem(Platform.TAOBAO, "t1")) }
        fake(Platform.SF).onList = { _, _ -> listOf(testItem(Platform.SF, "s1")) }
        val vm = createVm(
            mapOf(
                Platform.PDD to testCredential(Platform.PDD),
                Platform.TAOBAO to testCredential(Platform.TAOBAO),
                Platform.SF to testCredential(Platform.SF),
                Platform.JD to testCredential(Platform.JD),
            ),
        ).first
        advanceUntilIdle()

        val state = vm.state.value
        assertTrue(state.initialized)
        assertFalse(state.loading)
        assertEquals("拼多多 2 + 淘宝 1 + 顺丰 1；京东不参与列表", 4, state.allItems.size)
        assertEquals(listOf("p1", "p2", "t1", "s1"), state.allItems.map { it.id })
        assertEquals(state.allItems.toSet(), state.items.toSet())
        assertEquals(4, state.counts.waitPickup)

        assertEquals(1, fake(Platform.PDD).listCalls)
        assertEquals(1, fake(Platform.TAOBAO).listCalls)
        assertEquals(1, fake(Platform.SF).listCalls)
        assertEquals("京东没有列表能力，适配器列表接口不应被调用", 0, fake(Platform.JD).listCalls)

        val jd = state.platforms.getValue(Platform.JD)
        assertTrue(jd.loggedIn)
        assertTrue(jd.listUnsupported)
        assertFalse("京东绝不能被当作空列表成功", jd.isEmptySuccess)
        assertTrue(jd.items.isEmpty())
        assertFalse(jd.loadedOnce)
        assertNull("能力边界不是错误", jd.error)
        assertNull(jd.updatedAt)

        for (platform in Platform.entries) {
            val adapter = fake(platform)
            assertEquals("$platform 不应自动发短信", 0, adapter.smsCalls)
            assertEquals("$platform 不应自动登录", 0, adapter.loginCalls)
            assertEquals("$platform 不应自动远程登录", 0, adapter.remoteLoginCalls)
            assertEquals("$platform 首页刷新不打健康检查", 0, adapter.aliveCalls)
        }
        assertTrue(vm.state.value.expiredCredentialPlatforms.isEmpty())
    }

    @Test
    fun init_withoutCredentials_isIdleAndCallsNothing() = runTest(dispatcher) {
        val vm = createVm().first
        advanceUntilIdle()
        val state = vm.state.value
        assertTrue(state.initialized)
        assertFalse(state.loading)
        assertTrue(state.allItems.isEmpty())
        assertTrue(state.counts.total == 0)
        assertTrue(state.loggedInPlatforms.isEmpty())
        assertFalse(state.platforms.getValue(Platform.PDD).loggedIn)
        assertFalse(state.platforms.getValue(Platform.PDD).loadedOnce)
        assertFalse(state.platforms.getValue(Platform.JD).isEmptySuccess)
        assertTrue(
            Platform.entries.all { p ->
                val a = fake(p)
                a.listCalls == 0 && a.aliveCalls == 0 && a.smsCalls == 0 && a.loginCalls == 0
            },
        )
    }

    // ---------- 增量发布：每个平台完成即发布，不等待慢平台 ----------

    @Test
    fun incremental_publishesEachPlatformAsSoonAsItCompletes() = runTest(dispatcher) {
        val gate = CompletableDeferred<List<ExpressItem>>()
        val pdd = fake(Platform.PDD)
        pdd.onList = { _, _ -> gate.await() }
        fake(Platform.TAOBAO).onList = { _, _ -> listOf(testItem(Platform.TAOBAO, "t-early")) }
        val vm = createVm(
            mapOf(Platform.PDD to testCredential(Platform.PDD), Platform.TAOBAO to testCredential(Platform.TAOBAO)),
        ).first
        // 只跑当前到期任务：此时拼多多的 45s withTimeout 仍在计时，不能把虚拟时钟推到超时。
        runCurrent()

        val early = vm.state.value
        assertTrue("拼多多仍在加载", early.loading)
        assertTrue(early.platforms.getValue(Platform.PDD).loading)
        assertFalse(early.platforms.getValue(Platform.PDD).loadedOnce)
        assertTrue(early.platforms.getValue(Platform.TAOBAO).loadedOnce)
        assertFalse(early.platforms.getValue(Platform.TAOBAO).loading)
        assertEquals("淘宝先完成就先发布", listOf("t-early"), early.items.map { it.id })
        assertEquals(setOf("t-early"), early.allItems.map { it.id }.toSet())

        gate.complete(listOf(testItem(Platform.PDD, "p-late"), testItem(Platform.PDD, "p-late-2")))
        advanceUntilIdle()
        val done = vm.state.value
        assertFalse(done.loading)
        assertFalse(done.platforms.getValue(Platform.PDD).loading)
        assertEquals("按平台固定顺序归并，但淘宝在拼多多返回前就已单独发布", listOf("p-late", "p-late-2", "t-early"), done.items.map { it.id })
        assertEquals(3, done.counts.waitPickup)
    }

    // ---------- 单平台失败隔离 + 失败保留旧列表 ----------

    @Test
    fun partialFailure_keepsOtherPlatformsWorking_andOldItemsSurviveWithPerPlatformError() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        var pddCalls = 0
        pdd.onList = { _, _ ->
            pddCalls += 1
            if (pddCalls == 1) {
                listOf(testItem(Platform.PDD, "p-old"))
            } else {
                throw PlatformError.RateLimited(Platform.PDD)
            }
        }
        fake(Platform.TAOBAO).onList = { _, _ -> listOf(testItem(Platform.TAOBAO, "t-new")) }
        val vm = createVm(
            mapOf(Platform.PDD to testCredential(Platform.PDD), Platform.TAOBAO to testCredential(Platform.TAOBAO)),
        ).first
        advanceUntilIdle()
        assertTrue(vm.state.value.allItems.any { it.id == "p-old" })

        vm.refresh(force = true)
        // 不能用 advanceUntilIdle：它会把虚拟时钟一路推到冷却计时器结束；这里只跑当前到期任务，保留冷却初始值。
        runCurrent()
        val state = vm.state.value
        assertFalse(state.loading)
        assertFalse(state.platforms.getValue(Platform.PDD).loading)
        assertEquals(listOf("p-old"), state.platforms.getValue(Platform.PDD).items.map { it.id })
        assertTrue(state.platforms.getValue(Platform.PDD).loadedOnce)
        assertEquals(listOf("t-new"), state.platforms.getValue(Platform.TAOBAO).items.map { it.id })
        val error = state.platforms.getValue(Platform.PDD).error
        assertNotNull(error)
        assertEquals(ParcelErrorKind.RATE_LIMITED, error!!.kind)
        assertEquals(ParcelErrorKind.RATE_LIMITED, state.errors[Platform.PDD]?.kind)
        assertEquals(setOf(Platform.PDD), state.errors.keys)
        assertNull(state.platforms.getValue(Platform.TAOBAO).error)
        assertEquals("旧拼多多 + 新淘宝 都在", setOf("p-old", "t-new"), state.items.map { it.id }.toSet())
        assertEquals(2, state.counts.total)
        assertTrue("可重试冷却提示", state.cooldownRemainingSeconds > 0)
        assertNotNull(state.message)
    }

    @Test
    fun needRelogin_marksOnlyThatPlatform_andKeepsOldData() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        var calls = 0
        pdd.onList = { _, _ ->
            calls += 1
            if (calls == 1) listOf(testItem(Platform.PDD, "p-old")) else throw PlatformError.NeedRelogin(Platform.PDD)
        }
        fake(Platform.SF).onList = { _, _ -> listOf(testItem(Platform.SF, "s-ok")) }
        val vm = createVm(
            mapOf(Platform.PDD to testCredential(Platform.PDD), Platform.SF to testCredential(Platform.SF)),
        ).first
        advanceUntilIdle()

        vm.refresh()
        advanceUntilIdle()
        val state = vm.state.value
        assertTrue(state.platforms.getValue(Platform.PDD).needRelogin)
        assertEquals("登录已失效，请重新登录", state.platforms.getValue(Platform.PDD).error?.message)
        assertEquals(setOf("p-old", "s-ok"), state.items.map { it.id }.toSet())
        assertTrue(Platform.PDD in state.expiredCredentialPlatforms)
        assertFalse(Platform.SF in state.expiredCredentialPlatforms)
        assertFalse(state.platforms.getValue(Platform.SF).needRelogin)
        assertTrue(state.platforms.getValue(Platform.PDD).loggedIn)
    }

    // ---------- 换号 / 退出：取消旧任务、立即清空该平台全部数据 ----------

    @Test
    fun clearCredentials_cancelsTask_wipesPlatformState_andLateOldResultIsDiscarded() = runTest(dispatcher) {
        val gate = CompletableDeferred<List<ExpressItem>>()
        val pdd = fake(Platform.PDD)
        pdd.onList = { _, _ -> listOf(testItem(Platform.PDD, "p1")) }
        pdd.onDetail = { _, item -> ExpressDetail(trackingNo = item.trackingNo ?: "?", statusDesc = "待取件") }
        pdd.onIdentity = { IdentityCode(Platform.PDD, CodeType.QR, content = "fixture-qr", expireAt = 100_000L) }
        pdd.onPickup = { _, _ -> PickupCode(expressId = "p1", platform = Platform.PDD, code = "3-2-1") }
        fake(Platform.TAOBAO).onList = { _, _ -> listOf(testItem(Platform.TAOBAO, "t1")) }
        val (vm, store) = createVm(
            mapOf(Platform.PDD to testCredential(Platform.PDD), Platform.TAOBAO to testCredential(Platform.TAOBAO)),
        )
        advanceUntilIdle()

        vm.requestIdentityCode(Platform.PDD)
        vm.loadDetail(vm.state.value.items.first { it.id == "p1" })
        vm.requestPickupCode(vm.state.value.items.first { it.id == "p1" })
        runCurrent()
        assertEquals("3-2-1", vm.state.value.pickupCode?.code)
        assertNotNull(vm.state.value.identityCode)
        assertNotNull(vm.state.value.detail)
        assertEquals(1, pdd.pickupCalls)

        // 新刷新卡在网络中，期间退出账号
        pdd.onList = { _, _ -> gate.await() }
        vm.refresh()
        runCurrent()
        assertTrue(vm.state.value.platforms.getValue(Platform.PDD).loading)

        vm.clearCredentials(Platform.PDD)
        runCurrent()
        val cleared = vm.state.value
        assertEquals(listOf(Platform.PDD), store.cleared)
        val pddState = cleared.platforms.getValue(Platform.PDD)
        assertFalse(pddState.loggedIn)
        assertFalse(pddState.loading)
        assertTrue(pddState.items.isEmpty())
        assertFalse(pddState.loadedOnce)
        assertNull(pddState.error)
        assertNull(pddState.updatedAt)
        assertFalse(pddState.needRelogin)
        assertNull("退出必须立即清身份码", cleared.identityCode)
        assertNull("退出必须立即清取件码浮层", cleared.pickupCode)
        assertNull("退出必须立即清详情", cleared.detail)
        assertFalse(cleared.loading)
        assertEquals(listOf("t1"), cleared.items.map { it.id })
        assertEquals(1, cleared.counts.total)
        assertNull(cleared.message)
        assertFalse(cleared.items.any { it.platform == Platform.PDD })

        // 旧任务若无视取消返回，也不得回写
        gate.complete(listOf(testItem(Platform.PDD, "stale-after-clear")))
        advanceUntilIdle()
        assertFalse(vm.state.value.allItems.any { it.id == "stale-after-clear" })
        assertFalse(vm.state.value.platforms.getValue(Platform.PDD).loggedIn)
        assertEquals(listOf("t1"), vm.state.value.items.map { it.id })
    }

    @Test
    fun accountSwitch_wipesOldAccountDataAndIdentity_discardsStaleJob_andRefreshesNewAccount() = runTest(dispatcher) {
        val oldGate = CompletableDeferred<List<ExpressItem>>()
        val pdd = fake(Platform.PDD)
        var oldCalls = 0
        pdd.onList = { credential, _ ->
            if (credential.extra["pdd_user_id"] == "old-user") {
                oldCalls += 1
                if (oldCalls == 1) listOf(testItem(Platform.PDD, "p-old-account")) else oldGate.await()
            } else {
                listOf(testItem(Platform.PDD, "p-new-account"))
            }
        }
        pdd.onIdentity = { IdentityCode(Platform.PDD, CodeType.BARCODE, content = "fixture-old-identity", expireAt = 100_000L) }
        val (vm, store) = createVm(
            mapOf(
                Platform.PDD to testCredential(Platform.PDD, token = "fixture-old-token", extra = mapOf("pdd_user_id" to "old-user")),
            ),
        )
        advanceUntilIdle()
        assertEquals(listOf("p-old-account"), vm.state.value.items.map { it.id })

        vm.requestIdentityCode(Platform.PDD)
        runCurrent()
        assertNotNull(vm.state.value.identityCode)

        vm.refresh()
        runCurrent()
        assertTrue(vm.state.value.platforms.getValue(Platform.PDD).loading)

        store.put(
            testCredential(Platform.PDD, token = "fixture-new-token", extra = mapOf("pdd_user_id" to "new-user")),
        )
        advanceUntilIdle()

        val switched = vm.state.value
        assertNull("换号必须清旧身份码", switched.identityCode)
        assertEquals("旧账号数据立即清除，只展示新账号刷新结果", listOf("p-new-account"), switched.items.map { it.id })
        assertEquals(listOf("p-new-account"), switched.platforms.getValue(Platform.PDD).items.map { it.id })
        assertFalse(switched.platforms.getValue(Platform.PDD).loading)

        oldGate.complete(listOf(testItem(Platform.PDD, "stale-old-account")))
        advanceUntilIdle()
        assertEquals(listOf("p-new-account"), vm.state.value.items.map { it.id })
        assertFalse(vm.state.value.allItems.any { it.id == "stale-old-account" })
        assertEquals(2, oldCalls)
    }

    @Test
    fun pickupCode_newCredentialBeforeAccountCollectorRuns_neverFlashesOldAccountCache() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        val accountA = testCredential(Platform.PDD, token = "fixture-token-a", extra = mapOf("pdd_user_id" to "user-a"))
        val accountB = testCredential(Platform.PDD, token = "fixture-token-b", extra = mapOf("pdd_user_id" to "user-b"))
        val itemA = testItem(Platform.PDD, "p-gap-a", pickupCode = "A-1-101")
        val itemB = testItem(Platform.PDD, "p-gap-b", pickupCode = "B-2-202")
        pdd.onList = { credential, _ -> if (credential.token == accountA.token) listOf(itemA) else listOf(itemB) }
        val pendingB = CompletableDeferred<PickupCode>()
        val pickupTokens = mutableListOf<String>()
        pdd.onPickup = { credential, _ ->
            pickupTokens += credential.token
            pendingB.await()
        }
        val (vm, store) = createVm(mapOf(Platform.PDD to accountA))
        advanceUntilIdle()
        assertEquals("A-1-101", vm.state.value.items.single().pickupCode)

        // 只更新凭据流、不让收集器运行：真实主线程上点击旧卡片可能就落在这个瞬时窗口。
        store.put(accountB)
        vm.requestPickupCode(itemA)
        val immediate = vm.state.value.pickupCode!!
        assertNull("新凭据已写入但旧账号列表尚未清除时，也不能把 A 的缓存码展示出来", immediate.code)
        assertFalse(immediate.fromCache)
        assertTrue(immediate.loading)

        advanceUntilIdle()
        assertNull("收集器切号后旧弹窗必须清除，挂起的旧任务被取消", vm.state.value.pickupCode)
        assertEquals(listOf(itemB.id), vm.state.value.items.map { it.id })
        assertEquals("B-2-202", vm.state.value.items.single().pickupCode)
        assertEquals("账本未同步时不拿旧卡片向平台发请求，也不得携带旧账号凭据", emptyList<String>(), pickupTokens)
        assertEquals(0, pdd.pickupCalls)

        pendingB.complete(PickupCode(expressId = itemA.id, platform = Platform.PDD, code = "B-LATE-303"))
        advanceUntilIdle()
        assertNull("旧弹窗任务即使返回也不能写回", vm.state.value.pickupCode)
        assertEquals(listOf(itemB.id), vm.state.value.items.map { it.id })
        assertEquals("B-2-202", vm.state.value.items.single().pickupCode)
    }

    @Test
    fun refresh_supersedesPreviousRefresh_oldResultCannotOverwriteNewResult() = runTest(dispatcher) {
        val first = CompletableDeferred<List<ExpressItem>>()
        val second = CompletableDeferred<List<ExpressItem>>()
        val pdd = fake(Platform.PDD)
        var calls = 0
        pdd.onList = { _, _ ->
            calls += 1
            if (calls == 1) first.await() else second.await()
        }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        runCurrent()
        assertEquals(1, calls)

        vm.refresh()
        runCurrent()
        assertEquals(2, calls)

        second.complete(listOf(testItem(Platform.PDD, "newest")))
        runCurrent()
        assertEquals(listOf("newest"), vm.state.value.items.map { it.id })
        assertFalse(vm.state.value.platforms.getValue(Platform.PDD).loading)

        first.complete(listOf(testItem(Platform.PDD, "stale-first")))
        advanceUntilIdle()
        assertEquals(listOf("newest"), vm.state.value.items.map { it.id })
        assertFalse(vm.state.value.allItems.any { it.id == "stale-first" })
        assertEquals(2, calls)
    }

    // ---------- 身份码：expireAt 倒计时、取消旧码 ----------

    @Test
    fun identityCode_countdownExpiresLocally_newCodeReplacesOldTimer_andExpiryIsPublished() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        var identityCalls = 0
        pdd.onIdentity = { credential ->
            identityCalls += 1
            val ttl = if (identityCalls == 1) 10_000L else 30_000L
            IdentityCode(Platform.PDD, CodeType.QR, content = "fixture-identity-$identityCalls", expireAt = vmNow() + ttl)
        }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        runCurrent()

        vm.requestIdentityCode(Platform.PDD)
        runCurrent()
        identityCalls = 1
        var ui = vm.state.value.identityCode
        assertNotNull(ui)
        assertEquals("fixture-identity-1", ui!!.code?.content)
        assertEquals(CodeType.QR, ui.code?.type)
        assertFalse(ui.loading)
        assertFalse(ui.expired)
        assertEquals(10, ui.remainingSeconds)
        assertEquals(10000L, ui.expireAt)

        // 真实时间流逝 3s → 显示 7s（本地倒计时，不再打接口）
        advanceTimeBy(3_000)
        runCurrent()
        ui = vm.state.value.identityCode!!
        assertEquals(7, ui.remainingSeconds)
        assertEquals(1, pdd.identityCalls)

        // 重新生成：旧码与旧倒计时任务必须被取消，新 expireAt 生效
        vm.requestIdentityCode(Platform.PDD)
        runCurrent()
        ui = vm.state.value.identityCode!!
        assertEquals("fixture-identity-2", ui.code?.content)
        assertEquals(2, pdd.identityCalls)
        assertEquals(30, ui.remainingSeconds)
        assertEquals(33000L, ui.expireAt)
        assertTrue("新码有效期内不倒计时旧码", vm.state.value.message == null)

        // 推进 11s：新码剩 19s，不能按旧码 10s 的期限提前过期
        advanceTimeBy(11_000)
        runCurrent()
        ui = vm.state.value.identityCode!!
        assertEquals(19, ui.remainingSeconds)
        assertFalse(ui.expired)
        assertNotNull(ui.code)
        assertEquals(2, pdd.identityCalls)

        // 再推进 19s：到达 expireAt，本地过期
        advanceTimeBy(19_000)
        runCurrent()
        ui = vm.state.value.identityCode!!
        assertTrue(ui.expired)
        assertNull(ui.code)
        assertEquals(0, ui.remainingSeconds)
        val expiryMessage = vm.state.value.message
        assertNotNull(expiryMessage)
        assertEquals(ParcelViewModel.IDENTITY_EXPIRED_TEXT, expiryMessage!!.text)
        assertEquals(Platform.PDD, expiryMessage.platform)
        assertNull("纯本地到期提示不挂错误分类", expiryMessage.kind)
        val messageId = expiryMessage.id
        assertEquals("从 t=3s 起算 30s，恰在 t=33s 过期", 33_000L, dispatcher.scheduler.currentTime)

        // 过期后不再重复提示
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(messageId, vm.state.value.message?.id)
        assertEquals(0, pdd.aliveCalls)

        vm.dismissIdentityCode()
        assertNull(vm.state.value.identityCode)
    }

    private fun vmNow(): Long = dispatcher.scheduler.currentTime

    @Test
    fun identityCode_failureDuringCountdownReplacesOldWithError_andDismissClears() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        pdd.onIdentity = { IdentityCode(Platform.PDD, CodeType.BARCODE, content = "fixture-old", expireAt = 100_000L) }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        runCurrent()
        vm.requestIdentityCode(Platform.PDD)
        runCurrent()
        assertNotNull(vm.state.value.identityCode?.code)

        pdd.onIdentity = { throw PlatformError.NeedActivate(Platform.PDD, "secret-cookie=ABC") }
        vm.requestIdentityCode(Platform.PDD)
        runCurrent()
        val ui = vm.state.value.identityCode!!
        assertNull("新请求失败必须取消并替换旧码，不能展示旧码", ui.code)
        assertFalse(ui.loading)
        assertEquals("物流服务未激活，请先完成授权", ui.error)
        assertFalse(ui.expired)
        assertTrue("不能泄露内部异常原文", ui.error?.contains("secret-cookie") != true)

        vm.dismissIdentityCode()
        assertNull(vm.state.value.identityCode)
    }

    // ---------- 取件码：缓存即时展示、后台安全刷新；无码再查；京东提示能力边界 ----------

    @Test
    fun pickupCode_cachedCodeShowsImmediately_thenRefreshesInBackground_andDismissClears() = runTest(dispatcher) {
        val item = testItem(Platform.TAOBAO, "t-code", pickupCode = "3-1-1024")
        val taobao = fake(Platform.TAOBAO)
        taobao.onList = { _, _ -> listOf(item) }
        taobao.onPickup = { _, expressId ->
            PickupCode(expressId = expressId, platform = Platform.TAOBAO, code = "9-8-777")
        }
        val vm = createVm(mapOf(Platform.TAOBAO to testCredential(Platform.TAOBAO))).first
        advanceUntilIdle()

        vm.requestPickupCode(vm.state.value.items.first())
        // 不等后台任务：打开弹窗的第一帧就必须有列表缓存码，不能先转圈或直接请求网络。
        var ui = vm.state.value.pickupCode!!
        assertEquals("3-1-1024", ui.code)
        assertEquals(item.id, ui.item.id)
        assertFalse(ui.loading)
        assertTrue(ui.fromCache)
        assertNull(ui.notice)
        assertEquals("后台刷新应由协程调度稍后启动", 0, taobao.pickupCalls)

        advanceUntilIdle()
        ui = vm.state.value.pickupCode!!
        assertEquals("列表缓存带码时仍必须向平台安全刷新", 1, taobao.pickupCalls)
        assertEquals("9-8-777", ui.code)
        assertFalse(ui.loading)
        assertFalse("刷新成功后不再禁用弹窗手动刷新", ui.fromCache)
        assertNull(ui.notice)
        assertEquals("成功取得的新码回写列表缓存", "9-8-777", vm.state.value.items.single().pickupCode)

        vm.dismissPickupCode()
        assertNull(vm.state.value.pickupCode)
        val stateAfter = vm.state.value
        assertEquals("关闭浮层不动列表", 1, stateAfter.items.size)
        assertEquals("关闭浮层不清掉已刷新的缓存码", "9-8-777", stateAfter.items.single().pickupCode)
    }

    @Test
    fun pickupCode_authoritativeNullClearsStaleCache_andRetryCanRecover() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        pdd.onList = { _, _ -> listOf(testItem(Platform.PDD, "p-null", pickupCode = "8-2-501")) }
        var remoteCalls = 0
        pdd.onPickup = { _, _ ->
            remoteCalls += 1
            null
        }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        advanceUntilIdle()

        vm.requestPickupCode(vm.state.value.items.single())
        assertEquals("8-2-501", vm.state.value.pickupCode?.code)
        advanceUntilIdle()

        var ui = vm.state.value.pickupCode!!
        assertEquals(1, remoteCalls)
        assertNull("平台明确返回无码后不能继续展示过期缓存", ui.code)
        assertNull(ui.qrContent)
        assertFalse(ui.loading)
        assertFalse(ui.fromCache)
        assertEquals(ParcelViewModel.PICKUP_NOT_FOUND_TEXT, ui.notice)
        assertNull("权威无码也必须清掉列表里的旧码", vm.state.value.items.single().pickupCode)

        // 无码不是永久锁死：用户手动重试，平台给出新码后恢复。
        pdd.onPickup = { _, expressId ->
            remoteCalls += 1
            PickupCode(expressId = expressId, platform = Platform.PDD, code = "6-3-902")
        }
        vm.requestPickupCode(vm.state.value.items.single())
        advanceUntilIdle()
        ui = vm.state.value.pickupCode!!
        assertEquals(2, remoteCalls)
        assertEquals("6-3-902", ui.code)
        assertNull(ui.notice)
        assertEquals("6-3-902", vm.state.value.items.single().pickupCode)
    }

    @Test
    fun pickupCode_authoritativeExpiredHintReplacesStaleCacheWithNotice() = runTest(dispatcher) {
        val hint = "取件码已过期，请重新获取"
        val pdd = fake(Platform.PDD)
        pdd.onList = { _, _ -> listOf(testItem(Platform.PDD, "p-expired", pickupCode = "1-2-303")) }
        pdd.onPickup = { _, expressId ->
            PickupCode(expressId = expressId, platform = Platform.PDD, code = hint)
        }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        advanceUntilIdle()

        vm.requestPickupCode(vm.state.value.items.single())
        assertEquals("1-2-303", vm.state.value.pickupCode?.code)
        assertTrue(vm.state.value.pickupCode!!.fromCache)
        advanceUntilIdle()

        val ui = vm.state.value.pickupCode!!
        assertNull("过期提示文案不能当条码或旧缓存继续展示", ui.code)
        assertNull(ui.qrContent)
        assertFalse(ui.loading)
        assertFalse(ui.fromCache)
        assertTrue("应原样展示平台过期提示", ui.notice?.contains(hint) == true)
        assertNull("过期缓存必须从列表清除", vm.state.value.items.single().pickupCode)
    }

    @Test
    fun pickupCode_rateLimitedKeepsCachedCodeAsStaleNotice_andAllowsManualRetry() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        pdd.onList = { _, _ -> listOf(testItem(Platform.PDD, "p-rate", pickupCode = "4-1-505")) }
        var remoteCalls = 0
        pdd.onPickup = { _, _ ->
            remoteCalls += 1
            throw PlatformError.RateLimited(Platform.PDD)
        }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        advanceUntilIdle()

        vm.requestPickupCode(vm.state.value.items.single())
        assertEquals("4-1-505", vm.state.value.pickupCode?.code)
        advanceUntilIdle()

        var ui = vm.state.value.pickupCode!!
        assertEquals(1, remoteCalls)
        assertEquals("限流不应抹掉已展示的缓存码", "4-1-505", ui.code)
        assertNull(ui.qrContent)
        assertFalse(ui.loading)
        assertFalse("失败后必须解除禁用，允许用户手动重试", ui.fromCache)
        assertEquals(ParcelErrorPolicy.message(ParcelErrorKind.RATE_LIMITED), ui.notice)
        assertEquals(ParcelErrorKind.RATE_LIMITED, vm.state.value.message?.kind)
        assertEquals("非权威失败不能改坏列表缓存", "4-1-505", vm.state.value.items.single().pickupCode)

        pdd.onPickup = { _, expressId ->
            remoteCalls += 1
            PickupCode(expressId = expressId, platform = Platform.PDD, code = "4-9-909")
        }
        vm.requestPickupCode(vm.state.value.items.single())
        ui = vm.state.value.pickupCode!!
        assertEquals("重试先展示仍可用的列表缓存", "4-1-505", ui.code)
        assertTrue(ui.fromCache)
        advanceUntilIdle()
        ui = vm.state.value.pickupCode!!
        assertEquals(2, remoteCalls)
        assertEquals("4-9-909", ui.code)
        assertFalse(ui.fromCache)
        assertNull(ui.notice)
        assertEquals("4-9-909", vm.state.value.items.single().pickupCode)
    }

    @Test
    fun pickupCode_networkFailureKeepsCachedCodeWithFriendlyNotice() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        pdd.onList = { _, _ -> listOf(testItem(Platform.PDD, "p-net", pickupCode = "5-2-404")) }
        pdd.onPickup = { _, _ -> throw IOException("socket fixture reset") }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        advanceUntilIdle()

        vm.requestPickupCode(vm.state.value.items.single())
        advanceUntilIdle()

        val ui = vm.state.value.pickupCode!!
        assertEquals("5-2-404", ui.code)
        assertFalse(ui.fromCache)
        assertFalse(ui.loading)
        assertEquals(ParcelErrorPolicy.message(ParcelErrorKind.NETWORK), ui.notice)
        assertTrue("不能把底层异常原文透出", ui.notice?.contains("socket fixture") != true)
        assertEquals("5-2-404", vm.state.value.items.single().pickupCode)
    }

    @Test
    fun pickupCode_differentStationsAndPlatformsNeverMixTheirCachedCodes() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        val taobao = fake(Platform.TAOBAO)
        val east = testItem(Platform.PDD, "site-east", pickupCode = "E-101", station = "东区驿站")
        val west = testItem(Platform.PDD, "site-west", pickupCode = "W-202", station = "西区驿站")
        val tb = testItem(Platform.TAOBAO, "site-tb", pickupCode = "T-303", station = "东区驿站")
        pdd.onList = { _, _ -> listOf(east, west) }
        taobao.onList = { _, _ -> listOf(tb) }
        val pddCalls = mutableListOf<String>()
        val taobaoCalls = mutableListOf<String>()
        pdd.onPickup = { _, expressId ->
            pddCalls += expressId
            PickupCode(expressId, Platform.PDD, "REMOTE-$expressId")
        }
        taobao.onPickup = { _, expressId ->
            taobaoCalls += expressId
            PickupCode(expressId, Platform.TAOBAO, "REMOTE-$expressId")
        }
        val vm = createVm(
            mapOf(Platform.PDD to testCredential(Platform.PDD), Platform.TAOBAO to testCredential(Platform.TAOBAO)),
        ).first
        advanceUntilIdle()

        vm.requestPickupCode(vm.state.value.items.first { it.id == east.id })
        assertEquals("E-101", vm.state.value.pickupCode?.code)
        assertEquals("东区驿站", vm.state.value.pickupCode?.item?.station)
        runCurrent()
        assertEquals("REMOTE-site-east", vm.state.value.pickupCode?.code)

        vm.requestPickupCode(vm.state.value.items.first { it.id == west.id })
        assertEquals("同取件码口径下不同驿站仍是各自缓存", "W-202", vm.state.value.pickupCode?.code)
        assertEquals("西区驿站", vm.state.value.pickupCode?.item?.station)
        assertTrue(vm.state.value.pickupCode!!.fromCache)
        runCurrent()
        assertEquals("REMOTE-site-west", vm.state.value.pickupCode?.code)

        // 即使调用方拿着过期的旧卡片码，也只信任当前同平台列表里的 canonical 项。
        val staleWest = west.copy(pickupCode = "E-101", station = "旧东区驿站")
        vm.requestPickupCode(staleWest)
        assertEquals("调用方旧卡片里的 E-101 不得覆盖西区当前缓存", "REMOTE-site-west", vm.state.value.pickupCode?.code)
        assertEquals("西区驿站", vm.state.value.pickupCode?.item?.station)
        runCurrent()
        assertEquals(listOf("site-east", "site-west", "site-west"), pddCalls)

        vm.requestPickupCode(vm.state.value.items.first { it.platform == Platform.TAOBAO })
        assertEquals("T-303", vm.state.value.pickupCode?.code)
        assertEquals(Platform.TAOBAO, vm.state.value.pickupCode?.item?.platform)
        assertEquals("T-303", vm.state.value.pickupCode?.item?.pickupCode)
        runCurrent()
        assertEquals("REMOTE-site-tb", vm.state.value.pickupCode?.code)
        assertEquals(listOf("site-tb"), taobaoCalls)
        assertEquals("PDD 缓存不被淘宝刷新覆盖", "REMOTE-site-west", vm.state.value.items.first { it.id == west.id }.pickupCode)
    }

    @Test
    fun pickupCode_accountSwitchCancelsInflightAndNeverLeaksOldAccountCodeIntoNewSession() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        val accountA = testCredential(Platform.PDD, token = "token-a", extra = mapOf("pdd_user_id" to "account-a"))
        val accountB = testCredential(Platform.PDD, token = "token-b", extra = mapOf("pdd_user_id" to "account-b"))
        val itemA = testItem(Platform.PDD, "pkg-a", pickupCode = "A-LIST-111")
        val itemB = testItem(Platform.PDD, "pkg-b", pickupCode = "B-LIST-222")
        val pendingA = CompletableDeferred<PickupCode>()
        var callsForA = 0
        var callsForB = 0
        pdd.onList = { cred, _ -> if (cred.token == accountA.token) listOf(itemA) else listOf(itemB) }
        pdd.onPickup = { cred, expressId ->
            if (cred.token == accountA.token) {
                callsForA += 1
                pendingA.await()
            } else {
                callsForB += 1
                PickupCode(expressId, Platform.PDD, "B-REMOTE-777")
            }
        }
        val (vm, store) = createVm(mapOf(Platform.PDD to accountA))
        advanceUntilIdle()
        assertEquals("A-LIST-111", vm.state.value.items.single().pickupCode)

        vm.requestPickupCode(vm.state.value.items.single())
        assertEquals("A-LIST-111", vm.state.value.pickupCode?.code)
        assertTrue(vm.state.value.pickupCode!!.fromCache)
        runCurrent()
        assertEquals("旧账号刷新已在途等待", 1, callsForA)

        // 同平台换号：旧账号列表、弹窗与在途任务立即作废，再加载 B 的列表。
        store.put(accountB)
        advanceUntilIdle()
        assertNull("切号瞬间旧账号弹窗必须消失", vm.state.value.pickupCode)
        assertEquals(listOf("pkg-b"), vm.state.value.items.map { it.id })
        assertEquals("B-LIST-222", vm.state.value.items.single().pickupCode)

        // 旧账号请求即使在切号后才返回，也不得写回弹窗或新账号列表。
        pendingA.complete(PickupCode(itemA.id, Platform.PDD, "A-STALE-999"))
        advanceUntilIdle()
        assertNull(vm.state.value.pickupCode)
        assertEquals(listOf("pkg-b"), vm.state.value.items.map { it.id })
        assertEquals("B-LIST-222", vm.state.value.items.single().pickupCode)
        assertEquals("旧账号请求被取消，不应对新账号发起额外请求", 0, callsForB)

        // 拿着旧账号卡片（自带 A 的码）打开弹窗：B 的 canonical 列表无此项，第一帧不得展示 A 的码。
        vm.requestPickupCode(itemA)
        val staleUi = vm.state.value.pickupCode!!
        assertNull("调用方携带的旧账号缓存码不可信", staleUi.code)
        assertTrue(staleUi.loading)
        assertFalse(staleUi.fromCache)
        assertTrue(staleUi.code?.startsWith("A-") != true)
        advanceUntilIdle()
        assertEquals("即便 B 返回新码，也不能出现任何 A 的码", "B-REMOTE-777", vm.state.value.pickupCode?.code)
        assertEquals(1, callsForB)
        assertEquals("B 列表仍只有 B 的包裹", listOf("pkg-b"), vm.state.value.items.map { it.id })

        // 正常打开当前 B 包裹：先即时展示 B 的列表缓存，再后台刷新为 B 的新码。
        vm.requestPickupCode(vm.state.value.items.single())
        assertEquals("B-LIST-222", vm.state.value.pickupCode?.code)
        assertTrue(vm.state.value.pickupCode!!.fromCache)
        advanceUntilIdle()
        assertEquals("B-REMOTE-777", vm.state.value.pickupCode?.code)
        assertFalse(vm.state.value.pickupCode!!.fromCache)
        assertEquals(2, callsForB)
        assertEquals("B-REMOTE-777", vm.state.value.items.single().pickupCode)
    }

    @Test
    fun pickupCode_remoteQueryFillsCode_andNoCodeGivesNotice() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        val s1 = testItem(Platform.PDD, "p-with-remote", pickupCode = null)
        val s2 = testItem(Platform.PDD, "p-no-code", pickupCode = "***")
        pdd.onList = { _, _ -> listOf(s1, s2) }
        var remoteCalls = 0
        pdd.onPickup = { _, expressId ->
            remoteCalls += 1
            if (expressId == "p-with-remote") PickupCode(expressId = expressId, platform = Platform.PDD, code = "8-2-501") else null
        }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        advanceUntilIdle()
        assertEquals(2, vm.state.value.items.size)
        assertNull("脱敏占位不应被当成取件码保留在列表里", vm.state.value.items.first { it.id == "p-no-code" }.pickupCode)

        vm.requestPickupCode(vm.state.value.items.first { it.id == "p-with-remote" })
        advanceUntilIdle()
        var ui = vm.state.value.pickupCode!!
        assertEquals("8-2-501", ui.code)
        assertFalse(ui.fromCache)
        assertNull(ui.notice)
        assertEquals(1, remoteCalls)

        vm.requestPickupCode(vm.state.value.items.first { it.id == "p-no-code" })
        advanceUntilIdle()
        ui = vm.state.value.pickupCode!!
        assertNull(ui.code)
        assertNotNull("接口未返回取件码时给出提示而不是空成功", ui.notice)
        assertEquals(2, remoteCalls)
    }

    @Test
    fun pickupCode_expiredHintIsNeverTreatedAsCode_andRetryStillWorks() = runTest(dispatcher) {
        val hint = "取件码已过期，请重新获取"
        val pdd = fake(Platform.PDD)
        val item = testItem(Platform.PDD, "p-hint", pickupCode = hint)
        pdd.onList = { _, _ -> listOf(item) }
        var remoteCalls = 0
        pdd.onPickup = { _, expressId ->
            remoteCalls += 1
            PickupCode(expressId = expressId, platform = Platform.PDD, code = hint)
        }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        advanceUntilIdle()
        assertNull("平台提示不能在列表阶段冒充取件码", vm.state.value.items.single().pickupCode)

        vm.requestPickupCode(vm.state.value.items.single())
        advanceUntilIdle()
        val ui = vm.state.value.pickupCode!!
        assertNull("提示文案不能作为条码内容展示", ui.code)
        assertTrue(ui.notice!!.contains(hint))

        vm.requestPickupCode(vm.state.value.items.single())
        advanceUntilIdle()
        assertEquals("无码时再次打开应重新向平台查询，而不是永久锁死", 2, remoteCalls)
    }

    @Test
    fun pickupCode_jdIsCapabilityBoundary_sfIsBestEffortAttempt() = runTest(dispatcher) {
        val sfItem = testItem(Platform.SF, "sf-1")
        fake(Platform.SF).onList = { _, _ -> listOf(sfItem) }
        fake(Platform.SF).onPickup = { _, _ -> null }
        val vm = createVm(
            mapOf(Platform.JD to testCredential(Platform.JD), Platform.SF to testCredential(Platform.SF)),
        ).first
        advanceUntilIdle()
        val sf = vm.state.value.items.first { it.id == "sf-1" }

        vm.requestPickupCode(sf)
        advanceUntilIdle()
        val sfUi = vm.state.value.pickupCode!!
        assertEquals("顺丰可尝试查询取件码", 1, fake(Platform.SF).pickupCalls)
        assertNull(sfUi.code)
        assertNotNull(sfUi.notice)
        assertEquals(ParcelViewModel.PICKUP_NOT_FOUND_TEXT, sfUi.notice)

        vm.requestPickupCode(sfItem.copy(platform = Platform.JD, id = "jd-manual"))
        advanceUntilIdle()
        val jdUi = vm.state.value.pickupCode!!
        assertNull(jdUi.code)
        assertNotNull(jdUi.notice)
        assertTrue("京东应提示仅支持身份码取件", jdUi.notice!!.contains("身份码"))
        assertEquals("京东不能去调取件码接口", 0, fake(Platform.JD).pickupCalls)
    }

    @Test
    fun pickupCode_sfMimpPreservesListPickupCodeWithoutCallingUnsupportedSingleQuery() = runTest(dispatcher) {
        val sfMimpCred = testCredential(Platform.SF).copy(extra = mapOf("mimp" to "1"))
        val sfItem = testItem(Platform.SF, "sf-campus-1", pickupCode = "6-3-208")
        fake(Platform.SF).onList = { _, _ -> listOf(sfItem) }
        fake(Platform.SF).onPickup = { _, _ -> null }
        val vm = createVm(mapOf(Platform.SF to sfMimpCred)).first
        advanceUntilIdle()

        vm.requestPickupCode(vm.state.value.items.single())
        advanceUntilIdle()

        val ui = vm.state.value.pickupCode!!
        assertEquals("顺丰校园 MIMP 不应触发单查并清空列表有效取件码", 0, fake(Platform.SF).pickupCalls)
        assertEquals("6-3-208", ui.code)
        assertNull(ui.notice)
        assertEquals("6-3-208", vm.state.value.items.single().pickupCode)
    }

    // ---------- 物流详情：支持/降级/边界，失败不污染列表 ----------

    @Test
    fun detail_success_thenSfNullFallback_thenJdUnsupportedFallbackWithoutCallingAdapter() = runTest(dispatcher) {
        val sfItem = testItem(Platform.SF, "sf-1").copy(summary = "顺丰校园驿站待取")
        fake(Platform.SF).onList = { _, _ -> listOf(sfItem) }
        fake(Platform.SF).onDetail = { _, _ -> null }
        val pddItem = testItem(Platform.PDD, "p1")
        fake(Platform.PDD).onList = { _, _ -> listOf(pddItem) }
        fake(Platform.PDD).onDetail = { _, _ -> ExpressDetail(trackingNo = "WAY-p1", statusDesc = "待取件", tracks = emptyList()) }
        val vm = createVm(
            mapOf(Platform.SF to testCredential(Platform.SF), Platform.PDD to testCredential(Platform.PDD), Platform.JD to testCredential(Platform.JD)),
        ).first
        advanceUntilIdle()

        // 1) PDD 详情成功
        vm.loadDetail(pddItem)
        runCurrent()
        var detail = vm.state.value.detail!!
        assertNotNull(detail)
        assertFalse(detail.loading)
        assertNull(detail.notice)
        assertEquals("WAY-p1", detail.detail?.trackingNo)
        assertFalse(detail.fallbackToSummary)

        // 2) SF 返回 null → 回退摘要，不应显示成错误或空白
        vm.loadDetail(sfItem)
        advanceUntilIdle()
        detail = vm.state.value.detail!!
        assertNull(detail.detail)
        assertFalse(detail.loading)
        assertEquals(sfItem.id, detail.item.id)
        assertNotNull(detail.notice)
        assertEquals(1, fake(Platform.SF).detailCalls)
        assertNull("降级详情不写平台错误", vm.state.value.platforms.getValue(Platform.SF).error)

        // 3) JD 不支持 → 回退摘要，且不调用适配器
        val jdItem = testItem(Platform.JD, "jd-1").copy(summary = "京东包裹")
        vm.loadDetail(jdItem)
        advanceUntilIdle()
        detail = vm.state.value.detail!!
        assertNull(detail.detail)
        assertNotNull(detail.notice)
        assertTrue(detail.notice!!.contains("京东"))
        assertEquals(0, fake(Platform.JD).detailCalls)

        vm.dismissDetail()
        assertNull(vm.state.value.detail)
    }

    @Test
    fun detail_failureIsClassifiedOnlyInDetailUi_andDoesNotTouchListOrPlatformErrors() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        val item = testItem(Platform.PDD, "p1")
        pdd.onList = { _, _ -> listOf(item) }
        pdd.onDetail = { _, _ -> throw PlatformError.ParseFailed(Platform.PDD, "token=SECRET-LEAK") }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        advanceUntilIdle()

        vm.loadDetail(item)
        advanceUntilIdle()
        val state = vm.state.value
        val detail = state.detail!!
        assertFalse(detail.loading)
        assertNull(detail.detail)
        assertNotNull(detail.notice)
        assertTrue(detail.notice!!.contains("接口"))
        assertFalse(detail.notice!!.contains("SECRET-LEAK"))
        assertEquals(listOf("p1"), state.items.map { it.id })
        assertNull(state.platforms.getValue(Platform.PDD).error)
    }

    @Test
    fun detail_staleResponseAfterDismissOrNewSelectionIsIgnored() = runTest(dispatcher) {
        val gate = CompletableDeferred<ExpressDetail?>()
        val pdd = fake(Platform.PDD)
        val item = testItem(Platform.PDD, "p1")
        pdd.onDetail = { _, _ -> gate.await() }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        advanceUntilIdle()

        vm.loadDetail(item)
        runCurrent()
        assertTrue(vm.state.value.detail!!.loading)
        vm.dismissDetail()
        assertNull(vm.state.value.detail)
        gate.complete(ExpressDetail(trackingNo = "WAY-p1", statusDesc = "已取件"))
        advanceUntilIdle()
        assertNull("关闭后的旧详情响应不得重新弹出", vm.state.value.detail)
    }

    // ---------- 429 冷却：展示倒计时，force 可立即重试 ----------

    @Test
    fun rateLimit_startsCooldown_skipsAutoRefreshDuringCooldown_andForceRefreshRetries() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        var calls = 0
        pdd.onList = { _, _ ->
            calls += 1
            if (calls == 1) throw PlatformError.RateLimited(Platform.PDD) else listOf(testItem(Platform.PDD, "p-after-cooldown"))
        }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        runCurrent()

        var state = vm.state.value
        assertNotNull(state.message)
        assertEquals(ParcelErrorKind.RATE_LIMITED, state.message!!.kind)
        assertTrue("频繁提示", state.message!!.text.contains("频繁"))
        assertEquals(60, state.cooldownRemainingSeconds)
        val messageId = state.message!!.id

        // 冷却期内非强制刷新不应再打接口
        vm.refresh(force = false)
        advanceUntilIdle()
        assertEquals("冷却期间跳过平台调用", 1, calls)
        assertEquals("冷却提示闪烁不应重复弹", messageId, vm.state.value.message?.id)

        // 手动刷新默认 force，可立即重试并成功
        vm.refresh()
        advanceUntilIdle()
        state = vm.state.value
        assertEquals(2, calls)
        assertEquals(listOf("p-after-cooldown"), state.items.map { it.id })
        assertEquals(0, state.cooldownRemainingSeconds)
        assertNull(state.errors[Platform.PDD])
        assertEquals("旧提示保留到用户关闭", messageId, state.message?.id)

        vm.dismissMessage()
        assertNull(vm.state.value.message)
    }

    // ---------- 显式健康检查：按平台标记，带节流，force 可重试 ----------

    @Test
    fun checkCredentialHealth_isExplicitOnly_marksOnlyInvalidPlatform_andIsThrottledUnlessForced() = runTest(dispatcher) {
        fake(Platform.PDD).onList = { _, _ -> listOf(testItem(Platform.PDD, "p1")) }
        fake(Platform.TAOBAO).onList = { _, _ -> listOf(testItem(Platform.TAOBAO, "t1")) }
        fake(Platform.PDD).onAlive = { false }
        fake(Platform.TAOBAO).onAlive = { throw PlatformError.NetworkError(Platform.TAOBAO, IOException("offline")) }
        val vm = createVm(
            mapOf(Platform.PDD to testCredential(Platform.PDD), Platform.TAOBAO to testCredential(Platform.TAOBAO)),
        ).first
        advanceUntilIdle()
        assertEquals(0, fake(Platform.PDD).aliveCalls)
        assertEquals(0, fake(Platform.TAOBAO).aliveCalls)

        vm.checkCredentialHealth()
        advanceUntilIdle()
        var state = vm.state.value
        assertEquals(1, fake(Platform.PDD).aliveCalls)
        assertEquals(1, fake(Platform.TAOBAO).aliveCalls)
        assertTrue(state.platforms.getValue(Platform.PDD).needRelogin)
        assertTrue(Platform.PDD in state.expiredCredentialPlatforms)
        assertFalse("网络失败不能误判登录失效", state.platforms.getValue(Platform.TAOBAO).needRelogin)
        assertFalse(Platform.TAOBAO in state.expiredCredentialPlatforms)
        assertEquals(listOf("p1"), state.platforms.getValue(Platform.PDD).items.map { it.id })
        assertEquals(listOf("t1"), state.platforms.getValue(Platform.TAOBAO).items.map { it.id })

        // 节流窗口内再次调用不请求
        vm.checkCredentialHealth()
        advanceUntilIdle()
        assertEquals(1, fake(Platform.PDD).aliveCalls)

        // 强制检查可重试；仍不主动清凭据、不动列表
        vm.checkCredentialHealth(force = true)
        advanceUntilIdle()
        state = vm.state.value
        assertEquals(2, fake(Platform.PDD).aliveCalls)
        assertEquals(2, fake(Platform.TAOBAO).aliveCalls)
        assertTrue(state.platforms.getValue(Platform.PDD).needRelogin)
        assertEquals(setOf("p1", "t1"), state.items.map { it.id }.toSet())
        assertTrue(Platform.entries.all { p -> fake(p).let { it.smsCalls == 0 && it.loginCalls == 0 } })
    }

    // ---------- 过滤 tab ----------

    @Test
    fun selectFilter_reducesVisibleListAndCountsStayGlobal() = runTest(dispatcher) {
        fake(Platform.PDD).onList = { _, _ ->
            listOf(
                testItem(Platform.PDD, "wait", status = ExpressStatus.WAIT_PICKUP),
                testItem(Platform.PDD, "transit", status = ExpressStatus.IN_TRANSIT),
                testItem(Platform.PDD, "picked", status = ExpressStatus.PICKED),
                testItem(Platform.PDD, "timeout", status = ExpressStatus.TIMEOUT),
                testItem(Platform.PDD, "unknown", status = ExpressStatus.UNKNOWN),
            )
        }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        advanceUntilIdle()
        assertEquals("默认只看待取件", listOf("wait"), vm.state.value.items.map { it.id })
        assertEquals(5, vm.state.value.counts.total)

        vm.selectFilter(ParcelFilter.IN_TRANSIT)
        assertEquals(setOf("transit", "unknown"), vm.state.value.items.map { it.id }.toSet())
        vm.selectFilter(ParcelFilter.PICKED)
        assertEquals(setOf("picked", "timeout"), vm.state.value.items.map { it.id }.toSet())
        vm.selectFilter(ParcelFilter.ALL)
        assertEquals(5, vm.state.value.items.size)
        assertEquals(ParcelFilter.ALL, vm.state.value.selectedFilter)
        assertEquals(1, fake(Platform.PDD).listCalls)
    }

    // ---------- 重新登录后自动刷新 / 回到前台按过期时间刷新 ----------

    @Test
    fun reauthOnSameAccount_clearsNeedRelogin_andForcesRefreshImmediately() = runTest(dispatcher) {
        val sf = fake(Platform.SF)
        sf.onList = { cred, _ ->
            if (cred.token == "expired") throw PlatformError.NeedRelogin(Platform.SF)
            listOf(testItem(Platform.SF, "sf-fresh", status = ExpressStatus.WAIT_PICKUP))
        }
        val (vm, store) = createVm(
            mapOf(Platform.SF to testCredential(Platform.SF, token = "expired", extra = mapOf("userId" to "u-1"))),
        )
        advanceUntilIdle()
        assertTrue(vm.state.value.platforms.getValue(Platform.SF).needRelogin)
        assertEquals(1, sf.listCalls)

        // 同一账号重新拿到有效凭据：不应该等 30 秒、也不应该要求用户再点右上角刷新。
        store.put(testCredential(Platform.SF, token = "renewed", extra = mapOf("userId" to "u-1")))
        runCurrent()
        advanceUntilIdle()

        val ps = vm.state.value.platforms.getValue(Platform.SF)
        assertEquals("重新登录后立即重拉", 2, sf.listCalls)
        assertFalse(ps.needRelogin)
        assertNull(ps.error)
        assertFalse(ps.loading)
        assertEquals(listOf("sf-fresh"), ps.items.map { it.id })
    }

    @Test
    fun refreshIfStale_respectsThirtySecondWindow_andRefreshesWhenReturningToPage() = runTest(dispatcher) {
        val pdd = fake(Platform.PDD)
        var calls = 0
        pdd.onList = { _, _ ->
            calls += 1
            listOf(testItem(Platform.PDD, if (calls == 1) "p-old" else "p-new"))
        }
        val vm = createVm(mapOf(Platform.PDD to testCredential(Platform.PDD))).first
        advanceUntilIdle()
        assertEquals(1, pdd.listCalls)

        advanceTimeBy(10_000L)
        vm.refreshIfStale()
        runCurrent()
        assertEquals("30 秒内不重复刷新", 1, pdd.listCalls)

        advanceTimeBy(ParcelViewModel.AUTO_RESUME_MAX_AGE_MS)
        vm.refreshIfStale()
        advanceUntilIdle()
        assertEquals("超过 30 秒恢复页面自动补刷", 2, pdd.listCalls)
        assertEquals(listOf("p-new"), vm.state.value.items.map { it.id })
    }

    // ---------- 桌面快递组件：发布时账号代次与 CAS ----------

    private class RecordingWidgetPublisher(var generation: Long) : ParcelWidgetPublisher {
        val accepted = mutableListOf<ParcelWidgetSnapshot>()
        val rejectedExpected = mutableListOf<Long>()
        var beforeNextPublish: (() -> Unit)? = null

        override fun currentGeneration(): Long = generation

        override fun publish(snapshot: ParcelWidgetSnapshot, expectedGeneration: Long) {
            beforeNextPublish?.let {
                beforeNextPublish = null
                it()
            }
            if (snapshot.accountGeneration != expectedGeneration || generation != expectedGeneration) {
                rejectedExpected += expectedGeneration
                return
            }
            accepted += snapshot
        }
    }

    @Test
    fun widgetPublisher_longLivedViewModelPublishesNewAccountWithItsOwnGeneration() = runTest(dispatcher) {
        advanceTimeBy(1_000L)
        val pdd = fake(Platform.PDD)
        pdd.onList = { credential, _ ->
            listOf(testItem(Platform.PDD, "pkg", pickupCode = "CODE-${credential.token}"))
        }
        val publisher = RecordingWidgetPublisher(generation = 7L)
        val (_, store) = createVm(
            initial = mapOf(Platform.PDD to testCredential(Platform.PDD, token = "old-account")),
            publisher = publisher,
        )
        advanceUntilIdle()
        assertEquals("CODE-old-account", publisher.accepted.last().items.single().pickupCode)
        assertEquals(7L, publisher.accepted.last().accountGeneration)

        // 同一个长生命周期 ViewModel 跨账号：代次已在存储层推进到 8。
        publisher.generation = 8L
        store.clear(Platform.PDD)
        store.put(testCredential(Platform.PDD, token = "new-account"))
        advanceUntilIdle()

        // 旧实现在构造时把代次固定为 7，换号后的新快照会被 CAS 永远拒绝；新实现必须用发布时的 8 发布新账号。
        assertTrue(publisher.rejectedExpected.isEmpty())
        val last = publisher.accepted.last()
        assertEquals(8L, last.accountGeneration)
        assertEquals("CODE-new-account", last.items.single().pickupCode)
        assertTrue(publisher.accepted.none { it.accountGeneration == 8L && it.items.any { item -> item.pickupCode == "CODE-old-account" } })
    }

    @Test
    fun widgetPublisher_generationChangeBetweenReadAndPublishIsRejectedByCas() = runTest(dispatcher) {
        advanceTimeBy(1_000L)
        val pdd = fake(Platform.PDD)
        pdd.onList = { credential, _ ->
            listOf(testItem(Platform.PDD, "pkg", pickupCode = "CODE-${credential.token}"))
        }
        val publisher = RecordingWidgetPublisher(generation = 7L)
        val (vm, store) = createVm(
            initial = mapOf(Platform.PDD to testCredential(Platform.PDD, token = "old-account")),
            publisher = publisher,
        )
        advanceUntilIdle()
        val oldAccepted = publisher.accepted.toList()
        assertEquals(7L, oldAccepted.last().accountGeneration)
        assertEquals("CODE-old-account", oldAccepted.last().items.single().pickupCode)

        // 模拟发布前刚好换号：ViewModel 读取到 7，落盘入口发现当前已是 8，必须拒绝而不是覆盖。
        publisher.beforeNextPublish = { publisher.generation = 8L }
        store.clear(Platform.PDD)
        store.put(testCredential(Platform.PDD, token = "new-account"))
        advanceUntilIdle()
        assertTrue(publisher.rejectedExpected.contains(7L))
        val publishedAfterRace = publisher.accepted.drop(oldAccepted.size)
        assertTrue("CAS 拒绝后，旧代次 7 的迟到快照不能追加", publisher.accepted.none { it.accountGeneration == 7L && it !in oldAccepted })
        assertTrue("拒绝后必须重新读取当前代次 8 才能发布", publishedAfterRace.isNotEmpty() && publishedAfterRace.all { it.accountGeneration == 8L })
        assertTrue(publishedAfterRace.any { snapshot -> snapshot.items.any { it.pickupCode == "CODE-new-account" } })

        // 再有一次状态变化时重新读取当前代次 8，新账号的快照即可正常发布。
        vm.refresh()
        advanceUntilIdle()
        assertTrue(
            publisher.accepted.any {
                it.accountGeneration == 8L && it.items.any { item -> item.pickupCode == "CODE-new-account" }
            },
        )
    }
}
