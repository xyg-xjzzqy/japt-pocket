package com.japt.pocket.v2.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * 用线上真实抓取的验证码回归 [CasCaptchaSolver]（纯 JVM 测试，不需要设备/模拟器）。
 *
 * 样例来源：
 *  - `o*.png`：测试期间从学校 CAS `/kaptcha` 真实拉取，并把识别出的答案提交给 CAS 服务端；
 *    服务端返回「密码错误（PASSERROR）」而不是「验证码错误（CODEFALSE）」，说明整串算式识别正确。
 *  - `n*.png`：同一时段另取的新鲜真实验证码，期望值由与 Kotlin 同算法的 Python 参考实现标注，
 *    用于覆盖不同的亚像素渲染形态（包括 4、7、8 等易混字形与乘法）。
 */
class CasCaptchaSolverTest {

    private data class Fixture(val resource: String, val expression: String, val answer: String)

    // 表达式中的 `*` 对应图中的乘号 `×`；answer 为表单要填的十进制答案字符串。
    private val fixtures = listOf(
        // —— CAS 服务端校验通过（PASSERROR）——
        Fixture("/captcha/o000.png", "5*4", "20"),
        Fixture("/captcha/o010.png", "0+6", "6"),
        Fixture("/captcha/o025.png", "8+3", "11"),
        Fixture("/captcha/o037.png", "0+8", "8"),
        Fixture("/captcha/o044.png", "3*7", "21"),
        Fixture("/captcha/o058.png", "6*1", "6"),
        Fixture("/captcha/o076.png", "6+6", "12"),
        Fixture("/captcha/o096.png", "6*2", "12"),
        Fixture("/captcha/o105.png", "0*8", "0"),
        Fixture("/captcha/o114.png", "1*7", "7"),
        // —— 新鲜样本，Python 参考实现标注 ——
        Fixture("/captcha/n000.png", "7+5", "12"),
        Fixture("/captcha/n001.png", "4+1", "5"),
        Fixture("/captcha/n007.png", "6+2", "8"),
        Fixture("/captcha/n010.png", "6*3", "18"),
        Fixture("/captcha/n025.png", "3+9", "12"),
        Fixture("/captcha/n036.png", "8*6", "48"),
        Fixture("/captcha/n050.png", "4+2", "6"),
        Fixture("/captcha/n059.png", "6+6", "12"),
    )

    private fun solveResource(resource: String): CasCaptchaSolver.Solution? {
        val stream = requireNotNull(javaClass.getResourceAsStream(resource)) { "缺少测试样例 $resource" }
        val decoded = decodePng(stream.use { it.readBytes() })
        return CasCaptchaSolver.solveArgb(decoded.pixels, decoded.width, decoded.height)
    }

    private class DecodedPng(val width: Int, val height: Int, val pixels: IntArray)

    /**
     * 极简 PNG 解码（仅测试用）：支持 8-bit RGBA、非隔行、标准 0~4 号行滤波。
     * 这样单元测试无需依赖 Robolectric 或 java.desktop 的 ImageIO（Android 单元测试的 bootclasspath 不包含它）。
     */
    private fun decodePng(bytes: ByteArray): DecodedPng {
        val signature = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        require(bytes.size > 33) { "PNG 过短" }
        for (i in signature.indices) require((bytes[i].toInt() and 0xFF) == signature[i]) { "不是 PNG 文件" }

        fun u32(at: Int): Int =
            ((bytes[at].toInt() and 0xFF) shl 24) or
                ((bytes[at + 1].toInt() and 0xFF) shl 16) or
                ((bytes[at + 2].toInt() and 0xFF) shl 8) or
                (bytes[at + 3].toInt() and 0xFF)

        var offset = 8
        var width = 0
        var height = 0
        val idat = ByteArrayOutputStream()
        while (offset + 8 <= bytes.size) {
            val length = u32(offset)
            val type = String(bytes, offset + 4, 4, Charsets.US_ASCII)
            val dataStart = offset + 8
            when (type) {
                "IHDR" -> {
                    width = u32(dataStart)
                    height = u32(dataStart + 4)
                    val bitDepth = bytes[dataStart + 8].toInt() and 0xFF
                    val colorType = bytes[dataStart + 9].toInt() and 0xFF
                    val interlace = bytes[dataStart + 12].toInt() and 0xFF
                    require(bitDepth == 8 && colorType == 6 && interlace == 0) { "不支持的 PNG 格式" }
                }
                "IDAT" -> idat.write(bytes, dataStart, length)
            }
            offset = dataStart + length + 4
        }
        require(width > 0 && height > 0) { "PNG 缺少 IHDR" }

        val channels = 4
        val stride = width * channels
        val inflated = ByteArray(height * (stride + 1))
        val inflater = Inflater()
        try {
            inflater.setInput(idat.toByteArray())
            var produced = 0
            while (!inflater.finished() && produced < inflated.size) {
                val n = inflater.inflate(inflated, produced, inflated.size - produced)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                produced += n
            }
            require(produced == inflated.size) { "PNG 数据不完整" }
        } finally {
            inflater.end()
        }

        val raw = ByteArray(height * stride)
        for (y in 0 until height) {
            val filter = inflated[y * (stride + 1)].toInt() and 0xFF
            val src = y * (stride + 1) + 1
            val dst = y * stride
            for (x in 0 until stride) {
                val value = inflated[src + x].toInt() and 0xFF
                val left = if (x >= channels) raw[dst + x - channels].toInt() and 0xFF else 0
                val up = if (y > 0) raw[dst - stride + x].toInt() and 0xFF else 0
                val upLeft = if (y > 0 && x >= channels) raw[dst - stride + x - channels].toInt() and 0xFF else 0
                val predicted = when (filter) {
                    0 -> 0
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    4 -> paeth(left, up, upLeft)
                    else -> error("未知的 PNG 行滤波类型 $filter")
                }
                raw[dst + x] = ((value + predicted) and 0xFF).toByte()
            }
        }

        val pixels = IntArray(width * height)
        for (i in pixels.indices) {
            val r = raw[i * channels].toInt() and 0xFF
            val g = raw[i * channels + 1].toInt() and 0xFF
            val b = raw[i * channels + 2].toInt() and 0xFF
            val a = raw[i * channels + 3].toInt() and 0xFF
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return DecodedPng(width, height, pixels)
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = kotlin.math.abs(p - a)
        val pb = kotlin.math.abs(p - b)
        val pc = kotlin.math.abs(p - c)
        return when {
            pa <= pb && pa <= pc -> a
            pb <= pc -> b
            else -> c
        }
    }

    @Test
    fun solvesRealCaptchasWithExpectedExpressionAndAnswer() {
        val failures = ArrayList<String>()
        for (f in fixtures) {
            val solution = solveResource(f.resource)
            if (solution == null) {
                failures += "${f.resource}: 未识别（期望 ${f.expression}=${f.answer}）"
            } else if (solution.expression != f.expression || solution.answer != f.answer) {
                failures += "${f.resource}: 识别为 ${solution.expression}=${solution.answer}，期望 ${f.expression}=${f.answer}"
            }
        }
        assertEquals("识别失败样例：\n" + failures.joinToString("\n"), 0, failures.size)
    }

    @Test
    fun rejectsBlankImageInsteadOfGuessing() {
        // 纯白 100×25：没有任何字形，必须返回 null 交给换图/人工处理
        val pixels = IntArray(100 * 25) { 0xFFFFFFFF.toInt() }
        assertNull(CasCaptchaSolver.solveArgb(pixels, 100, 25))
    }

    @Test
    fun rejectsPixelBufferThatIsTooShort() {
        assertNull(CasCaptchaSolver.solveArgb(IntArray(10) { 0xFFFFFFFF.toInt() }, 100, 25))
        assertNull(CasCaptchaSolver.solveArgb(IntArray(0), 0, 0))
    }

    @Test
    fun singleValidGlyphSequenceWithoutOperatorIsRejected() {
        // 只画一个竖条（列数 1、高度 13）：切出的字形数量不是 4 个，必须返回 null
        val width = 100
        val height = 25
        val pixels = IntArray(width * height) { 0xFFFFFFFF.toInt() }
        for (y in 0 until 13) pixels[y * width] = 0xFF000000.toInt()
        assertNull(CasCaptchaSolver.solveArgb(pixels, width, height))
    }
}
