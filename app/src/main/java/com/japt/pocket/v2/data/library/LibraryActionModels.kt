package com.japt.pocket.v2.data.library

enum class LibBorrowKind(val label: String) {
    RESERVATION("预约"),
    PRELEND("预借"),
    EXPRESS("借书易"),
}

enum class LibActionFieldType {
    TEXT, SELECT, CHOICE,
}

data class LibActionChoice(
    val value: String,
    val label: String,
)

data class LibActionField(
    val name: String,
    val label: String,
    val type: LibActionFieldType,
    val value: String = "",
    val options: List<LibActionChoice> = emptyList(),
    val required: Boolean = false,
)

data class LibExpressCopy(
    val barcode: String,
    val status: String = "",
)

sealed interface LibBorrowPage {
    val kind: LibBorrowKind
    val message: String

    data class Form(
        override val kind: LibBorrowKind,
        override val message: String,
        val actionUrl: String,
        val method: String,
        val hidden: Map<String, String>,
        val fields: List<LibActionField>,
        val notice: String = "",
        /** 官方 prelend 页面 expressArr 的快递编码 -> 运费，用于同步 expFee 隐藏字段。 */
        val expressFees: Map<String, String> = emptyMap(),
    ) : LibBorrowPage

    data class Unavailable(
        override val kind: LibBorrowKind,
        override val message: String,
    ) : LibBorrowPage

    data class ExpressCopies(
        override val kind: LibBorrowKind,
        override val message: String,
        val copies: List<LibExpressCopy>,
    ) : LibBorrowPage
}

sealed interface LibActionResult {
    data class Success(val message: String) : LibActionResult
    data class Rejected(val message: String) : LibActionResult
    data class Pending(val message: String) : LibActionResult
}
