package com.japt.pocket.v2.data.notice

object NoticeParser {

    private val DOT_ALL_CI = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    private val COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private val SCRIPT_STYLE = Regex("""<(script|style)\b[^>]*>.*?</\1\s*>""", DOT_ALL_CI)
    private val TAG = Regex("""<[^>]*>""", RegexOption.DOT_MATCHES_ALL)
    private val BR = Regex("""<br\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val BLOCK_END = Regex("""</(?:p|div|h[1-6]|li|tr|td|ul|ol|blockquote|section)\s*>""", RegexOption.IGNORE_CASE)
    private val WHITESPACE = Regex("""\s+""")
    private val LINE_ITEM = Regex("""<li\b[^>]*\bid\s*=\s*["']line_[A-Za-z0-9_]*["'][^>]*>(.*?)</li>""", DOT_ALL_CI)
    private val ANCHOR = Regex("""<a\b([^>]*?)href\s*=\s*["']([^"']*)["']([^>]*)>(.*?)</a>""", DOT_ALL_CI)
    private val ARTICLE_HREF = Regex("""(?:\.\./)*info/(\d+)/(\d+)\.htm""", RegexOption.IGNORE_CASE)
    private val TX_DATE = Regex("""<div\b[^>]*class\s*=\s*["'][^"']*tx-date[^"']*["'][^>]*>\s*<span[^>]*>([^<]*)</span>\s*<b[^>]*>([^<]*)</b>""", DOT_ALL_CI)
    private val BOX_DATE = Regex("""<div\b[^>]*class\s*=\s*["'][^"']*\bdate\b[^"']*["'][^>]*>\s*<b[^>]*>\s*(\d{1,2})\s*</b>\s*<span[^>]*>\s*(\d{4})[.\-/](\d{1,2})\s*</span>""", DOT_ALL_CI)
    private val MD_Y_DATE = Regex("""\b(\d{1,2})-(\d{1,2})\s+(20\d{2})\b""")
    private val DATE_ISO = Regex("""\d{4}[-./]\d{1,2}[-./]\d{1,2}""")
    private val DATE_CN = Regex("""\d{4}\s*年\s*\d{1,2}\s*月\s*\d{1,2}\s*日""")
    private val ISO_DATE = Regex("""(\d{4})[-./](\d{1,2})[-./](\d{1,2})""")
    private val CN_DATE = Regex("""(\d{4})\s*年\s*(\d{1,2})\s*月\s*(\d{1,2})\s*日""")
    private val DATE_LABELLED = Regex("""(?:时间|发布日期|发布时期|日期)\s*[:：]\s*(\d{4}[-./]\d{1,2}[-./]\d{1,2})""")
    private val ORIGIN = Regex("""来源\s*[:：]\s*([^|】<\r\n]+)""")
    private val TITLE_TAG = Regex("""<title[^>]*>(.*?)</title>""", DOT_ALL_CI)
    private val H1 = Regex("""<h1\b[^>]*>(.*?)</h1>""", DOT_ALL_CI)
    private val H3 = Regex("""<h3\b[^>]*>(.*?)</h3>""", DOT_ALL_CI)
    private val H2 = Regex("""<h2\b[^>]*>(.*?)</h2>""", DOT_ALL_CI)
    private val SUMMARY = Regex("""<p\b[^>]*>(.*?)</p>""", DOT_ALL_CI)
    private val LEADING_DATE = Regex("""^\s*(?:\d{4}\s*[-/.年]\s*\d{1,2}\s*[-/.月]\s*\d{1,2}\s*日?|\d{1,2}-\d{1,2}\s+20\d{2}|\d{1,2}\s+20\d{2}\.\d{1,2}|\d{2}-\d{2})\s*""")
    private val ORIGIN_PREFIX = Regex("""^[a-zA-Z][a-zA-Z0-9+.\-]*://[^/]+""")
    private val TABLE = Regex("""<table\b[^>]*>.*?</table\s*>""", DOT_ALL_CI)
    private val TR = Regex("""<tr\b[^>]*>(.*?)</tr\s*>""", DOT_ALL_CI)
    private val CELL = Regex("""<t[hd]\b[^>]*>(.*?)</t[hd]\s*>""", DOT_ALL_CI)
    private val IMG = Regex("""<img\b[^>]*/?>""", RegexOption.IGNORE_CASE)
    private val ATTACHMENT_HREF = Regex(
        """(?:\.(?:pdf|docx?|xlsx?|pptx?|zip|rar|7z|txt|csv)(?:\?|#|$)|/system/_content/download\.jsp|DownloadAttachUrl)""",
        RegexOption.IGNORE_CASE,
    )
    private val SITE_SUFFIX = Regex("""[-—_|]\s*(?:吉安职业技术学院|吉职院|教务处|学工处|学生工作处|招生就业|就业信息网)[^-—_|]*$""")
    private val GENERIC_SITE_TITLES = setOf(
        "吉安职业技术学院", "通知公告", "教务处", "学工处", "学生工作处", "吉职要闻", "就业信息网", "首页",
    )
    private val BLANK_LINE = Regex("""\n[ \t\u00A0\u3000]*\n""")
    private val NUMERIC_ENTITY = Regex("""&#(x?[0-9A-Fa-f]+);""")
    private val NAMED_ENTITIES = listOf(
        "&nbsp;" to " ", "&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"",
        "&ldquo;" to "\u201C", "&rdquo;" to "\u201D", "&hellip;" to "\u2026", "&mdash;" to "\u2014",
    )

    // 博达（vsbclub）CMS 全系文章区与正文容器标识
    private val FORM_NEWSCONTENT = Regex("""<form\b[^>]*\bname\s*=\s*["']_newscontent_fromname["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val EDITABLE_ARTICLE_START = Regex("""<!--\s*#begineditable\b[^>]*tagname\s*=\s*["']文章内容["'][^>]*-->""", RegexOption.IGNORE_CASE)
    private val EDITABLE_END = Regex("""<!--\s*#endeditable\s*-->""", RegexOption.IGNORE_CASE)
    private val VSB_CONTENT_ID = Regex("""\bid\s*=\s*["']vsb_content(?:_[A-Za-z0-9]+)?["']""", RegexOption.IGNORE_CASE)
    private val V_NEWS_CONTENT_CLASS = Regex("""\bclass\s*=\s*["'][^"']*\bv_news_content\b[^"']*["']""", RegexOption.IGNORE_CASE)
    private val SEMANTIC_BODY_CLASS = Regex(
        """\bclass\s*=\s*["'][^"']*\b(?:art[-_]?body|con_con|news[-_]?con(?:tent)?|article[-_]?con(?:tent)?|detail[-_]?con(?:tent)?|show[-_]?con(?:tent)?|content[-_]?txt|wz[-_]?con(?:tent)?|txt[-_]?con(?:tent)?)\b[^"']*["']""",
        RegexOption.IGNORE_CASE,
    )
    private val ARTICLE_TAG = Regex("""<article\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val VSB_PDF_CALL = Regex("""showVsbpdfIframe\s*\(\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val PDF_IFRAME = Regex("""<iframe\b[^>]*\bsrc\s*=\s*["']([^"']*(?:\.pdf|pdfjs)[^"']*)["']""", RegexOption.IGNORE_CASE)
    private val HEADING_TITLE_DIV = Regex(
        """<(?:div|p)\b[^>]*\bclass\s*=\s*["'][^"']*\b(?:art[-_]?tit(?:le)?|news[-_]?tit(?:le)?|article[-_]?tit(?:le)?|detail[-_]?tit(?:le)?|con[-_]?tit(?:le)?|bt)\b[^"']*["'][^>]*>(.*?)</(?:div|p)>""",
        DOT_ALL_CI,
    )
    private val DECORATIVE_IMG = Regex("""(?:cont-tit-|spacer\.gif|/images/icon)""", RegexOption.IGNORE_CASE)
    private val SHELL_LOGIN_FORM = Regex("""<input\b[^>]*\btype\s*=\s*["']?password\b""", RegexOption.IGNORE_CASE)
    private val SHELL_TITLE_ERROR = Regex(
        """^(?:(?:error|错误|提示)\s*[-—_:：]?\s*)?(?:(?:400|401|403|404|405|408|410|500|502|503|504)(?:\b|$|\s|错误|页面)|not\s*found|forbidden|access\s+denied|internal\s+server\s+error|bad\s+gateway|service\s+unavailable|gateway\s+timeout|页面不存在|页面未找到|找不到页面|访问出错|出错了|发生错误|系统繁忙|系统异常|服务器错误|访问被拒绝|无权访问|非法访问|请求错误)""",
        RegexOption.IGNORE_CASE,
    )
    private val SHELL_TITLE_LOGIN = Regex(
        """(?:统一身份认证|统一认证|用户登录|账号登录|登录平台|登录系统|系统登录|身份认证登录|cas\s*登录|login|sign\s*in|^登录)""",
        RegexOption.IGNORE_CASE,
    )
    private val SHELL_NOTICE_WORDS = Regex("""通知|公告|公示|关于|安排|活动|评选|名单|报告|讲座|比赛|竞赛|方案|办法|细则|指南|提示|提醒|计划""")
    private val SHELL_TEXT = Regex(
        """请先登录|请登录后|请登录访问|登录已失效|会话已失效|您尚未登录|用户未登录|用户名或密码错误|访问的页面不存在|您访问的页面不存在|页面不存在|找不到该页面|页面未找到|系统繁忙|系统异常，请稍后|服务器开小差|404\s*(?:错误|Not\s*Found)|403\s*Forbidden|500\s*Internal""",
        RegexOption.IGNORE_CASE,
    )
    private val BODY_TAG = Regex("""<body\b[^>]*>(.*?)</body\s*>""", DOT_ALL_CI)
    private val CHROME_TAGS = Regex("""<(nav|header|footer|aside|noscript)\b[^>]*>.*?</\1\s*>""", DOT_ALL_CI)
    private val PARAGRAPH = Regex("""<p\b[^>]*>(.*?)</p\s*>""", DOT_ALL_CI)

    private const val NUL = "\u0000"
    private const val SOH = "\u0001"
    private val SLOT_SPLIT = Regex("""\u0000(\d+)\u0001""")

    fun parseList(html: String, pageUrl: String, channel: NoticeChannel): NoticePage {
        if (detectShellPage(html) != null) return NoticePage()
        val cleaned = clean(html)
        val rows = LINE_ITEM.findAll(cleaned).mapNotNull { rowOf(it.value) }.toList()
            .ifEmpty { Regex("""<li\b[^>]*>(.*?)</li>""", DOT_ALL_CI).findAll(cleaned).mapNotNull { rowOf(it.value) }.toList() }
            .ifEmpty {
                ANCHOR.findAll(cleaned).mapNotNull { a ->
                    val href = a.groupValues[2]
                    if (!ARTICLE_HREF.containsMatchIn(href)) return@mapNotNull null
                    RawRow(
                        href = href,
                        text = normalizeSpace(stripTags(a.groupValues[4])),
                        titleAttr = normalizeSpace(decodeEntities(attrOf(a.groupValues[1] + " " + a.groupValues[3], "title"))),
                        html = cleaned.substring(a.range.first, minOf(cleaned.length, a.range.last + 500)),
                    )
                }.toList()
            }

        val items = rows.mapNotNull { r ->
            val url = resolveUrl(pageUrl, r.href)
            val fromH3 = H3.find(r.html)?.groupValues?.get(1)?.let { normalizeSpace(stripTags(decodeEntities(it))) }.orEmpty()
            val fromText = normalizeSpace(stripTags(decodeEntities(r.text))).replaceFirst(LEADING_DATE, "").trim()
            val title = r.titleAttr.ifBlank { fromH3.ifBlank { fromText } }.trim()
            if (title.isBlank()) return@mapNotNull null
            val rawDate = dateTextOf(r.html)
            NoticeItem(
                id = itemIdOf(url) ?: url,
                title = title,
                url = url,
                channelId = channel.id,
                channelName = channel.name,
                source = channel.source,
                date = normDate(rawDate),
                summary = SUMMARY.find(r.html)?.groupValues?.get(1)
                    ?.let { normalizeSpace(stripTags(decodeEntities(it))) }.orEmpty(),
            )
        }.distinctBy { it.id }

        val marked = items.toMutableList()
        for (i in marked.indices) {
            if (marked[i].date.isBlank()) break
            val later = marked.drop(i + 1).maxOfOrNull { it.dateKey } ?: break
            if (later <= marked[i].dateKey) break
            marked[i] = marked[i].copy(pinned = true)
        }

        return NoticePage(items = marked, nextUrl = nextPageUrl(cleaned, pageUrl))
    }

    fun parseDetail(html: String, url: String): NoticeDetail {
        // 0. 登录页/错误页/空白壳必须先于任何正文提取被拒绝，绝不能让页眉页脚或提示文字冒充正文。
        val shell = detectShellPage(html)
        if (shell != null) {
            return NoticeDetail(
                url = url,
                blocks = emptyList(),
                diagnostic = "bytes=${html.length} | rejected=$shell",
                rejectedReason = shell,
            )
        }
        // 1. 先在原始 HTML（去注释/脚本前）圈定文章内容区，彻底隔离全站页眉/侧边栏/页脚推荐新闻
        val rawScope = extractArticleScope(html)
        val hasExplicitScope = rawScope != null
        val pdfUrls = extractEmbeddedPdfUrls(rawScope ?: html, url)

        val cleanedWhole = clean(html)
        val cleanedScope = rawScope?.let(::clean) ?: cleanedWhole

        // 2. 多级定位博达 CMS 正文容器：vsb_content* -> v_news_content -> 语义正文 class -> <article>
        val bodyHit = findBodyContainer(cleanedScope)
            ?: if (hasExplicitScope) findBodyContainer(cleanedWhole) else null

        // 无 CMS 正文容器时才尝试“通用正文”回退；回退必须带真正的段落证据，纯导航/空壳不提取。
        val genericSource = if (bodyHit == null && !hasExplicitScope) extractGenericArticleBody(cleanedWhole) else null
        val bodySource = bodyHit?.source ?: if (hasExplicitScope) cleanedScope else genericSource.orEmpty()
        val body = bodyHit?.innerHtml ?: genericSource.orEmpty()
        val head = when {
            bodyHit != null -> {
                val start = if (bodyHit.source === cleanedScope && hasExplicitScope) {
                    0
                } else {
                    maxOf(0, bodyHit.openTagStart - 1600)
                }
                bodySource.substring(start, bodyHit.openTagStart)
            }
            hasExplicitScope -> cleanedScope
            genericSource != null -> genericSource
            else -> ""
        }

        // 3. 正文切块 + 提取表单尾部附件（download.jsp 等）与内嵌 PDF 链接
        val blocks = blocksOf(body, url).toMutableList()
        val seenLinkUrls = blocks.filterIsInstance<NoticeBlock.Link>().map { it.url }.toMutableSet()

        if (hasExplicitScope) {
            val tailHtml = if (bodyHit != null && bodyHit.source === cleanedScope && bodyHit.closeTagEnd < cleanedScope.length) {
                cleanedScope.substring(bodyHit.closeTagEnd)
            } else if (body.isBlank()) {
                cleanedScope
            } else {
                ""
            }
            if (tailHtml.isNotBlank()) {
                extractExtraAttachments(tailHtml, url, seenLinkUrls).forEach { blocks += it }
            }
        }
        pdfUrls.forEach { pdfUrl ->
            if (seenLinkUrls.add(pdfUrl)) {
                blocks += NoticeBlock.Link(
                    text = "查看 / 下载公告 PDF 文件",
                    url = pdfUrl,
                    attachment = true,
                )
            }
        }

        val title = articleTitle(head = head, whole = cleanedWhole, hasExplicitScope = hasExplicitScope)
        val headText = normalizeSpace(decodeEntities(stripTags(head.replace(BLOCK_END, " | ").replace(BR, " | "))))
        val date = normDate(DATE_LABELLED.find(headText)?.groupValues?.getOrNull(1) ?: DATE_ISO.find(headText)?.value.orEmpty())
        val origin = ORIGIN.find(headText)?.groupValues?.getOrNull(1)?.trim()?.trim('【', '】', ' ').orEmpty()
        // 只有标题（以及日期/来源等版式元信息）的 article/容器不是正文：h1 被切块后会变成唯一 Paragraph，不能据此判为有效内容。
        val substantiveBody = hasSubstantiveBody(blocks, title)
        val acceptedBlocks = if (substantiveBody) blocks else emptyList()
        val diag = buildDetailDiagnostic(
            html = html,
            hasScope = hasExplicitScope,
            bodyContainer = bodyHit?.matchedBy ?: (if (genericSource != null) "generic_fallback" else "none"),
            blockCount = acceptedBlocks.size,
        )
        val rejected = if (!substantiveBody) "正文为空" else ""

        return NoticeDetail(
            url = url,
            title = title,
            date = date,
            origin = origin,
            blocks = acceptedBlocks,
            diagnostic = diag,
            rejectedReason = rejected,
        )
    }

    /**
     * 识别“不是公告内容”的响应：登录表单/登录标题、HTTP 错误页、空响应或只有系统提示的短页面。
     * 纯函数，供列表与详情共用。
     */
    internal fun detectShellPage(html: String): String? {
        if (html.isBlank()) return "空响应"
        if (SHELL_LOGIN_FORM.containsMatchIn(html)) return "登录页"
        val rawTitle = TITLE_TAG.find(html)?.groupValues?.get(1)
            ?.let { normalizeSpace(stripTags(decodeEntities(it))) }
            .orEmpty()
        val title = SITE_SUFFIX.replace(rawTitle, "").trim().ifBlank { rawTitle }
        if (title.isNotBlank()) {
            if (SHELL_TITLE_ERROR.containsMatchIn(title)) return "错误页"
            if (title.length <= 24 && !SHELL_NOTICE_WORDS.containsMatchIn(title) && SHELL_TITLE_LOGIN.containsMatchIn(title)) {
                return "登录页"
            }
        }
        val visible = normalizeSpace(decodeEntities(stripTags(clean(html))))
        if (visible.length < 10) return "空白页面"
        if (visible.length <= 800 && SHELL_TEXT.containsMatchIn(visible)) return "错误或登录提示页"
        return null
    }

    /**
     * 通用文章模板回退：去掉语义化页眉页脚后，必须存在足够的正文段落且正文占比合理。
     * 空壳、导航拼盘、只有标题的页面返回 null，由调用方明确报错而不是展示伪正文。
     */
    private fun extractGenericArticleBody(cleanedHtml: String): String? {
        val inner = BODY_TAG.find(cleanedHtml)?.groupValues?.get(1) ?: cleanedHtml
        val strippedChrome = CHROME_TAGS.replace(inner, " ")
        val paragraphTexts: List<String> = PARAGRAPH.findAll(strippedChrome)
            .map { match -> normalizeSpace(decodeEntities(stripTags(match.groupValues[1]))) }
            .filter { text -> text.length >= 20 }
            .toList()
        if (paragraphTexts.isEmpty()) return null
        val visible = normalizeSpace(decodeEntities(stripTags(strippedChrome)))
        if (visible.length < 80) return null
        var paragraphChars = 0
        for (text in paragraphTexts) paragraphChars += text.length
        if (paragraphChars * 4 < visible.length) return null
        return strippedChrome
    }

    private val META_ONLY_LINE = Regex(
        """^(?:发布(?:日期|时间|机构)|来源|作者|编辑|审核|摄影|供稿(?:单位)?|浏览次数|点击(?:次数|量)?|访问量|字体|字号|打印|关闭|分享到?)\s*[:：]""",
    )
    private val DATE_ONLY_LINE = Regex(
        """^\d{4}[-/.年]\d{1,2}(?:[-/.月]\d{1,2}日?)?(?:\s+\d{1,2}:\d{2}(?::\d{2})?)?$""",
    )

    /**
     * 判断切块后是否有“标题之外”的真实内容：
     * 图片/表格/链接等非段落块直接算内容；段落需排除与文章标题相同的文字、纯日期和“发布日期/来源/作者”等版式元信息。
     */
    private fun hasSubstantiveBody(blocks: List<NoticeBlock>, title: String): Boolean {
        if (blocks.isEmpty()) return false
        val titleKey = title.filter { it.isLetterOrDigit() }.lowercase()
        return blocks.any { block ->
            when (block) {
                is NoticeBlock.Paragraph -> {
                    val text = normalizeSpace(block.text)
                    when {
                        text.isEmpty() -> false
                        META_ONLY_LINE.containsMatchIn(text) -> false
                        DATE_ONLY_LINE.matches(text) -> false
                        else -> {
                            val key = text.filter { it.isLetterOrDigit() }.lowercase()
                            key.isNotEmpty() && (titleKey.isEmpty() || key != titleKey)
                        }
                    }
                }
                is NoticeBlock.Unsupported -> block.label.isNotBlank()
                else -> true
            }
        }
    }

    internal fun blocksOf(body: String, pageUrl: String): List<NoticeBlock> {
        if (body.isBlank()) return emptyList()
        val slots = mutableListOf<NoticeBlock>()
        var s = body
        fun slot(block: NoticeBlock): String {
            slots += block
            return " $NUL${slots.size - 1}$SOH "
        }
        s = replaceAll(s, TABLE) { m ->
            val rows = parseTableRows(m.value)
            if (rows.isEmpty()) "" else slot(NoticeBlock.Table(rows))
        }
        s = replaceAll(s, IMG) { m ->
            val rawSrc = attrOf(m.value, "orisrc")
                .ifBlank { attrOf(m.value, "data-src") }
                .ifBlank { attrOf(m.value, "src") }
            if (rawSrc.isBlank() || rawSrc.startsWith("data:", true) || DECORATIVE_IMG.containsMatchIn(rawSrc)) {
                ""
            } else {
                slot(NoticeBlock.Image(resolveUrl(pageUrl, rawSrc), normalizeSpace(attrOf(m.value, "alt"))))
            }
        }
        s = replaceAll(s, ANCHOR) { m ->
            val href = m.groupValues[2]
            val text = normalizeSpace(stripTags(decodeEntities(m.groupValues[4])))
            when {
                href.isBlank() || href.startsWith("javascript", true) -> text
                ATTACHMENT_HREF.containsMatchIn(href) -> " " + slot(NoticeBlock.Link(text.ifBlank { "附件下载" }, resolveUrl(pageUrl, href), true))
                href.startsWith("http", true) && !href.contains("japt.com.cn", true) -> " " + slot(NoticeBlock.Link(text.ifBlank { href }, resolveUrl(pageUrl, href), false))
                else -> text
            }
        }
        s = decodeEntities(stripTags(s.replace(BLOCK_END, "\n\n").replace(BR, "\n")))
        val blocks = mutableListOf<NoticeBlock>()
        fun flushText(seg: String) {
            BLANK_LINE.split(seg).forEach { para ->
                val text = para.split('\n').map(::normalizeSpace).filter { it.isNotBlank() }.joinToString("\n")
                if (text.isNotBlank()) blocks += NoticeBlock.Paragraph(text)
            }
        }
        var pos = 0
        for (m in SLOT_SPLIT.findAll(s)) {
            flushText(s.substring(pos, m.range.first))
            val idx = m.groupValues[1].toIntOrNull()
            if (idx != null && idx in slots.indices) blocks += slots[idx]
            pos = m.range.last + 1
        }
        flushText(s.substring(minOf(pos, s.length)))
        return blocks
    }

    internal fun resolveUrl(base: String, href: String): String {
        val h = href.trim().substringBefore('#')
        if (h.isBlank()) return base
        if (h.startsWith("http://", true) || h.startsWith("https://", true)) return h
        if (h.startsWith("//")) return "https:$h"
        val origin = ORIGIN_PREFIX.find(base)?.value.orEmpty()
        if (h.startsWith("/")) return origin + h
        val basePath = base.substringBefore('#').substringBefore('?').removePrefix(origin)
        val dir = basePath.substringBeforeLast('/', "")
        val merged = if (dir.isEmpty()) h else "$dir/$h"
        val stack = mutableListOf<String>()
        merged.split('/').forEach { seg ->
            when (seg) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                else -> stack += seg
            }
        }
        return origin + "/" + stack.joinToString("/")
    }

    internal fun itemIdOf(url: String): String? =
        ARTICLE_HREF.find(url)?.let { "${it.groupValues[1]}/${it.groupValues[2]}" }

    internal fun normDate(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        ISO_DATE.find(s)?.let { return iso(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
        CN_DATE.find(s)?.let { return iso(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
        return ""
    }

    internal fun stripTags(s: String): String = TAG.replace(s, "")

    internal fun normalizeSpace(s: String): String =
        s.replace('\u00A0', ' ').replace('\u3000', ' ').replace(WHITESPACE, " ").trim()

    internal fun decodeEntities(s: String): String {
        if (!s.contains('&')) return s
        var out = s.replace(NUMERIC_ENTITY) { m ->
            val body = m.groupValues[1]
            val code = if (body.startsWith("x", true)) body.drop(1).toIntOrNull(16) else body.toIntOrNull()
            if (code == null || code <= 0 || code > 0x10FFFF) m.value else String(Character.toChars(code))
        }
        for ((k, v) in NAMED_ENTITIES) out = out.replace(k, v)
        return out.replace("&nbsp;", " ")
    }

    private fun parseTableRows(tableHtml: String): List<List<String>> {
        val rows = TR.findAll(tableHtml).mapNotNull { tr ->
            val cells = CELL.findAll(tr.groupValues[1]).map { cell ->
                normalizeSpace(decodeEntities(stripTags(cell.groupValues[1].replace(BR, " "))))
            }.toList()
            cells.takeIf { it.any(String::isNotBlank) }
        }.toList()
        return rows
    }

    private data class RawRow(val href: String, val text: String, val titleAttr: String, val html: String)

    private fun rowOf(chunk: String): RawRow? {
        val anchor = ANCHOR.find(chunk) ?: return null
        val href = anchor.groupValues[2]
        if (!ARTICLE_HREF.containsMatchIn(href)) return null
        val attrs = anchor.groupValues[1] + " " + anchor.groupValues[3]
        return RawRow(
            href = href,
            text = normalizeSpace(stripTags(anchor.groupValues[4])),
            titleAttr = normalizeSpace(decodeEntities(attrOf(attrs, "title"))),
            html = chunk,
        )
    }

    private fun dateTextOf(chunk: String): String {
        BOX_DATE.find(chunk)?.let { return "${it.groupValues[2]}-${it.groupValues[3]}-${it.groupValues[1]}" }
        TX_DATE.find(chunk)?.let { return "${it.groupValues[2].trim()}-${it.groupValues[1].trim()}" }
        DATE_ISO.find(chunk)?.let { return it.value }
        DATE_CN.find(chunk)?.let { return it.value }
        MD_Y_DATE.find(chunk)?.let { return "${it.groupValues[3]}-${it.groupValues[1]}-${it.groupValues[2]}" }
        return ""
    }

    private fun nextPageUrl(html: String, pageUrl: String): String {
        for (m in ANCHOR.findAll(html)) {
            val label = normalizeSpace(stripTags(m.groupValues[4]))
            if (label == "下页" || label == "下一页") {
                val href = m.groupValues[2]
                if (href.isNotBlank() && !href.startsWith("javascript", true)) return resolveUrl(pageUrl, href)
            }
        }
        return ""
    }

    private data class BodyContainerHit(
        val source: String,
        val openTagStart: Int,
        val closeTagEnd: Int,
        val innerHtml: String,
        val matchedBy: String,
    )

    private fun extractArticleScope(rawHtml: String): String? {
        FORM_NEWSCONTENT.find(rawHtml)?.let { m ->
            val sliced = sliceElementWithBounds(rawHtml, m.range.first)
            if (sliced != null && sliced.innerHtml.isNotBlank()) return sliced.innerHtml
        }
        EDITABLE_ARTICLE_START.find(rawHtml)?.let { start ->
            val after = start.range.last + 1
            val end = EDITABLE_END.find(rawHtml, after)?.range?.first ?: minOf(rawHtml.length, after + 120_000)
            if (end > after) return rawHtml.substring(after, end)
        }
        return null
    }

    private fun findBodyContainer(html: String): BodyContainerHit? {
        val candidates = listOf(
            "vsb_content*" to VSB_CONTENT_ID,
            "v_news_content" to V_NEWS_CONTENT_CLASS,
            "semantic_class" to SEMANTIC_BODY_CLASS,
            "article_tag" to ARTICLE_TAG,
        )
        for ((tag, regex) in candidates) {
            val match = regex.find(html) ?: continue
            val openStart = if (tag == "article_tag") match.range.first else elementTagStart(html, match.range.first)
            if (openStart < 0) continue
            val sliced = sliceElementWithBounds(html, openStart) ?: continue
            if (sliced.innerHtml.isNotBlank()) {
                return BodyContainerHit(
                    source = html,
                    openTagStart = openStart,
                    closeTagEnd = sliced.closeTagEnd,
                    innerHtml = sliced.innerHtml,
                    matchedBy = tag,
                )
            }
        }
        return null
    }

    private fun extractEmbeddedPdfUrls(rawHtml: String, pageUrl: String): List<String> {
        val out = LinkedHashSet<String>()
        VSB_PDF_CALL.findAll(rawHtml).forEach { m ->
            val raw = decodeEntities(m.groupValues[1]).trim()
            if (raw.isNotBlank()) out += resolveUrl(pageUrl, raw)
        }
        PDF_IFRAME.findAll(rawHtml).forEach { m ->
            val raw = decodeEntities(m.groupValues[1]).trim()
            val fileParam = Regex("""[?&]file=([^&]+)""", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)
            val target = if (!fileParam.isNullOrBlank()) {
                runCatching { java.net.URLDecoder.decode(fileParam, "UTF-8") }.getOrDefault(fileParam)
            } else {
                raw
            }
            if (target.isNotBlank()) out += resolveUrl(pageUrl, target)
        }
        return out.toList()
    }

    private fun extractExtraAttachments(
        html: String,
        pageUrl: String,
        seenUrls: MutableSet<String>,
    ): List<NoticeBlock.Link> {
        val links = mutableListOf<NoticeBlock.Link>()
        ANCHOR.findAll(html).forEach { m ->
            val href = m.groupValues[2].trim()
            if (href.isBlank() || href.startsWith("javascript", true)) return@forEach
            if (!ATTACHMENT_HREF.containsMatchIn(href)) return@forEach
            val resolved = resolveUrl(pageUrl, href)
            if (!seenUrls.add(resolved)) return@forEach
            val text = normalizeSpace(stripTags(decodeEntities(m.groupValues[4]))).ifBlank { "附件下载" }
            links += NoticeBlock.Link(text = text, url = resolved, attachment = true)
        }
        return links
    }

    private fun articleTitle(head: String, whole: String, hasExplicitScope: Boolean): String {
        val fromTitleTag = TITLE_TAG.find(whole)?.groupValues?.get(1)?.let { raw ->
            val t = normalizeSpace(stripTags(decodeEntities(raw)))
            val stripped = SITE_SUFFIX.replace(t, "").trim().ifBlank { t }
            stripped.takeIf { it.isNotBlank() && it !in GENERIC_SITE_TITLES }
        }.orEmpty()

        // 取正文容器之前「最近」的一个标题标签（避免抓到侧边栏/推荐新闻里的第一个 h3）
        val fromHeading = if (head.isNotBlank()) {
            val h1 = H1.findAll(head).map { normalizeSpace(stripTags(decodeEntities(it.groupValues[1]))) }
                .filter { it.isNotBlank() && it !in GENERIC_SITE_TITLES }.lastOrNull()
            val h2 = H2.findAll(head).map { normalizeSpace(stripTags(decodeEntities(it.groupValues[1]))) }
                .filter { it.isNotBlank() && it !in GENERIC_SITE_TITLES }.lastOrNull()
            val h3 = H3.findAll(head).map { normalizeSpace(stripTags(decodeEntities(it.groupValues[1]))) }
                .filter { it.isNotBlank() && it !in GENERIC_SITE_TITLES }.lastOrNull()
            val divTit = HEADING_TITLE_DIV.findAll(head).map { normalizeSpace(stripTags(decodeEntities(it.groupValues[1]))) }
                .filter { it.length in 4..120 && it !in GENERIC_SITE_TITLES }.lastOrNull()
            h1 ?: h2 ?: h3 ?: divTit.orEmpty()
        } else {
            ""
        }

        if (fromHeading.isBlank()) return fromTitleTag
        if (!hasExplicitScope && fromTitleTag.length >= 6) {
            val prefix = fromTitleTag.take(6)
            if (!fromHeading.contains(prefix) && !fromTitleTag.contains(fromHeading.take(6))) {
                return fromTitleTag
            }
        }
        return fromHeading
    }

    private fun buildDetailDiagnostic(
        html: String,
        hasScope: Boolean,
        bodyContainer: String,
        blockCount: Int,
    ): String {
        val rawTitle = TITLE_TAG.find(html)?.groupValues?.get(1)
            ?.let { normalizeSpace(stripTags(decodeEntities(it))) }
            .orEmpty()
            .take(50)
        return "bytes=${html.length} | scope=$hasScope | body=$bodyContainer | blocks=$blockCount | title=\"$rawTitle\""
    }

    private fun iso(y: String, mo: String, d: String): String {
        val yi = y.toIntOrNull() ?: return ""
        val mi = mo.toIntOrNull() ?: return ""
        val di = d.toIntOrNull() ?: return ""
        return if (yi in 2000..2100 && mi in 1..12 && di in 1..31) "%04d-%02d-%02d".format(yi, mi, di) else ""
    }

    private fun clean(html: String): String = html.replace(COMMENT, " ").replace(SCRIPT_STYLE, " ")

    private fun attrOf(attrs: String, name: String): String =
        Regex("""\b$name\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
            .find(attrs)?.groupValues?.get(1)?.let(::decodeEntities).orEmpty().trim()

    private fun replaceAll(src: String, regex: Regex, produce: (MatchResult) -> String): String {
        var s = src
        var guard = 0
        while (guard++ < 1500) {
            val m = regex.find(s) ?: break
            val next = s.substring(0, m.range.first) + produce(m) + s.substring(m.range.last + 1)
            if (next == s) break
            s = next
        }
        return s
    }

    private fun elementTagStart(html: String, attrPos: Int): Int {
        val lt = html.lastIndexOf('<', attrPos)
        if (lt < 0) return -1
        return if (html.indexOf('>', lt) > attrPos) lt else -1
    }

    private data class SlicedElement(val innerHtml: String, val closeTagEnd: Int)

    private fun sliceElementWithBounds(html: String, openTagStart: Int): SlicedElement? {
        if (openTagStart < 0 || openTagStart >= html.length) return null
        var p = openTagStart + 1
        while (p < html.length && html[p].isLetterOrDigit()) p++
        val tag = html.substring(openTagStart + 1, p).lowercase()
        if (tag.isEmpty()) return null
        val openEnd = html.indexOf('>', p)
        if (openEnd < 0) return null
        val contentStart = openEnd + 1
        var depth = 1
        var i = contentStart
        while (i < html.length) {
            val lt = html.indexOf('<', i)
            if (lt < 0) break
            val isClose = html.startsWith("</$tag", lt, true)
            val isOpen = !isClose && html.startsWith("<$tag", lt, true)
            if (isClose || isOpen) {
                val after = html.getOrNull(lt + 1 + tag.length + if (isClose) 1 else 0)
                if (after == null || after == '>' || after == '/' || after.isWhitespace()) {
                    val gt = html.indexOf('>', lt)
                    if (gt < 0) break
                    if (isClose) {
                        depth--
                        if (depth == 0) return SlicedElement(html.substring(contentStart, lt), gt + 1)
                    } else {
                        depth++
                    }
                    i = gt + 1
                    continue
                }
            }
            i = lt + 1
        }
        return SlicedElement(html.substring(contentStart), html.length)
    }
}
