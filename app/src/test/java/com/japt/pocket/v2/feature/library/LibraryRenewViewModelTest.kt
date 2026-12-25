package com.japt.pocket.v2.feature.library

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.library.LibClient
import com.japt.pocket.v2.data.library.LibraryRepository
import com.japt.pocket.v2.data.library.LibLoan
import com.japt.pocket.v2.data.library.LibLoansSnapshot
import com.japt.pocket.v2.data.library.LibRenewResult
import com.japt.pocket.v2.domain.auth.AuthKind
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * LibClient.renew 非幂等的回归测试：只允许一次写请求；成功后的刷新即使撞上已有刷新，
 * 也必须等它结束再取一份新快照，锁在真正的服务端状态读回前不能释放。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryRenewViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    private lateinit var lib: LibClient
    private lateinit var auth: AuthSessionController
    private lateinit var cache: EncryptedCacheStore
    private lateinit var connectedKinds: MutableStateFlow<Set<AuthKind>>
    private lateinit var casAccountEpoch: MutableStateFlow<Long>
    private lateinit var cachedLoans: MutableStateFlow<CachedSnapshot<LibLoansSnapshot>?>
    private var vm: LibraryViewModel? = null
    private var stateJob: Job? = null

    private var loanCalls = 0
    private val loanResponses = mutableListOf<suspend () -> Unit>()
    private var renewCalls = 0
    private var renewResponder: suspend (LibLoan) -> LibRenewResult = {
        LibRenewResult(ok = false, message = "测试未配置续借响应")
    }

    private class FakeCipher : TextCipher {
        override fun encrypt(plainText: String): String = "ENC:$plainText"
        override fun decrypt(cipherText: String): String? =
            cipherText.takeIf { it.startsWith("ENC:") }?.removePrefix("ENC:")
    }

    private class InMemoryCacheDao : EncryptedCacheDao {
        private val rows = MutableStateFlow<Map<String, EncryptedCacheEntity>>(emptyMap())
        override fun observe(key: String): Flow<EncryptedCacheEntity?> = rows.map { it[key] }
        override suspend fun get(key: String): EncryptedCacheEntity? = rows.value[key]
        override suspend fun upsert(entity: EncryptedCacheEntity) {
            rows.value = rows.value + (entity.cacheKey to entity)
        }
        override suspend fun delete(key: String) {
            rows.value = rows.value - key
        }
        override suspend fun deleteByOwner(ownerAuth: String) {
            rows.value = rows.value.filterValues { it.ownerAuth != ownerAuth }
        }
        override suspend fun deleteAll() {
            rows.value = emptyMap()
        }
        override fun observeCount(): Flow<Int> = rows.map { it.size }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        lib = mockk(relaxed = true)
        auth = mockk(relaxed = true)
        connectedKinds = MutableStateFlow(setOf(AuthKind.CAS))
        casAccountEpoch = MutableStateFlow(1L)
        cachedLoans = MutableStateFlow(null)
        cache = EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), Json { ignoreUnknownKeys = true })
        every { auth.connectedKinds } returns connectedKinds
        every { auth.casAccountEpoch } returns casAccountEpoch
        every { lib.observeCachedLoans() } returns cachedLoans
        coEvery { lib.currentLoans() } coAnswers {
            loanCalls++
            val response = loanResponses.removeFirstOrNull()
            if (response != null) response.invoke()
            // 新列表由响应写入 cache 后驱动 UI；这里只提供 LibClient 的原始返回类型。
            emptyList()
        }
        coEvery { lib.renew(any()) } coAnswers {
            renewCalls++
            renewResponder(firstArg())
        }
    }

    @After
    fun tearDown() {
        stateJob?.cancel()
        stateJob = null
        vm?.viewModelScope?.cancel()
        vm = null
        Dispatchers.resetMain()
    }

    private fun loan(
        barcode: String,
        title: String = "测试图书-$barcode",
        renewCount: Int? = 0,
    ) = LibLoan(
        title = title,
        barcode = barcode,
        renewUrl = "/renew/$barcode",
        renewArg = barcode,
        renewCount = renewCount,
    )

    private fun snapshot(loans: List<LibLoan>, updatedAt: Long): CachedSnapshot<LibLoansSnapshot> =
        CachedSnapshot(LibLoansSnapshot(loans = loans, casVersion = 1L), updatedAtMillis = updatedAt)

    /** 先走完初始的延时刷新，后续每个测试只由显式操作和响应闸门推进。 */
    private suspend fun TestScope.boot(initialLoans: List<LibLoan>): LibraryViewModel {
        cachedLoans.value = snapshot(initialLoans, updatedAt = 1_000L)
        val model = LibraryViewModel(LibraryRepository(lib, cache), auth)
        vm = model
        stateJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.state.collect { } }
        // EncryptedCacheStore.observe 在默认调度器上首次解码，切到真实墙钟等待首次发射落地后再推进虚拟时钟。
        withContext(Dispatchers.Default) {
            withTimeout(3_000L) {
                model.state.first { it.casConnected && it.loans == initialLoans }
            }
        }
        advanceUntilIdle()
        assertTrue(model.state.value.casConnected)
        assertEquals(1, loanCalls)
        assertEquals(initialLoans, model.state.value.loans)
        loanCalls = 0
        return model
    }

    private fun LibraryViewModel.phase(barcode: String): LibRenewalPhase? =
        state.value.renewalPhases[barcode]

    @Test
    fun repeatClickAndOldRefreshCannotReleaseLockBeforeOneFreshSnapshotLands() = runTest(dispatcher) {
        val original = loan("BC-1", "并发测试书", renewCount = 0)
        val model = boot(listOf(original))
        assertEquals(0, renewCalls)
        assertNull(model.phase("BC-1"))

        val oldRefreshStarted = CompletableDeferred<Unit>()
        val releaseOldRefresh = CompletableDeferred<Unit>()
        loanResponses += {
            oldRefreshStarted.complete(Unit)
            releaseOldRefresh.await()
            // 即便旧刷新只返回历史状态、不写新缓存，也不能让 UI 把锁提前释放。
        }
        val oldRefresh = model.refreshLoans()
        assertNotNull(oldRefresh)
        runCurrent()
        assertTrue(oldRefreshStarted.isCompleted)
        assertEquals(1, loanCalls)

        val renewStarted = CompletableDeferred<Unit>()
        val releaseRenew = CompletableDeferred<Unit>()
        renewResponder = {
            renewStarted.complete(Unit)
            releaseRenew.await()
            LibRenewResult(ok = true, message = "续借成功")
        }
        model.renew(original)
        runCurrent()
        assertTrue(renewStarted.isCompleted)
        assertEquals(1, renewCalls)
        assertEquals(LibRenewalPhase.SUBMITTING, model.phase("BC-1"))

        // 同一行连点，仍在提交或刷新都不产生第二个非幂等写请求。
        model.renew(original)
        runCurrent()
        assertEquals(1, renewCalls)

        releaseRenew.complete(Unit)
        runCurrent()
        assertEquals(LibRenewalPhase.REFRESHING, model.phase("BC-1"))
        assertEquals("旧刷新在途时不额外并发拉取", 1, loanCalls)
        assertFalse("旧刷新尚未完成", oldRefresh!!.isCompleted)

        val freshRefreshStarted = CompletableDeferred<Unit>()
        val releaseFreshRefresh = CompletableDeferred<Unit>()
        loanResponses += {
            freshRefreshStarted.complete(Unit)
            releaseFreshRefresh.await()
            cachedLoans.value = snapshot(
                listOf(original.copy(renewCount = 1, dueText = "服务端新到期日")),
                updatedAt = 2_000L,
            )
        }
        releaseOldRefresh.complete(Unit)
        runCurrent()
        assertTrue(oldRefresh.isCompleted)
        assertTrue("旧刷新完成后必须再取新快照", freshRefreshStarted.isCompleted)
        assertEquals(2, loanCalls)
        assertEquals(LibRenewalPhase.REFRESHING, model.phase("BC-1"))
        assertEquals("新快照落地前仍展示旧续借次数", 0, model.state.value.loans.single().renewCount)

        model.renew(original)
        runCurrent()
        assertEquals("等待新快照时仍不可再次续借", 1, renewCalls)

        releaseFreshRefresh.complete(Unit)
        runCurrent()
        assertNull("新快照落地后才解锁", model.phase("BC-1"))
        assertEquals("解锁后展示新快照中的服务端续借次数", 1, model.state.value.loans.single().renewCount)
        assertEquals("服务端新到期日", model.state.value.loans.single().dueText)
        assertEquals(2_000L, model.state.value.loansUpdatedAt)
        assertEquals("总共只允许一次 renew、一次旧刷新和一次补偿刷新", 1, renewCalls)
        assertEquals(2, loanCalls)
    }

    @Test
    fun successfulRenewWithIdleRefreshStartsOneFreshSyncAndStaysLockedUntilItReturns() = runTest(dispatcher) {
        val original = loan("BC-2", "空闲路径", renewCount = 1)
        val model = boot(listOf(original))
        val freshStarted = CompletableDeferred<Unit>()
        val releaseFresh = CompletableDeferred<Unit>()
        loanResponses += {
            freshStarted.complete(Unit)
            releaseFresh.await()
            cachedLoans.value = snapshot(listOf(original.copy(renewCount = 2)), updatedAt = 3_000L)
        }
        renewResponder = { LibRenewResult(ok = true, message = "续借成功") }

        model.renew(original)
        runCurrent()
        assertEquals(1, renewCalls)
        assertEquals(1, loanCalls)
        assertTrue(freshStarted.isCompleted)
        assertEquals(LibRenewalPhase.REFRESHING, model.phase("BC-2"))

        model.renew(original)
        runCurrent()
        assertEquals(1, renewCalls)

        releaseFresh.complete(Unit)
        runCurrent()
        assertNull(model.phase("BC-2"))
        assertEquals(2, model.state.value.loans.single().renewCount)
        assertEquals(3_000L, model.state.value.loansUpdatedAt)
        assertEquals(1, loanCalls)
        assertEquals(1, renewCalls)
    }

    @Test
    fun confirmedRejectionUnlocksWithoutRefreshingOrRetrying() = runTest(dispatcher) {
        val original = loan("BC-3")
        val model = boot(listOf(original))
        renewResponder = { LibRenewResult(ok = false, message = "已达最大续借次数") }

        model.renew(original)
        runCurrent()

        assertEquals(1, renewCalls)
        assertEquals("明确拒绝不需要刷新", 0, loanCalls)
        assertNull(model.phase("BC-3"))
        assertEquals("已达最大续借次数", model.state.value.message)
        assertEquals("拒绝后仍保留服务端旧值", 0, model.state.value.loans.single().renewCount)
    }

    @Test
    fun unknownOutcomeWaitsWithoutRetryAndOnlyRefreshStartedAfterwardReleasesIt() = runTest(dispatcher) {
        val original = loan("BC-4")
        val model = boot(listOf(original))
        val oldStarted = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        loanResponses += {
            oldStarted.complete(Unit)
            releaseOld.await()
        }
        val oldRefresh = model.refreshLoans()
        runCurrent()
        assertTrue(oldStarted.isCompleted)

        renewResponder = { LibRenewResult(ok = null, message = "未收到续借结果，请刷新核对") }
        model.renew(original)
        runCurrent()
        assertEquals(LibRenewalPhase.AWAITING_SYNC, model.phase("BC-4"))
        assertEquals(1, renewCalls)
        assertEquals("结果未知时不能自动再发一次刷新/续借", 1, loanCalls)

        releaseOld.complete(Unit)
        runCurrent()
        assertTrue(oldRefresh!!.isCompleted)
        assertEquals("续借前启动的旧刷新不能替未知结果解锁", LibRenewalPhase.AWAITING_SYNC, model.phase("BC-4"))
        assertEquals(1, loanCalls)

        model.renew(original)
        runCurrent()
        assertEquals("等待核对时按钮保持锁", 1, renewCalls)

        loanResponses += {
            cachedLoans.value = snapshot(listOf(original.copy(renewCount = 1)), updatedAt = 4_000L)
        }
        val manualRefresh = model.refreshLoans()
        assertNotNull(manualRefresh)
        runCurrent()
        assertNull("手动刷新读回服务端状态后解锁", model.phase("BC-4"))
        assertEquals(1, model.state.value.loans.single().renewCount)
        assertEquals(4_000L, model.state.value.loansUpdatedAt)
        assertEquals(2, loanCalls)
        assertEquals("全程只写一次 renew", 1, renewCalls)
    }

    @Test
    fun failedPostRenewRefreshKeepsUncertainLockUntilALaterManualSyncSucceeds() = runTest(dispatcher) {
        val original = loan("BC-5", renewCount = 0)
        val model = boot(listOf(original))
        loanResponses += { throw RuntimeException("模拟刷新失败") }
        renewResponder = { LibRenewResult(ok = true, message = "续借成功") }

        model.renew(original)
        runCurrent()
        assertEquals(1, renewCalls)
        assertEquals(1, loanCalls)
        assertEquals(LibRenewalPhase.AWAITING_SYNC, model.phase("BC-5"))
        assertEquals("刷新失败不能按服务端成功展示新状态", 0, model.state.value.loans.single().renewCount)
        assertEquals(1_000L, model.state.value.loansUpdatedAt)

        model.renew(original)
        runCurrent()
        assertEquals("失败后不自动或手动盲重试续借", 1, renewCalls)
        assertEquals("失败后不后台循环刷新", 1, loanCalls)

        loanResponses += {
            cachedLoans.value = snapshot(listOf(original.copy(renewCount = 1)), updatedAt = 5_000L)
        }
        val recoveryRefresh = model.refreshLoans()
        assertNotNull(recoveryRefresh)
        runCurrent()
        assertNull(model.phase("BC-5"))
        assertEquals(1, model.state.value.loans.single().renewCount)
        assertEquals(5_000L, model.state.value.loansUpdatedAt)
        assertEquals(2, loanCalls)
        assertEquals(1, renewCalls)
    }
}
