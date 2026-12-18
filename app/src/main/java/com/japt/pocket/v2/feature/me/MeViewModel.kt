package com.japt.pocket.v2.feature.me

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardSnapshot
import com.japt.pocket.v2.data.zf.ZfCalendarInfo
import com.japt.pocket.v2.data.zf.ZfStudentProfile
import com.japt.pocket.v2.data.zf.ZfSyncCoordinator
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MeWanxiaoCardStatus(
    val connected: Boolean = false,
    val snapshot: WanxiaoCardSnapshot? = null,
    val phoneHint: String = "",
)

@HiltViewModel
class MeViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val wanxiaoCardRepository: WanxiaoCardRepository,
    zfSyncCoordinator: ZfSyncCoordinator,
) : ViewModel() {

    val accountInfo: StateFlow<AuthAccountInfo> = authSession.accountInfo

    val studentProfile: StateFlow<ZfStudentProfile?> = zfSyncCoordinator.observeProfile()
        .map { it?.value }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

    val officialCalendar: StateFlow<ZfCalendarInfo?> = zfSyncCoordinator.observeCalendar()
        .map { it?.value }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

    val wanxiaoCardStatus: StateFlow<MeWanxiaoCardStatus> = combine(
        wanxiaoCardRepository.sessionConnected,
        wanxiaoCardRepository.observeSnapshot(),
    ) { connected, cached ->
        MeWanxiaoCardStatus(
            connected = connected,
            snapshot = cached?.value,
            phoneHint = wanxiaoCardRepository.savedPhoneHint(),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MeWanxiaoCardStatus(
            connected = wanxiaoCardRepository.hasLoginSession(),
            phoneHint = wanxiaoCardRepository.savedPhoneHint(),
        ),
    )

    fun signOut(kind: AuthKind) {
        viewModelScope.launch { authSession.signOut(kind) }
    }

    fun signOutWanxiaoCard() {
        viewModelScope.launch { wanxiaoCardRepository.logout() }
    }
}
