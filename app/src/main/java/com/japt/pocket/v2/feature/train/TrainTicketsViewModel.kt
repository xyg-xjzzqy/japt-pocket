package com.japt.pocket.v2.feature.train

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.time.TrafficTime
import com.japt.pocket.v2.domain.traffic.TrainQueryException
import com.japt.pocket.v2.domain.traffic.TrainQueryGateway
import com.japt.pocket.v2.domain.traffic.TrainStation
import com.japt.pocket.v2.domain.traffic.TrainTicket
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

enum class StationField { FROM, TO }

data class TrainTicketsUiState(
    val date: LocalDate = TrafficTime.today(),
    val today: LocalDate = TrafficTime.today(),
    val from: TrainStation? = null,
    val to: TrainStation? = null,
    val studentTicket: Boolean = false,
    val stations: List<TrainStation> = emptyList(),
    val stationsLoading: Boolean = true,
    val stationsError: String? = null,
    val searching: Boolean = false,
    val hasSearched: Boolean = false,
    val tickets: List<TrainTicket> = emptyList(),
    val error: String? = null,
    val updatedAtMillis: Long? = null,
)

/**
 * 12306 余票查询页状态机。
 *
 * - 出发日期、车站、学生票偏好保存在 SavedStateHandle 中，旋转屏幕或进程重建后仍保留选择。
 * - 首次查询成功后，再修改日期/站点/票种会自动重查；尚未查询时不发网络请求。
 * - 每次查询带递增序号，旧请求即使晚返回也不能覆盖新条件下的结果或错误。
 */
@HiltViewModel
class TrainTicketsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: TrainQueryGateway,
) : ViewModel() {

    internal var todayProvider: () -> LocalDate = { TrafficTime.today() }
    private var businessToday: LocalDate = todayProvider()
    private val saved = savedStateHandle
    private val restoredDate = saved.get<String>(KEY_DATE)
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    private var dateAutoRolloverEligible = restoredDate == null || restoredDate >= businessToday
    private val _state = MutableStateFlow(
        TrainTicketsUiState(
            date = restoredDate ?: businessToday,
            today = businessToday,
            studentTicket = saved.get<Boolean>(KEY_STUDENT) ?: false,
        ),
    )
    val state: StateFlow<TrainTicketsUiState> = _state.asStateFlow()

    private var searchSequence = 0L
    private var searchJob: Job? = null
    private var stationsJob: Job? = null

    init {
        loadStations()
    }

    fun loadStations() {
        if (stationsJob?.isActive == true) return
        stationsJob = viewModelScope.launch {
            _state.update { it.copy(stationsLoading = true, stationsError = null) }
            try {
                val stations = repository.loadStations()
                _state.update { current ->
                    val savedFrom = saved.get<String>(KEY_FROM)
                        ?.let { code -> stations.firstOrNull { it.telecode == code } }
                    val savedTo = saved.get<String>(KEY_TO)
                        ?.let { code -> stations.firstOrNull { it.telecode == code } }
                    current.copy(
                        stations = stations,
                        stationsLoading = false,
                        stationsError = null,
                        from = current.from ?: savedFrom,
                        to = current.to ?: savedTo,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                _state.update {
                    it.copy(
                        stationsLoading = false,
                        stationsError = "车站索引暂时无法读取，请重试",
                    )
                }
            }
        }
    }

    fun selectStation(field: StationField, station: TrainStation) {
        if (field == StationField.FROM && _state.value.from == station) return
        if (field == StationField.TO && _state.value.to == station) return
        onCriteriaChanged { current ->
            if (field == StationField.FROM) {
                saved[KEY_FROM] = station.telecode
                current.copy(from = station)
            } else {
                saved[KEY_TO] = station.telecode
                current.copy(to = station)
            }
        }
    }

    fun swapStations() {
        val current = _state.value
        val from = current.from
        val to = current.to
        if (from == null || to == null) return
        saved[KEY_FROM] = to.telecode
        saved[KEY_TO] = from.telecode
        onCriteriaChanged { it.copy(from = to, to = from) }
    }

    fun selectDate(date: LocalDate) {
        if (_state.value.date == date) return
        saved[KEY_DATE] = date.toString()
        dateAutoRolloverEligible = date >= businessToday
        onCriteriaChanged { it.copy(date = date) }
    }

    /** 页面恢复或跨过零点时校准业务日；已查询的过期结果立即清空并按今天重查。 */
    fun refreshBusinessDate() = syncBusinessDate(refreshAfter = true)

    private fun syncBusinessDate(refreshAfter: Boolean) {
        val today = todayProvider()
        businessToday = today
        val current = _state.value
        if (current.date >= today || !dateAutoRolloverEligible) {
            if (current.today != today) _state.update { it.copy(today = today) }
            return
        }
        val wasSearched = current.hasSearched
        val updated = current.copy(
            date = today,
            today = today,
            tickets = emptyList(),
            error = null,
            hasSearched = false,
            updatedAtMillis = null,
        )
        dateAutoRolloverEligible = true
        saved[KEY_DATE] = today.toString()
        _state.value = updated
        if (refreshAfter && wasSearched && updated.from != null && updated.to != null) {
            startSearch(updated)
        }
    }

    fun toggleStudentTicket() {
        val next = !_state.value.studentTicket
        saved[KEY_STUDENT] = next
        onCriteriaChanged { it.copy(studentTicket = next) }
    }

    /** 用户主动点击“查询余票”。条件不完整时给出提示，而不是发无效请求。 */
    fun search() {
        syncBusinessDate(refreshAfter = false)
        val current = _state.value
        if (current.stationsLoading) return
        val from = current.from
        val to = current.to
        if (from == null || to == null) {
            _state.update { it.copy(error = "请先选择出发站和到达站", hasSearched = false) }
            return
        }
        startSearch(current)
    }

    private fun onCriteriaChanged(transform: (TrainTicketsUiState) -> TrainTicketsUiState) {
        val shouldRequery = _state.value.hasSearched
        val transformed = transform(_state.value).copy(
            tickets = emptyList(),
            error = null,
            hasSearched = false,
            updatedAtMillis = null,
        )
        _state.value = transformed
        if (shouldRequery && transformed.from != null && transformed.to != null) {
            startSearch(transformed)
        }
    }

    private fun startSearch(current: TrainTicketsUiState) {
        val from = current.from ?: return
        val to = current.to ?: return
        val sequence = ++searchSequence
        searchJob?.cancel()
        val validationError = when {
            from.telecode == to.telecode -> "出发站和到达站不能相同"
            current.date < businessToday -> "请选择今天或之后的出发日期"
            else -> null
        }
        if (validationError != null) {
            _state.update {
                it.copy(
                    searching = false,
                    hasSearched = true,
                    tickets = emptyList(),
                    error = validationError,
                    updatedAtMillis = null,
                )
            }
            return
        }
        _state.update { it.copy(searching = true, hasSearched = true, error = null) }
        searchJob = viewModelScope.launch {
            try {
                val tickets = repository.search(
                    date = current.date,
                    fromStation = from,
                    toStation = to,
                    studentTicket = current.studentTicket,
                )
                if (sequence != searchSequence) return@launch
                _state.update {
                    it.copy(
                        searching = false,
                        tickets = tickets,
                        error = null,
                        updatedAtMillis = System.currentTimeMillis(),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TrainQueryException) {
                if (sequence != searchSequence) return@launch
                _state.update { it.copy(searching = false, error = e.userMessage) }
            } catch (_: Exception) {
                if (sequence != searchSequence) return@launch
                _state.update { it.copy(searching = false, error = "查询车票时遇到问题，请稍后重试") }
            }
        }
    }

    private companion object {
        const val KEY_DATE = "train_date"
        const val KEY_FROM = "train_from"
        const val KEY_TO = "train_to"
        const val KEY_STUDENT = "train_student"
    }
}
