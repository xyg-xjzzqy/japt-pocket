package com.japt.pocket.v2.feature.parcel.ui

import com.aggapp.core.model.CodeType
import com.aggapp.core.model.IdentityCode
import com.aggapp.core.model.Platform
import com.google.zxing.DecodeHintType
import com.google.zxing.common.BitArray
import com.google.zxing.oned.Code128Reader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/** 防止一维取件码再次被编码/绘制成只有一条细线而无法出示。 */
class ParcelBarcodeRenderTest {

    @Test
    fun code128_keepsHorizontalModulesAndQuietZones() {
        val code = IdentityCode(
            platform = Platform.PDD,
            type = CodeType.BARCODE,
            content = "A12-3456",
            expireAt = null,
        )
        val matrix = encodeParcelBarcode(code)
        assertNotNull("合法字母数字取件码必须能生成 Code128", matrix)
        matrix!!

        assertTrue("Code128 起始模块必须是黑条，不允许反向着色", matrix[0, 0])
        assertTrue("一维矩阵高度应为 1，由画布拉满整段白色区域", matrix.height == 1)
        assertTrue("必须有足够多的横向模块，不能只有一条黑线", matrix.width > 100)

        val black = (0 until matrix.width).filter { matrix[it, 0] }
        assertTrue("应绘制出黑白交替的条码模块", black.isNotEmpty() && black.size < matrix.width)
        val transitions = (1 until matrix.width).count { matrix[it, 0] != matrix[it - 1, 0] }
        assertTrue("有效 Code128 应有大量黑白交替模块，当前跳变 $transitions", transitions > 30)

        val metrics = barcodeDrawMetrics(matrix.width, canvasWidth = 300f)
        assertEquals(10f * metrics.modulePx, metrics.leftPx, 0.001f)
        assertEquals(300f, metrics.modulePx * (matrix.width + 20), 0.001f)
        assertTrue("每个模块至少应有约 1.5dp，保证条码清晰可扫", metrics.modulePx > 1.5f)
    }

    @Test
    fun qr_remainsTwoDimensionalSquareMatrix() {
        val code = IdentityCode(
            platform = Platform.JD,
            type = CodeType.QR,
            content = "https://example.invalid/identity?ticket=demo",
            expireAt = null,
        )
        val matrix = encodeParcelBarcode(code)
        assertNotNull(matrix)
        matrix!!
        assertTrue(matrix.width > 10 && matrix.height > 10)
        assertEquals(matrix.width, matrix.height)
    }

    @Test
    fun code128_atDialogRasterWidth_decodesBackToOriginalPickupCode() {
        val content = "A12-3456"
        val matrix = encodeParcelBarcode(
            IdentityCode(
                platform = Platform.PDD,
                type = CodeType.BARCODE,
                content = content,
                expireAt = null,
            ),
        )!!
        // 420dp 弹窗在 3x 屏上条码白底约 900px；按画布同一几何规则栅格化一整行。
        val width = 900
        val metrics = barcodeDrawMetrics(matrix.width, width.toFloat())
        val row = BitArray(width)
        for (x in 0 until matrix.width) {
            if (!matrix[x, 0]) continue
            val from = (metrics.leftPx + x * metrics.modulePx).roundToInt()
            val to = (metrics.leftPx + (x + 1) * metrics.modulePx).roundToInt()
            for (px in from until to.coerceAtMost(width)) row.set(px)
        }

        val decoded = Code128Reader().decodeRow(0, row, emptyMap<DecodeHintType, Any>())
        assertEquals("栅格化后的条码必须可被标准 Code128 解码器识别", content, decoded.text)
    }

    @Test
    fun blankContent_neverCreatesBarcode() {
        val code = IdentityCode(
            platform = Platform.PDD,
            type = CodeType.BARCODE,
            content = "   ",
            expireAt = null,
        )
        assertNull(encodeParcelBarcode(code))
    }
}
