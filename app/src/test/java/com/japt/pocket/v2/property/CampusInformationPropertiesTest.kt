package com.japt.pocket.v2.property

import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.library.LibActionChoice
import com.japt.pocket.v2.data.library.LibActionField
import com.japt.pocket.v2.data.library.LibActionFieldType
import com.japt.pocket.v2.data.library.LibActionResult
import com.japt.pocket.v2.data.library.LibBorrowKind
import com.japt.pocket.v2.data.library.LibBorrowPage
import com.japt.pocket.v2.data.library.LibLoan
import com.japt.pocket.v2.data.library.LibParser
import com.japt.pocket.v2.data.library.LibRequestPolicy
import com.japt.pocket.v2.data.library.LibraryActionParser
import com.japt.pocket.v2.data.message.AffairCounts
import com.japt.pocket.v2.data.message.MessageCenterParser
import com.japt.pocket.v2.data.message.MessageCenterRefreshPolicy
import com.japt.pocket.v2.data.message.MessageCenterSnapshot
import com.japt.pocket.v2.data.message.PortalMessageItem
import com.japt.pocket.v2.data.message.UnifiedTodoItem
import com.japt.pocket.v2.data.notice.NoticeItem
import com.japt.pocket.v2.data.notice.NoticeRefreshOutcome
import com.japt.pocket.v2.data.notice.NoticeRefreshPolicy
import com.japt.pocket.v2.data.notice.NoticeRepository
import com.japt.pocket.v2.data.notice.ReadNoticeIdsSnapshot
import com.japt.pocket.v2.data.portal.CardField
import com.japt.pocket.v2.data.portal.CardSection
import com.japt.pocket.v2.data.portal.PortalOverviewParser
import com.japt.pocket.v2.data.wanxiao.SmsPendingCode
import com.japt.pocket.v2.data.wanxiao.SmsPendingStore
import com.japt.pocket.v2.data.wanxiao.SmsRequestTicket
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardTransaction
import com.japt.pocket.v2.data.zf.GradeCacheCommitter
import com.japt.pocket.v2.data.zf.GradeSnapshot
import com.japt.pocket.v2.data.zf.ZfGrade
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * 校园信息链路的属性测试：短信/一卡通账号代次、分页与缓存提交、图书馆解析与写操作、
 * 消息/公告合并及门户字段降级。所有输入均走纯逻辑或内存替身，不触网。
 */
class CampusInformationPropertiesTest {

    private val smallLists = Arb.list(Arb.int(0..1000), 0..14)
    private val noticeHttp = OkHttpClient()

    @Test
    fun `sms pending accepts only newer tickets and never crosses account or generation`() = forAll(smallLists) { ops ->
        val now = 1_000L
        val store = SmsPendingStore(clock = { now }, ttlMillis = 60_000L)
        val phones = listOf("13800000001", "13800000002", "13900000003")
        val tickets = mutableListOf<SmsRequestTicket>()
        var expected: SmsPendingCode? = null
        var generation = 0L
        var nextSeq = 0L
        var committedSeq = 0L

        for ((index, rawCode) in ops.withIndex()) {
            val code = rawCode + index * 37
            when (code % 5) {
                0 -> {
                    val ticket = store.beginRequest()
                    nextSeq += 1L
                    tickets += ticket
                    assertEquals(SmsRequestTicket(nextSeq, generation), ticket)
                }

                1, 2 -> if (tickets.isNotEmpty()) {
                    val ticket = tickets[(code / 5) % tickets.size]
                    val phone = phones[(code / 7) % phones.size]
                    val sessionId = "session-${code % 4}"
                    val appKey = "app-${code % 2}"
                    val host = if (code % 2 == 0) "app-a.example" else "app-b.example"
                    val shouldAccept = ticket.generation == generation && ticket.seq >= committedSeq
                    assertEquals(
                        shouldAccept,
                        store.commit(ticket, phone, sessionId, appKey, host),
                    )
                    if (shouldAccept) {
                        committedSeq = ticket.seq
                        expected = SmsPendingCode(phone, sessionId, appKey, now, host)
                    }
                }

                3 -> {
                    store.clear()
                    generation += 1L
                    committedSeq = nextSeq
                    expected = null
                }

                4 -> {
                    val phone = phones[(code / 11) % phones.size]
                    val wanted = expected
                    val actual = store.usable(phone)
                    if (wanted != null && phone == wanted.phone) assertEquals(wanted, actual) else assertNull(actual)
                }
            }
        }

        for (phone in phones + "13700000000") {
            val wanted = expected
            val actual = store.usable(phone)
            if (wanted != null && wanted.phone == phone) assertEquals(wanted, actual) else assertNull(actual)
        }
        assertTrue(generation >= 0L && nextSeq >= committedSeq)
    }

    @Test
    fun `sms pending expires exactly at the ttl and is only usable for its own phone`() = forAll(
        Arb.int(-15_000..90_000),
        Arb.int(1..2),
    ) { elapsed, ownerChoice ->
        val start = 2_000_000L
        var now = start
        val store = SmsPendingStore(clock = { now }, ttlMillis = 60_000L)
        val owner = if (ownerChoice == 1) "13800000001" else "13800000002"
        val other = if (ownerChoice == 1) "13800000002" else "13800000001"
        val ticket = store.beginRequest()
        assertTrue(store.commit(ticket, owner, "session", "app"))

        now = start + elapsed
        val expected = if (elapsed in 0..60_000) SmsPendingCode(owner, "session", "app", start) else null
        assertEquals(expected, store.usable(owner))
        assertNull(store.usable(other))
    }

    @Test
    fun `campus card cache tag stays stable across trim and isolated between phones`() = forAll(
        Arb.list(Arb.int(0..9), 8..8),
        Arb.list(Arb.int(0..9), 8..8),
    ) { firstDigits, secondDigits ->
        val first = "138" + firstDigits.joinToString("")
        val second = "139" + secondDigits.joinToString("")
        val firstTag = WanxiaoCardRepository.accountTagFor(first)
        val secondTag = WanxiaoCardRepository.accountTagFor(second)

        assertTrue(firstTag.isNotBlank())
        assertEquals(firstTag, WanxiaoCardRepository.accountTagFor("  $first\t"))
        if (first.trim() != second.trim()) {
            assertNotEquals(firstTag, secondTag)
            assertNotEquals(
                WanxiaoCardRepository.cacheKeyForTag(firstTag),
                WanxiaoCardRepository.cacheKeyForTag(secondTag),
            )
        }
    }

    @Test
    fun `trade paging follows offsets stops on repeated or short pages and exposes the page cap`() = forAll(
        Arb.int(2..6),
        Arb.int(2..6),
        Arb.list(Arb.int(0..90), 0..8),
    ) { maxPages, pageSize, pageCodes ->
        val pages = pageCodes.take(maxPages + 1).map { code ->
            val length = when (code % 6) {
                0 -> 0
                1 -> pageSize - 1
                else -> pageSize
            }
            List(length) { position ->
                val idNumber = (code / 6 + position * 3) % 12
                WanxiaoCardTransaction(
                    id = "trade-$idNumber",
                    title = "交易$idNumber",
                    timeText = "2026-01-${(idNumber % 9) + 1}",
                    amountYuan = position.toDouble(),
                    isIncome = position % 2 == 0,
                )
            }
        }

        var calls = 0
        val offsets = mutableListOf<Int>()
        val result = WanxiaoCardRepository.collectTradePages(pageSize, maxPages) { beginIndex, count ->
            offsets += beginIndex
            assertEquals(pageSize, count)
            val pageIndex = calls
            calls += 1
            pages.getOrElse(pageIndex) { emptyList() }
        }

        val expectedItems = mutableListOf<WanxiaoCardTransaction>()
        val seenIds = hashSetOf<String>()
        val seenPages = hashSetOf<List<String>>()
        var fetched = 0
        var reachedLimit = false
        while (fetched < maxPages) {
            val page = pages.getOrElse(fetched) { emptyList() }
            fetched += 1
            if (page.isEmpty()) break
            val ids = page.map { it.id }
            val hasNewId = ids.any { it !in seenIds }
            if (!seenPages.add(ids) || !hasNewId) break
            expectedItems += page
            seenIds += ids
            if (page.size < pageSize) break
            if (fetched == maxPages) reachedLimit = true
        }

        assertEquals((0 until calls).map { it * pageSize }, offsets)
        assertEquals(calls, result.pagesFetched)
        assertEquals(expectedItems, result.items)
        assertEquals(reachedLimit, result.reachedPageLimit)
        assertTrue(result.pagesFetched <= maxPages)
    }

    @Test
    fun `recent trades keep the first duplicate sort newest first and cap at fifty`() = forAll(
        Arb.list(Arb.int(0..80), 0..80),
    ) { codes ->
        val collected = codes.mapIndexed { index, code ->
            WanxiaoCardTransaction(
                id = "id-${code % 37}",
                title = "t$index",
                timeText = "2026-01-${(code % 12).toString().padStart(2, '0')}",
                amountYuan = index.toDouble(),
                isIncome = index % 2 == 0,
            )
        }
        val expected = collected.distinctBy { it.id }.sortedByDescending { it.timeText }.take(50)
        val actual = WanxiaoCardRepository.mergeRecentTrades(collected)

        assertEquals(expected, actual)
        assertTrue(actual.size <= 50)
        assertEquals(actual.size, actual.map { it.id }.distinct().size)
        assertEquals(actual.map { it.timeText }.sortedDescending(), actual.map { it.timeText })
    }

    @Test
    fun `grade cache commit rolls back every write on failure or stale selection`() = forAll(
        Arb.int(1..6),
        Arb.list(Arb.int(0..20), 1..6),
        Arb.int(0..19),
        Arb.int(0..63),
    ) { requestedSize, rawKeys, mode, existingMask ->
        val keys = rawKeys.distinct().take(requestedSize).map { "grades_key_$it" }
        val plan = keys.mapIndexed { index, key ->
            key to GradeSnapshot(
                xnm = "2024",
                xqm = "3",
                grades = listOf(ZfGrade(name = "new-course-$index")),
            )
        }
        val original = hashMapOf<String, GradeCacheCommitter.CachedGradeSnapshot>()
        for (index in keys.indices) {
            if (existingMask and (1 shl index) != 0) {
                original[keys[index]] = GradeCacheCommitter.CachedGradeSnapshot(
                    GradeSnapshot("old", "", listOf(ZfGrade(name = "old-$index"))),
                    10L + index,
                )
            }
        }
        val cache = HashMap(original)
        val failAt = if (mode % 2 == 1) (mode / 2) % plan.size + 1 else Int.MAX_VALUE
        val staleAt = if (mode % 4 >= 2) (mode / 5) % (plan.size + 1) else Int.MAX_VALUE
        var writes = 0
        val committer = GradeCacheCommitter(
            read = { key -> cache[key] },
            write = { key, snapshot, now ->
                writes += 1
                // 只让一次正向写入失败；回滚时的恢复写入必须允许正常执行。
                if (snapshot.xnm == "2024" && writes == failAt) {
                    error("injected cache write failure")
                }
                cache[key] = GradeCacheCommitter.CachedGradeSnapshot(snapshot, now)
            },
            remove = { key -> cache.remove(key) },
        )

        val now = 9_000L
        val result = committer.commit(plan, now) { writes < staleAt }
        val expectedSuccess = failAt > plan.size && staleAt > plan.size
        assertEquals(expectedSuccess, result.isSuccess)
        if (expectedSuccess) {
            val expected = HashMap(original)
            for ((key, snapshot) in plan) {
                expected[key] = GradeCacheCommitter.CachedGradeSnapshot(snapshot, now)
            }
            assertEquals(expected, cache)
            assertNull(result.exceptionOrNull())
        } else {
            assertEquals(original, cache)
            assertNotNull(result.exceptionOrNull())
        }
    }

    @Test
    fun `renew chooses one same-origin action and never auto retries writes`() = forAll(
        Arb.int(0..7),
        Arb.int(0..3),
        Arb.int(0..3),
        Arb.list(Arb.int(0..5), 2..2),
    ) { urlIndex, barcodeChoice, argChoice, retryModes ->
        val base = "https://lib.example.edu"
        val urls = listOf(
            "",
            "/opac/loan/renew?id=1",
            "$base/opac/loan/renew?id=2",
            "https://evil.example/opac/loan/renew?id=3",
            "//evil.example/opac/loan/renew?id=4",
            "http://lib.example.edu/opac/loan/renew?id=5",
            "https://user:pass@lib.example.edu/opac/loan/renew?id=6",
            "  /opac/loan/renew?id=7  ",
        )
        val rawUrl = urls[urlIndex]
        val barcode = if (barcodeChoice % 2 == 0) "B-1" else "  "
        val renewArg = if (argChoice % 2 == 0) "R-1" else ""
        val loan = LibLoan(title = "书", barcode = barcode, renewArg = renewArg, renewUrl = rawUrl)
        val plan = LibRequestPolicy.renewPlan(loan, base)

        when (urlIndex) {
            0 -> {
                val id = renewArg.takeIf { it.isNotBlank() } ?: barcode.takeIf { it.isNotBlank() }
                if (id == null) {
                    assertNull(plan)
                } else {
                    assertNotNull(plan)
                    assertEquals("POST", plan!!.method)
                    assertEquals("$base/opac/loan/renew", plan.url)
                    assertEquals(mapOf("barcode" to id), plan.fields)
                }
            }

            1, 2, 7 -> {
                assertNotNull(plan)
                assertEquals("GET", plan!!.method)
                assertTrue(plan.url.startsWith("$base/"))
                assertFalse(plan.url.contains("evil.example"))
                assertFalse(plan.url.contains("user:pass"))
                assertTrue(plan.fields.isEmpty())
            }

            else -> assertNull(plan)
        }

        val methods = listOf("GET", "get", " get ", "POST", "", "DELETE")
        for (code in retryModes) {
            val isRenew = code % 2 == 0
            val method = methods[(code / 2 + urlIndex) % methods.size]
            val expected = !isRenew && method.trim().equals("GET", ignoreCase = true)
            assertEquals(expected, LibRequestPolicy.canAutoRetry(method, isRenew))
        }
    }

    @Test
    fun `library outcome ignores keywords in comments or scripts and never guesses success`() = forAll(
        Arb.int(0..6),
        Arb.int(0..13),
        Arb.int(0..4),
        Arb.int(0..9),
    ) { successChoice, failureChoice, hiddenChoice, httpChoice ->
        val successWords = listOf("预约成功", "预借成功", "借书成功", "操作成功", "提交成功", "已成功")
        val failureWords = listOf(
            "预约失败", "预借失败", "操作失败", "提交失败", "不能预约", "不能预借", "不可用",
            "已满", "超过", "无效", "错误", "未被借出", "不可配送",
        )
        val httpCodes = listOf(200, 204, 299, 300, 399, 400, 401, 403, 500, 0)
        val visibleSuccess = if (successChoice == 0) "" else successWords[successChoice - 1]
        val visibleFailure = if (failureChoice == 0) "" else failureWords[failureChoice - 1]
        val hidden = when (hiddenChoice) {
            1 -> "<!-- 操作成功 -->"
            2 -> "<script>var hint = '预约成功';</script>"
            3 -> "<!-- 提交失败 -->"
            4 -> "<p>请稍候</p>"
            else -> ""
        }
        val html = "<html><body><p>$visibleSuccess</p><p>$visibleFailure</p>$hidden</body></html>"
        val result = LibraryActionParser.parseOutcome(html, httpCodes[httpChoice])

        val expected = when {
            visibleSuccess.isNotEmpty() -> "success"
            visibleFailure.isNotEmpty() -> "rejected"
            httpCodes[httpChoice] !in 200..399 -> "rejected"
            else -> "pending"
        }
        when (expected) {
            "success" -> assertTrue(result is LibActionResult.Success)
            "rejected" -> assertTrue(result is LibActionResult.Rejected)
            else -> assertTrue(result is LibActionResult.Pending)
        }
        when (result) {
            is LibActionResult.Success -> assertTrue(result.message.isNotBlank())
            is LibActionResult.Rejected -> assertTrue(result.message.isNotBlank())
            is LibActionResult.Pending -> assertTrue(result.message.isNotBlank())
        }
    }

    @Test
    fun `malformed borrow html never yields an empty form or invented field names`() = forAll(
        Arb.list(Arb.int(0..15), 0..22),
        Arb.int(0..2),
    ) { chunkIndices, kindIndex ->
        val tokens = listOf(
            "<form name=\"reservationForm\" action=\"/opac/reservation/doReservation\" method=\"post\">",
            "<form name=prelendForm action=/opac/prelend/doPrelend>",
            "<form id='renewForm' action=''>",
            "<input type='hidden' name='token' value='abc'>",
            "<input name=\"barcode\" value=\"B-1\" required>",
            "<input name=feeno value=std>",
            "<select name=bookService><option value=getBook>到馆取书</option></select>",
            "<select name=specLocal><option value='loc'>地点</option></select>",
            "<textarea name=sendRemark>备注</textarea>",
            "specBookLocation = true;\nisCanSendBook = true;\nisPrelendGetBook = true;\n",
            "new PrelendLocal('lib', 'loc', '地点')",
            "new Express('SF', '12')",
            "<input name=\"",
            "<select name= ><option value=x>",
            "</form>",
            "<!-- 破碎注释",
        )
        val html = chunkIndices.joinToString("") { tokens[it] }
        val kind = LibBorrowKind.values()[kindIndex]
        val page = LibraryActionParser.parseForm(html, kind, barcode = if (kindIndex == 1) "B-9" else "")

        assertEquals(kind, page.kind)
        assertTrue(page.message.isNotBlank())
        when (page) {
            is LibBorrowPage.Form -> {
                assertTrue(page.actionUrl.isNotBlank())
                assertTrue(page.method.isNotBlank())
                assertTrue(page.fields.isNotEmpty() || page.hidden.isNotEmpty())
                assertTrue(page.fields.all { it.name.isNotBlank() })
                assertEquals(page.fields.size, page.fields.map { it.name }.distinct().size)
                assertTrue(page.hidden.keys.all { it.isNotBlank() })
                if (kind == LibBorrowKind.PRELEND) {
                    assertTrue(page.fields.any { it.name == "bookService" && it.options.isNotEmpty() })
                }
            }

            is LibBorrowPage.Unavailable -> assertTrue(page.message.isNotBlank())
            else -> error("parseForm must not produce ${page::class.simpleName}")
        }
    }

    @Test
    fun `reservation rejects blank barcode and submits only original hidden plus selected fields`() = forAll(
        Arb.int(0..3),
        Arb.int(0..3),
    ) { barcodeChoice, remarkChoice ->
        val inputs = listOf("", "   ", "B-001", "另一本")
        val provided = inputs[barcodeChoice]
        val remark = inputs[remarkChoice]
        val hidden = linkedMapOf("token" to "signed-token", "csrf" to "c-1")
        val form = LibBorrowPage.Form(
            kind = LibBorrowKind.RESERVATION,
            message = "确认预约信息",
            actionUrl = "/opac/reservation/doReservation",
            method = "POST",
            hidden = hidden,
            fields = listOf(
                LibActionField("barcode", "图书条码", LibActionFieldType.TEXT, value = "DEFAULT", required = true),
                LibActionField("remark", "备注", LibActionFieldType.TEXT, value = "", required = false),
            ),
        )
        val values = mapOf("barcode" to provided, "remark" to remark)
        val error = LibraryActionParser.submissionError(form, values)
        val payload = LibraryActionParser.buildSubmissionPayload(form, values)

        assertEquals(provided.isBlank(), error != null)
        for ((key, value) in hidden) assertEquals(value, payload[key])
        if (provided.isNotBlank()) assertEquals(provided, payload["barcode"]) else assertFalse(payload.containsKey("barcode"))
        assertEquals(remark, payload["remark"])
        val expectedKeys = mutableSetOf("token", "csrf", "remark")
        if (provided.isNotBlank()) expectedKeys += "barcode"
        assertEquals(expectedKeys, payload.keys)
    }

    @Test
    fun `prelend validates only the selected delivery mode and maps that mode into flags`() = forAll(
        Arb.list(Arb.int(0..20), 6..6),
    ) { codes ->
        val services = listOf("getBook", "specBookLocation", "sendBook", "bogus")
        val locals = listOf("", "locA", " locA ", "bad", "locB")
        val fees = listOf("", "std", " std ", "bad")
        val contacts = listOf("", "张三", "   ")
        val service = services[codes[0] % services.size]
        val local = locals[codes[1] % locals.size]
        val fee = fees[codes[2] % fees.size]
        val contact = contacts[codes[3] % contacts.size]
        val phone = contacts[codes[4] % contacts.size]
        val address = contacts[codes[5] % contacts.size]
        val hidden = linkedMapOf("token" to "signed-token")
        val form = LibBorrowPage.Form(
            kind = LibBorrowKind.PRELEND,
            message = "确认预借信息",
            actionUrl = "/opac/prelend/doPrelend/B-1",
            method = "POST",
            hidden = hidden,
            fields = listOf(
                LibActionField(
                    "bookService", "取书方式", LibActionFieldType.CHOICE, value = "getBook",
                    options = listOf(
                        LibActionChoice("getBook", "到馆取书"),
                        LibActionChoice("specBookLocation", "指定地点取书"),
                        LibActionChoice("sendBook", "送书上门"),
                    ),
                    required = true,
                ),
                LibActionField(
                    "specLocal", "取书地点", LibActionFieldType.SELECT, value = "locA",
                    options = listOf(LibActionChoice("locA", "A馆"), LibActionChoice("locB", "B馆")),
                    required = true,
                ),
                LibActionField(
                    "feeno", "快递方式", LibActionFieldType.CHOICE, value = "std",
                    options = listOf(LibActionChoice("std", "标准快递")),
                    required = true,
                ),
                LibActionField("linkMan", "联系人", LibActionFieldType.TEXT, required = true),
                LibActionField("phoneCode", "联系电话", LibActionFieldType.TEXT, required = true),
                LibActionField("sendSite", "送书地址", LibActionFieldType.TEXT, required = true),
                LibActionField("sendRemark", "备注", LibActionFieldType.TEXT, required = false),
            ),
            expressFees = mapOf("std" to "8.00"),
        )
        val values = mapOf(
            "bookService" to service,
            "specLocal" to local,
            "feeno" to fee,
            "linkMan" to contact,
            "phoneCode" to phone,
            "sendSite" to address,
            "sendRemark" to " 放门口 ",
        )
        val expectedValid = when (service) {
            "getBook" -> true
            "specBookLocation" -> local.trim() in setOf("locA", "locB")
            "sendBook" -> fee.trim() == "std" && contact.isNotBlank() && phone.isNotBlank() && address.isNotBlank()
            else -> false
        }
        val error = LibraryActionParser.submissionError(form, values)
        val payload = LibraryActionParser.buildSubmissionPayload(form, values)

        assertEquals(expectedValid, error == null)
        for ((key, value) in hidden) assertEquals(value, payload[key])
        val allowedExtras = setOf(
            "locationFlag", "expFlag", "locationCode", "linkMan", "phoneCode", "sendSite",
            "sendRemark", "expFeecode", "expFee",
        )
        assertTrue((payload.keys - hidden.keys).all { it in allowedExtras })
        when (service) {
            "specBookLocation" -> {
                assertEquals("1", payload["locationFlag"])
                assertEquals("0", payload["expFlag"])
                assertEquals(local.trim(), payload["locationCode"])
                assertFalse(payload.containsKey("expFeecode"))
            }

            "sendBook" -> {
                assertEquals("0", payload["locationFlag"])
                assertEquals("1", payload["expFlag"])
                assertEquals(fee.trim(), payload["expFeecode"])
                assertEquals(if (fee.trim() == "std") "8.00" else "", payload["expFee"])
                assertEquals(contact.trim(), payload["linkMan"])
                assertEquals(phone.trim(), payload["phoneCode"])
                assertEquals(address.trim(), payload["sendSite"])
                assertEquals("放门口", payload["sendRemark"])
                assertFalse(payload.containsKey("locationCode"))
            }

            else -> {
                assertEquals("0", payload["locationFlag"])
                assertEquals("0", payload["expFlag"])
                assertFalse(payload.containsKey("locationCode"))
                assertFalse(payload.containsKey("expFeecode"))
            }
        }
    }

    @Test
    fun `library dates normalize to canonical range and are idempotent`() = forAll(
        Arb.list(Arb.int(0..15), 0..10),
    ) { codes ->
        val tokens = listOf(
            "2024", "2025", "-", ".", "/", "年", "月", "0", "1", "9", "12", "31", "32",
            "00", "abc", " ",
        )
        val raw = codes.joinToString("") { tokens[it] }
        val normalized = LibParser.normalizeDate(raw)
        if (normalized != null) {
            assertTrue(normalized.matches(Regex("20\\d{2}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])")))
            assertEquals(normalized, LibParser.normalizeDate(normalized))
        }
    }

    @Test
    fun `library date formatting pads fields for every valid calendar-shaped input`() = forAll(
        Arb.int(2000..2099),
        Arb.int(1..12),
        Arb.int(1..31),
        Arb.int(0..2),
    ) { year, month, day, style ->
        val expected = String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
        val raw = when (style) {
            0 -> String.format(Locale.US, "%04d%02d%02d", year, month, day)
            1 -> "$year-$month-$day"
            else -> "${year}年${month}月${day}日"
        }
        assertEquals(expected, LibParser.normalizeDate(raw))
        assertEquals(expected, LibParser.normalizeDate(expected))
    }

    @Test
    fun `renew result fails closed on unknown http and lets rejection beat success text`() = forAll(
        Arb.int(0..12),
        Arb.int(0..4),
        Arb.int(0..7),
    ) { failChoice, okChoice, httpChoice ->
        val failures = listOf(
            "不能续借", "不可续借", "无法续借", "续借失败", "已超期", "超期", "逾期", "被预约",
            "超过", "续借次数不足", "续借次数已用完", "失败",
        )
        val successes = listOf("续借成功", "已续借", "操作成功", "成功")
        val codes = listOf(200, 201, 204, 299, 300, 302, 400, 500)
        val failure = if (failChoice == 0) "" else failures[failChoice - 1]
        val success = if (okChoice == 0) "" else successes[(okChoice - 1) % successes.size]
        val html = "<html><body><p>$failure</p><p>$success</p></body></html>"
        val result = LibParser.parseRenewResult(html, codes[httpChoice])
        val expected = when {
            codes[httpChoice] !in 200..299 -> null
            failure.isNotEmpty() -> false
            success.isNotEmpty() -> true
            else -> null
        }

        assertEquals(expected, result.ok)
        assertTrue(result.message.isNotBlank())
        if (result.ok == true) assertTrue(result.message.contains("成功"))
    }

    @Test
    fun `message parser removes html-only ghosts and keeps the first occurrence of every id`() = forAll(
        Arb.list(Arb.int(0..44), 0..12),
    ) { rowCodes ->
        val titles = listOf("", "  ", "通知A", "通知B")
        val rawContents = listOf("", "<p>正文一</p>", "<p> </p>", "正文二", "<p>正文三 &amp; 附件</p>")
        val cleanContents = listOf("", "正文一", "", "正文二", "正文三 & 附件")
        val ids = listOf("", "m-1", "m-2")
        val rows = rowCodes.map { code ->
            val title = titles[code % titles.size]
            val contentIndex = (code / titles.size) % rawContents.size
            val id = ids[(code / (titles.size * rawContents.size)) % ids.size]
            buildJsonObject {
                put("title", JsonPrimitive(title))
                put("messageContent", JsonPrimitive(rawContents[contentIndex]))
                put("id", JsonPrimitive(id))
            } to Triple(title.trim(), cleanContents[contentIndex], id)
        }

        val actual = MessageCenterParser.parseMessages(JsonArray(rows.map { it.first }))
        val seen = hashSetOf<String>()
        val expected = rows.mapNotNull { (_, seed) ->
            val (title, content, explicitId) = seed
            if (title.isBlank() && content.isBlank()) return@mapNotNull null
            val id = explicitId.ifBlank { "${title}_${content.take(24)}".hashCode().toString() }
            if (!seen.add(id)) return@mapNotNull null
            PortalMessageItem(
                id = id,
                title = title.ifBlank { content.take(36) },
                content = content,
            )
        }

        assertEquals(expected, actual)
        assertEquals(actual.size, actual.map { it.id }.distinct().size)
        assertTrue(actual.all { it.id.isNotBlank() && it.title.isNotBlank() })
    }

    @Test
    fun `affair counts keep only last valid nonnegative server counts and preserve unknowns`() = forAll(
        Arb.int(0..2),
        Arb.list(Arb.int(0..59), 0..12),
    ) { wrapper, rowCodes ->
        val tabs = listOf("todo", "apply", "done", "unknown", "TODO", "")
        val rows = rowCodes.map { code ->
            val tab = tabs[code % tabs.size]
            val countChoice = (code / tabs.size) % 10
            buildJsonObject {
                put("tabId", JsonPrimitive(tab))
                when (countChoice) {
                    0 -> put("count", JsonPrimitive(0))
                    1 -> put("count", JsonPrimitive(3))
                    2 -> put("count", JsonPrimitive(-1))
                    3 -> put("count", JsonPrimitive(""))
                    4 -> put("count", JsonPrimitive("bad"))
                    5 -> put("count", JsonPrimitive(" 7 "))
                    6 -> put("count", JsonNull)
                    7 -> put("count", JsonObject(emptyMap()))
                    8 -> put("count", JsonPrimitive("2147483648"))
                }
            } to (tab to countChoice)
        }
        val array = JsonArray(rows.map { it.first })
        val root: JsonElement = when (wrapper) {
            0 -> array
            1 -> buildJsonObject { put("data", array) }
            else -> buildJsonObject { put("records", array) }
        }

        var todo: Int? = null
        var apply: Int? = null
        var done: Int? = null
        for ((_, seed) in rows) {
            val (tab, countChoice) = seed
            val count = when (countChoice) {
                0 -> 0
                1 -> 3
                5 -> 7
                else -> null
            } ?: continue
            when (tab.lowercase()) {
                "todo" -> todo = count
                "apply" -> apply = count
                "done" -> done = count
            }
        }
        val expected = AffairCounts(todo, apply, done).takeIf { it.hasAny }
        val actual = MessageCenterParser.parseAffairCounts(root)

        assertEquals(expected, actual)
        if (actual != null) {
            assertTrue((actual.todo ?: 0) >= 0 && (actual.apply ?: 0) >= 0 && (actual.done ?: 0) >= 0)
        }
    }

    @Test
    fun `partial message refresh keeps prior sections while failed refresh never invents an empty snapshot`() = forAll(
        Arb.list(Arb.int(0..2), 4..4),
    ) { modes ->
        val oldMessages = listOf(PortalMessageItem("old-m", "旧消息"))
        val oldTodos = listOf(UnifiedTodoItem("old-t", "旧待办"))
        val oldCounts = AffairCounts(todo = 2)
        val newMessages = listOf(PortalMessageItem("new-m", "新消息"))
        val newTodos = listOf(UnifiedTodoItem("new-t", "新待办"))
        val newCounts = AffairCounts(apply = 5)
        val previous = when (modes[0]) {
            0 -> null
            1 -> MessageCenterSnapshot()
            else -> MessageCenterSnapshot(oldMessages, oldTodos, oldCounts)
        }
        val base = previous ?: MessageCenterSnapshot()

        fun <T> sourceResult(mode: Int, fresh: T, empty: T): Result<T> = when (mode) {
            0 -> Result.success(fresh)
            1 -> Result.success(empty)
            else -> Result.failure(IllegalStateException("injected source failure"))
        }

        val messagesResult = sourceResult(modes[1], newMessages, emptyList())
        val todosResult = sourceResult(modes[2], newTodos, emptyList())
        val countsResult = sourceResult(modes[3], newCounts, AffairCounts())
        val actual = MessageCenterRefreshPolicy.merge(previous, messagesResult, todosResult, countsResult)

        val anySuccess = modes.drop(1).any { it != 2 }
        val expectedSnapshot = if (!anySuccess) {
            null
        } else {
            MessageCenterSnapshot(
                messages = messagesResult.getOrNull() ?: base.messages,
                todos = todosResult.getOrNull() ?: base.todos,
                affairCounts = countsResult.getOrNull() ?: base.affairCounts,
            )
        }
        assertEquals(expectedSnapshot, actual.snapshot)
        assertEquals(modes[1] == 2, actual.messagesError != null)
        assertEquals(modes[2] == 2, actual.todosError != null)
        assertEquals(modes[3] == 2, actual.countsError != null)
        if (modes[1] == 1) assertTrue(actual.snapshot!!.messages.isEmpty())
        if (modes[1] == 2) assertEquals(base.messages, actual.snapshot?.messages ?: base.messages)
    }

    @Test
    fun `notice refresh caches only complete nonempty results and deduplicates by id then trimmed title`() = forAll(
        Arb.list(Arb.int(0..8), 0..5),
    ) { codes ->
        val names = codes.indices.map { "栏目${it + 1}" }
        val results: List<Result<List<NoticeItem>>> = codes.mapIndexed { index, code ->
            when (code) {
                0 -> Result.failure(IllegalStateException("failed-channel-$index"))
                1 -> Result.success(emptyList())
                else -> {
                    val seed = code - 2
                    val first = NoticeItem(
                        id = "id-${seed % 4}",
                        title = " 通知${seed % 3} ",
                        url = "https://notice.example/${seed}",
                        channelId = "c$index",
                        channelName = "c$index",
                        source = "source",
                        date = "2026-01-0${seed % 5}",
                        pinned = seed % 2 == 0,
                    )
                    val second = NoticeItem(
                        id = "id-${(seed + 1) % 4}",
                        title = " 通知${(seed + 1) % 3} ",
                        url = "https://notice.example/${seed + 10}",
                        channelId = "c$index",
                        channelName = "c$index",
                        source = "source",
                        date = "2026-01-0${(seed + 2) % 5}",
                    )
                    Result.success(listOf(first, second))
                }
            }
        }
        val outcome = NoticeRefreshPolicy.merge(names, results)
        val successes = results.mapNotNull { it.getOrNull() }
        val failedNames = results.mapIndexedNotNull { index, result ->
            if (result.isFailure) names.getOrElse(index) { "栏目${index + 1}" } else null
        }
        val merged = successes.flatten()
            .sortedByDescending { it.dateKey }
            .distinctBy { it.id }
            .distinctBy { it.title.trim() }

        when {
            failedNames.isNotEmpty() && successes.isEmpty() -> assertTrue(outcome is NoticeRefreshOutcome.Failed)
            failedNames.isNotEmpty() -> {
                assertTrue(outcome is NoticeRefreshOutcome.Partial)
                val partial = outcome as NoticeRefreshOutcome.Partial
                assertEquals(merged, partial.items)
                assertEquals(failedNames, partial.failedChannels)
            }

            merged.isNotEmpty() -> {
                assertTrue(outcome is NoticeRefreshOutcome.Complete)
                assertEquals(merged, (outcome as NoticeRefreshOutcome.Complete).items)
            }

            else -> assertTrue(outcome is NoticeRefreshOutcome.Failed)
        }
        assertEquals(outcome is NoticeRefreshOutcome.Complete && outcome.items.isNotEmpty(), NoticeRefreshPolicy.shouldReplaceCache(outcome))
        assertEquals(merged.size, merged.map { it.id }.distinct().size)
        assertEquals(merged.size, merged.map { it.title.trim() }.distinct().size)
        assertEquals(merged.map { it.dateKey }.sortedDescending(), merged.map { it.dateKey })
    }

    private class PrefixCipher : TextCipher {
        override fun encrypt(plainText: String): String = PREFIX + plainText
        override fun decrypt(cipherText: String): String? =
            cipherText.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)

        companion object {
            private const val PREFIX = "property:"
        }
    }

    private class MemoryCacheDao : EncryptedCacheDao {
        val rows = linkedMapOf<String, EncryptedCacheEntity>()
        var upserts = 0

        override suspend fun get(key: String): EncryptedCacheEntity? = rows[key]

        override suspend fun upsert(entity: EncryptedCacheEntity) {
            upserts += 1
            rows[entity.cacheKey] = entity
        }

        override fun observe(key: String): Flow<EncryptedCacheEntity?> = emptyFlow()
        override suspend fun delete(key: String) {
            rows.remove(key)
        }

        override suspend fun deleteByOwner(ownerAuth: String) {
            rows.values.removeAll { it.ownerAuth == ownerAuth }
        }

        override suspend fun deleteAll() {
            rows.clear()
        }

        override fun observeCount(): Flow<Int> = emptyFlow()
    }

    @Test
    fun `notice read marker is a stable idempotent union and only persists when the set grows`() = forAll(
        Arb.list(Arb.int(0..32), 0..16),
    ) { ops ->
        val dao = MemoryCacheDao()
        val store = EncryptedCacheStore(dao, PrefixCipher(), Json { ignoreUnknownKeys = true })
        val repository = NoticeRepository(noticeHttp, store)
        val ids = listOf("", " ", "notice-a", "notice-b", "notice-c", "notice-d", "notice-e")
        val expected = linkedSetOf<String>()
        var expectedWrites = 0

        for ((index, rawOp) in ops.withIndex()) {
            val op = rawOp + index * 11
            when (op % 3) {
                0 -> {
                    val id = ids[(op / 3) % ids.size]
                    val before = expected.size
                    if (id.isNotBlank()) expected += id
                    if (expected.size != before) expectedWrites += 1
                    repository.markRead(id)
                }

                1 -> {
                    val id = ids[(op / 5) % ids.size]
                    val before = expected.size
                    if (id.isNotBlank()) expected += id
                    if (expected.size != before) expectedWrites += 1
                    repository.markRead(id)
                    repository.markRead(id)
                }

                else -> {
                    val count = (op / 7) % 3 + 1
                    val batch = List(count) { position ->
                        ids[(op / 11 + position * 3) % ids.size]
                    }
                    val before = expected.size
                    batch.filter { it.isNotBlank() }.forEach { expected += it }
                    if (expected.size != before) expectedWrites += 1
                    repository.markAllRead(batch)
                }
            }
        }

        val stored = store.get(NoticeRepository.KEY_READ_IDS, ReadNoticeIdsSnapshot.serializer())
        assertEquals(expected, stored?.value?.ids.orEmpty())
        assertEquals(expectedWrites, dao.upserts)
    }

    @Test
    fun `portal transaction rejects nonfinite or nonnumeric amount and never renders NaN`() = forAll(
        Arb.int(0..11),
        Arb.int(0..1),
        Arb.int(0..5),
    ) { amountIndex, includeTime, extra ->
        val rawAmounts = listOf(
            "", "   ", "12.50", "+3.20", "-8.00", "¥1,234.50", "NaN", "Infinity",
            "oops", "1e309", "¥", "0",
        )
        val raw = rawAmounts[amountIndex]
        val row = buildList {
            add(CardField("交易金额", raw))
            if (includeTime == 1) add(CardField("交易时间", "2026-01-0${extra + 1}"))
            add(CardField("商户", "普通商户$extra"))
        }
        val numeric = raw.replace("¥", "").replace("元", "").replace(",", "").replace("+", "").trim()
            .toDoubleOrNull()?.takeIf { it.isFinite() }
        val parsed = PortalOverviewParser.parseTransactionRow(row)

        if (raw.isNotBlank() && numeric == null) {
            assertNull(parsed)
        } else {
            assertNotNull(parsed)
            val result = parsed!!
            assertFalse(result.amountText.contains("NaN", ignoreCase = true))
            assertFalse(result.amountText.contains("Infinity", ignoreCase = true))
            val trimmed = raw.trimStart()
            if (trimmed.startsWith("+")) assertEquals(true, result.isIncome)
            if (trimmed.startsWith("-")) assertEquals(false, result.isIncome)
            if (numeric != null && numeric < 0) assertEquals(false, result.isIncome)
        }
    }

    @Test
    fun `portal balance skips broken earlier candidates across fields and rows in order`() = forAll(
        Arb.list(Arb.int(0..99), 0..10),
    ) { codes ->
        val labels = listOf("卡余额", "余额", "当前余额", "电子账户余额", "其他")
        val values = listOf(
            "", "   ", "abc", "NaN", "Infinity", "1e309", "¥12.50", "1,234.56", "-3.5",
            " 8.25 元 ", "0", " 100 ", "¥", "+6.5", "１２", "1e2", "-0", "0.005",
            " 9,876.5元 ", "\t",
        )
        fun fieldFor(code: Int): CardField {
            val label = labels[code % labels.size]
            val value = values[(code / labels.size) % values.size]
            return CardField(label, value)
        }
        val sections = codes.chunked(3).map { chunk ->
            CardSection(
                title = "section",
                fields = chunk.take(1).map(::fieldFor),
                rows = chunk.drop(1).map { listOf(fieldFor(it)) },
            )
        }
        fun parseFinite(raw: String): Double? =
            raw.replace("¥", "").replace("元", "").replace(",", "").trim()
                .toDoubleOrNull()?.takeIf { it.isFinite() }

        var expected: Double? = null
        val balanceLabels = setOf("卡余额", "余额", "当前余额", "电子账户余额")
        for (section in sections) {
            for (field in section.fields) {
                if (field.label in balanceLabels) {
                    val value = parseFinite(field.value)
                    if (value != null) {
                        expected = value
                        break
                    }
                }
            }
            if (expected != null) break
            for (row in section.rows) {
                for (field in row) {
                    if (field.label in balanceLabels) {
                        val value = parseFinite(field.value)
                        if (value != null) {
                            expected = value
                            break
                        }
                    }
                }
                if (expected != null) break
            }
            if (expected != null) break
        }

        val actual = PortalOverviewParser.extractBalanceFromSections(sections)
        assertEquals(expected, actual)
        if (actual != null) assertTrue(actual.isFinite())
    }

    @Test
    fun `portal borrowed count distinguishes absent zero from corrupted field`() = forAll(Arb.int(0..9)) { choice ->
        val expected = when (choice) {
            0 -> 0
            1 -> 0
            2 -> 5
            3 -> 1234
            else -> null
        }
        val root: JsonElement = when (choice) {
            0 -> JsonArray(listOf(JsonObject(emptyMap())))
            1 -> JsonArray(listOf(buildJsonObject { put("YJSL", JsonNull) }))
            2 -> JsonArray(listOf(buildJsonObject { put("YJSL", JsonPrimitive("5")) }))
            3 -> JsonArray(listOf(buildJsonObject { put("YJSL", JsonPrimitive("1,234")) }))
            4 -> JsonArray(listOf(buildJsonObject { put("YJSL", JsonPrimitive("")) }))
            5 -> JsonArray(listOf(buildJsonObject { put("YJSL", JsonPrimitive(" ")) }))
            6 -> JsonArray(listOf(buildJsonObject { put("YJSL", JsonPrimitive("bad")) }))
            7 -> JsonArray(listOf(buildJsonObject { put("YJSL", JsonPrimitive("NaN")) }))
            8 -> JsonArray(listOf(buildJsonObject { put("YJSL", JsonObject(emptyMap())) }))
            else -> JsonNull
        }

        assertEquals(expected, PortalOverviewParser.borrowedBooks(root))
    }
}
