package com.japt.pocket.v2.data.library

import com.japt.pocket.v2.core.json.AppJson

import com.japt.pocket.v2.core.security.RequestOriginPolicy

import com.japt.pocket.v2.core.json.JsonTree
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.core.network.casServiceFromCasLocation
import com.japt.pocket.v2.core.network.looksLikeCasLoginUrl
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

object LibParser {

    private val json = AppJson.Lenient

    private val TITLE_KEYS = arrayOf("title", "bookName", "bookname", "bookTitle", "题名", "书名", "正题名", "ztm")
    private val AUTHOR_KEYS = arrayOf("author", "authors", "creator", "责任者", "著者", "作者", "zrz")
    private val BARCODE_KEYS = arrayOf("barcode", "barCode", "bar_code", "txm", "条码号", "条形码", "登录号", "馆藏号")
    private val LOAN_DATE_KEYS = arrayOf("loanDate", "lendDate", "borrowDate", "借出日期", "借阅日期", "借书日期", "jcrq")
    private val DUE_DATE_KEYS = arrayOf("dueDate", "due_date", "returnDate", "endDate", "backDate", "应还日期", "归还日期", "到期日期", "yhrq", "ghrq")
    private val RENEW_COUNT_KEYS = arrayOf("renewCount", "renewTimes", "renew_num", "续借次数", "xjcs")
    private val LOCATION_KEYS = arrayOf("location", "local", "libName", "馆藏地", "馆藏地点", "分馆", "所在馆", "书库")
    private val DATE_KEYS_ALL = LOAN_DATE_KEYS + DUE_DATE_KEYS
    private val SEARCH_HOLDING_KEYS = arrayOf("馆藏", "可借", "状态", "在馆", "holding", "status")

    fun looksLikeJson(raw: String): Boolean {
        val t = raw.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return t.startsWith("{") || t.startsWith("[")
    }

    fun parseLoans(raw: String, baseUrl: String = ""): List<LibLoan> {
        if (looksLikeJson(raw)) parseJsonLoans(raw).takeIf { it.isNotEmpty() }?.let { return it }
        for (table in tables(raw)) {
            parseByHeader(table, baseUrl).takeIf { it.isNotEmpty() }?.let { return it }
        }
        parseLoansByBookLinks(raw, baseUrl).takeIf { it.isNotEmpty() }?.let { return it }
        return parseLoansPositional(raw, baseUrl)
    }

    fun parseJsonLoans(raw: String): List<LibLoan> {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val rows = JsonTree.pickRows(root) { o -> o.hasAny(*TITLE_KEYS) && o.hasAny(*DATE_KEYS_ALL) }
        return rows.mapNotNull { o ->
            val title = o.textOf(*TITLE_KEYS)?.trim().orEmpty()
            if (title.isBlank()) return@mapNotNull null
            val due = o.textOf(*DUE_DATE_KEYS)
            val loan = o.textOf(*LOAN_DATE_KEYS)
            LibLoan(
                title = title,
                author = o.textOf(*AUTHOR_KEYS).orEmpty(),
                barcode = o.textOf(*BARCODE_KEYS).orEmpty(),
                location = o.textOf(*LOCATION_KEYS).orEmpty(),
                loanText = loan.orEmpty(),
                dueText = due.orEmpty(),
                loanDateIso = normalizeDate(loan),
                dueDateIso = normalizeDate(due),
                renewCount = o.textOf(*RENEW_COUNT_KEYS)?.trim()?.toIntOrNull(),
            )
        }
    }

    private fun parseByHeader(table: List<Row>, baseUrl: String): List<LibLoan> {
        val header = table.firstOrNull { it.cells.size >= 2 && headerScore(it) >= 2 } ?: return emptyList()
        val h = header.cells.map { it.text }
        val iTitle = headerIndex(h, TITLE_KEYS)
        val iDue = headerIndex(h, DUE_DATE_KEYS)
        val iLoan = headerIndex(h, LOAN_DATE_KEYS)
        if (iTitle < 0 || (iDue < 0 && iLoan < 0)) return emptyList()

        val iAuthor = headerIndex(h, AUTHOR_KEYS)
        val iBarcode = headerIndex(h, BARCODE_KEYS)
        val iLoc = headerIndex(h, LOCATION_KEYS)
        val iRenew = headerIndex(h, RENEW_COUNT_KEYS)

        val out = mutableListOf<LibLoan>()
        for (row in table.drop(table.indexOf(header) + 1)) {
            val title = row.cellAt(iTitle)
            if (title.isBlank() || row.cells.size < 2) continue
            val rowDates = datesIn(row.text)
            val out0 = row.cellAt(iLoan)
            val out1 = row.cellAt(iDue)
            out += LibLoan(
                title = title,
                author = row.cellAt(iAuthor),
                barcode = row.cellAt(iBarcode),
                location = row.cellAt(iLoc),
                loanText = out0.ifBlank { rowDates.firstOrNull()?.second.orEmpty() },
                dueText = out1.ifBlank { rowDates.lastOrNull()?.second.orEmpty() },
                loanDateIso = normalizeDate(out0) ?: rowDates.firstOrNull()?.first,
                dueDateIso = normalizeDate(out1) ?: rowDates.lastOrNull()?.first,
                renewCount = row.cellAt(iRenew).toIntOrNull(),
                renewUrl = renewUrlIn(row, baseUrl),
                renewArg = renewArgIn(row),
            )
        }
        return out
    }

    private fun parseLoansByBookLinks(raw: String, baseUrl: String): List<LibLoan> {
        val out = mutableListOf<LibLoan>()
        val seen = linkedSetOf<String>()
        for (m in BOOK_LINK_RE.findAll(raw)) {
            val title = stripTags(m.groupValues[2]).trim()
            if (title.length !in 2..120 || !seen.add(title)) continue
            val ctx = raw.substring(
                (m.range.first - 400).coerceAtLeast(0),
                (m.range.last + 400).coerceAtMost(raw.length),
            )
            val flat = stripTags(ctx)
            if (NOISE_WORDS.any { flat.contains(it) }) continue
            val dates = datesIn(flat)
            if (dates.size < 2) continue
            val pseudo = Row(listOf(Cell(flat, ctx)))
            out += LibLoan(
                title = title,
                loanText = dates.first().second,
                dueText = dates.last().second,
                loanDateIso = dates.first().first,
                dueDateIso = dates.last().first,
                renewUrl = renewUrlIn(pseudo, baseUrl),
                renewArg = renewArgIn(pseudo),
            )
        }
        return out
    }

    /**
     * 位置兜底：针对老版 interlib 表头缺失或单元格内嵌套按钮/图片的情况，
     * 严格过滤导航/公告噪声，要求至少 3 个非空格或同行出现 2 个日期。
     */
    private fun parseLoansPositional(raw: String, baseUrl: String): List<LibLoan> {
        val out = mutableListOf<LibLoan>()
        val seen = linkedSetOf<String>()
        for (row in rowsOf(raw)) {
            val filled = row.cells.count { it.text.isNotBlank() }
            val dates = datesIn(row.text)
            if (filled < 2 || dates.isEmpty()) continue
            if (filled < 3 && dates.size < 2) continue
            if (NOISE_WORDS.any { row.text.contains(it) }) continue
            val titleCell = row.cells
                .map { it.text }
                .filter { it.isNotBlank() && normalizeDate(it) == null && !it.matches(Regex("^[\\d\\s.\\-]+$")) }
                .maxByOrNull { it.length }
                ?.takeIf { it.length >= 2 }
                ?: continue
            if (!seen.add("$titleCell|${row.text.length}")) continue
            if (TITLE_KEYS.any { titleCell.contains(it) }) continue
            out += LibLoan(
                title = titleCell,
                author = row.cells.map { it.text }.firstOrNull { it != titleCell && normalizeDate(it) == null }.orEmpty(),
                barcode = row.text.split(Regex("\\s+")).firstOrNull { it.matches(Regex("^\\d{6,}$")) }.orEmpty(),
                loanText = dates.first().second,
                dueText = dates.last().second,
                loanDateIso = dates.first().first,
                dueDateIso = if (dates.size >= 2) dates.last().first else null,
                renewUrl = renewUrlIn(row, baseUrl),
                renewArg = renewArgIn(row),
            )
        }
        return out
    }

    fun parseSearchPage(raw: String, baseUrl: String = "", page: Int = 1): LibSearchPage {
        val opens = BOOKMETA_OPEN.findAll(raw).toList()
        val hits = mutableListOf<LibSearchHit>()
        opens.forEachIndexed { i, open ->
            val from = open.range.first
            val to = if (i + 1 < opens.size) opens[i + 1].range.first else (from + 8000).coerceAtMost(raw.length)
            val block = raw.substring(from, to)
            val recno = Regex("(?i)bookrecno\\s*=\\s*[\"'](\\d+)[\"']").find(open.value)?.groupValues?.get(1).orEmpty()
            val title = textIn(block, TITLE_SPAN_RE)
                ?: textIn(block, TITLE_LINK_RE)
                ?: textIn(block, TITLE_ID_RE)
                ?: return@forEachIndexed
            if (title.isBlank()) return@forEachIndexed
            hits += LibSearchHit(
                title = title.take(160),
                author = textIn(block, AUTHOR_RE).orEmpty(),
                publisher = textIn(block, PUBLISHER_RE).orEmpty(),
                callNo = textIn(block, CALLNO_RE).orEmpty(),
                bookRecno = recno,
                pubYear = Regex("出版日期\\s*[:：]\\s*([0-9]{4}[^<\\s]{0,8})").find(block)?.groupValues?.get(1)?.trim().orEmpty(),
                mediaType = Regex("文献类型\\s*[:：]\\s*(?:<[^>]*>\\s*)*([^,，<\\s]{1,8})").find(block)?.groupValues?.get(1)?.trim().orEmpty(),
                note = textIn(block, ORDERING_RE).orEmpty(),
                detailUrl = if (recno.isNotBlank()) "$baseUrl/opac/book/$recno" else null,
            )
        }
        val totalCount = Regex("numFound\\s*=\\s*(\\d+)").find(raw)?.groupValues?.get(1)?.toIntOrNull() ?: hits.size
        val totalPages = Regex("共\\s*(\\d+)\\s*页").find(raw)?.groupValues?.get(1)?.toIntOrNull()
            ?: ((totalCount + 19) / 20).coerceAtLeast(1)
        return LibSearchPage(hits = hits, page = page, totalCount = totalCount, totalPages = totalPages.coerceAtLeast(1), cardsSeen = opens.size)
    }

    fun parseBookDetail(
        raw: String,
        bookRecno: String = "",
        copies: List<LibCopy> = emptyList(),
        webUrl: String = "",
    ): LibBookDetail {
        var best: List<Pair<String, String>> = emptyList()
        for (table in tables(raw)) {
            val rows = table.mapNotNull { row ->
                if (row.cells.size < 2) return@mapNotNull null
                val rawLabel = row.cells[0].text.trim()
                if (!rawLabel.endsWith(":") && !rawLabel.endsWith("：")) return@mapNotNull null
                val label = rawLabel.trimEnd(':', '：').trim()
                val value = row.cells[1].text.trim()
                if (label.isBlank() || label.length > 16 || value.isBlank()) null else label to value
            }
            if (rows.size > best.size) best = rows
        }
        val byLabel = LinkedHashMap<String, MutableList<String>>()
        best.forEach { (l, v) -> byLabel.getOrPut(l) { mutableListOf() } += v }
        fun first(vararg labels: String): String =
            labels.firstNotNullOfOrNull { byLabel[it]?.firstOrNull()?.takeIf { s -> s.isNotBlank() } }.orEmpty()

        val titleRow = first("题名/责任者", "题名", "正题名")
        val title = Regex("(?is)<h2[^>]*>(.*?)</h2>").find(raw)?.groupValues?.getOrNull(1)?.let(::stripTags)
            ?.takeIf { it.isNotBlank() } ?: titleRow.substringBefore(" / ").trim()
        val isbnRow = first("ISBN", "ISBN/ISSN")
        val pubRow = first("出版发行", "出版发行项", "出版", "出版社")
        val classRow = first("中图分类法", "分类号", "索书号")

        val consumed = setOf(
            "题名/责任者", "题名", "正题名", "ISBN", "ISBN/ISSN", "语种", "载体形态", "丛编项",
            "出版发行", "出版发行项", "出版", "出版社", "主题词", "中图分类法", "分类号", "索书号",
            "主要责任者", "豆瓣内容简介", "内容简介", "摘要", "标签", "价格", "版次",
        )
        return LibBookDetail(
            bookRecno = bookRecno,
            title = title,
            author = titleRow.substringAfter(" / ", "").trim().ifBlank { first("主要责任者") },
            isbn = Regex("97[89][-\\d]{9,17}|\\d{10}").find(isbnRow)?.value.orEmpty(),
            price = Regex("价格\\s*[:：]\\s*([^\\s<]{1,24})").find(isbnRow)?.groupValues?.get(1).orEmpty(),
            publisher = pubRow.substringAfter(':', pubRow).substringAfter('：').trim().substringBefore(',').substringBefore('，').trim(),
            pubYear = Regex("(19|20)\\d{2}").findAll(pubRow).lastOrNull()?.value.orEmpty(),
            callNo = classRow.split(Regex("\\s+")).firstOrNull { it.isNotBlank() }.orEmpty(),
            subjects = byLabel["主题词"].orEmpty(),
            classNo = classRow.split(Regex("\\s+")).firstOrNull().orEmpty(),
            carrier = first("载体形态"),
            series = first("丛编项"),
            summary = first("豆瓣内容简介", "内容简介", "摘要"),
            copies = copies,
            extra = best.filter { (l, v) -> v.isNotBlank() && l !in consumed && !l.startsWith("豆瓣") }
                .map { LibField(it.first, it.second) },
            webUrl = webUrl,
        )
    }

    fun parseHolding(raw: String, bookRecno: String = ""): List<LibCopy> {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return emptyList()
        val list = root["holdingList"] as? JsonArray ?: return emptyList()
        val states = root["holdStateMap"] as? JsonObject
        val locals = root["localMap"] as? JsonObject
        val libs = root["libcodeMap"] as? JsonObject

        fun mapName(map: JsonObject?, code: String): String =
            (map?.get(code) as? JsonPrimitive)?.contentOrNull.orEmpty()

        fun stateName(code: String): String {
            if (code.isBlank()) return ""
            val obj = states?.get(code) as? JsonObject ?: return ""
            return (obj["stateName"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        }

        return list.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            if (bookRecno.isNotBlank()) {
                o.textOf("bookrecno")?.let { if (it != bookRecno) return@mapNotNull null }
            }
            val code = o.textOf("state").orEmpty()
            val state = stateName(code).ifBlank { code.takeIf { it.isNotBlank() }?.let { "状态 $it" }.orEmpty() }
            LibCopy(
                local = mapName(locals, o.textOf("curlocal").orEmpty()).ifBlank { o.textOf("curlocal").orEmpty() },
                lib = mapName(libs, o.textOf("curlib").orEmpty()).ifBlank { o.textOf("curlib").orEmpty() },
                callNo = o.textOf("callno").orEmpty(),
                barcode = o.textOf("barcode").orEmpty(),
                state = state,
                available = state.contains("在馆") || state.contains("可借"),
                loanCount = o.textOf("totalLoanNum")?.toIntOrNull(),
                renewCount = o.textOf("totalRenewNum")?.toIntOrNull(),
                inDate = o.textOf("regdate", "indate").orEmpty(),
            )
        }
    }

    fun parseCategoryTree(xml: String): List<LibCategory> =
        Regex("(?is)<record>(.*?)</record>").findAll(xml).mapNotNull { m ->
            val body = m.groupValues[1]
            fun tag(name: String): String = Regex("(?is)<$name>(.*?)</$name>").find(body)
                ?.groupValues?.get(1)?.trim()?.removePrefix("<![CDATA[")?.removeSuffix("]]>")?.trim().orEmpty()
            val name = tag("name")
            if (name.isBlank()) null else LibCategory(tag("id"), name, tag("categoryDesc"), tag("childrenCount").toIntOrNull() ?: 0)
        }.distinctBy { it.id }.toList()

    /**
     * 解析学校图书馆 OPAC `/opac/hotsearch` 真实全校热搜词，过滤 URL/乱码等噪声词。
     */
    fun parseHotSearchKeywords(html: String, limit: Int = 12): List<String> {
        val out = linkedSetOf<String>()
        val re = Regex("""(?is)<a\b[^>]*href\s*=\s*["'][^"']*/opac/search\?q=[^"']*["'][^>]*>(.*?)</a>""")
        for (m in re.findAll(html)) {
            val raw = stripTags(m.groupValues[1]).trim()
            val clean = raw.replace(Regex("""\(\s*\d+\s*\)$"""), "").trim()
            if (clean.length !in 2..16) continue
            if (clean.contains("http", ignoreCase = true) ||
                clean.contains("www.", ignoreCase = true) ||
                clean.contains(".com", ignoreCase = true) ||
                clean.contains(".cn", ignoreCase = true)
            ) {
                continue
            }
            out += clean
            if (out.size >= limit) break
        }
        return out.toList()
    }

    fun internalPaths(raw: String): List<String> {
        val out = linkedSetOf<String>()
        fun add(p: String) {
            val clean = p.substringBefore('#').take(160)
            if (!isStaticAsset(clean)) out += clean
        }
        Regex("(?is)(?:href|action|src)\\s*=\\s*[\"']([^\"']+)[\"']").findAll(raw).forEach { m ->
            val p = m.groupValues[1]
            val idx = p.indexOf("/opac/")
            when {
                idx >= 0 -> add(p.substring(idx))
                p.startsWith("opac/") -> add("/$p")
            }
        }
        Regex("""["'](/opac/[A-Za-z0-9_/.\-?=&]{2,140})["']""").findAll(raw).forEach { m ->
            add(m.groupValues[1])
        }
        return out.toList()
    }

    fun looksLikeEmptyResult(raw: String): Boolean =
        EMPTY_RESULT_WORDS.any { raw.contains(it) }

    fun inspect(raw: String, baseUrl: String = ""): String {
        val sb = StringBuilder()
        val allTables = tables(raw)
        val jsonLike = looksLikeJson(raw)
        sb.append("响应 ${raw.length} 字符；JSON=$jsonLike；表格 ${allTables.size} 张；空结果提示=${looksLikeEmptyResult(raw)}")
        allTables.take(5).forEachIndexed { i, t ->
            val header = t.maxByOrNull { headerScore(it) }?.takeIf { headerScore(it) >= 2 }
            val h = header?.cells?.map { it.text }?.filter { it.isNotBlank() }?.joinToString("|").orEmpty()
            sb.append("\n  表${i + 1}：${t.size} 行" + if (h.isNotEmpty()) "，表头[$h]" else "，无表头")
        }
        val jsonCount = if (jsonLike) parseJsonLoans(raw).size else -1
        var headerCount = 0
        for (t in allTables) {
            val n = parseByHeader(t, baseUrl).size
            if (n > 0) {
                headerCount = n
                break
            }
        }
        val linkCount = parseLoansByBookLinks(raw, baseUrl).size
        val posCount = parseLoansPositional(raw, baseUrl).size
        val picked = parseLoans(raw, baseUrl)
        sb.append("\n策略命中：JSON=$jsonCount 表头=$headerCount 书目链接=$linkCount 位置=$posCount -> 采用 ${picked.size} 条")
        picked.take(3).forEach {
            sb.append("\n  · ${it.title} | 借 ${it.loanText.ifBlank { "?" }} | 还 ${it.dueText.ifBlank { "?" }}")
        }
        return sb.toString().take(1200)
    }

    fun looksSignedIn(raw: String): Boolean =
        raw.isNotBlank() && SIGNED_IN_WORDS.any { raw.lowercase().contains(it) }

    fun looksLikeReaderLogin(raw: String): Boolean {
        if (raw.isBlank() || looksSignedIn(raw)) return false
        if (!PASSWORD_FIELD_RE.containsMatchIn(raw)) return false
        val lower = raw.lowercase()
        return READER_LOGIN_WORDS.any { lower.contains(it) }
    }

    fun looksLikeCasLogin(url: String, raw: String = ""): Boolean =
        url.contains("lyuapServer/login") || raw.contains("lyuapServer/login")

    fun casServiceFromLocation(location: String?): String? = casServiceFromCasLocation(location)

    fun isInternalRedirect(location: String?): Boolean {
        val loc = location?.trim().orEmpty()
        return loc.isNotEmpty() && !looksLikeCasLoginUrl(loc) && loc.contains("/opac/", ignoreCase = true)
    }

    fun parseRenewResult(raw: String, httpCode: Int = 200): LibRenewResult {
        val text = stripTags(raw)
        if (text.isEmpty() || httpCode !in 200..299) {
            return LibRenewResult(
                null,
                if (httpCode !in 200..299) "续借接口返回 HTTP $httpCode，结果未知" else "未收到可识别的续借结果",
            )
        }
        if (RENEW_FAIL_WORDS.any { text.contains(it) }) {
            return LibRenewResult(false, text.take(160))
        }
        if (RENEW_OK_WORDS.any { text.contains(it) }) {
            val newDue = datesIn(text).lastOrNull()?.second
            return LibRenewResult(true, if (newDue != null) "续借成功，新应还日期：$newDue" else "续借成功")
        }
        return LibRenewResult(null, "未识别续借结果")
    }

    fun normalizeDate(raw: String?): String? {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty()) return null
        Regex("\\b(20\\d{2})(\\d{2})(\\d{2})\\b").find(t)?.let { m ->
            return formatDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
        Regex("(20\\d{2})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})").find(t)?.let { m ->
            return formatDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
        return null
    }

    private fun formatDate(y: Int, m: Int, d: Int): String? =
        if (m in 1..12 && d in 1..31) String.format(Locale.US, "%04d-%02d-%02d", y, m, d) else null

    fun datesIn(text: String): List<Pair<String, String>> =
        Regex("(20\\d{2}\\s*[-/.年]\\s*\\d{1,2}\\s*[-/.月]\\s*\\d{1,2})").findAll(text)
            .mapNotNull { m -> normalizeDate(m.value)?.let { it to m.value.trim() } }
            .toList()

    fun stripTags(html: String): String = html
        .replace(Regex("(?is)<script.*?</script>"), " ")
        .replace(Regex("(?is)<style.*?</style>"), " ")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("[\\s\\u00a0]+"), " ").trim()

    private data class Cell(val text: String, val html: String)
    private data class Row(val cells: List<Cell>) {
        val text: String get() = cells.joinToString(" ") { it.text }
        val html: String get() = cells.joinToString(" ") { it.html }
        fun cellAt(index: Int): String = cells.getOrNull(index)?.text?.trim().orEmpty()
    }

    private fun tables(html: String): List<List<Row>> {
        val out = mutableListOf<List<Row>>()
        val re = Regex("(?i)</?table\\b[^>]*>")
        var depth = 0
        var start = -1
        for (m in re.findAll(html)) {
            if (m.value.startsWith("</")) {
                if (depth > 0) {
                    depth--
                    if (depth == 0 && start >= 0) {
                        out += rowsOf(html.substring(start, m.range.first))
                        start = -1
                    }
                }
            } else if (!m.value.trimEnd().endsWith("/>")) {
                if (depth == 0) start = m.range.last + 1
                depth++
            }
        }
        if (depth > 0 && start in 0 until html.length) out += rowsOf(html.substring(start))
        return out
    }

    private fun rowsOf(html: String): List<Row> {
        val re = Regex("(?i)</?tr\\b[^>]*>")
        val out = mutableListOf<Row>()
        var depth = 0
        var start = -1
        for (m in re.findAll(html)) {
            if (m.value.startsWith("</")) {
                if (depth == 0) continue
                depth--
                if (depth == 0 && start >= 0) {
                    out += rowOf(html.substring(start, m.range.first))
                    start = -1
                }
            } else {
                if (depth == 0) start = m.range.last + 1
                depth++
            }
        }
        if (depth > 0 && start in 0 until html.length) out += rowOf(html.substring(start))
        return out
    }

    private fun rowOf(rowHtml: String): Row {
        val cells = mutableListOf<Cell>()
        val re = Regex("(?is)</?t[dh]\\b[^>]*>")
        var depth = 0
        var start = -1
        var attrs = ""
        for (m in re.findAll(rowHtml)) {
            if (m.value.startsWith("</")) {
                if (depth == 0) continue
                depth--
                if (depth == 0 && start >= 0) {
                    addCell(cells, rowHtml.substring(start, m.range.first), attrs)
                    start = -1
                }
            } else if (!m.value.trimEnd().endsWith("/>")) {
                if (depth == 0) {
                    start = m.range.last + 1
                    attrs = m.value
                }
                depth++
            }
        }
        if (depth > 0 && start in 0 until rowHtml.length) {
            val parts = Regex("(?i)<t[dh]\\b[^>]*>").split(rowHtml.substring(start))
            parts.forEachIndexed { idx, part ->
                val inner = part.replace(Regex("(?is)</t[dh]\\s*>"), "")
                val isTrailingBlank = idx == parts.lastIndex && inner.isBlank() && parts.size == 1
                if (!isTrailingBlank) addCell(cells, inner, "")
            }
        }
        return Row(cells)
    }

    private fun addCell(into: MutableList<Cell>, innerHtml: String, openTag: String) {
        into += Cell(stripTags(innerHtml), innerHtml.trim())
        val span = Regex("(?i)colspan\\s*=\\s*[\"']?\\s*(\\d+)").find(openTag)
            ?.groupValues?.get(1)?.toIntOrNull() ?: 1
        repeat((span - 1).coerceIn(0, 8)) { into += Cell("", "") }
    }

    private fun headerScore(row: Row): Int = row.cells.count { cell ->
        val t = cell.text
        t.isNotBlank() && (TITLE_KEYS + AUTHOR_KEYS + BARCODE_KEYS + LOAN_DATE_KEYS + DUE_DATE_KEYS + LOCATION_KEYS + SEARCH_HOLDING_KEYS)
            .any { t.contains(it, ignoreCase = true) }
    }

    private fun headerIndex(header: List<String>, keys: Array<String>): Int =
        header.indexOfFirst { cell -> cell.isNotBlank() && keys.any { cell.contains(it, ignoreCase = true) } }

    private fun renewUrlIn(row: Row, baseUrl: String): String? {
        Regex("(?is)<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>").findAll(row.html).forEach { m ->
            val href = m.groupValues[1].trim()
            val text = stripTags(m.groupValues[2])
            if (href.isNotBlank() && !href.startsWith("javascript:", true) && !href.startsWith("#") &&
                (text.contains("续借") || href.contains("renew", true))
            ) {
                // 只记录与图书馆同源的续借动作；站外链接不进入模型，更不会作为写请求目标。
                val resolved = RequestOriginPolicy.resolveRedirect(baseUrl.trimEnd('/') + "/", href)
                if (resolved.canFollowSameOrigin) return resolved.nextUrl
            }
        }
        return null
    }

    private fun renewArgIn(row: Row): String? =
        Regex("(?is)(?:renew|xujie|xj)\\w*\\s*\\(\\s*[\"']?([^\"')\\s,]{1,60})[\"']?\\s*[,)]")
            .find(row.html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }

    private fun isStaticAsset(path: String): Boolean {
        val p = path.substringBefore('?').lowercase()
        return p.contains("/media/") || listOf(".png", ".jpg", ".gif", ".css", ".js", ".ico", ".svg").any { p.endsWith(it) }
    }

    private fun textIn(block: String, re: Regex): String? =
        re.find(block)?.groupValues?.getOrNull(1)?.let { stripTags(it).takeIf { s -> s.isNotBlank() } }

    private val BOOK_LINK_RE = Regex("(?is)<a\\b[^>]*href\\s*=\\s*[\"']([^\"']*(?:/opac/book/|bookinfo|bookdetail|BookInfo|/book/|bib)[^\"']*)[\"'][^>]*>(.*?)</a>")
    private val NOISE_WORDS = listOf(
        "信息公告", "新书通报", "图书荐购", "读者荐购", "预约到馆", "图书催还",
        "书目浏览", "中图分类", "科图分类", "所有标签", "图书专题", "网上办证",
        "高级检索", "我的图书馆", "前方一致", "模糊检索", "精确检索", "任意词",
        "读者权限", "缴（交）费", "我的书架", "图书推荐", "个人资料", "借阅查询",
    )
    private val EMPTY_RESULT_WORDS = listOf(
        "找不到符合的记录", "没有符合条件的记录", "没有任何记录",
        "找不到需要进行续借的书目列表", "无借阅记录", "暂无借阅",
    )
    private val BOOKMETA_OPEN = Regex("(?is)<div[^>]*class\\s*=\\s*[\"'][^\"']*\\bbookmeta\\b[^\"']*[\"'][^>]*>")
    private val TITLE_SPAN_RE = Regex("(?is)<span[^>]*class\\s*=\\s*[\"'][^\"']*bookmetaTitle[^\"']*[\"'][^>]*>\\s*<a[^>]*>(.*?)</a>")
    private val TITLE_LINK_RE = Regex("(?is)<a[^>]*class\\s*=\\s*[\"'][^\"']*title-link[^\"']*[\"'][^>]*>(.*?)</a>")
    private val TITLE_ID_RE = Regex("(?is)<a[^>]*id\\s*=\\s*[\"']title_\\d+[\"'][^>]*>(.*?)</a>")
    private val AUTHOR_RE = Regex("(?is)著者\\s*[:：]\\s*(?:<a[^>]*>)?\\s*([^<]{1,80})")
    private val PUBLISHER_RE = Regex("(?is)出版社\\s*[:：]\\s*(?:<a[^>]*>)?\\s*([^<]{1,80})")
    private val CALLNO_RE = Regex("(?is)<span[^>]*class\\s*=\\s*[\"'][^\"']*callnosSpan[^\"']*[\"'][^>]*>(.*?)</span>")
    private val ORDERING_RE = Regex("(?is)<span[^>]*class\\s*=\\s*[\"'][^\"']*biblios_ordering[^\"']*[\"'][^>]*>(.*?)</span>")
    private val SIGNED_IN_WORDS = listOf("欢迎您", "退出系统", "退出登录", "注销", "退出")
    private val READER_LOGIN_WORDS = listOf("读者登录", "读者证号", "读者证条码", "dologin", "readerlogin")
    private val PASSWORD_FIELD_RE = Regex("(?is)<input\\b[^>]*type\\s*=\\s*[\"']?\\s*password")
    // “续借次数：2”也可能出现在成功回执里，不能单凭字段名判失败；只用明确的失败/超额表述。
    private val RENEW_FAIL_WORDS = listOf("不能续借", "不可续借", "无法续借", "续借失败", "已超期", "超期", "逾期", "被预约", "超过", "续借次数不足", "续借次数已用完", "失败")
    private val RENEW_OK_WORDS = listOf("续借成功", "已续借", "操作成功", "成功")
}
