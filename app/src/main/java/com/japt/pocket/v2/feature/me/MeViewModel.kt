package com.japt.pocket.v2.feature.me

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.me.MeProfileCustomization
import com.japt.pocket.v2.data.me.MeProfileStore
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardSnapshot
import com.japt.pocket.v2.data.zf.ZfCalendarInfo
import com.japt.pocket.v2.data.zf.ZfStudentProfile
import com.japt.pocket.v2.data.zf.ZfSyncCoordinator
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MeWanxiaoCardStatus(
    val connected: Boolean = false,
    val snapshot: WanxiaoCardSnapshot? = null,
    val phoneHint: String = "",
)

data class MeProfileEditorState(
    val isProcessing: Boolean = false,
    val feedback: String? = null,
    val isError: Boolean = false,
)

@HiltViewModel
class MeViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val wanxiaoCardRepository: WanxiaoCardRepository,
    zfSyncCoordinator: ZfSyncCoordinator,
    private val meProfileStore: MeProfileStore,
) : ViewModel() {

    val accountInfo: StateFlow<AuthAccountInfo> = authSession.accountInfo

    val profileCustomization: StateFlow<MeProfileCustomization> = meProfileStore.customization
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = MeProfileCustomization(),
        )

    private val _editorState = MutableStateFlow(MeProfileEditorState())
    val editorState: StateFlow<MeProfileEditorState> = _editorState.asStateFlow()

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

    fun clearEditorFeedback() {
        _editorState.update { it.copy(feedback = null, isError = false) }
    }

    fun saveSignature(raw: String) {
        runProfileEdit(successMessage = "个性签名已保存") {
            meProfileStore.setSignature(raw)
        }
    }

    fun updateAvatar(uri: Uri) {
        runProfileEdit(successMessage = "头像已更新") {
            meProfileStore.setAvatar(uri)
        }
    }

    fun resetAvatar() {
        runProfileEdit(successMessage = "已恢复默认头像") {
            meProfileStore.resetAvatar()
        }
    }

    fun updateCover(uri: Uri) {
        runProfileEdit(successMessage = "顶部背景已更新") {
            meProfileStore.setCover(uri)
        }
    }

    fun resetCover() {
        runProfileEdit(successMessage = "已恢复默认背景") {
            meProfileStore.resetCover()
        }
    }

    private fun runProfileEdit(successMessage: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            _editorState.value = MeProfileEditorState(isProcessing = true)
            try {
                block()
                _editorState.value = MeProfileEditorState(feedback = successMessage)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                _editorState.value = MeProfileEditorState(
                    feedback = "保存失败，请换一张图片或稍后重试",
                    isError = true,
                )
            }
        }
    }
}
