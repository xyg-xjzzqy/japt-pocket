package com.japt.pocket.v2.feature.parcel.auth

import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformLoginState
import com.japt.pocket.v2.feature.parcel.data.ParcelQuizQuestion
import com.japt.pocket.v2.feature.parcel.data.ParcelTbAccount

/**
 * 取件登录的临时 UI 状态。只保存在 ViewModel 内存中，不序列化、不落盘、不写日志。
 * token / Cookie / 短信码 / YJY-Auth / 挑战参数均由适配器或输入框直接交给网络层。
 */
data class ParcelLoginUiState(
    val loginStates: Map<Platform, PlatformLoginState> = emptyMap(),
    /** 当前打开的登录弹窗；null 表示全部关闭。 */
    val activePlatform: Platform? = null,
    /** 一次性提示：弹窗打开时在弹窗内联展示，关闭后交由外部宿主 Snackbar 展示。 */
    val message: String? = null,
    val messageIsError: Boolean = false,
    val busy: Boolean = false,

    // 淘宝：协议短信登录 → 多账号选择 → 官方 iv 风控页 / 官方网页兜底
    val smsSent: Boolean = false,
    val tbPhoneInput: String = "",
    val tbAccounts: List<ParcelTbAccount> = emptyList(),
    val tbRiskUrl: String? = null,
    /** (触发页面 URL, 待注入的 Set-Cookie 串)，仅在风险页存活期间存在。 */
    val tbWebviewCookies: List<Pair<String, String>> = emptyList(),

    // 京东：prepare → JCAP 滑块取 vt → 发短信 → 验码；也支持手工 pt_key + pin
    val jdCaptchaUrl: String? = null,
    val jdSmsSent: Boolean = false,
    val jdPhoneInput: String = "",

    // 顺丰：极验 v4 取 gt 四件套 → MIMP 短信 → 验码；也支持手工 YJY-Auth
    val sfSmsSent: Boolean = false,
    val sfGeetestOpen: Boolean = false,
    /** 顺丰短信登录手机号；由 ViewModel 持有，安全验证弹窗开关不得清空。 */
    val sfPhoneInput: String = "",

    // 拼多多：AUTH_LOGIN 扫码 → 短信二次验证 / 知识题 / 官方验证页兜底
    val pddQrOpen: Boolean = false,
    val pddQrContent: String? = null,
    val pddQrHint: String? = null,
    val pddSmsVerifySent: Boolean = false,
    val pddVerifyUrl: String? = null,
    val pddQuiz: ParcelQuizQuestion? = null,
    val pddQuizOrder: Int = 1,
    val pddQuizMsg: String? = null,
    val pddQuizMsgIsError: Boolean = false,
)
