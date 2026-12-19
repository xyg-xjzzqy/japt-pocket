package com.japt.pocket.v2.data.volunteer

import com.japt.pocket.v2.core.error.AppError
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolunteerRefreshPolicyTest {

    @Test
    fun envelopePolicyRejectsBusinessFailureAndDistinguishesRelogin() {
        val relogin = VolunteerResponsePolicy.failureOf(
            success = false, needsRelogin = true, httpCode = 200, message = "", fallback = "fallback",
        )
        assertTrue(relogin is AppError.ReLoginRequired)

        val business = VolunteerResponsePolicy.failureOf(
            success = false, needsRelogin = false, httpCode = 200, message = "", fallback = "服务繁忙",
        )
        assertTrue(business is AppError.Server)
        assertEquals("服务繁忙", (business as AppError.Server).message)

        val ok = VolunteerResponsePolicy.failureOf(
            success = true, needsRelogin = false, httpCode = 200, message = "", fallback = "fallback",
        )
        assertNull(ok)
    }

    @Test
    fun hoursCombineKeepsFailureExplicitInsteadOfEmptySuccess() {
        val oldSummary = VolunteerDurationSummary(serviceTotalHours = "12.5")
        val failed = Result.failure<VolunteerDurationSummary>(AppError.Server(500, "统计接口失败"))
        val recordsOk = Result.success(listOf(VolunteerRecord(id = "r1", title = "迎新志愿")))
        val outcome = VolunteerHoursPolicy.combine(failed, recordsOk)
        assertFalse(outcome.summarySucceeded)
        assertTrue(outcome.recordsSucceeded)
        assertFalse(outcome.fullySucceeded)
        assertNotNull(VolunteerHoursPolicy.errorMessage(outcome))
        assertTrue(VolunteerHoursPolicy.errorMessage(outcome)!!.contains("志愿时长统计刷新失败"))
        assertFalse(VolunteerHoursPolicy.requiresLogin(outcome))
        // 调用方只在 summarySucceeded 时覆盖 summary，因此旧值保持不动。
        val keptSummary = outcome.summary.getOrElse { oldSummary }
        assertEquals("12.5", keptSummary.serviceTotalHours)
    }

    @Test
    fun hoursCombinePropagatesCancellationAndFlagsRelogin() {
        var caught: Throwable? = null
        try {
            VolunteerHoursPolicy.combine(
                Result.failure(CancellationException("scope left")),
                Result.success(emptyList()),
            )
        } catch (e: Throwable) {
            caught = e
        }
        assertTrue(caught is CancellationException)

        val outcome = VolunteerHoursPolicy.combine(
            Result.success(VolunteerDurationSummary()),
            Result.failure(AppError.ReLoginRequired()),
        )
        assertTrue(VolunteerHoursPolicy.requiresLogin(outcome))
        assertTrue(VolunteerHoursPolicy.errorMessage(outcome)!!.contains("志愿记录刷新失败"))
    }

    @Test
    fun requestPolicyDropsStaleTabSeqAndEpoch() {
        assertTrue(VolunteerRequestPolicy.isCurrent(2, 2, 1, 1, 5, 5))
        assertFalse("旧请求", VolunteerRequestPolicy.isCurrent(1, 2, 1, 1, 5, 5))
        assertFalse("已切换 tab", VolunteerRequestPolicy.isCurrent(2, 2, 0, 1, 5, 5))
        assertFalse("旧账号", VolunteerRequestPolicy.isCurrent(2, 2, 1, 1, 4, 5))
    }
}
