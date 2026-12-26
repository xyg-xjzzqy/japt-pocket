package com.japt.pocket.v2.core.designsystem

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.glassMaterialModeOrDefault
import com.japt.pocket.v2.data.prefs.visualStyleOrDefault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassThemeTest {

    @Test
    fun visualStyleUnifiesOnGlasmioLiquidGlassAndParsesGlassMaterialMode() {
        assertEquals(VisualStyle.LIQUID_GLASS, UiPrefs().visualStyle)
        assertEquals(false, UiPrefs().reduceTransparency)
        assertEquals(
            listOf(VisualStyle.MIUIX, VisualStyle.LIQUID_GLASS),
            VisualStyle.entries,
        )
        assertEquals("简约 Miuix", VisualStyle.MIUIX.labelZh)
        assertEquals("液态玻璃", VisualStyle.LIQUID_GLASS.labelZh)
        assertEquals(VisualStyle.LIQUID_GLASS, visualStyleOrDefault("LIQUID_GLASS"))
        assertEquals(VisualStyle.LIQUID_GLASS, visualStyleOrDefault("MIUIX"))
        assertEquals(VisualStyle.LIQUID_GLASS, visualStyleOrDefault(null))
        assertEquals(VisualStyle.LIQUID_GLASS, visualStyleOrDefault("LEGACY_OR_UNKNOWN"))

        assertEquals(GlassMaterialMode.REGULAR, UiPrefs().glassMaterialMode)
        assertEquals(
            listOf(GlassMaterialMode.REGULAR, GlassMaterialMode.CLEAR),
            GlassMaterialMode.entries,
        )
        assertEquals("标准 Regular", GlassMaterialMode.REGULAR.labelZh)
        assertEquals("清透 Clear", GlassMaterialMode.CLEAR.labelZh)
        assertEquals(GlassMaterialMode.CLEAR, glassMaterialModeOrDefault("CLEAR"))
        assertEquals(GlassMaterialMode.REGULAR, glassMaterialModeOrDefault("REGULAR"))
        assertEquals(GlassMaterialMode.REGULAR, glassMaterialModeOrDefault(null))
    }

    @Test
    fun glasmioMaterialRecipesMatchQuartzCoreEndpoints() {
        val regLight = GlasmioMaterialRecipe.resolve(isDark = false, mode = GlassMaterialMode.REGULAR)
        val regDarkSmall = GlasmioMaterialRecipe.resolve(isDark = true, mode = GlassMaterialMode.REGULAR, isLargeSurface = false)
        val regDarkLarge = GlasmioMaterialRecipe.resolve(isDark = true, mode = GlassMaterialMode.REGULAR, isLargeSurface = true)
        val clearLight = GlasmioMaterialRecipe.resolve(isDark = false, mode = GlassMaterialMode.CLEAR)

        assertEquals(1.20f, regLight.saturation, 0.001f)
        assertEquals(0.40f, regLight.black, 0.001f)
        assertEquals(0.20f, regLight.faceFillAlpha, 0.001f)
        assertTrue(regLight.outerRefractionOpacity > 0f)

        assertEquals(1.30f, regDarkSmall.saturation, 0.001f)
        assertTrue(regDarkLarge.luminanceRollOff > regDarkSmall.luminanceRollOff)
        assertEquals(0f, regDarkSmall.faceFillAlpha, 0.001f)

        assertTrue(clearLight.isClear)
        assertEquals(0f, clearLight.outerRefractionOpacity, 0.001f)
        assertTrue(clearLight.blurScale < regLight.blurScale)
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

        // 列表卡片与控件采样已柔和化的根部极光背板：零离屏模糊开销保证 120Hz 滑动，同时具备真实 Glasmio 边缘折射与色散。
        assertEquals(0.dp, card.blurRadius)
        assertEquals(0.dp, control.blurRadius)
        assertEquals(0.dp, input.blurRadius)
        assertTrue(card.refractionHeight > 0.dp && card.refractionAmount > 0.dp)
        assertTrue(control.refractionHeight > 0.dp && control.refractionAmount > 0.dp)
        assertTrue(input.refractionHeight > 0.dp && input.refractionAmount > 0.dp)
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
            "uniform float density;",
            "uniform float refractionHeight;",
            "uniform float refractionAmount;",
            "uniform float outerHeight;",
            "uniform float outerAmount;",
            "uniform float outerOpacity;",
            "uniform float depthEffect;",
            "uniform float chromaticAberration;",
            "uniform float4 faceParams;",
            "uniform float luminanceRollOff;",
            "uniform float isDark;",
            "uniform float isClear;",
            "uniform float4 tintOverlay;",
        ).forEach { decl ->
            assertTrue("GLASMIO_MATERIAL_AGSL missing $decl", GLASMIO_MATERIAL_AGSL.contains(decl))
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

    @Test
    fun appleCenterHudClassifiesSuccessErrorAndInfoMessages() {
        assertEquals(AppleHudTone.SUCCESS, classifyAppleHudTone("已解绑完美校园账号"))
        assertEquals(AppleHudTone.SUCCESS, classifyAppleHudTone("已复制公告链接"))
        assertEquals(AppleHudTone.ERROR, classifyAppleHudTone("登录失败：网络超时"))
        assertEquals(AppleHudTone.ERROR, classifyAppleHudTone("账号未绑定，请先绑定"))
        assertEquals(AppleHudTone.INFO, classifyAppleHudTone("正在同步校园数据"))
    }
}
