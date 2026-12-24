package com.japt.pocket.v2.core.designsystem

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class OpaqueCardColorTest {

    @Test
    fun opaqueColorIsKeptAsIs() {
        val container = Color(0xFFDCE8FF)
        val surface = Color(0xFFFFFBFE)

        assertEquals(container, container.opaqueCardColor(surface))
    }

    @Test
    fun translucentContainerIsCompositedIntoOpaqueColor() {
        val container = Color(0xFF6750A4).copy(alpha = 0.5f)
        val surface = Color(0xFFFEF7FF)

        val result = container.opaqueCardColor(surface)

        assertEquals(1f, result.alpha, 0.0001f)
        assertEquals(container.red * 0.5f + surface.red * 0.5f, result.red, 0.002f)
        assertEquals(container.green * 0.5f + surface.green * 0.5f, result.green, 0.002f)
        assertEquals(container.blue * 0.5f + surface.blue * 0.5f, result.blue, 0.002f)
    }

    @Test
    fun transparentContainerFallsBackToSurface() {
        val surface = Color(0xFF15121A)

        val result = Color.Transparent.opaqueCardColor(surface)

        assertEquals(1f, result.alpha, 0.0001f)
        assertEquals(surface.red, result.red, 0.002f)
        assertEquals(surface.green, result.green, 0.002f)
        assertEquals(surface.blue, result.blue, 0.002f)
    }
}
