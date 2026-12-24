package com.japt.pocket.v2.domain.parcel

/**
 * 兼容别名：批次协议的实际定义位于聚合层内部（aggapp-core），
 * 平台适配器只依赖聚合层，具体业务仓储再通过别名消费同一类型。
 */
typealias ParcelListBatch = com.aggapp.core.model.ExpressListBatch
typealias ParcelListBatchSource = com.aggapp.core.model.BatchExpressListSource
