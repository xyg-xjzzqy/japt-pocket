package com.japt.pocket.v2.feature.parcel

import com.aggapp.core.model.Credential
import com.aggapp.core.model.ExpressDetail
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.IdentityCode
import com.aggapp.core.model.PickupCode
import com.aggapp.core.model.Platform
import com.aggapp.platform.api.CapturedRequest
import com.aggapp.platform.api.PlatformAdapter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 测试用假适配器：记录调用次数，所有能力由测试按需注入；不含任何真实凭据或网络访问。 */
internal class FakeAdapter(override val platform: Platform) : PlatformAdapter {
    var listCalls = 0
    var detailCalls = 0
    var identityCalls = 0
    var pickupCalls = 0
    var aliveCalls = 0
    var smsCalls = 0
    var loginCalls = 0
    var remoteLoginCalls = 0

    var onList: suspend (Credential, Int) -> List<ExpressItem> = { _, _ -> emptyList() }
    var onDetail: suspend (Credential, ExpressItem) -> ExpressDetail? = { _, _ -> null }
    var onIdentity: suspend (Credential) -> IdentityCode = { throw UnsupportedOperationException("identity not configured") }
    var onPickup: suspend (Credential, String) -> PickupCode? = { _, _ -> null }
    var onAlive: suspend (Credential) -> Boolean = { true }

    var onRemoteLogin: suspend () -> Credential? = { null }

    override suspend fun remoteLogin(): Credential? {
        remoteLoginCalls++
        return onRemoteLogin()
    }

    override suspend fun sendSmsCode(phone: String) {
        smsCalls++
        throw UnsupportedOperationException("tests must never send sms")
    }

    override suspend fun loginWithSmsCode(phone: String, smsCode: String): Credential {
        loginCalls++
        throw UnsupportedOperationException("tests must never login")
    }

    override fun loginUrl(): String = "about:blank"

    override fun detectLoginSuccess(req: CapturedRequest, cookies: Map<String, String>): Credential? = null

    override suspend fun checkAlive(cred: Credential): Boolean {
        aliveCalls++
        return onAlive(cred)
    }

    override suspend fun fetchIdentityCode(cred: Credential): IdentityCode {
        identityCalls++
        return onIdentity(cred)
    }

    override suspend fun fetchExpressList(cred: Credential, page: Int): List<ExpressItem> {
        listCalls++
        return onList(cred, page)
    }

    override suspend fun fetchPickupCode(cred: Credential, expressId: String): PickupCode? {
        pickupCalls++
        return onPickup(cred, expressId)
    }

    override suspend fun fetchDetail(cred: Credential, item: ExpressItem): ExpressDetail? {
        detailCalls++
        return onDetail(cred, item)
    }
}

internal fun testCredential(
    platform: Platform,
    token: String = "fixture-token-${platform.name}",
    extra: Map<String, String> = emptyMap(),
    capturedAt: Long = 1L,
): Credential = Credential(platform, token, extra, capturedAt)

internal fun testItem(
    platform: Platform,
    id: String,
    trackingNo: String? = "WAY-$id",
    status: ExpressStatus = ExpressStatus.WAIT_PICKUP,
    pickupCode: String? = null,
    station: String = "测试驿站",
): ExpressItem = ExpressItem(
    id = id,
    platform = platform,
    station = station,
    trackingNo = trackingNo,
    pickupCode = pickupCode,
    status = status,
)

/** 内存凭据源：模拟 SessionRepository 的 credentials StateFlow 与 clear 行为，无需 Android Context。 */
internal class TestStore(initial: Map<Platform, Credential> = emptyMap()) : ParcelSessionStore {
    private val _credentials = MutableStateFlow(initial)
    override val credentials: StateFlow<Map<Platform, Credential>> get() = _credentials

    var restoreCalls = 0
    val cleared = mutableListOf<Platform>()

    override fun restore() {
        restoreCalls++
    }

    override fun clear(platform: Platform) {
        cleared += platform
        // 与真实 SessionRepository.clear 一致：先移除凭据，再由 Flow 通知 ViewModel。
        _credentials.value = _credentials.value - platform
    }

    /** 模拟 SessionRepository.upsert：登录或同平台换号。 */
    fun put(credential: Credential) {
        _credentials.value = _credentials.value + (credential.platform to credential)
    }

    /** 模拟不经 clear 的凭据变更（例如外部同步移除了 token）。 */
    fun remove(platform: Platform) {
        _credentials.value = _credentials.value - platform
    }
}
