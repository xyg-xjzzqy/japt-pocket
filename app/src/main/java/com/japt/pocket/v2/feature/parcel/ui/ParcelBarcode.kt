package com.japt.pocket.v2.feature.parcel.ui

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aggapp.core.model.CodeType
import com.aggapp.core.model.IdentityCode
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.oned.Code128Writer
import com.google.zxing.qrcode.QRCodeWriter

/**
 * 仅编码服务端返回的内容，不生成或缓存任何平台凭据。
 *
 * 一维条码必须保留原始“单行模块矩阵”：解符后的矩阵宽度代表横向模块数、高度仅 1。
 * 若直接把一维矩阵按宽高比画到画布，条码会被压成只有几像素高；因此这里仅编码，
 * 由 [ParcelBarcode] 把同一行模块拉满可用高度，并在两侧显式保留静区。
 */
internal const val BARCODE_QUIET_ZONE_MODULES = 10

internal data class BarcodeDrawMetrics(
    val modulePx: Float,
    val leftPx: Float,
)

/** 画布宽度优先给条码模块，左右各留 10 个模块的纯白静区，避免贴边导致无法识别。 */
internal fun barcodeDrawMetrics(moduleCount: Int, canvasWidth: Float): BarcodeDrawMetrics {
    val totalModules = moduleCount + BARCODE_QUIET_ZONE_MODULES * 2
    val modulePx = canvasWidth / totalModules
    return BarcodeDrawMetrics(
        modulePx = modulePx,
        leftPx = modulePx * BARCODE_QUIET_ZONE_MODULES,
    )
}

internal fun encodeParcelBarcode(code: IdentityCode): BitMatrix? {
    if (code.content.isBlank()) return null
    return runCatching {
        when (code.type) {
            CodeType.BARCODE -> Code128Writer().encode(
                code.content,
                BarcodeFormat.CODE_128,
                0,
                1,
                mapOf(EncodeHintType.MARGIN to 0),
            )

            CodeType.QR -> QRCodeWriter().encode(
                code.content,
                BarcodeFormat.QR_CODE,
                0,
                0,
                mapOf(EncodeHintType.MARGIN to 1),
            )

            else -> null
        }
    }.getOrNull()
}

/**
 * 本地离线渲染服务端签发的身份码内容。这里只做编码展示：
 * 不生成、不猜测也不缓存任何平台凭据；内容为空时调用方必须先隐藏。
 */
@Composable
internal fun ParcelBarcode(
    code: IdentityCode,
    modifier: Modifier = Modifier,
    description: String = "取件条码",
) {
    val matrix = remember(code.content, code.type) { encodeParcelBarcode(code) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (code.type == CodeType.QR) Modifier.aspectRatio(1f)
                else Modifier.aspectRatio(2.7f),
            )
            .clip(RoundedCornerShape(AppRadii.Card))
            .background(Color.White)
            .padding(14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (matrix != null) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics { contentDescription = description },
            ) {
                if (matrix.width == 0 || matrix.height == 0) return@Canvas
                if (code.type == CodeType.BARCODE) {
                    // 每个横向模块等宽，黑条从顶到底贯穿整个白底，避免把 1 行矩阵压扁。
                    val metrics = barcodeDrawMetrics(matrix.width, size.width)
                    val module = metrics.modulePx
                    val left = metrics.leftPx
                    for (x in 0 until matrix.width) {
                        if (!matrix[x, 0]) continue
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset(left + x * module, 0f),
                            size = Size(module + 0.35f, size.height),
                        )
                    }
                } else {
                    val module = minOf(size.width / matrix.width, size.height / matrix.height)
                    val left = (size.width - module * matrix.width) / 2f
                    val top = (size.height - module * matrix.height) / 2f
                    for (y in 0 until matrix.height) {
                        for (x in 0 until matrix.width) {
                            if (!matrix[x, y]) continue
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset(left + x * module, top + y * module),
                                size = Size(module + 0.25f, module + 0.25f),
                            )
                        }
                    }
                }
            }
        }
    }
}
