package com.japt.pocket.v2.feature.train

import androidx.lifecycle.SavedStateHandle
import com.japt.pocket.v2.core.time.TrafficTime
import com.japt.pocket.v2.domain.traffic.TrainQueryException
import com.japt.pocket.v2.domain.traffic.TrainQueryGateway
import com.japt.pocket.v2.domain.traffic.TrainSeat
import com.japt.pocket.v2.domain.traffic.TrainStation
import com.japt.pocket.v2.domain.traffic.TrainTicket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
import java.time.LocalDate
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@OptIn(ExperimentalCoroutinesApi::class)
class TrainTicketsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val today: LocalDate = TrafficTime.today()
    private val jian = TrainStation("吉安", "VAG", "jian", "ja")
    private val jianxi = TrainStation("吉安西", "JIG", "jianxi", "jax")
    private val beijing = TrainStation("北京", "BJP", "beijing", "bj")
    private val beijingSouth = TrainStation("北京南", "VNP", "beijingnan", "bjn")
    private val stations = listOf(jian, jianxi, beijing, beijingSouth)
    private var viewModel: TrainTicketsViewModel? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        viewModel = null
        Dispatchers.resetMain()
    }

    @Test
    fun init_loadsStationsAndRestoresSavedCriteria() = runTest(dispatcher) {
        val date = today.plusDays(3)
        val saved = SavedStateHandle(
            mapOf(
                "train_date" to date.toString(),
                "train_from" to "JIG",
                "train_to" to "VNP",
                "train_student" to true,
            ),
        )
        val fake = FakeDataSource(stations)
        val vm = createVm(saved, fake)

        advanceUntilIdle()

        val state = vm.state.value
        assertFalse(state.stationsLoading)
        assertNull(state.stationsError)
        assertEquals(stations, state.stations)
        assertEquals(date, state.date)
        assertEquals(jianxi, state.from)
        assertEquals(beijingSouth, state.to)
        assertTrue(state.studentTicket)
        assertEquals(1, fake.loadCalls)
        assertEquals(0, fake.searchCalls)
        assertFalse(state.hasSearched)
    }

    @Test
    fun search_validatesIncompleteSameStationAndPastDateWithoutNetwork() = runTest(dispatcher) {
        val fake = FakeDataSource(stations)
        val vm = createVm(SavedStateHandle(), fake)
        advanceUntilIdle()

        vm.search()
        assertEquals("请先选择出发站和到达站", vm.state.value.error)
        assertFalse(vm.state.value.hasSearched)

        vm.selectStation(StationField.FROM, jian)
        vm.selectStation(StationField.TO, jian)
        vm.search()
        assertEquals("出发站和到达站不能相同", vm.state.value.error)
        assertTrue(vm.state.value.hasSearched)

        vm.selectStation(StationField.TO, beijing)
        vm.selectDate(today.minusDays(1))
        vm.search()
        assertEquals("请选择今天或之后的出发日期", vm.state.value.error)
        assertTrue(vm.state.value.tickets.isEmpty())
        assertEquals(0, fake.searchCalls)
    }

    @Test
    fun successfulSearch_requeryOnCriteriaChange_showsLoadingAndThenNewResult() = runTest(dispatcher) {
        val fake = FakeDataSource(stations)
        val vm = createVm(
            SavedStateHandle(mapOf("train_date" to today.plusDays(1).toString())),
            fake,
        )
        advanceUntilIdle()
        vm.selectStation(StationField.FROM, jian)
        vm.selectStation(StationField.TO, beijing)
        vm.toggleStudentTicket()
        assertEquals(0, fake.searchCalls)

        fake.onSearch = { _, _, _, _ -> listOf(ticket("G1")) }
        vm.search()
        advanceUntilIdle()
        assertEquals(1, fake.searchCalls)
        assertEquals("G1", vm.state.value.tickets.single().trainCode)
        assertNotNull(vm.state.value.updatedAtMillis)
        assertTrue(fake.calls.single().student)

        val gate = CompletableDeferred<List<TrainTicket>>()
        fake.onSearch = { _, _, _, _ -> gate.await() }
        val nextDate = today.plusDays(2)
        vm.selectDate(nextDate)
        advanceUntilIdle()

        assertEquals(2, fake.searchCalls)
        assertTrue(vm.state.value.searching)
        assertTrue(vm.state.value.hasSearched)
        assertTrue(vm.state.value.tickets.isEmpty())
        assertNull(vm.state.value.updatedAtMillis)
        assertEquals(nextDate, fake.calls.last().date)

        gate.complete(listOf(ticket("G2")))
        advanceUntilIdle()
        assertFalse(vm.state.value.searching)
        assertEquals("G2", vm.state.value.tickets.single().trainCode)
        assertNotNull(vm.state.value.updatedAtMillis)
    }

    @Test
    fun lateResultFromCancelledRequest_cannotOverwriteNewerResult() = runTest(dispatcher) {
        val fake = FakeDataSource(stations)
        val vm = createVm(
            SavedStateHandle(
                mapOf(
                    "train_date" to today.plusDays(1).toString(),
                    "train_from" to "VAG",
                    "train_to" to "BJP",
                ),
            ),
            fake,
        )
        advanceUntilIdle()
        val gates = mutableListOf<Continuation<List<TrainTicket>>>()
        fake.onSearch = { _, _, _, _ ->
            suspendCoroutine { continuation -> gates += continuation }
        }

        vm.search()
        advanceUntilIdle()
        assertEquals(1, gates.size)

        vm.toggleStudentTicket()
        advanceUntilIdle()
        assertEquals(2, gates.size)
        assertTrue(fake.calls.last().student)

        gates[0].resume(listOf(ticket("OLD")))
        advanceUntilIdle()
        assertTrue(vm.state.value.searching)
        assertTrue(vm.state.value.tickets.isEmpty())
        assertNull(vm.state.value.error)

        gates[1].resume(listOf(ticket("NEW")))
        advanceUntilIdle()
        assertFalse(vm.state.value.searching)
        assertEquals("NEW", vm.state.value.tickets.single().trainCode)
    }

    @Test
    fun refreshFailure_keepsPreviousTicketsAndShowsUserMessage() = runTest(dispatcher) {
        val fake = FakeDataSource(stations)
        val vm = createVm(
            SavedStateHandle(
                mapOf(
                    "train_date" to today.plusDays(1).toString(),
                    "train_from" to "VAG",
                    "train_to" to "BJP",
                ),
            ),
            fake,
        )
        advanceUntilIdle()
        fake.onSearch = { _, _, _, _ -> listOf(ticket("G1")) }
        vm.search()
        advanceUntilIdle()
        val firstUpdatedAt = vm.state.value.updatedAtMillis

        fake.onSearch = { _, _, _, _ -> throw TrainQueryException("连接铁路12306失败：网络不可用") }
        vm.search()
        advanceUntilIdle()

        val state = vm.state.value
        assertFalse(state.searching)
        assertTrue(state.hasSearched)
        assertEquals("G1", state.tickets.single().trainCode)
        assertEquals("连接铁路12306失败：网络不可用", state.error)
        assertEquals(firstUpdatedAt, state.updatedAtMillis)
    }

    @Test
    fun unexpectedSearchFailure_isConvertedToFriendlyMessage() = runTest(dispatcher) {
        val fake = FakeDataSource(stations)
        val vm = createVm(
            SavedStateHandle(
                mapOf(
                    "train_date" to today.plusDays(1).toString(),
                    "train_from" to "VAG",
                    "train_to" to "BJP",
                ),
            ),
            fake,
        )
        advanceUntilIdle()
        fake.onSearch = { _, _, _, _ -> throw IllegalStateException("internal stack detail") }

        vm.search()
        advanceUntilIdle()

        assertEquals("查询车票时遇到问题，请稍后重试", vm.state.value.error)
        assertFalse(vm.state.value.error!!.contains("internal"))
        assertFalse(vm.state.value.searching)
    }

    @Test
    fun swapStations_swapsSavedCodesAndRequeriesOnlyAfterFirstSearch() = runTest(dispatcher) {
        val fake = FakeDataSource(stations)
        val saved = SavedStateHandle(
            mapOf(
                "train_date" to today.plusDays(1).toString(),
                "train_from" to "VAG",
                "train_to" to "BJP",
            ),
        )
        val vm = createVm(saved, fake)
        advanceUntilIdle()

        vm.swapStations()
        advanceUntilIdle()
        assertEquals("BJP", saved.get<String>("train_from"))
        assertEquals("VAG", saved.get<String>("train_to"))
        assertEquals(0, fake.searchCalls)

        fake.onSearch = { _, _, _, _ -> listOf(ticket("G1")) }
        vm.search()
        advanceUntilIdle()
        fake.onSearch = { _, _, _, _ -> listOf(ticket("G2")) }
        vm.swapStations()
        advanceUntilIdle()

        assertEquals(2, fake.searchCalls)
        assertEquals(jian, fake.calls.last().from)
        assertEquals(beijing, fake.calls.last().to)
        assertEquals("G2", vm.state.value.tickets.single().trainCode)
    }

    @Test
    fun stationLoadFailure_canBeRetried() = runTest(dispatcher) {
        val fake = FakeDataSource(stations, loadFailure = true)
        val vm = createVm(SavedStateHandle(), fake)
        advanceUntilIdle()

        assertFalse(vm.state.value.stationsLoading)
        assertEquals("车站索引暂时无法读取，请重试", vm.state.value.stationsError)
        assertTrue(vm.state.value.stations.isEmpty())

        fake.loadFailure = false
        vm.loadStations()
        advanceUntilIdle()

        assertNull(vm.state.value.stationsError)
        assertEquals(stations, vm.state.value.stations)
        assertEquals(2, fake.loadCalls)
    }

    @Test
    fun midnightRefresh_rollsUnsearchedTodayButPreservesFutureDate() = runTest(dispatcher) {
        val fake = FakeDataSource(stations)
        val saved = SavedStateHandle()
        val vm = createVm(saved, fake)
        advanceUntilIdle()
        assertEquals(today, vm.state.value.date)

        vm.todayProvider = { today.plusDays(1) }
        vm.refreshBusinessDate()

        assertEquals(today.plusDays(1), vm.state.value.date)
        assertEquals(today.plusDays(1), vm.state.value.today)
        assertEquals(today.plusDays(1).toString(), saved.get<String>("train_date"))
        assertEquals(0, fake.searchCalls)

        val future = today.plusDays(4)
        vm.selectDate(future)
        vm.todayProvider = { today.plusDays(2) }
        vm.refreshBusinessDate()

        assertEquals(future, vm.state.value.date)
        assertEquals(today.plusDays(2), vm.state.value.today)
        assertEquals(future.toString(), saved.get<String>("train_date"))
        assertEquals(0, fake.searchCalls)
    }

    @Test
    fun midnightRefresh_requeriesStaleTodayAndPreservesFutureResults() = runTest(dispatcher) {
        val fake = FakeDataSource(stations)
        fake.onSearch = { date, _, _, _ -> listOf(ticket(if (date == today) "G1" else "G2")) }
        val vm = createVm(SavedStateHandle(), fake)
        advanceUntilIdle()
        vm.selectStation(StationField.FROM, jian)
        vm.selectStation(StationField.TO, beijing)
        vm.search()
        advanceUntilIdle()
        assertEquals("G1", vm.state.value.tickets.single().trainCode)

        vm.todayProvider = { today.plusDays(1) }
        vm.refreshBusinessDate()
        advanceUntilIdle()

        assertEquals(today.plusDays(1), vm.state.value.date)
        assertEquals(today.plusDays(1), fake.calls.last().date)
        assertEquals(2, fake.searchCalls)
        assertEquals("G2", vm.state.value.tickets.single().trainCode)
        assertTrue(vm.state.value.hasSearched)

        vm.selectDate(today.plusDays(3))
        advanceUntilIdle()
        val callsBeforeMidnight = fake.searchCalls
        vm.todayProvider = { today.plusDays(2) }
        vm.refreshBusinessDate()
        advanceUntilIdle()

        assertEquals(today.plusDays(3), vm.state.value.date)
        assertEquals(today.plusDays(2), vm.state.value.today)
        assertEquals("G2", vm.state.value.tickets.single().trainCode)
        assertTrue(vm.state.value.hasSearched)
        assertEquals(callsBeforeMidnight, fake.searchCalls)
    }

    @Test
    fun restoredOrExplicitPastDate_remainsInvalidInsteadOfSilentlyMovingToToday() = runTest(dispatcher) {
        val fake = FakeDataSource(stations)
        val saved = SavedStateHandle(
            mapOf(
                "train_date" to today.minusDays(1).toString(),
                "train_from" to "VAG",
                "train_to" to "BJP",
            ),
        )
        val vm = createVm(saved, fake)
        advanceUntilIdle()

        vm.refreshBusinessDate()
        assertEquals(today.minusDays(1), vm.state.value.date)
        vm.search()
        assertEquals("请选择今天或之后的出发日期", vm.state.value.error)
        assertEquals(0, fake.searchCalls)
    }

    private fun createVm(
        saved: SavedStateHandle,
        fake: FakeDataSource,
    ): TrainTicketsViewModel = TrainTicketsViewModel(saved, fake).also {
        viewModel = it
        it.todayProvider = { today }
        it.refreshBusinessDate()
    }

    private fun ticket(code: String): TrainTicket = TrainTicket(
        trainCode = code,
        trainNo = "train-$code",
        fromStation = "吉安",
        toStation = "北京",
        startStation = "吉安",
        endStation = "北京",
        departTime = "08:00",
        arriveTime = "12:00",
        duration = "04:00",
        arriveDayOffset = 0,
        bookable = true,
        purchaseHint = "预订",
        seats = listOf(TrainSeat("二等座", "有")),
    )

    private data class SearchCall(
        val date: LocalDate,
        val from: TrainStation,
        val to: TrainStation,
        val student: Boolean,
    )

    private class FakeDataSource(
        private val stations: List<TrainStation>,
        var loadFailure: Boolean = false,
) : TrainQueryGateway {
        var loadCalls = 0
        val calls = mutableListOf<SearchCall>()
        val searchCalls: Int get() = calls.size
        var onSearch: suspend (LocalDate, TrainStation, TrainStation, Boolean) -> List<TrainTicket> =
            { _, _, _, _ -> emptyList() }

        override suspend fun loadStations(): List<TrainStation> {
            loadCalls++
            if (loadFailure) throw IOException("station asset failure")
            return stations
        }

        override suspend fun search(
            date: LocalDate,
            fromStation: TrainStation,
            toStation: TrainStation,
            studentTicket: Boolean,
        ): List<TrainTicket> {
            calls += SearchCall(date, fromStation, toStation, studentTicket)
            return onSearch(date, fromStation, toStation, studentTicket)
        }
    }
}
