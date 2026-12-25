package com.japt.pocket.v2.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.domain.chat.ChatGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ChatProfileUiState(
    val loading: Boolean = true,
    val userId: String = "",
    val nickname: String = "",
    val nicknameDraft: String = "",
    val avatar: String = "",
    val savingNickname: Boolean = false,
    val savingAvatar: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
) {
    val busy: Boolean get() = savingNickname || savingAvatar
}

@HiltViewModel
class ChatProfileViewModel @Inject constructor(
    private val repository: ChatGateway,
) : ViewModel() {

    private val _state = MutableStateFlow(ChatProfileUiState())
    val state: StateFlow<ChatProfileUiState> = _state.asStateFlow()

    init {
        loadProfile()
    }

    private fun loadProfile() {
        val session = repository.currentSession()
        if (session == null) {
            _state.update {
                it.copy(loading = false, error = "聊天会话已失效，请返回设置重新进入聊天室")
            }
            return
        }
        _state.update {
            it.copy(
                loading = true,
                userId = session.userId,
                nickname = session.nickname,
                nicknameDraft = session.nickname,
                error = null,
            )
        }
        viewModelScope.launch {
            try {
                val user = repository.listUsers(setOf(session.userId), session.token)
                    .firstOrNull { it.id == session.userId }
                if (repository.currentSession()?.token != session.token) return@launch
                if (user != null) {
                    _state.update {
                        val draftChanged = it.nicknameDraft != it.nickname
                        it.copy(
                            loading = false,
                            nickname = user.nickname,
                            nicknameDraft = if (draftChanged) it.nicknameDraft else user.nickname,
                            avatar = user.avatar,
                            error = null,
                        )
                    }
                } else {
                    _state.update { it.copy(loading = false) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (repository.currentSession()?.token != session.token) return@launch
                _state.update {
                    it.copy(
                        loading = false,
                        error = e.message ?: "加载聊天资料失败，请稍后重试",
                    )
                }
            }
        }
    }

    fun updateNicknameDraft(value: String) {
        if (_state.value.busy) return
        if (value.codePointCount(0, value.length) > PROFILE_NICKNAME_INPUT_LIMIT) return
        _state.update { it.copy(nicknameDraft = value, error = null, notice = null) }
    }

    fun saveNickname() {
        val current = _state.value
        if (current.busy) return
        val nickname = current.nicknameDraft.trim()
        val validation = chatNicknameError(nickname)
        if (validation != null) {
            _state.update { it.copy(error = validation, notice = null) }
            return
        }
        val session = repository.currentSession()
        if (session == null) {
            _state.update { it.copy(error = "聊天会话已失效，请返回设置重新进入聊天室") }
            return
        }
        _state.update { it.copy(savingNickname = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                val user = repository.updateNickname(nickname, session.token)
                _state.update {
                    it.copy(
                        savingNickname = false,
                        nickname = user.nickname,
                        nicknameDraft = user.nickname,
                        avatar = user.avatar,
                        error = null,
                        notice = "昵称已保存",
                    )
                }
            } catch (ce: CancellationException) {
                _state.update { it.copy(savingNickname = false) }
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        savingNickname = false,
                        error = e.message ?: "昵称修改失败，请稍后重试",
                    )
                }
            }
        }
    }

    fun updateAvatar(dataUrl: String) {
        val avatar = dataUrl.trim()
        val current = _state.value
        if (current.busy) return
        if (avatar.isNotEmpty()) {
            val validation = chatAvatarError(avatar)
            if (validation != null) {
                _state.update { it.copy(error = validation, notice = null) }
                return
            }
        }
        val session = repository.currentSession()
        if (session == null) {
            _state.update { it.copy(error = "聊天会话已失效，请返回设置重新进入聊天室") }
            return
        }
        _state.update { it.copy(savingAvatar = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                val user = repository.updateAvatar(avatar, session.token)
                _state.update {
                    it.copy(
                        savingAvatar = false,
                        nickname = user.nickname,
                        avatar = user.avatar,
                        error = null,
                        notice = if (user.avatar.isBlank()) "已恢复默认头像" else "头像已更新",
                    )
                }
            } catch (ce: CancellationException) {
                _state.update { it.copy(savingAvatar = false) }
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        savingAvatar = false,
                        error = e.message ?: "头像修改失败，请稍后重试",
                    )
                }
            }
        }
    }

    fun clearAvatar() = updateAvatar("")

    fun reportAvatarError() {
        _state.update { it.copy(error = "无法读取这张图片，请换一张重试", notice = null) }
    }

    private companion object {
        const val PROFILE_NICKNAME_INPUT_LIMIT = 20
    }
}
