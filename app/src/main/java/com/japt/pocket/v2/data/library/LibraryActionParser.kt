package com.japt.pocket.v2.data.library

/**
 * Parses the real HTML returned by the school's OPAC reservation, prelend and
 * express-loan pages. The pages are server-rendered forms; this parser never
 * invents form fields. It only renames known labels and exposes scalar/select/
 * radio controls which can be reproduced by Compose without a WebView.
 */
object LibraryActionParser {

    private val FORM = Regex("""(?is)<form\b([^>]*)>(.*?)</form>""")
    private val INPUT = Regex("""(?is)<input\b([^>]*)>""")
    private val SELECT = Regex("""(?is)<select\b([^>]*)>(.*?)</select>""")
    private val OPTION = Regex("""(?is)<option\b([^>]*)>(.*?)</option>""")
    private val TEXTAREA = Regex("""(?is)<textarea\b([^>]*)>(.*?)</textarea>""")
    private val ATTR = Regex("""(?is)([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
    private val BOOLEAN_ATTR = Regex(
        """(?i)(?:^|\s)(selected|checked|required|disabled|readonly|multiple)(?=\s|=|$)""",
    )
    private val COMMENT = Regex("""(?s)<!--.*?-->""")
    private val SCRIPT_STYLE = Regex("""(?is)<(script|style|noscript)\b[^>]*>.*?</\1\s*>""")
    private val TAG = Regex("""(?is)<[^>]+>""")
    private val PRELEND_FLAG = Regex(
        """(?i)\b(specBookLocation|isCanSendBook|isPrelendGetBook)\s*=\s*['"]?(true|false)['"]?(?=\s*(?:;|\r?\n|$))""",
    )
    private val PRELEND_LOCAL = Regex(
        """new\s+PrelendLocal\s*\(\s*['"]([^'"]*)['"]\s*,\s*['"]([^'"]*)['"]\s*,\s*['"]([^'"]*)['"]\s*\)""",
        RegexOption.IGNORE_CASE,
    )
    private val PRELEND_EXPRESS = Regex(
        """new\s+Express\s*\(\s*['"]([^'"]*)['"]\s*,\s*['"]?([^'")]+?)['"]?\s*\)""",
        RegexOption.IGNORE_CASE,
    )
    private val PRELEND_SERVICE_ORDER = listOf("specBookLocation", "sendBook", "getBook")
    private val PRELEND_EXTERNAL_INPUTS = setOf(
        "bookService", "feeno", "linkMan", "phoneCode", "sendSite", "sendRemark",
    )
    private val PRELEND_EXTERNAL_SELECTS = setOf("specLocal", "specLib")

    private val LABELS = mapOf(
        "barcode" to "图书条码",
        "cancelDate" to "预约取消日期",
        "currentCancelDate" to "当前日期",
        "bookService" to "取书方式",
        "specLib" to "所属分馆",
        "specLocal" to "取书地点",
        "linkMan" to "联系人",
        "phoneCode" to "联系电话",
        "sendSite" to "送书地址",
        "sendRemark" to "备注",
        "feeno" to "快递方式",
        "volinfo" to "卷期",
        "loginid" to "手机号 / 账号",
        "readerLoginid" to "手机号 / 账号",
        "email" to "邮箱",
        "vcode" to "验证码",
        "password" to "密码",
        "remark" to "备注",
    )

    private val SERVICE_LABELS = mapOf(
        "getBook" to "到馆取书",
        "specBookLocation" to "指定地点取书",
        "sendBook" to "送书上门",
    )

    private val RESERVATION_FORM_NAMES = setOf("reservationForm", "reservationform")
    private val PRELEND_FORM_NAMES = setOf("prelendForm", "prelendform")
    private val EXPRESS_FORM_NAMES = setOf("renewForm", "renewform")

    private data class PrelendLocal(val libcode: String, val localcode: String, val name: String)
    private data class PrelendControls(
        val fields: List<LibActionField>,
        val expressFees: Map<String, String>,
    )

    fun parseForm(html: String, kind: LibBorrowKind, barcode: String = ""): LibBorrowPage {
        val pageText = visibleText(html)
        val explicitlyRejected = when (kind) {
            LibBorrowKind.RESERVATION -> "不能预约" in pageText || "未被借出" in pageText
            LibBorrowKind.PRELEND -> "找不到可以进行预借" in pageText ||
                "不能预借" in pageText ||
                ("开通了预借服务" in pageText && "不可用" in pageText)
            LibBorrowKind.EXPRESS -> false
        }
        if (explicitlyRejected) return LibBorrowPage.Unavailable(kind, unavailableMessage(html, kind))
        val names = when (kind) {
            LibBorrowKind.RESERVATION -> RESERVATION_FORM_NAMES
            LibBorrowKind.PRELEND -> PRELEND_FORM_NAMES
            LibBorrowKind.EXPRESS -> EXPRESS_FORM_NAMES
        }
        val form = FORM.findAll(html).firstOrNull { match ->
            val attrs = attributes(match.groupValues[1])
            val name = attrs["name"].orEmpty()
            val id = attrs["id"].orEmpty()
            name in names || id in names
        } ?: return LibBorrowPage.Unavailable(kind, unavailableMessage(html, kind))

        val formAttrs = attributes(form.groupValues[1])
        val body = form.groupValues[2]
        val bodyRange = form.groups[2]?.range
        var action = formAttrs["action"].orEmpty().trim()
        if (action.isBlank()) {
            action = when (kind) {
                LibBorrowKind.RESERVATION -> "/opac/reservation/doReservation"
                LibBorrowKind.PRELEND -> "/opac/prelend/doPrelend"
                LibBorrowKind.EXPRESS -> "/opac/loan/shoppingTrolley"
            }
        }
        // The official prelend script appends the chosen barcode to the form action.
        if (kind == LibBorrowKind.PRELEND && barcode.isNotBlank() &&
            action.trimEnd('/').endsWith("/opac/prelend/doPrelend")
        ) {
            action = action.trimEnd('/') + "/" + barcode
        }
        val hidden = linkedMapOf<String, String>()
        val fields = mutableListOf<LibActionField>()
        val radioOptions = linkedMapOf<String, MutableList<LibActionChoice>>()
        val radioValues = linkedMapOf<String, String>()
        val radioLabels = mutableMapOf<String, String>()

        for (input in INPUT.findAll(html)) {
            val attrs = attributes(input.groupValues[1])
            val name = attrs["name"].orEmpty().trim()
            if (name.isBlank()) continue
            val inForm = bodyRange != null && input.range.first in bodyRange && input.range.last in bodyRange
            if (!inForm && !(kind == LibBorrowKind.PRELEND && name in PRELEND_EXTERNAL_INPUTS)) continue
            val type = attrs["type"].orEmpty().lowercase().ifBlank { "text" }
            val value = attrs["value"].orEmpty()
            when (type) {
                "hidden" -> hidden[name] = value
                "submit", "button", "reset", "image", "file", "search" -> Unit
                "radio" -> {
                    val known = SERVICE_LABELS[value]
                    val label = known ?: value.ifBlank { "选项" }
                    radioOptions.getOrPut(name) { mutableListOf() }.add(LibActionChoice(value, label))
                    if (attrs.containsKey("checked") || radioValues[name].isNullOrEmpty()) radioValues[name] = value
                    if (known != null) radioLabels[name] = label
                }
                "checkbox" -> {
                    val option = LibActionChoice(value.ifBlank { "on" }, displayLabel(attrs, name))
                    val existing = fields.indexOfFirst { it.name == name && it.type == LibActionFieldType.CHOICE }
                    if (existing >= 0) {
                        fields[existing] = fields[existing].copy(options = fields[existing].options + option)
                    } else {
                        fields += LibActionField(
                            name = name,
                            label = labelFor(name, attrs),
                            type = LibActionFieldType.CHOICE,
                            value = if (attrs.containsKey("checked")) option.value else "",
                            options = listOf(option),
                        )
                    }
                }
                else -> if (!fields.any { it.name == name }) {
                    fields += LibActionField(
                        name = name,
                        label = labelFor(name, attrs),
                        type = LibActionFieldType.TEXT,
                        value = value,
                        required = attrs.containsKey("required"),
                    )
                }
            }
        }

        for (select in SELECT.findAll(html)) {
            val attrs = attributes(select.groupValues[1])
            val name = attrs["name"].orEmpty().trim()
            if (name.isBlank() || fields.any { it.name == name }) continue
            val inForm = bodyRange != null && select.range.first in bodyRange && select.range.last in bodyRange
            if (!inForm && !(kind == LibBorrowKind.PRELEND && name in PRELEND_EXTERNAL_SELECTS)) continue
            var selectedValue: String? = null
            val options = OPTION.findAll(select.groupValues[2]).mapNotNull { option ->
                val optionAttrs = attributes(option.groupValues[1])
                val value = optionAttrs["value"].orEmpty()
                val text = cleanText(option.groupValues[2])
                if (text.isBlank() && value.isBlank()) null
                else {
                    if (optionAttrs.containsKey("selected") || selectedValue == null) selectedValue = value
                    LibActionChoice(value, SERVICE_LABELS[value] ?: text.ifBlank { value })
                }
            }.toList()
            if (options.isNotEmpty()) {
                fields += LibActionField(
                    name = name,
                    label = labelFor(name, attrs),
                    type = LibActionFieldType.SELECT,
                    value = selectedValue?.takeIf { selected -> options.any { it.value == selected } } ?: options.first().value,
                    options = options,
                    required = true,
                )
            }
        }

        for (area in TEXTAREA.findAll(body)) {
            val attrs = attributes(area.groupValues[1])
            val name = attrs["name"].orEmpty().trim()
            if (name.isBlank() || fields.any { it.name == name }) continue
            fields += LibActionField(
                name = name,
                label = labelFor(name, attrs),
                type = LibActionFieldType.TEXT,
                value = cleanText(area.groupValues[2]),
                required = attrs.containsKey("required"),
            )
        }

        for ((name, choices) in radioOptions) {
            if (fields.any { it.name == name }) continue
            fields += LibActionField(
                name = name,
                label = labelFor(name, emptyMap()),
                type = LibActionFieldType.CHOICE,
                value = radioValues[name].orEmpty(),
                options = choices.distinctBy { it.value },
                required = true,
            )
        }

        var expressFees: Map<String, String> = emptyMap()
        if (kind == LibBorrowKind.PRELEND) {
            val controls = parsePrelendControls(html, fields)
                ?: return LibBorrowPage.Unavailable(kind, unavailableMessage(html, kind))
            fields.clear()
            fields.addAll(controls.fields)
            expressFees = controls.expressFees
        }

        if (fields.isEmpty()) {
            // A real form whose only content is server-signed hidden values is
            // still a valid confirmation form and can be submitted as-is.
            if (hidden.isEmpty()) return LibBorrowPage.Unavailable(kind, unavailableMessage(html, kind))
        }
        val notice = cleanText(
            SCRIPT_STYLE.replace(html, " ")
                .let { Regex("""(?is)<(?:div|p)[^>]*(?:tips|notice|alert|message)[^>]*>(.*?)</(?:div|p)>""").findAll(it).joinToString(" ") { m -> m.groupValues[1] } }
        ).take(240)
        return LibBorrowPage.Form(
            kind = kind,
            message = when (kind) {
                LibBorrowKind.RESERVATION -> "确认预约信息"
                LibBorrowKind.PRELEND -> "确认预借信息"
                LibBorrowKind.EXPRESS -> "确认借书易信息"
            },
            actionUrl = action,
            method = formAttrs["method"].orEmpty().ifBlank { "post" }.uppercase(),
            hidden = hidden,
            fields = fields,
            notice = notice,
            expressFees = expressFees,
        )
    }

    fun parseExpress(html: String): LibBorrowPage {
        val barcodes = Regex("""onclick\s*=\s*["'][^"']*addToCar\(\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        if (barcodes.isEmpty()) {
            return LibBorrowPage.Unavailable(LibBorrowKind.EXPRESS, unavailableMessage(html, LibBorrowKind.EXPRESS))
        }
        return LibBorrowPage.ExpressCopies(
            kind = LibBorrowKind.EXPRESS,
            message = "选择要借阅的复本，确认后会在官方借书车中生成订单。",
            copies = barcodes.map { LibExpressCopy(it) },
        )
    }

    fun parseOutcome(html: String, httpCode: Int): LibActionResult {
        val text = visibleText(html)
        val success = listOf("预约成功", "预借成功", "借书成功", "操作成功", "提交成功", "已成功")
        val failure = listOf("预约失败", "预借失败", "操作失败", "提交失败", "不能预约", "不能预借", "不可用", "已满", "超过", "无效", "错误", "未被借出", "不可配送")
        success.firstOrNull { it in text }?.let { keyword ->
            return LibActionResult.Success(sentenceAround(text, keyword) ?: "操作成功，请以图书馆记录为准。")
        }
        failure.firstOrNull { it in text }?.let { keyword ->
            return LibActionResult.Rejected(sentenceAround(text, keyword) ?: "图书馆未接受本次操作。")
        }
        if (httpCode !in 200..399) return LibActionResult.Rejected("图书馆返回 HTTP $httpCode，操作可能未完成。")
        return LibActionResult.Pending("请求已提交，但图书馆没有返回明确结果。请稍后到“我的图书馆”核对，避免重复提交。")
    }

    /** Reads the library selected in the official book-detail/reservation selector. */
    fun selectedOption(html: String, selectName: String): String {
        val select = SELECT.findAll(html).firstOrNull { match ->
            attributes(match.groupValues[1])["name"] == selectName
        } ?: return ""
        var firstValue: String? = null
        for (option in OPTION.findAll(select.groupValues[2])) {
            val attrs = attributes(option.groupValues[1])
            val value = attrs["value"].orEmpty().trim()
            if (value.isBlank()) continue
            if (firstValue == null) firstValue = value
            if (attrs.containsKey("selected")) return value
        }
        return firstValue.orEmpty()
    }

    /**
     * 从图书详情页选择预约/预借使用的分馆码。官方详情页的预借兼容入口在账号
     * 没有单独配置预借分馆时，会改用预约分馆下拉框并附加 simp=1。
     */
    fun borrowLibraryCandidates(html: String, kind: LibBorrowKind): List<Pair<String, Boolean>> {
        val preferredName = if (kind == LibBorrowKind.RESERVATION) "reservationLibcode" else "prelendLibcode"
        val preferred = selectedOption(html, preferredName)
        if (preferred.isNotBlank()) return listOf(preferred to false)
        if (kind != LibBorrowKind.PRELEND) return emptyList()
        val select = SELECT.findAll(html).firstOrNull { match ->
            attributes(match.groupValues[1])["name"] == "reservationLibcode"
        } ?: return emptyList()
        return OPTION.findAll(select.groupValues[2]).mapNotNull { option ->
            val value = attributes(option.groupValues[1])["value"].orEmpty().trim()
            value.takeIf { it.isNotBlank() }?.let { it to true }
        }.distinctBy { it.first }.toList()
    }

    fun unavailableMessage(html: String, kind: LibBorrowKind): String {
        val text = visibleText(html)
        return when {
            "找不到可以进行预借" in text ->
                "这本书暂时没有可预借的复本，或当前账号暂时不能预借。"
            "图书馆开通了预借服务" in text && "不可用" in text ->
                PRELEND_BRANCH_UNAVAILABLE
            "可外借复本未被借出" in text && "不能预约" in text ->
                "当前仍有可外借复本，需全部借出后才能预约。"
            "不可配送" in text ->
                "当前账号或该书暂不支持借书易配送（图书馆标注：不可配送）。"
            "由于借阅规则的限制" in text && "不能借阅" in text ->
                "受当前账号借阅规则限制，暂不能借阅该书。"
            "请先登录" in text || "登录" in text && kind == LibBorrowKind.RESERVATION && "退出" !in text ->
                "图书馆登录状态已失效，请重新登录后再试。"
            "未借出" in text && "不能预约" in text -> "该书尚未全部借出，当前不能预约。"
            else -> "图书馆暂未返回可办理的表单，可能当前账号或该书暂不支持${kind.label}。"
        }
    }

    internal const val PRELEND_BRANCH_UNAVAILABLE =
        "该分馆暂未配置可用的预借方式，暂时不能在线预借。"

    /**
     * 表单中当前真正需要填写的字段。预借页的 bookService 会像官方脚本一样联动
     * 取书地点或送书信息，其余控件不应提交，也不应阻止用户继续。
     */
    fun visibleFields(form: LibBorrowPage.Form, values: Map<String, String>): List<LibActionField> {
        if (form.kind != LibBorrowKind.PRELEND) return form.fields
        val service = selectedService(form, values)
        val names = when (service) {
            "specBookLocation" -> setOf("bookService", "specLocal")
            "sendBook" -> setOf("bookService", "feeno", "linkMan", "phoneCode", "sendSite", "sendRemark")
            else -> setOf("bookService")
        }
        return form.fields.filter { it.name in names }
    }

    /** 在发出任何写请求之前校验，避免把缺少取书方式或收货信息的表单提交给学校。 */
    fun submissionError(form: LibBorrowPage.Form, values: Map<String, String>): String? {
        val visible = visibleFields(form, values)
        val missing = visible.firstOrNull { field ->
            field.required && (values[field.name] ?: field.value).isBlank()
        }
        if (missing != null) return "请填写${missing.label}"
        if (form.kind != LibBorrowKind.PRELEND) return null

        val service = selectedService(form, values)
        val serviceField = form.fields.firstOrNull { it.name == "bookService" }
        if (service.isBlank() || serviceField == null || serviceField.options.none { it.value == service }) {
            return "请选择取书方式"
        }
        return when (service) {
            "specBookLocation" -> {
                val local = values["specLocal"].orEmpty().trim()
                val field = form.fields.firstOrNull { it.name == "specLocal" }
                if (local.isBlank() || (field != null && field.options.isNotEmpty() && field.options.none { it.value == local })) {
                    "请选择有效的取书地点"
                } else null
            }
            "sendBook" -> {
                val feeno = values["feeno"].orEmpty().trim()
                when {
                    feeno.isBlank() || !form.expressFees.containsKey(feeno) -> "请选择有效的快递方式"
                    values["linkMan"].orEmpty().isBlank() -> "请填写联系人"
                    values["phoneCode"].orEmpty().isBlank() -> "请填写联系电话"
                    values["sendSite"].orEmpty().isBlank() -> "请填写送书地址"
                    else -> null
                }
            }
            else -> null
        }
    }

    /**
     * 按官方 doPrelend 脚本把页面上的外部控件映射回 hidden 字段；其余表单保持
     * 原始字段名提交。绝不会根据猜测补造 token 或未在官方页面出现的参数。
     */
    fun buildSubmissionPayload(form: LibBorrowPage.Form, values: Map<String, String>): Map<String, String> {
        val payload = linkedMapOf<String, String>()
        payload.putAll(form.hidden)
        if (form.kind != LibBorrowKind.PRELEND) {
            form.fields.forEach { field ->
                val value = values[field.name] ?: field.value
                if (value.isNotBlank() || !field.required) payload[field.name] = value
            }
            return payload
        }
        val service = selectedService(form, values)
        payload["locationFlag"] = "0"
        payload["expFlag"] = "0"
        when (service) {
            "specBookLocation" -> {
                payload["locationFlag"] = "1"
                payload["locationCode"] = values["specLocal"].orEmpty().trim()
            }
            "sendBook" -> {
                val feeno = values["feeno"].orEmpty().trim()
                payload["expFlag"] = "1"
                payload["linkMan"] = values["linkMan"].orEmpty().trim()
                payload["phoneCode"] = values["phoneCode"].orEmpty().trim()
                payload["sendSite"] = values["sendSite"].orEmpty().trim()
                payload["sendRemark"] = values["sendRemark"].orEmpty().trim()
                payload["expFeecode"] = feeno
                payload["expFee"] = form.expressFees[feeno].orEmpty()
            }
            "getBook" -> Unit
        }
        return payload
    }

    private fun selectedService(form: LibBorrowPage.Form, values: Map<String, String>): String =
        values["bookService"]
            ?: form.fields.firstOrNull { it.name == "bookService" }?.value
            ?: ""

    private fun parsePrelendControls(
        html: String,
        parsed: List<LibActionField>,
    ): PrelendControls? {
        val flags = PRELEND_FLAG.findAll(html).associate {
            it.groupValues[1] to it.groupValues[2].equals("true", ignoreCase = true)
        }
        val locals = PRELEND_LOCAL.findAll(html).map {
            PrelendLocal(
                libcode = it.groupValues[1].trim(),
                localcode = it.groupValues[2].trim(),
                name = htmlUnescape(it.groupValues[3]).trim(),
            )
        }.filter { it.localcode.isNotBlank() }.distinctBy { it.localcode }.toList()
        val selectedLib = selectedOption(html, "specLib")
        val scopedLocals = if (selectedLib.isNotBlank() && locals.any { it.libcode == selectedLib }) {
            locals.filter { it.libcode == selectedLib }
        } else {
            locals
        }
        val fees = PRELEND_EXPRESS.findAll(html).mapNotNull {
            val code = htmlUnescape(it.groupValues[1]).trim()
            val fee = htmlUnescape(it.groupValues[2]).trim().trim('"', '\'')
            if (code.isBlank() || fee.isBlank()) null else code to fee
        }.distinctBy { it.first }.toMap(linkedMapOf())

        val allowed = PRELEND_SERVICE_ORDER.filter { service ->
            when (service) {
                "getBook" -> flags["isPrelendGetBook"] == true
                "specBookLocation" -> flags["specBookLocation"] == true && scopedLocals.isNotEmpty()
                "sendBook" -> flags["isCanSendBook"] == true && fees.isNotEmpty()
                else -> false
            }
        }
        if (allowed.isEmpty()) return null

        val defaultService = allowed.last()
        val controls = mutableListOf(
            LibActionField(
                name = "bookService",
                label = "取书方式",
                type = LibActionFieldType.CHOICE,
                value = defaultService,
                options = allowed.map { LibActionChoice(it, SERVICE_LABELS[it] ?: it) },
                required = true,
            ),
        )
        if ("specBookLocation" in allowed) {
            val options = scopedLocals.map { LibActionChoice(it.localcode, it.name.ifBlank { it.localcode }) }
            val current = parsed.firstOrNull { it.name == "specLocal" }?.value.orEmpty().trim()
            controls += LibActionField(
                name = "specLocal",
                label = "取书地点",
                type = LibActionFieldType.SELECT,
                value = current.takeIf { value -> options.any { it.value == value } }
                    ?: options.singleOrNull()?.value.orEmpty(),
                options = options,
                required = true,
            )
        }
        if ("sendBook" in allowed) {
            val oldFeeField = parsed.firstOrNull { it.name == "feeno" }
            val feeOptions = fees.map { (code, fee) ->
                val oldLabel = oldFeeField?.options?.firstOrNull { it.value == code }?.label.orEmpty()
                val label = if (oldLabel.isNotBlank() && oldLabel != code) oldLabel else "快递 $code"
                LibActionChoice(code, "$label（运费 ¥$fee）")
            }
            controls += LibActionField(
                name = "feeno",
                label = "快递方式",
                type = LibActionFieldType.CHOICE,
                value = oldFeeField?.value?.takeIf { fees.containsKey(it) } ?: feeOptions.first().value,
                options = feeOptions,
                required = true,
            )
            for ((name, label, required) in listOf(
                Triple("linkMan", "联系人", true),
                Triple("phoneCode", "联系电话", true),
                Triple("sendSite", "送书地址", true),
                Triple("sendRemark", "备注", false),
            )) {
                controls += LibActionField(
                    name = name,
                    label = label,
                    type = LibActionFieldType.TEXT,
                    value = parsed.firstOrNull { it.name == name }?.value.orEmpty().trim(),
                    required = required,
                )
            }
        }
        return PrelendControls(controls, fees)
    }

    fun visibleText(html: String): String {
        val stripped = TAG.replace(
            SCRIPT_STYLE.replace(COMMENT.replace(html, " "), " ")
                .replace(Regex("""(?i)<(?:br|/p|/div|/li|/tr|/td|/th|/h[1-6])\b[^>]*>"""), " "),
            " ",
        )
        return cleanText(stripped)
    }

    private fun sentenceAround(text: String, keyword: String): String? {
        val index = text.indexOf(keyword)
        if (index < 0) return null
        var start = index
        while (start > 0 && index - start < 70) {
            val c = text[start - 1]
            if (c == '。' || c == '！' || c == '!' || c == ';' || c == '；') break
            start--
        }
        var end = index + keyword.length
        while (end < text.length && end - index < 110) {
            val c = text[end]
            end++
            if (c == '。' || c == '！' || c == '!' || c == '；' || c == ';') break
        }
        return text.substring(start, end).trim().take(140).ifBlank { null }
    }

    private fun displayLabel(attrs: Map<String, String>, fallback: String): String =
        attrs["aria-label"].orEmpty().ifBlank { attrs["placeholder"].orEmpty() }.ifBlank { SERVICE_LABELS[attrs["value"].orEmpty()].orEmpty() }.ifBlank { LABELS[fallback] ?: fallback }

    private fun labelFor(name: String, attrs: Map<String, String>): String =
        LABELS[name]
            ?: attrs["aria-label"].orEmpty().trim().ifBlank { null }
            ?: attrs["placeholder"].orEmpty().trim().ifBlank { null }
            ?: attrs["title"].orEmpty().trim().ifBlank { null }
            ?: name.replace('_', ' ')

    private fun attributes(raw: String): Map<String, String> = buildMap {
        ATTR.findAll(raw).forEach { match ->
            val key = match.groupValues[1].lowercase()
            val value = match.groupValues[2].ifEmpty { match.groupValues[3].ifEmpty { match.groupValues[4] } }
            put(key, htmlUnescape(value))
        }
        BOOLEAN_ATTR.findAll(raw).forEach { match ->
            put(match.groupValues[1].lowercase(), "")
        }
    }

    private fun cleanText(raw: String): String =
        htmlUnescape(TAG.replace(raw, " ")).replace(Regex("""\s+"""), " ").trim()

    private fun htmlUnescape(raw: String): String {
        var value = raw
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
        value = Regex("""&#x([0-9a-fA-F]+);""").replace(value) { match ->
            match.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: match.value
        }
        value = Regex("""&#(\d+);""").replace(value) { match ->
            match.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: match.value
        }
        return value
    }
}
