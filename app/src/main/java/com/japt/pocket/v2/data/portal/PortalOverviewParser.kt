package com.japt.pocket.v2.data.portal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

object PortalOverviewParser {

    fun profile(root: JsonElement?): PortalProfile? {
        val raw = root as? JsonObject ?: return null
        val data = (raw["data"] as? JsonObject) ?: raw
        val name = data.textOf("userName", "realName", "name")
            ?: raw.textOf("userName", "realName", "name")
            ?: return null
        return PortalProfile(
            displayName = cleanText(name).ifBlank { "同学" },
            userId = data.textOf("userId", "loginUserId")
                ?: raw.textOf("userId", "loginUserId")
                ?: "",
        )
    }

    fun todo(root: JsonElement?): PortalTodoSummary? {
        val rows = rowsOrNull(root) ?: return null
        val first = rows.firstOrNull() ?: return PortalTodoSummary(total = 0, newCount = 0)
        val total = first.countFieldOrZero("todoCount", "total", "count") ?: return null
        val newCount = first.countFieldOrZero("todoNewCount", "newCount") ?: return null
        return PortalTodoSummary(
            total = total,
            newCount = newCount,
        )
    }

    fun schedule(root: JsonElement?): List<PortalScheduleItem>? {
        val rows = rowsOrNull(root) ?: return null
        return rows.mapIndexed { index, item ->
            val start = normalizeTime(
                item.textOf("startTime", "beginTime", "startDate", "start").orEmpty(),
            )
            val end = normalizeTime(
                item.textOf("endTime", "finishTime", "endDate", "end").orEmpty(),
            )
            PortalScheduleItem(
                id = item.textOf("id", "scheduleId", "eventId") ?: "schedule-$index",
                title = cleanText(
                    item.textOf("title", "subject", "scheduleTitle", "eventTitle", "name", "content").orEmpty(),
                ).ifBlank { "未命名日程" },
                start = start,
                end = end,
                location = cleanText(
                    item.textOf("location", "place", "address", "scheduleAddress", "roomName").orEmpty(),
                ),
            )
        }.sortedBy { it.start }.take(MAX_SCHEDULE_ITEMS)
    }

    fun weather(root: JsonElement?): PortalWeather? {
        val first = rowsOrNull(root)?.firstOrNull() ?: return null
        val condition = cleanText(first.textOf("weather", "weatherName").orEmpty())
        val temperature = doubleOf(first.textOf("temperature", "temp"))
        val min = doubleOf(first.textOf("minTemp", "minTemperature"))
        val max = doubleOf(first.textOf("maxTemp", "maxTemperature"))
        if (condition.isBlank() && temperature == null && min == null && max == null) return null
        return PortalWeather(
            condition = condition,
            temperature = temperature,
            minTemperature = min,
            maxTemperature = max,
            wind = cleanText(first.textOf("wind").orEmpty()),
            windLevel = cleanText(first.textOf("windLevel").orEmpty()),
        )
    }

    fun borrowedBooks(root: JsonElement?): Int? {
        val rows = rowsOrNull(root) ?: return null
        val first = rows.firstOrNull() ?: return 0
        // 真正缺省字段才视为 0；字段存在但损坏（NaN/溢出/对象）必须让来源判失败，避免把坏响应伪装成“没有借书”。
        return first.countFieldOrZero("YJSL", "borrowedCount", "count")
    }

    fun cardBalance(root: JsonElement?): Double? {
        val first = rowsOrNull(root)?.firstOrNull() ?: return null
        return doubleOf(first.textOf("JYYE", "balance", "amount", "ye"))
    }

    /** 从通用一卡通明细段落里提取可能存在的余额字段（用于交叉验证 YKT/YKTYE）。 */
    fun extractBalanceFromSections(sections: List<CardSection>): Double? {
        val balanceLabels = setOf("卡余额", "余额", "当前余额", "电子账户余额")
        fun parseFinite(raw: String): Double? =
            raw.replace("¥", "").replace("元", "").replace(",", "").trim()
                .toDoubleOrNull()?.takeIf { it.isFinite() }
        // 同一段里可能同时有“余额”和“当前余额”；前一个字段损坏时继续找后续有效候选，不能直接放弃。
        for (sec in sections) {
            for (f in sec.fields) {
                if (f.label in balanceLabels) parseFinite(f.value)?.let { return it }
            }
            for (row in sec.rows) {
                for (f in row) {
                    if (f.label in balanceLabels) parseFinite(f.value)?.let { return it }
                }
            }
        }
        return null
    }

    /**
     * 从 `api/upp/pages/getPageByUserAndUrl?url=yktxq` 配置中提取卡片区域与模板 ID，
     * 兼容门户前端源码里的错拼字段 `commpentName` / `compmentName`。
     */
    fun extractYktxqCardRefs(root: JsonElement?): List<Pair<String, String>> {
        if (root == null) return emptyList()
        val out = LinkedHashSet<Pair<String, String>>()
        var remainingNodes = MAX_CONFIG_WALK_NODES
        fun walk(node: JsonElement, depth: Int) {
            if (depth > MAX_CONFIG_WALK_DEPTH || remainingNodes <= 0) return
            remainingNodes -= 1
            when (node) {
                is JsonObject -> node.forEach { (key, value) ->
                    if (key == "componentArea" && value is JsonArray) {
                        value.filterIsInstance<JsonObject>().forEach { area ->
                            val props = area["cardProps"] as? JsonObject
                            val areaKey = area.textOf("key", "id").orEmpty()
                            val cardId = props?.textOf("cardId").orEmpty()
                            if (areaKey.isNotBlank() || cardId.isNotBlank()) {
                                out += areaKey to cardId
                            }
                        }
                    }
                    walk(value, depth + 1)
                }
                is JsonArray -> node.forEach { walk(it, depth + 1) }
                else -> Unit
            }
        }
        walk(root, 0)
        return out.toList()
    }

    fun mail(root: JsonElement?): PortalMailSummary? {
        val rows = rowsOrNull(root) ?: return null
        val first = rows.firstOrNull() ?: return PortalMailSummary(total = 0, unread = 0)
        val total = first.countFieldOrZero("totalCount", "total") ?: return null
        val unread = first.countFieldOrZero("newCount", "unreadCount", "unread") ?: return null
        return PortalMailSummary(
            total = total,
            unread = unread,
        )
    }

    fun academicCalendar(root: JsonElement?): PortalAcademicCalendar? {
        val raw = root as? JsonObject ?: return null
        val data = (raw["data"] as? JsonObject) ?: raw
        val week = intOf(data.textOf("xqj", "weekNumber"))
        val totalWeeks = intOf(data.textOf("weekcount", "totalWeeks"))
        val matrix = data["resultsJsonArr"] as? JsonArray
        val classCount = matrix?.sumOf { day ->
            (day as? JsonArray)?.count { cell -> extractCourseText(cell).isNotBlank() } ?: 0
        } ?: 0
        if (week == null && totalWeeks == null && classCount == 0) return null
        return PortalAcademicCalendar(week = week, totalWeeks = totalWeeks, classCount = classCount)
    }

    fun notices(root: JsonElement?, fallbackColumn: String): List<PortalNotice>? {
        val rows = rowsOrNull(root) ?: return null
        return rows.mapIndexed { index, item ->
            val rawUrl = item.textOf("infoUrl", "url", "linkUrl", "detailUrl", "href").orEmpty().trim()
            val safeUrl = if (rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true)) rawUrl else ""
            PortalNotice(
                id = item.textOf("infoId", "id") ?: "notice-$fallbackColumn-$index",
                title = cleanText(item.textOf("infoTitle", "title").orEmpty()).ifBlank { "未命名通知" },
                publishedDate = normalizeDate(item.textOf("publishTime", "date").orEmpty()),
                column = cleanText(item.textOf("columnTitle").orEmpty()).ifBlank { fallbackColumn },
                url = safeUrl,
            )
        }
    }

    /**
     * 把一卡通扩展详情 JSON 清洗为学生看得懂的金融账单与账户信息：
     * - 自动剥离 serviceData / data / result / cardData 等网关包装壳；
     * - 账户信息严格按人话白名单过滤，彻底杜绝 serviceData、cardType、iconUrl 等技术英文字段；
     * - 流水数组仅保留真实交易记录或含金额/时间/商户的有效明细，丢弃门户 CMS 卡片配置噪声。
     */
    fun genericCardSections(root: JsonElement?): List<CardSection> {
        if (root == null) return emptyList()
        val accountFields = LinkedHashMap<String, CardField>()
        val transactions = mutableListOf<List<CardField>>()

        /** @return true 表示该数组已被识别为交易流水并收纳；流水里的卡余额等列不能再被当成账户信息扫描。 */
        fun collectRows(arr: JsonArray): Boolean {
            val objects = arr.filterIsInstance<JsonObject>()
            if (objects.isEmpty()) return false
            // 检查是否为真实交易/账单数组，跳过门户组件配置数组
            val sampleHit = objects.take(5).any { o ->
                o.keys.any { k -> k.lowercase() in TX_SIGNAL_KEYS }
            }
            if (!sampleHit) return false
            val cols = LinkedHashSet<String>().apply {
                objects.forEach { o ->
                    o.keys.filter { k -> k.lowercase() in CARD_LABELS }.forEach { add(it) }
                }
            }.take(8)
            if (cols.isEmpty()) return false
            objects.take(60).forEach { row ->
                // 同一行里只要存在非空但已损坏的金额/余额字段，整行不可信：不渲染半截流水，更不参与余额交叉验证。
                val hasInvalidMoney = cols.any { col ->
                    col.lowercase() in MONEY_KEYS &&
                        row[col]?.scalarText()?.let { formatCardValue(col, it).isBlank() } == true
                }
                if (hasInvalidMoney) return@forEach
                val mapped = cols.mapNotNull { col ->
                    val rawTxt = row[col]?.scalarText().orEmpty()
                    val txt = formatCardValue(col, rawTxt)
                    if (txt.isBlank() || looksLikeTechNoise(txt)) null else CardField(labelForKey(col), txt)
                }
                if (mapped.isNotEmpty() && parseTransactionRow(mapped) != null) {
                    transactions += mapped
                }
            }
            return true
        }

        fun walk(node: JsonElement, depth: Int) {
            if (depth > 5) return
            when (node) {
                is JsonObject -> {
                    node.entries.forEach { (k, v) ->
                        val lower = k.lowercase()
                        when (v) {
                            is JsonPrimitive -> {
                                if (lower in ACCOUNT_INFO_KEYS) {
                                    val rawText = v.scalarText() ?: return@forEach
                                    val text = formatCardValue(k, rawText)
                                    val label = labelForKey(k)
                                    if (text.isNotBlank() && !looksLikeTechNoise(text)) {
                                        accountFields.putIfAbsent(label, CardField(label, text))
                                    }
                                }
                            }
                            is JsonArray -> {
                                val isTransactionRows = collectRows(v)
                                // 交易行里的 jyye 是“交易后余额”，只能出现在流水里；递归当账户字段会把旧流水余额误当当前余额。
                                if (!isTransactionRows && lower in WRAPPERS) v.forEach { walk(it, depth + 1) }
                            }
                            is JsonObject -> {
                                if (lower !in IGNORED_CONTAINER_KEYS) {
                                    walk(v, depth + 1)
                                }
                            }
                        }
                    }
                }
                is JsonArray -> {
                    if (!collectRows(node)) {
                        node.take(8).forEach { if (it is JsonObject) walk(it, depth + 1) }
                    }
                }
                else -> Unit
            }
        }

        walk(unwrapSingle(root), 0)
        val out = mutableListOf<CardSection>()
        if (accountFields.isNotEmpty()) {
            out += CardSection(title = "账户信息", fields = accountFields.values.toList())
        }
        if (transactions.isNotEmpty()) {
            out += CardSection(title = "消费与充值流水", rows = transactions)
        }
        return out
    }

    private fun looksLikeTechNoise(value: String): Boolean {
        val v = value.trim()
        if (v.isEmpty()) return true
        if (v.startsWith("http://", true) || v.startsWith("https://", true) || v.startsWith("#/")) return true
        if ((v.startsWith("{") && v.endsWith("}")) || (v.startsWith("[") && v.endsWith("]"))) return true
        if (v.equals("true", true) || v.equals("false", true) || v.equals("null", true)) return true
        if (v.length >= 24 && v.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == '-' }) return true
        return false
    }

    /** 将单条流水行结构化为金融账单条目（非流水行返回 null，交给通用结构卡片渲染）。 */
    data class ParsedCardTransaction(
        val title: String,
        val subtitle: String,
        val amountText: String,
        val isIncome: Boolean?,
        val balanceAfter: String,
        val extras: List<CardField>,
    )

    fun parseTransactionRow(row: List<CardField>): ParsedCardTransaction? {
        if (row.isEmpty()) return null
        val amountField = row.firstOrNull { it.label in TX_AMOUNT_LABELS }
        val timeField = row.firstOrNull { it.label in TX_TIME_LABELS }
        val merchantField = row.firstOrNull { it.label in TX_MERCHANT_LABELS }
        val typeField = row.firstOrNull { it.label in TX_TYPE_LABELS }
        val balanceField = row.firstOrNull { it.label in TX_BALANCE_LABELS }
        if (amountField == null && timeField == null) return null

        val title = merchantField?.value?.takeIf { it.isNotBlank() }
            ?: typeField?.value?.takeIf { it.isNotBlank() }
            ?: row.firstOrNull { it != amountField && it != timeField && it != balanceField }?.value
            ?: "校园卡交易"

        val subtitleParts = buildList {
            if (typeField != null && typeField.value != title) add(typeField.value)
            if (timeField != null && timeField.value.isNotBlank()) add(timeField.value)
        }

        val rawAmt = amountField?.value.orEmpty()
        val numericAmt = rawAmt.replace("¥", "").replace("元", "").replace(",", "").replace("+", "").trim()
            .toDoubleOrNull()?.takeIf { it.isFinite() }
        // 有金额字段但金额损坏（NaN/Infinity/溢出/非数字）时整行不是可信流水，丢弃而不是渲染“¥NaN”或猜测收支方向。
        if (amountField != null && rawAmt.isNotBlank() && numericAmt == null) return null
        val typeContext = "${typeField?.value.orEmpty()} ${merchantField?.value.orEmpty()} $title"
        val isIncome: Boolean? = when {
            rawAmt.trimStart().startsWith("+") -> true
            rawAmt.trimStart().startsWith("-") -> false
            numericAmt != null && numericAmt < 0 -> false
            INCOME_WORDS.any { typeContext.contains(it) } -> true
            EXPENSE_WORDS.any { typeContext.contains(it) } -> false
            numericAmt != null && numericAmt > 0 -> false
            else -> null
        }
        val formattedAmt = when {
            rawAmt.isBlank() -> ""
            numericAmt != null -> {
                val abs = kotlin.math.abs(numericAmt)
                when (isIncome) {
                    true -> "+¥%.2f".format(abs)
                    false -> "-¥%.2f".format(abs)
                    null -> "¥%.2f".format(abs)
                }
            }
            else -> rawAmt
        }

        val used = setOfNotNull(amountField, timeField, merchantField, typeField, balanceField)
        val extras = row.filter { it !in used && it.value != title }

        return ParsedCardTransaction(
            title = title,
            subtitle = subtitleParts.joinToString(" · "),
            amountText = formattedAmt,
            isIncome = isIncome,
            balanceAfter = balanceField?.value.orEmpty(),
            extras = extras,
        )
    }

    fun normalizeTime(raw: String): String {
        val text = raw.trim()
        if (text.isBlank()) return ""
        val match = TIME.find(text) ?: return text
        val hour = match.groupValues[1].padStart(2, '0')
        return "$hour:${match.groupValues[2]}"
    }

    fun cleanText(raw: String): String = raw
        .replace(BR, " ")
        .replace(BLOCK_END, " ")
        .replace(TAG, " ")
        .replace("&nbsp;", " ", ignoreCase = true)
        .replace("&amp;", "&", ignoreCase = true)
        .replace("&lt;", "<", ignoreCase = true)
        .replace("&gt;", ">", ignoreCase = true)
        .replace("&quot;", "\"", ignoreCase = true)
        .replace("&#39;", "'", ignoreCase = true)
        .replace(WHITESPACE, " ")
        .trim()

    private fun normalizeDate(raw: String): String {
        val match = DATE.find(raw.trim()) ?: return ""
        return "${match.groupValues[1]}-${match.groupValues[2]}-${match.groupValues[3]}"
    }

    private fun rowsOrNull(root: JsonElement?): List<JsonObject>? {
        val node = unwrapSingle(root ?: return null)
        return when (node) {
            is JsonArray -> node.filterIsInstance<JsonObject>()
            is JsonObject -> {
                val array = LIST_KEYS.firstNotNullOfOrNull { key -> node[key] as? JsonArray } ?: return null
                array.filterIsInstance<JsonObject>()
            }
            else -> null
        }
    }

    private fun unwrapSingle(root: JsonElement): JsonElement {
        var node = root
        repeat(4) {
            val obj = node as? JsonObject ?: return node
            val only = obj.entries.firstOrNull() ?: return node
            if (obj.size != 1 || only.key.lowercase() !in WRAPPERS) return node
            if (only.value !is JsonObject && only.value !is JsonArray) return node
            node = only.value
        }
        return node
    }

    private fun intOf(raw: String?): Int? {
        val value = raw?.replace(",", "")?.trim()?.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value < Int.MIN_VALUE || value > Int.MAX_VALUE) return null
        return value.toInt()
    }

    private fun doubleOf(raw: String?): Double? =
        raw?.replace(",", "")?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }

    /**
     * 严格读取整数字段：字段真正缺省才返回 0；字段存在但为空/损坏/类型异常返回 null（由调用方判来源失败）。
     */
    private fun JsonObject.countFieldOrZero(vararg keys: String): Int? {
        var present = false
        keys.forEach { key ->
            val element = this[key] ?: return@forEach
            if (element === JsonNull) return@forEach
            present = true
            val primitive = element as? JsonPrimitive ?: return null
            val content = primitive.contentOrNull
            if (!content.isNullOrBlank()) return intOf(content)
        }
        return if (present) null else 0
    }

    private fun extractCourseText(value: JsonElement?, depth: Int = 0): String {
        if (depth > MAX_COURSE_TEXT_DEPTH) return ""
        return when (value) {
            null, JsonNull -> ""
            is JsonObject -> {
                val text = cleanText(
                    value.textOf("courseName", "title", "name", "content", "text", "kcName").orEmpty(),
                )
                if (text.startsWith("{") || text.startsWith("[")) "" else text
            }
            is JsonArray -> value.joinToString(" ") { extractCourseText(it, depth + 1) }.trim()
            is JsonPrimitive -> {
                // 数字/布尔不是课程文本；合法 JSON 结构才继续解包，损坏的 JSON 片段不得被当成“有课”计数。
                    if (!value.isString) {
                        ""
                    } else {
                        val text = value.contentOrNull.orEmpty().trim()
                        if (text.startsWith("{") || text.startsWith("[") || text.startsWith("\"")) {
                            val parsed = runCatching { Json.parseToJsonElement(text) }.getOrNull()
                            if (parsed == null) "" else extractCourseText(parsed, depth + 1)
                        } else {
                        cleanText(text)
                    }
                }
            }
            else -> ""
        }
    }

    private fun JsonElement.scalarText(): String? {
        if (this === JsonNull) return null
        return (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun isIgnoredCardKey(key: String): Boolean = key.lowercase() in IGNORED_CARD_KEYS

    private fun labelForKey(key: String): String = CARD_LABELS[key.lowercase()] ?: key

    private fun formatCardValue(key: String, raw: String): String {
        val cleaned = cleanText(raw)
        if (cleaned.isBlank()) return ""
        val lower = key.lowercase()
        if (lower in MONEY_KEYS) {
            val n = cleaned.replace("¥", "").replace("元", "").replace(",", "").trim().toDoubleOrNull()
            if (n != null && n.isFinite()) {
                return if (n < 0) "-¥%.2f".format(-n) else "¥%.2f".format(n)
            }
            // 金额字段不是有限数字：宁可不展示，也不能输出“¥NaN/¥Infinity”。
            return ""
        }
        if (lower in TIME_KEYS) {
            return formatCardTimestamp(cleaned)
        }
        return cleaned
    }

    private fun formatCardTimestamp(raw: String): String {
        // 20261002123045 -> 2026-10-02 12:30
        Regex("""^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})\d{0,2}$""").find(raw)?.let { m ->
            return "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]} ${m.groupValues[4]}:${m.groupValues[5]}"
        }
        // 2026-10-02T12:30:45.000+08:00 -> 2026-10-02 12:30
        Regex("""(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})""").find(raw)?.let { m ->
            return "${m.groupValues[1]} ${m.groupValues[2]}"
        }
        return raw
    }

    private fun joinTitle(parent: String, child: String): String =
        if (parent.isBlank()) child else "$parent · $child"

    private const val MAX_SCHEDULE_ITEMS = 12
    private const val MAX_CONFIG_WALK_DEPTH = 16
    private const val MAX_CONFIG_WALK_NODES = 20_000
    private const val MAX_COURSE_TEXT_DEPTH = 8
    private val WRAPPERS = setOf(
        "data", "result", "rows", "list", "items", "body", "content",
        "servicedata", "service_data", "carddata", "payload", "pagedata", "resultdata", "extdata",
    )
    private val IGNORED_CONTAINER_KEYS = setOf(
        "meta", "pageinfo", "page", "config", "cardconfig", "cardprops", "layout", "style", "icon", "permissions",
    )
    private val ACCOUNT_INFO_KEYS = setOf(
        "jyye", "zhye", "cardbal", "balance", "ye",
        "subsidy", "bzje", "btje", "djk", "freeze", "ljxf", "totalcost",
        "cardno", "kh", "ipassid", "bmmc", "dept", "college",
        "kzt", "cardstatus", "status", "zt", "xm", "name", "username", "xh", "stuno",
    )
    private val TX_SIGNAL_KEYS = setOf(
        "jyje", "tranamt", "amount", "money", "je", "cost", "fee",
        "jysj", "tradetime", "occtime", "dealtime",
        "shmc", "merchant", "mername", "posname", "jylx", "trantype", "czlx",
    )
    private val LIST_KEYS = setOf("list", "data", "rows", "items", "result")
    private val TIME = Regex("""(?:^|[ T])(\d{1,2}):(\d{2})""")
    private val DATE = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""")
    private val WHITESPACE = Regex("""\s+""")
    private val TAG = Regex("""<[^>]*>""")
    private val BR = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val BLOCK_END = Regex("""</(?:p|div|li|tr|td|h[1-6])\s*>""", RegexOption.IGNORE_CASE)

    private val IGNORED_CARD_KEYS = setOf(
        "id", "uuid", "rownum", "rownum_", "pagenum", "pagesize", "total", "totalcount",
        "totalpage", "code", "statuscode", "success", "msg", "message", "orgid", "loginuserid",
        "tenantid", "delflag", "version", "pageid", "cardid", "ordernum", "sort", "serialversionuid",
    )

    private val CARD_LABELS = mapOf(
        "jyye" to "卡余额", "zhye" to "卡余额", "cardbal" to "卡余额", "balance" to "余额", "ye" to "余额",
        "jyje" to "交易金额", "tranamt" to "交易金额", "amount" to "金额", "money" to "金额", "je" to "金额",
        "cost" to "消费金额", "fee" to "费用", "subsidy" to "补助余额", "bzje" to "补助余额", "btje" to "补贴金额",
        "djk" to "冻结金额", "freeze" to "冻结金额", "ljxf" to "累计消费", "totalcost" to "累计消费",
        "cardno" to "卡号", "kh" to "卡号", "ipassid" to "一卡通号", "xh" to "学号", "stuno" to "学号",
        "name" to "姓名", "xm" to "姓名", "username" to "姓名", "bmmc" to "院系部门", "dept" to "部门", "college" to "学院",
        "kzt" to "卡状态", "cardstatus" to "卡状态", "status" to "状态", "zt" to "状态",
        "jysj" to "交易时间", "tradetime" to "交易时间", "occtime" to "交易时间", "dealtime" to "交易时间",
        "time" to "时间", "sj" to "时间", "date" to "日期", "rq" to "日期",
        "shmc" to "交易商户", "merchant" to "商户", "mername" to "商户", "posname" to "终端商户",
        "termname" to "终端", "devname" to "设备", "place" to "地点", "address" to "地点", "jydz" to "地点", "jydd" to "地点",
        "jylx" to "交易类型", "czlx" to "操作类型", "trantype" to "交易类型", "type" to "类型",
        "zymc" to "摘要", "summary" to "摘要", "digest" to "摘要", "title" to "项目", "remark" to "备注", "bz" to "备注",
        "rows" to "交易流水", "list" to "流水明细", "records" to "流水记录", "details" to "账户明细",
    )
    private val MONEY_KEYS = setOf(
        "jyye", "zhye", "cardbal", "balance", "ye", "jyje", "tranamt", "amount", "money", "je",
        "cost", "fee", "subsidy", "bzje", "btje", "djk", "freeze", "ljxf", "totalcost",
    )
    private val TIME_KEYS = setOf("jysj", "tradetime", "occtime", "dealtime", "time", "sj", "date", "rq", "createtime", "updatetime")
    private val TX_AMOUNT_LABELS = setOf("交易金额", "金额", "消费金额", "费用", "补贴金额")
    private val TX_TIME_LABELS = setOf("交易时间", "时间", "日期")
    private val TX_MERCHANT_LABELS = setOf("交易商户", "商户", "终端商户", "地点", "终端", "设备", "项目")
    private val TX_TYPE_LABELS = setOf("交易类型", "操作类型", "类型", "摘要")
    private val TX_BALANCE_LABELS = setOf("卡余额", "余额")
    private val INCOME_WORDS = listOf("充值", "圈存", "补助", "补贴", "退款", "转入", "发放", "领取", "加款")
    private val EXPENSE_WORDS = listOf("消费", "支出", "扣款", "购电", "水控", "食堂", "餐饮", "超市", "淋浴", "转账")
}

private fun JsonObject.textOf(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}
