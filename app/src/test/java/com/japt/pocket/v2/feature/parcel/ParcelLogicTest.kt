package com.japt.pocket.v2.feature.parcel

import com.aggapp.core.model.CodeType
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.IdentityCode
import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformError
import com.japt.pocket.v2.domain.parcel.ParcelCapabilities
import com.japt.pocket.v2.feature.parcel.auth.ParcelLoginUiState
import com.japt.pocket.v2.feature.parcel.auth.shouldShowParcelLoginSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** 纯 JVM 逻辑测试：不依赖 Android、主线程、网络或任何真实凭据。 */
class ParcelLogicTest {

    @Test
    fun sfCaptchaOverlay_keepsLoginSheetMounted_andRetainsPhoneState() {
        val state = ParcelLoginUiState(
            activePlatform = Platform.SF,
            sfGeetestOpen = true,
            sfPhoneInput = "13800138000",
        )
        assertTrue(
            "顺丰极验弹窗覆盖在表单上方时，底层表单必须保持挂载以避免清空输入",
            shouldShowParcelLoginSheet(Platform.SF, state),
        )
        assertEquals("13800138000", state.sfPhoneInput)
        assertFalse(
            "拼多多全屏挑战仍应收起底部表单，避免双 Dialog 重叠",
            shouldShowParcelLoginSheet(
                Platform.PDD,
                ParcelLoginUiState(activePlatform = Platform.PDD, pddVerifyUrl = "https://example.invalid"),
            ),
        )
    }

    // ---------- 能力矩阵 ----------

    @Test
    fun capabilityMatrix_matchesFourPlatformContract() {
        val pdd = ParcelCapabilities.of(Platform.PDD)
        assertTrue(pdd.supportsExpressList && pdd.supportsDetail && pdd.supportsIdentityCode && pdd.supportsPickupCode)
        assertFalse(pdd.detailIsBestEffort)

        val taobao = ParcelCapabilities.of(Platform.TAOBAO)
        assertTrue(taobao.supportsExpressList && taobao.supportsDetail && taobao.supportsIdentityCode && taobao.supportsPickupCode)
        assertFalse(taobao.detailIsBestEffort)

        val jd = ParcelCapabilities.of(Platform.JD)
        assertFalse("京东没有列表能力", jd.supportsExpressList)
        assertFalse("京东没有详情能力", jd.supportsDetail)
        assertFalse(jd.detailIsBestEffort)
        assertTrue("京东支持身份码", jd.supportsIdentityCode)
        assertFalse("京东不支持取件码查询", jd.supportsPickupCode)

        val sf = ParcelCapabilities.of(Platform.SF)
        assertTrue(sf.supportsExpressList)
        assertFalse(sf.supportsDetail)
        assertTrue("顺丰详情是尽力而为", sf.detailIsBestEffort)
        assertTrue(sf.supportsIdentityCode)
        assertTrue(sf.supportsPickupCode)
    }

    @Test
    fun jdState_neverPretendsEmptyListSuccess() {
        val initial = platformState(Platform.JD, loggedIn = true)
        assertTrue(initial.listUnsupported)
        assertFalse(initial.isEmptySuccess)
        assertFalse(initial.supportsList)
        assertTrue(initial.loggedIn)

        // 即使被错误标记为已加载，京东也不显示“暂无包裹”。
        val forcedLoaded = initial.copy(loadedOnce = true)
        assertFalse(forcedLoaded.isEmptySuccess)

        // 真正支持列表且成功后为空，才算“空成功”。
        val emptyPdd = platformState(Platform.PDD, loggedIn = true).copy(loadedOnce = true)
        assertTrue(emptyPdd.isEmptySuccess)
        assertFalse(platformState(Platform.PDD, loggedIn = false).copy(loadedOnce = true).isEmptySuccess)
        assertFalse(platformState(Platform.PDD, loggedIn = true).isEmptySuccess)
    }

    @Test
    fun defaultPlatformStates_coverExactlyFourPlatformsInOrder() {
        val states = defaultPlatformStates()
        assertEquals(listOf(Platform.PDD, Platform.TAOBAO, Platform.JD, Platform.SF), states.keys.toList())
        assertEquals(4, states.size)
        assertTrue(states.values.all { !it.loggedIn && !it.loading && it.items.isEmpty() })
    }

    // ---------- 状态分组 / counts / 过滤 ----------

    @Test
    fun counts_groupByStatusAndKeepUnknownSeparate() {
        val counts = ParcelCounts.from(
            listOf(
                testItem(Platform.PDD, "a", status = ExpressStatus.WAIT_PICKUP),
                testItem(Platform.PDD, "b", status = ExpressStatus.IN_TRANSIT),
                testItem(Platform.TAOBAO, "c", status = ExpressStatus.PICKED),
                testItem(Platform.TAOBAO, "d", status = ExpressStatus.TIMEOUT),
                testItem(Platform.SF, "e", status = ExpressStatus.UNKNOWN),
                testItem(Platform.SF, "f", status = ExpressStatus.WAIT_PICKUP),
            ),
        )
        assertEquals(ParcelCounts(total = 6, waitPickup = 2, inTransit = 1, picked = 1, timeout = 1, unknown = 1), counts)
        assertEquals(6, counts.waitPickup + counts.inTransit + counts.picked + counts.timeout + counts.unknown)
        assertEquals(2, counts.of(ExpressStatus.WAIT_PICKUP))
        assertEquals(1, counts.of(ExpressStatus.UNKNOWN))
    }

    @Test
    fun reducedState_groupsStatusesIntoThreeTabsPlusAll() {
        val items = listOf(
            testItem(Platform.PDD, "a", status = ExpressStatus.WAIT_PICKUP),
            testItem(Platform.PDD, "b", status = ExpressStatus.IN_TRANSIT),
            testItem(Platform.PDD, "c", status = ExpressStatus.PICKED),
            testItem(Platform.PDD, "d", status = ExpressStatus.TIMEOUT),
            testItem(Platform.PDD, "e", status = ExpressStatus.UNKNOWN),
        )
        val base = ParcelUiState(
            platforms = defaultPlatformStates() + (
                Platform.PDD to platformState(Platform.PDD, loggedIn = true).copy(
                    items = items,
                    loadedOnce = true,
                    updatedAt = 1234L,
                )
                ),
        )
        val all = base.reduced()
        assertEquals("allItems 是未过滤的全量列表", items, all.allItems)
        assertEquals("默认 tab 为待取件", listOf("a"), all.items.map { it.id })
        assertEquals(ParcelCounts(5, 1, 1, 1, 1, 1), all.counts)
        assertEquals(5, all.counts.forFilter(ParcelFilter.ALL))

        for (filter in ParcelFilter.entries) {
            val reduced = base.copy(selectedFilter = filter).reduced()
            assertEquals(filter, reduced.selectedFilter)
            assertEquals(reduced.counts.forFilter(filter), reduced.items.size)
            assertTrue(reduced.items.all { ParcelMergePolicy.matches(it, filter) })
        }
        assertEquals(listOf("a"), base.copy(selectedFilter = ParcelFilter.WAIT_PICKUP).reduced().items.map { it.id })
        assertEquals(setOf("b", "e"), base.copy(selectedFilter = ParcelFilter.IN_TRANSIT).reduced().items.map { it.id }.toSet())
        assertEquals(setOf("c", "d"), base.copy(selectedFilter = ParcelFilter.PICKED).reduced().items.map { it.id }.toSet())
        assertEquals(2, all.counts.forFilter(ParcelFilter.IN_TRANSIT))
        assertEquals(2, all.counts.forFilter(ParcelFilter.PICKED))
        assertEquals(5, all.counts.forFilter(ParcelFilter.ALL))
    }

    @Test
    fun filterLabelsAreStableForUi() {
        assertEquals("待取件", ParcelFilter.WAIT_PICKUP.label)
        assertEquals("运输中", ParcelFilter.IN_TRANSIT.label)
        assertEquals("已签收", ParcelFilter.PICKED.label)
        assertEquals("全部", ParcelFilter.ALL.label)
        assertTrue(ParcelMergePolicy.matches(testItem(Platform.PDD, "x", status = ExpressStatus.UNKNOWN), ParcelFilter.IN_TRANSIT))
        assertTrue(ParcelMergePolicy.matches(testItem(Platform.PDD, "x", status = ExpressStatus.TIMEOUT), ParcelFilter.PICKED))
        assertFalse(ParcelMergePolicy.matches(testItem(Platform.PDD, "x", status = ExpressStatus.IN_TRANSIT), ParcelFilter.WAIT_PICKUP))
    }

    @Test
    fun reducedState_mergesPlatformErrorsIndependentlyAndFindsExpiredCredentials() {
        val pddError = ParcelFailure(Platform.PDD, ParcelErrorKind.NETWORK)
        val taobao = platformState(Platform.TAOBAO, loggedIn = true).copy(needRelogin = true)
        val jd = platformState(Platform.JD, loggedIn = true)
        val state = ParcelUiState(
            platforms = defaultPlatformStates() + mapOf(
                Platform.PDD to platformState(Platform.PDD, loggedIn = true).copy(error = pddError, loading = true),
                Platform.TAOBAO to taobao,
                Platform.JD to jd,
            ),
        ).reduced()
        assertEquals(mapOf(Platform.PDD to pddError), state.errors)
        assertEquals(setOf(Platform.PDD), state.refreshingPlatforms)
        assertTrue(state.loading)
        assertEquals(setOf(Platform.TAOBAO), state.expiredCredentialPlatforms)
        assertTrue(state.hasAnyLoggedIn)
        assertEquals("已登录平台含京东，但京东不在列表刷新目标中", setOf(Platform.PDD, Platform.TAOBAO, Platform.JD), state.loggedInPlatforms)
        assertEquals(listOf(Platform.PDD, Platform.TAOBAO), state.listPlatformsLoggedIn)
    }

    // ---------- 去重与归一化 ----------

    @Test
    fun dedupe_samePlatformSameTrackingKeepsOneAndMergesFields() {
        val first = testItem(Platform.PDD, id = "pdd-1", trackingNo = "YT123", pickupCode = null).copy(station = "")
        val second = testItem(Platform.PDD, id = "pdd-2", trackingNo = "YT123", pickupCode = "3-2-1008", station = "二号驿站")
        val merged = ParcelMergePolicy.dedupe(listOf(first, second, first.copy(pickupCode = "3-2-1008")))
        assertEquals("同平台同运单只保留一条", 1, merged.size)
        val item = merged.single()
        assertEquals("先到者 id 优先", "pdd-1", item.id)
        assertEquals("后到者补全取件码", "3-2-1008", item.pickupCode)
        assertEquals("先到者为空时由后到者补站点", "二号驿站", item.station)
    }

    @Test
    fun dedupe_sameTrackingDifferentPlatformsAreBothKept() {
        val pdd = testItem(Platform.PDD, id = "x", trackingNo = "SF999")
        val sf = testItem(Platform.SF, id = "x", trackingNo = "SF999")
        val merged = ParcelMergePolicy.dedupe(listOf(pdd, sf))
        assertEquals(2, merged.size)
        assertEquals(setOf(Platform.PDD, Platform.SF), merged.map { it.platform }.toSet())
    }

    @Test
    fun dedupe_collectMerged_prefersCollectedStatusForSameParcel() {
        val waiting = testItem(Platform.PDD, id = "p1", status = ExpressStatus.WAIT_PICKUP)
        val picked = testItem(Platform.PDD, id = "p2", trackingNo = "WAY-p1", status = ExpressStatus.PICKED)
        assertEquals(ExpressStatus.PICKED, ParcelMergePolicy.dedupe(listOf(waiting, picked)).single().status)
        assertEquals(ExpressStatus.PICKED, ParcelMergePolicy.dedupe(listOf(picked, waiting)).single().status)
        assertEquals(ExpressStatus.WAIT_PICKUP, ParcelMergePolicy.mergeStatus(ExpressStatus.IN_TRANSIT, ExpressStatus.WAIT_PICKUP))
        assertEquals(ExpressStatus.IN_TRANSIT, ParcelMergePolicy.mergeStatus(ExpressStatus.UNKNOWN, ExpressStatus.IN_TRANSIT))
        assertEquals(ExpressStatus.TIMEOUT, ParcelMergePolicy.mergeStatus(ExpressStatus.UNKNOWN, ExpressStatus.TIMEOUT))
        assertEquals(ExpressStatus.UNKNOWN, ParcelMergePolicy.mergeStatus(ExpressStatus.UNKNOWN, ExpressStatus.UNKNOWN))
    }

    @Test
    fun dedupe_dropsItemsWithoutAnyIdentity() {
        val noIdNoTracking = testItem(Platform.PDD, id = " ", trackingNo = null)
        val noIdWithTracking = testItem(Platform.PDD, id = "", trackingNo = "JT-1")
        val merged = ParcelMergePolicy.dedupe(listOf(noIdNoTracking, noIdWithTracking))
        assertEquals(listOf("JT-1"), merged.map { it.trackingNo })
        assertNull(ParcelMergePolicy.keyOf(noIdNoTracking))
        assertNotNull(ParcelMergePolicy.keyOf(noIdWithTracking))
        assertEquals("PDD:JT-1", ParcelMergePolicy.keyOf(noIdWithTracking))
        assertEquals("SF:item-9", ParcelMergePolicy.keyOf(testItem(Platform.SF, id = "item-9", trackingNo = null)))
    }

    @Test
    fun pickupPolicy_rejectsMaskedAndBlankCodes() {
        assertNull(ParcelPickupPolicy.usableCode(null))
        assertNull(ParcelPickupPolicy.usableCode("   "))
        assertNull(ParcelPickupPolicy.usableCode("***"))
        assertNull(ParcelPickupPolicy.usableCode("12****78"))
        assertEquals("5-1-203", ParcelPickupPolicy.usableCode(" 5-1-203 "))
    }

    @Test
    fun pickupPolicy_rejectsPlatformHintText_andPreservesItAsNotice() {
        val expired = "取件码已过期，请重新获取"
        val askStaff = "取件出示单号后五位08186"
        assertNull(ParcelPickupPolicy.usableCode(expired))
        assertNull(ParcelPickupPolicy.usableCode(askStaff))
        assertNull(ParcelPickupPolicy.usableCode("取件码\n5-1-203"))
        assertEquals("A12-3456", ParcelPickupPolicy.usableCode(" A12-3456 "))
        assertEquals("平台提示：$expired", ParcelPickupPolicy.unavailableNotice(" $expired "))
        assertNull(ParcelPickupPolicy.unavailableNotice("5-1-203"))
    }

    @Test
    fun dedupe_sanitizesMaskedPickupCodesEvenForSingleItems() {
        val masked = testItem(Platform.PDD, id = "m1", pickupCode = "***")
        val starMasked = masked.copy(id = "m2", trackingNo = "WAY-m2", pickupCode = "12****78")
        val real = masked.copy(id = "m3", trackingNo = "WAY-m3", pickupCode = " 5-1-203 ")
        val normalized = ParcelMergePolicy.dedupe(listOf(masked, starMasked, real)).associateBy { it.id }
        assertEquals(3, normalized.size)
        assertNull(normalized.getValue("m1").pickupCode)
        assertNull(normalized.getValue("m2").pickupCode)
        assertEquals("5-1-203", normalized.getValue("m3").pickupCode)
    }

    // ---------- 错误映射 ----------

    @Test
    fun needRelogin_mapsToFriendlyReloginMessage() {
        val failure = ParcelErrorPolicy.classify(Platform.TAOBAO, PlatformError.NeedRelogin(Platform.TAOBAO))
        assertEquals(ParcelErrorKind.NEED_RELOGIN, failure.kind)
        assertEquals("登录已失效，请重新登录", failure.message)
        assertNull(failure.retryAfterMillis)
    }

    @Test
    fun rateLimited_and54001_mapToCooldownHint() {
        val direct = ParcelErrorPolicy.classify(Platform.PDD, PlatformError.RateLimited(Platform.PDD))
        assertEquals(ParcelErrorKind.RATE_LIMITED, direct.kind)
        assertTrue(direct.message.contains("频繁"))
        assertEquals(ParcelTimeouts.RATE_LIMIT_COOLDOWN_MS, direct.retryAfterMillis)

        val embedded = ParcelErrorPolicy.classify(Platform.PDD, PlatformError.ParseFailed(Platform.PDD, "业务码 54001"))
        assertEquals(ParcelErrorKind.RATE_LIMITED, embedded.kind)
        assertTrue(embedded.message.contains("频繁"))
        assertEquals(60_000L, embedded.retryAfterMillis)

        val io = ParcelErrorPolicy.classify(Platform.TAOBAO, IOException("业务失败 54001"))
        assertEquals(ParcelErrorKind.RATE_LIMITED, io.kind)
        assertTrue(io.message.contains("频繁"))
    }

    @Test
    fun needActivate_mapsToActivationMessage() {
        val failure = ParcelErrorPolicy.classify(
            Platform.SF,
            PlatformError.NeedActivate(Platform.SF, "token=secret-should-not-leak"),
        )
        assertEquals(ParcelErrorKind.NEED_ACTIVATE, failure.kind)
        assertTrue(failure.message.contains("未激活"))
        assertFalse(failure.message.contains("secret-should-not-leak"))
    }

    @Test
    fun networkAndTimeout_mapToFriendlyMessages() {
        val io = ParcelErrorPolicy.classify(Platform.PDD, PlatformError.NetworkError(Platform.PDD, IOException("cookie=abc")))
        assertEquals(ParcelErrorKind.NETWORK, io.kind)
        assertTrue(io.message.contains("网络"))
        assertFalse(io.message.contains("cookie"))

        // 被适配器包成 NetworkError 的超时按网络错误展示。
        val wrappedTimeout = ParcelErrorPolicy.classify(
            Platform.PDD,
            PlatformError.NetworkError(Platform.PDD, SocketTimeoutException("read timed out")),
        )
        assertEquals(ParcelErrorKind.NETWORK, wrappedTimeout.kind)
        assertNull(wrappedTimeout.retryAfterMillis)

        val rawTimeout = ParcelErrorPolicy.classify(Platform.TAOBAO, SocketTimeoutException("read timed out"))
        assertEquals(ParcelErrorKind.TIMEOUT, rawTimeout.kind)
        assertTrue(rawTimeout.message.contains("超时"))

        val rawIo = ParcelErrorPolicy.classify(Platform.TAOBAO, IOException("connect failed"))
        assertEquals(ParcelErrorKind.NETWORK, rawIo.kind)
    }

    @Test
    fun parseFailure_mapsToInterfaceUpdateHintWithoutInternalDetail() {
        val failure = ParcelErrorPolicy.classify(
            Platform.PDD,
            PlatformError.ParseFailed(Platform.PDD, "AccessToken=leak-me unexpected json"),
        )
        assertEquals(ParcelErrorKind.PARSE_FAILED, failure.kind)
        assertTrue(failure.message.contains("接口"))
        assertTrue(failure.message.contains("更新"))
        assertFalse(failure.message.contains("leak-me"))
        assertFalse(failure.message.contains("AccessToken"))
    }

    @Test
    fun unsupported_mapsToPerPlatformCapabilityBoundary() {
        val jd = ParcelErrorPolicy.classify(Platform.JD, UnsupportedOperationException("not supported"))
        assertEquals(ParcelErrorKind.UNSUPPORTED, jd.kind)
        assertTrue(jd.message.contains("京东"))
        assertTrue(jd.message.contains("身份码"))
        assertTrue(jd.message.contains("Cookie"))

        val sf = ParcelErrorPolicy.classify(Platform.SF, UnsupportedOperationException())
        assertEquals(ParcelErrorKind.UNSUPPORTED, sf.kind)
        assertTrue(sf.message.contains("校园"))

        val sfDetail = ParcelErrorPolicy.detailFallbackMessage(Platform.SF, null)
        assertTrue(sfDetail.contains("摘要"))
        val jdDetail = ParcelErrorPolicy.detailFallbackMessage(Platform.JD, ParcelErrorKind.UNSUPPORTED)
        assertTrue(jdDetail.contains("摘要"))
        assertTrue(jdDetail.contains("京东"))
        val pddDetail = ParcelErrorPolicy.detailFallbackMessage(Platform.PDD, ParcelErrorKind.PARSE_FAILED)
        assertTrue(pddDetail.contains("接口"))
        assertTrue(pddDetail.contains("摘要"))
        assertTrue(ParcelErrorPolicy.pickupUnsupportedMessage(Platform.JD).contains("取件码"))
        assertTrue(ParcelErrorPolicy.pickupUnsupportedMessage(Platform.JD).contains("身份码"))
    }

    @Test
    fun unknownThrowable_neverLeaksOriginalMessage() {
        val failure = ParcelErrorPolicy.classify(
            Platform.PDD,
            IllegalStateException("Authorization: Bearer top-secret-token phone=13800000000"),
        )
        assertEquals(ParcelErrorKind.UNKNOWN, failure.kind)
        assertFalse(failure.message.contains("top-secret-token"))
        assertFalse(failure.message.contains("13800000000"))
        assertFalse(failure.message.contains("Authorization"))
        assertNotNull(failure.message)
    }

    @Test
    fun timeoutCancellation_isClassifiedAsTimeout() {
        val timeout = runCatching {
            runBlocking {
                withTimeout(10) { delay(1_000) }
            }
        }.exceptionOrNull()
        assertTrue(timeout is TimeoutCancellationException)
        val failure = ParcelErrorPolicy.classify(Platform.PDD, timeout!!)
        assertEquals(ParcelErrorKind.TIMEOUT, failure.kind)
        assertTrue(failure.message.contains("超时"))
    }

    // ---------- 账号一致性 ----------

    @Test
    fun sameAccount_pddUsesStableUserIdWhenTokenRotates() {
        val old = testCredential(Platform.PDD, token = "old", extra = mapOf("pdd_user_id" to "u1"))
        val rotated = old.copy(token = "new", capturedAt = 99L)
        assertTrue(ParcelAccountPolicy.sameAccount(Platform.PDD, old, rotated))
        val other = old.copy(token = "new", extra = mapOf("pdd_user_id" to "u2"))
        assertFalse(ParcelAccountPolicy.sameAccount(Platform.PDD, old, other))
        val uinOld = testCredential(Platform.PDD, token = "a", extra = mapOf("pdd_uin" to "uin-1"))
        assertTrue(ParcelAccountPolicy.sameAccount(Platform.PDD, uinOld, uinOld.copy(token = "b")))
        assertFalse(ParcelAccountPolicy.sameAccount(Platform.PDD, uinOld, uinOld.copy(token = "b", extra = mapOf("pdd_uin" to "uin-2"))))
    }

    @Test
    fun sameAccount_jdUsesPinAndCookieFallback() {
        val jdOld = testCredential(Platform.JD, extra = mapOf("pin" to "jd-user"))
        assertTrue(ParcelAccountPolicy.sameAccount(Platform.JD, jdOld, jdOld.copy(token = "next")))
        assertFalse(ParcelAccountPolicy.sameAccount(Platform.JD, jdOld, jdOld.copy(extra = mapOf("pin" to "other"))))

        val cookieA = testCredential(Platform.JD, token = "pt_pin=abc; other=1")
        val cookieASamePin = cookieA.copy(token = "pt_pin=abc; other=2", capturedAt = 7L)
        val cookieB = cookieA.copy(token = "pt_pin=xyz; other=1")
        assertTrue(ParcelAccountPolicy.sameAccount(Platform.JD, cookieA, cookieASamePin))
        assertFalse(ParcelAccountPolicy.sameAccount(Platform.JD, cookieA, cookieB))
    }

    @Test
    fun sameAccount_sfUsesUserIdOrMobile_andTaobaoUsesUnbOrMobile() {
        val sf = testCredential(Platform.SF, extra = mapOf("mobile" to "fixture-mobile"))
        assertTrue(ParcelAccountPolicy.sameAccount(Platform.SF, sf, sf.copy(token = "t2")))
        assertFalse(ParcelAccountPolicy.sameAccount(Platform.SF, sf, sf.copy(token = "t2", extra = mapOf("mobile" to "another-mobile"))))
        val sfById = testCredential(Platform.SF, extra = mapOf("userId" to "sf-u1", "mobile" to "m1"))
        assertTrue(ParcelAccountPolicy.sameAccount(Platform.SF, sfById, sfById.copy(extra = mapOf("userId" to "sf-u1", "mobile" to "m2"))))

        val taobao = testCredential(Platform.TAOBAO, extra = mapOf("unb" to "tb-unb"))
        assertTrue(ParcelAccountPolicy.sameAccount(Platform.TAOBAO, taobao, taobao.copy(token = "t2")))
        assertFalse(ParcelAccountPolicy.sameAccount(Platform.TAOBAO, taobao, taobao.copy(extra = mapOf("unb" to "tb-other"))))
        val mobileOnly = testCredential(Platform.TAOBAO, extra = mapOf("mobile" to "fixture-mobile"))
        assertTrue(ParcelAccountPolicy.sameAccount(Platform.TAOBAO, mobileOnly, mobileOnly.copy(token = "t2")))
        // 仅含未知标识时退回 token 比较：不同 token 视为不同账号（宁可清空旧数据也不串号）。
        val noStableId = testCredential(Platform.TAOBAO, token = "t1", extra = mapOf("user_id" to "tb-1"))
        assertFalse(ParcelAccountPolicy.sameAccount(Platform.TAOBAO, noStableId, noStableId.copy(token = "t2")))
        assertTrue(ParcelAccountPolicy.sameAccount(Platform.TAOBAO, noStableId, noStableId.copy(capturedAt = 5L)))
    }

    // ---------- 过期/冷却倒计时 ----------

    @Test
    fun remainingSeconds_roundsUpAndNeverNegative() {
        assertNull(ParcelCountdown.remainingSeconds(expireAt = null, now = 1_000L))
        assertEquals(0, ParcelCountdown.remainingSeconds(expireAt = 1_000L, now = 1_000L))
        assertEquals(0, ParcelCountdown.remainingSeconds(expireAt = 1_000L, now = 5_000L))
        assertEquals(1, ParcelCountdown.remainingSeconds(expireAt = 1_001L, now = 1_000L))
        assertEquals(2, ParcelCountdown.remainingSeconds(expireAt = 1_001L, now = 0L))
        assertEquals(1, ParcelCountdown.remainingSeconds(expireAt = 1_000L, now = 0L))
    }

    @Test
    fun nextTickDelay_alignsToWholeSecondBoundaries() {
        assertEquals(1_000L, ParcelCountdown.nextTickDelay(expireAt = 10_000L, now = 0L))
        assertEquals(400L, ParcelCountdown.nextTickDelay(expireAt = 10_400L, now = 10_000L))
        assertEquals(500L, ParcelCountdown.nextTickDelay(expireAt = 10_000L, now = 8_500L))
        assertEquals(600L, ParcelCountdown.nextTickDelay(expireAt = 10_000L, now = 9_400L))
        assertEquals(1_000L, ParcelCountdown.nextTickDelay(expireAt = 10_000L, now = 9_000L))
        assertEquals(0L, ParcelCountdown.nextTickDelay(expireAt = 10_000L, now = 10_000L))
        assertEquals(0L, ParcelCountdown.nextTickDelay(expireAt = 10_000L, now = 12_000L))
    }

    @Test
    fun cooldown_remainingRoundsUpToWholeSecondsAndStopsAtZero() {
        assertEquals(60, ParcelCooldown.remainingSeconds(until = 60_000L, now = 0L))
        assertEquals(60, ParcelCooldown.remainingSeconds(until = 60_000L, now = 1L))
        assertEquals(1, ParcelCooldown.remainingSeconds(until = 60_000L, now = 59_500L))
        assertEquals(0, ParcelCooldown.remainingSeconds(until = 60_000L, now = 60_000L))
        assertEquals(0, ParcelCooldown.remainingSeconds(until = 60_000L, now = 99_000L))
    }

    // ---------- 身份码 / 取件码 UI 数据辅助 ----------

    @Test
    fun identityUi_usesCountdownForActiveAndExpiredPresentation() {
        val code = IdentityCode(Platform.PDD, CodeType.BARCODE, "FIXTURE-CODE", expireAt = 110_000L)
        val active = ParcelIdentityUi(
            platform = Platform.PDD,
            loading = false,
            code = code,
            expireAt = code.expireAt,
            remainingSeconds = ParcelCountdown.remainingSeconds(code.expireAt, 100_000L),
            expired = false,
        )
        assertEquals(10, active.remainingSeconds)
        assertNotNull(active.code)
        assertFalse(active.expired)

        val expired = active.copy(code = null, remainingSeconds = 0, expired = true)
        assertNull(expired.code)
        assertTrue(expired.expired)
        assertNull(ParcelCountdown.remainingSeconds(code.copy(expireAt = null).expireAt, 120_000L)?.let { if (it == 0) null else it })
    }

    @Test
    fun pickupUi_distinguishesCachedAndRemoteCodes() {
        val cached = ParcelPickupUi(
            item = testItem(Platform.PDD, "p1", pickupCode = " 1-2-3 "),
            loading = false,
            code = ParcelPickupPolicy.usableCode(" 1-2-3 "),
            fromCache = true,
        )
        assertEquals("1-2-3", cached.code)
        assertTrue(cached.fromCache)
        assertNull(cached.notice)

        val remote = ParcelPickupUi(
            item = testItem(Platform.TAOBAO, "p2"),
            loading = false,
            code = "A-9",
            qrContent = "qr-fixture",
            fromCache = false,
            notice = null,
        )
        assertFalse(remote.fromCache)
        assertEquals("qr-fixture", remote.qrContent)
    }
}
