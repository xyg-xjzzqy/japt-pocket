package com.japt.pocket.v2.core.designsystem

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 设计系统契约：圆角、投影、控件形态只从 [AppRadii] / [AppElevation] 取。
 * 不依赖 Android 运行时，布局回归时能立即指出越界的硬编码。
 */
class DesignSystemContractTest {

    @Test
    fun radiiUseOneOrderedScale() {
        val values = listOf(
            AppRadii.Micro, AppRadii.Fine, AppRadii.Badge, AppRadii.Control,
            AppRadii.Nested, AppRadii.Container, AppRadii.Card, AppRadii.Hero,
            AppRadii.Artwork, AppRadii.Modal, AppRadii.Sheet, AppRadii.Pill,
        )
        assertEquals(listOf(5.dp, 8.dp, 10.dp, 12.dp, 14.dp, 16.dp, 18.dp, 20.dp, 22.dp, 24.dp, 28.dp, 999.dp), values)
        assertEquals(values.sortedBy { it.value }, values)
    }

    @Test
    fun innerRadiusStaysConcentricWithoutGoingNegative() {
        assertEquals(4.dp, AppRadii.inner(16.dp, 12.dp))
        assertEquals(8.dp, AppRadii.inner(AppRadii.Card, 10.dp))
        assertEquals(0.dp, AppRadii.inner(8.dp, 20.dp))
    }

    @Test
    fun elevationSeparatesRestingFocusedAndFloatingLayers() {
        assertTrue(AppElevation.Control > 0.dp)
        assertTrue(AppElevation.ControlFocused > AppElevation.Control)
        assertTrue(AppElevation.Floating > AppElevation.Control)
        assertEquals(1.dp, AppElevation.Card)
        assertEquals(0.dp, AppElevation.Hero)
    }

    @Test
    fun featureUiHasNoLegacyOutlinedControlsOrBorders() {
        val root = findSourceRoot()
        val banned = mapOf(
            "legacy outlined button" to Regex("""\bOutlinedButton\s*\("""),
            "legacy outlined field" to Regex("""\bOutlinedTextField\s*\("""),
            "border stroke" to Regex("""\bBorderStroke\b"""),
            "modifier border" to Regex("""\.border\s*\("""),
            "raw corner radius" to Regex("""RoundedCornerShape\(\s*(?:[1-9]\d*(?:\.\d+)?)\.dp\s*\)"""),
        )
        val offenders = mutableListOf<String>()
        File(root, "feature").walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val source = file.readText()
            banned.forEach { (name, pattern) ->
                if (pattern.containsMatchIn(source)) offenders += "${file.relativeTo(root)}: $name"
            }
        }
        assertTrue("请统一使用 HyperSecondaryButton / HyperTextField、集合色与投影：$offenders", offenders.isEmpty())
    }

    private fun findSourceRoot(): File {
        var directory: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (directory != null) {
            val candidate = File(directory, "app/src/main/java/com/japt/pocket/v2")
            if (candidate.isDirectory) return candidate
            directory = directory.parentFile
        }
        error("找不到应用源码根目录")
    }
}
