package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.config.SchoolConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZfClassroomBookingParserTest {
    private val page = """
        <select id="dm_cx"><option value="2026-3" selected="selected">2026-2027-1</option></select>
        <select id="xqh_id"><option value="01" selected="selected">本部校区</option></select>
        <select id="cdjylx"><option value="活动类" selected="selected">活动类</option></select>
        <input id="syr" value="20260001" />
        <input id="syrxm" value="测试同学/20260001" />
        <input id="lxdh" value="13800138000" />
        <script>var jg_id='0187';</script>
    """.trimIndent()

    @Test fun parsesContextWithoutPersistingPersonalFields() {
        val context = ZfClassroomBookingParser.parseContext(page)!!
        assertEquals("2026", context.xnm)
        assertEquals("3", context.xqm)
        assertEquals("01", context.campusCode)
        assertEquals("20260001", context.applicantId)
        assertEquals("0187", context.collegeId)
        assertEquals("活动类", context.borrowType)
    }

    @Test fun rejectsIncompleteOrUnexpectedContext() {
        assertEquals(null, ZfClassroomBookingParser.parseContext(page.replace("13800138000", "not-a-phone")))
        assertEquals(null, ZfClassroomBookingParser.parseContext(page.replace("2026-3", "bad")))
    }

    @Test fun buildsOfficialFormFieldsWithWeekDayAndSectionMasks() {
        val context = ZfClassroomBookingParser.parseContext(page)!!
        val fields = ZfClassroomBookingParser.buildSubmitFields(
            context,
            ZfClassroomBookingRequest(
                roomId = "room-201",
                xnm = context.xnm,
                xqm = context.xqm,
                campusCode = "",
                week = 3,
                dayOfWeek = 2,
                sections = listOf(1, 2, 2),
                reason = " 主题班会 ",
                audience = "本班同学",
            ),
        )
        assertEquals("1", fields["cdyyModel.sqzt"])
        assertEquals("0", fields["cdyyModel.jyfs"])
        assertEquals("4", fields["cdyyModel.zcd"])
        assertEquals("2", fields["cdyyModel.xqj"])
        assertEquals("3", fields["cdyyModel.jcd"])
        assertEquals("room-201", fields["cdyyModel.cdList[0]"])
        assertEquals("主题班会", fields["cdyyModel.jyly"])
        assertEquals("01", fields["cdyyModel.xqh_id"])
        assertEquals("20260001", fields["syrxh_id"])
        assertEquals("1", fields["xzfs"])
        assertEquals("01", fields["xqh_id_fc"])
        assertEquals("4", fields["zcd_fc"])
        assertEquals("3", fields["jcd_fc"])
        assertEquals("0", fields["jyfs_fc"])
        assertEquals("2026", fields["xnm_fc"])
        assertEquals("3", fields["xqm_fc"])
    }

    @Test fun refusesInvalidRoomIdAndMissingSections() {
        val context = ZfClassroomBookingParser.parseContext(page)!!
        val base = ZfClassroomBookingRequest("room-1", context.xnm, context.xqm, "01", 1, 1, listOf(1), "", "")
        try {
            ZfClassroomBookingParser.buildSubmitFields(context, base.copy(roomId = "1; drop table"))
            throw AssertionError("expected rejection")
        } catch (_: IllegalArgumentException) {
        }
        try {
            ZfClassroomBookingParser.buildSubmitFields(context, base.copy(sections = emptyList()))
            throw AssertionError("expected rejection")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun recognizesSuccessAndExtractsBoundedMessage() {
        assertTrue(ZfClassroomBookingParser.isSuccessResponse("<div>保存成功！</div>"))
        assertFalse(ZfClassroomBookingParser.isSuccessResponse("<div class='error'>该时间段已被占用</div>"))
        assertEquals("该时间段已被占用", ZfClassroomBookingParser.responseMessage("<div class='error'>该时间段已被占用</div>"))
    }

    @Test fun negativeOrFailureReceiptsAreNeverAcceptedAsSuccess() {
        assertFalse(ZfClassroomBookingParser.isSuccessResponse("<div>未预约成功，请稍后重试</div>"))
        assertFalse(ZfClassroomBookingParser.isSuccessResponse("<div>预约失败，请勿重复提交</div>"))
        assertFalse(ZfClassroomBookingParser.isSuccessResponse("""{"success":false,"message":"操作成功"}"""))
        assertEquals(ZfBookingOutcome.UNKNOWN, ZfClassroomBookingParser.classifyResponse("<div>请稍候</div>"))
    }

    @Test fun structuredReceiptsUseBooleanAndBusinessCode() {
        assertEquals(
            ZfBookingOutcome.ACCEPTED,
            ZfClassroomBookingParser.classifyResponse("""{"success":true,"message":"预约申请已提交"}"""),
        )
        assertEquals(ZfBookingOutcome.ACCEPTED, ZfClassroomBookingParser.classifyResponse("""{"code":0}"""))
        assertEquals(ZfBookingOutcome.REJECTED, ZfClassroomBookingParser.classifyResponse("""{"code":500,"msg":"系统繁忙"}"""))
        assertEquals(ZfBookingOutcome.UNKNOWN, ZfClassroomBookingParser.classifyResponse("""{"code":"BIZ_PENDING"}"""))
        assertEquals(ZfBookingOutcome.UNKNOWN, ZfClassroomBookingParser.classifyResponse(""))
    }

    @Test fun defaultAllBorrowTypeStaysEmptyLikeOfficialForm() {
        val pageWithDefaultAll = page.replace(
            """<select id="cdjylx"><option value="活动类" selected="selected">活动类</option></select>""",
            """<select id="cdjylx"><option value="">全部</option><option value="教学类">教学类</option></select>""",
        )
        val context = ZfClassroomBookingParser.parseContext(pageWithDefaultAll)!!
        assertEquals("", context.borrowType)
        val fields = ZfClassroomBookingParser.buildSubmitFields(
            context,
            ZfClassroomBookingRequest("room-201", context.xnm, context.xqm, "01", 1, 1, listOf(1), "班会", "本班"),
        )
        assertEquals("", fields["cdyyModel.cdjylx"])
    }

    @Test fun bookingContextUsesDedicatedApplicationModule() {
        assertTrue(SchoolConfig.ZF_CLASSROOM_BOOKING_URL.contains("gnmkdm=N211205"))
        assertTrue(SchoolConfig.ZF_CLASSROOM_BOOKING_URL.contains("ymly=cdjysq"))
        assertEquals("N2155", SchoolConfig.ZF_FREE_ROOM_GNMKDM)
        assertEquals("/cdjy/cdjy_tjKxcd.html", SchoolConfig.ZF_CLASSROOM_BOOKING_SUBMIT_PATH)
    }

    @Test fun roomParserRetainsRoomIdForBooking() {
        val raw = """{"rows":[{"CD_ID":"A100","CDMC":"A100","XQMC":"本部","XQH_ID":"01","JXLMC":"教学楼","SYZT":"空闲"}]}"""
        val room = ZfRoomParser.parse(raw).single()
        assertEquals("A100", room.id)
        assertEquals("01", room.campusCode)
    }
}
