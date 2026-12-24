package com.japt.pocket.v2.data.qiekj

import com.japt.pocket.v2.core.usage.ActiveRunObservation
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.security.MessageDigest

/** 支付确认结果：只有服务端明确成功才是 CONFIRMED；超时、断线、冲突或含义不明的业务码一律 UNCERTAIN。 */
enum class QiekjPaymentStatus {
    CONFIRMED,
    REJECTED,
    UNCERTAIN,
}

data class QiekjPaymentResult(
    val status: QiekjPaymentStatus,
    val message: String = "",
)

enum class QiekjOrderState {
    PENDING_PAYMENT,
    PAID,
    TERMINAL_FAILURE,
    UNKNOWN,
}

enum class QiekjStopStatus {
    /** 已停水、账单已生成且已确认支付成功。 */
    SETTLED,

    /** 已停水、账单已生成，服务端明确拒绝自动扣款（例如余额不足），由用户手动处理。 */
    UNPAID,

    /** 已停水且已确认账单，但扣款结果不确定；不得当作已付，也不得再次自动扣款。 */
    PAYMENT_UNCERTAIN,

    /** 停水指令或停水状态尚未确认；保留活跃会话，避免重复停止。 */
    STOP_UNCERTAIN,

    /** 已停水但账单尚未生成或无法核对；保留活跃会话，等待账单同步。 */
    BILL_PENDING,

    /** 账单明确处于关闭、取消、退款或失败终态；不是已支付，但无需继续扣款。 */
    ORDER_CLOSED,
}

/**
 * 胖乖订单/支付状态机。所有涉及钱和设备的判断集中在此，Repository 只负责网络与持久化。
 * 原则：不把“非零”当已支付，不把未知当成功；不确定时保留现场，绝不自动重试或换通道。
 */
object QiekjOperationLogic {
    val PAY_SUCCESS_CODES = setOf(0, 200)
    val UNIFIED_PAY_TYPE = "2"
    const val ACTIVE_AFTERPAY_BLOCK_MESSAGE = "已有后付设备正在运行中，请先结束当前设备后再启动"

    /** 0 待支付；1 已支付；2 已完成。 */
    val PAID_ORDER_STATUSES = setOf(1, 2)

    /** 3 已取消；4 已关闭；5 退款中；6 已退款；7 支付失败；8 交易关闭；9 交易失败。 */
    val TERMINAL_FAILURE_ORDER_STATUSES = setOf(3, 4, 5, 6, 7, 8, 9)

    private val EXPLICIT_REJECT_HINTS = listOf(
        "余额不足",
        "小票不足",
        "余额或小票不足",
        "支付失败",
        "扣款失败",
        "订单不存在",
        "订单已关闭",
        "订单已取消",
        "不支持",
        "参数错误",
        "无可用支付",
        "未绑定",
        "账户异常",
    )

    fun classifyOrderStatus(raw: Int?): QiekjOrderState = when (raw) {
        null -> QiekjOrderState.UNKNOWN
        0 -> QiekjOrderState.PENDING_PAYMENT
        in PAID_ORDER_STATUSES -> QiekjOrderState.PAID
        in TERMINAL_FAILURE_ORDER_STATUSES -> QiekjOrderState.TERMINAL_FAILURE
        else -> QiekjOrderState.UNKNOWN
    }

    fun classifyOrderStatus(raw: JsonElement?): QiekjOrderState =
        classifyOrderStatus(parseLenientInt(raw))

    /**
     * 解析一次自动支付调用返回的封装。
     * - code 0/200 且没有 success=false 冲突：明确成功；
     * - 明确拒绝文案：REJECTED，可由用户手动重试；
     * - 缺 code、success=true 与非成功 code 冲突、处理中/系统繁忙等：UNCERTAIN。
     */
    fun classifyPaymentEnvelope(obj: JsonObject?): QiekjPaymentResult {
        if (obj == null) return QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, "未收到支付结果，请核对订单，切勿重复支付")
        val code = parseLenientInt(obj["code"])
        val successFlag = (obj["success"] as? JsonPrimitive)?.booleanOrNull
        val msg = obj.stringValue("msg") ?: obj.stringValue("message") ?: obj.stringValue("errorMessage")
        if (code == null) {
            return QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, msg ?: "支付返回缺少明确业务码，请核对订单，切勿重复支付")
        }
        if (code in PAY_SUCCESS_CODES) {
            if (successFlag == false) {
                return QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, msg ?: "支付返回结果冲突，请核对订单，切勿重复支付")
            }
            return QiekjPaymentResult(QiekjPaymentStatus.CONFIRMED, msg ?: "支付成功")
        }
        if (successFlag == true) {
            return QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, msg ?: "支付返回结果冲突（业务码 $code），请核对订单，切勿重复支付")
        }
        val explicit = msg != null && EXPLICIT_REJECT_HINTS.any { msg.contains(it, ignoreCase = true) }
        return if (explicit) {
            QiekjPaymentResult(QiekjPaymentStatus.REJECTED, msg ?: "支付被拒绝")
        } else {
            QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, msg ?: "支付结果尚未明确（业务码 $code），请核对订单，切勿重复支付")
        }
    }

    /** 普通操作（下单/启停/同步）的明确业务受理判断。 */
    fun isActionAccepted(obj: JsonObject?): Boolean {
        if (obj == null) return false
        val code = parseLenientInt(obj["code"]) ?: return false
        val successFlag = (obj["success"] as? JsonPrimitive)?.booleanOrNull
        return code in PAY_SUCCESS_CODES && successFlag != false
    }

    /**
     * 自动检测只读判定：仅用于饮水机/淋浴。必须收到明确成功信封、data 对象和可解析 workStatus。
     * 2 表示仍在工作；其余明确整数状态表示已停止。缺任一证据均返回 UNKNOWN，不猜测。
     */
    fun classifyWaterOrShowerObservation(
        category: QiekjCategory,
        envelope: JsonObject?,
    ): ActiveRunObservation {
        if (category != QiekjCategory.WATER && category != QiekjCategory.SHOWER) {
            return ActiveRunObservation.UNKNOWN
        }
        if (!isActionAccepted(envelope)) return ActiveRunObservation.UNKNOWN
        val data = envelope?.get("data") as? JsonObject ?: return ActiveRunObservation.UNKNOWN
        val status = parseLenientInt(data["workStatus"]) ?: return ActiveRunObservation.UNKNOWN
        return if (status == 2) ActiveRunObservation.RUNNING else ActiveRunObservation.STOPPED
    }

    /**
     * 后付解锁共用一份活跃会话：已有 activeRun 时，包括当前运行设备在内的后付设备都不得再次启动。
     * 预付设备走独立的创建订单/支付流程，不受后付会话占用影响。
     */
    fun blocksAfterpayStart(activeRun: QiekjActiveRun?, device: QiekjDevice): Boolean =
        activeRun != null && !device.category.isPrepay

    /**
     * 同一订单只走一个统一通道：prePay 明确成功后才允许调用一次确认支付。
     * prePay 被拒绝或结果不确定都立即返回，不调用 pay，也不存在第二轮/换通道入口。
     */
    fun attemptConfirmedPayment(
        orderNo: String,
        prePay: () -> QiekjPaymentResult,
        pay: () -> QiekjPaymentResult,
    ): QiekjPaymentResult {
        if (orderNo.isBlank()) {
            return QiekjPaymentResult(QiekjPaymentStatus.REJECTED, "缺少订单号，无法自动支付")
        }
        val preResult = prePay()
        if (preResult.status != QiekjPaymentStatus.CONFIRMED) return preResult
        return pay()
    }

    /** 只有停水/设备停止已确认、且账单与扣款均有明确结论时才允许清除 active。 */
    fun canClearActive(status: QiekjStopStatus): Boolean = status in setOf(
        QiekjStopStatus.SETTLED,
        QiekjStopStatus.UNPAID,
        QiekjStopStatus.ORDER_CLOSED,
    )

    fun requiresStopHold(status: QiekjStopStatus): Boolean =
        status == QiekjStopStatus.STOP_UNCERTAIN || status == QiekjStopStatus.BILL_PENDING || status == QiekjStopStatus.PAYMENT_UNCERTAIN

    fun parseLenientInt(el: JsonElement?): Int? {
        val p = el as? JsonPrimitive ?: return null
        return p.intOrNull ?: p.contentOrNull?.trim()?.toIntOrNull()
    }

    fun accountFingerprint(token: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun JsonObject.stringValue(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}
