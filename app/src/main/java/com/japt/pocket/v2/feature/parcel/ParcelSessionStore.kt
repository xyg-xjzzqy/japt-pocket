package com.japt.pocket.v2.feature.parcel

import com.aggapp.core.model.Credential
import com.aggapp.core.model.Platform
import com.japt.pocket.v2.feature.parcel.data.SessionRepository
import kotlinx.coroutines.flow.StateFlow

/**
 * ViewModel 对凭据源的只读/退出视图：生产由 [SessionRepository] 委托实现，单测可注入内存假实现，
 * 不依赖 Android Context、不触碰磁盘加密存储。ViewModel 不会通过它发短信、登录或写凭据。
 */
internal interface ParcelSessionStore {
    val credentials: StateFlow<Map<Platform, Credential>>
    fun restore()
    fun clear(platform: Platform)
}

internal class RealParcelSessionStore(
    private val delegate: SessionRepository,
) : ParcelSessionStore {
    override val credentials: StateFlow<Map<Platform, Credential>>
        get() = delegate.credentials

    /**
     * [SessionRepository.credentials] 已由单例初始化时从加密存储恢复，并会在登录/退出后实时更新。
     * 打开取快递页时不再做第二次同步解密，避免首帧卡顿；保留接口以兼容单测的内存存储实现。
     */
    override fun restore() = Unit

    override fun clear(platform: Platform) = delegate.clear(platform)
}
