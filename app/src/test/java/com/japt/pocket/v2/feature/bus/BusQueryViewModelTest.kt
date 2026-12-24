package com.japt.pocket.v2.feature.bus

import androidx.lifecycle.SavedStateHandle
import com.japt.pocket.v2.domain.traffic.BusCity
import com.japt.pocket.v2.domain.traffic.BusLine
import com.japt.pocket.v2.domain.traffic.BusNeighbourhood
import com.japt.pocket.v2.domain.traffic.BusPlaceSearch
import com.japt.pocket.v2.domain.traffic.BusQueryGateway
import com.japt.pocket.v2.domain.traffic.BusStation
import com.japt.pocket.v2.domain.traffic.BusStop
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BusQueryViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun init_prefersSavedCityAndLoadsItsLines() = runTest(dispatcher) {
        val fake = FakeBusDataSource()
        val vm = BusQueryViewModel(SavedStateHandle(mapOf("bus_city_id" to "027")), fake)
        advanceUntilIdle()

        assertEquals("027", vm.state.value.city?.id)
        assertEquals(listOf("027"), fake.loadedCityIds)
        assertEquals("北京1路", vm.state.value.lines.single().name)
    }

    @Test
    fun switchingCityCancelsOldLinesAndLateStopsCannotReplaceSelectedLine() = runTest(dispatcher) {
        val fake = FakeBusDataSource()
        val oldGate = CompletableDeferred<List<BusStop>>()
        fake.onStops = { line -> if (line == "old") oldGate.await() else listOf(BusStop(1, "新线路首站")) }
        val vm = BusQueryViewModel(SavedStateHandle(), fake)
        advanceUntilIdle()

        vm.selectLine(BusLine("old", "旧线", "A", "B"))
        advanceUntilIdle()
        vm.selectLine(BusLine("new", "新线", "C", "D"))
        advanceUntilIdle()
        assertEquals("新线路首站", vm.state.value.stops.single().name)

        vm.selectCity(BusCity("027", "北京"))
        advanceUntilIdle()
        assertEquals("027", vm.state.value.city?.id)
        assertTrue(vm.state.value.selectedLine == null)
        assertFalse(vm.state.value.stopsLoading)

        oldGate.complete(listOf(BusStop(1, "过期站点")))
        advanceUntilIdle()
        assertTrue(vm.state.value.stops.isEmpty())
    }

    @Test
    fun queryLoadsOfficialStationsAndLinesThenOpensStationLines() = runTest(dispatcher) {
        val fake = FakeBusDataSource()
        val vm = BusQueryViewModel(SavedStateHandle(), fake)
        advanceUntilIdle()

        vm.setQuery("人民广场")
        advanceUntilIdle()
        assertEquals(listOf("258" to "人民广场"), fake.searchedQueries)
        val station = vm.state.value.stations.single()
        assertEquals("人民广场", station.name)
        assertEquals("1路", vm.state.value.remoteLines.single().name)
        assertFalse(vm.state.value.stationSearchLoading)

        vm.selectStation(station)
        advanceUntilIdle()
        assertEquals("0796-103", fake.loadedStationIds.single().second)
        assertEquals(BusLine("796142183982", "1路", "市公交总站", "吉安西站"), vm.state.value.stationLines.single())
        assertFalse(vm.state.value.stationLinesLoading)

        vm.closeStation()
        assertNull(vm.state.value.selectedStation)
        assertTrue(vm.state.value.stationLines.isEmpty())
    }

    @Test
    fun clearingQueryDropsRemoteResultsAndCancelsPendingSearch() = runTest(dispatcher) {
        val fake = FakeBusDataSource()
        val vm = BusQueryViewModel(SavedStateHandle(), fake)
        advanceUntilIdle()

        vm.setQuery("火车站")
        vm.setQuery("")
        advanceUntilIdle()
        assertTrue(fake.searchedQueries.isEmpty())
        assertTrue(vm.state.value.stations.isEmpty())
        assertTrue(vm.state.value.remoteLines.isEmpty())
        assertFalse(vm.state.value.stationSearchLoading)
    }

    @Test
    fun switchingCityClearsStationSheetAndIgnoresLateStationLines() = runTest(dispatcher) {
        val fake = FakeBusDataSource()
        val station = BusStation("0796-103", "人民广场", 27.115986, 114.979466)
        val oldGate = CompletableDeferred<List<BusLine>>()
        fake.onStationLines = { _, _ -> oldGate.await() }
        val vm = BusQueryViewModel(SavedStateHandle(), fake)
        advanceUntilIdle()

        vm.selectStation(station)
        advanceUntilIdle()
        vm.selectCity(BusCity("027", "北京"))
        advanceUntilIdle()
        oldGate.complete(listOf(BusLine("stale", "旧城市线路", "A", "B")))
        advanceUntilIdle()

        assertEquals("027", vm.state.value.city?.id)
        assertNull(vm.state.value.selectedStation)
        assertTrue(vm.state.value.stationLines.isEmpty())
        assertFalse(vm.state.value.stationLinesLoading)
    }

    @Test
    fun defaultNearbyOnlyUsesCampusAnchorForJian() = runTest(dispatcher) {
        val fake = FakeBusDataSource()
        val vm = BusQueryViewModel(SavedStateHandle(mapOf("bus_city_id" to "027")), fake)
        advanceUntilIdle()

        vm.loadNearbyDefault()
        advanceUntilIdle()
        assertTrue(fake.nearbyRequests.isEmpty())

        vm.selectCity(BusCity("258", "吉安"))
        advanceUntilIdle()
        vm.loadNearbyDefault()
        advanceUntilIdle()
        assertEquals(listOf(NearbyRequest("258", 27.115986, 114.979466)), fake.nearbyRequests)
    }

    @Test
    fun lateNearbyFromPreviousCityCannotOverwriteNewCityState() = runTest(dispatcher) {
        val fake = FakeBusDataSource()
        val oldGate = CompletableDeferred<List<BusNeighbourhood>>()
        fake.onNearby = { _, _, _ -> oldGate.await() }
        val vm = BusQueryViewModel(SavedStateHandle(), fake)
        advanceUntilIdle()

        vm.loadNearbyDefault()
        advanceUntilIdle()
        vm.selectCity(BusCity("027", "北京"))
        advanceUntilIdle()
        oldGate.complete(listOf(BusNeighbourhood(BusStation("stale", "旧城附近站点"))))
        advanceUntilIdle()

        assertEquals("027", vm.state.value.city?.id)
        assertTrue(vm.state.value.nearby.isEmpty())
        assertFalse(vm.state.value.nearbyLoading)
        assertNull(vm.state.value.nearbyError)
    }

    @Test
    fun lateStationLinesForPreviousStationCannotReplaceCurrentSheet() = runTest(dispatcher) {
        val fake = FakeBusDataSource()
        val oldGate = CompletableDeferred<List<BusLine>>()
        val oldStation = BusStation("A", "旧站")
        val newStation = BusStation("B", "新站")
        fake.onStationLines = { _, station ->
            if (station.id == oldStation.id) oldGate.await()
            else listOf(BusLine("B-LINE", "新站线路", "C", "D"))
        }
        val vm = BusQueryViewModel(SavedStateHandle(), fake)
        advanceUntilIdle()

        vm.selectStation(oldStation)
        advanceUntilIdle()
        vm.selectStation(newStation)
        advanceUntilIdle()
        oldGate.complete(listOf(BusLine("OLD-LINE", "旧站线路", "A", "B")))
        advanceUntilIdle()

        assertEquals(newStation, vm.state.value.selectedStation)
        assertEquals(listOf("B-LINE"), vm.state.value.stationLines.map { it.id })
        assertFalse(vm.state.value.stationLinesLoading)
    }

private class FakeBusDataSource : BusQueryGateway {
        var onStops: suspend (String) -> List<BusStop> = { listOf(BusStop(1, "默认站点")) }
        var onStationLines: suspend (String, BusStation) -> List<BusLine> = { _, _ ->
            listOf(BusLine("796142183982", "1路", "市公交总站", "吉安西站"))
        }
        var onNearby: suspend (String, Double, Double) -> List<BusNeighbourhood> = { _, _, _ -> emptyList() }
        val loadedCityIds = mutableListOf<String>()
        val searchedQueries = mutableListOf<Pair<String, String>>()
        val loadedStationIds = mutableListOf<Pair<String, String>>()
        val nearbyRequests = mutableListOf<NearbyRequest>()
        override suspend fun loadCities() = listOf(BusCity("258", "吉安"), BusCity("027", "北京"))
        override suspend fun loadLines(cityId: String): List<BusLine> {
            loadedCityIds += cityId
            return listOf(BusLine("$cityId-line", "${if (cityId == "027") "北京" else "吉安"}1路", "起点", "终点"))
        }
        override suspend fun loadStops(cityId: String, lineId: String) = onStops(lineId)
        override suspend fun searchPlaces(cityId: String, query: String): BusPlaceSearch {
            searchedQueries += cityId to query
            return BusPlaceSearch(
                stations = listOf(BusStation("0796-103", "人民广场", 27.115986, 114.979466)),
                lines = listOf(BusLine("796142183982", "1路", "市公交总站", "吉安西站")),
            )
        }
        override suspend fun loadStationLines(cityId: String, station: BusStation): List<BusLine> {
            loadedStationIds += cityId to station.id
            return onStationLines(cityId, station)
        }
        override suspend fun loadNearby(cityId: String, lat: Double, lng: Double): List<BusNeighbourhood> {
            nearbyRequests += NearbyRequest(cityId, lat, lng)
            return onNearby(cityId, lat, lng)
        }
    }
}

private data class NearbyRequest(val cityId: String, val lat: Double, val lng: Double)
