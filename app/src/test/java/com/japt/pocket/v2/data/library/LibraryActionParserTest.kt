package com.japt.pocket.v2.data.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryActionParserTest {

    @Test
    fun prelendUsesOfficialReservationBranchFallbackOnlyWhenPreLendBranchMissing() {
        val withPreLendBranch = """
            <select name="prelendLibcode"><option value="">请选择</option><option value="P1">预借分馆</option></select>
            <select name="reservationLibcode"><option value="R1" selected>预约分馆</option></select>
        """
        assertEquals(listOf("P1" to false), LibraryActionParser.borrowLibraryCandidates(withPreLendBranch, LibBorrowKind.PRELEND))
        assertEquals(listOf("R1" to false), LibraryActionParser.borrowLibraryCandidates(withPreLendBranch, LibBorrowKind.RESERVATION))

        val withoutPreLendBranch = """
            <select name="prelendLibcode"><option value="">请选择</option></select>
            <select name="reservationLibcode"><option value="R1" selected>预约分馆</option></select>
        """
        assertEquals(listOf("R1" to true), LibraryActionParser.borrowLibraryCandidates(withoutPreLendBranch, LibBorrowKind.PRELEND))
        assertEquals(listOf("R1" to false), LibraryActionParser.borrowLibraryCandidates(withoutPreLendBranch, LibBorrowKind.RESERVATION))
        assertEquals(emptyList<Pair<String, Boolean>>(), LibraryActionParser.borrowLibraryCandidates("<html></html>", LibBorrowKind.RESERVATION))

        val twoReservationBranches = """
            <select name="prelendLibcode"><option value="">请选择</option></select>
            <select name="reservationLibcode"><option value="JAZY">吉安职业技术学院</option><option value="999">中心馆</option></select>
        """
        assertEquals(
            listOf("JAZY" to true, "999" to true),
            LibraryActionParser.borrowLibraryCandidates(twoReservationBranches, LibBorrowKind.PRELEND),
        )
    }

    @Test
    fun unconfiguredBranchReportsRetryablePrelendMessage() {
        val html = """
            <html><body><div class="memo">图书馆开通了预借服务,但没有指定某种方式实现预借服务,预借服务不可用!</div></body></html>
        """.trimIndent()
        assertEquals(
            LibraryActionParser.PRELEND_BRANCH_UNAVAILABLE,
            LibraryActionParser.unavailableMessage(html, LibBorrowKind.PRELEND),
        )
    }

    private fun prelendHtml(
        getBook: Boolean = true,
        specified: Boolean = true,
        express: Boolean = true,
        fees: String = "expressArr.push(new Express('SF', '12.00'));",
        message: String = "",
    ): String = """
        <html><body>
          <form action="/opac/search"><input name="q" value="不应进入办理表单"></form>
          <script>
            var specBookLocation = '${if (specified) "true" else ""}';
            var isCanSendBook = $express;
            var isPrelendGetBook = $getBook;
            canPrelendLocalArr.push(new PrelendLocal('999', 'L1', '图书馆一楼取书点'));
            canPrelendLocalArr.push(new PrelendLocal('888', 'OTHER', '其他分馆取书点'));
            $fees
          </script>
          <select name="specLib"><option value="888">其他</option><option value="999" selected>本校</option></select>
          <div id="service">
            <input type="radio" name="bookService" value="getBook">
            <input type="radio" name="bookService" value="specBookLocation">
            <input type="radio" name="bookService" value="sendBook">
          </div>
          <select name="specLocal"><option value="">请选择</option></select>
          <div id="company"><input type="radio" name="feeno" value="SF" checked></div>
          <div id="readerInfo">
            <input name="linkMan" value="张三">
            <input name="phoneCode" value="13800000000">
            <input name="sendSite" value="图书馆东门">
            <input name="sendRemark" value="">
          </div>
          $message
          <form name="prelendForm" action="/opac/prelend/doPrelend" method="post">
            <input type="hidden" name="locationFlag" value="0">
            <input type="hidden" name="locationCode" value=" ">
            <input type="hidden" name="expFlag" value="0">
            <input type="hidden" name="expFee" value="0">
            <input type="hidden" name="expFeecode" value=" ">
            <input type="hidden" name="linkMan" value=" ">
            <input type="hidden" name="phoneCode" value=" ">
            <input type="hidden" name="sendSite" value=" ">
            <input type="hidden" name="sendRemark" value=" ">
            <input type="hidden" name="furl" value="/opac/prelend/canPrelendList/999/118457">
          </form>
        </body></html>
    """.trimIndent()

    @Test
    fun prelendBuildsOnlyOfficialServiceControlsAndKeepsHiddenFieldsOutOfUi() {
        val form = LibraryActionParser.parseForm(prelendHtml(), LibBorrowKind.PRELEND) as LibBorrowPage.Form
        val names = form.fields.map { it.name }
        assertEquals(
            listOf("bookService", "specLocal", "feeno", "linkMan", "phoneCode", "sendSite", "sendRemark"),
            names,
        )
        assertFalse(names.contains("q"))
        assertFalse(names.contains("locationFlag"))
        assertEquals("getBook", form.fields.first().value)
        assertEquals(listOf("specBookLocation", "sendBook", "getBook"), form.fields.first().options.map { it.value })
        assertEquals("L1", form.fields.first { it.name == "specLocal" }.value)
        assertEquals(listOf("L1"), form.fields.first { it.name == "specLocal" }.options.map { it.value })
        assertEquals(mapOf("SF" to "12.00"), form.expressFees)
    }

    @Test
    fun prelendMapsSelectedServiceToHiddenValuesInsteadOfPostingControlNames() {
        val form = LibraryActionParser.parseForm(prelendHtml(), LibBorrowKind.PRELEND) as LibBorrowPage.Form
        val specified = mapOf("bookService" to "specBookLocation", "specLocal" to "L1")
        assertNull(LibraryActionParser.submissionError(form, specified))
        val specifiedPayload = LibraryActionParser.buildSubmissionPayload(form, specified)
        assertEquals("1", specifiedPayload["locationFlag"])
        assertEquals("L1", specifiedPayload["locationCode"])
        assertEquals("0", specifiedPayload["expFlag"])
        assertFalse(specifiedPayload.containsKey("bookService"))
        assertFalse(specifiedPayload.containsKey("specLocal"))

        val express = mapOf(
            "bookService" to "sendBook",
            "feeno" to "SF",
            "linkMan" to "李四",
            "phoneCode" to "13900000000",
            "sendSite" to "图书馆东门",
            "sendRemark" to "下课后取",
        )
        assertNull(LibraryActionParser.submissionError(form, express))
        val expressPayload = LibraryActionParser.buildSubmissionPayload(form, express)
        assertEquals("0", expressPayload["locationFlag"])
        assertEquals("1", expressPayload["expFlag"])
        assertEquals("SF", expressPayload["expFeecode"])
        assertEquals("12.00", expressPayload["expFee"])
        assertEquals("李四", expressPayload["linkMan"])
        assertEquals("13900000000", expressPayload["phoneCode"])
        assertEquals("图书馆东门", expressPayload["sendSite"])
        assertEquals("下课后取", expressPayload["sendRemark"])
        assertEquals("/opac/prelend/canPrelendList/999/118457", expressPayload["furl"])
        assertFalse(expressPayload.containsKey("bookService"))
        assertFalse(expressPayload.containsKey("feeno"))

        val getBook = mapOf("bookService" to "getBook")
        assertNull(LibraryActionParser.submissionError(form, getBook))
        val getBookPayload = LibraryActionParser.buildSubmissionPayload(form, getBook)
        assertEquals("0", getBookPayload["locationFlag"])
        assertEquals("0", getBookPayload["expFlag"])
        assertFalse(getBookPayload.containsKey("specLocal"))
    }

    @Test
    fun prelendRejectsMissingOrUnknownServiceDataBeforeSubmission() {
        val form = LibraryActionParser.parseForm(prelendHtml(), LibBorrowKind.PRELEND) as LibBorrowPage.Form
        assertEquals(
            setOf("bookService"),
            LibraryActionParser.visibleFields(form, mapOf("bookService" to "getBook")).map { it.name }.toSet(),
        )
        assertEquals(
            setOf("bookService", "specLocal"),
            LibraryActionParser.visibleFields(form, mapOf("bookService" to "specBookLocation")).map { it.name }.toSet(),
        )
        assertEquals(
            "请填写联系人",
            LibraryActionParser.submissionError(
                form,
                mapOf("bookService" to "sendBook", "feeno" to "SF", "linkMan" to "", "phoneCode" to "1", "sendSite" to "x"),
            ),
        )
        assertEquals(
            "请选择有效的快递方式",
            LibraryActionParser.submissionError(
                form,
                mapOf("bookService" to "sendBook", "feeno" to "ZZ", "linkMan" to "张三", "phoneCode" to "1", "sendSite" to "x"),
            ),
        )
        assertEquals(
            "请选择有效的取书地点",
            LibraryActionParser.submissionError(form, mapOf("bookService" to "specBookLocation", "specLocal" to "OTHER")),
        )
        assertEquals(
            "请选择取书方式",
            LibraryActionParser.submissionError(form, mapOf("bookService" to "madeUp")),
        )
    }

    @Test
    fun prelendRejectedSkeletonNeverBecomesAConfirmForm() {
        val rejected = prelendHtml(getBook = false, specified = false, express = false).replace(
            "<body>",
            "<body><span class=\"message\">对不起,找不到可以进行预借的图书!</span>",
        )
        val page = LibraryActionParser.parseForm(rejected, LibBorrowKind.PRELEND) as? LibBorrowPage.Unavailable
            ?: error("拒绝页不应被解析为可提交表单")
        assertTrue(page.message.contains("没有可预借"))

        val flagsOff = prelendHtml(getBook = false, specified = false, express = false)
        assertTrue(LibraryActionParser.parseForm(flagsOff, LibBorrowKind.PRELEND) is LibBorrowPage.Unavailable)
    }

    @Test
    fun prelendHidesServiceWhenNoUsablePickupPointOrCourierExists() {
        val noCourier = prelendHtml(fees = "")
        val form = LibraryActionParser.parseForm(noCourier, LibBorrowKind.PRELEND) as LibBorrowPage.Form
        assertEquals(listOf("specBookLocation", "getBook"), form.fields.first().options.map { it.value })
        assertFalse(form.fields.any { it.name == "feeno" })
        assertTrue(form.expressFees.isEmpty())
    }

    @Test
    fun reservationHiddenOnlyFormStillWorks() {
        val html = """
            <form name="reservationForm" action="/opac/reservation/doReservation" method="post">
              <input type="hidden" name="barcode" value="123">
              <input type="hidden" name="currentCancelDate" value="2026-12-31">
            </form>
        """.trimIndent()
        val form = LibraryActionParser.parseForm(html, LibBorrowKind.RESERVATION) as LibBorrowPage.Form
        assertTrue(form.fields.isEmpty())
        assertEquals(mapOf("barcode" to "123", "currentCancelDate" to "2026-12-31"), form.hidden)
    }

    @Test
    fun expressOnlyOffersActualAddToCarButtonsAndIgnoresScriptDeclarations() {
        val html = """
            <script>function addToCar(barcode){ location.href='/opac/reader/expressLoan/trolley?barcode='+barcode; }</script>
            <button onclick="addToCar('ABC001')">可借复本</button>
            <span>另一册：不可配送</span>
        """.trimIndent()
        val copies = LibraryActionParser.parseExpress(html) as LibBorrowPage.ExpressCopies
        assertEquals(listOf("ABC001"), copies.copies.map { it.barcode })

        val none = LibraryActionParser.parseExpress(
            "<span>不可配送</span><script>addToCar('SHOULD_NOT_APPEAR')</script>",
        ) as? LibBorrowPage.Unavailable ?: error("借书易应有不可配送提示")
        assertTrue(none.message.contains("不可配送"))
    }

    @Test
    fun outcomeIgnoresScriptTextAndReportsVisibleResult() {
        val success = LibraryActionParser.parseOutcome(
            "<script>var debug = '预约失败 错误';</script><div class=\"message\">预约成功，请按时取书。</div>",
            200,
        )
        assertTrue(success is LibActionResult.Success)
        assertTrue((success as LibActionResult.Success).message.contains("预约成功"))

        val rejected = LibraryActionParser.parseOutcome("<div>对方已达上限，操作失败。</div>", 200)
        assertTrue(rejected is LibActionResult.Rejected)

        val pending = LibraryActionParser.parseOutcome("<div>请稍候</div>", 202)
        assertTrue(pending is LibActionResult.Pending)
    }
}
