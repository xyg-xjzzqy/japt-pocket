package com.japt.pocket.v2.core.designsystem

import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.glassMaterialModeOrDefault
import com.japt.pocket.v2.data.prefs.visualStyleOrDefault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    fun appleCenterHudClassifiesSuccessErrorAndInfoMessages() {
        assertEquals(AppleHudTone.SUCCESS, classifyAppleHudTone("已解绑完美校园账号"))
        assertEquals(AppleHudTone.SUCCESS, classifyAppleHudTone("已复制公告链接"))
        assertEquals(AppleHudTone.ERROR, classifyAppleHudTone("登录失败：网络超时"))
        assertEquals(AppleHudTone.ERROR, classifyAppleHudTone("账号未绑定，请先绑定"))
        assertEquals(AppleHudTone.INFO, classifyAppleHudTone("正在同步校园数据"))
    }

    @Test
    fun zeroIoAppleIconResolverCoversEveryAppSfSymbolName() {
        val requiredSymbols = listOf(
            "house.fill", "clock.fill", "square.stack.fill", "person.fill",
            "chevron.left", "pencil", "gearshape.fill", "bell.fill", "bell.badge.fill",
            "checkmark.circle.fill", "checkmark.seal.fill", "checkmark.shield.fill",
            "exclamationmark.triangle.fill", "info.circle.fill",
            "sun.max.fill", "cloud.sun.fill", "cloud.fill", "cloud.rain.fill",
            "cloud.bolt.rain.fill", "cloud.fog.fill", "snowflake",
            "graduationcap.fill", "chart.bar.fill", "building.2.fill", "timer",
            "calendar", "qrcode", "creditcard.fill", "bolt.fill", "bolt.car.fill",
            "shippingbox.fill", "drop.fill", "water.waves", "wrench.and.screwdriver.fill",
            "bag.fill", "books.vertical.fill", "safari.fill", "tram.fill", "bus.fill",
            "rectangle.grid.2x2.fill", "doc.text.fill", "heart.fill", "megaphone.fill",
            "bubble.left.and.bubble.right.fill", "person.crop.circle.fill",
            "person.crop.circle.badge.checkmark", "circle.lefthalf.filled",
            "sparkles", "lock.shield.fill", "moon.stars.fill",
        )
        requiredSymbols.forEach { name ->
            assertNotNull("JaptAppleIconResolver missing custom glyph for $name", JaptAppleIconResolver.glyphFor(name))
            val vector = JaptAppleIconResolver.resolve(name)
            assertTrue("Empty ImageVector for $name", vector.root.size > 0)
        }
    }
}
