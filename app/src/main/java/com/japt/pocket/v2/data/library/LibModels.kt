package com.japt.pocket.v2.data.library

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@Serializable
data class LibLoan(
    val title: String,
    val author: String = "",
    val barcode: String = "",
    val location: String = "",
    val loanText: String = "",
    val dueText: String = "",
    val loanDateIso: String? = null,
    val dueDateIso: String? = null,
    val renewCount: Int? = null,
    val renewUrl: String? = null,
    val renewArg: String? = null,
) {
    fun daysLeft(today: LocalDate = LocalDate.now()): Long? = dueDateIso
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?.let { ChronoUnit.DAYS.between(today, it) }

    fun urgencySortKey(today: LocalDate = LocalDate.now()): Long = daysLeft(today) ?: Long.MAX_VALUE
}

@Serializable
data class LibLoansSnapshot(
    val loans: List<LibLoan>,
    // 旧缓存缺省 -1：账号归属未知，在拿到当前账号的新快照前不展示。
    val casVersion: Long = -1L,
)

@Serializable
data class LibSearchHit(
    val title: String,
    val author: String = "",
    val publisher: String = "",
    val callNo: String = "",
    val holding: String = "",
    val detailUrl: String? = null,
    val bookRecno: String = "",
    val pubYear: String = "",
    val mediaType: String = "",
    val note: String = "",
)

data class LibCopy(
    val local: String,
    val lib: String = "",
    val callNo: String = "",
    val barcode: String = "",
    val state: String = "",
    val available: Boolean = false,
    val loanCount: Int? = null,
    val renewCount: Int? = null,
    val inDate: String = "",
)

data class LibField(val label: String, val value: String)

data class LibBookDetail(
    val bookRecno: String,
    val title: String,
    val author: String = "",
    val isbn: String = "",
    val publisher: String = "",
    val pubYear: String = "",
    val price: String = "",
    val callNo: String = "",
    val subjects: List<String> = emptyList(),
    val classNo: String = "",
    val carrier: String = "",
    val series: String = "",
    val summary: String = "",
    val copies: List<LibCopy> = emptyList(),
    val extra: List<LibField> = emptyList(),
    val webUrl: String = "",
) {
    val availableCount: Int get() = copies.count { it.available }
    val totalCopies: Int get() = copies.size

    fun holdingLine(): String = when {
        copies.isEmpty() -> "暂无馆藏数据"
        availableCount > 0 -> "可借 $availableCount 册（共 $totalCopies 册）"
        else -> "全部借出（共 $totalCopies 册）"
    }
}

data class LibCategory(
    val id: String,
    val name: String,
    val desc: String,
    val childrenCount: Int = 0,
) {
    val hasChildren: Boolean get() = childrenCount > 0
    val label: String get() = desc.ifBlank { name }
}

enum class SearchField(val label: String, val way: String?) {
    ANY("任意词", null),
    TITLE("题名", "title"),
    AUTHOR("著者", "author"),
    SUBJECT("主题词", "subject"),
    ISBN("ISBN", "isbn"),
    CALLNO("索书号", "callno"),
    PUBLISHER("出版社", "publisher"),
    CLASS("分类号", "class"),
}

enum class MatchMode(val label: String, val param: String) {
    FUZZY("模糊", "dim"),
    PREFIX("前方一致", "prefixMatch"),
    EXACT("精确", "full"),
}

enum class SortBy(val label: String, val way: String) {
    RELEVANCE("匹配度", "score"),
    PUBDATE("最新出版", "pubdate_sort"),
    TITLE("题名", "title_sort"),
    LOANNUM("借阅最多", "loannum_sort"),
}

data class LibSearchSpec(
    val keyword: String = "",
    val field: SearchField = SearchField.ANY,
    val match: MatchMode = MatchMode.FUZZY,
    val sort: SortBy = SortBy.RELEVANCE,
    val onlyHolding: Boolean = false,
    val page: Int = 1,
    val rows: Int = 20,
) {
    fun withPage(page: Int): LibSearchSpec = copy(page = page)
    fun reset(): LibSearchSpec = copy(page = 1)
}

data class LibSearchPage(
    val hits: List<LibSearchHit>,
    val page: Int = 1,
    val totalCount: Int = 0,
    val totalPages: Int = 1,
    val cardsSeen: Int = 0,
) {
    val hasMore: Boolean get() = page < totalPages
}

data class LibDiscoveryBatch(
    val categoryCode: String,
    val categoryLabel: String,
    val hits: List<LibSearchHit>,
)

data class LibRenewResult(
    val ok: Boolean?,
    val message: String,
)

enum class DueUrgency {
    OVERDUE, SOON, WEEK, LATER, UNKNOWN;

    companion object {
        fun of(daysLeft: Long?): DueUrgency = when {
            daysLeft == null -> UNKNOWN
            daysLeft < 0 -> OVERDUE
            daysLeft <= 3 -> SOON
            daysLeft <= 7 -> WEEK
            else -> LATER
        }
    }
}
