package com.aggapp.core.model

/**
 * 适配器一次返回的完整列表批次。用于需要把多个后端数据源在同一次请求内合并、
 * 且必须保留“是否因安全上限而未抓全”信息的平台（目前为拼多多）。
 *
 * 该协议属于聚合层内部能力，供各平台适配器与上层仓储共同依赖；业务模块不得反向依赖。
 */
data class ExpressListBatch(
    val items: List<ExpressItem>,
    val pagesFetched: Int,
    val truncated: Boolean = false,
)

/**
 * 可选能力：适配器自行完成内部翻页/多源合并，仓储不再以页大小猜测其是否结束。
 * 未实现该接口的适配器继续走仓储的通用逐页聚合。
 */
interface BatchExpressListSource {
    suspend fun fetchExpressListBatch(credential: Credential): ExpressListBatch
}
