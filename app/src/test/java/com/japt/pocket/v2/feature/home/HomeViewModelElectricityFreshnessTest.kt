package com.japt.pocket.v2.feature.home

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.electricity.ElectricitySnapshot
import com.japt.pocket.v2.data.electricity.WanxiaoConfig
import com.japt.pocket.v2.data.portal.PortalOverviewSnapshot
import com.japt.pocket.v2.data.portal.PortalRepository
import com.japt.pocket.v2.data.prefs.HomeLayoutEditCoordinator
import com.japt.pocket.v2.data.prefs.NetworkStatusChecker
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardSnapshot
import com.japt.pocket.v2.data.zf.ZfCalendarInfo
import com.japt.pocket.v2.data.zf.ZfStudentProfile
import com.japt.pocket.v2.data.zf.ZfSyncCoordinator
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.TimeTable
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelElectricityFreshnessTest {

    private val dispatcher = StandardTestDispatcher()
    private var viewModel: HomeViewModel? = null
    private lateinit var electricityFlow: MutableStateFlow<ElectricitySnapshot?>
    private lateinit var electricityRepository: ElectricityRepository
    private lateinit var portalRepository: PortalRepository
    private lateinit var wanxiaoCardRepository: WanxiaoCardRepository
    private var electricityRefreshCount = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        viewModel?.viewModelScope?.cancel()
        viewModel = null
        Dispatchers.resetMain()
    }

    @Test
    fun ensureLoadedRefreshesElectricityOnlySourceAfterMaxAge() = runTest(dispatcher) {
        val now = System.currentTimeMillis()
        val vm = createAndSettle(electricitySnapshot(updatedAtMillis = now))
        try {
            // 首次加载照常刷新并记录自动刷新时间。
            vm.ensureLoaded(maxAgeMs = MAX_AGE_MS)
            runCurrent()
            assertEquals(1, electricityRefreshCount)

            // 模拟缓存已超过最大新鲜度；未登录 CAS/完美校园时也必须由电费快照触发自动刷新。
            electricityFlow.value = electricitySnapshot(updatedAtMillis = now - MAX_AGE_MS - 60_000L)
            runCurrent()
            vm.ensureLoaded(maxAgeMs = MAX_AGE_MS)
            runCurrent()

            assertEquals(2, electricityRefreshCount)
            coVerify(exactly = 2) { electricityRepository.refresh() }
            coVerify(exactly = 0) { portalRepository.refreshOverview() }
            coVerify(exactly = 0) { wanxiaoCardRepository.refreshCard() }
        } finally {
            // 视图模型自带常驻时钟，测试结束前取消其 scope，避免 runTest 等待无限 delay。
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun ensureLoadedTreatsElectricityWithoutTimestampAsStale() = runTest(dispatcher) {
        val vm = createAndSettle(electricitySnapshot(updatedAtMillis = 0L))
        try {
            vm.ensureLoaded(maxAgeMs = MAX_AGE_MS)
            runCurrent()
            assertEquals(1, electricityRefreshCount)

            // 旧缓存缺少抓取时间，不能当作“刚刚更新过”；再次进入首页仍应刷新。
            vm.ensureLoaded(maxAgeMs = MAX_AGE_MS)
            runCurrent()

            assertEquals(2, electricityRefreshCount)
            coVerify(exactly = 2) { electricityRepository.refresh() }
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun ensureLoadedKeepsFirstLoadAndSkipsFreshElectricityOnlySource() = runTest(dispatcher) {
        val vm = createAndSettle(electricitySnapshot(updatedAtMillis = System.currentTimeMillis()))
        try {
            // 首次进入仍执行一次加载。
            vm.ensureLoaded(maxAgeMs = MAX_AGE_MS)
            runCurrent()
            assertEquals(1, electricityRefreshCount)

            // 时间戳仍在最大新鲜度内，离开后马上返回不重复刷新。
            vm.ensureLoaded(maxAgeMs = MAX_AGE_MS)
            runCurrent()
            assertEquals(1, electricityRefreshCount)
            coVerify(exactly = 1) { electricityRepository.refresh() }
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    private fun electricitySnapshot(updatedAtMillis: Long) = ElectricitySnapshot(
        config = WanxiaoConfig(schoolCode = "10001", roomVerify = "room-101"),
        updatedAtMillis = updatedAtMillis,
    )

    private fun TestScope.createAndSettle(snapshot: ElectricitySnapshot): HomeViewModel {
        electricityFlow = MutableStateFlow<ElectricitySnapshot?>(snapshot)
        electricityRefreshCount = 0

        val authSession = mockk<AuthSessionController>(relaxed = true).also { auth ->
            every { auth.accountInfo } returns MutableStateFlow(AuthAccountInfo(initialized = true))
            every { auth.connectedKinds } returns MutableStateFlow<Set<AuthKind>>(emptySet())
            every { auth.casSessionVersion } returns MutableStateFlow(0L)
            every { auth.casAccountEpoch } returns MutableStateFlow(0L)
            every { auth.zfSessionVersion } returns MutableStateFlow(0L)
            every { auth.zfAccountEpoch } returns MutableStateFlow(0L)
            every { auth.currentCasAccountEpoch() } returns 0L
            every { auth.isConnected(any()) } returns false
        }
        portalRepository = mockk<PortalRepository>(relaxed = true).also { portal ->
            every { portal.observeOverview() } returns MutableStateFlow<CachedSnapshot<PortalOverviewSnapshot>?>(null)
            coEvery { portal.refreshOverview() } throws AssertionError("仅电费来源不应刷新门户")
        }
        val scheduleRepository = mockk<ScheduleRepository>(relaxed = true).also { schedule ->
            every { schedule.activeSemester } returns MutableStateFlow<Semester?>(null)
            every { schedule.activeCourses } returns MutableStateFlow<List<Course>>(emptyList())
            every { schedule.timeTables } returns MutableStateFlow<List<TimeTable>>(emptyList())
            coEvery { schedule.ensureBootstrap(any()) } returns mockk<Semester>(relaxed = true)
        }
        val zfSyncCoordinator = mockk<ZfSyncCoordinator>(relaxed = true).also { zf ->
            every { zf.observeProfile() } returns MutableStateFlow<CachedSnapshot<ZfStudentProfile>?>(null)
            every { zf.observeCalendar() } returns MutableStateFlow<CachedSnapshot<ZfCalendarInfo>?>(null)
        }
        wanxiaoCardRepository = mockk<WanxiaoCardRepository>(relaxed = true).also { card ->
            every { card.observeSnapshot() } returns MutableStateFlow<CachedSnapshot<WanxiaoCardSnapshot>?>(null)
            every { card.sessionConnected } returns MutableStateFlow(false)
            every { card.hasLoginSession() } returns false
            coEvery { card.refreshCard() } throws AssertionError("未登录完美校园不应刷新校园卡")
        }
        val countdownRepository = mockk<CountdownRepository>(relaxed = true).also { countdown ->
            every { countdown.observeAll() } returns MutableStateFlow<List<CampusCountdown>>(emptyList())
        }
        electricityRepository = mockk<ElectricityRepository>(relaxed = true).also { electricity ->
            every { electricity.observeSnapshot() } returns electricityFlow
            coEvery { electricity.refresh() } coAnswers {
                electricityRefreshCount += 1
                electricityFlow.value ?: snapshot
            }
        }
        val uiPrefsStore = mockk<UiPrefsStore>(relaxed = true).also { prefs ->
            every { prefs.flow } returns MutableStateFlow(UiPrefs())
        }
        val networkStatusChecker = mockk<NetworkStatusChecker>(relaxed = true).also { net ->
            every { net.isOnline() } returns true
            every { net.isWifiConnected() } returns true
            every { net.shouldAllowAutoRefresh(any(), any()) } returns true
        }

        val vm = HomeViewModel(
            authSession = authSession,
            portalRepository = portalRepository,
            scheduleRepository = scheduleRepository,
            zfSyncCoordinator = zfSyncCoordinator,
            wanxiaoCardRepository = wanxiaoCardRepository,
            countdownRepository = countdownRepository,
            electricityRepository = electricityRepository,
            uiPrefsStore = uiPrefsStore,
            homeLayoutEditCoordinator = HomeLayoutEditCoordinator(),
            networkStatusChecker = networkStatusChecker,
        )
        viewModel = vm
        backgroundScope.launch { vm.state.collect {} }
        repeat(200) {
            runCurrent()
            if (vm.state.value.electricity?.config?.isConfigured == true) return vm
            Thread.sleep(10L)
        }
        assertTrue("首页状态未汇总电费快照", false)
        return vm
    }

    private companion object {
        const val MAX_AGE_MS = 5 * 60_000L
    }
}
