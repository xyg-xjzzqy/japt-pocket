package com.japt.pocket.v2.domain.parcel

import com.aggapp.core.model.Platform

/**
 * 四平台取快递真实能力矩阵（与后端适配器实现一一对应，后端不支持的绝不伪装成功）：
 *
 * | 平台   | fetchExpressList | fetchDetail              | fetchIdentityCode | fetchPickupCode |
 * |--------|------------------|--------------------------|-------------------|-----------------|
 * | PDD    | 支持（多源合并，慢）| 支持                     | 支持              | 支持            |
 * | TAOBAO | 支持             | 支持（需原站/驿站字段）  | 支持              | 支持            |
 * | JD     | 不支持（仅身份码/手工Cookie）| 不支持        | 支持              | 不支持          |
 * | SF     | 支持（仅校园待取件）| 尽力而为，null 回退摘要  | 支持              | 仅校园模版列表直出（可尝试）|
 */
data class ParcelCapabilities(
    val supportsExpressList: Boolean,
    val supportsDetail: Boolean,
    val supportsIdentityCode: Boolean,
    val supportsPickupCode: Boolean,
    /** 顺丰详情是“可尝试、null 回退摘要”的尽力而为模式，不算硬能力。 */
    val detailIsBestEffort: Boolean = false,
) {
    companion object {
        private val PDD = ParcelCapabilities(
            supportsExpressList = true,
            supportsDetail = true,
            supportsIdentityCode = true,
            supportsPickupCode = true,
        )
        private val TAOBAO = ParcelCapabilities(
            supportsExpressList = true,
            supportsDetail = true,
            supportsIdentityCode = true,
            supportsPickupCode = true,
        )
        private val JD = ParcelCapabilities(
            supportsExpressList = false,
            supportsDetail = false,
            supportsIdentityCode = true,
            supportsPickupCode = false,
        )
        private val SF = ParcelCapabilities(
            supportsExpressList = true,
            supportsDetail = false,
            supportsIdentityCode = true,
            supportsPickupCode = true,
            detailIsBestEffort = true,
        )

        fun of(platform: Platform): ParcelCapabilities = when (platform) {
            Platform.PDD -> PDD
            Platform.TAOBAO -> TAOBAO
            Platform.JD -> JD
            Platform.SF -> SF
        }
    }
}
