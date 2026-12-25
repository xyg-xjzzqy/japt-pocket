package com.japt.pocket.v2.data.zf

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * 空闲教室页由正方动态渲染出的预约上下文。
 * 姓名、学号和联系电话只存在内存中，用于用户主动确认后的单次表单提交，不写入日志或缓存。
 */
data class ZfClassroomBookingContext(
    val xnm: String,
    val xqm: String,
    val campusCode: String,
    val applicantId: String,
    val applicantDisplayName: String,
    val contactPhone: String,
    val collegeId: String,
    val borrowType: String,
    val hasSmartBoard: String = "0",
)

data class ZfClassroomBookingRequest(
    val roomId: String,
    val xnm: String,
    val xqm: String,
    val campusCode: String,
    val week: Int,
    val dayOfWeek: Int,
    val sections: List<Int>,
    val reason: String,
    val audience: String,
)

/** 负责解析正方预约页的只读元数据，并生成与网页端 `yyCd(1)` 一致的表单字段。 */
object ZfClassroomBookingParser {
    private val INPUT_TAG = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ATTR = Regex("""([\w:-]+)\s*=\s*["']([^"']*)["']""")
    private val PHONE = Regex("""^(?:(?:0\d{2,3}-\d{7,8})|\d{6,8}|1\d{10})$""")
    private val ROOM_ID = Regex("""^[A-Za-z0-9_-]{1,80}$""")

    private fun attrs(tag: String): Map<String, String> =
        ATTR.findAll(tag).associate { it.groupValues[1].lowercase() to it.groupValues[2] }

    private fun inputMap(html: String): Map<String, String> = buildMap {
        INPUT_TAG.findAll(html).forEach { match ->
            val a = attrs(match.value)
            val id = a["id"].orEmpty()
            if (id.isNotBlank()) put(id, a["value"].orEmpty().trim())
        }
    }

    private fun selectBlock(html: String, id: String): String? {
        val start = Regex("""<select\b[^>]*\bid\s*=\s*["']${Regex.escape(id)}["'][^>]*>""", RegexOption.IGNORE_CASE)
            .find(html)?.range?.last ?: return null
        val end = html.indexOf("</select>", start).takeIf { it > start } ?: return null
        return html.substring(start, end)
    }

    /** 与浏览器一致：有 selected 选项用 selected，否则取第一个 option（允许其 value 为空）。 */
    private fun selectedOption(html: String, id: String): String? {
        val block = selectBlock(html, id) ?: return null
        val option = Regex("""<option\b[^>]*selected[^>]*>""", RegexOption.IGNORE_CASE).find(block)
            ?: Regex("""<option\b[^>]*>""", RegexOption.IGNORE_CASE).find(block)
            ?: return null
        return attrs(option.value)["value"]?.trim().orEmpty()
    }

    private fun scalar(html: String, name: String, pattern: String): String? =
        Regex(pattern.replace("{name}", Regex.escape(name)), RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.trim()

    fun parseContext(html: String): ZfClassroomBookingContext? {
        val inputs = inputMap(html)
        val term = selectedOption(html, "dm_cx")?.split('-')?.takeIf { it.size >= 2 }
        val xnm = term?.get(0)?.takeIf { it.length == 4 && it.all(Char::isDigit) } ?: return null
        val xqm = term?.get(1)?.takeIf { it in setOf("3", "12", "16") } ?: return null
        val campus = selectedOption(html, "xqh_id")?.takeIf { it.isNotBlank() }
            ?: inputs["xqh_id_fc"]?.takeIf { it.isNotBlank() }
            ?: return null
        val applicantId = inputs["syr"].orEmpty().ifBlank { inputs["syrxh_id"].orEmpty() }
        val applicantName = inputs["syrxm"].orEmpty()
        val phone = inputs["lxdh"].orEmpty()
        val college = scalar(html, "jg_id", """\bvar\s+{name}\s*=\s*['"]([^'"]*)['"]""")
            ?: inputs["jg_id"].orEmpty()
        if (applicantId.isBlank() || applicantName.isBlank() || !PHONE.matches(phone) || college.isBlank()) return null
        // 官方提交 `tabGrid.data("cdjylx")`，来源就是此下拉框当前值；默认首项“全部”的值为空，不能擅自改成某类。
        val borrowType = selectedOption(html, "cdjylx").orEmpty()
        return ZfClassroomBookingContext(
            xnm = xnm,
            xqm = xqm,
            campusCode = campus,
            applicantId = applicantId,
            applicantDisplayName = applicantName,
            contactPhone = phone,
            collegeId = college,
            borrowType = borrowType,
            hasSmartBoard = scalar(html, "sfsysb", """\bvar\s+{name}\s*=\s*['"]([^'"]*)['"]""")
                ?: selectedOption(html, "sfsysb")?.takeIf { it == "1" }
                ?: "0",
        )
    }

    fun weekMask(week: Int): String = (1L shl (week.coerceIn(1, 30) - 1)).toString()

    fun sectionMask(sections: Collection<Int>): String =
        sections.filter { it in 1..20 }.distinct().sumOf { 1L shl (it - 1) }.coerceAtLeast(1L).toString()

    /** 与网页端 `bcOrTjCd(map)` 使用同一组 `cdyyModel.*` 字段；只有用户确认前才调用。 */
    fun buildSubmitFields(context: ZfClassroomBookingContext, request: ZfClassroomBookingRequest): Map<String, String> {
        require(ROOM_ID.matches(request.roomId)) { "教室标识无效" }
        require(request.week in 1..30) { "周次无效" }
        require(request.dayOfWeek in 1..7) { "星期无效" }
        require(request.sections.isNotEmpty() && request.sections.all { it in 1..20 }) { "请选择节次" }
        require(request.reason.trim().length <= 200 && request.audience.trim().length <= 200) { "填写内容过长" }
        require(request.xnm == context.xnm && request.xqm == context.xqm) { "学年学期与预约页不一致" }
        val week = weekMask(request.week)
        val sections = sectionMask(request.sections)
        val campus = request.campusCode.ifBlank { context.campusCode }
        val reason = request.reason.trim()
        val audience = request.audience.trim()
        return linkedMapOf(
            "cdyyModel.sqzt" to "1",
            "cdyyModel.jyfs" to "0",
            "cdyyModel.zcd" to week,
            "cdyyModel.xqj" to request.dayOfWeek.toString(),
            "cdyyModel.jcd" to sections,
            "cdyyModel.xnm" to context.xnm,
            "cdyyModel.xqm" to context.xqm,
            "cdyyModel.xqh_id" to campus,
            "cdyyModel.jyly" to reason,
            "cdyyModel.sfsysb" to context.hasSmartBoard,
            "cdyyModel.sfsykt" to "",
            "cdyyModel.sfsydmt" to "",
            "cdyyModel.sfsyjk" to "",
            "cdyyModel.yylbdm" to "",
            "cdyyModel.kwxmdm" to "",
            "cdyyModel.kcmc" to "",
            "cdyyModel.sydx" to audience,
            "cdyyModel.lxdh" to context.contactPhone,
            "cdyyModel.syrlxdh" to "",
            "cdyyModel.yyrs" to "",
            "cdyyModel.kss" to "",
            "cdyyModel.jg_id" to context.collegeId,
            "cdyyModel.jydwjg_id" to "",
            "cdyyModel.cdjylx" to context.borrowType,
            "cdyyModel.cdList[0]" to request.roomId,
            "cdyyModel.cjdx" to "",
            "cdyyModel.ywwjry" to "",
            // 官方 yyForm 为 multipart，且 ajaxSubmit 会把表单内隐藏状态与 cdyyModel.* 一并提交。
            "xzfs" to "1",
            "syrxh_id" to context.applicantId,
            "xsxm" to context.applicantDisplayName,
            "syr_id" to "",
            "jsxm" to "",
            "syr_qt" to "",
            "jg_id" to context.collegeId,
            "jydwjg_id" to "",
            "kwxmdm" to "",
            "kcmc" to "",
            "yylbdm" to "",
            "jyly" to reason,
            "sydx" to audience,
            "lxdh" to context.contactPhone,
            "jyfs_fc" to "0",
            "xqh_id_fc" to campus,
            "xnm_fc" to context.xnm,
            "xqm_fc" to context.xqm,
            "zcd_fc" to week,
            "xqj_fc" to request.dayOfWeek.toString(),
            "jcd_fc" to sections,
            "jcd_fc_jyrq" to sections,
            "qssj_fc" to "",
            "jssj_fc" to "",
            "qssd_fc" to "",
            "jssd_fc" to "",
            "jcd_at" to "",
            "sfsysb" to context.hasSmartBoard,
        )
    }

    /**
     * 提交回执只做三态判定。旧实现把“未提交成功”“预约失败，请勿重复提交”等也当成成功；
     * 没有明确成功/失败证据时必须返回 UNKNOWN，由调用方提示用户核实而不是猜测。
     */
    fun classifyResponse(body: String): ZfBookingOutcome {
        val raw = body.trim()
        if (raw.isEmpty()) return ZfBookingOutcome.UNKNOWN
        if (raw.startsWith("{") || raw.startsWith("[")) {
            val parsed = runCatching { Json.parseToJsonElement(raw) }.getOrNull()
            if (parsed != null) return classifyJson(parsed) ?: ZfBookingOutcome.UNKNOWN
        }
        return classifyText(raw)
    }

    fun isSuccessResponse(body: String): Boolean = classifyResponse(body) == ZfBookingOutcome.ACCEPTED

    private fun classifyJson(element: JsonElement): ZfBookingOutcome? = when (element) {
        is JsonObject -> {
            val boolFields = listOf("success", "ok", "succeeded", "result")
            val explicitBool = boolFields.firstNotNullOfOrNull { key ->
                (element[key] as? JsonPrimitive)?.let { primitive ->
                    when {
                        !primitive.isString -> primitive.booleanOrNull
                        primitive.contentOrNull.equals("true", ignoreCase = true) -> true
                        primitive.contentOrNull.equals("false", ignoreCase = true) -> false
                        else -> null
                    }
                }
            }
            val code = listOf("code", "status", "resultCode", "errcode")
                .firstNotNullOfOrNull { key -> (element[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } }
            val message = listOf("message", "msg", "info", "errmsg")
                .firstNotNullOfOrNull { key -> (element[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } }
            val textOutcome = message?.let(::classifyText)
            when {
                explicitBool == false -> ZfBookingOutcome.REJECTED
                explicitBool == true -> when (textOutcome) {
                    ZfBookingOutcome.REJECTED -> ZfBookingOutcome.UNKNOWN
                    else -> ZfBookingOutcome.ACCEPTED
                }
                code != null -> {
                    val normalized = code.lowercase()
                    when (normalized) {
                        "0", "200", "0000", "success", "ok" -> ZfBookingOutcome.ACCEPTED
                        "-1", "1", "400", "401", "403", "404", "500", "fail", "failed", "error", "false" ->
                            ZfBookingOutcome.REJECTED
                        else -> textOutcome ?: ZfBookingOutcome.UNKNOWN
                    }
                }
                else -> textOutcome
            }
        }
        is JsonPrimitive -> {
            val content = element.contentOrNull?.trim().orEmpty()
            when {
                !element.isString -> when (content.lowercase()) {
                    "true", "0", "200" -> ZfBookingOutcome.ACCEPTED
                    "false", "-1", "1", "400", "401", "403", "404", "500" -> ZfBookingOutcome.REJECTED
                    else -> ZfBookingOutcome.UNKNOWN
                }
                content.equals("true", ignoreCase = true) -> ZfBookingOutcome.ACCEPTED
                content.equals("false", ignoreCase = true) -> ZfBookingOutcome.REJECTED
                else -> classifyText(content)
            }
        }
        is JsonArray, is JsonNull -> null
    }

    private val NEGATED_SUCCESS = Regex(
        """(?:未|不|没有|并未|无|非|未能|不能|不可|无法)(?:预约|提交|保存|申请|操作)?成功|not\s+success|unsuccessful""",
        RegexOption.IGNORE_CASE,
    )
    private val DEFINITE_FAILURE = Regex(
        """预约失败|提交失败|保存失败|申请失败|操作失败|失败|错误|异常|已被占用|被占用|已满|冲突|未开放|已过期|时间已过|failed|failure|error|denied|rejected|forbidden|invalid|occupied|already\s+(?:booked|reserved|exists)|duplicate""",
        RegexOption.IGNORE_CASE,
    )
    private val POSITIVE_SUCCESS = Regex(
        """预约成功|提交成功|保存成功|申请成功|操作成功|成功|success(?:ful|fully)?|\bok\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun classifyText(body: String): ZfBookingOutcome {
        val plain = responseMessage(body).lowercase()
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
        if (plain.isBlank()) return ZfBookingOutcome.UNKNOWN
        if (NEGATED_SUCCESS.containsMatchIn(plain) || DEFINITE_FAILURE.containsMatchIn(plain)) {
            return ZfBookingOutcome.REJECTED
        }
        if (POSITIVE_SUCCESS.containsMatchIn(plain) || plain == "ok") return ZfBookingOutcome.ACCEPTED
        return ZfBookingOutcome.UNKNOWN
    }

    fun responseMessage(body: String): String {
        val clean = body.replace(Regex("""<script[\s\S]*?</script>|<style[\s\S]*?</style>|<[^>]+>""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\s+"""), " ").trim().take(240)
        return clean.ifBlank { "学校服务未返回文字说明" }
    }
}

enum class ZfBookingOutcome { ACCEPTED, REJECTED, UNKNOWN }
