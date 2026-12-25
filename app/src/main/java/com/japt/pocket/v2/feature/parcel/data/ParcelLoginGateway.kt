package com.japt.pocket.v2.feature.parcel.data

import com.aggapp.core.model.Credential
import com.aggapp.core.model.Platform
import com.aggapp.platform.api.CapturedRequest
import com.aggapp.platform.jd.JdAdapter
import com.aggapp.platform.sf.SfAdapter
import com.aggapp.platform.taobao.TaobaoAdapter
import javax.inject.Inject
import javax.inject.Singleton

/** 登录 UI / 状态层使用的淘宝账号候选项（隔离 com.aggapp 具体适配器模型）。 */
data class ParcelTbAccount(
    val uniqId: String,
    val nick: String,
    val avatarUrl: String,
    val mostFrequent: Boolean,
    val lastActiveTime: String,
)

/** 拼多多扫码登录二维码。 */
data class ParcelQrInfo(val secretKey: String, val qrContent: String)

sealed interface ParcelQrCheckResult {
    data object Waiting : ParcelQrCheckResult
    data object Expired : ParcelQrCheckResult
    data class Ticket(val ticket: String) : ParcelQrCheckResult
}

sealed interface ParcelPddAuthResult {
    data class Ok(val credential: Credential) : ParcelPddAuthResult
    data class NeedVerify(val verifyAuthToken: String) : ParcelPddAuthResult
}

sealed interface ParcelTbSmsResult {
    data class Done(val credential: Credential) : ParcelTbSmsResult
    data class NeedSelect(val accounts: List<ParcelTbAccount>) : ParcelTbSmsResult
    data class RiskCheck(val url: String) : ParcelTbSmsResult
}

sealed interface ParcelTbSelectResult {
    data class Done(val credential: Credential) : ParcelTbSelectResult
    data class RiskCheck(val url: String) : ParcelTbSelectResult
}

/** 拼多多知识验证题（type=101 原生弹窗作答）。 */
data class ParcelQuizQuestion(
    val questionId: Int,
    val desc: String,
    val style: String,
    val options: Map<String, String>,
    val correctAnswerCnt: Int = 1,
    val questionOrder: Int = 0,
)

/** 拼多多知识题提交结果（区分多题验证正常进入下一题与答错重做）。 */
data class ParcelQuizVerifyResult(
    val code: Int,
    val message: String = "",
    val nextQuestion: ParcelQuizQuestion? = null,
)

/**
 * 快递登录数据的统一出口：把各平台具体适配器的类型/调用收敛在数据层。
 *
 * feature 层的 ViewModel/UI 只依赖这里的稳定模型与suspend方法，不直接接触
 * com.aggapp.platform.* 的端口或厂商实现；本类只做委托/结果映射，不改变登录流程与状态机。
 */
@Singleton
class ParcelLoginGateway @Inject constructor(
    registry: PlatformRegistry,
) {
    private val adapters = registry.adapters
    private val qrClient = registry.qrClient

    private fun taobao(): TaobaoAdapter = adapters.getValue(Platform.TAOBAO) as TaobaoAdapter

    // ---------- 淘宝 ----------

    suspend fun taobaoSendSms(phone: String) = taobao().sendSmsCode(phone)

    suspend fun taobaoSmsLogin(phone: String, code: String): ParcelTbSmsResult =
        when (val result = taobao().smsLogin(phone, code)) {
            is TaobaoAdapter.SmsLoginResult.Done -> ParcelTbSmsResult.Done(result.cred)
            is TaobaoAdapter.SmsLoginResult.NeedSelect -> ParcelTbSmsResult.NeedSelect(
                result.accounts.map { account ->
                    ParcelTbAccount(
                        uniqId = account.uniqId,
                        nick = account.nick,
                        avatarUrl = account.avatarUrl,
                        mostFrequent = account.mostFrequent,
                        lastActiveTime = account.lastActiveTime,
                    )
                },
            )
            is TaobaoAdapter.SmsLoginResult.RiskCheck -> ParcelTbSmsResult.RiskCheck(result.url)
        }

    suspend fun taobaoSelectAccount(uniqId: String): ParcelTbSelectResult =
        when (val result = taobao().selectAccount(uniqId)) {
            is TaobaoAdapter.SelectResult.Done -> ParcelTbSelectResult.Done(result.cred)
            is TaobaoAdapter.SelectResult.RiskCheck -> ParcelTbSelectResult.RiskCheck(result.url)
        }

    val taobaoLoginCookieHeader: String
        get() = taobao().loginCookieHeader

    fun taobaoLoginUrl(): String = taobao().loginUrl()

    suspend fun taobaoCompleteRiskCheck(webviewCookieHeader: String): Credential =
        taobao().completeRiskCheck(webviewCookieHeader)

    // ---------- 拼多多 ----------

    suspend fun pddGenQr(): ParcelQrInfo =
        qrClient.genQr().let { ParcelQrInfo(secretKey = it.secretKey, qrContent = it.qrContent) }

    suspend fun pddCheckQr(secretKey: String): ParcelQrCheckResult =
        when (val result = qrClient.checkQr(secretKey)) {
            is com.aggapp.platform.pdd.PddQrClient.CheckResult.Waiting -> ParcelQrCheckResult.Waiting
            is com.aggapp.platform.pdd.PddQrClient.CheckResult.Expired -> ParcelQrCheckResult.Expired
            is com.aggapp.platform.pdd.PddQrClient.CheckResult.Ticket ->
                ParcelQrCheckResult.Ticket(result.ticket)
        }

    suspend fun pddAuthTicket(
        ticket: String,
        secretKey: String,
        vat: String? = null,
        status: Int? = null,
    ): ParcelPddAuthResult =
        when (val result = qrClient.authTicket(ticket, secretKey, vat, status)) {
            is com.aggapp.platform.pdd.PddQrClient.AuthResult.Ok ->
                ParcelPddAuthResult.Ok(result.credential)
            is com.aggapp.platform.pdd.PddQrClient.AuthResult.NeedVerify ->
                ParcelPddAuthResult.NeedVerify(result.verifyAuthToken)
        }

    suspend fun pddVcPreCkSalt(vat: String): String = qrClient.vcPreCk(vat).salt

    suspend fun pddObtainCaptcha(vat: String, salt: String): Int =
        qrClient.obtainCaptcha(vat, salt)

    suspend fun pddChallengeCaptcha(vat: String, salt: String): ParcelQuizQuestion? =
        qrClient.challengeCaptcha(vat, salt)?.let { q ->
            ParcelQuizQuestion(
                questionId = q.questionId,
                desc = q.desc,
                style = q.style,
                options = q.options,
                correctAnswerCnt = q.correctAnswerCnt,
                questionOrder = q.questionOrder,
            )
        }

    suspend fun pddChallengeVerify(
        vat: String,
        salt: String,
        questionId: Int,
        optionKeys: List<String>,
        questionOrderNumber: Int,
    ): Int = qrClient.challengeVerify(vat, salt, questionId, optionKeys, questionOrderNumber)

    suspend fun pddChallengeVerifyDetailed(
        vat: String,
        salt: String,
        questionId: Int,
        optionKeys: List<String>,
        questionOrderNumber: Int,
    ): ParcelQuizVerifyResult {
        val r = qrClient.challengeVerifyDetailed(vat, salt, questionId, optionKeys, questionOrderNumber)
        return ParcelQuizVerifyResult(
            code = r.code,
            message = r.message,
            nextQuestion = r.nextQuestion?.let { q ->
                ParcelQuizQuestion(
                    questionId = q.questionId,
                    desc = q.desc,
                    style = q.style,
                    options = q.options,
                    correctAnswerCnt = q.correctAnswerCnt,
                    questionOrder = q.questionOrder,
                )
            },
        )
    }

    suspend fun pddUserVerify(vat: String, salt: String, code: String): Boolean =
        qrClient.userVerify(vat, salt, code)

    fun pddDetectLogin(cookies: Map<String, String>): Credential? =
        adapters[Platform.PDD]?.detectLoginSuccess(CapturedRequest("", "GET", emptyMap()), cookies)

    // ---------- 京东 ----------

    suspend fun jdPrepareSms(phone: String): String =
        (adapters.getValue(Platform.JD) as JdAdapter).prepareSmsLogin(phone)

    suspend fun jdSendSmsWithVt(vt: String) {
        (adapters.getValue(Platform.JD) as JdAdapter).sendSmsWithVt(vt)
    }

    suspend fun jdVerifySms(code: String): Credential =
        (adapters.getValue(Platform.JD) as JdAdapter).verifySmsCode(code)

    suspend fun jdLoginWithCookie(ptKey: String, pin: String): Credential =
        (adapters.getValue(Platform.JD) as JdAdapter).loginWithCookie(ptKey, pin)

    // ---------- 顺丰 ----------

    suspend fun sfSendSms(phone: String, gt: Map<String, String>?) {
        (adapters.getValue(Platform.SF) as SfAdapter).sendSmsCode(phone, gt)
    }

    suspend fun sfLoginWithSms(phone: String, code: String): Credential =
        (adapters.getValue(Platform.SF) as SfAdapter).loginWithSmsCode(phone, code)

    suspend fun sfFetchStaticSeg(cred: Credential): String =
        (adapters.getValue(Platform.SF) as SfAdapter).fetchStaticSeg(cred)

    // ---------- 会话健康检查 ----------

    fun verifyAll(session: SessionRepository, force: Boolean = false) {
        session.verifyAll(adapters, force)
    }
}
