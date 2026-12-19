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

    @Test
    fun synthesizeFieldsFiltersOutAllYdxgAndEasyUiEngineMetadataKeys() {
        val leakedEngineMap = mapOf(
            "currentNodeToolbar" to """[{"TOOLBARID":"BU1001","TOOLBARHTML":"<a class=\"easyui-linkbutton\">提交</a>"}]""",
            "isNewDocFlag" to "true",
            "orunid" to "abc123",
            "actionNodeName" to "学生填报",
            "currentNodeConfig" to """{"NODEID":"T10001","NODENAME":"学生填报"}""",
            "processModConfig" to "{}",
            "applyLimitMsg" to "",
            "nextNodeConfig" to """[{"NODEID":"T10002"}]""",
            "isBackFlag" to "false",
            "reassignmentFlag" to "false",
            "CurrentUserDoc" to "{}",
            "_t" to "1700000000",
            "TaskAreaInForm" to "1",
            "remarkOnTop" to "false",
            "showSecondCopyTo" to "false",
            "isFirstNodeFlag" to "true",
            "actionUserName" to "张三",
            "UseSignImage" to "0",
            "nextNodeConditionExpression" to "",
            "unknownAsciiMeta" to "bar",
        )
        val fields = BpmFormParser.synthesizeFieldsFromPrefill(leakedEngineMap)
        assertTrue("Engine metadata keys must never leak to student form: $fields", fields.isEmpty())

        val realBusinessMap = leakedEngineMap + mapOf(
            "lxsj" to "2026-05-01 08:00",
            "lxqx" to "江西省吉安市",
            "jtgj" to "高铁",
        )
        val businessFields = BpmFormParser.synthesizeFieldsFromPrefill(realBusinessMap)
        assertEquals(3, businessFields.size)
        assertEquals("离校时间", businessFields.first { it.key == "lxsj" }.label)
        assertEquals("去向", businessFields.first { it.key == "lxqx" }.label)
        assertEquals("交通方式", businessFields.first { it.key == "jtgj" }.label)
    }

    @Test
    fun ydxgProtocolParsesHolidayDynamicFormAndBuildsSavePayloads() {
        val rawTaskForm = """
            {
              "meta": { "success": true, "statusCode": 200 },
              "data": {
                "docUnid": "doc_holiday_01",
                "processId": "f399348f-6977-4460-983a-34521d740662",
                "isNewDocFlag": "true",
                "isFirstNodeFlag": "true",
                "currentNodeConfig": "{\"NODEID\":\"T10001\",\"NODENAME\":\"学生登记\"}",
                "currentNodeToolbar": "[{\"TOOLBARID\":\"BU1001\",\"TOOLBARNAME\":\"提交\"}]",
                "nextNodeConfig": "[{\"NODEID\":\"T10002\",\"NodeName_Router\":\"辅导员审核\",\"initType\":\"task\",\"ENDBUSINESSID\":\"0\",\"userList\":[{\"userId\":\"T009\",\"userName\":\"李老师\"}]}]"
              }
            }
        """.trimIndent()

        assertTrue(BpmFormParser.looksLikeYdxgBpmPayload(rawTaskForm))

        val meta = BpmFormParser.parseYdxgFormMeta(
            data = Json.parseToJsonElement(rawTaskForm),
            fallbackProcessId = "f399348f-6977-4460-983a-34521d740662",
            fallbackDocUnid = "doc_holiday_01",
        )
        assertEquals("T10001", meta.currentNodeId)
        assertEquals("学生登记", meta.currentNodeName)
        assertEquals("EndUserTask", meta.actionId)
        assertEquals(1, meta.approvers.size)
        assertEquals("辅导员审核 · 李老师", meta.approvers.first().displayLabel)

        val rawFields = Json.parseToJsonElement(
            """
            [
              {
                "id": "f_xm",
                "title": "姓名",
                "blm": "xm",
                "bm": "T_JJR",
                "zsbm": "T_JJR",
                "bdkjlx": "input",
                "sfxs": "1",
                "sfbj": "0",
                "sfbt": "0",
                "value": "张三",
                "text": "张三"
              },
              {
                "id": "f_qx",
                "title": "离校去向",
                "blm": "lxqx",
                "bm": "T_JJR",
                "zsbm": "T_JJR",
                "bdkjlx": "radio",
                "bdkjcs": "{\"options\":[{\"label\":\"回家\",\"value\":\"1\"},{\"label\":\"留校\",\"value\":\"2\"}]}",
                "sfxs": "1",
                "sfbj": "1",
                "sfbt": "1",
                "value": ""
              },
              {
                "id": "f_lxsj",
                "title": "离校时间",
                "blm": "lxsj",
                "bm": "T_JJR",
                "zsbm": "T_JJR",
                "bdkjlx": "datetimepicker",
                "sfxs": "1",
                "sfbj": "1",
                "sfbt": "1",
                "value": ""
              },
              {
                "id": "f_hidden",
                "title": "内部隐藏列",
                "blm": "internal_col",
                "bdkjlx": "input",
                "sfxs": "0",
                "sfbj": "1"
              }
            ]
            """.trimIndent(),
        )
        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "离校信息", sjkyh = "sm", baseUrl = "api/sm-daily-mgr", flstdm = "stu", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
        assertEquals(3, parsed.size)
        assertEquals(BpmFieldKind.READONLY, parsed[0].field.kind)
        assertEquals("离校去向", parsed[1].field.label)
        assertEquals(BpmFieldKind.SELECT, parsed[1].field.kind)
        assertEquals(2, parsed[1].field.options.size)
        assertEquals(BpmFieldKind.DATETIME, parsed[2].field.kind)
        assertTrue(parsed[2].field.required)

        val session = YdxgFormSession(
            lcid = meta.processId,
            lcsqid = meta.docUnid,
            isNewDocFlag = "true",
            currentNodeId = meta.currentNodeId,
            currentNodeName = meta.currentNodeName,
            objId = "stu_01",
            pkid = "pk_01",
            jdid = "jd_01",
            categories = listOf(cat),
            fieldMetas = parsed.map { it.meta },
            nextNodes = meta.nextNodes,
        )
        val saveAllJson = Json.parseToJsonElement(
            BpmFormParser.buildYdxgSaveAllBody(
                session = session,
                fields = parsed.map { it.field },
                values = mapOf("f_qx" to "1", "f_lxsj" to "2026-05-01 09:00:00"),
            ),
        ).jsonObject
        assertTrue(saveAllJson["onedto"].toString().contains("回家"))
        assertTrue(saveAllJson["onedto"].toString().contains("2026-05-01 09:00:00"))

        val procJson = Json.parseToJsonElement(
            BpmFormParser.buildYdxgSaveProcessBody(
                session = session,
                selectedApprover = meta.approvers.first(),
                remark = "假期回家",
            ),
        ).jsonObject
        val bpmApply = procJson["bpmApplyInfo"]?.jsonObject
        assertEquals("EndUserTask", (bpmApply?.get("actionId") as? JsonPrimitive)?.contentOrNull)
        assertEquals("T009\$T10002", (bpmApply?.get("nextUserList") as? JsonPrimitive)?.contentOrNull)
        assertEquals("1", (procJson["spzt"] as? JsonPrimitive)?.contentOrNull)
    }
}
