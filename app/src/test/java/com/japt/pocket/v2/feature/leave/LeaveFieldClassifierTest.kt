package com.japt.pocket.v2.feature.leave

import org.junit.Assert.assertEquals
import org.junit.Test

class LeaveFieldClassifierTest {

    @Test
    fun emergencyContactNameIsClassifiedAsContactNameNotPhone() {
        assertEquals(LeaveTextFieldRole.CONTACT_NAME, classifyLeaveTextFieldRole("紧急联系人姓名", "jjlxrxm"))
        assertEquals(LeaveTextFieldRole.CONTACT_NAME, classifyLeaveTextFieldRole("紧急联系人", "jjlxr"))
        assertEquals(LeaveTextFieldRole.CONTACT_NAME, classifyLeaveTextFieldRole("联系人姓名", "contactName"))
        assertEquals(LeaveTextFieldRole.CONTACT_NAME, classifyLeaveTextFieldRole("家长姓名", "jzxm"))
    }

    @Test
    fun phoneFieldsAreClassifiedAsPhone() {
        assertEquals(LeaveTextFieldRole.PHONE, classifyLeaveTextFieldRole("紧急联系人电话", "jjlxrdh"))
        assertEquals(LeaveTextFieldRole.PHONE, classifyLeaveTextFieldRole("联系电话", "lxdh"))
        assertEquals(LeaveTextFieldRole.PHONE, classifyLeaveTextFieldRole("联系方式", "lxfs"))
        assertEquals(LeaveTextFieldRole.PHONE, classifyLeaveTextFieldRole("本人手机号", "mobile"))
    }

    @Test
    fun generalTextFieldsRemainGeneral() {
        assertEquals(LeaveTextFieldRole.GENERAL, classifyLeaveTextFieldRole("请假原因", "qjyy"))
        assertEquals(LeaveTextFieldRole.GENERAL, classifyLeaveTextFieldRole("外出地点", "wcdd"))
    }
}
