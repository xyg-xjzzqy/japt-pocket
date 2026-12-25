package com.japt.pocket.v2.property

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.bpm.BpmApproverOption
import com.japt.pocket.v2.data.bpm.BpmClient
import com.japt.pocket.v2.data.bpm.LeaveRepository
import com.japt.pocket.v2.data.bpm.BpmField
import com.japt.pocket.v2.data.bpm.BpmFieldKind
import com.japt.pocket.v2.data.bpm.BpmFormParser
import com.japt.pocket.v2.data.bpm.BpmLeaveForm
import com.japt.pocket.v2.data.bpm.BpmLeaveSubmitResult
import com.japt.pocket.v2.data.bpm.BpmOption
import com.japt.pocket.v2.data.bpm.BpmSubmitOutcome
import com.japt.pocket.v2.data.bpm.YdxgCategoryMeta
import com.japt.pocket.v2.data.bpm.YdxgFieldMeta
import com.japt.pocket.v2.data.bpm.YdxgFormSession
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.portal.PortalAffairRepository
import com.japt.pocket.v2.data.portal.PortalAffairSnapshot
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.feature.leave.LeaveDraftPolicy
import com.japt.pocket.v2.feature.leave.LeaveViewModel
import com.japt.pocket.v2.feature.leave.leaveDateRangeIssue
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.map
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.ceil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BPM 表单解析、请假草稿与提交安全性的回归属性。
 *
 * 每个性质都经过生产解析器/纯策略/真实 ViewModel，用生成的不同表单 ID、值、顺序和边界输入
 * 泛化历史修复；不访问网络。ViewModel 性质在 StandardTestDispatcher 上以闸门控制 IO 完成顺序。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BpmLeavePropertiesTest {

    // ---------- 1. 标准设计器表单：不支持的附件只在真的有数据损失风险时阻断 ----------

    @Test
    fun `optional blank attachment never blocks an otherwise complete online form`() = forAll(
        Arb.int(0, 1_000_000),
    ) { seed ->
        val attachmentTypes = listOf("Upload", "FileUpload", "Attachment", "AnnexUpload", "AccessoryUpload")
        val component = attachmentTypes[seed % attachmentTypes.size]
        val attachmentKey = "fj_$seed"
        val attachmentLabel = "证明材料-$seed"
        val reasonKey = "reason_$seed"
        val reasonValue = "在线事由-$seed"
        val raw = designerFormJson(
            attachmentKey = attachmentKey,
            attachmentLabel = attachmentLabel,
            component = component,
            reasonKey = reasonKey,
            reasonValue = reasonValue,
        )

        val fields = BpmFormParser.parseDesignerConfig(raw)
        assertEquals(listOf(attachmentKey, reasonKey), fields.map { it.key })
        val attachment = fields.single { it.key == attachmentKey }
        assertEquals(BpmFieldKind.UNSUPPORTED, attachment.kind)
        assertFalse(attachment.required)
        assertEquals("", attachment.value)
        val reason = fields.single { it.key == reasonKey }
        // “事由/原因/reason”是长文本语义，解析器会从设计器的普通 Input 升级为多行输入。
        assertEquals(BpmFieldKind.MULTILINE, reason.kind)
        assertEquals(reasonValue, reason.value)

        val form = BpmLeaveForm(processId = "proc-$seed", docUnid = "doc-$seed", fields = fields)
        val audit = BpmFormParser.auditSubmission(form, mapOf(reasonKey to reasonValue))
        assertTrue("optional empty attachment generated blockers=${audit.blockers}", audit.canSubmit)
        assertTrue(audit.blockers.isEmpty())
        assertTrue(audit.missingRequired.isEmpty())
        assertNull(audit.message)
    }

    @Test
    fun `duplicate designer ids keep the first definition regardless of later defaults`() = forAll(
        Arb.int(0, 1_000_000),
    ) { seed ->
        val key = "same_$seed"
        val firstLabel = "首填字段-$seed"
        val firstValue = "首值-$seed"
        val secondValue = "后值-$seed"
        val first = designerInputNode("Input", key, firstLabel, required = false, default = firstValue)
        val second = designerInputNode("Textarea", key, "重复定义-$seed", required = true, default = secondValue)
        val row = buildJsonObject {
            put("name", "tr")
            put(
                "children",
                buildJsonArray {
                    add(buildJsonObject { put("name", "td"); put("children", buildJsonArray { add(first) }) })
                    add(buildJsonObject { put("name", "td"); put("children", buildJsonArray { add(second) }) })
                },
            )
        }
        val table = buildJsonObject {
            put("name", "TableLayout")
            put("children", buildJsonArray { add(row) })
        }

        val fields = BpmFormParser.parseDesignerConfig(buildJsonArray { add(table) }.toString())
        assertEquals("重复 ID 不得生成两个可写字段", 1, fields.size)
        val field = fields.single()
        assertEquals(key, field.key)
        assertEquals(BpmFieldKind.TEXT, field.kind)
        assertEquals(firstLabel, field.label)
        assertEquals(firstValue, field.value)
        assertFalse(field.required)
        assertTrue(field.isEditable)
    }

    // ---------- 2. YDXG：空的附件表示不阻断；真有必填/已有值风险时一定阻断 ----------

    @Test
    fun `all canonical blank attachment representations are skipped without losing online input`() = forAll(
        Arb.int(0, 1_000_000),
    ) { seed ->
        val componentTypes = listOf("upload", "attachment", "file", "Upload", "annexUpload", "accessoryUpload")
        val component = componentTypes[seed % componentTypes.size]
        val uploadId = "fj_$seed"
        val uploadLabel = "证明材料-$seed"
        val memoId = "memo_$seed"
        val memoValue = "发烧就医-$seed"
        val blankRepresentations = listOf<JsonElement>(
            JsonPrimitive(""),
            JsonPrimitive(" \t\n "),
            JsonPrimitive("null"),
            JsonPrimitive("undefined"),
            JsonPrimitive("[]"),
            JsonPrimitive("{}"),
            JsonPrimitive("\"[]\""),
            JsonPrimitive("\"null\""),
            JsonArray(emptyList()),
            JsonNull,
            JsonObject(emptyMap()),
        )
        val uploadValue = blankRepresentations[seed / componentTypes.size % blankRepresentations.size]
        val raw = buildJsonArray {
            // 与合法字段混在一起的未知/缺 ID/非对象噪声只能被丢弃，不能导致整表解析失败。
            add(JsonPrimitive("unexpected-noise-$seed"))
            add(JsonNull)
            add(buildJsonObject { put("title", "缺标识的未知项-$seed") })
            add(ydxgInputObject(uploadId, uploadLabel, component, required = false, value = uploadValue))
            add(
                ydxgInputObject(
                    memoId,
                    "请假事由",
                    "input",
                    required = true,
                    value = JsonPrimitive(""),
                ),
            )
        }
        val category = YdxgCategoryMeta(flid = "cat_$seed", flmc = "申请信息", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(raw, category, isEditForm = true)
        assertEquals(listOf(uploadId, memoId), parsed.map { it.field.key })
        val upload = parsed.single { it.field.key == uploadId }.field
        assertEquals(BpmFieldKind.UNSUPPORTED, upload.kind)
        assertFalse(upload.required)
        assertEquals("semantic blank must be canonicalized", "", upload.value)
        val memo = parsed.single { it.field.key == memoId }.field
        assertTrue(memo.required)
        assertTrue(memo.isEditable)

        val session = YdxgFormSession(
            lcid = "lc_$seed",
            lcsqid = "doc_$seed",
            objId = "stu_$seed",
            categories = listOf(category),
            fieldMetas = parsed.map { it.meta },
        )
        val form = BpmLeaveForm(
            processId = session.lcid,
            docUnid = session.lcsqid,
            fields = parsed.map { it.field },
            ydxgSession = session,
        )
        val audit = BpmFormParser.auditSubmission(form, mapOf(memoId to memoValue))
        assertTrue("blank optional upload must not block: ${audit.blockers}", audit.canSubmit)
        assertTrue(audit.blockers.isEmpty())
        assertTrue(audit.missingRequired.isEmpty())
    }

    @Test
    fun `required or already populated unsupported attachment always blocks instead of being discarded`() = forAll(
        Arb.int(0, 1_000_000),
    ) { seed ->
        val scenario = seed % 4
        val uploadId = "fj_$seed"
        val uploadLabel = "证明材料-$seed"
        val memoId = "memo_$seed"
        val required = scenario == 0 || scenario == 1
        val nonBlankStored = scenario == 1 || scenario == 3
        val rawUploadValue: JsonElement = if (nonBlankStored) {
            buildJsonObject {
                put("name", "proof-$seed.pdf")
                put("url", "https://files.invalid/$seed")
            }
        } else {
            JsonPrimitive(" [] ")
        }
        val raw = buildJsonArray {
            add(ydxgInputObject(uploadId, uploadLabel, "Upload", required = required, value = rawUploadValue))
            add(ydxgInputObject(memoId, "请假事由", "input", required = true, value = JsonPrimitive("")))
        }
        val category = YdxgCategoryMeta(flid = "cat_$seed", flmc = "申请信息", pxh = 1)
        val parsed = BpmFormParser.parseYdxgFields(raw, category, isEditForm = true)
        val session = YdxgFormSession(
            lcid = "lc_$seed",
            lcsqid = "doc_$seed",
            objId = "stu_$seed",
            categories = listOf(category),
            fieldMetas = parsed.map { it.meta },
        )
        val form = BpmLeaveForm(
            processId = session.lcid,
            docUnid = session.lcsqid,
            fields = parsed.map { it.field },
            ydxgSession = session,
        )
        val staleUiValues = if (scenario == 2) mapOf(uploadId to "旧状态塞入的附件-$seed") else emptyMap()
        val values = mapOf(memoId to "在线事由-$seed") + staleUiValues
        if (scenario == 2) {
            assertTrue("optional empty stored value alone has no static blocker", form.blockingUnsupportedFields.isEmpty())
        }

        val audit = BpmFormParser.auditSubmission(form, values)
        assertFalse("unsupported required/filled data must never pass, scenario=$scenario", audit.canSubmit)
        assertTrue(audit.blockers.isNotEmpty())
        assertTrue("unsupported fields are blockers, not editable missing fields", audit.missingRequired.isEmpty())
        assertTrue(audit.blockers.joinToString(" ").contains(uploadLabel))
    }

    // ---------- 3. 提交审计、保存载荷与草稿 ----------

    @Test
    fun `submission audit catches missing required edits but never mislabels optional or readonly fields`() = forAll(
        Arb.int(0, 1_000_000),
    ) { seed ->
        val mode = (seed / 2) % 4
        val readonlyFilled = seed % 2 == 1
        val reqKey = "req_$seed"
        val optKey = "opt_$seed"
        val roKey = "ro_$seed"
        val reqPrefill = "服务端预填-$seed"
        val reqTyped = "用户填写-$seed"
        val reqFieldValue = if (mode == 1 || mode == 3) reqPrefill else ""
        val values: Map<String, String> = when (mode) {
            2 -> mapOf(reqKey to reqTyped)
            3 -> mapOf(reqKey to "") // 显式清空必须覆盖预填；不能用服务端默认值偷偷补回。
            else -> emptyMap()
        }
        val satisfied = mode == 1 || mode == 2
        val form = BpmLeaveForm(
            processId = "proc-$seed",
            docUnid = "doc-$seed",
            fields = listOf(
                BpmField(key = reqKey, label = "请假事由", kind = BpmFieldKind.TEXT, required = true, value = reqFieldValue),
                BpmField(key = optKey, label = "选填备注", kind = BpmFieldKind.TEXT, required = false),
                BpmField(
                    key = roKey,
                    label = "只读字段",
                    kind = BpmFieldKind.READONLY,
                    required = true,
                    value = if (readonlyFilled) "只读预填-$seed" else "",
                ),
            ),
        )

        val audit = BpmFormParser.auditSubmission(form, values)
        val expectedMissingKeys = if (satisfied) emptyList() else listOf(reqKey)
        assertEquals(expectedMissingKeys, audit.missingRequired.map { it.key })
        assertEquals(if (satisfied) emptyList() else listOf("请假事由"), audit.missingLabels)
        assertEquals(satisfied, audit.missingMessage == null)
        if (!satisfied) {
            assertTrue(audit.missingMessage.orEmpty().contains("请假事由"))
        }
        assertTrue("optional blank field must not create capability or missing blockers", audit.blockers.none { it.contains("选填备注") })
        assertEquals("only an unfilled readonly required field is a capability blocker", !readonlyFilled, audit.blockers.isNotEmpty())
        assertEquals(satisfied && readonlyFilled, audit.canSubmit)
        assertTrue("readonly field must not be reported as editable missing: ${audit.missingRequired}", audit.missingRequired.none { it.key == roKey })
        assertTrue("optional field must not be reported as missing: ${audit.missingRequired}", audit.missingRequired.none { it.key == optKey })
    }

    @Test
    fun `ydxg save body maps only changed editable metas in category order and never includes attachments`() = forAll(
        Arb.int(0, 1_000_000),
        Arb.int(0, 1_000_000),
    ) { seed, choice ->
        val memoId = "memo_$seed"
        val selectId = "kind_$seed"
        val uploadId = "fj_$seed"
        val memoInput = "事由-$seed-${choice % 97}"
        val firstCategory = YdxgCategoryMeta(flid = "cat_first_$seed", flmc = "审批信息", pxh = 1)
        val secondCategory = YdxgCategoryMeta(flid = "cat_second_$seed", flmc = "申请信息", pxh = 2)
        val selectMeta = YdxgFieldMeta(
            id = selectId,
            flid = firstCategory.flid,
            bdkjlx = "select",
            bm = "T1",
            zsbm = "T1",
            blm = selectId,
            initValue = "1",
            initText = "事假",
            title = "请假类型",
        )
        val uploadMeta = YdxgFieldMeta(
            id = uploadId,
            flid = firstCategory.flid,
            bdkjlx = "upload",
            bm = "T1",
            zsbm = "T1",
            blm = uploadId,
            title = "证明材料",
        )
        val memoMeta = YdxgFieldMeta(
            id = memoId,
            flid = secondCategory.flid,
            bdkjlx = "input",
            bm = "T2",
            zsbm = "T2",
            blm = memoId,
            title = "请假事由",
        )
        val session = YdxgFormSession(
            lcid = "proc_$seed",
            lcsqid = "doc_$seed",
            objId = "stu_$seed",
            // 故意逆序传入分类；输出必须按 pxh 排序。
            categories = listOf(secondCategory, firstCategory),
            fieldMetas = listOf(selectMeta, uploadMeta, memoMeta),
        )
        val fields = listOf(
            BpmField(
                key = selectId,
                label = "请假类型",
                kind = BpmFieldKind.SELECT,
                value = "1",
                required = true,
                options = listOf(BpmOption(label = "病假", value = "2"), BpmOption(label = "事假", value = "1")),
                componentType = "Select",
            ),
            BpmField(key = uploadId, label = "证明材料", kind = BpmFieldKind.UNSUPPORTED, componentType = "Upload"),
            BpmField(key = memoId, label = "请假事由", kind = BpmFieldKind.TEXT, required = true, componentType = "Input"),
        )
        val selectValues = when (choice % 3) {
            0 -> mapOf(selectId to "2")
            1 -> mapOf(selectId to "1")
            else -> emptyMap() // 无编辑时仍采用 meta.initValue=1。
        }
        val values = mapOf(memoId to memoInput) + selectValues
        val form = BpmLeaveForm(
            processId = session.lcid,
            docUnid = session.lcsqid,
            fields = fields,
            ydxgSession = session,
        )
        assertTrue(BpmFormParser.auditSubmission(form, values).canSubmit)

        val body = BpmFormParser.buildYdxgSaveAllBody(session, fields, values)
        val root = Json.parseToJsonElement(body).jsonObject
        assertEquals(session.lcsqid, root.getValue("lcslid").jsonPrimitive.content)
        assertEquals(session.objId, root.getValue("userId").jsonPrimitive.content)
        assertTrue("save-all must not fabricate one-to-many rows", root.getValue("manydto").jsonArray.isEmpty())
        val categoriesOut = root.getValue("onedto").jsonArray
        assertEquals(2, categoriesOut.size)
        val firstOut = categoriesOut[0].jsonObject
        val secondOut = categoriesOut[1].jsonObject
        assertEquals(firstCategory.flid, firstOut.getValue("flid").jsonPrimitive.content)
        assertEquals(secondCategory.flid, secondOut.getValue("flid").jsonPrimitive.content)
        assertEquals(session.lcsqid, firstOut.getValue("lcslid").jsonPrimitive.content)

        val firstDto = firstOut.getValue("dto").jsonArray
        assertEquals("unsupported optional attachment must not appear in dto", 1, firstDto.size)
        val selectedDto = firstDto.single().jsonObject
        assertEquals(selectId, selectedDto.getValue("id").jsonPrimitive.content)
        val expectedSelect = values[selectId] ?: selectMeta.initValue
        assertEquals(expectedSelect, selectedDto.getValue("value").jsonPrimitive.content)
        assertEquals(if (expectedSelect == "2") "病假" else "事假", selectedDto.getValue("text").jsonPrimitive.content)
        assertEquals(selectMeta.initValue, selectedDto.getValue("initValue").jsonPrimitive.content)
        assertEquals("true", selectedDto.getValue("isChange").jsonPrimitive.content)

        val secondDto = secondOut.getValue("dto").jsonArray
        assertEquals(1, secondDto.size)
        val memoDto = secondDto.single().jsonObject
        assertEquals(memoId, memoDto.getValue("id").jsonPrimitive.content)
        assertEquals(memoInput, memoDto.getValue("value").jsonPrimitive.content)
        assertEquals(memoInput, memoDto.getValue("text").jsonPrimitive.content)
        assertEquals("T2", memoDto.getValue("bm").jsonPrimitive.content)
    }

    @Test
    fun `draft interception survives tab changes and every real edit trigger but ignores success and noneditable values`() = forAll(
        Arb.int(0, 1_000_000),
    ) { seed ->
        val mode = (seed / 3) % 7
        val key = "reason_$seed"
        val useInitialOverride = seed % 3 == 0
        val serverPrefill = "节点预填-$seed"
        val initialOverride = "初稿-$seed"
        val baseline = if (useInitialOverride) initialOverride else serverPrefill
        val typed = when (mode) {
            1 -> "$baseline-已改"
            2 -> "" // 清空预填也是未保存草稿。
            else -> baseline
        }
        val remark = when (mode) {
            3 -> " \t\n"
            6 -> "给老师的说明-$seed"
            else -> ""
        }
        val success = if (mode == 4) "提交成功-$seed" else null
        val first = BpmApproverOption(nodeId = "n1_$seed", nodeName = "辅导员", userId = "u1_$seed", userName = "李老师")
        val second = BpmApproverOption(nodeId = "n2_$seed", nodeName = "学院审批", userId = "u2_$seed", userName = "王老师")
        val selected = if (mode == 5) second else first.copy()
        val form = BpmLeaveForm(
            processId = "proc-$seed",
            docUnid = "doc-$seed",
            fields = listOf(
                BpmField(key = key, label = "请假事由", kind = BpmFieldKind.TEXT, required = true, value = serverPrefill),
                BpmField(key = "ro_$seed", label = "只读字段", kind = BpmFieldKind.READONLY, value = "只读原值"),
            ),
            initialValues = if (useInitialOverride) mapOf(key to initialOverride) else emptyMap(),
            approvers = listOf(first, second),
        )
        // 用户输入与只读值混在一起；只有可编辑项的差异才算草稿。
        val values = mapOf(key to typed, "ro_$seed" to "外部篡改的只读值-$seed")
        val expected = when (mode) {
            0, 3, 4 -> false
            1, 2, 5, 6 -> true
            else -> error("unreachable mode")
        }

        assertEquals(expected, LeaveDraftPolicy.hasUnsavedDraft(form, values, selected, remark, success))
        // 返回手势在主 Tab 切换后仍可能丢掉同一份内存草稿，不能按 tab 编号放行。
        for (tab in listOf(0, 1, 2, 7)) {
            assertEquals(
                "tab=$tab unexpectedly changed draft interception for mode=$mode",
                expected,
                LeaveDraftPolicy.shouldInterceptBack(tab, form, values, selected, remark, success),
            )
        }
        assertFalse(LeaveDraftPolicy.hasUnsavedDraft(null, values, selected, "未提交备注", success))
    }

    // ---------- 4. ViewModel：日期/时长边界、防重放与账号代次 ----------

    @Test
    fun `leave duration auto-fill rounds timed ranges and counts date-only ranges inclusively while rejecting invalid ones`() = forAll(
        leaveRangeCases(),
    ) { case ->
        withLeaveRig { rig ->
            val form = rangeLeaveForm(doc = "range-doc", dateOnly = case.dateOnly)
            val viewModel = rig.newVm(form)
            advanceUntilIdle()
            val startKey = if (case.dateOnly) "startDate" else "startTime"
            val endKey = if (case.dateOnly) "endDate" else "endTime"
            viewModel.updateField(startKey, case.start)
            viewModel.updateField(endKey, case.end)

            val state = viewModel.state.value
            val actualDays = state.fieldValues["leaveDays"].orEmpty()
            assertEquals("days for [${case.start}] .. [${case.end}]", case.expectedDays.orEmpty(), actualDays)
            val issue = leaveDateRangeIssue(state.form!!, state.fieldValues)
            if (case.expectedDays == null) {
                assertNotNull("invalid/reversed range must have a visible range issue", issue)
            } else {
                assertNull("valid range must not be rejected: $issue", issue)
            }
        }
    }

    @Test
    fun `an in-flight submit accepts arbitrary repeated taps but dispatches exactly one write`() = forAll(
        Arb.int(0, 1_000_000),
    ) { seed ->
        withLeaveRig { rig ->
            val doc = "dup-doc-$seed"
            val postGate = CompletableDeferred<BpmLeaveSubmitResult>()
            var postCalls = 0
            coEvery { rig.bpm.submitLeaveFormChecked(any(), any(), any(), any()) } coAnswers {
                postCalls++
                postGate.await()
            }
            val viewModel = rig.newVm(leaveForm(doc))
            advanceUntilIdle()
            viewModel.updateField("reason", "防重复提交-$seed")
            viewModel.updateField("startTime", "2026-12-22 08:00")
            viewModel.updateField("endTime", "2026-12-23 08:00")
            val completedMessage = "已提交-$seed"

            viewModel.submit { }
            runCurrent()
            assertEquals(1, postCalls)
            assertTrue(viewModel.state.value.submitting)
            repeat(2 + seed % 5) {
                viewModel.submit { }
                runCurrent()
                assertEquals("only the original write may be in flight", 1, postCalls)
                assertTrue(viewModel.state.value.submitting)
            }

            postGate.complete(BpmLeaveSubmitResult(BpmSubmitOutcome.SUCCESS, completedMessage))
            advanceUntilIdle()
            val done = viewModel.state.value
            assertEquals("completion must not cause an automatic replay", 1, postCalls)
            assertFalse(done.submitting)
            assertEquals(completedMessage, done.submitSuccessMessage)
            assertNull(done.submitPendingMessage)
            assertFalse(done.submitResultPending)
        }
    }

    @Test
    fun `an unconfirmed result locks further writes until explicit reset and still never replays the POST`() = forAll(
        Arb.int(0, 1_000_000),
    ) { seed ->
        withLeaveRig { rig ->
            val originalDoc = "uncertain-original-$seed"
            val freshDoc = "uncertain-fresh-$seed"
            val warning = "提交结果待确认-$seed"
            val original = leaveForm(originalDoc)
            val fresh = leaveForm(freshDoc)
            var loads = 0
            var postCalls = 0
            coEvery { rig.bpm.submitLeaveFormChecked(any(), any(), any(), any()) } coAnswers {
                postCalls++
                BpmLeaveSubmitResult(BpmSubmitOutcome.RESULT_UNCONFIRMED, warning)
            }
            val viewModel = rig.newVmWithLoad {
                loads++
                if (loads == 1) original else fresh
            }
            advanceUntilIdle()
            viewModel.updateField("reason", "网络中断-$seed")
            viewModel.updateField("startTime", "2026-12-22 08:00")
            viewModel.updateField("endTime", "2026-12-23 08:00")

            viewModel.submit { }
            advanceUntilIdle()
            val pending = viewModel.state.value
            assertEquals(1, postCalls)
            assertTrue(pending.submitResultPending)
            assertEquals(warning, pending.submitPendingMessage)
            assertFalse(pending.submitting)
            assertNull(pending.submitSuccessMessage)
            assertNull(pending.error)
            assertEquals(originalDoc, pending.form?.docUnid)
            assertEquals("网络中断-$seed", pending.fieldValues["reason"])

            repeat(2 + seed % 4) {
                viewModel.submit { }
                advanceUntilIdle()
                assertEquals("pending result must block automatic/manual repeats", 1, postCalls)
                assertTrue(viewModel.state.value.submitResultPending)
            }
            // 只有明确的成功复位允许清空；pending 时它是 no-op。
            viewModel.resetAfterSuccess()
            assertEquals(originalDoc, viewModel.state.value.form?.docUnid)
            assertTrue(viewModel.state.value.submitResultPending)
            assertEquals("网络中断-$seed", viewModel.state.value.fieldValues["reason"])

            viewModel.resetAfterUnconfirmed()
            val reset = viewModel.state.value
            assertNull(reset.form)
            assertTrue(reset.fieldValues.isEmpty())
            assertFalse(reset.submitResultPending)
            assertNull(reset.submitPendingMessage)
            assertNull(reset.submitSuccessMessage)
            assertNull(reset.error)
            assertFalse(reset.submitting)
            assertTrue(reset.loading)
            advanceUntilIdle()
            val reloaded = viewModel.state.value
            assertEquals(2, loads)
            assertEquals(freshDoc, reloaded.form?.docUnid)
            assertFalse(reloaded.loading)
            assertFalse(reloaded.submitResultPending)
            assertEquals("reset reload is not permission to replay an uncertain write", 1, postCalls)
        }
    }

    @Test
    fun `a previous accounts late load completion is discarded after epoch and version advance`() = forAll(
        Arb.int(0, 1_000_000),
    ) { seed ->
        withLeaveRig { rig ->
            val oldDoc = "old-account-doc-$seed"
            val newDoc = "new-account-doc-$seed"
            val oldForm = leaveForm(oldDoc, initialReason = "旧账号预填-$seed")
            val newForm = leaveForm(newDoc, initialReason = "新账号预填-$seed")
            val oldGate = CompletableDeferred<BpmLeaveForm>()
            val newGate = CompletableDeferred<BpmLeaveForm>()
            var loads = 0
            val viewModel = rig.newVmWithLoad {
                loads++
                if (loads == 1) oldGate.await() else newGate.await()
            }
            advanceUntilIdle()
            assertEquals(1, loads)
            assertNull(viewModel.state.value.form)
            assertTrue(viewModel.state.value.loading)

            rig.casVersion.value = rig.casVersion.value + 1
            rig.accountEpoch.value = rig.accountEpoch.value + 1
            runCurrent()
            assertEquals("account boundary must start a fresh load", 2, loads)
            assertNull(viewModel.state.value.form)
            assertTrue(viewModel.state.value.loading)
            assertTrue(viewModel.state.value.fieldValues.isEmpty())

            oldGate.complete(oldForm)
            runCurrent()
            val afterOld = viewModel.state.value
            assertNull("stale account's late form must not be visible", afterOld.form)
            assertTrue("new account load is still in flight", afterOld.loading)
            assertFalse(afterOld.submitting)
            assertTrue(afterOld.fieldValues.isEmpty())

            newGate.complete(newForm)
            runCurrent()
            val afterNew = viewModel.state.value
            assertEquals(newDoc, afterNew.form?.docUnid)
            assertFalse(afterNew.loading)
            assertEquals("新账号预填-$seed", afterNew.fieldValues["reason"])
            assertNull(afterNew.error)
        }
    }

    @Test
    fun `no success failure or uncertain outcome from the previous accounts write leaks into the new account`() = forAll(
        Arb.int(0, 1_000_000),
    ) { seed ->
        withLeaveRig { rig ->
            val oldDoc = "old-write-doc-$seed"
            val newDoc = "new-write-doc-$seed"
            val oldForm = leaveForm(oldDoc)
            val newForm = leaveForm(newDoc, initialReason = "新账号-$seed")
            val newLoadGate = CompletableDeferred<BpmLeaveForm>()
            val oldWriteGate = CompletableDeferred<BpmLeaveSubmitResult>()
            val oldMessage = "旧账号迟到结果-$seed"
            val oldOutcome = when (seed % 3) {
                0 -> BpmSubmitOutcome.SUCCESS
                1 -> BpmSubmitOutcome.REJECTED
                else -> BpmSubmitOutcome.RESULT_UNCONFIRMED
            }
            var loads = 0
            var posts = 0
            coEvery { rig.bpm.submitLeaveFormChecked(any(), any(), any(), any()) } coAnswers {
                posts++
                oldWriteGate.await()
            }
            val viewModel = rig.newVmWithLoad {
                loads++
                if (loads == 1) oldForm else newLoadGate.await()
            }
            advanceUntilIdle()
            assertEquals(oldDoc, viewModel.state.value.form?.docUnid)
            viewModel.updateField("reason", "旧账号填写-$seed")
            viewModel.updateField("startTime", "2026-12-22 08:00")
            viewModel.updateField("endTime", "2026-12-23 08:00")

            viewModel.submit { }
            runCurrent()
            assertEquals(1, posts)
            assertTrue(viewModel.state.value.submitting)

            rig.casVersion.value = rig.casVersion.value + 1
            rig.accountEpoch.value = rig.accountEpoch.value + 1
            runCurrent()
            assertEquals(2, loads)
            val switched = viewModel.state.value
            assertNull(switched.form)
            assertTrue(switched.fieldValues.isEmpty())
            assertFalse(switched.submitting)
            assertNull(switched.submitSuccessMessage)
            assertNull(switched.error)
            assertFalse(switched.submitResultPending)
            assertNull(switched.submitPendingMessage)
            assertTrue(switched.loading)

            oldWriteGate.complete(BpmLeaveSubmitResult(oldOutcome, oldMessage))
            runCurrent()
            val afterOld = viewModel.state.value
            assertNull("old write must not revive old form or mark new account submitted", afterOld.form)
            assertTrue("new account load still gated", afterOld.loading)
            assertFalse(afterOld.submitting)
            assertNull(afterOld.submitSuccessMessage)
            assertNull(afterOld.error)
            assertFalse(afterOld.submitResultPending)
            assertNull(afterOld.submitPendingMessage)
            assertTrue(afterOld.fieldValues.isEmpty())
            assertEquals(1, posts)

            newLoadGate.complete(newForm)
            runCurrent()
            val afterNew = viewModel.state.value
            assertEquals(newDoc, afterNew.form?.docUnid)
            assertEquals("新账号-$seed", afterNew.fieldValues["reason"])
            assertFalse(afterNew.loading)
            assertFalse(afterNew.submitting)
            assertNull(afterNew.submitSuccessMessage)
            assertNull(afterNew.error)
            assertFalse(afterNew.submitResultPending)
            assertNull(afterNew.submitPendingMessage)
            assertEquals("the old write must never be replayed for the new account", 1, posts)
        }
    }

    // ---------- 5. 测试内确定性模型、输入构造与 ViewModel 夹具 ----------

    private data class LeaveRangeCase(
        val start: String,
        val end: String,
        val expectedDays: String?,
        val dateOnly: Boolean,
    )

    private fun leaveRangeCases(): Arb<LeaveRangeCase> = Arb.int(0, 1_000_000).map { seed ->
        val base = LocalDate.of(2026, 1, 10).plusDays((seed % 240).toLong())
        when (seed % 5) {
            0 -> {
                val span = ((seed / 5) % 6).toLong()
                val start = base.plusDays((seed % 3).toLong())
                LeaveRangeCase(start.toString(), start.plusDays(span).toString(), (span + 1).toString(), dateOnly = true)
            }
            1 -> {
                val gap = 1 + ((seed / 5) % 7).toLong()
                val later = base.plusDays(gap + 2)
                val earlier = base.plusDays(2)
                LeaveRangeCase(later.toString(), earlier.toString(), expectedDays = null, dateOnly = true)
            }
            2 -> {
                val durations = listOf(1L, 29, 30, 59, 60, 239, 240, 359, 719, 720, 721, 1439, 1440, 1441, 2879, 2880, 2881)
                val minutes = durations[(seed / 5) % durations.size]
                val start = base.atTime(8, 0).plusMinutes(((seed / 7) % 180).toLong())
                val end = start.plusMinutes(minutes)
                val variant = (seed / 11) % 4
                LeaveRangeCase(
                    formatDateTime(start, variant),
                    formatDateTime(end, (variant + seed % 3) % 4),
                    expectedTimedDays(minutes),
                    dateOnly = false,
                )
            }
            3 -> {
                val start = base.atTime(9, 30).plusMinutes(((seed / 7) % 300).toLong())
                val gap = ((seed / 5) % 2161).toLong()
                val end = start.minusMinutes(gap)
                val variant = (seed / 11) % 4
                LeaveRangeCase(
                    formatDateTime(start, variant),
                    formatDateTime(end, (variant + 1) % 4),
                    expectedDays = null,
                    dateOnly = false,
                )
            }
            else -> LeaveRangeCase("not-a-date-$seed", "still-not-a-date-${seed + 1}", expectedDays = null, dateOnly = false)
        }
    }

    private fun formatDateTime(value: LocalDateTime, variant: Int): String = when (variant) {
        0 -> value.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        1 -> value.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        2 -> value.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))
        else -> value.format(DateTimeFormatter.ofPattern("yyyy-MM-dd H:mm"))
    }

    /** 独立于 UI 的时长规则：非空时间区间 ≤12h 记半天，其余向上取到半天；纯日期按自然日含首尾。 */
    private fun expectedTimedDays(minutes: Long): String {
        val rawDays = minutes / 60.0 / 24.0
        val days = if (rawDays <= 0.5) 0.5 else ceil(rawDays * 2.0) / 2.0
        // 与生产 computeLeaveDays 的格式化入口一致；这里只独立重算数学规则，不调用被测函数。
        return if (days % 1.0 == 0.0) days.toInt().toString() else "%.1f".format(days)
    }

    private fun designerInputNode(
        component: String,
        key: String,
        label: String,
        required: Boolean,
        default: String,
    ): JsonObject = buildJsonObject {
        put("name", component)
        put(
            "props",
            buildJsonObject {
                put("name", key)
                put("componentTitle", label)
                put("required", required)
                put("defaultValue", default)
            },
        )
    }

    private fun designerFormJson(
        attachmentKey: String,
        attachmentLabel: String,
        component: String,
        reasonKey: String,
        reasonValue: String,
    ): String {
        val attachmentCell = buildJsonObject {
            put("name", "td")
            put(
                "children",
                buildJsonArray {
                    add(designerInputNode(component, attachmentKey, attachmentLabel, required = false, default = ""))
                },
            )
        }
        val reasonCell = buildJsonObject {
            put("name", "td")
            put(
                "children",
                buildJsonArray {
                    add(designerInputNode("Input", reasonKey, "请假事由", required = true, default = reasonValue))
                },
            )
        }
        val unknownCell = buildJsonObject {
            put("name", "td")
            put(
                "children",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("name", "MysteryWidget")
                            put(
                                "props",
                                buildJsonObject {
                                    put("componentTitle", "未知噪声项")
                                    put("opaque", true)
                                },
                            )
                        },
                    )
                },
            )
        }
        val row = buildJsonObject {
            put("name", "tr")
            put(
                "children",
                buildJsonArray {
                    add(attachmentCell)
                    add(reasonCell)
                    add(unknownCell)
                },
            )
        }
        val table = buildJsonObject {
            put("name", "TableLayout")
            put("children", buildJsonArray { add(row) })
        }
        return buildJsonArray { add(table) }.toString()
    }

    private fun ydxgInputObject(
        id: String,
        title: String,
        component: String,
        required: Boolean,
        value: JsonElement,
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("title", title)
        put("blm", id)
        put("bm", "T_$id")
        put("zsbm", "T_$id")
        put("bdkjlx", component)
        put("sfxs", true)
        put("sfbj", true)
        put("sfbt", required)
        put("value", value)
    }

    private fun leaveForm(docUnid: String, initialReason: String = ""): BpmLeaveForm = BpmLeaveForm(
        processId = SchoolConfig.BPM_LEAVE_PROCESS_ID,
        docUnid = docUnid,
        fields = listOf(
            BpmField(key = "reason", label = "请假事由", kind = BpmFieldKind.TEXT, required = true),
            BpmField(key = "startTime", label = "开始时间", kind = BpmFieldKind.DATETIME, required = true),
            BpmField(key = "endTime", label = "结束时间", kind = BpmFieldKind.DATETIME, required = true),
            BpmField(key = "leaveDays", label = "请假天数", kind = BpmFieldKind.NUMBER),
        ),
        initialValues = if (initialReason.isBlank()) emptyMap() else mapOf("reason" to initialReason),
    )

    private fun rangeLeaveForm(doc: String, dateOnly: Boolean): BpmLeaveForm = BpmLeaveForm(
        processId = SchoolConfig.BPM_LEAVE_PROCESS_ID,
        docUnid = "$doc-$dateOnly",
        fields = listOf(
            BpmField(key = "reason", label = "请假事由", kind = BpmFieldKind.TEXT, required = true),
            BpmField(
                key = if (dateOnly) "startDate" else "startTime",
                label = if (dateOnly) "开始日期" else "开始时间",
                kind = if (dateOnly) BpmFieldKind.DATE else BpmFieldKind.DATETIME,
                required = true,
            ),
            BpmField(
                key = if (dateOnly) "endDate" else "endTime",
                label = if (dateOnly) "结束日期" else "结束时间",
                kind = if (dateOnly) BpmFieldKind.DATE else BpmFieldKind.DATETIME,
                required = true,
            ),
            BpmField(key = "leaveDays", label = "请假天数", kind = BpmFieldKind.NUMBER),
        ),
    )

    private class LeaveVmRig {
        val dispatcher = StandardTestDispatcher()
        val auth: AuthSessionController = mockk(relaxed = true)
        val bpm: BpmClient = mockk(relaxed = true)
        val affairs: PortalAffairRepository = mockk(relaxed = true)
        val connectedKinds = MutableStateFlow<Set<AuthKind>>(setOf(AuthKind.CAS))
        val casVersion = MutableStateFlow(1L)
        val accountEpoch = MutableStateFlow(0L)
        val cachedForm = MutableStateFlow<CachedSnapshot<BpmLeaveForm>?>(null)
        val cachedAffairs = MutableStateFlow<CachedSnapshot<PortalAffairSnapshot>?>(null)
        var vm: LeaveViewModel? = null

        fun newVm(form: BpmLeaveForm): LeaveViewModel = newVmWithLoad { form }

        fun newVmWithLoad(load: suspend () -> BpmLeaveForm): LeaveViewModel {
            every { auth.connectedKinds } returns connectedKinds
            every { auth.casSessionVersion } returns casVersion
            every { auth.casAccountEpoch } returns accountEpoch
            every { auth.currentCasAccountEpoch() } answers { accountEpoch.value }
            every { auth.isConnected(any()) } answers { firstArg<AuthKind>() in connectedKinds.value }
            every { bpm.observeCachedLeaveForm() } returns cachedForm
            every { affairs.observe(any()) } returns cachedAffairs
            coEvery { affairs.refresh(any()) } returns emptyList()
            coEvery { bpm.loadLeaveForm(any()) } coAnswers { load() }
            return LeaveViewModel(auth, LeaveRepository(bpm), affairs).also { vm = it }
        }

        fun close() {
            vm?.viewModelScope?.cancel()
            vm = null
        }
    }

    private suspend fun withLeaveRig(block: suspend TestScope.(LeaveVmRig) -> Unit) {
        val rig = LeaveVmRig()
        Dispatchers.setMain(rig.dispatcher)
        try {
            runTest(rig.dispatcher) {
                try {
                    block(rig)
                } finally {
                    rig.close()
                }
            }
        } finally {
            rig.close()
            Dispatchers.resetMain()
        }
    }
}
