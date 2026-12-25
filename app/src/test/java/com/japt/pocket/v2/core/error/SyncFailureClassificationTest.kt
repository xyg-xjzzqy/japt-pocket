package com.japt.pocket.v2.core.error

import com.japt.pocket.v2.data.portal.PortalOverviewSnapshot
import com.japt.pocket.v2.data.portal.PortalRefreshReport
import com.japt.pocket.v2.feature.home.HomeRefreshPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class SyncFailureClassificationTest {

    @Test
    fun `classifies core errors into explicit user-facing sync categories`() {
        assertEquals(
            SyncFailureCategory.SESSION_EXPIRED,
            AppError.ReLoginRequired().classifySyncFailure().category,
        )
        assertEquals(
            SyncFailureCategory.SESSION_EXPIRED,
            AppError.BadCredentials().classifySyncFailure().category,
        )
        assertEquals(
            SyncFailureCategory.UNAUTHENTICATED,
            AppError.NotConfigured("未绑定").classifySyncFailure().category,
        )
        assertEquals(
            SyncFailureCategory.NETWORK,
            AppError.Network("timeout").classifySyncFailure().category,
        )
        assertEquals(
            SyncFailureCategory.NETWORK,
            IOException("network down").classifySyncFailure().category,
        )
        assertEquals(
            SyncFailureCategory.API_CHANGED,
            AppError.Parse("缺少字段").classifySyncFailure().category,
        )
        assertEquals(
            SyncFailureCategory.API_CHANGED,
            AppError.Server(500, "内部错误").classifySyncFailure().category,
        )
        assertEquals(
            SyncFailureCategory.SESSION_EXPIRED,
            AppError.Server(401, "未授权").classifySyncFailure().category,
        )
    }

    @Test
    fun `home refresh policy classifies report failures accurately`() {
        val okReport = PortalRefreshReport(
            snapshot = PortalOverviewSnapshot(),
            updatedAtMillis = 100L,
            failures = emptyList(),
            requiresLogin = false,
            succeededCount = 3,
            totalCount = 3,
        )
        assertNull(HomeRefreshPolicy.classifyReportFailures(okReport))

        val loginReport = okReport.copy(requiresLogin = true)
        assertEquals(SyncFailureCategory.SESSION_EXPIRED, HomeRefreshPolicy.classifyReportFailures(loginReport))

        val parseReport = okReport.copy(failures = listOf("成绩：数据解析异常"))
        assertEquals(SyncFailureCategory.API_CHANGED, HomeRefreshPolicy.classifyReportFailures(parseReport))

        val netReport = okReport.copy(failures = listOf("一卡通：网络连接超时"))
        assertEquals(SyncFailureCategory.NETWORK, HomeRefreshPolicy.classifyReportFailures(netReport))
    }
}
