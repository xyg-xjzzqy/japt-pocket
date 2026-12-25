package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.AppUserAgent
import com.japt.pocket.v2.data.auth.AuthSessionController
import io.mockk.mockk
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ZfClientValidateRowsTest {

    private fun newClient(): ZfClient = ZfClient(
        http = OkHttpClient(),
        authSession = mockk(relaxed = true),
        uaHolder = mockk(relaxed = true),
    )

    @Test
    fun `accepts paginated totalResult zero without items array`() {
        val client = newClient()
        val raw = """{"currentPage":1,"currentResult":0,"entityOrField":false,"limit":100,"pageSize":100,"showCount":100,"sorts":[],"totalCount":0,"totalPage":0,"totalResult":0}"""
        assertEquals(raw, client.validateRowsJson(raw, "成绩"))
        val checked = ZfGradeParser.parseChecked(raw)
        assertTrue(checked is ZfRowsResult.Data)
        assertTrue((checked as ZfRowsResult.Data).value.isEmpty())
    }

    @Test
    fun `accepts items null when totalPage and currentResult are zero`() {
        val client = newClient()
        val raw = """{"currentPage":1,"currentResult":0,"items":null,"totalPage":0}"""
        assertEquals(raw, client.validateRowsJson(raw, "成绩"))
        assertTrue(ZfGradeParser.parseChecked(raw) is ZfRowsResult.Data)
    }

    @Test
    fun `accepts custom wrapper key containing real grade rows`() {
        val client = newClient()
        val raw = """{"cjData":[{"kcmc":"高等数学","bfzcj":"92","jd":"4.2","xf":"4.0"}]}"""
        assertEquals(raw, client.validateRowsJson(raw, "成绩"))
        val grades = ZfGradeParser.parse(raw)
        assertEquals(1, grades.size)
        assertEquals("高等数学", grades[0].name)
    }

    @Test
    fun `surfaces business error message instead of missing rows container`() {
        val client = newClient()
        val raw = """{"flag":"false","msg":"请先完成教学评价后再查询成绩"}"""
        val err = assertThrows(AppError.Business::class.java) {
            client.validateRowsJson(raw, "成绩")
        }
        assertTrue(err.message.orEmpty().contains("教学评价"))
    }

    @Test
    fun `still rejects unrelated empty array envelope AS-01`() {
        val client = newClient()
        val fakeEmpty = """{"foo":[],"msg":"未知错误"}"""
        assertThrows(AppError.Parse::class.java) {
            client.validateRowsJson(fakeEmpty, "成绩")
        }
    }

    @Test
    fun `surfaces primitive permission denied string as friendly business error`() {
        val client = newClient()
        val raw = "\"没有访问权限!\""
        val err = assertThrows(AppError.Business::class.java) {
            client.validateRowsJson(raw, "成绩")
        }
        assertTrue(err.message.orEmpty().contains("未开放成绩查询权限"))
        assertTrue(err.message.orEmpty().contains("没有访问权限"))
        val parsed = ZfGradeParser.parseChecked(raw)
        assertTrue(parsed is ZfRowsResult.Failure)
        assertEquals("没有访问权限!", (parsed as ZfRowsResult.Failure).message)
    }

    @Test
    fun `surfaces primitive business message string instead of missing rows container`() {
        val client = newClient()
        val raw = "\"请先完成本学期教学评价\""
        val err = assertThrows(AppError.Business::class.java) {
            client.validateRowsJson(raw, "成绩")
        }
        assertEquals("请先完成本学期教学评价", err.message)
    }

    @Test
    fun `isSessionReject detects JSON session timeout envelopes for silent relogin`() {
        val client = newClient()
        assertTrue(client.isSessionReject(200, """{"msg":"会话超时，请重新登录"}"""))
        assertTrue(client.isSessionReject(200, """{"code":"401","message":"未登录"}"""))
        assertFalse(client.isSessionReject(200, """{"items":[{"kcmc":"未登录安全导论","bfzcj":"90"}]}"""))
    }
}
