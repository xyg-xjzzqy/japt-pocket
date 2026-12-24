package com.japt.pocket.v2.data.prefs

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 设置页与首页之间的瞬时编辑模式协调器。
 *
 * 只保存进程内状态；布局本身仍由 [UiPrefsStore] 持久化，避免界面跳转参数耦合。
 */
@Singleton
class HomeLayoutEditCoordinator @Inject constructor() {
    private val _editing = MutableStateFlow(false)
    val editing: StateFlow<Boolean> = _editing.asStateFlow()

    fun begin() {
        _editing.value = true
    }

    fun finish() {
        _editing.value = false
    }
}
