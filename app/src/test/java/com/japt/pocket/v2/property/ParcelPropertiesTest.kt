package com.japt.pocket.v2.property

import com.aggapp.core.model.Credential
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.PickupCode
import com.aggapp.core.model.Platform
import com.aggapp.platform.pdd.PddAdapter
import com.japt.pocket.v2.domain.parcel.ParcelAccountPolicy
import com.japt.pocket.v2.domain.parcel.ParcelCountdown
import com.japt.pocket.v2.domain.parcel.ParcelFilter
import com.japt.pocket.v2.domain.parcel.ParcelListMetadata
import com.japt.pocket.v2.domain.parcel.ParcelMergePolicy
import com.japt.pocket.v2.domain.parcel.ParcelPickupPolicy
import com.japt.pocket.v2.domain.parcel.ParcelResult
import com.japt.pocket.v2.feature.parcel.FakeAdapter
import com.japt.pocket.v2.feature.parcel.ParcelUiState
import com.japt.pocket.v2.feature.parcel.data.ParcelRepository
import com.japt.pocket.v2.feature.parcel.platformState
import com.japt.pocket.v2.feature.parcel.reduced
import com.japt.pocket.v2.feature.parcel.testCredential
import com.japt.pocket.v2.feature.parcel.testItem
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 快递聚合已修缺陷的生成式契约。
 *
 * 这里只驱动纯策略、真实 ParcelRepository（注入 FakeAdapter）和纯状态归约；
 * 不创建 Android 组件、不触网、不读墙钟。异步 ViewModel 的代次/取消竞争仍由既有回归保留；
 * 本文件把同一批规则推广到整个有界输入域，而不再只重放单个样例。
 */
class ParcelPropertiesTest {

    // ---------------------------------------------------------------------
    // 生成器：把边界字符、空义字段、重复身份和完整状态空间混进同一输入域。
    // ---------------------------------------------------------------------

    private val platforms = Platform.entries.toList()
    private val statuses = ExpressStatus.entries.toList()

    /**
     * 故意混合：空白与换行、控制字符、半/全掩码、中文平台提示、真实码的可打印 ASCII。
     * 前缀池保证“取件码已过期…”等长提示不是靠极小概率才能命中；尾部随机扩展长度以覆盖 80 字截断。
     */
    private val pickupRaw: Arb<String?> = Arb.list(
        Arb.int(0, EDGE_CHARS.size + RAW_PREFIXES.size - 1),
        0..96,
    ).map { parts ->
        if (parts.isEmpty()) {
            null
        } else {
            buildString {
                append(RAW_PREFIXES[Math.floorMod(parts[0], RAW_PREFIXES.size)])
                for (i in 1 until parts.size) {
                    append(EDGE_CHARS[Math.floorMod(parts[i], EDGE_CHARS.size)])
                }
            }
        }
    }

    private val item: Arb<ExpressItem> = Arb.list(
        Arb.int(-1_000_000, 1_000_000),
        10..10,
    ).map(::itemFrom)

    private val itemList: Arb<List<ExpressItem>> = Arb.list(item, 0..14)

    private val status: Arb<ExpressStatus> =
        Arb.int(0, statuses.lastIndex).map { statuses[it] }

    private val filter: Arb<ParcelFilter> =
        Arb.int(0, ParcelFilter.entries.lastIndex).map { ParcelFilter.entries[it] }

    private val paginationPlan: Arb<PaginationPlan> = Arb.list(
        Arb.list(Arb.int(), 1..36),
        1..24,
    ).map { rawPages ->
        val platform = if (Math.floorMod(rawPages[0][0], 2) == 0) Platform.PDD else Platform.TAOBAO
        val hint = if (platform == Platform.PDD) 20 else 10
        val pages = if (Math.floorMod(rawPages[0][0] ushr 11, 4) == 0) {
            // 强制一类深分页：101 页都有全新键，通用仓储必须恰取 100 页并标记 truncated，不能静默截断。
            List(101) { pageIndex ->
                List(hint) { itemIndex ->
                    val serial = pageIndex * hint + itemIndex
                    val edge = CODE_SAMPLES[Math.floorMod(serial + rawPages[0].getOrElse(1) { 0 }, CODE_SAMPLES.size)]
                    ExpressItem(
                        id = "deep-$serial",
                        platform = platform,
                        station = "驿站-$serial",
                        trackingNo = "WAY-DEEP-$serial",
                        pickupCode = edge,
                        pickupCodeSource = if (serial % 2 == 0) platform else null,
                        summary = "商品-$serial",
                        status = statuses[Math.floorMod(serial + rawPages[0].getOrElse(2) { 0 }, statuses.size)],
                        arrivedAt = serial.toLong(),
                    )
                }
            }
        } else {
            rawPages.mapIndexed { pageIndex, seed ->
                // 空页、短页、恰好一页、超长页都从任意整数派生，专门覆盖停止条件的每个边界。
                val count = when (Math.floorMod(seed[0], 8)) {
                    0 -> 0
                    1 -> 1
                    2 -> hint - 1
                    3 -> hint
                    4 -> hint + 1
                    else -> 2 + Math.floorMod(seed[0] ushr 5, hint + 1)
                }
                List(count) { itemIndex ->
                    val fields = List(10) { field ->
                        seed[Math.floorMod(itemIndex * 13 + field * 5 + pageIndex * 7, seed.size)] +
                            itemIndex * 31 + field * 17 + pageIndex * 19
                    }
                    // 仓储约定适配器已归属请求平台；normalize 的兜底另由固定回归覆盖。
                    itemFrom(fields).copy(platform = platform)
                }
            }
        }
        PaginationPlan(platform, pages)
    }

    private val identityExpiryRaw: Arb<Long?> = Arb.list(
        Arb.long(-2_000_000_000L, 300_000_000_000L),
        0..1,
    ).map { it.firstOrNull() }

    private val accountPlatform: Arb<Platform> =
        Arb.int(0, platforms.lastIndex).map { platforms[it] }

    private val accountId: Arb<String> =
        Arb.list(Arb.int(0, 1_000_000), 7..7).map(::alphaText)

    private val opaqueToken: Arb<String> =
        Arb.list(Arb.int(0, 100_000), 12..12).map(::alphaText)

    // ---------------------------------------------------------------------
    // 1. 取件码清洗：只保留真实可见 ASCII 码，清洗幂等且正域完整。
    //    防回归：***、半脱敏码、中文过期提示、控制字符被当成条码。
    // ---------------------------------------------------------------------

    @Test
    fun `usable pickup code is exactly visible unmasked ASCII and sanitization is idempotent`() =
        forAll(pickupRaw) { raw ->
            val code = ParcelPickupPolicy.usableCode(raw)
            assertEquals("清洗必须幂等", code, ParcelPickupPolicy.usableCode(code))

            val trimmed = raw?.trim()
            val shouldExist = !trimmed.isNullOrEmpty() &&
                "***" !in trimmed &&
                trimmed.all { it.code in 0x20..0x7E }
            assertEquals("可用性只取决于去首尾空白后的内容", shouldExist, code != null)

            if (code != null) {
                assertEquals(trimmed, code)
                assertTrue(code.isNotEmpty())
                assertTrue(code.all { it.code in 0x20..0x7E })
                assertTrue("半脱敏或全脱敏码绝不可用", "***" !in code)
                assertEquals("码周围补空白后 roundtrip 不变", code, ParcelPickupPolicy.usableCode(" \t$code\n"))
            }
        }

    // ---------------------------------------------------------------------
    // 2. 平台提示与条码分流：过期/出示证件文案不能进条码，但原因必须完整保留（最多 80 字）。
    // ---------------------------------------------------------------------

    @Test
    fun `platform hint is never a barcode and preserves the expiry reason within its display bound`() =
        forAll(pickupRaw) { raw ->
            val code = ParcelPickupPolicy.usableCode(raw)
            val notice = ParcelPickupPolicy.unavailableNotice(raw)
            val trimmed = raw?.trim()

            if (trimmed.isNullOrEmpty() || trimmed.none { it.code > 0x7E }) {
                assertNull("空白、掩码和纯 ASCII 没有平台提示", notice)
            } else {
                assertEquals("平台提示：${trimmed.take(80)}", notice)
                assertNotNull(notice)
                val shown = notice!!
                assertTrue(shown.startsWith("平台提示："))
                assertTrue("截断只能发生在 80 字之后", shown.endsWith(trimmed.take(80)))
                assertNull("前缀和中文提示整体不可被当作取件码", code)
                assertNull(ParcelPickupPolicy.usableCode(shown))
            }
            if (notice != null) assertNull("展示为提示的值不能同时成为条码", code)
            if (code != null) assertNull("真码不能再带平台提示", notice)
        }

    // ---------------------------------------------------------------------
    // 3. 拼多多身份码有效期：秒/毫秒与绝对/相对时间不能混算，非法值产生 null 而不是假到期。
    // ---------------------------------------------------------------------

    @Test
    fun `pdd identity expiry resolves unit ambiguity deterministically without inventing invalid deadlines`() =
        forAll(
            identityExpiryRaw,
            Arb.long(0L, 5_000_000_000_000L),
        ) { raw, now ->
            val actual = PddAdapter.normalizeIdentityExpiry(raw, now)
            when {
                raw == null -> assertNull("缺失截止时间不能由当前时间伪造", actual)
                raw <= 0L -> assertNull("零和负时间都不是截止时间", actual)
                raw >= 100_000_000_000L -> assertEquals("已是毫秒时间戳，不能再次放大", raw, actual)
                raw >= 1_000_000_000L -> assertEquals("Unix 秒必须换算为毫秒", raw * 1000L, actual)
                raw >= 100_000L -> assertEquals("大的相对值按毫秒偏移", now + raw, actual)
                else -> assertEquals("小的相对值按秒偏移", now + raw * 1000L, actual)
            }
            if (raw != null && raw > 0L && raw < 1_000_000_000L) {
                assertTrue("相对有效期必须严格位于当前时刻之后", actual!! > now)
            }
        }

    // ---------------------------------------------------------------------
    // 4. 拼多多取件文本：去掉标签后要么是真码，要么保留原文为提示；掩码和控制字符永不漏过。
    // ---------------------------------------------------------------------

    @Test
    fun `pdd pickup text splits into a usable code or its original hint but never both or neither when nonblank`() =
        forAll(pickupRaw) { raw ->
            val extracted = PddAdapter.extractPickupText(raw)
            val normalized = extracted?.let(ParcelPickupPolicy::usableCode)
            val acceptedAsCode = extracted != null && PddAdapter.isDisplayablePickupCode(extracted)
            assertEquals("适配器可展示判断与统一清洗必须同口径", normalized != null, acceptedAsCode)
            val hint = PddAdapter.pickupHint(raw)

            when {
                normalized != null -> {
                    assertEquals(extracted, normalized)
                    assertNull("去掉标签后是真码就不能再当提示", hint)
                }
                hint != null -> {
                    assertEquals("提示保留整个去空白后的原文，不去掉前缀", raw!!.trim(), hint)
                    assertNull(normalized)
                    assertNull("提示永远不能绘制成条码", ParcelPickupPolicy.usableCode(hint))
                }
                else -> {
                    assertTrue("只有 null 或纯空白才能既无真码也无提示", raw == null || raw.trim().isEmpty())
                    assertNull(normalized)
                }
            }
        }

    // ---------------------------------------------------------------------
    // 5. 状态合并是全序格上的最大值：交换、结合、幂等，签收 > 待取 > 运输 > 超时 > 未知。
    //    防回归：后到的运输中/未知把已待取或已签收降级。
    // ---------------------------------------------------------------------

    @Test
    fun `status merge is an idempotent commutative associative maximum with signed-off dominance`() =
        forAll(status, status, status) { a, b, c ->
            val expected = listOf(a, b, c).maxByOrNull(::statusRank)
            assertEquals("逐对合并取优先级更高者", expected, ParcelMergePolicy.mergeStatus(ParcelMergePolicy.mergeStatus(a, b), c))
            assertEquals("交换律", ParcelMergePolicy.mergeStatus(a, b), ParcelMergePolicy.mergeStatus(b, a))
            assertEquals(
                "结合律",
                ParcelMergePolicy.mergeStatus(ParcelMergePolicy.mergeStatus(a, b), c),
                ParcelMergePolicy.mergeStatus(a, ParcelMergePolicy.mergeStatus(b, c)),
            )
            assertEquals("幂等", a, ParcelMergePolicy.mergeStatus(a, a))
            for (s in statuses) {
                if (a == ExpressStatus.PICKED) assertEquals("已签收不可被任何来源降级", a, ParcelMergePolicy.mergeStatus(a, s))
                if (a == ExpressStatus.WAIT_PICKUP) {
                    assertTrue("在站待取不能被运输中/超时/未知覆盖", ParcelMergePolicy.mergeStatus(a, s) in setOf(a, ExpressStatus.PICKED))
                }
            }
        }

    // ---------------------------------------------------------------------
    // 6. 合并/去重：保留首次出现顺序，跨平台同运单绝不合并；同组只补空，码取首个可用，状态取最大。
    //    防回归：重复运单重复计数、后到的驿站/地址/取件码覆盖首个有效值、脱敏码残留。
    // ---------------------------------------------------------------------

    @Test
    fun `dedupe preserves first-seen order and folds each platform identity like a left fold`() =
        forAll(itemList) { input ->
            val result = ParcelMergePolicy.dedupe(input)
            val expectedKeys = input.mapNotNull(ParcelMergePolicy::keyOf).distinct()
            val groups = input.filter { ParcelMergePolicy.keyOf(it) != null }.groupBy { ParcelMergePolicy.keyOf(it)!! }

            assertEquals("键序列恰为首次出现顺序；跨平台前缀不同即保留两份", expectedKeys, result.mapNotNull(ParcelMergePolicy::keyOf))
            assertEquals(expectedKeys.size, result.size)
            assertEquals("去重幂等", result, ParcelMergePolicy.dedupe(result))
            assertTrue("每个输出（包括无重复的单条）都必须清洗取件码", result.all { ParcelPickupPolicy.usableCode(it.pickupCode) == it.pickupCode })

            for ((key, members) in groups) {
                val merged = result.single { ParcelMergePolicy.keyOf(it) == key }
                val firstUsableCode = members.firstNotNullOfOrNull { ParcelPickupPolicy.usableCode(it.pickupCode) }
                assertEquals("id 取首个非空白，否则保留最后一次补入值", firstNonBlank(members) { it.id } ?: members.last().id, merged.id)
                assertEquals("驿站名只由先到的非空白值补齐，不被后到值覆盖", firstNonBlank(members) { it.station } ?: members.last().station, merged.station)
                assertEquals(
                    "地址只由先到的非空白值补齐",
                    members.firstOrNull { !it.stationAddress.isNullOrBlank() }?.stationAddress ?: members.last().stationAddress,
                    merged.stationAddress,
                )
                assertEquals("组内取首个可用码，忽略掩码和提示后再看后项", firstUsableCode, merged.pickupCode)
                assertEquals("组状态等于各副本状态的最大值", members.map { it.status }.maxByOrNull(::statusRank), merged.status)
            }
        }

    // ---------------------------------------------------------------------
    // 7. 三分区与计数：待取/运输中(含未知)/已签收(含超时)互斥且覆盖全量，顺序与 ALL 一致。
    //    防回归：未知/超时漏出 tab、合并后计数与实际列表不一致。
    // ---------------------------------------------------------------------

    @Test
    fun `reduced state keeps merged order and three filters form an exact partition of all parcels`() =
        forAll(itemList, filter) { input, selectedFilter ->
            val states = platforms.associateWith { platform ->
                // 真实归约按平台固定顺序拼接；显式投递保留这一入口。
                platformState(platform).copy(items = input.filter { it.platform == platform })
            }
            val expected = ParcelMergePolicy.dedupe(platforms.flatMap { states.getValue(it).items })
            val state = ParcelUiState(platforms = states, selectedFilter = selectedFilter).reduced()

            assertEquals("全量先归并再去重，不受当前 tab 影响", expected, state.allItems)
            assertEquals("当前 tab 只是全量的稳定子序列", ParcelMergePolicy.filter(expected, selectedFilter), state.items)
            assertEquals(expected.size, state.counts.total)

            val waiting = ParcelMergePolicy.filter(expected, ParcelFilter.WAIT_PICKUP)
            val moving = ParcelMergePolicy.filter(expected, ParcelFilter.IN_TRANSIT)
            val done = ParcelMergePolicy.filter(expected, ParcelFilter.PICKED)
            assertEquals("ALL 不得过滤", expected, ParcelMergePolicy.filter(expected, ParcelFilter.ALL))
            assertEquals("三个 tab 大小之和等于全量，无重复归属", expected.size, waiting.size + moving.size + done.size)
            assertEquals(
                "三个 tab 的键并集等于全量键，无遗漏",
                expected.mapNotNull(ParcelMergePolicy::keyOf).toSet(),
                (waiting + moving + done).mapNotNull(ParcelMergePolicy::keyOf).toSet(),
            )
            assertTrue(waiting.all { it.status == ExpressStatus.WAIT_PICKUP })
            assertTrue(moving.all { it.status == ExpressStatus.IN_TRANSIT || it.status == ExpressStatus.UNKNOWN })
            assertTrue(done.all { it.status == ExpressStatus.PICKED || it.status == ExpressStatus.TIMEOUT })

            assertEquals("WAIT_PICKUP 精确计数", waiting.size, state.counts.waitPickup)
            assertEquals("IN_TRANSIT 精确计数", expected.count { it.status == ExpressStatus.IN_TRANSIT }, state.counts.inTransit)
            assertEquals("PICKED 精确计数", expected.count { it.status == ExpressStatus.PICKED }, state.counts.picked)
            assertEquals("TIMEOUT 精确计数", expected.count { it.status == ExpressStatus.TIMEOUT }, state.counts.timeout)
            assertEquals("UNKNOWN 精确计数", expected.count { it.status == ExpressStatus.UNKNOWN }, state.counts.unknown)
            for (tab in ParcelFilter.entries) {
                val bucket = ParcelMergePolicy.filter(expected, tab)
                assertEquals("计数必须和实际渲染列表等长：$tab", bucket.size, state.counts.forFilter(tab))
            }
        }

    // ---------------------------------------------------------------------
    // 8. 分页聚合：请求从 1 连续；空页/无新增/短页/100 页安全上限恰在模型规定处停；
    //    成功结果等于已消费页的不同键并集，顺序稳定、无重复、无跨页遗漏。
    //    防回归：后端忽略 page 重复返回时空翻、边界页漏一条/多翻一页、跨页重复计数。
    // ---------------------------------------------------------------------

    @Test
    fun `paginated fetch consumes exactly the contract prefix and emits every new key once in order`() =
        forAll(paginationPlan) { plan ->
            val adapter = FakeAdapter(plan.platform)
            val requested = mutableListOf<Int>()
            adapter.onList = { _, page ->
                requested += page
                plan.pages.getOrElse(page - 1) { emptyList() }
            }
            val repository = ParcelRepository(mapOf(plan.platform to adapter))
            val result = repository.fetchExpressList(plan.platform, testCredential(plan.platform))
            val fetched = result.successValue()
            val metadata = (result as ParcelResult.Success).listMetadata
            val hint = if (plan.platform == Platform.PDD) 20 else 10

            val seen = HashSet<String>()
            var expectedCalls = 0
            var pageIndex = 0
            while (pageIndex < 100) {
                expectedCalls += 1
                val current = plan.pages.getOrElse(pageIndex) { emptyList() }
                if (current.isEmpty()) break
                var addedNew = false
                for (entry in current) {
                    val key = ParcelMergePolicy.keyOf(entry) ?: continue
                    if (seen.add(key)) addedNew = true
                }
                if (!addedNew) break
                if (current.size < hint) break
                pageIndex += 1
            }

            assertEquals("只在空页、无新键、短页或达到 100 页上限时停止", expectedCalls, requested.size)
            assertEquals("第一页起严格连续，不跳页不重复请求", (1..expectedCalls).toList(), requested)
            assertEquals("真实仓储调用次数与假适配器计数一致", requested.size, adapter.listCalls)
            assertEquals(ParcelListMetadata(expectedCalls, truncated = expectedCalls == 100), metadata)

            val consumed = plan.pages.take(expectedCalls)
            val expectedKeys = consumed.flatten().mapNotNull(ParcelMergePolicy::keyOf).distinct()
            assertEquals("已消费页所有新键各出现一次并保持首次出现顺序", expectedKeys, fetched.mapNotNull(ParcelMergePolicy::keyOf))
            assertEquals(expectedKeys.size, fetched.size)
            assertTrue("所有输出归属请求平台", fetched.all { it.platform == plan.platform })
            assertTrue("输出里的取件码都是可用码", fetched.all { ParcelPickupPolicy.usableCode(it.pickupCode) == it.pickupCode })
            assertEquals("返回列表自身再归并不得改变任何字段", fetched, ParcelMergePolicy.dedupe(fetched))
        }

    // ---------------------------------------------------------------------
    // 9. 仓储取码口径：可用码或可展示平台提示原样透传，掩码/空白/控制字符折叠为 null。
    //    防回归：把“取件码已过期”误画成条码，或清洗时把提示原因一起丢掉。
    // ---------------------------------------------------------------------

    @Test
    fun `pickup repository keeps exactly usable codes or nonempty notices and folds masks to null`() =
        forAll(pickupRaw) { raw ->
            val platform = Platform.PDD
            val expressId = "property-express"
            val adapter = FakeAdapter(platform)
            val returned = PickupCode(expressId = expressId, platform = platform, code = raw.orEmpty())
            adapter.onPickup = { _, _ -> returned }
            val repository = ParcelRepository(mapOf(platform to adapter))

            val actual = repository.fetchPickupCode(
                platform,
                testCredential(platform, token = "fixture-token"),
                testItem(platform, expressId, pickupCode = null),
            ).successValue()
            val usable = ParcelPickupPolicy.usableCode(raw)
            val notice = ParcelPickupPolicy.unavailableNotice(raw)

            if (usable != null || notice != null) {
                assertEquals("合法真码或平台提示必须原样保留给上层", returned, actual)
                assertTrue("可用码与非 ASCII 提示互斥", (usable == null) != (notice == null))
            } else {
                assertNull("空白、*** 占位、控制字符都不能变成取件码或提示", actual)
            }
            assertEquals(1, adapter.pickupCalls)
        }

    // ---------------------------------------------------------------------
    // 10. 账号边界：稳定身份相同则 token 轮换仍是同一账号；身份变化/平台不符/无稳定标识且 token 变化即换号。
    //     防回归：旧账号缓存串给新账号，或同账号刷新 token 被误清。
    // ---------------------------------------------------------------------

    @Test
    fun `account identity survives token rotation only for same platform and stable owner while changed owners never match`() =
        forAll(accountPlatform, accountId, opaqueToken) { platform, owner, token ->
            val fields = when (platform) {
                Platform.PDD -> listOf("pdd_user_id", "pdd_uin")
                Platform.TAOBAO -> listOf("unb", "mobile")
                Platform.JD -> listOf("pin")
                Platform.SF -> listOf("userId", "mobile")
            }
            val field = fields[Math.floorMod(token.hashCode(), fields.size)]
            val old = Credential(platform, token, mapOf(field to owner), capturedAt = 1L)
            val rotated = Credential(platform, "$token-rotated", mapOf(field to " $owner "), capturedAt = 2L)

            assertTrue("账号标识不随 token 轮换、空白与时间戳变化", ParcelAccountPolicy.sameAccount(platform, old, rotated))
            assertTrue("比较必须对称", ParcelAccountPolicy.sameAccount(platform, rotated, old))
            assertTrue("同凭据自反", ParcelAccountPolicy.sameAccount(platform, old, old.copy(capturedAt = 999L)))

            val wrongPlatform = platforms.first { it != platform }
            assertFalse("跨平台即使标识碰巧相等也绝不算同账号", ParcelAccountPolicy.sameAccount(wrongPlatform, old, rotated))
            val changedOwner = rotated.copy(extra = mapOf(field to "${owner}x"))
            assertFalse("稳定 owner 不同就是换号，即使 token 相同/仍非空", ParcelAccountPolicy.sameAccount(platform, old, changedOwner))

            val opaqueOld = Credential(platform, token, emptyMap(), capturedAt = 1L)
            val opaqueNew = Credential(platform, "$token-rotated", emptyMap(), capturedAt = 2L)
            assertTrue("无稳定标识时同一 token 仍为同账号", ParcelAccountPolicy.sameAccount(platform, opaqueOld, opaqueOld.copy(capturedAt = 9L)))
            assertFalse("无稳定标识时 token 已替换就无法证明同账号", ParcelAccountPolicy.sameAccount(platform, opaqueOld, opaqueNew))

            if (platform == Platform.JD) {
                val cookieOld = Credential(Platform.JD, "route=a; pt_pin=$owner; device=x", emptyMap(), capturedAt = 1L)
                val cookieNew = Credential(Platform.JD, "route=b; pin=$owner ; device=y", emptyMap(), capturedAt = 2L)
                assertTrue("京东 cookie 的 pt_pin 与 pin 必须识别为同一账号", ParcelAccountPolicy.sameAccount(Platform.JD, cookieOld, cookieNew))
                val otherCookie = cookieNew.copy(token = "route=b; pin=${owner}z ; device=y")
                assertFalse("cookie 中 owner 改变必须判为换号", ParcelAccountPolicy.sameAccount(Platform.JD, cookieOld, otherCookie))
            }
        }

    // ---------------------------------------------------------------------
    // 11. 身份码倒计时：向上取整、到期归零、无有效期不猜；tick 对齐整秒边界并逐拍严格递减。
    //     防回归：毫秒取整跳秒、过期仍显示剩余秒/旧码。
    // ---------------------------------------------------------------------

    @Test
    fun `identity countdown rounds up hits each second boundary and reaches zero without jumping`() =
        forAll(
            Arb.long(0L, 1_000_000_000_000L),
            Arb.long(-5_000L, 5_000L),
            Arb.int(0, 5),
        ) { now, delta, mode ->
            // mode 0 表示平台没有给有效期；其余生成本地到期前后最多 5 秒的边界。
            val expireAt = if (mode == 0) null else now + delta
            val seconds = ParcelCountdown.remainingSeconds(expireAt, now)
            if (expireAt == null) {
                assertNull("无有效期不能自行编造倒计时", seconds)
            } else {
                val remain = expireAt - now
                val expected = if (remain <= 0L) 0 else ((remain + 999L) / 1000L).toInt()
                assertEquals(expected, seconds)
                val remaining = seconds!!
                assertTrue(remaining >= 0)
                if (remain > 0L) {
                    assertTrue("仍在有效期内必须给出正剩余秒", remaining > 0)
                    val delay = ParcelCountdown.nextTickDelay(expireAt, now)
                    assertTrue("下一次唤醒必须在 1..1000ms 内", delay in 1L..1000L)
                    assertEquals("跨过这一拍只能少一秒，不能跳秒", remaining - 1, ParcelCountdown.remainingSeconds(expireAt, now + delay))
                    if (remain > 1L) {
                        assertTrue("时间单调前进时剩余秒不得增加", ParcelCountdown.remainingSeconds(expireAt, now + 1L)!! <= remaining)
                    }
                } else {
                    assertEquals("已到期或恰好到期都归零", 0, remaining)
                    assertEquals("已到期无需再唤醒", 0L, ParcelCountdown.nextTickDelay(expireAt, now))
                }
            }
        }

    // ---------------------------------------------------------------------
    // 私有生成器/模型辅助。
    // ---------------------------------------------------------------------

    private data class PaginationPlan(
        val platform: Platform,
        val pages: List<List<ExpressItem>>,
    )

    private fun <T> ParcelResult<T>.successValue(): T = when (this) {
        is ParcelResult.Success -> value
        is ParcelResult.Failure -> throw AssertionError("期望成功，实际为 ${error.kind}")
    }

    private fun statusRank(value: ExpressStatus): Int = when (value) {
        ExpressStatus.UNKNOWN -> 0
        ExpressStatus.TIMEOUT -> 1
        ExpressStatus.IN_TRANSIT -> 2
        ExpressStatus.WAIT_PICKUP -> 3
        ExpressStatus.PICKED -> 4
    }

    private fun <T> firstNonBlank(values: List<T>, selector: (T) -> String): String? =
        values.firstNotNullOfOrNull { value -> selector(value).takeIf { it.isNotBlank() } }

    private fun alphaText(values: List<Int>): String = buildString {
        values.forEach { append(ALPHA[Math.floorMod(it, ALPHA.length)]) }
    }

    /** 固定小池制造碰撞和平台交叉；空白值及掩码/提示样本保证合并边界不是偶发命中。 */
    private fun itemFrom(values: List<Int>): ExpressItem {
        fun at(index: Int): Int = values.getOrElse(index) { 0 }

        val platform = platforms[Math.floorMod(at(0), platforms.size)]
        val idSlot = Math.floorMod(at(1), 16)
        val id = when (idSlot) {
            0 -> ""
            1 -> " "
            2 -> "\t"
            else -> "id-${idSlot - 3}"
        }
        val trackingSlot = Math.floorMod(at(2), 16)
        val tracking = when (trackingSlot) {
            0 -> null
            1 -> ""
            2 -> "  "
            else -> "WAY-${trackingSlot - 3}"
        }
        val stationSlot = Math.floorMod(at(3), 8)
        val station = when (stationSlot) {
            0 -> ""
            1 -> " \t"
            else -> "驿站-${stationSlot - 2}"
        }
        val addressSlot = Math.floorMod(at(4), 8)
        val address = when (addressSlot) {
            0 -> null
            1 -> ""
            2 -> " \t"
            else -> "地址-${addressSlot - 3}"
        }
        val statusValue = statuses[Math.floorMod(at(5), statuses.size)]
        val pickupCode = CODE_SAMPLES[Math.floorMod(at(6), CODE_SAMPLES.size)]
        val summarySlot = Math.floorMod(at(7), 7)
        val summary = when (summarySlot) {
            0 -> null
            1 -> ""
            2 -> " \t"
            else -> "商品-${summarySlot - 3}"
        }
        val sourceSlot = Math.floorMod(at(8), platforms.size + 1)
        val source = if (sourceSlot == 0) null else platforms[sourceSlot - 1]
        val arrivedSlot = Math.floorMod(at(9), 4)
        val arrivedAt = if (arrivedSlot == 0) null else arrivedSlot * 1000L

        return ExpressItem(
            id = id,
            platform = platform,
            station = station,
            stationAddress = address,
            trackingNo = tracking,
            pickupCode = pickupCode,
            pickupCodeSource = source,
            summary = summary,
            status = statusValue,
            arrivedAt = arrivedAt,
        )
    }

    private companion object {
        val EDGE_CHARS = listOf(
            ' ', '\t', '\n', '\r', '*', '-', '.', '0', '5', '7', '9', 'A', 'Z', 'a', 'z',
            '\u0000', '\u001f', '\u007f', '取', '件', '码', '已', '过', '期', '，', '：', '…', '★', '中', '文',
        )

        val RAW_PREFIXES = listOf(
            "", " ", "\n", "取件码", "取件码 ", " 取件码  ", "取件码：", "取件码已过期，请重新获取",
            "取件出示单号后五位…", "***", "12***78", " 5-1-203 ",
        )

        val CODE_SAMPLES = listOf<String?>(
            null, "   ", "***", "12***78", "取件码已过期，请重新获取", "取件码 5-1-203",
            " 7-2-103 ", "A-12", "8-8-888", "\n5-1-203\t", "\u0000A-1",
        )

        const val ALPHA = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    }
}
