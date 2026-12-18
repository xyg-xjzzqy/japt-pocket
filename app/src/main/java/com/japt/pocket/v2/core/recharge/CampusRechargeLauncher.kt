package com.japt.pocket.v2.core.recharge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.URLEncoder

data class RechargeLaunchResult(
    val launched: Boolean,
    val message: String,
)

/**
 * 校园三端生活服务（宿舍水电 / 趣智热水 / 胖乖生活）支付宝小程序直达安全充值器：
 * - 零第三方资金代收、零敏感支付凭据接触；
 * - 宿舍水电直达官方「完美校园」支付宝小程序（`appId=2019030163398604`，`pages/index/index`），无需打开完美校园 App；
 * - 趣智热水直达官方「趣智校园」支付宝小程序充值页（`appId=2018090661238647`，`pages/recharge/recharge`），并提供微信小程序备选；
 * - 胖乖生活直达官方支付宝小程序（`appId=2018072460764274`），支持钱包充值与预付费订单直付；
 * - 仅在本机未安装支付宝时才降级到对应原 App，且返回吉职口袋后自动刷新最新余额。
 */
object CampusRechargeLauncher {

    const val PKG_ALIPAY = "com.eg.android.AlipayGphone"
    const val PKG_WECHAT = "com.tencent.mm"
    const val PKG_WANXIAO = "com.newcapec.mobile.ncp"
    const val PKG_QZXY = "com.klcxkj.zqxy"
    const val PKG_QIEKJ = "com.qiekj.user"

    /** 完美校园官方支付宝小程序 AppID（真机实测验证，进入后一键直达智能水电充值）。 */
    const val WANXIAO_ALIPAY_APP_ID = "2019030163398604"

    /** 趣智校园官方支付宝小程序 AppID 与微信小程序 AppID（直达充值页，免开原 App）。 */
    const val QZXY_ALIPAY_APP_ID = "2018090661238647"
    const val QZXY_WECHAT_APP_ID = "wx2ded7c2a06ef15ea"

    /** 胖乖生活官方支付宝小程序 AppID（与轻乖客户端实测一致）。 */
    const val QIEKJ_ALIPAY_APP_ID = "2018072460764274"

    /** 支付宝内置搜索服务 AppID，用于兜底搜索官方小程序。 */
    private const val ALIPAY_SEARCH_APP_ID = "20001003"

    fun buildWanxiaoWaterElecAlipayUri(): String =
        "alipays://platformapi/startapp?appId=$WANXIAO_ALIPAY_APP_ID&page=${encode("pages/index/index")}"

    fun buildQzxyAlipayRechargeUri(): String =
        "alipays://platformapi/startapp?appId=$QZXY_ALIPAY_APP_ID&page=${encode("pages/recharge/recharge")}"

    fun buildQzxyWechatRechargeUri(): String =
        "weixin://dl/business/?appid=$QZXY_WECHAT_APP_ID&path=pages/index/index"

    fun buildQiekjWalletAlipayUri(): String =
        "alipays://platformapi/startapp?appId=$QIEKJ_ALIPAY_APP_ID"

    fun buildQiekjOrderPayAlipayUri(orderNo: String): String {
        val clean = orderNo.trim()
        if (clean.isBlank()) return buildQiekjWalletAlipayUri()
        val encodedPage = encode("pages/pay/paymentOrder/paymentOrder")
        val encodedQuery = encode("orderNo=$clean")
        return "alipays://platformapi/startapp?appId=$QIEKJ_ALIPAY_APP_ID&page=$encodedPage&query=$encodedQuery"
    }

    fun buildQiekjOrderListAlipayUri(): String =
        "alipays://platformapi/startapp?appId=$QIEKJ_ALIPAY_APP_ID&page=${encode("pages/order/orderList/orderList")}"

    fun buildAlipaySearchUri(keyword: String): String =
        "alipays://platformapi/startapp?appId=$ALIPAY_SEARCH_APP_ID&keyword=${encode(keyword)}"

    fun launchWanxiaoRecharge(
        context: Context,
        roomHint: String = "",
        isWater: Boolean = false,
    ): RechargeLaunchResult {
        val copiedNote = copyHint(context, "宿舍水电信息", roomHint)
        val label = if (isWater) "水费" else "电费"
        if (launchViewUri(context, buildWanxiaoWaterElecAlipayUri())) {
            return RechargeLaunchResult(
                launched = true,
                message = "已直达支付宝「完美校园」小程序充值${label}$copiedNote，充完返回自动刷新余额",
            )
        }
        if (launchPackage(context, PKG_WANXIAO) || launchViewUri(context, "wanxiao://17wanxiao.com")) {
            return RechargeLaunchResult(
                launched = true,
                message = "未检测到支付宝，已打开完美校园充值${label}$copiedNote，充完返回自动刷新余额",
            )
        }
        return RechargeLaunchResult(
            launched = false,
            message = "未检测到支付宝或完美校园，请安装支付宝后完成${label}充值$copiedNote",
        )
    }

    fun launchWanxiaoCardRecharge(
        context: Context,
        cardHint: String = "",
    ): RechargeLaunchResult {
        val copiedNote = copyHint(context, "校园卡信息", cardHint)
        if (launchViewUri(context, buildWanxiaoWaterElecAlipayUri())) {
            return RechargeLaunchResult(
                launched = true,
                message = "已直达支付宝「完美校园」小程序充校园卡$copiedNote，充完返回自动刷新余额",
            )
        }
        if (launchPackage(context, PKG_WANXIAO) || launchViewUri(context, "wanxiao://17wanxiao.com")) {
            return RechargeLaunchResult(
                launched = true,
                message = "未检测到支付宝，已打开完美校园充校园卡$copiedNote，充完返回自动刷新余额",
            )
        }
        return RechargeLaunchResult(
            launched = false,
            message = "未检测到支付宝或完美校园，请安装支付宝后完成校园卡充值$copiedNote",
        )
    }

    fun launchQzxyRecharge(
        context: Context,
        phoneHint: String = "",
        preferWechat: Boolean = false,
    ): RechargeLaunchResult {
        val copiedNote = copyHint(context, "趣智手机号", phoneHint)
        if (preferWechat) {
            if (launchViewUri(context, buildQzxyWechatRechargeUri())) {
                return RechargeLaunchResult(
                    launched = true,
                    message = "已直达微信「趣智校园」小程序充值$copiedNote，充完返回自动刷新余额",
                )
            }
        }
        if (launchViewUri(context, buildQzxyAlipayRechargeUri())) {
            return RechargeLaunchResult(
                launched = true,
                message = "已直达支付宝「趣智校园」充值页$copiedNote，充完返回自动刷新余额",
            )
        }
        if (!preferWechat && launchViewUri(context, buildQzxyWechatRechargeUri())) {
            return RechargeLaunchResult(
                launched = true,
                message = "未检测到支付宝，已直达微信「趣智校园」小程序充值$copiedNote",
            )
        }
        if (launchPackage(context, PKG_QZXY) || launchViewUri(context, "qzxy://")) {
            return RechargeLaunchResult(
                launched = true,
                message = "未检测到支付宝，已打开趣智校园充值$copiedNote，充完返回自动刷新余额",
            )
        }
        return RechargeLaunchResult(
            launched = false,
            message = "未检测到支付宝、微信或趣智校园，请安装后完成充值$copiedNote",
        )
    }

    fun launchQiekjRecharge(
        context: Context,
        orderNo: String? = null,
    ): RechargeLaunchResult {
        val targetUri = if (!orderNo.isNullOrBlank()) {
            buildQiekjOrderPayAlipayUri(orderNo)
        } else {
            buildQiekjWalletAlipayUri()
        }
        if (launchViewUri(context, targetUri)) {
            val actionText = if (!orderNo.isNullOrBlank()) "支付宝确认支付该笔胖乖订单" else "支付宝「胖乖生活」小程序充值"
            return RechargeLaunchResult(
                launched = true,
                message = "已直达$actionText，完成后返回自动刷新余额",
            )
        }
        if (launchPackage(context, PKG_QIEKJ)) {
            return RechargeLaunchResult(
                launched = true,
                message = "未检测到支付宝，已打开胖乖生活官方 App，充值后返回自动刷新余额",
            )
        }
        return RechargeLaunchResult(
            launched = false,
            message = "未检测到支付宝或胖乖生活 App，请安装后完成充值",
        )
    }

    private fun launchPackage(context: Context, packageName: String): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(launchIntent)
            true
        }.getOrDefault(false)
    }

    private fun launchViewUri(context: Context, uriStr: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriStr)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun copyHint(context: Context, label: String, value: String): String {
        val clean = value.trim()
        if (clean.isBlank()) return ""
        return runCatching {
            val cm = context.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText(label, clean))
            "（已复制 $clean）"
        }.getOrDefault("")
    }

    private fun encode(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")
}
