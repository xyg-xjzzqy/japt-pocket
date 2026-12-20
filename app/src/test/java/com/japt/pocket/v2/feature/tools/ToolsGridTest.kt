package com.japt.pocket.v2.feature.tools

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolsGridTest {
    @Test
    fun gridKeepsFourColumnsAtDefaultAndExpandsForLargeFonts() {
        assertEquals(4, toolGridColumns(0.85f))
        assertEquals(4, toolGridColumns(1.0f))
        assertEquals(4, toolGridColumns(1.34f))
        assertEquals(3, toolGridColumns(1.35f))
        assertEquals(3, toolGridColumns(1.75f))
        assertEquals(2, toolGridColumns(2.0f))
        assertEquals(2, toolGridColumns(3.0f))
    }
}
