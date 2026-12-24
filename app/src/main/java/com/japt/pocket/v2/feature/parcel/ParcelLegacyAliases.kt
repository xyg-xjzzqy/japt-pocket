package com.japt.pocket.v2.feature.parcel

/**
 * 兼容旧调用方按 `feature.parcel.*` 导入的纯策略/能力类型。
 * 实现已迁至 `domain.parcel`，这里只保留别名，不引入任何对 data/UI 的反向依赖。
 * 模块内部与新增代码请直接使用 `com.japt.pocket.v2.domain.parcel.*`。
 */
typealias ParcelErrorKind = com.japt.pocket.v2.domain.parcel.ParcelErrorKind
typealias ParcelFailure = com.japt.pocket.v2.domain.parcel.ParcelFailure
typealias ParcelResult<T> = com.japt.pocket.v2.domain.parcel.ParcelResult<T>
typealias ParcelTimeouts = com.japt.pocket.v2.domain.parcel.ParcelTimeouts
typealias ParcelErrorPolicy = com.japt.pocket.v2.domain.parcel.ParcelErrorPolicy
typealias ParcelPickupPolicy = com.japt.pocket.v2.domain.parcel.ParcelPickupPolicy
typealias ParcelMergePolicy = com.japt.pocket.v2.domain.parcel.ParcelMergePolicy
typealias ParcelAccountPolicy = com.japt.pocket.v2.domain.parcel.ParcelAccountPolicy
typealias ParcelCooldown = com.japt.pocket.v2.domain.parcel.ParcelCooldown
typealias ParcelCountdown = com.japt.pocket.v2.domain.parcel.ParcelCountdown
typealias ParcelCapabilities = com.japt.pocket.v2.domain.parcel.ParcelCapabilities
typealias ParcelFilter = com.japt.pocket.v2.domain.parcel.ParcelFilter
