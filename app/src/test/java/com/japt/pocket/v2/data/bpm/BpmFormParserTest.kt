package com.japt.pocket.v2.data.bpm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BpmFormParserTest {

    @Test
    fun parseFormJsonExtractsMetaAndPrefilledValues() {
        val raw = """
            {
              "meta": { "success": true, "statusCode": 200, "message": "ok" },
              "data": {
                "docUnid": "doc_12345",
                "WF_FormNumber": "F_STU_LEAVE_01",
                "arcformNumber": "F_STU_LEAVE_ARC",
                "WF_IsReadOnly": false,
                "WF_ProcessName": "学生请假审批表",
                "currentNodeName": "学生填报",
                "buttonList": [
                  { "id": "act_save", "name": "暂存" },
                  { "id": "act_submit", "name": "提交辅导员审批" }
                ],
                "xm": "张三",
                "xh": "20230001",
                "formData": {
                  "xy": "电子信息工程学院",
                  "lxdh": "13800001111"
                }
              }
            }
        """.trimIndent()

        val meta = BpmFormParser.parseFormJson(raw)
        assertEquals("doc_12345", meta.docUnid)
        assertEquals("F_STU_LEAVE_01", meta.formNumber)
        assertEquals("学生请假审批表", meta.title)
        assertEquals("学生填报", meta.currentNodeName)
        assertEquals("act_submit", meta.actionId)
        assertEquals("张三", meta.prefilledValues["xm"])
        assertEquals("20230001", meta.prefilledValues["xh"])
        assertEquals("电子信息工程学院", meta.prefilledValues["xy"])
        assertEquals("13800001111", meta.prefilledValues["lxdh"])
    }

    @Test
    fun parseFormJsonUsesArchiveFormNumberWhenReadOnly() {
        val raw = """
            {
              "data": {
                "docUnid": "doc_ro",
                "WF_FormNumber": "F_EDIT",
                "arcformNumber": "F_ARCHIVE",
                "WF_IsReadOnly": true
              }
            }
        """.trimIndent()

        val meta = BpmFormParser.parseFormJson(raw)
        assertEquals("F_ARCHIVE", meta.formNumber)
    }

    @Test
    fun parseDesignerConfigHandlesStringifiedTreeTableLabelsOptionsAndUnsupported() {
        val designerArray = """
            [
              {
                "name": "TableLayout",
                "children": [
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "基本信息" } }] }
                    ]
                  },
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "children": "姓名：" } }] },
                      {
                        "name": "td",
                        "children": [
                          { "name": "Input", "props": { "name": "xm", "readOnly": true } }
                        ]
                      },
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "* 请假类型" } }] },
                      {
                        "name": "td",
                        "children": [
                          {
                            "name": "Select",
                            "props": {
                              "name": "qjlx",
                              "options": [
                                { "label": "事假", "value": "1" },
                                { "label": "病假", "value": "2" }
                              ]
                            }
                          }
                        ]
                      }
                    ]
                  },
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "开始时间" } }] },
                      {
                        "name": "td",
                        "children": [
                          {
                            "name": "DatePicker",
                            "props": {
                              "name": "kssj",
                              "componentTitle": "请假开始时间",
                              "required": true,
                              "showTime": true,
                              "format": "YYYY-MM-DD HH:mm"
                            }
                          }
                        ]
                      },
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "外出地点" } }] },
                      {
                        "name": "td",
                        "children": [
                          {
                            "name": "Select",
                            "props": {
                              "name": "qx",
                              "options": { "type": "form", "formNumber": "F_DICT_CITY" }
                            }
                          }
                        ]
                      }
                    ]
                  },
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "请假事由" } }] },
                      {
                        "name": "td",
                        "children": [
                          { "name": "Textarea", "props": { "name": "qjyy", "required": true } }
                        ]
                      }
                    ]
                  },
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "隐藏字段" } }] },
                      {
                        "name": "td",
                        "children": [
                          { "name": "Input", "props": { "name": "hiddenToken", "hidden": true } }
                        ]
                      }
                    ]
                  },
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "证明材料" } }] },
                      {
                        "name": "td",
                        "children": [
                          { "name": "Upload", "props": { "name": "fj" } }
                        ]
                      }
                    ]
                  }
                ]
              }
            ]
        """.trimIndent()

        // 模拟 FORMDESIGNERCONFIG 为转义后的 JSON 字符串
        val escaped = Json.encodeToString(kotlinx.serialization.serializer<String>(), designerArray)
        val rawConfig = """{"meta":{"success":true},"data":{"FORMDESIGNERCONFIG":$escaped}}"""

        val fields = BpmFormParser.parseDesignerConfig(
            raw = rawConfig,
            prefilledValues = mapOf("xm" to "李四", "hiddenToken" to "keep_me"),
        )

        assertTrue(fields.any { it.kind == BpmFieldKind.SECTION && it.label == "基本信息" })
        val xm = fields.first { it.key == "xm" }
        assertEquals("姓名", xm.label)
        assertEquals(BpmFieldKind.READONLY, xm.kind)
        assertEquals("李四", xm.value)

        val qjlx = fields.first { it.key == "qjlx" }
        assertEquals("请假类型", qjlx.label)
        assertEquals(BpmFieldKind.SELECT, qjlx.kind)
        assertTrue(qjlx.required)
        assertEquals(2, qjlx.options.size)
        assertEquals("事假", qjlx.options[0].label)

        val kssj = fields.first { it.key == "kssj" }
        assertEquals("请假开始时间", kssj.label)
        assertEquals(BpmFieldKind.DATETIME, kssj.kind)
        assertTrue(kssj.required)

        // 远程数据源对象不伪造假选项
        val qx = fields.first { it.key == "qx" }
        assertEquals(BpmFieldKind.SELECT, qx.kind)
        assertTrue(qx.options.isEmpty())

        val qjyy = fields.first { it.key == "qjyy" }
        assertEquals(BpmFieldKind.MULTILINE, qjyy.kind)

        // 隐藏字段不渲染到表单控件列表
        assertFalse(fields.any { it.key == "hiddenToken" })

        // 附件上传标记为 UNSUPPORTED 且不阻断其他字段
        val fj = fields.first { it.key == "fj" }
        assertEquals(BpmFieldKind.UNSUPPORTED, fj.kind)
    }

    @Test
    fun looksLikeNotLoggedInDetectsHttp500ChineseMessageAndCasHtml() {
        val http500Body = """{"meta":{"success":false,"statusCode":500,"message":"请先登录系统后再操作"},"data":null}"""
        val anonBody = """{"data":{},"meta":{"message":"匿名填报凭证无效或无权访问该流程","statusCode":500,"success":false}}"""
        assertTrue(BpmFormParser.looksLikeNotLoggedIn(500, http500Body))
        assertTrue(BpmFormParser.looksLikeNotLoggedIn(500, anonBody))
        assertTrue(BpmFormParser.looksLikeNotLoggedIn(401, """{"data":{},"meta":{"message":"无权访问该表单数据","statusCode":401,"success":false}}"""))
        assertTrue(BpmFormParser.looksLikeNotLoggedIn(200, """{"meta":{"statusCode":302,"message":"会话已失效"}}"""))
        assertTrue(BpmFormParser.looksLikeNotLoggedIn(200, "<html><form action='https://cas.japt.com.cn:6080/lyuapServer/login'>统一身份认证</form></html>"))
        assertFalse(BpmFormParser.looksLikeNotLoggedIn(200, """{"meta":{"success":true,"statusCode":200},"data":{"docUnid":"abc"}}"""))
    }

    @Test
    fun parseApproversAndBuildSubmitPayloadPreserveHiddenValuesAndKeywords() {
        val approverRaw = """
            {
              "meta": { "success": true },
              "data": {
                "nodeList": [
                  {
                    "nodeId": "N_FDY",
                    "nodeName": "辅导员审批",
                    "actionId": "act_fdy",
                    "userList": [
                      { "userId": "T001", "userName": "王老师" }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val approvers = BpmFormParser.parseApprovers(approverRaw)
        assertEquals(1, approvers.size)
        assertEquals("辅导员审批 · 王老师", approvers.first().displayLabel)

        val form = BpmLeaveForm(
            processId = "proc_01",
            docUnid = "doc_01",
            actionId = "act_default",
            initialValues = mapOf("hiddenToken" to "keep_me", "xm" to "张三"),
        )
        val payloadStr = BpmFormParser.buildSubmitPayload(
            form = form,
            values = mapOf("qjlx" to "1", "qjyy" to "回家办事", "__sec_0" to "ignore"),
            selectedApprover = approvers.first(),
            remark = "请批准",
        )
        val obj: JsonObject = Json.parseToJsonElement(payloadStr).jsonObject
        fun str(k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull

        assertEquals("proc_01", str("processId"))
        assertEquals("doc_01", str("docUnid"))
        assertEquals("act_fdy", str("actionId"))
        assertEquals("N_FDY", str("nextNodeId"))
        assertEquals("T001", str("nextUserList"))
        assertEquals("请批准", str("remark"))
        assertEquals("keep_me", str("hiddenToken"))
        assertEquals("1", str("qjlx"))
        assertEquals("回家办事", str("qjyy"))
        assertFalse(obj.containsKey("__sec_0"))
    }

    @Test
    fun doubleUriEncodeMatchesBpmGatewayConvention() {
        val encoded = BpmClient.doubleUriEncode("张三")
        assertTrue(encoded.contains("%25"))
        assertFalse(encoded.contains(" "))
        assertEquals("", BpmClient.doubleUriEncode("   "))
    }

    @Test
    fun refineFieldSemanticsDemotesShortTextareaAndKeepsReasonMultiline() {
        val (destKind, _) = BpmFormParser.refineFieldSemantics(
            key = "wcqx",
            label = "外出目的地",
            value = "",
            kind = BpmFieldKind.MULTILINE,
            options = emptyList(),
            explicitReadOnly = false,
        )
        assertEquals(BpmFieldKind.TEXT, destKind)

        val (remarkKind, _) = BpmFormParser.refineFieldSemantics(
            key = "bz",
            label = "备注",
            value = "",
            kind = BpmFieldKind.MULTILINE,
            options = emptyList(),
            explicitReadOnly = false,
        )
        assertEquals(BpmFieldKind.TEXT, remarkKind)

        val (daysKind, _) = BpmFormParser.refineFieldSemantics(
            key = "qjts",
            label = "请假天数",
            value = "",
            kind = BpmFieldKind.MULTILINE,
            options = emptyList(),
            explicitReadOnly = false,
        )
        assertEquals(BpmFieldKind.NUMBER, daysKind)

        val (reasonKind, _) = BpmFormParser.refineFieldSemantics(
            key = "qjyy",
            label = "请假事由",
            value = "",
            kind = BpmFieldKind.MULTILINE,
            options = emptyList(),
            explicitReadOnly = false,
        )
        assertEquals(BpmFieldKind.MULTILINE, reasonKind)
    }
}
