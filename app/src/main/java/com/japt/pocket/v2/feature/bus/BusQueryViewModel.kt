package com.japt.pocket.v2.feature.bus

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.domain.traffic.BusCity
import com.japt.pocket.v2.domain.traffic.BusCoordinates
import com.japt.pocket.v2.domain.traffic.BusLine
import com.japt.pocket.v2.domain.traffic.BusLineDetail
import com.japt.pocket.v2.domain.traffic.BusLocationSource
import com.japt.pocket.v2.domain.traffic.BusNeighbourhood
import com.japt.pocket.v2.domain.traffic.BusQueryException
import com.japt.pocket.v2.domain.traffic.BusQueryGateway
import com.japt.pocket.v2.domain.traffic.BusStation
import com.japt.pocket.v2.domain.traffic.BusStationBoard
import com.japt.pocket.v2.domain.traffic.BusStop
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BusQueryUiState(
    val cities: List<BusCity> = emptyList(),
    val city: BusCity? = null,
    val citiesLoading: Boolean = true,
    val citiesError: String? = null,
    val lines: List<BusLine> = emptyList(),
    val linesLoading: Boolean = false,
    val linesError: String? = null,
    val query: String = "",
    val stations: List<BusStation> = emptyList(),
    val remoteLines: List<BusLine> = emptyList(),
    val stationSearchLoading: Boolean = false,
    val stationSearchError: String? = null,
    val selectedLine: BusLine? = null,
    val stops: List<BusStop> = emptyList(),
    val stopsLoading: Boolean = false,
    val stopsError: String? = null,
    val selectedStation: BusStation? = null,
    val stationLines: List<BusLine> = emptyList(),
    val stationLinesLoading: Boolean = false,
    val stationLinesError: String? = null,
    val nearby: List<BusNeighbourhood> = emptyList(),
    val nearbyLoading: Boolean = false,
    val nearbyError: String? = null,
    val nearbyLabel: String = "附近站点",
    val usingMyLocation: Boolean = false,
    val locationError: String? = null,
    val lineDetail: BusLineDetail? = null,
    val lineDetailLoading: Boolean = false,
    val lineDetailError: String? = null,
    val stationBoard: BusStationBoard? = null,
    val stationBoardLoading: Boolean = false,
    val stationBoardError: String? = null,
)

@HiltViewModel
class BusQueryViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val repository: BusQueryGateway,
    private val locationSource: BusLocationSource? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(BusQueryUiState())
    val state: StateFlow<BusQueryUiState> = _state.asStateFlow()

    private var cityJob: Job? = null
    private var linesJob: Job? = null
    private var stopsJob: Job? = null
    private var searchJob: Job? = null
    private var stationLinesJob: Job? = null
    private var nearbyJob: Job? = null
    private var lineDetailJob: Job? = null
    private var stationBoardJob: Job? = null
    private var locationJob: Job? = null
    private var citySequence = 0L
    private var stopSequence = 0L
    private var searchSequence = 0L
    private var stationLineSequence = 0L
    private var nearbySequence = 0L
    private var locationSequence = 0L
    private var lineDetailSequence = 0L
    private var stationBoardSequence = 0L
    private var coordinates: BusCoordinates? = null
    private var locationLabel = ""
    private var nearbyLoaded = false

    init { loadCities() }

    fun loadCities() {
        if (cityJob?.isActive == true) return
        cityJob = viewModelScope.launch {
            _state.update { it.copy(citiesLoading = true, citiesError = null) }
            try {
                val cities = repository.loadCities()
                val savedId = savedStateHandle.get<String>(KEY_CITY)
                val selected = cities.firstOrNull { it.id == savedId }
                    ?: cities.firstOrNull { it.name == "吉安" }
                    ?: cities.firstOrNull()
                _state.update { it.copy(cities = cities, citiesLoading = false, citiesError = null) }
                if (selected != null) selectCity(selected)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BusQueryException) {
                _state.update { it.copy(citiesLoading = false, citiesError = e.message ?: "城市列表加载失败") }
            } catch (_: Exception) {
                _state.update { it.copy(citiesLoading = false, citiesError = "城市列表加载失败，请重试") }
            }
        }
    }

    fun selectCity(city: BusCity) {
        if (_state.value.city?.id == city.id && _state.value.lines.isNotEmpty()) return
        savedStateHandle[KEY_CITY] = city.id
        val sequence = ++citySequence
        linesJob?.cancel()
        stopsJob?.cancel()
        searchJob?.cancel()
        stationLinesJob?.cancel()
        nearbyJob?.cancel()
        locationJob?.cancel()
        lineDetailJob?.cancel()
        stationBoardJob?.cancel()
        stopSequence++
        searchSequence++
        stationLineSequence++
        nearbySequence++
        locationSequence++
        lineDetailSequence++
        stationBoardSequence++
        nearbyLoaded = false
        if (city.name == JIAN_CITY_NAME) {
            coordinates = BusCoordinates(DEFAULT_LAT, DEFAULT_LONG)
            locationLabel = CAMPUS_LABEL
        } else {
            coordinates = null
            locationLabel = UNLOCATED_LABEL
        }
        _state.update {
            it.copy(city = city, lines = emptyList(), linesLoading = true, linesError = null,
                stations = emptyList(), remoteLines = emptyList(), stationSearchLoading = false,
                stationSearchError = null, selectedLine = null, stops = emptyList(),
                stopsLoading = false, stopsError = null, selectedStation = null, stationLines = emptyList(),
                stationLinesLoading = false, stationLinesError = null,
                nearby = emptyList(), nearbyLoading = false, nearbyError = null,
                nearbyLabel = locationLabel, usingMyLocation = false, locationError = null,
                lineDetail = null, lineDetailLoading = false, lineDetailError = null,
                stationBoard = null, stationBoardLoading = false, stationBoardError = null)
        }
        linesJob = viewModelScope.launch {
            try {
                val lines = repository.loadLines(city.id)
                if (sequence != citySequence) return@launch
                _state.update { it.copy(lines = lines, linesLoading = false, linesError = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BusQueryException) {
                if (sequence == citySequence) _state.update {
                    it.copy(linesLoading = false, linesError = e.message ?: "线路加载失败")
                }
            } catch (_: Exception) {
                if (sequence == citySequence) _state.update {
                    it.copy(linesLoading = false, linesError = "线路加载失败，请重试")
                }
            }
        }
        if (_state.value.query.isNotBlank()) scheduleSearch(_state.value.query)
    }

    fun setQuery(query: String) {
        _state.update {
            it.copy(
                query = query, stations = emptyList(), remoteLines = emptyList(),
                stationSearchLoading = false, stationSearchError = null,
            )
        }
        scheduleSearch(query)
    }

    fun retrySearch() {
        scheduleSearch(_state.value.query)
    }

    private fun scheduleSearch(rawQuery: String) {
        val query = rawQuery.trim()
        val city = _state.value.city
        searchJob?.cancel()
        val sequence = ++searchSequence
        if (query.isEmpty() || city == null) {
            _state.update {
                it.copy(stations = emptyList(), remoteLines = emptyList(),
                    stationSearchLoading = false, stationSearchError = null)
            }
            return
        }
        _state.update { it.copy(stationSearchLoading = true, stationSearchError = null) }
        searchJob = viewModelScope.launch {
            delay(350)
            try {
                val found = repository.searchPlaces(city.id, query)
                if (sequence != searchSequence || _state.value.city?.id != city.id) return@launch
                _state.update {
                    it.copy(
                        stations = found.stations, remoteLines = found.lines,
                        stationSearchLoading = false, stationSearchError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BusQueryException) {
                if (sequence == searchSequence) _state.update {
                    it.copy(
                        stations = emptyList(), remoteLines = emptyList(), stationSearchLoading = false,
                        stationSearchError = e.message ?: "站点搜索失败",
                    )
                }
            } catch (_: Exception) {
                if (sequence == searchSequence) _state.update {
                    it.copy(
                        stations = emptyList(), remoteLines = emptyList(), stationSearchLoading = false,
                        stationSearchError = "站点搜索失败，请重试",
                    )
                }
            }
        }
    }

    fun selectStation(station: BusStation) {
        val city = _state.value.city ?: return
        val sequence = ++stationLineSequence
        stationLinesJob?.cancel()
        _state.update {
            it.copy(selectedStation = station, stationLines = emptyList(),
                stationLinesLoading = true, stationLinesError = null,
                stationBoard = null, stationBoardLoading = true, stationBoardError = null)
        }
        stationLinesJob = viewModelScope.launch {
            try {
                val lines = repository.loadStationLines(city.id, station)
                if (sequence == stationLineSequence && _state.value.city?.id == city.id) {
                    _state.update {
                        it.copy(stationLines = lines, stationLinesLoading = false, stationLinesError = null)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BusQueryException) {
                if (sequence == stationLineSequence && _state.value.city?.id == city.id) _state.update {
                    it.copy(stationLinesLoading = false, stationLinesError = e.message ?: "经过线路加载失败")
                }
            } catch (_: Exception) {
                if (sequence == stationLineSequence && _state.value.city?.id == city.id) _state.update {
                    it.copy(stationLinesLoading = false, stationLinesError = "经过线路加载失败，请重试")
                }
            }
        }
        loadStationBoard(city, station)
    }

    fun closeStation() {
        stationLineSequence++
        stationLinesJob?.cancel()
        stationBoardSequence++
        stationBoardJob?.cancel()
        _state.update {
            it.copy(selectedStation = null, stationLines = emptyList(),
                stationLinesLoading = false, stationLinesError = null,
                stationBoard = null, stationBoardLoading = false, stationBoardError = null)
        }
    }

    /** 首次进入自动查询校园附近的真实站点；不主动申请定位权限。 */
    fun loadNearbyDefault() {
        val city = _state.value.city ?: return
        if (nearbyLoaded || nearbyJob?.isActive == true) return
        val point = coordinates ?: return
        loadNearby(point, locationLabel, city.id)
    }

    fun refreshNearby() {
        val city = _state.value.city ?: return
        val point = coordinates ?: return
        loadNearby(point, locationLabel, city.id)
    }

    fun onLocationPermissionDenied() {
        _state.update { it.copy(locationError = "未授予定位权限，可继续搜索站点或查看线路") }
    }

    /** 用户主动点击“我的位置”且系统已授权后调用；只使用本次查询坐标，不写入磁盘。 */
    fun useMyLocation() {
        val source = locationSource ?: return
        if (!source.hasPermission()) {
            onLocationPermissionDenied()
            return
        }
        val city = _state.value.city ?: return
        // 定位请求也属于“当前城市”：切城或再次定位会使本次请求过期；
        // 即使系统定位提供方不响应取消，回包也不能改写新城市/新请求的状态。
        locationJob?.cancel()
        val sequence = ++locationSequence
        _state.update { it.copy(locationError = null) }
        locationJob = viewModelScope.launch {
            try {
                val point = source.currentLocation()
                if (sequence != locationSequence || _state.value.city?.id != city.id) return@launch
                if (point == null) {
                    _state.update { it.copy(locationError = LOCATION_UNAVAILABLE_MESSAGE) }
                    return@launch
                }
                coordinates = point
                locationLabel = "我的位置"
                _state.update { it.copy(usingMyLocation = true, locationError = null) }
                loadNearby(point, locationLabel, city.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (sequence == locationSequence && _state.value.city?.id == city.id) {
                    _state.update { it.copy(locationError = LOCATION_UNAVAILABLE_MESSAGE) }
                }
            }
        }
    }

    private fun loadNearby(point: BusCoordinates, label: String, expectedCityId: String) {
        val city = _state.value.city ?: return
        if (city.id != expectedCityId) return
        nearbyJob?.cancel()
        val sequence = ++nearbySequence
        _state.update {
            it.copy(nearbyLoading = true, nearbyError = null, nearbyLabel = label)
        }
        nearbyJob = viewModelScope.launch {
            try {
                val found = repository.loadNearby(expectedCityId, point.latitude, point.longitude)
                if (sequence != nearbySequence || _state.value.city?.id != expectedCityId) return@launch
                nearbyLoaded = true
                _state.update { it.copy(nearby = found, nearbyLoading = false, nearbyError = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BusQueryException) {
                if (sequence == nearbySequence && _state.value.city?.id == expectedCityId) _state.update {
                    it.copy(nearbyLoading = false, nearbyError = e.message ?: "附近站点加载失败")
                }
            } catch (_: Exception) {
                if (sequence == nearbySequence && _state.value.city?.id == expectedCityId) _state.update {
                    it.copy(nearbyLoading = false, nearbyError = "附近站点加载失败，请重试")
                }
            }
        }
    }

    private fun loadStationBoard(city: BusCity, station: BusStation) {
        stationBoardJob?.cancel()
        val sequence = ++stationBoardSequence
        stationBoardJob = viewModelScope.launch {
            try {
                val board = repository.loadStationBoard(city.id, station)
                if (sequence != stationBoardSequence || _state.value.city?.id != city.id ||
                    _state.value.selectedStation?.id != station.id) return@launch
                _state.update { it.copy(stationBoard = board, stationBoardLoading = false, stationBoardError = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BusQueryException) {
                if (sequence == stationBoardSequence && _state.value.city?.id == city.id &&
                    _state.value.selectedStation?.id == station.id) _state.update {
                    it.copy(stationBoardLoading = false, stationBoardError = e.message ?: "到站预告加载失败")
                }
            } catch (_: Exception) {
                if (sequence == stationBoardSequence && _state.value.city?.id == city.id &&
                    _state.value.selectedStation?.id == station.id) _state.update {
                    it.copy(stationBoardLoading = false, stationBoardError = "到站预告加载失败，请重试")
                }
            }
        }
    }

    fun loadLines() {
        _state.value.city?.let { city ->
            _state.update { it.copy(linesError = null, linesLoading = true) }
            linesJob?.cancel()
            val sequence = ++citySequence
            linesJob = viewModelScope.launch {
                try {
                    val lines = repository.loadLines(city.id)
                    if (sequence == citySequence) _state.update { it.copy(lines = lines, linesLoading = false) }
                } catch (e: CancellationException) { throw e }
                catch (e: BusQueryException) {
                    if (sequence == citySequence) _state.update { it.copy(linesLoading = false, linesError = e.message) }
                } catch (_: Exception) {
                    if (sequence == citySequence) _state.update { it.copy(linesLoading = false, linesError = "线路加载失败，请重试") }
                }
            }
        } ?: loadCities()
    }

    fun selectLine(line: BusLine) {
        val city = _state.value.city ?: return
        val sequence = ++stopSequence
        stopsJob?.cancel()
        lineDetailJob?.cancel()
        val detailSequence = ++lineDetailSequence
        _state.update { it.copy(selectedLine = line, stops = emptyList(), stopsLoading = true, stopsError = null,
            lineDetail = null, lineDetailLoading = true, lineDetailError = null) }
        stopsJob = viewModelScope.launch {
            try {
                val stops = repository.loadStops(city.id, line.id)
                if (sequence == stopSequence) _state.update { it.copy(stops = stops, stopsLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BusQueryException) {
                if (sequence == stopSequence) _state.update {
                    it.copy(stopsLoading = false, stopsError = e.message ?: "站点加载失败")
                }
            } catch (_: Exception) {
                if (sequence == stopSequence) _state.update { it.copy(stopsLoading = false, stopsError = "站点加载失败，请重试") }
            }
        }
        lineDetailJob = viewModelScope.launch {
            val point = coordinates ?: BusCoordinates(0.0, 0.0)
            try {
                val detail = repository.loadLineDetail(city.id, line, point.latitude, point.longitude)
                if (detailSequence != lineDetailSequence || _state.value.city?.id != city.id ||
                    _state.value.selectedLine?.identity != line.identity) return@launch
                val authoritativeStops = detail?.stops.orEmpty()
                _state.update {
                    it.copy(
                        lineDetail = detail,
                        lineDetailLoading = false,
                        lineDetailError = if (detail == null) "官方暂未返回该线路详情" else null,
                        stops = if (it.stops.isEmpty() && authoritativeStops.isNotEmpty()) authoritativeStops else it.stops,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BusQueryException) {
                if (detailSequence == lineDetailSequence && _state.value.city?.id == city.id &&
                    _state.value.selectedLine?.identity == line.identity) _state.update {
                    it.copy(lineDetailLoading = false, lineDetailError = e.message ?: "线路详情加载失败")
                }
            } catch (_: Exception) {
                if (detailSequence == lineDetailSequence && _state.value.city?.id == city.id &&
                    _state.value.selectedLine?.identity == line.identity) _state.update {
                    it.copy(lineDetailLoading = false, lineDetailError = "线路详情加载失败，请重试")
                }
            }
        }
    }

    fun closeLine() {
        stopSequence++
        stopsJob?.cancel()
        lineDetailSequence++
        lineDetailJob?.cancel()
        _state.update { it.copy(selectedLine = null, stops = emptyList(), stopsLoading = false, stopsError = null,
            lineDetail = null, lineDetailLoading = false, lineDetailError = null) }
    }

    companion object {
        private const val KEY_CITY = "bus_city_id"
        private const val JIAN_CITY_NAME = "吉安"
        private const val CAMPUS_LABEL = "校园附近"
        private const val UNLOCATED_LABEL = "尚未定位"
        private const val DEFAULT_LAT = 27.115986
        private const val DEFAULT_LONG = 114.979466
        private const val LOCATION_UNAVAILABLE_MESSAGE = "暂时无法获取当前位置，请确认系统定位已开启"
    }
}
