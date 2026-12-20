package com.japt.pocket.v2.data.bpm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖 YDXG/标准 BPM 表单的“不可残缺提交”约束：
 * 必填附件、一对多子表、隐藏必填、只读必填缺失都必须在提交前阻断，且写请求构造器不得伪造数据；
 * 可选附件留空时则必须允许继续提交，不能被“不支持附件”误伤。
 */
class BpmSubmissionSafetyTest {

    private fun ydxgField(
        id: String,
        title: String,
        bdkjlx: String,
        sfxs: String = "1",
        sfbj: String = "1",
        sfbt: String = "0",
        value: String? = "",
        bdkcs: String? = null,
    ): String = buildString {
        append("{")
        append("\"id\":\"$id\",\"title\":\"$title\",\"blm\":\"$id\",\"bm\":\"T_1\",\"zsbm\":\"T_1\",")
        append("\"bdkjlx\":\"$bdkjlx\",\"sfxs\":\"$sfxs\",\"sfbj\":\"$sfbj\",\"sfbt\":\"$sfbt\"")
        if (value != null) append(",\"value\":\"$value\"")
        if (bdkcs != null) append(",\"bdkjcs\":\"${bdkcs.replace("\"", "\\\"")}\"")
        append("}")
    }

    @Test
    fun ydxgOneToManyCategoryIsPreservedAsBlockerAndManydtoIsNeverFabricated() {
        val categories = BpmFormParser.parseYdxgCategories(
            Json.parseToJsonElement(
                """
                {
                  "categoryList": [
                    {"flid":"cat_main","flmc":"离校信息","sfydd":"0","pxh":1},
                    {"flid":"cat_people","flmc":"同行人","sfydd":"1","pxh":2}
                  ]
                }
                """.trimIndent(),
            ),
        )
        assertEquals(2, categories.size)
        assertFalse(categories[0].isOneToMany)
        assertTrue(categories[1].isOneToMany)
        assertEquals("同行人", categories[1].flmc)

        val mainField = BpmField(
            key = "f_qx",
            label = "离校去向",
            kind = BpmFieldKind.SELECT,
            required = true,
            options = listOf(BpmOption("回家", "1"), BpmOption("留校", "2")),
            componentType = "radio",
        )
        val session = YdxgFormSession(
            lcid = "proc_1",
            lcsqid = "doc_1",
            objId = "stu_1",
            categories = categories,
            fieldMetas = listOf(
                YdxgFieldMeta(id = "f_qx", flid = "cat_main", bdkjlx = "radio", bm = "T_1", zsbm = "T_1", blm = "f_qx", title = "离校去向"),
            ),
        )
        val form = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = listOf(mainField),
            ydxgSession = session,
        )
        assertTrue(form.oneToManyCategories.any { it.flid == "cat_people" })
        assertTrue(form.hasCapabilityBlockers)

        val audit = BpmFormParser.auditSubmission(form, mapOf("f_qx" to "1"))
        assertFalse("主表填写完整也不能掩盖缺失的一对多子表", audit.canSubmit)
        assertTrue(audit.blockers.any { it.contains("一对多子表") && it.contains("同行人") })
        assertTrue(audit.missingRequired.isEmpty())

        val error = runCatching {
            BpmFormParser.buildYdxgSaveAllBody(session, listOf(mainField), mapOf("f_qx" to "1"))
        }.exceptionOrNull()
        assertTrue("写请求构造器必须拒绝一对多表单，不能生成空 manydto 蒙混提交", error is IllegalArgumentException)
        assertTrue(error?.message.orEmpty().contains("一对多子表"))
        assertFalse(error?.message.orEmpty().contains("\"manydto\""))
    }

    @Test
    fun ydxgHiddenRequiredFieldWithoutPrefillIsReportedAndBlocksSubmit() {
        val rawFields = Json.parseToJsonElement(
            "[${ydxgField("f_qx", "离校去向", "input", value = "")},${
                ydxgField("f_hidden", "隐藏必填项", "input", sfxs = "0", sfbt = "1", value = "")
            },${
                ydxgField("f_hidden_ok", "已预填的隐藏必填项", "input", sfxs = "0", sfbt = "1", value = "20230001")
            }]",
        )
        val hidden = BpmFormParser.collectYdxgHiddenBlockers(rawFields)
        assertEquals(listOf("隐藏必填项"), hidden)

        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "基本信息", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
        assertEquals("隐藏项不能渲染成可填写控件，但必须进入阻断清单", 1, parsed.size)
        val session = YdxgFormSession(
            lcid = "proc_1",
            lcsqid = "doc_1",
            objId = "stu_1",
            categories = listOf(cat),
            fieldMetas = parsed.map { it.meta },
            extraBlockers = hidden.map { "隐藏必填项「$it」当前无法填写且未预填，本次不会提交，请前往学校网页端处理。" },
        )
        val form = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = parsed.map { it.field },
            ydxgSession = session,
        )
        val audit = BpmFormParser.auditSubmission(form, mapOf("f_qx" to "已填写"))
        assertFalse(audit.canSubmit)
        assertTrue(audit.blockers.any { it.contains("隐藏必填项") })
        assertTrue(audit.blockers.any { it.startsWith("隐藏必填项「隐藏必填项」") })
    }

    @Test
    fun ydxgUploadAndBlankReadonlyRequiredAreBlockedAndCannotBeSaved() {
        val rawFields = Json.parseToJsonElement(
            "[${ydxgField("f_file", "证明材料", "upload", sfbt = "1", value = "")},${
                ydxgField("f_xm", "姓名", "input", sfbj = "0", sfbt = "1", value = "")
            },${ydxgField("f_memo", "备注", "input", sfbt = "0", value = "ok")}]",
        )
        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "材料", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
        val upload = parsed.first { it.field.key == "f_file" }
        val readonly = parsed.first { it.field.key == "f_xm" }

        assertEquals(BpmFieldKind.UNSUPPORTED, upload.field.kind)
        assertTrue("不能清掉附件的服务端必填标记", upload.field.required)
        assertFalse(upload.field.isEditable)
        assertEquals(BpmFieldKind.READONLY, readonly.field.kind)
        assertTrue("不能清掉只读字段的服务端必填标记", readonly.field.required)

        val session = YdxgFormSession(
            lcid = "proc_1",
            lcsqid = "doc_1",
            objId = "stu_1",
            categories = listOf(cat),
            fieldMetas = parsed.map { it.meta },
        )
        val form = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = parsed.map { it.field },
            ydxgSession = session,
        )
        val audit = BpmFormParser.auditSubmission(form, mapOf("f_memo" to "ok"))
        assertFalse(audit.canSubmit)
        assertTrue(audit.blockers.any { it.contains("附件上传") && it.contains("证明材料") })
        assertTrue(audit.blockers.any { it.contains("只读") && it.contains("姓名") })
        assertTrue(audit.missingRequired.isEmpty())

        val saveError = runCatching {
            BpmFormParser.buildYdxgSaveAllBody(session, parsed.map { it.field }, mapOf("f_memo" to "ok"))
        }.exceptionOrNull()
        assertTrue(saveError is IllegalArgumentException)
        assertTrue(saveError?.message.orEmpty().contains("暂不支持"))
    }

    @Test
    fun ydxgOptionalBlankUploadDoesNotBlockAndIsOmittedFromSaveBody() {
        val rawFields = Json.parseToJsonElement(
            "[${ydxgField("f_file", "证明材料（选填）", "upload", sfbt = "0", value = "")},${
                ydxgField("f_memo", "请假事由", "input", sfbt = "1", value = "")
            }]",
        )
        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "请假信息", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
        val upload = parsed.first { it.field.key == "f_file" }
        assertEquals(BpmFieldKind.UNSUPPORTED, upload.field.kind)
        assertFalse("可选附件的服务端必填标记仍为否", upload.field.required)

        val session = YdxgFormSession(
            lcid = "proc_1",
            lcsqid = "doc_1",
            objId = "stu_1",
            categories = listOf(cat),
            fieldMetas = parsed.map { it.meta },
        )
        val form = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = parsed.map { it.field },
            ydxgSession = session,
        )
        assertTrue(form.blockingUnsupportedFields.isEmpty())
        val audit = BpmFormParser.auditSubmission(form, mapOf("f_memo" to "家中有事"))
        assertTrue("可选附件留空不应阻断表单：${audit.blockers}", audit.canSubmit)
        assertTrue(audit.blockers.isEmpty())
        assertTrue(audit.missingRequired.isEmpty())

        val body = Json.parseToJsonElement(
            BpmFormParser.buildYdxgSaveAllBody(
                session = session,
                fields = parsed.map { it.field },
                values = mapOf("f_memo" to "家中有事"),
            ),
        ).jsonObject
        val onedto = body["onedto"].toString()
        assertTrue(onedto.contains("请假事由"))
        assertTrue(onedto.contains("家中有事"))
        assertFalse("不能伪造附件字段或上传值", onedto.contains("f_file"))
        assertEquals("[]", body["manydto"].toString())
    }

    @Test
    fun ydxgRequiredUploadWithPrefilledValueIsBlockedBecauseSaveCannotCarryIt() {
        val rawFields = Json.parseToJsonElement(
            "[${ydxgField("f_file", "已有材料", "upload", sfbt = "1", value = "file_123")},${
                ydxgField("f_memo", "备注", "input", sfbt = "1", value = "ok")
            }]",
        )
        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "材料", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
        val upload = parsed.first { it.field.key == "f_file" }
        assertTrue(upload.field.required)
        assertFalse(upload.field.value.isBlank())
        val session = YdxgFormSession(
            lcid = "proc_1",
            lcsqid = "doc_1",
            objId = "stu_1",
            categories = listOf(cat),
            fieldMetas = parsed.map { it.meta },
        )
        val form = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = parsed.map { it.field },
            ydxgSession = session,
        )
        assertEquals(listOf("f_file"), form.blockingUnsupportedFields.map { it.key })
        val audit = BpmFormParser.auditSubmission(form, mapOf("f_memo" to "ok"))
        assertFalse("已有必填附件但无法随保存提交时必须阻断：${audit.blockers}", audit.canSubmit)
        assertTrue(audit.blockers.any { it.contains("已有材料") && it.contains("附件上传") && it.contains("已有") })
        assertTrue(audit.missingRequired.isEmpty())
        val saveError = runCatching {
            BpmFormParser.buildYdxgSaveAllBody(
                session = session,
                fields = parsed.map { it.field },
                values = mapOf("f_memo" to "ok"),
            )
        }.exceptionOrNull()
        assertTrue("不能生成一个悄悄漏掉已有附件的 onedto", saveError is IllegalArgumentException)
        assertTrue(saveError?.message.orEmpty().contains("已有材料"))
    }

    @Test
    fun ydxgOptionalUploadWithPrefilledValueIsBlockedAndCannotBeSaved() {
        val rawFields = Json.parseToJsonElement(
            "[${ydxgField("f_file", "补充材料", "upload", sfbt = "0", value = "file_123")},${
                ydxgField("f_memo", "备注", "input", sfbt = "1", value = "")
            }]",
        )
        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "材料", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
        val upload = parsed.first { it.field.key == "f_file" }
        assertFalse(upload.field.required)
        assertEquals("file_123", upload.field.value)
        val session = YdxgFormSession(
            lcid = "proc_1",
            lcsqid = "doc_1",
            objId = "stu_1",
            categories = listOf(cat),
            fieldMetas = parsed.map { it.meta },
        )
        val form = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = parsed.map { it.field },
            ydxgSession = session,
        )
        assertEquals(listOf("f_file"), form.blockingUnsupportedFields.map { it.key })
        val audit = BpmFormParser.auditSubmission(form, mapOf("f_memo" to "家中有事"))
        assertFalse("可选但已有附件时仍不能悄悄丢掉：${audit.blockers}", audit.canSubmit)
        assertTrue(audit.blockers.any { it.contains("补充材料") && it.contains("附件上传") && it.contains("已有填写") })
        assertFalse("这是已有内容无法携带，不是必填项缺失：${audit.blockers}", audit.blockers.any { it.contains("必填项") })
        assertTrue(audit.missingRequired.isEmpty())
        val saveError = runCatching {
            BpmFormParser.buildYdxgSaveAllBody(
                session = session,
                fields = parsed.map { it.field },
                values = mapOf("f_memo" to "家中有事"),
            )
        }.exceptionOrNull()
        assertTrue("可选附件已有服务端值时，save-all 也必须拒绝漏报", saveError is IllegalArgumentException)
        assertTrue(saveError?.message.orEmpty().contains("补充材料"))
    }

    @Test
    fun ydxgEmptyOptionalAttachmentsAcrossMetadataVersionsDoNotBlock() {
        val attachmentVariants = listOf(
            // bool 与数值标志，以及同一语义的不同大小写/下划线名称
            """{"id":"f_file","title":"附件","bdkjlx":"upload","sfxs":true,"sfbj":true,"sfbt":false,"value":""}""",
            """{"id":"f_file","title":"附件","bdkjlx":"fileUpload","sfxs":1,"sfbj":1,"sfbt":0,"value":"[]"}""",
            """{"id":"f_file","title":"附件","bdkjlx":"attachment","sfxs":"true","sfbj":"true","sfbt":"false","value":"  "}""",
            """{"id":"f_file","title":"附件","bdkjlx":"upload_image","sfxs":"1","sfbj":"0","sfbt":"0","value":"{}"}""",
            // 可选只读附件仍无可提交能力，但未填写时不应阻断；required 可能是 sfbt 的别名
            """{"id":"f_file","title":"附件","bdkjlx":"annex","sfxs":"1","sfbj":"1","required":false,"value":"{}"}""",
            // 服务端可能把空附件序列化为带引号的字符串、JSON null、undefined 或真实空容器
            """{"id":"f_file","title":"附件","bdkjlx":"pic_upload","sfxs":"1","sfbj":"1","sfbt":"0","value":"\"[]\""}""",
            """{"id":"f_file","title":"附件","bdkjlx":"fujian_upload","sfxs":"1","sfbj":"1","sfbt":"0","value":"null"}""",
            """{"id":"f_file","title":"附件","bdkjlx":"file_upload","sfxs":"1","sfbj":"1","sfbt":"0","value":"undefined"}""",
            """{"id":"f_file","title":"附件","bdkjlx":"fileInput","sfxs":"1","sfbj":"1","sfbt":"否","value":[]}""",
            """{"id":"f_file","title":"附件","bdkjlx":"upload","sfxs":"1","sfbj":"1","sfbt":"否","value":{}}""",
            // 扩展元数据可能是已解码对象而不是 JSON 字符串，且 sfbt/sfbj 可能只在对象内。
            """{"id":"f_file","title":"附件","bdkjlx":"upload","sfxs":"1","value":"","bdkjcs":{"sfbt":false,"sfbj":false,"defaultValue":"[]"}}""",
        )
        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "材料", pxh = 1)
        for ((index, rawAttachment) in attachmentVariants.withIndex()) {
            val rawFields = Json.parseToJsonElement(
                "[$rawAttachment,${ydxgField("f_memo", "备注", "input", sfbt = "1", value = "ok")}]",
            )
            val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
            val upload = parsed.first { it.field.key == "f_file" }
            assertEquals(BpmFieldKind.UNSUPPORTED, upload.field.kind)
            assertFalse("变体 $index 应为可选: ${upload.field}", upload.field.required)
            assertTrue("空附件序列化形式不应被当成已有值，变体 $index: '${upload.field.value}'", upload.field.value.isBlank())
            val session = YdxgFormSession(
                lcid = "proc_1",
                lcsqid = "doc_1",
                objId = "stu_1",
                categories = listOf(cat),
                fieldMetas = parsed.map { it.meta },
            )
            val form = BpmLeaveForm(
                processId = "proc_1",
                docUnid = "doc_1",
                fields = parsed.map { it.field },
                ydxgSession = session,
            )
            assertTrue("可选空控件不应进入阻断列表，变体 $index", form.blockingUnsupportedFields.isEmpty())
            val audit = BpmFormParser.auditSubmission(form, mapOf("f_memo" to "ok", "f_file" to ""))
            assertTrue("空且可选附件必须放行，变体 $index：${audit.blockers}", audit.canSubmit)
            assertTrue(audit.blockers.isEmpty())
        }
    }

    @Test
    fun ydxgHiddenAttachmentMetadataStillHonorsRequiredAndEmptyValue() {
        val rawFields = Json.parseToJsonElement(
            """[
                {"id":"f_hidden_optional","title":"隐藏可选附件","bdkjlx":"upload","sfxs":false,"sfbj":true,"sfbt":false,"value":[]},
                {"id":"f_hidden_required","title":"隐藏必填附件","bdkjlx":"upload","sfxs":"0","sfbj":true,"sfbt":true,"value":"{}"},
                {
                    "id":"f_hidden_obj_optional","title":"对象元数据隐藏可选附件","bdkjlx":"upload","value":"",
                    "bdkjcs":{"visible":false,"required":false,"editable":true}
                },
                {
                    "id":"f_hidden_obj_required","title":"对象元数据隐藏必填附件","bdkjlx":"upload","sfxs":0,"value":"",
                    "bdkjcs":{"sfbt":true,"sfbj":true,"defaultValue":[]}
                }
            ]""",
        )
        val hidden = BpmFormParser.collectYdxgHiddenBlockers(rawFields)
        assertEquals(listOf("隐藏必填附件", "对象元数据隐藏必填附件"), hidden)
        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "材料", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
        assertTrue("隐藏控件不属于可见表单，但其中必填项已由隐藏审计拦截", parsed.isEmpty())
    }

    @Test
    fun ydxgRequiredEmptyUploadWithBooleanMetadataBlocksAsMissingUnsupported() {
        val rawFields = Json.parseToJsonElement(
            """[
                {"id":"f_file","title":"必交附件","bdkjlx":"upload","sfxs":true,"sfbj":true,"sfbt":true,"value":[]},
                {"id":"f_memo","title":"备注","bdkjlx":"input","sfxs":true,"sfbt":true,"value":"ok"}
            ]""",
        )
        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "材料", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
        val upload = parsed.first { it.field.key == "f_file" }.field
        assertTrue(upload.required)
        assertTrue(upload.value.isBlank())
        val session = YdxgFormSession(
            lcid = "proc_1",
            lcsqid = "doc_1",
            objId = "stu_1",
            categories = listOf(cat),
            fieldMetas = parsed.map { it.meta },
        )
        val fields = parsed.map { it.field }
        val form = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = fields,
            ydxgSession = session,
        )
        val audit = BpmFormParser.auditSubmission(form, mapOf("f_memo" to "ok"))
        assertFalse("真正必填的附件为空仍须阻断", audit.canSubmit)
        assertTrue(audit.blockers.any { it.contains("必填项") && it.contains("必交附件") && it.contains("附件上传") })
        assertTrue("不支持项的缺失由 blockers 表达，不能混成可填写字段缺失", audit.missingRequired.isEmpty())
        val saveError = runCatching {
            BpmFormParser.buildYdxgSaveAllBody(session = session, fields = fields, values = mapOf("f_memo" to "ok"))
        }.exceptionOrNull()
        assertTrue(saveError is IllegalArgumentException)
        assertTrue(saveError?.message.orEmpty().contains("必交附件"))
    }

    @Test
    fun ydxgOptionalUploadWithExistingStructuredValueBlocksEvenWhenFlagIsNotRequired() {
        val rawFields = Json.parseToJsonElement(
            """[
                {
                    "id":"f_file","title":"佐证材料","bdkjlx":"upload","sfxs":"1","sfbj":"1","sfbt":false,
                    "value":[{"fileId":"f_1","fileName":"proof.pdf"}]
                },
                {"id":"f_memo","title":"备注","bdkjlx":"input","sfxs":"1","sfbt":"1","value":"ok"}
            ]""",
        )
        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "材料", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
        val upload = parsed.first { it.field.key == "f_file" }.field
        assertFalse(upload.required)
        assertTrue(upload.value.contains("proof.pdf"))
        val session = YdxgFormSession(
            lcid = "proc_1",
            lcsqid = "doc_1",
            objId = "stu_1",
            categories = listOf(cat),
            fieldMetas = parsed.map { it.meta },
        )
        val fields = parsed.map { it.field }
        val form = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = fields,
            ydxgSession = session,
        )
        assertEquals(listOf("f_file"), form.blockingUnsupportedFields.map { it.key })
        val audit = BpmFormParser.auditSubmission(form, mapOf("f_memo" to "ok"))
        assertFalse(audit.canSubmit)
        assertTrue(audit.blockers.any { it.contains("佐证材料") && it.contains("附件上传") && it.contains("已有填写") })
        assertFalse(audit.blockers.any { it.contains("必填项") })
        val saveError = runCatching {
            BpmFormParser.buildYdxgSaveAllBody(session = session, fields = fields, values = mapOf("f_memo" to "ok"))
        }.exceptionOrNull()
        assertTrue("真实非空附件数组不能被当作空容器漏报", saveError is IllegalArgumentException)
    }

    @Test
    fun ydxgRuntimeValuesCannotBypassUnsupportedValueSafety() {
        val rawFields = Json.parseToJsonElement(
            "[${ydxgField("f_file", "补充材料", "upload", sfbt = "0", value = "")},${
                ydxgField("f_memo", "备注", "input", sfbt = "1", value = "")
            }]",
        )
        val cat = YdxgCategoryMeta(flid = "cat_1", flmc = "材料", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(rawFields, cat, isEditForm = true)
        val session = YdxgFormSession(
            lcid = "proc_1",
            lcsqid = "doc_1",
            objId = "stu_1",
            categories = listOf(cat),
            fieldMetas = parsed.map { it.meta },
        )
        val fields = parsed.map { it.field }
        val form = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = fields,
            ydxgSession = session,
        )
        for (emptyText in listOf("", "   ")) {
            val allowed = BpmFormParser.auditSubmission(
                form,
                mapOf("f_memo" to "家中有事", "f_file" to emptyText),
            )
            assertTrue("空值覆盖仍应放行可选附件：'$emptyText'", allowed.canSubmit)
            assertTrue(allowed.blockers.isEmpty())
        }
        val blocked = BpmFormParser.auditSubmission(
            form,
            mapOf("f_memo" to "家中有事", "f_file" to "uploaded_but_not_submittable.pdf"),
        )
        assertFalse("即使实时值来自调用方，非空不可提交值也不能被漏掉", blocked.canSubmit)
        assertTrue(blocked.blockers.any { it.contains("补充材料") && it.contains("附件上传") && it.contains("已有填写") })
        val saveError = runCatching {
            BpmFormParser.buildYdxgSaveAllBody(
                session = session,
                fields = fields,
                values = mapOf("f_memo" to "家中有事", "f_file" to "uploaded_but_not_submittable.pdf"),
            )
        }.exceptionOrNull()
        assertTrue(saveError is IllegalArgumentException)

        // 服务端预填了值，即使调用方误传空覆盖，也不能掩盖已有数据。
        val prefilledParsed = BpmFormParser.parseYdxgFields(
            Json.parseToJsonElement(
                "[${ydxgField("f_file", "补充材料", "upload", sfbt = "0", value = "server_file")},${
                    ydxgField("f_memo", "备注", "input", sfbt = "1", value = "")
                }]",
            ),
            cat,
            isEditForm = true,
        )
        val prefilledForm = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = prefilledParsed.map { it.field },
            ydxgSession = session.copy(fieldMetas = prefilledParsed.map { it.meta }),
        )
        val stillBlocked = BpmFormParser.auditSubmission(
            prefilledForm,
            mapOf("f_memo" to "家中有事", "f_file" to ""),
        )
        assertFalse("空覆盖不能把服务端已有附件抹掉后放行", stillBlocked.canSubmit)
        assertTrue(stillBlocked.blockers.any { it.contains("补充材料") && it.contains("已有填写") })
    }

    @Test
    fun standardOptionalUploadWithPrefilledValueBlocksInsteadOfSilentlyDropping() {
        val rawDesigner = """
            [
              {
                "name": "TableLayout",
                "children": [
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "补充材料" } }] },
                      { "name": "td", "children": [{ "name": "Upload", "props": { "name": "fj_optional", "required": false } }] }
                    ]
                  },
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "请假事由" } }] },
                      { "name": "td", "children": [{ "name": "Textarea", "props": { "name": "qjyy", "required": true } }] }
                    ]
                  }
                ]
              }
            ]
        """.trimIndent()
        val fields = BpmFormParser.parseDesignerConfig(
            raw = rawDesigner,
            prefilledValues = mapOf("fj_optional" to "server_file_1"),
        )
        val upload = fields.first { it.key == "fj_optional" }
        assertEquals(BpmFieldKind.UNSUPPORTED, upload.kind)
        assertFalse(upload.required)
        assertEquals("server_file_1", upload.value)
        val form = BpmLeaveForm(processId = "proc_std", docUnid = "doc_std", fields = fields)
        assertEquals(listOf("fj_optional"), form.blockingUnsupportedFields.map { it.key })
        val audit = BpmFormParser.auditSubmission(form, mapOf("qjyy" to "家中急事"))
        assertFalse("普通流程的可选附件已有值时也不能静默丢弃", audit.canSubmit)
        assertTrue(audit.blockers.any { it.contains("附件上传") && it.contains("已有填写") && it.contains("补充材料") })
        assertTrue(audit.missingRequired.isEmpty())
    }

    @Test
    fun unknownRequiredUnsupportedWidgetStillBlocksWhileUnknownOptionalBlankDoesNot() {
        val requiredUnknown = BpmField(
            key = "custom_score",
            label = "自定义评分",
            kind = BpmFieldKind.UNSUPPORTED,
            required = true,
            componentType = "customWidget",
            value = "",
        )
        val requiredForm = BpmLeaveForm(processId = "proc_std", docUnid = "doc_std", fields = listOf(requiredUnknown))
        assertEquals(listOf("custom_score"), requiredForm.blockingUnsupportedFields.map { it.key })
        val requiredAudit = BpmFormParser.auditSubmission(requiredForm, emptyMap())
        assertFalse("未知控件不能因为不是附件就被放行", requiredAudit.canSubmit)
        assertTrue(requiredAudit.blockers.any { it.contains("必填项") && it.contains("自定义评分") && it.contains("暂不支持的项目") })
        assertTrue(requiredAudit.missingRequired.isEmpty())

        val optionalUnknown = requiredUnknown.copy(key = "custom_optional", label = "自定义备注", required = false)
        val optionalForm = BpmLeaveForm(processId = "proc_std", docUnid = "doc_std", fields = listOf(optionalUnknown))
        val optionalAudit = BpmFormParser.auditSubmission(optionalForm, emptyMap())
        assertTrue("空且可选的未知控件不应阻断，不论控件是否为附件", optionalAudit.canSubmit)
        assertTrue(optionalForm.blockingUnsupportedFields.isEmpty())
        assertTrue(optionalAudit.blockers.isEmpty())
    }

    @Test
    fun standardOptionalUploadIsSkippedWhileRequiredEditableFieldsStillValidated() {
        val rawDesigner = """
            [
              {
                "name": "TableLayout",
                "children": [
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "补充材料" } }] },
                      { "name": "td", "children": [{ "name": "Upload", "props": { "name": "fj_optional", "required": false } }] }
                    ]
                  },
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "请假事由" } }] },
                      { "name": "td", "children": [{ "name": "Textarea", "props": { "name": "qjyy", "required": true } }] }
                    ]
                  }
                ]
              }
            ]
        """.trimIndent()
        val fields = BpmFormParser.parseDesignerConfig(raw = rawDesigner, prefilledValues = emptyMap())
        val upload = fields.first { it.key == "fj_optional" }
        assertEquals(BpmFieldKind.UNSUPPORTED, upload.kind)
        assertFalse(upload.required)
        val form = BpmLeaveForm(processId = "proc_std", docUnid = "doc_std", fields = fields)

        val missingReason = BpmFormParser.auditSubmission(form, emptyMap())
        assertFalse(missingReason.canSubmit)
        assertTrue(missingReason.blockers.isEmpty())
        assertEquals(listOf("qjyy"), missingReason.missingRequired.map { it.key })

        val ready = BpmFormParser.auditSubmission(form, mapOf("qjyy" to "家中急事"))
        assertTrue(ready.canSubmit)
        assertTrue(ready.blockers.isEmpty())
        val submit = BpmFormParser.buildSubmitFormFields(form, mapOf("qjyy" to "家中急事"))
        assertEquals("家中急事", submit["qjyy"])
        assertFalse("可选附件未选择时不应伪造上传值", submit.containsKey("fj_optional"))
    }

    @Test
    fun standardBpmKeepsRequiredOnUnsupportedAndReadonlyAndBlocksAudit() {
        val rawDesigner = """
            [
              {
                "name": "TableLayout",
                "children": [
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "证明材料" } }] },
                      { "name": "td", "children": [{ "name": "Upload", "props": { "name": "fj", "required": true } }] }
                    ]
                  },
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "学号" } }] },
                      {
                        "name": "td",
                        "children": [
                          { "name": "Input", "props": { "name": "xh", "readOnly": true, "required": true } }
                        ]
                      }
                    ]
                  },
                  {
                    "name": "tr",
                    "children": [
                      { "name": "td", "children": [{ "name": "Label", "props": { "text": "请假事由" } }] },
                      { "name": "td", "children": [{ "name": "Textarea", "props": { "name": "qjyy", "required": true } }] }
                    ]
                  }
                ]
              }
            ]
        """.trimIndent()
        val fields = BpmFormParser.parseDesignerConfig(raw = rawDesigner, prefilledValues = emptyMap())
        val upload = fields.first { it.key == "fj" }
        val readonly = fields.first { it.key == "xh" }
        val reason = fields.first { it.key == "qjyy" }
        assertEquals(BpmFieldKind.UNSUPPORTED, upload.kind)
        assertTrue(upload.required)
        assertEquals(BpmFieldKind.READONLY, readonly.kind)
        assertTrue(readonly.required)
        assertTrue(reason.required)

        val form = BpmLeaveForm(processId = "proc_std", docUnid = "doc_std", fields = fields)
        val blocked = BpmFormParser.auditSubmission(form, mapOf("qjyy" to "家中急事"))
        assertFalse(blocked.canSubmit)
        assertTrue(blocked.blockers.any { it.contains("附件上传") })
        assertTrue(blocked.blockers.any { it.contains("只读") })
        assertTrue("已填写的必填项不应再报缺失", blocked.missingRequired.isEmpty())
        assertTrue(form.hasSchemaFields)
    }

    @Test
    fun missingRequiredEditableFieldBlocksAuditUntilFilled() {
        val fields = listOf(
            BpmField(key = "qjyy", label = "请假事由", kind = BpmFieldKind.MULTILINE, required = true),
            BpmField(key = "lxdh", label = "联系电话", kind = BpmFieldKind.TEXT, required = false),
        )
        val form = BpmLeaveForm(processId = "proc_std", docUnid = "doc_std", fields = fields)

        val missing = BpmFormParser.auditSubmission(form, emptyMap())
        assertFalse(missing.canSubmit)
        assertEquals(listOf("qjyy"), missing.missingRequired.map { it.key })
        assertEquals(listOf("请假事由"), missing.missingLabels)
        assertTrue(missing.message.orEmpty().contains("请假事由"))

        val blankOverride = BpmFormParser.auditSubmission(form, mapOf("qjyy" to "   "))
        assertFalse(blankOverride.canSubmit)
        assertEquals(listOf("qjyy"), blankOverride.missingRequired.map { it.key })

        val filled = BpmFormParser.auditSubmission(form, mapOf("qjyy" to "家中急事"))
        assertTrue(filled.canSubmit)
        assertTrue(filled.blockers.isEmpty())
        assertTrue(filled.missingRequired.isEmpty())
        assertNull(filled.message)
    }

    @Test
    fun ydxgFormWithoutAnyUsableFieldsIsBlocked() {
        val session = YdxgFormSession(lcid = "proc_1", lcsqid = "doc_1", objId = "stu_1")
        val form = BpmLeaveForm(
            processId = "proc_1",
            docUnid = "doc_1",
            fields = listOf(BpmField(key = "__ydxg_sec_0", label = "离校信息", kind = BpmFieldKind.SECTION)),
            ydxgSession = session,
        )
        val audit = BpmFormParser.auditSubmission(form, emptyMap())
        assertFalse(audit.canSubmit)
        assertTrue(audit.blockers.any { it.contains("未获取到可填写的表单字段") })
    }

    @Test
    fun ydxgFieldsPayloadValidationRejectsErrorShapes() {
        assertTrue(BpmFormParser.isValidYdxgFieldsPayload(Json.parseToJsonElement("[]")))
        assertTrue(BpmFormParser.isValidYdxgFieldsPayload(Json.parseToJsonElement("""{"data":[]}""")))
        assertTrue(BpmFormParser.isValidYdxgFieldsPayload(Json.parseToJsonElement("""{"list":[{}]}""")))
        assertFalse(BpmFormParser.isValidYdxgFieldsPayload(Json.parseToJsonElement("""{"code":500,"msg":"分组查询失败"}""")))
        assertFalse(BpmFormParser.isValidYdxgFieldsPayload(Json.parseToJsonElement("""{"data":null}""")))
        assertFalse(BpmFormParser.isValidYdxgFieldsPayload(null))
    }

    @Test
    fun unknownApproverNodeDoesNotBorrowFirstNodeTransitionSemantics() {
        val session = YdxgFormSession(
            lcid = "proc_1",
            lcsqid = "doc_1",
            isNewDocFlag = "false",
            isFirstNodeFlag = "false",
            nextNodes = listOf(
                YdxgNextNodeMeta(nodeId = "N_END", nodeName = "归档", initType = "end", endBusinessId = "1"),
                YdxgNextNodeMeta(nodeId = "N_NEXT", nodeName = "辅导员审核", initType = "task", endBusinessId = "0"),
            ),
        )
        val body = Json.parseToJsonElement(
            BpmFormParser.buildYdxgSaveProcessBody(
                session = session,
                selectedApprover = BpmApproverOption(nodeId = "N_UNKNOWN", nodeName = "未知节点", userId = "U1", userName = "老师"),
                remark = "",
            ),
        ) as kotlinx.serialization.json.JsonObject
        val apply = body["bpmApplyInfo"] as kotlinx.serialization.json.JsonObject
        assertEquals("N_UNKNOWN", (apply["nextNodeId"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("U1\$N_UNKNOWN", (apply["nextUserList"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("3", (body["spzt"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertFalse(body.containsKey("initType"))
    }
}
