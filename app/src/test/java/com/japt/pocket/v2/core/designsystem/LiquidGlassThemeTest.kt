package com.japt.pocket.v2.core.designsystem

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.visualStyleOrDefault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassThemeTest {

    @Test
    fun visualStyleDefaultsToMiuixAndParsesStoredPreference() {
        assertEquals(VisualStyle.MIUIX, UiPrefs().visualStyle)
        assertEquals(
            listOf(VisualStyle.MIUIX, VisualStyle.LIQUID_GLASS),
            VisualStyle.entries,
        )
        assertEquals("简约 Miuix", VisualStyle.MIUIX.labelZh)
        assertEquals("液态玻璃", VisualStyle.LIQUID_GLASS.labelZh)
        assertEquals(VisualStyle.LIQUID_GLASS, visualStyleOrDefault("LIQUID_GLASS"))
        assertEquals(VisualStyle.MIUIX, visualStyleOrDefault("MIUIX"))
        assertEquals(VisualStyle.MIUIX, visualStyleOrDefault(null))
        assertEquals(VisualStyle.MIUIX, visualStyleOrDefault("LEGACY_OR_UNKNOWN"))
    }

    @Test
    fun springMotionHierarchyHasExpectedStiffnessAndDamping() {
        val fastSpatial = AppMotion.fastSpatial<Float>()
        val defaultSpatial = AppMotion.defaultSpatial<Float>()
        val pushSpatial = AppMotion.pushSpatial<Float>()
        val slowSpatial = AppMotion.slowSpatial<Float>()
        val fastEffects = AppMotion.fastEffects<Float>()
        val defaultEffects = AppMotion.defaultEffects<Float>()

        assertTrue(fastSpatial.stiffness > defaultSpatial.stiffness)
        assertTrue(defaultSpatial.stiffness > pushSpatial.stiffness)
        assertTrue(pushSpatial.stiffness > slowSpatial.stiffness)
        assertTrue(fastSpatial.dampingRatio in 0.75f..0.95f)
        assertTrue(defaultSpatial.dampingRatio in 0.75f..0.95f)
        assertTrue(pushSpatial.dampingRatio in 0.90f..1.0f)
        assertTrue(slowSpatial.dampingRatio in 0.75f..0.95f)

        assertEquals(1.0f, fastEffects.dampingRatio, 0.0001f)
        assertEquals(1.0f, defaultEffects.dampingRatio, 0.0001f)
        assertTrue(fastEffects.stiffness > defaultEffects.stiffness)
    }

    @Test
    fun liquidGlassPresetsSeparateLiveBackdropChromeFromFastScrollingCards() {
        val dock = LiquidGlassPresets.FloatingDock
        val pill = LiquidGlassPresets.DockLensPill
        val classic = LiquidGlassPresets.ClassicBar
        val hero = LiquidGlassPresets.GlassHero
        val topBar = LiquidGlassPresets.GlassTopBar
        val card = LiquidGlassPresets.GlassCard
        val control = LiquidGlassPresets.GlassControl
        val input = LiquidGlassPresets.GlassInput

        assertTrue(dock.blurRadius > 0.dp)
        assertTrue(dock.refractionHeight > 0.dp && dock.refractionAmount > 0.dp)
        assertTrue(dock.chromaticAberration > 0f)

        assertTrue(pill.blurRadius > 0.dp)
        assertTrue(pill.refractionAmount > dock.refractionAmount)
        assertTrue(pill.chromaticAberration > dock.chromaticAberration)

        assertTrue(classic.blurRadius > 0.dp)
        assertTrue(hero.blurRadius > 0.dp && hero.refractionAmount > 0.dp)
        assertTrue(topBar.blurRadius > 0.dp)

        // 列表卡片与输入控件不走离屏模糊，保证长列表 120Hz 满帧滑动，同时保持高通透晶莹感。
        assertEquals(0.dp, card.blurRadius)
        assertEquals(0.dp, control.blurRadius)
        assertEquals(0.dp, input.blurRadius)
        assertTrue(card.lightTintAlpha <= 0.62f)
        assertTrue(input.lightTintAlpha <= 0.55f)

        listOf(dock, pill, classic, hero, topBar, card, control, input).forEach { spec ->
            assertTrue(spec.lightTintAlpha in 0.05f..0.95f)
            assertTrue(spec.darkTintAlpha in 0.05f..0.95f)
            assertTrue(spec.specularAlphaLight in 0.05f..1f)
            assertTrue(spec.specularAlphaDark in 0.05f..1f)
        }
    }

    @Test
    fun agslShadersDeclareAllExpectedUniforms() {
        listOf(
            "uniform shader content;",
            "uniform float2 size;",
            "uniform float4 cornerRadii;",
            "uniform float refractionHeight;",
            "uniform float refractionAmount;",
            "uniform float depthEffect;",
            "uniform float chromaticAberration;",
        ).forEach { decl ->
            assertTrue("LIQUID_LENS_AGSL missing $decl", LIQUID_LENS_AGSL.contains(decl))
        }

        listOf(
            "uniform float2 size;",
            "uniform float4 cornerRadii;",
            "layout(color) uniform half4 color;",
            "uniform float angle;",
            "uniform float falloff;",
        ).forEach { decl ->
            assertTrue("SPECULAR_BORDER_AGSL missing $decl", SPECULAR_BORDER_AGSL.contains(decl))
        }

        listOf(
            "uniform float2 uTouch;",
            "uniform float uGlow;",
            "uniform float uGlowR;",
            "layout(color) uniform half4 uGlowColor;",
        ).forEach { decl ->
            assertTrue("PRESS_GLOW_AGSL missing $decl", PRESS_GLOW_AGSL.contains(decl))
        }
    }

    @Test
    fun cornerRadiusResolverHandlesCapsuleExplicitDensityAndRectangleShapes() {
        val size = Size(300f, 120f)
        assertEquals(60f, resolveCornerRadiusPx(CircleShape, size, null, Density(3f)), 0.01f)
        assertEquals(18f, resolveCornerRadiusPx(RoundedCornerShape(18.dp), size, 18f, Density(3f)), 0.01f)
        assertEquals(60f, resolveCornerRadiusPx(RoundedCornerShape(18.dp), size, 999f, Density(3f)), 0.01f)
        // 回归：3x 屏幕密度下 12.dp 必须换算为 36px，而非误用 Density(1f) 导致边框圆角缩小漏边。
        assertEquals(36f, resolveCornerRadiusPx(RoundedCornerShape(12.dp), size, null, Density(3f)), 0.01f)
        assertEquals(0f, resolveCornerRadiusPx(RectangleShape, size, null, Density(3f)), 0.01f)
    }
}
