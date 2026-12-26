package com.japt.pocket.v2.data.notification

import com.japt.pocket.v2.core.navigation.NotificationRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBarCapsuleProtocolTest {

    private val sampleSpec = StatusBarCapsuleSpec(
        scenario = CapsuleScenario.CLASS,
        capsuleText = "10分上课",
        badgeText = "3栋204",
        title = "10 分钟后上课 · 高等数学",
        subtitle = "10:00–11:40 · 3栋204",
        targetRoute = NotificationRoute.SCHEDULE,
        accentColor = StatusBarCapsuleSpec.APPLE_BLUE_INT,
        targetEpochMs = 1_760_000_000_000L,
        useChronometer = true,
        countDown = true,
        progressPercent = 35,
    )

    @Test
    fun detectVendorMapsAllFourChineseOemsAndNativeFallback() {
        assertEquals(CapsuleVendor.XIAOMI_HYPEROS, StatusBarCapsuleProtocol.detectVendor("Xiaomi", "Redmi"))
        assertEquals(CapsuleVendor.XIAOMI_HYPEROS, StatusBarCapsuleProtocol.detectVendor("POCO", "poco"))
        assertEquals(CapsuleVendor.VIVO_ORIGINOS, StatusBarCapsuleProtocol.detectVendor("vivo", "iQOO"))
        assertEquals(CapsuleVendor.OPPO_COLOROS, StatusBarCapsuleProtocol.detectVendor("OnePlus", "OnePlus"))
        assertEquals(CapsuleVendor.OPPO_COLOROS, StatusBarCapsuleProtocol.detectVendor("realme", "realme"))
        assertEquals(CapsuleVendor.HONOR_MAGICOS, StatusBarCapsuleProtocol.detectVendor("HONOR", "HONOR"))
        assertEquals(CapsuleVendor.ANDROID_NATIVE, StatusBarCapsuleProtocol.detectVendor("Google", "Pixel"))
    }

    @Test
    fun compactCapsuleTextTrimsWhitespaceAndCapsLength() {
        assertEquals("吉通", StatusBarCapsuleProtocol.compactCapsuleText("   "))
        assertEquals("10分上课", StatusBarCapsuleProtocol.compactCapsuleText(" 10分上课 \n"))
        assertEquals("12345678", StatusBarCapsuleProtocol.compactCapsuleText("1234567890", 8))
    }

    @Test
    fun vendorExtrasContainValidJsonPayloadsForAllFourOems() {
        val xiaomi = StatusBarCapsuleProtocol.buildVendorExtrasMap(CapsuleVendor.XIAOMI_HYPEROS, sampleSpec)
        assertEquals(true, xiaomi["miui.focus.enable"])
        assertEquals(true, xiaomi["android.requestPromotedOngoing"])
        val miJson = Json.parseToJsonElement(xiaomi["miui.focus.param"] as String).jsonObject
        assertEquals("10分上课", miJson["ticker"]?.jsonPrimitive?.content)
        assertTrue(miJson.containsKey("island"))

        val vivo = StatusBarCapsuleProtocol.buildVendorExtrasMap(CapsuleVendor.VIVO_ORIGINOS, sampleSpec)
        assertEquals(true, vivo["origin_island_enabled"])
        val vivoJson = Json.parseToJsonElement(vivo["origin_island_param"] as String).jsonObject
        assertEquals("#0071E3", vivoJson["bgColor"]?.jsonPrimitive?.content)

        val oppo = StatusBarCapsuleProtocol.buildVendorExtrasMap(CapsuleVendor.OPPO_COLOROS, sampleSpec)
        assertEquals(true, oppo["oplus.notification.capsule.enable"])
        val oppoJson = Json.parseToJsonElement(oppo["oplus_fluid_cloud_param"] as String).jsonObject
        assertEquals("japt_class", oppoJson["scene"]?.jsonPrimitive?.content)

        val honor = StatusBarCapsuleProtocol.buildVendorExtrasMap(CapsuleVendor.HONOR_MAGICOS, sampleSpec)
        assertEquals(true, honor["honor.capsule.enable"])
        val honorJson = Json.parseToJsonElement(honor["magic_live_capsule_param"] as String).jsonObject
        assertEquals("10分上课", honorJson["capsuleText"]?.jsonPrimitive?.content)
    }
}
