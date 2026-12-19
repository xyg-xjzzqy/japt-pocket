package com.japt.pocket.v2.data.auth

/**
 * 联奕 CAS 图形验证码的本地离线识别器（纯 Kotlin，不依赖 Android / 第三方库 / 网络）。
 *
 * 线上验证码样式固定为 100×25 白底 PNG：4 个彩色字形「单数字 运算符 单数字 =」，没有干扰线、噪点或变形，
 * 运算符只会是 `+` 或 `×`。处理流程：
 *  1. 像素三通道之和 < 720 视为墨迹（较宽松的阈值，把半透明抗锯齿边缘也纳入字形）；
 *  2. 按列投影切分字形并紧致裁剪包围盒；
 *  3. 第 1、3 个字形（数字）与内置的 20 个模板做「同尺寸位图汉明距离」最近邻；
 *     模板由 88 张线上真实验证码中 176 个数字字形的聚类中心位图得到，覆盖 0-9 的常见亚像素渲染形态；
 *  4. 第 2 个字形按包围盒区分 `+`（12×12）与 `×`（8×7），第 4 个校验为 `=`（11×6）；
 *  5. 计算 a+b 或 a×b，返回十进制答案。
 *
 * 若遇到未知字形（字体变更、出现减法/除法、噪点等），[solveArgb] 返回 null，由调用方换一张验证码或回退人工输入，
 * 绝不靠猜测提交。
 */
object CasCaptchaSolver {

    /** 识别结果：expression 形如 `3+2` / `0*8`，answer 为表单要填的纯数字答案。 */
    data class Solution(
        val expression: String,
        val answer: String,
    )

    /** 二值化阈值：R+G+B 小于该值记为墨迹；纯白背景为 765。 */
    private const val INK_THRESHOLD = 720

    /** 期望切出的字形数量：数字、运算符、数字、等号。 */
    private const val EXPECTED_GLYPHS = 4

    /** 数字字形与最近模板允许的最大汉明距离（线上 356 个新鲜字形实测最大 20）。 */
    private const val MAX_DISTANCE = 26

    /** 最优数字与次优（不同数字）模板之间的距离差下限，低于它认为结果不可信。 */
    private const val MIN_MARGIN = 4

    /**
     * 识别一张验证码位图。
     *
     * @param pixels ARGB_8888 像素（与 `Bitmap.getPixels` 输出一致；本服务返回的 PNG 为不透明图，alpha 不参与判断）
     * @param width  图片宽度（像素）
     * @param height 图片高度（像素）
     * @return 识别成功返回算式与答案；字形数量、尺寸或置信度不符合预期时返回 null
     */
    fun solveArgb(pixels: IntArray, width: Int, height: Int): Solution? {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return null

        val ink = BooleanArray(width * height) { i -> isInk(pixels[i]) }

        // 1) 列投影：找到所有连续的「有墨迹」列区间，每个区间就是一个字形
        val runs = ArrayList<IntArray>(EXPECTED_GLYPHS)
        var x = 0
        while (x < width) {
            var columnHasInk = false
            var y = 0
            while (y < height) {
                if (ink[y * width + x]) {
                    columnHasInk = true
                    break
                }
                y++
            }
            if (!columnHasInk) {
                x++
                continue
            }
            val start = x
            while (x < width) {
                var nextColumnHasInk = false
                var yy = 0
                while (yy < height) {
                    if (ink[yy * width + x]) {
                        nextColumnHasInk = true
                        break
                    }
                    yy++
                }
                if (!nextColumnHasInk) break
                x++
            }
            runs.add(intArrayOf(start, x - 1))
        }
        if (runs.size != EXPECTED_GLYPHS) return null

        // 2) 对每个字形做紧致裁剪，生成布尔位图
        val glyphs = ArrayList<Glyph>(EXPECTED_GLYPHS)
        for (run in runs) {
            val left = run[0]
            val right = run[1]
            var top = -1
            var bottom = -1
            var y = 0
            while (y < height) {
                var rowHasInk = false
                var cx = left
                while (cx <= right) {
                    if (ink[y * width + cx]) {
                        rowHasInk = true
                        break
                    }
                    cx++
                }
                if (rowHasInk) {
                    if (top < 0) top = y
                    bottom = y
                }
                y++
            }
            if (top < 0) return null
            val w = right - left + 1
            val h = bottom - top + 1
            val bits = BooleanArray(w * h)
            y = top
            while (y <= bottom) {
                var cx = left
                while (cx <= right) {
                    if (ink[y * width + cx]) bits[(y - top) * w + (cx - left)] = true
                    cx++
                }
                y++
            }
            glyphs.add(Glyph(w, h, bits))
        }

        // 3) 运算符与等号只接受线上已确认的固定字形尺寸
        val operator = glyphs[1]
        val op = when {
            operator.width == 12 && operator.height == 12 -> '+'
            operator.width == 7 && operator.height == 8 -> '*'
            else -> return null
        }
        val equals = glyphs[3]
        if (equals.width != 11 || equals.height != 6) return null

        // 4) 两个操作数分别识别，并计算答案
        val a = recognizeDigit(glyphs[0]) ?: return null
        val b = recognizeDigit(glyphs[2]) ?: return null
        val expression = "$a$op$b"
        val answer = if (op == '+') a + b else a * b
        return Solution(expression = expression, answer = answer.toString())
    }

    private class Glyph(val width: Int, val height: Int, val bits: BooleanArray)

    private fun isInk(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return r + g + b < INK_THRESHOLD
    }

    /**
     * 同尺寸模板最近邻：先取每个数字的最小距离，再要求「最优距离足够小」且「与次优数字的差距足够大」。
     * 只有一种模板的尺寸（13×10 的 `4`）不参与 margin 判断。
     */
    private fun recognizeDigit(glyph: Glyph): Int? {
        val bestByDigit = IntArray(10) { Int.MAX_VALUE }
        for (proto in PROTOTYPES) {
            if (proto.width != glyph.width || proto.height != glyph.height) continue
            val mask = proto.bits
            var distance = 0
            var i = 0
            while (i < mask.size) {
                if (mask[i] != glyph.bits[i]) distance++
                i++
            }
            if (distance < bestByDigit[proto.digit]) bestByDigit[proto.digit] = distance
        }

        var bestDigit = -1
        var bestDistance = Int.MAX_VALUE
        var secondDistance = Int.MAX_VALUE
        for (digit in 0..9) {
            val distance = bestByDigit[digit]
            if (distance < bestDistance) {
                secondDistance = bestDistance
                bestDistance = distance
                bestDigit = digit
            } else if (distance < secondDistance) {
                secondDistance = distance
            }
        }
        if (bestDigit < 0 || bestDistance > MAX_DISTANCE) return null
        if (secondDistance != Int.MAX_VALUE && secondDistance - bestDistance < MIN_MARGIN) return null
        return bestDigit
    }

    private class Prototype(val digit: Int, rows: List<String>) {
        val width: Int = rows[0].length
        val height: Int = rows.size
        val bits: BooleanArray = BooleanArray(width * height).also { out ->
            var i = 0
            for (row in rows) {
                for (c in row) out[i++] = c == '#'
            }
        }
    }

    /**
     * 20 个数字模板：0、1、7、4 各 1 个，2、5 各 2 个，3、6、8、9 各 3 个（后几者在不同亚像素位置下渲染差异较大）。
     * 每行 8~10 个字符，`.` 表示背景，`#` 表示墨迹。
     */
    private val PROTOTYPES: List<Prototype> = listOf(
        Prototype(6, listOf("..######.", ".#######.", ".####.##.", "###......", "###......", "########.", "#########", "####.####", "##.....##", "##.....##", "####.####", ".########", "..######.")),
        Prototype(2, listOf("#######..", "########.", "###.####.", ".....###.", ".....###.", ".....###.", "....###..", "...####..", "..####...", ".####....", "####.....", "#########", "#########")),
        Prototype(9, listOf(".######..", "########.", "####.####", "###...###", "##.....##", "####.####", "#########", ".########", "......###", "......###", ".##.####.", ".#######.", ".######..")),
        Prototype(3, listOf(".######..", "#########", "##....###", ".......##", "......###", "..######.", "..######.", ".....####", ".......##", ".......##", "##...####", "########.", ".######..")),
        Prototype(8, listOf(".#######.", "#########", "###...###", "##.....##", "###...###", ".#######.", ".#######.", "####.####", "##.....##", "##.....##", "####.####", "#########", ".#######.")),
        Prototype(8, listOf(".#######.", "#########", "####.####", "##.....##", "####.####", ".#######.", ".#######.", "####.####", "###...###", "###...###", "####.####", "#########", ".#######.")),
        Prototype(0, listOf("..#####..", ".#######.", "####.####", "###...###", "###...###", "##.....##", "##.....##", "##.....##", "###...###", "###...###", "####.####", ".#######.", "..#####..")),
        Prototype(3, listOf("########.", "#########", "###..####", ".......##", ".....####", "..######.", "..######.", ".....####", "......###", "......###", "###..####", "#########", "#######..")),
        Prototype(9, listOf("..#####..", ".#######.", "###...##.", "##.....##", "##.....##", "###...###", ".########", "..####.##", "......###", "......###", ".#...###.", ".#######.", "..####...")),
        Prototype(6, listOf("...####..", ".#######.", ".###...#.", "###......", "###......", "##.####..", "########.", "###...###", "##.....##", "##.....##", ".##...###", ".#######.", "..#####..")),
        Prototype(8, listOf("..#####..", "#########", "###...###", "##.....##", "###...###", ".#######.", ".#######.", "###...###", "##.....##", "##.....##", "###...###", ".#######.", "..#####..")),
        Prototype(6, listOf("..######.", ".#######.", "#####.##.", "###......", "###......", "########.", "#########", "####.####", "###...###", "###...###", "####.####", ".########", "..######.")),
        Prototype(9, listOf("..#####..", "########.", "###...###", "##.....##", "##.....##", "###...###", "#########", ".########", "......###", "......###", ".##..###.", ".#######.", ".######..")),
        Prototype(3, listOf("..####...", "########.", "#......##", ".......##", ".......#.", "..#####..", "..#####..", "......##.", ".......##", ".......##", "#.....###", "########.", "..####...")),
        Prototype(5, listOf(".######.", ".######.", ".##.....", ".##.....", ".######.", ".#######", ".##.####", ".....###", "......##", ".....###", "##..####", "########", "#######.")),
        Prototype(1, listOf("#####...", "#####...", "#####...", "...##...", "...##...", "...##...", "...##...", "...##...", "...##...", "...##...", "...##...", "########", "########")),
        Prototype(2, listOf("#######.", "########", "###.####", "......##", "......##", ".....###", "....###.", "...####.", "..####..", ".####...", "####....", "########", "########")),
        Prototype(7, listOf("########", "########", ".....###", ".....###", "....###.", "....###.", "....###.", "...###..", "...###..", "...###..", "..###...", "..###...", "..###...")),
        Prototype(5, listOf(".######.", ".######.", ".##.....", ".##.....", ".#####..", ".######.", ".#...###", "......##", "......##", "......##", "#...####", "#######.", ".#####..")),
        Prototype(4, listOf(".....###..", "....####..", "...#####..", "...##.##..", "..###.##..", ".###..##..", ".##...##..", "###...##..", "##########", "##########", "......##..", "......##..", "......##..")),
    )
}
