package com.japt.pocket.v2.feature.grades

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.zf.GradeRepository
import com.japt.pocket.v2.data.zf.GradeSnapshot
import com.japt.pocket.v2.data.zf.GradeStats
import com.japt.pocket.v2.data.zf.ZfClient
import com.japt.pocket.v2.data.zf.ZfGrade
import com.japt.pocket.v2.data.zf.ZfGradeParser
import com.japt.pocket.v2.data.zf.ZfGradeSyncPolicy
import com.japt.pocket.v2.data.zf.ZfSemesterOption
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.KSerializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GradeViewModel 切学期回归（纯 JVM）：
 * 切学期瞬间清空旧派生数据；错学期的迟到缓存/网络结果不能覆盖新选中；
 * 缓存命中/空结果/失败都能正确收尾加载态。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GradeViewModelSemesterSwitchTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var zfClient: ZfClient
    private lateinit var cacheStore: EncryptedCacheStore
    private lateinit var auth: AuthSessionController
    private lateinit var connectedKinds: MutableStateFlow<Set<AuthKind>>
    private lateinit var zfVersion: MutableStateFlow<Long>
    private lateinit var zfEpoch: MutableStateFlow<Long>
    private lateinit var latest: MutableStateFlow<CachedSnapshot<GradeSnapshot>?>
    private lateinit var cacheSnapshots: MutableMap<String, CachedSnapshot<GradeSnapshot>>
    private lateinit var cacheGates: MutableMap<String, CompletableDeferred<CachedSnapshot<GradeSnapshot>?>>
    private lateinit var fetchRaw: MutableMap<String, String>
    private lateinit var fetchErrors: MutableMap<String, Throwable>
    private lateinit var fetchGates: MutableMap<String, CompletableDeferred<String>>
    private val cacheRequests = mutableListOf<String>()
    private val fetchCalls = mutableListOf<String>()
    private var vm: GradeViewModel? = null

    private val termA = ZfSemesterOption("2025", "3")
    private val termB = ZfSemesterOption("2025", "12")

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        zfClient = mockk(relaxed = true)
        cacheStore = mockk(relaxed = true)
        auth = mockk(relaxed = true)
        // 非 MIN 的版本会触发 init 自动全量爬取；测试固定 MIN 并手动切学期，只验证选学期路径。
        connectedKinds = MutableStateFlow(emptySet())
        zfVersion = MutableStateFlow(Long.MIN_VALUE)
        zfEpoch = MutableStateFlow(1L)
        latest = MutableStateFlow(null)
        cacheSnapshots = mutableMapOf()
        cacheGates = mutableMapOf()
        fetchRaw = mutableMapOf()
        fetchErrors = mutableMapOf()
        fetchGates = mutableMapOf()

        every { auth.connectedKinds } returns connectedKinds
        every { auth.zfSessionVersion } returns zfVersion
        every { auth.zfAccountEpoch } returns zfEpoch
        every { auth.isConnected(any()) } answers { firstArg<AuthKind>() in connectedKinds.value }
        every { cacheStore.observe(GradeViewModel.KEY_LATEST, GradeSnapshot.serializer()) } returns latest
        coEvery {
            cacheStore.get(any<String>(), any<KSerializer<GradeSnapshot>>())
        } coAnswers {
            val key = firstArg<String>()
            cacheRequests += key
            cacheGates[key]?.await() ?: cacheSnapshots[key]
        }
        coEvery {
            cacheStore.withZfCacheFence(any<Long>(), any(), any<suspend (() -> Boolean) -> Unit>())
        } coAnswers {
            val block = thirdArg<suspend (() -> Boolean) -> Unit>()
            block { true }
        }
        coEvery { zfClient.fetchGrades(any(), any()) } coAnswers {
            val key = "${firstArg<String>()}/${secondArg<String>()}"
            fetchCalls += key
            fetchGates[key]?.await()
            fetchErrors[key]?.let { throw it }
            fetchRaw[key] ?: EMPTY_ROWS
        }
    }

    @After
    fun tearDown() {
        vm?.viewModelScope?.cancel()
        vm = null
        Dispatchers.resetMain()
    }

    private fun newVm(): GradeViewModel = GradeViewModel(GradeRepository(zfClient, cacheStore, auth), auth).also { vm = it }

    private fun cacheKey(option: ZfSemesterOption): String = ZfGradeSyncPolicy.cacheKey(option)

    private fun fetchKey(option: ZfSemesterOption): String = "${option.xnm}/${option.xqm}"

    private fun grade(name: String, option: ZfSemesterOption, score: Double) = ZfGrade(
        name = name,
        code = name,
        scoreText = score.toString(),
        score = score,
        gradePoint = 4.0,
        credit = 3.0,
        xnm = option.xnm,
        xqm = option.xqm,
    )

    private fun snapshot(option: ZfSemesterOption, vararg grades: ZfGrade, updatedAt: Long) =
        CachedSnapshot(GradeSnapshot(option.xnm, option.xqm, grades.toList()), updatedAt)

    /** 让 viewModelScope 的 Main 任务与真实 Dispatchers.Default 上的解析/解密都有机会推进。 */
    private fun TestScope.awaitState(
        viewModel: GradeViewModel,
        timeoutMillis: Long = 3_000L,
        predicate: (GradeUiState) -> Boolean,
    ): GradeUiState {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        while (true) {
            runCurrent()
            val state = viewModel.state.value
            if (predicate(state)) return state
            if (System.nanoTime() > deadline) {
                throw AssertionError("等待成绩状态超时，最后状态=$state")
            }
            Thread.sleep(5L)
        }
    }

    @Test
    fun switchSemester_clearsOldGradesImmediately_andCacheHitStaysUnderNewSelection() = runTest(dispatcher) {
        val viewModel = newVm()
        runCurrent()
        val oldA = grade("A 旧课程", termA, 91.0)
        cacheSnapshots[cacheKey(termA)] = snapshot(termA, oldA, updatedAt = 111L)

        // 先在未连接教务时载入 A，形成“旧标题+旧成绩/统计”的已展示界面。
        viewModel.selectSemester(termA)
        runCurrent()
        assertEquals(termA, viewModel.state.value.selected)
        assertEquals(listOf(oldA), viewModel.state.value.grades)
        assertEquals(ZfGradeParser.stats(listOf(oldA)), viewModel.state.value.stats)
        assertFalse(viewModel.state.value.loading)

        connectedKinds.value = setOf(AuthKind.ZF)
        runCurrent()
        assertTrue(viewModel.state.value.zfConnected)

        val cacheGate = CompletableDeferred<CachedSnapshot<GradeSnapshot>?>()
        cacheGates[cacheKey(termB)] = cacheGate
        val fetchGate = CompletableDeferred<String>()
        fetchGates[fetchKey(termB)] = fetchGate

        viewModel.selectSemester(termB)
        // 同步返回时（缓存/解密/网络尚未执行）绝不能还拿着 A 的成绩与统计。
        val immediate = viewModel.state.value
        assertEquals(termB, immediate.selected)
        assertTrue(immediate.grades.isEmpty())
        assertEquals(GradeStats(), immediate.stats)
        assertEquals(0L, immediate.updatedAtMillis)
        assertTrue(immediate.loading)
        assertNull(immediate.error)
        assertNull(immediate.syncHint)

        runCurrent()
        assertTrue("缓存解密未完成时仍应保持空数据加载态", viewModel.state.value.grades.isEmpty())
        assertTrue(viewModel.state.value.loading)

        val newB = grade("B 新课程", termB, 93.0)
        cacheGate.complete(snapshot(termB, newB, updatedAt = 222L))
        runCurrent()
        val cachedB = viewModel.state.value
        assertEquals(termB, cachedB.selected)
        assertEquals(listOf(newB), cachedB.grades)
        assertEquals(ZfGradeParser.stats(listOf(newB)), cachedB.stats)
        assertEquals(222L, cachedB.updatedAtMillis)
        assertTrue("网络刷新仍在途时保持加载态，但只展示 B 的缓存数据", cachedB.loading)
        assertEquals(listOf(fetchKey(termB)), fetchCalls)

        viewModel.viewModelScope.cancel()
        vm = null
    }

    @Test
    fun cacheHit_withoutZfConnection_finishesLoadingWithOnlyCachedTargetData() = runTest(dispatcher) {
        val viewModel = newVm()
        runCurrent()
        val cachedB = grade("B 离线缓存", termB, 87.0)
        cacheSnapshots[cacheKey(termB)] = snapshot(termB, cachedB, updatedAt = 333L)

        viewModel.selectSemester(termB)
        assertTrue(viewModel.state.value.loading)
        assertTrue(viewModel.state.value.grades.isEmpty())
        runCurrent()

        val settled = viewModel.state.value
        assertEquals(termB, settled.selected)
        assertEquals(listOf(cachedB), settled.grades)
        assertEquals(ZfGradeParser.stats(listOf(cachedB)), settled.stats)
        assertEquals(333L, settled.updatedAtMillis)
        assertFalse(settled.loading)
        assertNull(settled.error)
        assertTrue(fetchCalls.isEmpty())
    }

    @Test
    fun genuineEmptySemester_isPersistedAsEmpty_andStopsLoadingWithoutError() = runTest(dispatcher) {
        connectedKinds.value = setOf(AuthKind.ZF)
        fetchRaw[fetchKey(termB)] = EMPTY_ROWS
        val viewModel = newVm()
        runCurrent()

        viewModel.selectSemester(termB)
        assertTrue(viewModel.state.value.loading)
        val empty = awaitState(viewModel) { it.selected == termB && !it.loading }

        assertTrue(empty.grades.isEmpty())
        assertEquals(GradeStats(), empty.stats)
        assertTrue("真实空结果也是一次成功收尾，应刷新完成时间", empty.updatedAtMillis > 0L)
        assertNull(empty.error)
        assertEquals(listOf(fetchKey(termB)), fetchCalls)
    }

    @Test
    fun failedRefreshAfterCacheMiss_stopsLoadingAndShowsRetryableErrorWithNoOldData() = runTest(dispatcher) {
        val viewModel = newVm()
        runCurrent()
        val oldA = grade("A 旧课程", termA, 90.0)
        cacheSnapshots[cacheKey(termA)] = snapshot(termA, oldA, updatedAt = 111L)
        viewModel.selectSemester(termA)
        runCurrent()
        assertEquals(listOf(oldA), viewModel.state.value.grades)

        connectedKinds.value = setOf(AuthKind.ZF)
        runCurrent()
        fetchErrors[fetchKey(termB)] = AppError.Server(500, "教务服务异常")

        viewModel.selectSemester(termB)
        val failed = awaitState(viewModel) { it.selected == termB && !it.loading }

        assertTrue(failed.grades.isEmpty())
        assertEquals(GradeStats(), failed.stats)
        assertEquals(0L, failed.updatedAtMillis)
        assertFalse(failed.loading)
        assertNull(failed.syncHint)
        assertNotNull(failed.error)
        assertTrue(failed.error.orEmpty().isNotBlank())
        assertEquals(listOf(fetchKey(termB)), fetchCalls)
    }

    @Test
    fun failedRefreshAfterCacheHit_keepsOnlyTargetCachedData_andStopsLoading() = runTest(dispatcher) {
        connectedKinds.value = setOf(AuthKind.ZF)
        val cachedB = grade("B 缓存课程", termB, 84.0)
        cacheSnapshots[cacheKey(termB)] = snapshot(termB, cachedB, updatedAt = 444L)
        fetchErrors[fetchKey(termB)] = AppError.Server(500, "教务服务异常")
        val viewModel = newVm()
        runCurrent()

        viewModel.selectSemester(termB)
        val failed = awaitState(viewModel) { it.selected == termB && !it.loading }

        assertEquals(listOf(cachedB), failed.grades)
        assertEquals(ZfGradeParser.stats(listOf(cachedB)), failed.stats)
        assertEquals(444L, failed.updatedAtMillis)
        assertNotNull(failed.error)
        assertFalse(failed.loading)
    }

    @Test
    fun rapidSwitch_staleFirstCacheResultCannotApplyOrStartOldRequest() = runTest(dispatcher) {
        connectedKinds.value = setOf(AuthKind.ZF)
        val oldA = grade("A 迟到缓存", termA, 80.0)
        val cachedB = grade("B 当前缓存", termB, 95.0)
        val gateA = CompletableDeferred<CachedSnapshot<GradeSnapshot>?>()
        cacheGates[cacheKey(termA)] = gateA
        cacheSnapshots[cacheKey(termB)] = snapshot(termB, cachedB, updatedAt = 222L)
        val fetchGateB = CompletableDeferred<String>()
        fetchGates[fetchKey(termB)] = fetchGateB
        val viewModel = newVm()
        runCurrent()

        viewModel.selectSemester(termA)
        runCurrent()
        assertTrue(viewModel.state.value.loading)
        assertTrue(viewModel.state.value.grades.isEmpty())
        assertTrue(fetchCalls.isEmpty())

        viewModel.selectSemester(termB)
        runCurrent()
        assertEquals(termB, viewModel.state.value.selected)
        assertEquals(listOf(cachedB), viewModel.state.value.grades)
        assertEquals(listOf(fetchKey(termB)), fetchCalls)

        // A 的异步缓存现在才回来：代次已过期，既不能写入界面，也不能续发 A 的网络请求。
        gateA.complete(snapshot(termA, oldA, updatedAt = 111L))
        runCurrent()
        val current = viewModel.state.value
        assertEquals(termB, current.selected)
        assertEquals(listOf(cachedB), current.grades)
        assertEquals(ZfGradeParser.stats(listOf(cachedB)), current.stats)
        assertEquals(222L, current.updatedAtMillis)
        assertTrue(current.loading)
        assertEquals(listOf(fetchKey(termB)), fetchCalls)

        viewModel.viewModelScope.cancel()
        vm = null
    }

    @Test
    fun rapidSwitch_staleNetworkResponseCannotOverwriteNewSelection() = runTest(dispatcher) {
        connectedKinds.value = setOf(AuthKind.ZF)
        val cachedA = grade("A 缓存", termA, 81.0)
        val cachedB = grade("B 缓存", termB, 96.0)
        cacheSnapshots[cacheKey(termA)] = snapshot(termA, cachedA, updatedAt = 111L)
        cacheSnapshots[cacheKey(termB)] = snapshot(termB, cachedB, updatedAt = 222L)
        val oldGateA = CompletableDeferred<String>()
        fetchGates[fetchKey(termA)] = oldGateA
        val fetchGateB = CompletableDeferred<String>()
        fetchGates[fetchKey(termB)] = fetchGateB
        val viewModel = newVm()
        runCurrent()

        viewModel.selectSemester(termA)
        runCurrent()
        assertEquals(termA, viewModel.state.value.selected)
        assertEquals(listOf(cachedA), viewModel.state.value.grades)
        assertTrue(viewModel.state.value.loading)
        assertEquals(listOf(fetchKey(termA)), fetchCalls)

        // 新选中 B：立即清掉 A 标题下的数据并取消 A 的网络任务。
        viewModel.selectSemester(termB)
        assertTrue(viewModel.state.value.grades.isEmpty())
        assertTrue(viewModel.state.value.loading)
        runCurrent()
        assertEquals(listOf(cachedB), viewModel.state.value.grades)
        assertTrue(viewModel.state.value.loading)
        assertEquals(listOf(fetchKey(termA), fetchKey(termB)), fetchCalls)

        // A 的旧网络响应（含 A 的成绩 JSON）迟到，不能覆盖已选中的 B 及其缓存。
        oldGateA.complete(rowsJson(grade("A 迟到网络成绩", termA, 60.0)))
        runCurrent()
        val current = viewModel.state.value
        assertEquals(termB, current.selected)
        assertEquals(listOf(cachedB), current.grades)
        assertEquals(ZfGradeParser.stats(listOf(cachedB)), current.stats)
        assertEquals(222L, current.updatedAtMillis)
        assertTrue(current.loading)
        assertEquals(listOf(fetchKey(termA), fetchKey(termB)), fetchCalls)

        viewModel.viewModelScope.cancel()
        vm = null
    }

    private fun rowsJson(vararg grades: ZfGrade): String = buildString {
        append("""{"rows":[""")
        grades.forEachIndexed { index, grade ->
            if (index > 0) append(',')
            append(
                """{"kcmc":"${grade.name}","kch":"${grade.code}","bfzcj":"${grade.score}","jd":"4.0","xf":"3","ksxzmc":"正常考试","xnm":"${grade.xnm}","xqm":"${grade.xqm}"}""",
            )
        }
        append("]}")
    }

    private companion object {
        const val EMPTY_ROWS = """{"rows":[]}"""
    }
}
